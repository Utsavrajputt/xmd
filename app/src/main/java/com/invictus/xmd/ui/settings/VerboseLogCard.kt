package com.invictus.xmd.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.invictus.xmd.R
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.utils.AppLog
import com.invictus.xmd.utils.verboseLogHeader
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The clipboard refuses very large text, so Copy takes the newest part; Share sends everything.
private const val CLIPBOARD_MAX_CHARS = 200_000

/** Whether the card is on the Profile page; Compose state, so the title taps show it straight away. */
internal object VerboseLogVisibility {
    var shown by mutableStateOf(Settings.verboseLogUnlocked())
}

/** Hidden card: record a verbose log of the app and get it out of the phone. */
@Composable
internal fun VerboseLogCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(Settings.verboseLogEnabled()) }

    fun withLog(use: (String) -> Unit) {
        scope.launch {
            val text = withContext(Dispatchers.IO) { AppLog.read() }
            if (text.isEmpty()) {
                Toast.makeText(context, R.string.verbose_log_empty, Toast.LENGTH_SHORT).show()
            } else {
                use(text)
            }
        }
    }

    SettingsSectionCard {
        Column {
            SwitchSettingRow(
                title = stringResource(R.string.verbose_log_title),
                subtitle = stringResource(R.string.verbose_log_subtitle),
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    Settings.setVerboseLogEnabled(it)
                    AppLog.setEnabled(it, verboseLogHeader())
                },
            )
            Row(modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
                TextButton(onClick = { withLog { copyLog(context, it) } }) {
                    androidx.compose.material3.Text(stringResource(R.string.verbose_log_copy))
                }
                TextButton(onClick = { withLog { shareLog(context, it) } }) {
                    androidx.compose.material3.Text(stringResource(R.string.verbose_log_share))
                }
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { AppLog.clear() }
                        Toast.makeText(context, R.string.verbose_log_cleared, Toast.LENGTH_SHORT).show()
                    }
                }) {
                    androidx.compose.material3.Text(stringResource(R.string.verbose_log_clear))
                }
            }
        }
    }
}

private fun copyLog(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("XMD verbose log", text.takeLast(CLIPBOARD_MAX_CHARS)))
    Toast.makeText(context, R.string.verbose_log_copied, Toast.LENGTH_SHORT).show()
}

private fun shareLog(context: Context, text: String) {
    runCatching {
        val file = File(context.cacheDir, "logs/xmd-verbose-log.txt")
        file.parentFile?.mkdirs()
        file.writeText(text)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        context.startActivity(Intent.createChooser(send, null))
    }.onFailure {
        Toast.makeText(context, R.string.verbose_log_share_failed, Toast.LENGTH_SHORT).show()
    }
}
