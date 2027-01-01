@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.invictus.xmd.ui.components.XmdAlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.invictus.xmd.R
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.ui.browser.BottomBarAutoHide
import com.invictus.xmd.ui.components.WideDialogProperties
import com.invictus.xmd.ui.components.wideDialogWidth
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons

/**
 * Browser settings: search engine, home page, one row into the ad blocking
 * page, bottom navigation bar and background playback switches, and
 * the website source-pack import/export trigger.
 */
@Composable
fun SettingsBrowserScreen(
    searchEngine: Settings.SearchEngine,
    customSearchName: String,
    onSearchEngineClick: () -> Unit,
    homePage: Settings.HomePage,
    customHomeName: String,
    onHomePageClick: () -> Unit,
    adblockEnabled: Boolean,
    onOpenAdblock: () -> Unit,
    sniffIgnoredCount: Int = 0,
    onClearSniffIgnored: () -> Unit = {},
    backgroundPlaybackEnabled: Boolean,
    onBackgroundPlaybackChanged: (Boolean) -> Unit,
    pipEnabled: Boolean,
    onPipChanged: (Boolean) -> Unit,
    toolbarBottom: Boolean,
    onToolbarBottomChanged: (Boolean) -> Unit,
    bottomBarEnabled: Boolean,
    onBottomBarChanged: (Boolean) -> Unit,
    navButtonsEnabled: Boolean,
    onNavButtonsChanged: (Boolean) -> Unit,
    mediaButtonInToolbar: Boolean,
    onMediaButtonInToolbarChanged: (Boolean) -> Unit,
    forceDarkEnabled: Boolean,
    onForceDarkChanged: (Boolean) -> Unit,
    autoHideSites: List<String>,
    onAutoHideSitesChanged: (List<String>) -> Unit,
    onImportWebsites: () -> Unit,
    onExportWebsites: () -> Unit,
) {
    var showToolbarDialog by remember { mutableStateOf(false) }
    if (showToolbarDialog) {
        ToolbarLayoutDialog(
            toolbarBottom = toolbarBottom,
            onToolbarBottomChanged = onToolbarBottomChanged,
            bottomBarEnabled = bottomBarEnabled,
            onBottomBarChanged = onBottomBarChanged,
            navButtonsEnabled = navButtonsEnabled,
            onNavButtonsChanged = onNavButtonsChanged,
            onDismiss = { showToolbarDialog = false },
        )
    }

    var showAutoHideDialog by remember { mutableStateOf(false) }
    if (showAutoHideDialog) {
        AutoHideSitesDialog(
            sites = autoHideSites,
            onSave = {
                onAutoHideSitesChanged(it)
                showAutoHideDialog = false
            },
            onDismiss = { showAutoHideDialog = false },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
    ) {
        // ── Search & home ────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_group_search_home), icon = Icons.Search, first = true)
        SettingsSectionCard {
            val engineSubtitle = if (searchEngine == Settings.SearchEngine.CUSTOM && customSearchName.isNotBlank()) {
                "${stringResource(R.string.search_engine_custom)} ($customSearchName)"
            } else {
                searchEngine.displayName
            }
            ClickableSettingRow(
                title = stringResource(R.string.settings_search_engine),
                subtitle = engineSubtitle,
                onClick = onSearchEngineClick,
            )
            SettingsDivider()
            val homePageSubtitle = if (homePage == Settings.HomePage.CUSTOM && customHomeName.isNotBlank()) {
                "${stringResource(R.string.home_page_custom)} ($customHomeName)"
            } else if (homePage == Settings.HomePage.SPEED_DIAL) {
                stringResource(R.string.home_page_speed_dial)
            } else {
                homePage.displayName
            }
            ClickableSettingRow(
                title = stringResource(R.string.settings_home_page),
                subtitle = homePageSubtitle,
                onClick = onHomePageClick,
            )
            SettingsDivider()
            HomeSectionsSettingRow()
        }

        // ── Toolbar ──────────────────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_group_toolbar), icon = Icons.ViewList)
        SettingsSectionCard {
            val addressBarLabel = stringResource(
                if (toolbarBottom) R.string.settings_toolbar_position_bottom else R.string.settings_toolbar_position_top
            )
            val toolbarSummary = buildList {
                add(stringResource(R.string.settings_toolbar_summary, addressBarLabel))
                if (bottomBarEnabled) add(stringResource(R.string.settings_bottom_bar))
                if (navButtonsEnabled) add(stringResource(R.string.settings_nav_buttons))
            }.joinToString(" \u00B7 ")
            ClickableSettingRow(
                title = stringResource(R.string.settings_toolbar_title),
                subtitle = toolbarSummary,
                onClick = { showToolbarDialog = true },
            )
            SettingsDivider()
            SwitchSettingRow(
                title = stringResource(R.string.settings_media_button_in_toolbar),
                subtitle = stringResource(R.string.settings_media_button_in_toolbar_sub),
                checked = mediaButtonInToolbar,
                onCheckedChange = onMediaButtonInToolbarChanged,
            )
            SettingsNested(visible = bottomBarEnabled) {
                ClickableSettingRow(
                    title = stringResource(R.string.settings_bottom_bar_autohide_title),
                    subtitle = if (autoHideSites.isEmpty()) {
                        stringResource(R.string.settings_bottom_bar_autohide_off)
                    } else {
                        autoHideSites.joinToString(", ")
                    },
                    onClick = { showAutoHideDialog = true },
                )
            }
        }

        // ── Content & playback ───────────────────────────────────────
        SettingsSectionHeader(stringResource(R.string.settings_group_content), icon = Icons.PlayCircle)
        SettingsSectionCard {
            ClickableSettingRow(
                title = stringResource(R.string.settings_adblock_title),
                subtitle = stringResource(
                    if (adblockEnabled) R.string.settings_adblock_on else R.string.settings_adblock_off
                ),
                onClick = onOpenAdblock,
            )
            SettingsDivider()
            BrowserCookiesRow()
            SettingsDivider()
            SwitchSettingRow(
                title = stringResource(R.string.settings_force_dark),
                subtitle = stringResource(R.string.settings_force_dark_hint),
                checked = forceDarkEnabled,
                onCheckedChange = onForceDarkChanged,
            )
            SettingsDivider()
            SwitchSettingRow(
                title = stringResource(R.string.settings_background_playback),
                subtitle = stringResource(R.string.settings_background_playback_hint),
                checked = backgroundPlaybackEnabled,
                onCheckedChange = onBackgroundPlaybackChanged,
            )
            SettingsDivider()
            SwitchSettingRow(
                title = stringResource(R.string.settings_pip),
                subtitle = stringResource(R.string.settings_pip_hint),
                checked = pipEnabled,
                onCheckedChange = onPipChanged,
            )
        }

        // ── Advanced (only when there is something to clear) ─────────
        if (sniffIgnoredCount > 0) {
            SettingsSectionHeader(stringResource(R.string.settings_group_advanced), icon = Icons.Settings)
            SettingsSectionCard {
                ClickableSettingRow(
                    title = stringResource(R.string.settings_sniff_ignored_title),
                    subtitle = stringResource(R.string.settings_sniff_ignored_summary, sniffIgnoredCount),
                    onClick = onClearSniffIgnored,
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        WebsiteSourcesSection(onImport = onImportWebsites, onExport = onExportWebsites)
    }
}


/** Editable list of sites (one per line) where the bottom bar auto-hides. Saving an empty box turns the feature off. */
@Composable
private fun AutoHideSitesDialog(
    sites: List<String>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(sites.joinToString("\n")) }
    XmdAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.wideDialogWidth(),
        properties = WideDialogProperties,
        title = { Text(stringResource(R.string.settings_bottom_bar_autohide_title)) },
        text = {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.settings_bottom_bar_autohide_dialog_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.settings_bottom_bar_autohide_field_label)) },
                    placeholder = { Text("youtube.com") },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                shapes = androidx.compose.material3.ButtonDefaults.shapes(),
                onClick = { onSave(BottomBarAutoHide.parseInput(text)) },
            ) { Text(stringResource(R.string.action_done)) }
        },
        dismissButton = {
            TextButton(
                shapes = androidx.compose.material3.ButtonDefaults.shapes(),
                onClick = { text = Settings.DEFAULT_BOTTOM_BAR_AUTOHIDE_SITES.joinToString("\n") },
            ) { Text(stringResource(R.string.settings_bottom_bar_autohide_reset)) }
        },
    )
}

/**
 * One "Toolbar" entry replacing three separate rows (bottom address bar,
 * bottom navigation bar, back/forward buttons). Changes apply immediately,
 * same as the old switches; the three underlying prefs are unchanged.
 */
@Composable
private fun ToolbarLayoutDialog(
    toolbarBottom: Boolean,
    onToolbarBottomChanged: (Boolean) -> Unit,
    bottomBarEnabled: Boolean,
    onBottomBarChanged: (Boolean) -> Unit,
    navButtonsEnabled: Boolean,
    onNavButtonsChanged: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    XmdAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.wideDialogWidth(),
        properties = WideDialogProperties,
        title = { Text(stringResource(R.string.settings_toolbar_title)) },
        text = {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.settings_toolbar_address_bar),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                )
                listOf(
                    false to R.string.settings_toolbar_position_top,
                    true to R.string.settings_toolbar_position_bottom,
                ).forEach { (bottom, labelRes) ->
                    val selected = toolbarBottom == bottom
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToolbarBottomChanged(bottom) }
                            .padding(vertical = 2.dp),
                    ) {
                        androidx.compose.material3.RadioButton(
                            selected = selected,
                            onClick = { onToolbarBottomChanged(bottom) },
                        )
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
                SettingsDivider()
                SwitchSettingRow(
                    title = stringResource(R.string.settings_bottom_bar),
                    subtitle = stringResource(R.string.settings_bottom_bar_hint),
                    checked = bottomBarEnabled,
                    onCheckedChange = onBottomBarChanged,
                    modifier = Modifier.padding(horizontal = 0.dp),
                )
                SwitchSettingRow(
                    title = stringResource(R.string.settings_nav_buttons),
                    subtitle = stringResource(R.string.settings_nav_buttons_hint),
                    checked = navButtonsEnabled,
                    onCheckedChange = onNavButtonsChanged,
                )
            }
        },
        confirmButton = {
            TextButton(
                shapes = androidx.compose.material3.ButtonDefaults.shapes(),
                onClick = onDismiss,
            ) { Text(stringResource(R.string.action_done)) }
        },
    )
}

/**
 * Direct "Add" entry point for the ad blocker allowlist (was previously only
 * reachable via the Browser's "Block ads & trackers on this site" overflow
 * menu item, which has been removed). Accepts either a bare host
 * ("example.com") or a full URL and extracts the host from it.
 */
@Composable
internal fun AddWhitelistedSiteDialog(
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var showInvalid by remember { mutableStateOf(false) }

    XmdAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.wideDialogWidth(),
        properties = WideDialogProperties,
        title = { Text(stringResource(R.string.settings_shields_add_site_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        showInvalid = false
                    },
                    placeholder = { Text(stringResource(R.string.settings_shields_add_site_hint)) },
                    singleLine = true,
                    isError = showInvalid,
                    supportingText = if (showInvalid) {
                        { Text(stringResource(R.string.settings_shields_add_site_invalid)) }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), 
                onClick = {
                    val host = extractHostForAllowlist(input)
                    if (host == null) {
                        showInvalid = true
                    } else {
                        onAdd(host)
                    }
                },
            ) {
                Text(stringResource(R.string.settings_shields_allowlist_add))
            }
        },
        dismissButton = {
            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

/**
 * Pulls a bare host out of whatever the user typed -- a full URL
 * ("https://example.com/path") or just a domain ("example.com") -- so the
 * allowlist always stores the same shape of key that
 * Settings.setAdblockAllowlisted expects (it lowercases and strips any
 * "www." itself, same as it did for the page host coming from the old
 * per-site browser menu toggle). Returns null when nothing that looks
 * like a domain can be recovered.
 */
private fun extractHostForAllowlist(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null

    val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
    val host = runCatching { android.net.Uri.parse(withScheme).host }.getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?: return null

    return if (host.contains('.')) host else null
}
