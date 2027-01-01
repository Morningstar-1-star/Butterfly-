package app.oriel.sources

import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.datasource.TransferListener
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import app.oriel.core.model.ChannelRef
import app.oriel.core.model.Comment
import app.oriel.core.model.Video
import com.example.util.NetworkManager.applySelectiveEpornerBypass
import java.io.IOException
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.OkHttpClient

/**
 * Registry and cookie-free Media3 DataSource for non-YouTube streams resolved via
 * Butterfly on-device extractors and Butterfly-MediaServer.
 *
 * - Never shares YouTube's OkHttpClient or cookies.
 * - Preserves Referer / Origin / Cookie / User-Agent across ALL child HLS playlists & segments.
 * - Strips internal `X-Butterfly-Tls-Mode` before sending upstream and routes `"standard"`
 *   to standard SNI TLS vs default selective No-SNI TLS (Pornhub, xHamster, Eporner DPI bypass).
 * - Strips `Range` on `hv-h.phncdn.com` (returns HTTP 410 whenever Range is sent).
 */
object ExternalStreams {
    const val ID_PREFIX = "bfsrc:"
    const val URI_SCHEME = "butterfly-src"
    const val KIND_HLS = "hls"
    const val KIND_PROGRESSIVE = "prog"
    private const val TLS_MODE_HEADER = "X-Butterfly-Tls-Mode"
    private const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    data class Entry(
        val token: String,
        val url: String,
        val isHls: Boolean,
        val headers: Map<String, String>,
        val title: String,
        val sourceName: String,
        val thumbnail: String? = null,
        val audioUrl: String? = null,
        val providerId: String? = null,
        val sourceLink: String? = null,
        val channelName: String? = null,
        val channelAvatar: String? = null,
        val description: String? = null,
        val viewsText: String? = null,
        val likesText: String? = null,
        val publishedText: String? = null,
        val durationSec: Int? = null,
        val tags: List<String> = emptyList(),
        val comments: List<Comment> = emptyList(),
        val cast: List<String> = emptyList(),
        val dislikesText: String? = null,
        val previewThumbnails: List<String> = emptyList(),
        val rawTitle: String? = null,
        val altStreams: List<SourceStreamOption> = emptyList(),
        val heatmap: List<Float> = emptyList(),
    )

    private const val MAX_ENTRIES = 128
    private val entries: MutableMap<String, Entry> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Entry>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > MAX_ENTRIES
        },
    )

    private val hostHeaders = ConcurrentHashMap<String, Map<String, String>>()
    private val hostTlsMode = ConcurrentHashMap<String, String>()

    @Volatile
    private var activeHeaders: Map<String, String> = emptyMap()

    @Volatile
    private var activeTlsMode: String? = null

    fun isExternalId(id: String?): Boolean = id?.startsWith(ID_PREFIX) == true

    fun tokenOf(id: String): String = id.removePrefix(ID_PREFIX)

    fun lookup(token: String): Entry? = entries[token]

    fun register(
        url: String,
        title: String,
        sourceName: String,
        isHls: Boolean = looksLikeHls(url),
        headers: Map<String, String> = emptyMap(),
        thumbnail: String? = null,
        audioUrl: String? = null,
        providerId: String? = null,
        sourceLink: String? = null,
        channelName: String? = null,
        channelAvatar: String? = null,
        description: String? = null,
        viewsText: String? = null,
        likesText: String? = null,
        publishedText: String? = null,
        durationSec: Int? = null,
        tags: List<String> = emptyList(),
        comments: List<Comment> = emptyList(),
        cast: List<String> = emptyList(),
        dislikesText: String? = null,
        previewThumbnails: List<String> = emptyList(),
        rawTitle: String? = null,
        altStreams: List<SourceStreamOption> = emptyList(),
        heatmap: List<Float> = emptyList(),
    ): Video {
        val tlsMode = headers.entries.firstOrNull { it.key.equals(TLS_MODE_HEADER, ignoreCase = true) }?.value?.lowercase()
        val cleanHeaders = headers.filterKeys { !it.equals(TLS_MODE_HEADER, ignoreCase = true) }
        val token = sha1Short("$sourceName|$url")
        entries[token] = Entry(
            token = token,
            url = url,
            isHls = isHls,
            headers = cleanHeaders,
            title = title,
            sourceName = sourceName,
            thumbnail = thumbnail,
            audioUrl = audioUrl,
            providerId = providerId,
            sourceLink = sourceLink,
            channelName = channelName,
            channelAvatar = channelAvatar,
            description = description,
            viewsText = viewsText,
            likesText = likesText,
            publishedText = publishedText,
            durationSec = durationSec,
            tags = tags,
            comments = comments,
            cast = cast,
            dislikesText = dislikesText,
            previewThumbnails = previewThumbnails,
            rawTitle = rawTitle,
            altStreams = altStreams,
            heatmap = heatmap,
        )
        rememberHostContext(url, cleanHeaders, tlsMode)
        audioUrl?.let { rememberHostContext(it, cleanHeaders, tlsMode) }
        val displayChannel = channelName?.takeIf { it.isNotBlank() } ?: sourceName
        return Video(
            id = "$ID_PREFIX$token",
            title = title,
            channel = ChannelRef(displayChannel, avatar = channelAvatar),
            thumbnail = thumbnail,
            durationSec = durationSec,
            viewsText = viewsText,
            publishedText = publishedText,
            isLive = false,
        )
    }

    fun updateMeta(token: String, transform: (Entry) -> Entry): Entry? {
        val current = entries[token] ?: return null
        val updated = transform(current)
        entries[token] = updated
        return updated
    }

    private fun rememberHostContext(url: String, headers: Map<String, String>, tlsMode: String?) {
        val host = runCatching { url.toUri().host?.lowercase() }.getOrNull() ?: return
        if (isApiHost(host)) return
        val fullHeaders = if (headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) headers
        else headers + ("User-Agent" to DEFAULT_UA)
        hostHeaders[host] = fullHeaders
        baseDomain(host)?.let { hostHeaders[it] = fullHeaders }
        if (!tlsMode.isNullOrBlank()) {
            hostTlsMode[host] = tlsMode
            baseDomain(host)?.let { hostTlsMode[it] = tlsMode }
        }
        activeHeaders = fullHeaders
        activeTlsMode = tlsMode
    }

    private fun baseDomain(host: String): String? {
        val parts = host.split('.')
        if (parts.size < 2) return null
        return parts.takeLast(2).joinToString(".")
    }

    private fun isApiHost(host: String): Boolean =
        host.endsWith("onrender.com") || host.contains("themoviedb.org") || host.contains("image.tmdb.org")

    private fun headersFor(host: String): Map<String, String> {
        if (isApiHost(host)) return emptyMap()
        hostHeaders[host]?.let { return it }
        baseDomain(host)?.let { hostHeaders[it]?.let { found -> return found } }
        return activeHeaders
    }

    private fun tlsModeFor(host: String): String? {
        hostTlsMode[host]?.let { return it }
        baseDomain(host)?.let { hostTlsMode[it]?.let { found -> return found } }
        return activeTlsMode
    }

    /** Registers a separate audio-only sibling entry so MergingMediaSource can resolve its headers via the same DataSource. */
    fun registerAudioTrack(parent: Entry): String? {
        val audio = parent.audioUrl?.takeIf { it.startsWith("http") } ?: return null
        val token = "${parent.token}_a"
        entries[token] = parent.copy(token = token, url = audio, isHls = looksLikeHls(audio), audioUrl = null)
        return token
    }

    fun looksLikeHls(url: String): Boolean {
        val lower = url.lowercase()
        val path = lower.substringBefore('?')
        return path.endsWith(".m3u8") ||
            path.endsWith(".m3u") ||
            path.contains("/hls-proxy") ||
            path.contains("/hls/") ||
            path.endsWith("/playlist.txt") ||
            path.endsWith("/index.txt") ||
            lower.contains(".m3u8") ||
            lower.contains("type=hls")
    }

    private val mediaHeaderInterceptor = Interceptor { chain ->
        val orig = chain.request()
        val host = orig.url.host.lowercase()
        val b = orig.newBuilder().removeHeader(TLS_MODE_HEADER)
        if (!isApiHost(host)) {
            val saved = headersFor(host)
            saved.forEach { (k, v) ->
                if (orig.header(k).isNullOrBlank() && !k.equals(TLS_MODE_HEADER, ignoreCase = true)) {
                    b.header(k, v)
                }
            }
            if (orig.header("User-Agent").isNullOrBlank() && saved.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                b.header("User-Agent", DEFAULT_UA)
            }
            // Pornhub's hv-h.phncdn.com responds HTTP 410 Gone to requests carrying a Range header.
            if (host.contains("hv-h.phncdn.com")) {
                b.removeHeader("Range")
            }
        }
        chain.proceed(b.build())
    }

    private val sharedPool = okhttp3.ConnectionPool(16, 2, TimeUnit.MINUTES)
    private val sharedDispatcher = okhttp3.Dispatcher().apply {
        maxRequests = 48
        maxRequestsPerHost = 12
    }

    /**
     * Cookie-free client with shared warm TLS pool + DoH fallback + selective No-SNI bypass so
     * non-YouTube segments start without redundant handshakes and DPI-blocked hosts connect cleanly.
     */
    fun newCookieFreeClient(): OkHttpClient = OkHttpClient.Builder()
        .dns(com.example.util.SecureDnsManager.appDns)
        .connectionPool(sharedPool)
        .dispatcher(sharedDispatcher)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .applySelectiveEpornerBypass()
        .addInterceptor(mediaHeaderInterceptor)
        .build()

    private fun newStandardTlsSibling(base: OkHttpClient): OkHttpClient = base.newBuilder()
        .apply {
            val ctx = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, null, null) }
            val tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as java.security.KeyStore?)
            val tm = tmf.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().first()
            sslSocketFactory(ctx.socketFactory, tm)
            hostnameVerifier(javax.net.ssl.HostnameVerifier { hostname, session ->
                okhttp3.internal.tls.OkHostnameVerifier.verify(hostname, session)
            })
        }
        .build()

    @OptIn(UnstableApi::class)
    fun dataSourceFactory(okHttp: OkHttpClient): DataSource.Factory {
        val noSniClient = okHttp.newBuilder().build()
        val standardClient = runCatching { newStandardTlsSibling(noSniClient) }.getOrDefault(noSniClient)
        val noSniFactory = OkHttpDataSource.Factory(noSniClient)
        val standardFactory = OkHttpDataSource.Factory(standardClient)

        val routingFactory = DataSource.Factory {
            RoutingTlsDataSource(noSniFactory.createDataSource(), standardFactory.createDataSource())
        }

        return ResolvingDataSource.Factory(routingFactory, object : ResolvingDataSource.Resolver {
            override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                val uri = dataSpec.uri
                if (uri.scheme != URI_SCHEME) {
                    val h = uri.host?.lowercase().orEmpty()
                    if (h.isNotEmpty() && !isApiHost(h)) {
                        val saved = headersFor(h)
                        if (saved.isNotEmpty()) {
                            val merged = saved + dataSpec.httpRequestHeaders.filterKeys { !it.equals(TLS_MODE_HEADER, ignoreCase = true) }
                            val finalHeaders = if (h.contains("hv-h.phncdn.com")) merged.filterKeys { !it.equals("Range", ignoreCase = true) } else merged
                            return dataSpec.buildUpon().setHttpRequestHeaders(finalHeaders).build()
                        }
                    }
                    return dataSpec
                }
                if (uri.host == "pending") throw IOException("Resolving source stream…")
                val token = uri.pathSegments.firstOrNull() ?: throw IOException("Missing external stream token")
                val entry = entries[token] ?: throw IOException("External stream expired; re-resolve from Sources")
                val uaHeader = if (entry.headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) emptyMap()
                else mapOf("User-Agent" to DEFAULT_UA)
                val mergedHeaders = (dataSpec.httpRequestHeaders + uaHeader + entry.headers)
                    .filterKeys { !it.equals(TLS_MODE_HEADER, ignoreCase = true) }
                val targetHost = entry.url.toUri().host?.lowercase().orEmpty()
                val finalHeaders = if (targetHost.contains("hv-h.phncdn.com")) {
                    mergedHeaders.filterKeys { !it.equals("Range", ignoreCase = true) }
                } else mergedHeaders
                val entryTls = tlsModeFor(targetHost)
                val outHeaders = if (entryTls == "standard") finalHeaders + (TLS_MODE_HEADER to "standard") else finalHeaders
                return dataSpec.buildUpon()
                    .setUri(entry.url.toUri())
                    .setHttpRequestHeaders(outHeaders)
                    .build()
            }
        })
    }

    @OptIn(UnstableApi::class)
    private class RoutingTlsDataSource(
        private val noSni: DataSource,
        private val standard: DataSource,
    ) : DataSource {
        private var active: DataSource = noSni
        private val listeners = ArrayList<TransferListener>()

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
            noSni.addTransferListener(transferListener)
            standard.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val host = dataSpec.uri.host?.lowercase().orEmpty()
            val explicit = dataSpec.httpRequestHeaders.entries.firstOrNull { it.key.equals(TLS_MODE_HEADER, ignoreCase = true) }?.value
            val mode = explicit?.lowercase() ?: tlsModeFor(host)
            active = if (mode == "standard") standard else noSni
            val cleaned = if (explicit != null) {
                dataSpec.buildUpon()
                    .setHttpRequestHeaders(dataSpec.httpRequestHeaders.filterKeys { !it.equals(TLS_MODE_HEADER, ignoreCase = true) })
                    .build()
            } else dataSpec
            return active.open(cleaned)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active.read(buffer, offset, length)
        override fun getUri() = active.uri
        override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders
        override fun close() = active.close()
    }

    private fun sha1Short(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.take(10).joinToString("") { "%02x".format(it) }
    }
}
