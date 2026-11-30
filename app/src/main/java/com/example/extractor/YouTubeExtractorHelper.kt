package com.example.extractor

import android.content.Context
import android.util.Log
import java.net.URLEncoder
import com.example.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo

sealed class UrlParseResult {
    data class VideoId(val id: String) : UrlParseResult()
    data class ChannelId(val id: String) : UrlParseResult()
    data class PlaylistId(val id: String) : UrlParseResult()
    data class ShortId(val id: String) : UrlParseResult()
    object SearchQuery : UrlParseResult()
    data class Unknown(val url: String) : UrlParseResult()
    data class ParsedSearchResults(val items: List<VideoItem>) : UrlParseResult()
}

object YouTubeExtractorHelper {
    private const val TAG = "YouTubeExtractorHelper"

    interface CustomPoTokenProvider {
        fun getPoToken(visitorData: String?): String?
    }

    private var customPoTokenProvider: CustomPoTokenProvider? = null

    fun setPoTokenProvider(provider: CustomPoTokenProvider?) {
        customPoTokenProvider = provider
    }

    sealed class ExtractionResult {
        data class Success(val streamData: StreamData) : ExtractionResult()
        data class Error(val errorDetails: ExtractorErrorDetails) : ExtractionResult()
    }

    @Volatile
    private var isNewPipeInitialized = false
    private val initLock = Any()

    fun ensureNewPipeInitialized() {
        if (!isNewPipeInitialized) {
            synchronized(initLock) {
                if (!isNewPipeInitialized) {
                    try {
                        NewPipe.init(DownloaderImpl.getInstance())
                        isNewPipeInitialized = true
                        Log.i(TAG, "NewPipe initialized successfully")
                    } catch (e: Exception) {
                        Log.w(TAG, "NewPipe initialization note: ${e.message}")
                    }
                }
            }
        }
    }

    init {
        ensureNewPipeInitialized()
    }

    private val streamResolutionCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, StreamData>>()
    private val inFlightResolutions = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<ExtractionResult>>()
    private val extractionScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private const val RESOLUTION_CACHE_TTL_MS = 600_000L // 10 minutes

    fun getCachedStream(providerId: String?, urlOrId: String): StreamData? {
        val key = "${providerId ?: ""}_$urlOrId"
        val entry = streamResolutionCache[key] ?: return null
        if (System.currentTimeMillis() - entry.first < RESOLUTION_CACHE_TTL_MS && entry.second.availableStreamOptions.isNotEmpty()) {
            return entry.second
        }
        streamResolutionCache.remove(key)
        return null
    }

    fun cacheStream(providerId: String?, urlOrId: String, data: StreamData) {
        if (data.availableStreamOptions.isNotEmpty()) {
            val key = "${providerId ?: ""}_$urlOrId"
            streamResolutionCache[key] = Pair(System.currentTimeMillis(), data)
        }
    }

    suspend fun fetchYouTubeTrending(context: Context? = null, page: Int = 1, forceRefresh: Boolean = false): List<VideoItem> = withContext(Dispatchers.IO) {
        val combinedTrending = mutableListOf<VideoItem>()

        val trendingQueries = listOf(
            "trending music",
            "trending gaming",
            "trending entertainment",
            "viral videos",
            "latest technology",
            "popular podcasts",
            "trending sports highlights"
        )
        val baseIndex = ((page - 1).coerceAtLeast(0) + if (forceRefresh) (1..trendingQueries.size).random() else 0) % trendingQueries.size
        val primaryQuery = trendingQueries[baseIndex]
        val secondaryQuery = trendingQueries[(baseIndex + 1) % trendingQueries.size]

        coroutineScope {
            val primaryDeferred = async {
                try {
                    withTimeoutOrNull(6500L) {
                        searchYouTube(primaryQuery, context = null, allowYtDlpFallback = false).take(22)
                    } ?: emptyList()
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "Primary trending search note: ${e.message}")
                    emptyList()
                }
            }

            val secondaryDeferred = async {
                try {
                    withTimeoutOrNull(6500L) {
                        searchYouTube(secondaryQuery, context = null, allowYtDlpFallback = false).take(18)
                    } ?: emptyList()
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "Secondary trending search note: ${e.message}")
                    emptyList()
                }
            }

            combinedTrending.addAll(primaryDeferred.await())
            combinedTrending.addAll(secondaryDeferred.await())
        }

        if (combinedTrending.isEmpty()) {
            try {
                val fallbackResults = kotlinx.coroutines.withTimeoutOrNull(5500L) {
                    searchYouTube("trending", context = null, allowYtDlpFallback = false).take(20)
                } ?: emptyList()
                combinedTrending.addAll(fallbackResults)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "Fallback search note: ${e.message}")
            }
        }

        combinedTrending.distinctBy { it.id }
    }

    suspend fun searchYouTube(
        query: String,
        context: Context? = null,
        allowYtDlpFallback: Boolean = true
    ): List<VideoItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()

        val cleanQuery = when {
            query.startsWith("ytsearch:", ignoreCase = true) -> query.substringAfter("ytsearch:").trim()
            query.startsWith("youtube:search:", ignoreCase = true) -> query.substringAfter("youtube:search:").trim()
            query.startsWith("youtube:search_url:", ignoreCase = true) -> query.substringAfter("youtube:search_url:").trim()
            query.startsWith("youtube:music:search_url:", ignoreCase = true) -> query.substringAfter("youtube:music:search_url:").trim()
            query.startsWith("youtube:music:", ignoreCase = true) -> "${query.substringAfter("youtube:music:").trim()} music"
            query.startsWith("ytuser:", ignoreCase = true) -> query.substringAfter("ytuser:").trim()
            query.startsWith("youtube:user:", ignoreCase = true) -> query.substringAfter("youtube:user:").trim()
            query.startsWith("youtube:playlist:", ignoreCase = true) -> query.substringAfter("youtube:playlist:").trim()
            query.startsWith("youtube:tab:", ignoreCase = true) -> query.substringAfter("youtube:tab:").trim()
            query.equals(":ytrec", ignoreCase = true) || query.equals("youtube:recommended", ignoreCase = true) -> "trending"
            query.equals(":ytfav", ignoreCase = true) || query.equals("youtube:favorites", ignoreCase = true) -> "top music favorites"
            query.equals(":ythis", ignoreCase = true) || query.equals("youtube:history", ignoreCase = true) -> "latest videos"
            query.equals(":ytnotif", ignoreCase = true) || query.equals("youtube:notif", ignoreCase = true) -> "news notifications"
            query.equals(":ytsubs", ignoreCase = true) || query.equals("youtube:subscriptions", ignoreCase = true) -> "popular channels"
            query.equals(":ytwatchlater", ignoreCase = true) || query.equals("youtube:watchlater", ignoreCase = true) -> "watch later mix"
            query.startsWith("youtube:", ignoreCase = true) -> query.substringAfter("youtube:").trim()
            else -> query.trim()
        }

        // Step 1: NewPipe Search
        try {
            ensureNewPipeInitialized()
            val searchExtractor = ServiceList.YouTube.getSearchExtractor(cleanQuery)
            searchExtractor.fetchPage()
            val items = searchExtractor.initialPage?.items?.filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>()
                ?.mapNotNull { item ->
                    val vId = when {
                        item.url.contains("v=") -> item.url.substringAfter("v=").substringBefore("&").substringBefore("?")
                        item.url.contains("youtu.be/") -> item.url.substringAfter("youtu.be/").substringBefore("?").substringBefore("&")
                        item.url.length == 11 -> item.url
                        else -> item.url.substringAfterLast("/").takeIf { it.length == 11 }
                    }
                    if (vId.isNullOrBlank()) return@mapNotNull null
                    val thumb = "https://i.ytimg.com/vi/$vId/hqdefault.jpg"
                    val uploaderAvatar = try {
                        item.uploaderAvatars?.firstOrNull()?.url
                    } catch (e: Exception) {
                        null
                    }
                    val uploaderUrl = try { item.uploaderUrl } catch (e: Exception) { null }
                    val shortDesc = try { item.shortDescription } catch (_: Exception) { null }
                    val uploadDate = item.textualUploadDate ?: item.uploadDate?.offsetDateTime()?.toString()
                    val videoItem = VideoItem(
                        id = vId,
                        title = item.name ?: "YouTube Video",
                        uploaderName = item.uploaderName ?: "YouTube",
                        uploaderUrl = uploaderUrl,
                        uploaderAvatarUrl = uploaderAvatar,
                        viewCount = item.viewCount,
                        durationSeconds = item.duration,
                        uploadDate = uploadDate,
                        thumbnailUrl = thumb,
                        description = shortDesc,
                        providerId = "youtube"
                    )
                    if (com.example.util.LanguageFilterHelper.isAllowedVideoItem(videoItem)) videoItem else null
                } ?: emptyList()
            if (items.isNotEmpty()) {
                Log.i(TAG, "Fetched ${items.size} search results for '$cleanQuery' via NewPipe")
                return@withContext items
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "NewPipe search failed for '$cleanQuery': ${e.message}")
        }

        // Step 2: yt-dlp YouTube search fallback if NewPipe fails or returns empty
        if (allowYtDlpFallback && context != null) {
            try {
                val ytDlpResults = YtDlpResolver.search(context, cleanQuery, limit = 20, providerId = "youtube")
                if (ytDlpResults.isNotEmpty()) {
                    Log.i(TAG, "Fetched ${ytDlpResults.size} search results for '$cleanQuery' via yt-dlp fallback")
                    return@withContext ytDlpResults
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "yt-dlp search fallback note for '$cleanQuery': ${e.message}")
            }
        }

        emptyList()
    }

    suspend fun fetchChannelDetails(
        channelNameOrUrl: String,
        context: Context? = null,
        fallbackAvatar: String? = null
    ): ChannelDetails = withContext(Dispatchers.IO) {
        val trimmed = channelNameOrUrl.trim()
        val brand = com.example.util.ChannelLogoHelper.getBrandInfo(trimmed, fallbackAvatar)
        var cleanName = if (trimmed.startsWith("http") || trimmed.startsWith("@")) {
            brand.brandName
        } else {
            trimmed
        }
        if (cleanName.isBlank()) cleanName = "Creator Channel"

        val handle = if (cleanName.startsWith("@")) cleanName else "@${cleanName.replace("\\s+".toRegex(), "").lowercase()}"
        var channelAvatar = fallbackAvatar ?: brand.logoUrls.firstOrNull()
        val bannerUrl: String? = null
        val description = "Welcome to the official channel of $cleanName. Watch our latest videos, specials, and exclusive content."
        val subscriberCount = brand.subscriberCountText.ifBlank { "850K subscribers" }
        val videoList = mutableListOf<VideoItem>()

        try {
            val searchResults = searchYouTube(cleanName, context)
            val exactMatches = searchResults.filter { 
                it.uploaderName.equals(cleanName, ignoreCase = true) ||
                it.uploaderName.contains(cleanName, ignoreCase = true) ||
                cleanName.contains(it.uploaderName, ignoreCase = true)
            }

            if (exactMatches.isNotEmpty()) {
                videoList.addAll(exactMatches)
                if (channelAvatar == null) {
                    channelAvatar = exactMatches.firstOrNull { !it.uploaderAvatarUrl.isNullOrBlank() }?.uploaderAvatarUrl
                }
            } else if (searchResults.isNotEmpty()) {
                videoList.addAll(searchResults.take(15))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Search fallback for channel '$cleanName' failed: ${e.message}")
        }

        // Secondary search if needed
        if (videoList.size < 4) {
            try {
                val more = searchYouTube("$cleanName official", context)
                val seen = videoList.map { it.id }.toSet()
                videoList.addAll(more.filterNot { seen.contains(it.id) })
            } catch (e: Exception) {
                // ignore
            }
        }

        val shorts = videoList.filter { it.durationSeconds in 1..65 }.take(12)
        val regularVideos = videoList.filterNot { it.durationSeconds in 1..65 }
        val finalVideos = if (regularVideos.isNotEmpty()) regularVideos else videoList

        val videoCountText = if (videoList.isNotEmpty()) "${videoList.size} videos" else "90+ videos"

        return@withContext ChannelDetails(
            channelId = cleanName.lowercase().replace("[^a-z0-9]".toRegex(), "_").take(30),
            name = cleanName,
            handle = handle,
            avatarUrl = channelAvatar,
            bannerUrl = bannerUrl,
            subscriberCount = subscriberCount,
            videoCount = videoCountText,
            description = description,
            totalViews = "450M views",
            joinedDate = "Joined 2020",
            isVerified = true,
            videos = finalVideos.distinctBy { it.id },
            shorts = shorts.distinctBy { it.id }
        )
    }

    suspend fun resolveStream(urlOrId: String, context: Context? = null, providerId: String? = null): ExtractionResult {
        val cached = getCachedStream(providerId, urlOrId)
        if (cached != null) {
            Log.i(TAG, "Returning cached stream for $urlOrId (provider: $providerId)")
            return ExtractionResult.Success(cached)
        }

        val cacheKey = "${providerId ?: ""}_$urlOrId"
        val existingDeferred = inFlightResolutions[cacheKey]
        if (existingDeferred != null && existingDeferred.isActive) {
            return existingDeferred.await()
        }

        val newDeferred = extractionScope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            resolveStreamInternal(urlOrId, context, providerId)
        }
        val activeDeferred = inFlightResolutions.putIfAbsent(cacheKey, newDeferred)
            ?.takeIf { it.isActive }
            ?: newDeferred

        val result = try {
            activeDeferred.await()
        } finally {
            inFlightResolutions.remove(cacheKey, activeDeferred)
        }

        if (result is ExtractionResult.Success) {
            val data = result.streamData
            cacheStream(providerId, urlOrId, data)
            if (!data.providerId.isNullOrBlank()) {
                cacheStream(data.providerId, urlOrId, data)
                if (data.videoId.isNotBlank() && data.videoId != urlOrId) {
                    cacheStream(data.providerId, data.videoId, data)
                }
            }
        }
        return result
    }

    private suspend fun resolveStreamInternal(urlOrId: String, context: Context? = null, providerId: String? = null): ExtractionResult = withContext(Dispatchers.IO) {

        // Step 0: Direct M3U8 / Local file handling (zero transcoding/downloading)
        val isM3u8OrLocal = providerId == "m3u8" || providerId == "local" ||
                urlOrId.startsWith("content://") || urlOrId.startsWith("file://") ||
                urlOrId.contains(".m3u8", ignoreCase = true) || urlOrId.startsWith("m3u8_") || urlOrId.startsWith("local_")

        if (isM3u8OrLocal) {
            val isHls = urlOrId.contains(".m3u8", ignoreCase = true)
            val effectiveUrl = urlOrId

            val option = PlayableStreamOption(
                qualityLabel = if (isHls) "HLS Master Stream" else "Original Video",
                format = if (isHls) "hls" else "mp4",
                isMuxed = true,
                videoUrl = effectiveUrl,
                audioUrl = null,
                providerType = com.example.model.ProviderType.DIRECT,
                headers = mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            )
            val streamData = StreamData(
                videoId = urlOrId,
                videoUrl = effectiveUrl,
                title = if (isHls) "M3U8 Stream" else "Local Video",
                channelName = "Direct Media",
                channelAvatarUrl = null,
                description = "Saved Stream Reference / Device Video",
                availableStreamOptions = listOf(option),
                selectedStreamOption = option,
                hlsUrl = if (isHls) effectiveUrl else null,
                providerId = if (isHls) "m3u8" else "local",
                providerType = com.example.model.ProviderType.DIRECT,
                headers = option.headers
            )
            return@withContext ExtractionResult.Success(streamData)
        }

        // Step 0.5: Check registered specialized extractor plugins (HiAnime, AniWatch, Hanime, Coomer, PMVHaven)
        if (context != null) {
            val pluginStream = com.example.extractor.plugins.ExtractorPluginManager.tryExtractWithPlugin(context, urlOrId)
            if (pluginStream != null) {
                Log.i(TAG, "Resolved via specialized ExtractorPlugin for $urlOrId")
                return@withContext ExtractionResult.Success(pluginStream)
            }
        }

        val isTubiTv = providerId == "tubitv" || providerId == "tubi" ||
                urlOrId.contains("tubitv.com", ignoreCase = true) || urlOrId.contains("tubi.tv", ignoreCase = true) ||
                urlOrId.startsWith("tubitv:", ignoreCase = true) || urlOrId.startsWith("tubi:", ignoreCase = true)
        if (isTubiTv) {
            val tubiData = TubiTvProvider.getStreamData(urlOrId, context)
            if (tubiData != null) {
                Log.i(TAG, "Resolved via TubiTvProvider for $urlOrId")
                return@withContext ExtractionResult.Success(tubiData)
            }
        }

        val isArchive = providerId == "archive_org" || providerId == "archive" || urlOrId.contains("archive.org") || urlOrId.startsWith("archive_") || urlOrId.startsWith("archive:")
        if (isArchive) {
            val archiveData = ArchiveOrgProvider.getStreamData(urlOrId, context)
            if (archiveData != null) {
                Log.i(TAG, "Resolved via ArchiveOrgProvider for $urlOrId")
                return@withContext ExtractionResult.Success(archiveData)
            } else if (context != null) {
                val cleanId = ArchiveOrgProvider.extractId(urlOrId)
                val archiveUrl = if (urlOrId.startsWith("http")) urlOrId else "https://archive.org/details/$cleanId"
                Log.i(TAG, "Routing Archive.org to YtDlpResolver fallback for $archiveUrl")
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(12_000L) { YtDlpResolver.extractStreamInfo(context, archiveUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ytdlResult
                }
            }
            return@withContext ExtractionResult.Error(
                ExtractorErrorDetails(
                    errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                    message = "Archive.org video could not be loaded",
                    rawExceptionName = "ArchiveExtractionException",
                    fullStackTrace = "",
                    urlOrId = urlOrId
                )
            )
        }

        val isSupJav = providerId == "supjav" || providerId == "supajav" ||
                urlOrId.contains("supjav") || urlOrId.contains("supajav") ||
                urlOrId.contains("tvlogy") || urlOrId.startsWith("supjav_", ignoreCase = true) ||
                urlOrId.startsWith("supajav_", ignoreCase = true) ||
                urlOrId.startsWith("supjav:", ignoreCase = true) || urlOrId.startsWith("supajav:", ignoreCase = true)
        if (isSupJav) {
            val supjavData = SupJavProvider.getStreamData(urlOrId, context)
            if (supjavData != null) {
                Log.i(TAG, "Resolved via SupJavProvider for $urlOrId")
                return@withContext ExtractionResult.Success(supjavData)
            }
            return@withContext ExtractionResult.Error(
                ExtractorErrorDetails(
                    errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                    message = "Unable to extract stream from SupJav",
                    rawExceptionName = "SupJavExtractionException",
                    fullStackTrace = "",
                    urlOrId = urlOrId
                )
            )
        }

        val isSextb = providerId == "sextb" || urlOrId.contains("sextb.net") || urlOrId.contains("sextb.date") ||
                urlOrId.contains("sextb.cc") || urlOrId.contains("streamtb.me") || urlOrId.contains("streamtb.com") ||
                urlOrId.contains("stbturbo") || urlOrId.startsWith("sextb:", ignoreCase = true)
        if (isSextb) {
            val sextbData = SextbProvider.getStreamData(urlOrId, context)
            if (sextbData != null) {
                Log.i(TAG, "Resolved via SextbProvider for $urlOrId")
                return@withContext ExtractionResult.Success(sextbData)
            }
            return@withContext ExtractionResult.Error(
                ExtractorErrorDetails(
                    errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                    message = "Unable to extract stream from SEXТB",
                    rawExceptionName = "SextbExtractionException",
                    fullStackTrace = "",
                    urlOrId = urlOrId
                )
            )
        }

        val isEporner = providerId == "eporner" || urlOrId.contains("eporner.com", ignoreCase = true) || urlOrId.startsWith("eporner:", ignoreCase = true)
        if (isEporner) {
            val epornerData = EpornerProvider.getStreamData(urlOrId, context)
            if (epornerData != null) {
                Log.i(TAG, "Resolved via EpornerProvider for $urlOrId")
                return@withContext ExtractionResult.Success(epornerData)
            } else if (context != null) {
                val epVid = EpornerProvider.extractVideoId(urlOrId)
                val fullEpUrl = if (urlOrId.startsWith("http", ignoreCase = true)) urlOrId else "https://www.eporner.com/video-$epVid/"
                Log.i(TAG, "Routing Eporner to YtDlpResolver for $fullEpUrl")
                val ytRes = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullEpUrl) }
                if (ytRes is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytRes.streamData.copy(providerId = EpornerProvider.PROVIDER_ID)
                    )
                }
                return@withContext ytRes ?: ExtractionResult.Error(
                    ExtractorErrorDetails(
                        ExtractorErrorType.NO_PLAYABLE_STREAMS,
                        "Eporner resolution timed out",
                        "Timeout",
                        "Timed out",
                        urlOrId
                    )
                )
            }
        }

        val isRutube = providerId == "rutube" || RutubeProvider.isRutubeIdentifier(urlOrId)
        if (isRutube) {
            val rtData = RutubeProvider.getStreamData(urlOrId, context)
            if (rtData != null && rtData.availableStreamOptions.isNotEmpty()) {
                Log.i(TAG, "Resolved via RutubeProvider for $urlOrId")
                return@withContext ExtractionResult.Success(rtData)
            } else if (context != null) {
                val rtId = RutubeProvider.extractVideoId(urlOrId)
                val fullRtUrl = if (urlOrId.startsWith("http", ignoreCase = true)) urlOrId else "https://rutube.ru/video/$rtId/"
                val rtYtdl = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullRtUrl) }
                if (rtYtdl is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        rtYtdl.streamData.copy(providerId = RutubeProvider.PROVIDER_ID)
                    )
                }
                return@withContext rtYtdl ?: ExtractionResult.Error(
                    ExtractorErrorDetails(
                        ExtractorErrorType.NO_PLAYABLE_STREAMS,
                        "RuTube resolution timed out",
                        "Timeout",
                        "Timed out",
                        urlOrId
                    )
                )
            }
        }

        val isPornhub = providerId == "pornhub" || urlOrId.contains("pornhub.com") || urlOrId.contains("phncdn.com")
        if (isPornhub) {
            val pornhubData = PornhubProvider.getStreamData(urlOrId, context)
            if (pornhubData != null) {
                Log.i(TAG, "Resolved via PornhubProvider for $urlOrId")
                return@withContext ExtractionResult.Success(pornhubData)
            } else if (context != null) {
                Log.i(TAG, "Routing Pornhub to YtDlpResolver for $urlOrId")
                val fullPhUrl = if (urlOrId.startsWith("http")) urlOrId else "https://www.pornhub.com/view_video.php?viewkey=$urlOrId"
                return@withContext (kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullPhUrl) }
                ?: ExtractionResult.Error(ExtractorErrorDetails(ExtractorErrorType.NO_PLAYABLE_STREAMS, "Pornhub resolution timed out", "Timeout", "Timed out", urlOrId)))
            }
        }

        val isRule34 = providerId == "rule34video" || urlOrId.contains("rule34video.com")
        if (isRule34) {
            val r34Data = Rule34VideoProvider.getStreamData(urlOrId, context)
            if (r34Data != null) {
                Log.i(TAG, "Resolved via Rule34VideoProvider for $urlOrId")
                return@withContext ExtractionResult.Success(r34Data)
            } else if (context != null) {
                Log.i(TAG, "Routing Rule34Video to YtDlpResolver for $urlOrId")
                return@withContext (kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                    YtDlpResolver.extractStreamInfo(context, urlOrId)
                } ?: ExtractionResult.Error(
                    ExtractorErrorDetails(
                        errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                        message = "Rule34Video stream resolution timed out",
                        rawExceptionName = "TimeoutException",
                        fullStackTrace = "yt-dlp timed out after 10s",
                        urlOrId = urlOrId
                    )
                ))
            }
        }

        val isCam4 = providerId == "cam4" || urlOrId.contains("cam4.com") || urlOrId.startsWith("cam4:", ignoreCase = true)
        if (isCam4) {
            val cam4Data = CAM4Provider.getStreamData(urlOrId, context)
            if (cam4Data != null) {
                Log.i(TAG, "Resolved via CAM4Provider for $urlOrId")
                return@withContext ExtractionResult.Success(cam4Data)
            }
        }

        val isBigo = providerId == "bigo" || urlOrId.contains("bigo.tv") || urlOrId.contains("bigolive.tv") || urlOrId.startsWith("bigo:", ignoreCase = true)
        if (isBigo) {
            val bigoData = BigoProvider.getStreamData(urlOrId, context)
            if (bigoData != null) {
                Log.i(TAG, "Resolved via BigoProvider for $urlOrId")
                return@withContext ExtractionResult.Success(bigoData)
            } else if (context != null) {
                Log.i(TAG, "Routing Bigo to YtDlpResolver for $urlOrId")
                return@withContext (kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                    YtDlpResolver.extractStreamInfo(context, urlOrId)
                } ?: ExtractionResult.Error(
                    ExtractorErrorDetails(
                        errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                        message = "Bigo stream resolution timed out",
                        rawExceptionName = "TimeoutException",
                        fullStackTrace = "yt-dlp timed out after 10s",
                        urlOrId = urlOrId
                    )
                ))
            }
        }

        val isCamModels = providerId == "cammodels" || urlOrId.contains("cammodels.com") || urlOrId.startsWith("cammodels:", ignoreCase = true)
        if (isCamModels) {
            val cmData = CamModelsProvider.getStreamData(urlOrId, context)
            if (cmData != null) {
                Log.i(TAG, "Resolved via CamModelsProvider for $urlOrId")
                return@withContext ExtractionResult.Success(cmData)
            }
        }

        val isChaturbate = providerId == "chaturbate" || urlOrId.contains("chaturbate.com") || urlOrId.startsWith("chaturbate:", ignoreCase = true)
        if (isChaturbate) {
            val cbData = ChaturbateProvider.getStreamData(urlOrId, context)
            if (cbData != null) {
                Log.i(TAG, "Resolved via ChaturbateProvider for $urlOrId")
                return@withContext ExtractionResult.Success(cbData)
            }
        }

        val isDailymotion = providerId == "dailymotion" || urlOrId.contains("dailymotion.com") || urlOrId.contains("dai.ly") ||
                urlOrId.startsWith("dailymotion:", ignoreCase = true)
        if (isDailymotion) {
            val dmData = DailymotionProvider.getStreamData(urlOrId, context)
            if (dmData != null && dmData.availableStreamOptions.isNotEmpty()) {
                Log.i(TAG, "Resolved via DailymotionProvider for $urlOrId")
                return@withContext ExtractionResult.Success(dmData)
            } else if (context != null) {
                Log.i(TAG, "Routing Dailymotion to YtDlpResolver fallback for $urlOrId")
                val fullDmUrl = when {
                    urlOrId.startsWith("http://") || urlOrId.startsWith("https://") -> urlOrId
                    urlOrId.startsWith("dailymotion:", ignoreCase = true) -> {
                        val id = urlOrId.substringAfter(":").trim('/')
                        if (id.startsWith("http")) id else "https://www.dailymotion.com/video/$id"
                    }
                    else -> "https://www.dailymotion.com/video/$urlOrId"
                }
                val ytDlpRes = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullDmUrl) }
                if (ytDlpRes is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytDlpRes.streamData.copy(providerId = "dailymotion")
                    )
                }
            }
            return@withContext ExtractionResult.Error(
                ExtractorErrorDetails(
                    errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                    message = "Unable to load Dailymotion video stream (video may be private or live stream offline)",
                    rawExceptionName = "DailymotionExtractionException",
                    fullStackTrace = "",
                    urlOrId = urlOrId
                )
            )
        }

        val isThisVid = providerId == "thisvid" || urlOrId.contains("thisvid.com") ||
                urlOrId.startsWith("thisvid:", ignoreCase = true)
        if (isThisVid) {
            val tvData = ThisVidProvider.getStreamData(urlOrId, context)
            if (tvData != null) {
                Log.i(TAG, "Resolved via ThisVidProvider for $urlOrId")
                return@withContext ExtractionResult.Success(tvData)
            } else if (context != null) {
                Log.i(TAG, "Routing ThisVid to YtDlpResolver fallback for $urlOrId")
                val fullUrl = if (urlOrId.startsWith("http")) urlOrId else {
                    val id = urlOrId.substringAfter(":").trim('/')
                    if (id.startsWith("videos/")) "https://thisvid.com/$id" else "https://thisvid.com/videos/$id"
                }
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytdlResult.streamData.copy(providerId = ThisVidProvider.PROVIDER_ID)
                    )
                }
            }
        }

        val isTnaFlix = providerId == "tnaflix" || urlOrId.contains("tnaflix.com") ||
                urlOrId.startsWith("tnaflix:", ignoreCase = true)
        if (isTnaFlix) {
            val tnaData = TnaFlixProvider.getStreamData(urlOrId, context)
            if (tnaData != null) {
                Log.i(TAG, "Resolved via TnaFlixProvider for $urlOrId")
                return@withContext ExtractionResult.Success(tnaData)
            } else if (context != null) {
                Log.i(TAG, "Routing TnaFlix to YtDlpResolver fallback for $urlOrId")
                val fullUrl = if (urlOrId.startsWith("http")) urlOrId else {
                    val id = urlOrId.substringAfter(":").trim('/')
                    if (id.startsWith("video") || id.startsWith("porn-video/")) "https://www.tnaflix.com/$id" else "https://www.tnaflix.com/video$id"
                }
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytdlResult.streamData.copy(providerId = TnaFlixProvider.PROVIDER_ID)
                    )
                }
            }
        }

        val isSpankBang = providerId == "spankbang" || urlOrId.contains("spankbang.", ignoreCase = true) ||
                urlOrId.startsWith("spankbang:", ignoreCase = true)
        if (isSpankBang) {
            val sbData = SpankBangProvider.getStreamData(urlOrId, context)
            if (sbData != null) {
                Log.i(TAG, "Resolved via SpankBangProvider for $urlOrId")
                return@withContext ExtractionResult.Success(sbData)
            } else if (context != null) {
                Log.i(TAG, "Routing SpankBang to YtDlpResolver fallback for $urlOrId")
                val fullUrl = if (urlOrId.startsWith("http")) urlOrId else {
                    val id = urlOrId.substringAfter(":").trim('/')
                    if (id.contains("/video/")) "https://spankbang.com/$id" else "https://spankbang.com/$id/video/"
                }
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytdlResult.streamData.copy(providerId = SpankBangProvider.PROVIDER_ID)
                    )
                }
            }
        }

        val isPlayvid = providerId == "playvid" || urlOrId.contains("playvid.com") ||
                urlOrId.startsWith("playvid:", ignoreCase = true)
        if (isPlayvid) {
            val pvData = PlayvidProvider.getStreamData(urlOrId, context)
            if (pvData != null) {
                Log.i(TAG, "Resolved via PlayvidProvider for $urlOrId")
                return@withContext ExtractionResult.Success(pvData)
            } else if (context != null) {
                Log.i(TAG, "Routing Playvid to YtDlpResolver fallback for $urlOrId")
                val fullUrl = if (urlOrId.startsWith("http")) urlOrId else {
                    val id = urlOrId.substringAfter(":").trim('/')
                    if (id.startsWith("watch/")) "https://www.playvid.com/$id" else "https://www.playvid.com/watch/$id"
                }
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytdlResult.streamData.copy(providerId = PlayvidProvider.PROVIDER_ID)
                    )
                }
            }
        }

        val isTxxx = providerId == "txxx" || urlOrId.contains("txxx.com") || urlOrId.contains("txxx.tube") ||
                urlOrId.startsWith("txxx:", ignoreCase = true)
        if (isTxxx) {
            val txData = TxxxProvider.getStreamData(urlOrId, context)
            if (txData != null) {
                Log.i(TAG, "Resolved via TxxxProvider for $urlOrId")
                return@withContext ExtractionResult.Success(txData)
            } else if (context != null) {
                Log.i(TAG, "Routing Txxx to YtDlpResolver fallback for $urlOrId")
                val fullUrl = if (urlOrId.startsWith("http")) urlOrId else {
                    val id = urlOrId.substringAfter(":").trim('/')
                    if (id.startsWith("videos/")) "https://www.txxx.com/$id" else "https://www.txxx.com/videos/$id"
                }
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytdlResult.streamData.copy(providerId = TxxxProvider.PROVIDER_ID)
                    )
                }
            }
        }

        val isNoodleMagazine = providerId == "noodlemagazine" || providerId == "noodlemag" || urlOrId.contains("noodlemagazine.com") ||
                urlOrId.startsWith("noodlemagazine:", ignoreCase = true) || urlOrId.startsWith("noodlemag:", ignoreCase = true)
        if (isNoodleMagazine) {
            val nmData = NoodleMagazineProvider.getStreamData(urlOrId, context)
            if (nmData != null && nmData.availableStreamOptions.any { !it.videoUrl.isNullOrBlank() && !it.format.equals("embed", true) }) {
                Log.i(TAG, "Resolved via NoodleMagazineProvider for $urlOrId")
                return@withContext ExtractionResult.Success(nmData)
            } else {
                return@withContext ExtractionResult.Error(
                    ExtractorErrorDetails(
                        errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                        message = "NoodleMagazine video could not be resolved. yt-dlp reported 403 anti-bot or no available formats for this video.",
                        rawExceptionName = "NoodleExtractionException",
                        fullStackTrace = "No direct stream formats available from yt-dlp",
                        urlOrId = urlOrId
                    )
                )
            }
        }

        val isVimeo = providerId == "vimeo" || urlOrId.contains("vimeo.com")
        if (isVimeo) {
            val vimeoData = VimeoProvider.getStreamData(urlOrId, context)
            if (vimeoData != null) {
                Log.i(TAG, "Resolved via VimeoProvider for $urlOrId")
                return@withContext ExtractionResult.Success(vimeoData)
            }
        }

        val isCuriosity = providerId == "curiositystream" || providerId == "curiosity" || urlOrId.contains("curiositystream.com") || urlOrId.startsWith("curiositystream:") || urlOrId.startsWith("curiosity:")
        if (isCuriosity) {
            val curiosityData = CuriosityStreamProvider.getStreamData(urlOrId, context)
            if (curiosityData != null) {
                Log.i(TAG, "Resolved via CuriosityStreamProvider for $urlOrId")
                return@withContext ExtractionResult.Success(curiosityData)
            }
        }

        val isTencent = providerId == "tencent" || providerId == "vqq" || providerId == "qq" || providerId == "wetv" ||
                urlOrId.contains("v.qq.com") || urlOrId.contains("video.qq.com") ||
                urlOrId.startsWith("tencent:", ignoreCase = true) || urlOrId.startsWith("vqq:", ignoreCase = true) ||
                urlOrId.contains("wetv.vip")
        if (isTencent) {
            val tencentData = TencentProvider.getStreamData(urlOrId, context)
            if (tencentData != null && tencentData.availableStreamOptions.isNotEmpty()) {
                cacheStream(providerId, urlOrId, tencentData)
                cacheStream(TencentProvider.PROVIDER_ID, urlOrId, tencentData)
                Log.i(TAG, "Resolved via TencentProvider for $urlOrId")
                return@withContext ExtractionResult.Success(tencentData)
            }
        }

        val isGoogleDrive = providerId == "googledrive" || providerId == "gdrive" || providerId == "google_drive" || urlOrId.contains("drive.google.com") || urlOrId.contains("docs.google.com")
        if (isGoogleDrive) {
            val gdriveData = GoogleDriveProvider.getStreamData(urlOrId, context)
            if (gdriveData != null) {
                Log.i(TAG, "Resolved via GoogleDriveProvider for $urlOrId")
                return@withContext ExtractionResult.Success(gdriveData)
            }
        }

        val isImdb = providerId == "imdb" || urlOrId.contains("imdb.com")
        if (isImdb) {
            val imdbData = ImdbProvider.getStreamData(urlOrId, context)
            if (imdbData != null) {
                Log.i(TAG, "Resolved via ImdbProvider for $urlOrId")
                return@withContext ExtractionResult.Success(imdbData)
            }
        }

        val isMxPlayer = providerId == "mxplayer" || urlOrId.contains("mxplayer.in")
        if (isMxPlayer) {
            val mxData = MxPlayerProvider.getStreamData(urlOrId, context)
            if (mxData != null) {
                Log.i(TAG, "Resolved via MxPlayerProvider for $urlOrId")
                return@withContext ExtractionResult.Success(mxData)
            }
        }

        val isPopcornTv = providerId == "popcorntv" || providerId == "popcorn" || urlOrId.contains("popcorntime")
        if (isPopcornTv) {
            val popcornData = PopcornTvProvider.getStreamData(urlOrId, context)
            if (popcornData != null) {
                Log.i(TAG, "Resolved via PopcornTvProvider for $urlOrId")
                return@withContext ExtractionResult.Success(popcornData)
            }
        }

        val isOlaMovies = providerId == "olamovies" || providerId == "ola" ||
                urlOrId.startsWith("olamovies::") || urlOrId.startsWith("olamovies_resolve::") ||
                urlOrId.startsWith("olamovies_ep::") ||
                urlOrId.contains("olamovies.", ignoreCase = true) || urlOrId.contains("ol-am.top", ignoreCase = true)
        if (isOlaMovies) {
            try {
                val olaData = OlaMoviesProvider.getStreamData(urlOrId, context)
                Log.i(TAG, "Resolved via OlaMoviesProvider for $urlOrId")
                return@withContext ExtractionResult.Success(olaData)
            } catch (e: Exception) {
                val realMsg = e.message ?: "OlaMovies stream extraction failed"
                Log.e(TAG, "OlaMovies extraction failed for $urlOrId: $realMsg", e)
                return@withContext ExtractionResult.Error(
                    ExtractorErrorDetails(
                        errorType = if (realMsg.contains("captcha", ignoreCase = true) || realMsg.contains("browser check", ignoreCase = true)) {
                            ExtractorErrorType.RECAPTCHA_REQUIRED
                        } else {
                            ExtractorErrorType.NO_PLAYABLE_STREAMS
                        },
                        message = realMsg,
                        rawExceptionName = e.javaClass.simpleName,
                        fullStackTrace = e.stackTraceToString(),
                        urlOrId = urlOrId,
                        causeInfo = e.cause?.message,
                        technicalFixSuggestion = "OlaMovies runs natively on your phone via Worker proxy (${com.example.util.AppConfig.getOlaMoviesBaseUrl()}). You can update the OlaMovies domain in Settings -> Integrations if the site changed domains."
                    )
                )
            }
        }

        val isDecryptor = providerId == "decryptor" || urlOrId.startsWith("decryptor:") || urlOrId.contains("decryptor")
        if (isDecryptor) {
            val decryptorData = DecryptorProvider.getStreamData(urlOrId, context)
            if (decryptorData != null) {
                Log.i(TAG, "Resolved via DecryptorProvider for $urlOrId")
                return@withContext ExtractionResult.Success(decryptorData)
            }
        }

        val isVidSrc = providerId == "vidsrc" || urlOrId.startsWith("vidsrc:") || urlOrId.contains("vidsrc")
        if (isVidSrc) {
            val vidsrcData = VidSrcProvider.getStreamData(urlOrId, context)
            if (vidsrcData != null) {
                Log.i(TAG, "Resolved via VidSrcProvider for $urlOrId")
                return@withContext ExtractionResult.Success(vidsrcData)
            }
        }

        val isNuvio = providerId == "nuvio" || providerId?.startsWith("nuvio_") == true ||
                urlOrId.startsWith("nuvio:") || urlOrId.startsWith("nuvio_") ||
                (providerId == null && urlOrId.contains("nuvio"))
        if (isNuvio) {
            val specificSub = when {
                providerId?.startsWith("nuvio_") == true && providerId != "nuvio" -> providerId.removePrefix("nuvio_")
                urlOrId.startsWith("nuvio_") -> urlOrId.substringAfter("nuvio_").substringBefore(":")
                else -> null
            }
            val nuvioData = NuvioProvider.getStreamData(urlOrId, context, specificProviderId = specificSub)
            if (nuvioData != null) {
                Log.i(TAG, "Resolved via NuvioProvider for $urlOrId")
                return@withContext ExtractionResult.Success(nuvioData)
            }
        }

        val isTMDBEmbed = providerId == "tmdb_embed" || providerId == "tmdbembed" || providerId == "tmdb" ||
                providerId?.startsWith("tmdb_") == true ||
                urlOrId.startsWith("tmdb_embed:") || urlOrId.startsWith("tmdb:") || urlOrId.startsWith("tmdb_") ||
                urlOrId.startsWith("movie_") || urlOrId.startsWith("tv_") ||
                urlOrId.contains(":tv:") || urlOrId.contains(":movie:")
        if (isTMDBEmbed) {
            val specificSource = when {
                providerId?.startsWith("tmdb_") == true && providerId != "tmdb_embed" ->
                    com.example.extractor.tmdbembed.TMDBEmbedSource.fromId(providerId.removePrefix("tmdb_"))
                urlOrId.startsWith("tmdb_") && !urlOrId.startsWith("tmdb_embed:") -> {
                    val sub = urlOrId.removePrefix("tmdb_").substringBefore(":")
                    com.example.extractor.tmdbembed.TMDBEmbedSource.fromId(sub)
                }
                else -> com.example.extractor.tmdbembed.TMDBEmbedSource.allSources.firstOrNull { urlOrId.startsWith("tmdb_${it.id}:") }
            }
            val tmdbData = TMDBEmbedProvider.getStreamData(urlOrId, context, specificSource = specificSource)
            if (tmdbData != null) {
                Log.i(TAG, "Resolved via TMDBEmbedProvider (${specificSource?.displayName ?: "Auto"}) for $urlOrId")
                return@withContext ExtractionResult.Success(tmdbData)
            }
        }

        val isXHamster = providerId == "xhamster" || urlOrId.contains("xhamster.com") || urlOrId.contains("xhcdn.com")
        if (isXHamster) {
            val xhData = XHamsterProvider.getStreamData(urlOrId, context)
            if (xhData != null) {
                Log.i(TAG, "Resolved via XHamsterProvider for $urlOrId")
                return@withContext ExtractionResult.Success(xhData)
            } else if (context != null) {
                Log.i(TAG, "Routing xHamster to YtDlpResolver fallback for $urlOrId")
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, urlOrId) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ytdlResult
                }
            }
        }

        val isXVideos = providerId == "xvideos" || urlOrId.contains("xvideos.com")
        if (isXVideos) {
            val xvData = XVideosProvider.getStreamData(urlOrId, context)
            if (xvData != null) {
                Log.i(TAG, "Resolved via XVideosProvider for $urlOrId")
                return@withContext ExtractionResult.Success(xvData)
            }
        }

        val isXnxx = providerId == "xnxx" || urlOrId.contains("xnxx.", ignoreCase = true) || urlOrId.startsWith("xnxx:", ignoreCase = true)
        if (isXnxx) {
            val xnData = XnxxProvider.getStreamData(urlOrId, context)
            if (xnData != null) {
                Log.i(TAG, "Resolved via XnxxProvider for $urlOrId")
                return@withContext ExtractionResult.Success(xnData)
            } else if (context != null) {
                Log.i(TAG, "Routing XNXX to YtDlpResolver fallback for $urlOrId")
                val fullUrl = if (urlOrId.startsWith("http")) urlOrId else {
                    val id = urlOrId.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else "https://www.xnxx.com/video-$id/"
                }
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytdlResult.streamData.copy(providerId = XnxxProvider.PROVIDER_ID)
                    )
                }
            }
        }

        val isHellPorno = providerId == "hellporno" || urlOrId.contains("hellporno.", ignoreCase = true) || urlOrId.startsWith("hellporno:", ignoreCase = true)
        if (isHellPorno) {
            val hpData = HellPornoProvider.getStreamData(urlOrId, context)
            if (hpData != null) {
                Log.i(TAG, "Resolved via HellPornoProvider for $urlOrId")
                return@withContext ExtractionResult.Success(hpData)
            } else if (context != null) {
                Log.i(TAG, "Routing HellPorno to YtDlpResolver fallback for $urlOrId")
                val fullUrl = if (urlOrId.startsWith("http")) urlOrId else {
                    val id = urlOrId.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else "https://hellporno.com/videos/$id/"
                }
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytdlResult.streamData.copy(providerId = HellPornoProvider.PROVIDER_ID)
                    )
                }
            }
        }

        val isStripchat = providerId == "stripchat" || urlOrId.contains("stripchat.com") || urlOrId.startsWith("stripchat:", ignoreCase = true)
        if (isStripchat) {
            val scData = StripchatProvider.getStreamData(urlOrId, context)
            if (scData != null) {
                Log.i(TAG, "Resolved via StripchatProvider for $urlOrId")
                return@withContext ExtractionResult.Success(scData)
            }
        }

        val isYouPorn = providerId == "youporn" || urlOrId.contains("youporn.com")
        if (isYouPorn) {
            val ypData = YouPornProvider.getStreamData(urlOrId, context)
            if (ypData != null) {
                Log.i(TAG, "Resolved via YouPornProvider for $urlOrId")
                return@withContext ExtractionResult.Success(ypData)
            }
        }

        val isBeeg = providerId == "beeg" || urlOrId.contains("beeg.com")
        if (isBeeg) {
            val beegData = BeegProvider.getStreamData(urlOrId, context)
            if (beegData != null) {
                Log.i(TAG, "Resolved via BeegProvider for $urlOrId")
                return@withContext ExtractionResult.Success(beegData)
            }
            if (context != null) {
                val fullBeegUrl = if (urlOrId.startsWith("http")) urlOrId else "https://beeg.com/$urlOrId"
                Log.i(TAG, "Routing Beeg to YtDlpResolver fallback for $fullBeegUrl")
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullBeegUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytdlResult.streamData.copy(providerId = BeegProvider.PROVIDER_ID)
                    )
                }
            }
        }

        val isRedTube = providerId == "redtube" || urlOrId.contains("redtube.com")
        if (isRedTube) {
            val rtData = try {
                RedTubeProvider.getStreamData(urlOrId, context)
            } catch (e: Exception) {
                Log.w(TAG, "RedTube native resolution note: ${e.message}")
                null
            }
            if (rtData != null) {
                Log.i(TAG, "Resolved via RedTubeProvider for $urlOrId")
                return@withContext ExtractionResult.Success(rtData)
            } else if (context != null) {
                Log.i(TAG, "Routing RedTube to YtDlpResolver for $urlOrId")
                val fullRtUrl = if (urlOrId.startsWith("http")) urlOrId else "https://www.redtube.com/$urlOrId"
                val ytdlResult = withTimeoutOrNull(12_000L) { YtDlpResolver.extractStreamInfo(context, fullRtUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytdlResult.streamData.copy(providerId = RedTubeProvider.PROVIDER_ID)
                    )
                }
            }
        }

        val is4Tube = providerId == "4tube" || urlOrId.contains("4tube.com") || urlOrId.startsWith("4tube:", ignoreCase = true)
        if (is4Tube) {
            val ftData = FourTubeProvider.getStreamData(urlOrId, context)
            if (ftData != null) {
                Log.i(TAG, "Resolved via FourTubeProvider for $urlOrId")
                return@withContext ExtractionResult.Success(ftData)
            } else if (context != null) {
                Log.i(TAG, "Routing 4tube to YtDlpResolver for $urlOrId")
                val clean4tId = urlOrId.substringAfter(":").trim('/')
                val full4tUrl = if (urlOrId.startsWith("http")) urlOrId else if (clean4tId.startsWith("videos/")) "https://www.4tube.com/$clean4tId" else "https://www.4tube.com/videos/$clean4tId"
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, full4tUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(
                        ytdlResult.streamData.copy(providerId = FourTubeProvider.PROVIDER_ID)
                    )
                }
            }
        }

        val isHanime1 = providerId == "hanime1" || providerId == "hanime" || urlOrId.contains("hanime1") || urlOrId.contains("hanime.tv") ||
                urlOrId.startsWith("hanimetv:", ignoreCase = true) || urlOrId.startsWith("hanime1:", ignoreCase = true) || urlOrId.startsWith("hanime:", ignoreCase = true)
        if (isHanime1) {
            val h1Data = Hanime1Provider.getStreamData(urlOrId, context)
            if (h1Data != null) {
                Log.i(TAG, "Resolved via Hanime1Provider for $urlOrId")
                return@withContext ExtractionResult.Success(h1Data)
            } else if (context != null) {
                val videoId = Hanime1Provider.extractVideoId(urlOrId)
                val fullUrl = when {
                    urlOrId.startsWith("http") -> urlOrId
                    urlOrId.startsWith("hanimetv:", ignoreCase = true) -> "https://hanime.tv/videos/hentai/$videoId"
                    else -> "https://hanime1.me/watch?v=$videoId"
                }
                val ytdlResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) { YtDlpResolver.extractStreamInfo(context, fullUrl) }
                if (ytdlResult is ExtractionResult.Success) {
                    return@withContext ExtractionResult.Success(ytdlResult.streamData.copy(providerId = "hanime1"))
                }
            }
        }

        val isJavSource = providerId == "123av" || providerId == "javplayer" || providerId == "javtiful" || providerId == "jav_all" ||
                providerId == "jable" || providerId == "missav" ||
                urlOrId.contains("123av.com") || urlOrId.contains("javtiful.com") || urlOrId.contains("jable.tv") || urlOrId.contains("missav") ||
                urlOrId.startsWith("123av_") || urlOrId.startsWith("javtiful_")
        if (isJavSource) {
            try {
                // 1. First attempt instant direct extraction
                val directJavStream = JavVideoExtractor.extractStream(urlOrId, context)
                if (directJavStream != null) {
                    Log.i(TAG, "Resolved via JavVideoExtractor.extractStream for $urlOrId")
                    return@withContext ExtractionResult.Success(directJavStream)
                }

                // 2. Fallback to UnifiedSourceResolver if context available
                if (context != null) {
                    val cleanId = urlOrId.removePrefix("123av_").removePrefix("javtiful_")
                    val identity = com.example.model.MediaIdentity(
                        title = cleanId,
                        rawQueryOrUrl = urlOrId,
                        mediaType = com.example.model.MediaType.JAV
                    )
                    val resolver = com.example.resolver.UnifiedSourceResolver.getInstance(context)
                    val results = resolver.resolveSources(identity).firstOrNull { it.isNotEmpty() } ?: emptyList()

                    val playableCandidates = results.filter { it.urlOrMagnet.startsWith("http") }
                    if (playableCandidates.isNotEmpty()) {
                        val streamOptions = playableCandidates.map { cand ->
                            PlayableStreamOption(
                                qualityLabel = "${cand.quality} • ${cand.serverName}",
                                format = cand.format.ifBlank { "hls" },
                                isMuxed = true,
                                videoUrl = cand.urlOrMagnet,
                                audioUrl = null,
                                providerType = com.example.model.ProviderType.DIRECT,
                                headers = cand.headers,
                                sourceName = cand.providerName,
                                qualityCategory = com.example.util.StreamCategorizer.detectQualityFromText(cand.quality, false, false)
                            )
                        }
                        val top = streamOptions.first()
                        val topCand = playableCandidates.first()
                        val streamData = StreamData(
                            videoId = urlOrId,
                            title = topCand.title.ifBlank { cleanId.uppercase() },
                            channelName = topCand.providerName,
                            channelAvatarUrl = null,
                            description = "JAV High Speed Stream • ${topCand.serverName}",
                            availableStreamOptions = streamOptions,
                            selectedStreamOption = top,
                            providerId = providerId ?: "123av",
                            providerType = com.example.model.ProviderType.DIRECT,
                            headers = top.headers ?: emptyMap()
                        )
                        Log.i(TAG, "Resolved via JAV UnifiedSourceResolver for $urlOrId")
                        return@withContext ExtractionResult.Success(streamData)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "JAV resolution failed for $urlOrId: ${e.message}")
            }
        }

        val isTwitch = providerId == "twitch" || urlOrId.contains("twitch.tv")
        if (isTwitch) {
            val twitchData = TwitchProvider.getStreamData(urlOrId, context)
            if (twitchData != null) {
                Log.i(TAG, "Resolved via TwitchProvider for $urlOrId")
                return@withContext ExtractionResult.Success(twitchData)
            }
        }

        val isBilibili = providerId == "bilibili" ||
                urlOrId.contains("bilibili.com") ||
                urlOrId.contains("b23.tv") ||
                urlOrId.contains("biliintl.com") ||
                urlOrId.contains("live.bilibili.com") ||
                urlOrId.startsWith("bili_live:", ignoreCase = true) ||
                urlOrId.startsWith("bilibili_live:", ignoreCase = true) ||
                urlOrId.startsWith("bili:", ignoreCase = true) ||
                urlOrId.startsWith("bilibili:", ignoreCase = true) ||
                urlOrId.startsWith("bilisearch", ignoreCase = true) ||
                Regex("^(?:BV1[0-9A-Za-z]{9}|(?:av|ep|ss|md)\\d+)$", RegexOption.IGNORE_CASE).matches(urlOrId.trim())
        if (isBilibili) {
            val biliData = BilibiliProvider.getStreamData(urlOrId, context)
            if (biliData != null && biliData.availableStreamOptions.isNotEmpty() && (!biliData.videoUrl.isNullOrBlank() || biliData.selectedStreamOption != null)) {
                Log.i(TAG, "Resolved via BilibiliProvider for $urlOrId")
                return@withContext ExtractionResult.Success(biliData)
            } else if (context != null) {
                Log.i(TAG, "Routing Bilibili to YtDlpResolver for $urlOrId")
                val fullBiliUrl = when {
                    urlOrId.startsWith("http://") || urlOrId.startsWith("https://") -> urlOrId
                    urlOrId.startsWith("bilisearch", ignoreCase = true) -> urlOrId
                    urlOrId.startsWith("bili:", ignoreCase = true) || urlOrId.startsWith("bilibili:", ignoreCase = true) -> {
                        val id = urlOrId.substringAfter(":").trim('/')
                        when {
                            id.startsWith("http") -> id
                            id.startsWith("BV", ignoreCase = true) || id.startsWith("av", ignoreCase = true) -> "https://www.bilibili.com/video/$id"
                            id.startsWith("ep", ignoreCase = true) || id.startsWith("ss", ignoreCase = true) -> "https://www.bilibili.com/bangumi/play/$id"
                            id.startsWith("md", ignoreCase = true) -> "https://www.bilibili.com/bangumi/media/$id"
                            else -> "https://www.bilibili.com/video/$id"
                        }
                    }
                    urlOrId.startsWith("bili_live:", ignoreCase = true) || urlOrId.startsWith("bilibili_live:", ignoreCase = true) -> {
                        val id = urlOrId.substringAfter(":").trim('/')
                        if (id.startsWith("http")) id else "https://live.bilibili.com/$id"
                    }
                    urlOrId.startsWith("BV", ignoreCase = true) || urlOrId.startsWith("av", ignoreCase = true) -> "https://www.bilibili.com/video/$urlOrId"
                    urlOrId.startsWith("ep", ignoreCase = true) || urlOrId.startsWith("ss", ignoreCase = true) -> "https://www.bilibili.com/bangumi/play/$urlOrId"
                    urlOrId.startsWith("md", ignoreCase = true) -> "https://www.bilibili.com/bangumi/media/$urlOrId"
                    else -> "https://www.bilibili.com/video/$urlOrId"
                }
                return@withContext withTimeoutOrNull(12_000L) {
                    YtDlpResolver.extractStreamInfo(context, fullBiliUrl)
                } ?: ExtractionResult.Error(
                    ExtractorErrorDetails(
                        errorType = ExtractorErrorType.NETWORK_ERROR,
                        message = "Bilibili stream extraction timed out.",
                        rawExceptionName = "TimeoutException",
                        fullStackTrace = "",
                        urlOrId = urlOrId
                    )
                )
            }
        }



        val isYouTube = providerId == "youtube" ||
                urlOrId.contains("youtube.com") ||
                urlOrId.contains("youtu.be") ||
                urlOrId.startsWith("ytsearch:", ignoreCase = true) ||
                urlOrId.startsWith("youtube:", ignoreCase = true) ||
                urlOrId.startsWith("ytuser:", ignoreCase = true) ||
                urlOrId.startsWith(":yt", ignoreCase = true) ||
                (urlOrId.length == 11 && !urlOrId.startsWith("http") && !urlOrId.all { it.isDigit() } && (providerId == null || providerId == "youtube"))

        if (isYouTube) {
            val cleanUrl = urlOrId.trim()
            val targetUrl = when {
                cleanUrl.startsWith("youtube:clip:", ignoreCase = true) -> "https://www.youtube.com/clip/${cleanUrl.substringAfter("youtube:clip:")}"
                cleanUrl.startsWith("youtube:shorts:pivot:audio:", ignoreCase = true) -> "https://www.youtube.com/source/${cleanUrl.substringAfter("youtube:shorts:pivot:audio:")}/shorts"
                cleanUrl.startsWith("youtube:playlist:", ignoreCase = true) -> "https://www.youtube.com/playlist?list=${cleanUrl.substringAfter("youtube:playlist:")}"
                cleanUrl.startsWith("youtube:user:", ignoreCase = true) -> "https://www.youtube.com/@${cleanUrl.substringAfter("youtube:user:")}"
                cleanUrl.startsWith("ytuser:", ignoreCase = true) -> "https://www.youtube.com/@${cleanUrl.substringAfter("ytuser:")}"
                cleanUrl.startsWith("youtube:search:", ignoreCase = true) -> "https://www.youtube.com/results?search_query=${URLEncoder.encode(cleanUrl.substringAfter("youtube:search:"), "UTF-8")}"
                cleanUrl.startsWith("ytsearch:", ignoreCase = true) -> "https://www.youtube.com/results?search_query=${URLEncoder.encode(cleanUrl.substringAfter("ytsearch:"), "UTF-8")}"
                cleanUrl.startsWith("youtube:music:", ignoreCase = true) -> "https://music.youtube.com/search?q=${URLEncoder.encode(cleanUrl.substringAfter("youtube:music:"), "UTF-8")}"
                cleanUrl.startsWith("youtube:tab:", ignoreCase = true) -> "https://www.youtube.com/${cleanUrl.substringAfter("youtube:tab:")}"
                cleanUrl.contains("v=") -> "https://www.youtube.com/watch?v=${cleanUrl.substringAfter("v=").substringBefore("&")}"
                cleanUrl.contains("youtu.be/") -> "https://www.youtube.com/watch?v=${cleanUrl.substringAfter("youtu.be/").substringBefore("?")}"
                cleanUrl.contains("youtube.com/embed/live_stream") -> cleanUrl
                cleanUrl.contains("youtube.com/live/") -> "https://www.youtube.com/watch?v=${cleanUrl.substringAfter("youtube.com/live/").substringBefore("?")}"
                cleanUrl.contains("youtube.com/shorts/") -> "https://www.youtube.com/watch?v=${cleanUrl.substringAfter("youtube.com/shorts/").substringBefore("?")}"
                cleanUrl.startsWith("http") -> cleanUrl
                cleanUrl.length == 11 -> "https://www.youtube.com/watch?v=$cleanUrl"
                else -> "https://www.youtube.com/watch?v=$cleanUrl"
            }

            val videoId = when {
                targetUrl.contains("v=") -> targetUrl.substringAfter("v=").substringBefore("&")
                targetUrl.contains("youtu.be/") -> targetUrl.substringAfter("youtu.be/").substringBefore("?")
                targetUrl.contains("/live/") -> targetUrl.substringAfter("/live/").substringBefore("?")
                targetUrl.contains("/shorts/") -> targetUrl.substringAfter("/shorts/").substringBefore("?")
                else -> cleanUrl
            }
            com.example.util.PlaybackPipelineTracker.logExtractionStart(videoId, targetUrl)
            Log.i(TAG, "Resolving YouTube Video ID: '$videoId', Target URL: '$targetUrl'")

            // Step 1: NewPipe Extractor (Primary Instant Fast Extractor)
            try {
                try {
                    NewPipe.init(DownloaderImpl.getInstance())
                } catch (ignored: Exception) {}

                val streamInfo = kotlinx.coroutines.withTimeoutOrNull(4800L) {
                    StreamInfo.getInfo(ServiceList.YouTube, targetUrl)
                } ?: throw java.util.concurrent.TimeoutException("NewPipe StreamInfo timeout after 4.8s")
                val title = streamInfo.name ?: "YouTube Video"
                val uploader = streamInfo.uploaderName ?: "YouTube"
                val desc = streamInfo.description?.getContent() ?: ""
                val thumb = streamInfo.thumbnails?.firstOrNull()?.url ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
                val uploaderAvatar = try {
                    streamInfo.uploaderAvatars?.firstOrNull()?.url
                } catch (e: Exception) {
                    null
                }
                val subCountText = try {
                    val count = streamInfo.uploaderSubscriberCount
                    if (count > 0L) {
                        if (count >= 1_000_000L) "${String.format("%.1f", count / 1_000_000.0)}M subscribers"
                        else if (count >= 1_000L) "${count / 1_000L}K subscribers"
                        else "$count subscribers"
                    } else {
                        null
                    }
                } catch (e: Exception) {
                    null
                }

                val progressiveStreams = streamInfo.videoStreams ?: emptyList()
                val videoOnlyStreams = streamInfo.videoOnlyStreams ?: emptyList()
                val audioStreams = streamInfo.audioStreams ?: emptyList()

                com.example.util.PlaybackPipelineTracker.logNewpipeResult(
                    progressiveCount = progressiveStreams.size,
                    adaptiveCount = videoOnlyStreams.size
                )

                val ytHeaders = mapOf(
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                )

                val bestAudioStream = audioStreams.maxByOrNull { it.averageBitrate }
                val options = mutableListOf<PlayableStreamOption>()

                // 1. Progressive streams (Video + Audio muxed - H.264/MP4 preferred)
                progressiveStreams.forEach { vStream ->
                    val vUrl = vStream.content
                    val resolution = vStream.resolution ?: "720p"
                    val formatName = vStream.format?.name ?: "mp4"
                    if (!vUrl.isNullOrBlank()) {
                        options.add(
                            PlayableStreamOption(
                                qualityLabel = "$resolution Progressive ($formatName)",
                                format = formatName,
                                isMuxed = true,
                                videoStream = vStream,
                                videoUrl = vUrl,
                                providerType = ProviderType.DIRECT,
                                headers = ytHeaders
                            )
                        )
                    }
                }

                // 2. Adaptive Video Streams (Paired with best audio stream - fallback only)
                videoOnlyStreams.forEach { vStream ->
                    val vUrl = vStream.content
                    val resolution = vStream.resolution ?: "1080p"
                    val formatName = vStream.format?.name ?: "mp4"
                    if (!vUrl.isNullOrBlank()) {
                        options.add(
                            PlayableStreamOption(
                                qualityLabel = "$resolution Adaptive ($formatName)",
                                format = formatName,
                                isMuxed = false,
                                videoStream = vStream,
                                audioStream = bestAudioStream,
                                videoUrl = vUrl,
                                audioUrl = bestAudioStream?.content,
                                providerType = ProviderType.DIRECT,
                                headers = ytHeaders
                            )
                        )
                    }
                }

                // 3. HLS Master Playlist
                if (!streamInfo.hlsUrl.isNullOrBlank()) {
                    options.add(
                        PlayableStreamOption(
                            qualityLabel = "Adaptive HLS (m3u8)",
                            format = "m3u8",
                            isMuxed = true,
                            videoUrl = streamInfo.hlsUrl,
                            providerType = ProviderType.DIRECT,
                            headers = ytHeaders
                        )
                    )
                }

                if (options.isNotEmpty()) {
                    // Sort options: prefer progressive muxed streams, then high resolution
                    val sortedOptions = options.sortedWith(
                        compareByDescending<PlayableStreamOption> { parseQualityScore(it) }
                    ).distinctBy { it.qualityLabel }

                    // Priority: First prefer muxed MP4 progressive (720p, then 480p, then 360p, then any mp4 muxed)
                    val muxedMp4Streams = sortedOptions.filter { it.isMuxed && it.format.equals("mp4", ignoreCase = true) && !it.videoUrl.isNullOrBlank() }
                    val bestOption = muxedMp4Streams.firstOrNull { it.qualityLabel.startsWith("720p") }
                        ?: muxedMp4Streams.firstOrNull { it.qualityLabel.startsWith("1080p") }
                        ?: muxedMp4Streams.firstOrNull { it.qualityLabel.startsWith("480p") }
                        ?: muxedMp4Streams.firstOrNull { it.qualityLabel.startsWith("360p") }
                        ?: muxedMp4Streams.firstOrNull()
                        ?: sortedOptions.firstOrNull { it.isMuxed && !it.videoUrl.isNullOrBlank() }
                        ?: sortedOptions.first()

                    com.example.util.PlaybackPipelineTracker.logFormatSelected(
                        label = bestOption.qualityLabel,
                        isMuxed = bestOption.isMuxed,
                        format = bestOption.format,
                        urlSnippet = bestOption.videoUrl?.take(60) ?: "unknown"
                    )

                    val extractedRelated = try {
                        streamInfo.relatedItems?.filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>()?.mapNotNull { item ->
                            val vId = when {
                                item.url.contains("v=") -> item.url.substringAfter("v=").substringBefore("&").substringBefore("?")
                                item.url.contains("youtu.be/") -> item.url.substringAfter("youtu.be/").substringBefore("?").substringBefore("&")
                                item.url.length == 11 -> item.url
                                else -> item.url.substringAfterLast("/").takeIf { it.length == 11 }
                            }
                            if (vId.isNullOrBlank()) return@mapNotNull null
                            val rawThumb = item.thumbnails?.firstOrNull()?.url
                            val thumb = if (!rawThumb.isNullOrBlank()) rawThumb else "https://i.ytimg.com/vi/$vId/hqdefault.jpg"
                            val uploaderAvatar = try { item.uploaderAvatars?.firstOrNull()?.url } catch (e: Exception) { null }
                            val uploaderUrl = try { item.uploaderUrl } catch (e: Exception) { null }
                            VideoItem(
                                id = vId,
                                title = item.name ?: "YouTube Video",
                                uploaderName = item.uploaderName ?: "",
                                uploaderUrl = uploaderUrl,
                                uploaderAvatarUrl = uploaderAvatar,
                                viewCount = item.viewCount.takeIf { it >= 0 } ?: -1L,
                                durationSeconds = item.duration.takeIf { it >= 0 } ?: -1L,
                                uploadDate = item.textualUploadDate,
                                thumbnailUrl = thumb,
                                providerId = "youtube"
                            )
                        } ?: emptyList()
                    } catch (e: Exception) {
                        emptyList()
                    }

                    val extractedCaptions = mutableListOf<CaptionOption>()
                    try {
                        streamInfo.subtitles?.forEach { sub ->
                            val contentUrl = sub.content ?: return@forEach
                            val langName = sub.displayLanguageName ?: sub.languageTag ?: "English"
                            val langCode = sub.languageTag ?: "en"
                            val format = sub.format?.toString()?.lowercase() ?: "vtt"
                            extractedCaptions.add(
                                CaptionOption(
                                    languageName = langName,
                                    languageCode = langCode,
                                    format = format,
                                    url = contentUrl
                                )
                            )
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Error extracting YouTube subtitles: ${e.message}")
                    }

                    val extractedCategory = try {
                        streamInfo.category?.takeIf { it.isNotBlank() }
                    } catch (_: Exception) {
                        null
                    }

                    val bestStoryboardSpec = try {
                        val fs = streamInfo.previewFrames
                            ?.filter { !it.urls.isNullOrEmpty() && it.frameWidth > 0 && it.frameHeight > 0 && it.durationPerFrame > 0 }
                            ?.maxByOrNull { it.frameWidth * it.frameHeight }
                        if (fs != null) {
                            StoryboardSpec(
                                sheetUrls = fs.urls,
                                frameWidth = fs.frameWidth,
                                frameHeight = fs.frameHeight,
                                totalCount = fs.totalCount,
                                durationPerFrameMs = fs.durationPerFrame,
                                framesPerPageX = fs.framesPerPageX.coerceAtLeast(1),
                                framesPerPageY = fs.framesPerPageY.coerceAtLeast(1)
                            )
                        } else null
                    } catch (_: Exception) {
                        null
                    }

                    // Do not stall initial playback waiting on optional DeArrow HTTP lookup
                    val streamData = StreamData(
                        videoId = videoId,
                        videoUrl = bestOption.videoUrl ?: "",
                        title = title,
                        channelName = uploader,
                        channelAvatarUrl = uploaderAvatar,
                        subscriberCountText = subCountText,
                        description = desc,
                        thumbnailUrl = thumb,
                        progressiveStreams = progressiveStreams,
                        videoOnlyStreams = videoOnlyStreams,
                        audioStreams = audioStreams,
                        availableStreamOptions = sortedOptions,
                        selectedStreamOption = bestOption,
                        captionOptions = extractedCaptions,
                        hlsUrl = streamInfo.hlsUrl,
                        relatedVideos = extractedRelated,
                        tags = streamInfo.tags ?: emptyList(),
                        category = extractedCategory,
                        providerId = "youtube",
                        providerType = ProviderType.DIRECT,
                        headers = ytHeaders,
                        chapters = com.example.extractor.chapters.YTCustomChapters.extractChapters(
                            description = desc,
                            durationMs = (streamInfo.duration ?: 0L) * 1000L
                        ),
                        storyboard = bestStoryboardSpec
                    )
                    Log.i(TAG, "NewPipe extraction success: ${sortedOptions.size} formats available. Selected: ${bestOption.qualityLabel}")
                    cacheStream("youtube", videoId, streamData)
                    cacheStream(providerId, urlOrId, streamData)
                    return@withContext ExtractionResult.Success(streamData)
                }
            } catch (e: Exception) {
                Log.w(TAG, "NewPipe extraction failed: ${e.message}")
            }

            // Step 2: yt-dlp Fallback for YouTube ONLY if NewPipe failed
            if (context != null) {
                Log.i(TAG, "YouTube Resolution Step 2 (yt-dlp fallback): $targetUrl")
                try {
                    val ytDlpResult = kotlinx.coroutines.withTimeoutOrNull(12_000L) { YtDlpResolver.extractStreamInfo(context, targetUrl) }
                    if (ytDlpResult is ExtractionResult.Success && ytDlpResult.streamData.availableStreamOptions.isNotEmpty()) {
                        val primary = ytDlpResult.streamData.selectedStreamOption
                            ?: ytDlpResult.streamData.availableStreamOptions.firstOrNull()
                        if (primary != null) {
                            com.example.util.PlaybackPipelineTracker.logFormatSelected(
                                label = primary.qualityLabel,
                                isMuxed = primary.isMuxed,
                                format = primary.format,
                                urlSnippet = primary.videoUrl?.take(60) ?: "unknown"
                            )
                        }
                        return@withContext ytDlpResult
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "yt-dlp fallback YouTube extraction notice: ${e.message}")
                }
            }

            return@withContext ExtractionResult.Error(
                ExtractorErrorDetails(
                    errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                    message = "Unable to resolve playable stream for this video.",
                    rawExceptionName = "StreamResolutionException",
                    fullStackTrace = "",
                    urlOrId = targetUrl,
                    causeInfo = "Both NewPipe and yt-dlp extraction layers were attempted.",
                    technicalFixSuggestion = "Check network connection or try again later."
                )
            )
        } else {
            // Generic non-YouTube URL: only attempt yt-dlp on actual HTTP(S) URLs so invalid source IDs don't trigger ytsearch1:
            if (context != null && urlOrId.startsWith("http", ignoreCase = true)) {
                Log.i(TAG, "Non-YouTube URL, resolving via yt-dlp: $urlOrId")
                return@withContext withTimeoutOrNull(12_000L) {
                    YtDlpResolver.extractStreamInfo(context, urlOrId)
                } ?: ExtractionResult.Error(
                    ExtractorErrorDetails(
                        errorType = ExtractorErrorType.NETWORK_ERROR,
                        message = "Stream extraction timed out.",
                        rawExceptionName = "TimeoutException",
                        fullStackTrace = "",
                        urlOrId = urlOrId
                    )
                )
            } else {
                return@withContext ExtractionResult.Error(
                    ExtractorErrorDetails(
                        errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                        message = "Stream is unavailable for this source identifier.",
                        rawExceptionName = "UnsupportedSourceException",
                        fullStackTrace = "",
                        urlOrId = urlOrId
                    )
                )
            }
        }
    }

    fun parseQualityScore(option: PlayableStreamOption): Long {
        val label = option.qualityLabel
        val regex = Regex("(\\d{3,4})p")
        val match = regex.find(label)
        val height = match?.groupValues?.get(1)?.toIntOrNull() ?: when {
            label.contains("2160", ignoreCase = true) || label.contains("4k", ignoreCase = true) -> 2160
            label.contains("1440", ignoreCase = true) || label.contains("2k", ignoreCase = true) -> 1440
            label.contains("1080", ignoreCase = true) -> 1080
            label.contains("720", ignoreCase = true) -> 720
            label.contains("480", ignoreCase = true) -> 480
            label.contains("360", ignoreCase = true) -> 360
            label.contains("240", ignoreCase = true) -> 240
            label.contains("144", ignoreCase = true) -> 144
            else -> 720
        }
        var score = height * 10_000L
        if (option.format.equals("mp4", ignoreCase = true) || label.contains("mp4", ignoreCase = true)) score += 2_000_000L
        if (option.isMuxed) score += 50_000_000L // Highly prioritize standalone playable streams over adaptive video-only
        return score
    }

    suspend fun fetchStreamData(urlOrId: String, context: Context? = null, providerId: String? = null): ExtractionResult {
        val result = resolveStream(urlOrId, context, providerId)
        if (result is ExtractionResult.Success) {
            val data = result.streamData
            if (data.tags.isEmpty()) {
                val enrichedTags = com.example.util.SmartTagExtractor.extractTagsFromMetadata(
                    title = data.title,
                    description = data.description,
                    uploader = data.channelName,
                    explicitTags = data.tags,
                    providerId = data.providerId ?: providerId
                )
                val primaryCat = com.example.util.SmartTagExtractor.extractTags(
                    com.example.model.VideoItem(
                        id = data.videoId,
                        title = data.title,
                        uploaderName = data.channelName,
                        description = data.description,
                        providerId = data.providerId ?: providerId,
                        tags = enrichedTags
                    ),
                    maxTags = 1
                ).firstOrNull()?.displayName

                return ExtractionResult.Success(
                    data.copy(
                        tags = enrichedTags,
                        category = data.category ?: primaryCat
                    )
                )
            }
        }
        return result
    }

    suspend fun fetchSearchSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val rawTrimmed = query.trim()
        if (rawTrimmed.isBlank()) return@withContext emptyList()

        val sanitized = com.example.util.SmartSearchSanitizer.sanitizeQuery(rawTrimmed)
        val q = sanitized.cleanQuery
        val suggestions = mutableListOf<String>()

        if (sanitized.wasCleaned) {
            suggestions.add(sanitized.cleanQuery)
            if (sanitized.didYouMean != null && sanitized.didYouMean != sanitized.cleanQuery) {
                suggestions.add(sanitized.didYouMean)
            }
        }

        // 1. Fetch from Google / YouTube Suggest API using cleaned query
        try {
            val encoded = java.net.URLEncoder.encode(q, "UTF-8")
            val url = "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=$encoded"
            val req = okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .build()

            val client = com.example.util.NetworkManager.scraperClient.newBuilder()
                .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .build()

            val jsonStr = client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }

            if (!jsonStr.isNullOrBlank()) {
                val jsonArr = org.json.JSONArray(jsonStr)
                if (jsonArr.length() > 1) {
                    val suggestionArr = jsonArr.optJSONArray(1)
                    if (suggestionArr != null) {
                        for (i in 0 until suggestionArr.length()) {
                            val suggestion = suggestionArr.optString(i)
                            if (suggestion.isNotBlank()) {
                                suggestions.add(suggestion)
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch suggestions from suggestqueries: ${e.message}")
        }

        // 2. Fallback to YouTube suggestqueries endpoint (client=youtube)
        if (suggestions.isEmpty()) {
            try {
                val encoded = java.net.URLEncoder.encode(q, "UTF-8")
                val url = "https://suggestqueries.google.com/complete/search?client=youtube&q=$encoded"
                val req = okhttp3.Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .build()

                val client = com.example.util.NetworkManager.scraperClient.newBuilder()
                    .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                val responseStr = client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }

                if (!responseStr.isNullOrBlank()) {
                    val pattern = java.util.regex.Pattern.compile("\\[\"([^\"]+)\",\\s*0\\]")
                    val matcher = pattern.matcher(responseStr)
                    while (matcher.find()) {
                        val suggestion = matcher.group(1)
                        if (!suggestion.isNullOrBlank()) {
                            suggestions.add(suggestion)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Secondary YouTube suggestion fetch failed: ${e.message}")
            }
        }

        return@withContext suggestions.distinct()
    }

    data class EnrichedVideoMetadata(
        val videoId: String,
        val title: String,
        val uploaderName: String,
        val description: String?,
        val category: String?,
        val tags: List<String>,
        val durationSeconds: Long,
        val thumbnailUrl: String?
    )

    private val metadataTagCache = java.util.concurrent.ConcurrentHashMap<String, EnrichedVideoMetadata>()

    /**
     * Fetches full YouTube metadata (tags, category, description, duration, uploader) once
     * when a video is saved to Watch Later or a playlist, without resolving full playback streams.
     */
    suspend fun fetchVideoMetadataForTagging(
        videoIdOrUrl: String,
        providerId: String? = "youtube"
    ): EnrichedVideoMetadata? = withContext(Dispatchers.IO) {
        val clean = videoIdOrUrl.trim()
        if (clean.isBlank() || clean.startsWith("custom_")) return@withContext null

        val pId = (providerId ?: "youtube").lowercase().trim()
        if (pId.isNotBlank() && pId != "youtube" && pId != "yt") {
            return@withContext null
        }

        val targetUrl = when {
            clean.contains("v=") -> "https://www.youtube.com/watch?v=${clean.substringAfter("v=").substringBefore("&")}"
            clean.contains("youtu.be/") -> "https://www.youtube.com/watch?v=${clean.substringAfter("youtu.be/").substringBefore("?")}"
            clean.contains("/shorts/") -> "https://www.youtube.com/watch?v=${clean.substringAfter("/shorts/").substringBefore("?")}"
            clean.startsWith("http") -> clean
            else -> "https://www.youtube.com/watch?v=$clean"
        }

        val vId = when {
            targetUrl.contains("v=") -> targetUrl.substringAfter("v=").substringBefore("&")
            else -> clean
        }

        metadataTagCache[vId]?.let { return@withContext it }

        // Check if already in streamResolutionCache
        getCachedStream("youtube", vId)?.let { cached ->
            val meta = EnrichedVideoMetadata(
                videoId = vId,
                title = cached.title,
                uploaderName = cached.channelName,
                description = cached.description,
                category = cached.category,
                tags = cached.tags,
                durationSeconds = 0L,
                thumbnailUrl = cached.thumbnailUrl
            )
            metadataTagCache[vId] = meta
            return@withContext meta
        }

        try {
            ensureNewPipeInitialized()
            val streamInfo = withTimeoutOrNull(6500L) {
                StreamInfo.getInfo(ServiceList.YouTube, targetUrl)
            } ?: return@withContext null

            val desc = try { streamInfo.description?.content } catch (_: Exception) { null }
            val cat = try { streamInfo.category?.takeIf { it.isNotBlank() } } catch (_: Exception) { null }
            val tags = try { streamInfo.tags?.filter { it.isNotBlank() } ?: emptyList() } catch (_: Exception) { emptyList() }
            val dur = try { streamInfo.duration.takeIf { it > 0 } ?: 0L } catch (_: Exception) { 0L }
            val thumb = try { streamInfo.thumbnails?.firstOrNull()?.url } catch (_: Exception) { null }

            val result = EnrichedVideoMetadata(
                videoId = vId,
                title = streamInfo.name ?: "",
                uploaderName = streamInfo.uploaderName ?: "",
                description = desc,
                category = cat,
                tags = tags,
                durationSeconds = dur,
                thumbnailUrl = thumb
            )
            metadataTagCache[vId] = result
            result
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Metadata enrichment fetch note for $vId: ${e.message}")
            null
        }
    }

    suspend fun searchVideos(query: String, context: Context? = null): FeedResult = withContext(Dispatchers.IO) {
        try {
            val ytItems = searchYouTube(query, context)
            val archiveItems = ArchiveOrgProvider.search(query, 1)
            val combined = (ytItems + archiveItems).distinctBy { it.id }
            FeedResult.Success(combined)
        } catch (e: Exception) {
            FeedResult.Error(
                FeedErrorDetails(
                    rawExceptionName = e.javaClass.simpleName,
                    message = e.message ?: "Search failed",
                    fullStackTrace = e.stackTraceToString(),
                    urlOrQuery = query
                )
            )
        }
    }
}
