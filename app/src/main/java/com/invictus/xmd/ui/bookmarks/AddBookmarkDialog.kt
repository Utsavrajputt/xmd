@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.bookmarks

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import com.invictus.xmd.ui.components.XmdAlertDialog
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.unit.dp
import com.invictus.xmd.R
import com.invictus.xmd.database.entities.BookmarkFolder
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.invictus.xmd.database.entities.Shortcut
import com.invictus.xmd.repository.BookmarkRepository
import com.invictus.xmd.repository.ShortcutRepository
import com.invictus.xmd.ui.browser.BrowserFragment
import com.invictus.xmd.ui.components.WideDialogProperties
import com.invictus.xmd.ui.components.wideDialogWidth

/**
 * Post-migration cleanup conversion of BrowserFragment.showAddBookmarkDialog()
 * -- previously a MaterialAlertDialogBuilder wrapping dialog_add_bookmark.xml
 * (2x TextInputLayout/TextInputEditText + MaterialCheckBox). Never had its
 * own lettered phase (missed by the original A-G plan); found and converted
 * during the post-Phase-F/G audit. Same state/validation shape the XML
 * version had: title+url text fields prefilled by the caller, a checkbox
 * for the optional matching Shortcut, empty-URL blocked client-side same as
 * before (BrowserFragment still does the actual empty-URL toast/normalize/
 * BookmarkRepository.add/ShortcutRepository.add/success-toast -- this
 * composable is UI/state only, same split every other Phase A/B/C dialog
 * in this codebase uses).
 */
@Composable
fun AddBookmarkDialog(
    initialUrl: String?,
    initialTitle: String?,
    onDismiss: () -> Unit,
    onConfirm: (url: String, title: String, alsoAddShortcut: Boolean, folderId: String) -> Unit,
) {
    var titleText by remember { mutableStateOf(initialTitle.orEmpty()) }
    var urlText by remember { mutableStateOf(initialUrl.orEmpty()) }
    var alsoAddShortcut by remember { mutableStateOf(false) }
    var folderId by remember { mutableStateOf(BookmarkFolder.MOBILE) }
    var picking by remember { mutableStateOf(false) }
    var creatingFolder by remember { mutableStateOf(false) }
    val folders by BookmarkRepository.folders.collectAsStateWithLifecycle()
    // Keeps a just-created folder's name on screen until the database reports it.
    var created by remember { mutableStateOf<BookmarkFolder?>(null) }
    val known = folders + listOfNotNull(created?.takeIf { new -> folders.none { it.id == new.id } })

    XmdAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.wideDialogWidth(),
        properties = WideDialogProperties,
        title = { Text(stringResource(R.string.add_bookmark_dialog_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = titleText,
                    onValueChange = { titleText = it },
                    label = { Text(stringResource(R.string.hint_bookmark_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = urlText,
                    onValueChange = { urlText = it },
                    label = { Text(stringResource(R.string.hint_url)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp),
                )
                TextButton(
                    shapes = androidx.compose.material3.ButtonDefaults.shapes(),
                    onClick = { picking = true },
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    Text(stringResource(R.string.bookmarks_save_in, folderName(folderId, known)))
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                ) {
                    Checkbox(
                        checked = alsoAddShortcut,
                        onCheckedChange = { alsoAddShortcut = it },
                    )
                    Text(stringResource(R.string.bookmark_also_add_shortcut))
                }
            }
        },
        confirmButton = {
            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = { onConfirm(urlText, titleText, alsoAddShortcut, folderId) }) {
                Text(stringResource(R.string.action_add))
            }
        },
        dismissButton = {
            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )

    if (picking) {
        FolderPickerDialog(
            folders = known,
            includeRoot = false,
            includeReading = true,
            onNewFolder = {
                picking = false
                creatingFolder = true
            },
            onPick = {
                folderId = it
                picking = false
            },
            onDismiss = { picking = false },
        )
    }
    if (creatingFolder) {
        FolderNameDialog(
            title = stringResource(R.string.bookmarks_new_folder),
            initial = "",
            onConfirm = {
                val folder = BookmarkRepository.createFolder(it, BookmarkFolder.MOBILE)
                created = folder
                folderId = folder.id
                creatingFolder = false
            },
            onDismiss = { creatingFolder = false },
        )
    }
}
