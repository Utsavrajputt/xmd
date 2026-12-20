@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.settings

import androidx.compose.material3.LoadingIndicator
import com.invictus.xmd.ui.theme.XmdShapes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExposedDropdownMenuAnchorType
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.invictus.xmd.R
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons
import com.invictus.xmd.domain.download.YtDlpManager
import com.invictus.xmd.ui.components.AppFilterChip
import com.invictus.xmd.ui.components.ChipRow

/**
 * Async state for the yt-dlp engine row (install/delete/update/nightly
 * switch).
 */
sealed class YtDlpOpState {
    object Idle : YtDlpOpState()
    object Installing : YtDlpOpState()
    object Updating : YtDlpOpState()
    data class SwitchingChannel(val toNightly: Boolean) : YtDlpOpState()
}

/**
 * YouTube / yt-dlp preferences screen styled following modern card-based hierarchy
 * while retaining all xmd settings (default quality, container/fps/codec presets,
 * audio format, and engine management).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsYoutubeScreen(
    liteMode: Boolean,
    hintText: String,
    // Default quality
    qualityLabels: List<String>,
    selectedQualityLabel: String,
    onQualityChanged: (Int) -> Unit,
    // Video preset ladder
    containerOptions: List<String>,
    selectedContainer: String,
    onContainerChanged: (Int) -> Unit,
    fpsOptions: List<String>,
    selectedFps: String,
    onFpsChanged: (Int) -> Unit,
    codecOptions: List<String>,
    selectedCodec: String,
    onCodecChanged: (Int) -> Unit,
    // Audio format
    audioFormatOptions: List<String>,
    selectedAudioFormat: String,
    onAudioFormatChanged: (Int) -> Unit,
    // SponsorBlock defaults
    sponsorBlockDefaultOn: Boolean,
    onSponsorBlockDefaultChanged: (Boolean) -> Unit,
    sponsorBlockMode: YtDlpManager.SponsorBlockMode,
    onSponsorBlockModeChanged: (YtDlpManager.SponsorBlockMode) -> Unit,
    sponsorBlockCategories: Set<String>,
    onSponsorBlockCategoryToggled: (String) -> Unit,
    // Subtitle defaults
    subtitlesDefaultOn: Boolean,
    onSubtitlesDefaultChanged: (Boolean) -> Unit,
    subtitlesAutoCaptions: Boolean,
    onSubtitlesAutoCaptionsChanged: (Boolean) -> Unit,
    // Add Download dialog layout
    moveSbSubsToAdvanced: Boolean,
    onMoveSbSubsToAdvancedChanged: (Boolean) -> Unit,
    // yt-dlp engine
    ytDlpInstalled: Boolean,
    ytDlpUsingNightly: Boolean,
    /** yt-dlp's own version string (CalVer, e.g. "2026.09.26") for the currently installed build. Blank if unknown. */
    ytDlpVersion: String,
    ytDlpOpState: YtDlpOpState,
    onInstallOrDeleteClick: () -> Unit,
    onUpdateClick: () -> Unit,
    onNightlyToggleClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = hintText,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Lite build has no YtDlpManager backing this screen
        if (liteMode) return@Column

        // ===== 1. yt-dlp Installation Status Card =====
        YtdlpStatusCard(
            installed = ytDlpInstalled,
            usingNightly = ytDlpUsingNightly,
            version = ytDlpVersion,
            opState = ytDlpOpState,
        )

        // ===== 2. Release Channel & Engine Controls =====
        Column {
            SettingsSectionHeader(title = stringResource(R.string.settings_ytdlp_title))
            SettingsSectionCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val busy = ytDlpOpState != YtDlpOpState.Idle
                    val stableActionLabel = if (!ytDlpInstalled) {
                        stringResource(R.string.settings_ytdlp_install)
                    } else {
                        stringResource(R.string.settings_ytdlp_update)
                    }
                    val nightlyActionLabel = stringResource(
                        if (ytDlpUsingNightly) R.string.settings_ytdlp_switch_stable
                        else R.string.settings_ytdlp_use_nightly
                    )

                    Button(
                        onClick = {
                            if (ytDlpInstalled) onUpdateClick() else onInstallOrDeleteClick()
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = XmdShapes.Xs,
                    ) {
                        Icon(
                            imageVector = if (!ytDlpInstalled) Icons.Download else Icons.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stableActionLabel)
                    }

                    if (ytDlpInstalled) {
                        OutlinedButton(
                            onClick = onNightlyToggleClick,
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = XmdShapes.Xs,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Icon(Icons.Sync, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(nightlyActionLabel)
                        }

                        OutlinedButton(
                            onClick = onInstallOrDeleteClick,
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = XmdShapes.Xs,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                        ) {
                            Icon(Icons.Delete, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.settings_ytdlp_delete))
                        }
                    }
                }
            }
        }

        // ===== 3. Quality Preferences =====
        Column {
            SettingsSectionHeader(title = stringResource(R.string.settings_default_quality))
            SettingsSectionCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
                Text(
                    text = stringResource(R.string.settings_default_quality_hint),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PresetDropdownField(
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .fillMaxWidth(),
                    options = qualityLabels,
                    selected = selectedQualityLabel,
                    onSelected = onQualityChanged,
                )
            }
        }

        // ===== 4. Video Presets =====
        Column {
            SettingsSectionHeader(title = stringResource(R.string.settings_video_preset_title))
            SettingsSectionCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
                Text(
                    text = stringResource(R.string.settings_video_preset_hint),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PresetDropdownField(
                        modifier = Modifier.fillMaxWidth(),
                        label = stringResource(R.string.settings_preset_container_label),
                        options = containerOptions,
                        selected = selectedContainer,
                        onSelected = onContainerChanged,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PresetDropdownField(
                            modifier = Modifier.weight(1f),
                            label = stringResource(R.string.settings_preset_fps_label),
                            options = fpsOptions,
                            selected = selectedFps,
                            onSelected = onFpsChanged,
                        )
                        PresetDropdownField(
                            modifier = Modifier.weight(1f),
                            label = stringResource(R.string.settings_preset_codec_label),
                            options = codecOptions,
                            selected = selectedCodec,
                            onSelected = onCodecChanged,
                        )
                    }
                }
            }
        }

        // ===== 5. Audio Format =====
        Column {
            SettingsSectionHeader(title = stringResource(R.string.settings_audio_format_title))
            SettingsSectionCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
                Text(
                    text = stringResource(R.string.settings_audio_format_hint),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PresetDropdownField(
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .fillMaxWidth(),
                    options = audioFormatOptions,
                    selected = selectedAudioFormat,
                    onSelected = onAudioFormatChanged,
                )
            }
        }

        // ===== 6. SponsorBlock =====
        Column {
            SettingsSectionHeader(title = stringResource(R.string.settings_sponsorblock_title))
            SettingsSectionCard {
                SwitchSettingRow(
                    title = stringResource(R.string.settings_sponsorblock_default),
                    subtitle = stringResource(R.string.settings_sponsorblock_default_hint),
                    checked = sponsorBlockDefaultOn,
                    onCheckedChange = onSponsorBlockDefaultChanged,
                )
                SettingsDivider()
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.settings_sponsorblock_mode_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.settings_sponsorblock_mode_hint),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
                    )
                    val markLabel = stringResource(R.string.settings_sponsorblock_mode_mark)
                    val removeLabel = stringResource(R.string.settings_sponsorblock_mode_remove)
                    ChipRow(
                        options = listOf(markLabel, removeLabel),
                        selected = if (sponsorBlockMode == YtDlpManager.SponsorBlockMode.REMOVE) removeLabel else markLabel,
                        onSelected = { index ->
                            onSponsorBlockModeChanged(
                                if (index == 1) YtDlpManager.SponsorBlockMode.REMOVE
                                else YtDlpManager.SponsorBlockMode.MARK
                            )
                        },
                    )
                }
                SettingsDivider()
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.settings_sponsorblock_categories_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Column(
                        modifier = Modifier.padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        YtDlpManager.SPONSORBLOCK_CATEGORIES.chunked(3).forEach { rowCategories ->
                            // Three equal-width chips per row so they sit side by side
                            // instead of each stretching across the card; a short last
                            // row is padded with empty weight so its chips keep the same width.
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                rowCategories.forEach { category ->
                                    AppFilterChip(
                                        modifier = Modifier.weight(1f),
                                        label = category.replace('_', ' ').replaceFirstChar { it.uppercase() },
                                        selected = category in sponsorBlockCategories,
                                        onClick = { onSponsorBlockCategoryToggled(category) },
                                        wrapLongLabel = true,
                                    )
                                }
                                repeat(3 - rowCategories.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }

        // ===== 7. Subtitles =====
        Column {
            SettingsSectionHeader(title = stringResource(R.string.settings_subtitles_title))
            SettingsSectionCard {
                SwitchSettingRow(
                    title = stringResource(R.string.settings_subtitles_default),
                    subtitle = stringResource(R.string.settings_subtitles_default_hint),
                    checked = subtitlesDefaultOn,
                    onCheckedChange = onSubtitlesDefaultChanged,
                )
                SettingsDivider()
                SwitchSettingRow(
                    title = stringResource(R.string.settings_subtitles_auto),
                    subtitle = stringResource(R.string.settings_subtitles_auto_hint),
                    checked = subtitlesAutoCaptions,
                    onCheckedChange = onSubtitlesAutoCaptionsChanged,
                )
                SettingsDivider()
                SubtitleLanguagesRow()
            }
        }

        // ===== YouTube speed (experimental) =====
        Column {
            SettingsSectionHeader(title = stringResource(R.string.settings_fast_youtube_title))
            SettingsSectionCard {
                var fastClient by remember {
                    mutableStateOf(com.invictus.xmd.preferences.Settings.ytFastClient())
                }
                SwitchSettingRow(
                    title = stringResource(R.string.settings_fast_youtube),
                    subtitle = stringResource(R.string.settings_fast_youtube_hint),
                    checked = fastClient,
                    onCheckedChange = {
                        fastClient = it
                        com.invictus.xmd.preferences.Settings.setYtFastClient(it)
                    },
                )
            }
        }

        // ===== 8. Download dialog layout =====
        Column {
            SettingsSectionHeader(title = stringResource(R.string.settings_download_dialog_title))
            SettingsSectionCard {
                SwitchSettingRow(
                    title = stringResource(R.string.settings_move_sb_subs_advanced),
                    subtitle = stringResource(R.string.settings_move_sb_subs_advanced_hint),
                    checked = moveSbSubsToAdvanced,
                    onCheckedChange = onMoveSbSubsToAdvancedChanged,
                )
            }
        }
    }
}

/**
 * Status card styled after mpvRx's YtdlpInstallationStatus.
 */
@Composable
private fun YtdlpStatusCard(
    installed: Boolean,
    usingNightly: Boolean,
    version: String,
    opState: YtDlpOpState,
    modifier: Modifier = Modifier,
) {
    val isBusy = opState != YtDlpOpState.Idle
    val containerColor = when {
        !installed -> MaterialTheme.colorScheme.errorContainer
        usingNightly -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val contentColor = when {
        !installed -> MaterialTheme.colorScheme.onErrorContainer
        usingNightly -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }

    val title = when (opState) {
        YtDlpOpState.Installing -> stringResource(R.string.settings_ytdlp_installing)
        YtDlpOpState.Updating -> stringResource(R.string.settings_ytdlp_updating)
        is YtDlpOpState.SwitchingChannel -> stringResource(
            if (opState.toNightly) R.string.settings_ytdlp_switching_nightly
            else R.string.settings_ytdlp_updating
        )
        YtDlpOpState.Idle -> when {
            !installed -> stringResource(R.string.settings_ytdlp_status_not_installed)
            usingNightly -> stringResource(R.string.settings_ytdlp_channel_nightly)
            else -> stringResource(R.string.settings_ytdlp_channel_stable)
        }
    }

    val details = when {
        !installed -> stringResource(R.string.settings_ytdlp_not_installed_hint)
        usingNightly -> stringResource(R.string.settings_ytdlp_nightly_hint)
        else -> stringResource(R.string.settings_ytdlp_stable_hint)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = XmdShapes.Xs,
        color = containerColor,
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.2f)),
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier.size(40.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (isBusy) {
                    LoadingIndicator(
                        modifier = Modifier.size(32.dp),
                        color = contentColor,
                    )
                } else {
                    Icon(
                        imageVector = if (installed) Icons.Check else Icons.Download,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = contentColor,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // yt-dlp's version IS a date (CalVer, e.g. "2026.09.26"),
                    // so this one badge answers both "which version" and
                    // "how fresh" -- only next to the settled Stable/Nightly
                    // label, never mid-install/update when the title itself
                    // is already saying that.
                    if (installed && opState == YtDlpOpState.Idle && version.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = contentColor.copy(alpha = 0.14f),
                        ) {
                            Text(
                                text = version,
                                style = MaterialTheme.typography.labelMedium,
                                color = contentColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.85f),
                )
            }
        }
    }
}

/**
 * Read-only Material3 exposed dropdown.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresetDropdownField(
    options: List<String>,
    selected: String,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = selected,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            shape = XmdShapes.Xs,
            label = label?.let { l -> { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        onSelected(index)
                        expanded = false
                    },
                )
            }
        }
    }
}


/** Common subtitle languages offered in the picker (code -> shown in the phone's language). */
private val SUBTITLE_LANGUAGE_CODES = listOf(
    "en", "hi", "es", "fr", "de", "pt", "ru", "ar", "ja", "ko", "zh", "id", "tr", "it",
    "bn", "ta", "te", "mr", "gu", "pa", "ur", "vi", "th", "nl", "pl", "fa",
)

private fun languageName(code: String): String =
    java.util.Locale(code).getDisplayLanguage(java.util.Locale.getDefault())
        .replaceFirstChar { it.uppercase() }
        .ifBlank { code }

@Composable
private fun SubtitleLanguagesRow() {
    var selected by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.subtitleLanguages())
    }
    var showDialog by remember { mutableStateOf(false) }
    val summary = if (selected.isEmpty()) {
        stringResource(R.string.settings_subtitles_languages_none)
    } else {
        selected.joinToString(", ") { languageName(it) }
    }
    ClickableSettingRow(
        title = stringResource(R.string.settings_subtitles_languages),
        subtitle = summary,
        onClick = { showDialog = true },
    )
    if (showDialog) {
        // Languages already saved but not in the common list (e.g. set before) stay selectable too.
        val options = (SUBTITLE_LANGUAGE_CODES + selected).distinct()
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(R.string.settings_subtitles_languages_dialog_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = stringResource(R.string.settings_subtitles_languages_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    options.forEach { code ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selected = if (code in selected) selected - code else selected + code
                                    com.invictus.xmd.preferences.Settings.setSubtitleLanguages(selected)
                                }
                                .padding(vertical = 2.dp),
                        ) {
                            androidx.compose.material3.Checkbox(
                                checked = code in selected,
                                onCheckedChange = null,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(languageName(code), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(R.string.action_done))
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = {
                    // Back to the default: English + the phone's language.
                    selected = linkedSetOf("en").also { set ->
                        java.util.Locale.getDefault().language.takeIf { it.isNotBlank() }?.let { set.add(it) }
                    }
                    com.invictus.xmd.preferences.Settings.setSubtitleLanguages(selected)
                }) { Text(stringResource(R.string.settings_subtitles_languages_reset)) }
            },
        )
    }
}
