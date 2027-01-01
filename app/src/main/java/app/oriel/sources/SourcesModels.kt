package app.oriel.sources

import kotlinx.serialization.Serializable

@Serializable
data class SourceProvider(
    val id: String,
    val name: String,
    val category: String = "Movies/TV",
)

@Serializable
data class SourceMediaItem(
    val id: String,
    val provider: String,
    val title: String,
    val link: String = "",
    val image: String? = null,
    val subtitle: String? = null,
    val type: String = "movie",
    val tmdbId: String? = null,
    val directUrl: String? = null,
    val isHls: Boolean = false,
    val rawTitle: String? = null,
    val previewThumbnails: List<String> = emptyList(),
    val previewClipUrl: String? = null,
)

@Serializable
data class SourceEpisode(
    val title: String,
    val link: String,
    val season: Int? = null,
    val episode: Int? = null,
)

@Serializable
data class SourceStreamOption(
    val server: String,
    val url: String,
    val quality: String = "Auto",
    val isHls: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val audioUrl: String? = null,
    val channelName: String? = null,
    val channelAvatar: String? = null,
    val description: String? = null,
    val viewsText: String? = null,
    val likesText: String? = null,
    val publishedText: String? = null,
    val durationSec: Int? = null,
    val tags: List<String> = emptyList(),
    val cast: List<String> = emptyList(),
    val dislikesText: String? = null,
    val previewThumbnails: List<String> = emptyList(),
    val heatmap: List<Float> = emptyList(),
)

data class ServerStatus(
    val online: Boolean,
    val message: String,
    val ytdlpReady: Boolean = false,
    val tmdbReady: Boolean = false,
    val nuvioReady: Boolean = false,
    val sextbReady: Boolean = false,
    val providerCount: Int = 0,
)

enum class SourceTab(val label: String) {
    ON_DEVICE("On-Device"),
    SEXTB("Sextb"),
    DOWNLOADS("Downloads"),
    SUBTITLES("Subtitles"),
}
