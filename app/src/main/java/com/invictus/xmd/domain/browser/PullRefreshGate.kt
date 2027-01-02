package com.invictus.xmd.domain.browser

/**
 * Decides, per touch gesture, whether pull-to-refresh may start -- the way Chrome does it:
 * only a gesture that begins with the page (and every scroller under the finger) at the top,
 * first moves downwards, and isn't consumed by the page itself.
 *
 * The page half of the answer comes from [PullRefreshScript]; the WebView can't see inner
 * scrollers, CSS overscroll-behavior or preventDefault from native code.
 */
class PullRefreshGate {
    private enum class Page { SILENT, STARTED, ALLOWED, BLOCKED }

    // Written by the JavaScript bridge thread, read by the UI thread.
    @Volatile private var page = Page.SILENT

    private var downAt = 0L
    private var inDown = false
    private var sawDown = false
    private var directionKnown = false
    private var cancelled = false
    private var released = false

    fun onDown(now: Long) {
        page = Page.SILENT
        downAt = now
        inDown = true
        sawDown = false
        directionKnown = false
        cancelled = false
        released = false
    }

    /** Every later event of the gesture; [dx]/[dy] are measured from the down point. */
    fun onMove(dx: Float, dy: Float, pointers: Int, slop: Int) {
        inDown = false
        if (released) return
        if (pointers > 1) cancelled = true
        if (!directionKnown && (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop)) {
            directionKnown = true
            if (dy <= 0 || kotlin.math.abs(dx) > dy) cancelled = true
        }
    }

    /** "block", "start" (page is at the top) or "allow" (and it left the first move alone). */
    fun onPageReport(state: String) {
        when (state) {
            "block" -> page = Page.BLOCKED
            "start" -> if (page == Page.SILENT) page = Page.STARTED
            "allow" -> if (page == Page.STARTED) page = Page.ALLOWED
        }
    }

    /** The answer for SwipeRefreshLayout's "can the child still scroll up?". */
    fun blocksPull(rootScrolled: Boolean, now: Long): Boolean {
        if (inDown) {
            // Must answer "no" here, or SwipeRefreshLayout never tracks the finger.
            sawDown = true
            if (rootScrolled) cancelled = true
            return rootScrolled
        }
        if (released) return false
        if (cancelled || !sawDown || rootScrolled) return true
        val open = page == Page.ALLOWED ||
            // No script on this document (error page, JavaScript off): don't lose refresh.
            (page == Page.SILENT && now - downAt > NO_SCRIPT_MS)
        released = open
        return !open
    }

    private companion object {
        const val NO_SCRIPT_MS = 400L
    }
}
