package com.invictus.xmd.ui.browser

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.invictus.xmd.R
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons

/** What the lock popup shows about the current page (taken when the lock is tapped). */
data class SiteInfo(
    val host: String,
    val secure: Boolean,
    val certIssuer: String?,
    val certExpiry: String?,
)

/** Per-site Ask / Allow / Block choice for camera, microphone and location. */
object SitePermissionStore {
    const val CAMERA = "camera"
    const val MIC = "mic"
    const val LOCATION = "location"
    const val ASK = 0
    const val ALLOW = 1
    const val BLOCK = 2

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("site_permissions", Context.MODE_PRIVATE)

    private fun key(host: String, type: String) = host.lowercase().removePrefix("www.") + "|" + type

    fun get(context: Context, host: String, type: String): Int =
        prefs(context).getInt(key(host, type), ASK)

    fun set(context: Context, host: String, type: String, value: Int) {
        prefs(context).edit().apply {
            if (value == ASK) remove(key(host, type)) else putInt(key(host, type), value)
        }.apply()
    }
}

/** Opens right under the address bar (above it when the bar is at the bottom). */
private class AnchoredBelowProvider(private val below: Boolean, private val gapPx: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = (anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2)
            .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val y = if (below) anchorBounds.bottom + gapPx else anchorBounds.top - popupContentSize.height - gapPx
        return IntOffset(x, y.coerceAtLeast(0))
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SiteInfoPopup(
    info: SiteInfo,
    toolbarBottom: Boolean,
    onDismiss: () -> Unit,
    onShieldsChanged: () -> Unit,
    onExportCookies: (String) -> Unit,
    loadSiteData: ((Long, Int) -> Unit) -> Unit,
    onDeleteSiteData: (String) -> Unit,
) {
    val context = LocalContext.current
    val gapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 6.dp.roundToPx() }
    // Kept composed until the exit animation ends, then the caller is told to drop it.
    val visible = remember { MutableTransitionState(false).apply { targetState = true } }
    var dataPage by remember { mutableStateOf(false) }
    var stored by remember { mutableStateOf<Pair<Long, Int>?>(null) }
    LaunchedEffect(Unit) { loadSiteData { bytes, count -> stored = bytes to count } }
    LaunchedEffect(visible.isIdle, visible.currentState) {
        if (visible.isIdle && !visible.currentState && !visible.targetState) onDismiss()
    }
    // Grows out of the lock: near the card's left edge, on the side that faces the address bar.
    val origin = TransformOrigin(0.08f, if (toolbarBottom) 1f else 0f)
    val spatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    Popup(
        popupPositionProvider = AnchoredBelowProvider(below = !toolbarBottom, gapPx = gapPx),
        onDismissRequest = { visible.targetState = false },
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(
            visibleState = visible,
            enter = scaleIn(spatial, initialScale = 0.6f, transformOrigin = origin) + fadeIn(effects),
            exit = scaleOut(effects, targetScale = 0.6f, transformOrigin = origin) + fadeOut(effects),
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                shadowElevation = 8.dp,
                modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth(0.92f),
            ) {
                AnimatedContent(
                    targetState = dataPage,
                    transitionSpec = {
                        val direction = if (targetState) 1 else -1
                        (slideInHorizontally { direction * it / 4 } + fadeIn()) togetherWith
                            (slideOutHorizontally { -direction * it / 4 } + fadeOut())
                    },
                    label = "siteInfoPage",
                ) { showData ->
                    Column(Modifier.padding(16.dp)) {
                        if (showData) {
                            SiteDataPage(
                                host = info.host,
                                stored = stored,
                                onBack = { dataPage = false },
                                onDelete = { onDeleteSiteData(info.host) },
                                onExport = { onExportCookies(info.host) },
                            )
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (info.secure) Icons.Lock else Icons.LockOpen,
                                    contentDescription = null,
                                    tint = if (info.secure) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        info.host,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        stringResource(
                                            if (info.secure) R.string.site_info_secure else R.string.site_info_not_secure,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (info.secure) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            if (info.secure && (info.certIssuer != null || info.certExpiry != null)) {
                                Spacer(Modifier.height(8.dp))
                                info.certIssuer?.let {
                                    Text(
                                        stringResource(R.string.site_info_cert_issuer, it),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                info.certExpiry?.let {
                                    Text(
                                        stringResource(R.string.site_info_cert_expiry, it),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else if (!info.secure) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    stringResource(R.string.site_info_not_secure_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            HorizontalDivider(Modifier.padding(vertical = 12.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { dataPage = true }.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(imageVector = Icons.Cookie, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    stringResource(R.string.site_data_title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(imageVector = Icons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                            }

                            HorizontalDivider(Modifier.padding(vertical = 12.dp))

                            // Shields (ad blocker) for this site: on = blocking here. With the global ad blocker on, off means the
                            // site is allowlisted; with it off, on means this site alone opted in (Settings stays off).
                            var shieldsOn by remember { mutableStateOf(Settings.adblockActiveFor(info.host)) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(imageVector = Icons.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(R.string.site_info_shields), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        stringResource(R.string.site_info_shields_sub),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = shieldsOn,
                                    onCheckedChange = {
                                        shieldsOn = it
                                        if (Settings.adblockEnabled()) Settings.setAdblockAllowlisted(info.host, !it)
                                        else Settings.setAdblockForced(info.host, it)
                                        com.invictus.xmd.domain.browser.AdBlocker.onSiteShieldsChanged(context) { onShieldsChanged() }
                                    },
                                )
                            }

                            HorizontalDivider(Modifier.padding(vertical = 12.dp))

                            Text(
                                stringResource(R.string.site_info_permissions),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.height(4.dp))
                            PermissionRow(context, info.host, SitePermissionStore.CAMERA, stringResource(R.string.site_perm_camera))
                            PermissionRow(context, info.host, SitePermissionStore.MIC, stringResource(R.string.site_perm_mic))
                            PermissionRow(context, info.host, SitePermissionStore.LOCATION, stringResource(R.string.site_perm_location))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SiteDataPage(
    host: String,
    stored: Pair<Long, Int>?,
    onBack: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit,
) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
            Icon(imageVector = Icons.ArrowBack, contentDescription = stringResource(R.string.site_data_back), modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.site_data_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                host,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Text(
        stringResource(R.string.site_data_about),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(imageVector = Icons.Database, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (stored == null) stringResource(R.string.site_data_measuring)
                else stringResource(R.string.site_data_stored, android.text.format.Formatter.formatShortFileSize(context, stored.first)),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (stored != null) {
                Text(
                    stringResource(R.string.site_data_cookie_count, stored.second),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = onDelete) {
            Icon(imageVector = Icons.Delete, contentDescription = stringResource(R.string.site_data_delete), tint = MaterialTheme.colorScheme.error)
        }
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    TextButton(onClick = onExport) {
        Text(stringResource(R.string.browser_cookies_export_site))
    }
}

@Composable
private fun PermissionRow(context: Context, host: String, type: String, label: String) {
    var value by remember(host, type) { mutableStateOf(SitePermissionStore.get(context, host, type)) }
    val valueLabel = when (value) {
        SitePermissionStore.ALLOW -> stringResource(R.string.site_perm_allow)
        SitePermissionStore.BLOCK -> stringResource(R.string.site_perm_block)
        else -> stringResource(R.string.site_perm_ask)
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Surface(
            onClick = {
                value = when (value) {
                    SitePermissionStore.ASK -> SitePermissionStore.ALLOW
                    SitePermissionStore.ALLOW -> SitePermissionStore.BLOCK
                    else -> SitePermissionStore.ASK
                }
                SitePermissionStore.set(context, host, type, value)
            },
            shape = RoundedCornerShape(8.dp),
            color = when (value) {
                SitePermissionStore.ALLOW -> MaterialTheme.colorScheme.primaryContainer
                SitePermissionStore.BLOCK -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.surfaceContainerLow
            },
            modifier = Modifier.width(76.dp).height(32.dp),
        ) {
            androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                Text(valueLabel, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
