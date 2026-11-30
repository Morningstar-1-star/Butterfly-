package com.example.extractor

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

object Rule34VideoProvider {
    private const val TAG = "Rule34VideoProvider"
    const val PROVIDER_ID = "rule34video"

    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val httpClient = com.example.util.NetworkManager.scraperClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .addInterceptor { chain ->
            var req = chain.request()
            val builder = req.newBuilder()
            if (req.header("User-Agent") == null) {
                builder.header("User-Agent", DEFAULT_USER_AGENT)
            }
            if (req.header("Referer") == null) {
                builder.header("Referer", "https://rule34video.com/")
            }
            chain.proceed(builder.build())
        }
        .build()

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

    suspend fun getStreamData(urlOrId: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val id = extractVideoId(urlOrId)
        val targetUrl = if (urlOrId.startsWith("http")) urlOrId else "https://rule34video.com/video/$id/"

        val defaultHeaders = mapOf(
            "User-Agent" to DEFAULT_USER_AGENT,
            "Referer" to "https://rule34video.com/"
        )

        // 1. Fast direct HTML / KVS Player extraction first (avoids slow yt-dlp cold start)
        try {
            Log.i(TAG, "[Rule34Video] Step 1: Attempting direct HTML/KVS extraction for $targetUrl")
            val req = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Referer", "https://rule34video.com/")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .build()

            val html = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }

            if (!html.isNullOrBlank()) {
                var title = "Rule34Video #$id"
                val titleMatch = Pattern.compile("<h1[^>]*>([^<]+)</h1>", Pattern.CASE_INSENSITIVE).matcher(html)
                if (titleMatch.find()) {
                    title = titleMatch.group(1)?.trim() ?: title
                }

                val scrapedThumb = Regex("""property=["']og:image["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.get(1)
                    ?: Regex("""poster\s*[:=]\s*["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE)
                        .find(html)?.groupValues?.get(1)

                val flashvars = KvsFlashvarsDecoder.parseFlashvars(html)
                val licenseCode = flashvars["license_code"]
                val foundUrls = linkedMapOf<String, String>() // url -> label

                for ((k, rawVal) in flashvars) {
                    if (k.contains("video_url", ignoreCase = true) || k.contains("video_alt_url", ignoreCase = true)) {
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

                // Pattern B: get_file download links
                val downloadMatcher = Pattern.compile("href=['\"]([^'\"]*get_file[^'\"]*)['\"]", Pattern.CASE_INSENSITIVE).matcher(html)
                while (downloadMatcher.find()) {
                    val u = downloadMatcher.group(1) ?: continue
                    val fullUrl = if (u.startsWith("/")) "https://rule34video.com$u" else u
                    val decoded = KvsFlashvarsDecoder.decodeKvsUrl(fullUrl, licenseCode)
                    if (!decoded.contains("preview", ignoreCase = true)) foundUrls.putIfAbsent(decoded, "")
                }

                if (foundUrls.isNotEmpty()) {
                    val options = foundUrls.entries.mapIndexed { index, (streamUrl, hint) ->
                        val isHls = streamUrl.contains(".m3u8", ignoreCase = true)
                        val label = when {
                            hint.isNotBlank() -> "$hint (${if (isHls) "HLS" else "MP4"})"
                            streamUrl.contains("1080p") -> "1080p Full HD (${if (isHls) "HLS" else "MP4"})"
                            streamUrl.contains("720p") -> "720p HD (${if (isHls) "HLS" else "MP4"})"
                            streamUrl.contains("480p") -> "480p SD (${if (isHls) "HLS" else "MP4"})"
                            else -> "Direct Stream #${index + 1}"
                        }

                        PlayableStreamOption(
                            qualityLabel = label,
                            format = if (isHls) "hls" else "mp4",
                            isMuxed = true,
                            videoUrl = streamUrl,
                            providerType = ProviderType.DIRECT,
                            headers = defaultHeaders
                        )
                    }.sortedByDescending { opt ->
                        when {
                            opt.qualityLabel.contains("1080") -> 3
                            opt.qualityLabel.contains("720") -> 2
                            opt.qualityLabel.contains("480") -> 1
                            else -> 0
                        }
                    }

                    val bestOption = options.first()
                    val numId = id.toLongOrNull() ?: 0L
                    val thumb = scrapedThumb?.takeIf { it.isNotBlank() }?.let {
                        when {
                            it.startsWith("//") -> "https:$it"
                            it.startsWith("/") -> "https://rule34video.com$it"
                            else -> it
                        }
                    } ?: "https://rule34video.com/contents/videos_screenshots/${numId / 1000L * 1000L}/$id/preview.jpg"

                    Log.i(TAG, "[Rule34Video] Direct extraction successful with ${options.size} stream options")
                    return@withContext StreamData(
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
                        headers = defaultHeaders
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "[Rule34Video] Direct HTML extraction note: ${e.message}")
        }

        // 2. Fallback: yt-dlp resolver (bounded)
        if (context != null) {
            try {
                Log.i(TAG, "[Rule34Video] Step 2: Attempting YtDlpResolver fallback for $targetUrl")
                val res = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                    YtDlpResolver.extractStreamInfo(context, targetUrl)
                }
                if (res is YouTubeExtractorHelper.ExtractionResult.Success) {
                    Log.i(TAG, "[Rule34Video] YtDlpResolver extraction successful for $targetUrl")
                    return@withContext res.streamData.copy(providerId = PROVIDER_ID)
                }
            } catch (e: Exception) {
                Log.w(TAG, "[Rule34Video] YtDlpResolver failed: ${e.message}")
            }
        }
        null
    }

    suspend fun getHome(context: Context, limit: Int = 25): List<VideoItem> = withContext(Dispatchers.IO) {
        MultiSourceProvider.getHome(context, "rule34video", limit)
    }

    suspend fun search(context: Context, query: String, limit: Int = 25): List<VideoItem> = withContext(Dispatchers.IO) {
        MultiSourceProvider.search(context, "rule34video", query, limit)
    }
}
