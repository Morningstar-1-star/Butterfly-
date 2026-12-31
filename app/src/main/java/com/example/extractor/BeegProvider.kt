package com.example.extractor

import android.content.Context
import android.util.Log
import com.example.model.*
import com.example.util.NetworkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object BeegProvider {
    private const val TAG = "BeegProvider"
    const val PROVIDER_ID = "beeg"

    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    private const val PRIMARY_VIDEO_CDN = "https://video.externulls.com"
    private const val FALLBACK_VIDEO_CDN = "https://video.beeg.com"
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    private val streamCache = ConcurrentHashMap<String, Pair<Long, StreamData>>()

    private val httpClient by lazy {
        NetworkManager.scraperClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .build()
    }

    private data class BeegParsedMetadata(
        val fileId: String,
        val title: String,
        val uploader: String,
        val avatarUrl: String,
        val description: String,
        val tags: List<String>,
        val previewThumbnails: List<String>,
        val primaryThumb: String,
        val duration: Long
    )

    private fun buildThumbUrl(fileId: String, offsetOrPath: String): String {
        val clean = offsetOrPath.trim()
        if (clean.startsWith("http://") || clean.startsWith("https://")) {
            return clean.replace("http://", "https://")
        }
        if (clean.startsWith("//")) return "https:$clean"
        val stripped = clean.removePrefix("/").removeSuffix(".webp").removeSuffix(".jpg")
        return "https://thumbs.externulls.com/videos/$fileId/$stripped.webp?size=480x270"
    }

    private fun parseBeegItem(item: JSONObject): BeegParsedMetadata? {
        val fileObj = item.optJSONObject("file") ?: return null
        val fileId = fileObj.opt("id")?.toString()?.trim().orEmpty()
        if (fileId.isBlank()) return null

        var title = ""
        var customThumb = ""
        var rawAuthor = ""

        fun inspectDataArray(dataArr: JSONArray?) {
            if (dataArr == null) return
            for (j in 0 until dataArr.length()) {
                val d = dataArr.optJSONObject(j) ?: continue
                val col = d.optString("cd_column", "").lowercase()
                val v = d.optString("cd_value", "").trim()
                if ((col == "sf_name" || col == "fl_name" || col == "title") && v.isNotBlank() && title.isBlank()) {
                    title = v
                } else if ((col == "sf_thumb" || col == "sf_preview" || col == "sf_image" || col == "sf_poster") && v.isNotBlank() && customThumb.isBlank()) {
                    customThumb = buildThumbUrl(fileId, v)
                } else if ((col == "sf_author" || col == "sf_studio" || col == "sf_user_name" || col == "sf_channel_name") && v.isNotBlank() && rawAuthor.isBlank()) {
                    rawAuthor = v
                }
            }
        }

        inspectDataArray(fileObj.optJSONArray("data"))
        if (title.isBlank()) {
            title = fileObj.optString("sf_name", "").trim()
                .ifBlank { fileObj.optString("fl_name", "").trim() }
                .ifBlank { item.optString("sf_name", "").trim() }
        }

        val fcFacts = item.optJSONArray("fc_facts")
        val models = mutableListOf<String>()
        val studios = mutableListOf<String>()
        val tags = mutableListOf<String>()
        val previewOffsets = mutableListOf<String>()
        var tagAvatarUrl = ""

        if (fcFacts != null && fcFacts.length() > 0) {
            for (fIdx in 0 until fcFacts.length()) {
                val factObj = fcFacts.optJSONObject(fIdx) ?: continue
                inspectDataArray(factObj.optJSONArray("data"))
                inspectDataArray(factObj.optJSONArray("fc_data"))
                if (title.isBlank()) {
                    val fTitle = factObj.optString("fc_title", "").trim()
                        .ifBlank { factObj.optString("sf_name", "").trim() }
                    if (fTitle.isNotBlank()) title = fTitle
                }

                val tagObj = factObj.optJSONObject("tag")
                val tgType = tagObj?.optString("tg_type", "")?.lowercase() ?: ""
                val tgName = tagObj?.optString("tg_name", "")?.trim() ?: factObj.optString("fc_name", "").trim()

                val tgAvatar = tagObj?.optString("tg_avatar", "")?.takeIf { it.isNotBlank() }
                    ?: tagObj?.optString("tg_image", "")?.takeIf { it.isNotBlank() }
                    ?: tagObj?.optString("tg_thumb", "")?.takeIf { it.isNotBlank() }
                    ?: factObj.optString("fc_avatar", "")
                if (tgAvatar.isNotBlank() && tagAvatarUrl.isBlank()) {
                    tagAvatarUrl = if (tgAvatar.startsWith("http")) tgAvatar else "https://thumbs.externulls.com/${tgAvatar.removePrefix("/")}"
                }

                if (tgName.isNotBlank()) {
                    when {
                        tgType == "model" || tgType == "performer" || tgType == "star" || tgType == "person" -> {
                            if (!models.contains(tgName)) models.add(tgName)
                        }
                        tgType == "studio" || tgType == "site" || tgType == "channel" || tgType == "production" -> {
                            if (!studios.contains(tgName)) studios.add(tgName)
                        }
                        else -> {
                            if (!tags.contains(tgName)) tags.add(tgName)
                        }
                    }
                }

                val factThumbs = factObj.optJSONArray("fc_thumbs")
                if (factThumbs != null) {
                    for (t in 0 until factThumbs.length()) {
                        val off = factThumbs.opt(t)?.toString()?.trim().orEmpty()
                        if (off.isNotBlank() && !previewOffsets.contains(off)) {
                            previewOffsets.add(off)
                        }
                    }
                }
            }
        }

        // Also check item-level tags array (v2 facts/tag response format)
        val itemTags = item.optJSONArray("tags")
        if (itemTags != null) {
            for (tIdx in 0 until itemTags.length()) {
                val tagObj = itemTags.optJSONObject(tIdx) ?: continue
                inspectDataArray(tagObj.optJSONArray("data"))
                val tgType = tagObj.optString("tg_type", "").lowercase()
                val tgName = tagObj.optString("tg_name", "").trim()
                if (tgName.isNotBlank()) {
                    when {
                        tgType == "model" || tgType == "performer" || tgType == "person" -> if (!models.contains(tgName)) models.add(tgName)
                        tgType == "studio" || tgType == "site" || tgType == "production" -> if (!studios.contains(tgName)) studios.add(tgName)
                        else -> if (!tags.contains(tgName)) tags.add(tgName)
                    }
                }
            }
        }

        val uploaderName = when {
            studios.isNotEmpty() -> studios.first()
            models.isNotEmpty() -> models.first()
            rawAuthor.isNotBlank() && rawAuthor != "Beeg" -> rawAuthor
            tags.isNotEmpty() -> tags.first()
            else -> "Beeg Studio"
        }

        // Synthesize descriptive title from models/studio/tags if sf_name was omitted in JSON
        if (title.isBlank() || title.equals("Beeg Video", ignoreCase = true)) {
            val parts = mutableListOf<String>()
            if (models.isNotEmpty()) parts.add(models.take(2).joinToString(" & "))
            if (studios.isNotEmpty() && !parts.contains(studios.first())) parts.add(studios.first())
            if (tags.isNotEmpty()) {
                val extraTags = tags.filterNot { t -> parts.any { it.equals(t, ignoreCase = true) } }.take(3)
                if (extraTags.isNotEmpty()) parts.add(extraTags.joinToString(", "))
            }
            title = if (parts.isNotEmpty()) {
                parts.joinToString(" • ")
            } else {
                "Beeg HD #$fileId"
            }
        }

        val avatarUrl = if (tagAvatarUrl.isNotBlank()) {
            tagAvatarUrl
        } else {
            val enc = try { java.net.URLEncoder.encode(uploaderName.take(30), "UTF-8") } catch (_: Exception) { uploaderName.take(30) }
            "https://ui-avatars.com/api/?name=$enc&background=E91E63&color=fff&size=256&bold=true"
        }

        val descBuilder = StringBuilder()
        if (models.isNotEmpty()) descBuilder.append("Cast: ").append(models.joinToString(", ")).append("\n")
        if (studios.isNotEmpty()) descBuilder.append("Studio: ").append(studios.joinToString(", ")).append("\n")
        if (tags.isNotEmpty()) descBuilder.append("Tags: ").append(tags.take(8).joinToString(", ")).append("\n")
        descBuilder.append("Quality: 1080p Full HD • Official Beeg Release")

        val duration = fileObj.optLong("fl_duration", 0L)
        val primaryOffset = previewOffsets.firstOrNull() ?: "0"
        val thumb = customThumb.ifBlank { buildThumbUrl(fileId, primaryOffset) }

        val previewList = if (previewOffsets.isNotEmpty()) {
            previewOffsets.take(20).map { off -> buildThumbUrl(fileId, off) }
        } else {
            listOf(thumb)
        }

        return BeegParsedMetadata(
            fileId = fileId,
            title = title,
            uploader = uploaderName,
            avatarUrl = avatarUrl,
            description = descBuilder.toString(),
            tags = (models + studios + tags).distinct(),
            previewThumbnails = previewList,
            primaryThumb = thumb,
            duration = duration
        )
    }

    private fun fetchJsonArray(urls: List<String>): JSONArray? {
        for (u in urls) {
            try {
                val req = Request.Builder()
                    .url(u)
                    .header("User-Agent", DEFAULT_USER_AGENT)
                    .header("Referer", "https://beeg.com/")
                    .header("Origin", "https://beeg.com")
                    .header("Accept", "application/json, text/plain, */*")
                    .build()

                val res = httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }?.trim()

                if (!res.isNullOrBlank()) {
                    if (res.startsWith("[")) {
                        val arr = JSONArray(res)
                        if (arr.length() > 0) return arr
                    } else if (res.startsWith("{")) {
                        val obj = JSONObject(res)
                        val arr = obj.optJSONArray("files") ?: obj.optJSONArray("results") ?: obj.optJSONArray("data")
                        if (arr != null && arr.length() > 0) return arr
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed fetch from $u: ${e.message}")
            }
        }
        return null
    }

    private fun parseItemsFromArray(array: JSONArray, limit: Int): List<VideoItem> {
        val list = mutableListOf<VideoItem>()
        for (i in 0 until minOf(array.length(), limit)) {
            val item = array.optJSONObject(i) ?: continue
            val parsed = parseBeegItem(item) ?: continue
            if (parsed.primaryThumb.isBlank()) continue

            list.add(
                VideoItem(
                    id = "https://beeg.com/${parsed.fileId}",
                    title = parsed.title,
                    uploaderName = parsed.uploader,
                    uploaderAvatarUrl = parsed.avatarUrl,
                    uploaderUrl = "beeg_${parsed.uploader.lowercase().replace("[^a-z0-9]".toRegex(), "")}",
                    thumbnailUrl = parsed.primaryThumb,
                    durationSeconds = parsed.duration,
                    providerId = PROVIDER_ID,
                    tags = parsed.tags,
                    description = parsed.description,
                    previewThumbnails = parsed.previewThumbnails
                )
            )
        }
        return list
    }

    fun getHome(limit: Int = 20, page: Int = 1): List<VideoItem> {
        val effectiveLimit = maxOf(limit, 10)
        val offset = ((page - 1) * limit).coerceAtLeast(0)
        return try {
            val urls = listOf(
                "https://store.externulls.com/tag/videos/home?limit=$effectiveLimit&offset=$offset",
                "https://store.externulls.com/tag/videos/main?limit=$effectiveLimit&offset=$offset",
                "https://store.externulls.com/facts/tag?id=27173&limit=$effectiveLimit&offset=$offset"
            )
            val arr = fetchJsonArray(urls) ?: return emptyList()
            parseItemsFromArray(arr, limit)
        } catch (e: Exception) {
            Log.w(TAG, "Beeg home error: ${e.message}")
            emptyList()
        }
    }

    fun search(query: String, limit: Int = 20, page: Int = 1): List<VideoItem> {
        if (query.isBlank()) return getHome(limit, page)
        val effectiveLimit = maxOf(limit, 10)
        val offset = ((page - 1) * limit).coerceAtLeast(0)
        return try {
            val cleanQ = query.trim()
            val slug = cleanQ.lowercase().replace(Regex("""\s+"""), "-")
            val firstWordSlug = cleanQ.lowercase().split(Regex("""\s+""")).firstOrNull()?.trim().orEmpty()
            val encodedQ = java.net.URLEncoder.encode(cleanQ, "UTF-8")
            val encodedSlug = java.net.URLEncoder.encode(slug, "UTF-8")
            val urls = buildList {
                add("https://store.externulls.com/tag/videos/$encodedSlug?limit=$effectiveLimit&offset=$offset")
                add("https://store.externulls.com/tag/videos/$encodedQ?limit=$effectiveLimit&offset=$offset")
                add("https://store.externulls.com/facts/tag?slug=$encodedSlug&limit=$effectiveLimit&offset=$offset")
                if (firstWordSlug.length >= 3 && firstWordSlug != slug) {
                    val encFirst = java.net.URLEncoder.encode(firstWordSlug, "UTF-8")
                    add("https://store.externulls.com/tag/videos/$encFirst?limit=$effectiveLimit&offset=$offset")
                }
            }
            val arr = fetchJsonArray(urls)
            if (arr != null) {
                val parsed = parseItemsFromArray(arr, limit)
                if (parsed.isNotEmpty()) return parsed
            }
            // Fallback: filter larger catalog slice by query keywords
            val catalog = getHome(limit = 48, page = 1)
            val terms = cleanQ.lowercase().split(Regex("""\s+""")).filter { it.length >= 2 }
            val matched = catalog.filter { item ->
                val hay = "${item.title} ${item.uploaderName} ${item.tags.joinToString(" ")}".lowercase()
                terms.any { hay.contains(it) }
            }
            if (matched.isNotEmpty()) matched.take(limit) else emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "Beeg search error: ${e.message}")
            emptyList()
        }
    }

    suspend fun getStreamData(urlOrId: String, context: Context? = null): StreamData? = withContext(Dispatchers.IO) {
        val cleanInput = urlOrId.trim()
        val digitsOnly = Regex("""\d{5,}""").find(cleanInput)?.value
            ?: Regex("""\d+""").find(cleanInput)?.value
            ?: ""
        val fileId = digitsOnly.trimStart('0').ifEmpty { digitsOnly }
        if (fileId.isBlank()) return@withContext null

        val cached = streamCache[fileId]
        if (cached != null && System.currentTimeMillis() - cached.first < CACHE_TTL_MS) {
            return@withContext cached.second
        }

        val beegHeaders = mapOf(
            "User-Agent" to DEFAULT_USER_AGENT,
            "Referer" to "https://beeg.com/",
            "Origin" to "https://beeg.com"
        )

        try {
            val detailUrl = "https://store.externulls.com/facts/file/$fileId"
            val req = Request.Builder()
                .url(detailUrl)
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Referer", "https://beeg.com/")
                .header("Origin", "https://beeg.com")
                .header("Accept", "application/json, text/plain, */*")
                .build()

            val jsonStr = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }

            // 2026 Beeg API: facts/file/<id> no longer carries hls_resources; signed path comes from /video/play_url/<id>.
            val playUrlPath = runCatching {
                val pReq = Request.Builder()
                    .url("https://store.externulls.com/video/play_url/$fileId")
                    .header("User-Agent", DEFAULT_USER_AGENT)
                    .header("Referer", "https://beeg.com/")
                    .header("Origin", "https://beeg.com")
                    .header("Accept", "*/*")
                    .build()
                httpClient.newCall(pReq).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string()?.trim()?.takeIf { it.isNotBlank() && !it.startsWith("{") } else null
                }
            }.getOrNull()

            if (!playUrlPath.isNullOrBlank() || (!jsonStr.isNullOrBlank() && jsonStr.trim().startsWith("{"))) {
                val json = if (!jsonStr.isNullOrBlank() && jsonStr.trim().startsWith("{")) JSONObject(jsonStr) else null
                val fileObj = json?.optJSONObject("file")
                val fcFacts = json?.optJSONArray("fc_facts")
                val parsed = json?.let { parseBeegItem(it) }

                val title = parsed?.title ?: "Beeg Video #$fileId"
                val uploader = parsed?.uploader ?: "Beeg Studio"
                val avatarUrl = parsed?.avatarUrl
                val description = parsed?.description ?: "Official Beeg Release"
                val thumb = parsed?.primaryThumb ?: buildThumbUrl(fileId, "0")

                val options = mutableListOf<PlayableStreamOption>()

                fun toCdnUrl(rawPath: String, baseCdn: String): String {
                    val trimmed = rawPath.trim()
                    return when {
                        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
                        trimmed.startsWith("//") -> "https:$trimmed"
                        else -> "$baseCdn/${trimmed.removePrefix("/")}"
                    }
                }

                fun addStreamOption(pathVal: String?, label: String, format: String, baseCdn: String = PRIMARY_VIDEO_CDN) {
                    if (pathVal.isNullOrBlank()) return
                    val fullUrl = toCdnUrl(pathVal, baseCdn)
                    if (options.none { it.videoUrl == fullUrl }) {
                        options.add(
                            PlayableStreamOption(
                                qualityLabel = label,
                                format = format,
                                isMuxed = true,
                                videoUrl = fullUrl,
                                providerType = ProviderType.DIRECT,
                                headers = beegHeaders,
                                sourceName = "Beeg"
                            )
                        )
                    }
                }

                if (!playUrlPath.isNullOrBlank()) {
                    val normalizedPath = playUrlPath.trim().trimStart('/')
                    addStreamOption(normalizedPath, "Auto Adaptive (HLS)", "m3u8", FALLBACK_VIDEO_CDN)
                    addStreamOption(normalizedPath, "Auto Mirror (HLS)", "m3u8", PRIMARY_VIDEO_CDN)
                    if (normalizedPath.contains("_TPL_")) {
                        val multiQuals = Regex("""(\d{3,4}p)""").findAll(normalizedPath).map { it.groupValues[1] }.distinct().toList()
                        for (q in listOf("1080p", "720p", "480p", "360p", "240p")) {
                            if (q in multiQuals) {
                                addStreamOption(normalizedPath.replace("_TPL_", q), "$q (HLS)", "m3u8", PRIMARY_VIDEO_CDN)
                            }
                        }
                    }
                }

                // 1. Extract ALL HLS resources (fl_cdn_multi, fl_cdn_1080, fl_cdn_720, fl_cdn_480, fl_cdn_360, fl_cdn_240)
                fun addHlsObject(hlsObj: JSONObject?) {
                    if (hlsObj == null) return
                    val multi = hlsObj.optString("fl_cdn_multi", "")
                    if (multi.isNotBlank()) {
                        addStreamOption(multi, "Auto Adaptive (HLS)", "m3u8", PRIMARY_VIDEO_CDN)
                    }
                    val orderedQualities = listOf("1080", "720", "480", "360", "240")
                    for (q in orderedQualities) {
                        val p = hlsObj.optString("fl_cdn_$q", "")
                        if (p.isNotBlank()) {
                            addStreamOption(p, "${q}p (HLS)", "m3u8", PRIMARY_VIDEO_CDN)
                        }
                    }
                    // Catch any remaining keys (e.g. 2160p, 1440p)
                    val keys = hlsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k == "fl_cdn_multi") continue
                        val p = hlsObj.optString(k, "")
                        if (p.isNotBlank()) {
                            val qNum = Regex("""(\d{3,4})""").find(k)?.groupValues?.get(1)
                            val lbl = if (qNum != null) "${qNum}p (HLS)" else "HD (HLS)"
                            addStreamOption(p, lbl, "m3u8", PRIMARY_VIDEO_CDN)
                        }
                    }
                    // Add fallback CDN mirror for fl_cdn_multi in case primary CDN node fails
                    if (multi.isNotBlank()) {
                        addStreamOption(multi, "Auto Mirror (HLS)", "m3u8", FALLBACK_VIDEO_CDN)
                    }
                }

                addHlsObject(fileObj?.optJSONObject("hls_resources"))
                addHlsObject(fileObj?.optJSONObject("hls_resources_tmp"))

                if (fcFacts != null) {
                    for (fIdx in 0 until fcFacts.length()) {
                        val f = fcFacts.optJSONObject(fIdx) ?: continue
                        addHlsObject(f.optJSONObject("hls_resources"))
                        addHlsObject(f.optJSONObject("hls_resources_tmp"))
                    }
                }

                // 2. Extract direct MP4 resources (fl_cdn_1080, fl_cdn_720, fl_cdn_480, etc.)
                fun addResourcesObject(resObj: JSONObject?) {
                    if (resObj == null) return
                    val keys = resObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val pathVal = resObj.optString(k, "")
                        if (pathVal.isNotBlank()) {
                            val qNum = Regex("""(\d{3,4})""").find(k)?.groupValues?.get(1)
                            val qualLabel = if (qNum != null) "${qNum}p (MP4)" else "480p (MP4)"
                            val isHls = pathVal.contains(".m3u8", ignoreCase = true)
                            addStreamOption(pathVal, qualLabel, if (isHls) "m3u8" else "mp4", PRIMARY_VIDEO_CDN)
                        }
                    }
                }

                addResourcesObject(fileObj?.optJSONObject("resources"))
                if (fcFacts != null) {
                    for (fIdx in 0 until fcFacts.length()) {
                        val f = fcFacts.optJSONObject(fIdx) ?: continue
                        addResourcesObject(f.optJSONObject("resources"))
                    }
                }

                // 3. Fallback MP4 field
                addStreamOption(fileObj?.optString("fallback"), "480p Fallback (MP4)", "mp4", PRIMARY_VIDEO_CDN)
                if (fcFacts != null) {
                    for (fIdx in 0 until fcFacts.length()) {
                        val f = fcFacts.optJSONObject(fIdx) ?: continue
                        addStreamOption(f.optString("fallback"), "480p Fallback (MP4)", "mp4", PRIMARY_VIDEO_CDN)
                    }
                }

                if (options.isNotEmpty()) {
                    val primaryOption = options.first()
                    val hlsUrl = options.firstOrNull { it.format == "m3u8" }?.videoUrl

                    val result = StreamData(
                        videoId = fileId,
                        videoUrl = primaryOption.videoUrl ?: "",
                        title = title,
                        channelName = uploader,
                        channelAvatarUrl = avatarUrl,
                        subscriberCountText = "Beeg Verified Studio • 1080p HD",
                        description = description,
                        tags = parsed?.tags ?: emptyList(),
                        category = parsed?.tags?.firstOrNull(),
                        availableStreamOptions = options,
                        selectedStreamOption = primaryOption,
                        hlsUrl = hlsUrl,
                        relatedVideos = emptyList(),
                        providerId = PROVIDER_ID,
                        thumbnailUrl = thumb,
                        providerType = ProviderType.DIRECT,
                        headers = beegHeaders
                    )
                    streamCache[fileId] = System.currentTimeMillis() to result
                    return@withContext result
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Beeg stream extraction error: ${e.message}", e)
        }

        // Fallback to YtDlpResolver if native extraction failed
        if (context != null) {
            try {
                val targetUrl = "https://beeg.com/$fileId"
                val ytDlpRes = withTimeoutOrNull(9_000L) {
                    YtDlpResolver.extractStreamInfo(context, targetUrl)
                }
                if (ytDlpRes is YouTubeExtractorHelper.ExtractionResult.Success) {
                    val data = ytDlpRes.streamData.copy(
                        providerId = PROVIDER_ID,
                        headers = beegHeaders
                    )
                    streamCache[fileId] = System.currentTimeMillis() to data
                    return@withContext data
                }
            } catch (e: Exception) {
                Log.e(TAG, "YtDlpResolver Beeg fallback failed: ${e.message}")
            }
        }

        null
    }
}
