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
 * 18+ (2 tabs): 18+ (aggregates Pornhub/Beeg/xHamster/Eporner feeds in parallel) + Sextb
 */
object OnDeviceSources {

    private val MIXED_IDS = listOf("pornhub", "beeg", "xhamster", "eporner")
    private const val STREAM_CACHE_TTL_MS = 5 * 60_000L
    private const val SEXTB_STREAM_CACHE_TTL_MS = 30_000L
    private const val HOME_CACHE_TTL_MS = 5 * 60_000L
    private val streamCache = ConcurrentHashMap<String, Pair<Long, List<SourceStreamOption>>>()
    private val homeCache = ConcurrentHashMap<String, Pair<Long, List<SourceMediaItem>>>()

    private val LEADING_NOISE = Regex("""^\s*(?:paid|free|download)\s+""", RegexOption.IGNORE_CASE)
    private val LEADING_SEASON_BRACKET = Regex("""^\s*\[\s*season\s+(\d+(?:\s*[-–]\s*\d+)?)\s*]\s*""", RegexOption.IGNORE_CASE)
    private val RELEASE_CUT_REGEX = Regex(
        """\s*(?:\b(?:480p|720p|1080p|2160p|4k|uhd|bluray|bdrip|brrip|web[- ]?dl|webrip|hdrip|hdtv|amzn|nf|dsnp|jio|hdr10\+?|hdr|dv|x264|x265|hevc|h\.?264|h\.?265|10bit|8bit|aac|ddp|dd\+?|truehd|atmos|multi[- ]?audio|dual[- ]?audio|esubs?|msubs?|org\s+dsnp|predvd|camrip|hdcam|latest\s+update)\b).*$""",
        RegexOption.IGNORE_CASE,
    )
    private val SEASON_INLINE = Regex("""\b(?:season\s*(\d+)(?:\s*[-–]\s*(\d+))?|s(\d{1,2})\s*[-–]\s*s(\d{1,2})|s(\d{1,2}))\b""", RegexOption.IGNORE_CASE)
    private val SEXTB_BRACKET_TAGS = Regex(
        """\s*\[\s*(?:ltx|reducing\s+mosaic|mosaic\s+removed|uncensored(?:\s+leaked)?|decensored|hd|fhd|4k|1080p|720p|eng(?:lish)?\s+sub|sub|chinese\s+sub|cnsub|leak(?:ed)?)\s*]\s*""",
        RegexOption.IGNORE_CASE,
    )
    private val MULTISPACE = Regex("""\s{2,}""")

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
        CatalogEntry("mixed", "18+", adult = true),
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

    /** Formats noisy release titles into clean human-readable display titles while callers keep rawTitle internally. */
    fun cleanDisplayTitle(raw: String, providerId: String): String {
        val pid = providerId.removePrefix("ondevice:").lowercase()
        var text = raw.replace('\n', ' ').replace('\r', ' ').trim()
        if (text.isEmpty()) return text

        when (pid) {
            "olamovies", "ola", "moviesmod", "mod" -> {
                var seasonTag: String? = null
                LEADING_SEASON_BRACKET.find(text)?.let { m ->
                    val span = m.groupValues[1].replace(" ", "")
                    seasonTag = if ('-' in span || '–' in span) {
                        val parts = span.split('-', '–').map { it.padStart(2, '0') }
                        "S${parts[0]}-S${parts[1]}"
                    } else {
                        "S${span.padStart(2, '0')}"
                    }
                    text = text.removeRange(m.range)
                }
                text = LEADING_NOISE.replace(text, "").trim()
                val cut = RELEASE_CUT_REGEX.find(text)
                val head = if (cut != null && cut.range.first > 2) text.substring(0, cut.range.first) else text
                var cleaned = head
                if (seasonTag == null) {
                    SEASON_INLINE.find(cleaned)?.let { m ->
                        val g1 = m.groupValues[1]
                        val g2 = m.groupValues[2]
                        val g3 = m.groupValues[3]
                        val g4 = m.groupValues[4]
                        val g5 = m.groupValues[5]
                        seasonTag = when {
                            g1.isNotEmpty() && g2.isNotEmpty() -> "S${g1.padStart(2, '0')}-S${g2.padStart(2, '0')}"
                            g1.isNotEmpty() -> "S${g1.padStart(2, '0')}"
                            g3.isNotEmpty() && g4.isNotEmpty() -> "S${g3.padStart(2, '0')}-S${g4.padStart(2, '0')}"
                            g5.isNotEmpty() -> "S${g5.padStart(2, '0')}"
                            else -> null
                        }
                    }
                }
                cleaned = SEASON_INLINE.replace(cleaned, " ")
                cleaned = cleaned.trim(' ', '-', '+', '|', ':', '·', '[', ']')
                cleaned = MULTISPACE.replace(cleaned, " ")
                if (cleaned.length >= 2) {
                    text = if (!seasonTag.isNullOrBlank() && !cleaned.contains(seasonTag!!, ignoreCase = true)) {
                        "$cleaned · $seasonTag"
                    } else cleaned
                }
            }
            "sextb" -> {
                val stripped = SEXTB_BRACKET_TAGS.replace(text, " ")
                    .trim(' ', '-', '|', '·')
                val collapsed = MULTISPACE.replace(stripped, " ")
                if (collapsed.length >= 3) text = collapsed
            }
            else -> {
                text = MULTISPACE.replace(text, " ").trim()
            }
        }
        return text
    }

    fun catalog(includeAdult: Boolean): List<CatalogEntry> =
        CATALOG.filter { includeAdult || !it.adult }

    suspend fun loadHome(
        context: Context,
        providerId: String,
        limit: Int = 40,
        page: Int = 1,
        force: Boolean = false,
    ): List<SourceMediaItem> = withContext(Dispatchers.IO) {
        val clean = providerId.removePrefix("ondevice:").lowercase()
        val cacheKey = "$clean|$limit"
        val now = System.currentTimeMillis()
        if (page == 1 && !force) {
            homeCache[cacheKey]?.let { (ts, cached) ->
                if (now - ts < HOME_CACHE_TTL_MS && cached.isNotEmpty()) return@withContext cached
            }
        }
        val items = if (clean == "mixed") {
            loadMixed(limit, page) { id, per, p ->
                MultiSourceProvider.getHome(context, id, limit = per, page = p)
                    .map { it.toSourceItem(id) }
            }
        } else {
            MultiSourceProvider.getHome(context, clean, limit = limit, page = page)
                .map { it.toSourceItem(clean) }
        }
        if (page == 1 && items.isNotEmpty()) homeCache[cacheKey] = now to items
        items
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
                withTimeoutOrNull(7_000L) {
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
            val cacheTtl = if (pid == "sextb") SEXTB_STREAM_CACHE_TTL_MS else STREAM_CACHE_TTL_MS
            streamCache[cacheKey]?.let { (ts, cached) ->
                if (now - ts < cacheTtl && cached.isNotEmpty()) return@withContext cached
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

            val rawOptions = sd?.toStreamOptions(labelOf(pid)).orEmpty()
            // Probe even a single Sextb source: a lone preview must not become the primary movie.
            val options = if (pid == "sextb" && rawOptions.isNotEmpty()) {
                prioritizeFullLengthStreams(rawOptions, sd?.durationSeconds?.takeIf { it > 0L })
            } else rawOptions
            if (options.isNotEmpty()) streamCache[cacheKey] = now to options
            options
        }

    internal fun shouldAddVideoUrlFallback(providerId: String?, videoUrl: String): Boolean {
        if (providerId.equals("sextb", ignoreCase = true)) return false
        val host = runCatching { java.net.URI(videoUrl).host?.lowercase().orEmpty() }.getOrDefault("")
        return host != "sextb.net" && !host.endsWith(".sextb.net")
    }

    internal fun isLikelyFullLength(expectedDurationSec: Long?, streamDurationSec: Int?): Boolean {
        // -1 is reserved by the playlist probe for a confirmed non-HLS/HTTP-error response.
        if (streamDurationSec == -1) return false
        if (expectedDurationSec == null || expectedDurationSec < 20 * 60L || streamDurationSec == null || streamDurationSec <= 0) return true
        // Allow generous upstream variance while excluding obvious 1–3 minute preview clips.
        return streamDurationSec >= (expectedDurationSec * 0.55).toInt()
    }

    internal data class HlsProbeInfo(
        val durationSec: Int? = null,
        val qualityLabel: String? = null,
        val bestVariantUrl: String? = null,
    )

    internal fun qualityLabelFromHeight(height: Int): String = when {
        height >= 2000 -> "4K"
        height >= 1350 -> "1440p"
        height >= 1000 -> "1080p"
        height >= 680 -> "720p"
        height >= 440 -> "480p"
        height >= 320 -> "360p"
        height > 0 -> "${height}p"
        else -> "Auto"
    }

    internal fun parseMasterPlaylistInfo(body: String, baseUrl: String): HlsProbeInfo {
        val lines = body.lineSequence().toList()
        var bestHeight = -1
        var bestBw = -1L
        var bestUrl: String? = null
        for (i in lines.indices) {
            val line = lines[i].trim()
            if (!line.startsWith("#EXT-X-STREAM-INF:")) continue
            val uriLine = lines.drop(i + 1).map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
            val height = Regex("""RESOLUTION\s*=\s*\d+x(\d+)""", RegexOption.IGNORE_CASE)
                .find(line)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val bw = Regex("""BANDWIDTH\s*=\s*(\d+)""", RegexOption.IGNORE_CASE)
                .find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            if (height > bestHeight || (height == bestHeight && bw > bestBw)) {
                bestHeight = height
                bestBw = bw
                bestUrl = runCatching {
                    if (uriLine.startsWith("http")) uriLine else java.net.URI(baseUrl).resolve(uriLine).toString()
                }.getOrNull()
            }
        }
        val quality = if (bestHeight > 0) qualityLabelFromHeight(bestHeight) else null
        return HlsProbeInfo(qualityLabel = quality, bestVariantUrl = bestUrl)
    }

    private suspend fun prioritizeFullLengthStreams(
        options: List<SourceStreamOption>,
        expectedDurationSec: Long?,
    ): List<SourceStreamOption> = coroutineScope {
            val probed = options.mapIndexed { idx, opt ->
            async {
                val info = if (idx < 6 && opt.isHls) {
                    withTimeoutOrNull(2_200L) { probeHlsInfo(opt.url, opt.headers) }
                } else null
                val nextQuality = if (opt.quality.equals("Auto", ignoreCase = true) && !info?.qualityLabel.isNullOrBlank()) {
                    info!!.qualityLabel!!
                } else opt.quality
                opt.copy(
                    durationSec = info?.durationSec ?: opt.durationSec,
                    quality = nextQuality,
                )
            }
        }.awaitAll()
        probed.filter { isLikelyFullLength(expectedDurationSec, it.durationSec) }
            .sortedWith(
                compareBy<SourceStreamOption> { opt ->
                    val low = "${opt.url} ${opt.server} ${opt.quality}".lowercase()
                    val isShortClip = opt.durationSec != null && opt.durationSec in 1..300
                    when {
                        low.contains("trailer") || low.contains("preview") || low.contains("sample") -> 2
                        isShortClip -> 1
                        else -> 0
                    }
                }.thenByDescending { it.durationSec ?: 0 }
                    .thenBy { opt -> if (opt.server.contains("f4", ignoreCase = true)) 1 else 0 }
                    .thenByDescending { it.isHls }
            )
    }

    private fun probeHlsInfo(url: String, headers: Map<String, String>): HlsProbeInfo? = runCatching {
        val client = com.example.util.NetworkManager.scraperClient
        fun fetch(target: String): String? {
            val req = okhttp3.Request.Builder().url(target).apply {
                headers.forEach { (k, v) -> if (!k.equals("X-Butterfly-Tls-Mode", ignoreCase = true)) header(k, v) }
            }.build()
            val call = client.newCall(req)
            call.timeout().timeout(3, java.util.concurrent.TimeUnit.SECONDS)
            return call.execute().use { resp ->
                if (!resp.isSuccessful) return@use "__INVALID_HLS_HTTP__"
                resp.body?.string()
            }
        }

        var body = fetch(url) ?: return null // Network failure: keep as unknown, don't discard.
        if (!body.trimStart().startsWith("#EXTM3U")) return HlsProbeInfo(durationSec = -1) // HTTP 200 HTML/error page.
        var qualityLabel: String? = null
        if (body.contains("#EXT-X-STREAM-INF")) {
            val master = parseMasterPlaylistInfo(body, url)
            qualityLabel = master.qualityLabel
            val childUrl = master.bestVariantUrl ?: return HlsProbeInfo(qualityLabel = qualityLabel)
            body = fetch(childUrl) ?: return HlsProbeInfo(qualityLabel = qualityLabel)
            if (!body.trimStart().startsWith("#EXTM3U")) return HlsProbeInfo(durationSec = -1, qualityLabel = qualityLabel)
        }

        // A live/rolling playlist describes only its current window, not the feature's full runtime.
        // Leave its duration unknown so it cannot be mistaken for a short trailer.
        if (!body.contains("#EXT-X-ENDLIST")) return HlsProbeInfo(qualityLabel = qualityLabel)

        var total = 0.0
        for (line in body.lineSequence()) {
            if (line.startsWith("#EXTINF:")) {
                val sec = line.removePrefix("#EXTINF:").substringBefore(',').trim().toDoubleOrNull()
                if (sec != null && sec > 0.0) total += sec
            }
        }
        HlsProbeInfo(
            durationSec = total.toInt().takeIf { it > 0 },
            qualityLabel = qualityLabel,
        )
    }.getOrNull()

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
        val cleanTitle = cleanDisplayTitle(title, pid)
        val safePreviewThumbs = previewThumbnails
            .map { it.trim() }
            .filter { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("//") }
            .map { if (it.startsWith("//")) "https:$it" else it }
            .distinct()
        val safePreviewClip = previewClipUrl?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        return SourceMediaItem(
            id = "od:$pid:${resolvedLink.hashCode()}:${title.hashCode()}",
            provider = "ondevice:$pid",
            title = cleanTitle,
            link = resolvedLink,
            image = safeThumb,
            subtitle = uploaderName.ifBlank { labelOf(pid) },
            type = "video",
            rawTitle = title,
            previewThumbnails = safePreviewThumbs,
            previewClipUrl = safePreviewClip,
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
        val heatPoints = heatmap?.points?.filter { it.isFinite() }?.map { it.coerceIn(0f, 1f) }.orEmpty()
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
        // preferring HLS and muxed streams over short progressive previews.
        availableStreamOptions.sortedWith(
            compareBy<com.example.model.PlayableStreamOption> { opt ->
                val u = opt.videoUrl ?: opt.videoStream?.content.orEmpty()
                if (isTrailerStream(u, "${opt.sourceName} ${opt.qualityLabel}")) 1 else 0
            }.thenByDescending { opt ->
                val u = opt.videoUrl ?: opt.videoStream?.content.orEmpty()
                ExternalStreams.looksLikeHls(u) || opt.format.contains("m3u8", true)
            }.thenByDescending { opt ->
                when {
                    opt.qualityLabel.contains("1080") -> 4
                    opt.qualityLabel.contains("720") -> 3
                    opt.qualityLabel.contains("480") -> 2
                    opt.qualityLabel.contains("2160") || opt.qualityLabel.contains("4k", true) -> 3
                    else -> 1
                }
            }.thenByDescending { opt ->
                val srv = opt.sourceName.lowercase()
                fun hasToken(token: String) = Regex("(?:^|[^a-z])$token(?:$|[^a-z])").containsMatchIn(srv)
                when {
                    listOf("st", "stb", "stbturbo", "streamtape", "streamtb").any { hasToken(it) } -> 3
                    listOf("sw", "streamwish", "wish", "vidhide", "streamhg", "audinifer").any { hasToken(it) } -> 3
                    listOf("dd", "dood", "doodstream", "fl", "flaswish", "filelions").any { hasToken(it) } -> 2
                    hasToken("f4") || Regex("(?:^|[^a-z])f4(?:hd|sd|cam|\\d+)(?:$|[^a-z])").containsMatchIn(srv) -> 0
                    else -> 1
                }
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
                    heatmap = heatPoints,
                )
            }
        }
        hlsUrl?.takeIf { it.startsWith("http") }?.let { u ->
            if (out.none { it.url == u }) {
                out += SourceStreamOption(
                    "$defaultServer (HLS)", u, "HLS", true, headers,
                    channelName = chName, channelAvatar = chAvatar, description = desc,
                    viewsText = views, likesText = likes, publishedText = pubDate, tags = tags,
                    cast = castNames, dislikesText = dislikes, previewThumbnails = thumbs, heatmap = heatPoints,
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
                    cast = castNames, dislikesText = dislikes, previewThumbnails = thumbs, heatmap = heatPoints,
                )
            }
        }
        // Sextb's StreamData.videoUrl is the watch-page URL, not a media URL.
        // Exposing it as an "Auto" stream makes Media3 try to play HTML and fail at 0:00.
        if (shouldAddVideoUrlFallback(providerId, videoUrl)) {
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
        }
        return out.distinctBy { it.url }
    }
}
