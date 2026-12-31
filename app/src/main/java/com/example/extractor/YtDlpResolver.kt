package com.example.extractor

import android.content.Context
import app.oriel.sources.ExternalStreams
import app.oriel.sources.MediaServerClient
import app.oriel.sources.SourcesConfig
import com.example.model.ExtractorErrorDetails
import com.example.model.ExtractorErrorType
import com.example.model.PlayableStreamOption
import com.example.model.ProviderType
import com.example.model.StreamData
import com.example.model.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Lightweight server-delegating yt-dlp resolver.
 *
 * Replaces the bundled 18.3 MB Chaquopy / Python 3.13 / outdated 2024-12-13 yt-dlp AAR
 * by delegating yt-dlp fallback extraction to Butterfly-MediaServer, which downloads
 * the latest upstream yt-dlp binary on build/start.
 */
object YtDlpResolver {
    private val http: OkHttpClient = ExternalStreams.newCookieFreeClient().newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun ensureInitialized(ctx: Context) {
        // No local Python runtime to unpack.
    }

    suspend fun getEngineVersion(ctx: Context): String = withContext(Dispatchers.IO) {
        val prefs = SourcesConfig(ctx).current
        val req = Request.Builder().url("${prefs.cleanBaseUrl}/ytdlp/health").apply {
            if (prefs.appKey.isNotBlank()) header("x-app-key", prefs.appKey.trim())
        }.build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use "Server HTTP ${resp.code}"
                val obj = JSONObject(resp.body.string())
                val v = obj.optString("version", "").trim()
                if (v.isNotBlank()) "server $v" else "server unavailable"
            }
        }.getOrElse { "server offline" }
    }

    suspend fun extractStreamInfo(ctx: Context, targetUrl: String): YouTubeExtractorHelper.ExtractionResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = MediaServerClient(SourcesConfig(ctx))
                val options = client.ytdlpExtract(targetUrl)
                if (options.isEmpty()) {
                    return@runCatching YouTubeExtractorHelper.ExtractionResult.Error(
                        ExtractorErrorDetails(
                            errorType = ExtractorErrorType.NETWORK_ERROR,
                            message = "Server yt-dlp returned no playable streams",
                            rawExceptionName = "EmptyStreams",
                            fullStackTrace = "",
                            urlOrId = targetUrl,
                        )
                    )
                }
                val best = options.first()
                val mapped = options.map { opt ->
                    PlayableStreamOption(
                        qualityLabel = opt.quality,
                        format = if (opt.isHls) "hls" else "mp4",
                        isMuxed = true,
                        videoUrl = opt.url,
                        providerType = ProviderType.OTHER,
                        headers = opt.headers,
                        sourceName = opt.server,
                    )
                }
                YouTubeExtractorHelper.ExtractionResult.Success(
                    StreamData(
                        videoId = targetUrl,
                        videoUrl = best.url,
                        title = targetUrl,
                        channelName = "yt-dlp",
                        hlsUrl = if (best.isHls) best.url else null,
                        availableStreamOptions = mapped,
                        selectedStreamOption = mapped.firstOrNull(),
                        providerId = "ytdlp",
                        providerType = ProviderType.OTHER,
                        headers = best.headers,
                    )
                )
            }.getOrElse { e ->
                YouTubeExtractorHelper.ExtractionResult.Error(
                    ExtractorErrorDetails(
                        errorType = ExtractorErrorType.NETWORK_ERROR,
                        message = e.message ?: "Server yt-dlp unavailable",
                        rawExceptionName = e::class.simpleName ?: "Error",
                        fullStackTrace = "",
                        urlOrId = targetUrl,
                    )
                )
            }
        }

    suspend fun search(ctx: Context, query: String, limit: Int = 25, providerId: String = "youtube"): List<VideoItem> =
        withContext(Dispatchers.IO) {
            val prefs = SourcesConfig(ctx).current
            val source = if (providerId.equals("dailymotion", true)) "dailymotion" else "youtube"
            val url = "${prefs.cleanBaseUrl}/ytdlp/search?q=${URLEncoder.encode(query, "UTF-8")}&source=$source&limit=$limit"
            val req = Request.Builder().url(url).apply {
                if (prefs.appKey.isNotBlank()) header("x-app-key", prefs.appKey.trim())
            }.build()
            runCatching {
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList()
                    val arr = JSONObject(resp.body.string()).optJSONArray("results") ?: return@use emptyList()
                    buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val itemUrl = o.optString("url", "")
                            if (itemUrl.isBlank()) continue
                            add(
                                VideoItem(
                                    id = itemUrl,
                                    title = o.optString("title", itemUrl),
                                    uploaderName = o.optString("uploader", source),
                                    uploaderUrl = itemUrl,
                                    thumbnailUrl = o.optString("thumbnail", "").ifBlank { null },
                                    providerId = "ytdlp",
                                    durationSeconds = o.optLong("duration", -1L),
                                )
                            )
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }
}
