package com.invictus.xmd.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.invictus.xmd.R

@Composable
internal fun SiteDataDeleteDialog(host: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    XmdAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.site_data_delete)) },
        text = { Text(stringResource(R.string.site_data_delete_message, host)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.site_data_delete_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
