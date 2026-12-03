package com.invictus.xmd.ui.settings

import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.invictus.xmd.R
import com.invictus.xmd.ui.components.XmdAlertDialog
import com.invictus.xmd.utils.AppLocale

/** Settings > Appearance > Language: system default or one of the bundled translations. */
@Composable
internal fun LanguageCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val savedTag = remember { AppLocale.saved(context) }
    val systemLabel = stringResource(R.string.settings_language_system)
    val currentName = AppLocale.LANGUAGES.firstOrNull { it.tag == savedTag }?.nativeName ?: systemLabel

    SettingsSectionCard(modifier = modifier) {
        ClickableSettingRow(
            title = stringResource(R.string.settings_language_title),
            subtitle = currentName,
            onClick = { open = true },
        )
    }

    if (open) {
        XmdAlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.settings_language_title)) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    RadioSettingRow(
                        title = systemLabel,
                        subtitle = "",
                        selected = savedTag.isBlank(),
                        onClick = { choose(context, "") ; open = false },
                    )
                    AppLocale.LANGUAGES.forEach { lang ->
                        RadioSettingRow(
                            title = lang.nativeName,
                            subtitle = "",
                            selected = lang.tag == savedTag,
                            onClick = { choose(context, lang.tag); open = false },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

private fun choose(context: android.content.Context, tag: String) {
    if (tag == AppLocale.saved(context)) return
    AppLocale.set(context, tag)
    (context as? Activity)?.recreate()
}
