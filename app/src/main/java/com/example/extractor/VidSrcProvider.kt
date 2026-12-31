package com.example.extractor

import android.content.Context
import android.util.Log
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

/**
 * Enterprise VidSrc Provider for Butterfly.
 *
 * Provides a dedicated movie & series streaming source that resolves
 * directly across VidSrc.to, VidSrc.me, and VidSrc.sbs fast mirrors.
 */
object VidSrcProvider {

    private const val TAG = "VidSrcProvider"
    const val PROVIDER_ID = "vidsrc"

    private val httpClient: OkHttpClient by lazy {
        com.example.util.NetworkManager.scraperClient.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val CURATED_VIDSRC_ITEMS = listOf(
        Triple("550", "Fight Club", "https://image.tmdb.org/t/p/w780/hZkgoQYus5vegHoetLkCJzb17zJ.jpg"),
        Triple("299536", "Avengers: Infinity War", "https://image.tmdb.org/t/p/w780/bOGkgRGdhrBYJSLpXaxhXVstddV.jpg"),
        Triple("299534", "Avengers: Endgame", "https://image.tmdb.org/t/p/w780/orjiB3oal9aqqHGqZ0neTT0MyQI.jpg"),
        Triple("155", "The Dark Knight", "https://image.tmdb.org/t/p/w780/dqK9Hag1054tghRQSqLSfrkvQnA.jpg"),
        Triple("680", "Pulp Fiction", "https://image.tmdb.org/t/p/w780/suaEOtk1N1sgg2MTM7oZd2cfVp3.jpg"),
        Triple("24428", "The Avengers", "https://image.tmdb.org/t/p/w780/9BBTo63ANSmhC4e6r62OJFuK2GL.jpg")
    )

    suspend fun getHome(page: Int = 1, limit: Int = 25): List<VideoItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<VideoItem>()
        try {
            val apiKey = AppConfig.TMDB_API_KEY
            val url = "https://api.themoviedb.org/3/movie/popular?api_key=$apiKey&page=$page"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0")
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
                        val tmdbId = obj.optInt("id")
                        val title = obj.optString("title", "Popular Movie")
                        val backdropPath = obj.optString("backdrop_path").takeIf { it.isNotBlank() && it != "null" }
                        val posterPath = obj.optString("poster_path").takeIf { it.isNotBlank() && it != "null" }
                        val thumbUrl = backdropPath?.let { "https://image.tmdb.org/t/p/w780$it" }
                            ?: posterPath?.let { "https://image.tmdb.org/t/p/w500$it" }
                            ?: ""
                        val releaseDate = obj.optString("release_date", "2025")
                        val year = if (releaseDate.length >= 4) releaseDate.take(4) else "2025"
                        val voteAvg = obj.optDouble("vote_average", 7.8)
                        val overview = obj.optString("overview", "")

                        val studioBrand = com.example.util.ChannelLogoHelper.getProductionCompanyForTitle(title, false)
                        val uploader = studioBrand.brandName.ifBlank { "VidSrc • $year • ★${String.format("%.1f", voteAvg)}" }
                        val studioAvatar = studioBrand.logoUrls.firstOrNull()

                        items.add(
                            VideoItem(
                                id = "vidsrc:movie:$tmdbId",
                                title = title,
                                uploaderName = uploader,
                                uploaderAvatarUrl = studioAvatar,
                                thumbnailUrl = thumbUrl,
                                uploadDate = releaseDate,
                                providerId = PROVIDER_ID,
                                description = overview
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error loading VidSrc home items: ${e.message}")
        }

        if (items.isEmpty()) {
            CURATED_VIDSRC_ITEMS.forEach { (tmdbId, title, thumb) ->
                val studioBrand = com.example.util.ChannelLogoHelper.getProductionCompanyForTitle(title, false)
                val uploader = studioBrand.brandName.ifBlank { "VidSrc Cloud Stream" }
                val studioAvatar = studioBrand.logoUrls.firstOrNull()
                items.add(
                    VideoItem(
                        id = "vidsrc:movie:$tmdbId",
                        title = title,
                        uploaderName = uploader,
                        uploaderAvatarUrl = studioAvatar,
                        thumbnailUrl = thumb,
                        providerId = PROVIDER_ID,
                        description = "VidSrc HD multi-mirror cloud playback."
                    )
                )
            }
        }

        return@withContext items.take(limit)
    }

    suspend fun search(query: String, limit: Int = 25, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val clean = query.replace("vidsrc:", "", ignoreCase = true).trim()
        if (clean.isBlank() || clean.equals("all", ignoreCase = true)) {
            return@withContext getHome(page, limit)
        }

        val items = mutableListOf<VideoItem>()
        try {
            val apiKey = AppConfig.TMDB_API_KEY
            val encodedQuery = URLEncoder.encode(clean, "UTF-8")
            val url = "https://api.themoviedb.org/3/search/multi?api_key=$apiKey&query=$encodedQuery&page=$page"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0")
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

                        val id = obj.optInt("id")
                        val title = if (mediaType == "tv") obj.optString("name", "TV Series") else obj.optString("title", "Movie")
                        val backdropPath = obj.optString("backdrop_path").takeIf { it.isNotBlank() && it != "null" }
                        val posterPath = obj.optString("poster_path").takeIf { it.isNotBlank() && it != "null" }
                        val thumbUrl = backdropPath?.let { "https://image.tmdb.org/t/p/w780$it" }
                            ?: posterPath?.let { "https://image.tmdb.org/t/p/w500$it" }
                            ?: ""
                        val releaseDate = obj.optString(if (mediaType == "tv") "first_air_date" else "release_date", "2025")
                        val year = if (releaseDate.length >= 4) releaseDate.take(4) else "2025"
                        val overview = obj.optString("overview", "")

                        val studioBrand = com.example.util.ChannelLogoHelper.getProductionCompanyForTitle(title, mediaType == "tv")
                        val uploader = studioBrand.brandName.ifBlank { "VidSrc • $year • ${mediaType.uppercase()}" }
                        val studioAvatar = studioBrand.logoUrls.firstOrNull()

                        items.add(
                            VideoItem(
                                id = "vidsrc:$mediaType:$id",
                                title = title,
                                uploaderName = uploader,
                                uploaderAvatarUrl = studioAvatar,
                                thumbnailUrl = thumbUrl,
                                uploadDate = releaseDate,
                                providerId = PROVIDER_ID,
                                description = overview
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error in VidSrc search: ${e.message}")
        }

        if (items.isEmpty()) {
            return@withContext getHome(page, limit).filter { it.title.contains(clean, ignoreCase = true) }
        }

        return@withContext items.take(limit)
    }

    suspend fun getStreamData(urlOrId: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val clean = urlOrId.trim()
        val parts = clean.split(":")
        val isTv = clean.contains(":tv:", ignoreCase = true) ||
                clean.startsWith("tv:", ignoreCase = true) ||
                clean.contains("tv_") ||
                parts.any { it.equals("tv", ignoreCase = true) }

        val tmdbId: String
        val season: Int
        val episode: Int

        if (isTv && parts.size >= 5) {
            tmdbId = parts[2].trim()
            season = parts[3].toIntOrNull() ?: 1
            episode = parts[4].toIntOrNull() ?: 1
        } else if (isTv && parts.size == 4) {
            tmdbId = parts[2].trim()
            season = parts[3].toIntOrNull() ?: 1
            episode = 1
        } else if (isTv && parts.size == 3 && parts[1].equals("tv", ignoreCase = true)) {
            tmdbId = parts[2].trim()
            season = 1
            episode = 1
        } else if (!isTv && parts.size >= 3 && parts[1].equals("movie", ignoreCase = true)) {
            tmdbId = parts[2].trim()
            season = 1
            episode = 1
        } else if (parts.size == 2 && parts[1].all { it.isDigit() }) {
            tmdbId = parts[1].trim()
            season = 1
            episode = 1
        } else {
            val tvMatch = Regex("""tv[_\:](\d+)[_\:](\d+)[_\:](\d+)""").find(clean)
            if (tvMatch != null) {
                tmdbId = tvMatch.groupValues[1]
                season = tvMatch.groupValues[2].toIntOrNull() ?: 1
                episode = tvMatch.groupValues[3].toIntOrNull() ?: 1
            } else {
                val digitParts = parts.filter { it.all { c -> c.isDigit() } && it.isNotEmpty() }
                tmdbId = digitParts.firstOrNull() ?: Regex("""\d+""").find(clean)?.value ?: "550"
                season = if (digitParts.size >= 2 && isTv) digitParts[1].toIntOrNull() ?: 1 else 1
                episode = if (digitParts.size >= 3 && isTv) digitParts[2].toIntOrNull() ?: 1 else 1
            }
        }

        var mediaTitle = "VidSrc Media ($tmdbId)"
        var mediaDesc = "High-speed VidSrc multi-server stream"
        var thumbUrl: String? = null
        try {
            val apiKey = AppConfig.TMDB_API_KEY
            val mType = if (isTv) "tv" else "movie"
            val req = Request.Builder()
                .url("https://api.themoviedb.org/3/$mType/$tmdbId?api_key=$apiKey")
                .header("User-Agent", "Mozilla/5.0")
                .build()
            val body = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
            if (!body.isNullOrBlank()) {
                val json = JSONObject(body)
                mediaTitle = json.optString(if (isTv) "name" else "title", mediaTitle)
                mediaDesc = json.optString("overview", mediaDesc)
                val bp = json.optString("backdrop_path").takeIf { it.isNotBlank() && it != "null" }
                val pp = json.optString("poster_path").takeIf { it.isNotBlank() && it != "null" }
                thumbUrl = bp?.let { "https://image.tmdb.org/t/p/w780$it" } ?: pp?.let { "https://image.tmdb.org/t/p/w500$it" }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query TMDB details for VidSrc: ${e.message}")
        }

        val options = com.example.extractor.vidsrc.VidSrcStreamExtractor.resolveMultiServerOptions(
            context = context,
            tmdbIdOrUrl = tmdbId,
            mediaType = if (isTv) "tv" else "movie",
            season = season,
            episode = episode,
            title = mediaTitle,
            providerName = "VidSrc"
        ).toMutableList()

        // Fallback: Real Direct Cloud & Multi-Source Streams (Vidlink, Showbox, Videasy, Torrent)
        if (options.isEmpty() && context != null) {
            try {
                val tmdbReq = com.example.extractor.tmdbembed.TMDBMediaRequest(
                    tmdbId = tmdbId,
                    mediaType = if (isTv) "tv" else "movie",
                    title = mediaTitle,
                    season = season,
                    episode = episode
                )
                val extraStreams = com.example.extractor.tmdbembed.TMDBEmbedExtractorEngine.resolveStreamOptions(context, tmdbReq)
                extraStreams.forEach { opt ->
                    options.add(
                        opt.copy(
                            qualityLabel = "[VidSrc] ${opt.qualityLabel}",
                            sourceName = "VidSrc Cloud"
                        )
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Multi-source direct resolution error for VidSrc: ${e.message}")
            }
        }

        if (options.isEmpty()) {
            Log.w(TAG, "No playable stream options available for VidSrc ($clean)")
            return@withContext null
        }

        return@withContext StreamData(
            videoId = clean,
            title = mediaTitle,
            channelName = "VidSrc Cloud",
            channelAvatarUrl = "https://vidsrc.to/favicon.ico",
            description = mediaDesc,
            thumbnailUrl = thumbUrl,
            availableStreamOptions = options,
            selectedStreamOption = options.first(),
            providerId = PROVIDER_ID,
            providerType = ProviderType.DIRECT
        )
    }
}
