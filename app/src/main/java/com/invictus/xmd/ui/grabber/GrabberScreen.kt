package com.invictus.xmd.ui.grabber

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.invictus.xmd.domain.grabber.GrabberZip
import com.invictus.xmd.R
import com.invictus.xmd.domain.grabber.SiteGrabber
import com.invictus.xmd.domain.grabber.SiteGrabber.Found
import com.invictus.xmd.domain.grabber.SiteGrabber.Kind
import com.invictus.xmd.repository.QueueRepository
import com.invictus.xmd.service.DownloadService
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.utils.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

private enum class SortBy { FOUND, NAME_AZ, NAME_ZA, SIZE_DESC, SIZE_ASC, TYPE }
private enum class GroupBy { NONE, PAGE, FOLDER }

private sealed interface GrabRow {
    data class Header(val key: String, val title: String, val files: List<Found>, val collapsed: Boolean) : GrabRow
    data class File(val f: Found) : GrabRow
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GrabberScreen(
    startUrl: String,
    postToMain: (Runnable) -> Unit,
    onBack: () -> Unit,
    onQueued: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val results = remember { mutableStateListOf<Found>() }
    val selected = remember { mutableStateListOf<String>() }
    var depth by remember { mutableIntStateOf(1) }
    var running by remember { mutableStateOf(false) }
    var pages by remember { mutableIntStateOf(0) }
    var current by remember { mutableStateOf("") }
    var finishedOnce by remember { mutableStateOf(false) }
    val kinds = remember { mutableStateListOf<Kind>() } // empty = all types
    var job by remember { mutableStateOf<Job?>(null) }

    var scopeOnly by remember { mutableStateOf(true) }
    var sortBy by remember { mutableStateOf(SortBy.FOUND) }
    var groupBy by remember { mutableStateOf(GroupBy.NONE) }
    var menuOpen by remember { mutableStateOf(false) }
    val collapsed = remember { mutableStateListOf<String>() }

    var sheetOpen by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var nameQuery by remember { mutableStateOf("") }
    var minMb by remember { mutableStateOf("") }
    var maxMb by remember { mutableStateOf("") }
    var includeText by remember { mutableStateOf("") }
    var excludeText by remember { mutableStateOf("") }
    var siteOnly by remember { mutableStateOf(false) }
    var hideDupes by remember { mutableStateOf(false) }
    var detectHidden by remember { mutableStateOf(true) }
    var customExts by remember { mutableStateOf(Settings.grabberCustomExts()) }

    val host = remember(startUrl) { runCatching { java.net.URI(startUrl).host }.getOrNull() ?: startUrl }
    val scopeDir = remember(startUrl) { SiteGrabber.scopeDirOf(startUrl) }
    val scopeLabel = remember(startUrl) { host.removePrefix("www.") + scopeDir }

    // Optional zip packing of the queued files.
    var zipOn by remember { mutableStateOf(false) }
    var zipName by remember { mutableStateOf(host.removePrefix("www.").replace('.', '_')) }
    var zipDelete by remember { mutableStateOf(false) }

    val sizes = remember { mutableStateMapOf<String, Long>() }
    val sizeQueue = remember { Channel<Found>(Channel.UNLIMITED) }
    LaunchedEffect(Unit) {
        repeat(4) {
            launch(Dispatchers.IO) {
                for (f in sizeQueue) sizes[f.url] = SiteGrabber.fetchSize(f.url, f.pageUrl)
            }
        }
    }

    fun start() {
        results.clear(); selected.clear(); sizes.clear(); collapsed.clear(); pages = 0; finishedOnce = false
        running = true
        val extras = customExts.split(',', ' ').map { it.trim().trimStart('.').lowercase() }.filter { it.isNotEmpty() }.toSet()
        Settings.setGrabberCustomExts(extras.joinToString(","))
        job = scope.launch {
            try {
                SiteGrabber.crawl(
                    startUrl, depth,
                    onFound = { f -> postToMain(Runnable { results.add(f); selected.add(f.url); sizeQueue.trySend(f) }) },
                    onProgress = { p -> postToMain(Runnable { pages = p.pages; current = p.current }) },
                    extraExts = extras,
                    detectHidden = detectHidden,
                    scopeOnly = scopeOnly,
                )
            } catch (_: CancellationException) {
            } finally {
                running = false
                finishedOnce = true
            }
        }
    }

    LaunchedEffect(Unit) { start() }
    DisposableEffect(Unit) { onDispose { job?.cancel(); sizeQueue.close() } }

    val rootHost = remember(startUrl) { SiteGrabber.hostKey(startUrl) }
    val shown = run {
        val nameOk = SiteGrabber.matcher(nameQuery)
        val incOk = SiteGrabber.matcher(includeText)
        val exc = excludeText.trim().takeIf { it.isNotEmpty() }?.let { SiteGrabber.matcher(it) }
        val minB = (minMb.toDoubleOrNull() ?: 0.0) * 1_048_576
        val maxB = (maxMb.toDoubleOrNull() ?: 0.0) * 1_048_576
        val seenKeys = HashSet<String>()
        val filtered = results.filter { f ->
            val size = sizes[f.url] ?: -1L
            (kinds.isEmpty() || f.kind in kinds) &&
                nameOk(f.name) && incOk(f.url) && (exc == null || !exc(f.url)) &&
                (!siteOnly || SiteGrabber.hostKey(f.url) == rootHost) &&
                (size < 0 || ((minB <= 0 || size >= minB) && (maxB <= 0 || size <= maxB))) &&
                (!hideDupes || size < 0 || seenKeys.add(f.name.lowercase() + "|" + size))
        }
        when (sortBy) {
            SortBy.FOUND -> filtered
            SortBy.NAME_AZ -> filtered.sortedBy { it.name.lowercase() }
            SortBy.NAME_ZA -> filtered.sortedByDescending { it.name.lowercase() }
            SortBy.SIZE_DESC -> filtered.sortedByDescending { sizes[it.url] ?: -1L }
            SortBy.SIZE_ASC -> filtered.sortedBy { sizes[it.url]?.takeIf { s -> s > 0 } ?: Long.MAX_VALUE }
            SortBy.TYPE -> filtered.sortedWith(compareBy({ it.kind.ordinal }, { it.ext }, { it.name.lowercase() }))
        }
    }
    val shownUrls = shown.map { it.url }.toSet()
    val allImages = shown.isNotEmpty() && shown.all { it.kind == Kind.IMAGE }
    val colors = MaterialTheme.colorScheme

    val rows: List<GrabRow> = run {
        if (groupBy == GroupBy.NONE) shown.map { GrabRow.File(it) } else {
            val groups = LinkedHashMap<String, MutableList<Found>>()
            shown.forEach { f -> groups.getOrPut(groupKey(f, groupBy)) { mutableListOf() } += f }
            buildList {
                groups.forEach { (k, list) ->
                    val isCollapsed = k in collapsed
                    add(GrabRow.Header(k, k, list, isCollapsed))
                    if (!isCollapsed) list.forEach { add(GrabRow.File(it)) }
                }
            }
        }
    }

    fun toggle(url: String) { if (url in selected) selected.remove(url) else selected.add(url) }

    val activeFilters = listOf(
        minMb.isNotBlank() || maxMb.isNotBlank(),
        includeText.isNotBlank(),
        excludeText.isNotBlank(),
        siteOnly,
        hideDupes,
        groupBy != GroupBy.NONE,
    ).count { it }

    Scaffold(
        containerColor = colors.surface,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.grabber_title), fontWeight = FontWeight.SemiBold)
                        Text(scopeLabel, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.ArrowBack, contentDescription = null) } },
                actions = {
                    IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) nameQuery = "" }) {
                        Icon(if (searchOpen) Icons.Close else Icons.Search, contentDescription = stringResource(R.string.grabber_search_hint))
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Sort, contentDescription = stringResource(R.string.grabber_sort_title)) }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            SortBy.values().forEach { opt ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(sortLabel(opt))) },
                                    leadingIcon = { if (sortBy == opt) Icon(Icons.Check, contentDescription = null, modifier = Modifier.size(18.dp)) else Spacer(Modifier.size(18.dp)) },
                                    onClick = { sortBy = opt; menuOpen = false },
                                )
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            val chosen = shown.filter { it.url in selected }
            val count = chosen.size
            val totalBytes = chosen.sumOf { (sizes[it.url] ?: 0L).coerceAtLeast(0L) }
            Surface(color = colors.surfaceContainer, tonalElevation = 3.dp, shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp).animateContentSize()) {
                    if (zipOn) {
                        OutlinedTextField(
                            value = zipName, onValueChange = { zipName = it.take(80) }, singleLine = true,
                            label = { Text(stringResource(R.string.grabber_zip_name)) },
                            suffix = { Text(".zip") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            Modifier.fillMaxWidth().clickable { zipDelete = !zipDelete },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = zipDelete, onCheckedChange = { zipDelete = it })
                            Text(stringResource(R.string.grabber_zip_delete), style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.grabber_selected, count),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (totalBytes > 0) {
                                Text(formatBytes(totalBytes), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                        }
                        FilterChip(
                            selected = zipOn,
                            onClick = { zipOn = !zipOn },
                            leadingIcon = { Icon(Icons.Archive, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("ZIP") },
                        )
                        Spacer(Modifier.width(10.dp))
                        Button(
                            enabled = count > 0,
                            modifier = Modifier.height(48.dp),
                            onClick = {
                                val links = chosen.map { it.url }
                                QueueRepository.setLinks(links, pageUrl = startUrl)
                                val queue = QueueRepository.current().filter { it.sourceUrl in links }
                                val byUrl = queue.associateBy { it.sourceUrl }
                                links.forEach { u -> byUrl[u]?.let { QueueRepository.markReady(it.id, directUrl = u) } }
                                if (zipOn) GrabberZip.register(context, zipName, zipDelete, queue.map { it.id })
                                DownloadService.start(context)
                                onQueued()
                            },
                        ) {
                            Icon(Icons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.grabber_download))
                        }
                    }
                }
            }
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            // Slim scan status: one line + thin progress, no big card.
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (running) stringResource(R.string.grabber_scanning, pages, SiteGrabber.MAX_PAGES, results.size)
                        else stringResource(R.string.grabber_done, pages, results.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (running) {
                    TextButton(onClick = { job?.cancel() }) { Text(stringResource(R.string.grabber_stop)) }
                } else {
                    TextButton(onClick = { start() }) { Text(stringResource(if (finishedOnce) R.string.grabber_rescan else R.string.grabber_scan)) }
                }
            }
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))

            if (searchOpen) {
                val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                OutlinedTextField(
                    value = nameQuery,
                    onValueChange = { nameQuery = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.grabber_search_hint)) },
                    leadingIcon = { Icon(Icons.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).focusRequester(focus),
                )
            }

            // One row: Filters button + type chips (multi-select, with counts)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = activeFilters > 0,
                    onClick = { sheetOpen = true },
                    leadingIcon = { Icon(Icons.Tune, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.grabber_filters) + if (activeFilters > 0) " · $activeFilters" else "") },
                )
                FilterChip(
                    selected = kinds.isEmpty(),
                    onClick = { kinds.clear() },
                    label = { Text(stringResource(R.string.grabber_filter_all, results.size)) },
                )
                Kind.values().forEach { k ->
                    val n = results.count { it.kind == k }
                    if (n > 0) {
                        FilterChip(
                            selected = k in kinds,
                            onClick = { if (k in kinds) kinds.remove(k) else kinds.add(k) },
                            leadingIcon = { Icon(kindIcon(k), contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text(stringResource(kindLabel(k), n)) },
                        )
                    }
                }
            }

            // Selection line: "12 of 340" + a single Select all / None toggle
            val allShownSelected = shown.isNotEmpty() && shown.all { it.url in selected }
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.grabber_results_count, shown.count { it.url in selected }, shown.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = shown.isNotEmpty(),
                    onClick = {
                        if (allShownSelected) selected.removeAll { it in shownUrls }
                        else shown.forEach { if (it.url !in selected) selected.add(it.url) }
                    },
                ) { Text(stringResource(if (allShownSelected) R.string.grabber_select_none else R.string.grabber_select_all)) }
            }
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))

            if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(if (running) R.string.grabber_looking else R.string.grabber_empty),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(32.dp),
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (allImages) 3 else 1),
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(if (allImages) 4.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(if (allImages) 4.dp else 0.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = if (allImages) 8.dp else 0.dp, vertical = 4.dp),
                ) {
                    gridItems(
                        rows,
                        key = { if (it is GrabRow.Header) "h:" + it.key else "f:" + (it as GrabRow.File).f.url },
                        span = { if (it is GrabRow.Header || !allImages) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                    ) { row ->
                        when (row) {
                            is GrabRow.Header -> {
                                val urls = row.files.map { it.url }
                                val allSel = urls.isNotEmpty() && urls.all { it in selected }
                                Row(
                                    Modifier.fillMaxWidth()
                                        .background(colors.surfaceContainerLow)
                                        .clickable { if (row.key in collapsed) collapsed.remove(row.key) else collapsed.add(row.key) }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Folder, contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.primary)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(row.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            stringResource(R.string.grabber_group_count, row.files.size) + if (row.collapsed) "  ▸" else "  ▾",
                                            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                                        )
                                    }
                                    Checkbox(
                                        checked = allSel,
                                        onCheckedChange = { c -> if (c) urls.forEach { if (it !in selected) selected.add(it) } else selected.removeAll { it in urls.toSet() } },
                                    )
                                }
                            }
                            is GrabRow.File -> {
                                val f = row.f
                                val isSel = f.url in selected
                                if (allImages) {
                                    Box(
                                        Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                                            .background(colors.surfaceContainerHigh)
                                            .then(if (isSel) Modifier.border(BorderStroke(2.5.dp, colors.primary), RoundedCornerShape(12.dp)) else Modifier)
                                            .clickable { toggle(f.url) },
                                    ) {
                                        Thumb(f, Modifier.fillMaxSize())
                                        Box(
                                            Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp).clip(CircleShape)
                                                .background(if (isSel) colors.primary else Color.Black.copy(alpha = 0.35f)),
                                            contentAlignment = Alignment.Center,
                                        ) { if (isSel) Icon(Icons.Check, contentDescription = null, modifier = Modifier.size(14.dp), tint = colors.onPrimary) }
                                        Text(
                                            text = f.ext.uppercase() + (sizes[f.url]?.takeIf { it > 0 }?.let { " · " + formatBytes(it) } ?: ""),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White,
                                            maxLines = 1,
                                            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                                                .background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(if (isSel) colors.primaryContainer.copy(alpha = 0.25f) else Color.Transparent)
                                            .clickable { toggle(f.url) }
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = isSel, onCheckedChange = null)
                                        Spacer(Modifier.width(10.dp))
                                        Box(
                                            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(colors.secondaryContainer),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (f.kind == Kind.IMAGE) Thumb(f, Modifier.fillMaxSize())
                                            else Icon(kindIcon(f.kind), contentDescription = null, modifier = Modifier.size(22.dp), tint = colors.onSecondaryContainer)
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                text = f.ext.uppercase() + (sizes[f.url]?.takeIf { it > 0 }?.let { "  •  " + formatBytes(it) } ?: "") + "  •  " + (runCatching { java.net.URI(f.url).host }.getOrNull()?.removePrefix("www.") ?: ""),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (sheetOpen) {
        ModalBottomSheet(onDismissRequest = { sheetOpen = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.grabber_filters), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        minMb = ""; maxMb = ""; includeText = ""; excludeText = ""
                        siteOnly = false; hideDupes = false; groupBy = GroupBy.NONE; collapsed.clear()
                    }, enabled = activeFilters > 0) { Text(stringResource(R.string.grabber_reset)) }
                }

                SheetTitle(stringResource(R.string.grabber_group_title))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GroupBy.values().forEach { opt ->
                        FilterChip(
                            selected = groupBy == opt,
                            onClick = { groupBy = opt; collapsed.clear() },
                            label = { Text(stringResource(groupLabel(opt))) },
                        )
                    }
                }

                SheetTitle(stringResource(R.string.grabber_section_filter))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = minMb, onValueChange = { minMb = it.filter { c -> c.isDigit() || c == '.' } }, singleLine = true,
                        label = { Text(stringResource(R.string.grabber_filter_min_mb)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = maxMb, onValueChange = { maxMb = it.filter { c -> c.isDigit() || c == '.' } }, singleLine = true,
                        label = { Text(stringResource(R.string.grabber_filter_max_mb)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = includeText, onValueChange = { includeText = it }, singleLine = true,
                    label = { Text(stringResource(R.string.grabber_filter_include)) },
                    placeholder = { Text("/season1/, *.cdn.com*") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = excludeText, onValueChange = { excludeText = it }, singleLine = true,
                    label = { Text(stringResource(R.string.grabber_filter_exclude)) },
                    placeholder = { Text("/thumbs/, *sample*") },
                    modifier = Modifier.fillMaxWidth(),
                )
                SheetSwitch(stringResource(R.string.grabber_filter_site_only), null, siteOnly) { siteOnly = it }
                SheetSwitch(stringResource(R.string.grabber_filter_dupes), null, hideDupes) { hideDupes = it }

                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                SheetTitle(stringResource(R.string.grabber_section_scan))
                Text(stringResource(R.string.grabber_depth, depth), style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = depth.toFloat(),
                    onValueChange = { depth = it.toInt().coerceIn(1, SiteGrabber.MAX_DEPTH) },
                    valueRange = 1f..SiteGrabber.MAX_DEPTH.toFloat(),
                    steps = SiteGrabber.MAX_DEPTH - 2,
                    enabled = !running,
                )
                SheetSwitch(stringResource(R.string.grabber_scope_title), stringResource(R.string.grabber_scope_hint, scopeLabel), scopeOnly, !running) { scopeOnly = it }
                SheetSwitch(stringResource(R.string.grabber_filter_hidden), stringResource(R.string.grabber_filter_hidden_hint), detectHidden, !running) { detectHidden = it }
                OutlinedTextField(
                    value = customExts, onValueChange = { customExts = it.take(80) }, singleLine = true,
                    label = { Text(stringResource(R.string.grabber_filter_custom_exts)) },
                    placeholder = { Text("srt, ass, txt") },
                    supportingText = { Text(stringResource(R.string.grabber_filter_custom_exts_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    enabled = !running,
                    onClick = { sheetOpen = false; start() },
                ) { Text(stringResource(R.string.grabber_apply_rescan)) }
            }
        }
    }
}

@Composable
private fun SheetTitle(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun SheetSwitch(title: String, hint: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (hint != null) Text(hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** Lazy photo preview; falls back to the type icon until/unless it can be decoded. */
@Composable
private fun Thumb(f: Found, modifier: Modifier) {
    val bmp by produceState<ImageBitmap?>(null, f.url) {
        value = withContext(Dispatchers.IO) { SiteGrabber.thumb(f.url, f.pageUrl)?.asImageBitmap() }
    }
    val b = bmp
    if (b != null) {
        Image(bitmap = b, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(Icons.Image, contentDescription = null, modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
        }
    }
}

private fun groupKey(f: Found, g: GroupBy): String = when (g) {
    GroupBy.PAGE -> runCatching { java.net.URI(f.pageUrl).let { it.host.orEmpty().removePrefix("www.") + it.path.orEmpty().ifEmpty { "/" } } }.getOrDefault(f.pageUrl)
    GroupBy.FOLDER -> runCatching { java.net.URI(f.url).let { it.host.orEmpty().removePrefix("www.") + it.path.orEmpty().substringBeforeLast('/', "").ifEmpty { "" } + "/" } }.getOrDefault("/")
    GroupBy.NONE -> ""
}

private fun sortLabel(s: SortBy): Int = when (s) {
    SortBy.FOUND -> R.string.grabber_sort_found
    SortBy.NAME_AZ -> R.string.grabber_sort_name_az
    SortBy.NAME_ZA -> R.string.grabber_sort_name_za
    SortBy.SIZE_DESC -> R.string.grabber_sort_size_desc
    SortBy.SIZE_ASC -> R.string.grabber_sort_size_asc
    SortBy.TYPE -> R.string.grabber_sort_type
}

private fun groupLabel(g: GroupBy): Int = when (g) {
    GroupBy.NONE -> R.string.grabber_group_none
    GroupBy.PAGE -> R.string.grabber_group_page
    GroupBy.FOLDER -> R.string.grabber_group_folder
}

private fun kindLabel(k: Kind): Int = when (k) {
    Kind.IMAGE -> R.string.grabber_kind_image
    Kind.VIDEO -> R.string.grabber_kind_video
    Kind.DOCUMENT -> R.string.grabber_kind_document
    Kind.AUDIO -> R.string.grabber_kind_audio
    Kind.ARCHIVE -> R.string.grabber_kind_archive_only
    Kind.OTHER -> R.string.grabber_kind_other
}

private fun kindIcon(k: Kind) = when (k) {
    Kind.IMAGE -> Icons.Image
    Kind.VIDEO -> Icons.Video
    Kind.DOCUMENT -> Icons.Document
    Kind.AUDIO -> Icons.Music
    Kind.ARCHIVE -> Icons.Archive
    Kind.OTHER -> Icons.Link
}
