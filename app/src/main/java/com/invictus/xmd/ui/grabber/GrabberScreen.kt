package com.invictus.xmd.ui.grabber

import androidx.compose.animation.animateContentSize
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    var filter by remember { mutableStateOf<Kind?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    // Filters (IDM-style): name wildcard, size range, include/exclude, this-site-only, hide duplicates.
    var filtersOpen by remember { mutableStateOf(false) }
    var nameQuery by remember { mutableStateOf("") }
    var minMb by remember { mutableStateOf("") }
    var maxMb by remember { mutableStateOf("") }
    var includeText by remember { mutableStateOf("") }
    var excludeText by remember { mutableStateOf("") }
    var siteOnly by remember { mutableStateOf(false) }
    var hideDupes by remember { mutableStateOf(false) }
    var detectHidden by remember { mutableStateOf(true) }
    var customExts by remember { mutableStateOf(Settings.grabberCustomExts()) }

    val sizes = remember { mutableStateMapOf<String, Long>() }
    val sizeQueue = remember { Channel<Found>(Channel.UNLIMITED) }
    // 4 background workers fill in file sizes (HEAD requests) as results arrive.
    LaunchedEffect(Unit) {
        repeat(4) {
            launch(Dispatchers.IO) {
                for (f in sizeQueue) sizes[f.url] = SiteGrabber.fetchSize(f.url, f.pageUrl)
            }
        }
    }

    fun start() {
        results.clear(); selected.clear(); sizes.clear(); pages = 0; finishedOnce = false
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
        results.filter { f ->
            val size = sizes[f.url] ?: -1L
            (filter == null || f.kind == filter) &&
                nameOk(f.name) && incOk(f.url) && (exc == null || !exc(f.url)) &&
                (!siteOnly || SiteGrabber.hostKey(f.url) == rootHost) &&
                (size < 0 || ((minB <= 0 || size >= minB) && (maxB <= 0 || size <= maxB))) &&
                (!hideDupes || size < 0 || seenKeys.add(f.name.lowercase() + "|" + size))
        }
    }
    val shownUrls = shown.map { it.url }.toSet()
    val host = remember(startUrl) { runCatching { java.net.URI(startUrl).host }.getOrNull() ?: startUrl }
    val colors = MaterialTheme.colorScheme

    Scaffold(
        containerColor = colors.surface,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.grabber_title), fontWeight = FontWeight.SemiBold)
                        Text(host, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.ArrowBack, contentDescription = null) } },
            )
        },
        bottomBar = {
            val count = selected.count { it in shownUrls }
            Surface(color = colors.surfaceContainer, tonalElevation = 2.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.grabber_selected, count),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        enabled = count > 0,
                        onClick = {
                            val links = selected.filter { it in shownUrls }
                            QueueRepository.setLinks(links, pageUrl = startUrl)
                            val queue = QueueRepository.current().associateBy { it.sourceUrl }
                            links.forEach { u -> queue[u]?.let { QueueRepository.markReady(it.id, directUrl = u) } }
                            DownloadService.start(context)
                            onQueued()
                        },
                    ) { Text(stringResource(R.string.grabber_download)) }
                }
            }
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            // Scan controls
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).animateContentSize(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.grabber_depth, depth),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Slider(
                            value = depth.toFloat(),
                            onValueChange = { depth = it.toInt().coerceIn(1, SiteGrabber.MAX_DEPTH) },
                            valueRange = 1f..SiteGrabber.MAX_DEPTH.toFloat(),
                            steps = SiteGrabber.MAX_DEPTH - 2,
                            enabled = !running,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    if (running) {
                        Button(onClick = { job?.cancel() }) { Text(stringResource(R.string.grabber_stop)) }
                    } else {
                        Button(onClick = { start() }) {
                            Text(stringResource(if (finishedOnce) R.string.grabber_rescan else R.string.grabber_scan))
                        }
                    }
                }
                if (running) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                }
                Text(
                    text = if (running) stringResource(R.string.grabber_scanning, pages, SiteGrabber.MAX_PAGES, results.size)
                    else stringResource(R.string.grabber_done, pages, results.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
                if (running && current.isNotBlank()) {
                    Text(current, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            // Type chips
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = filter == null,
                    onClick = { filter = null },
                    label = { Text(stringResource(R.string.grabber_filter_all, results.size)) },
                )
                Kind.values().forEach { k ->
                    val n = results.count { it.kind == k }
                    if (n > 0) {
                        FilterChip(
                            selected = filter == k,
                            onClick = { filter = if (filter == k) null else k },
                            label = { Text(stringResource(kindLabel(k), n)) },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { filtersOpen = !filtersOpen }) {
                    Icon(Icons.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.grabber_filters))
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { shown.forEach { if (it.url !in selected) selected.add(it.url) } }) {
                    Text(stringResource(R.string.grabber_select_all))
                }
                TextButton(onClick = { selected.removeAll { it in shownUrls } }) {
                    Text(stringResource(R.string.grabber_select_none))
                }
            }
            if (filtersOpen) {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = nameQuery, onValueChange = { nameQuery = it }, singleLine = true,
                        label = { Text(stringResource(R.string.grabber_filter_name)) },
                        placeholder = { Text("S01E*.mkv") },
                        modifier = Modifier.fillMaxWidth(),
                    )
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
                    OutlinedTextField(
                        value = customExts, onValueChange = { customExts = it.take(80) }, singleLine = true,
                        label = { Text(stringResource(R.string.grabber_filter_custom_exts)) },
                        placeholder = { Text("srt, ass, txt") },
                        supportingText = { Text(stringResource(R.string.grabber_filter_custom_exts_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.grabber_filter_hidden))
                            Text(stringResource(R.string.grabber_filter_hidden_hint), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        Switch(checked = detectHidden, onCheckedChange = { detectHidden = it })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.grabber_filter_site_only), Modifier.weight(1f))
                        Switch(checked = siteOnly, onCheckedChange = { siteOnly = it })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.grabber_filter_dupes), Modifier.weight(1f))
                        Switch(checked = hideDupes, onCheckedChange = { hideDupes = it })
                    }
                }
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
                LazyColumn(state = rememberLazyListState(), modifier = Modifier.fillMaxSize()) {
                    items(shown, key = { it.url }) { f ->
                        val isSel = f.url in selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { if (isSel) selected.remove(f.url) else selected.add(f.url) }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = isSel, onCheckedChange = null)
                            Spacer(Modifier.width(10.dp))
                            Box(
                                modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(color = colors.secondaryContainer, modifier = Modifier.fillMaxSize()) {}
                                Icon(kindIcon(f.kind), contentDescription = null, modifier = Modifier.size(20.dp), tint = colors.onSecondaryContainer)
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

private fun kindLabel(k: Kind): Int = when (k) {
    Kind.VIDEO -> R.string.grabber_kind_video
    Kind.AUDIO -> R.string.grabber_kind_audio
    Kind.ARCHIVE -> R.string.grabber_kind_archive
    Kind.IMAGE -> R.string.grabber_kind_image
    Kind.OTHER -> R.string.grabber_kind_other
}

private fun kindIcon(k: Kind) = when (k) {
    Kind.VIDEO -> Icons.Video
    Kind.AUDIO -> Icons.Music
    Kind.ARCHIVE -> Icons.Archive
    Kind.IMAGE -> Icons.Image
    Kind.OTHER -> Icons.Description
}
