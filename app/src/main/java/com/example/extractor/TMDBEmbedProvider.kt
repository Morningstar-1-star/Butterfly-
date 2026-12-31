package com.example.extractor

import android.content.Context
import android.util.Log
import com.example.extractor.tmdbembed.TMDBEmbedConfig
import com.example.extractor.tmdbembed.TMDBEmbedExtractorEngine
import com.example.extractor.tmdbembed.TMDBEmbedSource
import com.example.extractor.tmdbembed.TMDBMediaRequest
import com.example.model.CaptionOption
import com.example.model.PlayableStreamOption
import com.example.model.ProviderType
import com.example.model.StreamData
import com.example.model.VideoItem
import com.example.util.AppConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object TMDBEmbedProvider {

    private const val TAG = "TMDBEmbedProvider"
    const val PROVIDER_ID = "tmdb_embed"
    const val DISPLAY_NAME = "TMDB Embed"

    private val httpClient: OkHttpClient by lazy {
        com.example.util.NetworkManager.scraperClient.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    suspend fun getHome(
        page: Int = 1,
        limit: Int = 25,
        specificSource: TMDBEmbedSource? = null,
        context: Context? = null
    ): List<VideoItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<VideoItem>()
        try {
            val apiKey = AppConfig.TMDB_API_KEY
            val url = "https://api.themoviedb.org/3/trending/all/day?api_key=$apiKey&page=$page"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .build()

            val activeSource = specificSource ?: (context?.let { TMDBEmbedConfig.getDefaultSource(it) } ?: TMDBEmbedSource.fromId(TMDBEmbedConfig.cachedDefaultSourceName) ?: TMDBEmbedSource.VIXSRC)
            val currentProviderId = if (specificSource != null) "tmdb_${specificSource.id}" else PROVIDER_ID
            val sourceName = activeSource.displayName

            val body = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
            if (!body.isNullOrBlank()) {
                val json = JSONObject(body)
                val results = json.optJSONArray("results")
                if (results != null) {
                    for (i in 0 until results.length()) {
                        val obj = results.optJSONObject(i) ?: continue
                        val mediaType = obj.optString("media_type", "movie")
                        if (mediaType != "movie" && mediaType != "tv") continue
                        val tmdbId = obj.optInt("id")
                        val title = obj.optString("title", obj.optString("name", "Cinema Release"))
                        val posterPath = obj.optString("poster_path", "")
                        val backdropPath = obj.optString("backdrop_path", "")
                        val rating = obj.optDouble("vote_average", 0.0)
                        val year = (obj.optString("release_date", obj.optString("first_air_date", ""))).take(4)
                        val overview = obj.optString("overview", "")

                        val thumbUrl = when {
                            backdropPath.isNotBlank() && backdropPath != "null" -> "https://image.tmdb.org/t/p/w780$backdropPath"
                            posterPath.isNotBlank() && posterPath != "null" -> "https://image.tmdb.org/t/p/w500$posterPath"
                            else -> ""
                        }

                        val itemId = "$currentProviderId:$mediaType:$tmdbId"
                        val studioBrand = com.example.util.ChannelLogoHelper.getProductionCompanyForTitle(title, mediaType == "tv")
                        val uploader = studioBrand.brandName.ifBlank { if (year.isNotBlank()) "$sourceName • $year" else sourceName }
                        val studioAvatar = studioBrand.logoUrls.firstOrNull()

                        items.add(
                            VideoItem(
                                id = itemId,
                                title = title,
                                uploaderName = uploader,
                                uploaderAvatarUrl = studioAvatar,
                                durationSeconds = -1L,
                                viewCount = (obj.optInt("vote_count", 0) * 100L).coerceAtLeast(1000L),
                                uploadDate = year,
                                thumbnailUrl = thumbUrl,
                                description = overview,
                                tags = listOf(sourceName, "TMDB", if (mediaType == "tv") "series" else "movie", "cinema", "hls"),
                                providerId = currentProviderId
                            )
                        )
                        if (items.size >= limit) break
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load TMDB Embed home feed: ${e.message}", e)
        }
        items
    }

    suspend fun search(
        query: String,
        limit: Int = 20,
        page: Int = 1,
        specificSource: TMDBEmbedSource? = null,
        context: Context? = null
    ): List<VideoItem> = withContext(Dispatchers.IO) {
        val clean = query.replace("$PROVIDER_ID:", "", ignoreCase = true)
            .replace("tmdb_embed:", "", ignoreCase = true)
            .replace("tmdb:", "", ignoreCase = true)
            .let { q ->
                var res = q
                for (s in TMDBEmbedSource.allSources) {
                    res = res.replace("tmdb_${s.id}:", "", ignoreCase = true)
                }
                res
            }
            .trim()
        if (clean.isBlank()) return@withContext emptyList()

        val activeSource = specificSource ?: (context?.let { TMDBEmbedConfig.getDefaultSource(it) } ?: TMDBEmbedSource.fromId(TMDBEmbedConfig.cachedDefaultSourceName) ?: TMDBEmbedSource.VIXSRC)
        val currentProviderId = if (specificSource != null) "tmdb_${specificSource.id}" else PROVIDER_ID
        val sourceName = activeSource.displayName

        val items = mutableListOf<VideoItem>()
        try {
            val apiKey = AppConfig.TMDB_API_KEY
            val encodedQuery = URLEncoder.encode(clean, "UTF-8")
            val url = "https://api.themoviedb.org/3/search/multi?api_key=$apiKey&query=$encodedQuery&page=$page"

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .build()

            val body = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
            if (!body.isNullOrBlank()) {
                val json = JSONObject(body)
                val results = json.optJSONArray("results")
                if (results != null) {
                    for (i in 0 until results.length()) {
                        val obj = results.optJSONObject(i) ?: continue
                        val mediaType = obj.optString("media_type", "movie")
                        if (mediaType != "movie" && mediaType != "tv") continue

                        val tmdbId = obj.optInt("id")
                        val title = obj.optString("title", obj.optString("name", clean))
                        val posterPath = obj.optString("poster_path", "")
                        val backdropPath = obj.optString("backdrop_path", "")
                        val rating = obj.optDouble("vote_average", 0.0)
                        val year = (obj.optString("release_date", obj.optString("first_air_date", ""))).take(4)
                        val overview = obj.optString("overview", "")

                        val thumbUrl = when {
                            backdropPath.isNotBlank() && backdropPath != "null" -> "https://image.tmdb.org/t/p/w780$backdropPath"
                            posterPath.isNotBlank() && posterPath != "null" -> "https://image.tmdb.org/t/p/w500$posterPath"
                            else -> ""
                        }

                        val itemId = "$currentProviderId:$mediaType:$tmdbId"
                        val studioBrand = com.example.util.ChannelLogoHelper.getProductionCompanyForTitle(title, mediaType == "tv")
                        val uploader = studioBrand.brandName.ifBlank { if (year.isNotBlank()) "$sourceName • $year" else sourceName }
                        val studioAvatar = studioBrand.logoUrls.firstOrNull()

                        items.add(
                            VideoItem(
                                id = itemId,
                                title = title,
                                uploaderName = uploader,
                                uploaderAvatarUrl = studioAvatar,
                                durationSeconds = -1L,
                                viewCount = (obj.optInt("vote_count", 0) * 100L).coerceAtLeast(1000L),
                                uploadDate = year,
                                thumbnailUrl = thumbUrl,
                                description = overview,
                                tags = listOf(sourceName, "TMDB", if (mediaType == "tv") "series" else "movie", "cinema", "hls"),
                                providerId = currentProviderId
                            )
                        )
                        if (items.size >= limit) break
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Search failed for TMDB Embed query '$clean': ${e.message}", e)
        }
        items
    }

    suspend fun getStreamData(urlOrId: String, context: Context?, specificSource: TMDBEmbedSource? = null): StreamData? = withContext(Dispatchers.IO) {
        val appContext = context ?: return@withContext null
        try {
            // Parse TMDB ID and media info
            // Formats supported:
            // "tmdb_vixsrc:movie:550"
            // "tmdb_embed:movie:550"
            // "tmdb_embed:tv:1399:1:1"
            // "tv_1399_s2_e5"
            // "tv_1399"
            // "movie_550"
            // "550"
            var mediaType = "movie"
            var tmdbId = ""
            var season = 1
            var episode = 1

            var detectedSource = specificSource
            if (detectedSource == null) {
                for (s in TMDBEmbedSource.allSources) {
                    if (urlOrId.startsWith("tmdb_${s.id}:", ignoreCase = true)) {
                        detectedSource = s
                        break
                    }
                }
            }

            var clean = urlOrId
            for (s in TMDBEmbedSource.allSources) {
                clean = clean.removePrefix("tmdb_${s.id}:")
            }
            clean = clean.removePrefix("tmdb_embed:").removePrefix("tmdb:").removePrefix("decryptor:").removePrefix("vidsrc:")

            // Extract season/episode if present in any format like _s2_e5, s2e5, S01E03
            val seEpMatch = Regex("""(?i)[_s](\d+)[_e](\d+)""").find(clean)
                ?: Regex("""(?i)[sS](\d+)[eE](\d+)""").find(clean)
            if (seEpMatch != null) {
                mediaType = "tv"
                season = seEpMatch.groupValues[1].toIntOrNull() ?: 1
                episode = seEpMatch.groupValues[2].toIntOrNull() ?: 1
            }

            val parts = clean.split(":")
            when {
                parts.size >= 4 && parts[0] == "tv" -> {
                    mediaType = "tv"
                    tmdbId = parts[1]
                    season = parts[2].toIntOrNull() ?: season
                    episode = parts[3].toIntOrNull() ?: episode
                }
                parts.size >= 2 && (parts[0] == "movie" || parts[0] == "tv") -> {
                    mediaType = parts[0]
                    tmdbId = parts[1]
                    if (parts.size >= 3) {
                        season = parts[2].toIntOrNull() ?: season
                    }
                    if (parts.size >= 4) {
                        episode = parts[3].toIntOrNull() ?: episode
                    }
                }
                clean.startsWith("tv_") -> {
                    mediaType = "tv"
                    val sub = clean.removePrefix("tv_")
                    tmdbId = sub.substringBefore("_")
                }
                clean.startsWith("movie_") -> {
                    mediaType = "movie"
                    tmdbId = clean.removePrefix("movie_")
                }
                parts.size == 1 && parts[0].all { it.isDigit() } -> {
                    tmdbId = parts[0]
                }
                else -> {
                    val numMatch = Regex("""\b(\d{3,8})\b""").find(clean)
                    if (numMatch != null) {
                        tmdbId = numMatch.groupValues[1]
                        if (clean.contains("/tv/") || clean.contains("tv") || clean.contains("series")) mediaType = "tv"
                    }
                }
            }

            if (tmdbId.isBlank()) {
                Log.w(TAG, "Cannot extract TMDB ID from $urlOrId")
                return@withContext null
            }

            // Fetch TMDB metadata
            val apiKey = AppConfig.TMDB_API_KEY
            val tmdbUrl = "https://api.themoviedb.org/3/$mediaType/$tmdbId?api_key=$apiKey&append_to_response=external_ids"
            val tmdbReq = Request.Builder()
                .url(tmdbUrl)
                .header("User-Agent", "Mozilla/5.0")
                .build()

            var title = "TMDB Media ($tmdbId)"
            var year = ""
            var backdropUrl: String? = null
            var overview = ""
            var imdbId: String? = null

            try {
                httpClient.newCall(tmdbReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string()
                        if (!body.isNullOrBlank()) {
                            val json = JSONObject(body)
                            title = json.optString("title", json.optString("name", title))
                            year = (json.optString("release_date", json.optString("first_air_date", ""))).take(4)
                            val bPath = json.optString("backdrop_path", "")
                            if (bPath.isNotBlank() && bPath != "null") {
                                backdropUrl = "https://image.tmdb.org/t/p/w1280$bPath"
                            }
                            overview = json.optString("overview", "")
                            val ext = json.optJSONObject("external_ids")
                            if (ext != null) {
                                imdbId = ext.optString("imdb_id", null)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "TMDB metadata fetch failed: ${e.message}")
            }

            val request = TMDBMediaRequest(
                tmdbId = tmdbId,
                mediaType = mediaType,
                season = season,
                episode = episode,
                title = title,
                year = year,
                imdbId = imdbId
            )

            // Step 1: Resolve streams through TMDBEmbedExtractorEngine
            var streamOptions = TMDBEmbedExtractorEngine.resolveStreamOptions(
                context = appContext,
                request = request,
                specificSource = detectedSource
            ).toMutableList()

            // Step 2: Multi-Server VidSrc Cloud Fallback
            if (streamOptions.isEmpty()) {
                Log.i(TAG, "Executing VidSrc multi-server fallback for $title ($tmdbId)")
                try {
                    val vsStreams = com.example.extractor.vidsrc.VidSrcStreamExtractor.resolveMultiServerOptions(
                        context = appContext,
                        tmdbIdOrUrl = tmdbId,
                        mediaType = mediaType,
                        season = season,
                        episode = episode,
                        title = title,
                        providerName = detectedSource?.displayName ?: "TMDB Cloud"
                    )
                    if (vsStreams.isNotEmpty()) {
                        streamOptions.addAll(vsStreams)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "VidSrc fallback note: ${e.message}")
                }
            }

            // Step 3: Decryptor / Nxsha Multi-Server Fallback
            if (streamOptions.isEmpty()) {
                Log.i(TAG, "Executing Decryptor multi-server fallback for $title ($tmdbId)")
                try {
                    val decResult = com.example.decryptor.DecryptorProviderClient.extract(
                        context = appContext,
                        tmdbIdOrUrl = tmdbId,
                        mediaType = mediaType,
                        season = season,
                        episode = episode,
                        title = title
                    )
                    if (decResult.success && decResult.servers.isNotEmpty()) {
                        decResult.servers.forEach { srv ->
                            val playUrl = srv.effectivePlayableUrl
                            if (playUrl.isNotBlank() && (playUrl.contains(".m3u8") || playUrl.contains(".mp4") || playUrl.contains("/stream"))) {
                                streamOptions.add(
                                    PlayableStreamOption(
                                        qualityLabel = "[TMDB] ${srv.name} • ${srv.quality}",
                                        format = if (playUrl.contains(".m3u8")) "hls" else "mp4",
                                        isMuxed = true,
                                        videoUrl = playUrl,
                                        providerType = ProviderType.DIRECT,
                                        headers = srv.headers,
                                        sourceName = srv.name,
                                        qualityCategory = srv.quality,
                                        releaseTitle = "$title [${srv.name}]",
                                        serverStatus = srv.status
                                    )
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Decryptor fallback note: ${e.message}")
                }
            }

            // Step 4: High-speed direct fallback via Vega cinema engine
            if (streamOptions.isEmpty() && title.isNotBlank()) {
                try {
                    val searchList = com.example.vega.VegaProviderClient.search("vegacloud", title)
                    for (item in searchList) {
                        val res = com.example.vega.VegaProviderClient.resolveFullVegaPlayback(item.providerId, item.link)
                        if (res.success && res.streams.isNotEmpty()) {
                            for (st in res.streams) {
                                streamOptions.add(
                                    PlayableStreamOption(
                                        qualityLabel = "[TMDB Cloud] ${st.server} • ${st.quality}",
                                        format = st.format.lowercase(),
                                        isMuxed = true,
                                        videoUrl = st.url,
                                        providerType = ProviderType.DIRECT,
                                        headers = st.headers,
                                        sourceName = "TMDB Cloud",
                                        qualityCategory = st.quality,
                                        releaseTitle = "$title [${st.server}]"
                                    )
                                )
                            }
                            break
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Vega direct fallback note: ${e.message}")
                }
            }

            // Step 5: Official TMDB YouTube HD Trailer / Preview Fallback (Guaranteed Playback)
            if (streamOptions.isEmpty()) {
                Log.i(TAG, "Fetching official TMDB preview for $title ($tmdbId)")
                try {
                    val vUrl = "https://api.themoviedb.org/3/$mediaType/$tmdbId/videos?api_key=$apiKey"
                    val vReq = Request.Builder().url(vUrl).header("User-Agent", "Mozilla/5.0").build()
                    val vBody = httpClient.newCall(vReq).execute().use { vResp ->
                        if (vResp.isSuccessful) vResp.body?.string().orEmpty() else ""
                    }
                    if (vBody.contains("results")) {
                        val vResults = JSONObject(vBody).optJSONArray("results")
                        if (vResults != null && vResults.length() > 0) {
                            for (i in 0 until vResults.length()) {
                                val vObj = vResults.optJSONObject(i) ?: continue
                                val site = vObj.optString("site")
                                val key = vObj.optString("key")
                                if (site.equals("YouTube", ignoreCase = true) && key.isNotBlank()) {
                                    val ytRes = YouTubeExtractorHelper.resolveStream("https://www.youtube.com/watch?v=$key", appContext, "youtube")
                                    if (ytRes is YouTubeExtractorHelper.ExtractionResult.Success) {
                                        ytRes.streamData.availableStreamOptions.forEach { opt ->
                                            streamOptions.add(
                                                opt.copy(
                                                    qualityLabel = "[TMDB Preview] ${opt.qualityLabel}",
                                                    sourceName = "TMDB Preview"
                                                )
                                            )
                                        }
                                        break
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Official preview fallback note: ${e.message}")
                }
            }

            // Strictly filter out any raw magnets or embed webview URLs to ensure native ExoPlayer playback
            streamOptions = streamOptions.filter { opt ->
                val vUrl = opt.videoUrl ?: opt.videoStream?.url ?: ""
                vUrl.isNotBlank() && !vUrl.startsWith("magnet:") && !vUrl.contains("/embed/")
            }.toMutableList()

            if (streamOptions.isEmpty()) {
                Log.w(TAG, "No playable streams found for $title across TMDB Embed sources")
                return@withContext null
            }

            val primaryOption = streamOptions.first()
            val allCaptions = mutableListOf<CaptionOption>()
            for (opt in streamOptions) {
                for (cap in opt.subtitles) {
                    if (allCaptions.none { it.url == cap.url }) {
                        allCaptions.add(cap)
                    }
                }
            }

            val effectiveProviderId = if (detectedSource != null) "tmdb_${detectedSource.id}" else PROVIDER_ID
            val sourceLabel = if (primaryOption.detectedSourceName.isNotBlank()) primaryOption.detectedSourceName else (detectedSource?.displayName ?: "TMDB Embed")

            StreamData(
                videoId = urlOrId,
                videoUrl = primaryOption.videoUrl ?: "",
                title = if (mediaType == "tv") "$title S${season}E${episode}" else title,
                channelName = sourceLabel,
                thumbnailUrl = backdropUrl,
                description = overview,
                availableStreamOptions = streamOptions,
                selectedStreamOption = primaryOption,
                hlsUrl = if (primaryOption.format.equals("hls", ignoreCase = true) || primaryOption.videoUrl?.contains(".m3u8") == true) primaryOption.videoUrl else null,
                captionOptions = allCaptions,
                providerId = effectiveProviderId,
                providerType = ProviderType.TMDB_EMBED,
                headers = primaryOption.headers,
                tags = listOf(sourceLabel, "TMDB", mediaType, "cinema", if (mediaType == "tv") "series" else "movie")
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error in getStreamData: ${e.message}", e)
            null
        }
    }
}
