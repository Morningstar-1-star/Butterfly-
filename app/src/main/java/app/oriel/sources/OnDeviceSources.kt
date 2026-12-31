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
import com.example.extractor.XHamsterProvider
import com.example.model.StreamData
import com.example.model.VideoItem
import com.example.util.PreviewFrameResolver
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Bridge over Butterfly's curated native Kotlin extractors:
 * Normal (5): MoviesMod, Bilibili, Dailymotion, Archive.org, OlaMovies
 * 18+ (2 tabs): Mixed (aggregates existing Pornhub/Beeg/xHamster/Eporner feeds in parallel) + Sextb
 */
object OnDeviceSources {

    private val MIXED_IDS = listOf("pornhub", "beeg", "xhamster", "eporner")
    private const val STREAM_CACHE_TTL_MS = 5 * 60_000L
    private val streamCache = ConcurrentHashMap<String, Pair<Long, List<SourceStreamOption>>>()

    data class CatalogEntry(
        val id: String,
        val label: String,
        val adult: Boolean = false,
    )

    val CATALOG: List<CatalogEntry> = listOf(
        // Normal sources (5)
        CatalogEntry("moviesmod", "MoviesMod"),
        CatalogEntry("bilibili", "Bilibili"),
        CatalogEntry("dailymotion", "Dailymotion"),
        CatalogEntry("archiveorg", "Archive.org"),
        CatalogEntry("olamovies", "OlaMovies"),
        // Unified 18+ aggregator + Sextb
        CatalogEntry("mixed", "Mixed 18+", adult = true),
        CatalogEntry("sextb", "Sextb", adult = true),
    )

    fun labelOf(providerId: String): String {
        val clean = providerId.removePrefix("ondevice:").lowercase()
        return CATALOG.firstOrNull { it.id == clean }?.label ?: when (clean) {
            "pornhub" -> "Pornhub"
            "xhamster" -> "xHamster"
            "eporner" -> "Eporner"
            "beeg" -> "Beeg"
            else -> clean.replaceFirstChar { it.uppercase() }
        }
    }

    fun catalog(includeAdult: Boolean): List<CatalogEntry> =
        CATALOG.filter { includeAdult || !it.adult }

    suspend fun loadHome(context: Context, providerId: String, limit: Int = 40, page: Int = 1): List<SourceMediaItem> =
        withContext(Dispatchers.IO) {
            val clean = providerId.removePrefix("ondevice:").lowercase()
            if (clean == "mixed") {
                return@withContext loadMixed(limit, page) { id, per, p ->
                    MultiSourceProvider.getHome(context, id, limit = per, page = p)
                        .map { it.toSourceItem(id) }
                }
            }
            MultiSourceProvider.getHome(context, clean, limit = limit, page = page)
                .map { it.toSourceItem(clean) }
        }

    suspend fun search(context: Context, providerId: String, query: String, limit: Int = 40, page: Int = 1): List<SourceMediaItem> =
        withContext(Dispatchers.IO) {
            val clean = providerId.removePrefix("ondevice:").lowercase()
            if (clean == "mixed") {
                return@withContext loadMixed(limit, page) { id, per, p ->
                    MultiSourceProvider.search(context, id, query, limit = per, page = p)
                        .map { it.toSourceItem(id) }
                }
            }
            MultiSourceProvider.search(context, clean, query, limit = limit, page = page)
                .map { it.toSourceItem(clean) }
        }

    private suspend fun loadMixed(
        limit: Int,
        page: Int,
        fetcher: suspend (String, Int, Int) -> List<SourceMediaItem>,
    ): List<SourceMediaItem> = coroutineScope {
        val perSource = (limit / MIXED_IDS.size).coerceAtLeast(8)
        val buckets = MIXED_IDS.map { id ->
            async {
                withTimeoutOrNull(8_000L) {
                    runCatching { fetcher(id, perSource, page) }.getOrDefault(emptyList())
                }.orEmpty()
            }
        }.awaitAll()
        val max = buckets.maxOfOrNull { it.size } ?: 0
        buildList {
            for (i in 0 until max) {
                for (b in buckets) {
                    b.getOrNull(i)?.let(::add)
                    if (size >= limit) return@buildList
                }
            }
        }
    }

    suspend fun resolve(context: Context, providerRaw: String, link: String): List<SourceStreamOption> =
        withContext(Dispatchers.IO) {
            val pid = providerRaw.removePrefix("ondevice:").lowercase()
            val cacheKey = "$pid|$link"
            val now = System.currentTimeMillis()
            streamCache[cacheKey]?.let { (ts, cached) ->
                if (now - ts < STREAM_CACHE_TTL_MS && cached.isNotEmpty()) return@withContext cached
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
                    "archiveorg", "archive" -> ArchiveOrgProvider.getStreamData(link, context)
                    "sextb" -> SextbProvider.getStreamData(link, context)
                    "pornhub" -> PornhubProvider.getStreamData(link, context)
                    "eporner" -> EpornerProvider.getStreamData(link, context)
                    "xhamster" -> XHamsterProvider.getStreamData(link, context)
                    "beeg" -> BeegProvider.getStreamData(link, context)
                    else -> null
                }
            }.getOrNull()

            val options = sd?.toStreamOptions(labelOf(pid)).orEmpty()
            if (options.isNotEmpty()) streamCache[cacheKey] = now to options
            options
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
                pid in setOf("moviesmod", "olamovies", "eporner", "pornhub", "xhamster", "beeg", "archiveorg") ->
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

    private fun isTrailerStream(url: String, label: String): Boolean {
        val low = "$url $label".lowercase()
        return low.contains("trailer") || low.contains("preview") || low.contains("sample") || low.contains("/short/")
    }

    private fun StreamData.toStreamOptions(defaultServer: String): List<SourceStreamOption> {
        val out = mutableListOf<SourceStreamOption>()
        val desc = description?.takeIf { it.isNotBlank() }
        val views = viewCount.takeIf { it > 0L }?.let { "${app.oriel.util.Format.compact(it)} views" }
        val likes = likeCount.takeIf { it > 0L }?.let(app.oriel.util.Format::compact)
        val dislikes = dislikeCount.takeIf { it > 0L }?.let(app.oriel.util.Format::compact)
        val chName = channelName.takeIf { it.isNotBlank() }
        val chAvatar = channelAvatarUrl?.takeIf { it.startsWith("http") }
        val pubDate = uploadDate?.takeIf { it.isNotBlank() }
        val castNames = cast.map { it.name.trim() }.filter { it.isNotBlank() }.distinct()
        val thumbs = previewThumbnails.filter { it.startsWith("http") }.distinct().ifEmpty {
            val dummy = VideoItem(
                id = videoId,
                title = title,
                uploaderName = channelName,
                thumbnailUrl = thumbnailUrl,
                providerId = providerId,
            )
            PreviewFrameResolver.resolvePreviewFrames(dummy).filter { it.startsWith("http") }.distinct()
        }
        // Keep full-length main streams strictly ahead of any trailer/preview/sample clip,
        // and prefer HLS / higher quality over a short progressive trailer.
        availableStreamOptions.sortedWith(
            compareBy<com.example.model.PlayableStreamOption> { opt ->
                val u = opt.videoUrl ?: opt.videoStream?.content.orEmpty()
                if (isTrailerStream(u, "${opt.sourceName} ${opt.qualityLabel}")) 1 else 0
            }.thenByDescending { opt ->
                val u = opt.videoUrl ?: opt.videoStream?.content.orEmpty()
                ExternalStreams.looksLikeHls(u) || opt.format.contains("m3u8", true)
            }.thenByDescending { it.isMuxed }
        ).forEach { opt ->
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
                    cast = castNames,
                    dislikesText = dislikes,
                    previewThumbnails = thumbs,
                )
            }
        }
        hlsUrl?.takeIf { it.startsWith("http") }?.let { u ->
            if (out.none { it.url == u }) {
                out += SourceStreamOption(
                    "$defaultServer (HLS)", u, "HLS", true, headers,
                    channelName = chName, channelAvatar = chAvatar, description = desc,
                    viewsText = views, likesText = likes, publishedText = pubDate, tags = tags,
                    cast = castNames, dislikesText = dislikes, previewThumbnails = thumbs,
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
                    cast = castNames, dislikesText = dislikes, previewThumbnails = thumbs,
                )
            }
        }
        videoUrl.takeIf { it.startsWith("http") }?.let { u ->
            if (out.none { it.url == u }) {
                out += SourceStreamOption(
                    defaultServer, u, "Auto", ExternalStreams.looksLikeHls(u), headers,
                    channelName = chName, channelAvatar = chAvatar, description = desc,
                    viewsText = views, likesText = likes, publishedText = pubDate, tags = tags,
                    cast = castNames, dislikesText = dislikes, previewThumbnails = thumbs,
                )
            }
        }
        return out.distinctBy { it.url }
    }
}
