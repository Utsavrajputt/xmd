package com.invictus.xmd.ui.settings

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.invictus.xmd.BuildConfig
import com.invictus.xmd.R
import com.invictus.xmd.ui.icons.AppIcon
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons

/** One searchable setting: its label, the category it lives in, and the screen to open. */
internal data class SettingsSearchEntry(
    @StringRes val title: Int,
    @StringRes val category: Int,
    val route: String,
    @StringRes val hint: Int? = null,
    val requiresYoutube: Boolean = false,
)

private data class ResolvedEntry(
    val entry: SettingsSearchEntry,
    val title: String,
    val category: String,
    val hint: String?,
)

private typealias E = SettingsSearchEntry

private val CAT_APPEARANCE = R.string.settings_category_appearance
private val CAT_CONNECTIONS = R.string.settings_category_connections
private val CAT_BROWSER = R.string.settings_category_browser
private val CAT_DOWNLOADS = R.string.settings_category_downloads
private val CAT_YOUTUBE = R.string.settings_category_youtube
private val CAT_PROFILE = R.string.settings_profile_title

/** Static index of settings -- one row per user-facing setting, pointing at its owning screen. */
internal val settingsSearchIndex: List<SettingsSearchEntry> = listOf(
    // Appearance
    E(R.string.settings_dark_mode, CAT_APPEARANCE, Route.APPEARANCE, R.string.settings_dark_mode_hint),
    E(R.string.settings_amoled_mode, CAT_APPEARANCE, Route.APPEARANCE, R.string.settings_amoled_mode_hint),
    E(R.string.settings_wallpaper_title, CAT_APPEARANCE, Route.APPEARANCE, R.string.settings_wallpaper_hint),
    E(R.string.settings_app_icon_title, CAT_APPEARANCE, Route.APPEARANCE, R.string.settings_app_icon_hint),
    // Connections
    E(R.string.conn_mode_title, CAT_CONNECTIONS, Route.CONNECTIONS),
    E(R.string.conn_speed_title, CAT_CONNECTIONS, Route.CONNECTIONS, R.string.conn_speed_hint),
    E(R.string.conn_concurrent_title, CAT_CONNECTIONS, Route.CONNECTIONS, R.string.conn_concurrent_hint),
    // Browser
    E(R.string.settings_search_engine, CAT_BROWSER, Route.BROWSER, R.string.settings_search_engine_hint),
    E(R.string.settings_home_page, CAT_BROWSER, Route.BROWSER),
    E(R.string.settings_force_dark, CAT_BROWSER, Route.BROWSER, R.string.settings_force_dark_hint),
    E(R.string.settings_background_playback, CAT_BROWSER, Route.BROWSER, R.string.settings_background_playback_hint),
    E(R.string.settings_pip, CAT_BROWSER, Route.BROWSER, R.string.settings_pip_hint),
    E(R.string.settings_bottom_bar, CAT_BROWSER, Route.BROWSER, R.string.settings_bottom_bar_hint),
    E(R.string.settings_bottom_bar_autohide_title, CAT_BROWSER, Route.BROWSER),
    E(R.string.settings_nav_buttons, CAT_BROWSER, Route.BROWSER, R.string.settings_nav_buttons_hint),
    E(R.string.settings_toolbar_title, CAT_BROWSER, Route.BROWSER),
    E(R.string.settings_media_button_in_toolbar, CAT_BROWSER, Route.BROWSER, R.string.settings_media_button_in_toolbar_sub),
    E(R.string.settings_sniff_ignored_title, CAT_BROWSER, Route.BROWSER),
    E(R.string.settings_adblock_title, CAT_BROWSER, Route.ADBLOCK),
    E(R.string.settings_adblock_switch_title, R.string.settings_adblock_title, Route.ADBLOCK, R.string.settings_adblock_switch_subtitle),
    E(R.string.settings_adblock_cosmetic_title, R.string.settings_adblock_title, Route.ADBLOCK, R.string.settings_adblock_cosmetic_subtitle),
    E(R.string.settings_adblock_scriptlets_title, R.string.settings_adblock_title, Route.ADBLOCK, R.string.settings_adblock_scriptlets_subtitle),
    E(R.string.settings_adblock_update_title, R.string.settings_adblock_title, Route.ADBLOCK),
    E(R.string.settings_adblock_wifi_only_title, R.string.settings_adblock_title, Route.ADBLOCK, R.string.settings_adblock_wifi_only_subtitle),
    E(R.string.settings_adblock_add_list_title, R.string.settings_adblock_title, Route.ADBLOCK, R.string.settings_adblock_add_list_subtitle),
    E(R.string.settings_adblock_rules_title, R.string.settings_adblock_title, Route.ADBLOCK_RULES),
    // Downloads
    E(R.string.settings_wifi_only, CAT_DOWNLOADS, Route.DOWNLOADS, R.string.settings_wifi_only_hint),
    E(R.string.settings_turbo_mode, CAT_DOWNLOADS, Route.DOWNLOADS, R.string.settings_turbo_mode_hint),
    E(R.string.settings_auto_retry, CAT_DOWNLOADS, Route.DOWNLOADS, R.string.settings_auto_retry_hint),
    E(R.string.settings_data_limit, CAT_DOWNLOADS, Route.DOWNLOADS, R.string.settings_data_limit_hint),
    E(R.string.settings_download_scheduler, CAT_DOWNLOADS, Route.DOWNLOADS, R.string.settings_download_scheduler_hint),
    E(R.string.schedule_quiet_hours, CAT_DOWNLOADS, Route.DOWNLOADS),
    E(R.string.settings_allow_exact_alarms, CAT_DOWNLOADS, Route.DOWNLOADS, R.string.settings_allow_exact_alarms_hint),
    E(R.string.settings_show_name_folders, CAT_DOWNLOADS, Route.CATEGORIES, R.string.settings_show_name_folders_hint),
    E(R.string.settings_disable_categorization, CAT_DOWNLOADS, Route.CATEGORIES, R.string.settings_disable_categorization_hint),
    E(R.string.settings_categories_title, CAT_DOWNLOADS, Route.DOWNLOADS, R.string.settings_categories_row_hint),
    E(R.string.settings_clean_names, CAT_DOWNLOADS, Route.CATEGORIES, R.string.settings_clean_names_hint),
    E(R.string.settings_notification_opens_downloads, CAT_DOWNLOADS, Route.DOWNLOADS, R.string.settings_notification_opens_downloads_hint),
    E(R.string.settings_show_transfer_banner, CAT_DOWNLOADS, Route.DOWNLOADS, R.string.settings_show_transfer_banner_hint),
    E(R.string.settings_language_title, CAT_APPEARANCE, Route.APPEARANCE, R.string.settings_language_system),
    // YouTube
    E(R.string.settings_ytdlp_title, CAT_YOUTUBE, Route.YOUTUBE, requiresYoutube = true),
    E(R.string.settings_default_quality, CAT_YOUTUBE, Route.YOUTUBE, requiresYoutube = true),
    E(R.string.settings_audio_format_title, CAT_YOUTUBE, Route.YOUTUBE, requiresYoutube = true),
    E(R.string.settings_video_preset_title, CAT_YOUTUBE, Route.YOUTUBE, requiresYoutube = true),
    E(R.string.settings_download_dialog_title, CAT_YOUTUBE, Route.YOUTUBE, requiresYoutube = true),
    E(R.string.settings_subtitles_title, CAT_YOUTUBE, Route.YOUTUBE, R.string.settings_subtitles_default_hint, requiresYoutube = true),
    E(R.string.settings_subtitles_auto, CAT_YOUTUBE, Route.YOUTUBE, R.string.settings_subtitles_auto_hint, requiresYoutube = true),
    E(R.string.settings_sponsorblock_title, CAT_YOUTUBE, Route.YOUTUBE, R.string.settings_sponsorblock_default_hint, requiresYoutube = true),
    E(R.string.settings_move_sb_subs_advanced, CAT_YOUTUBE, Route.YOUTUBE, R.string.settings_move_sb_subs_advanced_hint, requiresYoutube = true),
    // Storage
    E(R.string.storage_caches, R.string.settings_storage_title, Route.STORAGE),
    E(R.string.storage_browser_cache, R.string.settings_storage_title, Route.STORAGE),
    E(R.string.storage_network_cache, R.string.settings_storage_title, Route.STORAGE),
    E(R.string.storage_temporary, R.string.settings_storage_title, Route.STORAGE),
    E(R.string.storage_leftover_partials, R.string.settings_storage_title, Route.STORAGE),
    E(R.string.storage_clear_all, R.string.settings_storage_title, Route.STORAGE),
    // Profile / GitHub
    E(R.string.settings_profile_edit_title, CAT_PROFILE, Route.PROFILE),
    E(R.string.github_auto_backup_title, R.string.github_title, Route.GITHUB, R.string.github_auto_backup_subtitle),
    E(R.string.github_history_restore_title, R.string.github_title, Route.GITHUB),
    E(R.string.github_inbox_enabled_title, R.string.github_title, Route.GITHUB, R.string.github_inbox_enabled_subtitle),
    // About
    E(R.string.about_libraries_title, R.string.settings_category_about, Route.LIBRARIES),
)

private fun routeIcon(route: String): AppIcon = when (route) {
    Route.APPEARANCE -> Icons.Palette
    Route.CONNECTIONS -> Icons.Wifi
    Route.BROWSER -> Icons.Globe
    Route.ADBLOCK, Route.ADBLOCK_RULES -> Icons.Shield
    Route.DOWNLOADS -> Icons.Download
    Route.YOUTUBE -> Icons.Youtube
    Route.STORAGE -> Icons.PieChart
    Route.PROFILE -> Icons.Person
    Route.GITHUB -> Icons.Sync
    Route.LIBRARIES -> Icons.Code
    else -> Icons.Settings
}

/** Top-bar action: the search icon (hidden while the search page is open). */
@Composable
internal fun SettingsSearchAction(
    searching: Boolean,
    onStart: () -> Unit,
) {
    AnimatedVisibility(
        visible = !searching,
        enter = fadeIn(tween(160)) + scaleIn(tween(160), initialScale = 0.7f),
        exit = fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 0.7f),
    ) {
        IconButton(shapes = androidx.compose.material3.IconButtonDefaults.shapes(), onClick = onStart) {
            Icon(Icons.Search, contentDescription = stringResource(R.string.action_search))
        }
    }
}

/** Pill-shaped search field that lives in the top bar's title slot while search is open. */
@Composable
internal fun SettingsSearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    val textStyle = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurface)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(end = 12.dp)
            .height(44.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Search,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(14.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_search_hint),
                    style = textStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = textStyle,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            )
        }
        AnimatedVisibility(
            visible = query.isNotEmpty(),
            enter = fadeIn(tween(140)) + scaleIn(tween(140), initialScale = 0.6f),
            exit = fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 0.6f),
        ) {
            IconButton(shapes = androidx.compose.material3.IconButtonDefaults.shapes(), onClick = { onQueryChange("") }) {
                Icon(
                    Icons.Close,
                    contentDescription = stringResource(R.string.action_clear),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Title with every matched query term picked out in the accent colour. */
@Composable
private fun highlighted(text: String, terms: List<String>): androidx.compose.ui.text.AnnotatedString {
    val accent = MaterialTheme.colorScheme.primary
    val marks = BooleanArray(text.length)
    val lower = text.lowercase()
    terms.forEach { t ->
        if (t.isEmpty()) return@forEach
        var i = lower.indexOf(t)
        while (i >= 0) {
            for (k in i until minOf(i + t.length, marks.size)) marks[k] = true
            i = lower.indexOf(t, i + t.length)
        }
    }
    return buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            var j = i
            while (j < text.length && marks[j] == marks[i]) j++
            val chunk = text.substring(i, j)
            if (marks[i]) withStyle(SpanStyle(color = accent, fontWeight = FontWeight.ExtraBold)) { append(chunk) }
            else append(chunk)
            i = j
        }
    }
}

@Composable
private fun ResultCard(r: ResolvedEntry, terms: List<String>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(cs.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(cs.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                routeIcon(r.entry.route),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = cs.onPrimaryContainer,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = highlighted(r.title, terms),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val accent = cs.primary
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold)) { append(r.category) }
                    if (!r.hint.isNullOrBlank()) append("  \u2022  ${r.hint}")
                },
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        Icon(
            Icons.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = cs.onSurfaceVariant.copy(alpha = 0.6f),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchPrompt(
    history: List<String>,
    suggestions: List<String>,
    onPick: (String) -> Unit,
    onClearHistory: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        if (history.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.settings_search_history),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                IconButton(
                    shapes = androidx.compose.material3.IconButtonDefaults.shapes(),
                    onClick = onClearHistory,
                ) {
                    Icon(
                        Icons.Delete,
                        contentDescription = stringResource(R.string.settings_search_clear_history),
                        modifier = Modifier.size(20.dp),
                        tint = cs.onSurfaceVariant,
                    )
                }
            }
            QueryChips(history, onPick)
            Spacer(Modifier.height(14.dp))
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_search_suggestions),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Icon(Icons.Search, contentDescription = null, modifier = Modifier.size(20.dp), tint = cs.onSurfaceVariant)
        }
        QueryChips(suggestions, onPick)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueryChips(items: List<String>, onPick: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { q ->
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(cs.surfaceContainerHigh)
                    .clickable { onPick(q) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(text = q, style = MaterialTheme.typography.labelLarge, color = cs.onSurface, maxLines = 1)
            }
        }
    }
}

private const val HISTORY_PREFS = "settings_search"
private const val HISTORY_KEY = "history"

private fun loadHistory(context: android.content.Context): List<String> =
    context.getSharedPreferences(HISTORY_PREFS, android.content.Context.MODE_PRIVATE)
        .getString(HISTORY_KEY, "").orEmpty().split("|").filter { it.isNotEmpty() }

private fun saveHistory(context: android.content.Context, items: List<String>) {
    context.getSharedPreferences(HISTORY_PREFS, android.content.Context.MODE_PRIVATE)
        .edit().putString(HISTORY_KEY, items.joinToString("|")).apply()
}

/** Search page: pill field + highlighted result cards; tapping a card calls [onOpen] with its route. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SettingsSearchPage(
    query: String,
    onQueryChange: (String) -> Unit,
    onOpen: (route: String, title: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val resolved = remember(context) {
        settingsSearchIndex
            .filter { !it.requiresYoutube || BuildConfig.HAS_YOUTUBE_SUPPORT }
            .map {
                ResolvedEntry(
                    entry = it,
                    title = context.getString(it.title),
                    category = context.getString(it.category),
                    hint = it.hint?.let(context::getString),
                )
            }
    }
    var history by remember { mutableStateOf(loadHistory(context)) }
    val suggestions = remember(resolved) {
        listOf(
            R.string.settings_dark_mode, R.string.settings_search_engine, R.string.settings_adblock_title,
            R.string.settings_wifi_only, R.string.settings_download_scheduler, R.string.settings_force_dark,
            R.string.settings_ytdlp_title, R.string.storage_caches,
        ).mapNotNull { res -> resolved.firstOrNull { it.entry.title == res }?.title }
    }
    val q = query.trim()
    val terms = remember(q) { if (q.isEmpty()) emptyList() else q.lowercase().split(Regex("\\s+")) }
    val matches = remember(q, resolved) {
        if (terms.isEmpty()) emptyList() else {
            resolved.filter { r ->
                val hay = "${r.title} ${r.category} ${r.hint.orEmpty()}".lowercase()
                terms.all { hay.contains(it) }
            }.sortedBy { r ->
                val t = r.title.lowercase()
                when {
                    t.startsWith(terms.first()) -> 0
                    terms.all { t.contains(it) } -> 1
                    else -> 2
                }
            }
        }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) focusManager.clearFocus()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding(),
    ) {
        when {
            q.isEmpty() -> SearchPrompt(
                history = history,
                suggestions = suggestions,
                onPick = onQueryChange,
                onClearHistory = { history = emptyList(); saveHistory(context, emptyList()) },
            )
            matches.isEmpty() -> Column(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    Icons.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.52f),
                )
                Text(
                    text = stringResource(R.string.settings_search_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item(key = "count") {
                    Text(
                        text = stringResource(R.string.settings_search_count, matches.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                items(matches, key = { "${it.entry.route}:${it.entry.title}" }) { r ->
                    ResultCard(
                        r = r,
                        terms = terms,
                        onClick = {
                            focusManager.clearFocus()
                            history = (listOf(q) + history.filter { it != q }).take(10)
                            saveHistory(context, history)
                            onOpen(r.entry.route, r.title)
                        },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

/** Animated wrapper (top-level so AnimatedVisibility resolves without a layout-scope receiver). */
@Composable
internal fun SettingsSearchResults(
    visible: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpen: (route: String, title: String) -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)) + slideInVertically(tween(260)) { it / 14 },
        exit = fadeOut(tween(140)),
    ) {
        SettingsSearchPage(query = query, onQueryChange = onQueryChange, onOpen = onOpen)
    }
}
