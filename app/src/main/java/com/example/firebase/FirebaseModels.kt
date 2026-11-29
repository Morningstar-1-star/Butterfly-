package com.example.firebase

import androidx.annotation.Keep
import com.example.model.VideoItem
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

sealed interface AiUiState<out T> {
    data object Idle : AiUiState<Nothing>
    data object Loading : AiUiState<Nothing>
    data class Success<T>(val data: T) : AiUiState<T>
    data class Error(val message: String) : AiUiState<Nothing>
}

@Keep
@IgnoreExtraProperties
data class AiVideoTags(
    val category: String = "",
    val subtopics: List<String> = emptyList(),
    val format: String = "",
    val vibe: String = "",
    val estimatedMinutes: Int = 0
) {
    fun toFirestoreMap(): Map<String, Any> = mapOf(
        "category" to category.trim().ifBlank { "General" }.take(60),
        "subtopics" to subtopics.map { it.trim() }.filter { it.isNotBlank() }.take(3),
        "format" to format.trim().ifBlank { "Video" }.take(60),
        "vibe" to vibe.trim().ifBlank { "Informative" }.take(60),
        "estimatedMinutes" to estimatedMinutes.coerceIn(0, 1440)
    )

    fun allTagKeys(): List<String> {
        val list = mutableListOf<String>()
        if (category.isNotBlank()) list.add(category.trim())
        subtopics.forEach { if (it.isNotBlank()) list.add(it.trim()) }
        if (format.isNotBlank()) list.add(format.trim())
        if (vibe.isNotBlank()) list.add(vibe.trim())
        return list.distinctBy { it.lowercase() }
    }

    companion object {
        fun fromMap(map: Map<*, *>?): AiVideoTags? {
            if (map == null) return null
            val category = (map["category"] as? String).orEmpty()
            val subtopics = (map["subtopics"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList()
            val format = (map["format"] as? String).orEmpty()
            val vibe = (map["vibe"] as? String).orEmpty()
            val estimatedMinutes = (map["estimatedMinutes"] as? Number)?.toInt() ?: 0
            if (category.isBlank() && subtopics.isEmpty()) return null
            return AiVideoTags(
                category = category,
                subtopics = subtopics,
                format = format,
                vibe = vibe,
                estimatedMinutes = estimatedMinutes
            )
        }
    }
}

@Keep
@IgnoreExtraProperties
data class CachedRecommendedVideo(
    val videoId: String = "",
    val title: String = "",
    val channel: String = "",
    val channelId: String = "",
    val providerId: String = "youtube",
    val thumbnail: String = "",
    val durationSeconds: Long = 0L,
    val whyRecommended: String = ""
) {
    fun toFirestoreMap(): Map<String, Any> = mapOf(
        "videoId" to videoId.take(256),
        "title" to title.take(500),
        "channel" to channel.take(200),
        "channelId" to channelId.take(300),
        "providerId" to providerId.take(64),
        "thumbnail" to thumbnail.take(2048),
        "durationSeconds" to durationSeconds.coerceIn(-1L, 864000L),
        "whyRecommended" to whyRecommended.take(140)
    )

    fun toVideoItem(): VideoItem = VideoItem(
        id = videoId,
        title = title,
        uploaderName = channel,
        uploaderUrl = channelId.ifBlank { null },
        durationSeconds = durationSeconds,
        thumbnailUrl = thumbnail.ifBlank { null },
        providerId = providerId.ifBlank { "youtube" },
        recommendationReason = whyRecommended.ifBlank { null }
    )

    companion object {
        fun fromMap(map: Map<*, *>?): CachedRecommendedVideo? {
            if (map == null) return null
            val videoId = (map["videoId"] as? String)?.trim().orEmpty()
            val title = (map["title"] as? String)?.trim().orEmpty()
            if (videoId.isBlank() || title.isBlank()) return null
            return CachedRecommendedVideo(
                videoId = videoId,
                title = title,
                channel = (map["channel"] as? String).orEmpty(),
                channelId = (map["channelId"] as? String).orEmpty(),
                providerId = (map["providerId"] as? String)?.ifBlank { "youtube" } ?: "youtube",
                thumbnail = (map["thumbnail"] as? String).orEmpty(),
                durationSeconds = (map["durationSeconds"] as? Number)?.toLong() ?: 0L,
                whyRecommended = (map["whyRecommended"] as? String).orEmpty()
            )
        }
    }
}

@Keep
@IgnoreExtraProperties
data class TasteProfile(
    val tagWeights: Map<String, Int> = emptyMap(),
    val blockedChannels: List<String> = emptyList(),
    val pendingInteractionsCount: Int = 0,
    val cachedFeed: List<CachedRecommendedVideo> = emptyList(),
    @ServerTimestamp val lastGeneratedAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UserVideoState(
    @DocumentId val docId: String = "",
    val videoId: String = "",
    val title: String = "",
    val channel: String = "",
    val channelId: String? = null,
    val providerId: String? = null,
    val durationSeconds: Long = 0L,
    val thumbnail: String? = null,
    val watchLater: Boolean = false,
    val reaction: String? = null, // "like" | "dislike" | null
    val notInterested: Boolean = false,
    val watchProgress: Int = 0, // 0..100 (>= 80 = completed)
    @ServerTimestamp val lastWatchedAt: Timestamp? = null,
    val tags: AiVideoTags? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun toVideoItem(): VideoItem {
        val aiTags = tags
        val mergedTags = buildList {
            if (aiTags != null) {
                if (aiTags.category.isNotBlank()) add(aiTags.category)
                addAll(aiTags.subtopics)
                if (aiTags.format.isNotBlank()) add(aiTags.format)
                if (aiTags.vibe.isNotBlank()) add(aiTags.vibe)
            }
        }.distinct()

        return VideoItem(
            id = videoId.ifBlank { docId },
            title = title,
            uploaderName = channel,
            uploaderUrl = channelId,
            durationSeconds = durationSeconds,
            thumbnailUrl = thumbnail,
            providerId = providerId ?: "youtube",
            tags = mergedTags,
            category = aiTags?.category?.ifBlank { null },
            primaryCategory = aiTags?.category?.ifBlank { null },
            subcategory = aiTags?.subtopics?.firstOrNull()
        )
    }
}

@Keep
@IgnoreExtraProperties
data class AppPreferencesDoc(
    val theme: String = "AMOLED_DARK",
    val autoplay: Boolean = true,
    val defaultPlaybackSpeed: Double = 1.0,
    val defaultQuality: String = "Auto",
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FirestorePlaylistDoc(
    @DocumentId val id: String = "",
    val title: String = "",
    val description: String = "",
    val videoIds: List<String> = emptyList(),
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class SearchHistoryDoc(
    @DocumentId val id: String = "",
    val query: String = "",
    @ServerTimestamp val timestamp: Timestamp? = null
)

enum class SignalType(val value: String) {
    NOT_INTERESTED("not_interested"),
    BLOCK_CHANNEL("block_channel"),
    QUICK_SKIP("quick_skip")
}
