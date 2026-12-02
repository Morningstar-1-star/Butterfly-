package com.example.extractor

import android.content.Context
import android.util.Log
import com.example.extractor.supjav.JavEnglishTitleHelper
import com.example.extractor.supjav.SupJavEmbedResolvers
import com.example.model.PlayableStreamOption
import com.example.model.ProviderType
import com.example.model.StreamData
import com.example.model.VideoItem
import com.example.model.parseDurationToSeconds
import com.example.util.StreamCategorizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * High-performance extractor & aggregator for JAV providers:
 * - SupJav
 * - Sextb
 * - 123AV / JAVPlayer
 */
object JavVideoExtractor {
    private const val TAG = "JavVideoExtractor"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    val AV123_MIRRORS = listOf(
        "https://123av.com",
        "https://123av.ws",
        "https://123av.me"
    )

    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private val streamCache = ConcurrentHashMap<String, Pair<Long, StreamData>>()

    private val httpClient by lazy {
        com.example.util.NetworkManager.scraperClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                val orig = chain.request()
                val b = orig.newBuilder()
                if (orig.header("User-Agent") == null) b.header("User-Agent", USER_AGENT)
                if (orig.header("Accept") == null) b.header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8")
                if (orig.header("Accept-Language") == null) b.header("Accept-Language", "en-US,en;q=0.9,ja;q=0.8")
                chain.proceed(b.build())
            }
            .build()
    }

    suspend fun getHome(providerId: String, limit: Int = 20, page: Int = 1, context: Context? = null): List<VideoItem> = withContext(Dispatchers.IO) {
        val pid = providerId.lowercase().trim()
        when (pid) {
            "supjav" -> {
                val list = SupJavProvider.getHome(limit, page, context)
                if (list.isNotEmpty()) list else get123AvHome(limit, page)
            }
            "123av", "javplayer" -> {
                val list = get123AvHome(limit, page)
                if (list.isNotEmpty()) list else getAllJavHome(limit, page, context)
            }
            "jav_all", "all_jav" -> getAllJavHome(limit, page, context)
            else -> getAllJavHome(limit, page, context)
        }
    }

    suspend fun search(providerId: String, query: String, limit: Int = 20, page: Int = 1, context: Context? = null): List<VideoItem> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return@withContext getHome(providerId, limit, page, context)
        val pid = providerId.lowercase().trim()

        when (pid) {
            "supjav" -> {
                val res = SupJavProvider.search(cleanQuery, limit, page, context)
                if (res.isNotEmpty()) res else searchAllJav(cleanQuery, limit, page, context)
            }
            "123av", "javplayer" -> {
                val res = search123Av(cleanQuery, limit, page)
                if (res.isNotEmpty()) res else searchAllJav(cleanQuery, limit, page, context)
            }
            "jav_all", "all_jav" -> searchAllJav(cleanQuery, limit, page, context)
            else -> searchAllJav(cleanQuery, limit, page, context)
        }
    }

    // ----------------------------------------------------
    // 123AV Extractor (multi-mirror + modern selectors)
    // ----------------------------------------------------
    fun get123AvHome(limit: Int, page: Int): List<VideoItem> {
        for (mirror in AV123_MIRRORS) {
            val urls = listOf(
                if (page <= 1) "$mirror/en/new-release" else "$mirror/en/new-release?page=$page",
                if (page <= 1) "$mirror/en" else "$mirror/en/new?page=$page",
                if (page <= 1) "$mirror/en/trending" else "$mirror/en/trending?page=$page"
            )
            for (u in urls) {
                val list = parse123AvPage(u, mirror, limit)
                if (list.isNotEmpty()) return list
            }
        }
        return emptyList()
    }

    fun search123Av(query: String, limit: Int, page: Int): List<VideoItem> {
        val encoded = try { URLEncoder.encode(query, "UTF-8") } catch (_: Exception) { query }
        for (mirror in AV123_MIRRORS) {
            val url = if (page <= 1) {
                "$mirror/en/search?keyword=$encoded"
            } else {
                "$mirror/en/search?keyword=$encoded&page=$page"
            }
            val list = parse123AvPage(url, mirror, limit)
            if (list.isNotEmpty()) return list
        }
        return emptyList()
    }

    private fun normalize123AvThumb(raw: String?, baseMirror: String): String? {
        val t = raw?.trim() ?: return null
        if (t.isBlank()) return null
        val lower = t.lowercase()
        if (lower.startsWith("data:") || lower.endsWith(".svg") || lower.contains("placeholder") || lower.contains("blank.gif") || lower.contains("loading")) {
            return null
        }
        return when {
            t.startsWith("//") -> "https:$t"
            t.startsWith("/") -> "$baseMirror$t"
            t.startsWith("http://", ignoreCase = true) -> "https://" + t.substring(7)
            else -> t
        }
    }

    private fun parse123AvPage(url: String, baseMirror: String, limit: Int): List<VideoItem> {
        val items = mutableListOf<VideoItem>()
        val seenIds = mutableSetOf<String>()
        try {
            val req = Request.Builder()
                .url(url)
                .header("Referer", "$baseMirror/en")
                .build()
            val html = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                resp.body?.string()
            } ?: return emptyList()
            val doc = Jsoup.parse(html, baseMirror)
            val cards = doc.select(".box-item, .card, article, .video-card, .thumb-block, .item")

            for (card in cards) {
                if (items.size >= limit) break
                val linkEl = card.select("a.card__link, a.card__cover, .thumb a[href*='/v/'], .detail a[href*='/v/'], a[href*='/en/v/'], a[href*='/v/'], a[href*='/dm']").firstOrNull()
                    ?: continue
                val href = linkEl.attr("href").trim()
                if (href.isBlank()) continue

                val codeMatch = Regex("/(?:[a-z]{2}/)?(?:dm\\d+/)?v/([^/?#]+)").find(href)
                val rawId = codeMatch?.groupValues?.get(1)?.trim() ?: href.substringAfterLast("/").substringBefore("?")
                if (rawId.isBlank() || !seenIds.add(rawId)) continue

                val rawTitle = card.select(".detail a, .card__title, .title, h3, h4").text().trim().ifBlank {
                    linkEl.attr("title").trim().ifBlank {
                        card.selectFirst("img")?.attr("alt")?.trim().orEmpty().ifBlank { rawId.uppercase() }
                    }
                }

                val title = JavEnglishTitleHelper.toEnglishTitle(rawTitle, rawId)
                if (title.isBlank()) continue
                val code = JavEnglishTitleHelper.extractJavCode(title).ifBlank { rawId.uppercase() }

                val imgEl = card.select("img.card__img, .thumb img, img").firstOrNull()
                val thumb = listOf("data-src", "data-original", "data-lazy-src", "src")
                    .firstNotNullOfOrNull { normalize123AvThumb(imgEl?.attr(it), baseMirror) }
                    ?: continue

                val durText = card.select(".duration, .card__dur, span.badge, .time").text().trim()
                val durationSec = parseDurationToSeconds(durText)

                val viewsText = card.select(".card__views, .views").text().trim()
                val views = parseViewsCount(viewsText)

                items.add(
                    VideoItem(
                        id = "123av_$rawId",
                        title = title,
                        uploaderName = if (code.isNotBlank()) "123AV • $code" else "123AV Studio",
                        uploaderUrl = if (href.startsWith("http")) href else "$baseMirror/${href.removePrefix("/")}",
                        thumbnailUrl = thumb,
                        durationSeconds = durationSec,
                        viewCount = views,
                        providerId = "123av",
                        description = "$title • Code: $code"
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "123AV parsing error for $url: ${e.message}")
        }
        return items
    }

    // ----------------------------------------------------
    // Aggregator (All JAV Sources)
    // ----------------------------------------------------
    suspend fun getAllJavHome(limit: Int, page: Int, context: Context?): List<VideoItem> = coroutineScope {
        val d0 = async { SupJavProvider.getHome(limit, page, context) }
        val d1 = async { SextbProvider.getHome(limit, page, context) }
        val d2 = async { get123AvHome(limit, page) }

        val res0 = try { d0.await() } catch (_: Exception) { emptyList() }
        val res1 = try { d1.await() } catch (_: Exception) { emptyList() }
        val res2 = try { d2.await() } catch (_: Exception) { emptyList() }

        val combined = mutableListOf<VideoItem>()
        val maxLen = maxOf(res0.size, res1.size, res2.size)
        for (i in 0 until maxLen) {
            if (i < res0.size) combined.add(res0[i])
            if (i < res1.size) combined.add(res1[i])
            if (i < res2.size) combined.add(res2[i])
        }

        combined.distinctBy { it.id }.take(limit)
    }

    suspend fun searchAllJav(query: String, limit: Int, page: Int, context: Context?): List<VideoItem> = coroutineScope {
        val d0 = async { SupJavProvider.search(query, limit, page, context) }
        val d1 = async { SextbProvider.search(query, limit, page, context) }
        val d2 = async { search123Av(query, limit, page) }

        val res0 = try { d0.await() } catch (_: Exception) { emptyList() }
        val res1 = try { d1.await() } catch (_: Exception) { emptyList() }
        val res2 = try { d2.await() } catch (_: Exception) { emptyList() }

        val combined = (res0 + res1 + res2).distinctBy { it.id }
        if (combined.isNotEmpty()) combined.take(limit) else emptyList()
    }

    private fun parseViewsCount(raw: String): Long {
        if (raw.isBlank()) return 0L
        val clean = raw.lowercase().replace(",", "").trim()
        return try {
            when {
                clean.endsWith("m") -> (clean.removeSuffix("m").toDouble() * 1_000_000).toLong()
                clean.endsWith("k") -> (clean.removeSuffix("k").toDouble() * 1_000).toLong()
                else -> clean.filter { it.isDigit() }.toLongOrNull() ?: 0L
            }
        } catch (_: Exception) {
            0L
        }
    }

    /**
     * Resolves 123AV streams using all known mechanisms:
     * 1. Modern AJAX v-scope="Movie({id:...})" -> /en/ajax/v/$id/videos -> /en/ajax/server/$sid -> embed/HLS
     * 2. Legacy javplayer.cc/e/$id -> javplayer.cc/stream?id=$id
     * 3. Embedded iframes (StreamWish, VOE, Dood, StreamTape, TVLogy) + direct .m3u8 regex
     */
    suspend fun resolve123AvOptionsFromHtml(
        html: String,
        baseMirror: String,
        pageUrl: String
    ): List<PlayableStreamOption> = withContext(Dispatchers.IO) {
        val options = mutableListOf<PlayableStreamOption>()
        val seenUrls = mutableSetOf<String>()

        fun addOpt(url: String, label: String, headers: Map<String, String>, sourceName: String) {
            val cleanUrl = url.replace("\\/", "/").replace("&amp;", "&").trim()
            if (!cleanUrl.startsWith("http") || !seenUrls.add(cleanUrl)) return
            val isHls = cleanUrl.contains(".m3u8", ignoreCase = true)
            options.add(
                PlayableStreamOption(
                    qualityLabel = label,
                    format = if (isHls) "m3u8" else "mp4",
                    isMuxed = true,
                    videoUrl = cleanUrl,
                    audioUrl = null,
                    providerType = ProviderType.DIRECT,
                    headers = headers,
                    sourceName = sourceName,
                    qualityCategory = StreamCategorizer.detectQualityFromText(label, false, false)
                )
            )
        }

        // A. Modern 123AV AJAX Movie({id: ...}) API
        val movieIdMatch = Regex("""Movie\s*\(\s*\{\s*[^}]*?\bid\s*:\s*(\d+)""").find(html)
            ?: Regex("""data-id=["'](\d{3,10})["']""").find(html)
        val movieId = movieIdMatch?.groupValues?.get(1)
        if (!movieId.isNullOrBlank()) {
            try {
                val ajaxUrl = "$baseMirror/en/ajax/v/$movieId/videos"
                val ajaxReq = Request.Builder()
                    .url(ajaxUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Referer", pageUrl)
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Accept", "application/json, text/javascript, */*; q=0.01")
                    .build()
                val ajaxBody = httpClient.newCall(ajaxReq).execute().use { r ->
                    if (r.isSuccessful) r.body?.string() else null
                }
                if (!ajaxBody.isNullOrBlank() && ajaxBody.trim().startsWith("{")) {
                    val root = JSONObject(ajaxBody)
                    val resultObj = root.optJSONObject("result")
                    val directStream = resultObj?.optString("stream", "")?.trim()
                    if (!directStream.isNullOrBlank() && directStream.startsWith("http")) {
                        addOpt(
                            directStream,
                            "1080p FHD • 123AV HLS",
                            mapOf("User-Agent" to USER_AGENT, "Referer" to "$baseMirror/"),
                            "123AV CDN"
                        )
                    }

                    val watchArr = resultObj?.optJSONArray("watch")
                    if (watchArr != null && watchArr.length() > 0) {
                        val serverIds = mutableListOf<Pair<String, String>>()
                        for (i in 0 until minOf(watchArr.length(), 4)) {
                            val srv = watchArr.optJSONObject(i) ?: continue
                            val sid = srv.opt("id")?.toString()?.trim().orEmpty()
                            val sname = srv.optString("name", "Server ${i + 1}")
                            if (sid.isNotBlank()) serverIds.add(sid to sname)
                        }

                        // Resolve server embed URLs in parallel
                        coroutineScope {
                            serverIds.map { (sid, sname) ->
                                async(Dispatchers.IO) {
                                    withTimeoutOrNull(5500L) {
                                        try {
                                            val srvReq = Request.Builder()
                                                .url("$baseMirror/en/ajax/server/$sid")
                                                .header("User-Agent", USER_AGENT)
                                                .header("Referer", pageUrl)
                                                .header("X-Requested-With", "XMLHttpRequest")
                                                .header("Accept", "application/json")
                                                .build()
                                            val srvBody = httpClient.newCall(srvReq).execute().use { r ->
                                                if (r.isSuccessful) r.body?.string() else null
                                            } ?: return@withTimeoutOrNull emptyList()
                                            val srvJson = JSONObject(srvBody)
                                            val embedUrl = srvJson.optJSONObject("result")?.optString("url", "")?.trim()
                                                ?: srvJson.optString("url", "").trim()
                                            if (embedUrl.startsWith("http")) {
                                                resolveEmbedOrJavplayer(embedUrl, pageUrl, sname)
                                            } else emptyList()
                                        } catch (_: Exception) {
                                            emptyList()
                                        }
                                    } ?: emptyList()
                                }
                            }.awaitAll().flatten()
                        }.forEach { opt ->
                            opt.videoUrl?.let { u ->
                                addOpt(u, opt.qualityLabel, opt.headers, opt.sourceName ?: "123AV")
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "123AV AJAX extraction note: ${e.message}")
            }
        }

        // B. Direct javplayer.cc embed in page HTML
        if (options.isEmpty()) {
            val embedMatch = Regex("""javplayer\.cc[\\/]+e[\\/]+([a-zA-Z0-9_-]+)""").find(html)
                ?: Regex("""https?://javplayer\.cc/e/([a-zA-Z0-9_-]+)""").find(html)
            val embedId = embedMatch?.groupValues?.get(1)
            if (!embedId.isNullOrBlank()) {
                resolveJavplayerId(embedId).forEach { opt ->
                    opt.videoUrl?.let { u -> addOpt(u, opt.qualityLabel, opt.headers, opt.sourceName ?: "123AV / JAVPlayer") }
                }
            }
        }

        // C. Generic iframes or direct .m3u8 URLs in page HTML
        if (options.isEmpty()) {
            val doc = Jsoup.parse(html, baseMirror)
            val iframes = doc.select("iframe[src], iframe[data-src]")
                .mapNotNull { it.attr("src").ifBlank { it.attr("data-src") }.trim().takeIf { s -> s.startsWith("http") } }
                .distinct()
                .take(3)
            if (iframes.isNotEmpty()) {
                coroutineScope {
                    iframes.map { iframeUrl ->
                        async(Dispatchers.IO) {
                            withTimeoutOrNull(5000L) { resolveEmbedOrJavplayer(iframeUrl, pageUrl, "123AV Embed") } ?: emptyList()
                        }
                    }.awaitAll().flatten()
                }.forEach { opt ->
                    opt.videoUrl?.let { u -> addOpt(u, opt.qualityLabel, opt.headers, opt.sourceName ?: "123AV") }
                }
            }
        }

        if (options.isEmpty()) {
            val m3u8Matcher = Regex("""https?:[\\/]+[^\s"'<>]+\.m3u8[^\s"'<>]*""", RegexOption.IGNORE_CASE).findAll(html)
            for (m in m3u8Matcher) {
                val u = m.value.replace("\\/", "/")
                addOpt(
                    u,
                    "1080p FHD • 123AV Direct",
                    mapOf("User-Agent" to USER_AGENT, "Referer" to "$baseMirror/"),
                    "123AV Direct"
                )
            }
        }

        options
    }

    private suspend fun resolveEmbedOrJavplayer(embedUrl: String, pageUrl: String, serverName: String): List<PlayableStreamOption> {
        val jpMatch = Regex("""javplayer\.cc/e/([a-zA-Z0-9_-]+)""", RegexOption.IGNORE_CASE).find(embedUrl)
        if (jpMatch != null) {
            return resolveJavplayerId(jpMatch.groupValues[1])
        }
        val resolved = SupJavEmbedResolvers.resolveEmbed(embedUrl, pageUrl)
        return resolved.map { src ->
            PlayableStreamOption(
                qualityLabel = src.quality.ifBlank { "1080p FHD • $serverName" },
                format = if (src.isHls || src.url.contains(".m3u8", true)) "m3u8" else "mp4",
                isMuxed = true,
                videoUrl = src.url,
                providerType = ProviderType.DIRECT,
                headers = src.headers,
                sourceName = "123AV ($serverName)",
                qualityCategory = StreamCategorizer.detectQualityFromText(src.quality, false, false)
            )
        }
    }

    private fun resolveJavplayerId(embedId: String): List<PlayableStreamOption> {
        return try {
            val streamApiUrl = "https://javplayer.cc/stream?id=$embedId"
            val apiReq = Request.Builder()
                .url(streamApiUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://javplayer.cc/e/$embedId")
                .header("Origin", "https://javplayer.cc")
                .build()

            val apiBody = httpClient.newCall(apiReq).execute().use { apiResp ->
                if (apiResp.isSuccessful) apiResp.body?.string() ?: "" else ""
            }
            if (apiBody.isBlank()) return emptyList()
            val apiJson = JSONObject(apiBody)
            if (apiJson.optString("status") == "ok") {
                val m3u8 = apiJson.optJSONObject("media")?.optString("stream")
                if (!m3u8.isNullOrBlank()) {
                    val headers = mapOf(
                        "Referer" to "https://javplayer.cc/",
                        "User-Agent" to USER_AGENT
                    )
                    return listOf(
                        PlayableStreamOption(
                            qualityLabel = "1080p FHD • JAVPlayer CDN",
                            format = "m3u8",
                            isMuxed = true,
                            videoUrl = m3u8,
                            audioUrl = null,
                            providerType = ProviderType.DIRECT,
                            headers = headers,
                            sourceName = "123AV / JAVPlayer",
                            qualityCategory = StreamCategorizer.detectQualityFromText("1080p", false, false)
                        )
                    )
                }
            }
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Directly resolves stream URLs for SupJav, 123AV, and Sextb videos.
     */
    suspend fun extractStream(videoIdOrUrl: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val lower = videoIdOrUrl.lowercase()

        // 0. SupJav Stream Extraction
        if (lower.startsWith("supjav_") || lower.startsWith("supjav:") || lower.contains("supjav.com") || lower.contains("supjav.mom") || lower.contains("supjav.tv") || lower.contains("tvlogy")) {
            val sjStream = SupJavProvider.getStreamData(videoIdOrUrl, context)
            if (sjStream != null && sjStream.availableStreamOptions.isNotEmpty()) return@withContext sjStream
        }

        // 1. Sextb Stream Extraction
        if (lower.startsWith("sextb_") || lower.startsWith("sextb:") || lower.contains("sextb.net")) {
            val sexStream = SextbProvider.getStreamData(videoIdOrUrl, context)
            if (sexStream != null && sexStream.availableStreamOptions.isNotEmpty()) return@withContext sexStream
        }

        // 2. 123AV Direct Stream Extraction (multi-mirror + AJAX + JAVPlayer)
        if (lower.startsWith("123av_") || lower.contains("123av.") || lower.contains("javplayer.cc")) {
            val slug = videoIdOrUrl.removePrefix("123av_")
                .substringAfter("/v/")
                .substringBefore("?")
                .trim('/')

            val cached = streamCache[slug]
            if (cached != null && System.currentTimeMillis() - cached.first < CACHE_TTL_MS) {
                return@withContext cached.second
            }

            for (mirror in AV123_MIRRORS) {
                try {
                    val targetUrl = if (videoIdOrUrl.startsWith("http") && videoIdOrUrl.contains(mirror.substringAfter("://"))) {
                        videoIdOrUrl
                    } else {
                        "$mirror/en/v/$slug"
                    }

                    val req = Request.Builder()
                        .url(targetUrl)
                        .header("User-Agent", USER_AGENT)
                        .header("Referer", "$mirror/en")
                        .build()

                    val html = httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) resp.body?.string() ?: "" else ""
                    }
                    if (html.isBlank()) continue

                    val doc = Jsoup.parse(html, mirror)
                    val rawTitle = doc.select("h1, .watch__title, .vdetail__title, title").firstOrNull()?.text()?.trim()
                        ?: "[$slug] 123AV JAV Stream"
                    val title = JavEnglishTitleHelper.toEnglishTitle(rawTitle, slug)
                    val rawThumb = doc.select("meta[property=og:image]").attr("content").trim()
                        .ifBlank { doc.select("video").attr("poster").trim() }
                    val scrapedThumb = normalize123AvThumb(rawThumb, mirror)

                    val options = resolve123AvOptionsFromHtml(html, mirror, targetUrl)
                    if (options.isNotEmpty()) {
                        val best = options.first()
                        val data = StreamData(
                            videoId = videoIdOrUrl,
                            videoUrl = best.videoUrl ?: "",
                            hlsUrl = options.firstOrNull { it.format == "m3u8" }?.videoUrl,
                            thumbnailUrl = scrapedThumb,
                            title = title,
                            channelName = "123AV",
                            channelAvatarUrl = null,
                            description = "123AV Direct Stream • Code: ${slug.uppercase()}",
                            availableStreamOptions = options,
                            selectedStreamOption = best,
                            providerId = "123av",
                            providerType = ProviderType.DIRECT,
                            headers = best.headers
                        )
                        streamCache[slug] = System.currentTimeMillis() to data
                        return@withContext data
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Direct 123av extract failed on $mirror for $videoIdOrUrl: ${e.message}")
                }
            }

            // Cross-JAV code fallback (Sextb) if 123AV mirrors failed
            val code = JavEnglishTitleHelper.extractJavCode(slug)
            if (code.isNotBlank()) {
                val fallbackOpts = resolveStreamsForCode(code)
                if (fallbackOpts.isNotEmpty()) {
                    val best = fallbackOpts.first()
                    return@withContext StreamData(
                        videoId = videoIdOrUrl,
                        videoUrl = best.videoUrl ?: "",
                        hlsUrl = fallbackOpts.firstOrNull { it.format == "m3u8" }?.videoUrl,
                        title = "[$code] JAV Stream",
                        channelName = "123AV",
                        description = "Direct Stream • Code: $code",
                        availableStreamOptions = fallbackOpts,
                        selectedStreamOption = best,
                        providerId = "123av",
                        providerType = ProviderType.DIRECT,
                        headers = best.headers
                    )
                }
            }
        }

        null
    }

    /**
     * Cross-provider JAV code stream resolver (used as fast recovery fallback by SupJav & 123AV).
     */
    suspend fun resolveStreamsForCode(code: String): List<PlayableStreamOption> = withContext(Dispatchers.IO) {
        val cleanCode = code.trim().uppercase()
        if (cleanCode.isBlank()) return@withContext emptyList()
        coroutineScope {
            val sextbTask = async(Dispatchers.IO) {
                withTimeoutOrNull(6000L) {
                    try {
                        val searchItems = SextbProvider.search(cleanCode, 3, 1, null)
                        val match = searchItems.firstOrNull { it.title.contains(cleanCode, ignoreCase = true) }
                            ?: searchItems.firstOrNull()
                        if (match != null) {
                            SextbProvider.getStreamData(match.id, null)?.availableStreamOptions.orEmpty()
                        } else emptyList()
                    } catch (_: Exception) { emptyList() }
                } ?: emptyList()
            }
            val av123Task = async(Dispatchers.IO) {
                withTimeoutOrNull(6000L) {
                    try {
                        val searchItems = search123Av(cleanCode, 3, 1)
                        val match = searchItems.firstOrNull { it.title.contains(cleanCode, ignoreCase = true) || it.id.contains(cleanCode, ignoreCase = true) }
                            ?: searchItems.firstOrNull()
                        if (match != null) {
                            val slug = match.id.removePrefix("123av_")
                            for (mirror in AV123_MIRRORS.take(2)) {
                                val targetUrl = "$mirror/en/v/$slug"
                                val req = Request.Builder().url(targetUrl).header("Referer", "$mirror/en").build()
                                val html = httpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
                                if (!html.isNullOrBlank()) {
                                    val opts = resolve123AvOptionsFromHtml(html, mirror, targetUrl)
                                    if (opts.isNotEmpty()) return@withTimeoutOrNull opts
                                }
                            }
                        }
                        emptyList()
                    } catch (_: Exception) { emptyList() }
                } ?: emptyList()
            }
            (sextbTask.await() + av123Task.await())
                .filter { !it.videoUrl.isNullOrBlank() && it.providerType != ProviderType.EMBED }
                .distinctBy { it.videoUrl }
        }
    }
}
