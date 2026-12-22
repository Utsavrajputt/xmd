package com.invictus.xmd.share.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import com.invictus.xmd.share.receive.ReceiveMode
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.invictus.xmd.R
import com.invictus.xmd.ui.components.XmdTopBar
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons
import com.invictus.xmd.ui.settings.ClickableSettingRow
import com.invictus.xmd.ui.settings.SettingsDivider
import com.invictus.xmd.ui.settings.SettingsSectionCard
import com.invictus.xmd.ui.settings.SettingsSectionHeader
import com.invictus.xmd.ui.settings.SwitchSettingRow
import com.invictus.xmd.ui.theme.wallpaperAwareBackgroundColor

@Composable
internal fun TransferSettingsScreen(viewModel: TransferViewModel, onBack: () -> Unit) {
    var dialog by remember { mutableStateOf<SettingsDialog?>(null) }
    val context = LocalContext.current
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val message = when (viewModel.addCustomFolder(uri)) {
                TransferViewModel.AddFolderResult.ADDED -> R.string.share_folder_added
                TransferViewModel.AddFolderResult.DUPLICATE -> R.string.share_folder_duplicate
                TransferViewModel.AddFolderResult.UNSUPPORTED -> R.string.share_folder_unsupported
                TransferViewModel.AddFolderResult.NO_ACCESS -> R.string.share_folder_no_access
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    Scaffold(
        containerColor = wallpaperAwareBackgroundColor(),
        topBar = {
            XmdTopBar(
                title = { Text(stringResource(R.string.share_settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.ArrowBack, contentDescription = stringResource(R.string.share_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SettingsSectionHeader(stringResource(R.string.share_section_folders))
            SettingsSectionCard {
                viewModel.folders.forEachIndexed { i, row ->
                    if (i > 0) SettingsDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SwitchSettingRow(
                            title = row.folder.label,
                            icon = when (row.folder.id) {
                                "downloads" -> Icons.Download
                                "movies" -> Icons.Video
                                "music" -> Icons.Music
                                else -> Icons.Folder
                            },
                            subtitle = row.folder.dir.absolutePath,
                            checked = row.enabled,
                            onCheckedChange = { on ->
                                if (!viewModel.setFolderEnabled(row.folder.id, on)) {
                                    Toast.makeText(context, R.string.share_folder_last, Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        if (!row.folder.builtIn) {
                            IconButton(onClick = { viewModel.removeCustomFolder(row.folder.id) }) {
                                Icon(Icons.Delete, contentDescription = stringResource(R.string.share_folder_remove))
                            }
                        }
                    }
                }
                SettingsDivider()
                ClickableSettingRow(
                    title = stringResource(R.string.share_set_folder_add_title),
                    icon = Icons.Add,
                    subtitle = stringResource(R.string.share_set_folder_add_sub),
                    onClick = { folderPicker.launch(null) },
                )
            }
            Text(
                text = stringResource(R.string.share_folders_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )

            SettingsSectionHeader(stringResource(R.string.share_section_security))
            SettingsSectionCard {
                SwitchSettingRow(
                    title = stringResource(R.string.share_set_readonly_title),
                    icon = Icons.Block,
                    subtitle = stringResource(R.string.share_set_readonly_sub),
                    checked = viewModel.readOnly,
                    onCheckedChange = viewModel::updateReadOnly,
                )
                SettingsDivider()
                SwitchSettingRow(
                    title = stringResource(R.string.share_set_approval_title),
                    icon = Icons.Shield,
                    subtitle = stringResource(R.string.share_set_approval_sub),
                    checked = viewModel.requireApproval,
                    onCheckedChange = viewModel::updateRequireApproval,
                )
                SettingsDivider()
                ClickableSettingRow(
                    title = stringResource(R.string.share_set_password_title),
                    icon = Icons.Lock,
                    subtitle = stringResource(if (viewModel.hasPassword) R.string.share_set_password_on else R.string.share_set_password_off),
                    onClick = { dialog = SettingsDialog.Password },
                )
            }

            SettingsSectionHeader(stringResource(R.string.share_section_receiving))
            SettingsSectionCard {
                SwitchSettingRow(
                    title = stringResource(R.string.share_set_direct_title),
                    icon = Icons.Download,
                    subtitle = stringResource(R.string.share_set_direct_sub),
                    checked = viewModel.directSave,
                    onCheckedChange = viewModel::updateDirectSave,
                )
                SettingsDivider()
                ClickableSettingRow(
                    title = stringResource(R.string.share_set_location_title),
                    icon = Icons.Folder,
                    subtitle = stringResource(
                        if (viewModel.receiveMode == ReceiveMode.FOLDER) R.string.share_location_folder else R.string.share_location_categories,
                    ),
                    onClick = { dialog = SettingsDialog.Location },
                )
            }

            SettingsSectionHeader(stringResource(R.string.share_section_server))
            SettingsSectionCard {
                ClickableSettingRow(
                    title = stringResource(R.string.share_set_port_title),
                    icon = Icons.Dns,
                    subtitle = stringResource(R.string.share_set_port_sub, viewModel.port),
                    onClick = { dialog = SettingsDialog.Port },
                )
                SettingsDivider()
                SwitchSettingRow(
                    title = stringResource(R.string.share_set_keepawake_title),
                    icon = Icons.FlashOn,
                    subtitle = stringResource(R.string.share_set_keepawake_sub),
                    checked = viewModel.keepAwake,
                    onCheckedChange = viewModel::updateKeepAwake,
                )
                SettingsDivider()
                SwitchSettingRow(
                    title = stringResource(R.string.share_set_autostart_title),
                    icon = Icons.Play,
                    subtitle = stringResource(R.string.share_set_autostart_sub),
                    checked = viewModel.autoStart,
                    onCheckedChange = viewModel::updateAutoStart,
                )
                SettingsDivider()
                SwitchSettingRow(
                    title = stringResource(R.string.share_set_local_title),
                    icon = Icons.Home,
                    subtitle = stringResource(R.string.share_set_local_sub),
                    checked = viewModel.allowLocalOnly,
                    onCheckedChange = viewModel::updateAllowLocalOnly,
                )
                SettingsDivider()
                SwitchSettingRow(
                    title = stringResource(R.string.share_set_https_title),
                    icon = Icons.Lock,
                    subtitle = stringResource(R.string.share_set_https_sub),
                    // Off and locked: Transfer's server can't do HTTPS yet (see FileServerService.HTTPS_SUPPORTED).
                    checked = false,
                    enabled = false,
                    onCheckedChange = viewModel::updateUseHttps,
                )
                SettingsDivider()
                SwitchSettingRow(
                    title = stringResource(R.string.share_set_discover_title),
                    icon = Icons.Wifi,
                    subtitle = stringResource(R.string.share_set_discover_sub),
                    checked = viewModel.discoverable,
                    onCheckedChange = viewModel::updateDiscoverable,
                )
                SettingsDivider()
                SwitchSettingRow(
                    title = stringResource(R.string.share_set_apps_title),
                    icon = Icons.Android,
                    subtitle = stringResource(R.string.share_set_apps_sub),
                    checked = viewModel.shareApps,
                    onCheckedChange = viewModel::updateShareApps,
                )
                SettingsDivider()
                SwitchSettingRow(
                    title = stringResource(R.string.share_set_notif_title),
                    icon = Icons.Notifications,
                    subtitle = stringResource(R.string.share_set_notif_sub),
                    checked = viewModel.approvalNotifications,
                    onCheckedChange = viewModel::updateApprovalNotifications,
                )
            }

            SettingsSectionHeader(stringResource(R.string.share_section_about))
            SettingsSectionCard {
                ClickableSettingRow(
                    title = stringResource(R.string.share_set_licenses_title),
                    icon = Icons.Info,
                    subtitle = stringResource(R.string.share_set_licenses_sub),
                    onClick = { dialog = SettingsDialog.Licenses },
                )
            }
        }
    }

    when (dialog) {
        SettingsDialog.Password -> PasswordDialog(
            hasPassword = viewModel.hasPassword,
            onSave = { viewModel.setPassword(it); dialog = null },
            onClear = { viewModel.setPassword(null); dialog = null },
            onDismiss = { dialog = null },
        )
        SettingsDialog.Port -> PortDialog(
            current = viewModel.port,
            onSave = { text -> viewModel.setPort(text).also { if (it) dialog = null } },
            onDismiss = { dialog = null },
        )
        SettingsDialog.Location -> LocationDialog(
            current = viewModel.receiveMode,
            onSelect = { viewModel.updateReceiveMode(it); dialog = null },
            onDismiss = { dialog = null },
        )
        SettingsDialog.Licenses -> AlertDialog(
            onDismissRequest = { dialog = null },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.share_ok)) } },
            title = { Text(stringResource(R.string.share_set_licenses_title)) },
            text = { Text(stringResource(R.string.share_licenses_body), modifier = Modifier.verticalScroll(rememberScrollState())) },
        )
        null -> Unit
    }
}

private enum class SettingsDialog { Password, Port, Location, Licenses }

@Composable
private fun LocationDialog(current: ReceiveMode, onSelect: (ReceiveMode) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_set_location_title)) },
        text = {
            Column {
                listOf(
                    ReceiveMode.FOLDER to R.string.share_location_folder,
                    ReceiveMode.CATEGORIES to R.string.share_location_categories,
                ).forEach { (mode, label) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { onSelect(mode) },
                    ) {
                        RadioButton(selected = current == mode, onClick = { onSelect(mode) })
                        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                Text(
                    text = stringResource(R.string.share_location_note),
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
private fun PasswordDialog(hasPassword: Boolean, onSave: (String) -> Unit, onClear: () -> Unit, onDismiss: () -> Unit) {
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_set_password_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.share_password_hint)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Text(
                    text = stringResource(R.string.share_password_caveat),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value) }, enabled = value.isNotEmpty()) { Text(stringResource(R.string.share_password_save)) }
        },
        dismissButton = {
            Column {
                if (hasPassword) TextButton(onClick = onClear) { Text(stringResource(R.string.share_password_clear)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.share_cancel)) }
            }
        },
    )
}

@Composable
private fun PortDialog(current: Int, onSave: (String) -> Boolean, onDismiss: () -> Unit) {
    var value by remember { mutableStateOf(current.toString()) }
    var invalid by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_set_port_title)) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it.filter(Char::isDigit).take(5); invalid = false },
                singleLine = true,
                isError = invalid,
                supportingText = { if (invalid) Text(stringResource(R.string.share_port_error)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = {
            TextButton(onClick = { if (!onSave(value)) invalid = true }) { Text(stringResource(R.string.share_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.share_cancel)) } },
    )
}
