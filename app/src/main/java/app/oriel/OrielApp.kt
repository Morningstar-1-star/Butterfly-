package app.oriel

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import app.oriel.util.CrashLog
import app.oriel.util.Thumbnails
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.map.Mapper
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade

open class OrielApp : Application(), SingletonImageLoader.Factory {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        com.example.MainApplication.appContext = applicationContext
        runCatching { com.example.util.SecureDnsManager.init(this) }
        CrashLog.install(this)
        graph = AppGraph(this)
        startGraph(graph)
    }

    // The device's language or region can change while the app runs; feeds follow it.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::graph.isInitialized) graph.applyLocale()
    }

    /** Warms the session and the stream resolver; tests replace this to stay offline. */
    protected open fun startGraph(graph: AppGraph) = graph.start()

    private val imageOkHttp: okhttp3.OkHttpClient by lazy {
        graph.okHttp.newBuilder()
            .dns(com.example.util.SecureDnsManager.appDns)
            .addInterceptor { chain ->
                val req = chain.request()
                val host = req.url.host.lowercase()
                val referer = when {
                    host.contains("hdslb.") || host.contains("bilibili.") -> "https://www.bilibili.com/"
                    host.contains("imggle.") || host.contains("sextb.") -> "https://sextb.net/"
                    host.contains("ol-am.") || host.contains("olamovies.") -> "https://v8.olamovies.mov/"
                    host.contains("hstream.") -> "https://hstream.moe/"
                    host.contains("phncdn.") || host.contains("pornhub.") -> "https://www.pornhub.com/"
                    host.contains("xhcdn.") || host.contains("xhamster.") -> "https://xhamster.com/"
                    host.contains("eporner.") -> "https://www.eporner.com/"
                    host.contains("sb-cd.") || host.contains("spankcdn") || host.contains("spankbang.") -> "https://spankbang.com/"
                    host.contains("rule34video.") -> "https://rule34video.com/"
                    host.contains("externulls.") || host.contains("beeg.") -> "https://beeg.com/"
                    host.contains("dmcdn.") || host.contains("dailymotion.") -> "https://www.dailymotion.com/"
                    else -> null
                }
                val builder = req.newBuilder()
                if (referer != null) {
                    if (req.header("Referer") == null) builder.header("Referer", referer)
                    if (req.header("User-Agent") == null) {
                        builder.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
                    }
                }
                chain.proceed(builder.build())
            }
            .build()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                // Before Coil's own mapping, so every image URL from a response goes out over HTTPS.
                add(Mapper<String, String> { data, _ -> Thumbnails.secure(data).takeIf { it != data } })
                add(OkHttpNetworkFetcherFactory(callFactory = { imageOkHttp }))
            }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
            .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(256L * 1024 * 1024).build() }
            .crossfade(220)
            .build()
}

val Context.graph: AppGraph get() = (applicationContext as OrielApp).graph
