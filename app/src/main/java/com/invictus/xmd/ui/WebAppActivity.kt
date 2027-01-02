package com.invictus.xmd.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.invictus.xmd.ui.theme.XmdTheme

/**
 * Bare, chrome-less WebView window launched from a pinned "Add to Home
 * screen" shortcut (see BrowserFragment.addCurrentPageAsApp()). No
 * toolbar/tabs/speed-dial -- just the page, so a pinned site reads as its
 * own standalone app rather than another XMD browser tab.
 *
 * Navigation within the WebView is completely unrestricted (any link,
 * any domain, keeps loading in this same window) -- this is a chrome-less
 * *window* onto the browser engine, not a scope-locked PWA. Non-http(s)
 * schemes (intent://, market://, upi://, etc.) are resolved to a real
 * Intent exactly like BrowserFragment's tabs do, so app hand-offs
 * (UPI, WhatsApp, Play Store...) behave the same as in a normal tab.
 *
 * Back press: goes back through in-page history first; once there's
 * nothing left to go back to, it closes the activity (confirmed with the
 * user -- no "drop to launcher" behavior here).
 */
class WebAppActivity : ComponentActivity() {

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
    }

    private var webViewRef: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun attachBaseContext(newBase: android.content.Context?) {
        // Before super: the override configuration must be applied ahead of the base context.
        com.invictus.xmd.utils.AppUiScale.attach(this, newBase)
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        com.invictus.xmd.ui.theme.AppTheme.applyTo(this)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val url = intent.getStringExtra(EXTRA_URL) ?: run { finish(); return }
        intent.getStringExtra(EXTRA_TITLE)?.let { title = it }

        onBackPressedDispatcher.addCallback(this) {
            val webView = webViewRef
            if (webView != null && webView.canGoBack()) {
                webView.goBack()
            } else {
                finish()
            }
        }

        setContent {
            XmdTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    WebAppScreen(
                        url = url,
                        onWebViewReady = { webViewRef = it },
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        webViewRef?.apply {
            stopLoading()
            destroy()
        }
        webViewRef = null
        super.onDestroy()
    }
}

@Composable
private fun WebAppScreen(
    url: String,
    onWebViewReady: (WebView) -> Unit,
) {
    AndroidView(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding(),
        factory = { context ->
            WebView(context).apply {
                // Without this the default is WRAP_CONTENT, where the page's viewport height is
                // not the screen's and full-height sites (Gemini) come up blank.
                layoutParams = android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                )
                configureAsStandaloneApp()
                webChromeClient = webAppChromeClient()
                webViewClient = webAppWebViewClient()
                loadUrl(url)
            }.also(onWebViewReady)
        },
    )
}

/** Mirrors BrowserFragment.configureWebView's core settings -- JS, DOM
 *  storage, zoom, tap-to-play media, cache/mixed-content -- for parity with a
 *  normal browser tab. Desktop-site emulation, tab lifecycle (LRU
 *  eviction, state save/restore) and the long-press link menu are
 *  tab-only concerns this single-page window doesn't need. */
@SuppressLint("SetJavaScriptEnabled")
private fun WebView.configureAsStandaloneApp() {
    settings.javaScriptEnabled = true
    // Same identity as a browser tab: some sites turn away the stock "; wv" WebView string.
    settings.userAgentString = com.invictus.xmd.ui.browser.BrowserFragment.mobileUserAgent(context)
    settings.domStorageEnabled = true
    settings.databaseEnabled = true
    settings.setSupportZoom(true)
    settings.builtInZoomControls = true
    settings.displayZoomControls = false
    // Media starts only on a real user tap -- no page-initiated autoplay.
    settings.mediaPlaybackRequiresUserGesture = true
    settings.cacheMode = WebSettings.LOAD_DEFAULT
    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

    CookieManager.getInstance().setAcceptCookie(true)
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
}

/** Errors go to the debug log, so a page that fails here can be diagnosed. */
private fun webAppChromeClient() = object : android.webkit.WebChromeClient() {
    override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
        if (m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
            com.invictus.xmd.domain.browser.WebDebugLog.add(
                "app JS ${m.message()} (${m.sourceId()}:${m.lineNumber()})", true,
            )
        }
        return false
    }
}

/** Same non-http(s) scheme hand-off as BrowserFragment's WebViewClient
 *  (see its shouldOverrideUrlLoading doc comment) -- everything else
 *  (including cross-domain http/https links) just keeps loading in this
 *  same WebView, per the "same chrome-less window" behavior confirmed
 *  for this feature. */
private fun webAppWebViewClient() = object : WebViewClient() {
    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: android.webkit.WebResourceRequest
    ): Boolean {
        val uri = request.url
        val scheme = uri.scheme?.lowercase()
        if (scheme == "http" || scheme == "https") return false

        try {
            val intent = if (scheme == "intent") {
                android.content.Intent.parseUri(uri.toString(), android.content.Intent.URI_INTENT_SCHEME)
            } else {
                android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
            }
            intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            intent.component = null
            intent.selector = null
            intent.flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK

            // Direct launch: resolveActivity() is filtered by Android 11+ package visibility.
            try {
                view.context.startActivity(intent)
            } catch (_: android.content.ActivityNotFoundException) {
                val fallbackUrl = intent.getStringExtra("browser_fallback_url")
                if (fallbackUrl != null) {
                    view.loadUrl(fallbackUrl)
                } else {
                    android.widget.Toast.makeText(
                        view.context,
                        com.invictus.xmd.R.string.external_app_not_found,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        } catch (e: Exception) {
            // Malformed intent URI, or the resolved app rejected the
            // launch -- nothing more we can do, same as the browser tab.
        }
        return true
    }
}
