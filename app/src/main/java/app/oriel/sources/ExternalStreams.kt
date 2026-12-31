package app.oriel.sources

import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import app.oriel.core.model.ChannelRef
import app.oriel.core.model.Video
import java.io.IOException
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/**
 * Registry and cookie-free Media3 DataSource for non-YouTube streams resolved via
 * Butterfly-MediaServer (Vega, ToonWorld4All, OlaMovies, Sextb, yt-dlp, Stremio addons).
 * Never shares YouTube's OkHttpClient or cookies.
 */
object ExternalStreams {
    const val ID_PREFIX = "bfsrc:"
    const val URI_SCHEME = "butterfly-src"
    const val KIND_HLS = "hls"
    const val KIND_PROGRESSIVE = "prog"

    data class Entry(
        val token: String,
        val url: String,
        val isHls: Boolean,
        val headers: Map<String, String>,
        val title: String,
        val sourceName: String,
        val thumbnail: String? = null,
    )

    private const val MAX_ENTRIES = 128
    private val entries: MutableMap<String, Entry> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Entry>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > MAX_ENTRIES
        },
    )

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
    ): Video {
        val token = sha1Short("$sourceName|$url")
        entries[token] = Entry(token, url, isHls, headers, title, sourceName, thumbnail)
        return Video(
            id = "$ID_PREFIX$token",
            title = title,
            channel = ChannelRef(sourceName),
            thumbnail = thumbnail,
            isLive = false,
        )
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

    /**
     * Cookie-free client with DoH fallback so DNS-sinkholed hosts
     * (onrender.com, workers.dev, ol-am.top, adult CDNs) connect cleanly.
     */
    fun newCookieFreeClient(): OkHttpClient = OkHttpClient.Builder()
        .dns(com.example.util.SecureDnsManager.appDns)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    @OptIn(UnstableApi::class)
    fun dataSourceFactory(okHttp: OkHttpClient): DataSource.Factory {
        val upstream = OkHttpDataSource.Factory(okHttp)
        return ResolvingDataSource.Factory(upstream, object : ResolvingDataSource.Resolver {
            override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                val uri = dataSpec.uri
                if (uri.scheme != URI_SCHEME) return dataSpec
                val token = uri.pathSegments.firstOrNull() ?: throw IOException("Missing external stream token")
                val entry = entries[token] ?: throw IOException("External stream expired; re-resolve from Sources")
                val mergedHeaders = if (entry.headers.isEmpty()) {
                    dataSpec.httpRequestHeaders
                } else {
                    dataSpec.httpRequestHeaders + entry.headers
                }
                return dataSpec.buildUpon()
                    .setUri(entry.url.toUri())
                    .setHttpRequestHeaders(mergedHeaders)
                    .build()
            }
        })
    }

    private fun sha1Short(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.take(10).joinToString("") { "%02x".format(it) }
    }
}
