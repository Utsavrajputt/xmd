@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.invictus.xmd.ui.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.invictus.xmd.R
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons

/** "Install Shortcut": add the page as its own app window, or as a shortcut into the browser. */
@Composable
fun InstallShortcutSheet(
    appInstalled: Boolean,
    shortcutAdded: Boolean,
    onPick: (PinnedShortcutUtils.Mode) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                text = stringResource(R.string.browser_menu_install_shortcut),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
            )
            ListItem(
                leadingContent = { Icon(Icons.AddToHomeScreen, contentDescription = null) },
                headlineContent = {
                    Text(stringResource(if (appInstalled) R.string.install_app_already else R.string.install_app_title))
                },
                supportingContent = {
                    Text(stringResource(if (appInstalled) R.string.install_tap_to_open else R.string.install_app_summary))
                },
                modifier = Modifier.clickable { onPick(PinnedShortcutUtils.Mode.APP) },
            )
            ListItem(
                leadingContent = { Icon(Icons.OpenInNew, contentDescription = null) },
                headlineContent = {
                    Text(stringResource(if (shortcutAdded) R.string.install_shortcut_already else R.string.install_shortcut_title))
                },
                supportingContent = {
                    Text(stringResource(if (shortcutAdded) R.string.install_tap_to_open else R.string.install_shortcut_summary))
                },
                modifier = Modifier.clickable { onPick(PinnedShortcutUtils.Mode.LINK) },
            )
        }
    }
}
