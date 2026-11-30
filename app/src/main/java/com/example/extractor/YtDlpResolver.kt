package com.example.extractor

import android.content.Context
import android.util.Log
import com.example.model.*
import dev.ffmpegkit_maintained.ytdlp.YtDlp
import dev.ffmpegkit_maintained.ytdlp.YtDlpRequest
import dev.ffmpegkit_maintained.ytdlp.YtDlpResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

object YtDlpResolver {
    private const val TAG = "YtDlpResolver"

    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    @Volatile
    private var isInitialized = false
    private val initLock = Any()
    private val processSemaphore = kotlinx.coroutines.sync.Semaphore(2)
    private const val STREAM_CACHE_TTL_MS = 5 * 60 * 1000L
    private const val FAILED_CACHE_TTL_MS = 60 * 1000L
    private val streamCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, YouTubeExtractorHelper.ExtractionResult.Success>>()
    private val failedCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, YouTubeExtractorHelper.ExtractionResult.Error>>()
    private val inFlightExtractions = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<YouTubeExtractorHelper.ExtractionResult>>()

    fun ensureInitialized(ctx: Context) {
        if (!isInitialized) {
            synchronized(initLock) {
                if (!isInitialized) {
                    try {
                        YtDlp.init(ctx.applicationContext)
                        YtDlpUpdateManager.injectUpdatedPathIntoPython(ctx.applicationContext)
                        isInitialized = true
                        Log.i(TAG, "yt-dlp-android initialized successfully")
                    } catch (e: Throwable) {
                        Log.w(TAG, "yt-dlp-android init note: ${e.message}")
                    }
                }
            }
        }
    }

    fun prewarm(ctx: Context) {
        ensureInitialized(ctx)
    }

    suspend fun getEngineVersion(ctx: Context): String = withContext(Dispatchers.IO) {
        try {
            val updatedVerFile = java.io.File(ctx.filesDir, "yt_dlp_updated/yt_dlp/version.py")
            if (updatedVerFile.exists()) {
                val text = updatedVerFile.readText()
                val match = Regex("""__version__\s*=\s*'([^']+)'""").find(text)
                if (match != null) return@withContext match.groupValues[1]
            }
            ensureInitialized(ctx)
            val request = YtDlpRequest("https://www.youtube.com")
            request.addOption("--version")
            val response = processSemaphore.withPermit {
                YtDlp.execute(request, null)
            }
            val output = response.output.trim()
            val versionMatch = Regex("""\d{4}\.\d{2}\.\d{2}.*""").find(output)
            if (versionMatch != null) {
                versionMatch.value
            } else if (output.isNotBlank()) {
                output.lines().firstOrNull { it.isNotBlank() } ?: "2024.12.13"
            } else {
                "2024.12.13"
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Notice retrieving yt-dlp engine version: ${e.message}")
            "2024.12.13"
        }
    }

    private val BILI_ID_REGEX = Regex("^(?:BV1[0-9A-Za-z]{9}|(?:av|ep|ss|md)\\d+)$", RegexOption.IGNORE_CASE)

    fun isYtDlpSupportedUrl(url: String): Boolean {
        val u = url.lowercase().trim()
        if (u.startsWith("bilisearch") ||
            BILI_ID_REGEX.matches(url.trim()) ||
            u.contains("b23.tv") ||
            u.startsWith("dailymotion:") ||
            u.startsWith("rutube:") ||
            u.startsWith("tubitv:") ||
            u.startsWith("tubi:") ||
            u.startsWith("amazonminitv:") ||
            u.startsWith("minitv:") ||
            u.startsWith("cam4:") ||
            u.startsWith("4tube:") ||
            u.startsWith("tnaflix:") ||
            u.startsWith("spankbang:") ||
            u.startsWith("playvid:") ||
            u.startsWith("txxx:") ||
            u.startsWith("crunchyroll:") ||
            u.startsWith("sonyliv:") ||
            u.startsWith("hanimetv:") ||
            u.startsWith("hanime1:") ||
            u.startsWith("hanime:") ||
            u.startsWith("noodlemagazine:") ||
            u.startsWith("noodlemag:") ||
            u.startsWith("tencent:") ||
            u.startsWith("vqq:") ||
            u.startsWith("vqq:video") ||
            u.startsWith("vqq:series") ||
            u.startsWith("bigo:") ||
            u.startsWith("cammodels:") ||
            u.startsWith("chaturbate:") ||
            u.startsWith("hellporno:") ||
            u.startsWith("xnxx:") ||
            u.startsWith("stripchat:") ||
            u.startsWith("hotstar:") ||
            u.startsWith("jiohotstar:") ||
            u.startsWith("hotstarseries:") ||
            u.startsWith("sonylivseries:") ||
            u.startsWith("discoverynetworksde:") ||
            u.startsWith("discoveryplusindia:") ||
            u.startsWith("discoveryplusindiashow:") ||
            u.startsWith("discoveryplus") ||
            u.startsWith("disney") ||
            u.startsWith("hbo") ||
            u.startsWith("hbomax") ||
            u.startsWith("max:") ||
            u.startsWith("curiositystream") ||
            u.startsWith("curiosity") ||
            u.startsWith("youtube:") ||
            u.startsWith("ytsearch") ||
            u.startsWith(":ytrec") ||
            u.startsWith("youtubeytbe:") ||
            u.startsWith("youtubelivestreamembed:") ||
            u.startsWith("bilisearch") ||
            u.startsWith("bili:") ||
            u.startsWith("bilibili:")
        ) {
            return true
        }
        val supportedDomains = listOf(
            "youtube.com", "youtu.be",
            "vimeo.com",
            "dailymotion.com", "dai.ly",
            "rutube.ru",
            "bilibili.com", "b23.tv", "biliintl.com",
            "pornhub.com", "phncdn.com",
            "xvideos.com",
            "xnxx.com",
            "hellporno.com", "hellporno.tv",
            "stripchat.com",
            "4tube.com",
            "beeg.com",
            "rule34video.com",
            "redtube.com",
            "xhamster.com",
            "youporn.com",
            "eporner.com",
            "tnaflix.com",
            "spankbang.com",
            "playvid.com", "playvids.com",
            "txxx.com",
            "crunchyroll.com",
            "sonyliv.com",
            "hanime1.me", "hanime1.com", "hanime.tv",
            "noodlemagazine.com",
            "archive.org",
            "hotstar.com", "jiohotstar.com",
            "amazon.in/minitv", "minitv",
            "cam4.com",
            "bigo.tv", "bigolive.tv",
            "cammodels.com",
            "chaturbate.com",
            "discoveryplus.in", "discoveryplus.com",
            "disneyplus.com",
            "hbo.com", "hbomax.com", "max.com", "play.max.com", "play.hbomax.com",
            "curiositystream.com",
            "v.qq.com", "video.qq.com", "qq.com",
            "tiktok.com",
            "tubitv.com", "tubi.tv",
            "twitch.tv",
            "soundcloud.com"
        )
        return supportedDomains.any { u.contains(it) } || (url.length == 11 && !url.contains("/"))
    }

    data class ParsedFormat(
        val formatId: String,
        val url: String,
        val ext: String,
        val resolution: String,
        val width: Int,
        val height: Int,
        val fps: Double,
        val tbr: Double,
        val vbr: Double,
        val abr: Double,
        val vcodec: String,
        val acodec: String,
        val formatNote: String,
        val protocol: String,
        val httpHeaders: Map<String, String> = emptyMap()
    ) {
        val isAudioOnly: Boolean
            get() {
                val noVideo = vcodec == "none" || vcodec == "unknown" || vcodec.isBlank()
                val hasAudio = acodec != "none" && acodec != "unknown" && acodec.isNotBlank()
                val isAudioExt = ext.lowercase() in listOf("m4a", "mp3", "aac", "ogg", "opus", "flac", "wav")
                return noVideo && (hasAudio || isAudioExt)
            }

        val isVideoOnly: Boolean
            get() {
                val hasVideo = vcodec != "none" && vcodec != "unknown" && vcodec.isNotBlank()
                val noAudio = acodec == "none" || acodec == "unknown" || acodec.isBlank()
                return hasVideo && noAudio
            }

        val isMuxed: Boolean
            get() {
                val hasVideo = vcodec != "none" && vcodec != "unknown" && vcodec.isNotBlank()
                val hasAudio = acodec != "none" && acodec != "unknown" && acodec.isNotBlank()
                if (hasVideo && hasAudio) return true
                // Direct progressive MP4/FLV formats (such as Bilibili durl) often omit explicit vcodec/acodec in yt-dlp JSON
                val isDirectVideoExt = ext.lowercase() in listOf("mp4", "flv", "webm", "mkv", "mov", "ts")
                return !isHlsOrDash && !isAudioOnly && !isVideoOnly && isDirectVideoExt
            }

        val isHlsOrDash: Boolean
            get() = protocol.contains("m3u8", ignoreCase = true) ||
                    ext.equals("m3u8", ignoreCase = true) ||
                    ext.equals("mpd", ignoreCase = true) ||
                    protocol.contains("dash", ignoreCase = true)

        val isH264: Boolean
            get() = vcodec.startsWith("avc", ignoreCase = true) || vcodec.startsWith("h264", ignoreCase = true)

        val isP2pHost: Boolean
            get() {
                val lower = url.lowercase()
                return lower.contains("mcdn.bilivideo") || lower.contains("szbdyd.com") ||
                        lower.contains(".p2p.") || Regex("https?://xy\\d+x").containsMatchIn(lower)
            }

        val effectiveHeight: Int
            get() {
                if (height > 0) return height
                val regex = Regex("(\\d{3,4})p?")
                val match = regex.find(resolution) ?: regex.find(formatNote)
                return match?.groupValues?.get(1)?.toIntOrNull() ?: 720
            }

        val qualityScore: Long
            get() {
                var score = effectiveHeight * 10_000_000L
                score += (fps.toLong() * 100_000L)
                if (isH264) {
                    score += 500_000L // Highly compatible hardware decode
                } else if (vcodec.startsWith("vp09", ignoreCase = true) || vcodec.startsWith("vp9", ignoreCase = true)) {
                    score += 30_000L
                } else if (vcodec.startsWith("av01", ignoreCase = true) || vcodec.startsWith("av1", ignoreCase = true)) {
                    score += 20_000L
                }
                if (ext.equals("mp4", ignoreCase = true)) {
                    score += 200_000L
                }
                if (isMuxed) {
                    score += 1_000_000L // Prefer muxed stream for direct playback without merging
                }
                if (isP2pHost) {
                    score -= 50_000_000L // Strongly demote P2P/MCDN nodes that fail on mobile carriers
                }
                score += tbr.toLong()
                return score
            }
    }

    suspend fun extractStreamInfo(ctx: Context, targetUrl: String): YouTubeExtractorHelper.ExtractionResult = withContext(Dispatchers.IO) {
        val cacheKey = targetUrl.trim()
        streamCache[cacheKey]?.let { (ts, cachedRes) ->
            if ((System.currentTimeMillis() - ts) < STREAM_CACHE_TTL_MS &&
                cachedRes.streamData.availableStreamOptions.isNotEmpty()
            ) {
                return@withContext cachedRes
            }
            streamCache.remove(cacheKey)
        }
        failedCache[cacheKey]?.let { (ts, cachedErr) ->
            if ((System.currentTimeMillis() - ts) < FAILED_CACHE_TTL_MS) {
                return@withContext cachedErr
            }
            failedCache.remove(cacheKey)
        }

        val freshDeferred = kotlinx.coroutines.CompletableDeferred<YouTubeExtractorHelper.ExtractionResult>()
        val existingDeferred = inFlightExtractions.putIfAbsent(cacheKey, freshDeferred)
        if (existingDeferred != null) {
            return@withContext existingDeferred.await()
        }

        val finalResult: YouTubeExtractorHelper.ExtractionResult = try {
            val isYouTube = targetUrl.contains("youtube.com") || targetUrl.contains("youtu.be") || (targetUrl.length == 11 && !targetUrl.startsWith("http") && !targetUrl.contains(" "))
            val videoUrl = when {
                targetUrl.startsWith("http://") || targetUrl.startsWith("https://") -> targetUrl
                targetUrl.startsWith("hanimetv:", ignoreCase = true) -> {
                    val slug = targetUrl.substringAfter(":").trim('/')
                    if (slug.startsWith("http")) slug else "https://hanime.tv/videos/hentai/$slug"
                }
                targetUrl.startsWith("hanime1:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else "https://hanime1.me/watch?v=$id"
                }
                targetUrl.startsWith("hanime:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    when {
                        id.startsWith("http") -> id
                        id.all { it.isDigit() } -> "https://hanime1.me/watch?v=$id"
                        else -> "https://hanime.tv/videos/hentai/$id"
                    }
                }
                targetUrl.startsWith("noodlemagazine:", ignoreCase = true) || targetUrl.startsWith("noodlemag:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    when {
                        id.startsWith("http://", ignoreCase = true) || id.startsWith("https://", ignoreCase = true) -> id
                        id.startsWith("watch/", ignoreCase = true) -> "https://noodlemagazine.com/$id"
                        else -> "https://noodlemagazine.com/watch/$id"
                    }
                }
                targetUrl.startsWith("4tube:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else if (id.startsWith("videos/")) "https://www.4tube.com/$id" else "https://www.4tube.com/videos/$id"
                }
                targetUrl.startsWith("spankbang:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else if (id.contains("/video/")) "https://spankbang.com/$id" else "https://spankbang.com/$id/video/"
                }
                targetUrl.startsWith("playvid:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else if (id.startsWith("v/") || id.startsWith("watch/") || id.startsWith("video/")) "https://www.playvids.com/$id" else "https://www.playvids.com/v/$id"
                }
                targetUrl.startsWith("txxx:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else if (id.startsWith("videos/")) "https://www.txxx.com/$id" else "https://www.txxx.com/videos/$id"
                }
                targetUrl.startsWith("tnaflix:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else if (id.startsWith("video") || id.startsWith("porn-video/")) "https://www.tnaflix.com/$id" else "https://www.tnaflix.com/video$id"
                }
                targetUrl.startsWith("thisvid:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else if (id.startsWith("videos/")) "https://thisvid.com/$id" else "https://thisvid.com/videos/$id"
                }
                targetUrl.startsWith("bigo:", ignoreCase = true) -> "https://www.bigo.tv/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("cam4:", ignoreCase = true) -> "https://www.cam4.com/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("chaturbate:", ignoreCase = true) -> "https://chaturbate.com/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("stripchat:", ignoreCase = true) -> "https://stripchat.com/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("hellporno:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else "https://hellporno.com/videos/$id/"
                }
                targetUrl.startsWith("xnxx:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else "https://www.xnxx.com/video-$id/"
                }
                targetUrl.startsWith("cammodels:", ignoreCase = true) -> "https://www.cammodels.com/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("crunchyroll:", ignoreCase = true) -> "https://www.crunchyroll.com/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("sonyliv:", ignoreCase = true) || targetUrl.startsWith("sonylivseries:", ignoreCase = true) -> "https://www.sonyliv.com/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("hotstar:", ignoreCase = true) || targetUrl.startsWith("jiohotstar:", ignoreCase = true) || targetUrl.startsWith("hotstarseries:", ignoreCase = true) -> "https://www.hotstar.com/in/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("discoveryplusindia:", ignoreCase = true) || targetUrl.startsWith("discoveryplusindiashow:", ignoreCase = true) -> "https://www.discoveryplus.in/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("discoverynetworksde:", ignoreCase = true) -> "https://discovery.de/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("discoveryplus:", ignoreCase = true) -> "https://www.discoveryplus.in/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("hbo:", ignoreCase = true) -> "https://play.max.com/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("hbomax:", ignoreCase = true) -> "https://play.max.com/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("max:", ignoreCase = true) -> "https://play.max.com/${targetUrl.substringAfter(":")}"
                targetUrl.startsWith("curiositystream:collections:", ignoreCase = true) -> "https://curiositystream.com/collections/${targetUrl.substringAfter("curiositystream:collections:")}"
                targetUrl.startsWith("curiositystream:series:", ignoreCase = true) -> "https://curiositystream.com/series/${targetUrl.substringAfter("curiositystream:series:")}"
                targetUrl.startsWith("curiositystream:", ignoreCase = true) -> "https://curiositystream.com/video/${targetUrl.substringAfter("curiositystream:")}"
                targetUrl.startsWith("curiosity:", ignoreCase = true) -> "https://curiositystream.com/video/${targetUrl.substringAfter("curiosity:")}"
                targetUrl.startsWith("tubitv:series:", ignoreCase = true) -> "https://tubitv.com/series/${targetUrl.substringAfter("tubitv:series:").trim('/')}"
                targetUrl.startsWith("tubitv:movies:", ignoreCase = true) -> "https://tubitv.com/movies/${targetUrl.substringAfter("tubitv:movies:").trim('/')}"
                targetUrl.startsWith("tubitv:", ignoreCase = true) -> {
                    val sub = targetUrl.substringAfter("tubitv:").trim('/')
                    if (sub.startsWith("http")) sub else if (sub.contains("series")) "https://tubitv.com/series/${sub.substringAfter("series/")}" else "https://tubitv.com/movies/$sub"
                }
                targetUrl.startsWith("tubi:", ignoreCase = true) -> {
                    val sub = targetUrl.substringAfter("tubi:").trim('/')
                    if (sub.startsWith("http")) sub else "https://tubitv.com/movies/$sub"
                }
                targetUrl.startsWith("youtube:playlist:", ignoreCase = true) -> {
                    val plId = targetUrl.substringAfter("youtube:playlist:").trim()
                    if (plId.startsWith("http")) plId else "https://www.youtube.com/playlist?list=$plId"
                }
                targetUrl.startsWith("youtube:recommended:", ignoreCase = true) || targetUrl.equals(":ytrec", ignoreCase = true) -> ":ytrec"
                targetUrl.startsWith("youtube:search:", ignoreCase = true) -> {
                    val q = targetUrl.substringAfter("youtube:search:").trim()
                    if (q.startsWith("ytsearch")) q else "ytsearch1:$q"
                }
                targetUrl.startsWith("youtube:search_url:", ignoreCase = true) -> {
                    val u = targetUrl.substringAfter("youtube:search_url:").trim()
                    if (u.startsWith("http")) u else "https://www.youtube.com/results?search_query=$u"
                }
                targetUrl.startsWith("youtubelivestreamembed:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter("youtubelivestreamembed:").trim()
                    if (id.startsWith("http")) id else "https://www.youtube.com/embed/$id"
                }
                targetUrl.startsWith("youtubeytbe:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter("youtubeytbe:").trim()
                    if (id.startsWith("http")) id else "https://youtu.be/$id"
                }
                targetUrl.startsWith("ytsearch:", ignoreCase = true) || targetUrl.startsWith("ytsearch1:", ignoreCase = true) -> targetUrl
                targetUrl.startsWith("bilisearch", ignoreCase = true) -> targetUrl
                targetUrl.startsWith("dailymotion:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else "https://www.dailymotion.com/video/$id"
                }
                targetUrl.startsWith("rutube:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else "https://rutube.ru/video/$id/"
                }
                targetUrl.startsWith("eporner:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else "https://www.eporner.com/video-$id/"
                }
                targetUrl.matches(Regex("(?i)^x[a-z0-9]{5,}$")) -> "https://www.dailymotion.com/video/$targetUrl"
                targetUrl.startsWith("bili:", ignoreCase = true) || targetUrl.startsWith("bilibili:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    when {
                        id.startsWith("http") -> id
                        id.startsWith("BV", ignoreCase = true) || id.startsWith("av", ignoreCase = true) -> "https://www.bilibili.com/video/$id"
                        id.startsWith("ep", ignoreCase = true) || id.startsWith("ss", ignoreCase = true) -> "https://www.bilibili.com/bangumi/play/$id"
                        id.startsWith("md", ignoreCase = true) -> "https://www.bilibili.com/bangumi/media/$id"
                        else -> "https://www.bilibili.com/video/$id"
                    }
                }
                targetUrl.startsWith("bili_live:", ignoreCase = true) || targetUrl.startsWith("bilibili_live:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    if (id.startsWith("http")) id else "https://live.bilibili.com/$id"
                }
                BILI_ID_REGEX.matches(targetUrl) -> {
                    val low = targetUrl.lowercase()
                    when {
                        low.startsWith("bv") || low.startsWith("av") -> "https://www.bilibili.com/video/$targetUrl"
                        low.startsWith("ep") || low.startsWith("ss") -> "https://www.bilibili.com/bangumi/play/$targetUrl"
                        else -> "https://www.bilibili.com/bangumi/media/$targetUrl"
                    }
                }
                targetUrl.startsWith("tencent:", ignoreCase = true) || targetUrl.startsWith("vqq:", ignoreCase = true) -> {
                    val id = targetUrl.substringAfter(":").trim('/')
                    when {
                        id.startsWith("http") -> id
                        id.startsWith("vqq:video") || id.startsWith("vqq:series") -> id
                        id.contains("/x/cover/") || id.contains("/x/page/") -> "https://v.qq.com/$id"
                        else -> "https://v.qq.com/x/cover/$id.html"
                    }
                }
                targetUrl.startsWith("vqq:video", ignoreCase = true) || targetUrl.startsWith("vqq:series", ignoreCase = true) -> targetUrl
                targetUrl.length == 11 && !targetUrl.contains(" ") && !targetUrl.contains(":") && !targetUrl.contains("/") ->
                    "https://www.youtube.com/watch?v=$targetUrl"
                targetUrl.startsWith("http://", ignoreCase = true) || targetUrl.startsWith("https://", ignoreCase = true) -> targetUrl
                else -> {
                    return@withContext YouTubeExtractorHelper.ExtractionResult.Error(
                        ExtractorErrorDetails(
                            errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                            message = "Source stream is unavailable for this item.",
                            rawExceptionName = "UnsupportedIdentifierException",
                            fullStackTrace = "",
                            urlOrId = targetUrl,
                            causeInfo = "Skipped invalid YouTube search fallback for non-HTTP identifier.",
                            technicalFixSuggestion = "Try another source or video."
                        )
                    )
                }
            }

            Log.i(TAG, "Executing yt-dlp stream extraction for: $videoUrl")

            ensureInitialized(ctx)

            val isBilibiliUrl = videoUrl.contains("bilibili") || videoUrl.contains("b23.tv") || videoUrl.startsWith("bilisearch", ignoreCase = true)
            val isMultiItemUrl = (isBilibiliUrl && (
                videoUrl.startsWith("bilisearch", ignoreCase = true) ||
                (videoUrl.contains("/v/") && !videoUrl.contains("/video/")) ||
                videoUrl.contains("collectiondetail") ||
                videoUrl.contains("seriesdetail") ||
                videoUrl.contains("medialist") ||
                videoUrl.contains("favlist") ||
                videoUrl.contains("playlist") ||
                videoUrl.contains("watchlater")
            )) || (
                videoUrl.contains("v.qq.com/x/cover/") ||
                videoUrl.contains("video.qq.com/x/cover/") ||
                videoUrl.contains("vqq:series") ||
                videoUrl.contains("wetv.vip/play/") ||
                videoUrl.startsWith("tencent:", ignoreCase = true)
            )

            val request = YtDlpRequest(videoUrl)
            request.addOption("--dump-json")
            if (isMultiItemUrl) {
                request.addOption("--playlist-items", "1")
            } else {
                request.addOption("--no-playlist")
            }
            request.addOption("--ignore-errors")
            request.addOption("--no-warnings")
            request.addOption("--no-check-certificates")
            request.addOption("--no-write-subs")
            request.addOption("--user-agent", DEFAULT_USER_AGENT)
            request.addOption("--add-header", "Accept: text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
            request.addOption("--add-header", "Accept-Language: en-US,en;q=0.9")

            // Domain-specific Referer & Origin headers
            val domainHeaders = mutableMapOf<String, String>()
            domainHeaders["User-Agent"] = DEFAULT_USER_AGENT
            val lowerUrl = videoUrl.lowercase()
            when {
                lowerUrl.contains("youtube.com") || lowerUrl.contains("youtu.be") -> {
                    request.addOption("--extractor-args", "youtube:player_client=android,ios;skip=translated_subs")
                }
                lowerUrl.contains("vimeo") || lowerUrl.contains("vimeocdn") -> {
                    request.addOption("--add-header", "Referer: https://vimeo.com/")
                    request.addOption("--add-header", "Origin: https://vimeo.com")
                    domainHeaders["Referer"] = "https://vimeo.com/"
                    domainHeaders["Origin"] = "https://vimeo.com"
                }
                lowerUrl.contains("dailymotion.com") || lowerUrl.contains("dai.ly") -> {
                    request.addOption("--add-header", "Referer: https://www.dailymotion.com/")
                    domainHeaders["Referer"] = "https://www.dailymotion.com/"
                }
                lowerUrl.contains("rutube.ru") || lowerUrl.startsWith("rutube:") -> {
                    request.addOption("--add-header", "Referer: https://rutube.ru/")
                    domainHeaders["Referer"] = "https://rutube.ru/"
                }
                lowerUrl.contains("archive.org") -> {
                    request.addOption("--add-header", "Referer: https://archive.org/")
                    domainHeaders["Referer"] = "https://archive.org/"
                }
                lowerUrl.contains("bilibili") || lowerUrl.contains("b23.tv") || lowerUrl.startsWith("bilisearch") ||
                        lowerUrl.contains("biliintl") || BILI_ID_REGEX.matches(targetUrl.trim()) -> {
                    request.addOption("--add-header", "Referer: https://www.bilibili.com/")
                    request.addOption("--add-header", "User-Agent: $DEFAULT_USER_AGENT")
                    // Let current yt-dlp choose Bilibili's supported client/API flow.
                    // Do not spoof a mainland-China source IP: CDN URLs can be geo-bound.
                    val biliCookie = com.example.extractor.BilibiliProvider.getBilibiliCookie()
                    if (biliCookie.isNotBlank()) {
                        request.addOption("--add-header", "Cookie: $biliCookie")
                    }
                    domainHeaders["Referer"] = "https://www.bilibili.com/"
                    domainHeaders["User-Agent"] = DEFAULT_USER_AGENT
                }
                lowerUrl.contains("pornhub.com") || lowerUrl.contains("phncdn.com") -> {
                    request.addOption("--add-header", "Referer: https://www.pornhub.com/")
                    request.addOption("--add-header", "Cookie: age_verified=1; platform=pc; accessAgeDisclaimerPH=1; ip_country=US; has_consent=1; expired_cookies=1; il=en")
                    request.addOption("--add-header", "X-Forwarded-For: 208.80.154.224")
                    request.addOption("--geo-bypass")
                    request.addOption("--geo-bypass-country", "US")
                    domainHeaders["Referer"] = "https://www.pornhub.com/"
                    domainHeaders["Cookie"] = "age_verified=1; platform=pc; accessAgeDisclaimerPH=1; ip_country=US; has_consent=1; expired_cookies=1; il=en"
                    domainHeaders["X-Forwarded-For"] = "208.80.154.224"
                }
                lowerUrl.contains("xvideos.com") -> {
                    request.addOption("--add-header", "Referer: https://www.xvideos.com/")
                    domainHeaders["Referer"] = "https://www.xvideos.com/"
                }
                lowerUrl.contains("4tube.com") || lowerUrl.startsWith("4tube:") -> {
                    request.addOption("--add-header", "Referer: https://www.4tube.com/")
                    request.addOption("--add-header", "Origin: https://www.4tube.com")
                    request.addOption("--add-header", "Cookie: age_verified=1; platform=pc; ft_mature=1; consent=1; has_consent=1")
                    domainHeaders["Referer"] = "https://www.4tube.com/"
                    domainHeaders["Origin"] = "https://www.4tube.com"
                    domainHeaders["Cookie"] = "age_verified=1; platform=pc; ft_mature=1; consent=1; has_consent=1"
                }
                lowerUrl.contains("beeg.com") -> {
                    request.addOption("--add-header", "Referer: https://beeg.com/")
                    domainHeaders["Referer"] = "https://beeg.com/"
                }
                lowerUrl.contains("rule34video.com") -> {
                    request.addOption("--add-header", "Referer: https://rule34video.com/")
                    domainHeaders["Referer"] = "https://rule34video.com/"
                }
                lowerUrl.contains("redtube.com") -> {
                    request.addOption("--add-header", "Referer: https://www.redtube.com/")
                    domainHeaders["Referer"] = "https://www.redtube.com/"
                }
                lowerUrl.contains("xhamster.com") -> {
                    request.addOption("--add-header", "Referer: https://xhamster.com/")
                    domainHeaders["Referer"] = "https://xhamster.com/"
                }
                lowerUrl.contains("youporn.com") -> {
                    request.addOption("--add-header", "Referer: https://www.youporn.com/")
                    domainHeaders["Referer"] = "https://www.youporn.com/"
                }
                lowerUrl.contains("eporner.com") -> {
                    request.addOption("--add-header", "Referer: https://www.eporner.com/")
                    domainHeaders["Referer"] = "https://www.eporner.com/"
                }
                lowerUrl.contains("tnaflix.com") || lowerUrl.startsWith("tnaflix:") -> {
                    request.addOption("--add-header", "Referer: https://www.tnaflix.com/")
                    request.addOption("--add-header", "Origin: https://www.tnaflix.com")
                    request.addOption("--add-header", "Cookie: age_verified=1; platform=pc; has_consent=1")
                    domainHeaders["Referer"] = "https://www.tnaflix.com/"
                    domainHeaders["Origin"] = "https://www.tnaflix.com"
                    domainHeaders["Cookie"] = "age_verified=1; platform=pc; has_consent=1"
                }
                lowerUrl.contains("hanime.tv") || lowerUrl.startsWith("hanimetv:") -> {
                    request.addOption("--add-header", "Referer: https://hanime.tv/")
                    request.addOption("--add-header", "Origin: https://hanime.tv")
                    domainHeaders["Referer"] = "https://hanime.tv/"
                    domainHeaders["Origin"] = "https://hanime.tv"
                }
                lowerUrl.contains("hanime1") || lowerUrl.startsWith("hanime1:") || lowerUrl.startsWith("hanime:") -> {
                    request.addOption("--add-header", "Referer: https://hanime1.me/")
                    request.addOption("--add-header", "Origin: https://hanime1.me")
                    request.addOption("--add-header", "Cookie: age_verified=1; country=US; language=en; ft_mature=1; consent=1")
                    domainHeaders["Referer"] = "https://hanime1.me/"
                    domainHeaders["Origin"] = "https://hanime1.me"
                    domainHeaders["Cookie"] = "age_verified=1; country=US; language=en; ft_mature=1; consent=1"
                }
                lowerUrl.contains("thisvid.com") || lowerUrl.startsWith("thisvid:") -> {
                    request.addOption("--add-header", "Referer: https://thisvid.com/")
                    request.addOption("--add-header", "Origin: https://thisvid.com")
                    request.addOption("--add-header", "Cookie: age_verified=1; platform=pc; has_consent=1")
                    domainHeaders["Referer"] = "https://thisvid.com/"
                    domainHeaders["Origin"] = "https://thisvid.com"
                    domainHeaders["Cookie"] = "age_verified=1; platform=pc; has_consent=1"
                }
                lowerUrl.contains("hotstar.com") || lowerUrl.contains("jiohotstar.com") -> {
                    request.addOption("--add-header", "Referer: https://www.hotstar.com/")
                    request.addOption("--add-header", "Origin: https://www.hotstar.com")
                    request.addOption("--extractor-args", "hotstar:vcodec=h264")
                    request.addOption("--geo-bypass")
                    domainHeaders["Referer"] = "https://www.hotstar.com/"
                    domainHeaders["Origin"] = "https://www.hotstar.com"
                }
                lowerUrl.contains("tiktok.com") -> {
                    request.addOption("--add-header", "Referer: https://www.tiktok.com/")
                    domainHeaders["Referer"] = "https://www.tiktok.com/"
                }
                lowerUrl.contains("twitch.tv") -> {
                    request.addOption("--add-header", "Referer: https://www.twitch.tv/")
                    domainHeaders["Referer"] = "https://www.twitch.tv/"
                }
                lowerUrl.contains("v.qq.com") || lowerUrl.contains("qq.com") || lowerUrl.startsWith("vqq:") || lowerUrl.startsWith("tencent:") -> {
                    request.addOption("--geo-bypass")
                    request.addOption("--geo-bypass-country", "CN")
                    request.addOption("--xff", "CN")
                    request.addOption("--add-header", "X-Forwarded-For: 114.114.114.114")
                    request.addOption("--add-header", "Referer: https://v.qq.com/")
                    request.addOption("--add-header", "Origin: https://v.qq.com")
                    domainHeaders["X-Forwarded-For"] = "114.114.114.114"
                    domainHeaders["Referer"] = "https://v.qq.com/"
                    domainHeaders["Origin"] = "https://v.qq.com"
                }
                lowerUrl.contains("xnxx.com") || lowerUrl.startsWith("xnxx:") -> {
                    request.addOption("--geo-bypass")
                    request.addOption("--add-header", "Referer: https://www.xnxx.com/")
                    request.addOption("--add-header", "Origin: https://www.xnxx.com")
                    domainHeaders["Referer"] = "https://www.xnxx.com/"
                    domainHeaders["Origin"] = "https://www.xnxx.com"
                }
                lowerUrl.contains("hellporno") || lowerUrl.startsWith("hellporno:") -> {
                    request.addOption("--geo-bypass")
                    request.addOption("--add-header", "Referer: https://hellporno.com/")
                    request.addOption("--add-header", "Origin: https://hellporno.com")
                    domainHeaders["Referer"] = "https://hellporno.com/"
                    domainHeaders["Origin"] = "https://hellporno.com"
                }
                lowerUrl.contains("stripchat") || lowerUrl.startsWith("stripchat:") -> {
                    request.addOption("--geo-bypass")
                    request.addOption("--add-header", "Referer: https://stripchat.com/")
                    request.addOption("--add-header", "Origin: https://stripchat.com")
                    domainHeaders["Referer"] = "https://stripchat.com/"
                    domainHeaders["Origin"] = "https://stripchat.com"
                }
                lowerUrl.contains("chaturbate.com") || lowerUrl.startsWith("chaturbate:") -> {
                    request.addOption("--geo-bypass")
                    request.addOption("--add-header", "Referer: https://chaturbate.com/")
                    request.addOption("--add-header", "Origin: https://chaturbate.com")
                    domainHeaders["Referer"] = "https://chaturbate.com/"
                    domainHeaders["Origin"] = "https://chaturbate.com"
                }
                lowerUrl.contains("cam4.com") || lowerUrl.startsWith("cam4:") -> {
                    request.addOption("--add-header", "Referer: https://www.cam4.com/")
                    request.addOption("--add-header", "Origin: https://www.cam4.com")
                    domainHeaders["Referer"] = "https://www.cam4.com/"
                    domainHeaders["Origin"] = "https://www.cam4.com"
                }
                lowerUrl.contains("bigo.tv") || lowerUrl.contains("bigolive.tv") || lowerUrl.startsWith("bigo:") -> {
                    request.addOption("--add-header", "Referer: https://www.bigo.tv/")
                    request.addOption("--add-header", "Origin: https://www.bigo.tv")
                    domainHeaders["Referer"] = "https://www.bigo.tv/"
                    domainHeaders["Origin"] = "https://www.bigo.tv"
                }
                lowerUrl.contains("cammodels.com") || lowerUrl.startsWith("cammodels:") -> {
                    request.addOption("--add-header", "Referer: https://cammodels.com/")
                    request.addOption("--add-header", "Origin: https://cammodels.com")
                    domainHeaders["Referer"] = "https://cammodels.com/"
                    domainHeaders["Origin"] = "https://cammodels.com"
                }
                lowerUrl.contains("amazon") || lowerUrl.contains("minitv") -> {
                    request.addOption("--add-header", "Referer: https://www.amazon.in/minitv")
                    request.addOption("--add-header", "Origin: https://www.amazon.in")
                    domainHeaders["Referer"] = "https://www.amazon.in/minitv"
                    domainHeaders["Origin"] = "https://www.amazon.in"
                }
                lowerUrl.contains("tubitv.com") || lowerUrl.contains("tubi.tv") || lowerUrl.startsWith("tubitv:") || lowerUrl.startsWith("tubi:") -> {
                    request.addOption("--geo-bypass")
                    request.addOption("--geo-bypass-country", "US")
                    request.addOption("--add-header", "Referer: https://tubitv.com/")
                    request.addOption("--add-header", "Origin: https://tubitv.com")
                    request.addOption("--extractor-args", "tubitv:platform=amazon")
                    domainHeaders["Referer"] = "https://tubitv.com/"
                    domainHeaders["Origin"] = "https://tubitv.com"
                }
                lowerUrl.contains("discoveryplus") -> {
                    request.addOption("--add-header", "Referer: https://www.discoveryplus.in/")
                    domainHeaders["Referer"] = "https://www.discoveryplus.in/"
                }
                lowerUrl.contains("disney") -> {
                    request.addOption("--add-header", "Referer: https://www.disneyplus.com/")
                    domainHeaders["Referer"] = "https://www.disneyplus.com/"
                }
                lowerUrl.contains("hbo") || lowerUrl.contains("hbomax") || lowerUrl.contains("max.com") || lowerUrl.startsWith("hbo:") || lowerUrl.startsWith("hbomax:") || lowerUrl.startsWith("max:") -> {
                    request.addOption("--add-header", "Referer: https://play.max.com/")
                    request.addOption("--add-header", "Origin: https://play.max.com")
                    request.addOption("--add-header", "X-Forwarded-For: 208.80.154.224")
                    request.addOption("--geo-bypass")
                    request.addOption("--geo-bypass-country", "US")
                    domainHeaders["Referer"] = "https://play.max.com/"
                    domainHeaders["Origin"] = "https://play.max.com"
                    domainHeaders["X-Forwarded-For"] = "208.80.154.224"
                }
                lowerUrl.contains("curiositystream") || lowerUrl.startsWith("curiositystream:") || lowerUrl.startsWith("curiosity:") -> {
                    request.addOption("--add-header", "Referer: https://curiositystream.com/")
                    request.addOption("--add-header", "Origin: https://curiositystream.com")
                    domainHeaders["Referer"] = "https://curiositystream.com/"
                    domainHeaders["Origin"] = "https://curiositystream.com"
                }
                lowerUrl.contains("sonyliv.com") || lowerUrl.startsWith("sonyliv:") || lowerUrl.startsWith("sonylivseries:") -> {
                    request.addOption("--geo-bypass")
                    request.addOption("--geo-bypass-country", "IN")
                    request.addOption("--add-header", "Referer: https://www.sonyliv.com/")
                    request.addOption("--add-header", "Origin: https://www.sonyliv.com")
                    domainHeaders["Referer"] = "https://www.sonyliv.com/"
                    domainHeaders["Origin"] = "https://www.sonyliv.com"
                }
                lowerUrl.contains("mxplayer.in") || lowerUrl.contains("mxplay.com") || lowerUrl.startsWith("mxplayer:") -> {
                    request.addOption("--add-header", "Referer: https://www.mxplayer.in/")
                    request.addOption("--add-header", "Origin: https://www.mxplayer.in")
                    domainHeaders["Referer"] = "https://www.mxplayer.in/"
                    domainHeaders["Origin"] = "https://www.mxplayer.in"
                }
                lowerUrl.contains("crunchyroll.com") || lowerUrl.startsWith("crunchyroll:") -> {
                    request.addOption("--add-header", "Referer: https://www.crunchyroll.com/")
                    request.addOption("--add-header", "Origin: https://www.crunchyroll.com")
                    domainHeaders["Referer"] = "https://www.crunchyroll.com/"
                    domainHeaders["Origin"] = "https://www.crunchyroll.com"
                }
            }

            // User Credentials / Cookies Injection (cookies.txt) for Supported DRM / Authenticated Sites
            try {
                val cookieFile = com.example.auth.SourceAccountManager.getNetscapeCookiesFile(ctx, videoUrl)
                if (cookieFile != null && cookieFile.exists() && cookieFile.length() > 0) {
                    request.addOption("--cookies", cookieFile.absolutePath)
                    Log.i(TAG, "Injected authenticated cookies.txt from SourceAccountManager for $videoUrl")
                } else {
                    val rawCookie = com.example.auth.SourceAccountManager.getCookiesForUrl(videoUrl)
                    if (!rawCookie.isNullOrBlank()) {
                        request.addOption("--add-header", "Cookie: $rawCookie")
                        domainHeaders["Cookie"] = rawCookie
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed injecting cookies into yt-dlp request: ${e.message}")
            }

            val pluginsDir = java.io.File(ctx.filesDir, "yt_dlp_plugins")
            if (pluginsDir.exists()) {
                request.addOption("--plugin-dirs", ctx.filesDir.absolutePath)
            }
            request.addOption("--socket-timeout", "8")

            val response: YtDlpResponse = processSemaphore.withPermit {
                YtDlp.execute(request, null)
            }
            val jsonStr = response.output
            if (jsonStr.isBlank()) {
                throw IllegalStateException("yt-dlp returned empty JSON output")
            }

            // Find first valid JSON object line (handles multi-line JSON output from playlists/searches)
            val jsonLine = jsonStr.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("{") && it.endsWith("}") } ?: jsonStr

            val rawJson = JSONObject(jsonLine)
            val json = if (rawJson.optString("_type") == "playlist" || rawJson.has("entries")) {
                val entries = rawJson.optJSONArray("entries")
                if (entries != null && entries.length() > 0) {
                    entries.optJSONObject(0) ?: rawJson
                } else {
                    rawJson
                }
            } else {
                rawJson
            }
            val videoId = json.optString("id", targetUrl)
            val title = json.optString("title", "Video")
            val uploader = json.optString("uploader", json.optString("channel", json.optString("extractor", "Online Video")))
            val description = json.optString("description", "")
            fun normThumb(rawU: String): String {
                val u = rawU.trim()
                if (u.startsWith("//")) return "https:$u"
                if (u.startsWith("http://", ignoreCase = true) && !u.contains("localhost") && !u.contains("127.0.0.1")) {
                    return "https://" + u.substring(7)
                }
                return u
            }
            val thumbnail = normThumb(json.optString("thumbnail", ""))
            val channelAvatar = normThumb(
                json.optString("channel_avatar", json.optString("uploader_avatar", json.optString("avatar", ""))).ifBlank {
                    var foundAvatar = ""
                    val thumbs = json.optJSONArray("thumbnails")
                    if (thumbs != null) {
                        for (t in 0 until thumbs.length()) {
                            val thumbObj = thumbs.optJSONObject(t) ?: continue
                            val idStr = thumbObj.optString("id", "")
                            val u = thumbObj.optString("url", "")
                            if (idStr.contains("avatar", ignoreCase = true) && u.isNotBlank()) {
                                foundAvatar = u
                                break
                            }
                        }
                    }
                    foundAvatar
                }
            ).ifBlank { null }

            // Parse top-level http_headers
            val topHeaders = mutableMapOf<String, String>()
            topHeaders.putAll(domainHeaders)
            val jsonTopHeaders = json.optJSONObject("http_headers")
            if (jsonTopHeaders != null) {
                val keys = jsonTopHeaders.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = jsonTopHeaders.optString(k, "")
                    if (k.isNotBlank() && v.isNotBlank()) {
                        topHeaders[k] = v
                    }
                }
            }

            // Parse all formats returned by yt-dlp (+ extract storyboard sprite-sheets separately)
            val parsedFormats = mutableListOf<ParsedFormat>()
            var bestStoryboard: StoryboardSpec? = null
            val formatsArray = json.optJSONArray("formats")
            if (formatsArray != null) {
                for (i in 0 until formatsArray.length()) {
                    val fmt = formatsArray.optJSONObject(i) ?: continue
                    val formatId = fmt.optString("format_id", "")
                    val ext = fmt.optString("ext", "mp4")
                    val note = fmt.optString("format_note", "")

                    if (ext.equals("mhtml", ignoreCase = true) ||
                        note.contains("storyboard", ignoreCase = true) ||
                        formatId.startsWith("sb", ignoreCase = true)
                    ) {
                        val fragments = fmt.optJSONArray("fragments")
                        val cols = fmt.optInt("columns", 0)
                        val rows = fmt.optInt("rows", 0)
                        val fw = fmt.optInt("width", 0)
                        val fh = fmt.optInt("height", 0)
                        if (fragments != null && fragments.length() > 0 && cols > 0 && rows > 0 && fw > 0 && fh > 0) {
                            val sheetUrls = mutableListOf<String>()
                            var totalFragsDurMs = 0.0
                            for (fi in 0 until fragments.length()) {
                                val fObj = fragments.optJSONObject(fi) ?: continue
                                val fUrl = fObj.optString("url", "").trim()
                                if (fUrl.startsWith("http")) sheetUrls.add(fUrl)
                                totalFragsDurMs += fObj.optDouble("duration", 0.0) * 1000.0
                            }
                            if (sheetUrls.isNotEmpty()) {
                                val perPage = cols * rows
                                val estTotal = sheetUrls.size * perPage
                                val avgPerFrameMs = if (totalFragsDurMs > 0.0 && estTotal > 0) {
                                    (totalFragsDurMs / estTotal).toInt().coerceAtLeast(500)
                                } else 2000
                                val currentBestArea = (bestStoryboard?.frameWidth ?: 0) * (bestStoryboard?.frameHeight ?: 0)
                                if (fw * fh >= currentBestArea) {
                                    bestStoryboard = StoryboardSpec(
                                        sheetUrls = sheetUrls,
                                        frameWidth = fw,
                                        frameHeight = fh,
                                        totalCount = estTotal,
                                        durationPerFrameMs = avgPerFrameMs,
                                        framesPerPageX = cols,
                                        framesPerPageY = rows
                                    )
                                }
                            }
                        }
                        continue
                    }

                    val streamUrl = fmt.optString("url", "").trim()
                    if (streamUrl.isBlank() || (!streamUrl.startsWith("http://", ignoreCase = true) && !streamUrl.startsWith("https://", ignoreCase = true))) continue
                    if (streamUrl.endsWith(".html", ignoreCase = true) || streamUrl.endsWith(".htm", ignoreCase = true) || streamUrl.contains("/error_403", ignoreCase = true) || streamUrl.contains("/error_404", ignoreCase = true)) continue

                    val res = fmt.optString("resolution", "")
                    val width = fmt.optInt("width", 0)
                    val height = fmt.optInt("height", 0)
                    val fps = fmt.optDouble("fps", 30.0)
                    val tbr = fmt.optDouble("tbr", 0.0)
                    val vbr = fmt.optDouble("vbr", 0.0)
                    val abr = fmt.optDouble("abr", 0.0)
                    val vcodec = fmt.optString("vcodec", "none")
                    val acodec = fmt.optString("acodec", "none")
                    val protocol = fmt.optString("protocol", "https")

                    if (note.contains("drm", ignoreCase = true) || note.contains("encrypted", ignoreCase = true) || vcodec.contains("drm", ignoreCase = true)) {
                        continue
                    }

                    val fmtHeaders = mutableMapOf<String, String>()
                    fmtHeaders.putAll(topHeaders)
                    val jsonFmtHeaders = fmt.optJSONObject("http_headers")
                    if (jsonFmtHeaders != null) {
                        val hKeys = jsonFmtHeaders.keys()
                        while (hKeys.hasNext()) {
                            val hk = hKeys.next()
                            val hv = jsonFmtHeaders.optString(hk, "")
                            if (hk.isNotBlank() && hv.isNotBlank()) {
                                fmtHeaders[hk] = hv
                            }
                        }
                    }
                    var finalStreamUrl = streamUrl
                    val isNoodle = lowerUrl.contains("noodlemagazine") || lowerUrl.startsWith("noodlemag") ||
                            streamUrl.contains("pvvstream.pro") || streamUrl.contains("noodlemagazine.com")
                    if (isNoodle) {
                        // Pass BOTH url and its http_headers untouched to Media3
                        val rawNoodleHeaders = mutableMapOf<String, String>()
                        if (jsonFmtHeaders != null) {
                            val hKeys = jsonFmtHeaders.keys()
                            while (hKeys.hasNext()) {
                                val hk = hKeys.next()
                                val hv = jsonFmtHeaders.optString(hk, "")
                                if (hk.isNotBlank() && hv.isNotBlank()) rawNoodleHeaders[hk] = hv
                            }
                        } else if (jsonTopHeaders != null) {
                            val hKeys = jsonTopHeaders.keys()
                            while (hKeys.hasNext()) {
                                val hk = hKeys.next()
                                val hv = jsonTopHeaders.optString(hk, "")
                                if (hk.isNotBlank() && hv.isNotBlank()) rawNoodleHeaders[hk] = hv
                            }
                        }
                        parsedFormats.add(
                            ParsedFormat(
                                formatId = formatId,
                                url = streamUrl,
                                ext = ext,
                                resolution = res,
                                width = width,
                                height = height,
                                fps = fps,
                                tbr = tbr,
                                vbr = vbr,
                                abr = abr,
                                vcodec = vcodec,
                                acodec = acodec,
                                formatNote = note,
                                protocol = protocol,
                                httpHeaders = rawNoodleHeaders
                            )
                        )
                        continue
                    }

                    val isTubi = lowerUrl.contains("tubitv") || lowerUrl.contains("tubi.tv") ||
                            lowerUrl.startsWith("tubitv:") || lowerUrl.startsWith("tubi:") ||
                            streamUrl.contains("tubitv.com") || streamUrl.contains("tubi.video")
                    if (isTubi) {
                        val rawTubiHeaders = mutableMapOf<String, String>()
                        if (jsonFmtHeaders != null) {
                            val hKeys = jsonFmtHeaders.keys()
                            while (hKeys.hasNext()) {
                                val hk = hKeys.next()
                                val hv = jsonFmtHeaders.optString(hk, "")
                                if (hk.isNotBlank() && hv.isNotBlank() && !hk.equals("X-Forwarded-For", ignoreCase = true)) {
                                    rawTubiHeaders[hk] = hv
                                }
                            }
                        } else if (jsonTopHeaders != null) {
                            val hKeys = jsonTopHeaders.keys()
                            while (hKeys.hasNext()) {
                                val hk = hKeys.next()
                                val hv = jsonTopHeaders.optString(hk, "")
                                if (hk.isNotBlank() && hv.isNotBlank() && !hk.equals("X-Forwarded-For", ignoreCase = true)) {
                                    rawTubiHeaders[hk] = hv
                                }
                            }
                        }
                        if (!rawTubiHeaders.containsKey("Referer") && !rawTubiHeaders.containsKey("referer")) {
                            rawTubiHeaders["Referer"] = "https://tubitv.com/"
                        }
                        if (!rawTubiHeaders.containsKey("Origin") && !rawTubiHeaders.containsKey("origin")) {
                            rawTubiHeaders["Origin"] = "https://tubitv.com"
                        }
                        parsedFormats.add(
                            ParsedFormat(
                                formatId = formatId,
                                url = streamUrl,
                                ext = ext,
                                resolution = res,
                                width = width,
                                height = height,
                                fps = fps,
                                tbr = tbr,
                                vbr = vbr,
                                abr = abr,
                                vcodec = vcodec,
                                acodec = acodec,
                                formatNote = note,
                                protocol = protocol,
                                httpHeaders = rawTubiHeaders
                            )
                        )
                        continue
                    }

                    val isBili = lowerUrl.contains("bilibili") || lowerUrl.contains("b23.tv") || lowerUrl.startsWith("bilisearch") ||
                            lowerUrl.contains("biliintl") || streamUrl.contains("bilivideo") || streamUrl.contains("bilibili") ||
                            streamUrl.contains("upgcxcode") || streamUrl.contains("szbdyd") || streamUrl.contains("mcdn")
                    if (isBili) {
                        // Preserve all headers extracted by yt-dlp (Referer, User-Agent, Origin, Cookie, Accept, etc.)
                        if (!fmtHeaders.containsKey("Referer") && !fmtHeaders.containsKey("referer")) {
                            fmtHeaders["Referer"] = "https://www.bilibili.com/"
                        }
                        if (!fmtHeaders.containsKey("User-Agent") && !fmtHeaders.containsKey("user-agent")) {
                            fmtHeaders["User-Agent"] = DEFAULT_USER_AGENT
                        }
                        // Preserve exact signed CDN stream URL returned by yt-dlp: do not rewrite http->https
                        finalStreamUrl = streamUrl
                    }

                    val isDm = lowerUrl.contains("dailymotion.com") || lowerUrl.contains("dai.ly") ||
                            streamUrl.contains("dailymotion") || streamUrl.contains("dmcdn")
                    if (isDm) {
                        fmtHeaders.remove("Origin")
                        fmtHeaders.remove("origin")
                        fmtHeaders["Referer"] = "https://www.dailymotion.com/"
                    }

                    parsedFormats.add(
                        ParsedFormat(
                            formatId = formatId,
                            url = finalStreamUrl,
                            ext = ext,
                            resolution = res,
                            width = width,
                            height = height,
                            fps = fps,
                            tbr = tbr,
                            vbr = vbr,
                            abr = abr,
                            vcodec = vcodec,
                            acodec = acodec,
                            formatNote = note,
                            protocol = protocol,
                            httpHeaders = fmtHeaders
                        )
                    )
                }
            }

            // Find best audio format for adaptive muxing
            val bestAudio = parsedFormats
                .filter { it.isAudioOnly && it.url.isNotBlank() }
                .sortedWith(
                    compareByDescending<ParsedFormat> { it.abr }
                        .thenByDescending { if (it.ext == "m4a" || it.acodec.contains("mp4a")) 2 else 1 }
                )
                .firstOrNull()

            val streamOptions = mutableListOf<PlayableStreamOption>()

            // 1. Muxed Video + Audio Progressive streams (H.264 / MP4 preferred)
            val muxedFormats = parsedFormats.filter { it.isMuxed && it.url.isNotBlank() }
                .sortedByDescending { it.qualityScore }

            for (fmt in muxedFormats) {
                val h = fmt.effectiveHeight
                val fpsStr = if (fmt.fps > 30.0) "${fmt.fps.toInt()}fps" else ""
                val codecStr = friendlyCodec(fmt.vcodec)
                val label = "${h}p $fpsStr Progressive (${fmt.ext} - $codecStr)".replace("  ", " ").trim()

                streamOptions.add(
                    PlayableStreamOption(
                        qualityLabel = label,
                        format = fmt.ext,
                        isMuxed = true,
                        videoUrl = fmt.url,
                        providerType = ProviderType.DIRECT,
                        headers = fmt.httpHeaders
                    )
                )
            }

            // 2. Adaptive Video Streams (paired with best audio track)
            val videoOnlyFormats = parsedFormats.filter { it.isVideoOnly && it.url.isNotBlank() }
                .sortedByDescending { it.qualityScore }

            for (fmt in videoOnlyFormats) {
                val h = fmt.effectiveHeight
                val fpsStr = if (fmt.fps > 30.0) "${fmt.fps.toInt()}fps" else ""
                val codecStr = friendlyCodec(fmt.vcodec)
                val label = "${h}p $fpsStr Adaptive (${fmt.ext} - $codecStr)".replace("  ", " ").trim()

                streamOptions.add(
                    PlayableStreamOption(
                        qualityLabel = label,
                        format = fmt.ext,
                        isMuxed = bestAudio == null,
                        videoUrl = fmt.url,
                        audioUrl = bestAudio?.url,
                        providerType = ProviderType.DIRECT,
                        headers = fmt.httpHeaders,
                        audioHeaders = bestAudio?.httpHeaders ?: emptyMap()
                    )
                )
            }

            // 3. Manifests (HLS / DASH)
            val manifestFormats = parsedFormats.filter { it.isHlsOrDash && it.url.isNotBlank() }
            for (fmt in manifestFormats) {
                val manifestType = if (fmt.ext.equals("m3u8", ignoreCase = true) || fmt.protocol.contains("m3u8")) "HLS (m3u8)" else "DASH (mpd)"
                streamOptions.add(
                    PlayableStreamOption(
                        qualityLabel = "Adaptive Stream $manifestType",
                        format = fmt.ext,
                        isMuxed = true,
                        videoUrl = fmt.url,
                        providerType = ProviderType.DIRECT,
                        headers = fmt.httpHeaders
                    )
                )
            }

            // 4. Direct fallback URL from top-level JSON
            val topDirectUrl = json.optString("url", "")
            if (topDirectUrl.isNotBlank() && streamOptions.none { it.videoUrl == topDirectUrl }) {
                streamOptions.add(
                    PlayableStreamOption(
                        qualityLabel = "yt-dlp Direct Stream",
                        format = "mp4",
                        isMuxed = true,
                        videoUrl = topDirectUrl,
                        providerType = ProviderType.DIRECT,
                        headers = topHeaders
                    )
                )
            }

            if (streamOptions.isEmpty()) {
                return@withContext YouTubeExtractorHelper.ExtractionResult.Error(
                    ExtractorErrorDetails(
                        errorType = ExtractorErrorType.NO_PLAYABLE_STREAMS,
                        message = "No playable formats found via yt-dlp",
                        rawExceptionName = "NoStreamsException",
                        fullStackTrace = "",
                        urlOrId = targetUrl,
                        causeInfo = "yt-dlp returned no stream URLs",
                        technicalFixSuggestion = "Check URL or video permissions."
                    )
                )
            }

            // Deduplicate options by videoUrl while ensuring unique quality labels so backup mirrors are preserved
            val seenLabels = mutableSetOf<String>()
            val distinctOptions = streamOptions
                .distinctBy { it.videoUrl ?: it.qualityLabel }
                .mapIndexed { idx, opt ->
                    if (seenLabels.add(opt.qualityLabel)) {
                        opt
                    } else {
                        opt.copy(qualityLabel = "${opt.qualityLabel} #${idx + 1}")
                    }
                }

            // Select best option: For Bilibili, prefer non-P2P Progressive MP4 / H.264 (720p / 1080p)
            val isBiliSource = lowerUrl.contains("bilibili") || lowerUrl.contains("b23.tv") || lowerUrl.startsWith("bilisearch") ||
                    lowerUrl.contains("biliintl") || lowerUrl.startsWith("bv", ignoreCase = true) ||
                    json.optString("extractor_key", "").contains("bili", ignoreCase = true)
            val bestOption = if (isBiliSource) {
                distinctOptions.firstOrNull { it.isMuxed && it.qualityLabel.contains("720p") && (it.format.equals("mp4", ignoreCase = true) || it.qualityLabel.contains("mp4", ignoreCase = true)) }
                    ?: distinctOptions.firstOrNull { it.isMuxed && it.qualityLabel.contains("1080p") && (it.format.equals("mp4", ignoreCase = true) || it.qualityLabel.contains("mp4", ignoreCase = true)) }
                    ?: distinctOptions.firstOrNull { it.isMuxed && (it.format.equals("mp4", ignoreCase = true) || it.qualityLabel.contains("mp4", ignoreCase = true)) }
                    ?: distinctOptions.firstOrNull { it.isMuxed }
                    ?: distinctOptions.firstOrNull { it.qualityLabel.contains("H.264", ignoreCase = true) && it.qualityLabel.contains("720p") }
                    ?: distinctOptions.firstOrNull { it.qualityLabel.contains("H.264", ignoreCase = true) && it.qualityLabel.contains("1080p") }
                    ?: distinctOptions.firstOrNull { it.qualityLabel.contains("H.264", ignoreCase = true) }
                    ?: distinctOptions.firstOrNull { it.qualityLabel.startsWith("720p") }
                    ?: distinctOptions.firstOrNull { it.qualityLabel.startsWith("1080p") }
                    ?: distinctOptions.first()
            } else {
                distinctOptions.firstOrNull { it.isMuxed && it.qualityLabel.startsWith("1080p") }
                    ?: distinctOptions.firstOrNull { it.isMuxed && it.qualityLabel.startsWith("720p") }
                    ?: distinctOptions.firstOrNull { it.isMuxed }
                    ?: distinctOptions.firstOrNull { it.qualityLabel.startsWith("1080p") }
                    ?: distinctOptions.firstOrNull { it.qualityLabel.startsWith("720p") }
                    ?: distinctOptions.first()
            }

            val providerId = when {
                isYouTube -> "youtube"
                isBiliSource -> "bilibili"
                lowerUrl.contains("rutube") -> "rutube"
                else -> json.optString("extractor_key", "generic").lowercase()
            }

            val extractedTags = mutableListOf<String>()
            val tagsArr = json.optJSONArray("tags")
            if (tagsArr != null) {
                for (i in 0 until tagsArr.length()) {
                    val t = tagsArr.optString(i, "").trim()
                    if (t.isNotBlank()) extractedTags.add(t)
                }
            }
            val catsArr = json.optJSONArray("categories")
            var primaryCat: String? = null
            if (catsArr != null) {
                for (i in 0 until catsArr.length()) {
                    val c = catsArr.optString(i, "").trim()
                    if (c.isNotBlank()) {
                        extractedTags.add(c)
                        if (primaryCat == null) primaryCat = c
                    }
                }
            }
            if (extractedTags.isEmpty()) {
                extractedTags.addAll(
                    com.example.util.SmartTagExtractor.extractTagsFromMetadata(
                        title = title,
                        description = description,
                        uploader = uploader,
                        providerId = providerId
                    )
                )
            }

            // Parse Chapters (Native yt-dlp chapters + custom description timestamps)
            val parsedChapters = mutableListOf<com.example.extractor.chapters.VideoChapter>()
            val rawChapters = json.optJSONArray("chapters")
            if (rawChapters != null && rawChapters.length() > 0) {
                for (ci in 0 until rawChapters.length()) {
                    val chObj = rawChapters.optJSONObject(ci) ?: continue
                    val chTitle = chObj.optString("title", "Chapter ${ci + 1}")
                    val startSec = chObj.optDouble("start_time", 0.0)
                    val endSec = chObj.optDouble("end_time", 0.0)
                    parsedChapters.add(
                        com.example.extractor.chapters.VideoChapter(
                            title = chTitle,
                            startTimeMs = (startSec * 1000).toLong(),
                            endTimeMs = (endSec * 1000).toLong()
                        )
                    )
                }
            }
            if (parsedChapters.isEmpty()) {
                val durSec = json.optLong("duration", 0L)
                parsedChapters.addAll(
                    com.example.extractor.chapters.YTCustomChapters.extractChapters(
                        description = description,
                        durationMs = durSec * 1000L
                    )
                )
            }

            // Parse Heatmap ("Most Replayed" curve from YouTube / supported providers)
            val durSec = json.optLong("duration", 0L)
            val parsedHeatmap = com.example.util.HeatmapHelper.fromYtDlpHeatmap(
                rawHeatmap = json.optJSONArray("heatmap"),
                durationMs = durSec * 1000L
            )

            val streamData = StreamData(
                videoId = videoId,
                videoUrl = bestOption.videoUrl ?: "",
                title = title,
                channelName = uploader,
                channelAvatarUrl = channelAvatar,
                description = description,
                thumbnailUrl = thumbnail,
                availableStreamOptions = distinctOptions,
                selectedStreamOption = bestOption,
                providerId = providerId,
                providerType = ProviderType.DIRECT,
                headers = bestOption.headers,
                tags = extractedTags,
                category = primaryCat,
                chapters = parsedChapters,
                heatmap = parsedHeatmap,
                storyboard = bestStoryboard
            )

            Log.i(TAG, "yt-dlp success: found ${distinctOptions.size} streams, selected '${bestOption.qualityLabel}'")
            val successRes = YouTubeExtractorHelper.ExtractionResult.Success(streamData)
            if (streamData.availableStreamOptions.isNotEmpty()) {
                failedCache.remove(cacheKey)
                streamCache[cacheKey] = Pair(System.currentTimeMillis(), successRes)
            }
            freshDeferred.complete(successRes)
            successRes
        } catch (e: Throwable) {
            Log.e(TAG, "yt-dlp execution failed: ${e.message}", e)
            val errRes = YouTubeExtractorHelper.ExtractionResult.Error(
                ExtractorErrorDetails(
                    errorType = ExtractorErrorType.NETWORK_ERROR,
                    message = e.message ?: "yt-dlp extraction failed",
                    rawExceptionName = e.javaClass.simpleName,
                    fullStackTrace = e.stackTraceToString(),
                    urlOrId = targetUrl,
                    causeInfo = e.message,
                    technicalFixSuggestion = "Check internet connection or retry."
                )
            )
            if (e !is kotlinx.coroutines.CancellationException) {
                failedCache[cacheKey] = Pair(System.currentTimeMillis(), errRes)
            }
            freshDeferred.complete(errRes)
            errRes
        } finally {
            inFlightExtractions.remove(cacheKey, freshDeferred)
            if (!freshDeferred.isCompleted) {
                freshDeferred.complete(
                    YouTubeExtractorHelper.ExtractionResult.Error(
                        ExtractorErrorDetails(
                            errorType = ExtractorErrorType.NETWORK_ERROR,
                            message = "Extraction cancelled or failed",
                            rawExceptionName = "ExtractionCancelled",
                            fullStackTrace = "",
                            urlOrId = targetUrl
                        )
                    )
                )
            }
        }
        return@withContext finalResult
    }

    private fun friendlyCodec(codec: String): String {
        val lower = codec.lowercase()
        return when {
            lower.startsWith("avc") || lower.startsWith("h264") -> "H.264"
            lower.startsWith("h265") || lower.startsWith("hevc") || lower.startsWith("hev") -> "HEVC"
            lower.startsWith("vp09") || lower.startsWith("vp9") -> "VP9"
            lower.startsWith("av01") || lower.startsWith("av1") -> "AV1"
            codec.isBlank() || codec == "none" -> "Default"
            else -> codec
        }
    }

    suspend fun search(ctx: Context, query: String, limit: Int = 25, providerId: String = "youtube"): List<VideoItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val pid = providerId.lowercase()
        if (pid == "youtube") {
            YouTubeExtractorHelper.searchYouTube(query, ctx, allowYtDlpFallback = false)
        } else if (pid == "bilibili" || query.startsWith("bilisearch", ignoreCase = true)) {
            BilibiliProvider.searchBilibili(query, limit = limit)
        } else {
            MultiSourceProvider.search(ctx, pid, query, limit)
        }
    }
}
