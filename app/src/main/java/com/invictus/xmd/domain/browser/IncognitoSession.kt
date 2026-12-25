package com.invictus.xmd.domain.browser

import android.webkit.CookieManager
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * The throwaway WebView profile behind incognito tabs: its own cookies, site storage and cache, so a
 * private tab starts with nothing from normal browsing and leaves nothing behind.
 *
 * A profile that was loaded can't be deleted in the same process, so every session gets a new name,
 * [end] wipes its data right away and [purgeStale] deletes the empty shells on a later launch.
 * On WebViews without multi-profile support, private tabs simply run with cookies off.
 */
object IncognitoSession {

    private const val PREFIX = "incognito_"

    private var profileName: String? = null

    /** The session's cookie jar, or null when there is no isolated session. */
    @Volatile
    var cookies: CookieManager? = null
        private set

    /** True while an incognito tab is on screen (drives the address bar hint). */
    var onScreen by mutableStateOf(false)

    val supported: Boolean by lazy {
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)
    }

    /** Puts [webView] into the session. Must run before the WebView is used for anything else. */
    fun attach(webView: WebView) {
        if (!supported) return
        runCatching {
            val name = profileName ?: (PREFIX + System.currentTimeMillis())
            val profile = ProfileStore.getInstance().getOrCreateProfile(name)
            WebViewCompat.setProfile(webView, name)
            profileName = name
            cookies = profile.cookieManager.apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(webView, true)
            }
        }
    }

    /** Last incognito tab closed: forget everything. Safe to call when there is no session. */
    fun end() {
        val name = profileName ?: return
        profileName = null
        cookies = null
        runCatching {
            val profile = ProfileStore.getInstance().getProfile(name) ?: return
            profile.cookieManager.removeAllCookies(null)
            profile.webStorage.deleteAllData()
            profile.geolocationPermissions.clearAll()
        }
    }

    fun purgeStale() {
        if (!supported) return
        runCatching {
            val store = ProfileStore.getInstance()
            store.allProfileNames
                .filter { it.startsWith(PREFIX) && it != profileName }
                .forEach { runCatching { store.deleteProfile(it) } }
        }
    }
}
