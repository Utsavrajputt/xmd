package com.invictus.xmd.share.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.os.PowerManager
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.invictus.xmd.share.FileServerService
import com.invictus.xmd.share.SharedFolder
import com.invictus.xmd.share.SharedFolders
import com.invictus.xmd.share.ShareSettings
import com.invictus.xmd.share.server.TransferStats
import com.invictus.xmd.share.receive.ReceiveMode
import com.invictus.xmd.share.NearbyPeer
import com.invictus.xmd.share.NetworkHelper
import com.invictus.xmd.share.nearbyPeers
import com.invictus.xmd.share.server.ServerState
import com.invictus.xmd.share.server.TlsStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class TransferViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = ShareSettings(app)

    val state: StateFlow<ServerState> = FileServerService.state
    val pending = FileServerService.approvals.pending
    val approved = FileServerService.approvals.approved
    val blocked = FileServerService.approvals.blocked
    val fileRequests = FileServerService.fileApprovals.pending
    val shareLinks = FileServerService.shareLinks.links
    val stats: StateFlow<TransferStats.Snapshot> = FileServerService.stats.snapshot
    val tlsStatus: StateFlow<TlsStatus> = FileServerService.tlsStatus

    /** Other XMD phones on this network (this phone's own addresses filtered out). Searches only while the screen collects it. */
    val nearby: StateFlow<List<NearbyPeer>> = nearbyPeers(app)
        .map { peers -> val own = NetworkHelper.scan().toSet(); peers.filter { it.host !in own } }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Files just copied in with "Send from phone". [links] is null when no server was running. */
    data class SendResult(val items: List<Pair<String, String?>>, val failed: Int)

    /** One line of the Shared folders list in settings. */
    data class FolderRow(val folder: SharedFolder, val enabled: Boolean)

    enum class AddFolderResult { ADDED, DUPLICATE, UNSUPPORTED, NO_ACCESS }

    var folders by mutableStateOf(loadFolders()); private set

    var readOnly by mutableStateOf(settings.readOnly); private set
    var requireApproval by mutableStateOf(settings.requireApproval); private set
    var keepAwake by mutableStateOf(settings.keepAwake); private set
    var autoStart by mutableStateOf(settings.autoStart); private set
    var allowLocalOnly by mutableStateOf(settings.allowLocalOnly); private set
    var useHttps by mutableStateOf(settings.useHttps); private set
    var discoverable by mutableStateOf(settings.discoverable); private set
    var shareApps by mutableStateOf(settings.shareApps); private set
    var directSave by mutableStateOf(settings.directSave); private set
    var receiveMode by mutableStateOf(settings.receiveMode); private set
    var resumableTransfer by mutableStateOf(settings.resumableTransfer)
        private set
    var approvalNotifications by mutableStateOf(settings.approvalNotifications); private set
    var port by mutableStateOf(settings.port); private set
    var hasPassword by mutableStateOf(settings.hasPassword); private set

    var sending by mutableStateOf(false); private set
    var sendResult by mutableStateOf<SendResult?>(null)

    var showQr by mutableStateOf(false)
    var notificationsGranted by mutableStateOf(true); private set
    var batteryUnrestricted by mutableStateOf(true); private set

    // The service's notification can flip read-only while this screen is open.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> reload() }

    init {
        settings.addListener(prefsListener)
        viewModelScope.launch {
            while (true) {
                delay(1_000)
                FileServerService.stats.tick() // live speed
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(15_000)
                FileServerService.approvals.prune() // drops expired approvals from the list
                FileServerService.shareLinks.prune() // and expired share links
            }
        }
    }

    override fun onCleared() {
        settings.removeListener(prefsListener)
    }

    private fun reload() {
        readOnly = settings.readOnly
        requireApproval = settings.requireApproval
        keepAwake = settings.keepAwake
        autoStart = settings.autoStart
        allowLocalOnly = settings.allowLocalOnly
        useHttps = settings.useHttps
        discoverable = settings.discoverable
        shareApps = settings.shareApps
        directSave = settings.directSave
        resumableTransfer = settings.resumableTransfer
        receiveMode = settings.receiveMode
        approvalNotifications = settings.approvalNotifications
        port = settings.port
        hasPassword = settings.hasPassword
        folders = loadFolders()
    }

    fun refreshSystemState() {
        val ctx = getApplication<Application>()
        notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        batteryUnrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName)
        reload()
    }

    fun start() = FileServerService.start(getApplication())
    fun stop() = FileServerService.stop(getApplication())
    fun toggle() { if (FileServerService.isActive()) stop() else start() }

    fun allow(ip: String) = FileServerService.approvals.allow(ip)
    fun deny(ip: String) = FileServerService.approvals.deny(ip)
    fun revoke(ip: String) = FileServerService.approvals.revoke(ip)
    fun block(ip: String) = FileServerService.approvals.block(ip)
    fun unblock(ip: String) = FileServerService.approvals.unblock(ip)
    fun clearHistory() = FileServerService.stats.clearHistory()
    fun revokeLink(token: String) = FileServerService.shareLinks.revoke(token)
    fun acceptFile(id: String) = FileServerService.fileApprovals.accept(id)
    fun rejectFile(id: String) = FileServerService.fileApprovals.reject(id)

    private fun changed() = FileServerService.notifySettingsChanged(getApplication())

    fun updateReadOnly(v: Boolean) { settings.readOnly = v; readOnly = v; changed() }
    fun updateRequireApproval(v: Boolean) { settings.requireApproval = v; requireApproval = v }
    fun updateKeepAwake(v: Boolean) { settings.keepAwake = v; keepAwake = v; changed() }
    fun updateAutoStart(v: Boolean) { settings.autoStart = v; autoStart = v }
    fun updateAllowLocalOnly(v: Boolean) { settings.allowLocalOnly = v; allowLocalOnly = v; changed() }
    fun updateDiscoverable(v: Boolean) { settings.discoverable = v; discoverable = v; changed() }
    /** The server reads this per request, so no restart is needed. */
    fun updateShareApps(v: Boolean) { settings.shareApps = v; shareApps = v }

    /** HTTPS changes the listener itself, so a running server restarts (like a port change). */
    fun updateUseHttps(v: Boolean) {
        settings.useHttps = v; useHttps = v
        if (FileServerService.isActive()) FileServerService.restart(getApplication())
    }
    fun updateDirectSave(v: Boolean) { settings.directSave = v; directSave = v }
    /** The server reads this per request, so no restart is needed. */
    fun updateResumableTransfer(v: Boolean) { settings.resumableTransfer = v; resumableTransfer = v }
    fun updateReceiveMode(v: ReceiveMode) { settings.receiveMode = v; receiveMode = v }
    fun updateApprovalNotifications(v: Boolean) { settings.approvalNotifications = v; approvalNotifications = v; changed() }

    /** Blank clears the password. Existing web sessions are dropped either way. */
    fun setPassword(password: String?) {
        settings.setPassword(password)
        hasPassword = settings.hasPassword
        FileServerService.resetSessions(getApplication())
    }

    /** Returns false for an invalid port. A running server is restarted so the change applies. */
    fun setPort(text: String): Boolean {
        val p = text.trim().toIntOrNull() ?: return false
        if (p !in 1024..65535) return false
        if (p == settings.port) return true
        settings.port = p
        port = p
        if (FileServerService.isActive()) FileServerService.restart(getApplication())
        return true
    }

    private fun loadFolders() = SharedFolders.all(settings).map { FolderRow(it, SharedFolders.isEnabled(settings, it)) }

    /** The change reaches the web page only after a restart (which also drops its share links). */
    private fun foldersChanged() {
        folders = loadFolders()
        if (FileServerService.isActive()) FileServerService.restart(getApplication())
    }

    /** Switches a folder on or off. The last folder that is on can't be switched off. Returns false then. */
    fun setFolderEnabled(id: String, on: Boolean): Boolean {
        val off = settings.disabledFolders
        if (on == (id !in off)) return true
        if (!on && folders.count { it.enabled } <= 1) return false
        settings.disabledFolders = if (on) off - id else off + id
        foldersChanged()
        return true
    }

    /** Adds a folder chosen with the system picker. It must be on phone or SD-card storage. */
    fun addCustomFolder(uri: Uri): AddFolderResult {
        val dir = SharedFolders.fileForTree(uri) ?: return AddFolderResult.UNSUPPORTED
        if (!dir.isDirectory || !dir.canRead() || !dir.canWrite()) return AddFolderResult.NO_ACCESS
        fun canon(f: File) = runCatching { f.canonicalPath }.getOrDefault(f.path)
        if (folders.any { canon(it.folder.dir) == canon(dir) }) return AddFolderResult.DUPLICATE
        settings.customFolders = settings.customFolders + dir.absolutePath
        foldersChanged()
        return AddFolderResult.ADDED
    }

    fun removeCustomFolder(id: String) {
        val path = id.removePrefix("c:")
        settings.customFolders = settings.customFolders - path
        settings.disabledFolders = settings.disabledFolders - id
        foldersChanged()
    }

    /**
     * Copies [uris] into the shared folder, then (when the server is running) makes a one-hour
     * share link for each so the other device can open it without browsing.
     */
    fun send(uris: List<Uri>) {
        if (uris.isEmpty() || sending) return
        sending = true
        val app = getApplication<Application>()
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { copyIn(app, uris) }
            sending = false
            sendResult = result
        }
    }

    private fun copyIn(app: Application, uris: List<Uri>): SendResult {
        val stats = FileServerService.stats
        // Lands in the first shared folder (Xmd by default), the same place uploads without a folder go.
        val storage = SharedFolders.openStorage(settings) ?: return SendResult(emptyList(), uris.size)
        val base = (state.value as? ServerState.Running)?.urls?.firstOrNull()
        val items = ArrayList<Pair<String, String?>>()
        var failed = 0
        for (uri in uris) {
            var name = "file"
            var size = 0L
            runCatching {
                app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        c.getString(0)?.let { name = it }
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
            }
            val track = stats.begin(name, TransferStats.Direction.ADDED, "local", size, recordHistory = false)
            var ok = false
            try {
                val target = storage.beginWrite("", name, false)
                val rel: String
                try {
                    val input = app.contentResolver.openInputStream(uri) ?: throw java.io.IOException("no stream")
                    input.use { src ->
                        val buf = ByteArray(256 * 1024)
                        var total = 0L
                        while (true) {
                            val n = src.read(buf)
                            if (n < 0) break
                            target.output.write(buf, 0, n)
                            total += n
                            track.onBytes(total)
                        }
                    }
                    rel = target.commit()
                } catch (t: Throwable) {
                    target.abort()
                    throw t
                }
                val saved = File(rel).name
                val savedSize = storage.fileOf(rel).length()
                var link: String? = null
                if (base != null && FileServerService.isActive()) {
                    val l = FileServerService.shareLinks.create(rel, saved, false, 3600)
                    link = "$base/_s/${l.token}"
                }
                stats.addEntry(saved, TransferStats.Direction.ADDED, "local", savedSize, true, link)
                items.add(saved to link)
                ok = true
            } catch (e: Exception) {
                failed++
            } finally {
                track.finish(ok)
            }
        }
        return SendResult(items, failed)
    }
}
