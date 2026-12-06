@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.invictus.xmd.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.invictus.xmd.R
import com.invictus.xmd.domain.download.CategoryDef
import com.invictus.xmd.domain.download.CategoryError
import com.invictus.xmd.domain.download.CategoryStore
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.ui.components.XmdAlertDialog
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons

/**
 * Settings > Downloads > Categories & folders: every download category with its folder and
 * the extensions it catches. Rename, re-route extensions, add custom categories or reset.
 * Changes apply to new downloads only; existing files stay where they are.
 */
@Composable
fun SettingsCategoriesScreen() {
    val categories by CategoryStore.flow.collectAsState()
    var editing by remember { mutableStateOf<CategoryDef?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmResetAll by remember { mutableStateOf(false) }
    var categorizationDisabled by remember { mutableStateOf(Settings.categorizationDisabled()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        SettingsSectionCard {
            SwitchSettingRow(
                title = stringResource(R.string.settings_disable_categorization),
                subtitle = stringResource(R.string.settings_disable_categorization_hint),
                checked = categorizationDisabled,
                onCheckedChange = {
                    categorizationDisabled = it
                    Settings.setCategorizationDisabled(it)
                },
            )
        }

        Spacer(Modifier.height(16.dp))
        var cleanNames by remember { mutableStateOf(Settings.cleanFileNames()) }
        SettingsSectionCard {
            SwitchSettingRow(
                title = stringResource(R.string.settings_clean_names),
                subtitle = stringResource(R.string.settings_clean_names_hint),
                checked = cleanNames,
                onCheckedChange = {
                    cleanNames = it
                    Settings.setCleanFileNames(it)
                },
            )
        }

        // With categorization off, files land flat in the save location, so nothing below applies.
        if (!categorizationDisabled) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.settings_categories_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            var showFolders by remember { mutableStateOf(Settings.showNameFoldersEnabled()) }
            SettingsSectionCard {
                SwitchSettingRow(
                    title = stringResource(R.string.settings_show_name_folders),
                    subtitle = stringResource(R.string.settings_show_name_folders_hint),
                    checked = showFolders,
                    onCheckedChange = {
                        showFolders = it
                        Settings.setShowNameFoldersEnabled(it)
                    },
                )
                SettingsDivider()
                var playlistFolders by remember { mutableStateOf(Settings.playlistFoldersEnabled()) }
                SwitchSettingRow(
                    title = stringResource(R.string.settings_playlist_folders),
                    subtitle = stringResource(R.string.settings_playlist_folders_hint),
                    checked = playlistFolders,
                    onCheckedChange = {
                        playlistFolders = it
                        Settings.setPlaylistFoldersEnabled(it)
                    },
                )
            }
            Spacer(Modifier.height(12.dp))

            SettingsSectionCard {
                categories.forEachIndexed { index, c ->
                    if (index > 0) SettingsDivider()
                    ClickableSettingRow(
                        title = c.label,
                        subtitle = categorySummary(c),
                        onClick = { editing = c },
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            SettingsSectionCard {
                ClickableSettingRow(
                    title = stringResource(R.string.settings_categories_add),
                    subtitle = stringResource(R.string.settings_categories_add_hint),
                    onClick = { adding = true },
                )
                SettingsDivider()
                ClickableSettingRow(
                    title = stringResource(R.string.settings_categories_reset_all),
                    subtitle = stringResource(R.string.settings_categories_reset_all_hint),
                    onClick = { confirmResetAll = true },
                )
            }
        }
    }

    editing?.let { def ->
        CategoryEditDialog(
            initial = def,
            onDismiss = { editing = null },
            onSave = { saved -> CategoryStore.update(saved).also { if (it == null) editing = null } },
            onReset = { CategoryStore.resetBuiltin(def.id); editing = null },
            onDelete = { CategoryStore.deleteCustom(def.id); editing = null },
        )
    }
    if (adding) {
        CategoryEditDialog(
            initial = CategoryDef("", "", "", emptyList(), builtin = false),
            isNew = true,
            onDismiss = { adding = false },
            onSave = { c -> CategoryStore.addCustom(c.label, c.folder, c.extensions, c.path).also { if (it == null) adding = false } },
            onReset = {},
            onDelete = {},
        )
    }
    if (confirmResetAll) {
        XmdAlertDialog(
            onDismissRequest = { confirmResetAll = false },
            title = { Text(stringResource(R.string.settings_categories_reset_all)) },
            text = { Text(stringResource(R.string.settings_categories_reset_all_confirm)) },
            confirmButton = {
                TextButton(onClick = { CategoryStore.resetAll(); confirmResetAll = false }) {
                    Text(stringResource(R.string.settings_categories_reset))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetAll = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun categorySummary(c: CategoryDef): String {
    val folder = stringResource(R.string.settings_categories_folder_label, c.folder)
    val exts = when {
        c.id == "SHOWS" -> stringResource(R.string.settings_categories_rule_shows_short)
        c.id == "MOVIES" -> stringResource(R.string.settings_categories_rule_movies_short)
        c.id == "OTHERS" -> stringResource(R.string.settings_categories_rule_others_short)
        c.extensions.isEmpty() -> stringResource(R.string.settings_categories_no_extensions)
        c.extensions.size <= 5 -> c.extensions.joinToString(", ")
        else -> c.extensions.take(5).joinToString(", ") + " +" + (c.extensions.size - 5)
    }
    return if (c.path.isNotBlank()) "${c.path}  •  $exts" else "$folder  •  $exts"
}

@Composable
private fun CategoryEditDialog(
    initial: CategoryDef,
    onDismiss: () -> Unit,
    onSave: (CategoryDef) -> CategoryError?,
    onReset: () -> Unit,
    onDelete: () -> Unit,
    isNew: Boolean = false,
) {
    var label by remember { mutableStateOf(initial.label) }
    var folder by remember { mutableStateOf(initial.folder) }
    var extensions by remember { mutableStateOf(initial.extensions) }
    var extInput by remember { mutableStateOf("") }
    var path by remember { mutableStateOf(initial.path) }
    var template by remember { mutableStateOf(initial.renameTemplate) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val pickDir = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            val resolved = com.invictus.xmd.utils.storage.StorageUtils.resolveTreeUriToPath(uri)
            if (resolved != null) path = resolved
            else android.widget.Toast.makeText(ctx, R.string.torrent_dialog_save_path_failed, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    var error by remember { mutableStateOf<CategoryError?>(null) }

    // An extension typed but not yet confirmed with "Add" still counts when saving.
    fun pendingExtensions(): List<String> = CategoryStore.normalizeExtensions(extensions + extInput)
    fun commitInput() {
        extensions = pendingExtensions()
        extInput = ""
    }

    val rule = when (initial.id) {
        "SHOWS" -> R.string.settings_categories_rule_shows
        "MOVIES" -> R.string.settings_categories_rule_movies
        "OTHERS" -> R.string.settings_categories_rule_others
        else -> null
    }
    val conflicts = CategoryStore.conflicts(pendingExtensions(), initial.id.ifEmpty { null })

    XmdAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (isNew) stringResource(R.string.settings_categories_add)
                else stringResource(R.string.settings_categories_edit, initial.label),
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it; error = null },
                    label = { Text(stringResource(R.string.settings_categories_name)) },
                    singleLine = true,
                    isError = error == CategoryError.BLANK_NAME,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it; error = null },
                    label = { Text(stringResource(R.string.settings_categories_folder)) },
                    supportingText = {
                        Text(
                            when (error) {
                                CategoryError.BAD_FOLDER -> stringResource(R.string.settings_categories_err_folder)
                                CategoryError.FOLDER_IN_USE -> stringResource(R.string.settings_categories_err_folder_used)
                                else -> stringResource(R.string.settings_categories_folder_hint)
                            },
                        )
                    },
                    singleLine = true,
                    isError = error == CategoryError.BAD_FOLDER || error == CategoryError.FOLDER_IN_USE,
                    modifier = Modifier.fillMaxWidth(),
                )

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.settings_categories_location),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = path.ifBlank { stringResource(R.string.settings_categories_location_default) },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row {
                        TextButton(onClick = { pickDir.launch(null) }) {
                            Text(stringResource(R.string.settings_categories_location_change))
                        }
                        if (path.isNotBlank()) {
                            TextButton(onClick = { path = "" }) {
                                Text(stringResource(R.string.settings_categories_location_reset))
                            }
                        }
                    }
                }

                val kind = when (initial.id) { "SHOWS" -> 0; "MOVIES" -> 1; else -> 2 }
                OutlinedTextField(
                    value = template,
                    onValueChange = { template = it.take(120) },
                    label = { Text(stringResource(R.string.settings_categories_template)) },
                    placeholder = {
                        Text(when (kind) { 0 -> "{show} - S{season}E{episode}.{ext}"; 1 -> "{name} ({year}).{ext}"; else -> "{name}.{ext}" })
                    },
                    supportingText = {
                        val sample = when (kind) {
                            0 -> "The.Boys.S02E03.1080p.WEB-DL.x264-GRP.mkv"
                            1 -> "Dune.Part.Two.2024.1080p.BluRay.x264-GRP.mkv"
                            else -> "Quarterly.Report.Final.pdf"
                        }
                        val tokens = stringResource(
                            when (kind) {
                                0 -> R.string.settings_categories_template_tokens_shows
                                1 -> R.string.settings_categories_template_tokens_movies
                                else -> R.string.settings_categories_template_tokens_basic
                            },
                        )
                        val cleanOn = Settings.cleanFileNames()
                        val shown = if (template.isBlank()) stringResource(R.string.settings_categories_template_none)
                        else com.invictus.xmd.domain.download.RenameTemplate.render(template.trim(), sample, cleanOn)
                        Text(tokens + "\n" + stringResource(R.string.settings_categories_template_preview, shown))
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (rule != null) {
                    Text(
                        text = stringResource(rule),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.settings_categories_extensions),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (extensions.isEmpty()) {
                        Text(
                            text = stringResource(R.string.settings_categories_no_extensions),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        extensions.forEach { e ->
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.secondaryContainer)
                                    .clickable { extensions = extensions - e }
                                    .padding(start = 12.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = e,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Spacer(Modifier.size(4.dp))
                                Icon(
                                    Icons.Close,
                                    contentDescription = stringResource(R.string.action_clear),
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = extInput,
                            onValueChange = { extInput = it },
                            label = { Text(stringResource(R.string.settings_categories_add_extension)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { commitInput() }, enabled = extInput.isNotBlank()) {
                            Text(stringResource(R.string.settings_categories_add_short))
                        }
                    }
                    if (conflicts.isNotEmpty()) {
                        Text(
                            text = stringResource(
                                R.string.settings_categories_conflict,
                                conflicts.entries.joinToString { "${it.key} (${it.value})" },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    error = onSave(initial.copy(label = label, folder = folder, extensions = pendingExtensions(), path = path, renameTemplate = template))
                },
            ) { Text(stringResource(R.string.settings_save)) }
        },
        dismissButton = {
            Row {
                if (!isNew && initial.builtin) {
                    TextButton(onClick = onReset) { Text(stringResource(R.string.settings_categories_reset)) }
                }
                if (!isNew && !initial.builtin) {
                    TextButton(onClick = onDelete) {
                        Text(stringResource(R.string.settings_categories_delete), color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
            }
        },
    )
}
