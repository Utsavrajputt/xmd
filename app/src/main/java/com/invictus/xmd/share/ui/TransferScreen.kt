package com.invictus.xmd.share.ui

import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.invictus.xmd.R
import com.invictus.xmd.share.NearbyPeer
import com.invictus.xmd.share.server.ApprovalManager
import com.invictus.xmd.share.server.FileApprovalManager
import com.invictus.xmd.share.server.ServerError
import com.invictus.xmd.share.server.ServerState
import com.invictus.xmd.share.server.ShareLinks
import com.invictus.xmd.share.server.TlsStatus
import com.invictus.xmd.share.server.TransferStats
import com.invictus.xmd.ui.components.XmdTopBar
import com.invictus.xmd.ui.icons.AppIcon
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons
import com.invictus.xmd.ui.settings.SettingsSectionCard
import com.invictus.xmd.ui.theme.XmdShapes
import com.invictus.xmd.ui.theme.wallpaperAwareBackgroundColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.material3.Icon as MaterialIcon

@Composable
internal fun TransferRoute(
    viewModel: TransferViewModel,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenStorageAccess: () -> Unit,
    onOpenBattery: () -> Unit,
) {
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = settingsOpen) { settingsOpen = false }
    if (settingsOpen) {
        TransferSettingsScreen(viewModel = viewModel, onBack = { settingsOpen = false })
    } else {
        TransferMainScreen(
            viewModel = viewModel,
            onBack = onBack,
            onOpenSettings = { settingsOpen = true },
            onStart = onStart,
            onRequestNotifications = onRequestNotifications,
            onOpenStorageAccess = onOpenStorageAccess,
            onOpenBattery = onOpenBattery,
        )
    }
}

@Composable
private fun TransferMainScreen(
    viewModel: TransferViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onStart: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenStorageAccess: () -> Unit,
    onOpenBattery: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val pending by viewModel.pending.collectAsState()
    val fileRequests by viewModel.fileRequests.collectAsState()
    val approved by viewModel.approved.collectAsState()
    val blocked by viewModel.blocked.collectAsState()
    val shareLinks by viewModel.shareLinks.collectAsState()
    val stats by viewModel.stats.collectAsState()
    val tls by viewModel.tlsStatus.collectAsState()
    val nearby by viewModel.nearby.collectAsState()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> viewModel.send(uris) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val copiedText = stringResource(R.string.share_copied)

    val active = state !is ServerState.UserStopped && state !is ServerState.Error
    val urls = (state as? ServerState.Running)?.urls.orEmpty()
    val localOnly = (state as? ServerState.Running)?.localOnly == true
    fun copy(text: String) {
        clipboard.setText(AnnotatedString(text))
        scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(copiedText) }
    }

    Scaffold(
        containerColor = wallpaperAwareBackgroundColor(),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            XmdTopBar(
                title = { Text(stringResource(R.string.share_transfer_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.ArrowBack, contentDescription = stringResource(R.string.share_back))
                    }
                },
                actions = {
                    IconButton(onClick = { if (active) viewModel.stop() else onStart() }) {
                        Icon(
                            imageVector = if (active) Icons.Stop else Icons.Play,
                            contentDescription = stringResource(if (active) R.string.share_btn_stop else R.string.share_btn_start),
                        )
                    }
                    IconButton(onClick = { viewModel.showQr = !viewModel.showQr }, enabled = urls.isNotEmpty() && !localOnly) {
                        MaterialIcon(
                            painter = painterResource(R.drawable.ic_qr_scan),
                            contentDescription = stringResource(R.string.share_qr),
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Settings, contentDescription = stringResource(R.string.share_settings))
                    }
                },
            )
        },
        floatingActionButton = {
            // Lifted so it stays clear of the gesture bar and easy to reach.
            FloatingActionButton(
                onClick = { if (!viewModel.sending) picker.launch("*/*") },
                // end = 12.dp on top of the default 16.dp gives the same 28.dp side margin as the Replay button
                modifier = Modifier.padding(end = 12.dp, bottom = 32.dp),
            ) {
                if (viewModel.sending) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.CloudUpload, contentDescription = stringResource(R.string.share_fab_send))
                }
            }
        },
    ) { padding ->
        if (viewModel.showQr && urls.isNotEmpty() && !localOnly) {
            QrDialog(urls, onCopy = ::copy, onShare = { shareText(context, it) }, onDismiss = { viewModel.showQr = false })
        }
        viewModel.sendResult?.let { r ->
            SendResultDialog(r, onCopy = ::copy, onShare = { shareText(context, it) }, onDismiss = { viewModel.sendResult = null })
        }
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 128.dp), // room so the lifted button never covers the last card
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HeroCard(
                state = state,
                urls = urls,
                folders = viewModel.folders.filter { it.enabled }.map { it.folder.label },
                readOnly = viewModel.readOnly,
                requireApproval = viewModel.requireApproval,
                hasPassword = viewModel.hasPassword,
                onCopy = ::copy,
                onShare = { shareText(context, it) },
                onOpenFolders = onOpenSettings,
            )

            (state as? ServerState.Error)?.takeIf { it.kind == ServerError.STORAGE }?.let {
                HintCard(stringResource(R.string.share_storage_hint), stringResource(R.string.share_storage_button), onOpenStorageAccess)
            }
            if (state is ServerState.AwaitNetwork) {
                HintCard(stringResource(R.string.share_no_network), null, {})
            }
            if (localOnly) {
                HintCard(
                    stringResource(R.string.share_local_hint),
                    stringResource(R.string.share_local_open),
                ) {
                    val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(urls.first()))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                }
            }

            pending.forEach { ip ->
                ApprovalCard(
                    ip = ip,
                    onAllow = { viewModel.allow(ip) },
                    onDeny = { viewModel.deny(ip) },
                    onBlock = { viewModel.block(ip) },
                )
            }
            fileRequests.forEach { r ->
                FileRequestCard(r, onAccept = { viewModel.acceptFile(r.id) }, onReject = { viewModel.rejectFile(r.id) })
            }

            // Only while something is actually moving, like the Downloads screen.
            if (stats.active.isNotEmpty()) ActiveTransfers(stats)

            if (active) {
                DevicesSection(
                    seen = stats.devices,
                    approved = approved,
                    blocked = blocked,
                    approvalOn = viewModel.requireApproval,
                    onRevoke = viewModel::revoke,
                    onBlock = viewModel::block,
                    onUnblock = viewModel::unblock,
                )
            }

            if (nearby.isNotEmpty()) {
                NearbyCard(nearby) { peer ->
                    val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(peer.url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                }
            }

            if (active && shareLinks.isNotEmpty()) ShareLinksCard(shareLinks) { viewModel.revokeLink(it) }

            if (stats.history.isNotEmpty()) {
                HistorySection(stats.history, onCopy = ::copy, onClear = { viewModel.clearHistory() })
            }

            if (active && !viewModel.notificationsGranted) {
                HintCard(stringResource(R.string.share_notif_perm_hint), stringResource(R.string.share_notif_perm_button), onRequestNotifications)
            }
            if (active && !viewModel.batteryUnrestricted) {
                HintCard(stringResource(R.string.share_battery_hint), stringResource(R.string.share_battery_button), onOpenBattery)
            }

            if (active && tls != TlsStatus.OFF) {
                Text(
                    text = stringResource(if (tls == TlsStatus.ON) R.string.share_https_note else R.string.share_https_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            if (tls != TlsStatus.ON) Text(
                text = stringResource(R.string.share_plain_http_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Spacer(Modifier.height(72.dp)) // room for the upload button
        }
    }
}

/** Card surface shared by the list items below, matching the Downloads screen. */
@Composable
private fun ItemSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = XmdShapes.L,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        content = content,
    )
}

@Composable
private fun SectionLabel(text: String, trailing: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp)) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

@Composable
private fun IconBadge(icon: AppIcon, container: Color, content: Color, size: Int = 44) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(size.dp).clip(CircleShape).background(container),
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size((size * 0.5f).dp))
    }
}

@Composable
private fun HeroCard(
    state: ServerState,
    urls: List<String>,
    folders: List<String>,
    readOnly: Boolean,
    requireApproval: Boolean,
    hasPassword: Boolean,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onOpenFolders: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val (icon, container, content) = when (state) {
        is ServerState.Running -> Triple(Icons.Wifi, colors.primaryContainer, colors.onPrimaryContainer)
        is ServerState.Starting, is ServerState.AwaitNetwork -> Triple(Icons.Timer, colors.tertiaryContainer, colors.onTertiaryContainer)
        is ServerState.Error -> Triple(Icons.Info, colors.errorContainer, colors.onErrorContainer)
        is ServerState.UserStopped -> Triple(Icons.Pause, colors.surfaceContainerHighest, colors.onSurfaceVariant)
    }
    ItemSurface {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(icon, container, content, size = 48)
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            when (state) {
                                is ServerState.Starting -> R.string.share_status_starting
                                is ServerState.Running -> if (state.localOnly) R.string.share_status_local else R.string.share_status_running
                                is ServerState.AwaitNetwork -> R.string.share_status_waiting
                                is ServerState.UserStopped -> R.string.share_stopped_title
                                is ServerState.Error -> R.string.share_status_error
                            },
                        ),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (state is ServerState.UserStopped) {
                            stringResource(R.string.share_stopped_hint)
                        } else {
                            stringResource(
                                R.string.share_mode_line,
                                stringResource(if (readOnly) R.string.share_mode_readonly else R.string.share_mode_uploads),
                                stringResource(if (requireApproval) R.string.share_mode_approval_on else R.string.share_mode_approval_off),
                                stringResource(if (hasPassword) R.string.share_mode_password_on else R.string.share_mode_password_off),
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            (state as? ServerState.Error)?.let {
                Text(
                    text = when (it.kind) {
                        ServerError.PORT_BUSY -> stringResource(R.string.share_err_port_busy, it.port)
                        ServerError.STORAGE -> stringResource(R.string.share_err_storage)
                        ServerError.OTHER -> stringResource(R.string.share_err_generic)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }

            urls.forEach { url ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .clip(XmdShapes.S)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .padding(start = 14.dp),
                ) {
                    Text(
                        text = url,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onCopy(url) }) {
                        Icon(Icons.Copy, contentDescription = stringResource(R.string.share_copy))
                    }
                    IconButton(onClick = { onShare(url) }) {
                        Icon(Icons.Share, contentDescription = stringResource(R.string.share_share_link))
                    }
                }
            }

            if (folders.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).horizontalScroll(rememberScrollState()),
                ) {
                    folders.forEach { name ->
                        AssistChip(
                            onClick = onOpenFolders,
                            label = { Text(name) },
                            leadingIcon = { Icon(Icons.Folder, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveTransfers(stats: TransferStats.Snapshot) {
    val context = LocalContext.current
    fun size(b: Long) = Formatter.formatShortFileSize(context, b)
    SectionLabel(stringResource(R.string.share_transferring_title))
    ItemSurface {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(modifier = Modifier.fillMaxWidth()) {
                SpeedBox(
                    label = stringResource(R.string.share_live_sending),
                    value = stringResource(R.string.share_speed_fmt, size(stats.downBps)),
                    modifier = Modifier.weight(1f),
                )
                SpeedBox(
                    label = stringResource(R.string.share_live_receiving),
                    value = stringResource(R.string.share_speed_fmt, size(stats.upBps)),
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = stringResource(R.string.share_live_totals, size(stats.totalSent), size(stats.totalReceived)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
            stats.active.forEach { a ->
                val who = stats.devices.firstOrNull { it.ip == a.ip }?.label?.takeIf { it != TransferStats.UNKNOWN } ?: a.ip
                Column(modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBadge(
                            icon = when (a.direction) {
                                TransferStats.Direction.SENT -> Icons.ArrowUp
                                TransferStats.Direction.RECEIVED -> Icons.ArrowDown
                                TransferStats.Direction.ADDED -> Icons.Add
                            },
                            container = MaterialTheme.colorScheme.secondaryContainer,
                            content = MaterialTheme.colorScheme.onSecondaryContainer,
                            size = 40,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = when (a.direction) {
                                    TransferStats.Direction.SENT -> stringResource(R.string.share_active_to, who)
                                    TransferStats.Direction.RECEIVED -> stringResource(R.string.share_active_from, who)
                                    TransferStats.Direction.ADDED -> stringResource(R.string.share_dir_added)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (a.total > 0) {
                            Text(
                                text = "${(a.done * 100 / a.total).coerceIn(0, 100)}%",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    if (a.total > 0) {
                        LinearProgressIndicator(
                            progress = { (a.done.toFloat() / a.total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape))
                    }
                    Text(
                        text = if (a.total > 0) "${size(a.done)} / ${size(a.total)}" else size(a.done),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeedBox(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private data class DeviceRow(
    val ip: String,
    val label: String,
    val lastSeenMs: Long,
    val sent: Long,
    val received: Long,
    val expiresAt: Long?,
    val blocked: Boolean,
    val local: Boolean,
)

private fun isLocalIp(ip: String) = ip == "127.0.0.1" || ip == "::1" || ip == "0:0:0:0:0:0:0:1"

private fun deviceIcon(label: String, local: Boolean): AppIcon = when {
    local -> Icons.Android
    label.contains("Android") || label.contains("iPhone") || label.contains("iPad") -> Icons.Android
    label.contains("Windows") || label.contains("Mac") || label.contains("Linux") || label.contains("ChromeOS") -> Icons.Desktop
    else -> Icons.Globe
}

@Composable
private fun DevicesSection(
    seen: List<TransferStats.Device>,
    approved: List<ApprovalManager.Approved>,
    blocked: List<String>,
    approvalOn: Boolean,
    onRevoke: (String) -> Unit,
    onBlock: (String) -> Unit,
    onUnblock: (String) -> Unit,
) {
    // Minutes-left text must keep moving even when nothing else on screen changes.
    val now by produceState(System.currentTimeMillis()) {
        while (true) { delay(15_000); value = System.currentTimeMillis() }
    }
    val rows = remember(seen, approved, blocked) {
        val expiry = approved.associate { it.ip to it.expiresAt }
        val known = seen.map { it.ip }.toSet()
        val all = seen.map { DeviceRow(it.ip, it.label, it.lastSeenMs, it.bytesSent, it.bytesReceived, expiry[it.ip], it.ip in blocked, isLocalIp(it.ip)) } +
            // Approved or blocked but silent so far: still listed so they can be revoked / unblocked.
            (approved.map { it.ip } + blocked).distinct().filter { it !in known }
                .map { DeviceRow(it, TransferStats.UNKNOWN, 0L, 0L, 0L, expiry[it], it in blocked, isLocalIp(it)) }
        all.sortedWith(compareBy({ it.blocked }, { it.local }, { -it.lastSeenMs }))
    }
    SectionLabel(
        text = stringResource(R.string.share_devices_title),
        trailing = {
            if (rows.isNotEmpty()) {
                Text(
                    text = rows.size.toString(),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        },
    )
    if (rows.isEmpty()) {
        ItemSurface {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(16.dp)) {
                IconBadge(Icons.Wifi, MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(14.dp))
                Text(
                    text = stringResource(if (approvalOn) R.string.share_devices_empty else R.string.share_devices_open),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
    rows.forEach { d ->
        DeviceCard(d, now, approvalOn, onRevoke, onBlock, onUnblock)
    }
}

@Composable
private fun DeviceCard(
    d: DeviceRow,
    now: Long,
    approvalOn: Boolean,
    onRevoke: (String) -> Unit,
    onBlock: (String) -> Unit,
    onUnblock: (String) -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val minutesLeft = d.expiresAt?.let { ((it - now + 59_999) / 60_000).coerceAtLeast(1) }
    val status = when {
        d.local -> null
        d.blocked -> stringResource(R.string.share_dev_status_blocked)
        minutesLeft != null -> stringResource(R.string.share_dev_status_allowed, minutesLeft.toInt())
        !approvalOn -> stringResource(R.string.share_dev_status_open)
        else -> stringResource(R.string.share_dev_status_expired)
    }
    ItemSurface {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(
                    icon = deviceIcon(d.label, d.local),
                    container = if (d.blocked) colors.errorContainer else colors.secondaryContainer,
                    content = if (d.blocked) colors.onErrorContainer else colors.onSecondaryContainer,
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (d.local) stringResource(R.string.share_device_this_phone) else d.label,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = listOfNotNull(d.ip, status).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (d.blocked) colors.error else colors.onSurfaceVariant,
                    )
                }
            }
            if (d.lastSeenMs > 0) {
                val seenAgo = DateUtils.getRelativeTimeSpanString(d.lastSeenMs, now, DateUtils.MINUTE_IN_MILLIS)
                Text(
                    text = stringResource(R.string.share_device_seen, seenAgo) + " · " + stringResource(
                        R.string.share_device_traffic,
                        Formatter.formatShortFileSize(context, d.sent),
                        Formatter.formatShortFileSize(context, d.received),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            if (!d.local) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                ) {
                    if (d.blocked) {
                        FilledTonalButton(onClick = { onUnblock(d.ip) }) { Text(stringResource(R.string.share_device_unblock)) }
                    } else {
                        if (d.expiresAt != null) {
                            OutlinedButton(onClick = { onRevoke(d.ip) }) { Text(stringResource(R.string.share_device_remove)) }
                        }
                        TextButton(onClick = { onBlock(d.ip) }) {
                            Text(stringResource(R.string.share_device_block), color = colors.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NearbyCard(peers: List<NearbyPeer>, onOpen: (NearbyPeer) -> Unit) {
    SectionLabel(stringResource(R.string.share_nearby_title))
    peers.forEach { p ->
        ItemSurface(modifier = Modifier.clickable { onOpen(p) }) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(16.dp)) {
                IconBadge(Icons.Android, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(text = p.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "${p.host}:${p.port}" + if (p.https) "  \u00b7  HTTPS" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(Icons.OpenInNew, contentDescription = stringResource(R.string.share_local_open))
            }
        }
    }
    Text(
        text = stringResource(R.string.share_nearby_sub),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp),
    )
}

@Composable
private fun HintCard(text: String, button: String?, onClick: () -> Unit) {
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Text(text = text, style = MaterialTheme.typography.bodyMedium)
        if (button != null) {
            FilledTonalButton(onClick = onClick, modifier = Modifier.padding(top = 10.dp)) { Text(button) }
        }
    }
}

@Composable
private fun ApprovalCard(ip: String, onAllow: () -> Unit, onDeny: () -> Unit, onBlock: () -> Unit) {
    ItemSurface {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Shield, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                Spacer(Modifier.width(14.dp))
                Text(
                    text = stringResource(R.string.share_approval_text, ip),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                Button(onClick = onAllow) { Text(stringResource(R.string.share_approval_allow)) }
                OutlinedButton(onClick = onDeny) { Text(stringResource(R.string.share_approval_deny)) }
                TextButton(onClick = onBlock) {
                    Text(stringResource(R.string.share_device_block), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun FileRequestCard(request: FileApprovalManager.Request, onAccept: () -> Unit, onReject: () -> Unit) {
    val context = LocalContext.current
    val text = if (request.size > 0) {
        stringResource(
            R.string.share_file_request_text,
            request.name,
            android.text.format.Formatter.formatShortFileSize(context, request.size),
            request.ip,
        )
    } else {
        stringResource(R.string.share_file_request_text_nosize, request.name, request.ip)
    }
    ItemSurface {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.ArrowDown, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                Spacer(Modifier.width(14.dp))
                Text(text = text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                Button(onClick = onAccept) { Text(stringResource(R.string.share_file_accept)) }
                OutlinedButton(onClick = onReject) { Text(stringResource(R.string.share_file_reject)) }
            }
        }
    }
}

@Composable
private fun HistorySection(history: List<TransferStats.Entry>, onCopy: (String) -> Unit, onClear: () -> Unit) {
    val context = LocalContext.current
    SectionLabel(
        text = stringResource(R.string.share_history_title),
        trailing = { TextButton(onClick = onClear) { Text(stringResource(R.string.share_history_clear)) } },
    )
    ItemSurface {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            history.take(20).forEach { e ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    IconBadge(
                        icon = when (e.direction) {
                            TransferStats.Direction.SENT -> Icons.ArrowUp
                            TransferStats.Direction.RECEIVED -> Icons.ArrowDown
                            TransferStats.Direction.ADDED -> Icons.Add
                        },
                        container = if (e.ok) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
                        content = if (e.ok) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                        size = 36,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(e.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = listOf(
                                dirLabel(e.direction),
                                Formatter.formatShortFileSize(context, e.bytes),
                                DateUtils.getRelativeTimeSpanString(e.atMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
                            ).joinToString(" · ") + if (!e.ok) " ✗" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (e.ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                    }
                    e.link?.let { link -> TextButton(onClick = { onCopy(link) }) { Text(stringResource(R.string.share_copy_link)) } }
                }
            }
        }
    }
}

@Composable
private fun dirLabel(d: TransferStats.Direction) = stringResource(
    when (d) {
        TransferStats.Direction.SENT -> R.string.share_dir_sent
        TransferStats.Direction.RECEIVED -> R.string.share_dir_received
        TransferStats.Direction.ADDED -> R.string.share_dir_added
    },
)

@Composable
private fun QrDialog(urls: List<String>, onCopy: (String) -> Unit, onShare: (String) -> Unit, onDismiss: () -> Unit) {
    var index by remember(urls) { mutableIntStateOf(0) }
    val url = urls[index.coerceIn(0, urls.lastIndex)]
    val bitmap = remember(url) { qrBitmap(url, 800) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_qr_dialog_title)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                if (urls.size > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                        urls.forEachIndexed { i, u ->
                            FilterChip(selected = i == index, onClick = { index = i }, label = { Text(u.substringAfter("://")) })
                        }
                    }
                }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.share_qr),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(8.dp),
                    )
                }
                Text(
                    text = url,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 12.dp),
                )
                Text(
                    text = stringResource(R.string.share_qr_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                    FilledTonalButton(onClick = { onCopy(url) }) { Text(stringResource(R.string.share_copy_link)) }
                    FilledTonalButton(onClick = { onShare(url) }) { Text(stringResource(R.string.share_share_link)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.share_close)) } },
    )
}

@Composable
private fun SendResultDialog(
    result: TransferViewModel.SendResult,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_send_done_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val noLink = result.items.count { it.second == null }
                if (noLink > 0) Text(stringResource(R.string.share_send_done_nolink, noLink), style = MaterialTheme.typography.bodyMedium)
                result.items.forEach { (name, link) ->
                    if (link != null) {
                        Column {
                            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { onCopy(link) }) { Text(stringResource(R.string.share_copy_link)) }
                                TextButton(onClick = { onShare(link) }) { Text(stringResource(R.string.share_share_link)) }
                            }
                        }
                    }
                }
                if (result.failed > 0) {
                    Text(
                        stringResource(R.string.share_send_failed, result.failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.share_close)) } },
    )
}

private fun shareText(context: android.content.Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    runCatching { context.startActivity(Intent.createChooser(send, null)) }
}

@Composable
private fun ShareLinksCard(links: List<ShareLinks.Link>, onRevoke: (String) -> Unit) {
    val fmt = remember { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT) }
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.share_links_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        links.forEach { link ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(link.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                    Text(
                        text = stringResource(R.string.share_link_expires, fmt.format(java.util.Date(link.expiresAt))),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { onRevoke(link.token) }) { Text(stringResource(R.string.share_link_revoke)) }
            }
        }
    }
}
