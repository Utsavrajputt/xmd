package com.invictus.xmd.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.invictus.xmd.R
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.ui.components.WideDialogProperties
import com.invictus.xmd.ui.components.XmdAlertDialog
import com.invictus.xmd.ui.components.wideDialogWidth

/** Browser settings row + dialog: master switch and one switch per Home history section. */
@Composable
fun HomeSectionsSettingRow() {
    var master by remember { mutableStateOf(Settings.homeSection(Settings.HOME_MASTER)) }
    var recent by remember { mutableStateOf(Settings.homeSection(Settings.HOME_RECENT)) }
    var most by remember { mutableStateOf(Settings.homeSection(Settings.HOME_MOST)) }
    var downloads by remember { mutableStateOf(Settings.homeSection(Settings.HOME_DOWNLOADS)) }
    var show by remember { mutableStateOf(false) }

    ClickableSettingRow(
        title = stringResource(R.string.settings_home_sections_title),
        subtitle = stringResource(
            if (master) R.string.settings_home_sections_on else R.string.settings_home_sections_off
        ),
        onClick = { show = true },
    )
    if (show) {
        XmdAlertDialog(
            onDismissRequest = { show = false },
            modifier = Modifier.wideDialogWidth(),
            properties = WideDialogProperties,
            title = { Text(stringResource(R.string.settings_home_sections_title)) },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    SwitchSettingRow(
                        title = stringResource(R.string.settings_home_sections_master),
                        subtitle = stringResource(R.string.settings_home_sections_master_hint),
                        checked = master,
                        onCheckedChange = { master = it; Settings.setHomeSection(Settings.HOME_MASTER, it) },
                    )
                    SettingsDivider()
                    SwitchSettingRow(
                        title = stringResource(R.string.home_recently_visited),
                        subtitle = stringResource(R.string.settings_home_recent_hint),
                        checked = recent && master,
                        enabled = master,
                        onCheckedChange = { recent = it; Settings.setHomeSection(Settings.HOME_RECENT, it) },
                    )
                    SwitchSettingRow(
                        title = stringResource(R.string.home_most_visited),
                        subtitle = stringResource(R.string.settings_home_most_hint),
                        checked = most && master,
                        enabled = master,
                        onCheckedChange = { most = it; Settings.setHomeSection(Settings.HOME_MOST, it) },
                    )
                    SwitchSettingRow(
                        title = stringResource(R.string.home_recent_downloads),
                        subtitle = stringResource(R.string.settings_home_downloads_hint),
                        checked = downloads && master,
                        enabled = master,
                        onCheckedChange = { downloads = it; Settings.setHomeSection(Settings.HOME_DOWNLOADS, it) },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { show = false }) { Text(stringResource(R.string.action_done)) }
            },
        )
    }
}
