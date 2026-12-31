package app.oriel.ui.player

import app.oriel.core.Cue
import app.oriel.core.model.Video
import app.oriel.core.model.WatchPage
import app.oriel.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class VideoQaAnswer(
    val text: String,
    val source: String,
    val timestampsMs: List<Pair<Long, String>> = emptyList(),
)

/**
 * In-description "✦ Summarise the video" & Q&A helper.
 * Works 100% locally using the video's chapters, description, and transcript — no API key needed.
 * If the user adds their own Gemini API key in Settings, upgrades answers via Gemini REST directly
 * (no bloated SDK, no hardcoded keys).
 */
object AskAboutVideo {

    private val json = Json { ignoreUnknownKeys = true }
    private val mediaJson = "application/json; charset=utf-8".toMediaType()
    private val STOP_WORDS = setOf(
        "the", "and", "for", "that", "this", "with", "from", "what", "when", "where",
        "which", "about", "does", "did", "how", "why", "who", "are", "was", "were",
        "have", "has", "had", "can", "could", "will", "would", "should", "into", "over",
        "video", "tell", "give", "show", "explain", "summary", "summarise", "summarize",
    )

    suspend fun answer(
        question: String,
        video: Video,
        page: WatchPage,
        cues: List<Cue>,
        geminiApiKey: String,
        okHttp: OkHttpClient,
    ): VideoQaAnswer = withContext(Dispatchers.IO) {
        val cleanQ = question.trim()
        val key = geminiApiKey.trim()
        if (key.isNotEmpty()) {
            val remote = askGemini(cleanQ, video, page, cues, key, okHttp)
            if (remote != null) return@withContext remote
        }
        localAnswer(cleanQ, video, page, cues)
    }

    private fun askGemini(
        question: String,
        video: Video,
        page: WatchPage,
        cues: List<Cue>,
        apiKey: String,
        okHttp: OkHttpClient,
    ): VideoQaAnswer? = runCatching {
        val contextText = buildString {
            appendLine("Title: ${video.title}")
            video.channel?.name?.let { appendLine("Channel: $it") }
            page.viewCount?.let { appendLine("Views: $it") }
            page.date?.let { appendLine("Date: $it") }
            if (page.chapters.isNotEmpty()) {
                appendLine("Chapters:")
                page.chapters.take(25).forEach { ch ->
                    appendLine("- ${Format.duration(ch.startMs / 1000L)}: ${ch.title}")
                }
            }
            page.description?.take(2500)?.let {
                appendLine("Description:")
                appendLine(it)
            }
            if (cues.isNotEmpty()) {
                appendLine("Transcript excerpt:")
                appendLine(cues.take(260).joinToString(" ") { "[${Format.duration(it.startMs / 1000L)}] ${it.text}" }.take(6000))
            }
        }
        val body = buildJsonObject {
            putJsonArray("contents") {
                addJsonObject {
                    putJsonArray("parts") {
                        addJsonObject {
                            put(
                                "text",
                                "Answer concisely using only the YouTube video context below. " +
                                    "Include timestamps (like 2:15) when relevant.\n\n" +
                                    "QUESTION: $question\n\nCONTEXT:\n$contextText",
                            )
                        }
                    }
                }
            }
        }.toString()

        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=$apiKey")
            .post(body.toRequestBody(mediaJson))
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            val root = json.parseToJsonElement(resp.body.string()).jsonObject
            val text = root["candidates"]?.jsonArray?.firstOrNull()
                ?.jsonObject?.get("content")?.jsonObject
                ?.get("parts")?.jsonArray?.firstOrNull()
                ?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull?.trim()
                ?: return@runCatching null
            VideoQaAnswer(text = text, source = "Gemini AI")
        }
    }.getOrNull()

    fun localAnswer(
        question: String,
        video: Video,
        page: WatchPage,
        cues: List<Cue>,
    ): VideoQaAnswer {
        val lower = question.lowercase()
        val isSummary = lower.isBlank() || lower.contains("summar") || lower.contains("overview") || lower.contains("tldr") || lower.contains("about")

        if (isSummary) {
            val parts = buildList {
                add("“${video.title}”${video.channel?.name?.let { " by $it" }.orEmpty()}.")
                val stats = listOfNotNull(page.viewCountShort ?: video.viewsText, page.relativeDate ?: page.date).joinToString(" · ")
                if (stats.isNotBlank()) add(stats)
                if (page.chapters.size > 1) {
                    add("Chapters (${page.chapters.size}): " + page.chapters.take(6).joinToString(" • ") {
                        "${Format.duration(it.startMs / 1000L)} ${it.title}"
                    })
                }
                val descLead = page.description.orEmpty()
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("http") && it.length > 20 }
                    .take(3)
                    .joinToString(" ")
                    .take(320)
                if (descLead.isNotBlank()) add(descLead)
                if (cues.isNotEmpty() && descLead.isBlank()) {
                    val sample = cues.chunked((cues.size / 4).coerceAtLeast(1)).take(4)
                        .mapNotNull { it.firstOrNull()?.text }
                        .joinToString(" … ")
                        .take(320)
                    if (sample.isNotBlank()) add("From transcript: $sample")
                }
            }
            val jumps = page.chapters.take(5).map { it.startMs to "${Format.duration(it.startMs / 1000L)} · ${it.title}" }
            return VideoQaAnswer(
                text = parts.joinToString("\n\n"),
                source = if (cues.isNotEmpty()) "On-device (chapters + transcript)" else "On-device (description + chapters)",
                timestampsMs = jumps,
            )
        }

        val keywords = lower.split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .distinct()

        if (keywords.isEmpty()) {
            return localAnswer("summarise", video, page, cues)
        }

        val matchedChapters = page.chapters.map { ch ->
            val score = keywords.count { ch.title.lowercase().contains(it) }
            ch to score
        }.filter { it.second > 0 }.sortedByDescending { it.second }.take(3)

        val matchedCues = cues.mapIndexed { idx, cue ->
            val t = cue.text.lowercase()
            val score = keywords.count { t.contains(it) }
            Triple(idx, cue, score)
        }.filter { it.third > 0 }.sortedByDescending { it.third }.take(4)

        val descLines = page.description.orEmpty().lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("http") }
            .map { line -> line to keywords.count { line.lowercase().contains(it) } }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(3)
            .map { it.first }
            .toList()

        if (matchedChapters.isEmpty() && matchedCues.isEmpty() && descLines.isEmpty()) {
            return VideoQaAnswer(
                text = "No direct match for “$question” in the description or transcript. Try adding a Gemini API key in Settings → Playback for full AI answers, or tap Summarise.",
                source = "On-device search",
            )
        }

        val answerText = buildString {
            if (matchedChapters.isNotEmpty()) {
                appendLine("Matching chapters:")
                matchedChapters.forEach { (ch, _) -> appendLine("• ${Format.duration(ch.startMs / 1000L)} — ${ch.title}") }
            }
            if (matchedCues.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                appendLine("From the transcript:")
                matchedCues.forEach { (_, cue, _) ->
                    appendLine("• [${Format.duration(cue.startMs / 1000L)}] ${cue.text}")
                }
            }
            if (descLines.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                appendLine("From the description:")
                descLines.forEach { appendLine("• $it") }
            }
        }.trim()

        val jumps = (matchedChapters.map { (ch, _) -> ch.startMs to "${Format.duration(ch.startMs / 1000L)} · ${ch.title}" } +
            matchedCues.map { (_, cue, _) -> cue.startMs to "${Format.duration(cue.startMs / 1000L)} · ${cue.text.take(28)}" })
            .distinctBy { it.first / 3000L }
            .take(5)

        return VideoQaAnswer(
            text = answerText,
            source = "On-device match",
            timestampsMs = jumps,
        )
    }
}
