package com.example.extractor

import android.content.Context
import android.util.Log
import com.example.model.PlayableStreamOption
import com.example.model.ProviderType
import com.example.model.StreamData
import com.example.model.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * TNAFlix Provider & Stream Extractor.
 * High-speed video catalog, search, and direct MP4/HLS stream extraction.
 */
object TnaFlixProvider {
    private const val TAG = "TnaFlixProvider"
    const val PROVIDER_ID = "tnaflix"
    private const val BASE_URL = "https://www.tnaflix.com"

    private const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val httpClient = com.example.util.NetworkManager.scraperClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", DEFAULT_UA)
                .header("Referer", "$BASE_URL/")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Cookie", "age_verified=1; platform=pc; ft_mature=1; consent=1; has_consent=1")
                .build()
            chain.proceed(req)
        }
        .build()

    private val defaultHeaders = mapOf(
        "User-Agent" to DEFAULT_UA,
        "Referer" to "$BASE_URL/",
        "Cookie" to "age_verified=1; platform=pc; ft_mature=1; consent=1; has_consent=1"
    )

    suspend fun getHome(limit: Int = 30, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val safePage = if (page < 1) 1 else page

        // 1. Swift parallel fetch across TnaFlix sections
        try {
            val liveItems = withTimeoutOrNull(4000L) {
                coroutineScope {
                    val pDef = async { parseHtml(if (safePage == 1) "$BASE_URL/popular-videos" else "$BASE_URL/popular-videos/$safePage", limit) }
                    val fDef = async { parseHtml(if (safePage == 1) "$BASE_URL/featured" else "$BASE_URL/featured/$safePage", limit) }
                    val lDef = async { parseHtml(if (safePage == 1) "$BASE_URL/latest-updates" else "$BASE_URL/latest-updates/$safePage", limit) }

                    val pRes = pDef.await()
                    if (pRes.isNotEmpty()) return@coroutineScope pRes
                    val fRes = fDef.await()
                    if (fRes.isNotEmpty()) return@coroutineScope fRes
                    val lRes = lDef.await()
                    if (lRes.isNotEmpty()) return@coroutineScope lRes
                    emptyList<VideoItem>()
                }
            }

            if (!liveItems.isNullOrEmpty()) {
                Log.i(TAG, "TNAFlix getHome page $safePage fetched ${liveItems.size} live videos")
                return@withContext liveItems.take(limit)
            }
        } catch (e: Exception) {
            Log.w(TAG, "TNAFlix live getHome note: ${e.message}")
        }

        // 2. Fallback empty if scraping failed
        emptyList()
    }

    suspend fun search(query: String, limit: Int = 30, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val clean = query.replace(Regex("(?i)tnaflix:"), "").trim()
        if (clean.isBlank()) return@withContext getHome(limit, page)
        val safePage = if (page < 1) 1 else page
        val encoded = URLEncoder.encode(clean, "UTF-8")

        // 1. Live search attempt
        try {
            val liveSearch = withTimeoutOrNull(5000L) {
                val searchUrl = "$BASE_URL/search.php?what=$encoded&page=$safePage"
                val res = parseHtml(searchUrl, limit)
                if (res.isNotEmpty()) res else {
                    parseHtml("$BASE_URL/search/$encoded/$safePage", limit)
                }
            }

            if (!liveSearch.isNullOrEmpty()) {
                Log.i(TAG, "TNAFlix search '$clean' fetched ${liveSearch.size} live videos")
                return@withContext liveSearch.take(limit)
            }
        } catch (e: Exception) {
            Log.w(TAG, "TNAFlix live search note: ${e.message}")
        }

        emptyList()
    }

    private fun parseHtml(url: String, limit: Int): List<VideoItem> {
        val list = mutableListOf<VideoItem>()
        try {
            val req = Request.Builder()
                .url(url)
                .build()

            val html = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return emptyList()

            val doc = Jsoup.parse(html)
            val items = doc.select(".video-item, .item, .thumb, div[data-vid], article, .thumb-block, .grid-item, div.video_box, div.vid_box")

            for (elem in items) {
                if (list.size >= limit) break
                val linkElem = elem.selectFirst("a[href*='/video/'], a[href*='/watch/'], a[href*='/amateur-porn/'], a[href*='video'], a.thumb, a[href^='/']") ?: continue
                val rawHref = linkElem.attr("href")
                if (rawHref.isBlank() || rawHref.contains("/search") || rawHref.contains("/categories") || rawHref.contains("/pornstar")) continue

                val fullUrl = when {
                    rawHref.startsWith("http://") || rawHref.startsWith("https://") -> rawHref
                    rawHref.startsWith("//") -> "https:$rawHref"
                    rawHref.startsWith("/") -> "$BASE_URL$rawHref"
                    else -> "$BASE_URL/$rawHref"
                }

                val videoId = fullUrl.substringAfter("tnaflix.com/").trim('/')
                if (videoId.isBlank()) continue

                val imgElem = elem.selectFirst("img")
                val rawThumb = imgElem?.let {
                    listOf(
                        it.attr("data-src"),
                        it.attr("data-original"),
                        it.attr("data-preview"),
                        it.attr("data-thumb"),
                        it.attr("data-webp"),
                        it.attr("src")
                    ).firstOrNull { cand ->
                        cand.isNotBlank() &&
                            !cand.startsWith("data:image", ignoreCase = true) &&
                            !cand.contains("placeholder", ignoreCase = true) &&
                            !cand.endsWith("blank.gif", ignoreCase = true)
                    }
                }

                val thumb = when {
                    rawThumb.isNullOrBlank() -> null
                    rawThumb.startsWith("//") -> "https:$rawThumb"
                    rawThumb.startsWith("/") -> "$BASE_URL$rawThumb"
                    else -> rawThumb
                }

                val title = elem.selectFirst(".title, .video-title, .item-title, h3, h4, a[title], img[alt]")?.let {
                    it.attr("title").ifBlank { it.attr("alt").ifBlank { it.text() } }
                }?.trim() ?: linkElem.text().trim()

                if (title.isBlank() || title.length < 2) continue

                val durationText = elem.selectFirst(".duration, .time, .d, .thumb__duration, .badge")?.text()?.trim()
                val durationSec = durationText?.let { parseDuration(it) } ?: -1L
                val uploader = elem.selectFirst(".uploader, .channel, .author, .user")?.text()?.trim() ?: "TNAFlix HD"

                val item = VideoItem(
                    id = "tnaflix:$videoId",
                    title = title,
                    uploaderName = uploader,
                    thumbnailUrl = thumb,
                    durationSeconds = durationSec,
                    providerId = PROVIDER_ID,
                    description = "TNAFlix HD Video Stream"
                )
                list.add(item)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse TNAFlix HTML for $url: ${e.message}")
        }
        return list
    }

    private fun parseDuration(d: String): Long {
        val clean = d.replace(Regex("""[^0-9:]"""), "")
        val parts = clean.split(":").mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            2 -> parts[0] * 60 + parts[1]
            1 -> parts[0]
            else -> -1L
        }
    }

    suspend fun getStreamData(urlOrId: String, context: Context?): StreamData? = withContext(Dispatchers.IO) {
        val cleanId = urlOrId.removePrefix("tnaflix:").trim('/')

        val targetUrl = when {
            urlOrId.startsWith("http://") || urlOrId.startsWith("https://") -> urlOrId
            cleanId.startsWith("http://") || cleanId.startsWith("https://") -> cleanId
            cleanId.startsWith("video") || cleanId.startsWith("v/") || cleanId.startsWith("watch/") -> "$BASE_URL/$cleanId"
            else -> "$BASE_URL/$cleanId"
        }

        var directTitle = "TNAFlix HD Video"
        var directThumb: String? = null

        // 1. Direct page extraction
        try {
            val req = Request.Builder()
                .url(targetUrl)
                .build()

            val html = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }

            if (!html.isNullOrBlank()) {
                val doc = Jsoup.parse(html)
                doc.selectFirst("h1, meta[property='og:title']")?.let {
                    val t = it.attr("content").ifBlank { it.text() }.trim()
                    if (t.isNotBlank()) directTitle = t
                }

                directThumb = doc.selectFirst("meta[property='og:image']")?.attr("content")?.trim()?.let { raw ->
                    when {
                        raw.startsWith("//") -> "https:$raw"
                        raw.startsWith("/") -> "$BASE_URL$raw"
                        else -> raw
                    }
                }?.takeIf { it.startsWith("http", ignoreCase = true) }

                val match = Regex("""(?:video_url|videoUrl|stream_url|file|video_src|source_url)\s*[:=]\s*['"]([^'"]+)['"]""").find(html)
                    ?: Regex("""<source[^>]+src=['"]([^'"]+)['"]""").find(html)
                    ?: Regex("""["'](https?:\/\/[^"']+\.(?:mp4|m3u8)[^"']*)["']""").findAll(html)
                        .firstOrNull { !it.groupValues[1].contains("preview", ignoreCase = true) && !it.groupValues[1].contains("trailer", ignoreCase = true) }

                if (match != null) {
                    val rawUrl = match.groupValues[1].replace("\\/", "/")
                    val fullUrl = if (rawUrl.startsWith("//")) "https:$rawUrl" else rawUrl
                    if (fullUrl.startsWith("http")) {
                        val isHls = fullUrl.contains(".m3u8")
                        val streamOption = PlayableStreamOption(
                            qualityLabel = if (isHls) "Auto HLS" else "1080p HD",
                            format = if (isHls) "m3u8" else "mp4",
                            isMuxed = true,
                            videoUrl = fullUrl,
                            providerType = ProviderType.DIRECT,
                            headers = defaultHeaders,
                            qualityCategory = "1080p"
                        )
                        return@withContext StreamData(
                            videoId = urlOrId,
                            videoUrl = fullUrl,
                            title = directTitle,
                            channelName = "TNAFlix HD",
                            thumbnailUrl = directThumb,
                            providerId = PROVIDER_ID,
                            providerType = ProviderType.DIRECT,
                            availableStreamOptions = listOf(streamOption),
                            selectedStreamOption = streamOption,
                            headers = defaultHeaders
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "TnaFlix direct extract note: ${e.message}")
        }

        // 2. Native YtDlp resolution
        if (context != null) {
            try {
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                    YtDlpResolver.extractStreamInfo(context, targetUrl)
                }
                if (ytdlResult is YouTubeExtractorHelper.ExtractionResult.Success) {
                    return@withContext ytdlResult.streamData.copy(
                        providerId = PROVIDER_ID,
                        channelName = "TNAFlix HD",
                        headers = defaultHeaders
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "TnaFlix yt-dlp fallback note: ${e.message}")
            }
        }

        null
    }
}
