package com.example.util

import android.util.Log
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.nio.channels.SocketChannel
import java.util.concurrent.TimeUnit
import javax.net.ssl.HandshakeCompletedListener
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Centralized NetworkManager for Butterfly.
 * Provides unified, shared OkHttpClient profiles with managed connection pools,
 * thread dispatchers, DNS-over-HTTPS integration, and request helpers.
 */
object NetworkManager {

    private const val TAG = "NetworkManager"

    // Default Browser User-Agent string
    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    // Shared connection pool across standard clients to reuse TCP & TLS sockets
    private val sharedConnectionPool = ConnectionPool(32, 5, TimeUnit.MINUTES)

    // Shared dispatcher with controlled concurrency
    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 12
    }

    /**
     * Selective SNI-omission SSLSocketFactory for domains where ISP DPI resets TCP when SNI matches
     * (e.g. *.eporner.com), while keeping full CA validation & strict SAN HostnameVerifier.
     */
    private val systemTrustManager: X509TrustManager by lazy {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as java.security.KeyStore?)
        tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private val conscryptSetHostnameMethod by lazy {
        try {
            Class.forName("com.android.org.conscrypt.AbstractConscryptSocket")
                .getMethod("setHostname", String::class.java)
        } catch (_: Throwable) {
            null
        }
    }

    private fun clearSocketSni(sock: SSLSocket) {
        try {
            val params = sock.sslParameters
            params.serverNames = emptyList()
            sock.sslParameters = params
        } catch (_: Throwable) {}
        try {
            conscryptSetHostnameMethod?.invoke(sock, null as String?)
        } catch (_: Throwable) {}
    }

    /**
     * Wraps Eporner SSLSockets so OkHttp's post-createSocket TLS extension setup cannot re-inject SNI
     * right before startHandshake(). Non-Eporner sockets pass through untouched.
     */
    private class NoSniSSLSocket(private val inner: SSLSocket) : SSLSocket() {
        override fun connect(endpoint: SocketAddress?) = inner.connect(endpoint)
        override fun connect(endpoint: SocketAddress?, timeout: Int) = inner.connect(endpoint, timeout)
        override fun bind(bindpoint: SocketAddress?) = inner.bind(bindpoint)
        override fun getInetAddress(): InetAddress? = inner.inetAddress
        override fun getLocalAddress(): InetAddress? = inner.localAddress
        override fun getPort(): Int = inner.port
        override fun getLocalPort(): Int = inner.localPort
        override fun getRemoteSocketAddress(): SocketAddress? = inner.remoteSocketAddress
        override fun getLocalSocketAddress(): SocketAddress? = inner.localSocketAddress
        override fun getChannel(): SocketChannel? = inner.channel
        override fun getInputStream(): InputStream = inner.inputStream
        override fun getOutputStream(): OutputStream = inner.outputStream
        override fun setTcpNoDelay(on: Boolean) { inner.tcpNoDelay = on }
        override fun getTcpNoDelay(): Boolean = inner.tcpNoDelay
        override fun setSoTimeout(timeout: Int) { inner.soTimeout = timeout }
        override fun getSoTimeout(): Int = inner.soTimeout
        override fun setKeepAlive(on: Boolean) { inner.keepAlive = on }
        override fun getKeepAlive(): Boolean = inner.keepAlive
        override fun setSendBufferSize(size: Int) { inner.sendBufferSize = size }
        override fun getSendBufferSize(): Int = inner.sendBufferSize
        override fun setReceiveBufferSize(size: Int) { inner.receiveBufferSize = size }
        override fun getReceiveBufferSize(): Int = inner.receiveBufferSize
        override fun shutdownInput() = inner.shutdownInput()
        override fun shutdownOutput() = inner.shutdownOutput()
        override fun close() = inner.close()
        override fun isConnected(): Boolean = inner.isConnected
        override fun isBound(): Boolean = inner.isBound
        override fun isClosed(): Boolean = inner.isClosed
        override fun isInputShutdown(): Boolean = inner.isInputShutdown
        override fun isOutputShutdown(): Boolean = inner.isOutputShutdown

        override fun getSupportedCipherSuites(): Array<String> = inner.supportedCipherSuites
        override fun getEnabledCipherSuites(): Array<String> = inner.enabledCipherSuites
        override fun setEnabledCipherSuites(suites: Array<out String>?) { inner.setEnabledCipherSuites(suites) }
        override fun getSupportedProtocols(): Array<String> = inner.supportedProtocols
        override fun getEnabledProtocols(): Array<String> = inner.enabledProtocols
        override fun setEnabledProtocols(protocols: Array<out String>?) { inner.setEnabledProtocols(protocols) }
        override fun getSession(): SSLSession = inner.session
        override fun getHandshakeSession(): SSLSession? = inner.handshakeSession
        override fun addHandshakeCompletedListener(listener: HandshakeCompletedListener?) {
            if (listener != null) inner.addHandshakeCompletedListener(listener)
        }
        override fun removeHandshakeCompletedListener(listener: HandshakeCompletedListener?) {
            if (listener != null) inner.removeHandshakeCompletedListener(listener)
        }
        override fun getSSLParameters(): SSLParameters = inner.sslParameters
        override fun setSSLParameters(params: SSLParameters?) {
            if (params != null) {
                try {
                    params.serverNames = emptyList()
                } catch (_: Throwable) {}
                inner.sslParameters = params
            }
        }
        override fun startHandshake() {
            clearSocketSni(inner)
            inner.startHandshake()
        }
        override fun setUseClientMode(mode: Boolean) { inner.useClientMode = mode }
        override fun getUseClientMode(): Boolean = inner.useClientMode
        override fun setNeedClientAuth(need: Boolean) { inner.needClientAuth = need }
        override fun getNeedClientAuth(): Boolean = inner.needClientAuth
        override fun setWantClientAuth(want: Boolean) { inner.wantClientAuth = want }
        override fun getWantClientAuth(): Boolean = inner.wantClientAuth
        override fun setEnableSessionCreation(flag: Boolean) { inner.enableSessionCreation = flag }
        override fun getEnableSessionCreation(): Boolean = inner.enableSessionCreation
    }

    private fun shouldStripSni(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val h = host.lowercase()
        return h.contains("eporner.com") ||
            h.contains("pornhub.com") ||
            h.contains("pornhub.org") ||
            h.contains("xhamster.com") ||
            h.contains("xhamster.desi") ||
            h.contains("chaturbate.com")
    }

    private val selectiveNoSniSocketFactory: SSLSocketFactory by lazy {
        val sslCtx = SSLContext.getInstance("TLS").apply { init(null, null, null) }
        val delegate = sslCtx.socketFactory

        fun stripSniIfNeeded(sock: Socket, host: String?): Socket {
            if (sock is SSLSocket && shouldStripSni(host)) {
                clearSocketSni(sock)
                return NoSniSSLSocket(sock)
            }
            return sock
        }

        object : SSLSocketFactory() {
            override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
            override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
            override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
                stripSniIfNeeded(delegate.createSocket(s, host, port, autoClose), host)
            override fun createSocket(host: String?, port: Int): Socket =
                stripSniIfNeeded(delegate.createSocket(host, port), host)
            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
                stripSniIfNeeded(delegate.createSocket(host, port, localHost, localPort), host)
            override fun createSocket(host: InetAddress?, port: Int): Socket =
                delegate.createSocket(host, port)
            override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
                delegate.createSocket(address, port, localAddress, localPort)
        }
    }

    fun OkHttpClient.Builder.applySelectiveEpornerBypass(): OkHttpClient.Builder {
        return try {
            sslSocketFactory(selectiveNoSniSocketFactory, systemTrustManager)
                .hostnameVerifier(HostnameVerifier { hostname, session ->
                    okhttp3.internal.tls.OkHostnameVerifier.verify(hostname, session)
                })
        } catch (_: Throwable) {
            this
        }
    }

    // Default logging / diagnostic interceptor
    private val commonHeaderInterceptor = Interceptor { chain ->
        val original = chain.request()
        val builder = original.newBuilder()

        if (original.header("User-Agent").isNullOrBlank()) {
            builder.header("User-Agent", DEFAULT_USER_AGENT)
        }
        if (original.header("Accept-Language").isNullOrBlank()) {
            builder.header("Accept-Language", "en-US,en;q=0.9")
        }

        chain.proceed(builder.build())
    }

    /**
     * 1. Default Client: Fast general-purpose client for standard web calls.
     */
    val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(SecureDnsManager.appDns)
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .applySelectiveEpornerBypass()
            .addInterceptor(commonHeaderInterceptor)
            .build()
    }

    /**
     * 2. Scraper Client: Optimized for web scrapers, HTML parsers, and multi-source extractors.
     */
    val scraperClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(SecureDnsManager.appDns)
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .applySelectiveEpornerBypass()
            .addInterceptor(commonHeaderInterceptor)
            .build()
    }

    /**
     * 3. API Client: Strict, fast client for structured JSON/REST APIs (e.g. TMDB, Subtitles, SmartSkip).
     */
    val apiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(SecureDnsManager.appDns)
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * 4. Media Client: Tuned for media streaming, video buffering, and large segment downloads.
     */
    val mediaClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(SecureDnsManager.appDns)
            .connectionPool(ConnectionPool(24, 5, TimeUnit.MINUTES))
            .dispatcher(sharedDispatcher)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .applySelectiveEpornerBypass()
            .build()
    }

    /**
     * 4b. Standard TLS Media Client: Uses SecureDnsManager.appDns with standard TLS SNI enabled.
     * Used when edge video CDNs (such as Eporner gvideo/CDN nodes) require SNI during TLS handshake.
     */
    val standardMediaClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(SecureDnsManager.appDns)
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .dispatcher(sharedDispatcher)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * Helper to execute a simple HTTP GET request and return the body string.
     */
    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        client: OkHttpClient = defaultClient
    ): String? {
        return try {
            val reqBuilder = Request.Builder().url(url)
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            client.newCall(reqBuilder.build()).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "GET error for $url: ${e.message}")
            null
        }
    }

    /**
     * Builds a Request with optional custom headers, referer, cookies, and user agent.
     */
    fun buildRequest(
        url: String,
        headers: Map<String, String>? = null,
        referer: String? = null,
        cookie: String? = null,
        userAgent: String? = null
    ): Request {
        val builder = Request.Builder().url(url)
        headers?.forEach { (k, v) -> builder.header(k, v) }
        referer?.let { builder.header("Referer", it) }
        cookie?.let { builder.header("Cookie", it) }
        userAgent?.let { builder.header("User-Agent", it) }
        return builder.build()
    }
}
