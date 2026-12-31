package com.example.extractor.tmdbembed.extractors

import android.util.Log
import com.example.extractor.tmdbembed.ExtractedStream
import com.example.extractor.tmdbembed.TMDBEmbedSource
import com.example.extractor.tmdbembed.TMDBMediaRequest
import com.example.extractor.tmdbembed.toJsonObjectOrNull
import com.example.model.CaptionOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

object VidlinkExtractor {
    private const val TAG = "VidlinkExtractor"
    private const val BASE_URL = "https://vidlink.pro"
    private const val ENC_API = "https://enc-dec.app/api/enc-vidlink"

    private val client = com.example.util.NetworkManager.scraperClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun extract(request: TMDBMediaRequest): List<ExtractedStream> = withContext(Dispatchers.IO) {
        val streams = mutableListOf<ExtractedStream>()
        val streamHeaders = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            "Accept-Ranges" to "bytes"
        )

        try {
            // Step 1: Encrypt tmdbId
            val encReq = Request.Builder()
                .url("$ENC_API?text=${request.tmdbId}")
                .header("User-Agent", "Mozilla/5.0")
                .build()

            val encBody = client.newCall(encReq).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.body?.string() ?: ""
            }

            val encJson = encBody.toJsonObjectOrNull()
            val encryptedId = encJson?.optString("result", "") ?: ""

            if (encryptedId.isNotBlank()) {
                // Step 2: Request stream from Vidlink API
                val apiUrl = if (request.isTv) {
                    "$BASE_URL/api/b/tv/$encryptedId/${request.season}/${request.episode}?multiLang=0"
                } else {
                    "$BASE_URL/api/b/movie/$encryptedId?multiLang=0"
                }

                val apiReq = Request.Builder()
                    .url(apiUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Referer", "$BASE_URL/")
                    .build()

                val apiBody = client.newCall(apiReq).execute().use { resp ->
                    if (!resp.isSuccessful) "" else resp.body?.string() ?: ""
                }

                val json = apiBody.toJsonObjectOrNull()
                val streamObj = json?.optJSONObject("stream")

                if (streamObj != null) {
                    // Extract subtitles from captions or tracks
                    val captions = mutableListOf<CaptionOption>()
                    val tracksArray = streamObj.optJSONArray("captions") ?: streamObj.optJSONArray("tracks")
                    if (tracksArray != null) {
                        for (i in 0 until tracksArray.length()) {
                            val track = tracksArray.optJSONObject(i) ?: continue
                            val kind = track.optString("type", track.optString("kind", "srt"))
                            val label = track.optString("language", track.optString("label", track.optString("name", "Sub $i")))
                            val file = track.optString("url", track.optString("file", ""))
                            if (file.isNotBlank() && file.startsWith("http")) {
                                captions.add(
                                    CaptionOption(
                                        languageName = label,
                                        languageCode = label.take(2).lowercase(),
                                        format = if (kind.contains("vtt", true)) "vtt" else "srt",
                                        url = file
                                    )
                                )
                            }
                        }
                    }

                    // Extract qualities sorted highest-first
                    val qualitiesObj = streamObj.optJSONObject("qualities")
                    if (qualitiesObj != null) {
                        val sortedKeys = qualitiesObj.keys().asSequence().toList().sortedByDescending { key ->
                            when {
                                key.contains("4k", ignoreCase = true) -> 2160
                                else -> Regex("""\d+""").find(key)?.value?.toIntOrNull() ?: 0
                            }
                        }
                        for (qKey in sortedKeys) {
                            val qData = qualitiesObj.opt(qKey)
                            val qUrl = when (qData) {
                                is JSONObject -> qData.optString("url", "")
                                is String -> qData
                                else -> ""
                            }
                            if (qUrl.isNotBlank() && qUrl.startsWith("http")) {
                                streams.add(
                                    ExtractedStream(
                                        title = "${request.title} [Vidlink • ${qKey.uppercase()}]",
                                        url = qUrl,
                                        quality = if (qKey.contains("4k", ignoreCase = true)) "4K" else "${qKey}p",
                                        source = TMDBEmbedSource.VIDLINK,
                                        isHls = qUrl.contains(".m3u8"),
                                        headers = streamHeaders,
                                        subtitles = captions
                                    )
                                )
                            }
                        }
                    }

                    // Check direct playlist URL
                    val playlistUrl = streamObj.optString("playlist", "")
                    if (playlistUrl.isNotBlank() && playlistUrl.startsWith("http")) {
                        streams.add(
                            ExtractedStream(
                                title = "${request.title} [Vidlink • Master Playlist]",
                                url = playlistUrl,
                                quality = "1080p",
                                source = TMDBEmbedSource.VIDLINK,
                                isHls = true,
                                headers = streamHeaders,
                                subtitles = captions
                            )
                        )
                    }
                }
            }

            // Fallback: Check direct embed page if API didn't return stream
            if (streams.isEmpty()) {
                val embedUrl = if (request.isTv) {
                    "$BASE_URL/tv/${request.tmdbId}/${request.season}/${request.episode}"
                } else {
                    "$BASE_URL/movie/${request.tmdbId}"
                }
                val embedReq = Request.Builder()
                    .url(embedUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Referer", "$BASE_URL/")
                    .build()
                val html = client.newCall(embedReq).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() ?: "" else ""
                }
                if (html.isNotBlank()) {
                    val m = Pattern.compile("https?://[^\"'\\s]+\\.(?:m3u8|mp4)[^\"'\\s]*").matcher(html)
                    if (m.find()) {
                        val foundUrl = m.group()
                        streams.add(
                            ExtractedStream(
                                title = "${request.title} [Vidlink • Direct Stream]",
                                url = foundUrl,
                                quality = "1080p",
                                source = TMDBEmbedSource.VIDLINK,
                                isHls = foundUrl.contains(".m3u8"),
                                headers = streamHeaders
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Vidlink extraction note: ${e.message}")
        }

        // Verify direct stream URLs aren't HTTP 403/428/429 CDN blocks (e.g. bcdn.hakunaymatata.com)
        if (streams.isNotEmpty()) {
            val probeClient = client.newBuilder()
                .connectTimeout(2500, TimeUnit.MILLISECONDS)
                .readTimeout(2500, TimeUnit.MILLISECONDS)
                .build()
            val verified = coroutineScope {
                streams.map { st ->
                    async(Dispatchers.IO) {
                        val ok = withTimeoutOrNull(2600L) {
                            try {
                                val reqBuilder = Request.Builder().url(st.url)
                                st.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
                                if (!st.isHls) reqBuilder.header("Range", "bytes=0-1023")
                                probeClient.newCall(reqBuilder.build()).execute().use { resp ->
                                    val ct = (resp.header("Content-Type") ?: "").lowercase()
                                    resp.code in 200..299 &&
                                        !ct.contains("text/html") &&
                                        !ct.contains("application/xml") &&
                                        !ct.contains("application/json")
                                }
                            } catch (_: Exception) {
                                false
                            }
                        } ?: false
                        if (ok) st else null
                    }
                }.awaitAll().filterNotNull()
            }
            if (verified.isEmpty()) {
                Log.w(TAG, "Vidlink returned ${streams.size} stream(s) but all failed CDN playability check")
            }
            return@withContext verified
        }
        streams
    }
}

