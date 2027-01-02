@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.downloads

import java.util.UUID
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import com.invictus.xmd.ui.components.XmdAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.invictus.xmd.R
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import com.invictus.xmd.domain.browser.MediaSniffer
import com.invictus.xmd.domain.download.CategoryDetector
import com.invictus.xmd.domain.download.DownloadEngine
import com.invictus.xmd.domain.download.DownloadCategory
import com.invictus.xmd.domain.download.YtDlpManager
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.repository.QueueRepository
import com.invictus.xmd.ui.MainActivity
import com.invictus.xmd.ui.components.AppFilterChip
import com.invictus.xmd.ui.components.ChipGrid
import com.invictus.xmd.ui.components.ChipLabel
import com.invictus.xmd.ui.components.ChipRow
import com.invictus.xmd.ui.components.StartChipButton
import com.invictus.xmd.ui.components.WideDialogProperties
import com.invictus.xmd.ui.components.wideDialogWidth
import com.invictus.xmd.ui.settings.DnsSettingsDialog
import com.invictus.xmd.utils.LinkParser
import com.invictus.xmd.utils.media.MediaPlaybackUtils
import com.invictus.xmd.utils.storage.FileNameUtils
import com.invictus.xmd.utils.media.MediaDurationUtils
import com.invictus.xmd.utils.storage.OnDuplicateStrategy

/**
 * Phase A conversion of MainActivity.showAddDownloadDialog() -- previously
 * a MaterialAlertDialogBuilder wrapping dialog_add_download.xml. All
 * network/probe side effects (yt-dlp format probe, real-filename probe,
 * YouTube oEmbed title probe, magnet display-name parsing) are still
 * MainActivity's own suspend/pure functions, passed in as lambdas so this
 * file owns UI/state only -- same split DnsSettingsDialog established.
 * [YtDlpManager.probeFormats] itself only needs a Context (via
 * [LocalContext]), so it's called directly here rather than threaded
 * through a lambda.
 *
 * [onDetectedTorrentLink] fires the instant the link field looks like a
 * magnet/torrent link (mirrors the old doAfterTextChanged's immediate
 * dialog?.dismiss() + showAddTorrentDialog() redirect) -- the caller is
 * expected to close this dialog and open the torrent one.
 *
 * Note: the streams list (opened by the "Streams" chip after Audio) nests a scrollable Column inside this
 * dialog's own scrollable Column (the old XML used a NestedScrollView with
 * a manual touch-intercept listener for the same reason). Compose handles
 * nested vertical scroll reasonably but this pairing hasn't been verified
 * on a real device yet -- flagged in the phase summary.
 */
@Composable
fun AddDownloadDialog(
    initialLink: String,
    /** Pre-fills the Name field -- used when the browser's own download
     *  intercept (WebView's DownloadListener) already has a guessed or
     *  probed filename by the time this dialog opens, so the user isn't
     *  starting from a blank field for a link they didn't type themselves. */
    initialName: String = "",
    defaultSavePath: String,
    magnetDisplayName: (String) -> String?,
    extractYoutubeFallbackName: (String) -> String,
    probeYoutubeTitle: suspend (String) -> String?,
    probeRealFilename: suspend (String) -> String?,
    onDetectedTorrentLink: (String) -> Unit,
    onPickTorrentFile: () -> Unit,
    /** False hides the "Pick .torrent file instead" button entirely --
     *  used when this dialog was opened from the browser's own download
     *  click (WebView's DownloadListener), where the link is already a
     *  concrete http(s) download and offering a torrent-file picker makes
     *  no sense. Manual "Add download" entry points (FAB, retry, share
     *  intent) keep the default true. */
    allowPickTorrentFile: Boolean = true,
    onCopyLink: (String) -> Unit,
    onPasteRequest: () -> String?,
    onChangeSaveDir: (onPicked: (String) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    /** Non-null only for manual entry points: when the typed/pasted link is a
     *  website (not a file), the Start button becomes "Open in Browser" and
     *  calls this instead of enqueueing a download. */
    onOpenInBrowser: ((String) -> Unit)? = null,
    onStart: (
        link: String,
        name: String?,
        saveDir: String?,
        quality: YtDlpManager.QualityOption?,
        audioFormat: Settings.AudioFormatPreset,
        duplicateStrategy: OnDuplicateStrategy?,
        scheduleMode: com.invictus.xmd.domain.download.ScheduleMode,
        scheduledAtMs: Long,
        windowStartMinute: Int,
        windowEndMinute: Int,
        windowDaysMask: Int,
        sponsorBlockMode: YtDlpManager.SponsorBlockMode,
        sponsorBlockCategories: Set<String>,
        embedSubtitles: Boolean,
        subtitleLanguages: Set<String>,
        // yt-dlp's probed duration for this link, in seconds -- null for a
        // playlist entry (every video in a bulk playlist add stays in
        // VIDEOS regardless of length, no per-entry Movies split) or when
        // probing hasn't resolved it yet. Used to route >=100min videos
        // into the Movies category instead of Videos (see
        // MediaDurationUtils.resolveYoutubeCategory).
        durationSeconds: Int?,
        // Shared across every onStart call in one playlist bulk-add (a
        // fresh UUID per Start tap) -- null for a single, non-playlist
        // download. See QueueRepository.maybeGeneratePlaylistFile.
        playlistBatchId: String?,
        // yt-dlp's playlist title, for naming the .m3u8 -- null outside a
        // playlist bulk-add.
        playlistTitle: String?,
        // The "Playlist file" Advanced toggle's value at Start time --
        // always false outside a playlist bulk-add.
        generatePlaylistFile: Boolean,
    ) -> Unit,
    /** Playlist entries for the "choose videos" picker; empty result for a non-playlist link. Full flavor only -- lite returns empty. */
    probePlaylist: suspend (String) -> YtDlpManager.PlaylistProbeResult = { YtDlpManager.PlaylistProbeResult(null, emptyList()) },
) {
    val context = LocalContext.current
    var link by remember { mutableStateOf(initialLink) }
    var name by remember { mutableStateOf(initialName) }
    var nameManuallyEdited by remember { mutableStateOf(false) }
    // True while the server's real filename is still being looked up. Starting the download in that
    // window must not lock in the URL-derived placeholder (often an opaque hash), see onStart below.
    // Starts true for a plain link: the name field first holds the URL-derived guess (often a hash) and the
    // lookup has not even begun when the dialog opens, so an immediate Start must not lock that guess in.
    var nameProbePending by remember {
        mutableStateOf(
            initialLink.isNotBlank() && !LinkParser.isMagnetLink(initialLink) &&
                !LinkParser.isYoutubeLink(initialLink) &&
                com.invictus.xmd.domain.browser.MediaSniffer.nameHintFor(initialLink) == null
        )
    }
    var customSaveDir by remember { mutableStateOf<String?>(null) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var audioFormatPreset by remember { mutableStateOf(Settings.presetAudioFormat()) }

    // ── SponsorBlock + Subtitles (header chips) ──────────────────────────
    // Both chips start from their Settings > YouTube defaults and can be
    // flipped per download. The chip is the on/off switch; the Advanced
    // section only picks Mark vs Remove, and the categories always come from
    // Settings. Subtitles embed every available language.
    var sponsorBlockOn by remember { mutableStateOf(Settings.sponsorBlockDefaultOn()) }
    var sponsorBlockAction by remember { mutableStateOf(Settings.sponsorBlockMode()) }
    val sponsorBlockCategories = remember { Settings.sponsorBlockCategories() }
    var subtitlesOn by remember { mutableStateOf(Settings.subtitlesDefaultOn()) }
    val moveSbSubsToAdvanced = remember { Settings.moveSponsorSubsToAdvanced() }
    // Resolution & Format section collapse (chevron in its header).
    var qualityExpanded by remember { mutableStateOf(true) }

    // ── Playlist picker ──────────────────────────────────────────────────
    var playlistResult by remember { mutableStateOf<YtDlpManager.PlaylistProbeResult?>(null) }
    var playlistProbing by remember { mutableStateOf(false) }
    var playlistPickerOpen by remember { mutableStateOf(false) }
    val selectedPlaylistIds = remember { mutableStateListOf<String>() }
    // A bare /playlist?list=... link has no single video to fall back to,
    // so there's nothing for "Just this video" to mean -- the toggle is
    // skipped entirely and the picker list is the only view for it. Only a
    // /watch?v=...&list=... link (a specific video that happens to sit
    // inside a playlist) gets the "Just this video" vs "Choose videos"
    // choice.
    val isBarePlaylistLink = remember(link) { LinkParser.isBareYoutubePlaylistLink(link.trim()) }
    // Advanced > "Playlist file" toggle -- off by default, only surfaced
    // (see the Advanced section below) while a playlist is loaded. See
    // PlaylistFileUtils.writeM3u8 for what turning it on produces.
    var createPlaylistFile by remember { mutableStateOf(false) }

    var onDuplicateStrategy by remember { mutableStateOf<OnDuplicateStrategy?>(null) }
    var showSolutionsDialog by remember { mutableStateOf(false) }
    var showHttpSettingsDialog by remember { mutableStateOf(false) }
    var scheduleMode by remember { mutableStateOf(com.invictus.xmd.domain.download.ScheduleMode.NONE) }
    var scheduledAtMs by remember { mutableStateOf(0L) }
    var windowStartMinute by remember { mutableStateOf(-1) }
    var windowEndMinute by remember { mutableStateOf(-1) }
    var windowDaysMask by remember { mutableStateOf(0x7F) }

    LaunchedEffect(name, customSaveDir) {
        onDuplicateStrategy = null
    }

    val category = remember(link, name) { CategoryDetector.detect(link, hint = name) }
    val trimmedName = name.trim()
    val queueItems by QueueRepository.items.collectAsStateWithLifecycle()

    val needsYtDlp = LinkParser.needsYtDlp(link)
    val isGeneric = !LinkParser.isYoutubeLink(link)
    val looksLikeWebpage = remember(link, onOpenInBrowser) {
        onOpenInBrowser != null && LinkParser.isLikelyWebpage(link)
    }
    // "Download anyway" escape hatch: an extensionless direct-file link can
    // look exactly like a webpage, so the user can always force a download.
    var forceDownload by remember(link) { mutableStateOf(false) }
    val isWebpage = looksLikeWebpage && !forceDownload
    val needsPrepare = remember(link) {
        val trimmed = link.trim()
        trimmed.isNotBlank() && (LinkParser.isShareLink(trimmed) || LinkParser.isFitgirlPage(trimmed))
    }
    val isMediaLink = remember(link, category, needsYtDlp, isWebpage, isBarePlaylistLink) {
        val trimmed = link.trim()
        !isWebpage && !isBarePlaylistLink && trimmed.isNotBlank() && (
            category == DownloadCategory.VIDEOS ||
            category == DownloadCategory.MUSIC ||
            category == DownloadCategory.MOVIES ||
            category == DownloadCategory.SHOWS ||
            needsYtDlp ||
            MediaSniffer.classifyUrl(trimmed) != null ||
            LinkParser.isHlsOrDashLink(trimmed)
        )
    }

    var selectedQualityLabel by remember { mutableStateOf<String?>(null) }
    var selectedQualityOption by remember { mutableStateOf<YtDlpManager.QualityOption?>(null) }
    var streamsExpanded by remember { mutableStateOf(false) }
    var advancedLoading by remember { mutableStateOf(false) }
    var advancedFormats by remember { mutableStateOf<List<YtDlpManager.ProbedFormat>>(emptyList()) }
    var advancedDurationSeconds by remember { mutableStateOf<Int?>(null) }
    var selectedAdvancedFormat by remember { mutableStateOf<YtDlpManager.ProbedFormat?>(null) }

    var availableQualityOptions by remember(needsYtDlp, isGeneric) {
        mutableStateOf<List<YtDlpManager.QualityOption>>(
            if (needsYtDlp) YtDlpManager.standardQualityOptions(isGenericOrHls = isGeneric) else emptyList()
        )
    }

    val videoOptions = remember(availableQualityOptions) { availableQualityOptions.filter { !it.isAudioOnly } }
    val audioOption = remember(availableQualityOptions) {
        availableQualityOptions.firstOrNull { it.isAudioOnly }
            ?: YtDlpManager.QualityOption("Audio", YtDlpManager.AUDIO_ONLY_SELECTOR, isAudioOnly = true)
    }
    // Streams chip label doubles as a status: "Streams…" while probing,
    // "Streams (N)" once formats are in, plain (and disabled) when the
    // probe found nothing -- so the chip never opens onto an empty list.
    val streamsLabel = when {
        advancedLoading -> "$STREAMS_CHIP_LABEL\u2026"
        advancedFormats.isNotEmpty() -> "$STREAMS_CHIP_LABEL (${advancedFormats.size})"
        else -> STREAMS_CHIP_LABEL
    }
    val qualityItems = remember(videoOptions, streamsLabel) { videoOptions.map { it.label } + "Audio" + streamsLabel }

    val finalQualityOption = selectedQualityOption

    // Duplicate check. A direct download's target is the typed name (extension included). A yt-dlp
    // download is named by title only and gets mp4/mkv/m4a/... when it finishes, in the folder of its
    // category (music / video / movie), so look for a finished file with that title there instead.
    val ytCategory = remember(finalQualityOption, advancedDurationSeconds) {
        MediaDurationUtils.resolveYoutubeCategory(finalQualityOption?.isAudioOnly == true, advancedDurationSeconds)
    }
    val plannedFile = remember(trimmedName, customSaveDir, category, ytCategory, link, needsYtDlp) {
        if (trimmedName.isNotBlank()) {
            FileNameUtils.resolveDestinationFile(
                trimmedName, customSaveDir, if (needsYtDlp) ytCategory else category, link,
            )
        } else null
    }
    val existingYtFile = remember(plannedFile, needsYtDlp) {
        if (needsYtDlp) plannedFile?.let { FileNameUtils.findExistingYtDlpFile(it.parentFile, it.name) } else null
    }
    val targetFile = existingYtFile ?: plannedFile
    val conflictingItem = remember(plannedFile, existingYtFile, queueItems) {
        plannedFile?.let { FileNameUtils.findConflictingDownload(it, queueItems) }
            ?: existingYtFile?.let { FileNameUtils.findConflictingDownload(it, queueItems) }
    }
    val diskFileExists = remember(targetFile) {
        targetFile?.exists() == true
    }
    val isDuplicate = conflictingItem != null || diskFileExists
    // What actually goes to onStart: the chip is the on/off switch, Advanced
    // supplies Mark vs Remove. Subtitles can't apply to an audio-only pick.
    val effectiveSponsorBlockMode =
        if (sponsorBlockOn) sponsorBlockAction else YtDlpManager.SponsorBlockMode.OFF
    val effectiveEmbedSubtitles = subtitlesOn && finalQualityOption?.isAudioOnly != true

    // SponsorBlock + Subtitles switches. Rendered either in the dialog's main
    // body or inside Advanced, per Settings.moveSponsorSubsToAdvanced().
    val sponsorSubsToggles: @Composable () -> Unit = {
        // Two compact chips side by side (one row instead of two) so the
        // dialog stays short and both stay visible without scrolling.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            DialogToggleChip(
                title = stringResource(R.string.download_dialog_sponsorblock_title),
                icon = Icons.Shield,
                checked = sponsorBlockOn,
                onCheckedChange = { sponsorBlockOn = it },
                modifier = Modifier.weight(1f),
            )
            DialogToggleChip(
                title = stringResource(R.string.download_dialog_subtitles_title),
                icon = Icons.Subtitles,
                checked = subtitlesOn && finalQualityOption?.isAudioOnly != true,
                enabled = finalQualityOption?.isAudioOnly != true,
                onCheckedChange = { subtitlesOn = it },
                modifier = Modifier.weight(1f),
            )
        }
    }

    // SponsorBlock Mark/Remove picker; shown while the SponsorBlock chip is on.
    val sponsorBlockActionRow: @Composable () -> Unit = {
        AnimatedVisibility(visible = sponsorBlockOn) {
            Column {
                Spacer(Modifier.height(14.dp))
                ChipLabel(stringResource(R.string.download_dialog_sponsorblock_title))
                val sbMarkLabel = stringResource(R.string.download_dialog_sponsorblock_mark)
                val sbRemoveLabel = stringResource(R.string.download_dialog_sponsorblock_remove)
                ChipRow(
                    modifier = Modifier.fillMaxWidth(),
                    options = listOf(sbMarkLabel, sbRemoveLabel),
                    selected = if (sponsorBlockAction == YtDlpManager.SponsorBlockMode.REMOVE) sbRemoveLabel else sbMarkLabel,
                    onSelected = { index ->
                        sponsorBlockAction = if (index == 1) YtDlpManager.SponsorBlockMode.REMOVE
                        else YtDlpManager.SponsorBlockMode.MARK
                    },
                )
            }
        }
    }

    // Reset quality selection + kick off the advanced probe whenever the
    // effective link changes -- mirrors updateQualitySection()'s
    // currentQualityLink guard via the LaunchedEffect key.
    LaunchedEffect(link) {
        val trimmed = link.trim()
        if (!LinkParser.isYoutubePlaylistLink(trimmed)) {
            playlistResult = null
            return@LaunchedEffect
        }
        playlistProbing = true
        val result = probePlaylist(trimmed)
        playlistProbing = false
        playlistResult = result
        // Pre-select everything -- "Add all N" is the common case; unchecking
        // a couple is less friction than starting from an all-empty list.
        selectedPlaylistIds.clear()
        selectedPlaylistIds.addAll(result.entries.map { it.id })
        // Bare playlist link: no "this video" to offer, so land straight on
        // the picker list instead of the (meaningless, here) "Just this
        // video" default.
        playlistPickerOpen = LinkParser.isBareYoutubePlaylistLink(trimmed)
    }

    LaunchedEffect(link, needsYtDlp) {
        streamsExpanded = false
        sponsorBlockOn = Settings.sponsorBlockDefaultOn()
        sponsorBlockAction = Settings.sponsorBlockMode()
        subtitlesOn = Settings.subtitlesDefaultOn()
        playlistResult = null
        playlistPickerOpen = false
        selectedPlaylistIds.clear()
        createPlaylistFile = false
        if (!needsYtDlp) {
            selectedQualityLabel = null
            selectedQualityOption = null
            advancedFormats = emptyList()
            selectedAdvancedFormat = null
            availableQualityOptions = emptyList()
            return@LaunchedEffect
        }
        val defaultStdOptions = YtDlpManager.standardQualityOptions(isGenericOrHls = isGeneric)
        availableQualityOptions = defaultStdOptions
        val savedQuality = Settings.ytDlpPickerPreselectLabel()
        val initialVideoOptions = defaultStdOptions.filter { !it.isAudioOnly }
        val initialItems = initialVideoOptions.map { it.label } + "Audio"
        val initial = when {
            savedQuality.startsWith("Audio", ignoreCase = true) -> "Audio"
            savedQuality.isNotBlank() && initialItems.contains(savedQuality) -> savedQuality
            initialItems.contains("1080p") -> "1080p"
            initialItems.contains("720p") -> "720p"
            else -> initialItems.firstOrNull() ?: "1080p"
        }
        selectedQualityLabel = initial
        selectedQualityOption = if (initial == "Audio") audioOption
        else initialVideoOptions.firstOrNull { it.label == initial }
        selectedAdvancedFormat = null

        advancedLoading = true
        advancedFormats = emptyList()
        val probe = withContext(Dispatchers.IO) { YtDlpManager.probeFormats(link, context) }
        advancedLoading = false
        advancedDurationSeconds = probe.durationSeconds
        if (!nameManuallyEdited && !probe.title.isNullOrBlank()) {
            name = probe.title
        }
        val sorted = probe.formats.sortedWith(
            compareByDescending<YtDlpManager.ProbedFormat> { it.height ?: -1 }
                .thenByDescending { it.fps ?: -1 }
                .thenByDescending { it.tbr ?: -1.0 }
        )
        advancedFormats = sorted

        if (sorted.isNotEmpty()) {
            val probedQualityOptions = YtDlpManager.qualityOptionsFromProbedFormats(sorted, isGenericOrHls = isGeneric)
            if (probedQualityOptions.isNotEmpty()) {
                availableQualityOptions = probedQualityOptions
                val updatedVideoOptions = probedQualityOptions.filter { !it.isAudioOnly }
                val updatedItems = updatedVideoOptions.map { it.label } + "Audio"
                val prevLabel = selectedQualityLabel
                val newSelection = when {
                    prevLabel?.startsWith("Audio", ignoreCase = true) == true -> "Audio"
                    savedQuality.startsWith("Audio", ignoreCase = true) -> "Audio"
                    savedQuality.isNotBlank() && updatedItems.contains(savedQuality) -> savedQuality
                    prevLabel != null && updatedItems.contains(prevLabel) -> prevLabel
                    updatedItems.contains("1080p") -> "1080p"
                    updatedItems.contains("720p") -> "720p"
                    else -> updatedItems.firstOrNull() ?: "1080p"
                }
                selectedQualityLabel = newSelection
                selectedQualityOption = if (newSelection == "Audio") {
                    probedQualityOptions.firstOrNull { it.isAudioOnly } ?: audioOption
                } else {
                    updatedVideoOptions.firstOrNull { it.label == newSelection }
                }
            }
        }
    }

    // Name auto-fill -- mirrors updateNameForLink(), skipped once the user
    // has edited the name field by hand.
    LaunchedEffect(link, nameManuallyEdited) {
        if (nameManuallyEdited) return@LaunchedEffect
        if (link.isBlank()) {
            name = ""
            nameProbePending = false
            return@LaunchedEffect
        }
        when {
            LinkParser.isMagnetLink(link) -> {
                nameProbePending = false
                magnetDisplayName(link)?.takeIf { it.isNotBlank() }?.let { name = it }
            }
            LinkParser.isYoutubeLink(link) -> {
                nameProbePending = false
                name = extractYoutubeFallbackName(link)
                val probed = probeYoutubeTitle(link)
                if (!nameManuallyEdited && !probed.isNullOrBlank()) name = probed
            }
            else -> {
                // A name chosen by the browser's video sheet (page title + real extension) beats the generic
                // URL guess ("videoplayback"), and only a server-given name with an extension may replace it.
                val hint = com.invictus.xmd.domain.browser.MediaSniffer.nameHintFor(link)
                val guessed = hint ?: DownloadEngine.filenameFromLink(link).ifBlank { DownloadEngine.filenameFromUrl(link) }
                if (guessed.isNotBlank()) name = guessed
                // A browser-chosen name is already a good one: starting early must keep it, not hand the
                // download back to the service to re-resolve (which would fall to "videoplayback").
                nameProbePending = hint == null
                val probed = try {
                    probeRealFilename(link)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Typed/pasted text that isn't a URL must never crash the dialog.
                    null
                } finally {
                    nameProbePending = false
                }
                if (!nameManuallyEdited && !probed.isNullOrBlank() &&
                    (hint == null || probed.substringAfterLast('.', "").length in 2..4)
                ) name = probed
            }
        }
    }

    XmdAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.wideDialogWidth(),
        properties = WideDialogProperties,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = when {
                        needsPrepare -> Icons.Sync
                        LinkParser.isYoutubeLink(link) -> Icons.Youtube
                        needsYtDlp -> Icons.Video
                        else -> Icons.Download
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = if (needsPrepare) stringResource(R.string.action_prepare) + " " + stringResource(R.string.download_dialog_title)
                    else stringResource(R.string.download_dialog_title),
                    modifier = Modifier.weight(1f),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isMediaLink) {
                        IconButton(shapes = androidx.compose.material3.IconButtonDefaults.shapes(), 
                            onClick = {
                                MediaPlaybackUtils.openMediaInExternalPlayer(
                                    context = context,
                                    url = link.trim(),
                                    isAudioOnly = selectedQualityOption?.isAudioOnly == true,
                                )
                            },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.PlayCircle,
                                contentDescription = stringResource(R.string.download_dialog_play_external),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                    if (!needsYtDlp && !LinkParser.isMagnetLink(link)) {
                        IconButton(shapes = androidx.compose.material3.IconButtonDefaults.shapes(), 
                            onClick = { showHttpSettingsDialog = true },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.More,
                                contentDescription = stringResource(R.string.download_settings_title),
                                tint = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.torrent_dialog_link_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(shapes = androidx.compose.material3.IconButtonDefaults.shapes(), 
                            onClick = { onCopyLink(link) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Copy,
                                contentDescription = stringResource(R.string.torrent_dialog_copy_link),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(shapes = androidx.compose.material3.IconButtonDefaults.shapes(), 
                            onClick = {
                                val pasted = onPasteRequest()
                                if (!pasted.isNullOrBlank()) {
                                    if (LinkParser.isTorrentLink(pasted) && pasted.contains("xt=", ignoreCase = true)) {
                                        onDetectedTorrentLink(pasted)
                                    } else {
                                        nameManuallyEdited = false
                                        link = pasted
                                    }
                                }
                            },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Paste,
                                contentDescription = stringResource(R.string.dialog_paste_link),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = link,
                    onValueChange = { text ->
                        link = text
                        if (LinkParser.isTorrentLink(text) && text.contains("xt=", ignoreCase = true)) {
                            onDetectedTorrentLink(text)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    placeholder = { Text(stringResource(R.string.download_dialog_link_hint)) },
                    minLines = 2,
                    maxLines = 4,
                )

                val showPickTorrent = allowPickTorrentFile && !needsYtDlp && (link.isBlank() || LinkParser.isMagnetLink(link))
                if (showPickTorrent) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onPickTorrentFile,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Folder,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.torrent_dialog_pick_file))
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    stringResource(R.string.torrent_dialog_name_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; nameManuallyEdited = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    placeholder = { Text(stringResource(R.string.download_dialog_name_placeholder)) },
                    maxLines = 2,
                    isError = isDuplicate && onDuplicateStrategy == null,
                )

                if (isDuplicate && onDuplicateStrategy == null) {
                    Text(
                        text = stringResource(R.string.download_already_exists),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                    )
                } else if (isDuplicate && onDuplicateStrategy != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val strategyText = when (onDuplicateStrategy) {
                            OnDuplicateStrategy.AddNumbered -> stringResource(R.string.download_strategy_add_a_numbered_file)
                            OnDuplicateStrategy.ResumeExisting -> stringResource(R.string.download_strategy_resume_existing)
                            else -> stringResource(R.string.download_strategy_override_existing_file)
                        }
                        Text(
                            text = strategyText,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                        )
                        TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), 
                            onClick = { showSolutionsDialog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(stringResource(R.string.change_solution), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                // ── Playlist picker ──────────────────────────────────────
                // Only for an actual /playlist or ...&list=... link; a plain
                // single-video URL never triggers the probe (playlistResult
                // stays null), so this block simply doesn't render for it.
                val playlistEntries = playlistResult?.entries.orEmpty()
                if (playlistProbing || playlistEntries.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.ViewList,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (playlistProbing) {
                                        stringResource(R.string.download_dialog_playlist_loading)
                                    } else {
                                        stringResource(R.string.download_dialog_playlist_detected, playlistEntries.size)
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                if (playlistProbing) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                }
                            }
                            if (!playlistProbing && playlistEntries.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                // Bare /playlist?list=... link: there's no
                                // single "this video" to fall back to, so
                                // the toggle would just be a confusing
                                // no-op choice -- skip straight to the
                                // picker list. Only a /watch?v=...&list=...
                                // link (one specific video, incidentally
                                // inside a playlist) gets the choice.
                                if (!isBarePlaylistLink) {
                                    ChipRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        options = listOf(
                                            stringResource(R.string.download_dialog_playlist_just_this),
                                            stringResource(R.string.download_dialog_playlist_choose),
                                        ),
                                        selected = if (playlistPickerOpen) {
                                            stringResource(R.string.download_dialog_playlist_choose)
                                        } else {
                                            stringResource(R.string.download_dialog_playlist_just_this)
                                        },
                                        onSelected = { index -> playlistPickerOpen = index == 1 },
                                    )
                                }
                                AnimatedVisibility(visible = playlistPickerOpen || isBarePlaylistLink) {
                                    Column {
                                        Spacer(Modifier.height(10.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = stringResource(
                                                    R.string.download_dialog_playlist_selected_count,
                                                    selectedPlaylistIds.size, playlistEntries.size,
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.weight(1f),
                                            )
                                            TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), 
                                                onClick = {
                                                    if (selectedPlaylistIds.size == playlistEntries.size) {
                                                        selectedPlaylistIds.clear()
                                                    } else {
                                                        selectedPlaylistIds.clear()
                                                        selectedPlaylistIds.addAll(playlistEntries.map { it.id })
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    text = if (selectedPlaylistIds.size == playlistEntries.size) {
                                                        stringResource(R.string.download_dialog_playlist_select_none)
                                                    } else {
                                                        stringResource(R.string.download_dialog_playlist_select_all)
                                                    },
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        LazyColumn(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(max = 260.dp),
                                        ) {
                                            items(playlistEntries, key = { it.id }) { entry ->
                                                val checked = entry.id in selectedPlaylistIds
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .toggleable(
                                                            value = checked,
                                                            onValueChange = { on ->
                                                                if (on) selectedPlaylistIds.add(entry.id)
                                                                else selectedPlaylistIds.remove(entry.id)
                                                            },
                                                        )
                                                        .padding(vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Checkbox(checked = checked, onCheckedChange = null)
                                                    Spacer(Modifier.width(4.dp))
                                                    Text(
                                                        text = entry.title,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    val durationText = formatPlaylistEntryDuration(entry.durationSeconds)
                                                    if (durationText != null) {
                                                        Spacer(Modifier.width(6.dp))
                                                        Text(
                                                            text = durationText,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (needsYtDlp) {
                    Spacer(Modifier.height(14.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { qualityExpanded = !qualityExpanded }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.download_dialog_quality_label),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.ArrowDown,
                            contentDescription = null,
                            modifier = Modifier
                                .size(16.dp)
                                .rotate(if (qualityExpanded) 0f else -90f),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    AnimatedVisibility(visible = qualityExpanded) {
                    Column {
                    // Chip grid instead of a dropdown -- every quality rung
                    // is a single tap, same pattern as the yt-dlp settings
                    // screen's quality/audio pickers. "Streams" is the last
                    // chip; it opens the raw probed stream list below and is
                    // only highlighted once one of those streams is picked.
                    ChipGrid(
                        modifier = Modifier.fillMaxWidth(),
                        options = qualityItems,
                        selected = if (selectedAdvancedFormat != null) streamsLabel else selectedQualityLabel ?: "",
                        onSelected = { index ->
                            val item = qualityItems[index]
                            if (index == qualityItems.lastIndex) {
                                streamsExpanded = !streamsExpanded
                            } else {
                                // Picking a ladder rung (or Audio) while the probed
                                // streams list is open makes it stale -- close it
                                // rather than leaving it showing options for the
                                // previous height.
                                streamsExpanded = false
                                selectedQualityLabel = item
                                selectedAdvancedFormat = null
                                selectedQualityOption = if (item == "Audio") audioOption
                                else videoOptions.firstOrNull { it.label == item }
                            }
                        },
                        columns = 4,
                        wrapLongLabels = true,
                        disabledOptions = if (advancedFormats.isEmpty()) setOf(streamsLabel) else emptySet(),
                    )
                    // Tells the user whether the chips above are the video's real
                    // qualities (probed) or just the default ladder, plus the
                    // selected quality's details (fps/codec/approx. size).
                    val qualityHint: String? = when {
                        advancedLoading -> stringResource(R.string.download_dialog_quality_checking)
                        advancedFormats.isEmpty() -> stringResource(R.string.download_dialog_quality_unverified)
                        else -> {
                            val count = videoOptions.size
                            val detail = qualityDetailText(
                                selectedQualityOption?.height, advancedFormats, advancedDurationSeconds,
                            )
                            val base = stringResource(R.string.download_dialog_quality_available, count)
                            if (detail != null) stringResource(R.string.download_dialog_quality_size, base, detail) else base
                        }
                    }
                    if (qualityHint != null && needsYtDlp) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            qualityHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // Nothing found on a social post (say, a text-only one): offer the page itself.
                    if (!advancedLoading && advancedFormats.isEmpty() && LinkParser.isSocialVideoLink(link)) {
                        TextButton(
                            onClick = {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link.trim()))
                                        .setClass(context, com.invictus.xmd.ui.MainActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                                onDismiss()
                            },
                        ) {
                            Text(stringResource(R.string.download_dialog_open_in_browser))
                        }
                    }
                    if (selectedQualityLabel == "Audio") {
                        val audioFormatChoices = listOf(
                            "MP3" to Settings.AudioFormatPreset.MP3,
                            "M4A" to Settings.AudioFormatPreset.M4A,
                            "Opus" to Settings.AudioFormatPreset.OPUS,
                            "Original" to Settings.AudioFormatPreset.ORIGINAL,
                        )
                        Spacer(Modifier.height(10.dp))
                        ChipLabel(stringResource(R.string.settings_audio_format_title))
                        ChipRow(
                            modifier = Modifier.fillMaxWidth(),
                            options = audioFormatChoices.map { it.first },
                            selected = audioFormatChoices.firstOrNull { it.second == audioFormatPreset }?.first ?: "MP3",
                            onSelected = { index -> audioFormatPreset = audioFormatChoices[index].second },
                        )
                    }


                    AnimatedVisibility(visible = streamsExpanded) {
                        Column {
                            Spacer(Modifier.height(10.dp))
                            ChipLabel(stringResource(R.string.download_dialog_advanced_streams_title))
                            when {
                                advancedLoading -> Text(
                                    stringResource(R.string.download_dialog_advanced_streams_probing),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(vertical = 4.dp),
                                )
                                advancedFormats.isEmpty() -> Text(
                                    stringResource(R.string.download_dialog_advanced_streams_empty),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(vertical = 4.dp),
                                )
                                else -> Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 210.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                ) {
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .verticalScroll(rememberScrollState())
                                    ) {
                                        advancedFormats.forEachIndexed { index, format ->
                                            val label = advancedStreamLabel(format, advancedDurationSeconds)
                                            Row(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .selectable(
                                                        selected = selectedAdvancedFormat == format,
                                                        onClick = {
                                                            selectedAdvancedFormat = format
                                                            selectedQualityOption = YtDlpManager.QualityOption(
                                                                label = label,
                                                                formatSelector = YtDlpManager.advancedSelector(format),
                                                                isAudioOnly = format.isAudioOnly,
                                                            )
                                                            if (format.isAudioOnly) selectedQualityLabel = "Audio"
                                                        },
                                                    )
                                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                RadioButton(selected = selectedAdvancedFormat == format, onClick = null)
                                                Text(
                                                    label,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    modifier = Modifier.padding(start = 8.dp),
                                                )
                                            }
                                            if (index < advancedFormats.lastIndex) {
                                                HorizontalDivider(
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    }
                    }
                }

                if (needsYtDlp && !moveSbSubsToAdvanced) {
                    Spacer(Modifier.height(8.dp))
                    sponsorSubsToggles()
                }

                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { advancedExpanded = !advancedExpanded }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.torrent_dialog_advanced_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    // Schedule summary while collapsed -- only when one is
                    // actually set ("Start now" is the default, so nothing shown).
                    if (!advancedExpanded && scheduleMode != com.invictus.xmd.domain.download.ScheduleMode.NONE) {
                        Text(
                            text = com.invictus.xmd.ui.components.scheduleLabel(
                                scheduleMode, scheduledAtMs, windowStartMinute, windowEndMinute, compact = true,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp),
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    Icon(
                        imageVector = Icons.ArrowDown,
                        contentDescription = null,
                        modifier = Modifier
                            .size(16.dp)
                            .rotate(if (advancedExpanded) 0f else -90f),
                    )
                }

                if (advancedExpanded) {
                    // SponsorBlock + Subtitles sit at the very top of Advanced (when moved there).
                    if (needsYtDlp && moveSbSubsToAdvanced) {
                        Spacer(Modifier.height(6.dp))
                        sponsorSubsToggles()
                        sponsorBlockActionRow()
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        stringResource(R.string.torrent_dialog_save_to_label),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    com.invictus.xmd.ui.components.FolderPickerCard(
                        path = customSaveDir ?: defaultSavePath,
                        onChangeClick = { onChangeSaveDir { path -> customSaveDir = path } },
                    )

                    Spacer(Modifier.height(14.dp))
                    com.invictus.xmd.ui.components.ScheduleSelectorRow(
                        scheduleMode = scheduleMode,
                        scheduledAtMs = scheduledAtMs,
                        windowStartMinute = windowStartMinute,
                        windowEndMinute = windowEndMinute,
                        windowDaysMask = windowDaysMask,
                        globalSchedulerEnabled = Settings.schedulerEnabled(),
                        onChanged = { mode, atMs, startMin, endMin, daysMask ->
                            scheduleMode = mode
                            scheduledAtMs = atMs
                            windowStartMinute = startMin
                            windowEndMinute = endMin
                            windowDaysMask = daysMask
                        },
                    )

                    if (needsYtDlp && !moveSbSubsToAdvanced) {
                        sponsorBlockActionRow()
                    }

                    // Only meaningful during a playlist bulk-add -- see
                    // PlaylistFileUtils.writeM3u8 for what turning it on
                    // produces once every video in the batch finishes.
                    if (playlistResult?.entries?.isNotEmpty() == true) {
                        Spacer(Modifier.height(14.dp))
                        ChipLabel(stringResource(R.string.download_dialog_playlist_file_title))
                        ChipRow(
                            modifier = Modifier.fillMaxWidth(),
                            options = listOf(
                                stringResource(R.string.download_dialog_playlist_file_off),
                                stringResource(R.string.download_dialog_playlist_file_on),
                            ),
                            selected = if (createPlaylistFile) {
                                stringResource(R.string.download_dialog_playlist_file_on)
                            } else {
                                stringResource(R.string.download_dialog_playlist_file_off)
                            },
                            onSelected = { index -> createPlaylistFile = index == 1 },
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (isDuplicate && onDuplicateStrategy == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val completedFile = targetFile?.takeIf { it.exists() }
                        ?: conflictingItem?.filePath?.let { File(it) }?.takeIf { it.exists() }
                    if (completedFile != null) {
                        OutlinedButton(
                            onClick = { openFile(context, completedFile) },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(stringResource(R.string.open_existing_file))
                        }
                    }
                    StartChipButton(onClick = { showSolutionsDialog = true }) {
                        Text(stringResource(R.string.show_solutions))
                    }
                }
            } else {
                val playlistEntriesForStart = playlistResult?.entries.orEmpty()
                // A bare playlist link always goes through the picker
                // selection -- there's no "just this video" fallback for it
                // to fall through to (see isBarePlaylistLink above).
                val startingPlaylistSelection =
                    (playlistPickerOpen || isBarePlaylistLink) && playlistEntriesForStart.isNotEmpty()
                StartChipButton(onClick = {
                    // "Remember last" quality: only the standard height rungs and Audio count; a hand-picked
                    // advanced stream is per-video, so it never becomes the next default.
                    if (needsYtDlp && !isWebpage && selectedAdvancedFormat == null) {
                        when {
                            finalQualityOption?.isAudioOnly == true -> Settings.noteYtDlpQualityUsed("Audio")
                            else -> selectedQualityLabel?.takeIf { l -> videoOptions.any { it.label == l } }
                                ?.let(Settings::noteYtDlpQualityUsed)
                        }
                    }
                    if (isWebpage) {
                        onOpenInBrowser?.invoke(link.trim())
                    } else if (startingPlaylistSelection) {
                        // One onStart call per selected entry -- reuses the
                        // exact same enqueue path as a single download, just
                        // looped, so no new plumbing was needed in the two
                        // callers (MainActivity / ShareReceiverActivity).
                        // A fresh batch id ties all of them together so
                        // QueueRepository can tell when the whole batch has
                        // finished (see maybeGeneratePlaylistFile).
                        val batchId = UUID.randomUUID().toString()
                        val batchPlaylistTitle = playlistResult?.playlistTitle
                        playlistEntriesForStart
                            .filter { it.id in selectedPlaylistIds }
                            .forEach { entry ->
                                onStart(
                                    entry.url,
                                    entry.title,
                                    customSaveDir,
                                    finalQualityOption,
                                    audioFormatPreset,
                                    onDuplicateStrategy,
                                    scheduleMode,
                                    scheduledAtMs,
                                    windowStartMinute,
                                    windowEndMinute,
                                    windowDaysMask,
                                    effectiveSponsorBlockMode,
                                    sponsorBlockCategories,
                                    effectiveEmbedSubtitles,
                                    emptySet(),
                                    null, // playlist bulk-add: whole playlist stays in Videos, no per-entry Movies split
                                    batchId,
                                    batchPlaylistTitle,
                                    createPlaylistFile,
                                )
                            }
                    } else if (link.isNotBlank()) {
                        onStart(
                            link.trim(),
                            // Name lookup still running and the user never typed one: send no name, so
                            // the download service resolves the real filename itself (before any file
                            // is created) instead of locking in the placeholder shown in the field.
                            name.trim().takeUnless { it.isBlank() || (nameProbePending && !nameManuallyEdited) },
                            customSaveDir,
                            finalQualityOption,
                            audioFormatPreset,
                            onDuplicateStrategy,
                            scheduleMode,
                            scheduledAtMs,
                            windowStartMinute,
                            windowEndMinute,
                            windowDaysMask,
                            effectiveSponsorBlockMode,
                            sponsorBlockCategories,
                            effectiveEmbedSubtitles,
                            emptySet(),
                            advancedDurationSeconds,
                            null,
                            null,
                            false,
                        )
                    }
                }) {
                    if (isWebpage) {
                        Text(stringResource(R.string.download_dialog_open_in_browser))
                    } else if (needsPrepare) {
                        Icon(
                            imageVector = Icons.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_prepare))
                    } else if (startingPlaylistSelection) {
                        Text(
                            stringResource(
                                R.string.download_dialog_playlist_add_n,
                                selectedPlaylistIds.size,
                            ),
                        )
                    } else {
                        Text(stringResource(R.string.torrent_dialog_start))
                    }
                }
            }
        },
        dismissButton = {
            Row {
                if (looksLikeWebpage && !forceDownload) {
                    TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = { forceDownload = true }) {
                        Text(stringResource(R.string.download_dialog_download_anyway))
                    }
                }
                TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = onDismiss) { Text(stringResource(R.string.torrent_dialog_cancel)) }
            }
        },
    )

    if (showSolutionsDialog) {
        XmdAlertDialog(
            onDismissRequest = { showSolutionsDialog = false },
            modifier = Modifier.wideDialogWidth(),
            properties = WideDialogProperties,
            title = {
                Text(
                    stringResource(R.string.select_a_solution),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column {
                    Text(
                        stringResource(R.string.select_download_strategy_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    DuplicateSolutionCard(
                        title = stringResource(R.string.download_strategy_add_a_numbered_file),
                        description = stringResource(R.string.download_strategy_add_a_numbered_file_description),
                        isSelected = onDuplicateStrategy == OnDuplicateStrategy.AddNumbered,
                        onClick = {
                            onDuplicateStrategy = OnDuplicateStrategy.AddNumbered
                            showSolutionsDialog = false
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    DuplicateSolutionCard(
                        title = stringResource(R.string.download_strategy_override_existing_file),
                        description = stringResource(R.string.download_strategy_override_existing_file_description),
                        isSelected = onDuplicateStrategy == OnDuplicateStrategy.OverrideDownload,
                        onClick = {
                            onDuplicateStrategy = OnDuplicateStrategy.OverrideDownload
                            showSolutionsDialog = false
                        },
                    )
                    if (conflictingItem?.let(FileNameUtils::isResumableWithNewLink) == true) {
                        Spacer(Modifier.height(8.dp))
                        DuplicateSolutionCard(
                            title = stringResource(R.string.download_strategy_resume_existing),
                            description = stringResource(R.string.download_strategy_resume_existing_description),
                            isSelected = onDuplicateStrategy == OnDuplicateStrategy.ResumeExisting,
                            onClick = {
                                onDuplicateStrategy = OnDuplicateStrategy.ResumeExisting
                                showSolutionsDialog = false
                            },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(shapes = androidx.compose.material3.ButtonDefaults.shapes(), onClick = { showSolutionsDialog = false }) {
                    Text(stringResource(R.string.torrent_dialog_cancel))
                }
            }
        )
    }

    if (showHttpSettingsDialog) {
        HttpDownloadSettingsDialog(
            initialConnections = Settings.connectionsPerDownload(),
            initialMaxConcurrent = Settings.maxConcurrentDownloads(),
            initialSpeedLimitKBps = Settings.speedLimitKBps(),
            onDismiss = { showHttpSettingsDialog = false },
            onApply = { newConnections, newMaxConcurrent, newSpeedLimit ->
                Settings.setConnectionsPerDownload(newConnections)
                Settings.setMaxConcurrentDownloads(newMaxConcurrent)
                Settings.setSpeedLimitKBps(newSpeedLimit)
                showHttpSettingsDialog = false
            },
        )
    }
}

@Composable
private fun DuplicateSolutionCard(
    title: String,
    description: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun openFile(context: Context, file: File) {
    try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val ext = file.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (e: Exception) {
        Toast.makeText(context, R.string.open_file_missing, Toast.LENGTH_SHORT).show()
    }
}

private fun advancedStreamLabel(format: YtDlpManager.ProbedFormat, durationSeconds: Int?): String = buildString {
    if (format.height != null) append("${format.height}p") else append("Audio")
    if (format.fps != null && format.fps > 30) append(" ${format.fps}fps")
    append(" \u00b7 ${format.ext.uppercase()}")
    if (format.vcodec != null) append(" \u00b7 ${format.vcodec.substringBefore('.')}")
    if (format.acodec != null && format.isAudioOnly) append(" \u00b7 ${format.acodec.substringBefore('.')}")
    val sizeText = YtDlpManager.formatSize(format, durationSeconds)
    if (sizeText != null) append(" \u00b7 $sizeText")
}

/**
 * "1080p60 · MP4 · ~85.3 MB" for the chosen ladder height, built from the
 * probed streams: best-bitrate video at that height (+ best audio when that
 * video stream is video-only). Null if nothing usable is known.
 */
private fun qualityDetailText(
    height: Int?,
    formats: List<YtDlpManager.ProbedFormat>,
    durationSeconds: Int?,
): String? {
    if (height == null) return null
    val video = formats.filter { !it.isAudioOnly && it.height == height }
        .maxWithOrNull(compareBy<YtDlpManager.ProbedFormat> { it.fps ?: 0 }.thenBy { it.tbr ?: 0.0 })
        ?: return null
    fun bytesOf(f: YtDlpManager.ProbedFormat): Long? = f.sizeBytes
        ?: f.tbr?.takeIf { durationSeconds != null && durationSeconds > 0 }
            ?.let { (it * 1000 / 8 * durationSeconds!!).toLong() }
    val audio = if (video.isVideoOnly) {
        formats.filter { it.isAudioOnly }.maxByOrNull { it.tbr ?: 0.0 }
    } else null
    val vBytes = bytesOf(video)
    val total = if (vBytes == null) null else vBytes + (audio?.let(::bytesOf) ?: 0L)
    return buildString {
        append("${height}p")
        if ((video.fps ?: 0) > 30) append(video.fps)
        append(" \u00b7 ${video.ext.uppercase()}")
        if (total != null) {
            val mb = total / (1024.0 * 1024.0)
            append(" \u00b7 ~")
            append(if (mb >= 1024) "%.2f GB".format(mb / 1024.0) else "%.1f MB".format(mb))
        }
    }
}

private const val STREAMS_CHIP_LABEL = "Streams"

/** "3:45" / "1:02:03" style label for a playlist picker row; null when yt-dlp's flat-playlist probe didn't report a duration for that entry. */
private fun formatPlaylistEntryDuration(durationSeconds: Int?): String? {
    if (durationSeconds == null || durationSeconds < 0) return null
    val hours = durationSeconds / 3600
    val minutes = (durationSeconds % 3600) / 60
    val seconds = durationSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

@Composable
private fun DialogToggleChip(
    title: String,
    icon: com.invictus.xmd.ui.icons.AppIcon,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val dimAlpha = if (enabled) 1f else 0.38f
    Surface(
        onClick = { onCheckedChange(!checked) },
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (checked) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f * dimAlpha))
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f * dimAlpha))
        },
        modifier = modifier.height(40.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = (if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary)
                    .copy(alpha = dimAlpha),
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = (if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
                    .copy(alpha = dimAlpha),
            )
        }
    }
}

@Composable
private fun DialogToggleRow(
    title: String,
    icon: com.invictus.xmd.ui.icons.AppIcon? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val dimAlpha = if (enabled) 1f else 0.38f
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Leading accent icon, same look as the Save to / Schedule rows.
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = dimAlpha),
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = dimAlpha),
            modifier = Modifier.weight(1f),
        )
        Surface(
            onClick = { onCheckedChange(!checked) },
            enabled = enabled,
            shape = RoundedCornerShape(8.dp),
            color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            border = if (checked) {
                BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f * dimAlpha))
            } else {
                BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f * dimAlpha))
            },
            modifier = Modifier
                .width(56.dp)
                .height(32.dp),
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (checked) stringResource(R.string.on) else stringResource(R.string.off),
                    fontSize = 12.sp,
                    fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (checked) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = dimAlpha)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = dimAlpha)
                    },
                )
            }
        }
    }
}

@Composable
private fun HttpDownloadSettingsDialog(
    initialConnections: Int,
    initialMaxConcurrent: Int,
    initialSpeedLimitKBps: Int,
    onDismiss: () -> Unit,
    onApply: (connections: Int, maxConcurrent: Int, speedLimitKBps: Int) -> Unit,
) {
    var connections by remember { mutableIntStateOf(initialConnections.coerceIn(1, 32)) }
    var maxConcurrent by remember { mutableIntStateOf(initialMaxConcurrent.coerceIn(1, 5)) }
    var speedLimitKBps by remember { mutableIntStateOf(initialSpeedLimitKBps.coerceAtLeast(0)) }

    XmdAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.wideDialogWidth(),
        properties = WideDialogProperties,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Settings,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = stringResource(R.string.download_settings_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // 1. Simultaneous downloads
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.conn_concurrent_title),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FilledTonalIconButton(
                                onClick = { if (maxConcurrent > 1) maxConcurrent-- },
                                enabled = maxConcurrent > 1,
                                modifier = Modifier.size(32.dp),
                            ) {
                                Text("−", style = MaterialTheme.typography.titleMedium)
                            }
                            Text(
                                text = maxConcurrent.toString(),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.width(36.dp),
                            )
                            FilledTonalIconButton(
                                onClick = { if (maxConcurrent < 5) maxConcurrent++ },
                                enabled = maxConcurrent < 5,
                                modifier = Modifier.size(32.dp),
                            ) {
                                Text("+", style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // 2. Threads per download
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.threads_per_download),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            contentColor = MaterialTheme.colorScheme.primary,
                        ) {
                            Text(
                                text = connections.toString(),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Slider(
                        value = connections.toFloat(),
                        onValueChange = { connections = it.toInt().coerceIn(1, 32) },
                        valueRange = 1f..32f,
                        steps = 30,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("1", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("32", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // 3. Max download speed
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.max_download_speed),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            contentColor = MaterialTheme.colorScheme.primary,
                        ) {
                            Text(
                                text = formatSpeedLimit(speedLimitKBps),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    val sliderIndex = remember(speedLimitKBps) {
                        val exact = SPEED_SLIDER_STEPS.indexOf(speedLimitKBps)
                        if (exact >= 0) exact.toFloat()
                        else if (speedLimitKBps <= 0) (SPEED_SLIDER_STEPS.size - 1).toFloat()
                        else {
                            val closest = SPEED_SLIDER_STEPS.filter { it > 0 }
                                .minByOrNull { kotlin.math.abs(it - speedLimitKBps) }
                            if (closest != null) SPEED_SLIDER_STEPS.indexOf(closest).toFloat()
                            else (SPEED_SLIDER_STEPS.size - 1).toFloat()
                        }
                    }
                    Slider(
                        value = sliderIndex,
                        onValueChange = {
                            val idx = kotlin.math.round(it).toInt().coerceIn(0, SPEED_SLIDER_STEPS.lastIndex)
                            speedLimitKBps = SPEED_SLIDER_STEPS[idx]
                        },
                        valueRange = 0f..(SPEED_SLIDER_STEPS.size - 1).toFloat(),
                        steps = SPEED_SLIDER_STEPS.size - 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("16 KB/s", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Max", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onApply(connections, maxConcurrent, speedLimitKBps) },
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(stringResource(R.string.settings_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

private val SPEED_SLIDER_STEPS = listOf(
    16, 32, 64, 128, 256, 512, 768, 1024, 1536, 2048, 3072, 4096, 5120, 6144, 7168, 8192, 9216, 0
)

private fun formatSpeedLimit(kbps: Int): String {
    return when {
        kbps <= 0 -> "Max"
        kbps < 1024 -> "$kbps KB/s"
        kbps % 1024 == 0 -> "${kbps / 1024} MB/s"
        else -> String.format(java.util.Locale.US, "%.1f MB/s", kbps / 1024f)
    }
}

