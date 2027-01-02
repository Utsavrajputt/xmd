@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.browser

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import com.invictus.xmd.domain.browser.IncognitoSession
import com.invictus.xmd.service.IncognitoNotification
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.invictus.xmd.R
import com.invictus.xmd.ui.browser.BrowserViewModel.BrowserTabState as BrowserTab
import com.invictus.xmd.domain.browser.BackgroundPlaybackScript
import com.invictus.xmd.domain.browser.CommentGifScript
import com.invictus.xmd.ui.theme.resolveCurrentXmdColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import com.invictus.xmd.database.entities.Bookmark
import com.invictus.xmd.database.entities.Shortcut
import com.invictus.xmd.domain.browser.AdBlocker
import com.invictus.xmd.domain.browser.MediaSniffer
import com.invictus.xmd.domain.download.DownloadEngine
import com.invictus.xmd.network.PrivateDns
import com.invictus.xmd.network.SuggestApi
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.repository.BookmarkRepository
import com.invictus.xmd.repository.HistoryRepository
import com.invictus.xmd.repository.ShortcutRepository
import com.invictus.xmd.ui.MainActivity
import com.invictus.xmd.ui.bookmarks.AddBookmarkDialog
import com.invictus.xmd.ui.shortcuts.ShortcutsScreen
import com.invictus.xmd.ui.shortcuts.ShortcutsViewModel
import com.invictus.xmd.utils.LinkParser

/**
 * Mini in-app browser: address bar + WebView pool, with a Chrome-style
 * speed-dial grid shown in place of the WebView on "new tab" (i.e.
 * whenever there's no URL loaded). Typing in the address bar shows
 * generic Google suggest results (see SuggestApi) -- no site list is
 * bundled with this app. Auto-detects fuckingfast/fitgirl links on the
 * current page and surfaces a FAB to send them to the Home download
 * queue; also intercepts any file download the page itself triggers
 * (WebView's native download signal) behind a confirm dialog.
 *
 * Each open tab owns its own WebView instance (up to [MAX_LIVE_WEBVIEWS]
 * kept alive at once, LRU-recycled beyond that -- see the "Tab pool"
 * section) instead of one WebView being re-pointed at different tabs.
 * That means switching tabs is a plain view swap (crossfaded) with no
 * reload and no restoreState() round-trip for whichever tabs are still
 * live in the pool; a tab that got evicted restores from its saved
 * WebView state on next visit instead of hitting the network again.
 *
 * The overflow (3-dot) menu is Browser-specific -- Private DNS and
 * History only, deliberately with no download-related options, kept
 * entirely separate from the app-wide download Settings dialog reachable
 * from Home/Downloads. When Private DNS isn't off, the WebViews are pointed at
 * a local proxy that resolves hosts over DoH (see PrivateDns).
 */
class BrowserFragment : Fragment() {

    interface Callbacks {
        /** Handoff for a link: expands + queues + resolves. */
        fun triggerPrepare(lines: List<String>)
        /**
         * Same as [triggerPrepare] for a single link, but also records the
         * webpage it was captured from ([pageUrl]) -- the browser is the
         * only entry point that actually knows this. Lets an expired direct
         * link later be recovered IDM-style by re-opening that page instead
         * of just re-hitting the same dead URL (see LinkRefetchActivity).
         * Default implementation just falls back to [triggerPrepare] so
         * other Callbacks implementers don't need to do anything.
         */
        fun triggerPrepareFromPage(url: String, pageUrl: String) { triggerPrepare(listOf(url)) }
        /** The address bar gained/lost focus: the host hides its floating bottom bar while it is focused. */
        fun onBrowserAddressBarFocusChanged(focused: Boolean) {}
        /**
         * The WebView's own download intercept (see [onWebViewDownloadRequested])
         * fired for a real file link -- opens the full Add Download editor
         * (link, name, save folder, schedule) pre-filled with [url] and the
         * best filename known so far ([suggestedName]), instead of queuing
         * it straight away. [pageUrl] is threaded through the same as
         * [triggerPrepareFromPage] so expired-link recovery still works.
         * Default falls back to [triggerPrepareFromPage] for other
         * Callbacks implementers.
         */
        fun onOpenAddDownloadDialog(url: String, suggestedName: String?, pageUrl: String?) {
            if (pageUrl != null) triggerPrepareFromPage(url, pageUrl) else triggerPrepare(listOf(url))
        }
        fun onBrowserMenuAction(action: BrowserMenuAction)
        /** Bottom-bar Downloads button: jump to the Downloads tab. */
        fun onBrowserOpenDownloads() {}
        /** A stream MediaSniffer picked up was tapped in the "videos found"
         *  sheet. HLS/DASH ([needsPicker] true) routes through the same
         *  quality-picker flow as a YouTube link (resolveYoutube reused
         *  as-is -- yt-dlp's generic extractor handles a raw manifest URL
         *  the same way); direct video/audio goes straight to READY like
         *  any other direct-download link. */
        fun triggerSniffedMedia(url: String, needsPicker: Boolean)
        fun onBrowserHeaderInteractionChanged(locked: Boolean)
        fun onBrowserWebpageVisibilityChanged(isWebpageOpen: Boolean) {}
    }

    companion object {
        /** How long playback must stay stopped, in the background, before the notification goes. */
        private const val MEDIA_GONE_GRACE_MS = 30_000L
        private const val MEDIA_PAUSE_SETTLE_MS = 2_000L
        /** Max WebView instances kept alive across all tabs at once. Beyond
         *  this, the least-recently-used *non-current* tab's WebView is
         *  torn down (state saved first) to keep memory bounded, same
         *  general idea as Chrome's background tab discarding. */
        private const val MAX_LIVE_WEBVIEWS = 5
        private const val TAB_SWITCH_ANIM_MS = 130L
        /** Max gap between a real tap and a <video> error for the external-player handoff. */
        private const val USER_TAP_WINDOW_MS = 6000L
        private const val VIDEO_FALLBACK_BAR_MS = 8000L
        private const val HISTORY_VEIL_FAILSAFE_MS = 700L
        private const val HISTORY_VEIL_MAX_MS = 8000L
        /** Reports any <video> that fails to play (codec/format the WebView can't
         *  handle) to [VideoBridge] so the external player can take over. */
        private const val VIDEO_ERROR_SCRIPT =
            "(function(){if(window.__xmdVidErr)return;window.__xmdVidErr=true;" +
                "document.addEventListener('error',function(e){var t=e.target;" +
                "if(!t||(t.tagName!=='VIDEO'&&t.tagName!=='SOURCE'))return;" +
                "var v=t.tagName==='VIDEO'?t:t.parentElement;" +
                "if(v&&(v.autoplay||v.hasAttribute('autoplay')||(v.muted&&v.loop)||v.hasAttribute('playsinline')&&v.muted))return;" +
                "var src=(v&&(v.currentSrc||v.src))||t.src||'';" +
                "try{XmdVideo.onVideoError(src);}catch(x){}},true);})();"

        /**
         * In-page media detection, injected at document start into every frame. The URL sniff in
         * shouldInterceptRequest only knows ".m3u8/.mpd/.mp4"-style names, so players that hide
         * their manifest behind an extensionless/disguised URL (e.g. playdrive-style embeds) never
         * showed the FAB. This watches what the page actually receives instead: fetch/XHR
         * responses that *are* HLS/DASH manifests (by content-type or "#EXTM3U"/"<MPD" body), and
         * <video>/<audio> elements playing a real http(s) URL. Results go to [onPageMediaReport]
         * through the XmdSniff web-message channel. Segments (.ts/.m4s) are deliberately ignored.
         * Skipped on YouTube, which has its own yt-dlp flow.
         */
        private const val MEDIA_SNIFF_SCRIPT = """
(function(){
if(window.__xmdSniff)return;window.__xmdSniff=true;
if(/(^|\.)(youtube\.com|youtu\.be|youtube-nocookie\.com|googlevideo\.com)${'$'}/i.test(location.hostname))return;
var seen={},master=false;
function abs(u){try{return new URL(u,location.href).href}catch(e){return ''}}
function send(u,k,h){u=abs(u);if(!/^https?:/i.test(u)||seen[k+u])return;seen[k+u]=1;
try{XmdSniff.postMessage(JSON.stringify({u:u,k:k,h:h||0}))}catch(e){}}
function text(u,t){if(!t)return;
if(t.indexOf('#EXTM3U')===0){if(t.indexOf('EXT-X-STREAM-INF')>=0){master=true;send(u,'hls')}else if(!master)send(u,'hls');}
else if(/<MPD[\s>]/.test(t.slice(0,4096)))send(u,'dash');}
function isSeg(u){return /\.(ts|m4s|m4f|cmfv|cmfa|aac)(\?|${'$'})/i.test(u)||/(seg|chunk|frag|fragment)[-_]?\d+/i.test(u)}
function byType(u,ct,len){ct=(ct||'').toLowerCase();
if(ct.indexOf('mpegurl')>=0){send(u,'hls');return true}
if(ct.indexOf('dash+xml')>=0){send(u,'dash');return true}
if(/^(video|audio)\//.test(ct)){var n=parseInt(len||'0',10);
if(!isSeg(u)&&(!n||n>=102400))send(u,ct.charAt(0)==='v'?'video':'audio');return true}
return false}
function maybeText(ct){return !ct||/text\/plain|octet-stream|binary|application\/x-|text\/html/i.test(ct)}
var xo=XMLHttpRequest.prototype.open;
XMLHttpRequest.prototype.open=function(m,u){var x=this,url=u;
try{x.addEventListener('readystatechange',function(){try{if(x.readyState!==4)return;
var ct=x.getResponseHeader('content-type')||'';if(byType(url,ct,x.getResponseHeader('content-length')))return;
if(maybeText(ct)&&(x.responseType===''||x.responseType==='text')&&x.responseText&&x.responseText.length<3000000)text(url,x.responseText)}catch(e){}})}catch(e){}
return xo.apply(this,arguments)};
var of=window.fetch;
if(of)window.fetch=function(){var p=of.apply(this,arguments);
p.then(function(r){try{var ct=r.headers.get('content-type')||'';if(byType(r.url,ct,r.headers.get('content-length')))return;
if(maybeText(ct)&&r.body&&r.body.getReader){var rd=r.clone().body.getReader();
rd.read().then(function(x){if(x&&x.value)text(r.url,new TextDecoder().decode(x.value));try{rd.cancel()}catch(e){}}).catch(function(){})}}catch(e){}},function(){});
return p};
function okMedia(t){try{
if(t.readyState<1)return false;
if(t.muted&&t.loop&&t.autoplay)return false;
if(t.tagName==='VIDEO'){var r=t.getBoundingClientRect();if(r.width*r.height<4096&&!t.__xu)return false}
var d=t.duration;if(isFinite(d)&&d>0&&d<10&&!t.__xu)return false;
if(window!==window.top&&(innerWidth<200||innerHeight<120))return false;
return true}catch(e){return true}}
function media(t){try{if(!t||(t.tagName!=='VIDEO'&&t.tagName!=='AUDIO'))return;
if(!okMedia(t))return;
var s=t.currentSrc||t.src;if(s&&!/^(blob|data):/i.test(s))send(s,t.tagName==='VIDEO'?'video':'audio',t.videoHeight)}catch(e){}}
['loadedmetadata','durationchange','play','playing'].forEach(function(n){document.addEventListener(n,function(e){var t=e.target;
if((n==='playing'||n==='play')&&t&&!t.muted)t.__xu=1;media(t)},true)});
function scan(){try{var l=document.querySelectorAll('video,audio');for(var i=0;i<l.length;i++)media(l[i])}catch(e){}}
document.addEventListener('DOMContentLoaded',function(){scan();setTimeout(scan,2000)});
function scanVisible(){try{var l=document.querySelectorAll('video,audio');for(var i=0;i<l.length;i++){var t=l[i];
if(t.tagName==='VIDEO'){var r=t.getBoundingClientRect();if(r.width<=0||r.height<=0||r.bottom<=0||r.top>=innerHeight)continue}
media(t)}}catch(e){}}
window.__xmdSniffReset=function(){seen={};master=false;setTimeout(scanVisible,400);setTimeout(scanVisible,1800)};
})();
"""

        /** Desktop-site extras beyond the UA string: many sites decide layout
         *  from navigator.userAgentData (stays "mobile" in WebView) or from a
         *  width=device-width viewport meta, so they ignored the UA switch. */
        private const val DESKTOP_MODE_SCRIPT =
            "(function(){try{Object.defineProperty(navigator,'userAgentData',{get:function(){" +
                "return {mobile:false,platform:'Linux'," +
                "brands:[{brand:'Chromium',version:'120'},{brand:'Google Chrome',version:'120'}]," +
                "getHighEntropyValues:function(){return Promise.resolve({platform:'Linux',mobile:false});}," +
                "toJSON:function(){return {mobile:false,platform:'Linux'};}};}});}catch(e){}" +
                "function fix(){var h=document.head||document.documentElement;if(!h)return;" +
                "var m=document.querySelector('meta[name=viewport]');" +
                "if(!m){m=document.createElement('meta');m.name='viewport';h.appendChild(m);}" +
                "m.setAttribute('content','width=1024');}" +
                "fix();document.addEventListener('DOMContentLoaded',fix);})();"

        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Safari/537.36"
        // WebView's own default UA embeds a "; wv)" marker (and a
        // "Version/4.0 " token before "Chrome/") identifying it as an
        // in-app WebView rather than the real Chrome browser -- Google
        // (accounts.google.com) actively detects and blocks sign-in on
        // exactly that marker ("Error 403: disallowed_useragent"), even
        // though the WebView is otherwise fully capable of the login flow.
        // Used for every non-desktop tab (not just left as WebView's
        // default) so Google -- and any other site doing the same
        // useragent sniffing -- treats this browser like a normal one.
        private const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Mobile Safari/537.36"

        @Volatile private var cachedMobileUa: String? = null

        /** The device's real WebView UA minus the "; wv" and "Version/4.0" markers, so the
         *  claimed Chrome version matches the engine and its Sec-CH-UA client hints (a
         *  hard-coded Chrome/120 mismatched them, which sites like GitHub treat as suspicious
         *  and respond to by dropping Google/Apple/passkey sign-in). Falls back to the constant. */
        internal fun mobileUserAgent(ctx: android.content.Context): String =
            cachedMobileUa ?: runCatching {
                WebSettings.getDefaultUserAgent(ctx).replace("; wv", "").replace("Version/4.0 ", "")
            }.getOrNull()?.takeIf { it.contains("Chrome/") }?.also { cachedMobileUa = it }
                ?: MOBILE_USER_AGENT
    }

    // Tab metadata now lives in BrowserViewModel (see BrowserViewModel.kt --
    // Phase 5 migration, step 1) so it survives this Fragment's view being
    // recreated. The `BrowserTab` alias (import at top of file; Kotlin
    // doesn't allow a typealias nested inside a class) keeps every existing
    // `BrowserTab` reference in this file (type annotations,
    // `BrowserTab(id = ...)` constructor calls) working unchanged. The
    // WebView itself and its saveState() snapshot are deliberately NOT part
    // of this class -- see webViews/webViewStates below and the "WebView
    // pool" section for why those stayed Fragment-side.

    private lateinit var browserRoot: androidx.compose.ui.platform.ComposeView
    private lateinit var webViewSwipeRefresh: SwipeRefreshLayout
    private lateinit var webViewContainer: FrameLayout

    private val shortcutsViewModel: ShortcutsViewModel by viewModels()

    // Photo picker has to stay registered here -- a ViewModel can't hold an
    // ActivityResultLauncher -- but everything downstream of the picked Uri
    // (preview, persistence) now lives in ShortcutsViewModel.
    private val pickIconLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) shortcutsViewModel.onIconPicked(uri)
        }
    // <input type="file"> on web pages.
    private val webFileChooser = WebFileChooser(this)

    // Runtime Android permissions for a website's camera / mic / location request.
    private var pendingWebPermission: ((Map<String, Boolean>) -> Unit)? = null
    private val webPermissionLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { result ->
            pendingWebPermission?.invoke(result)
            pendingWebPermission = null
        }
    private val qrScanLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
            val text = result.data?.getStringExtra(com.invictus.xmd.ui.qr.QrScannerActivity.EXTRA_TEXT)?.trim().orEmpty()
            if (result.resultCode == android.app.Activity.RESULT_OK && text.isNotEmpty() && isAdded) {
                if (!openPaymentLink(text)) loadUrl(text)
            }
        }

    /** UPI / wallet QR codes go to the payment app chooser instead of being searched. */
    private fun openPaymentLink(text: String): Boolean {
        val scheme = text.substringBefore(':', "").lowercase()
        if (scheme !in PAYMENT_SCHEMES || !text.contains(':')) return false
        return try {
            val view = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(text))
            startActivity(android.content.Intent.createChooser(view, null))
            true
        } catch (e: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(requireContext(), R.string.qr_no_payment_app, android.widget.Toast.LENGTH_LONG).show()
            true
        }
    }

    private val PAYMENT_SCHEMES = setOf("upi", "tez", "phonepe", "paytmmp", "paytm", "gpay", "bhim", "mobikwik", "cred", "amazonpay")
    private var lastDetectedLink: String? = null
    private var speedDialVisible: Boolean by mutableStateOf(true)
    private var browserMenuExpanded: Boolean by mutableStateOf(false)
    private var clearBrowsingDataDialogOpen: Boolean by mutableStateOf(false)
    private var showTranslateLanguageDialog: Boolean by mutableStateOf(false)
    // Compose State (not just a plain var) so browserDialogHost's
    // setContent lambda recomposes when this changes -- non-null shows
    // SniffedMediaSheet with this exact snapshot, same one-shot
    // synchronized-map read showSniffedMediaSheet() always did; null
    // (initial, or after onDismiss) means "sheet not shown". `by` here
    // needs the getValue/setValue imports below (see the Phase 4 lesson
    // on extension functions in COMPOSE_MIGRATION.md) -- a fully-qualified
    // mutableStateOf() call alone wouldn't be enough.
    private var sniffedSheetStreams: List<com.invictus.xmd.domain.browser.MediaSniffer.Sniffed>?
            by mutableStateOf(null)
    // Drives browserDialogHost's LinkContextMenu branch -- non-null shows
    // the menu at that state's (touchX, touchY), null means "not shown".
    // See showLinkContextMenu() for how the coordinates get translated from
    // webView-local to browserDialogHost-local before landing here.
    private var linkContextMenuState: LinkContextMenuState? by mutableStateOf(null)
    // Address-bar suggestion row that was long-pressed -- non-null shows its action menu
    // (remove from history / add to shortcuts).
    private var suggestionMenuTarget: Suggestion? by mutableStateOf(null)
    // Drives browserDialogHost's AddBookmarkDialog branch -- non-null shows
    // the dialog prefilled with whatever showAddBookmarkDialog() was called
    // with (current tab's URL/title, or an explicit prefill).
    private data class AddBookmarkDialogState(val prefillUrl: String?, val prefillTitle: String?)
    private var addBookmarkDialogState: AddBookmarkDialogState? by mutableStateOf(null)
    private var installSheetState: InstallSheetState? by mutableStateOf(null)
    // Drives suggestionsCard's Compose content -- see that field's comment.
    // Empty list == dropdown hidden, same meaning View.GONE used to carry.
    private var suggestionItems: List<Suggestion> by mutableStateOf(emptyList())
    private var suggestJob: Job? = null
    // Drives tabsListOverlay's visibility -- see showTabsOverlay()/
    // hideTabsOverlay() and TabsListOverlay.kt's doc comment.
    private var tabsOverlayVisible: Boolean by mutableStateOf(false)
    // One-shot snapshot of `tabs`, same reason sniffedSheetStreams is a
    // snapshot rather than reading BrowserViewModel.tabs live: that list
    // isn't Compose-observable. Refreshed explicitly in
    // refreshTabsOverlaySnapshot() after every mutation while the overlay
    // can be showing (currently just closeTab()).
    private var tabsOverlaySnapshot: List<TabOverlayItem> by mutableStateOf(emptyList())
    // Mirrors BookmarkRepository.bookmarks (URLs only) so the address-bar
    // star can flip filled/outline instantly without a DB round-trip on
    // every tab switch -- kept in sync by the observer in setupSpeedDial().
    private var bookmarkedUrls: Set<String> = emptySet()

    // ── Phase F: findInPageOverlay / navLoadingVeil / browserFabs state ───
    // Drives FindInPageBar's setContent lambda below -- see
    // setupFindInPage()/showFindInPage()/hideFindInPage(). Mirrors what
    // findInPageBar.visibility used to hold directly.
    private var findInPageVisible: Boolean by mutableStateOf(false)
    // Mirrors the old findInPageInput.text -- "field on the Fragment,
    // composable renders it" pattern, same as addressBarText.
    private var findInPageQuery: String by mutableStateOf("")
    // Mirrors the old findInPageMatchCount.text ("$current/$numberOfMatches").
    private var findInPageMatchText: String by mutableStateOf("0/0")
    // Bumped (never read for its value) each time showFindInPage() opens
    // the bar, so FindInPageBar's LaunchedEffect can request focus + show
    // the IME -- same "signal bump" pattern addressBarClearFocusSignal uses.
    private var findInPageFocusSignal: Int by mutableStateOf(0)
    // Drives NavLoadingVeil's visibility -- see showNavLoadingVeil()/
    // hideNavLoadingVeil(). Mirrors the old navLoadingVeil.visibility.
    private var navLoadingVeilVisible: Boolean by mutableStateOf(false)
    // Drives BrowserFabs' two FABs -- see checkPageForLinks()/
    // clearDetectedLink()/updateSniffedMediaFab(). Mirror the old
    // addLinkFab.visibility / sniffedMediaFab.visibility+text.
    private var detectedLinkVisible: Boolean by mutableStateOf(false)
    private var sniffedMediaFabVisible: Boolean by mutableStateOf(false)
    private var sniffedMediaFabText: String by mutableStateOf("")
    private var sniffedMediaFabCount: Int by mutableStateOf(0)
    // True when the sniffed-media FAB is currently showing for "this
    // YouTube page has a video" rather than MediaSniffer's normal
    // sniffedMedia list -- see updateSniffedMediaFab()'s YouTube branch.
    // Drives onSniffedMediaTap to go straight to the quality picker
    // instead of opening SniffedMediaSheet (which would have nothing to
    // list, since no MediaSniffer entries exist for a YouTube page).
    private var sniffedMediaIsYoutubePage: Boolean by mutableStateOf(false)
    // True while more candidates are still being verified and the FAB already shows something.
    private var sniffedMediaChecking: Boolean by mutableStateOf(false)

    // ── Phase E: browserToolbar's state ──────────────────────────────────
    // Drives BrowserToolbarRow's setContent lambda below -- same "field on
    // the Fragment, composable reads it" pattern sniffedSheetStreams/
    // linkContextMenuState/suggestionItems above already use. Mirrors what
    // urlInput/pageProgress/siteSecurityIcon/bookmarkStarButton/tabsCount
    // used to hold directly on their Views.
    private var addressBarText: String by mutableStateOf("")
    // Mirror of BrowserToolbarRow's TextField focus state, reported up via
    // its onAddressFocusChange callback -- doubles as the gate
    // urlInput.hasFocus() used to provide in the old TextWatcher, so a
    // programmatic addressBarText set (onPageStarted, applyTabUiState,
    // etc.) still doesn't trigger scheduleSuggest, and also drives
    // BrowserToolbarRow's own addressBarFocused param (hiding the new-tab/
    // tabs/overflow buttons while editing), so it has to be real Compose
    // state, not a plain var, for that second use to recompose.
    private var addressBarFocused: Boolean by mutableStateOf(false)
    // Bumped (never read for its value, just its change) to tell
    // BrowserToolbarRow's composition to clear focus + hide the IME --
    // replaces the old urlInput.clearFocus() + hideSoftInputFromWindow()
    // calls at the end of loadUrl(); see BrowserToolbar.kt's doc comment
    // for why this can't just be an imperative call from here anymore.
    private var addressBarClearFocusSignal: Int by mutableStateOf(0)
    private var securityIconVisible: Boolean by mutableStateOf(false)
    private var siteInfo: SiteInfo? by mutableStateOf(null)
    private var siteDataDeleteHost: String? by mutableStateOf(null)

    // Cookie export from the site popup: the host awaiting confirmation, then the one awaiting a file.
    private var cookieExportConfirmHost: String? by mutableStateOf(null)
    private var cookieExportHost: String? = null
    private val cookieExporter = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        // A null host (screen recreated while picking) must not turn into "export everything".
        val host = cookieExportHost
        cookieExportHost = null
        if (uri != null && host != null) exportSiteCookies(uri, host)
    }

    private fun exportSiteCookies(uri: android.net.Uri, host: String) {
        val app = context?.applicationContext ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val message = try {
                val count = com.invictus.xmd.domain.browser.BrowserCookies.export(app, uri, host)
                if (count > 0) app.getString(R.string.browser_cookies_exported, count)
                else app.getString(R.string.browser_cookies_none)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                app.getString(R.string.browser_cookies_failed, e.message.orEmpty())
            }
            android.widget.Toast.makeText(app, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    private var siteIsSecure: Boolean by mutableStateOf(true)
    private var bookmarkStarVisible: Boolean by mutableStateOf(false)
    private var bookmarkStarFilled: Boolean by mutableStateOf(false)
    private var toolbarProgress: Int by mutableStateOf(0)
    private var toolbarProgressVisible: Boolean by mutableStateOf(false)
    private var tabsCountValue: Int by mutableStateOf(1)
    // Bottom nav bar (Back/Forward/Home/Bookmarks/Downloads). bottomBarEnabled
    // mirrors the user setting (refreshed in onResume); bottomBarScrollVisible
    // is flipped by WebView scrolling so the bar hides on scroll-down.
    /** Uptime of the last real finger-up on any tab's WebView. The external-player handoff may
     *  only take over a failed <video> shortly after the user actually tapped. */
    @Volatile private var lastUserTapUptimeMs: Long = 0L
    /** Sources the auto-takeover already handled on this page (opens at most once each). */
    private val externalPlayerHandledSrcs = HashSet<String>()
    /** (video URL, page URL) while the "Play in external player" bar is showing. */
    private var videoFallback: Pair<String, String?>? by mutableStateOf(null)
    private var bottomBarEnabled: Boolean by mutableStateOf(true)
    private var toolbarBottom: Boolean by mutableStateOf(false)
    private var mediaButtonInToolbar: Boolean by mutableStateOf(false)
    private var navButtonsEnabled: Boolean by mutableStateOf(false)
    private var bottomBarScrollVisible: Boolean by mutableStateOf(true)
    private var navCanGoBack: Boolean by mutableStateOf(false)
    private var navCanGoForward: Boolean by mutableStateOf(false)
    private var lastBottomBarToggleMs: Long = 0L
    // Sites (bare hosts) where the bottom bar hides itself shortly after showing -- see
    // BottomBarAutoHide. Refreshed in onResume like the other bar prefs. The nonce is bumped
    // on every Back so the hide timer restarts even when the bar was already showing.
    private var bottomBarAutoHideSites: List<String> by mutableStateOf(Settings.DEFAULT_BOTTOM_BAR_AUTOHIDE_SITES)
    private var bottomBarAutoHideNonce: Int by mutableStateOf(0)

    private val browserViewModel: BrowserViewModel by viewModels()

    // Thin pass-through onto browserViewModel's fields -- keeps every
    // existing `tabs`/`currentTabIndex`/`nextTabId` reference below working
    // unchanged while the actual storage now lives in the ViewModel.
    private val tabs get() = browserViewModel.tabs
    private var currentTabIndex: Int
        get() = browserViewModel.currentTabIndex
        set(value) { browserViewModel.currentTabIndex = value }
    private var nextTabId: Long
        get() = browserViewModel.nextTabId
        set(value) { browserViewModel.nextTabId = value }

    // Live WebView pool, keyed by tab id -- Context-bound and
    // View-lifecycle-bound, so unlike the tab metadata above these stay
    // owned by the Fragment itself rather than the ViewModel (see
    // BrowserViewModel's class doc for why). [webViewStates] is the
    // WebView.saveState() snapshot taken whenever a tab's WebView gets
    // torn down (LRU eviction, or explicitly reset to blank), letting a
    // later visit restore instantly instead of reloading from the network.
    private val webViews = mutableMapOf<Long, WebView>()
    private val pullRefreshGate = com.invictus.xmd.domain.browser.PullRefreshGate()
    private val webViewStates = mutableMapOf<Long, android.os.Bundle>()
    private val tabThumbnails = mutableMapOf<Long, android.graphics.Bitmap>()

    private fun webViewFor(tab: BrowserTab?): WebView? = tab?.let { webViews[it.id] }

    private fun captureTabThumbnail(tab: BrowserTab) {
        if (tab.isPrivate) return
        val view = webViewFor(tab) ?: return
        if (view.width <= 0 || view.height <= 0) return
        try {
            val scale = 0.25f
            val w = (view.width * scale).toInt().coerceAtLeast(1)
            val h = (view.height * scale).toInt().coerceAtLeast(1)
            val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGB_565)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.scale(scale, scale)
            view.draw(canvas)
            tabThumbnails[tab.id]?.recycle()
            tabThumbnails[tab.id] = bitmap
        } catch (_: Throwable) {
        }
    }

    // Most-recently-used order of tab IDs that currently have a live
    // WebView, oldest first. Drives LRU eviction in evictIfNeeded().
    private val tabAccessOrder = mutableListOf<Long>()

    private val downloadInterceptor by lazy {
        com.invictus.xmd.domain.browser.DownloadInterceptor(viewLifecycleOwner.lifecycleScope)
    }

    // Own client instead of reusing MainActivity's -- this is a short-timeout,
    // fire-and-forget lookup that shouldn't share connection pool pressure
    // with the resolve/download clients.
    private val suggestClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    // Same short-timeout shape as suggestClient, dedicated to the confirm
    // dialog's real-filename probe (see onWebViewDownloadRequested) --
    // fire-and-forget, shouldn't share pool pressure with anything else.
    private val filenameClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = androidx.compose.ui.platform.ComposeView(requireContext()).apply {
        browserRoot = this
        setViewCompositionStrategy(
            androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
        )
        setContent {
            com.invictus.xmd.ui.theme.XmdTheme {
                // Auto-hide: on a listed site, a visible bottom bar hides after a short delay.
                // Any change of the keys (bar shown again by scroll-up / Back / new page, new
                // site) cancels the pending hide and restarts the countdown.
                val autoHideActive = bottomBarEnabled && !toolbarBottom && !speedDialVisible &&
                    !addressBarFocused &&
                    BottomBarAutoHide.matches(addressBarText, bottomBarAutoHideSites)
                androidx.compose.runtime.LaunchedEffect(autoHideActive, bottomBarScrollVisible, bottomBarAutoHideNonce) {
                    if (autoHideActive && bottomBarScrollVisible) {
                        delay(BOTTOM_BAR_AUTO_HIDE_DELAY_MS)
                        bottomBarScrollVisible = false
                        // Same echo-scroll guard the scroll listener uses after a toggle.
                        lastBottomBarToggleMs = android.os.SystemClock.uptimeMillis()
                    }
                }
                BrowserScreen(
                    speedDialVisible = speedDialVisible,
                    addressBarFocused = addressBarFocused,
                    toolbarBottom = toolbarBottom,
                    inlinePip = inlinePip,
                    onDismissAddressBar = { addressBarClearFocusSignal++ },
                    toolbar = {
                        androidx.compose.foundation.layout.Box {
                        BrowserToolbarRow(
                            addressText = addressBarText,
                            addressBarFocused = addressBarFocused,
                            onAddressTextChange = { text ->
                                addressBarText = text
                                if (addressBarFocused) scheduleSuggest(text)
                            },
                            onAddressFocusChange = { focused ->
                                addressBarFocused = focused
                                updateHeaderInteractionState()
                                // Chrome shows its "current page" +
                                // "link you copied" rows the instant you
                                // tap the omnibox, before you've typed
                                // anything of your own -- tapping the bar
                                // doesn't clear its text first, so calling
                                // scheduleSuggest(addressBarText) here ran
                                // the *real* history/search filter against
                                // the full page URL already sitting in the
                                // field, which just matches that same
                                // page's own history entries over and over
                                // (see showQuickSuggestions doc). Only an
                                // actual edit (onAddressTextChange) should
                                // ever reach scheduleSuggest.
                                if (focused) {
                                    showQuickSuggestions()
                                    scheduleClipboardRowRecheck()
                                    // Open the TLS connection to the suggest
                                    // endpoint now so the first keystroke's
                                    // request doesn't pay for the handshake.
                                    viewLifecycleOwner.lifecycleScope.launch {
                                        SuggestApi.suggest("a", suggestClient)
                                    }
                                } else {
                                    hideSuggestions()
                                    addressBarText = if (speedDialVisible) "" else currentPageUrl().orEmpty()
                                }
                            },
                            onGo = { loadUrl(addressBarText) },
                            clearFocusSignal = addressBarClearFocusSignal,
                            securityIconVisible = securityIconVisible,
                            isSecure = siteIsSecure,
                            onSecurityTap = ::openSiteInfo,
                            bookmarkVisible = bookmarkStarVisible,
                            bookmarkFilled = bookmarkStarFilled,
                            onBookmarkTap = ::onBookmarkStarTapped,
                            onBackTap = {
                                val v = webViewFor(tabs.getOrNull(currentTabIndex))
                                if (v != null && v.canGoBack()) {
                                    bottomBarScrollVisible = true
                                    bottomBarAutoHideNonce++
                                    showHistoryNavVeil(v)
                                    v.goBack()
                                    navCanGoBack = v.canGoBack()
                                    navCanGoForward = v.canGoForward()
                                }
                            },
                            canGoBack = navCanGoBack,
                            onForwardTap = {
                                val v = webViewFor(tabs.getOrNull(currentTabIndex))
                                if (v != null && v.canGoForward()) {
                                    showHistoryNavVeil(v)
                                    v.goForward()
                                    navCanGoBack = v.canGoBack()
                                    navCanGoForward = v.canGoForward()
                                }
                            },
                            canGoForward = navCanGoForward,
                            onHomeTap = ::goHome,
                            // The bottom bar already has Home, so drop the duplicate up here.
                            homeVisible = toolbarBottom || !bottomBarEnabled,
                            onNewTabTap = ::addNewTab,
                            onTabsTap = ::showTabsOverlay,
                            linkActionVisible = detectedLinkVisible,
                            onLinkActionTap = ::onAddLinkClicked,
                            onScanQrTap = ::openQrScanner,
                            tabsCount = tabsCountValue,
                            onDownloadsTap = {
                                if (mediaOnToolbar()) onSniffedMediaFabTapped()
                                else (activity as? Callbacks)?.onBrowserOpenDownloads()
                            },
                            // The bottom bar already has Downloads, so drop the duplicate up here (same rule as Home).
                            // With "video button in toolbar", a found video also brings the button up
                            // while the bottom bar has its own Downloads.
                            downloadsVisible = !speedDialVisible && (toolbarBottom || !bottomBarEnabled || mediaOnToolbar()),
                            downloadsBadge = mediaOnToolbar(),
                            downloadsChecking = sniffedMediaChecking,
                            onOverflowTap = { browserMenuExpanded = true },
                            overflowMenu = {
                                BrowserOverflowMenu(
                                    expanded = browserMenuExpanded,
                                    desktopSiteEnabled = isCurrentTabDesktopMode(),
                                    currentPageAvailable = currentPageUrl() != null,
                                    showDebugLog = browserMenuExpanded && com.invictus.xmd.preferences.Settings.browserDebugLogEnabled(),
                                    onDismiss = { browserMenuExpanded = false },
                                    onRefresh = ::reloadActiveTab,
                                    onFindInPage = ::showFindInPage,
                                    onToggleDesktopSite = ::toggleDesktopModeForCurrentTab,
                                    onCopyPage = { currentPageUrl()?.let(::copyLinkToClipboard) },
                                    onSharePage = { currentPageUrl()?.let(::shareLink) },
                                    onAddAsApp = ::showInstallShortcutSheet,
                                    onClearBrowsingData = { clearBrowsingDataDialogOpen = true },
                                    onTranslatePage = { showTranslateLanguageDialog = true },
                                    onCopyDebugLog = ::copyDebugLog,
                                    onGrabSite = {
                                        currentPageUrl()?.let { startActivity(com.invictus.xmd.ui.grabber.GrabberActivity.intent(requireContext(), it)) }
                                    },
                                    onAction = { action ->
                                        (activity as? Callbacks)?.onBrowserMenuAction(action)
                                    },
                                )
                            },
                            progress = toolbarProgress,
                            progressVisible = toolbarProgressVisible,
                            modifier = if (toolbarBottom) {
                                val bottomToolbarPadding by animateDpAsState(
                                    targetValue = if (speedDialVisible && !addressBarFocused) 80.dp else 0.dp,
                                    label = "bottomToolbarNavbarPadding",
                                )
                                Modifier
                                    .navigationBarsPadding()
                                    .padding(bottom = bottomToolbarPadding)
                            } else {
                                Modifier
                            },
                            isBottomBar = toolbarBottom,
                            navButtonsVisible = navButtonsEnabled,
                        )
                            siteInfo?.let { info ->
                                SiteInfoPopup(
                                    info = info,
                                    toolbarBottom = toolbarBottom,
                                    onDismiss = { siteInfo = null },
                                    onShieldsChanged = { webViewFor(tabs.getOrNull(currentTabIndex))?.reload() },
                                    onExportCookies = { host ->
                                        siteInfo = null
                                        cookieExportConfirmHost = host
                                    },
                                    loadSiteData = { onResult -> currentSiteData(info.host)?.measure(onResult) },
                                    onDeleteSiteData = { host ->
                                        siteInfo = null
                                        siteDataDeleteHost = host
                                    },
                                )
                            }
                            siteDataDeleteHost?.let { host ->
                                com.invictus.xmd.ui.components.SiteDataDeleteDialog(
                                    host = host,
                                    onConfirm = {
                                        siteDataDeleteHost = null
                                        deleteSiteData(host)
                                    },
                                    onDismiss = { siteDataDeleteHost = null },
                                )
                            }
                            cookieExportConfirmHost?.let { host ->
                                com.invictus.xmd.ui.components.CookieExportDialog(
                                    onConfirm = {
                                        cookieExportConfirmHost = null
                                        cookieExportHost = host
                                        cookieExporter.launch("cookies-$host.txt")
                                    },
                                    onDismiss = { cookieExportConfirmHost = null },
                                )
                            }
                        }
                    },
                    bottomBar = {
                        val bbSize = androidx.compose.material3.MaterialTheme.motionScheme.fastSpatialSpec<androidx.compose.ui.unit.IntSize>()
                        val bbFade = androidx.compose.material3.MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                        androidx.compose.animation.AnimatedVisibility(
                            visible = !toolbarBottom && bottomBarEnabled && !speedDialVisible && !addressBarFocused && bottomBarScrollVisible,
                            enter = androidx.compose.animation.expandVertically(bbSize) + androidx.compose.animation.fadeIn(bbFade),
                            exit = androidx.compose.animation.shrinkVertically(bbSize) + androidx.compose.animation.fadeOut(bbFade),
                        ) {
                            BrowserBottomBar(
                                canGoBack = navCanGoBack,
                                canGoForward = navCanGoForward,
                                onBack = { onBackPressed() },
                                onForward = {
                                    val v = webViewFor(tabs.getOrNull(currentTabIndex))
                                    if (v != null && v.canGoForward()) {
                                        showHistoryNavVeil(v)
                                        v.goForward()
                                        navCanGoBack = v.canGoBack()
                                        navCanGoForward = v.canGoForward()
                                    }
                                },
                                onHome = ::goHome,
                                onBookmarks = { (activity as? Callbacks)?.onBrowserMenuAction(BrowserMenuAction.Bookmarks) },
                                onDownloads = { (activity as? Callbacks)?.onBrowserOpenDownloads() },
                            )
                        }
                    },
                    onWebViewHostReady = { swipeRefresh, containerView ->
                        webViewSwipeRefresh = swipeRefresh
                        webViewContainer = containerView
                        setupPullToRefresh()
                    },
                    speedDial = {
                        ShortcutsScreen(
                            viewModel = shortcutsViewModel,
                            onOpenUrl = { shortcut ->
                                addressBarText = shortcut.url
                                loadUrl(shortcut.url)
                                // After loadUrl (which clears it): watch this load for a domain redirect.
                                tabs.getOrNull(currentTabIndex)?.let {
                                    it.pendingShortcutId = shortcut.id
                                    it.pendingShortcutAtMs = System.currentTimeMillis()
                                }
                            },
                            onPickIcon = { pickIconLauncher.launch("image/*") },
                            bottomPadding = if (toolbarBottom) 16.dp else 96.dp,
                            historyActions = com.invictus.xmd.ui.shortcuts.HomeHistoryActions(
                                onOpen = { url ->
                                    addressBarText = url
                                    loadUrl(url)
                                },
                                onOpenInNewTab = { url -> openInNewTab(url) },
                                onShowAll = {
                                    startActivity(android.content.Intent(requireContext(), com.invictus.xmd.ui.history.HistoryActivity::class.java))
                                },
                            ),
                        )
                    },
                    suggestions = {
                        AddressBarSuggestions(
                            suggestions = suggestionItems,
                            query = addressBarText,
                            reverse = toolbarBottom,
                            onFillTap = { phrase ->
                                // Chrome's "↖": copy the phrase into the field, keep editing.
                                addressBarText = phrase
                                scheduleSuggest(phrase)
                            },
                            onTap = { item ->
                                when (item) {
                                    is Suggestion.History -> {
                                        addressBarText = item.url
                                        loadUrl(item.url)
                                    }
                                    is Suggestion.Search -> {
                                        addressBarText = item.text
                                        loadUrl(item.text)
                                    }
                                    is Suggestion.Clipboard -> {
                                        addressBarText = item.url
                                        loadUrl(item.url)
                                    }
                                    is Suggestion.CurrentPage -> {
                                        // Already the page we're on -- the
                                        // field already holds this exact
                                        // URL, editable. Just dismiss the
                                        // dropdown, same as tapping Edit.
                                        addressBarText = item.url
                                        hideSuggestions()
                                    }
                                }
                            },
                            onLongTap = { suggestionMenuTarget = it },
                            onCopyTap = ::copyLinkToClipboard,
                            onShareTap = ::shareLink,
                            onEditTap = { url ->
                                // Field is emptied on focus (Chrome-style), so Edit
                                // brings the page URL back for editing.
                                addressBarText = url
                                hideSuggestions()
                            },
                        )
                    },
                    findInPage = {
                        FindInPageBar(
                            visible = findInPageVisible,
                            query = findInPageQuery,
                            onQueryChange = ::onFindInPageQueryChange,
                            matchText = findInPageMatchText,
                            onPrev = { webViewFor(tabs.getOrNull(currentTabIndex))?.findNext(false) },
                            onNext = { webViewFor(tabs.getOrNull(currentTabIndex))?.findNext(true) },
                            onClose = ::hideFindInPage,
                            requestFocus = findInPageFocusSignal,
                        )
                    },
                    loadingVeil = { NavLoadingVeil(visible = navLoadingVeilVisible) },
                    floatingActions = {
                        BrowserMediaFab(
                            visible = sniffedMediaFabVisible && !mediaButtonInToolbar && !speedDialVisible && !addressBarFocused,
                            text = sniffedMediaFabText,
                            count = sniffedMediaFabCount,
                            bottomBarShowing = !toolbarBottom && bottomBarEnabled && bottomBarScrollVisible,
                            toolbarAtBottom = toolbarBottom,
                            onClick = ::onSniffedMediaFabTapped,
                            checking = sniffedMediaChecking,
                        )
                    },
                    dialogs = {
                        videoFallback?.let { (url, pageUrl) ->
                            androidx.compose.runtime.LaunchedEffect(url) {
                                kotlinx.coroutines.delay(VIDEO_FALLBACK_BAR_MS)
                                videoFallback = null
                            }
                            androidx.compose.material3.Snackbar(
                                modifier = Modifier
                                    .align(androidx.compose.ui.Alignment.BottomCenter)
                                    .padding(start = 12.dp, end = 12.dp, bottom = 96.dp),
                                action = {
                                    androidx.compose.material3.TextButton(onClick = {
                                        videoFallback = null
                                        playInExternalPlayer(url, pageUrl)
                                    }) { androidx.compose.material3.Text(getString(R.string.video_fallback_play)) }
                                },
                                dismissAction = {
                                    androidx.compose.material3.TextButton(onClick = { videoFallback = null }) {
                                        androidx.compose.material3.Text("\u2715")
                                    }
                                },
                            ) { androidx.compose.material3.Text(getString(R.string.video_fallback_message)) }
                        }
                        installSheetState?.let { state ->
                            InstallShortcutSheet(
                                appInstalled = state.appInstalled,
                                shortcutAdded = state.shortcutAdded,
                                onPick = { mode -> installShortcut(state, mode) },
                                onDismiss = { installSheetState = null },
                            )
                        }
                        sniffedSheetStreams?.let { streams ->
                            SniffedMediaSheet(
                                streams = streams,
                                pageTitle = tabs.getOrNull(currentTabIndex)?.title,
                                // Row tap and the Download button do the same thing: streams open the yt-dlp
                                // quality picker, direct files open Add Download (editable name/folder, page as
                                // Referer, cookies attached by the engine).
                                onStreamSelected = ::downloadSniffed,
                                onDownloadClick = ::downloadSniffed,
                                onCopyLink = ::copyLinkToClipboard,
                                onOpenDownloads = if (mediaButtonInToolbar) {
                                    { (activity as? Callbacks)?.onBrowserOpenDownloads() }
                                } else {
                                    null
                                },
                                isResumable = { stream ->
                                    val name = MediaSniffer.bestName(stream, tabs.getOrNull(currentTabIndex)?.title).lowercase()
                                    com.invictus.xmd.repository.QueueRepository.current().any {
                                        com.invictus.xmd.utils.storage.FileNameUtils.isResumableWithNewLink(it) &&
                                            it.fileName?.lowercase() == name
                                    }
                                },
                                onIgnoreSite = {
                                    val host = tabs.getOrNull(currentTabIndex)?.url
                                        ?.let { com.invictus.xmd.utils.UrlUtils.lenientUri(it)?.host }
                                    if (host != null) {
                                        com.invictus.xmd.preferences.Settings.setSniffIgnored(host, true)
                                        tabs.getOrNull(currentTabIndex)?.let { t ->
                                            t.sniffedMedia.clear()
                                            updateSniffedMediaFab(t)
                                        }
                                        android.widget.Toast.makeText(
                                            requireContext(), getString(R.string.sniff_ignored_toast, host),
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                onPlayClick = { stream ->
                                    playInExternalPlayer(stream.url, tabs.getOrNull(currentTabIndex)?.url)
                                },
                                onDismiss = { sniffedSheetStreams = null },
                            )
                        }
                        suggestionMenuTarget?.let { target ->
                            val actions = buildList<Pair<String, () -> Unit>> {
                                val inHistory = target is Suggestion.History ||
                                    (target is Suggestion.Search && target.inHistory)
                                if (inHistory) {
                                    add(stringResource(R.string.suggestion_remove_from_history) to {
                                        removeSuggestionFromHistory(target)
                                    })
                                }
                                if (target is Suggestion.Search) {
                                    add(stringResource(R.string.suggestion_add_shortcut) to {
                                        addSearchShortcut(target.text)
                                    })
                                }
                            }
                            com.invictus.xmd.ui.components.AppChoiceDialog(
                                title = target.text,
                                choices = actions.map { it.first },
                                dismissLabel = stringResource(android.R.string.cancel),
                                onChoice = { index ->
                                    suggestionMenuTarget = null
                                    actions[index].second()
                                },
                                onDismiss = { suggestionMenuTarget = null },
                            )
                        }
                        linkContextMenuState?.let { menuState ->
                            LinkContextMenu(
                                state = menuState,
                                onDismiss = { linkContextMenuState = null },
                                onOpenNewTab = ::openUrlInNewTab,
                                onOpenBackgroundTab = ::openUrlInBackgroundTab,
                                onDownloadLink = { url ->
                                    val currentTab = tabs.getOrNull(currentTabIndex)
                                    val webView = webViewFor(currentTab)
                                    val request = downloadInterceptor.getWebRequestOrDefault(
                                        cookies = cookiesFor(tabs.getOrNull(currentTabIndex)),
                                        url = url,
                                        userAgent = webView?.settings?.userAgentString,
                                        page = currentTab?.url
                                    )
                                    onWebViewDownloadRequested(
                                        url = request.url,
                                        contentDisposition = null,
                                        mimeType = null,
                                        pageUrl = request.page ?: currentTab?.url
                                    )
                                },
                                onOpenImageNewTab = ::openUrlInNewTab,
                                onDownloadImage = { url ->
                                    val currentTab = tabs.getOrNull(currentTabIndex)
                                    val webView = webViewFor(currentTab)
                                    val request = downloadInterceptor.getWebRequestOrDefault(
                                        cookies = cookiesFor(tabs.getOrNull(currentTabIndex)),
                                        url = url,
                                        userAgent = webView?.settings?.userAgentString,
                                        page = currentTab?.url
                                    )
                                    onWebViewDownloadRequested(
                                        url = request.url,
                                        contentDisposition = null,
                                        mimeType = "image/*",
                                        pageUrl = request.page ?: currentTab?.url
                                    )
                                },
                                onCopyLinkAddress = ::copyLinkToClipboard,
                                onShareLink = ::shareLink,
                                onHideElement = if (AdBlocker.canPickElements(
                                        runCatching { android.net.Uri.parse(tabs.getOrNull(currentTabIndex)?.url).host }.getOrNull(),
                                    )
                                ) {
                                    { startElementPicker() }
                                } else {
                                    null
                                },
                            )
                        }
                        addBookmarkDialogState?.let { state ->
                            AddBookmarkDialog(
                                initialUrl = state.prefillUrl,
                                initialTitle = state.prefillTitle,
                                onDismiss = { addBookmarkDialogState = null },
                                onConfirm = { url, title, alsoAddShortcut, folderId ->
                                    if (url.isBlank()) {
                                        Toast.makeText(
                                            requireContext(),
                                            R.string.bookmark_needs_url,
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                        return@AddBookmarkDialog
                                    }
                                    val normalized = normalizeToUrl(url.trim())
                                    val trimmedTitle = title.trim()
                                    BookmarkRepository.add(trimmedTitle, normalized, folderId)
                                    if (alsoAddShortcut) ShortcutRepository.add(shortcutSiteName(normalized, trimmedTitle), normalized)
                                    Toast.makeText(
                                        requireContext(),
                                        R.string.bookmark_added_toast,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                    addBookmarkDialogState = null
                                },
                            )
                        }
                        if (clearBrowsingDataDialogOpen) {
                            ClearBrowsingDataDialog(
                                onDismiss = { clearBrowsingDataDialogOpen = false },
                                onClear = { history, cookies, cache ->
                                    clearBrowsingData(history, cookies, cache)
                                    Toast.makeText(
                                        requireContext(),
                                        R.string.clear_data_cleared_toast,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                            )
                        }
                        if (showTranslateLanguageDialog) {
                            TranslateLanguageDialog(
                                onDismiss = { showTranslateLanguageDialog = false },
                                onLanguageSelected = { code ->
                                    showTranslateLanguageDialog = false
                                    translateCurrentPage(code)
                                },
                            )
                        }
                    },
                    tabsOverlay = {
                        TabsListOverlay(
                            visible = tabsOverlayVisible,
                            tabs = tabsOverlaySnapshot,
                            currentTabId = tabs.getOrNull(currentTabIndex)?.id,
                            onSwitch = { id ->
                                val index = tabs.indexOfFirst { it.id == id }
                                if (index != -1) switchToTab(index)
                                hideTabsOverlay()
                            },
                            onClose = { id ->
                                val index = tabs.indexOfFirst { it.id == id }
                                // Last tab -> tray closes right after (no snackbar to host Undo).
                                if (index != -1) closeTab(index, recordUndo = tabs.size > 1)
                                refreshTabsOverlaySnapshot()
                            },
                            // Chrome stays in the tab switcher after "Close all"
                            // and offers Undo, so the tray is NOT hidden here.
                            onCloseAll = { closeAllTabs(recordUndo = true) },
                            undoCount = closedBatchCount,
                            undoEvent = closedBatchEvent,
                            onUndo = ::undoClosedTabs,
                            onUndoExpired = ::commitClosedBatch,
                            onAddNew = {
                                addNewTab()
                                hideTabsOverlay()
                            },
                            onAddIncognito = {
                                addNewTab(private = true)
                                hideTabsOverlay()
                            },
                            onDismiss = ::hideTabsOverlay,
                        )
                    },
                )
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Before any tab loads, so the first request already goes through Private DNS.
        PrivateDns.apply(requireContext())
        IncognitoSession.purgeStale()
        setupSpeedDial()
        IncognitoNotification.closeTabs = ::closeIncognitoTabs
        pip = PipController(requireActivity(), ::pipState, ::onMediaCommand, ::onPipModeChanged).also { it.attach() }
        updateTabsCount()
        view.post {
            val currentTab = tabs.getOrNull(currentTabIndex)
            if (currentTab?.url.isNullOrBlank()) {
                showSpeedDial()
            } else {
                activateTab(currentTabIndex, previousView = null)
            }
            if (IncognitoNotification.closeRequested) {
                IncognitoNotification.closeRequested = false
                closeIncognitoTabs()
            }
        }
    }

    /**
     * Chromium's WebView cookie store is written lazily -- it can still be
     * sitting in an in-memory buffer, not yet on disk, when Android kills
     * a backgrounded app's process (common on battery-aggressive OEM
     * skins). Without an explicit flush here, a session cookie set moments
     * earlier (e.g. finishing a Google sign-in) can simply vanish the next
     * time the app is opened, looking like "it didn't stay logged in" even
     * though the sign-in itself worked fine.
     */
    override fun onPause() {
        super.onPause()
        com.invictus.xmd.domain.browser.WebDebugLog.media("app onPause")
        // Still resumed activity: the user switched to another of the app's tabs, not away from the app.
        if (activity?.lifecycle?.currentState == Lifecycle.State.RESUMED) {
            browserInFront = false
            pip?.update()
        }
        CookieManager.getInstance().flush()
        // Normally the controls already exist (made when playback began). This covers a start that
        // Android refused earlier; the app is still visible here, so it is allowed now.
        if (mediaPlayingCached && activity?.isChangingConfigurations != true) startMediaControls()
    }

    // ── Background playback: only while media is really playing ──────────────
    // Pages report audible playback through [MediaBridge] (see BackgroundPlaybackScript), so nothing
    // polls: work only happens when a page's media starts or stops.

    // "tabId:frameId" of every frame currently playing audibly (iframes report separately).
    private val playingFrames = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    @Volatile private var mediaPlayingCached = false
    // What each frame that has played reported, and the one the notification controls ("tabId:frameId").
    private val frameMedia = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var activeMediaKey: String? = null
    /** Pause was asked for by the controls themselves, so show it without waiting. */
    private var pausedFromControls = false
    /** A delayed redraw (short pause) or removal (player gone) of the media controls. */
    private var mediaSettleJob: Job? = null

    // Passkey requests are answered by PasskeyHookScript; this offers to continue in a browser that can do them.
    private val passkeyPromptedHosts = mutableSetOf<String>()

    private inner class PasskeyBridge {
        @JavascriptInterface
        fun requested() {
            view?.post { offerPasskeyInOtherBrowser() }
        }
    }

    private fun offerPasskeyInOtherBrowser() {
        if (!isAdded) return
        val url = tabs.getOrNull(currentTabIndex)?.url?.takeIf { it.startsWith("http", ignoreCase = true) } ?: return
        val host = runCatching { android.net.Uri.parse(url).host }.getOrNull().orEmpty()
        if (!passkeyPromptedHosts.add(host)) return
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle(R.string.passkey_prompt_title)
            .setMessage(R.string.passkey_prompt_message)
            .setPositiveButton(R.string.passkey_open_in_browser) { _, _ -> openInPasskeyBrowser(url) }
            .setNegativeButton(R.string.passkey_not_now, null)
            .show()
    }

    private fun openInPasskeyBrowser(url: String) {
        val ctx = context ?: return
        val pm = ctx.packageManager
        val candidates = pm.queryIntentActivities(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com")),
            android.content.pm.PackageManager.MATCH_ALL,
        ).map { it.activityInfo.packageName }.filter { it != ctx.packageName }.distinct()
        val target = candidates.firstOrNull { it == "com.android.chrome" } ?: candidates.firstOrNull()
        if (target == null) {
            android.widget.Toast.makeText(ctx, R.string.passkey_no_browser, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        runCatching {
            startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).setPackage(target)
            )
        }.onFailure {
            android.widget.Toast.makeText(ctx, R.string.passkey_no_browser, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    // Not registered in private tabs. See AutofillAssistScript.
    private inner class AutofillBridge {
        @JavascriptInterface
        fun loginSubmitted() {
            // Single-page logins never reload: finish the autofill session ourselves so the service can offer
            // to save the password. A normal page load already does this; a second commit is harmless.
            view?.postDelayed({
                runCatching {
                    context?.getSystemService(android.view.autofill.AutofillManager::class.java)?.takeIf { it.isEnabled }?.commit()
                }
            }, 150)
        }
    }

    // Feeds the ad blocker's page agent (assets/adblock_agent.js); called on a WebView thread, lookups only.
    private class CosmeticBridge(
        private val context: android.content.Context,
        private val tabHost: () -> String?,
    ) {
        @JavascriptInterface
        fun forHost(host: String?): String = runCatching { AdBlocker.cosmeticJson(host) }.getOrDefault("")

        /** The element picker saving (or undoing) a `host##selector` rule; needs the picker's one-time token. */
        @JavascriptInterface
        fun userRule(token: String?, host: String?, selector: String?, add: Boolean): Boolean =
            runCatching { AdBlocker.pickerRule(context, token, tabHost(), host, selector, add) }.getOrDefault(false)

        @JavascriptInterface
        fun forNames(host: String?, classes: String?, ids: String?): String =
            runCatching { AdBlocker.cosmeticNamesCss(host, classes, ids) }.getOrDefault("")
    }

    private inner class PullBridge {
        @JavascriptInterface
        fun report(state: String) = pullRefreshGate.onPageReport(state)
    }

    private inner class MediaBridge(private val tabId: Long) {
        @JavascriptInterface
        fun enabled(): Boolean = BackgroundPlaybackScript.active()

        @JavascriptInterface
        fun debug(): Boolean = com.invictus.xmd.domain.browser.WebDebugLog.tracing()

        @JavascriptInterface
        fun log(text: String) = com.invictus.xmd.domain.browser.WebDebugLog.media("page ${text.take(380)}")

        @JavascriptInterface
        fun videoRect(frameId: String, rect: String) {
            val key = "$tabId:${frameId.take(32)}"
            if (rect.isEmpty()) videoRects.remove(key) else videoRects[key] = rect.take(64)
            view?.post { if (key == activeMediaKey) pip?.update() }
        }

        @JavascriptInterface
        fun setPlayingFrame(frameId: String, playing: Boolean, info: String) {
            // Called on a WebView thread.
            val key = "$tabId:${frameId.take(32)}"
            if (info.isEmpty()) frameMedia.remove(key) else frameMedia[key] = info.take(4096)
            if (playing) {
                if (playingFrames.add(key)) {
                    activeMediaKey = key
                }
            } else {
                playingFrames.remove(key)
            }
            view?.post { onMediaState() }
        }
    }

    private fun clearTabPlayback(tabId: Long) {
        playingFrames.removeAll { it.startsWith("$tabId:") }
        frameMedia.keys.removeAll { it.startsWith("$tabId:") }
        videoRects.keys.removeAll { it.startsWith("$tabId:") }
        onMediaState()
    }

    private fun currentNowPlaying(): com.invictus.xmd.service.NowPlaying {
        val key = activeMediaKey
        val tab = tabs.find { it.id == key?.substringBefore(':')?.toLongOrNull() }
        val info = key?.let { frameMedia[it] }?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
        // Private tabs: nothing about the page goes to the notification or lock screen.
        val incognito = tab?.isPrivate == true
        return com.invictus.xmd.service.NowPlaying(
            title = if (incognito) null else info?.optString("t")?.ifBlank { null } ?: tab?.title,
            artist = if (incognito) null else info?.optString("a")?.ifBlank { null },
            artworkUrl = if (incognito) null else info?.optString("i")?.ifBlank { null },
            playing = mediaPlayingCached,
            hasPrev = info?.optBoolean("p") == true,
            hasNext = info?.optBoolean("n") == true,
        )
    }

    /** Play / pause / next / previous from the notification, lock screen or headset. */
    private fun onMediaCommand(command: String) {
        val key = activeMediaKey ?: return
        com.invictus.xmd.domain.browser.WebDebugLog.media("app command $command background=${BackgroundPlaybackScript.active()}")
        if (command == "pause") pausedFromControls = true else if (command == "play") pausedFromControls = false
        sendToFrame(key, command)
    }

    private fun sendToFrame(key: String, command: String) {
        val tabId = key.substringBefore(':').toLongOrNull() ?: return
        val webView = webViews[tabId] ?: return
        val frame = org.json.JSONObject.quote(key.substringAfter(':'))
        webView.evaluateJavascript(
            "window.__xmdMediaCmd&&window.__xmdMediaCmd($frame,${org.json.JSONObject.quote(command)})",
            null,
        )
    }

    /**
     * Keeps the media controls in step with the pages. They appear as soon as something plays (with
     * Background playback on), stay while paused, and go away once the player's tab or page is gone.
     */
    private fun onMediaState() {
        val playingBefore = mediaPlayingCached
        mediaPlayingCached = playingFrames.isNotEmpty()
        if (playingBefore != mediaPlayingCached) com.invictus.xmd.domain.browser.WebDebugLog.media("app playing=$mediaPlayingCached")
        if (playingBefore && !mediaPlayingCached) stoppedPlayingAt = android.os.SystemClock.uptimeMillis()
        if (view == null) return
        // After the active player is settled below, so the PiP buttons match it.
        view?.post {
            // A new page or player while in the window needs enlarging again.
            if (inlinePip && mediaPlayingCached) focusPipVideo()
            if (mediaPlayingCached && activity?.isInPictureInPictureMode == true) holdSitePause(true)
            pip?.update()
        }
        mediaSettleJob?.cancel()
        mediaSettleJob = null
        // Control whatever is audible if the current player went quiet and another one is playing.
        if (mediaPlayingCached && activeMediaKey?.let { it in playingFrames } != true) activeMediaKey = playingFrames.firstOrNull()
        val playerGone = activeMediaKey?.let { !frameMedia.containsKey(it) } != false

        if (mediaPlayingCached) {
            pausedFromControls = false
            if (com.invictus.xmd.service.BackgroundPlaybackService.isActive) redrawMediaControls()
            else startMediaControls()
            return
        }
        if (!com.invictus.xmd.service.BackgroundPlaybackService.isActive) return
        if (!playerGone && pausedFromControls) {
            redrawMediaControls()
            return
        }
        val appContext = context?.applicationContext ?: return
        // Buffering and track changes look like a pause or a lost player for a moment: wait before acting.
        mediaSettleJob = viewLifecycleOwner.lifecycleScope.launch {
            if (playerGone) {
                delay(MEDIA_GONE_GRACE_MS)
                com.invictus.xmd.service.BackgroundPlaybackService.stop(appContext)
            } else {
                delay(MEDIA_PAUSE_SETTLE_MS)
                redrawMediaControls()
            }
        }
    }

    private fun startMediaControls() {
        if (!BackgroundPlaybackScript.active() || com.invictus.xmd.service.BackgroundPlaybackService.isActive) return
        val app = context?.applicationContext ?: return
        com.invictus.xmd.service.BackgroundPlaybackService.commandHandler = ::onMediaCommand
        com.invictus.xmd.service.BackgroundPlaybackService.nowPlaying = currentNowPlaying()
        com.invictus.xmd.service.BackgroundPlaybackService.start(app)
    }

    private fun redrawMediaControls() {
        com.invictus.xmd.service.BackgroundPlaybackService.nowPlaying = currentNowPlaying()
        com.invictus.xmd.service.BackgroundPlaybackService.refresh()
    }

    private fun stopMediaControls() {
        mediaSettleJob?.cancel()
        mediaSettleJob = null
        pausedFromControls = false
        context?.applicationContext?.let { com.invictus.xmd.service.BackgroundPlaybackService.stop(it) }
    }

    override fun onDestroyView() {
        IncognitoSession.onScreen = false
        IncognitoNotification.closeTabs = null
        restoreFromPip()
        pip?.detach()
        pip = null
        // Leaving the app for good takes the tabs with it.
        if (activity?.isFinishing == true) IncognitoNotification.cancel(requireContext())
        activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        stopMediaControls()
        playingFrames.clear()
        frameMedia.clear()
        activeMediaKey = null
        mediaPlayingCached = false
        com.invictus.xmd.service.BackgroundPlaybackService.commandHandler = null
        suggestJob?.cancel()
        tabs.toList().forEach(::destroyTabWebView)
        tabThumbnails.values.forEach { it.recycle() }
        tabThumbnails.clear()
        fullscreenView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
        }
        fullscreenCallback?.onCustomViewHidden()
        fullscreenView = null
        fullscreenCallback = null
        setImmersiveMode(false)
        super.onDestroyView()
    }

    /**
     * Chrome-style pull-to-refresh: only fires when the drag starts with the
     * page and any inner scroller under the finger at the top (see
     * [com.invictus.xmd.domain.browser.PullRefreshGate]). Replaces the old dedicated reload
     * button; manual reload also still available via the overflow menu's
     * "Refresh" item (see MainActivity.openBrowserMenu -> reloadActiveTab()).
     */
    private fun setupPullToRefresh() {
        webViewSwipeRefresh.setColorSchemeColors(
            resolveCurrentXmdColorScheme(requireContext()).primary.toArgb()
        )
        (webViewSwipeRefresh as? PullRefreshLayout)?.gate = pullRefreshGate
        webViewSwipeRefresh.setOnChildScrollUpCallback { _, _ ->
            pullRefreshGate.blocksPull(
                rootScrolled = webViewFor(tabs.getOrNull(currentTabIndex))?.canScrollVertically(-1) == true,
                now = android.os.SystemClock.uptimeMillis(),
            )
        }
        webViewSwipeRefresh.setOnRefreshListener {
            val webView = webViewFor(tabs.getOrNull(currentTabIndex))
            if (webView == null) {
                webViewSwipeRefresh.isRefreshing = false
            } else {
                webView.reload()
            }
        }
    }

    private fun reloadActiveTab() {
        webViewFor(tabs.getOrNull(currentTabIndex))?.reload()
    }

    private fun toggleDesktopModeForCurrentTab() = toggleDesktopMode()

    /** Overflow menu's "Clear browsing data" dialog result. Cache/cookies
     *  are cleared through every currently-live WebView (any tab whose
     *  WebView has been torn down by LRU eviction has nothing left to
     *  clear anyway) since there's no single global handle for either --
     *  each WebView instance owns its own cache, though the cookie jar
     *  itself is shared, so clearing it once via any instance is enough. */
    private fun clearBrowsingData(clearHistory: Boolean, clearCookies: Boolean, clearCache: Boolean) {
        if (clearHistory) HistoryRepository.clearAll()
        if (clearCache) {
            tabs.mapNotNull { webViewFor(it) }.forEach { it.clearCache(true) }
        }
        if (clearCookies) {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            tabs.mapNotNull { webViewFor(it) }.forEach {
                android.webkit.WebStorage.getInstance().deleteAllData()
                it.clearFormData()
            }
        }
    }

    /** Home button: returns the *current* tab to the configured home page
     *  (Settings.homePageUrl()) -- unlike New Tab, which opens an
     *  additional tab, this reuses the existing tab slot instead of growing
     *  the tab count. Default/SPEED_DIAL and a blank custom URL both fall
     *  back to the original behavior of showing the bookmarks/shortcuts
     *  grid; any other choice loads that URL the same way a typed address
     *  would. */
    private fun goHome() {
        val tab = tabs.getOrNull(currentTabIndex) ?: return
        val homeUrl = Settings.homePageUrl()
        if (homeUrl == null) {
            resetTabToBlank(tab)
            showSpeedDial()
        } else {
            loadUrl(homeUrl)
        }
    }

    // ── WebView pool ─────────────────────────────────────────────────────

    private fun isCurrentTab(tab: BrowserTab): Boolean = tabs.getOrNull(currentTabIndex)?.id == tab.id

    private fun touchLru(id: Long) {
        tabAccessOrder.remove(id)
        tabAccessOrder.add(id)
    }

    /** Returns [tab]'s live WebView, creating (or restoring) it if needed. */
    private fun ensureWebView(tab: BrowserTab): WebView {
        webViews[tab.id]?.let { touchLru(tab.id); return it }

        val wv = object : WebView(requireContext()) {
            // With Background playback on, never tell Chromium the window was
            // hidden -- that is what pauses media when the app is minimized.
            override fun onWindowVisibilityChanged(visibility: Int) {
                com.invictus.xmd.domain.browser.WebDebugLog.media("app webview windowVisibility=$visibility")
                if (visibility != View.VISIBLE && BackgroundPlaybackScript.active()) return
                super.onWindowVisibilityChanged(visibility)
            }
        }.apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            alpha = 0f
            visibility = View.GONE
        }
        if (tab.isPrivate) IncognitoSession.attach(wv) // before anything else touches this WebView
        configureWebView(wv, tab)
        webViewContainer.addView(wv)
        webViews[tab.id] = wv
        touchLru(tab.id)
        evictIfNeeded()
        return wv
    }

    /** Tears down [tab]'s WebView, snapshotting its state first so a later
     *  visit can restore instantly instead of reloading from the network. */
    private fun destroyTabWebView(tab: BrowserTab) {
        tabAccessOrder.remove(tab.id)
        playingFrames.removeAll { it.startsWith("${tab.id}:") }
        frameMedia.keys.removeAll { it.startsWith("${tab.id}:") }
        mediaPlayingCached = playingFrames.isNotEmpty()
        // The tab being controlled is gone (closed or evicted): there is nothing left to resume.
        if (activeMediaKey?.startsWith("${tab.id}:") == true) {
            activeMediaKey = playingFrames.firstOrNull()
            if (mediaPlayingCached) redrawMediaControls() else stopMediaControls()
        }
        val wv = webViews[tab.id] ?: return
        if (!tab.isPrivate) {
            val bundle = android.os.Bundle()
            if (wv.saveState(bundle) != null) webViewStates[tab.id] = bundle
        }
        webViewContainer.removeView(wv)
        webFileChooser.cancel(wv)
        wv.stopLoading()
        // Only with an isolated profile: otherwise the cache is shared with normal tabs.
        if (tab.isPrivate && IncognitoSession.cookies != null) wv.clearCache(true)
        wv.destroy()
        webViews.remove(tab.id)
    }

    /** Never evicts the currently active tab, even if it's the oldest entry. */
    private fun evictIfNeeded() {
        val currentId = tabs.getOrNull(currentTabIndex)?.id
        while (tabAccessOrder.size > MAX_LIVE_WEBVIEWS) {
            val victimId = tabAccessOrder.firstOrNull { it != currentId } ?: break
            val victim = tabs.find { it.id == victimId }
            if (victim != null) destroyTabWebView(victim) else tabAccessOrder.remove(victimId)
        }
    }

    /** Fully resets [tab] to a blank "New tab" state, tearing down its WebView. */
    private fun resetTabToBlank(tab: BrowserTab) {
        destroyTabWebView(tab)
        tab.url = null
        tab.title = "New tab"
        webViewStates.remove(tab.id)
        tab.isLoading = false
        tab.progress = 0
    }

    @SuppressLint("SetJavaScriptEnabled")
    /**
     * "Force dark mode" (Browser settings). Algorithmic darkening is the modern
     * path (needs the app theme to be dark, which is the app default); the legacy
     * force-dark switch is also set so it still works on the Light app theme and
     * on older WebViews. Safe to call repeatedly / on live WebViews.
     */
    @Suppress("DEPRECATION")
    private fun applyForceDark(webView: WebView) {
        val enabled = Settings.browserForceDark()
        runCatching {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.ALGORITHMIC_DARKENING)) {
                androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, enabled)
            }
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.FORCE_DARK)) {
                androidx.webkit.WebSettingsCompat.setForceDark(
                    webView.settings,
                    if (enabled) androidx.webkit.WebSettingsCompat.FORCE_DARK_ON
                    else androidx.webkit.WebSettingsCompat.FORCE_DARK_OFF,
                )
            }
            // "Smart" mode: a page that ships its own dark theme (prefers-color-scheme / color-scheme) keeps
            // it instead of being darkened a second time, which is what produced washed-out or mixed pages.
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.FORCE_DARK_STRATEGY)) {
                androidx.webkit.WebSettingsCompat.setForceDarkStrategy(
                    webView.settings,
                    androidx.webkit.WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING,
                )
            }
        }
        // Whatever the page leaves unpainted (not-yet-rasterised tiles while scrolling, overscroll, gaps
        // between sections, the frame before first paint) shows the WebView's own background. White there
        // read as "white patches" in dark mode, so match the app's dark surface while Force dark is on.
        webView.setBackgroundColor(
            when {
                !enabled -> android.graphics.Color.WHITE
                Settings.isAmoledMode() -> android.graphics.Color.BLACK
                else -> 0xFF121212.toInt()
            },
        )
    }

    /**
     * Turns on WebAuthn (window.PublicKeyCredential is undefined in a plain WebView, and GitHub then
     * hides its "Continue with Google / Apple / passkey" block). Returns true when passkeys can really
     * be used: Android 14+, where FOR_BROWSER hands the site's origin to Credential Manager (needs
     * CREDENTIAL_MANAGER_SET_ORIGIN, see the manifest). Older versions stay on FOR_APP, because there
     * only Google-allowlisted browsers may sign for other sites.
     * Reflection keeps this compiling regardless of the androidx.webkit opt-in annotations.
     */
    private fun enablePasskeys(webView: WebView): Boolean = runCatching {
        if (!androidx.webkit.WebViewFeature.isFeatureSupported("WEB_AUTHENTICATION")) return false
        val forBrowser = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val cls = androidx.webkit.WebSettingsCompat::class.java
        val level = cls.getField(
            if (forBrowser) "WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER" else "WEB_AUTHENTICATION_SUPPORT_FOR_APP"
        ).getInt(null)
        cls.getMethod("setWebAuthenticationSupport", WebSettings::class.java, Int::class.javaPrimitiveType)
            .invoke(null, webView.settings, level)
        forBrowser
    }.getOrDefault(false)

    private fun configureWebView(webView: WebView, tab: BrowserTab) {
        webView.addJavascriptInterface(MediaBridge(tab.id), "XmdMedia")
        webView.addJavascriptInterface(PasskeyBridge(), "XmdPasskey")
        webView.addJavascriptInterface(PullBridge(), "XmdPull")
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                webView, com.invictus.xmd.domain.browser.PullRefreshScript.SCRIPT, setOf("*"),
            )
        }
        // Ad blocker page agent: element hiding, procedural rules and scriptlets, in every frame.
        runCatching {
            val agent = AdBlocker.agentScript(webView.context)
            if (agent != null &&
                androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)
            ) {
                webView.addJavascriptInterface(
                    CosmeticBridge(webView.context.applicationContext) {
                        runCatching { android.net.Uri.parse(tab.url).host }.getOrNull()
                    },
                    "XmdCosmetic",
                )
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(webView, agent, setOf("*"))
            }
        }
        // Where real passkeys can't work (Android 13 and older, old WebView), answer passkey requests
        // ourselves and offer another browser.
        if (!enablePasskeys(webView)) {
            runCatching {
                if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                        webView, com.invictus.xmd.domain.browser.PasskeyHookScript.script(), setOf("*")
                    )
                }
            }
        }
        if (!tab.isPrivate) {
            webView.addJavascriptInterface(AutofillBridge(), "XmdAutofill")
            runCatching {
                if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                        webView, com.invictus.xmd.domain.browser.AutofillAssistScript.script(), setOf("*")
                    )
                }
            }
        }
        // Background playback script at document start in every frame (embedded players live in iframes);
        // it switches itself off unless the setting is on. onPageStarted still injects it as a fallback.
        runCatching {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(webView, BackgroundPlaybackScript.script(), setOf("*"))
            }
        }
        // GIF comments on YouTube (see CommentGifScript); it has to wrap fetch before the page runs.
        runCatching {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(webView, CommentGifScript.SCRIPT, CommentGifScript.ORIGINS)
            }
        }
        // In-page media detection (see MEDIA_SNIFF_SCRIPT). Needs both features; older WebViews
        // just keep the URL-based sniffing.
        runCatching {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT) &&
                androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.WEB_MESSAGE_LISTENER)
            ) {
                androidx.webkit.WebViewCompat.addWebMessageListener(webView, "XmdSniff", setOf("*")) { _, message, _, _, _ ->
                    onPageMediaReport(tab, message.data)
                }
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(webView, MEDIA_SNIFF_SCRIPT, setOf("*"))
            }
        }
        webView.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            if (!isCurrentTab(tab)) return@setOnScrollChangeListener
            val dy = scrollY - oldScrollY
            val now = android.os.SystemClock.uptimeMillis()
            // The bar resizes the WebView when it toggles, which can echo back
            // as a small scroll -- ignore scroll events right after a toggle.
            if (now - lastBottomBarToggleMs < 350L) return@setOnScrollChangeListener
            val wantVisible = when {
                scrollY <= 0 || dy < -24 -> true
                dy > 24 -> false
                else -> bottomBarScrollVisible
            }
            if (wantVisible != bottomBarScrollVisible) {
                bottomBarScrollVisible = wantVisible
                lastBottomBarToggleMs = now
            }
        }
        // Let the system autofill service (Google, Bitwarden, Samsung Pass...)
        // see this WebView's login fields. Incognito tabs opt out so
        // credentials typed there are never offered for saving.
        webView.importantForAutofill = if (tab.isPrivate) {
            View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_AUTOFILL_YES
        }
        webView.settings.javaScriptEnabled = true
        applyForceDark(webView)
        webView.settings.domStorageEnabled = true
        webView.settings.databaseEnabled = true
        // Pinch-to-zoom: builtInZoomControls actually enables the pinch
        // gesture itself (it's not just "show the +/- buttons" despite the
        // name); displayZoomControls=false just hides those on-screen
        // +/- buttons so pinch is the only visible way to zoom, matching
        // every normal mobile browser.
        webView.settings.setSupportZoom(true)
        webView.settings.builtInZoomControls = true
        webView.settings.displayZoomControls = false
        // Android's WebView default (true): <video>/<audio> only start after a
        // real tap on the player, so pages can't autoplay media on their own
        // (reels, preview clips, ad videos). Keep it that way -- playback
        // should only begin when the user asks for it.
        webView.settings.mediaPlaybackRequiresUserGesture = true
        // LOAD_DEFAULT: serve straight from cache whenever the cached
        // response is still valid per its own headers, only hitting the
        // network for stuff that's actually stale -- cache-first without
        // risking served-stale content on pages that opt out via headers.
        webView.settings.cacheMode = WebSettings.LOAD_DEFAULT
        webView.settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

        if (tab.isPrivate) {
            // Incognito has its own jar (IncognitoSession). Where WebView can't do that, keep
            // this tab away from the shared persistent jar by switching cookies off.
            if (IncognitoSession.cookies == null) CookieManager.getInstance().setAcceptCookie(false)
        } else {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        }

        webView.settings.setSupportMultipleWindows(true)

        webView.addJavascriptInterface(VideoBridge(tab), "XmdVideo")
        // WebView adds X-Requested-With: <package> to every request, which Google's
        // sign-in treats as an embedded-app signal. Send it to no origin.
        runCatching {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                androidx.webkit.WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webView.settings, emptySet())
            }
        }
        applyDesktopMode(webView, tab.isDesktopMode)

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Main) {
                if (!isAdded) return@launch
                if (url.isNullOrBlank() || !com.invictus.xmd.utils.UrlUtils.isValidUrl(url)) return@launch

                // If this tab was opened as a popup / new window solely for a download (never loaded an actual page),
                // close this empty tab immediately so it does not show up!
                val isPopup = !webView.canGoBack() && (webView.originalUrl == null || tab.url == null || tab.openedBy != null)
                if (isPopup) {
                    val tabIndex = tabs.indexOfFirst { it.id == tab.id }
                    if (tabIndex >= 0) {
                        closeTab(tabIndex)
                    }
                }
                val request = downloadInterceptor.getWebRequestOrDefault(
                    cookies = cookiesFor(tab),
                    url = url,
                    userAgent = userAgent ?: webView.settings.userAgentString,
                    page = webView.originalUrl ?: tab.openedByUrl ?: tab.url
                )
                // The page's own download handled here -> drop the same file from the detected-videos list.
                val dupKey = MediaSniffer.normalizedKey(MediaSniffer.Sniffed(request.url, MediaSniffer.Kind.DIRECT_VIDEO))
                if (tab.sniffedMedia.remove(dupKey) != null) updateSniffedMediaFab(tab)
                com.invictus.xmd.domain.download.DownloadEngine.browserUserAgent =
                    (userAgent ?: webView.settings.userAgentString)?.takeIf { it.isNotBlank() }
                onWebViewDownloadRequested(
                    url = request.url,
                    contentDisposition = contentDisposition,
                    mimeType = mimeType,
                    pageUrl = request.page ?: tab.url
                )
            }
        }


        // Chrome-style long-press menu on links/images. hitTestResult never
        // carries the touch coordinates itself, so a lightweight touch
        // listener tracks the last down-point purely to anchor the menu
        // where the finger actually was; it never consumes the event
        // (always returns false) so normal scrolling/tapping/scrubbing is
        // completely untouched. Raw (screen) coordinates, not view-local --
        // see showLinkContextMenu() for why, now that the menu itself lives
        // in browserDialogHost (a different view in the hierarchy than
        // webView) instead of the old invisible-anchor-View-in-
        // webViewContainer trick.
        var lastTouchRawX = 0f
        var lastTouchRawY = 0f
        webView.setOnTouchListener { _, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                lastTouchRawX = event.rawX
                lastTouchRawY = event.rawY
            }
            if (event.actionMasked == android.view.MotionEvent.ACTION_UP) {
                lastUserTapUptimeMs = android.os.SystemClock.uptimeMillis()
            }
            false
        }
        webView.setOnLongClickListener {
            val result = webView.hitTestResult
            showLinkContextMenu(result, lastTouchRawX, lastTouchRawY)
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                tab.url = url
                tab.isLoading = true
                if (!tab.isPrivate) com.invictus.xmd.utils.AppLog.add("nav", "$url")
                tab.progress = 0
                tab.sniffedMedia.clear()
                tab.sniffSeen.clear()
                tab.sniffEpoch++
                tab.sniffPending.set(0)
                externalPlayerHandledSrcs.clear()
                videoFallback = null
                view.evaluateJavascript(VIDEO_ERROR_SCRIPT, null)
                // Old WebViews without document-start support; the script ignores a second run.
                view.evaluateJavascript(com.invictus.xmd.domain.browser.PullRefreshScript.SCRIPT, null)
                if (tab.isDesktopMode) view.evaluateJavascript(DESKTOP_MODE_SCRIPT, null)
                // A popup tab that was opened straight onto an ad page: close it.
                if (tab.openedBy != null && url != null && isBlockedPopupTarget(tab, url)) {
                    view.stopLoading()
                    view.post { closeBlockedPopupTab(tab) }
                    return
                }
                // Has to run from here, not onPageFinished -- needs to land
                // before the new page's own scripts read document.hidden or
                // attach their own visibilitychange listener. See
                // BackgroundPlaybackScript's doc comment.
                clearTabPlayback(tab.id) // a new page starts silent
                // Fallback for WebViews without document-start scripts; the script runs only once per page.
                if (CommentGifScript.isYoutubePage(url)) view.evaluateJavascript(CommentGifScript.SCRIPT, null)
                if (Settings.backgroundPlaybackEnabled()) {
                    view.evaluateJavascript(BackgroundPlaybackScript.script(), null)
                }
                if (isCurrentTab(tab)) {
                    navCanGoForward = view.canGoForward()
                    navCanGoBack = view.canGoBack()
                    bottomBarScrollVisible = true
                    toolbarProgress = 0
                    toolbarProgressVisible = true
                    // Don't refill the box while the user is typing/has it cleared.
                    if (!addressBarFocused) addressBarText = url.orEmpty()
                    // Warm the favicon cache now so the address-bar info row shows it instantly.
                    url?.let { u ->
                        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                            com.invictus.xmd.utils.FaviconLoader.load(u, fast = true)
                        }
                    }
                    updateSecurityIcon(tab)
                    updateBookmarkStar(tab)
                    clearDetectedLink()
                    updateSniffedMediaFab(tab)
                }
            }

            /**
             * Single-page sites (Instagram, X, YouTube-style feeds) change the page with history.pushState and
             * never fire onPageStarted, so the detections of the previous video stayed on screen until a manual
             * reload. A new URL here (full loads already reset in onPageStarted, which set tab.url first) means a
             * new page: drop the old detections and let the in-page script report what is on screen now.
             */
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (url == null || isReload) return
                if (url.substringBefore('#') == tab.url?.substringBefore('#')) return
                tab.url = url
                tab.sniffedMedia.clear()
                tab.sniffSeen.clear()
                tab.sniffEpoch++
                tab.sniffPending.set(0)
                view.evaluateJavascript("window.__xmdSniffReset&&window.__xmdSniffReset()", null)
                if (isCurrentTab(tab)) {
                    // Single-page sites change the URL without onPageStarted: keep lock and star in step.
                    updateSecurityIcon(tab)
                    updateBookmarkStar(tab)
                    updateSniffedMediaFab(tab)
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                tab.isLoading = false
                view.evaluateJavascript(VIDEO_ERROR_SCRIPT, null)
                if (tab.isDesktopMode) view.evaluateJavascript(DESKTOP_MODE_SCRIPT, null)
                val title = view.title?.takeIf { t -> t.isNotBlank() } ?: url.orEmpty()
                tab.url = url
                tab.title = title
                maybeUpdateShortcutAfterRedirect(tab, url)
                if (!tab.isPrivate && !url.isNullOrBlank() && url.startsWith("http")) {
                    HistoryRepository.record(url, title)
                }
                if (isCurrentTab(tab)) {
                    navCanGoForward = view.canGoForward()
                    navCanGoBack = view.canGoBack()
                    toolbarProgressVisible = false
                    webViewSwipeRefresh.isRefreshing = false
                    hideNavLoadingVeil()
                    updateSecurityIcon(tab)
                    updateBookmarkStar(tab)
                    url?.let { checkPageForLinks(it) }
                }
            }

            // Safety net: if a navigation fails outright (no connectivity, bad
            // host, etc.) onPageFinished still fires afterwards for the failed
            // load in practice, but hiding here too means the veil can never
            // get stuck up on an error path.
            override fun onReceivedHttpError(
                view: WebView,
                request: android.webkit.WebResourceRequest,
                errorResponse: android.webkit.WebResourceResponse
            ) {
                com.invictus.xmd.domain.browser.WebDebugLog.add("HTTP ${errorResponse.statusCode} main=${request.isForMainFrame} ${request.url}", !tab.isPrivate)
            }

            override fun onReceivedError(
                view: WebView,
                request: android.webkit.WebResourceRequest,
                error: android.webkit.WebResourceError
            ) {
                com.invictus.xmd.domain.browser.WebDebugLog.add("ERR ${error.errorCode} ${error.description} main=${request.isForMainFrame} ${request.url}", !tab.isPrivate)
                tab.isLoading = false
                if (request.isForMainFrame && isCurrentTab(tab)) {
                    hideNavLoadingVeil()
                    webViewSwipeRefresh.isRefreshing = false
                }
            }

            /**
             * Pages (FB/Instagram/WhatsApp/etc.) love redirecting to a
             * non-http deep-link scheme -- `fb://native_post/...`,
             * `intent://applink.instagram.com/...#Intent;...;end`,
             * `whatsapp://`, `market://`, `upi://`, `mailto:`, `tel:` -- meant
             * to hand off to that app's native handler. WebView has no idea
             * what to do with those itself and fails hard with
             * net::ERR_UNKNOWN_URL_SCHEME ("Web page not available"). Only
             * plain http/https is left for WebView to load normally; every
             * other scheme is resolved to a real Intent and fired at
             * whatever app on the device claims it, so the same links behave
             * the way they would in Chrome instead of dead-ending here.
             */
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: android.webkit.WebResourceRequest
            ): Boolean {
                val uri = request.url
                val scheme = uri.scheme?.lowercase()
                if (scheme == "http" || scheme == "https") {
                    if (request.isForMainFrame && request.hasGesture()) tab.pendingShortcutId = null
                    // Popup tabs opened onto ad pages, and script-driven redirects
                    // (no user gesture) into ad hosts, are refused here.
                    if (request.isForMainFrame && (tab.openedBy != null || !request.hasGesture())) {
                        if (isBlockedPopupTarget(tab, uri.toString())) {
                            if (tab.openedBy != null && view.copyBackForwardList().currentIndex <= 0) {
                                view.post { closeBlockedPopupTab(tab) }
                            }
                            return true
                        }
                    }
                    return false
                }

                try {
                    val intent = if (scheme == "intent") {
                        android.content.Intent.parseUri(uri.toString(), android.content.Intent.URI_INTENT_SCHEME)
                    } else {
                        android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
                    }
                    intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                    // Never let a deep link boomerang back into XMD itself.
                    intent.component = null
                    intent.selector = null

                    // Launch directly instead of pre-checking resolveActivity(): on Android 11+
                    // package visibility hides apps that XMD doesn't declare in <queries>, so
                    // the pre-check wrongly reported "no app" for custom schemes such as
                    // Morphe's "Open in Morphe" and silently did nothing (Chrome just launches).
                    try {
                        startActivity(intent)
                    } catch (_: android.content.ActivityNotFoundException) {
                        // No app installed to catch it (e.g. FB app absent).
                        // `intent://` links commonly carry a
                        // S.browser_fallback_url extra for exactly this case
                        // -- follow it so the user lands on the web version
                        // instead of a dead "page not available" screen.
                        val fallbackUrl = intent.getStringExtra("browser_fallback_url")
                        if (fallbackUrl != null) {
                            view.loadUrl(fallbackUrl)
                        } else {
                            android.widget.Toast.makeText(
                                requireContext(),
                                R.string.external_app_not_found,
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                } catch (e: Exception) {
                    // Malformed intent URI, or the resolved app rejected the
                    // launch -- nothing more we can do, just don't crash or
                    // fall through to WebView trying (and failing) to load it.
                }
                return true
            }

            /**
             * Passive media sniff -- runs on every GET request regardless of
             * the Private DNS/DoH setting below (unlike that path, this never
             * touches the network itself: pure URL-pattern matching against
             * MediaSniffer, so it's effectively free per call). Always
             * returns null after recording a match so the request continues
             * completely untouched -- this must never be the thing that
             * decides how a request is actually served.
             */
            /** A YouTube video embedded in a non-YouTube page (blog, forum...):
             *  recorded as a DASH-kind entry holding the watch URL, so the
             *  "video found" chip opens the same yt-dlp quality picker. */
            private fun youtubeEmbedSniffed(url: String): com.invictus.xmd.domain.browser.MediaSniffer.Sniffed? {
                if (!com.invictus.xmd.BuildConfig.HAS_YOUTUBE_SUPPORT) return null
                val watch = LinkParser.youtubeEmbedWatchUrl(url) ?: return null
                return com.invictus.xmd.domain.browser.MediaSniffer.Sniffed(
                    watch, com.invictus.xmd.domain.browser.MediaSniffer.Kind.DASH
                )
            }

            private fun sniffRequest(view: WebView, request: android.webkit.WebResourceRequest) {
                if (request.method != "GET") return
                val url = request.url.toString()
                val sniffed = com.invictus.xmd.domain.browser.MediaSniffer.classifyUrl(url)
                    ?: youtubeEmbedSniffed(url)
                    ?: return
                // YouTube embeds go straight to the yt-dlp flow; everything else is verified first.
                if (com.invictus.xmd.utils.LinkParser.isYoutubeLink(sniffed.url)) {
                    val key = com.invictus.xmd.domain.browser.MediaSniffer.normalizedKey(sniffed)
                    if (tab.sniffedMedia.put(key, sniffed) == null && isCurrentTab(tab)) {
                        view.post { updateSniffedMediaFab(tab) }
                    }
                } else {
                    submitSniffCandidate(tab, sniffed)
                }
            }

            /**
             * Ad blocking, download detection and media sniffing. Apart from blocked requests the
             * WebView always does the fetching itself; Private DNS is applied by PrivateDns.
             */
            override fun shouldInterceptRequest(
                view: WebView, request: android.webkit.WebResourceRequest
            ): android.webkit.WebResourceResponse? {
                // Cheapest possible check first, ahead of even the media
                // sniff -- the filter engine's in-memory lookup (host
                // index, URL tokens, request type, first/third party; see
                // AdBlocker.interceptResponse), no network, no DNS.
                // Applies regardless of method or DNS mode: an ad request
                // is an ad request whether it's a GET for an image or a
                // POST beacon. interceptResponse itself honors the
                // per-site allowlist (shields down for this page), so
                // that's not checked separately here. An empty 200
                // (rather than returning null and letting it 404/timeout
                // naturally) is what keeps pages from stalling on a
                // blocked request or logging it as a load failure.
                if (Settings.adblockEngineWanted()) {
                    if (request.isForMainFrame) {
                        // Only ever refuse a popup tab's landing page; normal
                        // top-level navigations are never blocked here.
                        if (tab.openedBy != null && isBlockedPopupTarget(tab, request.url.toString())) {
                            return android.webkit.WebResourceResponse(
                                "text/plain", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0))
                            )
                        }
                    } else {
                        val stub = AdBlocker.interceptResponse(request, tab.url)
                        if (stub != null) return stub
                    }
                }

                val pageUrl = request.requestHeaders?.entries?.firstOrNull {
                    it.key.equals("Referer", ignoreCase = true)
                }?.value ?: tab.openedByUrl ?: tab.url
                downloadInterceptor.interceptRequest(
                    com.invictus.xmd.domain.browser.WebRequest(
                        url = request.url.toString(),
                        headers = request.requestHeaders ?: emptyMap(),
                        page = pageUrl
                    )
                )

                sniffRequest(view, request)

                return null
            }
        }
        webView.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                handleWebPermissionRequest(request)
            }

            override fun onShowFileChooser(
                view: WebView,
                filePathCallback: android.webkit.ValueCallback<Array<android.net.Uri>>,
                fileChooserParams: FileChooserParams,
            ): Boolean = webFileChooser.show(view, filePathCallback, fileChooserParams)

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: android.webkit.GeolocationPermissions.Callback) {
                handleGeolocationRequest(origin, callback)
            }

            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                if (m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR ||
                    m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.WARNING) {
                    com.invictus.xmd.domain.browser.WebDebugLog.add("JS ${m.messageLevel()} ${m.message()} (${m.sourceId()}:${m.lineNumber()})", !tab.isPrivate)
                }
                return false
            }

            override fun onReceivedIcon(view: WebView, icon: android.graphics.Bitmap?) {
                val pageUrl = view.url ?: tab.url
                if (icon != null && pageUrl != null) {
                    com.invictus.xmd.utils.FaviconLoader.putQuick(pageUrl, icon)
                }
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                tab.progress = newProgress
                if (isCurrentTab(tab)) {
                    // Fade out the instant the bar hits 100%, rather than
                    // waiting for onPageFinished (which can lag behind on
                    // pages that keep loading subresources after DOM-ready).
                    if (newProgress >= 100) {
                        toolbarProgressVisible = false
                    } else {
                        toolbarProgress = newProgress
                        toolbarProgressVisible = true
                    }
                }
            }

            // HTML5 <video> going fullscreen (requestFullscreen(), or many
            // players' own fullscreen button) routes through here, not
            // through normal page layout -- without this override there is
            // no surface for WebView to actually render the fullscreen video
            // into, so playback silently never starts even after a real tap
            // on the player. view is the native video surface WebView built;
            // just needs a place to live and a way back out.
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullscreenView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                fullscreenView = view
                fullscreenCallback = callback
                val decor = requireActivity().window.decorView as ViewGroup
                decor.addView(
                    view,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                )
                setImmersiveMode(true)
                pip?.update()
            }

            override fun onHideCustomView() {
                val decor = requireActivity().window.decorView as ViewGroup
                fullscreenView?.let { decor.removeView(it) }
                fullscreenView = null
                fullscreenCallback?.onCustomViewHidden()
                fullscreenCallback = null
                setImmersiveMode(false)
                pip?.update()
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                if (view == null || resultMsg == null) return false
                val transport = (resultMsg.obj as? WebView.WebViewTransport) ?: return false
                val parentTab = tab
                val parentUrl = view.originalUrl ?: view.url ?: parentTab.url
                // Pop-ups the page opens without any user gesture are ad
                // pop-unders in practice -- refuse them outright.
                val openerHost = parentUrl?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
                // Chrome-style: a tap on a target="_blank" link / window.open
                // from a real tap opens a new tab; script-only pop-ups never do.
                if (!isUserGesture) {
                    return false
                }
                val newTab = BrowserTab(
                    id = nextTabId++,
                    url = null,
                    openedBy = parentTab.id,
                    openedByUrl = parentUrl,
                    parentTabId = parentTab.id,
                    isDesktopMode = parentTab.isDesktopMode,
                    isPrivate = parentTab.isPrivate,
                )
                val parentIndex = tabs.indexOfFirst { it.id == parentTab.id }
                val newPosition = if (parentIndex >= 0) parentIndex + 1 else tabs.size
                tabs.add(newPosition.coerceIn(0, tabs.size), newTab)
                updateTabsCount()
                val newWebView = ensureWebView(newTab)
                transport.webView = newWebView
                resultMsg.sendToTarget()
                activateTab(newPosition)
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                val tabIndex = tabs.indexOfFirst { it.id == tab.id }
                if (tabIndex >= 0) {
                    closeTab(tabIndex)
                }
            }
        }
    }

    /** Receives <video> error reports from [VIDEO_ERROR_SCRIPT]. */
    private inner class VideoBridge(private val tab: BrowserTab) {
        @android.webkit.JavascriptInterface
        fun onVideoError(src: String?) {
            view?.post { handleWebVideoError(tab, src) }
        }
    }

    /** Opens [url] in the system "Play with" chooser, sending the page as Referer plus the WebView's
     *  User-Agent and cookies so hotlink-protected files have a chance to load there too. */
    private fun playInExternalPlayer(url: String, pageUrl: String?) {
        val ctx = context ?: return
        com.invictus.xmd.utils.media.MediaPlaybackUtils.openMediaInExternalPlayer(
            context = ctx,
            url = url,
            referer = pageUrl,
            userAgent = webViewFor(tabs.getOrNull(currentTabIndex))?.settings?.userAgentString,
            cookie = runCatching { cookiesFor(tabs.getOrNull(currentTabIndex))?.getCookie(url) }.getOrNull(),
            title = tabs.getOrNull(currentTabIndex)?.title,
        )
    }

    /** A page video failed in the WebView: offer the external player in a bottom bar
     *  (YouTube is left alone -- its own player/embed handles it). */
    private fun handleWebVideoError(tab: BrowserTab, src: String?) {
        if (!isAdded || !isCurrentTab(tab)) return
        // Never pop the player on a page-initiated failure (preview clips, ads,
        // lazy-loaded players erroring on their own): only when the user tapped
        // the page within the last few seconds.
        val sinceTap = android.os.SystemClock.uptimeMillis() - lastUserTapUptimeMs
        if (lastUserTapUptimeMs == 0L || sinceTap > USER_TAP_WINDOW_MS) return
        val pageUrl = tab.url
        if (pageUrl != null && com.invictus.xmd.utils.LinkParser.isYoutubeLink(pageUrl)) return
        val candidate = src?.takeIf { it.startsWith("http", ignoreCase = true) }
            ?: synchronized(tab.sniffedMedia) {
                tab.sniffedMedia.values.firstOrNull {
                    it.kind == com.invictus.xmd.domain.browser.MediaSniffer.Kind.DIRECT_VIDEO ||
                        it.kind == com.invictus.xmd.domain.browser.MediaSniffer.Kind.HLS
                }?.url
            }
            ?: return
        // Offered, never forced: the failing <video> may be an ad or a preview clip. Once per source.
        if (!externalPlayerHandledSrcs.add(candidate)) return
        videoFallback = candidate to pageUrl
    }

    /** True if [url] is an ad/redirect target that a popup tab (or a gesture-less
     *  redirect) opened from [tab]'s page should not be allowed to load. */
    private fun isBlockedPopupTarget(tab: BrowserTab, url: String): Boolean {
        val openerHost = (tab.openedByUrl ?: tab.url)
            ?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
        return AdBlocker.isPopupBlocked(url, openerHost)
    }

    private fun closeBlockedPopupTab(tab: BrowserTab) {
        val index = tabs.indexOfFirst { it.id == tab.id }
        if (index >= 0) closeTab(index)
    }

    // Fullscreen <video> state -- see onShowCustomView/onHideCustomView.
    // Fragment-level (not per-tab): only one tab can be showing a
    // fullscreen video at a time regardless of how many tabs are open.
    private var fullscreenView: View? = null
    private var fullscreenCallback: android.webkit.WebChromeClient.CustomViewCallback? = null
    private var pip: PipController? = null

    /** When playback last stopped, to tell a pause caused by the PiP switch from an earlier one. */
    private var stoppedPlayingAt = 0L

    private fun onPipModeChanged(inPip: Boolean) {
        com.invictus.xmd.domain.browser.WebDebugLog.media("app pip=$inPip playing=$mediaPlayingCached state=${activity?.lifecycle?.currentState}")
        // The page may already have paused by the time Android reports the switch.
        val wasPlaying = mediaPlayingCached ||
            (!pausedFromControls && android.os.SystemClock.uptimeMillis() - stoppedPlayingAt < 1_500L)
        holdSitePause(inPip)
        if (inPip) showInlineVideoInPip() else restoreFromPip()
        if (wasPlaying) keepPlayingThroughPipSwitch()
    }

    /**
     * Some sites pause when the window changes size: start them again. Not when
     * the PiP window was closed (the activity is stopped then) or the controls asked for the pause.
     */
    private fun keepPlayingThroughPipSwitch() {
        longArrayOf(300L, 900L, 1_800L).forEach { wait ->
            view?.postDelayed({
                val visible = activity?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
                if (visible && !mediaPlayingCached && !pausedFromControls) onMediaCommand("play")
            }, wait)
        }
    }

    /** A fullscreen video already fills the window; an inline one is enlarged while the app's bars are hidden. */
    private fun showInlineVideoInPip() {
        if (fullscreenView != null || inlinePip || activeMediaKey == null) return
        inlinePip = true
        focusPipVideo()
    }

    private fun restoreFromPip() {
        if (!inlinePip) return
        inlinePip = false
        pipKey?.let { sendToFrame(it, "unpip") }
        pipKey = null
    }

    /** In the PiP window the page's own pause() is ignored, fullscreen or not. */
    private fun holdSitePause(hold: Boolean) {
        activeMediaKey?.let { sendToFrame(it, if (hold) "hold" else "release") }
    }

    private fun focusPipVideo() {
        val key = activeMediaKey ?: return
        if (key != pipKey) pipKey?.let { sendToFrame(it, "unpip") }
        pipKey = key
        sendToFrame(key, "pip")
    }

    /** False once another of the app's tabs covers the browser (leaving the app doesn't count). */
    private var browserInFront = true
    /** An inline video is in PiP (the app's bars are hidden), and the frame playing it. */
    private var inlinePip: Boolean by mutableStateOf(false)
    private var pipKey: String? = null
    /** Where each frame's video sits on its page, as "left,top,width,height,viewportWidth" in CSS px. */
    private val videoRects = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun pipState(): PipState? {
        if (!Settings.browserPipEnabled()) return null
        val tab = tabs.getOrNull(currentTabIndex) ?: return null
        if (tab.isPrivate) return null
        val info = activeMediaKey?.let { frameMedia[it] }?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
            ?: return null
        // Outside fullscreen it has to be a video (not audio) of the page that is on screen.
        if (fullscreenView == null && !inlinePip) {
            if (!browserInFront || speedDialVisible || addressBarFocused || tabsOverlayVisible) return null
            if (activeMediaKey?.substringBefore(':')?.toLongOrNull() != tab.id) return null
            if (info.optInt("w") <= 0 || info.optInt("h") <= 0) return null
        }
        return PipState(
            playing = mediaPlayingCached,
            hasPrev = info.optBoolean("p"),
            hasNext = info.optBoolean("n"),
            width = info.optInt("w"),
            height = info.optInt("h"),
            source = pipSourceRect(tab, info.optInt("w"), info.optInt("h")),
        )
    }

    /**
     * Where the video is on screen, so Android can grow the PiP window out of it. The whole window when
     * that isn't known; null while in PiP, where the last value from before must be left alone.
     */
    private fun pipSourceRect(tab: BrowserTab, videoWidth: Int, videoHeight: Int): android.graphics.Rect? {
        val host = activity ?: return null
        if (inlinePip || host.isInPictureInPictureMode) return null
        val decor = host.window.decorView
        val window = android.graphics.Rect(0, 0, decor.width, decor.height)
        if (fullscreenView != null) {
            // Fullscreen video is centred and fitted inside the window.
            if (videoWidth <= 0 || videoHeight <= 0) return window
            val fit = minOf(decor.width.toFloat() / videoWidth, decor.height.toFloat() / videoHeight)
            val w = (videoWidth * fit).toInt()
            val h = (videoHeight * fit).toInt()
            val left = (decor.width - w) / 2
            val top = (decor.height - h) / 2
            return android.graphics.Rect(left, top, left + w, top + h)
        }
        val webView = webViews[tab.id] ?: return window
        val values = activeMediaKey?.let { videoRects[it] }?.split(',')?.mapNotNull { it.toFloatOrNull() }
        if (values == null || values.size != 5 || values[4] <= 0f) return window
        val scale = webView.width / values[4]
        val origin = IntArray(2).also { webView.getLocationInWindow(it) }
        val left = origin[0] + (values[0] * scale).toInt()
        val top = origin[1] + (values[1] * scale).toInt()
        return android.graphics.Rect(left, top, left + (values[2] * scale).toInt(), top + (values[3] * scale).toInt())
    }

    /** True while a fullscreen <video> is up -- MainActivity's back handler
     *  checks this first so back exits fullscreen instead of navigating
     *  the page underneath it. */
    fun isInFullscreenVideo(): Boolean = fullscreenView != null

    /** Called by MainActivity's back handler when [isInFullscreenVideo] is
     *  true, and directly by onHideCustomView's own decor cleanup path --
     *  webView.webChromeClient?.onHideCustomView() is the documented way to
     *  ask WebView to exit fullscreen from the app side (it then calls our
     *  onHideCustomView override above to actually tear the view down). */
    fun exitFullscreenVideo() {
        webViewFor(tabs.getOrNull(currentTabIndex))?.webChromeClient?.onHideCustomView()
    }

    private fun setImmersiveMode(enabled: Boolean) {
        val window = requireActivity().window
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    /**
     * Called by MainActivity to consume system/gesture back presses while the
     * Browser tab is visible.
     *
     * If the current tab's WebView is showing a page, back either steps
     * through its in-page history or, with none left, resets the tab back
     * to the speed dial (still consumed). Only once we're already on the
     * speed dial does this return false, so MainActivity's callback can
     * fall back to the Downloads tab instead of exiting.
     */
    fun onBackPressed(): Boolean {
        if (addressBarFocused) {
            addressBarClearFocusSignal++
            return true
        }
        // The old BottomSheetDialog consumed back presses for free (Android's
        // Dialog window intercepts them); tabsListOverlay is a plain
        // full-bleed ComposeView, not a Dialog, so that has to be replicated
        // by hand here or back would fall through to the WebView underneath.
        if (tabsOverlayVisible) {
            hideTabsOverlay()
            return true
        }
        val tab = tabs.getOrNull(currentTabIndex) ?: return false
        val view = webViewFor(tab)
        if (view != null && view.visibility == View.VISIBLE) {
            // Back brings the bottom bar back; on auto-hide sites it hides again after the delay.
            bottomBarScrollVisible = true
            bottomBarAutoHideNonce++
            if (view.canGoBack()) {
                showHistoryNavVeil(view)
                view.goBack()
                navCanGoBack = view.canGoBack()
                navCanGoForward = view.canGoForward()
            } else if (tab.parentTabId != null && tabs.any { it.id == tab.parentTabId }) {
                // Chrome: no history left in a tab opened from another tab ->
                // close it and land back on the tab it came from.
                closeTab(currentTabIndex)
            } else {
                resetTabToBlank(tab)
                showSpeedDial()
            }
            return true
        }
        return false
    }

    // ── Address bar ──────────────────────────────────────────────────────
    // setupAddressBar() (urlInput's editor-action listener, TextWatcher,
    // focus-change listener) is gone -- that logic now lives in
    // BrowserToolbarRow's onGo/onAddressTextChange/onAddressFocusChange
    // lambdas, wired once in onViewCreated's browserToolbar.setContent.

    /**
     * Starts from the first typed character. History (matched word-by-word
     * against title/URL, see HistoryRepository.search) and cached search
     * phrases paint on the keystroke's own frame; the live Google request
     * (cancellable, ~40ms debounce, cached per query) then replaces the
     * provisional part. Order is history first, then search (Chrome-style).
     */
    private fun scheduleSuggest(query: String) {
        suggestJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            // Nothing typed yet -- show the same "quick" rows Chrome shows
            // at this point instead of an empty dropdown.
            showQuickSuggestions()
            return
        }
        // One ranked list, like Chrome's omnibox: every candidate -- pages you visited,
        // your past searches, Google's phrases and entities -- gets a relevance score and
        // the list is sorted by it (see SuggestionRanker). Painted on the keystroke's own
        // frame from memory/cache; the live Google request then re-ranks it.
        val rawHistory = HistoryRepository.search(trimmed, 60)
        val isBookmarked: (String) -> Boolean = { bookmarkKey(it) in bookmarkedUrls }
        val provisional = SuggestApi.provisional(trimmed)
        suggestionItems = if (rawHistory.isNotEmpty() || provisional.isNotEmpty()) {
            SuggestionRanker.rank(trimmed, rawHistory, isBookmarked, provisional)
        } else {
            // Keep the previous phrase/history rows instead of blinking the
            // list away between keystrokes; drop the page/clipboard rows and
            // the old typed row (replaced by the fresh one).
            listOf<Suggestion>(Suggestion.Search(trimmed, typed = true)) +
                suggestionItems.filter { (it is Suggestion.Search && !it.typed) || it is Suggestion.History }
        }

        // Exact query already fetched before -- provisional() was the final answer.
        if (SuggestApi.cached(trimmed) != null) return

        suggestJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(40) // just enough to skip a request per key during fast typing
            val searchResults = SuggestApi.suggest(trimmed, suggestClient)
            if (!isAdded) return@launch
            suggestionItems = SuggestionRanker.rank(trimmed, rawHistory, isBookmarked, searchResults)
        }
    }

    /**
     * QR scanner: our own camera screen ([com.invictus.xmd.ui.qr.QrScannerActivity]).
     * A scanned link opens in the current tab; any other text is searched.
     */
    private fun openQrScanner() {
        addressBarClearFocusSignal++
        hideSuggestions()
        qrScanLauncher.launch(
            android.content.Intent(requireContext(), com.invictus.xmd.ui.qr.QrScannerActivity::class.java),
        )
    }

    /**
     * Shows the "nothing typed yet" rows directly, bypassing
     * [scheduleSuggest]'s real history/search filter entirely.
     *
     * This -- not scheduleSuggest(addressBarText) -- is what
     * onAddressFocusChange calls on focus. Tapping the address bar doesn't
     * clear its text first (it still holds the loaded page's full URL), so
     * running the real filter against that text just matches that same
     * page's own history entries -- if you've reloaded/retried a page a
     * few times, that's several near-identical rows and nothing else,
     * drowning out the current-page/clipboard rows entirely. Only a real
     * edit (onAddressTextChange -> scheduleSuggest) should ever reach the
     * actual filter.
     */
    private fun showQuickSuggestions() {
        suggestJob?.cancel()
        suggestJob = null
        suggestionItems = quickSuggestions()
    }

    /**
     * The address bar's "nothing typed yet" suggestions -- current page
     * (with copy/share/edit actions) and, if present, an http(s) link
     * sitting in the clipboard. Same rows Chrome shows the instant you tap
     * its omnibox, before you've typed a query of your own; see
     * [showQuickSuggestions], [scheduleSuggest] and [AddressBarSuggestions]'s
     * doc comment.
     */
    private fun quickSuggestions(): List<Suggestion> {
        val quick = mutableListOf<Suggestion>()
        val pageUrl = currentPageUrl()
        if (!speedDialVisible && pageUrl != null) {
            quick.add(Suggestion.CurrentPage(text = pageUrl, url = pageUrl))
        }
        clipboardUrlOrNull()?.let { clip ->
            if (clip != pageUrl) quick.add(Suggestion.Clipboard(text = clip, url = clip))
        }
        // Recent searches only on the home / new-tab screen. With a website open, focusing the
        // address bar shows just the current page (and clipboard) -- no search history.
        if (speedDialVisible && pageUrl == null) {
            HistoryRepository.recentSearches(5).forEach { phrase ->
                quick.add(Suggestion.Search(phrase, history = true, inHistory = true))
            }
        }
        return quick
    }

    /** Long-press -> "Remove from history": drops the page / search phrase from history and from the list on screen. */
    private fun removeSuggestionFromHistory(target: Suggestion) {
        when (target) {
            is Suggestion.History -> HistoryRepository.removeSite(target.url)
            is Suggestion.Search -> HistoryRepository.removeSearch(target.text)
            else -> return
        }
        // Filter the visible list right away -- the database delete lands a moment later.
        suggestionItems = suggestionItems.mapNotNull { row ->
            when {
                row is Suggestion.History && target is Suggestion.History && row.url == target.url -> null
                row is Suggestion.Search && target is Suggestion.Search && !row.typed &&
                    row.text.equals(target.text, ignoreCase = true) ->
                    // A pure history row disappears; a Google row for the same phrase stays.
                    if (row.history) null else row.copy(inHistory = false)
                else -> row
            }
        }
        Toast.makeText(requireContext(), R.string.suggestion_removed_toast, Toast.LENGTH_SHORT).show()
    }

    private fun addSearchShortcut(phrase: String) {
        ShortcutRepository.add(title = phrase, url = normalizeToUrl(phrase))
        Toast.makeText(requireContext(), R.string.shortcut_added_toast, Toast.LENGTH_SHORT).show()
    }

    /** The clipboard's current text, if (and only if) it's a plain http(s)
     *  link -- deliberately narrow, same as [currentPageUrl]'s own filter,
     *  so a copied search phrase or random text never turns into a bogus
     *  "link you copied" suggestion. */
    private fun clipboardUrlOrNull(): String? {
        val clipboard = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as? android.content.ClipboardManager ?: return null
        val text = clipboard.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(requireContext())?.toString()?.trim()
        return text?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
    }

    private fun hideSuggestions() {
        suggestJob?.cancel()
        suggestionItems = emptyList()
    }

    /**
     * Android refuses clipboard access in the instant the bar gains focus (the window is not focused
     * yet while the keyboard opens), so the "link you copied" row was missing. Look again shortly
     * after; it only adds that one row, and only while nothing has been typed.
     */
    private fun scheduleClipboardRowRecheck() {
        val v = view ?: return
        for (delayMs in longArrayOf(150L, 450L)) {
            v.postDelayed({
                if (!isAdded || !addressBarFocused || addressBarText.isNotEmpty()) return@postDelayed
                if (suggestionItems.any { it is Suggestion.Clipboard }) return@postDelayed
                val clip = clipboardUrlOrNull() ?: return@postDelayed
                if (clip == currentPageUrl()) return@postDelayed
                val at = suggestionItems.takeWhile { it is Suggestion.CurrentPage }.size
                suggestionItems = suggestionItems.toMutableList().apply { add(at, Suggestion.Clipboard(text = clip, url = clip)) }
            }, delayMs)
        }
    }

    // ── Lock icon: site info popup ──────────────────────────────────────

    private fun openSiteInfo() {
        val tab = tabs.getOrNull(currentTabIndex) ?: return
        val url = currentPageUrl() ?: return
        val host = runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: return
        val cert = webViewFor(tab)?.certificate
        val issuer = cert?.issuedBy?.let { it.oName?.takeIf { n -> n.isNotBlank() } ?: it.cName }
        val expiry = cert?.validNotAfterDate?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(it) }
        siteInfo = SiteInfo(host = host, secure = url.startsWith("https"), certIssuer = issuer, certExpiry = expiry)
    }

    /** The current tab's data for [host]; null if the tab has moved to another site meanwhile. */
    private fun currentSiteData(host: String): SiteData? {
        val tab = tabs.getOrNull(currentTabIndex) ?: return null
        val webView = webViewFor(tab) ?: return null
        val url = currentPageUrl() ?: return null
        if (android.net.Uri.parse(url).host != host) return null
        return SiteData(webView, cookiesFor(tab), tab.isPrivate, url, host)
    }

    private fun deleteSiteData(host: String) {
        val webView = webViewFor(tabs.getOrNull(currentTabIndex)) ?: return
        val app = context?.applicationContext ?: return
        currentSiteData(host)?.clear {
            android.widget.Toast.makeText(app, R.string.site_data_deleted, android.widget.Toast.LENGTH_SHORT).show()
            // Reload so the page starts over without its old session.
            if (webViews.values.contains(webView)) webView.reload()
        }
    }

    // ── Website permission requests (camera / microphone / location) ────

    private fun askSitePermission(host: String, kinds: List<String>, onDecision: (Boolean) -> Unit) {
        val ctx = context ?: return onDecision(false)
        val needAsk = kinds.filter { SitePermissionStore.get(ctx, host, it) == SitePermissionStore.ASK }
        if (kinds.any { SitePermissionStore.get(ctx, host, it) == SitePermissionStore.BLOCK }) return onDecision(false)
        if (needAsk.isEmpty()) return onDecision(true)
        fun label(k: String) = getString(
            when (k) {
                SitePermissionStore.CAMERA -> R.string.site_perm_camera
                SitePermissionStore.MIC -> R.string.site_perm_mic
                else -> R.string.site_perm_location
            },
        ).lowercase()
        android.app.AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.site_perm_dialog_title, host, needAsk.joinToString(" + ") { label(it) }))
            .setPositiveButton(R.string.site_perm_allow) { _, _ ->
                needAsk.forEach { SitePermissionStore.set(ctx, host, it, SitePermissionStore.ALLOW) }
                onDecision(true)
            }
            .setNegativeButton(R.string.site_perm_block) { _, _ ->
                needAsk.forEach { SitePermissionStore.set(ctx, host, it, SitePermissionStore.BLOCK) }
                onDecision(false)
            }
            .setOnCancelListener { onDecision(false) }
            .show()
    }

    private fun androidPermissionsGranted(perms: List<String>, then: (Boolean) -> Unit) {
        val ctx = context ?: return then(false)
        val missing = perms.filter {
            androidx.core.content.ContextCompat.checkSelfPermission(ctx, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return then(true)
        pendingWebPermission = { result -> then(missing.all { result[it] == true }) }
        webPermissionLauncher.launch(missing.toTypedArray())
    }

    private fun handleWebPermissionRequest(request: android.webkit.PermissionRequest) {
        val host = request.origin.host.orEmpty()
        val wanted = request.resources.filter {
            it == android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE || it == android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE
        }
        if (wanted.isEmpty()) { request.deny(); return }
        val kinds = wanted.map {
            if (it == android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE) SitePermissionStore.CAMERA else SitePermissionStore.MIC
        }
        askSitePermission(host, kinds) { allowed ->
            if (!allowed) { request.deny(); return@askSitePermission }
            val perms = wanted.map {
                if (it == android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE) android.Manifest.permission.CAMERA
                else android.Manifest.permission.RECORD_AUDIO
            }
            androidPermissionsGranted(perms) { ok -> if (ok) request.grant(wanted.toTypedArray()) else request.deny() }
        }
    }

    private fun handleGeolocationRequest(origin: String, callback: android.webkit.GeolocationPermissions.Callback) {
        val host = runCatching { android.net.Uri.parse(origin).host }.getOrNull().orEmpty()
        askSitePermission(host, listOf(SitePermissionStore.LOCATION)) { allowed ->
            if (!allowed) { callback.invoke(origin, false, false); return@askSitePermission }
            androidPermissionsGranted(
                listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION),
            ) { ok -> callback.invoke(origin, ok, false) }
        }
    }

    // ── Find in page ──────────────────────────────────────────────────────
    // Phase F: was setupFindInPage() wiring a TextWatcher + 3 click
    // listeners onto real Views; FindInPageBar's setContent lambda
    // (onViewCreated) now wires the same callbacks directly, so there's no
    // separate setup function left to call -- onFindInPageQueryChange below
    // is the TextWatcher's afterTextChanged logic, unchanged.

    /** Same logic the old TextWatcher's afterTextChanged had -- updates
     *  findInPageQuery (so FindInPageBar's TextField reflects the edit)
     *  and re-runs the WebView's find-in-page search, or clears matches on
     *  an empty query. */
    private fun onFindInPageQueryChange(query: String) {
        findInPageQuery = query
        val webView = webViewFor(tabs.getOrNull(currentTabIndex)) ?: return
        if (query.isEmpty()) {
            webView.clearMatches()
            findInPageMatchText = "0/0"
        } else {
            webView.findAllAsync(query)
        }
    }

    /** Opened from the overflow menu's "Find in page" item. Wires the
     *  active tab's WebView.FindListener fresh each time (rather than once
     *  up front) since the active WebView instance can change between
     *  opens as tabs get created/switched/evicted. */
    fun showFindInPage() {
        val webView = webViewFor(tabs.getOrNull(currentTabIndex)) ?: return
        webView.setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
            if (!isDoneCounting) return@setFindListener
            val current = if (numberOfMatches == 0) 0 else activeMatchOrdinal + 1
            findInPageMatchText = "$current/$numberOfMatches"
        }
        findInPageVisible = true
        // FindInPageBar's LaunchedEffect(requestFocus) does the actual
        // focus-request + IME-show, same as the old requestFocus() +
        // showSoftInput(SHOW_IMPLICIT) pair -- see that composable's doc
        // comment in BrowserOverlays.kt for why this can't be an
        // imperative call from here anymore.
        findInPageFocusSignal++
    }

    private fun hideFindInPage() {
        webViewFor(tabs.getOrNull(currentTabIndex))?.let {
            it.clearMatches()
            it.setFindListener(null)
        }
        findInPageQuery = ""
        findInPageMatchText = "0/0"
        findInPageVisible = false
        val imm = requireContext().getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(view?.windowToken, 0)
    }

    private fun updateSecurityIcon(tab: BrowserTab) {
        val url = tab.url
        if (url.isNullOrBlank() || !url.startsWith("http")) {
            securityIconVisible = false
            return
        }
        securityIconVisible = true
        siteIsSecure = url.startsWith("https")
    }

    /** Comparison key for "is this page already bookmarked": ignores scheme,
     *  "www.", fragment and trailing slash, so "https://github.com/" matches a
     *  bookmark saved as "https://github.com" (normalizeToUrl strips/adds these). */
    private fun bookmarkKey(url: String): String =
        url.trim().lowercase()
            .substringBefore('#')
            .removePrefix("https://").removePrefix("http://")
            .removePrefix("www.")
            .trimEnd('/')

    /** Filled star when the loaded page's URL is already saved as a
     *  bookmark, outline otherwise; hidden entirely on the speed dial (no
     *  page yet). */
    private fun updateBookmarkStar(tab: BrowserTab) {
        val url = tab.url
        if (url.isNullOrBlank() || !url.startsWith("http")) {
            bookmarkStarVisible = false
            return
        }
        bookmarkStarVisible = true
        bookmarkStarFilled = bookmarkKey(url) in bookmarkedUrls
    }

    /** Star tapped: adds the current page as a bookmark (via the Add
     *  Bookmark dialog, prefilled -- with a checkbox to also add it as a
     *  speed-dial Shortcut) if it isn't one yet, or removes the bookmark
     *  in one tap if it already is -- Chrome-style toggle. Never touches
     *  Shortcuts on removal; those are independent once created. */
    private fun onBookmarkStarTapped() {
        val tab = tabs.getOrNull(currentTabIndex) ?: return
        val url = tab.url ?: return
        val existing = BookmarkRepository.bookmarks.value.firstOrNull { bookmarkKey(it.url) == bookmarkKey(url) }
        if (existing != null) {
            BookmarkRepository.remove(existing)
            Toast.makeText(requireContext(), R.string.bookmark_removed_toast, Toast.LENGTH_SHORT).show()
        } else {
            showAddBookmarkDialog(prefillUrl = url, prefillTitle = tab.title)
        }
    }

    /** Syncs the shared toolbar (address text, lock icon, progress, reload/
     *  stop icon, download-link FAB) from [tab]'s own state. Call whenever
     *  [tab] becomes the active one. */
    private fun applyTabUiState(tab: BrowserTab) {
        addressBarText = tab.url.orEmpty()
        updateSecurityIcon(tab)
        updateBookmarkStar(tab)
        toolbarProgress = tab.progress
        toolbarProgressVisible = tab.isLoading
        navCanGoForward = webViewFor(tab)?.canGoForward() == true
        navCanGoBack = webViewFor(tab)?.canGoBack() == true
        bottomBarScrollVisible = true
        webViewSwipeRefresh.isRefreshing = false
        val url = tab.url
        if (url != null) checkPageForLinks(url) else clearDetectedLink()
        updateSniffedMediaFab(tab)
    }

    /** Called from MainActivity (e.g. reopening a History entry) to load a
     *  URL in the current tab, same as typing it into the address bar. */
    fun openUrl(url: String) {
        loadUrl(url)
    }

    /** Public entry point for opening [url] in a fresh tab -- used when a
     *  plain webpage link arrives from outside the app (see
     *  MainActivity.handleIncomingIntent) rather than reusing whatever the
     *  current/last tab happens to be showing. Thin wrapper so external
     *  callers don't need to know about [openUrlInNewTab]'s tab-management
     *  internals. */
    fun openInNewTab(url: String) {
        // External entry point: not a child of whatever tab happens to be open.
        openTabFor(url, childOfCurrent = false)
    }

    /**
     * Tile opened from the speed dial whose old domain now redirects to a new
     * one (hdhub4u-style moves): re-point the tile at the new URL. Watches for
     * up to 20s (JS redirects land after the first page finishes) and stops at
     * the first different host or on any user-initiated navigation.
     */
    private fun maybeUpdateShortcutAfterRedirect(tab: BrowserTab, finalUrl: String?) {
        val id = tab.pendingShortcutId ?: return
        if (tab.isPrivate || finalUrl.isNullOrBlank() || !finalUrl.startsWith("http")) return
        if (System.currentTimeMillis() - tab.pendingShortcutAtMs > 20_000L) {
            tab.pendingShortcutId = null
            return
        }
        val title = tab.title
        viewLifecycleOwner.lifecycleScope.launch {
            val saved = ShortcutRepository.allShortcuts().firstOrNull { it.id == id } ?: return@launch
            val newUrl = com.invictus.xmd.domain.browser.ShortcutRedirectUpdater
                .newUrlFor(saved.url, saved.title.ifBlank { title }, finalUrl) ?: return@launch
            tab.pendingShortcutId = null
            // Icons are cached per host, so the old domain's icon (or a failed lookup for the new one)
            // must not stick: fetch the new site's icon first, falling back to the page's own favicon,
            // and only then re-point the tile so it renders with the right icon straight away.
            withContext(Dispatchers.IO) {
                val quick = com.invictus.xmd.utils.FaviconLoader.peek(finalUrl)
                com.invictus.xmd.utils.FaviconLoader.invalidate(newUrl)
                val fetched = com.invictus.xmd.utils.FaviconLoader.load(newUrl)
                if (fetched == null && quick != null) com.invictus.xmd.utils.FaviconLoader.save(newUrl, quick)
            }
            ShortcutRepository.updateAll(listOf(saved.copy(url = newUrl)))
            Settings.markShortcutRedirected(id)
            android.widget.Toast.makeText(
                requireContext(), "${saved.title}: link updated", android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun loadUrl(raw: String) {
        val input = raw.trim()
        if (input.isEmpty()) return
        val url = normalizeToUrl(input)
        val tab = tabs.getOrNull(currentTabIndex) ?: return
        tab.pendingShortcutId = null

        hideSuggestions()
        showWebView()
        tab.url = url
        tab.isLoading = true
        tab.progress = 0
        // Fresh explicit navigation -- any previously saved restore state
        // is now stale, so don't let a future pool eviction/recreate bring
        // back the old page instead of this one.
        webViewStates.remove(tab.id)
        applyTabUiState(tab)
        showNavLoadingVeil()
        browserViewModel.prefetchDns(url)

        val view = ensureWebView(tab)
        view.alpha = 1f
        view.visibility = View.VISIBLE
        view.loadUrl(url)

        // Drop keyboard focus so the address bar doesn't stay expanded --
        // browserToolbar's TextField owns focus now, so this is a signal
        // bump its LaunchedEffect reacts to (see BrowserToolbar.kt) instead
        // of a direct View.clearFocus() + hideSoftInputFromWindow() call.
        addressBarClearFocusSignal++
    }

    /** Bare host/search text -> https URL; anything already URL-shaped is passed through. */
    private fun normalizeToUrl(input: String): String {
        val looksLikeUrl = input.contains(".") && !input.contains(" ")
        return when {
            input.startsWith("http://") || input.startsWith("https://") -> input
            looksLikeUrl -> "https://$input"
            else -> Settings.buildSearchUrl(input)
        }
    }

    // ── Speed dial (new tab) ─────────────────────────────────────────────

    /** ShortcutsScreen's own content + grid + reorder + dialogs is wired up
     *  in onViewCreated when speedDialContainer's ComposeView is set up --
     *  this now just keeps the toolbar bookmark-star in sync, which was
     *  always a separate concern from the speed-dial tiles themselves. */
    private fun setupSpeedDial() {
        // Drives the star toggle in the toolbar (updateBookmarkStar), which
        // reflects real Bookmarks, not Shortcuts. BookmarkRepository.bookmarks
        // is a StateFlow (Bookmarks/History screens now collect it via
        // Compose), so this is a lifecycle-scoped collect instead of
        // LiveData.observe.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                BookmarkRepository.bookmarks.collect { list ->
                    bookmarkedUrls = list.map { bookmarkKey(it.url) }.toSet()
                    tabs.getOrNull(currentTabIndex)?.let { updateBookmarkStar(it) }
                }
            }
        }
    }

    fun isWebpageOpen(): Boolean = !speedDialVisible

    private fun updateHeaderInteractionState() {
        pip?.update()
        val locked = addressBarFocused || tabsOverlayVisible
        (activity as? Callbacks)?.onBrowserHeaderInteractionChanged(locked)
        (activity as? Callbacks)?.onBrowserAddressBarFocusChanged(addressBarFocused)
    }

    override fun onResume() {
        super.onResume()
        com.invictus.xmd.domain.browser.WebDebugLog.media("app onResume")
        // The device's proxy settings may have changed while the app was away.
        PrivateDns.apply(requireContext())
        toolbarBottom = Settings.browserToolbarBottom()
        bottomBarEnabled = Settings.browserBottomBarEnabled()
        mediaButtonInToolbar = Settings.browserMediaButtonInToolbar()
        bottomBarAutoHideSites = Settings.browserBottomBarAutoHideSites()
        navButtonsEnabled = Settings.browserNavButtonsEnabled()
        webViews.values.forEach(::applyForceDark) // picks up a toggle made in Settings
        val currentTab = tabs.getOrNull(currentTabIndex)
        val currentWebView = if (currentTab != null) webViewFor(currentTab) else null
        navCanGoBack = !speedDialVisible && currentWebView?.canGoBack() == true
        navCanGoForward = !speedDialVisible && currentWebView?.canGoForward() == true
        // Controls stay while the app is open; they only go if the setting was just turned off.
        if (!BackgroundPlaybackScript.active()) stopMediaControls()
        browserInFront = true
        pip?.update() // the PiP setting may have changed
        updateHeaderInteractionState()
        (activity as? Callbacks)?.onBrowserWebpageVisibilityChanged(!speedDialVisible)
    }

    private fun showSpeedDial() {
        // The speed dial is transparent and sits over the content area, so any WebView still visible
        // would show through it. Callers only hide the one WebView they were switching away from;
        // after quick tab switches (or a crossfade that was cut short) another tab's page could be
        // left on screen behind the tiles. Hide every WebView, not just the outgoing one.
        webViews.values.forEach {
            it.animate().cancel()
            it.alpha = 0f
            it.visibility = View.GONE
        }
        addressBarClearFocusSignal++
        speedDialVisible = true
        pip?.update()
        navCanGoBack = false
        navCanGoForward = false
        addressBarText = ""
        securityIconVisible = false
        bookmarkStarVisible = false
        toolbarProgressVisible = false
        if (::webViewSwipeRefresh.isInitialized) webViewSwipeRefresh.isRefreshing = false
        hideSuggestions()
        clearDetectedLink()
        sniffedMediaFabVisible = false
        hideNavLoadingVeil()
        (activity as? Callbacks)?.onBrowserWebpageVisibilityChanged(false)
    }

    private fun showWebView() {
        speedDialVisible = false
        (activity as? Callbacks)?.onBrowserWebpageVisibilityChanged(true)
    }

    /**
     * Covers the content area the instant we're about to actually fetch a
     * new page over the network (typed URL/search, back/forward, or a pool
     * miss on tab switch) so the outgoing page's pixels are never visible
     * mid-load. A same-pool tab switch (the common case) never shows this --
     * it just crossfades between the two already-live WebViews instead.
     * Paired with hideNavLoadingVeil(), called once the new page has
     * actually finished (or failed) loading.
     */
    private fun showNavLoadingVeil() {
        navLoadingVeilVisible = true
    }

    private fun hideNavLoadingVeil() {
        navLoadingVeilVisible = false
    }

    /**
     * Veil for Back/Forward, with a failsafe. A history step to a same-document
     * entry (pushState / #hash -- ad-heavy sites push a lot of these to trap
     * Back) never fires onPageStarted/onPageFinished, so the plain veil would
     * stay up forever and Back looked frozen on an endless spinner. If no real
     * load has started shortly after the step, drop the veil; and never keep
     * it longer than [HISTORY_VEIL_MAX_MS] whatever happens.
     */
    private fun showHistoryNavVeil(view: WebView) {
        val tab = tabs.getOrNull(currentTabIndex)
        showNavLoadingVeil()
        view.postDelayed({
            if (isAdded && tab?.isLoading != true) hideNavLoadingVeil()
        }, HISTORY_VEIL_FAILSAFE_MS)
        view.postDelayed({ if (isAdded) hideNavLoadingVeil() }, HISTORY_VEIL_MAX_MS)
    }

    // Add/edit/options dialogs for shortcuts are now Compose (see
    // ShortcutsScreen.kt's AddEditShortcutDialog/ShortcutOptionsDialog),
    // driven by ShortcutsViewModel -- showAddShortcutDialog/wireIconPicker/
    // showShortcutOptionsDialog/showEditShortcutDialog used to live here.

    /** Star-button flow: saves a real Bookmark for the current page. The
     *  checkbox additionally creates a matching speed-dial Shortcut in the
     *  same tap -- the two lists stay independent after that (removing the
     *  bookmark later never removes the shortcut, and vice versa).
     *
     *  Post-migration-audit conversion: was a MaterialAlertDialogBuilder +
     *  dialog_add_bookmark.xml inflate, now just sets Compose state read by
     *  browserDialogHost's AddBookmarkDialog branch (see onViewCreated).
     *  Validation/persist logic (empty-URL toast, normalizeToUrl,
     *  BookmarkRepository/ShortcutRepository.add, success toast) moved into
     *  that branch's onConfirm lambda -- this function now only computes
     *  the prefill. */
    private fun showAddBookmarkDialog(prefillUrl: String?, prefillTitle: String? = null) {
        val tab = tabs.getOrNull(currentTabIndex)
        val url = prefillUrl ?: tab?.url
        // Page titles are usually SEO-long ("Site - Bollywood, Hollywood & ...");
        // default to just the short title. Explicit prefills (e.g. link text) stay as-is.
        val title = if (prefillTitle == null || prefillTitle == tab?.title) {
            shortBookmarkTitle(prefillTitle ?: tab?.title, url)
        } else {
            prefillTitle
        }
        addBookmarkDialogState = AddBookmarkDialogState(prefillUrl = url, prefillTitle = title)
    }

    /**
     * Name for a speed-dial shortcut created from the bookmark dialog: the
     * website's own name, not the (long, SEO-heavy) page title. GitHub-style
     * repo hosts use the repo name, so opening github.com/user/xmd gives "xmd".
     * Everything else uses the main host label ("www.youtube.com" -> "Youtube").
     */
    private fun shortcutSiteName(url: String, fallback: String): String {
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull()
        val host = uri?.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.").orEmpty()
        if (host.isBlank()) return fallback
        val repoHosts = setOf("github.com", "gitlab.com", "codeberg.org", "bitbucket.org")
        if (host in repoHosts) {
            val segs = uri?.pathSegments.orEmpty().filter { it.isNotBlank() }
            val name = segs.getOrNull(1)?.removeSuffix(".git") ?: segs.getOrNull(0)
            if (!name.isNullOrBlank()) return name
        }
        val labels = host.split('.').filter { it.isNotBlank() }
        val secondLevel = setOf("co", "com", "org", "net", "gov", "edu", "ac")
        val drop = if (labels.size >= 3 && labels.last().length == 2 && labels[labels.size - 2] in secondLevel) 2 else 1
        val main = labels.getOrNull(labels.size - drop - 1) ?: labels.first()
        return main.replaceFirstChar { it.uppercase() }.ifBlank { fallback }
    }

    private fun shortBookmarkTitle(raw: String?, url: String?): String? {
        val full = raw?.trim().orEmpty()
        val first = full.split(Regex("\\s+[-\u2013\u2014|:\u2022]\\s+"), limit = 2).first().trim()
        val short = first.ifBlank { full }.take(40).trim()
        if (short.isNotBlank()) return short
        return url?.let { runCatching { android.net.Uri.parse(it).host?.removePrefix("www.") }.getOrNull() }
    }

    // ── Tabs ─────────────────────────────────────────────────────────────

    private fun updateTabsCount() {
        tabsCountValue = tabs.size
        val incognitoOpen = tabs.any { it.isPrivate }
        if (!incognitoOpen) IncognitoSession.end()
        context?.let { IncognitoNotification.update(it, incognitoOpen) }
        updateSecureFlag()
    }

    /** Notification tap: drop every incognito tab, keeping (or making) a normal one. */
    private fun closeIncognitoTabs() {
        if (view == null || tabs.none { it.isPrivate }) return
        val current = tabs.getOrNull(currentTabIndex)
        var keep = current?.takeIf { !it.isPrivate } ?: tabs.lastOrNull { !it.isPrivate }
        tabs.filter { it.isPrivate }.forEach {
            destroyTabWebView(it)
            webViewStates.remove(it.id)
            tabThumbnails.remove(it.id)?.recycle()
            tabs.remove(it)
        }
        if (keep == null) keep = BrowserTab(id = nextTabId++).also { tabs.add(it) }
        currentTabIndex = tabs.indexOf(keep)
        if (current?.isPrivate == true) activateTab(currentTabIndex, previousView = null)
        updateTabsCount()
        if (tabsOverlayVisible) refreshTabsOverlaySnapshot()
    }

    /** The cookie jar [tab] may use; null when it must not touch any. */
    private fun cookiesFor(tab: BrowserTab?): CookieManager? =
        if (tab?.isPrivate == true) IncognitoSession.cookies else CookieManager.getInstance()

    /** No screenshots or Recents preview while an incognito tab is on screen (Chrome-style). */
    private fun updateSecureFlag() {
        val window = activity?.window ?: return
        val secure = !isHidden && tabs.getOrNull(currentTabIndex)?.isPrivate == true
        IncognitoSession.onScreen = secure
        if (secure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        updateSecureFlag()
    }

    private fun addNewTab(private: Boolean = false) {
        val previousView = webViewFor(tabs.getOrNull(currentTabIndex))
        tabs.add(BrowserTab(id = nextTabId++, isPrivate = private))
        currentTabIndex = tabs.lastIndex
        previousView?.let {
            it.animate().cancel()
            it.alpha = 0f
            it.visibility = View.GONE
        }
        showSpeedDial()
        updateTabsCount()
    }

    /**
     * Switches the content area to show [index]'s tab. Since every tab owns
     * its own WebView (up to the pool cap), this is a crossfade between two
     * already-rendered views for the common case -- no reload, no
     * restoreState() -- and only falls back to a real load (with the
     * loading veil) when the tab's WebView isn't currently live, i.e. it
     * either just got LRU-evicted or has genuinely never been opened.
     *
     * [previousView] is the outgoing WebView to crossfade away from; left
     * at its default (the current tab's live WebView, if any) for a normal
     * switch, but passed explicitly as null by callers that already tore
     * down the outgoing tab themselves (e.g. closeTab) so it isn't touched
     * twice.
     */
    private fun activateTab(
        index: Int,
        previousView: WebView? = webViewFor(tabs.getOrNull(currentTabIndex))
    ) {
        tabs.getOrNull(currentTabIndex)?.let { captureTabThumbnail(it) }
        currentTabIndex = index
        val tab = tabs[index]
        // CookieManager.setAcceptCookie is a single global flag, not scoped
        // to one WebView -- re-applied on every switch so whichever tab is
        // now active (private or not) is the one whose cookie policy is in
        // effect, regardless of what the previously-active tab last set it to.
        CookieManager.getInstance().setAcceptCookie(!tab.isPrivate || IncognitoSession.supported)
        updateSecureFlag()

        if (tab.url.isNullOrBlank() && tab.openedBy == null) {
            previousView?.let {
                it.animate().cancel()
                it.alpha = 0f
                it.visibility = View.GONE
            }
            showSpeedDial()
            return
        }

        showWebView()
        applyTabUiState(tab)
        val hadLiveView = webViewFor(tab) != null
        val view = ensureWebView(tab)
        if (!hadLiveView) {
            showNavLoadingVeil()
            val state = webViewStates[tab.id]
            if (state != null) {
                // Restores from WebView's own cache/history -- no network
                // round-trip, so this is still fast even on a pool miss.
                view.restoreState(state)
            } else if (!tab.url.isNullOrBlank()) {
                view.loadUrl(tab.url!!)
            }
        }
        crossfadeSwap(view, previousView.takeIf { it !== view })
    }

    /** Crossfades [newView] in over [oldView] (if any, and if different). */
    private fun crossfadeSwap(newView: WebView, oldView: WebView?) {
        if (oldView == null) {
            newView.animate().cancel()
            newView.alpha = 1f
            newView.visibility = View.VISIBLE
            return
        }
        newView.animate().cancel()
        newView.alpha = 0f
        newView.visibility = View.VISIBLE
        newView.animate().alpha(1f).setDuration(TAB_SWITCH_ANIM_MS).start()

        oldView.animate().cancel()
        oldView.animate().alpha(0f).setDuration(TAB_SWITCH_ANIM_MS).withEndAction {
            oldView.visibility = View.GONE
        }.start()
    }

    /**
     * Closes a tab. Never drops below one tab -- closing the last remaining
     * one just resets it to a fresh "New tab" instead of removing it, same
     * as closing the last tab in a normal browser (a new tab effectively
     * "opens" automatically since the speed dial is shown right away).
     */
    private fun closeTab(index: Int, recordUndo: Boolean = false) {
        if (index !in tabs.indices) return
        val closingTab = tabs[index]
        // Chrome's "Tab closed · Undo": only for real pages in normal tabs
        // (never incognito -- nothing of a private tab is kept around).
        val undoable = recordUndo && !closingTab.isPrivate && !closingTab.url.isNullOrBlank()
        if (undoable) {
            destroyTabWebView(closingTab) // snapshots WebView state for the undo
            recordClosedTab(closingTab, index)
        } else {
            tabThumbnails.remove(closingTab.id)?.recycle()
        }
        if (tabs.size == 1) {
            // Closing the only incognito tab leaves incognito.
            if (closingTab.isPrivate) {
                destroyTabWebView(closingTab)
                webViewStates.remove(closingTab.id)
                tabs[0] = BrowserTab(id = nextTabId++)
                currentTabIndex = 0
            } else resetTabToBlank(tabs[0])
            showSpeedDial()
            updateTabsCount()
            return
        }
        val closingCurrent = index == currentTabIndex
        destroyTabWebView(closingTab)
        tabs.removeAt(index)
        when {
            // previousView = null: closingTab's WebView is already torn
            // down above, so activateTab shouldn't try to crossfade/hide it again.
            closingCurrent -> {
                val parentIndex = (closingTab.parentTabId ?: closingTab.openedBy)?.let { pid -> tabs.indexOfFirst { it.id == pid } }?.takeIf { it >= 0 }
                val targetIndex = parentIndex ?: index.coerceAtMost(tabs.size - 1)
                activateTab(targetIndex, previousView = null)
            }
            index < currentTabIndex -> currentTabIndex--
        }
        updateTabsCount()
    }

    private fun closeAllTabs(recordUndo: Boolean = false) {
        commitClosedBatch()
        if (recordUndo) {
            val prevCurrentId = tabs.getOrNull(currentTabIndex)?.id
            tabs.toList().forEachIndexed { i, t ->
                if (!t.isPrivate && !t.url.isNullOrBlank()) {
                    destroyTabWebView(t)
                    closedBatch.add(
                        ClosedTabRecord(t.copy(), i, webViewStates[t.id], tabThumbnails.remove(t.id))
                    )
                }
            }
            closedAllPrevCurrentId = prevCurrentId
        }
        tabs.toList().forEach(::destroyTabWebView)
        tabs.clear()
        tabThumbnails.values.forEach { it.recycle() }
        tabThumbnails.clear()
        val blankTab = BrowserTab(id = nextTabId++)
        tabs.add(blankTab)
        currentTabIndex = 0
        showSpeedDial()
        updateTabsCount()
        refreshTabsOverlaySnapshot()
        if (recordUndo && closedBatch.isNotEmpty()) {
            closedAllBlankId = blankTab.id
            closedBatchCount = closedBatch.size
            closedBatchEvent++
        }
    }

    // ── Undo close (Chrome's "Tab closed · Undo" snackbar) ───────────────

    private class ClosedTabRecord(
        val tab: BrowserTab,
        val index: Int,
        val state: android.os.Bundle?,
        val thumbnail: android.graphics.Bitmap?,
    )

    /** Tabs closed from the tray since the snackbar last started, oldest first. */
    private val closedBatch = ArrayList<ClosedTabRecord>()
    private var closedAllBlankId: Long? = null
    private var closedAllPrevCurrentId: Long? = null
    private var closedBatchCount by androidx.compose.runtime.mutableIntStateOf(0)
    private var closedBatchEvent by androidx.compose.runtime.mutableIntStateOf(0)

    private fun recordClosedTab(tab: BrowserTab, index: Int) {
        // A "close all" batch is its own thing -- finalize it before
        // starting to collect single closes.
        if (closedAllBlankId != null) commitClosedBatch()
        closedBatch.add(
            ClosedTabRecord(tab.copy(), index, webViewStates[tab.id], tabThumbnails.remove(tab.id))
        )
        closedBatchCount = closedBatch.size
        closedBatchEvent++
    }

    /** Puts one closed tab back; returns its index and whether it was an in-place reset. */
    private fun restoreClosedTab(r: ClosedTabRecord): Pair<Int, Boolean> {
        r.state?.let { webViewStates[r.tab.id] = it }
        r.thumbnail?.let { tabThumbnails[r.tab.id] = it }
        val existing = tabs.indexOfFirst { it.id == r.tab.id }
        if (existing >= 0) {
            // Last-tab case: the tab was reset to blank in place.
            val t = tabs[existing]
            t.url = r.tab.url
            t.title = r.tab.title
            t.isDesktopMode = r.tab.isDesktopMode
            return existing to true
        }
        val at = r.index.coerceIn(0, tabs.size)
        tabs.add(at, r.tab)
        if (at <= currentTabIndex) currentTabIndex++
        return at to false
    }

    private fun undoClosedTabs() {
        if (closedBatch.isEmpty()) return
        val records = closedBatch.toList()
        val blankId = closedAllBlankId
        val prevCurrentId = closedAllPrevCurrentId
        closedBatch.clear()
        closedAllBlankId = null
        closedAllPrevCurrentId = null
        closedBatchCount = 0

        if (blankId != null) {
            // Undo "close all": drop the untouched blank tab and bring every
            // tab back in its original order, with the old current tab selected.
            val blankIdx = tabs.indexOfFirst { it.id == blankId }
            if (blankIdx >= 0 && tabs[blankIdx].url.isNullOrBlank()) tabs.removeAt(blankIdx)
            currentTabIndex = 0
            records.sortedBy { it.index }.forEach { restoreClosedTab(it) }
            val target = tabs.indexOfFirst { it.id == prevCurrentId }.takeIf { it >= 0 } ?: 0
            activateTab(target, previousView = null)
        } else {
            records.asReversed().forEach { r ->
                val (idx, inPlace) = restoreClosedTab(r)
                if (inPlace && idx == currentTabIndex) activateTab(idx, previousView = null)
            }
        }
        updateTabsCount()
        refreshTabsOverlaySnapshot()
    }

    /** Snackbar expired / tray closed -- the closes are final, free what undo was holding. */
    private fun commitClosedBatch() {
        if (closedBatch.isEmpty() && closedAllBlankId == null) {
            closedBatchCount = 0
            return
        }
        closedBatch.forEach { r ->
            if (tabs.none { it.id == r.tab.id }) webViewStates.remove(r.tab.id)
            r.thumbnail?.recycle()
        }
        closedBatch.clear()
        closedAllBlankId = null
        closedAllPrevCurrentId = null
        closedBatchCount = 0
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices || index == currentTabIndex) return
        activateTab(index)
    }

    /**
     * Tabs tray. Phase 5 conversion -- see TabsListOverlay.kt's doc comment
     * for the full reasoning (was a BottomSheetDialog built in this
     * function; now tabsListOverlay, a Compose-native full-bleed overlay).
     * Every tab is still closable including the last one -- closeTab()
     * resets it to a fresh "New tab" (speed dial) in that case, same as
     * before.
     */
    private fun showTabsOverlay() {
        refreshTabsOverlaySnapshot()
        tabsOverlayVisible = true
        updateHeaderInteractionState()
    }

    private fun hideTabsOverlay() {
        commitClosedBatch()
        tabsOverlayVisible = false
        updateHeaderInteractionState()
    }

    private fun refreshTabsOverlaySnapshot() {
        tabs.getOrNull(currentTabIndex)?.let { captureTabThumbnail(it) }
        tabsOverlaySnapshot = tabs.map { tab ->
            TabOverlayItem(
                id = tab.id,
                title = tab.title,
                url = tab.url,
                isPrivate = tab.isPrivate,
                thumbnail = tabThumbnails[tab.id],
            )
        }
    }

    // ── Link auto-detect ─────────────────────────────────────────────────

    /**
     * Fires for ANY download the WebView's content triggers -- an <a
     * download> click, a redirect to a file with a Content-Disposition
     * header, or navigation straight to a file mimetype (apk/zip/mp4/pdf/
     * etc). This is a completely different path from checkPageForLinks:
     * that one watches the page's own URL for fuckingfast/fitgirl links
     * (site-specific, auto-shows a FAB); this one catches the browser's
     * native "start a download" signal for arbitrary files from any site.
     *
     * Opens the same Add Download editor a pasted/YouTube link gets
     * ([Callbacks.onOpenAddDownloadDialog]) instead of a lightweight
     * confirm-only prompt, so the user can rename, pick a folder, or
     * schedule it before it starts. No separate pre-probe here for a
     * better filename than URLUtil's guess -- the dialog already probes
     * the URL itself once it's open (same
     * DownloadEngine.probeRealFilename it's always used for a generic
     * link) and swaps in the real name if one resolves, so doing it again
     * here would just be duplicate work for an even earlier answer the
     * dialog is about to overwrite anyway.
     */
    private fun onWebViewDownloadRequested(url: String, contentDisposition: String?, mimeType: String?, pageUrl: String?) {
        val guessedName = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)
        (activity as? Callbacks)?.onOpenAddDownloadDialog(url, guessedName, pageUrl)
    }

    /**
     * Cheap, synchronous check against the page's own URL first (covers the
     * common case: user navigated straight to a share link or a
     * fitgirl-repacks post). We don't scrape the rendered DOM for
     * further off-URL share links here -- LinkParser.expandSources already
     * does that server-side (via Jsoup) once the link is handed to
     * triggerPrepare, so re-implementing it against WebView's DOM would be
     * redundant.
     */
    private fun checkPageForLinks(url: String) {
        if (LinkParser.isShareLink(url) || LinkParser.isFitgirlPage(url)) {
            lastDetectedLink = url
            detectedLinkVisible = true
        } else {
            clearDetectedLink()
        }
    }

    private fun clearDetectedLink() {
        lastDetectedLink = null
        detectedLinkVisible = false
    }

    /** A manifest / media element the page's own JS saw (see MEDIA_SNIFF_SCRIPT). Same list as the URL sniff. */
    private fun onPageMediaReport(tab: BrowserTab, json: String?) {
        if (json == null || json.length > 8192 || !isAdded) return
        val report = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return
        val url = report.optString("u")
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        val sniffed = when (report.optString("k")) {
            "hls" -> MediaSniffer.Sniffed(url, MediaSniffer.Kind.HLS)
            "dash" -> MediaSniffer.Sniffed(url, MediaSniffer.Kind.DASH)
            "video" -> (MediaSniffer.classifyUrl(url) ?: MediaSniffer.Sniffed(url, MediaSniffer.Kind.DIRECT_VIDEO))
                .let { s -> report.optInt("h", 0).takeIf { it in 100..8000 }?.let { s.copy(height = it) } ?: s }
            "audio" -> MediaSniffer.classifyUrl(url) ?: MediaSniffer.Sniffed(url, MediaSniffer.Kind.DIRECT_AUDIO)
            else -> return
        }
        submitSniffCandidate(tab, sniffed)
    }

    private fun downloadSniffed(stream: MediaSniffer.Sniffed) {
        val needsPicker = with(MediaSniffer) { stream.kind.needsQualityPicker() }
        val cb = activity as? Callbacks ?: return
        runCatching { webViewFor(tabs.getOrNull(currentTabIndex))?.settings?.userAgentString }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { com.invictus.xmd.domain.download.DownloadEngine.browserUserAgent = it }
        if (needsPicker) {
            cb.triggerSniffedMedia(stream.url, true)
        } else {
            val name = MediaSniffer.bestName(stream, tabs.getOrNull(currentTabIndex)?.title)
            MediaSniffer.registerNameHint(stream.url, name)
            cb.onOpenAddDownloadDialog(stream.url, name, tabs.getOrNull(currentTabIndex)?.url)
        }
    }

    private val sniffProbeGate = kotlinx.coroutines.sync.Semaphore(3)

    /**
     * Candidate -> verification -> list. A candidate (URL sniff or page-JS report) only reaches the pill and
     * the sheet after [MediaSniffer.verify] confirms it is really media, probed with the WebView's own
     * User-Agent, cookies and the page as Referer. Safe to call from any thread.
     */
    private fun submitSniffCandidate(tab: BrowserTab, candidate: MediaSniffer.Sniffed) {
        if (com.invictus.xmd.preferences.Settings.isSniffIgnored(
                com.invictus.xmd.utils.UrlUtils.lenientUri(tab.url.orEmpty())?.host
            )
        ) return
        val key = MediaSniffer.normalizedKey(candidate)
        if (!tab.sniffSeen.add(key)) return
        val epoch = tab.sniffEpoch
        tab.sniffPending.incrementAndGet()
        activity?.runOnUiThread {
            if (!isAdded) {
                tab.sniffPending.decrementAndGet()
                return@runOnUiThread
            }
            val ua = runCatching { webViewFor(tab)?.settings?.userAgentString }.getOrNull()
            val page = tab.url
            val cookie = runCatching { cookiesFor(tab)?.getCookie(candidate.url) }.getOrNull()
            viewLifecycleOwner.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val verified = try {
                    sniffProbeGate.withPermit { MediaSniffer.verify(candidate, page, ua, cookie) }
                } finally {
                    if (tab.sniffEpoch == epoch) tab.sniffPending.decrementAndGet()
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    if (!isAdded || tab.sniffEpoch != epoch) return@withContext
                    if (verified != null) tab.sniffedMedia[key] = verified
                    if (isCurrentTab(tab)) updateSniffedMediaFab(tab)
                }
            }
        }
    }

    /** Reflects [tab]'s current sniffedMedia count onto the chip -- called
     *  from onPageStarted (clears it), and from shouldInterceptRequest's
     *  sniff hook every time a genuinely new stream URL is found. No-op
     *  visually unless [tab] is the tab currently on screen.
     *
     *  Also covers YouTube: MediaSniffer's URL/extension matching never
     *  catches YouTube's own signed googlevideo.com segment URLs (see
     *  LinkParser.isYoutubeVideoPage's doc comment), so a YouTube watch/
     *  shorts page shows the FAB purely off the page URL, independent of
     *  tab.sniffedMedia. Gated on BuildConfig.HAS_YOUTUBE_SUPPORT since
     *  the Lite build has no yt-dlp/quality-picker to hand the tap off to. */
    private fun updateSniffedMediaFab(tab: BrowserTab) {
        if (!isCurrentTab(tab)) return
        val count = tab.sniffedMedia.size
        sniffedMediaChecking = count > 0 && tab.sniffPending.get() > 0
        if (sniffedSheetStreams != null) {
            // Sheet is open: keep its rows in step with new / removed detections.
            val live = synchronized(tab.sniffedMedia) { tab.sniffedMedia.values.toList() }
            if (live.isEmpty()) sniffedSheetStreams = null else if (live != sniffedSheetStreams) sniffedSheetStreams = live
        }
        if (count == 0) {
            val url = tab.url
            if (com.invictus.xmd.BuildConfig.HAS_YOUTUBE_SUPPORT &&
                url != null && com.invictus.xmd.utils.LinkParser.isYoutubeVideoPage(url)
            ) {
                sniffedMediaFabText = getString(R.string.browser_fab_videos_one)
                sniffedMediaFabCount = 1
                sniffedMediaIsYoutubePage = true
                sniffedMediaFabVisible = true
                return
            }
            sniffedMediaFabVisible = false
            return
        }
        sniffedMediaFabCount = count
        sniffedMediaFabText = if (count == 1) {
            getString(R.string.browser_fab_videos_one)
        } else {
            getString(R.string.browser_fab_videos_many, count)
        }
        sniffedMediaIsYoutubePage = false
        sniffedMediaFabVisible = true
    }

    /** True when the found video is shown on the toolbar's Downloads button instead of the FAB. */
    private fun mediaOnToolbar(): Boolean = mediaButtonInToolbar && sniffedMediaFabVisible && !speedDialVisible

    /** Tap handler for the sniffed-media FAB -- branches on
     *  [sniffedMediaIsYoutubePage] since that variant has no
     *  tab.sniffedMedia entries for SniffedMediaSheet to list; it hands
     *  the current page URL straight to the same quality-picker flow a
     *  sheet row would (triggerSniffedMedia(needsPicker = true)) instead. */
    private fun onSniffedMediaFabTapped() {
        if (sniffedMediaIsYoutubePage) {
            val url = currentPageUrl() ?: return
            (activity as? Callbacks)?.triggerSniffedMedia(url, needsPicker = true)
            return
        }
        showSniffedMediaSheet()
    }

    /** Opens the Compose SniffedMediaSheet (see browserDialogHost's
     *  setContent in onViewCreated) listing every stream in the current
     *  tab's sniffedMedia. Tapping a row hands it straight to
     *  Callbacks.triggerSniffedMedia; each row also carries a copy button
     *  to grab the raw URL without starting a download. Phase 5 conversion
     *  -- this used to hand-build a BottomSheetDialog + one LinearLayout
     *  row per stream here; all of that now lives in SniffedMediaSheet.kt,
     *  this function is just the snapshot-and-open trigger. */
    private fun showSniffedMediaSheet() {
        val tab = tabs.getOrNull(currentTabIndex) ?: return
        // Snapshot under the same lock shouldInterceptRequest writes under --
        // sniffedMedia is a synchronizedMap precisely so this read (main
        // thread) can't race a concurrent write (WebView background thread).
        val streams = synchronized(tab.sniffedMedia) { tab.sniffedMedia.values.toList() }
        if (streams.isEmpty()) return
        sniffedSheetStreams = streams
    }

    /** Applies (or reverts) desktop-site emulation on [webView]: a desktop
     *  Chrome UA string plus wide-viewport rendering, same two settings a
     *  real browser's "Desktop site" toggle flips. Doesn't reload itself --
     *  callers that change this on an already-loaded page (the overflow
     *  menu toggle) are responsible for reloading afterwards so the new UA
     *  actually takes effect. */
    private fun applyDesktopMode(webView: WebView, desktop: Boolean) {
        webView.settings.userAgentString = if (desktop) DESKTOP_USER_AGENT else mobileUserAgent(webView.context)
        webView.settings.useWideViewPort = desktop
        webView.settings.loadWithOverviewMode = desktop
    }

    /** Copies UA/settings, a few in-page feature probes and the recent JS/network errors. */
    private fun copyDebugLog() {
        val wv = webViewFor(tabs.getOrNull(currentTabIndex))
        val probe = "(function(){try{return JSON.stringify({ua:navigator.userAgent," +
            "brands:(navigator.userAgentData&&navigator.userAgentData.brands)||null," +
            "pkc:typeof PublicKeyCredential,cookies:navigator.cookieEnabled," +
            "google:/continue with google/i.test(document.body.innerText)," +
            "apple:/continue with apple/i.test(document.body.innerText)," +
            "passkey:/passkey/i.test(document.body.innerText)});}catch(e){return 'probe failed '+e;}})()"
        fun finish(probeResult: String?) {
            val ctx = context ?: return
            val text = buildString {
                appendLine("url=${wv?.url}")
                appendLine("dns=${Settings.dnsMode()} shields=${Settings.adblockEnabled()} desktop=${isCurrentTabDesktopMode()}")
                appendLine("settingsUA=${wv?.settings?.userAgentString}")
                appendLine("probe=$probeResult")
                appendLine("---")
                append(com.invictus.xmd.domain.browser.WebDebugLog.dump())
            }
            val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("XMD debug log", text))
            android.widget.Toast.makeText(ctx, "Debug log copied", android.widget.Toast.LENGTH_SHORT).show()
        }
        if (wv != null) wv.evaluateJavascript(probe) { finish(it) } else finish(null)
    }

    /** Overflow menu's "Desktop site" checkbox -- flips the current tab
     *  only. Uses loadUrl() (a real fresh network request) instead of
     *  reload(), which was the actual bug: WebView's reload() can be
     *  served straight from its own HTTP cache, so a page fetched under
     *  the old UA string just came back byte-for-byte identical from
     *  cache -- the new UA never even reached the server on some sites.
     *  loadUrl() with the exact current URL forces a genuine new request.
     *  Cache mode is also forced to LOAD_NO_CACHE for just this one
     *  navigation (restored to the normal LOAD_DEFAULT right after
     *  starting it) so even a cached response under the *new* UA from an
     *  earlier visit can't mask a real mismatch -- guarantees this one
     *  load actually hits the server fresh. */
    private fun toggleDesktopMode() {
        val tab = tabs.getOrNull(currentTabIndex) ?: return
        tab.isDesktopMode = !tab.isDesktopMode
        val webView = webViewFor(tab) ?: return
        applyDesktopMode(webView, tab.isDesktopMode)
        val currentUrl = webView.url ?: tab.url
        if (currentUrl != null) {
            // Header (not cacheMode) so a fresh request is guaranteed: the old
            // cacheMode flip was reset before the navigation actually started.
            webView.loadUrl(currentUrl, mapOf("Cache-Control" to "no-cache", "Pragma" to "no-cache"))
        } else {
            webView.reload()
        }
    }

    private fun isCurrentTabDesktopMode(): Boolean = tabs.getOrNull(currentTabIndex)?.isDesktopMode == true

    private fun onAddLinkClicked() {
        val link = lastDetectedLink ?: return
        (activity as? Callbacks)?.triggerPrepare(listOf(link))
        clearDetectedLink()
    }

    // ── Long-press link/image context menu ──────────────────────────────

    /**
     * Chrome-style long-press menu. hitTestResult only ever reports
     * SRC_ANCHOR_TYPE (plain link), SRC_IMAGE_ANCHOR_TYPE (an image wrapped
     * in a link, e.g. `<a href><img></a>`), or IMAGE_TYPE (a bare image, no
     * link) for what we care about here -- anything else (plain text,
     * unlinked page area) shows no menu at all, same as a real browser.
     * Returns true from the long-click listener only when a menu was
     * actually shown, so an unrecognized hit falls through to WebView's
     * own default long-press behavior (text selection) instead of
     * silently eating the gesture.
     *
    * The menu is anchored to the touch point inside the single Compose root.
     */
    private fun showLinkContextMenu(
        result: WebView.HitTestResult,
        rawTouchX: Float,
        rawTouchY: Float
    ): Boolean {
        val linkUrl: String?
        val imageUrl: String?
        when (result.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                linkUrl = result.extra
                imageUrl = null
            }
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                // extra is the <img>'s src here; the wrapping <a>'s href isn't
                // exposed by this API at all, so "open in new tab" for this
                // case opens the image itself -- same as "open image in new
                // tab" would -- rather than silently doing nothing.
                linkUrl = result.extra
                imageUrl = result.extra
            }
            WebView.HitTestResult.IMAGE_TYPE -> {
                linkUrl = null
                imageUrl = result.extra
            }
            else -> return false
        }
        if (linkUrl.isNullOrBlank() && imageUrl.isNullOrBlank()) return false

        val hostLocation = IntArray(2)
        browserRoot.getLocationOnScreen(hostLocation)
        linkContextMenuState = LinkContextMenuState(
            touchX = rawTouchX - hostLocation[0],
            touchY = rawTouchY - hostLocation[1],
            linkUrl = linkUrl,
            imageUrl = imageUrl,
        )
        return true
    }

    /** Long-press menu -> "Hide element": starts the in-page picker on the element that was pressed. */
    private fun startElementPicker() {
        val view = webViewFor(tabs.getOrNull(currentTabIndex)) ?: return
        val script = AdBlocker.pickerScript(requireContext()) ?: return
        view.evaluateJavascript(script, null)
    }

    /** Opens [url] in a brand-new background... actually foreground tab,
     *  Chrome-style: the new tab becomes current and is shown immediately. */
    private fun openUrlInNewTab(url: String) = openTabFor(url, childOfCurrent = true)

    private fun openTabFor(url: String, childOfCurrent: Boolean) {
        val previousView = webViewFor(tabs.getOrNull(currentTabIndex))
        val newTab = BrowserTab(
            id = nextTabId++,
            url = url,
            parentTabId = if (childOfCurrent) tabs.getOrNull(currentTabIndex)?.id else null,
            isPrivate = childOfCurrent && tabs.getOrNull(currentTabIndex)?.isPrivate == true,
        )
        tabs.add(newTab)
        currentTabIndex = tabs.lastIndex
        showWebView()
        val view = ensureWebView(newTab)
        showNavLoadingVeil()
        view.loadUrl(url)
        crossfadeSwap(view, previousView)
        updateTabsCount()
    }

    private fun openUrlInBackgroundTab(url: String) {
        val parent = tabs.getOrNull(currentTabIndex)
        val newTab = BrowserTab(id = nextTabId++, url = url, parentTabId = parent?.id, isPrivate = parent?.isPrivate == true)
        val newPosition = (currentTabIndex + 1).coerceIn(0, tabs.size)
        tabs.add(newPosition, newTab)
        val view = ensureWebView(newTab)
        view.loadUrl(url)
        updateTabsCount()
        Toast.makeText(requireContext(), R.string.link_menu_open_background_tab, Toast.LENGTH_SHORT).show()
    }

    private fun copyLinkToClipboard(url: String) {
        val clipboard = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
        clipboard.setPrimaryClip(
            android.content.ClipData.newPlainText(getString(R.string.clipboard_link_label), url)
        )
        Toast.makeText(requireContext(), R.string.link_copied_toast, Toast.LENGTH_SHORT).show()
    }

    private fun currentPageUrl(): String? = tabs.getOrNull(currentTabIndex)?.url
        ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }

    /** Google Translate's website proxy -- reloads the current page through
     *  translate.google.com/translate rather than a real on-device
     *  translation engine, so it needs no API key or extra dependency; same
     *  trick most lightweight Android browsers use for a "Translate" menu
     *  item. [targetLangCode] is a Google Translate `tl` value (e.g. "hi",
     *  "es") from [TRANSLATE_LANGUAGES]. */
    private fun translateCurrentPage(targetLangCode: String) {
        val url = currentPageUrl() ?: return
        val translateUrl = "https://translate.google.com/translate?sl=auto&tl=$targetLangCode&u=" +
            android.net.Uri.encode(url)
        loadUrl(translateUrl)
    }

    private fun shareLink(url: String) {
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_TEXT, url)
        }
        startActivity(android.content.Intent.createChooser(intent, getString(R.string.link_menu_share_link)))
    }

    private data class InstallSheetState(
        val url: String,
        val title: String,
        val appInstalled: Boolean,
        val shortcutAdded: Boolean,
    )

    /** Opens the "Install Shortcut" sheet for the current page. */
    private fun showInstallShortcutSheet() {
        val url = currentPageUrl() ?: return
        val context = requireContext().applicationContext
        if (!androidx.core.content.pm.ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            Toast.makeText(requireContext(), R.string.add_to_home_screen_unsupported, Toast.LENGTH_SHORT).show()
            return
        }
        val title = tabs.getOrNull(currentTabIndex)?.title?.takeIf { it.isNotBlank() && it != "New tab" } ?: url
        installSheetState = InstallSheetState(
            url = url,
            title = title,
            appInstalled = PinnedShortcutUtils.isPinned(context, url, PinnedShortcutUtils.Mode.APP),
            shortcutAdded = PinnedShortcutUtils.isPinned(context, url, PinnedShortcutUtils.Mode.LINK),
        )
    }

    /**
     * Opens the icon if it is already there, otherwise asks the launcher to pin one with the
     * site's favicon and title. [PinnedShortcutReceiver] announces it once it is really placed.
     */
    private fun installShortcut(state: InstallSheetState, mode: PinnedShortcutUtils.Mode) {
        installSheetState = null
        val context = requireContext().applicationContext
        val launchIntent = PinnedShortcutUtils.launchIntent(context, state.url, state.title, mode)
        val present = if (mode == PinnedShortcutUtils.Mode.APP) state.appInstalled else state.shortcutAdded
        if (present) {
            context.startActivity(launchIntent)
            return
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val favicon = withContext(Dispatchers.IO) {
                com.invictus.xmd.utils.FaviconLoader.load(state.url)
            }
            if (!isAdded) return@launch

            val shortcutId = PinnedShortcutUtils.shortcutIdFor(state.url, mode)
            val shortcut = androidx.core.content.pm.ShortcutInfoCompat.Builder(context, shortcutId)
                .setShortLabel(state.title)
                .setLongLabel(state.title)
                .setIcon(PinnedShortcutUtils.buildIcon(context, favicon, R.mipmap.xmd))
                .setIntent(launchIntent)
                .build()

            val callback = android.app.PendingIntent.getBroadcast(
                context,
                shortcutId.hashCode(),
                android.content.Intent(context, PinnedShortcutReceiver::class.java)
                    .setAction(PinnedShortcutReceiver.ACTION_SHORTCUT_PINNED)
                    .putExtra(com.invictus.xmd.ui.WebAppActivity.EXTRA_URL, state.url)
                    .putExtra(com.invictus.xmd.ui.WebAppActivity.EXTRA_TITLE, state.title)
                    .putExtra(PinnedShortcutReceiver.EXTRA_MODE, mode.name),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
            )

            val requestSent = PinnedShortcutUtils.pin(context, shortcut, callback.intentSender)
            if (!requestSent && isAdded) {
                Toast.makeText(requireContext(), R.string.add_to_home_screen_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

}
