@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.browser

import com.invictus.xmd.ui.theme.XmdShapes
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import com.invictus.xmd.ui.components.XmdAlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import com.invictus.xmd.ui.icons.AppIcon
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.invictus.xmd.R
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.ui.components.WideDialogProperties
import com.invictus.xmd.ui.components.compactDialogWidth
import com.invictus.xmd.ui.components.wideDialogWidth

enum class BrowserMenuAction {
    PrivateDns,
    Bookmarks,
    History,
    Settings,
}

/** A fixed, curated list rather than every Google Translate-supported
 *  language -- keeps the picker to one screenful. [code] is the Google
 *  Translate `tl` query param value. */
internal data class TranslateLanguage(val code: String, val label: String)

internal val TRANSLATE_LANGUAGES = listOf(
    TranslateLanguage("en", "English"),
    TranslateLanguage("hi", "Hindi"),
    TranslateLanguage("es", "Spanish"),
    TranslateLanguage("fr", "French"),
    TranslateLanguage("de", "German"),
    TranslateLanguage("ar", "Arabic"),
    TranslateLanguage("zh-CN", "Chinese (Simplified)"),
    TranslateLanguage("ja", "Japanese"),
    TranslateLanguage("pt", "Portuguese"),
    TranslateLanguage("ru", "Russian"),
)

/** Language picker for the browser's Translate menu action -- thin wrapper
 *  around [com.invictus.xmd.ui.components.AppChoiceDialog] so the language
 *  list lives next to [BrowserMenuAction]/[BrowserOverflowMenu] rather than
 *  in the generic dialogs file. */
@Composable
internal fun TranslateLanguageDialog(
    onDismiss: () -> Unit,
    onLanguageSelected: (code: String) -> Unit,
) {
    com.invictus.xmd.ui.components.AppChoiceDialog(
        title = stringResource(R.string.translate_dialog_title),
        choices = TRANSLATE_LANGUAGES.map { it.label },
        dismissLabel = stringResource(android.R.string.cancel),
        onChoice = { index -> onLanguageSelected(TRANSLATE_LANGUAGES[index].code) },
        onDismiss = onDismiss,
    )
}

@Composable
internal fun BrowserScreen(
    speedDialVisible: Boolean,
    addressBarFocused: Boolean = false,
    toolbarBottom: Boolean = false,
    onDismissAddressBar: () -> Unit = {},
    toolbar: @Composable () -> Unit,
    onWebViewHostReady: (SwipeRefreshLayout, FrameLayout) -> Unit,
    speedDial: @Composable () -> Unit,
    suggestions: @Composable () -> Unit,
    findInPage: @Composable () -> Unit,
    loadingVeil: @Composable () -> Unit,
    floatingActions: @Composable BoxScope.() -> Unit,
    dialogs: @Composable BoxScope.() -> Unit,
    tabsOverlay: @Composable BoxScope.() -> Unit,
    bottomBar: @Composable () -> Unit = {},
    // Picture-in-Picture of an inline video: only the page is shown. The WebView stays where it is,
    // because moving it reports the page hidden and sites pause on that.
    inlinePip: Boolean = false,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    // With a website open, everything around it (status bar, toolbar, address pill) must be opaque so
    // the app wallpaper never shows through. Decided locally from [speedDialVisible] -- no dependency
    // on the Activity-level web-opaque flag -- so it can't go stale. The speed dial keeps the wallpaper.
    val rootBackground = if (speedDialVisible) Modifier else Modifier.background(MaterialTheme.colorScheme.background)
    Box(modifier = Modifier.fillMaxSize().then(rootBackground)) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (!toolbarBottom) {
                FadeBackIn(!inlinePip) { toolbar() }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                BrowserWebViewHost(
                    speedDialVisible = speedDialVisible,
                    onReady = onWebViewHostReady,
                )
                if (speedDialVisible) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        speedDial()
                    }
                }
                if (addressBarFocused) {
                    // While the address bar is focused the whole body (below the bar)
                    // becomes the suggestions page, like Chrome: opaque theme
                    // background so the site never shows through, suggestions fill it,
                    // and a tap on any empty part dismisses.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    onDismissAddressBar()
                                },
                            ),
                    ) {
                        suggestions()
                    }
                }
                Box(
                    modifier = Modifier
                        .align(if (toolbarBottom) Alignment.BottomCenter else Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    findInPage()
                }
                loadingVeil()
            }
            if (toolbarBottom) {
                FadeBackIn(!inlinePip) { toolbar() }
            }
            FadeBackIn(!inlinePip) { bottomBar() }
        }
        // Not wrapped in FadeBackIn: the button aligns itself inside this Box.
        if (!inlinePip) floatingActions()
        dialogs()
        tabsOverlay()
    }
}

@Composable
private fun BrowserWebViewHost(
    speedDialVisible: Boolean,
    onReady: (SwipeRefreshLayout, FrameLayout) -> Unit,
) {
    AndroidView(
        factory = { context ->
            val webViewContainer = FrameLayout(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            val swipeRefresh = SwipeRefreshLayout(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                addView(webViewContainer)
                onReady(this, webViewContainer)
            }
            object : FrameLayout(context) {
                override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
                    if (tag == true) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    return super.dispatchTouchEvent(ev)
                }
            }.apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                tag = !speedDialVisible
                addView(swipeRefresh)
            }
        },
        update = { host ->
            host.tag = !speedDialVisible
        },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
internal fun BrowserOverflowMenu(
    expanded: Boolean,
    desktopSiteEnabled: Boolean,
    currentPageAvailable: Boolean,
    currentPagePinned: Boolean,
    showDebugLog: Boolean = false,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onFindInPage: () -> Unit,
    onToggleDesktopSite: () -> Unit,
    onCopyPage: () -> Unit,
    onSharePage: () -> Unit,
    onAddAsApp: () -> Unit,
    onClearBrowsingData: () -> Unit,
    onTranslatePage: () -> Unit,
    onCopyDebugLog: () -> Unit,
    onAction: (BrowserMenuAction) -> Unit,
    onGrabSite: () -> Unit = {},
) {
    DropdownMenu(
 shape = com.invictus.xmd.ui.theme.XmdShapes.M, containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,expanded = expanded, onDismissRequest = onDismiss) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.IconButton(onClick = { onDismiss(); onRefresh() }) {
                Icon(imageVector = Icons.Refresh, contentDescription = stringResource(R.string.browser_menu_refresh))
            }
            androidx.compose.material3.IconButton(enabled = currentPageAvailable, onClick = { onDismiss(); onCopyPage() }) {
                Icon(imageVector = Icons.Copy, contentDescription = stringResource(R.string.link_menu_copy_link_address))
            }
            androidx.compose.material3.IconButton(enabled = currentPageAvailable, onClick = { onDismiss(); onSharePage() }) {
                Icon(imageVector = Icons.Share, contentDescription = stringResource(R.string.link_menu_share_link))
            }
        }
        HorizontalDivider()
        BrowserMenuItem(
            label = stringResource(R.string.browser_menu_bookmarks),
            icon = Icons.Bookmarks,
            onClick = { onDismiss(); onAction(BrowserMenuAction.Bookmarks) },
        )
        BrowserMenuItem(
            label = stringResource(R.string.browser_menu_history),
            icon = Icons.History,
            onClick = { onDismiss(); onAction(BrowserMenuAction.History) },
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(stringResource(R.string.browser_menu_desktop_site)) },
            leadingIcon = {
                Icon(imageVector = Icons.Desktop, contentDescription = null)
            },
            trailingIcon = {
                Checkbox(checked = desktopSiteEnabled, onCheckedChange = null)
            },
            onClick = { onDismiss(); onToggleDesktopSite() },
        )
        BrowserMenuItem(
            label = stringResource(R.string.browser_menu_translate),
            icon = Icons.Language,
            enabled = currentPageAvailable,
            onClick = { onDismiss(); onTranslatePage() },
        )
        BrowserMenuItem(
            label = stringResource(R.string.browser_menu_private_dns),
            icon = Icons.Dns,
            onClick = { onDismiss(); onAction(BrowserMenuAction.PrivateDns) },
        )
        BrowserMenuItem(
            label = stringResource(R.string.browser_menu_clear_data),
            icon = Icons.DeleteSweep,
            onClick = { onDismiss(); onClearBrowsingData() },
        )
        HorizontalDivider()
        BrowserMenuItem(
            label = stringResource(R.string.browser_menu_grab_site),
            icon = Icons.CloudDownload,
            enabled = currentPageAvailable,
            onClick = { onDismiss(); onGrabSite() },
        )
        BrowserMenuItem(
            label = stringResource(R.string.find_in_page_menu),
            icon = Icons.FindInPage,
            onClick = { onDismiss(); onFindInPage() },
        )
        BrowserMenuItem(
            label = stringResource(
                if (currentPagePinned) R.string.browser_menu_remove_from_home_screen
                else R.string.browser_menu_add_to_home_screen
            ),
            icon = if (currentPagePinned) Icons.RemoveFromHomeScreen else Icons.AddToHomeScreen,
            enabled = currentPageAvailable,
            onClick = { onDismiss(); onAddAsApp() },
        )
        if (showDebugLog) {
            BrowserMenuItem(
                label = stringResource(R.string.browser_menu_copy_debug_log),
                icon = Icons.Dns,
                onClick = { onDismiss(); onCopyDebugLog() },
            )
        }
        HorizontalDivider()
        BrowserMenuItem(
            label = stringResource(R.string.menu_settings),
            icon = Icons.Settings,
            onClick = { onDismiss(); onAction(BrowserMenuAction.Settings) },
        )
    }
}

@Composable
private fun BrowserMenuItem(
    label: String,
    icon: AppIcon,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Icon(imageVector = icon, contentDescription = null) },
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
internal fun ClearBrowsingDataDialog(
    onDismiss: () -> Unit,
    onClear: (history: Boolean, cookies: Boolean, cache: Boolean) -> Unit,
) {
    var clearHistory by remember { mutableStateOf(true) }
    var clearCookies by remember { mutableStateOf(true) }
    var clearCache by remember { mutableStateOf(true) }

    XmdAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.compactDialogWidth(),
        properties = WideDialogProperties,
        compact = true,
        title = { Text(stringResource(R.string.clear_data_title)) },
        text = {
            Column {
                ClearDataOption(
                    label = stringResource(R.string.clear_data_history),
                    checked = clearHistory,
                    onCheckedChange = { clearHistory = it },
                )
                ClearDataOption(
                    label = stringResource(R.string.clear_data_cookies),
                    checked = clearCookies,
                    onCheckedChange = { clearCookies = it },
                )
                ClearDataOption(
                    label = stringResource(R.string.clear_data_cache),
                    checked = clearCache,
                    onCheckedChange = { clearCache = it },
                )
            }
        },
        confirmButton = {
            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), 
                enabled = clearHistory || clearCookies || clearCache,
                onClick = {
                    onClear(clearHistory, clearCookies, clearCache)
                    onDismiss()
                },
            ) {
                Text(stringResource(R.string.clear_data_action))
            }
        },
        dismissButton = {
            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

@Composable
private fun ClearDataOption(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

/** Gone at once when hidden (Picture-in-Picture); fades in after the window has grown back. */
@Composable
private fun FadeBackIn(visible: Boolean, content: @Composable () -> Unit) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        enter = androidx.compose.animation.fadeIn(
            androidx.compose.animation.core.tween(durationMillis = 220, delayMillis = 150),
        ),
        exit = androidx.compose.animation.ExitTransition.None,
    ) { content() }
}
