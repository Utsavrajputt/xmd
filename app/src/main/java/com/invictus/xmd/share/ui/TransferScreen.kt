package com.invictus.xmd.share.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import com.invictus.xmd.share.server.FileApprovalManager
import com.invictus.xmd.share.server.ServerError
import com.invictus.xmd.share.server.ShareLinks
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
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val copiedText = stringResource(R.string.share_copied)

    val active = state !is ServerState.UserStopped && state !is ServerState.Error
    val urls = (state as? ServerState.Running)?.urls.orEmpty()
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
                    IconButton(onClick = { viewModel.showQr = !viewModel.showQr }, enabled = urls.isNotEmpty()) {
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
                onToggle = { if (active) viewModel.stop() else onStart() },
            )

            (state as? ServerState.Error)?.takeIf { it.kind == ServerError.STORAGE }?.let {
                HintCard(stringResource(R.string.share_storage_hint), stringResource(R.string.share_storage_button), onOpenStorageAccess)
            }
            if (state is ServerState.AwaitNetwork) {
                HintCard(stringResource(R.string.share_no_network), null, {})
            }

            pending.forEach { ip ->
                ApprovalCard(ip = ip, onAllow = { viewModel.allow(ip) }, onDeny = { viewModel.deny(ip) })
            }

            fileRequests.forEach { r ->
                FileRequestCard(r, onAccept = { viewModel.acceptFile(r.id) }, onReject = { viewModel.rejectFile(r.id) })
            }

            if (viewModel.showQr && urls.isNotEmpty()) QrCard(urls)

            if (active) {
                DevicesCard(approved.map { it.ip }, viewModel.requireApproval) { viewModel.revoke(it) }
                if (shareLinks.isNotEmpty()) ShareLinksCard(shareLinks) { viewModel.revokeLink(it) }
                if (!viewModel.notificationsGranted) {
                    HintCard(stringResource(R.string.share_notif_perm_hint), stringResource(R.string.share_notif_perm_button), onRequestNotifications)
                }
                if (!viewModel.batteryUnrestricted) {
                    HintCard(stringResource(R.string.share_battery_hint), stringResource(R.string.share_battery_button), onOpenBattery)
                }
            }

            Text(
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
                        is ServerState.Running -> R.string.share_status_running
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
private fun QrCard(urls: List<String>) {
    var index by remember(urls) { mutableIntStateOf(0) }
    val url = urls[index.coerceIn(0, urls.lastIndex)]
    val bitmap = remember(url) { qrBitmap(url) }
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        if (urls.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                urls.forEachIndexed { i, u ->
                    FilterChip(selected = i == index, onClick = { index = i }, label = { Text(u.removePrefix("http://")) })
                }
            }
        }
        if (bitmap != null) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.share_qr),
                    modifier = Modifier
                        .size(240.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White)
                        .padding(8.dp),
                )
            }
        }
        Text(
            text = stringResource(R.string.share_qr_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

@Composable
private fun DevicesCard(ips: List<String>, approvalOn: Boolean, onRevoke: (String) -> Unit) {
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.share_devices_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        if (ips.isEmpty()) {
            Text(
                text = stringResource(if (approvalOn) R.string.share_devices_empty else R.string.share_devices_open),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        ips.forEach { ip ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(ip, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { onRevoke(ip) }) { Text(stringResource(R.string.share_device_remove)) }
            }
        }
    }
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
