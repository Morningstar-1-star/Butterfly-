package app.oriel.ui.screens

import android.annotation.SuppressLint
import android.net.Uri
import android.net.http.SslError
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.annotation.VisibleForTesting
import androidx.compose.ui.viewinterop.AndroidView
import app.oriel.ui.components.ActivityIndicator
import app.oriel.ui.components.OrielIcons
import app.oriel.ui.components.MessageState
import androidx.activity.compose.BackHandler
import androidx.core.net.toUri
import app.oriel.data.AccountManager
import app.oriel.ui.LocalAppState
import app.oriel.ui.components.FloatingTopBar
import app.oriel.ui.glass.LocalAppBackdrop
import app.oriel.ui.components.topBarContentPadding
import app.oriel.ui.navigation.LoginRoute
import app.oriel.ui.navigation.isAt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Google's own sign-in page in a WebView. When it lands back on YouTube
 * signed in, the session cookie and the account's DATASYNC_ID are kept in
 * app-private storage and the page closes. Oriel never sees the password.
 *
 * The WebView starts with no cookies, so each sign-in is one account's alone: one already
 * signed in here is signed in again, another is added ([AccountManager.signIn]). [reauth] is the
 * profile whose sign-in expired, when that's what this is for.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(reauth: String? = null) {
    val app = LocalAppState.current
    var loading by remember { mutableStateOf(true) }
    var finishing by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var failed by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    // System back walks the sign-in pages back first, as the bar's chevron does.
    BackHandler(enabled = canGoBack && !finishing) { webView?.goBack() }
    // Once the cookie is in, the sign-in is finishing on its own: leaving now would only confuse it.
    BackHandler(enabled = finishing) {}

    // Google's pages show the account's email and the password field: keep them out of
    // screenshots, screen recordings and the recents thumbnail while this screen is up.
    val context = LocalView.current.context
    val window = remember(context) {
        generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()?.window
    }
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    DisposableEffect(Unit) {
        onDispose {
            // Nothing from the sign-in pages outlives them: the session lives in the app's own
            // storage, not in the WebView's cookies, local storage or cache.
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().apply { removeAllCookies(null); flush() }
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        key(generation) {
            AndroidView(
                modifier = Modifier.fillMaxSize().padding(top = topBarContentPadding()),
                onRelease = { it.clearHistory(); it.clearCache(true); it.clearFormData(); it.destroy() },
                factory = { context ->
                    CookieManager.getInstance().removeAllCookies(null)
                    WebView(context).apply {
                        webView = this
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowContentAccess = false
                        settings.allowFileAccess = false
                        @Suppress("DEPRECATION")
                        settings.allowFileAccessFromFileURLs = false
                        @Suppress("DEPRECATION")
                        settings.allowUniversalAccessFromFileURLs = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.safeBrowsingEnabled = true
                        settings.setGeolocationEnabled(false)
                        // window.open loads in this WebView, through the same host check, never a new one.
                        settings.setSupportMultipleWindows(false)
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        // An overlay from another app mustn't be able to steer taps on the sign-in page.
                        filterTouchesWhenObscured = true
                        // Google refuses sign-in in WebViews it recognises; "; wv" is the marker it looks for.
                        settings.userAgentString = settings.userAgentString.replace("; wv", "")
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            // Only Google's sign-in and YouTube load here; any other link opens in the browser.
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                when (loginNavigation(request.url, request.isForMainFrame)) {
                                    LoginNavigation.LOAD -> false
                                    LoginNavigation.EXTERNAL -> { app.openExternally(request.url.toString()); true }
                                    LoginNavigation.BLOCK -> true
                                }

                            // A certificate that doesn't check out is never clicked through: the page fails.
                            @SuppressLint("WebViewClientOnReceivedSslError")
                            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                                handler.cancel()
                                failed = true
                                loading = false
                            }

                            // Unhandled, a renderer that dies takes the app with it. Its WebView is finished: Try again makes another.
                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                webView = null
                                canGoBack = false; failed = true; loading = false
                                return true
                            }

                            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                                loading = true
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                                // Only the page itself failing counts, not one of its images or scripts.
                                if (request.isForMainFrame) { failed = true; loading = false }
                            }

                            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                                canGoBack = view.canGoBack()
                            }

                            override fun onPageFinished(view: WebView, url: String) {
                                loading = false
                                canGoBack = view.canGoBack()
                                val page = url.toUri()
                                if (finishing || page.scheme != "https" || page.host !in YOUTUBE_PAGES) return
                                val cookie = CookieManager.getInstance().getCookie("https://www.youtube.com") ?: return
                                if ("SAPISID" !in cookie) return
                                finishing = true
                                view.evaluateJavascript("(function(){try{return ytcfg.get('DATASYNC_ID')}catch(e){return null}})()") { raw ->
                                    val dataSyncId = raw?.trim('"')?.takeUnless { it == "null" || it.isBlank() }
                                    // In the app's scope, not this screen's: it must finish (or fail) as a whole, whatever the screen does.
                                    app.graph.scope.launch(Dispatchers.Main.immediate) {
                                        val before = app.graph.account.active.value.id
                                        val result = try {
                                            app.graph.account.signIn(cookie, dataSyncId, reauth)
                                        } finally {
                                            CookieManager.getInstance().removeAllCookies(null)
                                        }
                                        val done = when (result) {
                                            AccountManager.SignInResult.ADDED, AccountManager.SignInResult.SIGNED_IN_AGAIN -> "Signed in"
                                            // Signed in to another account than the one that expired: that one's in use now.
                                            AccountManager.SignInResult.SWITCHED_TO_EXISTING -> "Signed in to another account on this device"
                                            AccountManager.SignInResult.TOO_MANY -> "Remove an account before adding another"
                                            AccountManager.SignInResult.FAILED -> null
                                        }
                                        if (done != null) {
                                            app.notice(done)
                                            // Another profile is in use now: back to the tab's first page, as a switch from Accounts goes.
                                            if (app.graph.account.active.value.id != before) app.backToTabRoot()
                                            else if (app.nav.currentBackStackEntry?.destination?.isAt(LoginRoute::class) == true) app.back()
                                        } else {
                                            finishing = false
                                            app.notice("Sign-in didn't complete. Try again.")
                                        }
                                    }
                                }
                            }
                        }
                        loadUrl(AccountManager.LOGIN_URL)
                    }
                },
            )
        }
        if (failed) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(top = topBarContentPadding()), contentAlignment = Alignment.Center) {
                MessageState(
                    "Couldn't reach Google's sign-in page. Check your connection and try again.",
                    icon = OrielIcons.Offline, action = "Try again",
                    onAction = { failed = false; loading = true; webView?.reload() ?: run { generation++ } },
                )
            }
        } else if (loading || finishing) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                ActivityIndicator(size = 28.dp)
                if (finishing) Text("Signing in…", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
            }
        }
        // A WebView can't be sampled as glass; the bar falls back to its frosted fill.
        CompositionLocalProvider(LocalAppBackdrop provides null) {
            FloatingTopBar(
                onBack = {
                    when {
                        finishing -> {}
                        webView?.canGoBack() == true -> webView?.goBack()
                        else -> app.back()
                    }
                },
                title = "Sign in",
                showTitle = true,
            )
        }
    }
}

@VisibleForTesting
internal enum class LoginNavigation { LOAD, EXTERNAL, BLOCK }

/**
 * Where a navigation inside the sign-in WebView goes: Google's sign-in and YouTube load there;
 * another web page the person opens goes to the browser; anything else (intent:, javascript:,
 * data:, file:, plain http, or a frame inside the page heading off-site) is dropped, so a page
 * can't launch other apps or the browser on its own.
 */
@VisibleForTesting
internal fun loginNavigation(url: Uri, isMainFrame: Boolean): LoginNavigation = when {
    url.scheme == "https" && isSignInHost(url.host) -> LoginNavigation.LOAD
    isMainFrame && (url.scheme == "https" || url.scheme == "http") && !url.host.isNullOrEmpty() -> LoginNavigation.EXTERNAL
    else -> LoginNavigation.BLOCK
}

/** Where sign-in has landed back on YouTube, signed in. */
private val YOUTUBE_PAGES = setOf("www.youtube.com", "m.youtube.com", "youtube.com")

/** google.com and Google's country domains (google.co.th, google.com.au, google.de), and their subdomains. */
private val GOOGLE_HOST = Regex("""(?:[a-z0-9-]+\.)*google\.(?:com|co\.[a-z]{2}|com\.[a-z]{2}|[a-z]{2,3})""")

/**
 * Google's sign-in, YouTube, and the hops between: Google sets the session on each of its domains
 * on the way back (accounts.google.co.th, accounts.youtube.com), and then YouTube, on whichever
 * host it redirects to. Any of these sent to the browser left the sign-in unable to finish.
 */
private fun isSignInHost(host: String?): Boolean {
    val h = host?.lowercase() ?: return false
    return GOOGLE_HOST.matches(h) || h == "youtube.com" || h.endsWith(".youtube.com")
}
