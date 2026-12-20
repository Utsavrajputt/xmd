@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.settings

import androidx.compose.material3.LoadingIndicator
import com.invictus.xmd.ui.theme.XmdShapes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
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
import com.invictus.xmd.domain.download.YtCookies
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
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
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        // Lite build has no YtDlpManager backing this screen: the build-difference note is all it shows.
        if (liteMode) {
            Text(
                text = hintText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
            return@Column
        }

        // ===== Engine =====
        SectionHeader(Icons.Youtube, stringResource(R.string.settings_ytdlp_title), first = true)
        YtdlpEngineCard(
            installed = ytDlpInstalled,
            usingNightly = ytDlpUsingNightly,
            version = ytDlpVersion,
            opState = ytDlpOpState,
            onInstallOrDeleteClick = onInstallOrDeleteClick,
            onUpdateClick = onUpdateClick,
            onNightlyToggleClick = onNightlyToggleClick,
        )

        // ===== Default quality =====
        SectionHeader(Icons.Video, stringResource(R.string.settings_default_quality))
        SettingsSectionCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.settings_default_quality_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ChipRow(
                    options = qualityLabels,
                    selected = selectedQualityLabel,
                    onSelected = onQualityChanged,
                )
            }
        }

        // ===== Video format =====
        SectionHeader(Icons.Tune, stringResource(R.string.settings_video_preset_title))
        SettingsSectionCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.settings_video_preset_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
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

        // ===== Audio format =====
        SectionHeader(Icons.Music, stringResource(R.string.settings_audio_format_title))
        SettingsSectionCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.settings_audio_format_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ChipRow(
                    options = audioFormatOptions,
                    selected = selectedAudioFormat,
                    onSelected = onAudioFormatChanged,
                )
            }
        }

        // ===== SponsorBlock =====
        SectionHeader(Icons.Shield, stringResource(R.string.settings_sponsorblock_title))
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
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.settings_sponsorblock_mode_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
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
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    YtDlpManager.SPONSORBLOCK_CATEGORIES.chunked(3).forEach { rowCategories ->
                        // Three equal-width chips per row; a short last row is padded so chips keep one width.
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

        // ===== Subtitles =====
        SectionHeader(Icons.Subtitles, stringResource(R.string.settings_subtitles_title))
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

        // ===== Embed in files =====
        SectionHeader(Icons.Image, stringResource(R.string.settings_embed_title))
        SettingsSectionCard {
            var embedThumb by remember { mutableStateOf(com.invictus.xmd.preferences.Settings.ytEmbedThumbnail()) }
            var embedMeta by remember { mutableStateOf(com.invictus.xmd.preferences.Settings.ytEmbedMetadata()) }
            var embedChapters by remember { mutableStateOf(com.invictus.xmd.preferences.Settings.ytEmbedChapters()) }
            SwitchSettingRow(
                title = stringResource(R.string.settings_embed_thumbnail),
                subtitle = stringResource(R.string.settings_embed_thumbnail_hint),
                checked = embedThumb,
                onCheckedChange = {
                    embedThumb = it
                    com.invictus.xmd.preferences.Settings.setYtEmbedThumbnail(it)
                },
            )
            SettingsDivider()
            SwitchSettingRow(
                title = stringResource(R.string.settings_embed_metadata),
                subtitle = stringResource(R.string.settings_embed_metadata_hint),
                checked = embedMeta,
                onCheckedChange = {
                    embedMeta = it
                    com.invictus.xmd.preferences.Settings.setYtEmbedMetadata(it)
                },
            )
            SettingsDivider()
            SwitchSettingRow(
                title = stringResource(R.string.settings_embed_chapters),
                subtitle = stringResource(R.string.settings_embed_chapters_hint),
                checked = embedChapters,
                onCheckedChange = {
                    embedChapters = it
                    com.invictus.xmd.preferences.Settings.setYtEmbedChapters(it)
                },
            )
        }

        // ===== Cookies =====
        SectionHeader(Icons.Lock, stringResource(R.string.settings_cookies_title))
        SettingsSectionCard {
            val context = LocalContext.current
            var cookiesImported by remember { mutableStateOf(YtCookies.isImported(context)) }
            val cookiesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    val ok = YtCookies.importFrom(context, uri)
                    cookiesImported = YtCookies.isImported(context)
                    Toast.makeText(
                        context,
                        if (ok) R.string.settings_cookies_saved else R.string.settings_cookies_invalid,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            ClickableSettingRow(
                title = stringResource(
                    if (cookiesImported) R.string.settings_cookies_imported else R.string.settings_cookies_import
                ),
                subtitle = stringResource(R.string.settings_cookies_hint),
                onClick = { cookiesPicker.launch(arrayOf("text/plain", "text/*", "application/octet-stream", "*/*")) },
            )
            if (cookiesImported) {
                SettingsDivider()
                ClickableSettingRow(
                    title = stringResource(R.string.settings_cookies_clear),
                    subtitle = stringResource(R.string.settings_cookies_not_imported),
                    onClick = {
                        YtCookies.clear(context)
                        cookiesImported = false
                    },
                )
            }
        }

        // ===== Speed (experimental) =====
        SectionHeader(Icons.FlashOn, stringResource(R.string.settings_fast_youtube_title), badge = "Experimental")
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

        // ===== Download dialog layout =====
        SectionHeader(Icons.ViewList, stringResource(R.string.settings_download_dialog_title))
        SettingsSectionCard {
            SwitchSettingRow(
                title = stringResource(R.string.settings_move_sb_subs_advanced),
                subtitle = stringResource(R.string.settings_move_sb_subs_advanced_hint),
                checked = moveSbSubsToAdvanced,
                onCheckedChange = onMoveSbSubsToAdvancedChanged,
            )
        }

        // ===== Network =====
        SectionHeader(Icons.Shield, stringResource(R.string.settings_network_title))
        SettingsSectionCard {
            var skipTls by remember { mutableStateOf(com.invictus.xmd.preferences.Settings.ytSkipTlsVerify()) }
            SwitchSettingRow(
                title = stringResource(R.string.settings_skip_tls),
                subtitle = stringResource(R.string.settings_skip_tls_hint),
                checked = skipTls,
                onCheckedChange = {
                    skipTls = it
                    com.invictus.xmd.preferences.Settings.setYtSkipTlsVerify(it)
                },
            )
        }

        Spacer(Modifier.height(16.dp))
    }
}

/** Section title: small accent icon + label (optional tag). Replaces the old accent-bar header. */
@Composable
internal fun SectionHeader(
    icon: com.invictus.xmd.ui.icons.AppIcon,
    title: String,
    modifier: Modifier = Modifier,
    badge: String? = null,
    first: Boolean = false,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = if (first) 8.dp else 20.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (badge != null) {
            Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/**
 * Compact engine card: status line (icon badge, channel, version, one-line hint) and, below it,
 * the actions as a single row of icon buttons (Install when the engine is missing).
 */
@Composable
private fun YtdlpEngineCard(
    installed: Boolean,
    usingNightly: Boolean,
    version: String,
    opState: YtDlpOpState,
    onInstallOrDeleteClick: () -> Unit,
    onUpdateClick: () -> Unit,
    onNightlyToggleClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val busy = opState != YtDlpOpState.Idle
    val badgeColor = when {
        !installed -> MaterialTheme.colorScheme.errorContainer
        usingNightly -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val onBadge = when {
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

    SettingsSectionCard(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(badgeColor),
                contentAlignment = Alignment.Center,
            ) {
                if (busy) {
                    LoadingIndicator(modifier = Modifier.size(30.dp), color = onBadge)
                } else {
                    Icon(
                        imageVector = if (installed) Icons.Check else Icons.Download,
                        contentDescription = null,
                        tint = onBadge,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // yt-dlp's version IS a date (CalVer): one badge answers "which version" and "how fresh".
                    if (installed && !busy && version.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Text(
                                text = version,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!installed) {
                EngineActionButton(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Download,
                    label = stringResource(R.string.settings_ytdlp_install),
                    enabled = !busy,
                    onClick = onInstallOrDeleteClick,
                )
            } else {
                EngineActionButton(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Sync,
                    label = stringResource(R.string.settings_ytdlp_update),
                    enabled = !busy,
                    onClick = onUpdateClick,
                )
                EngineActionButton(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Refresh,
                    label = stringResource(
                        if (usingNightly) R.string.settings_ytdlp_switch_stable else R.string.settings_ytdlp_use_nightly,
                    ),
                    enabled = !busy,
                    onClick = onNightlyToggleClick,
                )
                EngineActionButton(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Delete,
                    label = stringResource(R.string.settings_ytdlp_delete),
                    enabled = !busy,
                    danger = true,
                    onClick = onInstallOrDeleteClick,
                )
            }
        }
    }
}

/** Small tonal action: icon over a one-line label, used in the engine card's action row. */
@Composable
private fun EngineActionButton(
    icon: com.invictus.xmd.ui.icons.AppIcon,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
) {
    val alpha = if (enabled) 1f else 0.4f
    val container = if (danger) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val content = if (danger) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 60.dp),
        shape = XmdShapes.S,
        color = container.copy(alpha = alpha),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = content.copy(alpha = alpha),
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = content.copy(alpha = alpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
