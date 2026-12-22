// SPDX-License-Identifier: GPL-3.0-or-later
// Derived from Prism by Yigder (https://github.com/Yigder/Prism) at 38b926d082, GPL-3.0:
//   app/src/main/java/com/prism/music/ui/screens/LoginScreen.kt (LoginScreen: WebView setup, cookie polling, ServiceLogin URL)
// Adapted for Wave (DEC-RAES-015/017): gated by youTubeMusicLogin (BuildConfig.YTM_PILOT, currently enabled in
// release too; pending Felipe's distribution decision); no cookie paste, no account adding in this screen. Google's
// own page takes the password; the app only keeps the resulting session, encrypted, and then drops the WebView's
// copy. After sign-in, InnerTube reads the account profile (account_menu) with that session. Nothing here is logged.
package com.wave.music

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val LOGIN_URL = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com%2F&service=youtube&passive=true"

/** Removes every WebView cookie and web storage entry, so the session survives only in the encrypted store. */
internal fun clearWebSession() {
    val cm = CookieManager.getInstance()
    cm.removeAllCookies { cm.flush() }
    WebStorage.getInstance().deleteAllData()
}

private val LOGIN_DOCUMENT_HOSTS = setOf(
    "accounts.google.com", "accounts.youtube.com", "music.youtube.com", "www.youtube.com", "youtube.com",
    // Static Google hosts that can serve login sub-documents (frames).
    "ssl.gstatic.com", "www.gstatic.com"
)

// Regional sign-in redirects, e.g. accounts.google.de, accounts.google.com.br, accounts.google.co.uk.
private val ACCOUNTS_CCTLD = Regex("^accounts\\.google\\.(?:com?\\.)?[a-z]{2}$")

// The captcha challenge the sign-in page may embed lives under these paths only.
private val RECAPTCHA_HOSTS = setOf("www.google.com", "www.recaptcha.net")

/**
 * True when a document (top-level page or frame) may load inside the login WebView: HTTPS only, and only the hosts the
 * sign-in flow needs. Anything else, including other google.com / youtube.com subdomains with user content, is refused.
 */
internal fun isAllowedLoginUrl(url: String): Boolean {
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
    if (uri.scheme?.lowercase() != "https" || uri.userInfo != null) return false
    val host = uri.host?.lowercase() ?: return false
    if (host in LOGIN_DOCUMENT_HOSTS || ACCOUNTS_CCTLD.matches(host)) return true
    return host in RECAPTCHA_HOSTS && uri.path.orEmpty().startsWith("/recaptcha/")
}

private fun blockedResponse() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), "".byteInputStream())

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun YouTubeMusicLogin(session: YouTubeMusicSession, back: () -> Unit) {
    var progress by remember { mutableFloatStateOf(0f) }
    var finishing by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, webView) {
        val view = webView
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> view?.let { it.resumeTimers(); it.onResume() }
                Lifecycle.Event.ON_PAUSE -> view?.let { it.onPause(); it.pauseTimers() }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // Signed in once the YouTube Music session cookie exists, whatever page the WebView is on.
    fun check() {
        if (finishing || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val cm = CookieManager.getInstance()
        val cookie = cm.getCookie("https://music.youtube.com") ?: cm.getCookie("https://www.youtube.com")
        if (session.signIn(cookie)) {
            finishing = true
            clearWebSession()
        }
    }

    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive && !finishing) {
                check()
                delay(500)
            }
            if (finishing) back()
        }
    }

    Column(Modifier.fillMaxSize()) {
        ContentTopBar(stringResource(R.string.ytm_login_title), Neutral, back)
        if (finishing) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.ytm_login_finishing), style = MaterialTheme.typography.titleMedium, color = Neutral.ink)
            }
            return@Column
        }
        if (progress < 1f) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth(), color = Neutral.ink, trackColor = Neutral.container)
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            onRelease = { view ->
                webView = null
                view.stopLoading()
                view.clearCache(true)
                view.clearHistory()
                clearWebSession()
                view.resumeTimers()
                view.destroy()
            },
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    // Google blocks sign-in from user agents flagged as embedded web views.
                    settings.userAgentString = settings.userAgentString.replace("; wv", "")
                    CookieManager.getInstance().setAcceptCookie(true)
                    // Third-party cookies stay on: accounts.google.com sets the youtube.com session cookies through
                    // cross-site frames (accounts.youtube.com SetSID). The document allowlist below bounds that exposure.
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress / 100f }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            check()
                            if (finishing) return true
                            // Only HTTPS navigations to the sign-in hosts; anything else falls back to Music.
                            if (!isAllowedLoginUrl(request.url.toString())) {
                                if (request.isForMainFrame) view.loadUrl("https://music.youtube.com/")
                                return true
                            }
                            return false
                        }

                        // Frames never reach shouldOverrideUrlLoading, so refuse non-allowlisted documents here too.
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            val scheme = request.url.scheme?.lowercase()
                            if (scheme != "https" && scheme != "http") return null
                            val isDocument = request.isForMainFrame ||
                                request.requestHeaders.entries.any { (k, v) -> k.equals("Accept", true) && v.contains("text/html") }
                            return if (isDocument && !isAllowedLoginUrl(request.url.toString())) blockedResponse() else null
                        }

                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { check() }

                        override fun onPageFinished(view: WebView, url: String) {
                            check()
                            if (finishing) return
                            // Signed in but left on another YouTube or Google page: hop to Music so its cookies get set.
                            val host = android.net.Uri.parse(url).host.orEmpty().lowercase()
                            val cm = CookieManager.getInstance()
                            val strayYouTube = (host == "youtube.com" || host.endsWith(".youtube.com")) && host != "music.youtube.com" &&
                                cm.getCookie("https://www.youtube.com")?.contains("SID=") == true
                            val strayGoogle = (host == "myaccount.google.com" || host == "www.google.com") &&
                                cm.getCookie("https://accounts.google.com")?.contains("SID=") == true
                            if (strayYouTube || strayGoogle) view.loadUrl("https://music.youtube.com/")
                        }
                    }
                    loadUrl(LOGIN_URL)
                }.also { webView = it }
            }
        )
    }
}
