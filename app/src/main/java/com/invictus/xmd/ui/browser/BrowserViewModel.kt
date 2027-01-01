package com.invictus.xmd.ui.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.invictus.xmd.domain.browser.MediaSniffer
import com.invictus.xmd.network.PrivateDns
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.repository.HistoryRepository

/**
 * Phase 5 (Browser) migration, step 1: pure state/logic extracted out of
 * BrowserFragment, no UI change yet -- see COMPOSE_MIGRATION.md.
 *
 * Owns tab *metadata* (this survives BrowserFragment's view being
 * recreated, e.g. a config change) and the DNS-over-HTTPS client used by
 * the Browser's Private DNS setting. Deliberately does NOT own the actual
 * WebView instances or their saveState() bundles -- those are
 * Context-bound/View-lifecycle-bound and stay in BrowserFragment's own
 * tabId->WebView pool (see webViews/webViewStates + the "WebView pool"
 * section there). A tab surviving here with no live WebView behind it is
 * exactly the same "cold tab" path activateTab()/ensureWebView() already
 * handle for LRU-evicted tabs, so this doesn't need any new handling on
 * the Fragment side.
 */
class BrowserViewModel : ViewModel() {

    /**
     * One open tab's metadata. Same shape as the old BrowserFragment-local
     * BrowserTab data class, minus [webView]/[webViewState] (see class doc
     * above for why those stayed behind in the Fragment).
     */
    data class BrowserTabState(
        val id: Long,
        var url: String? = null,
        var title: String = "New tab",
        var isLoading: Boolean = false,
        var progress: Int = 0,
        // Chrome-style per-tab "Desktop site" toggle -- swaps the WebView's
        // user agent + viewport handling and reloads. Lives on the tab (not
        // globally) since real browsers scope this to the page you're on.
        var isDesktopMode: Boolean = false,
        // Private/incognito tab: no HistoryRepository writes, and its own
        // isolated cookie jar torn down when the tab closes instead of the
        // shared persistent one.
        val isPrivate: Boolean = false,
        // Streams MediaSniffer has found on this tab's current page, keyed
        // by URL to dedupe -- insertion-ordered so the sheet lists them in
        // discovery order. Cleared on every navigation (onPageStarted).
        // shouldInterceptRequest can fire concurrently from more than one
        // WebView background thread for parallel sub-resource loads, so
        // this needs to be a synchronized map, not a plain LinkedHashMap.
        val sniffedMedia: MutableMap<String, MediaSniffer.Sniffed> =
            java.util.Collections.synchronizedMap(LinkedHashMap()),
        // Keys ([MediaSniffer.normalizedKey]) of candidates already sent to verification on this page, so each
        // one is probed once. [sniffEpoch] bumps on every navigation: a probe that finishes after the page
        // changed must not add its result to the new page's list.
        val sniffSeen: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet(),
        @Volatile var sniffEpoch: Int = 0,
        // Candidates currently being verified; drives the FAB's "checking" spinner.
        val sniffPending: java.util.concurrent.atomic.AtomicInteger = java.util.concurrent.atomic.AtomicInteger(0),
        var openedBy: Long? = null,
        var openedByUrl: String? = null,
        // Chrome-style parent: the tab this one was opened from via a link,
        // long-press or pop-up. Back with no page history closes this tab
        // and returns to the parent. Separate from openedBy (ad-popup logic).
        var parentTabId: Long? = null,
        // Speed-dial tile this tab was just opened from (id + when). While set,
        // onPageFinished checks whether the tile's site redirected to a new
        // domain and re-points the tile. Cleared on any other navigation.
        var pendingShortcutId: String? = null,
        var pendingShortcutAtMs: Long = 0L,
    )

    val tabs = mutableListOf(BrowserTabState(id = 0L))
    var currentTabIndex = 0
    var nextTabId = 1L

    /** Resolves [url]'s host in the background as navigation starts, when Private DNS is on. */
    fun prefetchDns(url: String) {
        val host = runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: return
        PrivateDns.prefetch(host)
    }
}
