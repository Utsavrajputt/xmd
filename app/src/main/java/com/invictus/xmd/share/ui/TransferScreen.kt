package com.invictus.xmd.share.ui

import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.unit.dp
import com.invictus.xmd.R
import com.invictus.xmd.share.NearbyPeer
import com.invictus.xmd.share.server.TlsStatus
import com.invictus.xmd.share.server.FileApprovalManager
import com.invictus.xmd.share.server.ServerError
import com.invictus.xmd.share.server.ShareLinks
import com.invictus.xmd.share.server.TransferStats
import com.invictus.xmd.share.server.ServerState
import com.invictus.xmd.ui.components.XmdTopBar
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons
import com.invictus.xmd.ui.settings.SettingsSectionCard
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
    val shareLinks by viewModel.shareLinks.collectAsState()
    val stats by viewModel.stats.collectAsState()
    val tls by viewModel.tlsStatus.collectAsState()
    val nearby by viewModel.nearby.collectAsState()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> viewModel.send(uris) }
    var folderDialog by rememberSaveable { mutableStateOf(false) }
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
        containerColor = MaterialTheme.colorScheme.background,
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
    ) { padding ->
        if (viewModel.showQr && urls.isNotEmpty() && !localOnly) {
            QrDialog(urls, onCopy = ::copy, onShare = { shareText(context, it) }, onDismiss = { viewModel.showQr = false })
        }
        if (folderDialog) {
            FolderDialog(
                current = viewModel.sharedSubfolder,
                options = remember(folderDialog) { viewModel.subfolders() },
                onSelect = { viewModel.setSharedSubfolder(it); folderDialog = false },
                onDismiss = { folderDialog = false },
            )
        }
        viewModel.sendResult?.let { r ->
            SendResultDialog(r, onCopy = ::copy, onShare = { shareText(context, it) }, onDismiss = { viewModel.sendResult = null })
        }
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusCard(
                state = state,
                urls = urls,
                active = active,
                readOnly = viewModel.readOnly,
                requireApproval = viewModel.requireApproval,
                hasPassword = viewModel.hasPassword,
                onCopy = ::copy,
                onShare = { shareText(context, it) },
                onToggle = { if (active) viewModel.stop() else onStart() },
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
                ApprovalCard(ip = ip, onAllow = { viewModel.allow(ip) }, onDeny = { viewModel.deny(ip) })
            }

            fileRequests.forEach { r ->
                FileRequestCard(r, onAccept = { viewModel.acceptFile(r.id) }, onReject = { viewModel.rejectFile(r.id) })
            }

            if (nearby.isNotEmpty() || (state is ServerState.Running && !localOnly)) {
                NearbyCard(nearby) { peer ->
                    val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(peer.url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                }
            }

            if (active) LiveCard(stats)

            SendCard(sending = viewModel.sending, onPick = { picker.launch("*/*") })
            FolderCard(label = viewModel.folderLabel(), onChange = { folderDialog = true })

            if (active) {
                DevicesCard(stats.devices, approved.map { it.ip }.toSet(), viewModel.requireApproval) { viewModel.revoke(it) }
                if (shareLinks.isNotEmpty()) ShareLinksCard(shareLinks) { viewModel.revokeLink(it) }
                if (!viewModel.notificationsGranted) {
                    HintCard(stringResource(R.string.share_notif_perm_hint), stringResource(R.string.share_notif_perm_button), onRequestNotifications)
                }
                if (!viewModel.batteryUnrestricted) {
                    HintCard(stringResource(R.string.share_battery_hint), stringResource(R.string.share_battery_button), onOpenBattery)
                }
            }

            HistoryCard(stats.history, onCopy = ::copy, onClear = { viewModel.clearHistory() })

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
        }
    }
}

@Composable
private fun StatusCard(
    state: ServerState,
    urls: List<String>,
    active: Boolean,
    readOnly: Boolean,
    requireApproval: Boolean,
    hasPassword: Boolean,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onToggle: () -> Unit,
) {
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val dot = when (state) {
                is ServerState.Running -> MaterialTheme.colorScheme.primary
                is ServerState.Starting, is ServerState.AwaitNetwork -> MaterialTheme.colorScheme.tertiary
                is ServerState.Error -> MaterialTheme.colorScheme.error
                is ServerState.UserStopped -> MaterialTheme.colorScheme.outline
            }
            Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(
                    when (state) {
                        is ServerState.Starting -> R.string.share_status_starting
                        is ServerState.Running -> if (state.localOnly) R.string.share_status_local else R.string.share_status_running
                        is ServerState.AwaitNetwork -> R.string.share_status_waiting
                        is ServerState.UserStopped -> R.string.share_status_stopped
                        is ServerState.Error -> R.string.share_status_error
                    },
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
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
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        urls.forEach { url ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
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

        Text(
            text = stringResource(
                R.string.share_mode_line,
                stringResource(if (readOnly) R.string.share_mode_readonly else R.string.share_mode_uploads),
                stringResource(if (requireApproval) R.string.share_mode_approval_on else R.string.share_mode_approval_off),
                stringResource(if (hasPassword) R.string.share_mode_password_on else R.string.share_mode_password_off),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 10.dp),
        )

        if (active) {
            OutlinedButton(onClick = onToggle, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text(stringResource(R.string.share_btn_stop))
            }
        } else {
            Button(onClick = onToggle, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text(stringResource(R.string.share_btn_start))
            }
        }
    }
}

@Composable
private fun NearbyCard(peers: List<NearbyPeer>, onOpen: (NearbyPeer) -> Unit) {
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.share_nearby_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = stringResource(if (peers.isEmpty()) R.string.share_nearby_empty else R.string.share_nearby_sub),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        peers.forEach { p ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { onOpen(p) }.padding(top = 12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(text = p.name, style = MaterialTheme.typography.bodyLarge)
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
private fun ApprovalCard(ip: String, onAllow: () -> Unit, onDeny: () -> Unit) {
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.share_approval_text, ip),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
            Button(onClick = onAllow) { Text(stringResource(R.string.share_approval_allow)) }
            OutlinedButton(onClick = onDeny) { Text(stringResource(R.string.share_approval_deny)) }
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
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Text(text = text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
            Button(onClick = onAccept) { Text(stringResource(R.string.share_file_accept)) }
            OutlinedButton(onClick = onReject) { Text(stringResource(R.string.share_file_reject)) }
        }
    }
}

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
private fun LiveCard(stats: TransferStats.Snapshot) {
    val context = LocalContext.current
    fun size(b: Long) = Formatter.formatShortFileSize(context, b)
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.share_live_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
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
        if (stats.active.isEmpty()) {
            Text(
                text = stringResource(R.string.share_live_idle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        stats.active.forEach { a ->
            Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(dirArrow(a.direction), style = MaterialTheme.typography.titleSmall, modifier = Modifier.width(22.dp))
                    Text(a.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = Modifier.weight(1f))
                    Text(
                        text = if (a.total > 0) "${size(a.done)} / ${size(a.total)}" else size(a.done),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (a.total > 0) {
                    LinearProgressIndicator(
                        progress = { (a.done.toFloat() / a.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun SpeedBox(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

private fun dirArrow(d: TransferStats.Direction) = when (d) {
    TransferStats.Direction.SENT -> "↓"
    TransferStats.Direction.RECEIVED -> "↑"
    TransferStats.Direction.ADDED -> "+"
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
private fun SendCard(sending: Boolean, onPick: () -> Unit) {
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.share_send_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = stringResource(R.string.share_send_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        FilledTonalButton(onClick = onPick, enabled = !sending, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
            Text(stringResource(if (sending) R.string.share_sending else R.string.share_send_button))
        }
    }
}

@Composable
private fun FolderCard(label: String, onChange: () -> Unit) {
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.share_folder_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            }
            TextButton(onClick = onChange) { Text(stringResource(R.string.share_folder_change)) }
        }
    }
}

@Composable
private fun FolderDialog(current: String, options: List<String>, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_folder_dialog_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                (listOf("") + options).forEach { name ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { onSelect(name) },
                    ) {
                        RadioButton(selected = current == name, onClick = { onSelect(name) })
                        Text(
                            text = if (name.isEmpty()) stringResource(R.string.share_folder_root) else name,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.share_folder_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.share_cancel)) } },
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

@Composable
private fun DevicesCard(
    seen: List<TransferStats.Device>,
    approved: Set<String>,
    approvalOn: Boolean,
    onRevoke: (String) -> Unit,
) {
    val context = LocalContext.current
    // Devices that were approved but haven't made a request yet still show, so they can be removed.
    val rows = seen + approved.filter { ip -> seen.none { it.ip == ip } }
        .map { TransferStats.Device(it, TransferStats.UNKNOWN, 0L, 0L, 0L) }
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.share_devices_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        if (rows.isEmpty()) {
            Text(
                text = stringResource(if (approvalOn) R.string.share_devices_empty else R.string.share_devices_open),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        rows.forEach { d ->
            val local = d.ip == "127.0.0.1" || d.ip == "::1" || d.ip == "0:0:0:0:0:0:0:1"
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (local) stringResource(R.string.share_device_this_phone) else d.label,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(d.ip, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (d.lastSeenMs > 0) {
                        val seenAgo = DateUtils.getRelativeTimeSpanString(d.lastSeenMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                        Text(
                            text = stringResource(R.string.share_device_seen, seenAgo) + " · " + stringResource(
                                R.string.share_device_traffic,
                                Formatter.formatShortFileSize(context, d.bytesSent),
                                Formatter.formatShortFileSize(context, d.bytesReceived),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (d.ip in approved) {
                    TextButton(onClick = { onRevoke(d.ip) }) { Text(stringResource(R.string.share_device_remove)) }
                }
            }
        }
    }
}

@Composable
private fun HistoryCard(history: List<TransferStats.Entry>, onCopy: (String) -> Unit, onClear: () -> Unit) {
    val context = LocalContext.current
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.share_history_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (history.isNotEmpty()) TextButton(onClick = onClear) { Text(stringResource(R.string.share_history_clear)) }
        }
        if (history.isEmpty()) {
            Text(
                text = stringResource(R.string.share_history_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        history.take(20).forEach { e ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(dirArrow(e.direction), style = MaterialTheme.typography.titleSmall, modifier = Modifier.width(22.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(e.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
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
