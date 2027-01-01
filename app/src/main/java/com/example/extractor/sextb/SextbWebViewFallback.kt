package com.example.extractor.sextb

import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.example.model.VideoItem
import org.json.JSONArray
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Controlled, isolated Headless WebView Fallback for SEXТB.
 *
 * ONLY triggered when native HTTP parsing fails due to Cloudflare JS challenges
 * or dynamic client-side player initialization.
 *
 * Guarantees:
 * - Scoped network interception detecting real .m3u8 / .mp4 streams.
 * - Strict timeout (default 15s) preventing stalled executions.
 * - Immediate deterministic cleanup on detection, cancellation, or error.
 * - Low-RAM device protection: never leaves invisible WebViews running.
 */
object SextbWebViewFallback {

    private const val TAG = "SextbWebViewFallback"
    private const val FALLBACK_TIMEOUT_MS = 15000L

    private fun isSextbWatchPage(url: String?): Boolean {
        val host = runCatching { java.net.URI(url.orEmpty()).host?.lowercase().orEmpty() }.getOrDefault("")
        return host == "sextb.net" || host.endsWith(".sextb.net")
    }

    /**
     * Attempts to resolve media URL by loading the page/player inside a headless WebView
     * and intercepting media requests or extracting video elements.
     */
    suspend fun resolveWithFallback(
        context: Context,
        targetUrl: String,
        timeoutMs: Long = FALLBACK_TIMEOUT_MS
    ): VideoSource? = withContext(Dispatchers.Main) {
        Log.i(TAG, "SEXТB fallback: Initiating controlled headless WebView fallback for $targetUrl")

        try {
            withTimeoutOrNull(timeoutMs) {
                runHeadlessCapture(context, targetUrl)
            }
        } catch (e: Exception) {
            Log.w(TAG, "SEXТB fallback: WebView extraction timed out or failed: ${e.message}")
            null
        }
    }

    private class FallbackBridge(
        private val onMedia: (String) -> Unit,
        private val onIframe: (String) -> Unit,
        private val onPlayerActivation: () -> Unit
    ) {
        @android.webkit.JavascriptInterface
        fun onMediaFound(url: String) {
            onMedia(url)
        }

        @android.webkit.JavascriptInterface
        fun onIframeFound(url: String) {
            onIframe(url)
        }

        @android.webkit.JavascriptInterface
        fun onPlayerActivated() {
            onPlayerActivation()
        }
    }

    private suspend fun runHeadlessCapture(
        context: Context,
        targetUrl: String
    ): VideoSource? = suspendCancellableCoroutine { continuation ->
        val isResolved = AtomicBoolean(false)
        val playerActivated = AtomicBoolean(false)
        var webView: WebView? = null

        fun cleanupWebView() {
            try {
                webView?.let { wv ->
                    wv.stopLoading()
                    wv.webViewClient = object : WebViewClient() {}
                    wv.loadUrl("about:blank")
                    wv.clearHistory()
                    wv.destroy()
                }
            } catch (e: Exception) {
                Log.w(TAG, "SEXТB fallback: Error disposing fallback WebView: ${e.message}")
            } finally {
                webView = null
            }
        }

        continuation.invokeOnCancellation {
            Handler(Looper.getMainLooper()).post { cleanupWebView() }
        }

        try {
            android.webkit.CookieManager.getInstance().apply {
                setAcceptCookie(true)
            }

            webView = WebView(context.applicationContext).apply {
                setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    blockNetworkImage = true
                    allowFileAccess = false
                    allowContentAccess = false
                    javaScriptCanOpenWindowsAutomatically = false
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    userAgentString = SextbResolver.DEFAULT_UA
                    cacheMode = WebSettings.LOAD_NO_CACHE
                }

                addJavascriptInterface(
                    FallbackBridge(
                        onMedia = { mediaUrl ->
                            if (!isSextbWatchPage(mediaUrl) && playerActivated.get() && isResolved.compareAndSet(false, true)) {
                                Log.i(TAG, "SEXTB fallback: Found media stream via JS Bridge: ${sanitizeLogUrl(mediaUrl)}")
                                val isHls = mediaUrl.contains(".m3u8", ignoreCase = true) || mediaUrl.contains("playlist.txt", ignoreCase = true) || mediaUrl.contains("/index.txt", ignoreCase = true)
                                val clean = StbturboExtractor.httpsify(mediaUrl)
                                val streamHost = StbturboExtractor.extractHost(clean)
                                val playbackHost = if (streamHost.isNotBlank()) streamHost else "stbturbo.xyz"
                                val source = VideoSource(
                                    url = clean,
                                    mimeType = if (isHls) "application/x-mpegURL" else "video/mp4",
                                    quality = "Auto",
                                    isHls = isHls,
                                    headers = mapOf(
                                        "Referer" to "https://$playbackHost/",
                                        "User-Agent" to SextbResolver.DEFAULT_UA,
                                        "Origin" to "https://$playbackHost"
                                    ),
                                    sourceName = "SEXTB Direct"
                                )
                                Handler(Looper.getMainLooper()).post {
                                    cleanupWebView()
                                    if (continuation.isActive) {
                                        continuation.resume(source)
                                    }
                                }
                            }
                        },
                        onIframe = { iframeUrl ->
                            if (!isResolved.get() && SextbResolver.isEmbedPlayerUrl(iframeUrl)) {
                                playerActivated.set(true)
                                val cleanIframe = SextbResolver.normalizeEmbedUrlPreservingQuery(iframeUrl)
                                Log.i(TAG, "SEXТB fallback: Detected player iframe via JS Bridge: $cleanIframe")
                                kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                                    val extracted = SextbResolver.resolveIframeEmbed(cleanIframe, targetUrl)
                                    if (extracted.isNotEmpty() && isResolved.compareAndSet(false, true)) {
                                        Handler(Looper.getMainLooper()).post {
                                            cleanupWebView()
                                            if (continuation.isActive) {
                                                continuation.resume(extracted.first())
                                            }
                                        }
                                    } else if (!isResolved.get()) {
                                        // Load the iframe directly into the WebView so its player initializes in the top window
                                        Handler(Looper.getMainLooper()).post {
                                            if (!isResolved.get()) {
                                                webView?.loadUrl(cleanIframe)
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        onPlayerActivation = { playerActivated.set(true) }
                    ),
                    "SextbBridge"
                )

                webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                        Log.w(TAG, "SEXТB fallback: Renderer process gone, cleaning up")
                        if (isResolved.compareAndSet(false, true)) {
                            Handler(Looper.getMainLooper()).post {
                                cleanupWebView()
                                if (continuation.isActive) continuation.resume(null)
                            }
                        }
                        return true
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString() ?: return null

                        // Only capture external media after a real server button was activated.
                        // Some legitimate players send the Sextb page as their HTTP Referer.
                        val refererFromReq = request.requestHeaders?.entries
                            ?.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
                        val requestHost = runCatching { java.net.URI(reqUrl).host?.lowercase().orEmpty() }.getOrDefault("")
                        val isExternalMediaHost = requestHost.isNotBlank() &&
                            requestHost != "sextb.net" && !requestHost.endsWith(".sextb.net")
                        if (isMediaStreamUrl(reqUrl) && isExternalMediaHost && playerActivated.get() && isResolved.compareAndSet(false, true)) {
                            Log.i(TAG, "SEXТB fallback: Detected playable stream via request interception: ${sanitizeLogUrl(reqUrl)}")

                            val originFromReq = request.requestHeaders?.entries
                                ?.firstOrNull { it.key.equals("Origin", ignoreCase = true) }?.value
                            val fallbackHost = StbturboExtractor.extractHost(reqUrl).ifBlank { "stbturbo.xyz" }
                            val effectiveReferer = refererFromReq?.takeIf { it.isNotBlank() } ?: "https://$fallbackHost/"
                            val effectiveOrigin = originFromReq?.takeIf { it.isNotBlank() } ?: try {
                                val u = java.net.URI(effectiveReferer)
                                "${u.scheme}://${u.host}"
                            } catch (_: Exception) {
                                "https://$fallbackHost"
                            }

                            val reqHeaders = mutableMapOf(
                                "User-Agent" to SextbResolver.DEFAULT_UA,
                                "Referer" to effectiveReferer,
                                "Origin" to effectiveOrigin
                            )

                            val isHls = reqUrl.contains(".m3u8", ignoreCase = true) ||
                                reqUrl.contains("playlist.txt", ignoreCase = true) ||
                                reqUrl.contains("/index.txt", ignoreCase = true)
                            val source = VideoSource(
                                url = reqUrl,
                                mimeType = if (isHls) "application/x-mpegURL" else "video/mp4",
                                quality = "Auto",
                                isHls = isHls,
                                headers = reqHeaders,
                                sourceName = "SEXTB Stream"
                            )

                            Handler(Looper.getMainLooper()).post {
                                cleanupWebView()
                                if (continuation.isActive) {
                                    continuation.resume(source)
                                }
                            }
                        }

                        // 2. Iframe player embed URL interception (gated on user/button activation to avoid capturing page trailers)
                        if (SextbResolver.isEmbedPlayerUrl(reqUrl) && playerActivated.get() && !isResolved.get()) {
                            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                                val streams = SextbResolver.resolveIframeEmbed(reqUrl, targetUrl)
                                if (streams.isNotEmpty() && isResolved.compareAndSet(false, true)) {
                                    Handler(Looper.getMainLooper()).post {
                                        cleanupWebView()
                                        if (continuation.isActive) {
                                            continuation.resume(streams.first())
                                        }
                                    }
                                }
                            }
                        }

                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onReceivedSslError(
                        view: WebView?,
                        handler: SslErrorHandler?,
                        error: SslError?
                    ) {
                        Log.w(TAG, "SEXТB fallback: Cancelling invalid SSL certificate in fallback WebView")
                        handler?.cancel()
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (isResolved.get()) return

                        val jsExtract = """
                            (function() {
                                try {
                                    var origFetch = window.fetch;
                                    if (origFetch) {
                                        window.fetch = function() {
                                            return origFetch.apply(this, arguments).then(function(res) {
                                                try {
                                                    var cln = res.clone();
                                                    cln.text().then(function(txt) {
                                                        if (window.SextbBridge) {
                                                            var matches = txt.match(/https?:\/\/[^\s"'<>\\]+/g);
                                                            if (matches) {
                                                                for (var i = 0; i < matches.length; i++) {
                                                                    var m = matches[i].replace(/\\\//g, '/');
                                                                    if (!/(^|\.)sextb\.net$/i.test(location.hostname) && (m.indexOf('.m3u8') !== -1 || m.indexOf('playlist.txt') !== -1 || m.indexOf('.mp4') !== -1)) {
                                                                        window.SextbBridge.onMediaFound(m);
                                                                    } else if (m.indexOf('stbturbo') !== -1 || m.indexOf('streamtb') !== -1 || m.indexOf('streamtape') !== -1 || m.indexOf('f4scdn') !== -1 || m.indexOf('f4splay') !== -1 || m.indexOf('f4stream') !== -1 || m.indexOf('hglink') !== -1 || m.indexOf('ryderjet') !== -1 || m.indexOf('playmogo') !== -1 || m.indexOf('audinifer') !== -1 || m.indexOf('flaswish') !== -1 || m.indexOf('vidhide') !== -1 || m.indexOf('streamhg') !== -1 || m.indexOf('streamwish') !== -1 || m.indexOf('wishembed') !== -1) {
                                                                        window.SextbBridge.onIframeFound(m);
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }).catch(function(){});
                                                } catch(e) {}
                                                return res;
                                            });
                                        };
                                    }
                                } catch(e) {}

                                try {
                                    var origOpen = XMLHttpRequest.prototype.open;
                                    var origSend = XMLHttpRequest.prototype.send;
                                    XMLHttpRequest.prototype.open = function(method, url) {
                                        this._url = url;
                                        return origOpen.apply(this, arguments);
                                    };
                                    XMLHttpRequest.prototype.send = function(data) {
                                        this.addEventListener('load', function() {
                                            try {
                                                if (this.responseText && window.SextbBridge) {
                                                    var matches = this.responseText.match(/https?:\/\/[^\s"'<>\\]+/g);
                                                    if (matches) {
                                                        for (var i = 0; i < matches.length; i++) {
                                                            var m = matches[i].replace(/\\\//g, '/');
                                                            if (!/(^|\.)sextb\.net$/i.test(location.hostname) && (m.indexOf('.m3u8') !== -1 || m.indexOf('playlist.txt') !== -1 || m.indexOf('.mp4') !== -1)) {
                                                                window.SextbBridge.onMediaFound(m);
                                                            } else if (m.indexOf('stbturbo') !== -1 || m.indexOf('streamtb') !== -1 || m.indexOf('streamtape') !== -1 || m.indexOf('f4scdn') !== -1 || m.indexOf('f4splay') !== -1 || m.indexOf('f4stream') !== -1 || m.indexOf('hglink') !== -1 || m.indexOf('ryderjet') !== -1 || m.indexOf('playmogo') !== -1 || m.indexOf('audinifer') !== -1 || m.indexOf('flaswish') !== -1 || m.indexOf('vidhide') !== -1 || m.indexOf('streamhg') !== -1 || m.indexOf('streamwish') !== -1 || m.indexOf('wishembed') !== -1) {
                                                                window.SextbBridge.onIframeFound(m);
                                                            }
                                                        }
                                                    }
                                                }
                                            } catch(e) {}
                                        });
                                        return origSend.apply(this, arguments);
                                    };
                                } catch(e) {}

                                var playerButtonActivated = false;
                                function scan() {
                                    try {
                                        var isSextbWatchPage = /(^|\.)sextb\.net$/i.test(location.hostname);
                                        // The Sextb detail page's own player area is a preview. Only inspect
                                        // direct media after a server button was activated or on an embed host.
                                        if (!isSextbWatchPage) {
                                            var vp = document.querySelector('#video_player') || document.querySelector('[data-hash]') || document.querySelector('.player-wrapper');
                                            if (vp) {
                                                var hash = vp.getAttribute('data-hash') || vp.getAttribute('data-src');
                                                if (hash && hash.length > 5) {
                                                    window.SextbBridge.onMediaFound(hash);
                                                    return true;
                                                }
                                            }
                                            var v = document.querySelector('video');
                                            if (v) {
                                                if (v.src && v.src.indexOf('http') === 0) {
                                                    window.SextbBridge.onMediaFound(v.src);
                                                    return true;
                                                }
                                                if (v.currentSrc && v.currentSrc.indexOf('http') === 0) {
                                                    window.SextbBridge.onMediaFound(v.currentSrc);
                                                    return true;
                                                }
                                            }
                                        }
                                        if (isSextbWatchPage && !playerButtonActivated) return false;
                                        var ifrs = document.querySelectorAll('iframe');
                                        for (var j = 0; j < ifrs.length; j++) {
                                            var src = ifrs[j].src || ifrs[j].getAttribute('data-src') || '';
                                            if (src && src.indexOf('http') === 0 && !src.includes('google') && !src.includes('ads') && !src.includes('analytics')) {
                                                window.SextbBridge.onIframeFound(src);
                                                return true;
                                            }
                                        }
                                    } catch(e) {}
                                    return false;
                                }

                                if (!scan()) {
                                    var rawBtns = document.querySelectorAll('.episode-list .btn-player, .btn-player');
                                    var validBtns = [];
                                    for (var b = 0; b < rawBtns.length; b++) {
                                        var btn = rawBtns[b];
                                        var did = btn.getAttribute('data-id') || '';
                                        var txt = (btn.innerText || '').toLowerCase();
                                        if (did && parseInt(did, 10) > 0 && txt.indexOf('vip') === -1 && txt.indexOf('trailer') === -1 && txt.indexOf('preview') === -1 && txt.indexOf('sample') === -1) {
                                            validBtns.push(btn);
                                        }
                                    }
                                    var btnRank = function(label) {
                                        var s = (label || '').toLowerCase();
                                        var has = function(tok) { return new RegExp('(?:^|[^a-z])' + tok + '(?:$|[^a-z])', 'i').test(s); };
                                        if (has('st') || has('stb') || has('streamtape') || has('streamtb')) return 0;
                                        if (has('sw') || has('streamwish') || has('wish')) return 1;
                                        if (has('dd') || has('dood')) return 2;
                                        if (has('fl') || has('flaswish') || has('filelions')) return 3;
                                        if (has('f4')) return 4;
                                        return 5;
                                    };
                                    validBtns.sort(function(a, b) {
                                        return btnRank(a.innerText || a.getAttribute('title') || '') - btnRank(b.innerText || b.getAttribute('title') || '');
                                    });
                                    var btnIdx = 0;
                                    if (validBtns.length > 0) {
                                        try {
                                            playerButtonActivated = true;
                                            if (window.SextbBridge) window.SextbBridge.onPlayerActivated();
                                            validBtns[0].click();
                                            btnIdx = 1;
                                        } catch(e) {}
                                    }
                                    var attempts = 0;
                                    var timer = setInterval(function() {
                                        attempts++;
                                        if (scan() || attempts > 35) {
                                            clearInterval(timer);
                                            return;
                                        }
                                        if (attempts % 8 === 0 && btnIdx < validBtns.length) {
                                            try {
                                                playerButtonActivated = true;
                                                if (window.SextbBridge) window.SextbBridge.onPlayerActivated();
                                                validBtns[btnIdx++].click();
                                            } catch(e) {}
                                        }
                                    }, 250);
                                }
                            })();
                        """.trimIndent()

                        view?.evaluateJavascript(jsExtract, null)
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        errorCode: Int,
                        description: String?,
                        failingUrl: String?
                    ) {
                        Log.w(TAG, "SEXТB fallback: WebView error ($errorCode): $description")
                    }
                }

                loadUrl(targetUrl)
            }
        } catch (e: Exception) {
            Log.e(TAG, "SEXТB fallback: Failed to initialize fallback WebView: ${e.message}")
            cleanupWebView()
            if (continuation.isActive) {
                continuation.resume(null)
            }
        }

        continuation.invokeOnCancellation {
            Handler(Looper.getMainLooper()).post {
                Log.d(TAG, "SEXТB fallback: Cancellation requested; cleaning up WebView")
                cleanupWebView()
            }
        }
    }

    private fun isMediaStreamUrl(url: String): Boolean {
        if (!url.startsWith("http")) return false
        val lower = url.lowercase()
        return lower.contains(".m3u8") ||
               lower.contains("playlist.txt") ||
               lower.contains("/index.txt") ||
               (lower.contains(".mp4") && !lower.contains("preview") && !lower.contains("thumb")) ||
               lower.contains("master.m3u8") ||
               lower.contains("index.m3u8")
    }

    private fun sanitizeLogUrl(url: String): String {
        return try {
            val uri = java.net.URI(url)
            "${uri.scheme}://${uri.host}${uri.path}"
        } catch (_: Exception) {
            url.substringBefore("?")
        }
    }

    /**
     * Scrapes video items from a catalog page inside a headless WebView if direct HTTP is blocked.
     */
    suspend fun scrapeCatalog(
        context: Context,
        targetUrl: String,
        timeoutMs: Long = 8000L
    ): List<VideoItem> = withContext(Dispatchers.Main) {
        Log.i(TAG, "SEXТB fallback: Initiating headless catalog scraper for $targetUrl")
        try {
            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<List<VideoItem>> { continuation ->
                    var webView: WebView? = null
                    val isDone = AtomicBoolean(false)

                    fun cleanup() {
                        try {
                            webView?.let { wv ->
                                wv.stopLoading()
                                wv.webViewClient = object : WebViewClient() {}
                                wv.loadUrl("about:blank")
                                wv.destroy()
                            }
                        } catch (_: Exception) {
                        } finally {
                            webView = null
                        }
                    }

                    continuation.invokeOnCancellation {
                        Handler(Looper.getMainLooper()).post { cleanup() }
                    }

                    try {
                        webView = WebView(context.applicationContext).apply {
                            setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                blockNetworkImage = true
                                userAgentString = SextbResolver.DEFAULT_UA
                                cacheMode = WebSettings.LOAD_DEFAULT
                            }

                            webViewClient = object : WebViewClient() {
                                override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                                    Log.w(TAG, "SEXТB catalog WebView renderer process gone, cleaning up")
                                    if (isDone.compareAndSet(false, true)) {
                                        Handler(Looper.getMainLooper()).post {
                                            cleanup()
                                            if (continuation.isActive) continuation.resume(emptyList())
                                        }
                                    }
                                    return true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    // Give DOM 1.2s to render dynamic video cards
                                    Handler(Looper.getMainLooper()).postDelayed({
                                        if (isDone.get()) return@postDelayed

                                        val js = """
                                            (function() {
                                                var items = [];
                                                var nodes = document.querySelectorAll('.tray-item, .video-item, .item, .thumb-block, a[href*="/video/"]');
                                                for (var i = 0; i < nodes.length && items.length < 30; i++) {
                                                    var el = nodes[i];
                                                    var a = el.querySelector('a:nth-of-type(1)') || el.querySelector('a[href*="/video/"]') || (el.tagName.toLowerCase() === 'a' ? el : null);
                                                    if (!a || !a.href) continue;
                                                    var titleEl = el.querySelector('.tray-item-title') || el.querySelector('.title, h2, h3, h4');
                                                    var title = titleEl ? titleEl.innerText.trim() : (a.getAttribute('title') || a.innerText.trim());
                                                    var img = el.querySelector('.tray-item-thumbnail') || el.querySelector('img');
                                                    var thumb = img ? (img.getAttribute('data-src') || img.getAttribute('src') || '') : '';
                                                    var durEl = el.querySelector('.tray-item-runtime, .duration, .time');
                                                    var dur = durEl ? durEl.innerText.trim() : '';
                                                    items.push({
                                                        href: a.href,
                                                        title: title,
                                                        thumb: thumb,
                                                        duration: dur
                                                    });
                                                }
                                                return JSON.stringify(items);
                                            })();
                                        """.trimIndent()

                                        view?.evaluateJavascript(js) { jsonStr ->
                                            if (isDone.compareAndSet(false, true)) {
                                                val videoItems = mutableListOf<VideoItem>()
                                                try {
                                                    val decoded = if (jsonStr.isNullOrBlank() || jsonStr == "null") {
                                                        "[]"
                                                    } else {
                                                        (org.json.JSONTokener(jsonStr).nextValue() as? String) ?: jsonStr
                                                    }
                                                    val arr = JSONArray(decoded)
                                                    for (i in 0 until arr.length()) {
                                                        val obj = arr.getJSONObject(i)
                                                        val href = obj.optString("href")
                                                        val title = obj.optString("title")
                                                        val thumb = obj.optString("thumb")
                                                        val dur = obj.optString("duration")
                                                        if (href.isNotBlank() && title.isNotBlank() &&
                                                            !SextbParser.isNonVideoPath(href) &&
                                                            !SextbParser.isAdOrPromoCard(title, href, hasThumbnail = thumb.isNotBlank())
                                                        ) {
                                                            val vidId = SextbParser.extractVideoIdFromUrl(href)
                                                            videoItems.add(
                                                                VideoItem(
                                                                    id = vidId,
                                                                    title = title,
                                                                    uploaderName = "SEXТB",
                                                                    uploaderUrl = href,
                                                                    thumbnailUrl = if (thumb.startsWith("http")) thumb else if (thumb.startsWith("//")) "https:$thumb" else null,
                                                                    durationSeconds = com.example.model.parseDurationToSeconds(dur),
                                                                    providerId = "sextb"
                                                                )
                                                            )
                                                        }
                                                    }
                                                } catch (e: Exception) {
                                                    Log.w(TAG, "Failed parsing WebView catalog json: ${e.message}")
                                                }

                                                cleanup()
                                                if (continuation.isActive) {
                                                    continuation.resume(videoItems)
                                                }
                                            }
                                        }
                                    }, 1200L)
                                }

                                override fun onReceivedSslError(
                                    view: WebView?,
                                    handler: SslErrorHandler?,
                                    error: SslError?
                                ) {
                                    handler?.cancel()
                                }

                                override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                                    Log.w(TAG, "Catalog scraper WebView error ($errorCode): $description")
                                }
                            }

                            loadUrl(targetUrl)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed initializing catalog WebView: ${e.message}")
                        cleanup()
                        if (continuation.isActive) continuation.resume(emptyList())
                    }

                    continuation.invokeOnCancellation {
                        Handler(Looper.getMainLooper()).post { cleanup() }
                    }
                }
            } ?: emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "Catalog WebView scraper timed out: ${e.message}")
            emptyList()
        }
    }
}
