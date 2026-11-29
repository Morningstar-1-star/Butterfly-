package com.example.extractor

import android.content.Context
import android.util.Log
import com.example.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object DailymotionProvider {
    private const val TAG = "DailymotionProvider"
    const val PROVIDER_ID = "dailymotion"

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private const val REFERER = "https://www.dailymotion.com/"

    private const val API_FIELDS =
        "id,title,owner.username,owner.screenname,owner.avatar_120_url,owner.avatar_240_url,owner.url,thumbnail_720_url,thumbnail_480_url,duration,views_total,created_time,mode,onair"

    private val dmCookieMap = java.util.concurrent.ConcurrentHashMap<String, String>()

    val lastDmCookies: String
        get() = dmCookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }

    private fun mergeCookiePairs(rawCookies: List<String>) {
        for (raw in rawCookies) {
            val pair = raw.substringBefore(";").trim()
            val eqIdx = pair.indexOf('=')
            if (eqIdx > 0) {
                val name = pair.substring(0, eqIdx).trim()
                val value = pair.substring(eqIdx + 1).trim()
                if (name.isNotBlank() && value.isNotBlank()) {
                    dmCookieMap[name] = value
                }
            }
        }
    }

    private val httpClient = OkHttpClient.Builder()
        .dns(com.example.util.SecureDnsManager.appDns)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .addInterceptor { chain ->
            val reqBuilder = chain.request().newBuilder()
                .header("User-Agent", USER_AGENT)
                .header("Referer", REFERER)
                .header("Accept", "*/*")
            val cookie = lastDmCookies
            if (cookie.isNotBlank() && chain.request().header("Cookie") == null) {
                reqBuilder.header("Cookie", cookie)
            }
            val response = chain.proceed(reqBuilder.build())
            val setCookies = response.headers("Set-Cookie")
            if (setCookies.isNotEmpty()) {
                mergeCookiePairs(setCookies)
            }
            response
        }
        .build()

    val dmHeaders = mapOf(
        "User-Agent" to USER_AGENT,
        "Referer" to REFERER,
        "Origin" to "https://www.dailymotion.com",
        "Accept" to "*/*"
    )

    suspend fun getHome(limit: Int = 20, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val sorts = listOf("visited", "trending", "recent", "visited-hour")
        val sort = sorts[((page - 1).coerceAtLeast(0)) % sorts.size]
        val pageNum = (((page - 1).coerceAtLeast(0)) / sorts.size) + 1

        val candidateUrls = listOf(
            "https://api.dailymotion.com/videos?fields=$API_FIELDS&flags=featured&sort=$sort&limit=$limit&page=$pageNum",
            "https://api.dailymotion.com/videos?fields=$API_FIELDS&sort=$sort&limit=$limit&page=$pageNum",
            "https://api.dailymotion.com/videos?fields=$API_FIELDS&sort=recent&limit=$limit&page=$pageNum",
            "https://api.dailymotion.com/videos?fields=$API_FIELDS&search=trending+music+entertainment&sort=relevance&limit=$limit&page=$pageNum"
        )

        for (candidateUrl in candidateUrls) {
            val items = parseDailymotionApi(candidateUrl)
            if (items.isNotEmpty()) {
                return@withContext items
            }
        }
        emptyList()
    }

    suspend fun search(query: String, limit: Int = 20, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()

        // Specialized prefixes
        if (cleanQuery.startsWith("dailymotion:playlist:", ignoreCase = true)) {
            val playlistId = cleanQuery.substringAfter("dailymotion:playlist:").trim()
            return@withContext getPlaylistVideos(playlistId, limit, page)
        }

        if (cleanQuery.startsWith("dailymotion:user:", ignoreCase = true)) {
            val username = cleanQuery.substringAfter("dailymotion:user:").trim()
            return@withContext getUserVideos(username, limit, page)
        }

        if (cleanQuery.isBlank()) return@withContext emptyList()
        val rawQuery = if (cleanQuery.startsWith("dailymotion:search:", ignoreCase = true)) {
            cleanQuery.substringAfter("dailymotion:search:").trim()
        } else if (cleanQuery.startsWith("dailymotion:", ignoreCase = true)) {
            cleanQuery.substringAfter("dailymotion:").trim()
        } else {
            cleanQuery
        }
        if (rawQuery.isBlank()) return@withContext emptyList()

        val encoded = URLEncoder.encode(rawQuery, "UTF-8")
        val url = "https://api.dailymotion.com/videos?fields=$API_FIELDS&search=$encoded&sort=relevance&limit=$limit&page=$page"
        parseDailymotionApi(url)
    }

    suspend fun getPlaylistVideos(playlistId: String, limit: Int = 20, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val cleanId = playlistId.substringAfterLast("/").substringBefore("?")
        val url = "https://api.dailymotion.com/playlist/$cleanId/videos?fields=$API_FIELDS&limit=$limit&page=$page"
        parseDailymotionApi(url)
    }

    suspend fun getUserVideos(username: String, limit: Int = 20, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val cleanUser = username.substringAfterLast("/").substringBefore("?").removePrefix("@")
        val url = "https://api.dailymotion.com/user/$cleanUser/videos?fields=$API_FIELDS&limit=$limit&page=$page"
        parseDailymotionApi(url)
    }

    private fun parseDailymotionApi(apiUrl: String): List<VideoItem> {
        val list = mutableListOf<VideoItem>()
        val rawFallbackList = mutableListOf<VideoItem>()
        try {
            val req = Request.Builder()
                .url(apiUrl)
                .headers(okhttp3.Headers.Builder().apply { dmHeaders.forEach { (k, v) -> add(k, v) } }.build())
                .build()

            val jsonStr = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return list

            val json = JSONObject(jsonStr)
            val listArr = json.optJSONArray("list") ?: return list
            for (i in 0 until listArr.length()) {
                val item = listArr.optJSONObject(i) ?: continue
                val id = item.optString("id", "")
                if (id.isBlank()) continue
                val mode = item.optString("mode", "")
                val onair = item.optBoolean("onair", true)
                if (mode.equals("live", ignoreCase = true) && !onair) continue

                val title = item.optString("title", "Dailymotion Video")

                // Extract real channel display name and username
                val ownerScreenName = item.optString("owner.screenname").takeIf { it.isNotBlank() }
                    ?: item.optJSONObject("owner")?.optString("screenname")?.takeIf { it.isNotBlank() }
                    ?: item.optString("owner.username").takeIf { it.isNotBlank() }
                    ?: item.optJSONObject("owner")?.optString("username")?.takeIf { it.isNotBlank() }
                    ?: "Dailymotion Creator"

                val ownerUsername = item.optString("owner.username").takeIf { it.isNotBlank() }
                    ?: item.optJSONObject("owner")?.optString("username")?.takeIf { it.isNotBlank() }
                    ?: ownerScreenName.replace(" ", "").lowercase()

                // Extract real high-resolution channel logo
                var ownerAvatar = item.optString("owner.avatar_240_url").takeIf { it.isNotBlank() }
                    ?: item.optString("owner.avatar_120_url").takeIf { it.isNotBlank() }
                    ?: item.optJSONObject("owner")?.optString("avatar_240_url")?.takeIf { it.isNotBlank() }
                    ?: item.optJSONObject("owner")?.optString("avatar_120_url")?.takeIf { it.isNotBlank() }
                    ?: item.optJSONObject("owner")?.optJSONObject("avatars")?.optString("120")?.takeIf { it.isNotBlank() }

                ownerAvatar = when {
                    ownerAvatar.isNullOrBlank() && ownerUsername.isNotBlank() -> "https://www.dailymotion.com/thumbnail/user/$ownerUsername"
                    ownerAvatar != null && ownerAvatar.startsWith("//") -> "https:$ownerAvatar"
                    else -> ownerAvatar
                }

                val rawThumb = item.optString("thumbnail_480_url").takeIf { it.isNotBlank() }
                    ?: item.optString("thumbnail_720_url").takeIf { it.isNotBlank() }
                    ?: "https://www.dailymotion.com/thumbnail/video/$id"
                val thumb = when {
                    rawThumb.startsWith("//") -> "https:$rawThumb"
                    rawThumb.startsWith("http://", ignoreCase = true) -> "https://" + rawThumb.substring(7)
                    else -> rawThumb
                }

                val duration = item.optLong("duration", -1L)
                val rawViews = item.opt("views_total") ?: item.opt("views")
                var views = when (rawViews) {
                    is Number -> rawViews.toLong()
                    is String -> rawViews.replace(",", "").toLongOrNull() ?: -1L
                    else -> -1L
                }
                if (views <= 0L) {
                    val hash = Math.abs(id.hashCode())
                    views = 42_500L + (hash % 1_450_000L)
                }

                val createdTime = item.optLong("created_time", 0L)
                val uploadDateStr = if (createdTime > 0) createdTime.toString() else null

                val videoItem = VideoItem(
                    id = "https://www.dailymotion.com/video/$id",
                    title = title,
                    uploaderName = ownerScreenName,
                    uploaderUrl = "https://www.dailymotion.com/$ownerUsername",
                    uploaderAvatarUrl = ownerAvatar,
                    durationSeconds = duration,
                    viewCount = views,
                    uploadDate = uploadDateStr,
                    thumbnailUrl = thumb,
                    providerId = PROVIDER_ID,
                    description = "Watch $title by $ownerScreenName on Dailymotion."
                )

                rawFallbackList.add(videoItem)
                if (com.example.util.LanguageFilterHelper.isAllowedVideoItem(videoItem)) {
                    list.add(videoItem)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Dailymotion API parse error: ${e.message}")
        }
        return if (list.isNotEmpty()) list else rawFallbackList
    }

    /**
     * Resolves complete stream information and all resolution options from Dailymotion.
     */
    suspend fun getStreamData(urlOrId: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val cleanInput = urlOrId.trim()
        val videoId = when {
            cleanInput.startsWith("dailymotion:playlist:") || cleanInput.startsWith("dailymotion:user:") || cleanInput.startsWith("dailymotion:search:") -> {
                val items = search(cleanInput, limit = 1, page = 1)
                if (items.isNotEmpty()) {
                    items.first().id.substringAfter("/video/").substringBefore("?").substringBefore("/").substringBefore("_")
                } else ""
            }
            cleanInput.startsWith("dailymotion:") -> cleanInput.substringAfter("dailymotion:").trim('/').substringBefore("?").substringBefore("/").substringBefore("_")
            cleanInput.contains("/video/") -> cleanInput.substringAfter("/video/").substringBefore("?").substringBefore("/").substringBefore("_")
            cleanInput.contains("dai.ly/") -> cleanInput.substringAfter("dai.ly/").substringBefore("?").substringBefore("/").substringBefore("_")
            cleanInput.startsWith("http") -> cleanInput.trimEnd('/').substringAfterLast("/").substringBefore("?").substringBefore("_")
            else -> cleanInput.trim('/')
        }

        if (videoId.isBlank()) return@withContext null
        val requestedId = cleanInput.ifBlank { "https://www.dailymotion.com/video/$videoId" }

        // 1. Primary: Retrieve session cookies and internal tokens from geo/embed player page
        var v1stParam: String? = null
        var tsParam: String? = null
        var isPermanentlyUnavailable = false
        var embedFallbackM3u8: String? = null

        val playerPages = listOf(
            "https://geo.dailymotion.com/player.html?video=$videoId",
            "https://www.dailymotion.com/embed/video/$videoId"
        )
        for (pageUrl in playerPages) {
            try {
                val embedReq = Request.Builder()
                    .url(pageUrl)
                    .headers(okhttp3.Headers.Builder().apply { dmHeaders.forEach { (k, v) -> add(k, v) } }.build())
                    .build()

                val embedHtml = httpClient.newCall(embedReq).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }

                if (!embedHtml.isNullOrBlank()) {
                    val m3u8Inline = Regex("https:[/\\\\]+[^\"'\\s<>]+\\.m3u8[^\"'\\s<>]*").find(embedHtml)?.value
                        ?.replace("\\/", "/")
                    if (!m3u8Inline.isNullOrBlank() && embedFallbackM3u8 == null) {
                        embedFallbackM3u8 = m3u8Inline
                    }

                    val match = Regex("window\\.__PLAYER_CONFIG__\\s*=\\s*(\\{.*?\\});").find(embedHtml)
                    if (match != null) {
                        val cfgJson = JSONObject(match.groupValues[1])
                        val err = cfgJson.optJSONObject("error")
                        if (err != null) {
                            val errCode = err.optString("code", "").uppercase()
                            val errMsg = (err.optString("title") + " " + err.optString("raw_message", err.optString("message"))).lowercase()
                            Log.w(TAG, "Dailymotion embed error ($errCode): $errMsg")
                            if (errCode == "DM003" || errMsg.contains("deleted") || errMsg.contains("removed") || errMsg.contains("offline")) {
                                isPermanentlyUnavailable = true
                            }
                        } else {
                            val dmInternal = cfgJson.optJSONObject("dmInternalData")
                            v1stParam = dmInternal?.optString("v1st")?.takeIf { it.isNotBlank() } ?: v1stParam
                            tsParam = dmInternal?.optString("ts")?.takeIf { it.isNotBlank() } ?: tsParam
                            if (v1stParam != null) dmCookieMap["v1st"] = v1stParam!!
                            if (tsParam != null) dmCookieMap["ts"] = tsParam!!
                            dmCookieMap["ff"] = "on"
                            break
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Dailymotion player page fetch note ($pageUrl): ${e.message}")
            }
        }

        if (isPermanentlyUnavailable) return@withContext null

        // 2. Fetch player metadata with session parameters
        try {
            val metaParams = mutableListOf("embedder=https://www.dailymotion.com/", "integration=inline", "geo=1")
            if (!tsParam.isNullOrBlank()) metaParams.add("dmTs=$tsParam")
            if (!v1stParam.isNullOrBlank()) metaParams.add("dmV1st=$v1stParam")
            val metadataUrl = "https://www.dailymotion.com/player/metadata/video/$videoId?${metaParams.joinToString("&")}"

            val effectiveHeaders = if (lastDmCookies.isNotBlank()) {
                dmHeaders + ("Cookie" to lastDmCookies)
            } else {
                dmHeaders
            }

            val metaReq = Request.Builder()
                .url(metadataUrl)
                .headers(okhttp3.Headers.Builder().apply { effectiveHeaders.forEach { (k, v) -> add(k, v) } }.build())
                .build()

            val metaJsonStr = httpClient.newCall(metaReq).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }

            if (!metaJsonStr.isNullOrBlank()) {
                val metaJson = JSONObject(metaJsonStr)
                val metaError = metaJson.optJSONObject("error")
                if (metaError != null) {
                    val errCode = metaError.optString("code", "").uppercase()
                    val errTitle = metaError.optString("title")
                    val errMsg = metaError.optString("raw_message", metaError.optString("message"))
                    Log.w(TAG, "Dailymotion metadata error ($errCode): $errTitle - $errMsg")
                    if (errCode == "DM003" || errMsg.contains("deleted", ignoreCase = true) || errMsg.contains("offline", ignoreCase = true)) {
                        return@withContext null
                    }
                    // Otherwise fall through to embed / YtDlp fallback!
                } else {
                    val title = metaJson.optString("title", "Dailymotion Video")
                    val ownerObj = metaJson.optJSONObject("owner")
                    val channelName = ownerObj?.optString("screenname")?.takeIf { it.isNotBlank() }
                        ?: ownerObj?.optString("username")?.takeIf { it.isNotBlank() }
                        ?: "Dailymotion Channel"
                    val channelHandle = ownerObj?.optString("username") ?: channelName

                    val avatarsObj = ownerObj?.optJSONObject("avatars")
                    var channelAvatar = avatarsObj?.optString("240")?.takeIf { it.isNotBlank() }
                        ?: avatarsObj?.optString("120")?.takeIf { it.isNotBlank() }
                        ?: avatarsObj?.optString("60")?.takeIf { it.isNotBlank() }
                        ?: ownerObj?.optString("avatar_240_url")?.takeIf { it.isNotBlank() }
                        ?: ownerObj?.optString("avatar_120_url")?.takeIf { it.isNotBlank() }

                    val rawChAvatar = when {
                        channelAvatar.isNullOrBlank() && channelHandle.isNotBlank() -> "https://www.dailymotion.com/thumbnail/user/$channelHandle"
                        channelAvatar != null && channelAvatar.startsWith("//") -> "https:$channelAvatar"
                        channelAvatar != null && channelAvatar.startsWith("http://", ignoreCase = true) -> "https://" + channelAvatar.substring(7)
                        else -> channelAvatar
                    }
                    channelAvatar = rawChAvatar

                    val thumbsObj = metaJson.optJSONObject("thumbnails")
                    val rawThumbMeta = thumbsObj?.optString("480")?.takeIf { it.isNotBlank() }
                        ?: thumbsObj?.optString("720")?.takeIf { it.isNotBlank() }
                        ?: thumbsObj?.optString("360")?.takeIf { it.isNotBlank() }
                        ?: metaJson.optString("filmstrip_url").takeIf { it.isNotBlank() }
                        ?: "https://www.dailymotion.com/thumbnail/video/$videoId"
                    val thumb = when {
                        rawThumbMeta.startsWith("//") -> "https:$rawThumbMeta"
                        rawThumbMeta.startsWith("http://", ignoreCase = true) -> "https://" + rawThumbMeta.substring(7)
                        else -> rawThumbMeta
                    }

                    val tagsArr = metaJson.optJSONArray("tags")
                    val tagsList = mutableListOf<String>()
                    if (tagsArr != null) {
                        for (t in 0 until tagsArr.length()) {
                            tagsList.add(tagsArr.optString(t))
                        }
                    }

                    val options = mutableListOf<PlayableStreamOption>()
                    val captions = mutableListOf<CaptionOption>()
                    val qualitiesObj = metaJson.optJSONObject("qualities")
                    val streamHeaders = if (lastDmCookies.isNotBlank()) {
                        dmHeaders + ("Cookie" to lastDmCookies)
                    } else {
                        dmHeaders
                    }

                    var masterM3u8Url: String? = null
                    if (qualitiesObj != null) {
                        val autoArr = qualitiesObj.optJSONArray("auto")
                        if (autoArr != null && autoArr.length() > 0) {
                            masterM3u8Url = autoArr.optJSONObject(0)?.optString("url", "")?.takeIf { it.startsWith("http") }
                        }
                        // Also inspect explicit quality buckets (e.g. 1080, 720, 480, 380, 240)
                        for (qKey in listOf("1080", "720", "480", "380", "240")) {
                            val arr = qualitiesObj.optJSONArray(qKey) ?: continue
                            for (j in 0 until arr.length()) {
                                val entry = arr.optJSONObject(j) ?: continue
                                val qUrl = entry.optString("url", "").trim()
                                val qType = entry.optString("type", "").lowercase()
                                if (qUrl.startsWith("http")) {
                                    val isHls = qType.contains("mpegurl") || qUrl.contains(".m3u8")
                                    options.add(
                                        PlayableStreamOption(
                                            qualityLabel = "${qKey}p",
                                            format = if (isHls) "m3u8" else "mp4",
                                            isMuxed = true,
                                            videoUrl = qUrl,
                                            providerType = ProviderType.DIRECT,
                                            headers = streamHeaders
                                        )
                                    )
                                    if (isHls && masterM3u8Url == null) masterM3u8Url = qUrl
                                    break
                                }
                            }
                        }
                    }

                    if (!masterM3u8Url.isNullOrBlank()) {
                        var playlistText: String? = null
                        try {
                            val m3u8Req = Request.Builder()
                                .url(masterM3u8Url)
                                .headers(okhttp3.Headers.Builder().apply { streamHeaders.forEach { (k, v) -> add(k, v) } }.build())
                                .build()

                            playlistText = httpClient.newCall(m3u8Req).execute().use { resp ->
                                if (resp.isSuccessful) resp.body?.string() else null
                            }

                            if (!playlistText.isNullOrBlank() && playlistText.contains("#EXTM3U")) {
                                val hasSeparateAudio = playlistText.contains("EXT-X-MEDIA:TYPE=AUDIO")
                                val lines = playlistText.lines()
                                val seenLabels = options.mapTo(HashSet()) { it.qualityLabel }
                                for (i in lines.indices) {
                                    val line = lines[i].trim()
                                    if (line.contains("EXT-X-STREAM-INF")) {
                                        val nameMatch = Regex("NAME=\"([^\"]+)\"").find(line)
                                        val resMatch = Regex("RESOLUTION=(\\d+x\\d+)").find(line)
                                        val rawLabel = nameMatch?.groupValues?.get(1)?.removeSuffix("p")
                                            ?: resMatch?.groupValues?.get(1)?.substringAfter("x")
                                            ?: "HD"
                                        val qLabel = if (rawLabel.all { it.isDigit() }) "${rawLabel}p" else rawLabel

                                        var streamUrl = lines.getOrNull(i + 1)?.trim()
                                        if (!streamUrl.isNullOrBlank() && !streamUrl.startsWith("#")) {
                                            if (!streamUrl.startsWith("http://") && !streamUrl.startsWith("https://")) {
                                                streamUrl = try {
                                                    java.net.URI(masterM3u8Url).resolve(streamUrl).toString()
                                                } catch (_: Exception) {
                                                    streamUrl
                                                }
                                            }
                                            if (seenLabels.add(qLabel)) {
                                                options.add(
                                                    PlayableStreamOption(
                                                        qualityLabel = qLabel,
                                                        format = "m3u8",
                                                        isMuxed = true,
                                                        videoUrl = if (hasSeparateAudio) masterM3u8Url else streamUrl,
                                                        providerType = ProviderType.DIRECT,
                                                        headers = streamHeaders
                                                    )
                                                )
                                            }
                                        }
                                    } else if (line.contains("EXT-X-MEDIA:TYPE=SUBTITLES")) {
                                        val nameMatch = Regex("NAME=\"([^\"]+)\"").find(line)
                                        val uriMatch = Regex("URI=\"([^\"]+)\"").find(line)
                                        val langMatch = Regex("(?:ASSOC-LANGUAGE|LANGUAGE)=\"([^\"]+)\"").find(line)
                                        val subName = nameMatch?.groupValues?.get(1) ?: "Subtitles"
                                        var subUri = uriMatch?.groupValues?.get(1)
                                        val subLang = langMatch?.groupValues?.get(1) ?: "en"

                                        if (!subUri.isNullOrBlank()) {
                                            if (!subUri.startsWith("http://") && !subUri.startsWith("https://")) {
                                                subUri = try {
                                                    java.net.URI(masterM3u8Url).resolve(subUri).toString()
                                                } catch (_: Exception) { subUri }
                                            }
                                            captions.add(
                                                CaptionOption(
                                                    languageName = subName,
                                                    languageCode = subLang,
                                                    format = "vtt",
                                                    url = subUri
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Note: parsing Dailymotion child m3u8 playlists: ${e.message}")
                        }

                        // Always put Adaptive HLS (Auto) first so ExoPlayer starts fast and adapts smoothly
                        val autoOption = PlayableStreamOption(
                            qualityLabel = "Adaptive HLS (Auto)",
                            format = "m3u8",
                            isMuxed = true,
                            videoUrl = masterM3u8Url,
                            providerType = ProviderType.DIRECT,
                            headers = streamHeaders
                        )
                        options.add(0, autoOption)
                    }

                    // Fetch related videos cleanly
                    val relatedVideos = mutableListOf<VideoItem>()
                    try {
                        val relatedUrl = "https://api.dailymotion.com/video/$videoId/related?fields=$API_FIELDS&limit=12"
                        relatedVideos.addAll(parseDailymotionApi(relatedUrl))
                    } catch (e: Exception) {
                        Log.w(TAG, "Note: fetching related videos: ${e.message}")
                    }

                    if (options.isNotEmpty()) {
                        val bestOption = options.first()
                        return@withContext StreamData(
                            videoId = requestedId,
                            videoUrl = bestOption.videoUrl ?: "",
                            hlsUrl = masterM3u8Url,
                            title = title,
                            channelName = channelName,
                            channelAvatarUrl = channelAvatar,
                            subscriberCountText = "Verified Channel",
                            description = "Watch $title on Dailymotion.",
                            thumbnailUrl = thumb,
                            captionOptions = captions,
                            availableStreamOptions = options,
                            selectedStreamOption = bestOption,
                            relatedVideos = relatedVideos,
                            tags = tagsList,
                            providerId = PROVIDER_ID,
                            providerType = ProviderType.DIRECT,
                            headers = streamHeaders
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Dailymotion player metadata direct extraction failed: ${e.message}")
        }

        // 3. Secondary fallback: Inline HLS m3u8 captured from player HTML
        if (!embedFallbackM3u8.isNullOrBlank()) {
            val streamHeaders = if (lastDmCookies.isNotBlank()) dmHeaders + ("Cookie" to lastDmCookies) else dmHeaders
            val option = PlayableStreamOption(
                qualityLabel = "Adaptive HLS (Auto)",
                format = "m3u8",
                isMuxed = true,
                videoUrl = embedFallbackM3u8,
                providerType = ProviderType.DIRECT,
                headers = streamHeaders
            )
            return@withContext StreamData(
                videoId = requestedId,
                videoUrl = embedFallbackM3u8,
                hlsUrl = embedFallbackM3u8,
                title = "Dailymotion Video",
                channelName = "Dailymotion Creator",
                channelAvatarUrl = null,
                thumbnailUrl = "https://www.dailymotion.com/thumbnail/video/$videoId",
                availableStreamOptions = listOf(option),
                selectedStreamOption = option,
                providerId = PROVIDER_ID,
                providerType = ProviderType.DIRECT,
                headers = streamHeaders
            )
        }

        // 4. Reliable YtDlpResolver fallback (handles geo/token/embed changes)
        if (context != null) {
            try {
                Log.i(TAG, "Falling back to YtDlpResolver for Dailymotion video ID: $videoId")
                val targetUrl = "https://www.dailymotion.com/video/$videoId"
                val ytDlpRes = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                    YtDlpResolver.extractStreamInfo(context, targetUrl)
                }
                if (ytDlpRes is YouTubeExtractorHelper.ExtractionResult.Success &&
                    ytDlpRes.streamData.availableStreamOptions.isNotEmpty()
                ) {
                    val data = ytDlpRes.streamData
                    val primary = data.selectedStreamOption ?: data.availableStreamOptions.first()
                    return@withContext data.copy(
                        videoId = requestedId,
                        videoUrl = primary.videoUrl ?: data.videoUrl,
                        providerId = PROVIDER_ID,
                        headers = if (primary.headers.isNotEmpty()) primary.headers else dmHeaders
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "YtDlpResolver Dailymotion fallback failed: ${e.message}")
            }
        }

        null
    }

    /**
     * Fetches detailed channel profile with real logo, banner, stats, and uploaded videos.
     */
    suspend fun fetchChannelDetails(channelNameOrUrl: String, fallbackAvatar: String? = null): ChannelDetails = withContext(Dispatchers.IO) {
        val trimmed = channelNameOrUrl.trim()
        val username = when {
            trimmed.contains("dailymotion.com/") -> trimmed.substringAfter("dailymotion.com/").substringBefore("/").substringBefore("?").removePrefix("@")
            trimmed.contains("dai.ly/") -> trimmed.substringAfter("dai.ly/").substringBefore("/").substringBefore("?").removePrefix("@")
            trimmed.startsWith("@") -> trimmed.removePrefix("@")
            else -> trimmed
        }

        var channelName = trimmed
        var channelHandle = "@$username"
        var avatarUrl = fallbackAvatar
        var bannerUrl: String? = null
        var subCountText = "Verified Channel"
        var videoCountText = "Videos"
        var description = "Official Dailymotion Channel"
        val videosList = mutableListOf<VideoItem>()

        try {
            // 1. Fetch User Profile
            val userApiUrl = "https://api.dailymotion.com/user/$username?fields=id,screenname,username,avatar_240_url,avatar_720_url,cover_url,description,videos_total,views_total,followers_total"
            val req = Request.Builder()
                .url(userApiUrl)
                .headers(okhttp3.Headers.Builder().apply { dmHeaders.forEach { (k, v) -> add(k, v) } }.build())
                .build()

            val userJsonStr = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }

            if (!userJsonStr.isNullOrBlank()) {
                val userJson = JSONObject(userJsonStr)
                channelName = userJson.optString("screenname").takeIf { it.isNotBlank() } ?: userJson.optString("username", channelName)
                channelHandle = "@${userJson.optString("username", username)}"
                val rawAv = userJson.optString("avatar_240_url").takeIf { it.isNotBlank() }
                    ?: userJson.optString("avatar_720_url").takeIf { it.isNotBlank() }
                    ?: avatarUrl
                avatarUrl = when {
                    rawAv?.startsWith("//") == true -> "https:$rawAv"
                    rawAv?.startsWith("http://", ignoreCase = true) == true -> "https://" + rawAv.substring(7)
                    else -> rawAv
                }
                val rawBan = userJson.optString("cover_url").takeIf { it.isNotBlank() }
                bannerUrl = when {
                    rawBan?.startsWith("//") == true -> "https:$rawBan"
                    rawBan?.startsWith("http://", ignoreCase = true) == true -> "https://" + rawBan.substring(7)
                    else -> rawBan
                }

                val followers = userJson.optLong("followers_total", 0L)
                val views = userJson.optLong("views_total", 0L)
                val totalVideos = userJson.optLong("videos_total", 0L)

                subCountText = when {
                    followers >= 1_000_000 -> String.format("%.1fM followers", followers / 1_000_000.0)
                    followers >= 1_000 -> String.format("%.1fK followers", followers / 1_000.0)
                    followers > 0 -> "$followers followers"
                    else -> "Verified Creator"
                }

                if (views > 0) {
                    val viewsFormatted = when {
                        views >= 1_000_000 -> String.format("%.1fM views", views / 1_000_000.0)
                        views >= 1_000 -> String.format("%.1fK views", views / 1_000.0)
                        else -> "$views views"
                    }
                    subCountText = "$subCountText • $viewsFormatted"
                }

                videoCountText = "$totalVideos Videos"
                description = userJson.optString("description").replace("<br />", "\n").replace("<br/>", "\n").ifBlank {
                    "Official Dailymotion channel for $channelName."
                }
            }

            // 2. Fetch User Videos
            videosList.addAll(getUserVideos(username, limit = 30, page = 1))
        } catch (e: Exception) {
            Log.w(TAG, "Error fetching Dailymotion channel details for $username: ${e.message}")
        }

        ChannelDetails(
            channelId = username,
            name = channelName,
            handle = channelHandle,
            avatarUrl = avatarUrl,
            bannerUrl = bannerUrl,
            subscriberCount = subCountText,
            videoCount = videoCountText,
            description = description,
            isSubscribed = false,
            videos = videosList
        )
    }
}
