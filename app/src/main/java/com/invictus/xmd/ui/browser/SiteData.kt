package com.invictus.xmd.ui.browser

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Cookies and storage of the site open in one tab: how much there is, and deleting it (lock popup).
 * Everything here must run on the main thread.
 */
class SiteData(
    private val webView: WebView,
    private val cookies: CookieManager?,
    private val private: Boolean,
    private val url: String,
    private val host: String,
) {
    /** The tab's own storage: an incognito tab has a separate profile (none on old WebViews). */
    private val storage: WebStorage? = when {
        !private -> WebStorage.getInstance()
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) ->
            runCatching { WebViewCompat.getProfile(webView).webStorage }.getOrNull()
        else -> null
    }

    private fun cookiePairs(): List<String> =
        cookies?.getCookie(url).orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }

    /** Calls [onResult] with (bytes stored, cookie count), and again if database usage adds to it. */
    fun measure(onResult: (Long, Int) -> Unit) {
        val pairs = cookiePairs()
        val cookieBytes = pairs.sumOf { it.toByteArray().size.toLong() }
        webView.evaluateJavascript(LOCAL_STORAGE_SIZE) { value ->
            val base = cookieBytes + (value?.toDoubleOrNull()?.toLong() ?: 0L)
            onResult(base, pairs.size)
            val domain = host.removePrefix("www.")
            storage?.getOrigins { origins ->
                val used = origins?.values.orEmpty()
                    .filterIsInstance<WebStorage.Origin>()
                    .filter {
                        val originHost = android.net.Uri.parse(it.origin).host.orEmpty()
                        originHost == domain || originHost.endsWith(".$domain")
                    }
                    .sumOf { it.usage }
                if (used > 0) onResult(base + used, pairs.size)
            }
        }
    }

    /** Deletes this site's data, then calls [onDone]. */
    fun clear(onDone: () -> Unit) {
        // Clears what the open page itself can reach, including session storage.
        webView.evaluateJavascript(CLEAR_PAGE_STORAGE) {
            val target = storage
            if (target != null && WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                // Whole site (subdomains too): every cookie, all storage, cache and service workers.
                val started = runCatching {
                    WebStorageCompat.deleteBrowsingDataForSite(target, host, Runnable {
                        cookies?.flush()
                        onDone()
                    })
                }.isSuccess
                if (started) return@evaluateJavascript
            }
            expireCookies()
            val parsed = android.net.Uri.parse(url)
            target?.deleteOrigin("${parsed.scheme}://${parsed.encodedAuthority}")
            cookies?.flush()
            // The page-side deletes above are asynchronous; give them a moment before the reload.
            webView.postDelayed(onDone, 600)
        }
    }

    /** Older WebViews: cookies can only be removed by overwriting each with an expired one. */
    private fun expireCookies() {
        val jar = cookies ?: return
        val secure = if (url.startsWith("https")) "; Secure" else ""
        val labels = host.split('.')
        // The host itself and its parent domains, since a cookie may be set on any of them.
        val domains = listOf<String?>(null) + (0 until labels.size - 1).map { labels.drop(it).joinToString(".") }
        cookiePairs().map { it.substringBefore('=') }.forEach { name ->
            domains.forEach { domain ->
                val scope = if (domain == null) "" else "; Domain=$domain"
                jar.setCookie(url, "$name=; Max-Age=0; Path=/$scope$secure")
            }
        }
    }

    private companion object {
        const val LOCAL_STORAGE_SIZE =
            "(function(){var n=0;try{[localStorage,sessionStorage].forEach(function(s){" +
                "for(var i=0;i<s.length;i++){var k=s.key(i);n+=(k.length+s.getItem(k).length)*2}})}catch(e){}return n})()"

        const val CLEAR_PAGE_STORAGE =
            "(function(){try{localStorage.clear();sessionStorage.clear()}catch(e){}" +
                "try{indexedDB.databases().then(function(d){d.forEach(function(x){indexedDB.deleteDatabase(x.name)})})}catch(e){}" +
                "try{caches.keys().then(function(k){k.forEach(function(x){caches.delete(x)})})}catch(e){}" +
                "try{navigator.serviceWorker.getRegistrations().then(function(r){r.forEach(function(x){x.unregister()})})}catch(e){}})()"
    }
}
