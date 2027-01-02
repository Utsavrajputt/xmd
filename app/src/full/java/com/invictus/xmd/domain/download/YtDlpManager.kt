package com.invictus.xmd.domain.download

import android.content.Context
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import com.invictus.xmd.database.entities.QueueItem
import com.invictus.xmd.domain.torrent.TorrentEngine
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.service.DownloadService

/**
 * Wraps youtubedl-android (bundled yt-dlp + ffmpeg binaries) for the
 * YouTube download path -- "full" flavor only (see app/build.gradle.kts):
 * the python+ffmpeg binaries this needs can't be downloaded at runtime on
 * Android 10+ (apps targeting API 29+ can't execve() a file they wrote
 * themselves -- the W^X restriction -- so these have to ship bundled as
 * native libs, extracted by the OS installer, which is exempt), so YouTube
 * support is a separate, larger APK instead of an in-app download.
 *
 * Differs completely in shape from DownloadEngine/TorrentEngine:
 *  - yt-dlp resolves the video, downloads it, and (for qualities above what
 *    a single progressive stream offers) merges separate video+audio
 *    streams with ffmpeg, all in one call.
 *  - Progress is a 0-100 percentage from yt-dlp itself, not bytes.
 *  - Cancellation is by process id, not by closing an OkHttp Call / calling
 *    into a torrent engine handle.
 */
object YtDlpManager {

    private const val TAG = "YtDlpManager"

    /** Shared with DownloadService, which re-derives a QualityOption from a persisted QueueItem's formatSelector alone. */
    const val AUDIO_ONLY_SELECTOR = "bestaudio/best"

    @Volatile private var initialized = false

    /** Data for one row in the quality-picker dialog. */
    data class QualityOption(
        val label: String,
        /** yt-dlp `-f` format selector. */
        val formatSelector: String,
        val isAudioOnly: Boolean,
        val height: Int? = null
    )

    /**
     * Per-download SponsorBlock choice (Add Download dialog only -- not a
     * saved Settings preset). MARK just chapters the segments; REMOVE cuts
     * them out of the file entirely via yt-dlp's --sponsorblock-remove.
     */
    enum class SponsorBlockMode { OFF, MARK, REMOVE }

    /** SponsorBlock category ids yt-dlp accepts, in the order shown as chips in Settings > YouTube (all on by default). */
    val SPONSORBLOCK_CATEGORIES = listOf("sponsor", "selfpromo", "interaction", "intro", "outro", "preview", "filler", "music_offtopic")

    /** One entry probed from a playlist/channel URL via [probePlaylist] -- enough to enqueue it as its own download (see AddDownloadDialog's playlist picker). */
    data class PlaylistEntry(
        val id: String,
        val title: String,
        val url: String,
        val durationSeconds: Int?,
    )

    data class PlaylistProbeResult(
        val playlistTitle: String?,
        val entries: List<PlaylistEntry>,
    )

    /**
     * Fixed, simplified quality ladder (over the full raw yt-dlp format
     * list). Each video selector falls back gracefully to whatever's
     * actually available at or below that height -- yt-dlp doesn't error
     * out if e.g. a short/low-res video has no 1080p stream, it just picks
     * the closest match, so there's no need to probe the video's real
     * format list before showing this list.
     */
    /**
     * [isGenericOrHls] true for any non-YouTube link routed here (plain
     * .m3u8/.mpd manifests and other generic-extractor sites) -- these
     * frequently report formats with no `height` field at all (e.g. a
     * devstreaming-cdn HLS master playlist exposing only `hls-0`, `hls-1`
     * IDs), which makes every height-gated alternative in [videoSelector]'s
     * chain match nothing and yt-dlp fail with "Requested format is not
     * available". YouTube's extractor always reports height, so its
     * selector chain is left exactly as before.
     */
    fun standardQualityOptions(isGenericOrHls: Boolean = false): List<QualityOption> = listOf(
        QualityOption("2160p",      videoSelector(2160, isGenericOrHls), isAudioOnly = false, height = 2160),
        QualityOption("1440p",      videoSelector(1440, isGenericOrHls), isAudioOnly = false, height = 1440),
        QualityOption("1080p",      videoSelector(1080, isGenericOrHls), isAudioOnly = false, height = 1080),
        QualityOption("720p",       videoSelector(720,  isGenericOrHls), isAudioOnly = false, height = 720),
        QualityOption("360p",       videoSelector(360,  isGenericOrHls), isAudioOnly = false, height = 360),
        QualityOption("144p",       videoSelector(144,  isGenericOrHls), isAudioOnly = false, height = 144),
        QualityOption("Audio only (${audioFormatShortLabel()})", AUDIO_ONLY_SELECTOR, isAudioOnly = true)
    )

    /**
     * Extracts distinct real video resolutions from [probedFormats] (e.g. 1080p, 720p, 480p, 360p, 240p, 144p)
     * and constructs the quality ladder, appending the "Audio only" option at the end.
     * Falls back to [standardQualityOptions] if no video heights were found in the probe.
     */
    fun qualityOptionsFromProbedFormats(
        probedFormats: List<ProbedFormat>,
        isGenericOrHls: Boolean = false
    ): List<QualityOption> {
        val videoHeights = probedFormats
            .filter { !it.isAudioOnly && it.height != null && it.height > 0 }
            .mapNotNull { it.height }
            .distinct()
            .sortedDescending()
        
        if (videoHeights.isEmpty()) {
            return standardQualityOptions(isGenericOrHls)
        }

        val videoOptions = videoHeights.map { h ->
            val label = when (h) {
                2160 -> "2160p"
                1440 -> "1440p"
                1080 -> "1080p"
                720 -> "720p"
                480 -> "480p"
                360 -> "360p"
                240 -> "240p"
                144 -> "144p"
                else -> "${h}p"
            }
            QualityOption(
                label = label,
                formatSelector = videoSelector(h, isGenericOrHls),
                isAudioOnly = false,
                height = h
            )
        }

        val audioOpt = QualityOption(
            label = "Audio only (${audioFormatShortLabel()})",
            formatSelector = AUDIO_ONLY_SELECTOR,
            isAudioOnly = true
        )

        return videoOptions + audioOpt
    }

    /**
     * Short display label for the "Audio only (…)" row, reflecting the
     * user's saved Settings.presetAudioFormat() -- this used to be
     * hardcoded to "MP3" regardless of the preset, so the picker kept
     * showing MP3 even after switching to Opus/M4A/Original.
     */
    private fun audioFormatShortLabel(): String = when (Settings.presetAudioFormat()) {
        Settings.AudioFormatPreset.MP3 -> "MP3"
        Settings.AudioFormatPreset.M4A -> "M4A"
        Settings.AudioFormatPreset.OPUS -> "Opus"
        Settings.AudioFormatPreset.ORIGINAL -> "Original"
    }

    /**
     * Builds the `-f` selector for one rung of [standardQualityOptions],
     * folding in the user's saved container/codec/fps preset (Settings)
     * on top of the height ceiling.
     *
     * Chains three alternatives, `/`-separated, so a preset never causes a
     * hard failure:
     *  1. Height + every preset filter that's set (exact match).
     *  2. Height alone -- today's behavior, if this video doesn't actually
     *     offer that container/codec/fps combination at this height.
     *  3. Plain `best[height<=H]` -- last-resort single-stream fallback.
     *
     * All three preset fields at ANY (nothing picked, the default) folds
     * back to exactly the original unconstrained selector.
     */
    private fun videoSelector(
        maxHeight: Int,
        isGenericOrHls: Boolean = false,
        codecPrefix: String? = Settings.presetCodec().vcodecPrefix,
        maxFps: Int? = Settings.presetFps().maxFps,
    ): String {
        val container = Settings.presetContainer()

        // "<=?" instead of "<=" for generic/HLS links only: yt-dlp's "?"
        // operator matches a format if the field is within range *or* the
        // field is simply absent, instead of failing closed when it's
        // absent. Generic HLS/DASH manifests often don't report height at
        // all (e.g. a devstreaming-cdn master playlist exposing only
        // hls-0/hls-1 IDs) -- plain "<=" then matches nothing and yt-dlp
        // errors with "Requested format is not available". YouTube always
        // reports height, so its comparator is left exactly as "<=" --
        // this only loosens matching for streams that genuinely give
        // yt-dlp nothing to check the cap against, never for YouTube.
        val heightCmp = if (isGenericOrHls) "<=?" else "<="
        // Trailing safety net, generic/HLS only: if literally nothing above
        // matches (both height *and* something else about the format are
        // unusual), fall back to plain "best" rather than erroring out.
        val genericFallback = if (isGenericOrHls) "/best" else ""

        if (container == Settings.ContainerPreset.ANY &&
            codecPrefix == null &&
            maxFps == null
        ) {
            return "bestvideo[height$heightCmp$maxHeight]+bestaudio/best[height$heightCmp$maxHeight]/bestvideo+bestaudio/best$genericFallback"
        }

        // YouTube reports VP9 as either "vp09.xx..." or the older plain
        // "vp9", and `^=` is a literal prefix match, so VP9 gets both
        // spellings as separate alternatives (canonical form is "vp09").
        val codecAlternatives: List<String?> = when (codecPrefix) {
            "vp09" -> listOf("vp09", "vp9")
            else -> listOf(codecPrefix)
        }
        fun videoFilters(codec: String?): String = buildList {
            add("height$heightCmp$maxHeight")
            container.ytDlpExt?.let { add("ext=$it") }
            codec?.let { add("vcodec^=$it") }
            maxFps?.let { add("fps<=$it") }
        }.joinToString("][")

        // Audio track container mirrors the chosen video container where
        // possible, so the merge doesn't need an extra re-encode -- MP4
        // pairs with m4a audio, WebM pairs with the webm/opus audio track
        // YouTube actually serves alongside it.
        val audioExt = when (container) {
            Settings.ContainerPreset.MP4 -> "m4a"
            Settings.ContainerPreset.WEBM -> "webm"
            Settings.ContainerPreset.ANY -> null
        }
        val strictAudio = audioExt?.let { "bestaudio[ext=$it]" } ?: "bestaudio"

        val exactMatches = codecAlternatives.joinToString("/") { "bestvideo[${videoFilters(it)}]+$strictAudio" }
        return "$exactMatches/bestvideo[height$heightCmp$maxHeight]+bestaudio/best[height$heightCmp$maxHeight]/bestvideo+bestaudio/best$genericFallback"
    }

    /**
     * Same selector [standardQualityOptions] builds for [maxHeight], but with
     * the codec prefix (e.g. "avc1") and fps ceiling supplied by the caller
     * instead of read from Settings -- lets the Add Download dialog apply a
     * per-download fps/codec pick without touching the saved presets.
     * Null means "no constraint" (Auto).
     */
    fun videoSelectorFor(
        maxHeight: Int,
        isGenericOrHls: Boolean,
        codecPrefix: String?,
        maxFps: Int?,
    ): String = videoSelector(maxHeight, isGenericOrHls, codecPrefix, maxFps)

    /** Result of [probeFormats]: every real stream yt-dlp reports for a URL, plus the video's title and duration (needed to estimate size for formats where yt-dlp doesn't report filesize directly). */
    data class ProbeResult(
        val title: String?,
        val formats: List<ProbedFormat>,
        val durationSeconds: Int?
    )

    /** One raw stream as reported by yt-dlp's own format probe (`-j`/getInfo, not the fixed [standardQualityOptions] ladder). */
    data class ProbedFormat(
        val formatId: String,
        val ext: String,
        val height: Int?,
        val fps: Int?,
        val vcodec: String?,
        val acodec: String?,
        /** Bytes, from filesize (exact) or filesize_approx -- null if yt-dlp couldn't report either. */
        val sizeBytes: Long?,
        /** Total bitrate in Kbit/s (tbr), used as a filesize fallback when sizeBytes is null. */
        val tbr: Double?
    ) {
        val isVideoOnly: Boolean get() = acodec == null || acodec == "none"
        val isAudioOnly: Boolean get() = vcodec == null || vcodec == "none"
    }

    /**
     * Real probe of every stream YouTube actually serves for [url] (the
     * advanced-settings tab in the quality picker), as opposed to
     * [standardQualityOptions]'s fixed simplified ladder.
     *
     * Runs yt-dlp with `--dump-json --no-download` as a plain [execute]
     * call (same request/response shape as [download] above) and parses
     * the raw JSON with org.json rather than going through the library's
     * typed getInfo()/VideoInfo wrapper -- org.json ships with Android, so
     * this needs no extra dependency, and reading the well-documented
     * yt-dlp JSON schema directly (yt-dlp's own `-j` field names:
     * format_id, height, fps, vcodec, acodec, filesize, filesize_approx,
     * tbr) is more robust than depending on a third-party wrapper's bean
     * field/getter names, which aren't part of any documented contract.
     *
     * Off the main thread, real network round-trip -- callers should
     * launch it fire-and-forget alongside showing the dialog, not block
     * dialog construction on it.
     *
     * Filters out storyboard/thumbnail pseudo-formats (mhtml, no vcodec
     * and no acodec) since those aren't downloadable video/audio streams.
     * Returns empty on any failure (network, extraction, not installed,
     * unparseable output) rather than throwing -- the advanced tab just
     * shows "couldn't load extra formats" and the standard ladder above
     * still works regardless.
     */
    fun probeFormats(url: String, context: Context): ProbeResult {
        val fast = Settings.ytFastClient() && com.invictus.xmd.utils.LinkParser.isYoutubeLink(url)
        val started = android.os.SystemClock.elapsedRealtime()
        var result = probeFormatsOnce(url, context, fast)
        if (fast && result.formats.isEmpty()) result = probeFormatsOnce(url, context, false)
        com.invictus.xmd.utils.AppLog.add(
            "yt-dlp",
            "probe ${android.net.Uri.parse(url).host} took ${android.os.SystemClock.elapsedRealtime() - started} ms, " +
                "${result.formats.size} formats",
        )
        return result
    }

    /**
     * TLS + login options shared by every yt-dlp call. Certificates are verified unless the user
     * turned that off in Settings; an imported cookies.txt is passed so age-restricted / login-only
     * videos work.
     */
    private fun addNetworkOptions(request: YoutubeDLRequest, context: Context) {
        if (Settings.ytSkipTlsVerify()) request.addOption("--no-check-certificates")
        YtCookies.activeFile(context)?.let { request.addOption("--cookies", it.absolutePath) }
    }

    private fun probeFormatsOnce(url: String, context: Context, fast: Boolean): ProbeResult {
        if (!ensureReady(context)) return ProbeResult(null, emptyList(), null)
        return try {
            val request = YoutubeDLRequest(url)
            request.addOption("--dump-json")
            if (fast) request.addOption("--extractor-args", "youtube:player_client=visionos")
            request.addOption("--cache-dir", ytDlpCacheDir(context).absolutePath)
            request.addOption("--no-download")
            request.addOption("--no-playlist")
            addNetworkOptions(request, context)
            request.addOption("--compat-options", "manifest-filesize-approx")
            request.addOption("-R", "1")
            request.addOption("--socket-timeout", "10")
            val response = YoutubeDL.getInstance().execute(request, "probe-" + System.nanoTime()) { _, _, _ -> }

            // --dump-json prints exactly one JSON object per line (one
            // line here, since --no-playlist forces a single video) --
            // lastOrNull skips over any [info]/[youtube] noise lines that
            // aren't JSON.
            val jsonLine = response.out
                .lineSequence()
                .map { it.trim() }
                .lastOrNull { it.startsWith("{") }
                ?: return ProbeResult(null, emptyList(), null)

            val root = org.json.JSONObject(jsonLine)
            val title = root.optString("title").takeIf { it.isNotBlank() }
                ?: root.optString("fulltitle").takeIf { it.isNotBlank() }
            val duration = root.optInt("duration", -1).takeIf { it > 0 }
            val formats = root.optJSONArray("formats") ?: return ProbeResult(title, emptyList(), duration)
            if (formats.length() > 0) saveInfo(context, url, root)

            val parsed = (0 until formats.length()).mapNotNull { i ->
                val f = formats.optJSONObject(i) ?: return@mapNotNull null
                val vcodec = f.optString("vcodec", "none").takeIf { it != "none" }
                val acodec = f.optString("acodec", "none").takeIf { it != "none" }
                if (vcodec == null && acodec == null) return@mapNotNull null
                val formatId = f.optString("format_id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val filesize = f.optLong("filesize", -1L).takeIf { it > 0 }
                val filesizeApprox = f.optLong("filesize_approx", -1L).takeIf { it > 0 }
                ProbedFormat(
                    formatId = formatId,
                    ext = f.optString("ext").takeIf { it.isNotBlank() } ?: "mp4",
                    height = f.optInt("height", -1).takeIf { it > 0 },
                    fps = f.optInt("fps", -1).takeIf { it > 0 },
                    vcodec = vcodec,
                    acodec = acodec,
                    sizeBytes = filesize ?: filesizeApprox,
                    tbr = f.optDouble("tbr", -1.0).takeIf { it > 0 }
                )
            }
            ProbeResult(title, parsed, duration)
        } catch (e: Throwable) {
            Log.w(TAG, "Format probe failed for $url", e)
            ProbeResult(null, emptyList(), null)
        }
    }

    /**
     * Builds a `-f` selector for one specific video-only [ProbedFormat]
     * merged with the best matching audio -- mirrors [videoSelector] but
     * pins the exact formatId instead of a height ceiling, so advanced
     * picks download the exact stream shown (exact fps/codec/bitrate)
     * rather than whatever yt-dlp would otherwise pick at that height.
     */
    fun advancedSelector(format: ProbedFormat): String = when {
        format.isAudioOnly -> format.formatId
        format.isVideoOnly -> "${format.formatId}+bestaudio/${format.formatId}+ba/${format.formatId}"
        else -> format.formatId // already muxed (progressive) stream
    }

    /** Human-readable "~45.2 MB" from bytes, or a bitrate-derived estimate, or null if neither is known. */
    fun formatSize(format: ProbedFormat, durationSeconds: Int?): String? {
        val bytes = format.sizeBytes
            ?: format.tbr?.takeIf { durationSeconds != null && durationSeconds > 0 }
                ?.let { tbrKbps -> (tbrKbps * 1000 / 8 * durationSeconds!!).toLong() }
            ?: return null
        val approx = format.sizeBytes == null
        val mb = bytes / (1024.0 * 1024.0)
        val gb = mb / 1024.0
        val text = if (gb >= 1.0) "%.2f GB".format(gb) else "%.1f MB".format(mb)
        return if (approx) "~$text" else text
    }

    /**
     * True once the user has tapped Install in Settings and it succeeded.
     * Nothing is unpacked automatically on app start -- [ensureReady] does
     * the (cheap, already-unpacked) re-init per process lifetime only if
     * this is true.
     */
    fun isInstalled(context: Context): Boolean = Settings.ytDlpInstalled()

    /**
     * Unpacks the bundled yt-dlp + ffmpeg binaries to internal storage.
     * Slow-ish the first time; call off the main thread. Persists the
     * "installed" flag on success so [isInstalled] survives process death.
     *
     * Returns null on success, or the failure's message/class name on
     * failure -- shown directly in Settings so a failure is diagnosable
     * without needing logcat. Catches Throwable, not just Exception -- the
     * underlying library unpacks a bundled python interpreter + native
     * ffmpeg/ffprobe binaries via internal reflection/JNI plumbing, which
     * can surface as an Error subtype (UnsatisfiedLinkError,
     * NoClassDefFoundError) rather than a plain Exception if anything about
     * that goes wrong (missing ProGuard keep rule, corrupted unpack,
     * unsupported ABI, low storage).
     */
    @Synchronized
    fun install(context: Context): String? {
        return try {
            YoutubeDL.getInstance().init(context)
            FFmpeg.getInstance().init(context)
            initialized = true
            Settings.setYtDlpInstalled(true)

            // init() above only unpacks the yt-dlp binary baked into the
            // youtubedl-android library's own release (dated whenever that
            // release was cut -- often months stale by the time someone
            // installs), it never touches the network. Left alone, a fresh
            // Install would sit on that stale bundled copy until the next
            // throttled ensureReady() check, up to 24h later. Fetch the
            // real latest release on the user's chosen channel right away
            // instead. Best-effort: a failed fetch (no network) just means
            // the bundled copy stays installed rather than failing the
            // whole install, since it's already usable on its own.
            val channel = if (Settings.ytDlpUseNightly()) YoutubeDL.UpdateChannel._NIGHTLY else YoutubeDL.UpdateChannel._STABLE
            runCatching { YoutubeDL.getInstance().updateYoutubeDL(context, channel) }
                .onFailure { Log.w(TAG, "Post-install yt-dlp update failed (bundled version still usable)", it) }
            Settings.setYtDlpLastUpdateMs(System.currentTimeMillis())
            runCatching { YoutubeDL.getInstance().versionName(context) }
                .getOrNull()
                ?.let { Settings.setYtDlpVersion(it) }

            null
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to install yt-dlp/ffmpeg", e)
            initialized = false
            Settings.setYtDlpInstalled(false)
            "${e.javaClass.simpleName}: ${e.message ?: "no message"}"
        }
    }

    /**
     * Removes the unpacked binaries to reclaim storage and flips
     * [isInstalled] back to false. The bundled assets inside the APK
     * itself aren't affected -- tapping Install again just re-unpacks them.
     */
    @Synchronized
    fun delete(context: Context) {
        initialized = false
        Settings.setYtDlpInstalled(false)
        Settings.setYtDlpVersion("")
        // youtubedl-android/ffmpeg-kit unpack under the app's internal
        // files dir; matched heuristically by name rather than a hardcoded
        // path since the exact folder name isn't a stable public API.
        runCatching {
            context.filesDir?.listFiles()?.forEach { f ->
                val n = f.name.lowercase()
                if (f.isDirectory && ("youtubedl" in n || "python" in n || "ffmpeg" in n)) {
                    f.deleteRecursively()
                }
            }
        }
    }

    /**
     * Re-attaches to already-unpacked binaries at the start of a fresh
     * process (the in-memory [initialized] flag doesn't survive process
     * death, but the unpacked files on disk do) -- cheap/near-instant when
     * [isInstalled] is true, since there's nothing left to unpack.
     * Returns false without doing anything if the user never installed it.
     *
     * Also throttled-checks for a newer yt-dlp release (roughly once a day)
     * -- the bundled yt-dlp version goes stale within weeks since YouTube
     * changes its page structure often, and yt-dlp itself warns loudly (and
     * downloads can start failing) once it's more than ~90 days old. This
     * is a plain script download (yt-dlp is Python, not a compiled
     * binary), so it doesn't hit the same Android 10+ W^X restriction that
     * rules out downloading the interpreter/ffmpeg themselves at runtime.
     * Best-effort: a failed update check (e.g. no internet) doesn't block
     * the download, it just means yt-dlp isn't yet as fresh as it could be.
     */
    @Synchronized
    fun ensureReady(context: Context): Boolean {
        if (!isInstalled(context)) return false
        if (!initialized) {
            val installError = install(context)
            if (installError != null) return false
        }

        val oneDayMs = 24L * 60 * 60 * 1000
        if (System.currentTimeMillis() - Settings.ytDlpLastUpdateMs() > oneDayMs) {
            val channel = if (Settings.ytDlpUseNightly()) YoutubeDL.UpdateChannel._NIGHTLY else YoutubeDL.UpdateChannel._STABLE
            runCatching {
                YoutubeDL.getInstance().updateYoutubeDL(context, channel)
            }.onSuccess {
                runCatching { YoutubeDL.getInstance().versionName(context) }
                    .getOrNull()
                    ?.let { Settings.setYtDlpVersion(it) }
            }.onFailure { Log.w(TAG, "yt-dlp self-update check failed (will retry later)", it) }
            Settings.setYtDlpLastUpdateMs(System.currentTimeMillis())
        }
        return true
    }

    /**
     * Manual "Update" button in Settings -- explicit, immediate check on
     * whichever channel [Settings.ytDlpUseNightly] currently points at,
     * instead of waiting for [ensureReady]'s once-a-day background check.
     * Only makes sure yt-dlp is initialized first (cheap re-init from
     * already-unpacked files, not a real network call) rather than routing
     * through [ensureReady] itself, since that has its own 24h throttle that
     * would otherwise silently no-op a manual tap that happens to land
     * inside the same day as the last background check.
     *
     * Returns a status string combining yt-dlp's own UpdateStatus (e.g.
     * "ALREADY_UP_TO_DATE" / "DONE") with the resulting version name, so
     * Settings can show something more useful than a bare success toast, or
     * null on failure.
     */
    @Synchronized
    fun update(context: Context): String? {
        if (!isInstalled(context)) return null
        if (!initialized) {
            val installError = install(context)
            if (installError != null) return null
        }
        val channel = if (Settings.ytDlpUseNightly()) YoutubeDL.UpdateChannel._NIGHTLY else YoutubeDL.UpdateChannel._STABLE
        return try {
            val status = YoutubeDL.getInstance().updateYoutubeDL(context, channel)
            Settings.setYtDlpLastUpdateMs(System.currentTimeMillis())
            val version = runCatching { YoutubeDL.getInstance().versionName(context) }.getOrNull()
            version?.let { Settings.setYtDlpVersion(it) }
            if (version != null) "$status ($version)" else status.toString()
        } catch (e: Throwable) {
            Log.e(TAG, "Manual yt-dlp update failed", e)
            null
        }
    }

    /**
     * Switches the release channel and immediately updates onto it (a bare
     * channel-preference flip with no accompanying update would leave
     * whatever version was already installed running until the next daily
     * background check, up to 24h away). [toNightly] false switches back to
     * stable and updates onto that instead -- same button/preference drives
     * both directions, matching the toggle in the reference (mpv-rx) this
     * was modeled on where flipping to stable is just "Update" with nightly
     * off.
     *
     * Returns the same status string as [update], or null on failure -- on
     * failure the channel preference is rolled back too, so a failed switch
     * doesn't leave Settings claiming a channel that was never actually
     * fetched.
     */
    @Synchronized
    fun switchChannel(context: Context, toNightly: Boolean): String? {
        val previousChannel = Settings.ytDlpUseNightly()
        Settings.setYtDlpUseNightly(toNightly)
        val result = update(context)
        if (result == null) Settings.setYtDlpUseNightly(previousChannel)
        return result
    }

    fun isReady(): Boolean = initialized

    /**
     * One progress tick, parsed from yt-dlp's own stdout rather than trusting the library's percent-only callback alone (see parseProgressLine).
     *
     * On a live download-progress line [statusText] is null and the structured
     * [bytesDone]/[bytesTotal]/[speedBps] fields are set instead, so the UI can format
     * size, speed and time-left exactly like a direct download. On stage/warning lines
     * [statusText] holds the label ("Merging video + audio…") and the byte fields are -1.
     */
    data class DownloadProgress(
        val percent: Int,
        val statusText: String?,
        val bytesDone: Long = -1L,
        val bytesTotal: Long = -1L,
        val speedBps: Double = 0.0,
    )

    // Matches yt-dlp's standard download-progress line, e.g.:
    // "[download]  42.5% of   10.32MiB at    1.21MiB/s ETA 00:07"
    // "[download] 100% of 3.45MiB in 00:02"
    private val ANSI_REGEX = Regex("""\u001B\[[0-?]*[ -/]*[@-~]""")
    private val DOWNLOAD_PERCENT = Regex("""\[download\]\s+([\d.]+)%""")
    private val DOWNLOAD_SIZE = Regex("""\bof\s+(~?\s*[\d.]+\s*[a-zA-Z]+)""")
    private val DOWNLOAD_SPEED = Regex("""\bat\s+([\d.]+\s*[a-zA-Z/]+)""")

    /** "5.23GiB" / "~ 5.23GiB" / "9.77MiB/s" -> bytes (or bytes/sec). Null if unparseable. */
    private val SIZE_TOKEN = Regex("""([\d.]+)\s*([KMGT]?)i?B""", RegexOption.IGNORE_CASE)
    private fun parseSizeToBytes(text: String?): Long? {
        val m = SIZE_TOKEN.find(text ?: return null) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        val pow = when (m.groupValues[2].uppercase()) {
            "K" -> 1; "M" -> 2; "G" -> 3; "T" -> 4; else -> 0
        }
        return (value * Math.pow(1024.0, pow.toDouble())).toLong()
    }

    /**
     * Fixed, persistent yt-dlp cache folder (inside app files, which Android never clears on its own).
     * yt-dlp keeps solved YouTube player data here; without a stable folder the slow
     * "Solving JS challenges" step (~40s on phone) would be repeated on every download.
     */
    private fun ytDlpCacheDir(context: Context): File =
        File(context.filesDir, "ytdlp-cache").apply { mkdirs() }

    // ---- Reuse of the quality-list probe -------------------------------------------------------
    // yt-dlp (this version) caches nothing for YouTube, so every extraction repeats a ~40s
    // JavaScript challenge on the phone. The probe behind the Add Download quality list already
    // did that work; its result is kept for a while and handed to the download (--load-info-json).
    private const val INFO_MAX_AGE_MS = 2 * 60 * 60 * 1000L
    private val cancelled: MutableSet<String> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    // Fields that describe the one format the probe happened to select; yt-dlp must pick again
    // for the quality the user chose, so a stale selection must not travel with the saved info.
    private val SELECTED_FORMAT_KEYS = listOf(
        "requested_formats", "requested_downloads", "requested_subtitles", "format", "format_id",
        "format_note", "url", "ext", "protocol", "width", "height", "fps", "vcodec", "acodec", "tbr",
        "vbr", "abr", "asr", "filesize", "filesize_approx", "resolution", "dynamic_range",
        "aspect_ratio", "format_index", "manifest_url", "video_ext", "audio_ext", "audio_channels",
        "has_drm", "quality", "source_preference", "language_preference", "preference",
    )

    private fun infoKey(url: String): String =
        java.security.MessageDigest.getInstance("SHA-1").digest(url.trim().toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun infoFileFor(context: Context, url: String): File =
        File(File(context.filesDir, "ytdlp-info").apply { mkdirs() }, infoKey(url) + ".json")

    private fun usableInfoFile(context: Context, url: String): File? =
        infoFileFor(context, url).takeIf {
            it.isFile && it.length() > 0 && System.currentTimeMillis() - it.lastModified() < INFO_MAX_AGE_MS
        }

    /** Deletes the saved video info of [url] (called when its download is cancelled or removed). */
    fun discardSavedInfo(context: Context, url: String) {
        runCatching { infoFileFor(context, url).delete() }
    }

    /** Removes saved video info older than the freshness window (expired links are useless). */
    private fun cleanOldInfo(context: Context) {
        runCatching {
            File(context.filesDir, "ytdlp-info").listFiles()
                ?.filter { System.currentTimeMillis() - it.lastModified() > INFO_MAX_AGE_MS }
                ?.forEach { it.delete() }
        }
    }

    private fun saveInfo(context: Context, url: String, root: org.json.JSONObject) {
        runCatching {
            val copy = org.json.JSONObject(root.toString())
            SELECTED_FORMAT_KEYS.forEach { copy.remove(it) }
            infoFileFor(context, url).writeText(copy.toString())
            cleanOldInfo(context)
        }
    }

    private fun cacheStats(context: Context): String = runCatching {
        val files = ytDlpCacheDir(context).walkTopDown().filter { it.isFile }.toList()
        "${files.size} files, ${files.sumOf { it.length() } / 1024} KB"
    }.getOrDefault("?")

    // Machine-readable progress, so nothing has to be scraped from the human "[download] 42% of ..." text.
    // Fields: downloaded | total | total estimate | speed | fragment index | fragment count ("NA" when unknown).
    private const val PROGRESS_TEMPLATE =
        "download:XMDP|%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.total_bytes_estimate)s" +
            "|%(progress.speed)s|%(progress.fragment_index)s|%(progress.fragment_count)s"

    // Printed once, right before the first byte is downloaded: the expected size of each stream
    // (video, audio) so the bar knows the grand total up front instead of growing when audio starts.
    private const val SIZE_PRINT =
        "before_dl:XMDSZ|%(requested_formats.0.filesize,requested_formats.0.filesize_approx)s" +
            "|%(requested_formats.1.filesize,requested_formats.1.filesize_approx)s|%(filesize,filesize_approx)s|%(title)s"

    private val NON_MEDIA_EXT = setOf(
        "vtt", "srt", "ass", "ssa", "lrc", "json3", "srv1", "srv2", "srv3", "ttml", "xml", "json",
        "jpg", "jpeg", "png", "webp", "gif", "avif", "description", "info",
    )

    private fun isMediaPath(path: String): Boolean {
        val ext = path.lowercase().removeSuffix(".part").substringAfterLast('.', "")
        return ext !in NON_MEDIA_EXT
    }

    /**
     * TEMPORARY debug helper: times each phase of one download (Python start, info extraction,
     * thumbnail work, connect, transfer, post-processing) and shows the result to DownloadTimingStore
     * (shown from Details > "Took"), so the slow "Connecting & preparing..." part can be pinned down
     * without a PC/logcat. Remove once the slow step is found.
     */
    // TEMPORARY: run yt-dlp with --verbose so the timing log (Details > "Took") can show what yt-dlp
    // does inside its silent gaps, plus its own header (yt-dlp/python/ffmpeg versions, full command line).
    // Set to false (or delete) once the slow step has been found.
    private const val DEBUG_VERBOSE = false

    private class DownloadTiming(private val t0: Long = android.os.SystemClock.elapsedRealtime()) {
        private var tFirstLine = -1L
        private var tInfoDone = -1L
        private var tDest = -1L
        private var tFirstTick = -1L
        private var tLastTick = -1L
        private var lastLineAt = t0
        private var lastLineText = "(start)"
        private var maxGap = 0L
        private var maxGapAfter = ""
        private val timeline = StringBuilder()
        // Every non-progress line with its time (ms since start); used to show the slowest gaps in context.
        private val allLines = ArrayList<Pair<Long, String>>()
        var note = ""

        private fun now() = android.os.SystemClock.elapsedRealtime()

        fun onLine(clean: String) {
            if (clean.isEmpty()) return
            val t = now()
            if (tFirstLine < 0) tFirstLine = t
            val isTick = clean.startsWith("XMDP|")
            if (isTick) {
                if (tFirstTick < 0) tFirstTick = t
                tLastTick = t
            } else {
                val gap = t - lastLineAt
                if (gap > maxGap) {
                    maxGap = gap
                    maxGapAfter = lastLineText
                }
                lastLineAt = t
                lastLineText = clean.take(60)
                if (allLines.size < 4000) allLines.add((t - t0) to clean.take(220))
                // The compact timeline stays free of the (many) --verbose [debug] lines.
                if (!clean.startsWith("[debug]") && timeline.length < 3000) {
                    timeline.append("+").append((t - t0) / 100 / 10.0).append("s ").append(clean.take(90)).append('\n')
                }
                if (tInfoDone < 0 && clean.startsWith("[info]") && clean.contains("Downloading") && clean.contains("format")) tInfoDone = t
                if (tDest < 0 && clean.startsWith("[download] Destination:")) tDest = t
            }
        }

        /** The 3 longest silent gaps (>= 3s), each with the lines just before and after it. */
        private fun gapReport(): String {
            if (allLines.size < 2) return "(no lines)"
            val gaps = (1 until allLines.size)
                .map { it to (allLines[it].first - allLines[it - 1].first) }
                .filter { it.second >= 3000 }
                .sortedByDescending { it.second }
                .take(3)
                .sortedBy { it.first }
            if (gaps.isEmpty()) return "(none over 3s)"
            return buildString {
                for ((idx, ms) in gaps) {
                    append("GAP %.1fs\n".format(ms / 1000.0))
                    for (i in maxOf(0, idx - 4) until minOf(allLines.size, idx + 3)) {
                        val (at, text) = allLines[i]
                        append(if (i == idx) "  >> " else "     ")
                        append("+%.1fs ".format(at / 1000.0)).append(text.take(150)).append('\n')
                    }
                }
            }
        }

        /** yt-dlp's own --verbose header: versions (yt-dlp, Python, ffmpeg, JS runtime) and the command line. */
        private fun headerReport(): String {
            val head = allLines.map { it.second }.filter {
                it.startsWith("[debug]") && (
                    it.contains("Command-line") || it.contains("version") || it.contains("exe versions") ||
                        it.contains("Python") || it.contains("JS runtimes") || it.contains("ffmpeg") ||
                        it.contains("Optional libraries") || it.contains("Proxy map") ||
                        it.contains("Request Handlers") || it.contains("Plugin")
                    )
            }.take(14)
            return if (head.isEmpty()) "(none)" else head.joinToString("\n") { it.take(400) }
        }

        private fun sec(from: Long, to: Long): String =
            if (from < 0 || to < 0) "?" else "%.1fs".format((to - from) / 1000.0)

        fun finish(context: Context, id: String, cacheState: String) {
            val tEnd = now()
            val msg = buildString {
                append("yt-dlp start: ").append(sec(t0, tFirstLine))
                append("\ninfo (extract): ").append(sec(tFirstLine, tInfoDone))
                append("\nthumb / prep: ").append(sec(tInfoDone, tDest))
                append("\nconnect: ").append(sec(tDest, tFirstTick))
                append("\ntransfer: ").append(sec(tFirstTick, tLastTick))
                append("\npost-process: ").append(sec(tLastTick, tEnd))
                append("\nslowest gap: ").append("%.1fs".format(maxGap / 1000.0)).append(" after: ").append(maxGapAfter)
            }
            val full = "$msg\n$note\ncache dir after: $cacheState\n\n--- timeline ---\n$timeline" +
                "\n--- slowest gaps (lines around each) ---\n${gapReport()}" +
                "\n--- yt-dlp header ---\n${headerReport()}"
            Log.i(TAG, "TIMING\n$full")
            DownloadTimingStore.save(context.applicationContext, id, full)
        }
    }

    /**
     * Turns yt-dlp's per-stream progress into ONE steady progress across video + audio:
     * finished streams + current stream + expected size of streams still to come. Percent and
     * bytes never go backwards, so the bar doesn't jump back when the audio stream starts, and
     * the total (hence size and time-left) is right from the first tick. Subtitle/thumbnail
     * downloads are ignored for the numbers.
     */
    private class ProgressTracker {
        class Feed(val consumed: Boolean, val progress: DownloadProgress? = null, val title: String? = null)

        private var expected = LongArray(0)
        private var idx = -1
        private var finished = 0L
        private var curDone = 0L
        private var curTotal = 0L
        private var ignoring = false
        private var seenTemplate = false
        private var lastBytesDone = 0L
        private var lastSpeed = 0.0
        private var lastEmitMs = 0L

        fun feed(line: String, lastPercent: Int, nowMs: Long): Feed {
            if (line.startsWith("XMDSZ|")) {
                return Feed(true, null, parseExpected(line))
            }
            if (line.startsWith("XMDP|")) {
                seenTemplate = true
                return Feed(true, onTick(line, lastPercent, nowMs))
            }
            if (line.startsWith("[download] Destination:")) {
                onDestination(line.substringAfter("Destination:").trim())
                return Feed(false)
            }
            if (line.startsWith("[download]") && line.contains("has already been downloaded")) {
                val name = line.removePrefix("[download]").substringBefore(" has already been downloaded").trim()
                if (isMediaPath(name)) {
                    closeCurrent()
                    idx++
                    curDone = expected.getOrNull(idx) ?: 0L
                    curTotal = curDone
                }
                return Feed(false)
            }
            // Old-style percent lines are redundant once the template is active.
            if (seenTemplate && line.startsWith("[download]") && line.contains('%')) return Feed(true)
            return Feed(false)
        }

        private fun num(parts: List<String>, i: Int): Long? =
            parts.getOrNull(i)?.trim()?.toDoubleOrNull()?.toLong()?.takeIf { it > 0 }

        /** Stores the expected stream sizes; returns the video title yt-dlp printed (or null). */
        private fun parseExpected(line: String): String? {
            val p = line.split('|')
            val a = num(p, 1)
            val b = num(p, 2)
            val c = num(p, 3)
            expected = when {
                a != null || b != null -> longArrayOf(a ?: 0L, b ?: 0L)
                c != null -> longArrayOf(c)
                else -> LongArray(0)
            }
            return p.drop(4).joinToString("|").trim().takeIf { it.isNotEmpty() && it != "NA" }
        }

        private fun closeCurrent() {
            if (idx >= 0) finished += maxOf(curDone, curTotal)
            curDone = 0L
            curTotal = 0L
        }

        private fun onDestination(path: String) {
            if (!isMediaPath(path)) {
                ignoring = true
                return
            }
            ignoring = false
            closeCurrent()
            idx++
        }

        private fun onTick(line: String, lastPercent: Int, nowMs: Long): DownloadProgress? {
            if (ignoring) return null
            val p = line.split('|')
            if (idx < 0) idx = 0
            val down = num(p, 1)
            val total = num(p, 2)
            val estimate = num(p, 3)
            val speed = p.getOrNull(4)?.trim()?.toDoubleOrNull()?.takeIf { it > 0 }
            val fragIdx = num(p, 5)
            val fragCnt = num(p, 6)

            if (down != null) curDone = down
            var t = total ?: estimate ?: expected.getOrNull(idx)?.takeIf { it > 0 }
            if (t == null && fragIdx != null && fragCnt != null && curDone > 0) {
                t = (curDone.toDouble() * fragCnt / fragIdx).toLong()
            }
            curTotal = maxOf(t ?: 0L, curDone)

            var future = 0L
            for (i in (idx + 1) until expected.size) future += expected[i]
            val grandTotal = finished + curTotal + future
            val grandDone = finished + curDone
            if (speed != null) lastSpeed = speed

            val doneMono = maxOf(grandDone, lastBytesDone)
            lastBytesDone = doneMono
            if (grandTotal <= 0L) return null
            val pct = (doneMono * 100 / grandTotal).toInt().coerceIn(0, 100)
            val percent = maxOf(pct, lastPercent).coerceIn(0, 100)

            // yt-dlp already rate-limits (--progress-delta 0.2s); this is a second guard for the UI/DB.
            if (nowMs - lastEmitMs < 150L && percent < 100) return null
            lastEmitMs = nowMs
            return DownloadProgress(
                percent = percent,
                statusText = null,
                bytesDone = doneMono,
                bytesTotal = maxOf(grandTotal, doneMono),
                speedBps = lastSpeed,
            )
        }
    }

    // Postprocessing stage markers -- these lines have no percentage at all,
    // so they only feed statusText (percent stays at whatever it last was).
    private val STAGE_LINE = Regex("""^\[(Merger|ExtractAudio|Metadata|EmbedThumbnail|ThumbnailsConvertor|VideoConvertor)]\s*(.*)$""")

    /**
     * Parses one line of yt-dlp's stdout into a [DownloadProgress], or null
     * if the line has nothing progress-related in it.
     */
    private fun parseProgressLine(rawLine: String, lastPercent: Int): DownloadProgress? {
        val line = rawLine.replace(ANSI_REGEX, "").trim()
        val percentMatch = DOWNLOAD_PERCENT.find(line)
        if (percentMatch != null) {
            val pctFloat = percentMatch.groupValues[1].toFloatOrNull()
            val percent = pctFloat?.toInt()?.coerceIn(0, 100) ?: lastPercent
            val total = parseSizeToBytes(DOWNLOAD_SIZE.find(line)?.groupValues?.get(1))?.takeIf { it > 0 }
            val speed = parseSizeToBytes(
                DOWNLOAD_SPEED.find(line)?.groupValues?.get(1)?.takeUnless { it.startsWith("Unknown", ignoreCase = true) }
            )?.toDouble() ?: 0.0
            val done = if (total != null && pctFloat != null) (total * (pctFloat / 100.0)).toLong().coerceIn(0L, total) else -1L
            return DownloadProgress(
                percent = percent,
                statusText = null,
                bytesDone = if (total != null) done else -1L,
                bytesTotal = total ?: -1L,
                speedBps = speed,
            )
        }
        if (line.startsWith("[download] Destination:")) {
            return DownloadProgress(lastPercent.coerceAtLeast(0), "Starting download…")
        }
        STAGE_LINE.find(line)?.let { m ->
            val stageLabel = when (m.groupValues[1]) {
                "Merger" -> "Merging video + audio…"
                "ExtractAudio" -> "Extracting audio…"
                "ThumbnailsConvertor" -> "Converting thumbnail…"
                "EmbedThumbnail" -> "Embedding thumbnail…"
                "Metadata" -> "Writing metadata…"
                "VideoConvertor" -> "Converting video…"
                else -> null
            }
            return DownloadProgress(lastPercent.coerceAtLeast(0), stageLabel)
        }
        if (line.startsWith("WARNING:", ignoreCase = true) || line.startsWith("ERROR:", ignoreCase = true)) {
            Log.w(TAG, "yt-dlp output: $line")
            return DownloadProgress(lastPercent.coerceAtLeast(0), line)
        }
        if (line.startsWith("[youtube]") || line.startsWith("[info]")) {
            return DownloadProgress(lastPercent.coerceAtLeast(0), "Connecting & preparing…")
        }
        return null
    }

    /**
     * Downloads (and, for merged qualities, muxes) the given YouTube URL
     * straight into [outputDir] using yt-dlp's own output template, so
     * there's no separate temp-then-move step like the DIRECT path -- yt-dlp
     * already writes/renames atomically itself.
     *
     * [processId] lets [cancel] target this specific download later.
     * [onProgress] receives a percent + human-readable status parsed from
     * yt-dlp's own stdout (see [parseProgressLine]) -- more reliable across
     * the whole download+postprocess run than the library's bare percent
     * callback, which goes quiet during postprocessing stages.
     *
     * Returns the final downloaded file, discovered via yt-dlp's
     * `--print after_move:filepath`, which prints the exact on-disk path
     * once any post-processing (merge/audio-extract) is done -- more
     * reliable than trying to reconstruct the filename ourselves from the
     * video title (which can contain characters yt-dlp itself sanitizes
     * differently than our own sanitize()).
     */
    fun sanitizeFileName(name: String): String {
        return name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
    }

    /**
     * Downloads [url]. Anything optional is allowed to fail without losing the video:
     *  - subtitles: YouTube often answers subtitle requests with HTTP 429, which makes yt-dlp fail the
     *    whole job -> retry once without subtitles;
     *  - the saved quality-list info (--load-info-json): if its links went stale -> retry with a fresh
     *    extraction;
     *  - the experimental fast YouTube client -> retry with the normal one.
     * A user cancel is never retried. Partial files from the failed attempt are reused.
     */
    fun download(
        url: String,
        option: QualityOption,
        outputDir: File,
        processId: String,
        context: Context,
        customFileName: String? = null,
        keepPartial: Boolean = false,
        sponsorBlockMode: SponsorBlockMode = SponsorBlockMode.OFF,
        sponsorBlockCategories: Set<String> = emptySet(),
        embedSubtitles: Boolean = false,
        subtitleLanguages: Set<String> = emptySet(),
        // Called once with the video title yt-dlp resolved, so the queue row can replace a
        // placeholder name ("YouTube (...)") as soon as the download starts.
        onTitle: (String) -> Unit = {},
        onProgress: (DownloadProgress) -> Unit
    ): File {
        cancelled.remove(processId)
        cleanOldInfo(context)
        // Use the quality-list probe's saved info only if it already finished. A probe that is
        // still running is not waited for: the download extracts the video itself, as before.
        var infoFile = usableInfoFile(context, url)
        var fast = Settings.ytFastClient() && com.invictus.xmd.utils.LinkParser.isYoutubeLink(url)
        var embed = embedSubtitles
        var thumbnail = Settings.ytEmbedThumbnail()
        var keep = keepPartial
        while (true) {
            try {
                val file = downloadOnce(
                    url, option, outputDir, processId, context, customFileName, keep,
                    sponsorBlockMode, sponsorBlockCategories, embed, subtitleLanguages, onTitle,
                    infoFile, fast, thumbnail, onProgress,
                )
                // Done with it: drop the saved info (it holds signed stream links) right away.
                infoFile?.delete()
                return file
            } catch (e: Throwable) {
                if (processId in cancelled || e is InterruptedException ||
                    e is java.util.concurrent.CancellationException
                ) throw e
                val subtitleFailure = embed && generateSequence(e) { it.cause }.any {
                    val m = it.message.orEmpty()
                    m.contains("Unable to download video subtitles", ignoreCase = true) ||
                        m.contains("Unable to download subtitles", ignoreCase = true)
                }
                // ffmpeg could not read one of its inputs while embedding the cover art
                // (seen with Instagram: the same link works with thumbnails off).
                // Not for YouTube, whose own retries below keep the cover art.
                val thumbnailFailure = thumbnail && !com.invictus.xmd.utils.LinkParser.isYoutubeLink(url) &&
                    generateSequence(e) { it.cause }.any {
                        it.message.orEmpty().contains("Postprocessing: Error opening input files", ignoreCase = true)
                    }
                when {
                    thumbnailFailure -> {
                        Log.w(TAG, "Post-processing failed, retrying without the thumbnail", e)
                        removeThumbnails(File(context.cacheDir, "ytdlp/$processId"))
                        thumbnail = false
                        keep = true
                        onProgress(DownloadProgress(0, "Thumbnail unreadable, downloading without it\u2026"))
                    }
                    subtitleFailure -> {
                        Log.w(TAG, "Subtitle download failed, retrying without subtitles", e)
                        embed = false
                        keep = true
                        onProgress(DownloadProgress(0, "Subtitles unavailable, downloading without them\u2026"))
                    }
                    infoFile != null -> {
                        Log.w(TAG, "Saved video info failed, retrying with a fresh extraction", e)
                        infoFile.delete()
                        infoFile = null
                        keep = true
                    }
                    fast -> {
                        Log.w(TAG, "Fast YouTube client failed, retrying with the normal client", e)
                        fast = false
                        keep = true
                    }
                    else -> throw e
                }
            }
        }
    }

    /** Deletes the fetched cover images, noting what each one really is for the verbose log. */
    private fun removeThumbnails(tempDir: File) {
        val images = setOf("jpg", "jpeg", "png", "webp", "heic", "avif", "image")
        tempDir.listFiles()?.filter { it.isFile && it.extension.lowercase() in images }?.forEach { file ->
            val head = runCatching {
                file.inputStream().use { input ->
                    val bytes = ByteArray(12)
                    val read = input.read(bytes).coerceAtLeast(0)
                    bytes.take(read).joinToString(" ") { "%02x".format(it) }
                }
            }.getOrDefault("?")
            com.invictus.xmd.utils.AppLog.add("yt-dlp", "thumbnail .${file.extension} ${file.length()} bytes, starts $head")
            file.delete()
        }
    }

    private fun downloadOnce(
        url: String,
        option: QualityOption,
        outputDir: File,
        processId: String,
        context: Context,
        customFileName: String? = null,
        // True on an auto-retry: keep the previous attempt's partial files in the
        // temp dir so yt-dlp's own --continue resumes them, instead of wiping
        // it and re-downloading from zero.
        keepPartial: Boolean = false,
        sponsorBlockMode: SponsorBlockMode = SponsorBlockMode.OFF,
        sponsorBlockCategories: Set<String> = emptySet(),
        // Video only (see the `!option.isAudioOnly` guard below) -- an audio
        // extraction has no video stream for yt-dlp to mux a subtitle track
        // into, so the dialog hides this section once "Audio" is picked.
        embedSubtitles: Boolean = false,
        // Empty = every language the video has (the dialog always passes empty).
        subtitleLanguages: Set<String> = emptySet(),
        onTitle: (String) -> Unit = {},
        infoFile: File? = null,
        fast: Boolean = false,
        embedThumbnail: Boolean = true,
        onProgress: (DownloadProgress) -> Unit
    ): File {
        if (!ensureReady(context)) throw IllegalStateException("yt-dlp not installed")
        outputDir.mkdirs()

        val tempDir = File(context.cacheDir, "ytdlp/$processId")
        if (!keepPartial) tempDir.deleteRecursively()
        tempDir.mkdirs()

        val request = YoutubeDLRequest(url)
        request.addOption("--cache-dir", ytDlpCacheDir(context).absolutePath)
        // Extraction already done by the quality-list probe: skip it (URLs on the command line are
        // then ignored by yt-dlp).
        if (infoFile != null) request.addOption("--load-info-json", infoFile.absolutePath)
        // One combined --extractor-args youtube:... value (separate ones can override each other).
        val ytArgs = mutableListOf<String>()
        if (fast) ytArgs += "player_client=visionos"
        request.addOption("-P", tempDir.absolutePath)
        if (!customFileName.isNullOrBlank()) {
            val sanitized = sanitizeFileName(customFileName.removeSuffix(".%(ext)s"))
            request.addOption("-o", "$sanitized.%(ext)s")
        } else {
            request.addOption("-o", "%(title)s.%(ext)s")
        }
        request.addOption("--windows-filenames")
        request.addOption("--no-mtime")
        request.addOption("--no-playlist")
        request.addOption("--newline")
        request.addOption("--no-colors")
        request.addOption("--no-quiet")
        if (DEBUG_VERBOSE) request.addOption("--verbose")
        request.addOption("--no-simulate")
        request.addOption("--progress")
        request.addOption("--progress-delta", "0.2")
        request.addOption("--progress-template", PROGRESS_TEMPLATE)
        request.addOption("--print", SIZE_PRINT)
        addNetworkOptions(request, context)
        request.addOption("--compat-options", "manifest-filesize-approx")
        // yt-dlp limits each fragment thread separately, so a speed limit needs a single thread to hold.
        val speedLimitKBps = Settings.speedLimitKBps()
        if (speedLimitKBps > 0) request.addOption("--limit-rate", "${speedLimitKBps}K")
        // Capped at 8: more parallel fragments mostly earns throttling.
        val fragments = if (speedLimitKBps > 0) 1 else Settings.connectionsPerDownload().coerceAtMost(8)
        request.addOption("-N", fragments.toString())
        request.addOption("--print", "after_move:filepath")

        // SponsorBlock "mark" works by adding chapters, so it needs them embedded to be of any use.
        if (Settings.ytEmbedChapters() || sponsorBlockMode == SponsorBlockMode.MARK) {
            request.addOption("--embed-chapters")
        } else {
            request.addOption("--no-embed-chapters")
        }

        if (sponsorBlockMode != SponsorBlockMode.OFF) {
            val cats = sponsorBlockCategories.takeUnless { it.isEmpty() } ?: setOf("sponsor")
            val catsArg = cats.joinToString(",")
            when (sponsorBlockMode) {
                SponsorBlockMode.MARK -> request.addOption("--sponsorblock-mark", catsArg)
                SponsorBlockMode.REMOVE -> request.addOption("--sponsorblock-remove", catsArg)
                SponsorBlockMode.OFF -> Unit
            }
        }

        if (option.isAudioOnly) {
            // Extract audio to a proper audio container. If a specific format
            // preset is chosen (e.g. mp3, m4a, flac, opus), convert to it; if
            // ORIGINAL is selected, -x extracts the raw audio stream into its
            // native container (e.g. .opus or .m4a instead of raw .webm), which
            // supports thumbnail embedding.
            val audioFormat = Settings.presetAudioFormat()
            request.addOption("-x")
            if (audioFormat.ytDlpFormat != null) {
                request.addOption("--audio-format", audioFormat.ytDlpFormat)
            }
            // ID3 tags: title/uploader come from yt-dlp's own metadata for
            // free via --embed-metadata, but it maps uploader -> "artist"
            // only loosely and never sets album -- --parse-metadata fills
            // both explicitly so the file shows real Artist/Album in a
            // player instead of blank/mismatched tags. "%(artist,creator,
            // uploader)s" falls back through whichever field YouTube's
            // metadata actually has (music uploads set artist/creator;
            // regular videos usually only have uploader).
            if (Settings.ytEmbedMetadata()) request.addOption("--embed-metadata")
            val embedThumb = embedThumbnail
            if (embedThumb) request.addOption("--embed-thumbnail")
            // Embed only -- don't also leave the thumbnail behind as its own
            // file next to the audio. --embed-thumbnail alone can still
            // leave a stray converted-thumbnail file around after the
            // --convert-thumbnails step below on some yt-dlp builds;
            // --no-write-thumbnail is the documented way to say "fetch it
            // only to embed, never persist it separately."
            request.addOption("--no-write-thumbnail")
            if (embedThumb) {
            // Embedded art must be a JPEG (ID3v2 APIC for mp3; harmless and
            // still widely compatible for m4a/opus/original too), not
            // yt-dlp's default webp thumbnail -- ffmpeg (bundled) converts.
            request.addOption("--convert-thumbnails", "jpg")
            // Cover-art quality: yt-dlp already fetches the largest thumbnail
            // YouTube offers, but ffmpeg's default JPEG conversion is lossy
            // and the art stays 16:9 (letterboxed/stretched in players).
            // Re-encode at top MJPEG quality (-q:v 1) and centre-crop to a
            // square so it displays like real album art. YouTube Music
            // uploads already centre a square cover in the 16:9 frame, so the
            // crop is lossless for them.
            request.addOption(
                "--postprocessor-args",
                "ThumbnailsConvertor+FFmpeg_o:-c:v mjpeg -q:v 1 " +
                    "-vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\""
            )
            }
            request.addOption(
                "--parse-metadata",
                "%(artist,creator,uploader,channel)s:%(meta_artist)s"
            )
            request.addOption(
                "--parse-metadata",
                "%(album,playlist_title,channel)s:%(meta_album)s"
            )
        } else {
            request.addOption("-f", option.formatSelector)
            if (option.height != null) {
                request.addOption("-S", "res:${option.height}")
            }
            // Merge & remux container for video streams to guarantee a container
            // (mp4/mkv) that supports thumbnail embedding.
            request.addOption("--merge-output-format", "mp4/mkv")
            request.addOption("--remux-video", "mp4/mkv")
            val embedThumb = embedThumbnail
            if (embedThumb) request.addOption("--embed-thumbnail")
            if (embedSubtitles) {
                // --write-subs grabs the manually-uploaded tracks; with no
                // explicit languages that means every language the video has
                // ("live_chat" is YouTube's chat replay, not a subtitle, and
                // can't be muxed). --embed-subs then muxes whatever got
                // written into the remuxed mp4/mkv above instead of leaving
                // separate .srt/.vtt files next to it.
                // No per-download pick -> the languages chosen in Settings (default: English + phone
                // language). "lang.*" also matches regional/original variants (en-US, en-orig).
                // Never "all": that fires one request per language and YouTube answers 429.
                val chosen = subtitleLanguages.takeUnless { it.isEmpty() } ?: Settings.subtitleLanguages()
                val langs = chosen.joinToString(",") { "${it.trim()}.*" }.ifBlank { "en.*" }
                request.addOption("--write-subs")
                if (Settings.subtitlesAutoCaptions()) {
                    // Auto-generated captions, but only YouTube's own original-
                    // language track: "skip=translated_subs" drops the ~150
                    // machine-translated variants that "all" would otherwise
                    // pull in alongside it.
                    request.addOption("--write-auto-subs")
                    ytArgs += "skip=translated_subs"
                }
                request.addOption("--sub-langs", langs)
                request.addOption("--sleep-subtitles", "1")
                request.addOption("--embed-subs")
            }
            // Same reasoning as the audio branch above -- embed it into the
            // video, don't also leave a separate thumbnail image file
            // sitting next to it in the same folder.
            request.addOption("--no-write-thumbnail")
            if (embedThumb) request.addOption("--convert-thumbnails", "jpg")
            if (Settings.ytEmbedMetadata()) request.addOption("--embed-metadata")
        }
        if (ytArgs.isNotEmpty() && infoFile == null) {
            request.addOption("--extractor-args", "youtube:" + ytArgs.joinToString(";"))
        }

        var lastPercent = 0
        // yt-dlp downloads video and audio as separate streams and reports each
        // one's size/percent on its own. Keep bytes cumulative across streams so
        // the size never resets to 0 when the audio stream starts (only the total
        // grows, by the audio size, once that stream begins).
        var streamOffset = 0L
        var streamTotal = 0L
        var hasByteProgress = false
        // Correct signature: execute(request, processId, callback) with
        // callback = (progress: Float, etaInSeconds: Long, line: String) -> Unit.
        // The library's own `progress` float is used only as a last-resort
        // fallback (it can be -1/stale during postprocessing) -- the raw
        // `line` is what actually drives percent+status via parseProgressLine.
        val tracker = ProgressTracker()
        val timing = DownloadTiming()
        timing.note = "info-json reused: ${infoFile != null}, fast client: $fast"
        // yt-dlp prints nothing we can show until the first byte (and with a reused info file it
        // skips extraction, so the "[youtube]" lines that used to carry this label never come).
        // percent = -1 keeps whatever percent a resumed download already had.
        onProgress(DownloadProgress(-1, "Connecting & preparing\u2026"))
        val response = YoutubeDL.getInstance().execute(request, processId) { progress, _, line ->
            // The step name alone ("[Merger]") shows which stage a failed download reached.
            if (line.startsWith("[") && !line.startsWith("[download]")) {
                com.invictus.xmd.utils.AppLog.add("yt-dlp", "step ${line.substringBefore(']').take(40)}]")
            }
            val cleanLine = line.replace(ANSI_REGEX, "").trim()
            timing.onLine(cleanLine)
            val fed = tracker.feed(cleanLine, lastPercent, System.currentTimeMillis())
            fed.title?.let(onTitle)
            if (fed.consumed) {
                hasByteProgress = true
                fed.progress?.let { out ->
                    lastPercent = out.percent
                    onProgress(out)
                }
                return@execute
            }
            if (line.replace(ANSI_REGEX, "").trim().startsWith("[download] Destination:")) {
                streamOffset += streamTotal
                streamTotal = 0L
                // The tracker already carries the numbers across streams; a "Starting
                // download..." label here would flash over the size between video and audio.
                if (hasByteProgress) return@execute
            }
            val parsed = parseProgressLine(line, lastPercent)
            if (parsed != null) {
                var out = parsed
                if (parsed.bytesTotal > 0) {
                    streamTotal = parsed.bytesTotal
                    val done = streamOffset + parsed.bytesDone.coerceAtLeast(0L)
                    val total = streamOffset + parsed.bytesTotal
                    hasByteProgress = true
                    out = parsed.copy(
                        percent = (done * 100 / total).toInt().coerceIn(0, 100),
                        bytesDone = done,
                        bytesTotal = total,
                    )
                }
                lastPercent = out.percent
                onProgress(out)
            } else if (progress >= 0f && !hasByteProgress) {
                val fallbackPercent = progress.toInt().coerceIn(0, 100)
                lastPercent = fallbackPercent
                onProgress(DownloadProgress(fallbackPercent, "Downloading…"))
            }
        }

        timing.finish(context, processId, cacheStats(context))

        val downloadedInTemp = response.out
            .lineSequence()
            .map { it.trim().replace(ANSI_REGEX, "") }
            .firstOrNull { line ->
                line.isNotEmpty() && !line.startsWith("[") && File(line).isFile
            }?.let { File(it) }
            ?: response.out
                .lineSequence()
                .map { it.trim().replace(ANSI_REGEX, "") }
                .lastOrNull { it.isNotEmpty() && !it.startsWith("[") && File(it).isFile }
                ?.let { File(it) }
            ?: tempDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".webp") && !it.name.endsWith(".jpg") && !it.name.endsWith(".part") }
                ?.maxByOrNull { it.lastModified() }
            ?: throw RuntimeException("Download finished but the output file couldn't be located")

        val safeName = sanitizeFileName(downloadedInTemp.name)
        val finalTarget = File(outputDir, safeName)
        if (finalTarget.exists()) {
            finalTarget.delete()
        }
        val moved = downloadedInTemp.renameTo(finalTarget)
        val finalFile = if (moved) {
            finalTarget
        } else {
            downloadedInTemp.copyTo(finalTarget, overwrite = true)
            downloadedInTemp.delete()
            finalTarget
        }
        tempDir.deleteRecursively()
        return finalFile
    }

    /**
     * Flat-lists a playlist/channel/mix URL's entries via yt-dlp's
     * `--flat-playlist --dump-json`, one JSON line per entry -- cheap
     * (no per-video format probing) so it stays fast even for long
     * playlists. Feeds the Add Download dialog's playlist picker.
     * Returns an empty entry list (not a thrown error) for a plain
     * single-video URL, so callers can probe unconditionally rather than
     * needing to pre-check the link shape.
     */
    fun probePlaylist(url: String, context: Context): PlaylistProbeResult {
        if (!ensureReady(context)) return PlaylistProbeResult(null, emptyList())
        return try {
            val request = YoutubeDLRequest(url)
            request.addOption("--flat-playlist")
            request.addOption("--dump-json")
            request.addOption("--no-warnings")
            addNetworkOptions(request, context)
            request.addOption("-R", "1")
            request.addOption("--socket-timeout", "10")
            val response = YoutubeDL.getInstance().execute(request, "playlist-probe-" + System.nanoTime()) { _, _, _ -> }

            var playlistTitle: String? = null
            val entries = mutableListOf<PlaylistEntry>()
            response.out.lineSequence().map { it.trim() }.filter { it.startsWith("{") }.forEach { line ->
                val obj = runCatching { org.json.JSONObject(line) }.getOrNull() ?: return@forEach
                if (playlistTitle == null) {
                    playlistTitle = obj.optString("playlist_title").takeIf { it.isNotBlank() }
                        ?: obj.optString("playlist").takeIf { it.isNotBlank() }
                }
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: return@forEach
                val title = obj.optString("title").takeIf { it.isNotBlank() } ?: id
                // --flat-playlist entries don't always carry a usable "url" (can
                // be a bare video id depending on extractor/yt-dlp version) --
                // "webpage_url" is the one field that's reliably a real link.
                val entryUrl = obj.optString("webpage_url").takeIf { it.startsWith("http") }
                    ?: obj.optString("url").takeIf { it.startsWith("http") }
                    ?: "https://www.youtube.com/watch?v=$id"
                val duration = obj.optDouble("duration", -1.0).takeIf { it > 0 }?.toInt()
                entries += PlaylistEntry(id = id, title = title, url = entryUrl, durationSeconds = duration)
            }
            PlaylistProbeResult(playlistTitle, entries)
        } catch (e: Throwable) {
            Log.w(TAG, "Playlist probe failed for $url", e)
            PlaylistProbeResult(null, emptyList())
        }
    }

    /** Force-stops an in-flight download started with the same [processId]. */
    fun cancel(processId: String) {
        cancelled.add(processId)
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }
}
