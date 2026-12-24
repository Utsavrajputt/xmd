package com.invictus.xmd.share

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.text.format.Formatter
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
import com.invictus.xmd.domain.download.CategoryDetector
import com.invictus.xmd.share.receive.QueueReceiveSink
import com.invictus.xmd.share.receive.ReceiveRecorder
import com.invictus.xmd.share.server.ApprovalManager
import com.invictus.xmd.share.server.FileApprovalManager
import com.invictus.xmd.share.server.ServerError
import com.invictus.xmd.share.server.ServerState
import com.invictus.xmd.share.server.ShareAssets
import com.invictus.xmd.share.server.ShareContext
import com.invictus.xmd.share.server.ShareLinks
import com.invictus.xmd.share.server.ShareSecurity
import com.invictus.xmd.share.receive.ResumableUploads
import com.invictus.xmd.share.server.ShareServer
import com.invictus.xmd.share.tls.TlsStore
import com.invictus.xmd.share.server.TlsStatus
import com.invictus.xmd.share.server.ThumbnailProvider
import com.invictus.xmd.share.server.TransferStats
import com.invictus.xmd.share.ui.TransferActivity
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
import kotlinx.coroutines.flow.combine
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

    @Volatile private var server: ShareServer? = null
    private var ipJob: Job? = null
    private var approvalJob: Job? = null
    private var security: ShareSecurity? = null
    private var thumbs: ThumbnailProvider? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile private var lastUrls: List<String> = emptyList()
    @Volatile private var lastIps: List<String> = emptyList()
    @Volatile private var scheme = "http"
    /** Certificate in use while serving HTTPS, so a new network address it doesn't cover triggers a restart. */
    @Volatile private var tlsLoaded: TlsStore.Loaded? = null
    private var advertiser: NearbyAdvertiser? = null
    @Volatile private var inForeground = false

    override fun onCreate() {
        super.onCreate()
        settings = ShareSettings(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.share_channel_name), NotificationManager.IMPORTANCE_LOW)
                .apply { description = getString(R.string.share_channel_desc) },
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(APPROVAL_CHANNEL_ID, getString(R.string.share_approval_channel_name), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = getString(R.string.share_approval_channel_desc) },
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
            ACTION_APPROVE, ACTION_DENY -> {
                intent?.getStringExtra(EXTRA_IP)?.let { ip ->
                    if (intent?.action == ACTION_APPROVE) approvals.allow(ip) else approvals.deny(ip)
                }
                if (server == null && !inForeground) stopSelf(startId)
            }
            ACTION_FILE_ACCEPT, ACTION_FILE_REJECT -> {
                intent?.getStringExtra(EXTRA_REQUEST_ID)?.let { id ->
                    if (intent?.action == ACTION_FILE_ACCEPT) fileApprovals.accept(id) else fileApprovals.reject(id)
                }
                if (server == null && !inForeground) stopSelf(startId)
            }
            ACTION_SETTINGS_CHANGED -> {
                if (server != null) {
                    // "Use without network" may have flipped: re-evaluate what to advertise.
                    if (_state.value is ServerState.Running || _state.value is ServerState.AwaitNetwork) {
                        onAddresses(lastIps, settings.port)
                    }
                    if (settings.keepAwake && _state.value is ServerState.Running) acquireLocks() else if (!settings.keepAwake) releaseLocks()
                    updateNotification()
                } else if (!inForeground) {
                    stopSelf(startId)
                }
            }
            ACTION_RESET_SESSIONS -> {
                security?.invalidateAll()
                if (server == null && !inForeground) stopSelf(startId)
            }
            ACTION_RESTART -> restartServer()
            else -> startServer()
        }
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------ start / stop

    private fun enterForeground(): Boolean {
        return try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
            inForeground = true
            true
        } catch (e: Exception) {
            _state.value = ServerState.Error(ServerError.OTHER)
            stopSelf()
            false
        }
    }

    private fun startServer() {
        if (!enterForeground()) return
        // A duplicate start while already serving must not leave the state stuck on Starting
        // (startLocked returns early and nothing would move it back).
        if (server == null) _state.value = ServerState.Starting
        scope.launch { mutex.withLock { startLocked() } }
    }

    private fun restartServer() {
        if (!enterForeground()) return
        _state.value = ServerState.Starting
        scope.launch { mutex.withLock { stopLocked(); startLocked() } }
    }

    private suspend fun startLocked() {
        if (server != null) return // duplicate start while already running

        // Every enabled shared folder appears under one parent root (see SharedFolders / MultiRootStorage).
        val storage = withContext(Dispatchers.IO) { SharedFolders.openStorage(settings) }
            ?: return fail(ServerError.STORAGE, 0)

        val port = settings.port
        if (!awaitPortFree(port)) return fail(ServerError.PORT_BUSY, port)

        val sec = ShareSecurity(settings)
        val thumbProvider = ThumbnailProvider(File(cacheDir, "share-thumbs")).also { it.clear() } // drop leftovers from a killed run
        val srv = ShareServer(
            ShareContext(
                settings = settings,
                apps = AppCatalog(applicationContext),
                storage = storage,
                receiveBase = storage.primary,
                security = sec,
                assets = ShareAssets(applicationContext),
                approvals = approvals,
                fileApprovals = fileApprovals,
                receiver = ReceiveRecorder(QueueReceiveSink()),
                thumbs = thumbProvider,
                shares = shareLinks,
                stats = stats,
                resumable = ResumableUploads(File(filesDir, ResumableUploads.INDEX_FILE)),
                categoryFolder = { name -> runCatching { CategoryDetector.detect(name, name).folderName }.getOrNull() },
            ),
        )
        // HTTPS is optional: any problem with the certificate or the TLS listener falls back to plain HTTP
        // (and the screen says so) instead of leaving the user with no server.
        var tls: TlsStore.Loaded? = null
        var tlsState = TlsStatus.OFF
        if (settings.useHttps && HTTPS_SUPPORTED) {
            // RSA key generation can take a few seconds on a slow phone, so it stays off the main thread.
            tls = runCatching {
                withContext(Dispatchers.IO) { TlsStore(File(filesDir, TLS_DIR)).load(NetworkHelper.scan()) }
            }.getOrNull()
            if (tls == null) tlsState = TlsStatus.UNAVAILABLE
        }
        try {
            try {
                withContext(Dispatchers.IO) { srv.start(port, tls) }
            } catch (t: Throwable) {
                if (tls == null || isBindFailure(t)) throw t
                tls = null
                tlsState = TlsStatus.UNAVAILABLE
                withContext(Dispatchers.IO) { srv.start(port, null) }
            }
        } catch (t: Throwable) {
            return fail(if (isBindFailure(t)) ServerError.PORT_BUSY else ServerError.OTHER, port)
        }
        if (tls != null) tlsState = TlsStatus.ON
        _tls.value = tlsState
        scheme = if (tls != null) "https" else "http"
        tlsLoaded = tls
        server = srv
        security = sec
        thumbs = thumbProvider
        _state.value = ServerState.AwaitNetwork
        updateNotification()
        approvalJob = scope.launch {
            combine(approvals.pending, fileApprovals.pending, screenVisible) { ips, files, visible -> Triple(ips, files, visible) }
                .collect { (ips, files, visible) ->
                    // With the Transfer screen in front the prompts show inline instead.
                    updateApprovalNotification(if (visible) emptyList() else ips)
                    updateFileNotification(if (visible) emptyList() else files)
                }
        }
        // The socket is bound to 0.0.0.0, so address changes only refresh the displayed URLs.
        ipJob = scope.launch { network.ipFlow().collect { onAddresses(it, port) } }
    }

    private fun onAddresses(ips: List<String>, port: Int) {
        val cert = tlsLoaded
        if (cert != null && !TlsStore.covers(cert.hosts, ips)) {
            // A new network address isn't in the certificate: restart so a matching one is made.
            restartServer()
            return
        }
        lastIps = ips
        val urls = ips.map { "$scheme://$it:$port" }
        if (urls.isNotEmpty()) {
            lastUrls = urls
            _state.value = ServerState.Running(urls)
            acquireLocks()
        } else if (settings.allowLocalOnly) {
            // No Wi-Fi/hotspot: the socket is on 0.0.0.0 so loopback already works; advertise it.
            val local = listOf("$scheme://127.0.0.1:$port")
            lastUrls = local
            _state.value = ServerState.Running(local, localOnly = true)
            acquireLocks()
        } else {
            lastUrls = urls
            _state.value = ServerState.AwaitNetwork
            releaseLocks()
        }
        // Nearby discovery only makes sense on a real network, not in this-phone-only mode.
        val adv = advertiser ?: NearbyAdvertiser(applicationContext).also { advertiser = it }
        adv.update(settings.discoverable && urls.isNotEmpty(), port, scheme == "https")
        updateNotification()
    }

    private suspend fun stopLocked() {
        ipJob?.cancel(); ipJob = null
        approvalJob?.cancel(); approvalJob = null
        updateApprovalNotification(emptyList())
        updateFileNotification(emptyList())
        server?.let { s -> withContext(Dispatchers.IO) { runCatching { s.stop() } } }
        server = null
        security = null
        thumbs?.clear(); thumbs = null
        shareLinks.clear()
        stats.clear()
        approvals.clear()
        fileApprovals.clear()
        lastUrls = emptyList()
        lastIps = emptyList()
        advertiser?.stop()
        scheme = "http"
        tlsLoaded = null
        _tls.value = TlsStatus.OFF
        releaseLocks()
        _state.value = ServerState.UserStopped
    }

    private fun stopServer(startId: Int) {
        scope.launch {
            mutex.withLock { stopLocked() }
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

    private fun updateApprovalNotification(pending: List<String>) {
        val nm = getSystemService(NotificationManager::class.java)
        if (pending.isEmpty() || !settings.approvalNotifications) {
            nm.cancel(APPROVAL_NOTIFICATION_ID)
            return
        }
        val ip = pending.first()
        val text = if (pending.size == 1) getString(R.string.share_approval_text, ip)
        else getString(R.string.share_approval_text_more, ip, pending.size - 1)
        fun action(action: String, code: Int) = PendingIntent.getService(
            this, code,
            Intent(this, FileServerService::class.java).setAction(action)
                .setData(Uri.parse("xmd-share://$action/$ip")).putExtra(EXTRA_IP, ip),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(
            APPROVAL_NOTIFICATION_ID,
            NotificationCompat.Builder(this, APPROVAL_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_share_tile)
                .setContentTitle(getString(R.string.share_approval_title))
                .setContentText(text)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOnlyAlertOnce(true)
                .setAutoCancel(false)
                .setTimeoutAfter(60_000)
                .setContentIntent(
                    PendingIntent.getActivity(
                        this, 3, Intent(this, TransferActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .addAction(0, getString(R.string.share_approval_allow), action(ACTION_APPROVE, 4))
                .addAction(0, getString(R.string.share_approval_deny), action(ACTION_DENY, 5))
                .build(),
        )
    }

    private fun updateFileNotification(pending: List<FileApprovalManager.Request>) {
        val nm = getSystemService(NotificationManager::class.java)
        if (pending.isEmpty() || !settings.approvalNotifications) {
            nm.cancel(FILE_NOTIFICATION_ID)
            return
        }
        val r = pending.first()
        var text = if (r.size > 0) {
            getString(R.string.share_file_request_text, r.name, Formatter.formatShortFileSize(this, r.size), r.ip)
        } else {
            getString(R.string.share_file_request_text_nosize, r.name, r.ip)
        }
        if (pending.size > 1) text += "  (+${pending.size - 1})"
        fun action(action: String, code: Int) = PendingIntent.getService(
            this, code,
            Intent(this, FileServerService::class.java).setAction(action)
                .setData(Uri.parse("xmd-share://$action/${r.id}")).putExtra(EXTRA_REQUEST_ID, r.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(
            FILE_NOTIFICATION_ID,
            NotificationCompat.Builder(this, APPROVAL_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_share_tile)
                .setContentTitle(getString(R.string.share_file_notif_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(60_000)
                .setContentIntent(
                    PendingIntent.getActivity(
                        this, 6, Intent(this, TransferActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .addAction(0, getString(R.string.share_file_accept), action(ACTION_FILE_ACCEPT, 7))
                .addAction(0, getString(R.string.share_file_reject), action(ACTION_FILE_REJECT, 8))
                .build(),
        )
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

    /**
     * Android 15+ calls this when a dataSync service has used its 6 hours (only for apps targeting 35+).
     * Stopping right away avoids the system crashing the app; [onDestroy] shuts the server down, and
     * half-finished uploads can be resumed once the server is started again.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        getSystemService(NotificationManager::class.java).notify(
            TIME_LIMIT_NOTIFICATION_ID,
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_share_tile)
                .setContentTitle(getString(R.string.share_time_limit_title))
                .setContentText(getString(R.string.share_time_limit_body))
                .setAutoCancel(true)
                .setContentIntent(
                    PendingIntent.getActivity(
                        this, 0,
                        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .build(),
        )
        leaveForeground()
        stopSelf()
    }

    override fun onDestroy() {
        ipJob?.cancel()
        approvalJob?.cancel()
        getSystemService(NotificationManager::class.java).cancel(APPROVAL_NOTIFICATION_ID)
        getSystemService(NotificationManager::class.java).cancel(FILE_NOTIFICATION_ID)
        approvals.clear()
        fileApprovals.clear()
        shareLinks.clear()
        thumbs?.clear()
        val s = server
        server = null
        if (s != null) Thread { runCatching { s.stop() } }.start()
        releaseLocks()
        advertiser?.stop()
        _tls.value = TlsStatus.OFF
        if (_state.value !is ServerState.Error) _state.value = ServerState.UserStopped
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.invictus.xmd.share.START"
        const val ACTION_STOP = "com.invictus.xmd.share.STOP"
        const val ACTION_TOGGLE_READONLY = "com.invictus.xmd.share.TOGGLE_READONLY"
        const val ACTION_APPROVE = "com.invictus.xmd.share.APPROVE"
        const val ACTION_DENY = "com.invictus.xmd.share.DENY"
        const val ACTION_FILE_ACCEPT = "com.invictus.xmd.share.FILE_ACCEPT"
        const val ACTION_FILE_REJECT = "com.invictus.xmd.share.FILE_REJECT"
        const val ACTION_RESTART = "com.invictus.xmd.share.RESTART"
        const val ACTION_SETTINGS_CHANGED = "com.invictus.xmd.share.SETTINGS_CHANGED"
        const val ACTION_RESET_SESSIONS = "com.invictus.xmd.share.RESET_SESSIONS"
        private const val EXTRA_IP = "ip"
        private const val EXTRA_REQUEST_ID = "request_id"
        private const val CHANNEL_ID = "xmd_share"
        private const val APPROVAL_CHANNEL_ID = "xmd_share_approval"
        private const val NOTIFICATION_ID = 7430
        private const val APPROVAL_NOTIFICATION_ID = 7431
        private const val FILE_NOTIFICATION_ID = 7432
        private const val TIME_LIMIT_NOTIFICATION_ID = 7433
        private const val LOCK_TIMEOUT_MS = 12L * 60 * 60 * 1000
        private const val TLS_DIR = "share-tls"

        /**
         * Ktor's CIO server can't do HTTPS: given an SSL connector it throws "HTTPS is not supported" on a
         * background coroutine, which kills the whole app (and the screen then restarts the server, over and
         * over). Until Transfer has its own TLS layer the setting is ignored and the server stays on HTTP.
         */
        private const val HTTPS_SUPPORTED = false

        private val _state = MutableStateFlow<ServerState>(ServerState.UserStopped)
        val state: StateFlow<ServerState> = _state.asStateFlow()

        private val _tls = MutableStateFlow(TlsStatus.OFF)
        /** Whether the running server is on HTTPS, plain HTTP, or fell back to HTTP after HTTPS was requested. */
        val tlsStatus: StateFlow<TlsStatus> = _tls.asStateFlow()

        /** Who is waiting to be allowed / already allowed. Shared by the service and the Transfer screen. */
        val approvals = ApprovalManager()

        /** Active expiring share links, shared by the service and the Transfer screen (revoke). */
        val shareLinks = ShareLinks()
        val stats = TransferStats()

        /** Incoming files waiting for Accept / Reject (only used while Direct save is off). */
        val fileApprovals = FileApprovalManager()

        /** True while the Transfer screen is in front; approval prompts then show inline, not as notifications. */
        val screenVisible = MutableStateFlow(false)

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, FileServerService::class.java).setAction(ACTION_START),
            )
        }

        fun isActive(): Boolean = _state.value.let { it !is ServerState.UserStopped && it !is ServerState.Error }

        /** Stop + start (e.g. after a port change). Safe to call only while running or to start fresh. */
        fun restart(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, FileServerService::class.java).setAction(ACTION_RESTART),
            )
        }

        /** Tell a running server that read-only / keep-awake / notification prefs changed. */
        fun notifySettingsChanged(context: Context) {
            if (isActive()) context.startService(Intent(context, FileServerService::class.java).setAction(ACTION_SETTINGS_CHANGED))
        }

        /** Password changed or cleared: drop every web session. */
        fun resetSessions(context: Context) {
            if (isActive()) context.startService(Intent(context, FileServerService::class.java).setAction(ACTION_RESET_SESSIONS))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, FileServerService::class.java).setAction(ACTION_STOP))
        }
    }
}
