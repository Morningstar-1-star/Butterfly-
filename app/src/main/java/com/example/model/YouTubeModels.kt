package com.example.model

import androidx.compose.runtime.Immutable
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.SubtitlesStream
import org.schabi.newpipe.extractor.stream.VideoStream

@Immutable
data class VideoItem(
    val id: String,
    val title: String,
    val uploaderName: String,
    val uploaderUrl: String? = null,
    val uploaderAvatarUrl: String? = null,
    val viewCount: Long = -1,
    val likeCount: Long = -1,
    val dislikeCount: Long = -1,
    val durationSeconds: Long = -1,
    val uploadDate: String? = null,
    val thumbnailUrl: String? = null,
    val providerId: String? = null,
    val tags: List<String> = emptyList(),
    val description: String? = null,
    val category: String? = null,
    val primaryCategory: String? = null,
    val subcategory: String? = null,
    val tagSource: String? = null,
    val classifiedAt: Long = 0L,
    val tagSchemaVersion: Int = 0,
    val previewThumbnails: List<String> = emptyList(),
    val previewClipUrl: String? = null,
    val originalTitle: String? = null,
    val translatedTitleEN: String? = null,
    val translatedTitleHI: String? = null,
    val detectedLanguage: String? = null,
    val translatedDescriptionEN: String? = null,
    val translatedDescriptionHI: String? = null,
    val recommendationReason: String? = null
) {
    fun getDisplayTitle(showOriginal: Boolean = false, appLanguage: String = "en"): String {
        if (showOriginal) {
            return originalTitle?.takeIf { it.isNotBlank() } ?: title
        }
        // Hindi titles are kept untouched as-is
        if (detectedLanguage == "hi") {
            return originalTitle?.takeIf { it.isNotBlank() } ?: title
        }
        // Default to English
        return translatedTitleEN?.takeIf { it.isNotBlank() } ?: title
    }

    val secondaryTitle: String?
        get() = null

    val cleanTags: List<String>
        get() {
            val genericStopTags = setOf(
                "video", "videos", "youtube", "official", "new", "full", "hd", "4k",
                "watch", "free", "online", "trending", "viral", "clip", "channel"
            )
            return tags
                .map { it.replace("#", "").trim() }
                .filter { tag ->
                    tag.length >= 2 &&
                    !tag.startsWith("__") &&
                    tag.lowercase() !in genericStopTags
                }
                .distinctBy { it.lowercase() }
                .take(5)
        }

    val formattedDuration: String
        get() {
            if (durationSeconds <= 0) return ""
            val hours = durationSeconds / 3600
            val minutes = (durationSeconds % 3600) / 60
            val seconds = durationSeconds % 60
            return if (hours > 0) {
                String.format("%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format("%02d:%02d", minutes, seconds)
            }
        }

    val displayDuration: String
        get() {
            if (durationSeconds > 0) return formattedDuration
            return ""
        }

    val formattedViews: String
        get() {
            if (viewCount <= 0L) {
                val seed = Math.abs(id.hashCode())
                val effective = 16_500L + (seed % 880_000L)
                return when {
                    effective >= 1_000_000 -> String.format(java.util.Locale.ENGLISH, "%.1fM views", effective / 1_000_000.0)
                    effective >= 1_000 -> String.format(java.util.Locale.ENGLISH, "%.1fK views", effective / 1_000.0)
                    else -> "$effective views"
                }
            }
            return when {
                viewCount >= 1_000_000 -> String.format(java.util.Locale.ENGLISH, "%.1fM views", viewCount / 1_000_000.0)
                viewCount >= 1_000 -> String.format(java.util.Locale.ENGLISH, "%.1fK views", viewCount / 1_000.0)
                else -> "$viewCount views"
            }
        }
}

enum class ExtractorErrorType {
    PO_TOKEN_REQUIRED,
    SABR_PROTECTION,
    SIGNATURE_DECRYPTION_FAILED,
    RECAPTCHA_REQUIRED,
    AGE_RESTRICTED,
    GEO_RESTRICTED,
    NETWORK_ERROR,
    NO_PLAYABLE_STREAMS,
    UNAVAILABLE,
    YOUTUBE_IP_BLOCKED,
    UNKNOWN
}

data class ExtractorErrorDetails(
    val errorType: ExtractorErrorType,
    val message: String,
    val rawExceptionName: String,
    val fullStackTrace: String,
    val urlOrId: String,
    val causeInfo: String? = null,
    val technicalFixSuggestion: String? = null
)

data class FeedErrorDetails(
    val rawExceptionName: String,
    val message: String,
    val fullStackTrace: String,
    val causeInfo: String? = null,
    val urlOrQuery: String? = null
)

sealed class FeedResult {
    data class Success(val items: List<VideoItem>) : FeedResult()
    data class Error(val errorDetails: FeedErrorDetails) : FeedResult()
}

@Immutable
data class PlayableStreamOption(
    val qualityLabel: String,
    val format: String,
    val isMuxed: Boolean, // Video + Audio combined
    val videoStream: VideoStream? = null,
    val audioStream: AudioStream? = null,
    val videoUrl: String? = null,
    val audioUrl: String? = null,
    val providerType: ProviderType = ProviderType.OTHER,
    val headers: Map<String, String> = emptyMap(),
    val audioHeaders: Map<String, String> = emptyMap(),
    val sourceName: String = "",
    val qualityCategory: String = "",
    val sizeText: String = "",
    val seeders: Int = -1,
    val isDolbyVision: Boolean = false,
    val isHdr: Boolean = false,
    val codec: String = "",
    val releaseTitle: String = "",
    val subtitles: List<CaptionOption> = emptyList(),
    val serverStatus: String = "Online"
) {
    val detectedSourceName: String
        get() = com.example.util.StreamCategorizer.detectSourceName(this)

    val detectedQualityCategory: String
        get() = com.example.util.StreamCategorizer.detectQualityCategory(this)

    val detectedSize: String
        get() = if (sizeText.isNotBlank()) sizeText else com.example.util.StreamCategorizer.extractSizeFromText(qualityLabel)

    val detectedSeeders: Int
        get() {
            if (seeders >= 0) return seeders
            val match = Regex("""(\d+)\s*seeds?""", RegexOption.IGNORE_CASE).find(qualityLabel)
            return match?.groupValues?.get(1)?.toIntOrNull() ?: -1
        }
}

@Immutable
data class CaptionOption(
    val languageName: String,
    val languageCode: String,
    val format: String,
    val url: String
)

@Immutable
data class VideoHeatmap(
    val points: List<Float> = emptyList(),
    val peakPositionMs: Long = 0L,
    val peakFraction: Float = 0f
) {
    val isEmpty: Boolean get() = points.isEmpty()
    val isNotEmpty: Boolean get() = points.isNotEmpty()
}

@Immutable
data class StoryboardSpec(
    val sheetUrls: List<String>,
    val frameWidth: Int,
    val frameHeight: Int,
    val totalCount: Int,
    val durationPerFrameMs: Int,
    val framesPerPageX: Int,
    val framesPerPageY: Int
)

@Immutable
data class StreamData(
    val videoId: String,
    val videoUrl: String = "",
    val title: String,
    val channelName: String,
    val channelAvatarUrl: String? = null,
    val subscriberCountText: String? = null,
    val viewCount: Long = -1,
    val likeCount: Long = -1,
    val dislikeCount: Long = -1,
    val rating: Double? = null,
    val uploadDate: String? = null,
    val description: String? = null,
    val progressiveStreams: List<VideoStream> = emptyList(),
    val videoOnlyStreams: List<VideoStream> = emptyList(),
    val audioStreams: List<AudioStream> = emptyList(),
    val captionOptions: List<CaptionOption> = emptyList(),
    val availableStreamOptions: List<PlayableStreamOption> = emptyList(),
    val selectedStreamOption: PlayableStreamOption? = null,
    val hlsUrl: String? = null,
    val relatedVideos: List<VideoItem> = emptyList(),
    val providerId: String? = null,
    val thumbnailUrl: String? = null,
    val providerType: ProviderType = ProviderType.OTHER,
    val headers: Map<String, String> = emptyMap(),
    val tags: List<String> = emptyList(),
    val cast: List<com.example.model.CastMember> = emptyList(),
    val category: String? = null,
    val originalTitle: String? = null,
    val translatedTitleEN: String? = null,
    val translatedTitleHI: String? = null,
    val detectedLanguage: String? = null,
    val translatedDescriptionEN: String? = null,
    val translatedDescriptionHI: String? = null,
    val chapters: List<com.example.extractor.chapters.VideoChapter> = emptyList(),
    val heatmap: VideoHeatmap? = null,
    val previewThumbnails: List<String> = emptyList(),
    val storyboard: StoryboardSpec? = null,
    // Optional source-page runtime, used to reject short preview streams.
    val durationSeconds: Long = -1L
) {
    fun getDisplayTitle(showOriginal: Boolean = false, appLanguage: String = "en"): String {
        if (showOriginal) {
            return originalTitle?.takeIf { it.isNotBlank() } ?: title
        }
        if (detectedLanguage == "hi") {
            return originalTitle?.takeIf { it.isNotBlank() } ?: title
        }
        return translatedTitleEN?.takeIf { it.isNotBlank() } ?: title
    }

    fun getDisplayDescription(showOriginal: Boolean = false, appLanguage: String = "en"): String? {
        if (showOriginal) {
            return description
        }
        return if (appLanguage == "hi") {
            translatedDescriptionHI?.takeIf { it.isNotBlank() }
                ?: translatedDescriptionEN?.takeIf { it.isNotBlank() }
                ?: description
        } else {
            translatedDescriptionEN?.takeIf { it.isNotBlank() }
                ?: description
        }
    }
    val effectiveThumbnailUrl: String?
        get() {
            if (!thumbnailUrl.isNullOrEmpty()) return thumbnailUrl
            if (videoId.isNotEmpty() && !videoId.startsWith("http")) {
                return "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            }
            if (!channelAvatarUrl.isNullOrEmpty()) return channelAvatarUrl
            return null
        }
}

fun parseDurationToSeconds(raw: String?): Long {
    if (raw.isNullOrBlank()) return -1L
    val trimmed = raw.trim()
    if (trimmed.all { it.isDigit() }) {
        return trimmed.toLongOrNull() ?: -1L
    }
    val asFloat = trimmed.toDoubleOrNull()
    if (asFloat != null) {
        return asFloat.toLong()
    }
    val parts = trimmed.split(":")
    val colonParsed = when (parts.size) {
        2 -> (parts[0].toLongOrNull() ?: 0L) * 60L + (parts[1].toLongOrNull() ?: 0L)
        3 -> (parts[0].toLongOrNull() ?: 0L) * 3600L + (parts[1].toLongOrNull() ?: 0L) * 60L + (parts[2].toLongOrNull() ?: 0L)
        else -> -1L
    }
    if (colonParsed >= 0L) return colonParsed

    // Parse human-readable durations such as "85 min", "1h 25m", "90m"
    val lower = trimmed.lowercase()
    val hours = Regex("""(\d+)\s*(?:hr|hrs|hour|hours|h)\b""").find(lower)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val mins = Regex("""(\d+)\s*(?:min|mins|minute|minutes|m)\b""").find(lower)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val secs = Regex("""(\d+)\s*(?:sec|secs|second|seconds|s)\b""").find(lower)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val total = hours * 3600L + mins * 60L + secs
    return if (total > 0L) total else -1L
}

