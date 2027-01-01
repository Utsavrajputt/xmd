package com.invictus.xmd.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.invictus.xmd.Xmd
import com.invictus.xmd.R
import com.invictus.xmd.utils.media.MediaDurationUtils
import com.composables.icons.materialsymbols.roundedfilled.R as MaterialSymbols
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import com.invictus.xmd.database.entities.QueueItem
import com.invictus.xmd.domain.download.CategoryDetector
import com.invictus.xmd.domain.download.DiskStat
import com.invictus.xmd.domain.torrent.InsufficientSpaceException
import com.invictus.xmd.domain.torrent.SeedAction
import com.invictus.xmd.domain.download.ShowDetector
import com.invictus.xmd.utils.storage.FileNameUtils
import com.invictus.xmd.domain.download.DownloadCancelledException
import com.invictus.xmd.domain.download.ExpiredLinkException
import com.invictus.xmd.domain.download.DownloadCategory
import com.invictus.xmd.domain.download.RenameTemplate
import com.invictus.xmd.domain.download.DownloadEngine
import com.invictus.xmd.domain.download.DownloadPart
import com.invictus.xmd.domain.download.DownloadValidationException
import com.invictus.xmd.domain.download.IncompleteFileUtil
import com.invictus.xmd.domain.download.PartialFileCleaner
import com.invictus.xmd.domain.download.DownloadScheduler
import com.invictus.xmd.domain.download.ItemStatus
import com.invictus.xmd.domain.download.MediaPlatform
import com.invictus.xmd.domain.download.ScheduleAlarmManager
import com.invictus.xmd.domain.download.ScheduleMode
import com.invictus.xmd.domain.download.YtDlpManager
import com.invictus.xmd.domain.torrent.TorrentEngine
import com.invictus.xmd.network.NetworkMonitor
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.repository.QueueRepository
import com.invictus.xmd.ui.MainActivity
import com.invictus.xmd.ui.downloads.DownloadsScreen
import com.invictus.xmd.ui.downloads.QueueItemRow
import com.invictus.xmd.utils.ErrorUtils
import com.invictus.xmd.utils.LinkParser
import com.invictus.xmd.utils.formatRemainingTimeChrome

/**
 * Runs the download queue with up to [Settings.maxConcurrentDownloads] items
 * downloading in parallel, each with its own independently pause/resume/
 * cancel-able DownloadEngine, showing an aggregate progress notification.
 */
class DownloadService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.invictus.xmd.action.START"
        const val ACTION_PAUSE_ITEM = "com.invictus.xmd.action.PAUSE_ITEM"
        const val ACTION_RESUME_ITEM = "com.invictus.xmd.action.RESUME_ITEM"
        const val ACTION_PAUSE_ALL = "com.invictus.xmd.action.PAUSE_ALL"
        const val ACTION_RESUME_ALL = "com.invictus.xmd.action.RESUME_ALL"
        const val ACTION_CANCEL_ITEM = "com.invictus.xmd.action.CANCEL_ITEM"
        const val ACTION_CANCEL_ALL = "com.invictus.xmd.action.CANCEL_ALL"
        const val ACTION_WIFI_ONLY_ENABLED = "com.invictus.xmd.action.WIFI_ONLY_ENABLED"
        /** "Exit" on the Idle notification: stop the service and close the app. */
        const val ACTION_EXIT = "com.invictus.xmd.action.EXIT"
        /** Broadcast (package-restricted) telling MainActivity to close itself after [ACTION_EXIT]. */
        const val ACTION_EXIT_APP = "com.invictus.xmd.action.EXIT_APP"
        /** Fired by ScheduleReceiver (our own alarm, or BOOT_COMPLETED) --
         *  see [onScheduleCheck]. */
        const val ACTION_SCHEDULE_CHECK = "com.invictus.xmd.action.SCHEDULE_CHECK"
        const val EXTRA_ITEM_ID = "extra_item_id"
        const val EXTRA_ITEM_IDS = "extra_item_ids"
        private const val NOTIFICATION_ID = 42
        private const val DATA_LIMIT_NOTIFICATION_ID = 43
        private const val TIME_LIMIT_NOTIFICATION_ID = 7440
        private const val COMPLETE_NOTIFICATION_BASE = 100_000
        private const val BETWEEN_CLAIM_DELAY_MS = 500L
        private const val MAX_AUTO_RETRIES = 3

        /** True if the daily data limit is enabled and today's usage for its
         *  configured scope (mobile-only, Wi-Fi-only, or total) has already
         *  reached it. Cheap SharedPreferences reads only -- no TrafficStats
         *  syscall unless [DataUsageTracker.onTick] has been called at least
         *  once this session, which [checkDataLimit] does on every throttled
         *  progress tick. */
        private fun isDataLimitReached(): Boolean {
            if (!Settings.dataLimitEnabled()) return false
            val usage = when (Settings.dataLimitScope()) {
                Settings.DataLimitScope.MOBILE -> com.invictus.xmd.network.DataUsageTracker.todayMobileBytes()
                Settings.DataLimitScope.WIFI -> com.invictus.xmd.network.DataUsageTracker.todayWifiBytes()
                Settings.DataLimitScope.TOTAL -> com.invictus.xmd.network.DataUsageTracker.todayTotalBytes()
            }
            return usage >= Settings.dataLimitBytes()
        }

        /** Decides, every few seconds, whether a finished torrent may go on seeding. */
        private fun seedPolicy(context: Context, itemId: String): () -> SeedAction = {
            if (!Settings.seedAfterDownload() || QueueRepository.current().none { it.id == itemId }) {
                SeedAction.STOP
            } else {
                com.invictus.xmd.network.DataUsageTracker.onTick(NetworkMonitor.isMetered(context))
                val blocked = (Settings.wifiOnlyDownloads() && !NetworkMonitor.isOnWifi(context)) || isDataLimitReached()
                if (blocked) SeedAction.PAUSE else SeedAction.KEEP
            }
        }

        /** Fixed pause between job-level retries (ABDM uses 3s; 5s suits mobile networks). */
        private const val AUTO_RETRY_DELAY_MS = 5_000L

        @Suppress("UNUSED_PARAMETER")
        private fun autoRetryDelayMs(attempt: Int): Long = AUTO_RETRY_DELAY_MS

        private val RETRYABLE_HTTP_STATUS = Regex("""HTTP (408|425|429|5\d\d)""")

        /** Transient failure of a direct download worth retrying. Plain
         *  IOExceptions, but also the engine's own RuntimeExceptions for a
         *  truncated stream ("Incomplete download", "Parallel download
         *  incomplete") and 408/429/5xx segment/status errors -- those are
         *  the typical flaky-network failures and used to skip auto-retry
         *  because they aren't IOExceptions. Expired links (401/403/404/410)
         *  are a different type and are never retried. */
        private fun isRetryableDirectError(e: Throwable): Boolean {
            if (e is ExpiredLinkException || e is DownloadCancelledException) return false
            if (e is IOException) return true
            val m = e.message.orEmpty()
            return m.startsWith("Incomplete download") ||
                m.contains("download incomplete", ignoreCase = true) ||
                RETRYABLE_HTTP_STATUS.containsMatchIn(m)
        }

        private val YOUTUBE_NETWORK_ERROR_MARKERS = listOf(
            "timed out", "timeout", "connection reset", "connection aborted",
            "connection refused", "remote end closed", "incomplete read",
            "temporary failure in name resolution", "network is unreachable",
            "unable to connect", "urlopen error", "transporterror", "http error 5",
        )

        /** yt-dlp surfaces network trouble as text in its error, not as an
         *  IOException -- match the transient ones (timeouts, resets, DNS,
         *  5xx) and leave permanent failures (private/removed video, 403/404,
         *  age gate) alone so they still fail straight away. */
        private fun isRetryableYoutubeError(e: Throwable): Boolean {
            if (e is IOException) return true
            val message = e.message.orEmpty().lowercase()
            return YOUTUBE_NETWORK_ERROR_MARKERS.any { it in message }
        }
        private const val NOTIFY_THROTTLE_MS = 500L
        private const val ETA_HOLD_MS = 1_000L

        fun start(context: Context) {
            val intent = Intent(context, DownloadService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun pauseItem(context: Context, itemId: String) {
            context.startService(
                Intent(context, DownloadService::class.java)
                    .setAction(ACTION_PAUSE_ITEM)
                    .putExtra(EXTRA_ITEM_ID, itemId)
            )
        }

        fun resumeItem(context: Context, itemId: String) {
            context.startService(
                Intent(context, DownloadService::class.java)
                    .setAction(ACTION_RESUME_ITEM)
                    .putExtra(EXTRA_ITEM_ID, itemId)
            )
        }

        /** Pauses every id in [itemIds] -- caller (DownloadsScreen's overflow
         *  menu) decides the scope, e.g. only the items visible under the
         *  currently selected filter tab + search query. */
        fun pauseAll(context: Context, itemIds: List<String>) {
            if (itemIds.isEmpty()) return
            context.startService(
                Intent(context, DownloadService::class.java)
                    .setAction(ACTION_PAUSE_ALL)
                    .putStringArrayListExtra(EXTRA_ITEM_IDS, ArrayList(itemIds))
            )
        }

        /** Resumes every id in [itemIds] -- same scoping story as [pauseAll]. */
        fun resumeAll(context: Context, itemIds: List<String>) {
            if (itemIds.isEmpty()) return
            context.startService(
                Intent(context, DownloadService::class.java)
                    .setAction(ACTION_RESUME_ALL)
                    .putStringArrayListExtra(EXTRA_ITEM_IDS, ArrayList(itemIds))
            )
        }

        fun cancelItem(context: Context, itemId: String) {
            context.startService(
                Intent(context, DownloadService::class.java)
                    .setAction(ACTION_CANCEL_ITEM)
                    .putExtra(EXTRA_ITEM_ID, itemId)
            )
        }

        private val removeScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

        /**
         * Cancels a running/queued item and, once it has really stopped, deletes its partial files
         * and drops the row. Removing the row first (what Clear used to do) left the engine
         * downloading invisibly in the background.
         */
        fun cancelAndRemove(context: Context, item: QueueItem) {
            val app = context.applicationContext
            cancelItem(app, item.id)
            removeScope.launch {
                val deadline = System.currentTimeMillis() + 20_000L
                while (System.currentTimeMillis() < deadline) {
                    val cur = QueueRepository.current().firstOrNull { it.id == item.id } ?: return@launch
                    if (cur.status == ItemStatus.FAILED || cur.status == ItemStatus.DONE) break
                    kotlinx.coroutines.delay(100)
                }
                // Let the worker's own cleanup finish first, then sweep anything it left behind.
                kotlinx.coroutines.delay(400)
                val latest = QueueRepository.current().firstOrNull { it.id == item.id } ?: item
                if (latest.status != ItemStatus.DONE) {
                    runCatching { com.invictus.xmd.domain.download.PartialFileCleaner.cleanupItem(latest) }
                }
                QueueRepository.removeItem(item.id)
            }
        }

        fun cancelAll(context: Context) {
            context.startService(Intent(context, DownloadService::class.java).setAction(ACTION_CANCEL_ALL))
        }

        /** Called right after the Wi-Fi-only setting is flipped ON from
         *  Settings while already on cellular -- see [onWifiLost] for the
         *  actual pause logic, this just routes to it via the running service. */
        fun pauseForWifiOnly(context: Context) {
            context.startService(Intent(context, DownloadService::class.java).setAction(ACTION_WIFI_ONLY_ENABLED))
        }

        /** Active engines keyed by queue item id, so per-item controls can target the right download. */
        private val engines = ConcurrentHashMap<String, DownloadEngine>()

        /** Items whose engine was stopped by the time limit: their part files stay, nothing is marked failed. */
        private val stoppedByTimeLimit: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()

        /** Same idea as [engines], for magnet/.torrent items running through TorrentEngine instead. */
        private val torrentEngines = ConcurrentHashMap<String, TorrentEngine>()

        /** (Wi-Fi, mobile data) bytes/sec while Turbo Mode is using both, else null. */
        fun getTurboSpeeds(itemId: String): Pair<Double, Double>? = engines[itemId]?.getTurboSpeeds()

        /** Returns active download parts (segments or torrent files/pieces) for the given item. */
        fun getActiveParts(itemId: String): List<DownloadPart> {
            engines[itemId]?.getParts()?.let { if (it.isNotEmpty()) return it }
            torrentEngines[itemId]?.getParts()?.let { if (it.isNotEmpty()) return it }
            return emptyList()
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        // Force HTTP/1.1. If the server (often Cloudflare/CDN-backed, like
        // dl.fuckingfast.co) speaks HTTP/2, OkHttp will silently multiplex ALL
        // of our "parallel" segment requests over ONE physical TCP connection
        // -- so raising `connections` to 8/16 did nothing for real throughput,
        // it was still one TCP flow with one congestion window. Disabling H2
        // forces each segment onto its own genuine TCP connection, which is
        // what actually unlocks parallel bandwidth on cellular networks (this
        // is the same trick IDM / Chrome's own parallel downloader rely on).
        .protocols(listOf(Protocol.HTTP_1_1))
        // OkHttp's default Dispatcher caps concurrent requests to the SAME
        // host at 5. With up to 16 segments hitting one host, the extras
        // would queue behind the default limit instead of running in
        // parallel -- this raises the ceiling so all segments actually run
        // concurrently now that they're on separate HTTP/1.1 connections.
        .dispatcher(Dispatcher().apply {
            maxRequestsPerHost = 32
            maxRequests = 64
        })
        // Bigger pool of kept-alive connections so segment requests reuse
        // warm sockets instead of paying a fresh TCP+TLS handshake each time.
        .connectionPool(ConnectionPool(32, 5, TimeUnit.MINUTES))
        .build()


    /** Off unless switched on, and never against Wi-Fi only, a speed limit or a mobile data limit. */
    private fun turboAllowed(): Boolean =
        Settings.turboMode() &&
            !Settings.wifiOnlyDownloads() &&
            Settings.speedLimitKBps() == 0 &&
            !(Settings.dataLimitEnabled() && Settings.dataLimitScope() == Settings.DataLimitScope.MOBILE)

    private enum class YoutubeStopReason(val priority: Int) {
        SCHEDULE_WAIT(1),
        WIFI_WAIT(2),
        NETWORK_WAIT(3),
        DATA_LIMIT_WAIT(4),
        USER_PAUSE(5),
        RESUME_AFTER_STOP(6),
        CANCELLED(7),
    }

    /**
     * yt-dlp has cancellation but no native pause. One prioritized reason per
     * item keeps concurrent network, schedule, data-limit, and user actions
     * from leaving the item in several competing state collections.
     */
    private val youtubeStopReasonLock = Any()
    private val youtubeStopReasons = mutableMapOf<String, YoutubeStopReason>()

    private fun recordYoutubeStopReason(itemId: String, reason: YoutubeStopReason) {
        synchronized(youtubeStopReasonLock) {
            val current = youtubeStopReasons[itemId]
            if (current == null || reason.priority >= current.priority) {
                youtubeStopReasons[itemId] = reason
            }
        }
    }

    /** True when nothing wants this transfer any more: row cleared, cancelled, or (optionally) paused. */
    private fun shouldStop(itemId: String, allowPaused: Boolean = true): Boolean {
        val st = QueueRepository.current().firstOrNull { it.id == itemId }?.status ?: return true
        return st == ItemStatus.FAILED || (!allowPaused && st == ItemStatus.PAUSED)
    }

    /**
     * Safety net for Cancel all / Clear: cancels every live engine whose row is gone or
     * cancelled, and force-stops yt-dlp for the given ids. Runs a few times because some
     * engines (still resolving, stalled torrents, yt-dlp starting up) only appear or react
     * a moment after the first sweep.
     */
    private fun reapStopped(youtubeIds: Set<String>) {
        lifecycleScope.launch(Dispatchers.IO) {
            repeat(8) {
                kotlinx.coroutines.delay(600)
                engines.entries.toList().forEach { (id, e) -> if (shouldStop(id)) e.cancel() }
                torrentEngines.entries.toList().forEach { (id, e) -> if (shouldStop(id)) e.cancel() }
                youtubeIds.forEach { id -> if (shouldStop(id)) YtDlpManager.cancel(id) }
            }
        }
    }

    private fun stopYoutube(itemId: String, reason: YoutubeStopReason) {
        recordYoutubeStopReason(itemId, reason)
        YtDlpManager.cancel(itemId)
    }

    private fun isYoutubeStopPending(itemId: String): Boolean =
        synchronized(youtubeStopReasonLock) { itemId in youtubeStopReasons }

    private fun resumeYoutubeAfterPendingStop(itemId: String): Boolean {
        synchronized(youtubeStopReasonLock) {
            if (itemId !in youtubeStopReasons) return false
            youtubeStopReasons[itemId] = YoutubeStopReason.RESUME_AFTER_STOP
            return true
        }
    }

    // Number of worker loops currently alive. Workers exit their loop the
    // moment claimNextReady() returns null (nothing READY *right now*) --
    // previously that meant a single ACTION_START only ever spun up workers
    // once, so an item that became READY *after* the workers had already
    // exhausted the queue (e.g. it was still resolving) would sit at READY
    // forever: no live worker left to claim it, and onStartCommand refused
    // to launch more because a stale `runJob` still looked "active" while
    // the other worker(s) were mid-download.
    //
    // Fix: track live worker count directly, and let every ACTION_START
    // top the count back up to Settings.maxConcurrentDownloads() -- so
    // pressing "Download ready files" again (or any other ACTION_START,
    // e.g. right after a link finishes resolving) always has a chance to
    // spawn a fresh worker for anything newly READY, even while other
    // downloads are still in flight.
    private val activeWorkers = java.util.concurrent.atomic.AtomicInteger(0)

    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var internetCallback: android.net.ConnectivityManager.NetworkCallback? = null

    // Keep CPU awake (works on Wi-Fi *and* mobile data) + Wi-Fi radio at full
    // performance (no-op on mobile data) while downloads are running.
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    @android.annotation.SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(android.os.PowerManager::class.java)
                wakeLock = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "xmd:download")
                    ?.apply { setReferenceCounted(false) }
            }
            if (wakeLock?.isHeld != true) wakeLock?.acquire(12 * 60 * 60 * 1000L)
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                val mode = if (android.os.Build.VERSION.SDK_INT >= 29)
                    android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else
                    @Suppress("DEPRECATION") android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm?.createWifiLock(mode, "xmd:download")?.apply { setReferenceCounted(false) }
            }
            if (wifiLock?.isHeld != true) wifiLock?.acquire()
        } catch (_: Exception) {
        }
    }

    /** True only while this service is actually in the foreground. Gates [updateNotification] so a late
     *  progress/cancel callback can never re-post the ongoing "Idle" notification after we stopped. */
    @Volatile private var foregroundActive = false

    /** Set once Android ends this service's time budget, so workers claim nothing more. */
    @Volatile private var timeLimitReached = false

    private fun enterForeground() {
        try {
            startForeground(NOTIFICATION_ID, buildNotification())
            foregroundActive = true
            timeLimitReached = false
        } catch (e: IllegalStateException) {
            // Android 15: no background time left (alarm or boot wakeup). Wait for the app to be opened.
            pauseForTimeLimit()
        }
    }

    /**
     * Android 15+ calls this when a dataSync service has used its 6 hours (only for apps targeting 35+).
     * The service has to stop within seconds or the system crashes the app.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        pauseForTimeLimit()
        releaseLocks()
        leaveForeground()
    }

    /** Pauses every unfinished download, keeping what has arrived. */
    private fun pauseForTimeLimit() {
        timeLimitReached = true
        val affected = QueueRepository.current().filter {
            it.status == ItemStatus.DOWNLOADING || it.status == ItemStatus.RETRYING ||
                // Scheduled items keep their schedule; everything else waiting would have started by itself.
                ((it.status == ItemStatus.READY || it.status == ItemStatus.PENDING) && it.scheduleMode == ScheduleMode.NONE)
        }
        affected.forEach { item ->
            val id = item.id
            if (item.platform == MediaPlatform.YOUTUBE) {
                QueueRepository.markPaused(id, Settings.TIME_LIMIT_MARKER, resetMediaProgress = false)
                if (item.status == ItemStatus.DOWNLOADING) stopYoutube(id, YoutubeStopReason.USER_PAUSE)
            } else {
                QueueRepository.markPaused(id, Settings.TIME_LIMIT_MARKER)
                if (engines[id] != null || torrentEngines[id] != null) {
                    stoppedByTimeLimit.add(id)
                    engines[id]?.cancel()
                    torrentEngines[id]?.cancel()
                }
            }
        }
        if (affected.isNotEmpty()) showTimeLimitNotification()
    }

    private fun showTimeLimitNotification() {
        val manager = getSystemService(android.app.NotificationManager::class.java) ?: return
        val notification = NotificationCompat.Builder(this, Xmd.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_pause)
            .setContentTitle(getString(R.string.download_time_limit_title))
            .setContentText(getString(R.string.download_time_limit_body))
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, appIntent(),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
        manager.notify(TIME_LIMIT_NOTIFICATION_ID, notification)
    }

    /** Drops the foreground notification and stops the service. */
    private fun leaveForeground() {
        foregroundActive = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        (getSystemService(android.app.NotificationManager::class.java))?.cancel(NOTIFICATION_ID)
        stopSelf()
    }

    private fun releaseLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
    }

    override fun onCreate() {
        super.onCreate()
        networkCallback = NetworkMonitor.register(
            context = this,
            onWifiAvailable = { onWifiRegained() },
            onWifiLost = { onWifiLost() }
        )
        internetCallback = NetworkMonitor.registerInternet(
            context = this,
            onAvailable = { onInternetRegained() },
            onLost = { onInternetLost() }
        )
    }

    override fun onDestroy() {
        releaseLocks()
        networkCallback?.let { NetworkMonitor.unregister(this, it) }
        networkCallback = null
        internetCallback?.let { NetworkMonitor.unregister(this, it) }
        internetCallback = null
        super.onDestroy()
    }

    /** Total internet outage (airplane mode, no signal, router down --
     *  regardless of the Wi-Fi-only setting, which only cares about Wi-Fi
     *  specifically). Pause every live download in place as "Waiting for
     *  network", the same shape as [onWifiLost] but for any transport. */
    private fun onInternetLost() {
        val live = QueueRepository.current()
            .filter { it.status == ItemStatus.DOWNLOADING || it.status == ItemStatus.RETRYING }
        live.forEach { item ->
            if (item.platform == MediaPlatform.YOUTUBE) {
                QueueRepository.markPaused(
                    item.id,
                    Settings.NETWORK_WAIT_MARKER,
                    resetMediaProgress = false,
                )
                stopYoutube(item.id, YoutubeStopReason.NETWORK_WAIT)
            } else {
                engines[item.id]?.pause()
                torrentEngines[item.id]?.pause()
                QueueRepository.markPaused(item.id, Settings.NETWORK_WAIT_MARKER)
            }
        }
        if (live.isNotEmpty()) updateNotification()
    }

    /** Internet is back (any transport) -- resume anything auto-paused for
     *  a total outage and top workers back up so anything still READY gets
     *  picked up automatically, no manual Retry needed (mirrors Chrome). */
    private fun onInternetRegained() {
        val autoPaused = QueueRepository.current()
            .filter { it.status == ItemStatus.PAUSED && it.error == Settings.NETWORK_WAIT_MARKER }
        autoPaused.forEach { item ->
            if (item.platform == MediaPlatform.YOUTUBE && isYoutubeStopPending(item.id)) {
                return@forEach
            }
            val liveEngine = engines[item.id] != null || torrentEngines[item.id] != null
            if (liveEngine) {
                engines[item.id]?.resume()
                torrentEngines[item.id]?.resume()
                QueueRepository.markDownloading(item.id)
            } else {
                QueueRepository.markReady(item.id)
            }
        }
        if (autoPaused.isNotEmpty()) {
            enterForeground()
            topUpWorkers()
            updateNotification()
        }
    }

    /** Wi-Fi dropped (or vanished entirely) while Wi-Fi-only downloads is ON --
     *  pause every live download in place, marking each with [Settings.WIFI_WAIT_MARKER]
     *  so [onWifiRegained] knows to resume exactly these and nothing the user
     *  paused by hand. YouTube has no native pause, so its items are cancelled
     *  and routed back to READY instead -- same recovery path already used for
     *  a dead engine in ACTION_RESUME_ITEM. */
    private fun onWifiLost() {
        if (!Settings.wifiOnlyDownloads()) return
        val live = QueueRepository.current().filter { it.status == ItemStatus.DOWNLOADING }
        live.forEach { item ->
            if (item.platform == MediaPlatform.YOUTUBE) {
                QueueRepository.markPaused(
                    item.id,
                    Settings.WIFI_WAIT_MARKER,
                    resetMediaProgress = false,
                )
                stopYoutube(item.id, YoutubeStopReason.WIFI_WAIT)
            } else {
                engines[item.id]?.pause()
                torrentEngines[item.id]?.pause()
                QueueRepository.markPaused(item.id, Settings.WIFI_WAIT_MARKER)
            }
        }
        if (live.isNotEmpty()) updateNotification()
    }

    /** Marker so [checkDataLimit] only fires the pause-everything routine
     *  once per limit breach, not on every throttled tick while paused. */
    private val dataLimitTriggered = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Advances [DataUsageTracker]'s mobile-usage accumulator and, the
     * moment either limit is newly reached, pauses every live download in
     * place (marked [Settings.DATA_LIMIT_WAIT_MARKER], same shape as
     * [onWifiLost]/[onInternetLost] but with no auto-resume -- the user is
     * only notified) and stops any further worker from claiming new items
     * via [isDataLimitReached] in [worker]. Called from the same throttled
     * spot as [updateNotificationThrottled] so it shares that ~2x/sec cap
     * instead of running on every raw progress callback.
     */
    private fun checkDataLimit() {
        com.invictus.xmd.network.DataUsageTracker.onTick(NetworkMonitor.isMetered(this))
        if (!isDataLimitReached()) {
            dataLimitTriggered.set(false)
            return
        }
        if (!dataLimitTriggered.compareAndSet(false, true)) return

        val live = QueueRepository.current()
            .filter { it.status == ItemStatus.DOWNLOADING || it.status == ItemStatus.RETRYING }
        live.forEach { item ->
            if (item.platform == MediaPlatform.YOUTUBE) {
                QueueRepository.markPaused(
                    item.id,
                    Settings.DATA_LIMIT_WAIT_MARKER,
                    resetMediaProgress = false,
                )
                stopYoutube(item.id, YoutubeStopReason.DATA_LIMIT_WAIT)
            } else {
                engines[item.id]?.pause()
                torrentEngines[item.id]?.pause()
                QueueRepository.markPaused(item.id, Settings.DATA_LIMIT_WAIT_MARKER)
            }
        }
        if (live.isNotEmpty()) {
            updateNotification()
            showDataLimitReachedNotification()
        }
    }

    /**
     * Per-file "Download complete" notification (separate from the ongoing
     * progress notification, which is removed when the queue empties). Tapping
     * it opens the file; if the file isn't a single openable file (multi-file
     * torrent) or is gone, it opens the app instead.
     */
    /**
     * Tells the system media scanner about a finished download so players such as Replay list it
     * right away. Without this, MediaStore only learns about the file whenever Android next runs
     * its own scan, which for audio can be minutes or never. Best effort: a failed scan must never
     * turn a finished download into a failure.
     */
    private fun scanIntoMediaStore(path: String) {
        runCatching {
            val target = File(path)
            val paths =
                when {
                    target.isDirectory -> target.walkTopDown().filter { it.isFile }.take(500).map { it.path }.toList()
                    target.isFile -> listOf(target.path)
                    else -> emptyList()
                }
            if (paths.isNotEmpty()) {
                android.media.MediaScannerConnection.scanFile(applicationContext, paths.toTypedArray(), null, null)
            }
        }
    }

    private fun showDownloadCompleteNotification(itemId: String) {
        try {
            val item = QueueRepository.current().firstOrNull { it.id == itemId } ?: return
            if (item.status != ItemStatus.DONE) return
            val nm = androidx.core.app.NotificationManagerCompat.from(this)
            if (!nm.areNotificationsEnabled()) return
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    this, android.Manifest.permission.POST_NOTIFICATIONS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) return

            val file = item.filePath?.let { File(it) }?.takeIf { it.isFile }
            val displayName = item.fileName?.takeIf { it.isNotBlank() }
                ?: file?.name
                ?: getString(R.string.download_complete_title)

            val openApp = PendingIntent.getActivity(
                this, 0, appIntent(),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val contentIntent = if (file != null) {
                runCatching {
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        this, "$packageName.fileprovider", file
                    )
                    val mime = android.webkit.MimeTypeMap.getSingleton()
                        .getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
                    val view = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    PendingIntent.getActivity(
                        this, (itemId.hashCode() and 0x7FFFFFF),
                        Intent.createChooser(view, getString(R.string.action_open))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                }.getOrDefault(openApp)
            } else openApp

            val notification = NotificationCompat.Builder(this, Xmd.DOWNLOAD_COMPLETE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(getString(R.string.download_complete_title))
                .setContentText(displayName)
                .setStyle(NotificationCompat.BigTextStyle().bigText(displayName))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setContentIntent(contentIntent)
                .build()
            nm.notify(COMPLETE_NOTIFICATION_BASE + (itemId.hashCode() and 0x0FFFFFFF), notification)
        } catch (_: Exception) {
            // A failed notification must never turn a finished download into a failure.
        }
    }

    /** One-shot heads-up notification (separate from the persistent
     *  download-progress notification) telling the user why everything
     *  just stopped -- there's no auto-resume for this one, so a silent
     *  pause would look like a stall/hang with no explanation. */
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.invictus.xmd.utils.AppLocale.wrap(newBase))
    }

    /** Notification tap target: Downloads tab when the setting is on. */
    private fun appIntent(): Intent = Intent(this, MainActivity::class.java).apply {
        if (Settings.notificationOpensDownloads()) {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_OPEN_DOWNLOADS, true)
        }
    }

    private fun showDataLimitReachedNotification() {
        val manager = getSystemService(android.app.NotificationManager::class.java) ?: return
        val notification = NotificationCompat.Builder(this, Xmd.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_pause)
            .setContentTitle(getString(R.string.settings_data_limit_reached_title))
            .setContentText(getString(R.string.settings_data_limit_reached_body))
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    appIntent(),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
        manager.notify(DATA_LIMIT_NOTIFICATION_ID, notification)
    }

    /** Wi-Fi is back (or Wi-Fi-only was never on) -- resume anything this
     *  service auto-paused for it, and top workers back up so anything still
     *  READY (or just re-queued from a cancelled YouTube item above) gets picked up. */
    private fun onWifiRegained() {
        val autoPaused = QueueRepository.current()
            .filter { it.status == ItemStatus.PAUSED && it.error == Settings.WIFI_WAIT_MARKER }
        autoPaused.forEach { item ->
            if (item.platform == MediaPlatform.YOUTUBE && isYoutubeStopPending(item.id)) {
                return@forEach
            }
            val liveEngine = engines[item.id] != null || torrentEngines[item.id] != null
            if (liveEngine) {
                engines[item.id]?.resume()
                torrentEngines[item.id]?.resume()
                QueueRepository.markDownloading(item.id)
            } else {
                // Process died while waiting -- same fallback as a dead-engine
                // resume: back to READY so a fresh worker re-claims it and
                // downloadOne()'s Range header picks up the partial file.
                QueueRepository.markReady(item.id)
            }
        }
        if (autoPaused.isNotEmpty()) {
            enterForeground()
            topUpWorkers()
            updateNotification()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> {
                enterForeground()
                topUpWorkers()
                ScheduleAlarmManager.rearm(this)
            }
            ACTION_PAUSE_ITEM -> intent.getStringExtra(EXTRA_ITEM_ID)?.let { id ->
                pauseSingleItem(id)
                updateNotification()
            }
            ACTION_RESUME_ITEM -> intent.getStringExtra(EXTRA_ITEM_ID)?.let { id ->
                if (toastIfOffline()) return@let
                if (resumeSingleItem(id)) {
                    enterForeground()
                    topUpWorkers()
                }
                updateNotification()
            }
            ACTION_PAUSE_ALL -> {
                val ids = intent.getStringArrayListExtra(EXTRA_ITEM_IDS).orEmpty()
                val byId = QueueRepository.current().associateBy { it.id }
                // Waiting items first (one pass) so no worker grabs them while the running ones pause.
                val queued = ids.filterTo(HashSet()) { id ->
                    val st = byId[id]?.status
                    (st == ItemStatus.READY || st == ItemStatus.PENDING) && engines[id] == null && torrentEngines[id] == null
                }
                QueueRepository.pauseQueued(queued)
                ids.forEach { id -> if (id !in queued) pauseSingleItem(id) }
                updateNotification()
            }
            ACTION_RESUME_ALL -> if (!toastIfOffline()) {
                val ids = intent.getStringArrayListExtra(EXTRA_ITEM_IDS).orEmpty()
                // Only call startForeground/topUpWorkers once for the whole
                // batch, not per id -- same effect, no redundant churn.
                val needsTopUp = ids.fold(false) { acc, id -> resumeSingleItem(id) || acc }
                if (needsTopUp) {
                    enterForeground()
                    topUpWorkers()
                }
                updateNotification()
            }
            ACTION_CANCEL_ITEM -> intent.getStringExtra(EXTRA_ITEM_ID)?.let { id ->
                // Wi-Fi Transfer upload: stops the receive loop; the generic "no live engine" path below then marks it Cancelled.
                com.invictus.xmd.share.receive.ReceiveRegistry.cancel(id)
                val current = QueueRepository.current().firstOrNull { it.id == id }
                if (current?.platform == MediaPlatform.YOUTUBE) {
                    stopYoutube(id, YoutubeStopReason.CANCELLED)
                    QueueRepository.markFailed(id, "Cancelled", resetMediaProgress = true)
                } else {
                    engines[id]?.cancel()
                    torrentEngines[id]?.cancel()
                    // Interrupting the connections can take a moment (blocked reads, segment
                    // workers winding down). Show "Cancelled" right away instead of leaving the
                    // row looking unresponsive; the worker finishes cleaning up its part files
                    // in the background and its own markFailed is a harmless repeat. Progress
                    // updates cannot flip it back (terminal items ignore mutateNonTerminal).
                    if (current != null && current.status != ItemStatus.DONE && current.status != ItemStatus.FAILED &&
                        (engines[id] != null || torrentEngines[id] != null)
                    ) {
                        QueueRepository.markFailed(id, "Cancelled")
                    }
                }
                // No live engine to interrupt above -- either mid an auto-retry
                // backoff wait (engine was removed before the delay), or a
                // PAUSED item whose process was killed hours ago and never
                // came back. Either way .cancel() above was a no-op, so mark
                // it cancelled directly here instead of leaving it stuck with
                // a Cancel button that visibly does nothing.
                val noLiveEngine = engines[id] == null && torrentEngines[id] == null
                if (current != null && current.platform != MediaPlatform.YOUTUBE && noLiveEngine &&
                    current.status != ItemStatus.DONE && current.status != ItemStatus.FAILED &&
                    current.status != ItemStatus.READY
                ) {
                    // Nothing was running, so nothing else will remove the half-written
                    // part file + resume sidecars -- do it here (off the main thread).
                    Thread { PartialFileCleaner.cleanupItem(current) }.start()
                    QueueRepository.markFailed(id, "Cancelled")
                }
                updateNotification()
            }
            ACTION_WIFI_ONLY_ENABLED -> onWifiLost()
            ACTION_SCHEDULE_CHECK -> {
                enterForeground()
                onScheduleCheck()
                // Boot / alarm wakeups with nothing to resume used to leave the service parked in
                // the foreground showing "Idle" forever -- shut it down when no worker is running.
                if (activeWorkers.get() == 0) {
                    releaseLocks()
                    leaveForeground()
                }
            }
            ACTION_EXIT -> exitApp()
            ACTION_CANCEL_ALL -> {
                // Everything not finished goes to "Cancelled" first, in one pass -- otherwise the
                // workers just claim the next READY item the moment a running one is cancelled.
                val live = engines.keys.toSet() + torrentEngines.keys.toSet()
                com.invictus.xmd.share.receive.ReceiveRegistry.cancelAll()
                val before = QueueRepository.cancelAllNonTerminal()
                engines.values.forEach { it.cancel() }
                torrentEngines.values.forEach { it.cancel() }
                before.filter { it.platform == MediaPlatform.YOUTUBE && it.status == ItemStatus.DOWNLOADING }
                    .forEach { stopYoutube(it.id, YoutubeStopReason.CANCELLED) }
                // Items with no live worker (paused, queued, retry-wait) leave part files behind.
                val orphans = before.filter { it.id !in live && it.status != ItemStatus.PENDING && it.status != ItemStatus.RESOLVING }
                if (orphans.isNotEmpty()) Thread { orphans.forEach { runCatching { PartialFileCleaner.cleanupItem(it) } } }.start()
                reapStopped(before.filter { it.platform == MediaPlatform.YOUTUBE }.map { it.id }.toSet())
                updateNotification()
            }
        }
        // Control actions (pause/cancel/...) delivered while nothing runs must not leave an idle service behind.
        if (!foregroundActive && activeWorkers.get() == 0) stopSelf()
        return START_NOT_STICKY
    }

    /**
     * "Exit" on the Idle notification. Only offered when nothing is downloading, so there is no
     * transfer to cancel: drop the foreground notification, stop any background-playback service,
     * ask the activity to close (and leave recents), then stop.
     */
    private fun exitApp() {
        releaseLocks()
        BackgroundPlaybackService.stop(applicationContext)
        sendBroadcast(Intent(ACTION_EXIT_APP).setPackage(packageName))
        leaveForeground()
    }

    /** Notification/service-side resume while fully offline: tell the user instead of silently doing nothing. */
    private fun toastIfOffline(): Boolean {
        if (NetworkMonitor.hasInternet(this)) return false
        android.widget.Toast.makeText(this, R.string.toast_no_network, android.widget.Toast.LENGTH_SHORT).show()
        return true
    }

    /** Pauses one item by id -- shared by [ACTION_PAUSE_ITEM] and [ACTION_PAUSE_ALL]. */
    private fun pauseSingleItem(id: String) {
        val current = QueueRepository.current().firstOrNull { it.id == id } ?: return
        if (current.platform == MediaPlatform.YOUTUBE) {
            stopYoutube(id, YoutubeStopReason.USER_PAUSE)
            QueueRepository.markPaused(id, resetMediaProgress = false)
        } else {
            engines[id]?.pause()
            torrentEngines[id]?.pause()
            QueueRepository.markPaused(id)
        }
    }

    /** Resumes one item by id -- shared by [ACTION_RESUME_ITEM] and [ACTION_RESUME_ALL].
     *  Returns true if the caller needs to (re-)start the foreground
     *  notification and top up workers, i.e. this item had no live engine
     *  left and was routed back through READY/PENDING instead. */
    private fun resumeSingleItem(id: String): Boolean {
        val current = QueueRepository.current().firstOrNull { it.id == id }
        if (current?.platform == MediaPlatform.YOUTUBE && resumeYoutubeAfterPendingStop(id)) {
            return false
        }
        val liveEngine = engines[id] != null || torrentEngines[id] != null
        if (liveEngine) {
            // Same app session, engine's coroutine is still alive and
            // just spinning in its pause-checkpoint loop -- flip the
            // flag and it picks the exact same connection back up.
            engines[id]?.resume()
            torrentEngines[id]?.resume()
            QueueRepository.markDownloading(id)
            return false
        }
        // No live engine -- the process was killed while this item
        // sat paused (very possible over "long hours": Doze,
        // battery optimization, user swipe-kill). There's no
        // coroutine left to un-pause. Route it back through READY
        // instead of marking DOWNLOADING with nothing behind it --
        // a fresh worker claims it and downloadAuto() picks the
        // temp file back up via Range: bytes=<existingSize>-, so
        // already-downloaded bytes aren't wasted.
        return if (current?.directUrl != null || current?.platform == MediaPlatform.YOUTUBE ||
            LinkParser.isTorrentLink(current?.sourceUrl.orEmpty())) {
            QueueRepository.markReady(id, resetMediaProgress = current?.platform != MediaPlatform.YOUTUBE)
            true
        } else {
            // No resolved direct link cached either -- needs a
            // full re-resolve, not just a restarted download.
            QueueRepository.markPending(id)
            false
        }
    }

    /**
     * Re-evaluates every scheduled item against [DownloadScheduler] and
     * re-arms the next wakeup alarm. Runs on ACTION_SCHEDULE_CHECK, i.e.
     * whenever our own exact alarm fires (a window just opened or closed)
     * or the device just booted.
     *
     * Mirrors the shape of [onWifiLost]/[onWifiRegained]: items whose
     * window just closed are paused in place (bytes kept, so a fresh
     * worker can Range-resume once the window reopens or the user manually
     * overrides it); items held back by us that are now eligible go back
     * to READY so [topUpWorkers] can claim them.
     */
    private fun onScheduleCheck() {
        val toPause = QueueRepository.current().filter {
            (it.status == ItemStatus.DOWNLOADING || it.status == ItemStatus.RETRYING) &&
                it.scheduleMode != ScheduleMode.NONE && !DownloadScheduler.isAllowedNow(it)
        }
        toPause.forEach { item ->
            if (item.platform == MediaPlatform.YOUTUBE) {
                stopYoutube(item.id, YoutubeStopReason.SCHEDULE_WAIT)
            } else {
                engines[item.id]?.pause()
                torrentEngines[item.id]?.pause()
            }
            QueueRepository.markPaused(item.id, Settings.SCHEDULE_WAIT_MARKER)
        }

        val toResume = QueueRepository.current().filter {
            it.status == ItemStatus.PAUSED && it.error == Settings.SCHEDULE_WAIT_MARKER && DownloadScheduler.isAllowedNow(it)
        }
        toResume.forEach { item ->
            QueueRepository.markReady(item.id)
        }

        if (toResume.isNotEmpty()) {
            enterForeground()
            topUpWorkers()
        }
        ScheduleAlarmManager.rearm(this)
        updateNotification()
    }

    /** Launches enough fresh worker loops to bring the live count up to the configured max. */
    private fun topUpWorkers() {
        val maxWorkers = Settings.maxConcurrentDownloads().coerceIn(1, 5)
        val toLaunch = maxWorkers - activeWorkers.get()
        if (toLaunch <= 0) return
        acquireLocks()
        repeat(toLaunch) {
            activeWorkers.incrementAndGet()
            lifecycleScope.launch(Dispatchers.IO) {
                worker()
                if (activeWorkers.decrementAndGet() == 0) {
                    withContext(Dispatchers.Main) {
                        // A new ACTION_START may have launched a worker after the decrement above;
                        // only shut down if the pool is still really empty.
                        if (activeWorkers.get() == 0) {
                            releaseLocks()
                            leaveForeground()
                        }
                    }
                }
            }
        }
    }

    private suspend fun worker() {
        while (true) {
            if (timeLimitReached) break
            if (Settings.wifiOnlyDownloads() && !NetworkMonitor.isOnWifi(this)) break
            // No internet at all -- don't even attempt to start a fresh item
            // just to have it immediately fail; leave it READY and let
            // onInternetRegained()'s topUpWorkers() spin a worker back up
            // the moment connectivity returns.
            if (!NetworkMonitor.hasInternet(this)) break
            // Daily data limit already reached -- don't start a fresh item;
            // it stays READY, same as the two checks above. No auto-resume
            // path for this one (unlike Wi-Fi/internet): the item sits READY
            // until the user manually retries, which is fine once tomorrow's
            // reset makes isDataLimitReached() false again.
            if (isDataLimitReached()) break
            val item = QueueRepository.claimNextReady() ?: break
            when {
                item.platform == MediaPlatform.YOUTUBE -> downloadYoutube(item)
                LinkParser.isTorrentLink(item.sourceUrl) -> downloadTorrentOne(item.id, item.sourceUrl, item.customSaveDirPath, item.selectedFileIndices)
                else -> downloadOne(item.id, item.sourceUrl, item.directUrl, item.category)
            }
            kotlinx.coroutines.delay(BETWEEN_CLAIM_DELAY_MS)
        }
    }

    // ── YouTube (yt-dlp) download path ──────────────────────────────────
    /**
     * No range downloads, no resume-on-crash, no auto-retry loop here --
     * yt-dlp owns the entire resolve+download+merge process for a YouTube
     * item, and reports plain 0-100% progress instead of bytes. Kept as its
     * own function rather than shoehorned into downloadOne() above since
     * almost nothing (temp-then-move, byte progress, Content-Disposition
     * probing) actually applies to it. Full-flavor only -- see YtDlpManager.
     */
    private suspend fun downloadYoutube(item: QueueItem, attempt: Int = 0) {
        val itemId = item.id
        val formatSelector = item.mediaFormatSelector
        val formatLabel = item.mediaFormatLabel
        if (formatSelector == null || formatLabel == null) {
            QueueRepository.markFailed(itemId, "No quality selected")
            return
        }
        if (!YtDlpManager.isInstalled(this)) {
            // Shouldn't normally reach here since MainActivity checks this
            // before ever showing the quality picker -- but guard anyway
            // (e.g. user deleted it from Settings after the item was queued).
            QueueRepository.markFailed(itemId, "yt-dlp not installed — install it from Settings")
            return
        }

        // The item just flipped to DOWNLOADING; yt-dlp can take a while to
        // report its first progress, so refresh the notification right away.
        updateNotification()

        val option = YtDlpManager.QualityOption(
            label = formatLabel,
            formatSelector = formatSelector,
            isAudioOnly = formatSelector == YtDlpManager.AUDIO_ONLY_SELECTOR
        )

        // Episodes ("... S01E02", "... Episode 5") go to Shows/<Show Name>/. yt-dlp
        // picks its own file name, so detection runs on the probed title here.
        val ytTitle = item.fileName?.takeUnless { it.isBlank() || it.startsWith("YouTube (") || it == "YouTube Video" }
        val playlistFolder = FileNameUtils.playlistFolderName(item)
        // A playlist keeps its own folder (Videos/<Playlist>/), so episode routing is skipped for it.
        val ytCategory = if (playlistFolder == null && item.category != DownloadCategory.MUSIC && ShowDetector.titleLooksLikeEpisode(ytTitle)) {
            DownloadCategory.SHOWS
        } else {
            item.category
        }
        val outputDir = FileNameUtils.resolveDestinationFolder(
            customSaveDir = item.customSaveDirPath,
            category = ytCategory,
            fileName = null,
            sourceUrl = item.sourceUrl,
            titleHint = ytTitle,
        ).let { base -> if (playlistFolder != null) File(base, playlistFolder) else base }.apply { mkdirs() }

        // Set in the catch below when a transient network failure is eligible
        // for auto-retry; acted on after the finally (a delay can't run inside
        // the synchronized block).
        var retryYoutube = false
        var outOfSpace = false
        try {
            val customName = item.fileName?.takeUnless { it.isBlank() || it.startsWith("YouTube (") || it == "YouTube Video" }
            val downloaded = withContext(Dispatchers.IO) {
                YtDlpManager.download(
                    url = item.sourceUrl,
                    option = option,
                    outputDir = outputDir,
                    processId = itemId,
                    context = this@DownloadService,
                    customFileName = customName,
                    // Pause/resume and auto-retry both kill the yt-dlp process, so
                    // always keep its partial files: yt-dlp's --continue picks them up
                    // instead of restarting the whole video. They are deleted on success
                    // (YtDlpManager) and on cancel/remove (PartialFileCleaner).
                    keepPartial = true,
                    sponsorBlockMode = item.sponsorBlockMode,
                    sponsorBlockCategories = item.sponsorBlockCategories
                        .split(',')
                        .filter { it.isNotBlank() }
                        .toSet(),
                    embedSubtitles = item.embedSubtitles,
                    subtitleLanguages = item.subtitleLanguages
                        .split(',')
                        .filter { it.isNotBlank() }
                        .toSet(),
                    onTitle = { title -> QueueRepository.setTitleIfPlaceholder(itemId, title) },
                ) { progress ->
                    QueueRepository.reportYoutubeProgress(
                        itemId,
                        progress.percent,
                        progress.statusText,
                        progress.bytesDone,
                        progress.bytesTotal,
                        progress.speedBps,
                    )
                    // The size is only known once yt-dlp starts, so this is where a full disk can be caught.
                    val free = DiskStat.getRemainingSpace(outputDir)
                    if (progress.bytesTotal > 0 && free >= 0 && free < progress.bytesTotal - progress.bytesDone.coerceAtLeast(0L)) {
                        outOfSpace = true
                        YtDlpManager.cancel(itemId)
                    }
                    if (shouldStop(itemId)) YtDlpManager.cancel(itemId)
                    updateNotificationThrottled()
                }
            }
            // Per-category rename template / clean names, same folder, never overwriting.
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val styled = RenameTemplate.apply(ytCategory, downloaded.name)
                    if (styled == downloaded.name) downloaded else {
                        val target = File(downloaded.parentFile, FileNameUtils.numberedNameIfExists(File(downloaded.parentFile, styled)))
                        if (downloaded.renameTo(target)) target else downloaded
                    }
                }.getOrDefault(downloaded)
            }
            QueueRepository.markDone(
                id = itemId,
                filePath = file.absolutePath,
                fileName = file.name,
                progressPercent = 100,
                finalBytes = file.length().takeIf { it > 0 },
            )
            scanIntoMediaStore(file.absolutePath)
            showDownloadCompleteNotification(itemId)
        } catch (e: Throwable) {
            com.invictus.xmd.utils.AppLog.error("yt-dlp", "${itemId.take(8)} failed", e)
            // Throwable (not just Exception) for the same reason as
            // YtDlpManager.install() -- the underlying library's native
            // binary invocation can surface as an Error subtype.
            synchronized(youtubeStopReasonLock) {
                val stopReason = youtubeStopReasons.remove(itemId)
                when {
                    outOfSpace -> QueueRepository.markFailed(itemId, "Not enough storage space", resetMediaProgress = false)
                    stopReason == YoutubeStopReason.USER_PAUSE ->
                        QueueRepository.markPaused(itemId, resetMediaProgress = false)
                    stopReason == YoutubeStopReason.RESUME_AFTER_STOP ->
                        QueueRepository.markReady(itemId, resetMediaProgress = false)
                    stopReason == YoutubeStopReason.WIFI_WAIT -> {
                        if (NetworkMonitor.isOnWifi(this@DownloadService)) {
                            QueueRepository.markReady(itemId, resetMediaProgress = false)
                        } else {
                            QueueRepository.markPaused(
                                itemId,
                                Settings.WIFI_WAIT_MARKER,
                                resetMediaProgress = false,
                            )
                        }
                    }
                    stopReason == YoutubeStopReason.NETWORK_WAIT -> {
                        if (NetworkMonitor.hasInternet(this@DownloadService)) {
                            QueueRepository.markReady(itemId, resetMediaProgress = false)
                        } else {
                            QueueRepository.markPaused(
                                itemId,
                                Settings.NETWORK_WAIT_MARKER,
                                resetMediaProgress = false,
                            )
                        }
                    }
                    stopReason == YoutubeStopReason.DATA_LIMIT_WAIT -> QueueRepository.markPaused(
                        itemId,
                        Settings.DATA_LIMIT_WAIT_MARKER,
                        resetMediaProgress = false,
                    )
                    stopReason == YoutubeStopReason.SCHEDULE_WAIT -> {
                        val current = QueueRepository.current().firstOrNull { it.id == itemId }
                        if (current != null && DownloadScheduler.isAllowedNow(current)) {
                            QueueRepository.markReady(itemId, resetMediaProgress = false)
                        } else {
                            QueueRepository.markPaused(
                                itemId,
                                Settings.SCHEDULE_WAIT_MARKER,
                                resetMediaProgress = false,
                            )
                        }
                    }
                    stopReason == YoutubeStopReason.CANCELLED ->
                        QueueRepository.markFailed(itemId, "Cancelled", resetMediaProgress = true)
                    !NetworkMonitor.hasInternet(this@DownloadService) -> QueueRepository.markPaused(
                        itemId,
                        Settings.NETWORK_WAIT_MARKER,
                        resetMediaProgress = false,
                    )
                    Settings.autoRetryEnabled() && attempt < MAX_AUTO_RETRIES && isRetryableYoutubeError(e) &&
                        // Same rule as direct downloads: failing on the very first try
                        // without any progress means a dead/blocked link -- don't retry.
                        !(attempt == 0 && !youtubeHadProgress(itemId)) -> {
                        retryYoutube = true
                    }
                    else -> {
                        val cleanMsg = e.message?.let { msg -> ErrorUtils.cleanErrorText(msg).takeIf { it.isNotBlank() } }
                        QueueRepository.markFailed(
                            itemId,
                            cleanMsg ?: "YouTube download failed",
                            resetMediaProgress = true,
                        )
                    }
                }
            }
        } finally {
            synchronized(youtubeStopReasonLock) {
                youtubeStopReasons.remove(itemId)
            }
            updateNotification()
        }

        if (retryYoutube) {
            val next = attempt + 1
            QueueRepository.markRetrying(itemId, "Network error — retrying ($next/$MAX_AUTO_RETRIES)…")
            updateNotification()
            kotlinx.coroutines.delay(autoRetryDelayMs(next))

            // Cancelled during the wait: ACTION_CANCEL_* already set the item to
            // FAILED, so don't restart a download the user gave up on.
            val stillPending = QueueRepository.current().firstOrNull { it.id == itemId }
            if (stillPending == null || stillPending.status != ItemStatus.RETRYING) return
            QueueRepository.markDownloading(itemId)
            downloadYoutube(item, next)
        }
    }

    private fun youtubeHadProgress(itemId: String): Boolean {
        val cur = QueueRepository.current().firstOrNull { it.id == itemId } ?: return false
        return cur.bytesDone > 0 || cur.progressPercent > 0
    }

    /**
     * Magnet / .torrent items. The speed limit, auto-retry and seeding settings apply; the
     * connections-per-download setting does not (libtorrent manages its own peers).
     */
    private suspend fun downloadTorrentOne(itemId: String, sourceUrl: String, customSaveDirPath: String?, selectedFileIndices: String?, attempt: Int = 0) {
        stoppedByTimeLimit.remove(itemId)
        val engine = TorrentEngine(
            progress = { done, total, speed ->
                QueueRepository.reportProgress(itemId, done, total, speed)
                if (shouldStop(itemId)) torrentEngines[itemId]?.cancel()
                updateNotificationThrottled()
            },
            log = { },
            downloadLimitBytesPerSec = (Settings.speedLimitKBps().toLong() * 1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            seedPolicy = if (Settings.seedAfterDownload()) seedPolicy(applicationContext, itemId) else null,
        )
        if (shouldStop(itemId, allowPaused = false)) return
        var retry = false
        torrentEngines[itemId] = engine

        try {
            val torrentName = QueueRepository.current().firstOrNull { it.id == itemId }?.fileName
            val baseDir = com.invictus.xmd.domain.torrent.TorrentPaths.resolveBaseDir(customSaveDirPath, torrentName)

            val result = withContext(Dispatchers.IO) {
                if (LinkParser.isMagnetLink(sourceUrl)) {
                    engine.downloadMagnet(sourceUrl, baseDir, selectedFileIndices, torrentMetadataCache(sourceUrl))
                } else if (sourceUrl.startsWith("content://")) {
                    // A .torrent file picked from local storage via the system file
                    // picker ("Pick .torrent file") -- read its
                    // bytes through the ContentResolver rather than fetching over HTTP.
                    val bytes = applicationContext.contentResolver
                        .openInputStream(Uri.parse(sourceUrl))
                        ?.use { it.readBytes() }
                        ?: throw RuntimeException("Could not read the selected .torrent file")
                    engine.downloadTorrentFile(bytes, baseDir, selectedFileIndices)
                } else {
                    val bytes = client.newCall(okhttp3.Request.Builder().url(sourceUrl).build())
                        .execute().use { resp ->
                            if (!resp.isSuccessful) {
                                throw RuntimeException("Could not fetch .torrent file (HTTP ${resp.code})")
                            }
                            resp.body?.bytes() ?: throw RuntimeException("Empty .torrent file")
                        }
                    engine.downloadTorrentFile(bytes, baseDir, selectedFileIndices)
                }
            }

            if (LinkParser.isMagnetLink(sourceUrl)) torrentMetadataCache(sourceUrl).delete()

            // A one-file torrent is just a file, so it gets the same category folder and rename template
            // as other downloads. Not while seeding (the file has to stay put), and never a season pack.
            val finalFile = result.singleFilePath
                ?.takeIf { result.numFiles == 1 && customSaveDirPath.isNullOrBlank() && !Settings.seedAfterDownload() }
                ?.let { withContext(Dispatchers.IO) { organizeSingleTorrentFile(itemId, File(it)) } }

            QueueRepository.markDone(
                id = itemId,
                fileName = finalFile?.name ?: result.name,
                // Single-file torrent: point straight at the file so
                // "Open" can hand it to an external app. Multi-file
                // torrents don't have one sensible "the file" to open.
                filePath = if (result.numFiles == 1) {
                    finalFile?.absolutePath ?: result.singleFilePath ?: File(result.saveDir, result.name).absolutePath
                } else null,
            )
            scanIntoMediaStore(
                if (result.numFiles == 1) {
                    finalFile?.absolutePath ?: result.singleFilePath ?: File(result.saveDir, result.name).absolutePath
                } else {
                    File(result.saveDir, result.name).absolutePath
                },
            )
            showDownloadCompleteNotification(itemId)
        } catch (e: DownloadCancelledException) {
            if (itemId in stoppedByTimeLimit) return
            QueueRepository.markFailed(itemId, "Cancelled")
        } catch (e: Exception) {
            com.invictus.xmd.utils.AppLog.error("download", "${itemId.take(8)} failed", e)
            if (itemId in stoppedByTimeLimit) return
            // Same rule as direct downloads: a first try that never got a byte is a dead link, not a blip.
            val hadProgress = (QueueRepository.current().firstOrNull { it.id == itemId }?.bytesDone ?: 0L) > 0
            if (e !is InsufficientSpaceException && Settings.autoRetryEnabled() && attempt < MAX_AUTO_RETRIES &&
                (attempt > 0 || hadProgress)
            ) {
                retry = true
            } else {
                QueueRepository.markFailed(itemId, e.message ?: "Torrent download failed")
            }
        } finally {
            torrentEngines.remove(itemId)
            updateNotification()
        }

        if (retry) {
            val next = attempt + 1
            QueueRepository.markRetrying(itemId, "Retrying ($next/$MAX_AUTO_RETRIES)…")
            updateNotification()
            kotlinx.coroutines.delay(autoRetryDelayMs(next))
            val stillPending = QueueRepository.current().firstOrNull { it.id == itemId }
            if (stillPending == null || stillPending.status != ItemStatus.RETRYING) return
            QueueRepository.markDownloading(itemId)
            downloadTorrentOne(itemId, sourceUrl, customSaveDirPath, selectedFileIndices, next)
        }
    }

    private fun torrentMetadataCache(magnetUri: String): File {
        val hash = java.security.MessageDigest.getInstance("SHA-1").digest(magnetUri.toByteArray())
        return File(File(filesDir, "torrent_meta"), hash.joinToString("") { "%02x".format(it) } + ".torrent")
    }

    /** Moves a finished one-file torrent into its category folder under its templated name. Returns the
     *  file's final location, which is [file] itself when nothing applies or the rename fails. A rename
     *  is safe even if libtorrent is still flushing: its open descriptor follows the file. */
    private fun organizeSingleTorrentFile(itemId: String, file: File): File = runCatching {
        if (!file.isFile) return@runCatching file
        var category = CategoryDetector.routeEpisode(CategoryDetector.detect(file.name, hint = file.name), file.name)
        if (category == DownloadCategory.VIDEOS && !Settings.categorizationDisabled() &&
            MediaDurationUtils.isMovieLength(MediaDurationUtils.probeDurationSeconds(file))
        ) {
            category = DownloadCategory.MOVIES
        }
        val dir = if (Settings.categorizationDisabled()) {
            file.parentFile
        } else {
            FileNameUtils.resolveDestinationFolder(null, category, file.name, null)
        } ?: return@runCatching file
        dir.mkdirs()
        val styled = RenameTemplate.apply(category, file.name)
        var target = File(dir, styled)
        if (target.absoluteFile == file.absoluteFile) return@runCatching file
        target = File(dir, FileNameUtils.numberedNameIfExists(target))
        if (!file.renameTo(target)) return@runCatching file
        QueueRepository.updateDownloadMetadata(itemId, target.name, category)
        target
    }.getOrDefault(file)

    private suspend fun downloadOne(
        itemId: String,
        sourceUrl: String,
        directUrlAtClaim: String?,
        categoryAtClaim: DownloadCategory
    ) {
        stoppedByTimeLimit.remove(itemId)
        var attempt = 0
        // Refresh the notification now that this item is DOWNLOADING, so it
        // doesn't keep showing "Idle" until the first progress callback.
        updateNotification()

        while (true) {
            var destinationFile: File? = null

            val currentItem = QueueRepository.current().firstOrNull { it.id == itemId }
            val bytesAtAttemptStart = currentItem?.bytesDone ?: 0L
            val extraHeaders = mutableMapOf<String, String>()
            currentItem?.pageUrl?.takeIf { it.isNotBlank() }?.let { page ->
                extraHeaders["Referer"] = page
            }

            val engine = DownloadEngine(
                client = client,
                progress = { done, total, speed ->
                    QueueRepository.reportProgress(itemId, done, total, speed)
                    // Cancelled / cleared from the list while this engine was still starting: kill it.
                    if (shouldStop(itemId)) engines[itemId]?.cancel()
                    updateNotificationThrottled()
                },
                log = { },
                connections = Settings.connectionsPerDownload(),
                multiThreadMode = Settings.multiThreadMode(),
                speedLimitBytesPerSec = Settings.speedLimitKBps().toLong() * 1024L,
                extraHeaders = extraHeaders,
                openTurboLink = if (turboAllowed()) {
                    { com.invictus.xmd.network.TurboNetwork.open(this, client) }
                } else null,
            )
            // Cancelled, paused or cleared between the claim and now (cancel/pause only reach
            // engines that already exist): don't start a transfer nobody wants.
            if (shouldStop(itemId, allowPaused = false)) {
                engines.remove(itemId)
                return
            }
            engines[itemId] = engine

            try {
                val directUrl = directUrlAtClaim ?: throw RuntimeException("No resolved URL")

                // The queue stores the URL-derived guess (often a hash) in fileName when no name was given.
                // That is a placeholder, not a user's choice: treat it as "no name yet" so the real one can
                // be found and applied while the download runs.
                val urlGuesses = setOf(
                    DownloadEngine.filenameFromLink(sourceUrl).ifBlank { DownloadEngine.filenameFromUrl(sourceUrl) },
                    DownloadEngine.filenameFromLink(directUrl).ifBlank { DownloadEngine.filenameFromUrl(directUrl) },
                )
                val storedName = currentItem?.fileName?.takeUnless { it.isBlank() }
                val customName = storedName?.takeUnless { it in urlGuesses }
                // Never hold the download back for the name lookup: use a name an earlier lookup already cached,
                // otherwise start right away and let the lookup (below) rename the item while it downloads.
                val realName = customName ?: DownloadEngine.cachedFilename(directUrl)
                // A name picked in the browser's video sheet (page title + extension) survives when the server
                // gives no usable name of its own.
                val sniffedName = com.invictus.xmd.domain.browser.MediaSniffer.nameHintFor(sourceUrl)
                    ?: com.invictus.xmd.domain.browser.MediaSniffer.nameHintFor(directUrl)
                val realOk = realName != null && (sniffedName == null || realName.substringAfterLast('.', "").length in 2..4)
                val fileName = customName
                    ?: realName.takeIf { realOk }
                    ?: sniffedName
                    ?: storedName
                    ?: DownloadEngine.filenameFromLink(sourceUrl).ifBlank { DownloadEngine.filenameFromUrl(directUrl) }

                // The source URL alone (e.g. a FuckingFast share link) often has no visible
                // extension -- re-detect the category now that the real filename is resolved,
                // so it doesn't wrongly land in Others just because the share link was opaque.
                var category = CategoryDetector.detect(directUrl, hint = fileName)
                    .takeIf { it != DownloadCategory.default() } ?: categoryAtClaim
                // Episode detection wins over whatever the queue-time guess was.
                category = CategoryDetector.routeEpisode(category, fileName)
                QueueRepository.updateDownloadMetadata(itemId, fileName, category)

                // Download straight into the final folder. Bytes live in an
                // incomplete part file (<name>.dl-<id>.xmd.part) next to the
                // real target until the download verifies complete, then it is
                // renamed in place (same folder, so instant) -- a half-finished
                // file never masquerades as complete. The engine's own pre-flight
                // (folder validation + EmptyFileCreator space reserve) runs
                // inside downloadAuto.
                val customDir = currentItem?.customSaveDirPath
                val plannedDir = FileNameUtils.resolveDestinationFolder(customDir, category, fileName, sourceUrl)
                val partId = (itemId.hashCode().toLong() and 0xffffffffL).let {
                    if (it == 0L) 1L else it
                }
                // A download whose name was learned mid-way (item renamed, maybe re-categorised) keeps its
                // partial file under the OLD name: find it by its per-item id so Resume continues from there.
                val existingPart = withContext(Dispatchers.IO) {
                    (listOf(plannedDir) + DownloadCategory.values().mapNotNull { c ->
                        runCatching { FileNameUtils.resolveDestinationFolder(customDir, c, fileName, sourceUrl) }.getOrNull()
                    }).distinct().firstNotNullOfOrNull { dir ->
                        dir.listFiles { f -> f.name.endsWith(".dl-$partId.xmd.part") }?.firstOrNull()
                    }
                }
                val targetDir = existingPart?.parentFile ?: plannedDir
                val realTemp = File(targetDir, fileName)
                val tempFile = existingPart ?: IncompleteFileUtil.addIncompleteIndicator(realTemp, partId)
                withContext(Dispatchers.IO) {
                    targetDir.mkdirs()
                    // Resume state left by older versions that downloaded into
                    // the private cache: pull it into the target folder once so
                    // an update doesn't restart in-flight downloads from zero.
                    val legacyDir = File(cacheDir, "xmd_temp/${category.folderName}")
                    val legacyPart = IncompleteFileUtil.addIncompleteIndicator(File(legacyDir, fileName), partId)
                    if (!tempFile.exists() && legacyPart.exists() && legacyPart.length() > 0) {
                        runCatching { moveToPublicStorage(legacyPart, tempFile) }
                        val oldMeta = File(legacyPart.parentFile, legacyPart.name + ".xmdparts")
                        val newMeta = File(tempFile.parentFile, tempFile.name + ".xmdparts")
                        if (!newMeta.exists() && oldMeta.exists()) {
                            runCatching { moveToPublicStorage(oldMeta, newMeta) }
                        }
                    }
                    // Drop stale part files of this exact file from older attempts
                    // with a different id (never another download's part).
                    targetDir.listFiles { f ->
                        f != tempFile && f.name.endsWith(".xmd.part") &&
                            f.name.startsWith(realTemp.name + ".dl-")
                    }?.forEach { PartialFileCleaner.deletePartWithSidecars(it) }
                }
                destinationFile = tempFile

                // No name could be found before the download began (opaque id in the URL, server silent
                // on HEAD): take it from the real response the moment it arrives -- the item is renamed
                // in the list right away and the finished file gets the real name.
                val resolvedName = java.util.concurrent.atomic.AtomicReference<String?>(null)
                var nameJob: kotlinx.coroutines.Job? = null
                if (customName == null && realName == null && sniffedName == null) {
                    val applyLateName: (String) -> Unit = { serverName ->
                        if (engines.containsKey(itemId) && serverName != fileName &&
                            resolvedName.compareAndSet(null, serverName)
                        ) {
                            var c = CategoryDetector.detect(directUrl, hint = serverName)
                                .takeIf { it != DownloadCategory.default() } ?: category
                            c = CategoryDetector.routeEpisode(c, serverName)
                            category = c
                            QueueRepository.updateDownloadMetadata(itemId, serverName, c)
                        }
                    }
                    // Two sources, first one wins: the real download response, and a background name lookup.
                    engine.onServerFileName = applyLateName
                    nameJob = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                        DownloadEngine.probeRealFilename(client, directUrl, currentItem?.pageUrl)?.let(applyLateName)
                    }
                }

                // Pause (engine.pause()) blocks in-place inside downloadAuto and never throws here --
                // the engine stays registered in `engines` so Resume can call engine.resume() on the
                // very same in-flight connection. Only a genuine Cancel throws, ending this coroutine.
                try {
                    engine.downloadAuto(directUrl, tempFile)
                } finally {
                    nameJob?.cancel()
                }

                // downloadAuto can return normally without throwing even when the
                // server truncates the stream early (connection reset mid-body,
                // proxy cuts off, etc. -- read() just returns -1 sooner than
                // expected, which looks identical to a clean EOF from here). Without
                // this check that half-downloaded temp file gets happily moved to
                // public storage and marked DONE, showing a "completed" file the
                // user can't actually play/open in full. Verify against the known
                // total (from Content-Length/Range probe, tracked via bytesTotal) —
                // when the size was unknown up front (bytesTotal still 0) fall back
                // to just requiring a non-empty file.
                val knownTotal = QueueRepository.current().firstOrNull { it.id == itemId }?.bytesTotal ?: 0L
                val actualSize = tempFile.length()
                if (!tempFile.isFile || actualSize == 0L || (knownTotal > 0 && actualSize < knownTotal)) {
                    // Keep a non-empty partial (and its .xmdparts sidecar) so the
                    // retry resumes instead of restarting from zero.
                    if (!tempFile.isFile || actualSize == 0L) tempFile.delete()
                    throw IOException("Incomplete download (got ${actualSize}B" +
                        (if (knownTotal > 0) " of ${knownTotal}B" else "") + ")")
                }

                // Part verified complete -- rename in place to the real name
                // (ABDM's assemble step). Same folder, so this is instant.
                // A name learned during the download replaces the placeholder; never overwrite an existing file.
                val lateName = resolvedName.get()
                val nameBase = lateName ?: fileName
                val styledName = RenameTemplate.apply(category, nameBase)
                val restyled = styledName != nameBase
                val doneName = if (lateName != null || restyled) {
                    File(targetDir, FileNameUtils.numberedNameIfExists(File(targetDir, styledName))).name
                } else fileName
                if (doneName != nameBase) QueueRepository.updateDownloadMetadata(itemId, doneName, category)
                val doneTemp = if (lateName != null || restyled) File(targetDir, doneName) else realTemp
                val completeFile = withContext(Dispatchers.IO) {
                    if (lateName == null && doneTemp.exists()) runCatching { doneTemp.delete() }
                    if (!tempFile.renameTo(doneTemp)) moveToPublicStorage(tempFile, doneTemp)
                    // Sidecar belongs to the part name -- drop it, download is done.
                    PartialFileCleaner.deleteSidecars(tempFile)
                    doneTemp
                }

                // Direct/generic video links carry no duration metadata up front
                // (unlike YouTube, where yt-dlp's probe already knows it) -- the
                // only way to tell a movie from a clip is to check the finished
                // file itself, so this has to happen post-download rather than
                // at queue time. A failed probe (corrupt/partial file, wrong
                // format) just leaves it in VIDEOS rather than blocking the save.
                if (category == DownloadCategory.VIDEOS && !Settings.categorizationDisabled()) {
                    val durationSeconds = withContext(Dispatchers.IO) {
                        MediaDurationUtils.probeDurationSeconds(completeFile)
                    }
                    if (MediaDurationUtils.isMovieLength(durationSeconds)) {
                        category = DownloadCategory.MOVIES
                        QueueRepository.updateDownloadMetadata(itemId, doneName, category)
                    }
                }

                // Only a late category change (movie-length detection) moves the
                // file, and that is a rename within the same storage volume.
                val finalDir = FileNameUtils.resolveDestinationFolder(customDir, category, nameBase, sourceUrl)
                val finalFile = File(finalDir, doneName)
                if (finalFile.absoluteFile != completeFile.absoluteFile) {
                    QueueRepository.markSaving(itemId)
                    withContext(Dispatchers.IO) { moveToPublicStorage(completeFile, finalFile) }
                }
                destinationFile = finalFile

                QueueRepository.markDone(itemId, finalFile.absolutePath)
                scanIntoMediaStore(finalFile.absolutePath)
                showDownloadCompleteNotification(itemId)
                return
            } catch (e: DownloadCancelledException) {
                if (itemId in stoppedByTimeLimit) return
                destinationFile?.let { DownloadEngine.deletePartialFiles(it) }
                QueueRepository.markFailed(itemId, "Cancelled")
                return
            } catch (e: DownloadValidationException) {
                if (itemId in stoppedByTimeLimit) return
                // Critical destination failure (no space, unwritable folder):
                // fail immediately with a clear message, never auto-retry.
                destinationFile?.let { runCatching { it.delete() } }
                QueueRepository.markFailed(itemId, e.message ?: "Not enough storage")
                return
            } catch (e: Exception) {
                if (itemId in stoppedByTimeLimit) return
                // Only a plain network-level failure (timeout, connection dropped, DNS
                // failure, TLS handshake failure -- all surface as IOException from
                // OkHttp) is eligible for auto-retry. Server/link-level failures --
                // expired share link, bad HTTP status, incomplete segment -- are our
                // own explicit RuntimeExceptions, not IOExceptions, and deliberately
                // fall straight through to FAILED since retrying the same dead link
                // automatically would just burn battery/data for nothing; those need
                // the user's manual Retry (which can re-resolve a fresh link).
                val isNetworkError = isRetryableDirectError(e)
                // Made progress since this attempt began -> the link is working,
                // so the failure counter starts over instead of running out
                // across a long download with several unrelated blips.
                val bytesNow = QueueRepository.current().firstOrNull { it.id == itemId }?.bytesDone ?: 0L
                if (bytesNow > bytesAtAttemptStart) attempt = 0
                if (isNetworkError && !NetworkMonitor.hasInternet(this)) {
                    // Not a flaky link -- there's genuinely no internet at all
                    // right now (Wi-Fi/data dropped, airplane mode, router
                    // down...). Sit as "Waiting for network" like Chrome does
                    // instead of burning retries or failing outright;
                    // onInternetRegained() flips it back to READY/DOWNLOADING
                    // the instant connectivity returns, no manual Retry needed.
                    engines.remove(itemId)
                    QueueRepository.markPaused(itemId, Settings.NETWORK_WAIT_MARKER)
                    updateNotification()
                    return
                }
                // Like ABDM: a download that failed on its very first try without
                // receiving a single byte never worked at all (dead/blocked link,
                // bad host) -- retrying it just wastes time, so fail it right away.
                val neverStarted = attempt == 0 && bytesNow <= 0L
                if (isNetworkError && !neverStarted && Settings.autoRetryEnabled() && attempt < MAX_AUTO_RETRIES) {
                    attempt++
                    engines.remove(itemId)
                    QueueRepository.markRetrying(
                        itemId,
                        "Network error — retrying ($attempt/$MAX_AUTO_RETRIES)…",
                    )
                    updateNotification()
                    kotlinx.coroutines.delay(autoRetryDelayMs(attempt))

                    // Cancel during the wait (no live engine to interrupt at that
                    // point) is handled by ACTION_CANCEL_ITEM/ALL setting the item
                    // to FAILED directly -- check for that here instead of blindly
                    // retrying a download the user already cancelled.
                    val stillPending = QueueRepository.current().firstOrNull { it.id == itemId }
                    if (stillPending == null || stillPending.status != ItemStatus.RETRYING) return

                    continue
                }
                QueueRepository.markFailed(itemId, e.message)
                return
            } finally {
                engines.remove(itemId)
                updateNotification()
            }
        }
    }

    /**
     * Moves the finished temp file into public storage. `renameTo` is instant
     * when both paths are on the same filesystem, but the private cache and
     * /sdcard/... often sit on different mount views (FUSE), so it commonly
     * fails there -- in which case we fall back to a large-buffer streamed
     * copy, which is still one continuous sequential write instead of the
     * many small interleaved writes a live multi-segment download would do.
     */
    private fun moveToPublicStorage(temp: File, final: File) {
        final.parentFile?.mkdirs()
        if (final.exists()) final.delete()

        if (temp.renameTo(final)) return

        FileInputStream(temp).use { input ->
            FileOutputStream(final).use { output ->
                val buffer = ByteArray(4 * 1024 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                }
                output.fd.sync()
            }
        }
        temp.delete()
    }

    private fun updateNotification() {
        if (!foregroundActive) return
        val manager = getSystemService(android.app.NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, buildNotification())
    }

    private val lastThrottledNotifyMs = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Holds each notification detail line's ETA steady for ~1s at a time,
     * the same cadence [rememberThrottledSpeedEtaText] uses on the
     * DownloadsScreen row (see DownloadsScreen.kt). Without this, ETA here
     * would recompute from instantaneous speedBps on every throttled
     * notification rebuild (every [NOTIFY_THROTTLE_MS] = 500ms), making the
     * number flicker twice as fast as the in-app UI for the same download.
     * Keyed by item id, or "__aggregate__" for the multi-item summary line.
     */
    private val etaHoldCache = ConcurrentHashMap<String, Pair<Long, Long>>() // key -> (heldAtMs, etaSec)

    /** Returns [etaSec] unless a value for [key] was cached within the last second, in which case that stale value is returned instead. */
    private fun holdSteadyEtaSec(key: String, etaSec: Long): Long {
        val now = System.currentTimeMillis()
        val cached = etaHoldCache[key]
        if (cached != null && now - cached.first < ETA_HOLD_MS) return cached.second
        etaHoldCache[key] = now to etaSec
        return etaSec
    }

    /**
     * Same as [updateNotification] but rate-limited to at most once every
     * [NOTIFY_THROTTLE_MS]. The three per-download progress callbacks
     * (downloadOne/downloadYoutube/downloadTorrentOne) fire up to ~5x/sec
     * *per active download* -- buildNotification() rescans the entire queue
     * every time, and NotificationManager.notify() is a cross-process Binder
     * call, so a handful of concurrent downloads meant tens of full
     * notification rebuilds a second for a progress bar that's visually
     * indistinguishable at that rate. That's pure CPU/Binder overhead
     * competing with the actual download threads. Status-change call sites
     * (pause/resume/done/failed/etc.) are untouched and stay immediate.
     */
    private fun updateNotificationThrottled() {
        val now = System.currentTimeMillis()
        val last = lastThrottledNotifyMs.get()
        if (now - last < NOTIFY_THROTTLE_MS) return
        if (lastThrottledNotifyMs.compareAndSet(last, now)) {
            // Piggybacks on the same throttle as the notification rebuild --
            // both are driven by the same per-download progress callbacks,
            // so this keeps the TrafficStats read + limit check down to the
            // same ~2x/sec cadence instead of running on every raw callback.
            checkDataLimit()
            updateNotification()
        }
    }

    private fun buildNotification(): Notification {
        val queue = QueueRepository.current()
        val active = queue.filter { it.status == ItemStatus.DOWNLOADING }
        // Paused/retrying items still need to be reflected in the notification --
        // otherwise pausing the only active download empties `active` and the
        // notification falls back to a permanent "Preparing…" + indeterminate bar.
        val relevant = queue.filter {
            it.status == ItemStatus.DOWNLOADING || it.status == ItemStatus.PAUSED ||
                it.status == ItemStatus.RETRYING
        }
        val resolving = queue.any { it.status == ItemStatus.RESOLVING }
        // Items the notification is "about": the live downloads when there are any,
        // otherwise everything paused/retrying. Paused items next to a running one
        // must not inflate the count or skew the progress bar.
        val focus = if (active.isNotEmpty()) active else relevant

        // Drop held ETA entries for items no longer in-flight so the cache
        // doesn't grow unboundedly across a long-lived service instance.
        if (etaHoldCache.isNotEmpty()) {
            val liveIds = active.mapTo(mutableSetOf("__aggregate__")) { it.id }
            etaHoldCache.keys.retainAll(liveIds)
        }

        // YouTube items only join the byte-based sums below once yt-dlp has
        // reported a size (before that they only have a plain 0-100%).
        val byteActive = active.filter { it.platform != MediaPlatform.YOUTUBE || it.bytesTotal > 0 }
        val totalDone = byteActive.sumOf { it.bytesDone }
        val totalSize = byteActive.sumOf { it.bytesTotal }
        val totalSpeed = byteActive.sumOf { it.speedBps }
        val percent = if (totalSize > 0) ((totalDone * 100) / totalSize).toInt() else 0

        val title: String
        val text: String
        // Progress bar state: only truly indeterminate while resolving with nothing
        // else going on. A paused item keeps its last known (determinate) percent.
        var indeterminate = false
        var barPercent = percent

        when {
            relevant.isEmpty() && resolving -> {
                title = getString(R.string.app_name)
                text = "Preparing…"
                indeterminate = true
            }
            relevant.isEmpty() -> {
                title = getString(R.string.app_name)
                text = "Idle"
            }
            focus.size == 1 -> {
                val item = focus.first()
                title = item.fileName ?: item.sourceUrl
                // Nothing reported yet (yt-dlp still resolving formats / connecting):
                // say so and show an indeterminate bar, matching the Downloads tab.
                val starting = item.status == ItemStatus.DOWNLOADING &&
                    item.bytesDone <= 0 && item.bytesTotal <= 0 && item.progressPercent <= 0
                if (starting) indeterminate = true
                val baseText = when {
                    starting -> "Starting…"
                    item.status == ItemStatus.PAUSED -> "Paused — " + buildDetailLine(item.bytesDone, item.bytesTotal, 0.0)
                    item.status == ItemStatus.RETRYING -> "${item.error ?: "Retrying…"}"
                    item.platform == MediaPlatform.YOUTUBE && item.mediaStatusText.isNullOrBlank() && item.bytesTotal > 0 ->
                        buildDetailLine(item.bytesDone, item.bytesTotal, item.speedBps, etaHoldKey = item.id)
                    item.platform == MediaPlatform.YOUTUBE ->
                        (if (item.progressPercent >= 0) "${item.progressPercent}%" else "Resolving…") +
                            "  •  " + (item.mediaStatusText ?: "YouTube")
                    else -> buildDetailLine(item.bytesDone, item.bytesTotal, item.speedBps, etaHoldKey = item.id)
                }
                text = baseText
                barPercent = when {
                    item.platform == MediaPlatform.YOUTUBE -> item.progressPercent.coerceAtLeast(0)
                    item.bytesTotal > 0 -> ((item.bytesDone * 100) / item.bytesTotal).toInt()
                    else -> 0
                }
            }
            else -> {
                val pausedCount = relevant.count { it.status == ItemStatus.PAUSED }
                val ytCount = focus.count { it.platform == MediaPlatform.YOUTUBE }
                title = if (active.isNotEmpty()) "${focus.size} files downloading"
                else if (pausedCount == relevant.size) "${relevant.size} files paused"
                else "${relevant.size} files in queue"
                // When nothing is actively downloading, totals come from the paused/retrying set.
                val sumItems = focus.filter { it.platform != MediaPlatform.YOUTUBE || it.bytesTotal > 0 }
                text = buildString {
                    if (active.isNotEmpty()) {
                        append(buildDetailLine(totalDone, totalSize, totalSpeed, etaHoldKey = "__aggregate__"))
                    } else {
                        append(buildDetailLine(sumItems.sumOf { it.bytesDone }, sumItems.sumOf { it.bytesTotal }, 0.0))
                    }
                    if (ytCount > 0) append("  •  $ytCount YouTube")
                }
                val relevantByte = sumItems
                val relevantTotal = relevantByte.sumOf { it.bytesTotal }
                val relevantDone = relevantByte.sumOf { it.bytesDone }
                barPercent = if (relevantTotal > 0) ((relevantDone * 100) / relevantTotal).toInt() else 0
            }
        }

        val openIntent = PendingIntent.getActivity(
            this, 0, appIntent(),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val showBar = indeterminate || relevant.any { it.bytesTotal > 0 }
        val isPaused = relevant.isNotEmpty() && relevant.all { it.status == ItemStatus.PAUSED }
        val smallIconRes = if (isPaused) R.drawable.ic_notification_pause else android.R.drawable.stat_sys_download
        val builder = NotificationCompat.Builder(this, Xmd.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(smallIconRes)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(if (!indeterminate && showBar) "$barPercent%" else null)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, barPercent, indeterminate)
            .setContentIntent(openIntent)

        // Per-item pause/resume + a single cancel-all action -- shown whenever
        // there's a live or paused item to act on (Via-style controls right in
        // the notification).
        if (focus.size == 1) {
            val item = focus.first()
            if (item.status == ItemStatus.PAUSED) {
                val resumeIntent = PendingIntent.getService(
                    this, 1,
                    Intent(this, DownloadService::class.java)
                        .setAction(ACTION_RESUME_ITEM)
                        .putExtra(EXTRA_ITEM_ID, item.id),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, getString(R.string.action_resume), resumeIntent)
            } else if (item.status == ItemStatus.DOWNLOADING) {
                // yt-dlp has no native pause: for YouTube items pause kills the process and
                // resume continues from the kept partial files (see pauseSingleItem).
                val pauseIntent = PendingIntent.getService(
                    this, 1,
                    Intent(this, DownloadService::class.java)
                        .setAction(ACTION_PAUSE_ITEM)
                        .putExtra(EXTRA_ITEM_ID, item.id),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(R.drawable.ic_notification_pause, getString(R.string.action_pause), pauseIntent)
            }
        }
        // Buttons follow what the notification itself shows (`focus`), not the
        // whole queue: a one-file notification gets Pause/Resume + Cancel (that
        // file only); the "N files ..." notification gets "Cancel All", and
        // "Resume All" only when all of those files are paused.
        val shownMulti = focus.size > 1
        if (shownMulti && focus.all { it.status == ItemStatus.PAUSED }) {
            val resumeAllIntent = PendingIntent.getService(
                this, 4,
                Intent(this, DownloadService::class.java)
                    .setAction(ACTION_RESUME_ALL)
                    .putStringArrayListExtra(EXTRA_ITEM_IDS, ArrayList(focus.map { it.id })),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, getString(R.string.action_resume_all), resumeAllIntent)
        }
        if (relevant.isNotEmpty()) {
            if (shownMulti) {
                val cancelAllIntent = PendingIntent.getService(
                    this, 2,
                    Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL_ALL),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, getString(R.string.action_cancel_all), cancelAllIntent)
            } else {
                val cancelOneIntent = PendingIntent.getService(
                    this, 5,
                    Intent(this, DownloadService::class.java)
                        .setAction(ACTION_CANCEL_ITEM)
                        .putExtra(EXTRA_ITEM_ID, focus.first().id),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, getString(R.string.action_cancel), cancelOneIntent)
            }
        }
        if (relevant.isEmpty() && !resolving) {
            // Idle: nothing to cancel, so offer a way out instead of a notification that cannot be dismissed.
            val exitIntent = PendingIntent.getService(
                this, 3,
                Intent(this, DownloadService::class.java).setAction(ACTION_EXIT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, getString(R.string.action_exit), exitIntent)
        }

        return builder.build()
    }

    /**
     * "12.4 MB / 45.0 MB  •  1.2 MB/s  •  5 mins left"
     *
     * [etaHoldKey] identifies which row this line belongs to (an item id, or
     * "__aggregate__" for the multi-item summary) so its ETA can be held
     * steady via [holdSteadyEtaSec] instead of recomputing from instantaneous
     * speed on every throttled notification rebuild -- pass null to skip
     * holding (e.g. a paused item, whose speed/ETA aren't live anyway).
     */
    private fun buildDetailLine(done: Long, total: Long, speedBps: Double, etaHoldKey: String? = null): String {
        val sizePart = if (total > 0) "${com.invictus.xmd.utils.formatBytes(done)} / ${com.invictus.xmd.utils.formatBytes(total)}" else com.invictus.xmd.utils.formatBytes(done)
        if (speedBps <= 0.0) return sizePart

        val speedPart = com.invictus.xmd.utils.formatSpeed(speedBps)

        val remaining = (total - done).coerceAtLeast(0)
        var etaSec = if (total > 0) (remaining / speedBps).toLong() else -1L
        if (etaSec >= 0 && etaHoldKey != null) etaSec = holdSteadyEtaSec(etaHoldKey, etaSec)
        val etaPart = if (etaSec >= 0) "  •  " + com.invictus.xmd.utils.formatRemainingTimeChrome(etaSec) else ""

        return "$sizePart  •  $speedPart$etaPart"
    }
}