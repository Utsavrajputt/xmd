package com.invictus.xmd.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.invictus.xmd.R

/** Chrome-style "Close all incognito tabs" notification, shown while any incognito tab is open. */
object IncognitoNotification {

    private const val CHANNEL_ID = "incognito_tabs"
    private const val NOTIFICATION_ID = 7450

    /** Set by the browser while its view exists; closes every incognito tab. */
    var closeTabs: (() -> Unit)? = null

    /** A tap that arrived while there was no browser view; handled when it comes back. */
    var closeRequested = false

    private var shown = false

    fun update(context: Context, hasIncognitoTabs: Boolean) {
        if (!hasIncognitoTabs) return cancel(context)
        if (shown) return
        val app = context.applicationContext
        val manager = NotificationManagerCompat.from(app)
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    app.getString(R.string.incognito_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        }
        val close = PendingIntent.getBroadcast(
            app, 0, Intent(app, IncognitoCloseReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_incognito)
            .setContentTitle(app.getString(R.string.incognito_notification_title))
            .setContentText(app.getString(R.string.incognito_notification_text))
            .setContentIntent(close)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .build()
        // Throws only if the permission was revoked between the check and here.
        shown = runCatching { manager.notify(NOTIFICATION_ID, notification) }.isSuccess
    }

    fun cancel(context: Context) {
        shown = false
        NotificationManagerCompat.from(context.applicationContext).cancel(NOTIFICATION_ID)
    }
}

class IncognitoCloseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // After process death there are no tabs left, so removing the notification is all there is to do.
        val close = IncognitoNotification.closeTabs
        if (close != null) close() else IncognitoNotification.closeRequested = true
        IncognitoNotification.cancel(context)
    }
}
