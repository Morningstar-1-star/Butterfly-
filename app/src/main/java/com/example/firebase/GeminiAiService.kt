package com.example.firebase

import android.util.Log
import com.example.model.VideoItem
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

class GeminiAiService {

    companion object {
        private const val TAG = "GeminiAiService"
        private const val MODEL_NAME = "gemini-3.8-flash"
        private const val AI_TIMEOUT_MS = 60_000L
    }

    // 1. Structured JSON schema for Watch-Later & Like Auto-Tagging
    private val autoTagSchema = Schema.obj(
        properties = mapOf(
            "category" to Schema.string(description = "Broad category such as Technology, Music, Gaming, Anime, Education, Movies, Science, Comedy, News, Lifestyle"),
            "subtopics" to Schema.array(
                items = Schema.string(),
                description = "Exactly 3 concise, specific subtopic tags (1-3 words each)"
            ),
            "format" to Schema.string(description = "Content format such as Tutorial, Review, Documentary, Podcast, Highlight, Music Video, Essay, Trailer, Vlog"),
            "vibe" to Schema.string(description = "Mood or pacing such as Deep Dive, Chill, Energetic, Funny, Cinematic, Practical, Fast-Paced"),
            "estimatedMinutes" to Schema.integer(description = "Estimated runtime in whole minutes (0 to 600)")
        )
    )

    private val autoTagModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = autoTagSchema
            }
        )
    }

    // 2. Structured JSON schema for Natural-Language Saved Library Smart Search
    private val smartSearchSchema = Schema.obj(
        properties = mapOf(
            "matchedVideoIds" to Schema.array(
                items = Schema.string(),
                description = "Ordered list of matching videoIds ranked from most relevant to least relevant"
            )
        )
    )

    private val smartSearchModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = smartSearchSchema
            }
        )
    }

    // 3. Structured JSON schema for Stage-2 "For You" Re-Ranking & Reason Badges
    private val rerankSchema = Schema.obj(
        properties = mapOf(
            "recommendations" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "videoId" to Schema.string(description = "Exact videoId from the provided candidate list"),
                        "whyRecommended" to Schema.string(description = "Short YouTube-style reason badge under 45 chars, e.g. 'Because you liked Android & AI'")
                    )
                ),
                description = "Top 12 diverse and highly relevant picks ordered best first"
            )
        )
    )

    private val rerankModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = rerankSchema
            }
        )
    }

    private fun unwrapJson(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        return trimmed
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }

    private fun formatGeminiError(e: Exception, defaultAction: String): Exception {
        val msg = e.message ?: e.localizedMessage ?: defaultAction
        return if (msg.contains("403") || msg.contains("AppCheck", ignoreCase = true) || msg.contains("App Check", ignoreCase = true) || msg.contains("attestation", ignoreCase = true)) {
            Exception(
                "Gemini blocked by Firebase App Check (HTTP 403). Open the Account Sheet -> Firebase Diagnostics to copy your App Check Debug Token into Firebase Console -> App Check -> Apps -> Manage debug tokens (or set Firebase AI Logic App Check to Unenforced for GitHub Release APKs).",
                e
            )
        } else {
            e
        }
    }

    suspend fun extractVideoTags(video: VideoItem): Result<AiVideoTags> {
        return try {
            val estMinutes = if (video.durationSeconds > 0) ((video.durationSeconds + 30) / 60).toInt() else 10
            val prompt = buildString {
                appendLine("Classify this video for a personal YouTube-style library and taste profile.")
                appendLine("Title: ${video.title.take(220)}")
                appendLine("Channel: ${video.uploaderName.take(100)}")
                appendLine("Duration seconds: ${video.durationSeconds}")
                if (video.tags.isNotEmpty()) {
                    appendLine("Existing hints: ${video.tags.take(6).joinToString(", ")}")
                }
                appendLine("Return concise category, exactly 3 specific subtopics, format, vibe, and estimatedMinutes (use $estMinutes if duration is known).")
            }

            val response = withTimeout(AI_TIMEOUT_MS) {
                autoTagModel.generateContent(prompt)
            }
            val jsonText = response.text
                ?: return Result.failure(IllegalStateException("Gemini returned an empty response for video tagging."))

            val json = JSONObject(unwrapJson(jsonText))
            val subtopicsArr = json.optJSONArray("subtopics") ?: JSONArray()
            val subtopics = (0 until subtopicsArr.length())
                .mapNotNull { idx -> subtopicsArr.optString(idx)?.trim()?.takeIf { it.isNotBlank() } }
                .take(3)

            val result = AiVideoTags(
                category = json.optString("category", "General").trim().ifBlank { "General" }.take(60),
                subtopics = subtopics,
                format = json.optString("format", "Video").trim().ifBlank { "Video" }.take(60),
                vibe = json.optString("vibe", "Informative").trim().ifBlank { "Informative" }.take(60),
                estimatedMinutes = json.optInt("estimatedMinutes", estMinutes).coerceIn(0, 1440)
            )
            Result.success(result)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Auto-tagging timed out for ${video.id}", e)
            Result.failure(Exception("AI tagging timed out after 60 seconds."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Auto-tagging failed for ${video.id}", e)
            Result.failure(formatGeminiError(e, "AI tagging failed"))
        }
    }

    suspend fun smartSearchSavedVideos(
        query: String,
        savedVideos: List<UserVideoState>
    ): Result<List<String>> {
        if (savedVideos.isEmpty()) return Result.success(emptyList())
        return try {
            val compactArray = JSONArray()
            savedVideos.take(60).forEach { state ->
                val obj = JSONObject().apply {
                    put("videoId", state.videoId)
                    put("title", state.title.take(120))
                    put("channel", state.channel.take(60))
                    put("watchLater", state.watchLater)
                    if (!state.reaction.isNullOrBlank()) put("reaction", state.reaction)
                    put("durationMin", if (state.durationSeconds > 0) (state.durationSeconds / 60) else (state.tags?.estimatedMinutes ?: 0))
                    state.tags?.let { t ->
                        put("category", t.category)
                        put("subtopics", JSONArray(t.subtopics.take(3)))
                        put("format", t.format)
                        put("vibe", t.vibe)
                    }
                    state.updatedAt?.let { put("updatedAtSec", it.seconds) }
                }
                compactArray.put(obj)
            }

            val prompt = buildString {
                appendLine("You are a smart personal video library search engine.")
                appendLine("User query: \"$query\"")
                appendLine("Saved videos JSON:")
                appendLine(compactArray.toString())
                appendLine("Return matchedVideoIds ranked by relevance to the user's intent (consider topic, mood/vibe, duration constraints like short/quick or long/deep dive, liked/watchLater status, and recency). Only include videoIds present in the input.")
            }

            val response = withTimeout(AI_TIMEOUT_MS) {
                smartSearchModel.generateContent(prompt)
            }
            val jsonText = response.text
                ?: return Result.failure(IllegalStateException("Gemini returned an empty search response."))

            val json = JSONObject(unwrapJson(jsonText))
            val arr = json.optJSONArray("matchedVideoIds") ?: JSONArray()
            val allowedIds = savedVideos.map { it.videoId }.toSet()
            val matched = (0 until arr.length())
                .mapNotNull { idx -> arr.optString(idx)?.trim() }
                .filter { it in allowedIds }
                .distinct()

            Result.success(matched)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Smart search timed out for query='$query'", e)
            Result.failure(Exception("Smart Search timed out after 60 seconds. Try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Smart search failed for query='$query'", e)
            Result.failure(formatGeminiError(e, "Smart Search failed"))
        }
    }

    suspend fun rerankForYouRecommendations(
        candidates: List<VideoItem>,
        topPositiveTags: List<Pair<String, Int>>,
        topNegativeTags: List<Pair<String, Int>>
    ): Result<List<Pair<String, String>>> {
        if (candidates.isEmpty()) return Result.success(emptyList())
        return try {
            val candidateArray = JSONArray()
            candidates.take(25).forEach { v ->
                val obj = JSONObject().apply {
                    put("videoId", v.id)
                    put("title", v.title.take(120))
                    put("channel", v.uploaderName.take(60))
                    put("durationMin", if (v.durationSeconds > 0) (v.durationSeconds / 60) else 0)
                    if (!v.primaryCategory.isNullOrBlank()) put("category", v.primaryCategory)
                    if (v.tags.isNotEmpty()) put("tags", JSONArray(v.tags.take(4)))
                }
                candidateArray.put(obj)
            }

            val posStr = if (topPositiveTags.isEmpty()) "None yet (pick diverse high-interest highlights)"
            else topPositiveTags.joinToString(", ") { "${it.first} (+${it.second})" }
            val negStr = if (topNegativeTags.isEmpty()) "None"
            else topNegativeTags.joinToString(", ") { "${it.first} (${it.second})" }

            val prompt = buildString {
                appendLine("You are a YouTube-style For You recommendation re-ranker.")
                appendLine("User top positive interests: $posStr")
                appendLine("User avoided/disliked topics: $negStr")
                appendLine("Candidate videos JSON:")
                appendLine(candidateArray.toString())
                appendLine("Pick and order the best 12 videos (or fewer if fewer candidates exist) balancing relevance and topic diversity. Avoid repeating the same channel back-to-back. For each pick, write a crisp, natural YouTube-style whyRecommended badge under 42 characters.")
            }

            val response = withTimeout(AI_TIMEOUT_MS) {
                rerankModel.generateContent(prompt)
            }
            val jsonText = response.text
                ?: return Result.failure(IllegalStateException("Gemini returned an empty recommendation response."))

            val json = JSONObject(unwrapJson(jsonText))
            val arr = json.optJSONArray("recommendations") ?: JSONArray()
            val validIds = candidates.map { it.id }.toSet()
            val picks = mutableListOf<Pair<String, String>>()
            val seen = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val vid = item.optString("videoId").trim()
                val reason = item.optString("whyRecommended").trim().ifBlank { "Picked for you" }.take(80)
                if (vid in validIds && seen.add(vid)) {
                    picks.add(vid to reason)
                }
            }
            Result.success(picks.take(15))
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "For You re-ranking timed out", e)
            Result.failure(Exception("For You refresh timed out after 60 seconds."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "For You re-ranking failed", e)
            Result.failure(formatGeminiError(e, "For You recommendation failed"))
        }
    }
}
