@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.bookmarks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.invictus.xmd.R
import com.invictus.xmd.database.entities.BookmarkFolder
import com.invictus.xmd.domain.bookmarks.BookmarkTree
import com.invictus.xmd.ui.components.WideDialogProperties
import com.invictus.xmd.ui.components.XmdAlertDialog
import com.invictus.xmd.ui.components.wideDialogWidth
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons

/** Display name of any destination, built-in ones included. */
@Composable
internal fun folderName(id: String, folders: List<BookmarkFolder>): String = when (id) {
    BookmarkFolder.ROOT -> stringResource(R.string.bookmarks_title)
    BookmarkFolder.MOBILE -> stringResource(R.string.bookmarks_mobile)
    BookmarkFolder.READING -> stringResource(R.string.bookmarks_reading_list)
    else -> folders.firstOrNull { it.id == id }?.name ?: stringResource(R.string.bookmarks_mobile)
}

/**
 * Tree of places to put things. [excluded] hides folders that can't be a destination (the ones being
 * moved and everything inside them). [onNewFolder] is offered when non-null.
 */
@Composable
internal fun FolderPickerDialog(
    folders: List<BookmarkFolder>,
    includeRoot: Boolean,
    includeReading: Boolean,
    excluded: Set<String> = emptySet(),
    onNewFolder: (() -> Unit)? = null,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val choices = buildList {
        if (includeRoot) add(BookmarkFolder.ROOT to 0)
        BookmarkTree.flatten(folders).forEach { (id, depth) -> if (id !in excluded) add(id to depth) }
        if (includeReading) add(BookmarkFolder.READING to 0)
    }
    XmdAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.wideDialogWidth(),
        properties = WideDialogProperties,
        title = { Text(stringResource(R.string.bookmarks_choose_folder)) },
        text = {
            LazyColumn {
                items(choices, key = { it.first }) { (id, depth) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(id) }
                            .padding(start = (depth.coerceAtMost(6) * 20).dp, top = 12.dp, bottom = 12.dp),
                    ) {
                        Icon(
                            imageVector = if (id == BookmarkFolder.READING) Icons.Article else Icons.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(folderName(id, folders), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = {
            if (onNewFolder != null) {
                TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = onNewFolder) {
                    Text(stringResource(R.string.bookmarks_new_folder))
                }
            }
        },
        dismissButton = {
            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

/** Name prompt for a new folder or a rename. */
@Composable
internal fun FolderNameDialog(
    title: String,
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    XmdAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.wideDialogWidth(),
        properties = WideDialogProperties,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.bookmarks_folder_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                shapes = androidx.compose.material3.ButtonDefaults.shapes(),
                enabled = name.isNotBlank(),
                onClick = { onConfirm(name.trim()) },
            ) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = {
            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}
