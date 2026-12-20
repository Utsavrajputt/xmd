package com.invictus.xmd.share.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.invictus.xmd.share.FileServerService
import com.invictus.xmd.share.ShareSettings
import com.invictus.xmd.share.receive.ReceiveMode
import com.invictus.xmd.share.server.ServerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class TransferViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = ShareSettings(app)

    val state: StateFlow<ServerState> = FileServerService.state
    val pending = FileServerService.approvals.pending
    val approved = FileServerService.approvals.approved
    val fileRequests = FileServerService.fileApprovals.pending
    val shareLinks = FileServerService.shareLinks.links

    var readOnly by mutableStateOf(settings.readOnly); private set
    var requireApproval by mutableStateOf(settings.requireApproval); private set
    var keepAwake by mutableStateOf(settings.keepAwake); private set
    var autoStart by mutableStateOf(settings.autoStart); private set
    var directSave by mutableStateOf(settings.directSave); private set
    var receiveMode by mutableStateOf(settings.receiveMode); private set
    var approvalNotifications by mutableStateOf(settings.approvalNotifications); private set
    var port by mutableStateOf(settings.port); private set
    var hasPassword by mutableStateOf(settings.hasPassword); private set

    var showQr by mutableStateOf(false)
    var notificationsGranted by mutableStateOf(true); private set
    var batteryUnrestricted by mutableStateOf(true); private set

    // The service's notification can flip read-only while this screen is open.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> reload() }

    init {
        settings.addListener(prefsListener)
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
        directSave = settings.directSave
        receiveMode = settings.receiveMode
        approvalNotifications = settings.approvalNotifications
        port = settings.port
        hasPassword = settings.hasPassword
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
    fun revokeLink(token: String) = FileServerService.shareLinks.revoke(token)
    fun acceptFile(id: String) = FileServerService.fileApprovals.accept(id)
    fun rejectFile(id: String) = FileServerService.fileApprovals.reject(id)

    private fun changed() = FileServerService.notifySettingsChanged(getApplication())

    fun updateReadOnly(v: Boolean) { settings.readOnly = v; readOnly = v; changed() }
    fun updateRequireApproval(v: Boolean) { settings.requireApproval = v; requireApproval = v }
    fun updateKeepAwake(v: Boolean) { settings.keepAwake = v; keepAwake = v; changed() }
    fun updateAutoStart(v: Boolean) { settings.autoStart = v; autoStart = v }
    fun updateDirectSave(v: Boolean) { settings.directSave = v; directSave = v }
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
}
