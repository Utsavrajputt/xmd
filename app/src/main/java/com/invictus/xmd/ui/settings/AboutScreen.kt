@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.settings

import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ToggleButton
import com.invictus.xmd.ui.theme.XmdShapes
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.invictus.xmd.ui.theme.AppTheme
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.invictus.xmd.R
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.utils.GithubAvatarLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * App identity, version, GitHub link, license notice, and developer
 * credits. Rendered directly by SettingsActivity's AboutRoute (NavHost
 * route body) -- no Fragment host. The open-source libraries Xmd is built
 * on live on their own screen (see LibrariesScreen), reached via the
 * "Libraries" action button below.
 *
 * Redesigned with mpvRx's About screen as the visual reference: an animated
 * gradient hero card for identity, pill-badge version tag, a pair of
 * action buttons, avatar-style rows for developer credits, and an Updates
 * section -- auto-check toggle, Stable/Preview channel picker, "Check for
 * updates now" button, and (once an update is found) an in-app Download ->
 * Install flow like mpvRx's UpdateSheet, just rendered inline in the card
 * instead of a separate bottom sheet. Trimmed down from mpvRx's version: no
 * donation section, and release notes show as plain text rather than
 * rendered Markdown (no Markdown-rendering dependency in Xmd). Unlike
 * mpvRx's "Preview (Nightly)", Xmd's second channel is labeled "Preview
 * (Beta)" -- prerelease.yml publishes tagged pre-releases (v1.1.0-beta.1,
 * -rc.1, etc), not actual nightly builds.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    versionText: String,
    onGithubClick: () -> Unit,
    onLibrariesClick: () -> Unit,
    autoCheckForUpdates: Boolean,
    onAutoCheckForUpdatesChanged: (Boolean) -> Unit,
    updateChannel: Settings.UpdateChannel,
    onUpdateChannelChanged: (Settings.UpdateChannel) -> Unit,
    isCheckingForUpdate: Boolean,
    onCheckForUpdateClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        // ===== Hero identity card =====
        val cs = MaterialTheme.colorScheme
        // Aurora keeps its fixed blue/violet (same as Replay); every other theme tints from its own colours.
        val theme by Settings.themeFlow.collectAsState()
        val heroPrimary = if (theme == AppTheme.Aurora) Color(0xFF5B93FF) else cs.primary
        val heroTertiary = if (theme == AppTheme.Aurora) Color(0xFF9B7BFF) else cs.tertiary
        val light = cs.background.luminance() > 0.5f
        val heroText = if (light) cs.onSurface else Color.White
        val heroShape = RoundedCornerShape(28.dp)

        Box(modifier = Modifier.fillMaxWidth().clip(heroShape)) {
            AboutHeaderBackground(heroPrimary, heroTertiary, light, Modifier.matchParentSize())
            Column(modifier = Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val context = LocalContext.current
                    val appIconBitmap = remember {
                        context.packageManager.getApplicationIcon(context.packageName)
                            .toBitmap()
                            .asImageBitmap()
                    }
                    // Circular logo with a gradient ring and a soft halo in the hero's own
                    // colours, so it reads as part of the light-sweep header. The halo overflows
                    // the 84dp slot (requiredSize) so it never pushes the title sideways.
                    Box(modifier = Modifier.size(84.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.requiredSize(96.dp).background(
                                Brush.radialGradient(
                                    0.7f to heroPrimary.copy(alpha = if (light) 0.22f else 0.36f),
                                    1f to Color.Transparent,
                                ),
                                CircleShape,
                            ),
                        )
                        Box(
                            Modifier
                                .size(80.dp)
                                .border(
                                    width = 2.dp,
                                    brush = Brush.sweepGradient(listOf(heroPrimary, heroTertiary, heroPrimary)),
                                    shape = CircleShape,
                                ),
                        )
                        Image(
                            bitmap = appIconBitmap,
                            contentDescription = stringResource(R.string.app_name),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(72.dp).clip(CircleShape),
                        )
                    }

                    Spacer(modifier = Modifier.width(16.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = heroText,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.about_tagline),
                            style = MaterialTheme.typography.bodyMedium,
                            color = heroText.copy(alpha = 0.7f),
                        )
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = heroPrimary.copy(alpha = 0.16f),
                        ) {
                            Text(
                                text = versionText,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = heroText,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val btnContainer = if (light) heroPrimary.copy(alpha = 0.12f) else cs.surfaceContainerHigh.copy(alpha = 0.6f)
                    val btnContent = heroText
                    val btnBorder = androidx.compose.foundation.BorderStroke(1.dp, heroPrimary.copy(alpha = if (light) 0.45f else 0.35f))

                    // Libraries (left) -- opens the standalone Libraries
                    // screen listing the open-source projects Xmd is built
                    // on, mirroring mpvRx's separate Libraries screen.
                    Button(
                        onClick = onLibrariesClick,
                        modifier = Modifier.weight(1f).height(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = btnBorder,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = btnContainer,
                            contentColor = btnContent,
                        ),
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_library_cube),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(id = R.string.about_libraries_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }

                    // GitHub (right)
                    Button(
                        onClick = onGithubClick,
                        modifier = Modifier.weight(1f).height(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = btnBorder,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = btnContainer,
                            contentColor = btnContent,
                        ),
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_github),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(id = R.string.about_github),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // ===== Support =====
        Spacer(Modifier.height(8.dp))
        SettingsSectionHeader(title = stringResource(R.string.about_support_title), icon = Icons.Star)

        SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
            val supportContext = LocalContext.current
            val upiId = stringResource(R.string.about_upi_id)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.MonetizationOn,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.about_support_heading),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.about_support_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            Surface(
                shape = XmdShapes.S,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val clipboard = supportContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("xmd_upi_id", upiId))
                            Toast.makeText(supportContext, R.string.about_upi_copied, Toast.LENGTH_SHORT).show()
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.about_upi_id_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = upiId,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Icon(
                        imageVector = Icons.Copy,
                        contentDescription = stringResource(R.string.about_upi_copy),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    try {
                        val uri = Uri.parse("upi://pay?pa=$upiId&pn=Utsav%20Rajput&cu=INR")
                        supportContext.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: Exception) {
                        Toast.makeText(supportContext, R.string.about_upi_no_app, Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = XmdShapes.S,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
            ) {
                Icon(Icons.MonetizationOn, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.about_upi_send),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // ===== Updates =====
        Spacer(Modifier.height(8.dp))
        SettingsSectionHeader(title = stringResource(R.string.about_updates_title), icon = Icons.Refresh)

        SettingsSectionCard {
            SwitchSettingRow(
                title = stringResource(R.string.about_auto_check_for_updates),
                subtitle = stringResource(R.string.about_check_on_startup),
                checked = autoCheckForUpdates,
                onCheckedChange = onAutoCheckForUpdatesChanged,
            )
            SettingsDivider()
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.about_update_channel_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.about_update_channel_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    ToggleButton(
                        checked = updateChannel == Settings.UpdateChannel.STABLE,
                        onCheckedChange = { onUpdateChannelChanged(Settings.UpdateChannel.STABLE) },
                        modifier = Modifier.weight(1f),
                        shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                    ) {
                        Text(stringResource(R.string.about_update_channel_stable))
                    }
                    ToggleButton(
                        checked = updateChannel == Settings.UpdateChannel.PREVIEW,
                        onCheckedChange = { onUpdateChannelChanged(Settings.UpdateChannel.PREVIEW) },
                        modifier = Modifier.weight(1f),
                        shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    ) {
                        Text(stringResource(R.string.about_update_channel_preview))
                    }
                }

                Button(
                    onClick = onCheckForUpdateClick,
                    enabled = !isCheckingForUpdate,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = XmdShapes.S,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Sync,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            if (isCheckingForUpdate) R.string.about_checking_for_updates
                            else R.string.about_check_for_updates_now,
                        ),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // ===== Developers (GitHub contributors, cached 72h) =====
        AboutContributorsSection(githubRepoUrl = stringResource(R.string.about_github_url))

        // ===== License =====
        Spacer(Modifier.height(8.dp))
        SettingsSectionHeader(title = stringResource(R.string.about_license_title), icon = Icons.Article)

        SettingsSectionCard(contentPadding = PaddingValues(16.dp)) {
            Row {
                Icon(
                    imageVector = Icons.Article,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp).padding(top = 2.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "AGPL-3.0",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.about_license_body),
                        style = MaterialTheme.typography.bodyMedium,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(
            text = stringResource(R.string.about_made_by),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        )
    }
}
