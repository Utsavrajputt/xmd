package com.invictus.xmd.share

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.invictus.xmd.R
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.share.server.ServerError
import com.invictus.xmd.share.server.ServerState
import com.invictus.xmd.share.server.ShareAssets
import com.invictus.xmd.share.server.ShareContext
import com.invictus.xmd.share.server.ShareSecurity
import com.invictus.xmd.share.server.ShareServer
import com.invictus.xmd.share.storage.FileStorageAdapter
import com.invictus.xmd.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * Foreground service that owns the Wi-Fi Transfer server. State is exposed through the
 * static [state] flow so a UI or tile can observe it without binding.
 */
class FileServerService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private lateinit var settings: ShareSettings
    private val network by lazy { NetworkHelper(applicationContext) }

    private var server: ShareServer? = null
    private var ipJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile private var lastUrls: List<String> = emptyList()
    @Volatile private var inForeground = false

    override fun onCreate() {
        super.onCreate()
        settings = ShareSettings(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.share_channel_name), NotificationManager.IMPORTANCE_LOW)
                .apply { description = getString(R.string.share_channel_desc) },
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopServer(startId)
            ACTION_TOGGLE_READONLY -> {
                if (server != null) {
                    settings.readOnly = !settings.readOnly
                    updateNotification()
                } else if (!inForeground) {
                    stopSelf(startId)
                }
            }
            else -> startServer()
        }
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------ start / stop

    private fun startServer() {
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
            inForeground = true
        } catch (e: Exception) {
            _state.value = ServerState.Error(ServerError.OTHER)
            stopSelf()
            return
        }
        _state.value = ServerState.Starting
        scope.launch { mutex.withLock { startLocked() } }
    }

    private suspend fun startLocked() {
        if (server != null) return // duplicate start while already running

        val root = File(Settings.defaultSaveLocation())
        val rootOk = withContext(Dispatchers.IO) { root.isDirectory || root.mkdirs() } && root.canRead() && root.canWrite()
        if (!rootOk) return fail(ServerError.STORAGE, 0)

        val port = settings.port
        if (!awaitPortFree(port)) return fail(ServerError.PORT_BUSY, port)

        val srv = ShareServer(
            ShareContext(settings, FileStorageAdapter(root), ShareSecurity(settings), ShareAssets(applicationContext)),
        )
        try {
            withContext(Dispatchers.IO) { srv.start(port) }
        } catch (t: Throwable) {
            return fail(if (isBindFailure(t)) ServerError.PORT_BUSY else ServerError.OTHER, port)
        }
        server = srv
        _state.value = ServerState.AwaitNetwork
        updateNotification()
        // The socket is bound to 0.0.0.0, so address changes only refresh the displayed URLs.
        ipJob = scope.launch { network.ipFlow().collect { onAddresses(it, port) } }
    }

    private fun onAddresses(ips: List<String>, port: Int) {
        val urls = ips.map { "http://$it:$port" }
        lastUrls = urls
        if (urls.isEmpty()) {
            _state.value = ServerState.AwaitNetwork
            releaseLocks()
        } else {
            _state.value = ServerState.Running(urls)
            acquireLocks()
        }
        updateNotification()
    }

    private fun stopServer(startId: Int) {
        scope.launch {
            mutex.withLock {
                ipJob?.cancel(); ipJob = null
                server?.let { s -> withContext(Dispatchers.IO) { runCatching { s.stop() } } }
                server = null
                lastUrls = emptyList()
                releaseLocks()
                _state.value = ServerState.UserStopped
            }
            runOnMain {
                leaveForeground()
                stopSelf(startId) // no-op if a newer start command arrived meanwhile
            }
        }
    }

    private fun fail(kind: ServerError, port: Int) {
        _state.value = ServerState.Error(kind, port)
        val msg = when (kind) {
            ServerError.PORT_BUSY -> getString(R.string.share_err_port_busy, port)
            ServerError.STORAGE -> getString(R.string.share_err_storage)
            ServerError.OTHER -> getString(R.string.share_err_generic)
        }
        runOnMain {
            Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
            leaveForeground()
            stopSelf()
        }
    }

    /** Probes the port first (retrying briefly after a restart) so the user gets a clear error. */
    private suspend fun awaitPortFree(port: Int): Boolean {
        repeat(3) {
            val free = withContext(Dispatchers.IO) {
                try {
                    ServerSocket().use { s ->
                        s.reuseAddress = true
                        s.bind(InetSocketAddress(port))
                    }
                    true
                } catch (e: IOException) {
                    false
                }
            }
            if (free) return true
            delay(300)
        }
        return false
    }

    private fun isBindFailure(t: Throwable): Boolean {
        var c: Throwable? = t
        while (c != null) { if (c is BindException) return true; c = c.cause }
        return false
    }

    // ------------------------------------------------------------ locks

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (!settings.keepAwake) return
        val wl = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xmd:share").apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        if (!wl.isHeld) wl.acquire(LOCK_TIMEOUT_MS)
        val fl = wifiLock ?: (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "xmd:share").apply { setReferenceCounted(false) }
            .also { wifiLock = it }
        if (!fl.isHeld) fl.acquire()
    }

    private fun releaseLocks() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
    }

    // ------------------------------------------------------------ notification

    private fun buildNotification(): Notification {
        val st = _state.value
        val urls = lastUrls
        val headline = when {
            st is ServerState.Running && urls.isNotEmpty() ->
                if (urls.size == 1) urls[0] else "${urls[0]}  +${urls.size - 1}"
            st is ServerState.AwaitNetwork -> getString(R.string.share_notif_waiting)
            else -> getString(R.string.share_notif_starting)
        }
        val mode = getString(if (settings.readOnly) R.string.share_notif_readonly else R.string.share_notif_uploads_allowed)
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_share_tile)
            .setContentTitle(getString(R.string.share_notif_title))
            .setContentText(headline)
            .setStyle(NotificationCompat.BigTextStyle().bigText((urls.ifEmpty { listOf(headline) } + mode).joinToString("\n")))
            .setSubText(mode)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .addAction(0, getString(R.string.share_action_stop), servicePendingIntent(ACTION_STOP, 1))
        if (st is ServerState.Running || st is ServerState.AwaitNetwork) {
            b.addAction(
                0,
                getString(if (settings.readOnly) R.string.share_action_allow_uploads else R.string.share_action_make_readonly),
                servicePendingIntent(ACTION_TOGGLE_READONLY, 2),
            )
        }
        return b.build()
    }

    private fun updateNotification() {
        if (!inForeground) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this, requestCode,
            Intent(this, FileServerService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun leaveForeground() {
        if (inForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
    }

    private fun runOnMain(block: () -> Unit) {
        Handler(Looper.getMainLooper()).post(block)
    }

    override fun onDestroy() {
        ipJob?.cancel()
        val s = server
        server = null
        if (s != null) Thread { runCatching { s.stop() } }.start()
        releaseLocks()
        if (_state.value !is ServerState.Error) _state.value = ServerState.UserStopped
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.invictus.xmd.share.START"
        const val ACTION_STOP = "com.invictus.xmd.share.STOP"
        const val ACTION_TOGGLE_READONLY = "com.invictus.xmd.share.TOGGLE_READONLY"
        private const val CHANNEL_ID = "xmd_share"
        private const val NOTIFICATION_ID = 7430
        private const val LOCK_TIMEOUT_MS = 12L * 60 * 60 * 1000

        private val _state = MutableStateFlow<ServerState>(ServerState.UserStopped)
        val state: StateFlow<ServerState> = _state.asStateFlow()

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, FileServerService::class.java).setAction(ACTION_START),
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, FileServerService::class.java).setAction(ACTION_STOP))
        }
    }
}
