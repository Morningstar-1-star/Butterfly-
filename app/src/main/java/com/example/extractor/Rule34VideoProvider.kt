package com.example.extractor

import android.content.Context
import android.util.Log
import com.example.model.*
import com.example.util.NetworkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

object Rule34VideoProvider {
    private const val TAG = "Rule34VideoProvider"
    const val PROVIDER_ID = "rule34video"
    private const val BASE_URL = "https://rule34video.com"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()
    private val streamCache = ConcurrentHashMap<String, Pair<Long, StreamData>>()

    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val host = url.host
            val list = cookieStore.getOrPut(host) { mutableListOf() }
            synchronized(list) {
                cookies.forEach { c ->
                    list.removeAll { it.name == c.name }
                    list.add(c)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val host = url.host
            val result = mutableListOf<Cookie>()
            cookieStore[host]?.let { synchronized(it) { result.addAll(it) } }
            val parts = host.split(".")
            if (parts.size >= 2) {
                val root = parts.takeLast(2).joinToString(".")
                if (root != host) {
                    cookieStore[root]?.let { synchronized(it) { result.addAll(it) } }
                }
            }
            return result
        }
    }

    private val httpClient by lazy {
        NetworkManager.scraperClient.newBuilder()
            .cookieJar(cookieJar)
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(9, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                val req = chain.request()
                val builder = req.newBuilder()
                if (req.header("User-Agent") == null) builder.header("User-Agent", DEFAULT_USER_AGENT)
                if (req.header("Referer") == null) builder.header("Referer", "$BASE_URL/")
                chain.proceed(builder.build())
            }
            .build()
    }

    private val noRedirectClient by lazy {
        httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    fun extractVideoId(raw: String): String {
        val trimmed = raw.trim().removeSuffix("/")
        val videoPattern = Pattern.compile("/video/(\\d+)", Pattern.CASE_INSENSITIVE)
        val matcher = videoPattern.matcher(trimmed)
        if (matcher.find()) {
            return matcher.group(1) ?: ""
        }
        val digitsPattern = Pattern.compile("^(\\d{4,10})$")
        val dMatch = digitsPattern.matcher(trimmed)
        if (dMatch.find()) {
            return dMatch.group(1) ?: ""
        }
        return trimmed.substringAfterLast("/")
    }

    private fun normalizeThumbUrl(raw: String?): String? {
        val t = raw?.trim() ?: return null
        if (t.isBlank()) return null
        val lower = t.lowercase()
        if (lower.startsWith("data:") || lower.contains("blank.gif") || lower.contains("placeholder") || lower.contains("spacer")) {
            return null
        }
        return when {
            t.startsWith("//") -> "https:$t"
            t.startsWith("/") -> "$BASE_URL$t"
            t.startsWith("http://", ignoreCase = true) -> "https://" + t.substring(7)
            else -> t
        }
    }

    private fun parseListingHtml(html: String, limit: Int): List<VideoItem> {
        val items = mutableListOf<VideoItem>()
        val seenIds = mutableSetOf<String>()
        try {
            val doc = Jsoup.parse(html, BASE_URL)
            val cards = doc.select("div.item.thumb, div.item, article.item, a.th")
            for (card in cards) {
                val link = if (card.tagName() == "a") card else card.selectFirst("a.th, a[href*='/video/']") ?: continue
                val href = link.attr("abs:href").ifBlank { link.attr("href") }.trim()
                if (!href.contains("/video/")) continue
                val fullHref = if (href.startsWith("http")) href else "$BASE_URL/${href.removePrefix("/")}"
                val vidId = extractVideoId(fullHref)
                if (vidId.isBlank() || !seenIds.add(vidId)) continue

                val slugFallback = fullHref.removeSuffix("/").substringAfterLast("/")
                    .takeIf { !it.all { ch -> ch.isDigit() } }
                    ?.replace("-", " ")
                    ?.replace("_", " ")
                    ?.trim()
                    ?.replaceFirstChar { it.uppercase() }

                val title = card.selectFirst(".thumb_title, .title, .video-title, .wrap_image + .title")?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: link.attr("title").trim().takeIf { it.isNotBlank() }
                    ?: card.selectFirst("img")?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                    ?: slugFallback?.takeIf { it.length >= 3 }
                    ?: continue

                val img = card.selectFirst("img")
                val rawThumb = img?.attr("data-original")?.takeIf { it.isNotBlank() }
                    ?: img?.attr("data-webp")?.takeIf { it.isNotBlank() }
                    ?: img?.attr("data-src")?.takeIf { it.isNotBlank() }
                    ?: img?.attr("src")
                val numId = vidId.toLongOrNull() ?: 0L
                val thumb = normalizeThumbUrl(rawThumb)
                    ?: if (numId > 0L) "$BASE_URL/contents/videos_screenshots/${(numId / 1000L) * 1000L}/$vidId/preview.jpg" else continue

                val durText = card.selectFirst(".time, .duration, .thumb_duration")?.text()?.trim().orEmpty()
                val durationSec = parseDurationToSeconds(durText)
                val viewsText = card.selectFirst(".views, .thumb_views")?.text()?.trim().orEmpty()
                val views = Regex("""[\d,]+""").find(viewsText)?.value?.replace(",", "")?.toLongOrNull() ?: 0L

                val previewUrl = card.selectFirst("[data-preview]")?.attr("data-preview")?.takeIf { it.isNotBlank() }

                items.add(
                    VideoItem(
                        id = fullHref,
                        title = title,
                        uploaderName = "Rule34Video",
                        uploaderUrl = BASE_URL,
                        thumbnailUrl = thumb,
                        durationSeconds = durationSec,
                        viewCount = views,
                        providerId = PROVIDER_ID,
                        previewThumbnails = listOf(thumb),
                        description = if (previewUrl != null) "Rule34Video HD Animation" else null
                    )
                )
                if (items.size >= limit) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "Rule34Video HTML parse error: ${e.message}")
        }
        return items
    }

    suspend fun getHome(limit: Int = 25, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        val urls = listOf(
            if (safePage == 1) "$BASE_URL/latest-updates/" else "$BASE_URL/latest-updates/$safePage/",
            if (safePage == 1) "$BASE_URL/most-popular/" else "$BASE_URL/most-popular/$safePage/",
            "$BASE_URL/"
        )
        for (url in urls) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .build()
                val html = httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
                if (!html.isNullOrBlank()) {
                    val parsed = parseListingHtml(html, limit)
                    if (parsed.isNotEmpty()) return@withContext parsed
                }
            } catch (e: Exception) {
                Log.w(TAG, "Rule34Video getHome failed ($url): ${e.message}")
            }
        }
        emptyList()
    }

    suspend fun search(query: String, limit: Int = 25, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isBlank()) return@withContext getHome(limit, page)
        val safePage = page.coerceAtLeast(1)
        val slugQ = clean.replace(Regex("""\s+"""), "-")
        val encodedSlug = try { URLEncoder.encode(slugQ, "UTF-8") } catch (_: Exception) { slugQ }
        val encodedSpace = try { URLEncoder.encode(clean, "UTF-8") } catch (_: Exception) { clean }

        val urls = listOf(
            if (safePage == 1) "$BASE_URL/search/$encodedSlug/" else "$BASE_URL/search/$encodedSlug/$safePage/",
            "$BASE_URL/search/?q=$encodedSpace"
        )
        for (url in urls) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .build()
                val html = httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
                if (!html.isNullOrBlank()) {
                    val parsed = parseListingHtml(html, limit)
                    if (parsed.isNotEmpty()) return@withContext parsed
                }
            } catch (e: Exception) {
                Log.w(TAG, "Rule34Video search failed ($url): ${e.message}")
            }
        }
        emptyList()
    }

    // Legacy context-bearing overloads preserved for callers
    suspend fun getHome(context: Context, limit: Int = 25): List<VideoItem> = getHome(limit, 1)
    suspend fun search(context: Context, query: String, limit: Int = 25): List<VideoItem> = search(query, limit, 1)

    private fun resolveKvsRedirectIfPossible(rawUrl: String, cookieHeader: String): String {
        if (!rawUrl.contains("get_file", ignoreCase = true)) return rawUrl
        val urlWithRnd = if (rawUrl.contains("rnd=")) rawUrl else {
            val sep = if (rawUrl.contains("?")) "&" else "?"
            "${rawUrl}${sep}rnd=${System.currentTimeMillis()}"
        }
        return try {
            val reqBuilder = Request.Builder()
                .url(urlWithRnd)
                .head()
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Referer", "$BASE_URL/")
            if (cookieHeader.isNotBlank()) reqBuilder.header("Cookie", cookieHeader)
            noRedirectClient.newCall(reqBuilder.build()).execute().use { resp ->
                val loc = resp.header("Location")?.trim()
                if (!loc.isNullOrBlank() && loc.startsWith("http")) loc else urlWithRnd
            }
        } catch (_: Exception) {
            urlWithRnd
        }
    }

    suspend fun getStreamData(urlOrId: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val id = extractVideoId(urlOrId)
        val targetUrl = if (urlOrId.startsWith("http")) urlOrId else "$BASE_URL/video/$id/"

        val cacheKey = id.ifBlank { targetUrl }
        val cached = streamCache[cacheKey]
        if (cached != null && System.currentTimeMillis() - cached.first < CACHE_TTL_MS) {
            return@withContext cached.second
        }

        // 1. Fast direct HTML / KVS Player extraction first
        try {
            val req = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Referer", "$BASE_URL/")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .build()

            var setCookieHeader = ""
            val html = httpClient.newCall(req).execute().use { resp ->
                val cookies = cookieStore["rule34video.com"]?.joinToString("; ") { "${it.name}=${it.value}" }.orEmpty()
                setCookieHeader = cookies
                if (resp.isSuccessful) resp.body?.string() else null
            }

            if (!html.isNullOrBlank()) {
                val mediaHeaders = buildMap {
                    put("User-Agent", DEFAULT_USER_AGENT)
                    put("Referer", targetUrl)
                    if (setCookieHeader.isNotBlank()) put("Cookie", setCookieHeader)
                }

                var title = "Rule34Video #$id"
                val titleMatch = Pattern.compile("<h1[^>]*>([^<]+)</h1>", Pattern.CASE_INSENSITIVE).matcher(html)
                if (titleMatch.find()) {
                    title = titleMatch.group(1)?.trim() ?: title
                }

                val scrapedThumb = Regex("""property=["']og:image["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.get(1)
                    ?: Regex("""content=["']([^"']+)["'][^>]*property=["']og:image["']""", RegexOption.IGNORE_CASE)
                        .find(html)?.groupValues?.get(1)
                    ?: Regex("""preview_url\s*[:=]\s*["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE)
                        .find(html)?.groupValues?.get(1)
                    ?: Regex("""poster\s*[:=]\s*["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE)
                        .find(html)?.groupValues?.get(1)

                val flashvars = KvsFlashvarsDecoder.parseFlashvars(html)
                val licenseCode = flashvars["license_code"]
                val foundUrls = linkedMapOf<String, String>() // url -> label

                for ((k, rawVal) in flashvars) {
                    if (k.startsWith("video_url") || k.startsWith("video_alt_url")) {
                        if (k.endsWith("_text") || k.endsWith("_hd") || k.endsWith("_redirect")) continue
                        val decoded = KvsFlashvarsDecoder.decodeKvsUrl(rawVal, licenseCode)
                        if (decoded.startsWith("http", ignoreCase = true) && !decoded.contains("preview", ignoreCase = true)) {
                            val qualityHint = flashvars["${k}_text"]
                                ?: Regex("""\[([^\]]+)\]""").find(k)?.groupValues?.get(1)
                                ?: ""
                            foundUrls.putIfAbsent(decoded, qualityHint)
                        }
                    }
                }

                // Pattern A: <source src="https://...(mp4|m3u8)" ...>
                val sourceMatcher = Pattern.compile("<source[^>]+src=['\"]([^'\"]+\\.(?:mp4|m3u8)[^'\"]*)['\"]", Pattern.CASE_INSENSITIVE).matcher(html)
                while (sourceMatcher.find()) {
                    val u = sourceMatcher.group(1) ?: continue
                    if (!u.contains("preview", ignoreCase = true)) foundUrls.putIfAbsent(u, "")
                }

                // Pattern B: get_file download links (Rule34Video includes direct download MP4 links with quality text)
                val downloadMatcher = Pattern.compile("<a[^>]+href=['\"]([^'\"]*get_file[^'\"]*)['\"][^>]*>([^<]*)</a>", Pattern.CASE_INSENSITIVE).matcher(html)
                while (downloadMatcher.find()) {
                    val u = downloadMatcher.group(1) ?: continue
                    val linkLabel = downloadMatcher.group(2)?.trim().orEmpty()
                    val fullUrl = if (u.startsWith("/")) "$BASE_URL$u" else u
                    val decoded = KvsFlashvarsDecoder.decodeKvsUrl(fullUrl, licenseCode)
                    if (!decoded.contains("preview", ignoreCase = true) && decoded.startsWith("http")) {
                        foundUrls.putIfAbsent(decoded, linkLabel)
                    }
                }

                if (foundUrls.isNotEmpty()) {
                    val sortedEntries = foundUrls.entries.sortedByDescending { (u, hint) ->
                        val combined = "$hint $u".lowercase()
                        when {
                            combined.contains("2160") || combined.contains("4k") -> 5
                            combined.contains("1080") -> 4
                            combined.contains("720") -> 3
                            combined.contains("480") -> 2
                            combined.contains("360") -> 1
                            else -> 0
                        }
                    }

                    // Resolve 302 redirect for top stream so ExoPlayer hits CDN directly without KVS session issues
                    val options = sortedEntries.mapIndexed { index, (rawStreamUrl, hint) ->
                        val resolvedUrl = if (index == 0) {
                            resolveKvsRedirectIfPossible(rawStreamUrl, setCookieHeader)
                        } else rawStreamUrl
                        val isHls = resolvedUrl.contains(".m3u8", ignoreCase = true)
                        val combined = "$hint $rawStreamUrl".lowercase()
                        val label = when {
                            combined.contains("2160") || combined.contains("4k") -> "4K UHD (${if (isHls) "HLS" else "MP4"})"
                            combined.contains("1080") -> "1080p Full HD (${if (isHls) "HLS" else "MP4"})"
                            combined.contains("720") -> "720p HD (${if (isHls) "HLS" else "MP4"})"
                            combined.contains("480") -> "480p SD (${if (isHls) "HLS" else "MP4"})"
                            combined.contains("360") -> "360p (${if (isHls) "HLS" else "MP4"})"
                            hint.isNotBlank() -> "$hint (${if (isHls) "HLS" else "MP4"})"
                            else -> "Direct Stream #${index + 1}"
                        }

                        PlayableStreamOption(
                            qualityLabel = label,
                            format = if (isHls) "hls" else "mp4",
                            isMuxed = true,
                            videoUrl = resolvedUrl,
                            providerType = ProviderType.DIRECT,
                            headers = mediaHeaders,
                            sourceName = "Rule34Video"
                        )
                    }

                    val bestOption = options.first()
                    val numId = id.toLongOrNull() ?: 0L
                    val thumb = normalizeThumbUrl(scrapedThumb)
                        ?: "$BASE_URL/contents/videos_screenshots/${(numId / 1000L) * 1000L}/$id/preview.jpg"

                    val result = StreamData(
                        videoId = id,
                        videoUrl = bestOption.videoUrl ?: "",
                        title = title,
                        channelName = "Rule34Video",
                        thumbnailUrl = thumb,
                        hlsUrl = if (bestOption.format == "hls") bestOption.videoUrl else null,
                        availableStreamOptions = options,
                        selectedStreamOption = bestOption,
                        providerId = PROVIDER_ID,
                        providerType = ProviderType.DIRECT,
                        headers = mediaHeaders
                    )
                    streamCache[cacheKey] = System.currentTimeMillis() to result
                    return@withContext result
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "[Rule34Video] Direct HTML extraction note: ${e.message}")
        }

        // 2. Fallback: yt-dlp resolver (bounded)
        if (context != null) {
            try {
                val res = withTimeoutOrNull(9_000L) {
                    YtDlpResolver.extractStreamInfo(context, targetUrl)
                }
                if (res is YouTubeExtractorHelper.ExtractionResult.Success) {
                    val data = res.streamData.copy(providerId = PROVIDER_ID)
                    streamCache[cacheKey] = System.currentTimeMillis() to data
                    return@withContext data
                }
            } catch (e: Exception) {
                Log.w(TAG, "[Rule34Video] YtDlpResolver failed: ${e.message}")
            }
        }
        null
    }
}
