package com.example

import android.app.Application
import android.graphics.Bitmap
import android.util.Log
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import com.example.extractor.YtDlpResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MainApplication : Application() {

    companion object {
        lateinit var appContext: Application
            private set
    }

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        appContext = this

        com.example.util.AppConfig.init(this)

        // Move non-essential / cloud / sync systems to background IO initialization
        // so that cold start and Home feed rendering are never blocked
        applicationScope.launch(Dispatchers.IO) {
            try {
                com.example.util.SecureDnsManager.init(this@MainApplication)
            } catch (e: Exception) {
                Log.w("MainApplication", "SecureDnsManager init note: ${e.message}")
            }
            try {
                com.example.util.GoogleDriveSyncManager.init(this@MainApplication)
            } catch (e: Exception) {
                Log.w("MainApplication", "GoogleDriveSyncManager init note: ${e.message}")
            }
            try {
                com.example.auth.SourceAccountManager.init(this@MainApplication)
            } catch (e: Exception) {
                Log.w("MainApplication", "SourceAccountManager init note: ${e.message}")
            }
            try {
                com.example.util.PlaybackResumeManager.getRawSavedPosition(this@MainApplication, "_warmup")
            } catch (e: Exception) {
                Log.w("MainApplication", "PlaybackResumeManager warmup note: ${e.message}")
            }
            try {
                // Pre-warm DNS queries in background thread for instant thumbnail & media streaming
                java.net.InetAddress.getAllByName("www.youtube.com")
                java.net.InetAddress.getAllByName("i.ytimg.com")
                java.net.InetAddress.getAllByName("yt3.ggpht.com")
                java.net.InetAddress.getAllByName("googlevideo.com")
                java.net.InetAddress.getAllByName("rutube.ru")
            } catch (_: Exception) {}
            try {
                // Pre-warm ExoPlayer media disk cache off main thread; defer heavy yt-dlp Python extraction until after Home feed loads
                com.example.ui.player.cache.MediaCacheManager.getCache(this@MainApplication)
                kotlinx.coroutines.delay(12_000L)
                YtDlpResolver.prewarm(this@MainApplication)
            } catch (_: Throwable) {}
        }

        // Configure YouTube Proof-of-Origin Token Provider for NewPipe extractor
        com.example.extractor.YouTubeExtractorHelper.setPoTokenProvider(object : com.example.extractor.YouTubeExtractorHelper.CustomPoTokenProvider {
            private val httpClient = okhttp3.OkHttpClient.Builder()
                .connectTimeout(1200, java.util.concurrent.TimeUnit.MILLISECONDS)
                .readTimeout(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
                .build()

            @Volatile
            private var lastFailureAtMs = 0L

            override fun getPoToken(visitorData: String?): String? {
                // 1. Check user-configured static custom token first
                val customToken = com.example.util.AppConfig.getCustomPoToken()
                if (customToken.isNotBlank()) return customToken

                // 2. Skip retrying unreachable local PO token server for 60s to avoid per-video stalls
                val now = System.currentTimeMillis()
                if (now - lastFailureAtMs < 60_000L) return null

                // 3. Fetch from PO token generation server if configured
                val serverUrl = com.example.util.AppConfig.getPoTokenServerUrl().ifBlank { BuildConfig.PO_TOKEN_SERVER_URL }
                if (serverUrl.isBlank() || serverUrl.contains(".local")) return null

                return try {
                    val query = if (visitorData.isNullOrBlank()) "" else "?visitor_data=$visitorData"
                    val url = "${serverUrl.trimEnd('/')}/get_pot$query"
                    val req = okhttp3.Request.Builder().url(url).build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val bodyStr = resp.body?.string() ?: return null
                            val json = org.json.JSONObject(bodyStr)
                            json.optString("po_token", null)?.ifBlank { null }
                                ?: json.optString("potoken", null)?.ifBlank { null }
                        } else {
                            lastFailureAtMs = System.currentTimeMillis()
                            null
                        }
                    }
                } catch (e: Exception) {
                    lastFailureAtMs = System.currentTimeMillis()
                    Log.w("MainApplication", "PO token server request note: ${e.message}")
                    null
                }
            }
        })

        // Configure mobile-optimized Coil ImageLoader with high concurrency & aggressive RAM/disk cache
        val imageOkHttpClient = com.example.util.NetworkManager.run {
            okhttp3.OkHttpClient.Builder()
                .dns(com.example.util.SecureDnsManager.appDns)
                .dispatcher(okhttp3.Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 16
                })
                .connectionPool(okhttp3.ConnectionPool(24, 3, java.util.concurrent.TimeUnit.MINUTES))
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .followRedirects(true)
                .followSslRedirects(true)
                .applySelectiveEpornerBypass()
        }
            .addInterceptor { chain ->
                val originalRequest = chain.request()
                val urlStr = originalRequest.url.toString().lowercase()
                val requestBuilder = originalRequest.newBuilder()

                // Standard desktop user agent and native-safe image formats (WebP/JPEG/PNG) to avoid C2 AVIF codec queries
                requestBuilder.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                requestBuilder.header("Accept", "image/webp,image/jpeg,image/png,image/*;q=0.8")
                requestBuilder.header("Sec-Fetch-Dest", "image")
                requestBuilder.header("Sec-Fetch-Mode", "no-cors")
                requestBuilder.header("Sec-Fetch-Site", "cross-site")

                when {
                    urlStr.contains("externulls.com") || urlStr.contains("beeg.com") -> {
                        requestBuilder.header("Referer", "https://beeg.com/")
                        requestBuilder.header("Origin", "https://beeg.com")
                    }
                    urlStr.contains("phncdn.com") || urlStr.contains("pornhub.com") -> {
                        requestBuilder.header("Referer", "https://www.pornhub.com/")
                        requestBuilder.header("Origin", "https://www.pornhub.com")
                        requestBuilder.header("Cookie", "age_verified=1; platform=pc; accessAgeDisclaimerPH=1; ip_country=US; has_consent=1")
                    }
                    urlStr.contains("rdtcdn.com") || urlStr.contains("redtube.com") -> {
                        requestBuilder.header("Referer", "https://www.redtube.com/")
                        requestBuilder.header("Origin", "https://www.redtube.com")
                    }
                    urlStr.contains("xvideos.com") || urlStr.contains("xv-cdn.com") || urlStr.contains("xvideos-cdn.com") -> {
                        requestBuilder.header("Referer", "https://www.xvideos.com/")
                    }
                    urlStr.contains("xhamster.com") || urlStr.contains("xhcdn.com") || urlStr.contains("xhcdn.net") || urlStr.contains("xhamster.desi") -> {
                        requestBuilder.header("Referer", "https://xhamster.com/")
                        requestBuilder.header("Origin", "https://xhamster.com")
                    }
                    urlStr.contains("4tube.com") || urlStr.contains("f-cdn.com") || urlStr.contains("ttcache.com") -> {
                        requestBuilder.header("Referer", "https://www.4tube.com/")
                        requestBuilder.header("Origin", "https://www.4tube.com")
                    }
                    urlStr.contains("eporner.com") || urlStr.contains("static-cluster") || urlStr.contains("static-sg-cdn") || urlStr.contains("static-ca-cdn") -> {
                        requestBuilder.header("Referer", "https://www.eporner.com/")
                    }
                    urlStr.contains("rutube.ru") || urlStr.contains("rtbcdn.ru") || urlStr.contains("rutubelist.ru") -> {
                        requestBuilder.header("Referer", "https://rutube.ru/")
                        requestBuilder.removeHeader("Origin")
                    }
                    urlStr.contains("qpic.cn") || urlStr.contains("gtimg.cn") || urlStr.contains("gtimg.com") || urlStr.contains("v.qq.com") || urlStr.contains("wetv.vip") || urlStr.contains("myqcloud.com") -> {
                        requestBuilder.header("Referer", "https://v.qq.com/")
                        requestBuilder.removeHeader("Origin")
                    }
                    urlStr.contains("archive.org") || urlStr.contains("us.archive.org") -> {
                        requestBuilder.header("Referer", "https://archive.org/")
                        requestBuilder.removeHeader("Origin")
                    }
                    urlStr.contains("vimeocdn.com") || urlStr.contains("vumbnail.com") || urlStr.contains("vimeo.com") -> {
                        requestBuilder.header("Referer", "https://vimeo.com/")
                        requestBuilder.removeHeader("Origin")
                    }
                    urlStr.contains("txxx") || urlStr.contains("ahcdn") || urlStr.contains("tubecdn") -> {
                        requestBuilder.header("Referer", "https://txxx.com/")
                        requestBuilder.header("Origin", "https://txxx.com")
                        requestBuilder.header("Cookie", "age_confirmed=1; age_verified=1; platform=pc; country=US; ft_mature=1; consent=1")
                    }
                    urlStr.contains("youporn.com") || urlStr.contains("ypncdn.com") -> {
                        requestBuilder.header("Referer", "https://www.youporn.com/")
                        requestBuilder.header("Cookie", "age_verified=1; platform=pc; premium_redirect_cookie=1")
                    }
                    urlStr.contains("rule34video.com") -> {
                        requestBuilder.header("Referer", "https://rule34video.com/")
                    }
                    urlStr.contains("vk.com") || urlStr.contains("vkvideo") || urlStr.contains("vkuser") || urlStr.contains("mycdn") || urlStr.contains("vk-cdn") || urlStr.contains("userapi") || urlStr.contains("ok.ru") || urlStr.contains("odnoklassniki") -> {
                        requestBuilder.header("Referer", "https://vk.com/")
                    }
                    urlStr.contains("noodlemagazine") || urlStr.contains("noodlemag") -> {
                        requestBuilder.header("Referer", "https://noodlemagazine.com/")
                    }
                    urlStr.contains("bilibili") || urlStr.contains("bilivideo") || urlStr.contains("biliapi") || urlStr.contains("hdslb") || urlStr.contains("szbdyd") || urlStr.contains("mcdn") || urlStr.contains("acgvideo") || urlStr.contains("upgcxcode") || urlStr.contains("upos") || urlStr.contains("akamaized") || urlStr.contains("bcache") || urlStr.contains("mirrorali") || urlStr.contains("mirrorcos") || urlStr.contains("mirrorhw") || urlStr.contains("mirrorbos") || urlStr.contains("mirror08c") || urlStr.contains("bstar") -> {
                        requestBuilder.header("Referer", "https://www.bilibili.com/")
                        requestBuilder.removeHeader("Origin")
                    }
                    urlStr.contains("hotstar.com") || urlStr.contains("hotstar-cdn") || urlStr.contains("starott.com") -> {
                        requestBuilder.header("Referer", "https://www.hotstar.com/")
                    }
                    urlStr.contains("dailymotion") || urlStr.contains("dmcdn") || urlStr.contains("dai.ly") -> {
                        requestBuilder.header("Referer", "https://www.dailymotion.com/")
                        requestBuilder.removeHeader("Origin")
                    }
                    urlStr.contains("spankbang") || urlStr.contains("sb-cd") || urlStr.contains("spankcdn") -> {
                        requestBuilder.header("Referer", "https://spankbang.com/")
                        requestBuilder.header("Origin", "https://spankbang.com")
                        requestBuilder.header("Cookie", "age_confirmed=1; country=US; platform=pc; ft_mature=1; consent=1; sb_consent=1")
                    }
                    urlStr.contains("hellporno") || urlStr.contains("hellporno.com") || urlStr.contains("hellporno.net") || urlStr.contains("hellporno.tv") -> {
                        requestBuilder.header("Referer", "https://hellporno.com/")
                        requestBuilder.header("Origin", "https://hellporno.com")
                        requestBuilder.header("Cookie", "age_verified=1; has_consent=1; country=US")
                    }
                    urlStr.contains("thisvid") || urlStr.contains("thisvid.com") || urlStr.contains("tvid") -> {
                        requestBuilder.header("Referer", "https://thisvid.com/")
                        requestBuilder.header("Origin", "https://thisvid.com")
                        requestBuilder.header("Cookie", "age_verified=1; platform=pc; has_consent=1; kt_ips=1; kt_is_visited=1")
                    }
                    urlStr.contains("playvid") || urlStr.contains("playvids") -> {
                        requestBuilder.header("Referer", "https://www.playvids.com/")
                        requestBuilder.header("Origin", "https://www.playvids.com")
                        requestBuilder.header("Cookie", "age_confirmed=1; country=US; consent=1")
                    }
                    urlStr.contains("tnaflix") || urlStr.contains("tnaflix.com") -> {
                        requestBuilder.header("Referer", "https://www.tnaflix.com/")
                        requestBuilder.header("Origin", "https://www.tnaflix.com")
                        requestBuilder.header("Cookie", "age_verified=1; consent=1")
                    }
                    urlStr.contains("supjav") || urlStr.contains("supjav.mom") || urlStr.contains("supjav.com") || urlStr.contains("supjav.biz") || urlStr.contains("supjav.net") -> {
                        requestBuilder.header("Referer", "https://supjav.mom/")
                        requestBuilder.header("Origin", "https://supjav.mom")
                    }
                    urlStr.contains("dmm.co.jp") || urlStr.contains("pics.dmm") || urlStr.contains("dmm.com") || urlStr.contains("fanza") -> {
                        requestBuilder.header("Referer", "https://www.dmm.co.jp/")
                        requestBuilder.header("Origin", "https://www.dmm.co.jp")
                        requestBuilder.header("Cookie", "age_check_done=1; ckcy=1; ckie=1; platform=pc")
                    }
                    urlStr.contains("r18.com") -> {
                        requestBuilder.header("Referer", "https://www.r18.com/")
                        requestBuilder.header("Cookie", "age_check_done=1")
                    }
                    urlStr.contains("javlibrary") || urlStr.contains("javbus") || urlStr.contains("javdb") || urlStr.contains("apijav") || urlStr.contains("missav") || urlStr.contains("jable") -> {
                        requestBuilder.header("Referer", "https://www.javlibrary.com/")
                        requestBuilder.header("Cookie", "over18=1")
                    }
                    urlStr.contains("tubitv") || urlStr.contains("tubi.tv") || urlStr.contains("canvas-tubitv") || urlStr.contains("canvas-lb.tubitv") || urlStr.contains("tubitv.com") -> {
                        requestBuilder.header("Referer", "https://tubitv.com/")
                        requestBuilder.header("Origin", "https://tubitv.com")
                    }
                    urlStr.contains("xnxx.com") || urlStr.contains("xnxx-cdn.com") || urlStr.contains("xnxxcdn.com") -> {
                        requestBuilder.header("Referer", "https://www.xnxx.com/")
                        requestBuilder.header("Cookie", "age_verified=1; platform=pc; has_consent=1")
                    }
                    urlStr.contains("hanime1") || urlStr.contains("hanime.tv") || urlStr.contains("hembed.com") || urlStr.contains("vdownload") -> {
                        requestBuilder.header("Referer", if (urlStr.contains("hanime.tv")) "https://hanime.tv/" else "https://hanime1.me/")
                        requestBuilder.header("Cookie", "age_verified=1; country=US; language=en; ft_mature=1; consent=1")
                    }
                    urlStr.contains("cam4.com") || urlStr.contains("snapshots.cam4.com") -> {
                        requestBuilder.header("Referer", "https://www.cam4.com/")
                    }
                    urlStr.contains("cammodels.com") || urlStr.contains("strpst.com") || urlStr.contains("stripchat.com") || urlStr.contains("doppiocdn") -> {
                        requestBuilder.header("Referer", "https://stripchat.com/")
                    }
                    urlStr.contains("highwebmedia.com") || urlStr.contains("chaturbate.com") || urlStr.contains("mmcdn.com") -> {
                        requestBuilder.header("Referer", "https://chaturbate.com/")
                    }
                    urlStr.contains("tnacdn") -> {
                        requestBuilder.header("Referer", "https://www.tnaflix.com/")
                    }
                    urlStr.contains("bunkr") || urlStr.contains("bunkrr") -> {
                        requestBuilder.header("Referer", "https://bunkr.site/")
                    }
                    urlStr.contains("apijav") -> {
                        requestBuilder.header("Referer", "https://apijav.com/")
                    }
                    urlStr.contains("jtvnw.net") || urlStr.contains("twitch.tv") -> {
                        requestBuilder.header("Referer", "https://www.twitch.tv/")
                    }
                    urlStr.contains("falling-wildflower-9a91.samdem612.workers.dev") || urlStr.contains("olamovies") -> {
                        requestBuilder.header("x-proxy-key", com.example.util.AppConfig.DEFAULT_OLAMOVIES_WORKER_KEY)
                        requestBuilder.header("Referer", "${com.example.util.AppConfig.getOlaMoviesBaseUrl()}/")
                    }
                }

                chain.proceed(requestBuilder.build())
            }
            .build()

        val imageLoader = ImageLoader.Builder(this)
            .okHttpClient(imageOkHttpClient)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25) // 25% RAM cache for ultra-smooth scrolling without memory pressure
                    .strongReferencesEnabled(true)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache_hd_v5"))
                    .maxSizeBytes(250L * 1024L * 1024L) // 250 MB dedicated disk cache for instant offline & startup loading
                    .build()
            }
            .respectCacheHeaders(false)
            .allowHardware(true)
            .allowRgb565(true)
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .crossfade(80)
            .build()
        Coil.setImageLoader(imageLoader)

        // Note: yt-dlp engine is lazily initialized on-demand via YtDlpResolver.ensureInitialized(context)
        // when an extraction stream actually requests it, avoiding cold-start CPU spikes and SELinux audit rate limits.
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        try {
            Coil.imageLoader(this).memoryCache?.let { memCache ->
                memCache.trimMemory(level)
            }
        } catch (e: Exception) {
            Log.w("MainApplication", "Error trimming memory cache: ${e.message}")
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        try {
            Coil.imageLoader(this).memoryCache?.clear()
        } catch (e: Exception) {
            Log.w("MainApplication", "Error clearing memory cache on low memory: ${e.message}")
        }
    }
}

