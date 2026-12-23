@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ToggleButton
import com.invictus.xmd.ui.theme.XmdShapes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.invictus.xmd.R
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.ui.downloads.AddDownloadDialog
import com.invictus.xmd.ui.downloads.AddTorrentDialog
import com.invictus.xmd.ui.icons.Icons

/** MB/GB unit toggle for the data-limit value fields. */
private enum class DataUnit(val bytesPerUnit: Long) { MB(1024L * 1024), GB(1024L * 1024 * 1024) }

/**
 * Auto-retry, default save location, folder categorization, and Wi-Fi-only.
 * Each control persists immediately via its own [onXChanged] callback (no
 * Save button), matching the original fragment's behavior including the
 * wifi-only-just-enabled pause-in-flight-downloads side effect (handled in
 * SettingsActivity's DownloadsRoute, not here -- this composable is presentation
 * only).
 *
 * [defaultLocationPath] and [onChangeDefaultLocation] replace the old
 * "Save to Downloads Folder" switch with a folder picker -- the same SAF
 * ACTION_OPEN_DOCUMENT_TREE flow used by the per-download "Change" button in
 * AddDownloadDialog/AddTorrentDialog -- so the user picks any folder as the
 * default instead of a fixed choice between the app folder and Downloads.
 * [categorizeIntoFolders] is the new, independent toggle for whether
 * downloads are still sorted into Videos/Music/Documents/... subfolders
 * under that location.
 */
@Composable
fun SettingsDownloadsScreen(
    autoRetry: Boolean,
    autoClearMode: Settings.AutoClearMode,
    defaultLocationPath: String,
    categorizeIntoFolders: Boolean,
    showNameFolders: Boolean,
    wifiOnly: Boolean,
    turboMode: Boolean,
    seedAfterDownload: Boolean,
    showProgressDialog: Boolean,
    showProgressDialogInApp: Boolean,
    showTransferBanner: Boolean,
    dataLimitEnabled: Boolean,
    dataLimitBytes: Long,
    dataLimitScope: Settings.DataLimitScope,
    schedulerEnabled: Boolean,
    schedulerWindowStartMinute: Int,
    schedulerWindowEndMinute: Int,
    schedulerDaysMask: Int,
    exactAlarmPermissionGranted: Boolean,
    onAutoRetryChanged: (Boolean) -> Unit,
    onAutoClearModeChanged: (Settings.AutoClearMode) -> Unit,
    onChangeDefaultLocation: () -> Unit,
    onCategorizeIntoFoldersChanged: (Boolean) -> Unit,
    onShowNameFoldersChanged: (Boolean) -> Unit,
    onWifiOnlyChanged: (Boolean) -> Unit,
    onTurboModeChanged: (Boolean) -> Unit,
    onSeedAfterDownloadChanged: (Boolean) -> Unit,
    onShowProgressDialogChanged: (Boolean) -> Unit,
    onShowProgressDialogInAppChanged: (Boolean) -> Unit,
    onShowTransferBannerChanged: (Boolean) -> Unit,
    onDataLimitEnabledChanged: (Boolean) -> Unit,
    onDataLimitBytesChanged: (Long) -> Unit,
    onDataLimitScopeChanged: (Settings.DataLimitScope) -> Unit,
    onSchedulerEnabledChanged: (Boolean) -> Unit,
    onSchedulerWindowChanged: (startMinute: Int, endMinute: Int, daysMask: Int) -> Unit,
    onGrantExactAlarmPermission: () -> Unit,
    onOpenCategories: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 24.dp),
    ) {
        // ── Save location ────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_group_save_location), icon = Icons.Folder, first = true)
        SettingsSectionCard {
            DefaultLocationRow(
                path = defaultLocationPath,
                onChangeClick = onChangeDefaultLocation,
            )
            SettingsDivider()
            ClickableSettingRow(
                title = stringResource(R.string.settings_categories_title),
                subtitle = stringResource(R.string.settings_categories_row_hint),
                onClick = onOpenCategories,
            )
        }

        // ── Behaviour ────────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_group_behaviour), icon = Icons.Tune)
        SettingsSectionCard {
            SwitchSettingRow(
                title = stringResource(R.string.settings_wifi_only),
                subtitle = stringResource(R.string.settings_wifi_only_hint),
                checked = wifiOnly,
                onCheckedChange = onWifiOnlyChanged,
            )
            SettingsDivider()
            SwitchSettingRow(
                title = stringResource(R.string.settings_turbo_mode),
                subtitle = stringResource(R.string.settings_turbo_mode_hint),
                checked = turboMode,
                onCheckedChange = onTurboModeChanged,
            )
            SettingsDivider()
            SwitchSettingRow(
                title = stringResource(R.string.settings_seed_torrents),
                subtitle = stringResource(R.string.settings_seed_torrents_hint),
                checked = seedAfterDownload,
                onCheckedChange = onSeedAfterDownloadChanged,
            )
            SettingsDivider()
            SwitchSettingRow(
                title = stringResource(R.string.settings_auto_retry),
                subtitle = stringResource(R.string.settings_auto_retry_hint),
                checked = autoRetry,
                onCheckedChange = onAutoRetryChanged,
            )
            SettingsDivider()
            AutoClearRow(
                mode = autoClearMode,
                onModeChanged = onAutoClearModeChanged,
            )
        }

        // ── Progress & notifications ─────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_group_progress), icon = Icons.Notifications)
        SettingsSectionCard {
            SwitchSettingRow(
                title = stringResource(R.string.settings_show_download_progress_dialog),
                subtitle = stringResource(R.string.settings_show_download_progress_dialog_hint),
                checked = showProgressDialog,
                onCheckedChange = onShowProgressDialogChanged,
            )
            SettingsNested(visible = showProgressDialog) {
                SwitchSettingRow(
                    title = stringResource(R.string.settings_show_download_progress_dialog_in_app),
                    subtitle = stringResource(R.string.settings_show_download_progress_dialog_in_app_hint),
                    checked = showProgressDialogInApp,
                    onCheckedChange = onShowProgressDialogInAppChanged,
                )
            }
            SettingsDivider()
            SwitchSettingRow(
                title = stringResource(R.string.settings_show_transfer_banner),
                subtitle = stringResource(R.string.settings_show_transfer_banner_hint),
                checked = showTransferBanner,
                onCheckedChange = onShowTransferBannerChanged,
            )
            SettingsDivider()
            var notifOpensDownloads by remember { mutableStateOf(com.invictus.xmd.preferences.Settings.notificationOpensDownloads()) }
            SwitchSettingRow(
                title = stringResource(R.string.settings_notification_opens_downloads),
                subtitle = stringResource(R.string.settings_notification_opens_downloads_hint),
                checked = notifOpensDownloads,
                onCheckedChange = {
                    notifOpensDownloads = it
                    com.invictus.xmd.preferences.Settings.setNotificationOpensDownloads(it)
                },
            )
        }

        // ── Limits & schedule ────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_group_limits), icon = Icons.Schedule)
        SettingsSectionCard {
            SwitchSettingRow(
                title = stringResource(R.string.settings_data_limit),
                subtitle = stringResource(R.string.settings_data_limit_hint),
                checked = dataLimitEnabled,
                onCheckedChange = onDataLimitEnabledChanged,
            )
            SettingsNested(visible = dataLimitEnabled) {
                DataLimitScopeRow(
                    scope = dataLimitScope,
                    onScopeChanged = onDataLimitScopeChanged,
                )
                DataLimitValueRow(
                    bytes = dataLimitBytes,
                    onBytesChanged = onDataLimitBytesChanged,
                )
            }
            SettingsDivider()
            SwitchSettingRow(
                title = stringResource(R.string.settings_download_scheduler),
                subtitle = stringResource(R.string.settings_download_scheduler_hint),
                checked = schedulerEnabled,
                onCheckedChange = onSchedulerEnabledChanged,
            )
            SettingsNested(visible = schedulerEnabled) {
                SchedulerWindowRow(
                    startMinute = schedulerWindowStartMinute,
                    endMinute = schedulerWindowEndMinute,
                    daysMask = schedulerDaysMask,
                    onWindowChanged = onSchedulerWindowChanged,
                )
                if (!exactAlarmPermissionGranted) {
                    SettingsDivider()
                    ClickableSettingRow(
                        title = stringResource(R.string.settings_allow_exact_alarms),
                        subtitle = stringResource(R.string.settings_allow_exact_alarms_hint),
                        onClick = onGrantExactAlarmPermission,
                    )
                }
            }
        }
    }
}

/**
 * Opens [com.invictus.xmd.ui.components.TimeRangePickerDialog] on tap --
 * same click-to-open-dialog shape as [DefaultLocationRow], just for a time
 * window + day mask instead of a folder.
 */
@Composable
private fun SchedulerWindowRow(
    startMinute: Int,
    endMinute: Int,
    daysMask: Int,
    onWindowChanged: (startMinute: Int, endMinute: Int, daysMask: Int) -> Unit,
) {
    var showDialog by remember { mutableStateOf(false) }
    val subtitle = "${com.invictus.xmd.ui.components.formatMinuteOfDay(startMinute)} \u2013 " +
        "${com.invictus.xmd.ui.components.formatMinuteOfDay(endMinute)} \u00b7 " +
        com.invictus.xmd.ui.components.formatDaysMask(daysMask)

    ClickableSettingRow(
        title = stringResource(R.string.schedule_quiet_hours),
        subtitle = subtitle,
        onClick = { showDialog = true },
    )

    if (showDialog) {
        com.invictus.xmd.ui.components.TimeRangePickerDialog(
            initialStartMinute = startMinute,
            initialEndMinute = endMinute,
            initialDaysMask = daysMask,
            onConfirm = { start, end, mask ->
                showDialog = false
                onWindowChanged(start, end, mask)
            },
            onDismiss = { showDialog = false },
        )
    }
}

@Composable
private fun autoClearLabel(mode: Settings.AutoClearMode): String = when (mode) {
    Settings.AutoClearMode.OFF -> stringResource(R.string.settings_auto_clear_off)
    Settings.AutoClearMode.AFTER_DOWNLOAD -> stringResource(R.string.settings_auto_clear_after_download)
    Settings.AutoClearMode.HOURS_24 -> stringResource(R.string.settings_auto_clear_24h)
    Settings.AutoClearMode.DAYS_7 -> stringResource(R.string.settings_auto_clear_7d)
    Settings.AutoClearMode.DAYS_28 -> stringResource(R.string.settings_auto_clear_28d)
}

/** Dropdown for when finished downloads are dropped from the list (same shape as [DataLimitScopeRow]). */
@Composable
private fun AutoClearRow(
    mode: Settings.AutoClearMode,
    onModeChanged: (Settings.AutoClearMode) -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            text = stringResource(R.string.settings_auto_clear_finished),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.settings_auto_clear_finished_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
        Box {
            OutlinedButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.fillMaxWidth(),
                shape = XmdShapes.Xs,
            ) {
                com.invictus.xmd.ui.icons.Icon(
                    imageVector = com.invictus.xmd.ui.icons.Icons.AutoDelete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(autoClearLabel(mode), modifier = Modifier.weight(1f), textAlign = TextAlign.Start)
            }
            DropdownMenu(
                shape = com.invictus.xmd.ui.theme.XmdShapes.M,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                Settings.AutoClearMode.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(autoClearLabel(option)) },
                        onClick = {
                            menuExpanded = false
                            onModeChanged(option)
                        },
                    )
                }
            }
        }
    }
}

/** Display label for a [Settings.DataLimitScope], shared by the dropdown's
 *  closed-state button and its menu items below. */
@Composable
private fun dataLimitScopeLabel(scope: Settings.DataLimitScope): String = when (scope) {
    Settings.DataLimitScope.MOBILE -> stringResource(R.string.settings_data_limit_scope_mobile)
    Settings.DataLimitScope.WIFI -> stringResource(R.string.settings_data_limit_scope_wifi)
    Settings.DataLimitScope.TOTAL -> stringResource(R.string.settings_data_limit_scope_total)
}

/**
 * Which network(s) count toward the data limit above -- a dropdown (same
 * OutlinedButton + DropdownMenu shape as the quality picker in
 * AddDownloadDialog) offering Mobile Data Only / Wi-Fi Only / Mobile +
 * Wi-Fi, replacing what used to be two separate toggles (one per scope).
 */
@Composable
private fun DataLimitScopeRow(
    scope: Settings.DataLimitScope,
    onScopeChanged: (Settings.DataLimitScope) -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            text = stringResource(R.string.settings_data_limit_scope_label),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        Box {
            OutlinedButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.fillMaxWidth(),
                shape = XmdShapes.Xs,
            ) {
                com.invictus.xmd.ui.icons.Icon(
                    imageVector = com.invictus.xmd.ui.icons.Icons.DataUsage,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(dataLimitScopeLabel(scope), modifier = Modifier.weight(1f), textAlign = TextAlign.Start)
            }
            DropdownMenu(
 shape = com.invictus.xmd.ui.theme.XmdShapes.M, containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                Settings.DataLimitScope.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(dataLimitScopeLabel(option)) },
                        onClick = {
                            menuExpanded = false
                            onScopeChanged(option)
                        },
                    )
                }
            }
        }
    }
}

/**
 * Numeric value field + MB/GB segmented unit picker for one data-limit
 * setting. Defaults the unit shown to whatever the current [bytes] value
 * divides evenly into GB as (so re-opening Settings after setting "2 GB"
 * shows "2 GB", not "2048 MB") -- purely a display choice, the persisted
 * value is always plain bytes via [onBytesChanged].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DataLimitValueRow(
    bytes: Long,
    onBytesChanged: (Long) -> Unit,
) {
    var unit by remember(bytes) {
        mutableStateOf(if (bytes % DataUnit.GB.bytesPerUnit == 0L) DataUnit.GB else DataUnit.MB)
    }
    var valueText by remember(bytes, unit) {
        mutableStateOf((bytes / unit.bytesPerUnit).toString())
    }

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = valueText,
                onValueChange = { input ->
                    val filtered = input.filter(Char::isDigit)
                    valueText = filtered
                    filtered.toLongOrNull()?.let { onBytesChanged(it * unit.bytesPerUnit) }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Row(
                modifier = Modifier.width(140.dp),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                DataUnit.entries.forEachIndexed { index, option ->
                    ToggleButton(
                        checked = unit == option,
                        onCheckedChange = {
                            unit = option
                            valueText.toLongOrNull()?.let { onBytesChanged(it * option.bytesPerUnit) }
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        shapes = when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            DataUnit.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                    ) {
                        Text(option.name)
                    }
                }
            }
        }
    }
}

/**
 * Title + current path row with a "Change" button that launches the SAF
 * folder picker (via [onChangeClick], wired to ActivityResultContracts.
 * OpenDocumentTree by the caller) -- same layout as the "Save to" row in
 * AddDownloadDialog/AddTorrentDialog's Advanced section, reused here so
 * picking the default location feels like the same action.
 */
@Composable
private fun DefaultLocationRow(
    path: String,
    onChangeClick: () -> Unit,
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            text = stringResource(R.string.settings_default_location),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.settings_default_location_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
        )
        com.invictus.xmd.ui.components.FolderPickerCard(
            path = path,
            onChangeClick = onChangeClick,
        )
    }
}
