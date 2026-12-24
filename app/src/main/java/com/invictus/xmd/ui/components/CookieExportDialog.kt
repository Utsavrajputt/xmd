package com.invictus.xmd.ui.components

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.invictus.xmd.R

/** Shown before any cookie export: the file signs its holder into the user's accounts. */
@Composable
internal fun CookieExportDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    XmdAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_cookies_warning_title)) },
        text = { Text(stringResource(R.string.browser_cookies_warning)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.browser_cookies_export_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
