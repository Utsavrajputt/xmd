package com.invictus.xmd.ui.browser

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.invictus.xmd.domain.browser.PullRefreshGate

/** SwipeRefreshLayout that tells [gate] about each gesture before acting on it. */
class PullRefreshLayout(context: Context) : SwipeRefreshLayout(context) {
    var gate: PullRefreshGate? = null

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    init {
        // Finger travel is twice this: 192dp, longer than the stock 128dp.
        setDistanceToTriggerSync((TRIGGER_DP * resources.displayMetrics.density).toInt())
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = ev.x
            downY = ev.y
            gate?.onDown(SystemClock.uptimeMillis())
        } else {
            gate?.onMove(ev.x - downX, ev.y - downY, ev.pointerCount, slop)
        }
        return super.dispatchTouchEvent(ev)
    }

    private companion object {
        const val TRIGGER_DP = 96
    }
}
