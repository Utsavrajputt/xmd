package com.invictus.xmd.ui.browser

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.invictus.xmd.R

/**
 * Callback of requestPinShortcut(): the system broadcasts it only once the launcher has
 * actually placed the icon, so this is where "installed" is announced.
 */
class PinnedShortcutReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_SHORTCUT_PINNED = "com.invictus.xmd.action.SHORTCUT_PINNED"
        const val EXTRA_MODE = "extra_mode"
        private const val CHANNEL_ID = "installed_shortcuts"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val url = intent.getStringExtra(com.invictus.xmd.ui.WebAppActivity.EXTRA_URL)
        val title = intent.getStringExtra(com.invictus.xmd.ui.WebAppActivity.EXTRA_TITLE)
        val mode = PinnedShortcutUtils.Mode.values()
            .firstOrNull { it.name == intent.getStringExtra(EXTRA_MODE) }
        if (url == null || title == null || mode == null || !notify(context, url, title, mode)) {
            Toast.makeText(context, R.string.add_to_home_screen_added, Toast.LENGTH_SHORT).show()
        }
    }

    /** False when notifications are off, so the caller can fall back to a toast. */
    private fun notify(context: Context, url: String, title: String, mode: PinnedShortcutUtils.Mode): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.install_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        }
        val id = PinnedShortcutUtils.shortcutIdFor(url, mode).hashCode()
        val open = PendingIntent.getActivity(
            context,
            id,
            PinnedShortcutUtils.launchIntent(context, url, title, mode),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(context.getString(R.string.install_done_title, title))
            .setContentText(context.getString(R.string.install_tap_to_open))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        return runCatching { manager.notify(id, notification) }.isSuccess
    }
}
