package app.oriel.sources

import android.content.Context
import com.example.extractor.ArchiveOrgProvider
import com.example.extractor.BeegProvider
import com.example.extractor.BilibiliProvider
import com.example.extractor.DailymotionProvider
import com.example.extractor.EpornerProvider
import com.example.extractor.MoviesModProvider
import com.example.extractor.MultiSourceProvider
import com.example.extractor.OlaMoviesProvider
import com.example.extractor.PornhubProvider
import com.example.extractor.SextbProvider
import com.example.extractor.SpankBangProvider
import com.example.extractor.TencentProvider
import com.example.extractor.XHamsterProvider
import com.example.extractor.YtDlpResolver
import com.example.extractor.YouTubeExtractorHelper
import com.example.model.StreamData
import com.example.model.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Clean bridge over Butterfly's exact 12 curated native Kotlin extractors:
 * Normal (6): MoviesMod, Bilibili, Dailymotion, Archive.org, OlaMovies, Tencent
 * Adult (6): Sextb, Pornhub, xHamster, Eporner, Beeg, SpankBang
 */
object OnDeviceSources {

    data class CatalogEntry(
        val id: String,
        val label: String,
        val adult: Boolean = false,
    )

    val CATALOG: List<CatalogEntry> = listOf(
        // Normal sources (6)
        CatalogEntry("moviesmod", "MoviesMod"),
        CatalogEntry("bilibili", "Bilibili"),
        CatalogEntry("dailymotion", "Dailymotion"),
        CatalogEntry("archiveorg", "Archive.org"),
        CatalogEntry("olamovies", "OlaMovies"),
        CatalogEntry("tencent", "Tencent"),
        // Adult sources (6)
        CatalogEntry("sextb", "Sextb", adult = true),
        CatalogEntry("pornhub", "Pornhub", adult = true),
        CatalogEntry("xhamster", "xHamster", adult = true),
        CatalogEntry("eporner", "Eporner", adult = true),
        CatalogEntry("beeg", "Beeg", adult = true),
        CatalogEntry("spankbang", "SpankBang", adult = true),
    )

    fun labelOf(providerId: String): String {
        val clean = providerId.removePrefix("ondevice:").lowercase()
        return CATALOG.firstOrNull { it.id == clean }?.label ?: clean.replaceFirstChar { it.uppercase() }
    }

    fun catalog(includeAdult: Boolean): List<CatalogEntry> =
        CATALOG.filter { includeAdult || !it.adult }

    suspend fun loadHome(context: Context, providerId: String, limit: Int = 40, page: Int = 1): List<SourceMediaItem> =
        withContext(Dispatchers.IO) {
            MultiSourceProvider.getHome(context, providerId, limit = limit, page = page)
                .map { it.toSourceItem(providerId) }
        }

    suspend fun search(context: Context, providerId: String, query: String, limit: Int = 40, page: Int = 1): List<SourceMediaItem> =
        withContext(Dispatchers.IO) {
            MultiSourceProvider.search(context, providerId, query, limit = limit, page = page)
                .map { it.toSourceItem(providerId) }
        }

    suspend fun ytdlpSearch(context: Context, query: String): List<SourceMediaItem> = withContext(Dispatchers.IO) {
        YtDlpResolver.search(context, query, limit = 30, providerId = "youtube")
            .map { it.toSourceItem("ytdlp_server") }
    }

    suspend fun ytdlpExtract(context: Context, url: String): List<SourceStreamOption> = withContext(Dispatchers.IO) {
        when (val res = YtDlpResolver.extractStreamInfo(context, url)) {
            is YouTubeExtractorHelper.ExtractionResult.Success -> res.streamData.toStreamOptions("yt-dlp")
            is YouTubeExtractorHelper.ExtractionResult.Error -> emptyList()
        }
    }

    suspend fun resolve(context: Context, providerRaw: String, link: String): List<SourceStreamOption> =
        withContext(Dispatchers.IO) {
            val pid = providerRaw.removePrefix("ondevice:").lowercase()
            if (pid == "ytdlp_server" || pid == "ytdlp_local" || pid == "ytdlp") {
                return@withContext ytdlpExtract(context, link)
            }
            if (pid == "sextb" && link.startsWith("http")) {
                val slug = link.substringBefore('?').trimEnd('/').substringAfterLast('/')
                SextbProvider.registerPageUrl(slug, link)
            }
            val sd: StreamData? = runCatching {
                when (pid) {
                    "moviesmod", "mod" -> MoviesModProvider.getStreamData(link, context)
                    "dailymotion" -> DailymotionProvider.getStreamData(link, context)
                    "bilibili" -> BilibiliProvider.getStreamData(link, context)
                    "olamovies", "ola" -> OlaMoviesProvider.getStreamData(link, context)
                    "tencent", "vqq", "qq", "wetv" -> TencentProvider.getStreamData(link, context)
                    "archiveorg", "archive" -> ArchiveOrgProvider.getStreamData(link, context)
                    "sextb" -> SextbProvider.getStreamData(link, context)
                    "pornhub" -> PornhubProvider.getStreamData(link, context)
                    "eporner" -> EpornerProvider.getStreamData(link, context)
                    "xhamster" -> XHamsterProvider.getStreamData(link, context)
                    "spankbang" -> SpankBangProvider.getStreamData(link, context)
                    "beeg" -> BeegProvider.getStreamData(link, context)
                    else -> null
                }
            }.getOrNull()

            val options = sd?.toStreamOptions(labelOf(pid)).orEmpty()
            if (options.isNotEmpty()) options else ytdlpExtract(context, link)
        }

    private fun VideoItem.toSourceItem(providerId: String): SourceMediaItem {
        val pid = providerId.lowercase()
        val resolvedLink = when {
            id.startsWith("http://") || id.startsWith("https://") -> id
            pid == "sextb" && !uploaderUrl.isNullOrBlank() && uploaderUrl.startsWith("http") -> {
                SextbProvider.registerPageUrl(id, uploaderUrl)
                uploaderUrl
            }
            !uploaderUrl.isNullOrBlank() && uploaderUrl.startsWith("http") &&
                pid in setOf("moviesmod", "olamovies", "eporner", "pornhub", "xhamster", "spankbang", "beeg", "archiveorg") ->
                uploaderUrl
            else -> id
        }
        val safeThumb = thumbnailUrl?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
            when {
                raw.startsWith("//") -> "https:$raw"
                raw.startsWith("http://") -> "https://" + raw.removePrefix("http://")
                else -> raw
            }
        }
        return SourceMediaItem(
            id = "od:$pid:${resolvedLink.hashCode()}:${title.hashCode()}",
            provider = "ondevice:$pid",
            title = title,
            link = resolvedLink,
            image = safeThumb,
            subtitle = uploaderName.ifBlank { labelOf(pid) },
            type = "video",
        )
    }

    private fun StreamData.toStreamOptions(defaultServer: String): List<SourceStreamOption> {
        val out = mutableListOf<SourceStreamOption>()
        val desc = description?.takeIf { it.isNotBlank() }
        val views = viewCount.takeIf { it > 0L }?.let { "${app.oriel.util.Format.compact(it)} views" }
        val likes = likeCount.takeIf { it > 0L }?.let(app.oriel.util.Format::compact)
        val chName = channelName.takeIf { it.isNotBlank() }
        val chAvatar = channelAvatarUrl?.takeIf { it.startsWith("http") }
        val pubDate = uploadDate?.takeIf { it.isNotBlank() }
        // Prefer muxed streams first so external playback starts instantly without needing a second stream.
        availableStreamOptions.sortedByDescending { it.isMuxed }.forEach { opt ->
            val u = opt.videoUrl ?: opt.videoStream?.content ?: return@forEach
            val audio = opt.audioUrl ?: opt.audioStream?.content
            if (u.startsWith("http")) {
                out += SourceStreamOption(
                    server = opt.sourceName.ifBlank { defaultServer },
                    url = u,
                    quality = opt.qualityLabel.ifBlank { opt.format.ifBlank { "Auto" } },
                    isHls = ExternalStreams.looksLikeHls(u) || opt.format.contains("m3u8", true),
                    headers = opt.headers.ifEmpty { headers },
                    audioUrl = audio?.takeIf { !opt.isMuxed && it.startsWith("http") },
                    channelName = chName,
                    channelAvatar = chAvatar,
                    description = desc,
                    viewsText = views,
                    likesText = likes,
                    publishedText = pubDate,
                    tags = tags,
                )
            }
        }
        hlsUrl?.takeIf { it.startsWith("http") }?.let { u ->
            if (out.none { it.url == u }) {
                out += SourceStreamOption(
                    "$defaultServer (HLS)", u, "HLS", true, headers,
                    channelName = chName, channelAvatar = chAvatar, description = desc,
                    viewsText = views, likesText = likes, publishedText = pubDate, tags = tags,
                )
            }
        }
        progressiveStreams.forEach { s ->
            val u = s.content.orEmpty()
            if (u.startsWith("http") && out.none { it.url == u }) {
                out += SourceStreamOption(
                    defaultServer,
                    u,
                    s.resolution.orEmpty().ifBlank { "Auto" },
                    ExternalStreams.looksLikeHls(u),
                    headers,
                    channelName = chName, channelAvatar = chAvatar, description = desc,
                    viewsText = views, likesText = likes, publishedText = pubDate, tags = tags,
                )
            }
        }
        videoUrl.takeIf { it.startsWith("http") }?.let { u ->
            if (out.none { it.url == u }) {
                out += SourceStreamOption(
                    defaultServer, u, "Auto", ExternalStreams.looksLikeHls(u), headers,
                    channelName = chName, channelAvatar = chAvatar, description = desc,
                    viewsText = views, likesText = likes, publishedText = pubDate, tags = tags,
                )
            }
        }
        return out.distinctBy { it.url }
    }
}
