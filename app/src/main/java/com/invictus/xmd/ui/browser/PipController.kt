package com.invictus.xmd.ui.browser

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import com.invictus.xmd.R

/** The video that may go into (or is in) Picture-in-Picture. */
data class PipState(
    val playing: Boolean,
    val hasPrev: Boolean,
    val hasNext: Boolean,
    val width: Int,
    val height: Int,
    val source: android.graphics.Rect?,
)

/**
 * Picture-in-Picture for a playing video: enters it when the user leaves the app while a video is
 * playing, shows previous / play-pause / next in the window, and pauses when the window is closed.
 *
 * [state] is null whenever PiP must not happen (setting off, no video on screen, private tab);
 * [onCommand] takes "play", "pause", "next" or "prev", [onModeChanged] tells when the window appears
 * or goes away, and [update] is to be called when the state changes.
 */
class PipController(
    private val activity: ComponentActivity,
    private val state: () -> PipState?,
    private val onCommand: (String) -> Unit,
    private val onModeChanged: (Boolean) -> Unit,
) {
    private val supported = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    private var attached = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            com.invictus.xmd.domain.browser.WebDebugLog.media("app pip button ${intent.getStringExtra(EXTRA_COMMAND)}")
            intent.getStringExtra(EXTRA_COMMAND)?.let(onCommand)
        }
    }

    // Android 12+ enters by itself (auto-enter, set in update); older versions need this.
    private val leaveHint = Runnable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return@Runnable
        val current = state()?.takeIf { it.playing } ?: return@Runnable
        runCatching { activity.enterPictureInPictureMode(params(current)) }
    }

    private val modeChanged = Consumer<PictureInPictureModeChangedInfo> { info ->
        onModeChanged(info.isInPictureInPictureMode)
        if (!info.isInPictureInPictureMode) {
            // Expanding brings the activity back to the front; closing leaves it stopped.
            // Some phones report this before the activity has come back, so look a moment later.
            activity.window.decorView.postDelayed({
                com.invictus.xmd.domain.browser.WebDebugLog.media("app after pip exit state=${activity.lifecycle.currentState}")
                if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) onCommand("pause")
            }, 400)
        }
    }

    fun attach() {
        if (!supported || attached) return
        attached = true
        ContextCompat.registerReceiver(activity, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        activity.addOnUserLeaveHintListener(leaveHint)
        activity.addOnPictureInPictureModeChangedListener(modeChanged)
        update()
    }

    fun detach() {
        if (!attached) return
        attached = false
        activity.removeOnUserLeaveHintListener(leaveHint)
        activity.removeOnPictureInPictureModeChangedListener(modeChanged)
        runCatching { activity.unregisterReceiver(receiver) }
        // Nothing left to show: don't let a later Home press shrink the app.
        runCatching { activity.setPictureInPictureParams(params(null)) }
    }

    /** Refreshes the window's buttons and shape, and whether leaving the app should enter PiP. */
    fun update() {
        if (!attached) return
        runCatching { activity.setPictureInPictureParams(params(state())) }
    }

    private fun params(current: PipState?): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(current?.playing == true)
        }
        if (current == null) return builder.build()
        builder.setAspectRatio(aspectRatio(current.width, current.height))
        current.source?.takeUnless { it.isEmpty }?.let { builder.setSourceRectHint(it) }
        builder.setActions(
            listOf(
                action(1, R.drawable.ic_media_prev, R.string.bg_playback_prev, "prev", current.hasPrev),
                if (current.playing) action(2, R.drawable.ic_media_pause, R.string.bg_playback_pause, "pause", true)
                else action(3, R.drawable.ic_media_play, R.string.bg_playback_play, "play", true),
                action(4, R.drawable.ic_media_next, R.string.bg_playback_next, "next", current.hasNext),
            ),
        )
        return builder.build()
    }

    private fun action(code: Int, icon: Int, label: Int, command: String, enabled: Boolean): RemoteAction {
        val intent = PendingIntent.getBroadcast(
            activity,
            code,
            Intent(ACTION).setPackage(activity.packageName).putExtra(EXTRA_COMMAND, command),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = activity.getString(label)
        return RemoteAction(Icon.createWithResource(activity, icon), title, title, intent).apply {
            isEnabled = enabled
        }
    }

    /** Android only accepts ratios between 1:2.39 and 2.39:1; unknown sizes count as 16:9. */
    private fun aspectRatio(width: Int, height: Int): Rational {
        if (width <= 0 || height <= 0) return Rational(16, 9)
        val ratio = (width.toFloat() / height).coerceIn(0.42f, 2.38f)
        return Rational((ratio * 1000).toInt(), 1000)
    }

    private companion object {
        const val ACTION = "com.invictus.xmd.PIP_COMMAND"
        const val EXTRA_COMMAND = "command"
    }
}
