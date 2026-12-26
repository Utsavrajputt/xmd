@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)
package com.invictus.xmd.ui.bookmarks

import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.foundation.layout.navigationBarsPadding
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.invictus.xmd.R
import com.invictus.xmd.database.entities.Bookmark
import com.invictus.xmd.database.entities.BookmarkFolder
import com.invictus.xmd.database.entities.ReadingItem
import com.invictus.xmd.domain.bookmarks.BookmarkTree
import com.invictus.xmd.repository.BookmarkRepository
import com.invictus.xmd.ui.components.WideDialogProperties
import com.invictus.xmd.ui.components.XmdAlertDialog
import com.invictus.xmd.ui.components.XmdTopBar
import com.invictus.xmd.ui.components.compactDialogWidth
import com.invictus.xmd.ui.components.xmdTopBarColors
import com.invictus.xmd.ui.icons.AppIcon
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons
import com.invictus.xmd.utils.FaviconLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SortMode(val label: Int) {
    Newest(R.string.bookmarks_sort_newest),
    Oldest(R.string.bookmarks_sort_oldest),
    Name(R.string.bookmarks_sort_name),
}

private const val PREFS = "bookmarks_ui"
private const val MAX_IMPORT_BYTES = 10 * 1024 * 1024

/**
 * Chrome-style bookmarks: folders inside folders, a reading list, long-press multi-select, search,
 * sort, and HTML import/export. The top level lists Mobile bookmarks, user folders and the reading list.
 */
@Composable
fun BookmarkScreen(
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val folders by BookmarkRepository.folders.collectAsStateWithLifecycle()
    val bookmarks by BookmarkRepository.bookmarks.collectAsStateWithLifecycle()
    val reading by BookmarkRepository.readingList.collectAsStateWithLifecycle()

    var current by rememberSaveable { mutableStateOf(BookmarkFolder.ROOT) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedLinks by remember { mutableStateOf(emptySet<String>()) }
    var selectedFolders by remember { mutableStateOf(emptySet<String>()) }
    var sort by remember {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("sort", null)
        mutableStateOf(SortMode.entries.firstOrNull { it.name == saved } ?: SortMode.Newest)
    }

    var creatingFolder by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<BookmarkFolder?>(null) }
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    var moving by remember { mutableStateOf<Pair<Set<String>, Set<String>>?>(null) }
    var deleting by remember { mutableStateOf<Pair<Set<String>, Set<String>>?>(null) }
    var clearing by remember { mutableStateOf(false) }

    // A folder deleted (or restored away) while open: fall back to the top.
    LaunchedEffect(folders) {
        val builtIn = current == BookmarkFolder.ROOT || current == BookmarkFolder.MOBILE || current == BookmarkFolder.READING
        if (!builtIn && folders.isNotEmpty() && folders.none { it.id == current }) current = BookmarkFolder.ROOT
    }

    val selecting = selectedLinks.isNotEmpty() || selectedFolders.isNotEmpty()
    fun clearSelection() {
        selectedLinks = emptySet()
        selectedFolders = emptySet()
    }
    fun toggleLink(id: String) {
        selectedLinks = if (id in selectedLinks) selectedLinks - id else selectedLinks + id
    }
    fun toggleFolder(id: String) {
        selectedFolders = if (id in selectedFolders) selectedFolders - id else selectedFolders + id
    }
    fun goUp() {
        when {
            selecting -> clearSelection()
            searching -> {
                searching = false
                query = ""
            }
            current == BookmarkFolder.ROOT -> onBack()
            current == BookmarkFolder.MOBILE || current == BookmarkFolder.READING -> current = BookmarkFolder.ROOT
            else -> current = folders.firstOrNull { it.id == current }?.parentId ?: BookmarkFolder.ROOT
        }
    }
    BackHandler(enabled = selecting || searching || current != BookmarkFolder.ROOT) { goUp() }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    val mobileName = stringResource(R.string.bookmarks_mobile)
    val importedName = stringResource(R.string.bookmarks_imported_folder)
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val app = context.applicationContext
        scope.launch {
            val count = runCatching {
                val html = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)!!.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            require(out.size() <= MAX_IMPORT_BYTES)
                        }
                        out.toString("UTF-8")
                    }
                }
                BookmarkRepository.importHtml(html, importedName)
            }.getOrNull()
            toast(
                when (count) {
                    null -> app.getString(R.string.bookmarks_file_failed)
                    0 -> app.getString(R.string.bookmarks_import_empty)
                    else -> app.getString(R.string.bookmarks_imported, count)
                },
            )
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val app = context.applicationContext
        scope.launch {
            val ok = runCatching {
                val html = BookmarkRepository.exportHtml(mobileName)
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(html.toByteArray()) }
                }
            }.isSuccess
            toast(app.getString(if (ok) R.string.bookmarks_exported else R.string.bookmarks_file_failed))
        }
    }

    // ── What is on screen ───────────────────────────────────────────────
    val q = query.trim()
    fun matches(title: String, url: String) = title.contains(q, true) || url.contains(q, true)
    val shownFolders = when {
        searching && q.isNotEmpty() -> folders.filter { it.name.contains(q, true) }
        current == BookmarkFolder.READING -> emptyList()
        else -> folders.filter { it.parentId == current }
    }.let { list ->
        when (sort) {
            SortMode.Newest -> list.sortedByDescending { it.createdAtMs }
            SortMode.Oldest -> list.sortedBy { it.createdAtMs }
            SortMode.Name -> list.sortedBy { it.name.lowercase() }
        }
    }
    val shownLinks = when {
        searching && q.isNotEmpty() -> bookmarks.filter { matches(it.title, it.url) }
        else -> bookmarks.filter { it.folderId == current }
    }.let { list ->
        when (sort) {
            SortMode.Newest -> list.sortedByDescending { it.createdAtMs }
            SortMode.Oldest -> list.sortedBy { it.createdAtMs }
            SortMode.Name -> list.sortedBy { it.title.lowercase() }
        }
    }
    val shownReading = when {
        searching && q.isNotEmpty() -> reading.filter { matches(it.title, it.url) }
        current == BookmarkFolder.READING -> reading
        else -> emptyList()
    }.let { list ->
        when (sort) {
            SortMode.Newest -> list.sortedByDescending { it.createdAtMs }
            SortMode.Oldest -> list.sortedBy { it.createdAtMs }
            SortMode.Name -> list.sortedBy { it.title.lowercase() }
        }
    }
    val showBuiltIns = current == BookmarkFolder.ROOT && !(searching && q.isNotEmpty())
    fun childCount(id: String) = folders.count { it.parentId == id } + bookmarks.count { it.folderId == id }

    val snackbar = remember { SnackbarHostState() }
    val deletedMessage = stringResource(R.string.bookmarks_deleted)
    val undoLabel = stringResource(R.string.action_undo)
    fun offerUndo(restore: () -> Unit) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(deletedMessage, undoLabel, duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) restore()
        }
    }
    /** Deletes, remembering what goes (folder contents included) so Undo can bring it back. */
    fun deleteWithUndo(links: Set<String>, doomed: Set<String>) {
        val allFolders = doomed.flatMap { BookmarkTree.descendants(folders, it) + it }.toSet()
        val goneFolders = folders.filter { it.id in allFolders }
        val goneLinks = bookmarks.filter { it.id in links || it.folderId in allFolders }
        BookmarkRepository.delete(links, doomed)
        offerUndo { BookmarkRepository.restoreDeleted(goneLinks, goneFolders, emptyList()) }
    }

    fun openReading(item: ReadingItem) {
        BookmarkRepository.setRead(item.id, true)
        onOpenUrl(item.url)
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            XmdTopBar(
                colors = xmdTopBarColors(MaterialTheme.colorScheme.surfaceContainerLow),
                navigationIcon = {
                    BarButton(
                        if (selecting) Icons.Close else Icons.ArrowBack,
                        stringResource(R.string.action_back),
                    ) { goUp() }
                },
                title = {
                    when {
                        selecting -> Text((selectedLinks.size + selectedFolders.size).toString())
                        searching -> {
                            val focus = remember { FocusRequester() }
                            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                            TextField(
                                value = query,
                                onValueChange = { query = it },
                                placeholder = { Text(stringResource(R.string.bookmarks_search_hint), maxLines = 1) },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyLarge,
                                shape = RoundedCornerShape(50),
                                colors = TextFieldDefaults.colors(
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                ),
                                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                            )
                        }
                        else -> Text(folderName(current, folders), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                actions = {
                    if (selecting) {
                        BarButton(Icons.Folder, stringResource(R.string.bookmarks_move)) {
                            moving = selectedLinks to selectedFolders
                        }
                        BarButton(Icons.Delete, stringResource(R.string.action_delete)) {
                            deleting = selectedLinks to selectedFolders
                        }
                    } else {
                        if (!searching) {
                            BarButton(Icons.Search, stringResource(R.string.bookmarks_search_hint)) { searching = true }
                        }
                        var sortOpen by remember { mutableStateOf(false) }
                        Box {
                            BarButton(Icons.Sort, stringResource(R.string.bookmarks_sort)) { sortOpen = true }
                            DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                                SortMode.entries.forEach { mode ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(mode.label)) },
                                        trailingIcon = if (mode == sort) {
                                            { Icon(Icons.Check, contentDescription = null) }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            sort = mode
                                            sortOpen = false
                                            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                                                .edit().putString("sort", mode.name).apply()
                                        },
                                    )
                                }
                            }
                        }
                        var menuOpen by remember { mutableStateOf(false) }
                        Box {
                            BarButton(Icons.More, stringResource(R.string.bookmarks_more)) { menuOpen = true }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                fun close(action: () -> Unit) {
                                    menuOpen = false
                                    action()
                                }
                                if (current != BookmarkFolder.READING) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.bookmarks_new_folder)) },
                                        onClick = { close { creatingFolder = true } },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.bookmarks_import)) },
                                    onClick = { close { importer.launch(arrayOf("text/html")) } },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.bookmarks_export)) },
                                    onClick = { close { exporter.launch("bookmarks.html") } },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.bookmarks_clear_all)) },
                                    onClick = { close { clearing = true } },
                                )
                            }
                        }
                    }
                },
            )

            val empty = !showBuiltIns && shownFolders.isEmpty() && shownLinks.isEmpty() && shownReading.isEmpty()
            if (empty) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(
                            if (searching && q.isNotEmpty()) R.string.bookmarks_search_empty
                            else R.string.bookmarks_folder_empty,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(32.dp),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = 8.dp,
                        bottom = 12.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                    ),
                ) {
                    if (showBuiltIns) {
                        item(key = "mobile") {
                            FolderRow(
                                name = mobileName,
                                icon = Icons.Folder,
                                count = childCount(BookmarkFolder.MOBILE),
                                selected = false,
                                onClick = { if (!selecting) current = BookmarkFolder.MOBILE },
                            )
                        }
                    }
                    items(shownFolders, key = { "f:" + it.id }) { folder ->
                        FolderRow(
                            name = folder.name,
                            icon = Icons.Folder,
                            count = childCount(folder.id),
                            selected = folder.id in selectedFolders,
                            onClick = {
                                if (selecting) {
                                    toggleFolder(folder.id)
                                } else {
                                    current = folder.id
                                    searching = false
                                    query = ""
                                }
                            },
                            onLongClick = { toggleFolder(folder.id) },
                            menu = if (selecting) emptyList() else listOf(
                                R.string.bookmarks_rename to { renaming = folder },
                                R.string.bookmarks_move to { moving = emptySet<String>() to setOf(folder.id) },
                                R.string.action_delete to { deleting = emptySet<String>() to setOf(folder.id) },
                            ),
                        )
                    }
                    if (showBuiltIns) {
                        item(key = "reading") {
                            FolderRow(
                                name = stringResource(R.string.bookmarks_reading_list),
                                icon = Icons.Article,
                                count = reading.count { !it.isRead },
                                selected = false,
                                onClick = { if (!selecting) current = BookmarkFolder.READING },
                            )
                        }
                    }
                    items(shownLinks, key = { "b:" + it.id }) { bookmark ->
                        LinkRow(
                            title = bookmark.title,
                            url = bookmark.url,
                            bold = false,
                            note = null,
                            selected = bookmark.id in selectedLinks,
                            onClick = { if (selecting) toggleLink(bookmark.id) else onOpenUrl(bookmark.url) },
                            onLongClick = { toggleLink(bookmark.id) },
                            menu = if (selecting) emptyList() else listOf(
                                R.string.bookmarks_edit to { editing = bookmark },
                                R.string.bookmarks_move to { moving = setOf(bookmark.id) to emptySet<String>() },
                                R.string.action_delete to { deleteWithUndo(setOf(bookmark.id), emptySet()) },
                            ),
                        )
                    }
                    items(shownReading, key = { "r:" + it.id }) { item ->
                        LinkRow(
                            title = item.title,
                            url = item.url,
                            bold = !item.isRead,
                            note = stringResource(if (item.isRead) R.string.bookmarks_read else R.string.bookmarks_unread),
                            selected = false,
                            onClick = { if (!selecting) openReading(item) },
                            onLongClick = null,
                            menu = if (selecting) emptyList() else listOf(
                                (if (item.isRead) R.string.bookmarks_mark_unread else R.string.bookmarks_mark_read) to
                                    { BookmarkRepository.setRead(item.id, !item.isRead) },
                                R.string.action_delete to {
                                    BookmarkRepository.deleteReading(listOf(item.id))
                                    offerUndo { BookmarkRepository.restoreDeleted(emptyList(), emptyList(), listOf(item)) }
                                },
                            ),
                        )
                    }
                }
            }
        }
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
        )
    }

    if (creatingFolder) {
        FolderNameDialog(
            title = stringResource(R.string.bookmarks_new_folder),
            initial = "",
            onConfirm = {
                BookmarkRepository.createFolder(it, current)
                creatingFolder = false
            },
            onDismiss = { creatingFolder = false },
        )
    }
    renaming?.let { folder ->
        FolderNameDialog(
            title = stringResource(R.string.bookmarks_rename),
            initial = folder.name,
            onConfirm = {
                BookmarkRepository.renameFolder(folder.id, it)
                renaming = null
            },
            onDismiss = { renaming = null },
        )
    }
    editing?.let { bookmark ->
        EditBookmarkDialog(
            bookmark = bookmark,
            onConfirm = {
                BookmarkRepository.update(it)
                editing = null
            },
            onDismiss = { editing = null },
        )
    }
    moving?.let { (links, moved) ->
        FolderPickerDialog(
            folders = folders,
            // The top level holds folders only.
            includeRoot = links.isEmpty(),
            includeReading = false,
            excluded = moved.flatMap { BookmarkTree.descendants(folders, it) + it }.toSet(),
            onPick = {
                BookmarkRepository.move(links, moved, it)
                moving = null
                clearSelection()
            },
            onDismiss = { moving = null },
        )
    }
    deleting?.let { (links, doomed) ->
        ConfirmDialog(
            title = stringResource(R.string.bookmarks_delete_title, links.size + doomed.size),
            message = if (doomed.isEmpty()) null else stringResource(R.string.bookmarks_delete_folder_warning),
            confirm = stringResource(R.string.action_delete),
            onConfirm = {
                deleteWithUndo(links, doomed)
                deleting = null
                clearSelection()
            },
            onDismiss = { deleting = null },
        )
    }
    if (clearing) {
        ConfirmDialog(
            title = stringResource(R.string.bookmarks_clear_all),
            message = stringResource(R.string.bookmarks_clear_all_warning),
            confirm = stringResource(R.string.bookmarks_clear_all),
            onConfirm = {
                BookmarkRepository.clearAll()
                clearing = false
                current = BookmarkFolder.ROOT
                toast(context.getString(R.string.bookmarks_cleared_toast))
            },
            onDismiss = { clearing = false },
        )
    }
}

@Composable
private fun BarButton(icon: AppIcon, label: String, onClick: () -> Unit) {
    IconButton(shapes = androidx.compose.material3.IconButtonDefaults.shapes(), onClick = onClick) {
        Icon(imageVector = icon, contentDescription = label)
    }
}

@Composable
private fun RowShell(
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    menu: List<Pair<Int, () -> Unit>>,
    leading: @Composable () -> Unit,
    text: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        ) {
            leading()
            Box(Modifier.weight(1f)) { text() }
            if (menu.isNotEmpty()) {
                var open by remember { mutableStateOf(false) }
                Box {
                    BarButton(Icons.More, stringResource(R.string.bookmarks_more)) { open = true }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        menu.forEach { (label, action) ->
                            DropdownMenuItem(
                                text = { Text(stringResource(label)) },
                                onClick = {
                                    open = false
                                    action()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Folder tile with its item count, like Chrome's bookmark manager. */
@Composable
private fun FolderRow(
    name: String,
    icon: AppIcon,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    menu: List<Pair<Int, () -> Unit>> = emptyList(),
) {
    RowShell(
        selected = selected,
        onClick = onClick,
        onLongClick = onLongClick,
        menu = menu,
        leading = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .size(56.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(14.dp)),
            ) {
                Icon(
                    imageVector = if (selected) Icons.Check else icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        },
        text = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    )
}

@Composable
private fun LinkRow(
    title: String,
    url: String,
    bold: Boolean,
    note: String?,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    menu: List<Pair<Int, () -> Unit>>,
) {
    val host = runCatching { Uri.parse(url).host }.getOrNull()?.removePrefix("www.") ?: url
    RowShell(
        selected = selected,
        onClick = onClick,
        onLongClick = onLongClick,
        menu = menu,
        leading = {
            val favicon = produceState<android.graphics.Bitmap?>(initialValue = null, key1 = url) {
                value = withContext(Dispatchers.IO) { FaviconLoader.load(url) }
            }.value
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(12.dp)),
            ) {
                when {
                    selected -> Icon(Icons.Check, contentDescription = null)
                    favicon != null -> Image(favicon.asImageBitmap(), contentDescription = null, Modifier.size(22.dp))
                    else -> Text(
                        host.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "?",
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        },
        text = {
            Column {
                Text(
                    text = title.ifBlank { host },
                    fontWeight = if (bold) FontWeight.SemiBold else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (note == null) host else "$host · $note",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
    )
}

@Composable
private fun EditBookmarkDialog(bookmark: Bookmark, onConfirm: (Bookmark) -> Unit, onDismiss: () -> Unit) {
    var title by remember { mutableStateOf(bookmark.title) }
    var url by remember { mutableStateOf(bookmark.url) }
    XmdAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.compactDialogWidth(),
        properties = WideDialogProperties,
        title = { Text(stringResource(R.string.bookmarks_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.material3.OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.hint_bookmark_title)) },
                    singleLine = true,
                )
                androidx.compose.material3.OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.hint_url)) },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                shapes = androidx.compose.material3.ButtonDefaults.shapes(),
                enabled = url.isNotBlank(),
                onClick = { onConfirm(bookmark.copy(title = title.trim(), url = url.trim())) },
            ) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = {
            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

@Composable
private fun ConfirmDialog(
    title: String,
    message: String?,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    XmdAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.compactDialogWidth(),
        properties = WideDialogProperties,
        compact = true,
        title = { Text(title) },
        text = message?.let { { Text(it) } },
        confirmButton = {
            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = onConfirm) {
                Text(confirm)
            }
        },
        dismissButton = {
            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}
