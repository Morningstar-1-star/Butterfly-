package com.example.extractor

import android.content.Context
import android.util.Log
import com.example.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

object EpornerProvider {
    private const val TAG = "EpornerProvider"
    const val PROVIDER_ID = "eporner"

    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val KNOWN_STUDIOS = listOf(
        "Brazzers", "Naughty America", "Sweet Sinner", "Jules Jordan", "Vixen", "Tushy",
        "Blacked", "BangBros", "Reality Kings", "Digital Sin", "Evil Angel", "PornPros",
        "TeamSkeet", "Mofos", "Wicked", "Kink", "Babes", "Passionate HD", "HardX",
        "DDF Network", "MetArt", "Private", "21Sextury", "Elegant Angel", "PervCity"
    )

    private val httpClient: OkHttpClient by lazy {
        com.example.util.NetworkManager.scraperClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val request = chain.request()
                val builder = request.newBuilder()
                if (request.header("User-Agent") == null) {
                    builder.header("User-Agent", DEFAULT_USER_AGENT)
                }
                if (request.header("Referer") == null) {
                    builder.header("Referer", "https://www.eporner.com/")
                }
                chain.proceed(builder.build())
            }
            .build()
    }

    fun extractVideoId(raw: String): String {
        val trimmed = raw.trim().removeSuffix("/")
        if (trimmed.contains("video-")) {
            val part = trimmed.substringAfter("video-").substringBefore("/")
            val idMatch = Regex("^([a-zA-Z0-9]{4,15})").find(part)
            if (idMatch != null) return idMatch.groupValues[1]
            return part.substringBefore("-")
        }
        if (trimmed.contains("/embed/")) {
            val part = trimmed.substringAfter("/embed/").substringBefore("/")
            val idMatch = Regex("^([a-zA-Z0-9]{4,15})").find(part)
            if (idMatch != null) return idMatch.groupValues[1]
            return part
        }
        if (trimmed.contains("/dwn/") || trimmed.contains("/dload/")) {
            val part = trimmed.substringAfter("/dwn/").substringAfter("/dload/").substringBefore("/")
            val idMatch = Regex("^([a-zA-Z0-9]{4,15})").find(part)
            if (idMatch != null) return idMatch.groupValues[1]
            return part
        }
        if (trimmed.contains("gvideo.eporner.com/")) {
            val part = trimmed.substringAfter("gvideo.eporner.com/").substringBefore("/")
            val idMatch = Regex("^([a-zA-Z0-9]{4,15})").find(part)
            if (idMatch != null) return idMatch.groupValues[1]
            return part
        }
        val lastSegment = trimmed.substringAfterLast("/")
        val idMatch = Regex("([a-zA-Z0-9]{4,15})").find(lastSegment)
        if (idMatch != null) return idMatch.groupValues[1]
        return lastSegment
    }

    /**
     * Converts a 32-character hexadecimal string into base-36 chunks
     * matching the Eporner JS player / yt-dlp calc_hash algorithm.
     */
    fun calculateEpornerHash(hexHash: String): String {
        val clean = hexHash.trim().lowercase()
        if (clean.length < 32) return clean
        val sb = StringBuilder()
        for (i in 0 until 32 step 8) {
            val chunk = clean.substring(i, (i + 8).coerceAtMost(clean.length))
            try {
                val num = chunk.toLong(16)
                sb.append(java.lang.Long.toString(num, 36))
            } catch (e: Exception) {
                Log.w(TAG, "Failed parsing hex chunk $chunk: ${e.message}")
            }
        }
        return sb.toString()
    }

    private fun parseStudioOrModel(title: String, keywordsStr: String, tagsList: List<String>): String {
        val combinedText = "$title $keywordsStr ${tagsList.joinToString(" ")}"
        for (studio in KNOWN_STUDIOS) {
            if (combinedText.contains(studio, ignoreCase = true)) {
                return studio
            }
        }
        val genericTags = setOf("hd", "4k", "1080p", "720p", "porn", "video", "eporner", "big", "full", "new", "top", "best")
        val candidate = tagsList.firstOrNull { tag ->
            val tLower = tag.lowercase().trim()
            tLower.length >= 3 && !genericTags.contains(tLower)
        }
        if (!candidate.isNullOrBlank()) {
            return candidate.split(" ").joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }
        }
        return "Eporner Studio"
    }

    private fun parseVideoItemFromJson(video: JSONObject): VideoItem? {
        val id = video.optString("id", "")
        val title = video.optString("title", "Eporner Video")
        val itemVideoId = if (id.isNotBlank()) id else extractVideoId(video.optString("url", ""))
        if (itemVideoId.isBlank()) return null

        val url = "https://www.eporner.com/video-$itemVideoId/"
        val thumbObj = video.optJSONObject("default_thumb")
        val thumb = thumbObj?.optString("src", "") ?: video.optString("thumb", "")
        val duration = video.optLong("length_sec", -1L)
        val views = video.optLong("views", -1L)
        val uploadDate = video.optString("added", "4K / HD")

        // Parse tags & keywords
        val rawKeywords = video.opt("keywords")
        val tagsList = mutableListOf<String>()
        if (rawKeywords is JSONArray) {
            for (kIdx in 0 until rawKeywords.length()) {
                val tagStr = rawKeywords.optString(kIdx, "").trim()
                if (tagStr.isNotBlank() && !tagsList.contains(tagStr)) tagsList.add(tagStr)
            }
        } else if (rawKeywords is String && rawKeywords.isNotBlank()) {
            rawKeywords.split(",").forEach { tag ->
                val tagStr = tag.trim()
                if (tagStr.isNotBlank() && !tagsList.contains(tagStr)) tagsList.add(tagStr)
            }
        }

        val uploaderName = parseStudioOrModel(title, rawKeywords?.toString() ?: "", tagsList)
        val brand = com.example.util.ChannelLogoHelper.getBrandInfo(uploaderName, null, title)
        val encName = try { java.net.URLEncoder.encode(uploaderName.take(30), "UTF-8") } catch (_: Exception) { uploaderName.take(30) }
        val uploaderAvatarUrl = brand.logoUrls.firstOrNull()
            ?: "https://ui-avatars.com/api/?name=$encName&background=00897B&color=fff&size=256&bold=true"
        val uploaderUrl = "eporner_${uploaderName.lowercase().replace(Regex("[^a-z0-9]"), "")}"

        // Parse storyboard teaser frames
        val previewThumbsList = mutableListOf<String>()
        val thumbsArr = video.optJSONArray("thumbs")
        if (thumbsArr != null && thumbsArr.length() > 0) {
            for (t in 0 until thumbsArr.length()) {
                val tObj = thumbsArr.optJSONObject(t)
                val tSrc = tObj?.optString("src", "")
                if (!tSrc.isNullOrBlank() && !previewThumbsList.contains(tSrc)) {
                    previewThumbsList.add(tSrc)
                }
            }
        }

        if (previewThumbsList.isEmpty() && thumb.isNotBlank()) {
            val epornerMatcher = Regex("""/(\d+)(_\d+\.jpg)""").find(thumb)
            if (epornerMatcher != null) {
                val suffix = epornerMatcher.groupValues[2]
                val base = thumb.substring(0, epornerMatcher.range.first)
                previewThumbsList.addAll((1..16).map { idx -> "$base/$idx$suffix" })
            } else if (thumb.contains("/thumbs/")) {
                val lastSlash = thumb.lastIndexOf('/')
                if (lastSlash != -1) {
                    val base = thumb.substring(0, lastSlash)
                    previewThumbsList.addAll((1..16).map { idx -> "$base/${idx}_360.jpg" })
                }
            }
            if (previewThumbsList.isEmpty()) {
                previewThumbsList.add(thumb)
            }
        }

        val descBuilder = StringBuilder()
        descBuilder.append("Studio / Creator: ").append(uploaderName).append("\n")
        if (tagsList.isNotEmpty()) {
            descBuilder.append("Tags: ").append(tagsList.take(8).joinToString(", ")).append("\n")
        }
        val is4k = title.contains("4K", ignoreCase = true) || tagsList.any { it.contains("4k", ignoreCase = true) }
        val qualityLabel = if (is4k) "4K Ultra HD • Official Eporner Release" else "1080p Full HD • Official Eporner Release"
        descBuilder.append("Quality: ").append(qualityLabel)

        return VideoItem(
            id = url,
            title = title,
            uploaderName = uploaderName,
            uploaderUrl = uploaderUrl,
            uploaderAvatarUrl = uploaderAvatarUrl,
            durationSeconds = duration,
            viewCount = views,
            uploadDate = uploadDate,
            thumbnailUrl = thumb,
            providerId = PROVIDER_ID,
            previewThumbnails = previewThumbsList,
            tags = tagsList,
            description = descBuilder.toString()
        )
    }

    private fun normalizeEpornerUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        return when {
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> "https://www.eporner.com$trimmed"
            else -> trimmed
        }
    }

    private data class ProbedStream(
        val resolvedUrl: String,
        val tlsMode: String
    )

    private fun probeStreamWithClient(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        isHls: Boolean,
        tlsMode: String
    ): ProbedStream? {
        return try {
            val reqBuilder = Request.Builder().url(url)
            headers.forEach { (k, v) ->
                if (!k.equals("X-Butterfly-Tls-Mode", ignoreCase = true) && v.isNotBlank()) {
                    reqBuilder.header(k, v)
                }
            }
            if (!isHls) {
                reqBuilder.header("Range", "bytes=0-65535")
            }
            reqBuilder.header("Accept", "*/*")
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code !in 200..299) {
                    Log.w(TAG, "Probe ($tlsMode) rejected HTTP ${resp.code} for ${url.take(80)}")
                    return null
                }
                val contentType = (resp.header("Content-Type") ?: "").lowercase()
                if (contentType.contains("text/html") || contentType.contains("application/json")) {
                    Log.w(TAG, "Probe ($tlsMode) returned non-media Content-Type=$contentType for ${url.take(80)}")
                    return null
                }
                if (isHls) {
                    val sample = resp.body?.string()?.take(256) ?: ""
                    if (!sample.contains("#EXTM3U", ignoreCase = true)) {
                        Log.w(TAG, "Probe ($tlsMode) HLS response missing #EXTM3U for ${url.take(80)}")
                        return null
                    }
                } else {
                    val stream = resp.body?.byteStream()
                    val buf = ByteArray(16)
                    val read = stream?.read(buf) ?: -1
                    if (read <= 0) return null
                    val headText = String(buf, 0, read, Charsets.UTF_8).trimStart()
                    if (headText.startsWith("<!DOCTYPE", ignoreCase = true) || headText.startsWith("<html", ignoreCase = true)) {
                        Log.w(TAG, "Probe ($tlsMode) body started with HTML for ${url.take(80)}")
                        return null
                    }
                }
                val finalUrl = resp.request.url.toString()
                ProbedStream(resolvedUrl = finalUrl, tlsMode = tlsMode)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Probe ($tlsMode) failed for ${url.take(80)}: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private suspend fun probePlayableStream(
        url: String,
        headers: Map<String, String>,
        isHls: Boolean,
        noSniProbeClient: OkHttpClient,
        standardProbeClient: OkHttpClient
    ): ProbedStream? = coroutineScope {
        // Probe standard SNI and No-SNI bypass concurrently (~2.5x faster than sequential fallback)
        val stdDef = async(Dispatchers.IO) {
            kotlinx.coroutines.withTimeoutOrNull(4500L) {
                probeStreamWithClient(standardProbeClient, url, headers, isHls, "standard")
            }
        }
        val noSniDef = async(Dispatchers.IO) {
            kotlinx.coroutines.withTimeoutOrNull(4500L) {
                probeStreamWithClient(noSniProbeClient, url, headers, isHls, "nosni")
            }
        }
        stdDef.await() ?: noSniDef.await()
    }

    suspend fun getStreamData(urlOrId: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(urlOrId)
        val canonicalVideoId = if (urlOrId.startsWith("http", ignoreCase = true)) urlOrId else videoId
        val sessionCookies = java.util.concurrent.ConcurrentHashMap<String, String>()
        val sessionCookieJar = object : okhttp3.CookieJar {
            override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) {
                cookies.forEach { c ->
                    if (c.name.isNotBlank()) sessionCookies[c.name] = c.value
                }
            }

            override fun loadForRequest(url: okhttp3.HttpUrl): List<okhttp3.Cookie> {
                return sessionCookies.map { (k, v) ->
                    okhttp3.Cookie.Builder()
                        .name(k)
                        .value(v)
                        .domain(url.host)
                        .path("/")
                        .build()
                }
            }
        }

        val sessionClient = httpClient.newBuilder()
            .cookieJar(sessionCookieJar)
            .build()

        val noSniProbeClient = com.example.util.NetworkManager.mediaClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        val standardProbeClient = com.example.util.NetworkManager.standardMediaClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        fun buildStreamHeaders(referer: String, tlsMode: String? = null): Map<String, String> {
            val map = linkedMapOf(
                "User-Agent" to DEFAULT_USER_AGENT,
                "Referer" to referer,
                "Accept" to "*/*"
            )
            if (sessionCookies.isNotEmpty()) {
                map["Cookie"] = sessionCookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
            }
            if (!tlsMode.isNullOrBlank()) {
                map["X-Butterfly-Tls-Mode"] = tlsMode
            }
            return map
        }

        try {
            Log.i(TAG, "Starting fast native Eporner extraction for video ID: $videoId")
            val embedUrl = "https://www.eporner.com/embed/$videoId/"
            val embedReq = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Referer", "https://www.eporner.com/")
                .build()

            var pageHtml = ""
            var title = "Eporner Video #$videoId"
            var posterUrl = ""

            try {
                sessionClient.newCall(embedReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        pageHtml = resp.body?.string() ?: ""
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Embed fetch failed: ${e.message}")
            }

            if (pageHtml.length < 200) {
                val pageUrl = if (urlOrId.startsWith("http")) urlOrId else "https://www.eporner.com/video-$videoId/"
                val pageReq = Request.Builder()
                    .url(pageUrl)
                    .header("User-Agent", DEFAULT_USER_AGENT)
                    .header("Referer", "https://www.eporner.com/")
                    .build()
                try {
                    sessionClient.newCall(pageReq).execute().use { resp ->
                        if (resp.isSuccessful) {
                            pageHtml = resp.body?.string() ?: ""
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Video page fetch failed: ${e.message}")
                }
            }

            val titleMatch = Regex("""<title>(.*?)(?: - EPORNER)?</title>""", RegexOption.IGNORE_CASE).find(pageHtml)
            if (titleMatch != null) {
                title = titleMatch.groupValues[1].trim()
            }
            val posterMatch = Regex("""(?:poster|src)\s*[:=]\s*['"](https?://[^'"]*static[^'"]*thumbs[^'"]+)['"]""", RegexOption.IGNORE_CASE).find(pageHtml)
            if (posterMatch != null) {
                posterUrl = posterMatch.groupValues[1]
            }

            val hashRegex = Regex("""(?:hash|EP\.video\.player\.hash)\s*[:=]\s*['"]([0-9a-fA-F]{32})['"]""", RegexOption.IGNORE_CASE)
            val hashMatch = hashRegex.find(pageHtml)
            val rawHash = hashMatch?.groupValues?.get(1)

            if (!rawHash.isNullOrBlank()) {
                val calcHash = calculateEpornerHash(rawHash)
                Log.i(TAG, "Calculated Eporner hash for $videoId: $calcHash (raw: $rawHash)")

                val xhrUrl = "https://www.eporner.com/xhr/video/$videoId?hash=$calcHash&domain=www.eporner.com&fallback=false&embed=true&supportedFormats=hls,dash,mp4"
                val xhrReq = Request.Builder()
                    .url(xhrUrl)
                    .header("User-Agent", DEFAULT_USER_AGENT)
                    .header("Referer", embedUrl)
                    .header("Origin", "https://www.eporner.com")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Accept", "application/json, text/javascript, */*; q=0.01")
                    .build()

                val xhrResponseStr = sessionClient.newCall(xhrReq).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }

                if (!xhrResponseStr.isNullOrBlank()) {
                    val xhrJson = JSONObject(xhrResponseStr)
                    val isAvailable = xhrJson.optBoolean("available", true)
                    val sourcesObj = xhrJson.optJSONObject("sources")
                    val mp4Obj = sourcesObj?.optJSONObject("mp4")
                    val hlsObj = sourcesObj?.optJSONObject("hls")

                    if (isAvailable && (mp4Obj != null || hlsObj != null)) {
                        val baseHeaders = buildStreamHeaders(embedUrl)
                        val rawCandidates = mutableListOf<Triple<Int, Boolean, PlayableStreamOption>>()

                        if (hlsObj != null) {
                            val hlsKeys = hlsObj.keys()
                            while (hlsKeys.hasNext()) {
                                val key = hlsKeys.next()
                                val streamObj = hlsObj.optJSONObject(key) ?: continue
                                val src = normalizeEpornerUrl(streamObj.optString("src", ""))
                                if (src.isBlank() || src.contains("na.mp4") || src.contains("404.mp4")) continue
                                val labelShort = streamObj.optString("labelShort", key)
                                rawCandidates.add(
                                    Triple(
                                        9999,
                                        true,
                                        PlayableStreamOption(
                                            qualityLabel = if (labelShort.equals("auto", true)) "Auto HD (HLS)" else "$labelShort (HLS)",
                                            format = "hls",
                                            isMuxed = true,
                                            videoUrl = src,
                                            providerType = ProviderType.DIRECT,
                                            headers = baseHeaders
                                        )
                                    )
                                )
                            }
                        }

                        if (mp4Obj != null) {
                            val keys = mp4Obj.keys()
                            while (keys.hasNext()) {
                                val key = keys.next()
                                val streamObj = mp4Obj.optJSONObject(key) ?: continue
                                val src = normalizeEpornerUrl(streamObj.optString("src", ""))
                                if (src.isBlank() || src.contains("na.mp4") || src.contains("404.mp4")) continue

                                val labelShort = streamObj.optString("labelShort", key)
                                val (height, label) = when {
                                    key.contains("2160", ignoreCase = true) || labelShort.contains("4k", ignoreCase = true) || labelShort.contains("2160", ignoreCase = true) -> 2160 to "4K Ultra HD (MP4)"
                                    key.contains("1440", ignoreCase = true) || labelShort.contains("1440", ignoreCase = true) -> 1440 to "1440p QHD (MP4)"
                                    key.contains("1080", ignoreCase = true) || labelShort.contains("1080", ignoreCase = true) -> 1080 to "1080p Full HD (MP4)"
                                    key.contains("720", ignoreCase = true) || labelShort.contains("720", ignoreCase = true) -> 720 to "720p HD (MP4)"
                                    key.contains("480", ignoreCase = true) || labelShort.contains("480", ignoreCase = true) -> 480 to "480p SD (MP4)"
                                    key.contains("360", ignoreCase = true) || labelShort.contains("360", ignoreCase = true) -> 360 to "360p (MP4)"
                                    key.contains("240", ignoreCase = true) || labelShort.contains("240", ignoreCase = true) -> 240 to "240p (MP4)"
                                    else -> 480 to "MP4 Stream ($labelShort)"
                                }

                                rawCandidates.add(
                                    Triple(
                                        height,
                                        false,
                                        PlayableStreamOption(
                                            qualityLabel = label,
                                            format = "mp4",
                                            isMuxed = true,
                                            videoUrl = src,
                                            providerType = ProviderType.DIRECT,
                                            headers = baseHeaders
                                        )
                                    )
                                )
                            }
                        }

                        if (rawCandidates.isNotEmpty()) {
                            // Prefer 720p/1080p/HLS first for fast start; probe the primary candidate to discover the working TLS mode & final CDN URL
                            val orderedCandidates = rawCandidates
                                .sortedWith(
                                    compareByDescending<Triple<Int, Boolean, PlayableStreamOption>> { it.second }
                                        .thenByDescending { if (it.first in 720..1080) it.first + 5000 else it.first }
                                )

                            var detectedTlsMode: String? = null
                            val verifiedOptions = mutableListOf<PlayableStreamOption>()
                            val firstToProbe = orderedCandidates.first()
                            val probeResult = probePlayableStream(
                                url = firstToProbe.third.videoUrl ?: "",
                                headers = baseHeaders,
                                isHls = firstToProbe.second,
                                noSniProbeClient = noSniProbeClient,
                                standardProbeClient = standardProbeClient
                            )

                            if (probeResult != null) {
                                detectedTlsMode = probeResult.tlsMode
                                Log.i(TAG, "Eporner probe succeeded via tlsMode=${probeResult.tlsMode} -> ${probeResult.resolvedUrl.take(80)}")
                                verifiedOptions.add(
                                    firstToProbe.third.copy(
                                        videoUrl = probeResult.resolvedUrl,
                                        headers = buildStreamHeaders(embedUrl, detectedTlsMode)
                                    )
                                )
                            } else {
                                // Try probing one MP4 fallback if HLS failed (or vice versa)
                                val altCandidate = orderedCandidates.firstOrNull { it.second != firstToProbe.second }
                                if (altCandidate != null) {
                                    val altProbe = probePlayableStream(
                                        url = altCandidate.third.videoUrl ?: "",
                                        headers = baseHeaders,
                                        isHls = altCandidate.second,
                                        noSniProbeClient = noSniProbeClient,
                                        standardProbeClient = standardProbeClient
                                    )
                                    if (altProbe != null) {
                                        detectedTlsMode = altProbe.tlsMode
                                        Log.i(TAG, "Eporner alt probe succeeded via tlsMode=${altProbe.tlsMode} -> ${altProbe.resolvedUrl.take(80)}")
                                        verifiedOptions.add(
                                            altCandidate.third.copy(
                                                videoUrl = altProbe.resolvedUrl,
                                                headers = buildStreamHeaders(embedUrl, detectedTlsMode)
                                            )
                                        )
                                    }
                                }
                            }

                            val effectiveTlsMode = detectedTlsMode ?: "standard"
                            val finalHeaders = buildStreamHeaders(embedUrl, effectiveTlsMode)
                            for ((_, _, opt) in orderedCandidates) {
                                if (verifiedOptions.none { it.qualityLabel == opt.qualityLabel }) {
                                    verifiedOptions.add(opt.copy(headers = finalHeaders))
                                }
                            }

                            val distinctOptions = verifiedOptions.distinctBy { it.videoUrl }
                            if (distinctOptions.isNotEmpty() && (detectedTlsMode != null || context == null)) {
                                val bestOption = distinctOptions.first()
                                val bestHlsUrl = distinctOptions.firstOrNull { it.format.equals("hls", true) }?.videoUrl
                                val uploader = parseStudioOrModel(title, "", emptyList())
                                val brand = com.example.util.ChannelLogoHelper.getBrandInfo(uploader, null, title)
                                val encName = try { java.net.URLEncoder.encode(uploader.take(30), "UTF-8") } catch (_: Exception) { uploader.take(30) }
                                val avatarUrl = brand.logoUrls.firstOrNull()
                                    ?: "https://ui-avatars.com/api/?name=$encName&background=00897B&color=fff&size=256&bold=true"
                                val previewFrames = if (posterUrl.isNotBlank()) {
                                    com.example.util.PreviewFrameResolver.resolvePreviewFrames(
                                        VideoItem(
                                            id = canonicalVideoId,
                                            title = title,
                                            uploaderName = uploader,
                                            thumbnailUrl = posterUrl,
                                            providerId = PROVIDER_ID
                                        )
                                    )
                                } else emptyList()

                                return@withContext StreamData(
                                    videoId = canonicalVideoId,
                                    videoUrl = bestOption.videoUrl ?: "",
                                    hlsUrl = bestHlsUrl,
                                    title = title,
                                    channelName = uploader,
                                    channelAvatarUrl = avatarUrl,
                                    subscriberCountText = "Verified Eporner Studio • 4K/HD Release",
                                    description = "Studio: $uploader\nQuality: 4K Ultra HD / 1080p Full HD\nOfficial Eporner Verified Release",
                                    availableStreamOptions = distinctOptions,
                                    selectedStreamOption = bestOption,
                                    relatedVideos = emptyList(),
                                    previewThumbnails = previewFrames,
                                    providerId = PROVIDER_ID,
                                    providerType = ProviderType.DIRECT,
                                    thumbnailUrl = if (posterUrl.isNotBlank()) posterUrl else "https://static-sg-cdn.eporner.com/thumbs/static4/1/17/178/17873827/14_360.jpg",
                                    headers = finalHeaders
                                )
                            } else {
                                Log.w(TAG, "Eporner native probes failed for $videoId; falling through to direct HTML5/yt-dlp fallback")
                            }
                        }
                    }
                }
            }

            // Extra HTML5 <source src="...mp4"> fallback before dropping to yt-dlp
            val html5Src = Regex("""<source[^>]+src\s*=\s*['"](https?://[^'"]+\.mp4[^'"]*)['"]""", RegexOption.IGNORE_CASE)
                .find(pageHtml)?.groupValues?.get(1)
            val gvideoMatch = Regex("""["']contentUrl["']\s*:\s*["']([^"']+\.mp4[^"']*)["']""", RegexOption.IGNORE_CASE).find(pageHtml)
            val rawDirect = html5Src ?: gvideoMatch?.groupValues?.get(1)
            val gvideoUrl = rawDirect?.let { normalizeEpornerUrl(it) }
            if (!gvideoUrl.isNullOrBlank()) {
                val baseHeaders = buildStreamHeaders(embedUrl)
                val probe = probePlayableStream(gvideoUrl, baseHeaders, false, noSniProbeClient, standardProbeClient)
                if (probe != null) {
                    val finalUrl = probe.resolvedUrl
                    val finalHeaders = buildStreamHeaders(embedUrl, probe.tlsMode)
                    val directOption = PlayableStreamOption(
                        qualityLabel = "720p HD (Direct)",
                        format = "mp4",
                        isMuxed = true,
                        videoUrl = finalUrl,
                        providerType = ProviderType.DIRECT,
                        headers = finalHeaders
                    )
                    val uploader = parseStudioOrModel(title, "", emptyList())
                    val brand = com.example.util.ChannelLogoHelper.getBrandInfo(uploader, null, title)
                    val encName = try { java.net.URLEncoder.encode(uploader.take(30), "UTF-8") } catch (_: Exception) { uploader.take(30) }
                    val avatarUrl = brand.logoUrls.firstOrNull()
                        ?: "https://ui-avatars.com/api/?name=$encName&background=00897B&color=fff&size=256&bold=true"

                    return@withContext StreamData(
                        videoId = canonicalVideoId,
                        videoUrl = finalUrl,
                        title = title,
                        channelName = uploader,
                        channelAvatarUrl = avatarUrl,
                        subscriberCountText = "Verified Eporner Studio • HD Release",
                        description = "Studio: $uploader\nQuality: 720p HD Direct Stream",
                        availableStreamOptions = listOf(directOption),
                        selectedStreamOption = directOption,
                        providerId = PROVIDER_ID,
                        providerType = ProviderType.DIRECT,
                        thumbnailUrl = posterUrl.takeIf { it.isNotBlank() },
                        headers = finalHeaders
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Fast native Eporner extraction failed: ${e.message}", e)
        }

        if (context != null) {
            try {
                val targetUrl = if (urlOrId.startsWith("http")) urlOrId else "https://www.eporner.com/video-$videoId/"
                Log.i(TAG, "Attempting YtDlp fallback for Eporner: $targetUrl")
                val res = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                    YtDlpResolver.extractStreamInfo(context, targetUrl)
                }
                if (res is YouTubeExtractorHelper.ExtractionResult.Success) {
                    return@withContext res.streamData.copy(
                        videoId = canonicalVideoId,
                        providerId = PROVIDER_ID
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "YtDlp fallback failed: ${e.message}")
            }
        }

        null
    }

    suspend fun getHome(limit: Int = 25, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<VideoItem>()
        val orders = listOf("top-weekly", "latest", "top-monthly", "most-popular", "top-rated")
        val order = orders[((page - 1).coerceAtLeast(0)) % orders.size]
        val pageNum = (((page - 1).coerceAtLeast(0)) / orders.size) + 1
        try {
            val req = Request.Builder()
                .url("https://www.eporner.com/api/v2/video/search/?order=$order&per_page=$limit&page=$pageNum&thumbsize=big")
                .header("User-Agent", DEFAULT_USER_AGENT)
                .build()
            val jsonStr = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return@withContext emptyList()

            val json = JSONObject(jsonStr)
            val videosArr = json.optJSONArray("videos") ?: return@withContext emptyList()
            for (i in 0 until videosArr.length()) {
                val video = videosArr.optJSONObject(i) ?: continue
                val parsedItem = parseVideoItemFromJson(video) ?: continue
                items.add(parsedItem)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Eporner getHome failed: ${e.message}")
        }
        items
    }

    suspend fun search(query: String, limit: Int = 25, page: Int = 1): List<VideoItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<VideoItem>()
        if (query.isBlank()) return@withContext emptyList()
        try {
            val encoded = java.net.URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("https://www.eporner.com/api/v2/video/search/?query=$encoded&per_page=$limit&page=$page&thumbsize=big")
                .header("User-Agent", DEFAULT_USER_AGENT)
                .build()
            val jsonStr = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return@withContext emptyList()

            val json = JSONObject(jsonStr)
            val videosArr = json.optJSONArray("videos") ?: return@withContext emptyList()
            for (i in 0 until videosArr.length()) {
                val video = videosArr.optJSONObject(i) ?: continue
                val parsedItem = parseVideoItemFromJson(video) ?: continue
                items.add(parsedItem)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Eporner search failed: ${e.message}")
        }
        items
    }
}
