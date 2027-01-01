package com.invictus.xmd.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.invictus.xmd.R
import com.invictus.xmd.ui.MainActivity
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** What the page is playing; null text fields fall back to the generic "Playing in background". */
data class NowPlaying(
    val title: String?,
    val artist: String?,
    val artworkUrl: String?,
    val playing: Boolean,
    val hasPrev: Boolean,
    val hasNext: Boolean,
)

/**
 * Keeps the app process alive (foreground priority + partial wake lock) while
 * the user has "Background playback" on and a page is playing, so audio/video
 * keeps playing after minimizing or locking the screen. BrowserFragment starts
 * it when playback begins and stops it when the player's tab or page is gone.
 *
 * Shows a media-player notification backed by a [MediaSession], so previous / play-pause / next also work
 * from the lock screen and headsets. Paused: the wake lock is dropped and the notification can be swiped away.
 */
class BackgroundPlaybackService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var session: MediaSession? = null
    private var artwork: Bitmap? = null
    private var artworkUrl: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        startPending = false
        createChannel()
        session = MediaSession(this, "xmd_bg_playback").apply {
            setCallback(
                object : MediaSession.Callback() {
                    override fun onPlay() = send(CMD_PLAY)
                    override fun onPause() = send(CMD_PAUSE)
                    override fun onSkipToNext() = send(CMD_NEXT)
                    override fun onSkipToPrevious() = send(CMD_PREV)
                },
                Handler(Looper.getMainLooper()),
            )
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every start may come through startForegroundService, so go foreground before anything else.
        goForeground(build())
        when (val action = intent?.action) {
            null -> render()
            ACTION_DISMISS -> quit()
            // No handler: the page is gone (process restarted), so the notification is a leftover.
            else -> if (commandHandler == null) quit() else {
                render()
                send(action)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // A newer start may already be pending; only the current instance clears the flag.
        if (instance === this) {
            instance = null
            if (!startPending) isActive = false
        }
        releaseWakeLock()
        session?.release()
        session = null
        super.onDestroy()
    }

    private fun send(command: String) {
        commandHandler?.invoke(command)
    }

    private fun quit() {
        isActive = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        notifications().cancel(NOTIFICATION_ID)
        stopSelf()
    }

    private fun render() {
        val now = nowPlaying
        loadArtwork(now?.artworkUrl)
        updateSession(now)
        val notification = build()
        if (now?.playing != false) {
            acquireWakeLock()
            goForeground(notification)
        } else {
            releaseWakeLock()
            // Before Android 13 a foreground notification can't be swiped away, so detach it while paused.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                goForeground(notification)
            } else {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
                notifications().notify(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun goForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: IllegalStateException) {
            // Android 12+ may refuse when a detached service resumes without a tap; the notification still updates.
            notifications().notify(NOTIFICATION_ID, notification)
        }
    }

    private fun updateSession(now: NowPlaying?) {
        val session = session ?: return
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
        if (now?.hasPrev == true) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (now?.hasNext == true) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        val playing = now?.playing != false
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                    if (playing) 1f else 0f,
                )
                .build(),
        )
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title(now))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, now?.artist.orEmpty())
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
                .build(),
        )
    }

    private fun title(now: NowPlaying?) = now?.title ?: getString(R.string.bg_playback_notification_title)

    private fun build(): Notification {
        val now = nowPlaying
        val playing = now?.playing != false
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_xmd)
            .setContentTitle(title(now))
            .setContentText(now?.artist ?: getString(R.string.bg_playback_notification_text))
            .setLargeIcon(artwork)
            .setContentIntent(openApp)
            .setDeleteIntent(command(ACTION_DISMISS))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(playing)

        val buttons = mutableListOf<Notification.Action>()
        fun button(icon: Int, label: Int, action: String) {
            buttons += Notification.Action.Builder(
                Icon.createWithResource(this, icon), getString(label), command(action),
            ).build()
        }
        if (now != null) {
            if (now.hasPrev) button(R.drawable.ic_media_prev, R.string.bg_playback_prev, CMD_PREV)
            if (playing) button(R.drawable.ic_media_pause, R.string.bg_playback_pause, CMD_PAUSE)
            else button(R.drawable.ic_media_play, R.string.bg_playback_play, CMD_PLAY)
            if (now.hasNext) button(R.drawable.ic_media_next, R.string.bg_playback_next, CMD_NEXT)
        }
        buttons.forEach { builder.addAction(it) }
        builder.setStyle(
            Notification.MediaStyle()
                .setMediaSession(session?.sessionToken)
                .setShowActionsInCompactView(*IntArray(buttons.size) { it }),
        )
        return builder.build()
    }

    private fun command(action: String): PendingIntent = PendingIntent.getForegroundService(
        this,
        0,
        Intent(this, BackgroundPlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun loadArtwork(url: String?) {
        if (url == artworkUrl) return
        artworkUrl = url
        artwork = null
        if (url == null || !url.startsWith("http", ignoreCase = true)) return
        thread {
            val bitmap = runCatching { download(url) }.getOrNull() ?: return@thread
            Handler(Looper.getMainLooper()).post {
                if (instance === this && artworkUrl == url) {
                    artwork = bitmap
                    render()
                }
            }
        }
    }

    private fun download(url: String): Bitmap? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        val bytes = try {
            connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_ARTWORK_BYTES) return null
                }
                out.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_ARTWORK_PX) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xmd:bg_playback").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    private fun notifications() = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun createChannel() {
        val nm = notifications()
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.bg_playback_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "xmd_bg_playback"
        private const val NOTIFICATION_ID = 7421
        private const val MAX_ARTWORK_BYTES = 2 * 1024 * 1024
        private const val MAX_ARTWORK_PX = 512
        private const val ACTION_DISMISS = "dismiss"

        // Commands, matching the ones BackgroundPlaybackScript understands.
        private const val CMD_PLAY = "play"
        private const val CMD_PAUSE = "pause"
        private const val CMD_NEXT = "next"
        private const val CMD_PREV = "prev"

        // Main thread only.
        private var instance: BackgroundPlaybackService? = null
        var nowPlaying: NowPlaying? = null
        var commandHandler: ((String) -> Unit)? = null

        /** True from a successful [start] until the controls are stopped or swiped away. */
        var isActive = false
            private set
        private var startPending = false

        fun start(context: Context) {
            // Android 12+ refuses this from the background; the next call while visible succeeds.
            isActive = runCatching {
                ContextCompat.startForegroundService(context, Intent(context, BackgroundPlaybackService::class.java))
            }.isSuccess
            startPending = isActive && instance == null
        }

        /** Redraws the notification after [nowPlaying] changed. */
        fun refresh() {
            instance?.render()
        }

        fun stop(context: Context) {
            isActive = false
            startPending = false
            context.stopService(Intent(context, BackgroundPlaybackService::class.java))
            // A paused notification may be detached from the service.
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
        }
    }
}
