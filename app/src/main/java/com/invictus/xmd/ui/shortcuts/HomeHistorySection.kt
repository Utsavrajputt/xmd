package com.invictus.xmd.ui.shortcuts

import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.Image
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.invictus.xmd.R
import com.invictus.xmd.database.entities.HistoryEntry
import com.invictus.xmd.database.entities.QueueItem
import com.invictus.xmd.domain.download.ItemStatus
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.repository.HistoryRepository
import com.invictus.xmd.repository.QueueRepository
import com.invictus.xmd.repository.ShortcutRepository
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons
import com.invictus.xmd.ui.theme.XmdShapes
import com.invictus.xmd.utils.FaviconLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** What the Home history block can ask the browser to do. */
class HomeHistoryActions(
    val onOpen: (String) -> Unit,
    val onOpenInNewTab: (String) -> Unit,
    val onShowAll: () -> Unit,
)

/**
 * Firefox-style blocks under the speed dial: Recently visited (cards), Most visited (chips) and
 * Recent downloads. Each section and the whole block can be switched off in Browser settings;
 * a section with nothing to show is simply skipped.
 */
@Composable
fun HomeHistoryBlock(actions: HomeHistoryActions, modifier: Modifier = Modifier) {
    // Settings live in another screen: re-read them whenever the browser comes back to the front.
    var tick by remember { mutableStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val master = remember(tick) { Settings.homeSection(Settings.HOME_MASTER) }
    if (!master) return
    val showRecent = remember(tick) { Settings.homeSection(Settings.HOME_RECENT) }
    val showMost = remember(tick) { Settings.homeSection(Settings.HOME_MOST) }
    val showDownloads = remember(tick) { Settings.homeSection(Settings.HOME_DOWNLOADS) }

    val history by HistoryRepository.siteEntries.collectAsState()
    val queue by QueueRepository.items.collectAsState()

    val recent = remember(history) { history.filter { it.url.startsWith("http") }.take(12) }
    val most = remember(history) {
        history.filter { it.url.startsWith("http") }
            .groupBy { hostOf(it.url) }
            .filterKeys { it.isNotBlank() }
            .map { (host, list) -> Triple(host, list.sumOf { it.visitCount }, list.first().url) }
            .filter { it.second >= 2 }
            .sortedByDescending { it.second }
            .take(8)
    }
    val downloads = remember(queue) {
        queue.filter { it.status == ItemStatus.DONE && !it.filePath.isNullOrBlank() }
            .sortedByDescending { it.downloadFinishedAtMs }
            .take(4)
    }

    Column(modifier = modifier.fillMaxWidth().padding(top = 8.dp)) {
        if (showRecent && recent.isNotEmpty()) {
            SectionHeader(
                title = stringResource(R.string.home_recently_visited),
                action = stringResource(R.string.home_show_all),
                onAction = actions.onShowAll,
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(recent, key = { it.id }) { e -> RecentCard(e, actions) }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (showMost && most.isNotEmpty()) {
            SectionHeader(title = stringResource(R.string.home_most_visited))
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(most, key = { it.first }) { (host, count, url) ->
                    MostVisitedChip(host, count, url, actions)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (showDownloads && downloads.isNotEmpty()) {
            SectionHeader(title = stringResource(R.string.home_recent_downloads))
            Column(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .clip(XmdShapes.M)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f))
                    .padding(vertical = 4.dp),
            ) { downloads.forEach { DownloadRow(it) } }
        }
    }
}

@Composable
private fun SectionHeader(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(4.dp).height(14.dp).background(MaterialTheme.colorScheme.primary))
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            modifier = Modifier.weight(1f),
        )
        if (action != null) {
            Text(
                text = action,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                modifier = Modifier.clickable(onClick = onAction).padding(6.dp),
            )
        }
    }
}

private fun hostOf(url: String): String =
    (runCatching { java.net.URI(url).host }.getOrNull() ?: "").removePrefix("www.")

@Composable
private fun rememberFavicon(url: String): androidx.compose.runtime.State<android.graphics.Bitmap?> {
    val state = remember(url) { mutableStateOf<android.graphics.Bitmap?>(FaviconLoader.peek(url)) }
    LaunchedEffect(url) {
        val loaded = withContext(Dispatchers.IO) { FaviconLoader.load(url, fast = true) ?: FaviconLoader.peek(url) }
        if (loaded != null) state.value = loaded
    }
    return state
}

@Composable
private fun FaviconBadge(url: String, size: androidx.compose.ui.unit.Dp) {
    val bmp by rememberFavicon(url)
    val host = remember(url) { hostOf(url) }
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = when (kotlin.math.abs(host.hashCode()) % 3) {
        0 -> scheme.primaryContainer to scheme.onPrimaryContainer
        1 -> scheme.secondaryContainer to scheme.onSecondaryContainer
        else -> scheme.tertiaryContainer to scheme.onTertiaryContainer
    }
    Box(
        modifier = Modifier.size(size).clip(CircleShape).background(if (bmp == null) bg else scheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b != null) {
            Image(
                bitmap = b.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(size * 0.62f),
            )
        } else {
            Text(
                text = host.firstOrNull()?.uppercase() ?: "?",
                color = fg,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.42f).sp,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentCard(entry: HistoryEntry, actions: HomeHistoryActions) {
    val haptic = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    Box {
        Column(
            modifier = Modifier
                .width(148.dp)
                .clip(XmdShapes.M)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f))
                .combinedClickable(
                    onClick = { actions.onOpen(entry.url) },
                    onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
                )
                .padding(12.dp),
        ) {
            FaviconBadge(entry.url, 36.dp)
            Spacer(Modifier.height(10.dp))
            Text(
                text = entry.title.ifBlank { hostOf(entry.url) },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = hostOf(entry.url),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HistoryMenu(menu, { menu = false }, entry.title, entry.url, actions, removable = entry)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MostVisitedChip(host: String, count: Int, url: String, actions: HomeHistoryActions) {
    val haptic = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    val origin = remember(url) { runCatching { java.net.URI(url).let { "${it.scheme}://${it.host}/" } }.getOrDefault(url) }
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(XmdShapes.M)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f))
                .combinedClickable(
                    onClick = { actions.onOpen(origin) },
                    onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
                )
                .padding(start = 8.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        ) {
            FaviconBadge(origin, 28.dp)
            Spacer(Modifier.width(8.dp))
            Column {
                Text(host, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(
                    stringResource(R.string.home_visits_count, count),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        HistoryMenu(menu, { menu = false }, host, origin, actions, removable = null)
    }
}

@Composable
private fun HistoryMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    title: String,
    url: String,
    actions: HomeHistoryActions,
    removable: HistoryEntry?,
) {
    val clipboard = LocalClipboardManager.current
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.home_menu_open_new_tab)) },
            onClick = { onDismiss(); actions.onOpenInNewTab(url) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.home_menu_add_shortcut)) },
            onClick = { onDismiss(); ShortcutRepository.add(title, url) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.home_menu_copy_link)) },
            onClick = { onDismiss(); clipboard.setText(AnnotatedString(url)) },
        )
        if (removable != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.home_menu_remove), color = MaterialTheme.colorScheme.error) },
                onClick = { onDismiss(); HistoryRepository.remove(removable) },
            )
        }
    }
}

@Composable
private fun DownloadRow(item: QueueItem) {
    val context = LocalContext.current
    val name = item.fileName ?: item.filePath?.let { File(it).name } ?: item.sourceUrl
    val size = remember(item.bytesDone, item.bytesTotal) {
        android.text.format.Formatter.formatShortFileSize(context, maxOf(item.bytesDone, item.bytesTotal))
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { openDownloaded(context, item) }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Box(
            modifier = Modifier.size(36.dp).clip(XmdShapes.S).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Download, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(size, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun openDownloaded(context: Context, item: QueueItem) {
    val file = item.filePath?.let { File(it) }
    if (file == null || !file.exists()) {
        Toast.makeText(context, R.string.open_file_missing, Toast.LENGTH_SHORT).show()
        return
    }
    try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.action_open)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        Toast.makeText(context, R.string.open_file_no_app, Toast.LENGTH_SHORT).show()
    }
}
