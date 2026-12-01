package com.example.extractor

import android.content.Context
import android.util.Log
import com.example.model.*
import com.example.util.NetworkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Native + yt-dlp powered RuTube provider.
 * Uses RuTube public JSON APIs for fast feed/search discovery and yt-dlp
 * (with native play/options HLS fallback) for reliable HD playback.
 */
object RutubeProvider {
    private const val TAG = "RutubeProvider"
    const val PROVIDER_ID = "rutube"

    private const val DEFAULT_USER_AGENT = NetworkManager.DEFAULT_USER_AGENT

    // Populated mainstream RuTube category IDs verified live
    private val FEED_CATEGORY_IDS = listOf(6, 4, 5, 13, 7, 8, 15, 11, 2, 10)

    private val RUTUBE_HEX_ID_REGEX = Regex("""([a-f0-9]{32})""", RegexOption.IGNORE_CASE)

    fun extractVideoId(raw: String): String {
        val trimmed = raw.trim().removeSuffix("/")
        val withoutPrefix = trimmed
            .removePrefix("rutube:video:")
            .removePrefix("rutube:")
            .trim()
        val match = RUTUBE_HEX_ID_REGEX.find(withoutPrefix)
        return match?.groupValues?.get(1)?.lowercase() ?: withoutPrefix.substringAfterLast("/")
    }

    fun isRutubeIdentifier(raw: String): Boolean {
        val lower = raw.trim().lowercase()
        return lower.contains("rutube.ru") || lower.startsWith("rutube:")
    }

    private fun parseVideoItemFromJson(obj: JSONObject): VideoItem? {
        val rawId = obj.optString("id", "").trim()
        val videoUrl = obj.optString("video_url", "").trim()
        val vid = if (rawId.length == 32) rawId else extractVideoId(videoUrl)
        if (vid.isBlank()) return null

        val title = obj.optString("title", "RuTube Video").trim().ifBlank { "RuTube Video" }
        val rawThumb = obj.optString("thumbnail_url", "").trim().takeIf { it.isNotBlank() }
        val thumb = rawThumb?.let {
            when {
                it.startsWith("//") -> "https:$it"
                it.startsWith("http://", ignoreCase = true) -> "https://" + it.substring(7)
                else -> it
            }
        }
        val duration = obj.optLong("duration", -1L)
        val views = obj.optLong("hits", -1L)
        val uploadDate = obj.optString("created_ts", "").takeIf { it.isNotBlank() }

        val authorObj = obj.optJSONObject("author")
        val uploaderName = authorObj?.optString("name", "")?.trim()?.ifBlank { "RuTube" } ?: "RuTube"
        val avatarUrl = authorObj?.optString("avatar_url", "")?.trim()?.ifBlank { null }
        val uploaderUrl = authorObj?.optString("site_url", "")?.trim()?.ifBlank { null }
        val description = obj.optString("description", "").trim().ifBlank { null }

        val categoryName = obj.optJSONObject("category")?.optString("name", "")?.trim()
        val tags = buildList {
            if (!categoryName.isNullOrBlank()) add(categoryName)
            add("RuTube")
        }

        val watchUrl = if (videoUrl.startsWith("http")) videoUrl else "https://rutube.ru/video/$vid/"

        return VideoItem(
            id = watchUrl,
            title = title,
            uploaderName = uploaderName,
            uploaderUrl = uploaderUrl,
            uploaderAvatarUrl = avatarUrl,
            viewCount = views,
            durationSeconds = duration,
            uploadDate = uploadDate,
            thumbnailUrl = thumb,
            providerId = PROVIDER_ID,
            tags = tags,
            description = description
        )
    }

    private fun fetchCategoryPage(catId: Int, catPage: Int, limit: Int): List<VideoItem> {
        val result = mutableListOf<VideoItem>()
        try {
            val url = "https://rutube.ru/api/video/category/$catId/?page=$catPage"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Referer", "https://rutube.ru/")
                .build()

            NetworkManager.scraperClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string()
                    if (!body.isNullOrBlank()) {
                        val json = JSONObject(body)
                        val arr = json.optJSONArray("results")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val obj = arr.optJSONObject(i) ?: continue
                                val item = parseVideoItemFromJson(obj) ?: continue
                                result.add(item)
                                if (result.size >= limit) break
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "RuTube getHome category $catId failed: ${e.message}")
        }
        return result
    }

    suspend fun getHome(limit: Int = 25, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        val catId1 = FEED_CATEGORY_IDS[(safePage - 1) % FEED_CATEGORY_IDS.size]
        val catId2 = FEED_CATEGORY_IDS[safePage % FEED_CATEGORY_IDS.size]
        val catPage = ((safePage - 1) / FEED_CATEGORY_IDS.size) + 1

        val items = coroutineScope {
            val d1 = async { fetchCategoryPage(catId1, catPage, limit) }
            val d2 = async { fetchCategoryPage(catId2, catPage, (limit / 2).coerceAtLeast(10)) }
            (d1.await() + d2.await())
        }

        if (items.isEmpty()) {
            return@withContext search("video", limit, safePage)
        }
        items.distinctBy { extractVideoId(it.id) }.take(limit)
    }

    suspend fun search(query: String, limit: Int = 25, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext getHome(limit, page)

        // Direct RuTube URL pasted into search
        if (trimmed.contains("rutube.ru/video/", ignoreCase = true) || trimmed.contains("rutube.ru/play/embed/", ignoreCase = true)) {
            val vid = extractVideoId(trimmed)
            if (vid.length == 32) {
                try {
                    val metaReq = Request.Builder()
                        .url("https://rutube.ru/api/video/$vid/")
                        .header("User-Agent", DEFAULT_USER_AGENT)
                        .header("Referer", "https://rutube.ru/")
                        .build()
                    NetworkManager.scraperClient.newCall(metaReq).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val body = resp.body?.string()
                            if (!body.isNullOrBlank()) {
                                parseVideoItemFromJson(JSONObject(body))?.let { return@withContext listOf(it) }
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
        }

        val items = mutableListOf<VideoItem>()
        try {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val url = "https://rutube.ru/api/search/video/?query=$encoded&page=${page.coerceAtLeast(1)}"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Referer", "https://rutube.ru/")
                .build()

            NetworkManager.scraperClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string()
                    if (!body.isNullOrBlank()) {
                        val json = JSONObject(body)
                        val arr = json.optJSONArray("results")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val obj = arr.optJSONObject(i) ?: continue
                                val item = parseVideoItemFromJson(obj) ?: continue
                                items.add(item)
                                if (items.size >= limit) break
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "RuTube search failed for '$trimmed': ${e.message}")
        }
        items.distinctBy { extractVideoId(it.id) }
    }

    private val fastRutubeClient by lazy {
        NetworkManager.apiClient.newBuilder()
            .connectTimeout(3500, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(4500, java.util.concurrent.TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    suspend fun getStreamData(urlOrId: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(urlOrId)
        val canonicalUrl = if (urlOrId.startsWith("http", ignoreCase = true) && urlOrId.contains("rutube.ru", ignoreCase = true)) {
            urlOrId.trim()
        } else {
            "https://rutube.ru/video/$videoId/"
        }
        val rutubeHeaders = mapOf(
            "User-Agent" to DEFAULT_USER_AGENT,
            "Referer" to "https://rutube.ru/",
            "Origin" to "https://rutube.ru"
        )

        val requestedId = urlOrId.trim().ifBlank { canonicalUrl }

        // 1. Ultra-fast path: Native RuTube play/options JSON API (~250ms response, adaptive HLS m3u8)
        val nativeData = withTimeoutOrNull(4500L) {
            fetchNativePlayOptions(videoId, requestedId, rutubeHeaders)
        }
        if (nativeData != null && nativeData.availableStreamOptions.isNotEmpty()) {
            return@withContext nativeData
        }

        // 2. Fallback: yt-dlp extraction only if native options endpoint is unavailable or geo-restricted
        if (context != null) {
            try {
                Log.i(TAG, "Resolving RuTube via yt-dlp fallback: $canonicalUrl")
                val ytDlpRes = withTimeoutOrNull(7500L) {
                    YtDlpResolver.extractStreamInfo(context, canonicalUrl)
                }
                if (ytDlpRes is YouTubeExtractorHelper.ExtractionResult.Success &&
                    ytDlpRes.streamData.availableStreamOptions.isNotEmpty()
                ) {
                    val data = ytDlpRes.streamData
                    val primary = data.selectedStreamOption ?: data.availableStreamOptions.first()
                    return@withContext data.copy(
                        videoId = requestedId,
                        videoUrl = primary.videoUrl ?: data.videoUrl,
                        title = data.title.takeIf { it.isNotBlank() && it != "Video" } ?: "RuTube Video",
                        channelName = data.channelName.takeIf { it.isNotBlank() } ?: "RuTube",
                        availableStreamOptions = data.availableStreamOptions,
                        selectedStreamOption = primary,
                        providerId = PROVIDER_ID,
                        headers = if (primary.headers.isNotEmpty()) primary.headers else rutubeHeaders
                    )
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "yt-dlp RuTube extraction fallback note: ${e.message}")
            }
        }

        return@withContext null
    }

    private fun fetchNativePlayOptions(
        videoId: String,
        canonicalUrl: String,
        headers: Map<String, String>
    ): StreamData? {
        if (videoId.isBlank()) return null
        val apiUrls = listOf(
            "https://rutube.ru/api/play/options/$videoId/?no_404=true&referer=https%3A%2F%2Frutube.ru&pver=v2",
            "https://rutube.ru/api/play/options/$videoId/?no_404=true&referer=https://rutube.ru"
        )
        for (apiUrl in apiUrls) {
            try {
                val req = Request.Builder()
                    .url(apiUrl)
                    .header("User-Agent", DEFAULT_USER_AGENT)
                    .header("Referer", "https://rutube.ru/")
                    .header("Accept", "application/json")
                    .build()

                val body = fastRutubeClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                } ?: continue

                val json = JSONObject(body)
                val balancer = json.optJSONObject("video_balancer")
                val m3u8Url = balancer?.optString("m3u8", "")?.trim()?.takeIf { it.startsWith("http") }
                    ?: balancer?.optString("default", "")?.trim()?.takeIf { it.startsWith("http") }
                    ?: json.optJSONObject("live_streams")?.let { ls ->
                        ls.optJSONArray("hls")?.optJSONObject(0)?.optString("url", "")?.trim()?.takeIf { it.startsWith("http") }
                    }
                    ?: continue

                val title = json.optString("title", "RuTube Video").trim().ifBlank { "RuTube Video" }
                val desc = json.optString("description", "").trim().ifBlank { null }
                val rawThumb = json.optString("thumbnail_url", "").trim()
                val thumb = when {
                    rawThumb.startsWith("//") -> "https:$rawThumb"
                    rawThumb.startsWith("http://", ignoreCase = true) -> "https://" + rawThumb.substring(7)
                    else -> rawThumb
                }.ifBlank { null }
                val authorObj = json.optJSONObject("author")
                val channel = authorObj?.optString("name", "")?.trim()?.ifBlank { "RuTube" } ?: "RuTube"
                val rawAvatar = authorObj?.optString("avatar_url", "")?.trim().orEmpty()
                val avatar = when {
                    rawAvatar.startsWith("//") -> "https:$rawAvatar"
                    rawAvatar.startsWith("http://", ignoreCase = true) -> "https://" + rawAvatar.substring(7)
                    else -> rawAvatar
                }.ifBlank { null }

                val hlsOption = PlayableStreamOption(
                    qualityLabel = "Auto Adaptive HLS",
                    format = "hls",
                    isMuxed = true,
                    videoUrl = m3u8Url,
                    providerType = ProviderType.DIRECT,
                    headers = headers,
                    sourceName = "RuTube"
                )

                val allOptions = mutableListOf(hlsOption)

                val captions = mutableListOf<CaptionOption>()
                val capArr = json.optJSONArray("captions")
                if (capArr != null) {
                    for (i in 0 until capArr.length()) {
                        val c = capArr.optJSONObject(i) ?: continue
                        val cUrl = c.optString("file", "").trim().takeIf { it.startsWith("http") } ?: continue
                        captions.add(
                            CaptionOption(
                                languageName = c.optString("label", c.optString("code", "Captions")),
                                languageCode = c.optString("code", "ru"),
                                format = "vtt",
                                url = cUrl
                            )
                        )
                    }
                }

                return StreamData(
                    videoId = canonicalUrl,
                    videoUrl = m3u8Url,
                    title = title,
                    channelName = channel,
                    channelAvatarUrl = avatar,
                    description = desc,
                    availableStreamOptions = allOptions,
                    selectedStreamOption = hlsOption,
                    captionOptions = captions,
                    hlsUrl = m3u8Url,
                    providerId = PROVIDER_ID,
                    thumbnailUrl = thumb,
                    providerType = ProviderType.DIRECT,
                    headers = headers
                )
            } catch (e: Exception) {
                Log.w(TAG, "Native RuTube play/options attempt failed: ${e.message}")
            }
        }
        return null
    }
}
