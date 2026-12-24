package com.invictus.xmd.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import com.invictus.xmd.ui.components.XmdAlertDialog
import com.invictus.xmd.ui.components.WideDialogProperties
import com.invictus.xmd.ui.components.wideDialogWidth
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.invictus.xmd.R
import com.invictus.xmd.domain.browser.BrowserCookies
import com.invictus.xmd.ui.components.CookieExportDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Browser settings: one "Cookies" row opening a dialog to import a cookies.txt or export all cookies. */
@Composable
internal fun BrowserCookiesRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showDialog by remember { mutableStateOf(false) }
    var confirmExport by remember { mutableStateOf(false) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                val count = BrowserCookies.import(context, uri)
                toast(
                    if (count > 0) context.getString(R.string.browser_cookies_imported, count)
                    else context.getString(R.string.browser_cookies_none_imported),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(context.getString(R.string.browser_cookies_failed, e.message.orEmpty()))
            }
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            try {
                val count = BrowserCookies.export(context, uri, host = null)
                toast(
                    if (count > 0) context.getString(R.string.browser_cookies_exported, count)
                    else context.getString(R.string.browser_cookies_none),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(context.getString(R.string.browser_cookies_failed, e.message.orEmpty()))
            }
        }
    }

    if (confirmExport) {
        CookieExportDialog(
            onConfirm = {
                confirmExport = false
                exporter.launch("xmd-cookies.txt")
            },
            onDismiss = { confirmExport = false },
        )
    }

    if (showDialog) {
        XmdAlertDialog(
            onDismissRequest = { showDialog = false },
            modifier = Modifier.wideDialogWidth(),
            properties = WideDialogProperties,
            title = { Text(stringResource(R.string.browser_cookies_title)) },
            text = {
                Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    ClickableSettingRow(
                        title = stringResource(R.string.browser_cookies_import),
                        subtitle = stringResource(R.string.browser_cookies_import_hint),
                        onClick = {
                            showDialog = false
                            importer.launch(arrayOf("text/plain", "text/*", "application/octet-stream", "*/*"))
                        },
                    )
                    SettingsDivider()
                    ClickableSettingRow(
                        title = stringResource(R.string.browser_cookies_export_all),
                        subtitle = stringResource(R.string.browser_cookies_export_all_hint),
                        onClick = {
                            showDialog = false
                            confirmExport = true
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showDialog = false }) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }

    ClickableSettingRow(
        title = stringResource(R.string.browser_cookies_title),
        subtitle = stringResource(R.string.browser_cookies_summary),
        onClick = { showDialog = true },
    )
}
