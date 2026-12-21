@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.settings

import com.invictus.xmd.ui.theme.XmdShapes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Observer
import com.invictus.xmd.R
import com.invictus.xmd.database.entities.Shortcut
import com.invictus.xmd.repository.ShortcutRepository
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons

/**
 * Settings -> Browser -> "Website Sources": the source pack card (live
 * saved-site count + Import / Export as two large tiles).
 */
@Composable
fun WebsiteSourcesSection(onImport: () -> Unit, onExport: () -> Unit) {
    var count by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val observer = Observer<List<Shortcut>> { count = it.size }
        ShortcutRepository.shortcuts.observeForever(observer)
        onDispose { ShortcutRepository.shortcuts.removeObserver(observer) }
    }

    SettingsSectionHeader(title = stringResource(R.string.settings_import_websites), icon = Icons.Bookmarks)

    // ── Source pack ──────────────────────────────────────────────────
    SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(Icons.Globe)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.ws_saved_count, count),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.ws_pack_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ActionButton(Icons.FileOpen, stringResource(R.string.ws_import), onImport, Modifier.weight(1f))
            ActionButton(Icons.Share, stringResource(R.string.ws_export), onExport, Modifier.weight(1f))
        }
    }
}

@Composable
private fun IconTile(icon: com.invictus.xmd.ui.icons.AppIcon) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), XmdShapes.S),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp),
        )
    }
}

/** One button style for every action in this section: same height, same shape, icon + label on one line. */
@Composable
private fun ActionButton(
    icon: com.invictus.xmd.ui.icons.AppIcon,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    FilledTonalButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), 
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(48.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(text = label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
