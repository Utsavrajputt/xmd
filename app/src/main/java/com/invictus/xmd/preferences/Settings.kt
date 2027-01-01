package com.invictus.xmd.preferences

import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import com.invictus.xmd.ui.theme.AppTheme
import java.io.File
import com.invictus.xmd.Xmd
import com.invictus.xmd.database.entities.QueueItem
import com.invictus.xmd.domain.download.YtDlpManager
import com.invictus.xmd.service.DownloadService
import com.invictus.xmd.ui.browser.BrowserViewModel
import com.invictus.xmd.ui.downloads.DownloadsScreen
import com.invictus.xmd.ui.downloads.QueueItemRow

/**
 * Simple SharedPreferences-backed settings, initialized once from Xmd.
 */
object Settings {
    /** Sentinel [QueueItem.error] text marking a PAUSED item as auto-paused
     *  by the Wi-Fi-only setting (DownloadService) rather than a manual
     *  Pause -- shared so QueueItemRow (DownloadsScreen.kt) can show a clearer label than the
     *  generic "Paused" text, without DownloadService's pause logic and
     *  QueueItemRow's display logic needing to know about each other. */
    const val WIFI_WAIT_MARKER = "Waiting for Wi-Fi"

    /** Same idea as [WIFI_WAIT_MARKER] but for a total internet outage
     *  (any transport, not just Wi-Fi) -- lets a PAUSED item auto-resume
     *  once connectivity of any kind comes back, mirroring how Chrome/the
     *  system Downloads app shows "Waiting for network" instead of failing
     *  outright the instant a connection drops. */
    const val NETWORK_WAIT_MARKER = "Waiting for network"
    /** Paused because Android ended the background service; resumed when the app is opened. */
    const val TIME_LIMIT_MARKER = "Paused by Android time limit"

    /** Same idea as [WIFI_WAIT_MARKER]/[NETWORK_WAIT_MARKER] but for a
     *  PAUSED item held back by the download scheduler (its own window, or
     *  the global quiet-hours default) -- see DownloadService.onScheduleCheck. */
    const val SCHEDULE_WAIT_MARKER = "Waiting for scheduled time"

    private const val PREFS = "ff_settings"
    private const val KEY_CONNECTIONS = "connections_per_download"
    private const val KEY_MULTI_THREAD_MODE = "multi_thread_mode"
    const val MAX_THREADS = 32
    private const val KEY_APP_THEME = "app_theme"
    private const val KEY_DARK_MODE = "app_dark_mode"
    private const val KEY_THEME_MODE = "app_theme_mode"
    private const val KEY_AMOLED_MODE = "app_amoled_mode"
    private const val KEY_APP_UI_SCALE = "app_ui_scale"
    private const val KEY_WALLPAPER_URI = "wallpaper_uri"
    private const val KEY_WALLPAPER_ZOOM = "wallpaper_zoom"
    private const val KEY_WALLPAPER_OFFSET_X = "wallpaper_offset_x"
    private const val KEY_WALLPAPER_OFFSET_Y = "wallpaper_offset_y"
    private const val KEY_WALLPAPER_SCALE_MODE = "wallpaper_scale_mode"
    private const val KEY_WALLPAPER_BLUR = "wallpaper_blur"
    private const val KEY_WALLPAPER_ALPHA = "wallpaper_alpha"
    private const val KEY_SPEED_LIMIT_KBPS = "speed_limit_kbps"
    private const val KEY_SPEED_LIMIT_UNIT_MB = "speed_limit_unit_mb"
    private const val KEY_MAX_CONCURRENT = "max_concurrent_downloads"
    private const val KEY_AUTO_RETRY = "auto_retry_network_errors"
    private const val KEY_AUTO_CLEAR_FINISHED = "auto_clear_finished_mode"
    private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
    private const val KEY_DEFAULT_SAVE_LOCATION = "default_save_location_path"
    private const val KEY_NOTIFICATION_OPENS_DOWNLOADS = "notification_opens_downloads"
    private const val KEY_GRABBER_EXTS = "grabber_custom_exts"
    private const val KEY_CLEAN_FILE_NAMES = "clean_file_names"
    private const val KEY_DISABLE_CATEGORIZATION = "disable_folder_categorization"
    private const val KEY_DOWNLOAD_CATEGORIES = "download_categories_v1"
    private const val KEY_SHOW_NAME_FOLDERS = "show_name_folders"
    private const val KEY_PLAYLIST_FOLDERS = "playlist_folders"
    private const val KEY_WIFI_ONLY = "wifi_only_downloads"
    private const val KEY_TURBO_MODE = "turbo_mode"
    private const val KEY_SEED_AFTER_DOWNLOAD = "seed_after_download"
    private const val KEY_SHOW_DOWNLOAD_PROGRESS_DIALOG = "show_download_progress_dialog"
    private const val KEY_SHOW_DOWNLOAD_PROGRESS_DIALOG_IN_APP = "show_download_progress_dialog_in_app"
    private const val KEY_SHOW_TRANSFER_BANNER = "show_transfer_banner"
    // Legacy pre-merge keys (total + mobile were separate toggles) --
    // read-only now, only consulted by [migrateDataLimitIfNeeded] to carry
    // an existing user's setting forward into the merged key set below.
    private const val KEY_TOTAL_DATA_LIMIT_ENABLED = "total_data_limit_enabled"
    private const val KEY_TOTAL_DATA_LIMIT_BYTES = "total_data_limit_bytes"
    private const val KEY_MOBILE_DATA_LIMIT_ENABLED = "mobile_data_limit_enabled"
    private const val KEY_MOBILE_DATA_LIMIT_BYTES = "mobile_data_limit_bytes"
    private const val KEY_DATA_LIMIT_ENABLED = "data_limit_enabled"
    private const val KEY_DATA_LIMIT_BYTES = "data_limit_bytes"
    private const val KEY_DATA_LIMIT_SCOPE = "data_limit_scope"
    private const val KEY_DATA_USAGE_BASELINE_DAY = "data_usage_baseline_day"
    private const val KEY_DATA_USAGE_TOTAL_BASELINE = "data_usage_total_baseline"
    private const val KEY_DATA_USAGE_MOBILE_ACCUM = "data_usage_mobile_accum"
    private const val KEY_DATA_USAGE_MOBILE_BASELINE_LAST_TICK = "data_usage_mobile_baseline_last_tick"
    private const val KEY_ADBLOCK_ENABLED = "browser_adblock_enabled"
    private const val KEY_BACKGROUND_PLAYBACK_ENABLED = "browser_background_playback_enabled"
    private const val KEY_BROWSER_PIP_ENABLED = "browser_pip_enabled"
    private const val KEY_BROWSER_BOTTOM_BAR_ENABLED = "browser_bottom_bar_enabled"
    private const val KEY_BROWSER_BOTTOM_BAR_AUTOHIDE_SITES = "browser_bottom_bar_autohide_sites"
    private const val KEY_BROWSER_MEDIA_BUTTON_IN_TOOLBAR = "browser_media_button_in_toolbar"
    private const val KEY_BROWSER_TOOLBAR_BOTTOM = "browser_toolbar_bottom"
    private const val KEY_BROWSER_NAV_BUTTONS_ENABLED = "browser_nav_buttons_enabled"
    private const val KEY_BROWSER_FORCE_DARK = "browser_force_dark"
    private const val KEY_TABS_GRID_MODE = "browser_tabs_grid_mode"
    private const val KEY_AUTO_CHECK_UPDATES = "about_auto_check_for_updates"
    private const val KEY_UPDATE_CHANNEL = "about_update_channel"
    private const val KEY_SCHEDULER_ENABLED = "scheduler_enabled"
    private const val KEY_SCHEDULER_WINDOW_START_MIN = "scheduler_window_start_min"
    private const val KEY_SCHEDULER_WINDOW_END_MIN = "scheduler_window_end_min"
    private const val KEY_SCHEDULER_DAYS_MASK = "scheduler_days_mask"

    private lateinit var prefs: SharedPreferences

    /** Application context, kept around for callers (e.g. the Browser's DoH
     *  HTTP disk cache in BrowserViewModel) that need a cache/files dir but
     *  aren't themselves an Activity/Fragment/AndroidViewModel. */
    private lateinit var appContext: Context
    fun appContext(): Context = appContext

    private val _themeFlow = kotlinx.coroutines.flow.MutableStateFlow(AppTheme.Default)
    val themeFlow: kotlinx.coroutines.flow.StateFlow<AppTheme> = _themeFlow

    /** How the app picks dark or light: always dark, always light, or whatever the phone is set to. */
    enum class ThemeMode(val key: String) {
        DARK("dark"), LIGHT("light"), SYSTEM("system");

        companion object {
            fun fromKey(key: String?): ThemeMode? = entries.firstOrNull { it.key == key }
        }
    }

    private val _themeModeFlow = kotlinx.coroutines.flow.MutableStateFlow(ThemeMode.DARK)
    val themeModeFlow: kotlinx.coroutines.flow.StateFlow<ThemeMode> = _themeModeFlow

    private val _darkModeFlow = kotlinx.coroutines.flow.MutableStateFlow(true)
    val darkModeFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _darkModeFlow

    private val _amoledModeFlow = kotlinx.coroutines.flow.MutableStateFlow(false)
    val amoledModeFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _amoledModeFlow

    private val _wallpaperFlow = kotlinx.coroutines.flow.MutableStateFlow(com.invictus.xmd.ui.theme.WallpaperConfig())
    val wallpaperFlow: kotlinx.coroutines.flow.StateFlow<com.invictus.xmd.ui.theme.WallpaperConfig> = _wallpaperFlow

    private val _showTransferBannerFlow = kotlinx.coroutines.flow.MutableStateFlow(true)
    val showTransferBannerFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _showTransferBannerFlow

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _themeFlow.value = appTheme()
        _themeModeFlow.value = themeMode()
        _darkModeFlow.value = isDarkMode()
        _amoledModeFlow.value = isAmoledMode()
        _wallpaperFlow.value = wallpaper()
        _showTransferBannerFlow.value = showTransferBanner()
    }

    /** The active app color theme. */
    fun appTheme(): AppTheme = AppTheme.fromKey(prefs.getString(KEY_APP_THEME, null))
    fun setAppTheme(theme: AppTheme) {
        prefs.edit().putString(KEY_APP_THEME, theme.storageKey).apply()
        _themeFlow.value = theme
    }

    /**
     * Dark, light or follow-the-phone, orthogonal to [appTheme]. Installs from before this existed only
     * stored a dark/light flag, so that flag decides until the user picks a mode.
     */
    fun themeMode(): ThemeMode = ThemeMode.fromKey(prefs.getString(KEY_THEME_MODE, null))
        ?: if (prefs.getBoolean(KEY_DARK_MODE, true)) ThemeMode.DARK else ThemeMode.LIGHT

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.key).apply()
        _themeModeFlow.value = mode
        val dark = isDarkMode()
        prefs.edit().putBoolean(KEY_DARK_MODE, dark).apply() // keeps the old flag meaningful for backups
        _darkModeFlow.value = dark
    }

    /** True when the UI should be dark right now (resolves [ThemeMode.SYSTEM] against the phone's setting). */
    fun isDarkMode(): Boolean = when (themeMode()) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemIsDark()
    }

    /** A fixed dark or light choice (the title-bar tap uses this); leaves follow-the-phone mode. */
    fun setDarkMode(isDark: Boolean) = setThemeMode(if (isDark) ThemeMode.DARK else ThemeMode.LIGHT)

    @Volatile private var systemUiMode: Int? = null

    private fun systemIsDark(): Boolean {
        // The phone's own configuration, not the app's: the app context can be wrapped with a fixed locale
        // configuration that never sees a night-mode change.
        val ui = systemUiMode ?: android.content.res.Resources.getSystem().configuration.uiMode
        return (ui and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    /** Called when the phone's configuration changes; moves the UI along if it is following the phone. */
    fun onSystemConfigurationChanged(newUiMode: Int) {
        systemUiMode = newUiMode
        if (themeMode() == ThemeMode.SYSTEM) _darkModeFlow.value = isDarkMode()
    }

    /** AMOLED pure black dark mode. */
    fun isAmoledMode(): Boolean = prefs.getBoolean(KEY_AMOLED_MODE, false)
    fun setAmoledMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AMOLED_MODE, enabled).apply()
        _amoledModeFlow.value = enabled
    }

    /** App-wide UI size multiplier, 0.75..1.30 (see AppUiScale); 1.0 = system size. */
    fun appUiScale(): Float = com.invictus.xmd.utils.AppUiScale.snap(
        prefs.getFloat(KEY_APP_UI_SCALE, com.invictus.xmd.utils.AppUiScale.DEFAULT),
    )
    fun setAppUiScale(scale: Float) {
        prefs.edit().putFloat(KEY_APP_UI_SCALE, com.invictus.xmd.utils.AppUiScale.snap(scale)).apply()
    }

    /** Main-screen wallpaper: "" = none, "preset:<id>" or "file:<path>" plus its position/blur/alpha. */
    fun wallpaper(): com.invictus.xmd.ui.theme.WallpaperConfig = com.invictus.xmd.ui.theme.WallpaperConfig(
        uri = prefs.getString(KEY_WALLPAPER_URI, "") ?: "",
        zoom = prefs.getFloat(KEY_WALLPAPER_ZOOM, 1f).coerceIn(1f, 3f),
        offsetX = prefs.getFloat(KEY_WALLPAPER_OFFSET_X, 0f).coerceIn(-1f, 1f),
        offsetY = prefs.getFloat(KEY_WALLPAPER_OFFSET_Y, 0f).coerceIn(-1f, 1f),
        scaleMode = runCatching {
            com.invictus.xmd.ui.theme.WallpaperScaleMode.valueOf(
                prefs.getString(KEY_WALLPAPER_SCALE_MODE, null) ?: com.invictus.xmd.ui.theme.WallpaperScaleMode.Fit.name
            )
        }.getOrDefault(com.invictus.xmd.ui.theme.WallpaperScaleMode.Fit),
        blur = prefs.getFloat(KEY_WALLPAPER_BLUR, 0f).coerceIn(0f, 40f),
        alpha = prefs.getFloat(KEY_WALLPAPER_ALPHA, 1f).coerceIn(0f, 1f),
    )

    fun setWallpaper(config: com.invictus.xmd.ui.theme.WallpaperConfig) {
        prefs.edit()
            .putString(KEY_WALLPAPER_URI, config.uri)
            .putFloat(KEY_WALLPAPER_ZOOM, config.zoom)
            .putFloat(KEY_WALLPAPER_OFFSET_X, config.offsetX)
            .putFloat(KEY_WALLPAPER_OFFSET_Y, config.offsetY)
            .putString(KEY_WALLPAPER_SCALE_MODE, config.scaleMode.name)
            .putFloat(KEY_WALLPAPER_BLUR, config.blur)
            .putFloat(KEY_WALLPAPER_ALPHA, config.alpha)
            .apply()
        _wallpaperFlow.value = config
    }

    /** Max threads (parallel connections) per download. */
    fun connectionsPerDownload(): Int = prefs.getInt(KEY_CONNECTIONS, 6).coerceIn(1, MAX_THREADS)
    fun setConnectionsPerDownload(value: Int) {
        prefs.edit().putInt(KEY_CONNECTIONS, value.coerceIn(1, MAX_THREADS)).apply()
    }

    fun multiThreadMode(): com.invictus.xmd.domain.download.MultiThreadMode =
        com.invictus.xmd.domain.download.MultiThreadMode.fromName(prefs.getString(KEY_MULTI_THREAD_MODE, null))
    fun setMultiThreadMode(mode: com.invictus.xmd.domain.download.MultiThreadMode) {
        prefs.edit().putString(KEY_MULTI_THREAD_MODE, mode.name).apply()
    }

    /** KB/s per individual download; 0 means unlimited. */
    fun speedLimitKBps(): Int = prefs.getInt(KEY_SPEED_LIMIT_KBPS, 0)
    fun setSpeedLimitKBps(value: Int) {
        prefs.edit().putInt(KEY_SPEED_LIMIT_KBPS, value.coerceAtLeast(0)).apply()
    }

    /** Unit the custom speed field is shown/entered in (the stored limit itself is always KB/s). */
    fun speedLimitUnitMb(): Boolean = prefs.getBoolean(KEY_SPEED_LIMIT_UNIT_MB, false)
    fun setSpeedLimitUnitMb(value: Boolean) {
        prefs.edit().putBoolean(KEY_SPEED_LIMIT_UNIT_MB, value).apply()
    }

    fun maxConcurrentDownloads(): Int = prefs.getInt(KEY_MAX_CONCURRENT, 2)
    fun setMaxConcurrentDownloads(value: Int) {
        prefs.edit().putInt(KEY_MAX_CONCURRENT, value.coerceIn(1, 5)).apply()
    }

    /** Auto-retry a failed download up to 3 times in a row (exponential backoff,
     *  counter resets whenever an attempt made progress) when it
     *  fails on a plain network error (timeout, connection dropped, DNS
     *  failure etc.) -- direct and YouTube downloads;
     *  never for server/link-level failures like an expired share link,
     *  those still need a manual Retry. Default ON. */
    fun autoRetryEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_RETRY, true)
    fun setAutoRetryEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_RETRY, value).apply()
    }

    /** When finished (DONE) downloads are dropped from the Downloads list.
     *  Only the list entry goes -- the file on disk is never touched.
     *  [delayMs] is measured from the item's finish time. Default OFF. */
    enum class AutoClearMode(val delayMs: Long) {
        OFF(-1L),
        AFTER_DOWNLOAD(0L),
        HOURS_24(24L * 60 * 60 * 1000),
        DAYS_7(7L * 24 * 60 * 60 * 1000),
        DAYS_28(28L * 24 * 60 * 60 * 1000),
    }

    fun autoClearMode(): AutoClearMode =
        AutoClearMode.entries.firstOrNull { it.name == prefs.getString(KEY_AUTO_CLEAR_FINISHED, null) }
            ?: AutoClearMode.OFF
    fun setAutoClearMode(mode: AutoClearMode) {
        prefs.edit().putString(KEY_AUTO_CLEAR_FINISHED, mode.name).apply()
    }

    /** Tracks whether the initial launch onboarding (storage permission & folder setup) has been finished. */
    fun isOnboardingCompleted(): Boolean = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)
    fun setOnboardingCompleted(value: Boolean) {
        prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, value).apply()
    }

    /** The base folder new downloads are saved under when no per-download
     *  custom save dir was picked (see [com.invictus.xmd.database.entities.QueueItem.customSaveDirPath]).
     *  Falls back to the original <sdcard>/Xmd folder until the user picks
     *  something else via the SAF folder picker in Settings. Whether
     *  [categorizationDisabled] is on or off, this is always the *root* --
     *  category subfolders (Videos/Music/.../Torrents) are appended under it,
     *  never baked into the stored value itself. */
    fun defaultSaveLocation(): String =
        prefs.getString(KEY_DEFAULT_SAVE_LOCATION, null)
            ?: File(Environment.getExternalStorageDirectory(), "Xmd").absolutePath

    fun setDefaultSaveLocation(path: String) {
        prefs.edit().putString(KEY_DEFAULT_SAVE_LOCATION, path).apply()
    }

    /** When true, downloads skip the category subfolder (Videos/Music/
     *  Documents/Apps/Others/Torrents) entirely and land flat in
     *  [defaultSaveLocation] instead -- same as Chrome. Default OFF
     *  (existing categorized <location>/<Category> behavior). */
    fun categorizationDisabled(): Boolean = prefs.getBoolean(KEY_DISABLE_CATEGORIZATION, false)
    fun setCategorizationDisabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_DISABLE_CATEGORIZATION, value).apply()
    }

    /** Tapping a download notification opens the Downloads tab (default ON); OFF = open the app as it was. */
    fun notificationOpensDownloads(): Boolean = prefs.getBoolean(KEY_NOTIFICATION_OPENS_DOWNLOADS, true)
    fun setNotificationOpensDownloads(value: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFICATION_OPENS_DOWNLOADS, value).apply()
    }

    /** Extra file extensions (comma-separated, no dots) the site grabber should collect. */
    fun grabberCustomExts(): String = prefs.getString(KEY_GRABBER_EXTS, "") ?: ""
    fun setGrabberCustomExts(value: String) {
        prefs.edit().putString(KEY_GRABBER_EXTS, value).apply()
    }

    /** Global: dots/underscores -> spaces and release tags stripped from finished file names. Default OFF. */
    fun cleanFileNames(): Boolean = prefs.getBoolean(KEY_CLEAN_FILE_NAMES, false)
    fun setCleanFileNames(value: Boolean) {
        prefs.edit().putBoolean(KEY_CLEAN_FILE_NAMES, value).apply()
    }

    /** Raw, line-based user edits of the download categories (see CategoryStore). */
    fun downloadCategoriesRaw(): String = prefs.getString(KEY_DOWNLOAD_CATEGORIES, "") ?: ""
    fun setDownloadCategoriesRaw(value: String) {
        prefs.edit().putString(KEY_DOWNLOAD_CATEGORIES, value).apply()
    }

    /** When true, detected episodes/season packs get their own
     *  Shows/<Show Name>/ subfolder (also when [categorizationDisabled] is on).
     *  When false (default) they stay flat in Shows/ with no per-show subfolder. */
    /** When true (default) a playlist download saves into <Videos|Music>/<Playlist name>/ instead of mixing with other downloads. */
    fun playlistFoldersEnabled(): Boolean = prefs.getBoolean(KEY_PLAYLIST_FOLDERS, true)
    fun setPlaylistFoldersEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_PLAYLIST_FOLDERS, value).apply()
    }

    fun showNameFoldersEnabled(): Boolean = prefs.getBoolean(KEY_SHOW_NAME_FOLDERS, false)
    fun setShowNameFoldersEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_NAME_FOLDERS, value).apply()
    }

    /** When true, no download (HTTP, torrent, or YouTube) is allowed to start
     *  or continue on cellular -- DownloadService pauses everything live the
     *  moment Wi-Fi drops and resumes it automatically once Wi-Fi is back.
     *  Default OFF. */
    /** Global "quiet hours" default -- consulted by any queue item whose
     *  scheduleMode is INHERIT_GLOBAL (see DownloadScheduler). Off by
     *  default so existing behavior (download immediately) is unchanged
     *  until the user opts in from Settings > Downloads. */
    fun schedulerEnabled(): Boolean = prefs.getBoolean(KEY_SCHEDULER_ENABLED, false)
    fun setSchedulerEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_SCHEDULER_ENABLED, value).apply()
    }

    /** Minutes since local midnight, e.g. 60 = 1:00 AM. Defaults to a
     *  1:00 AM - 6:00 AM off-peak window. */
    fun schedulerWindowStartMinute(): Int = prefs.getInt(KEY_SCHEDULER_WINDOW_START_MIN, 60)
    fun setSchedulerWindowStartMinute(value: Int) {
        prefs.edit().putInt(KEY_SCHEDULER_WINDOW_START_MIN, value).apply()
    }

    fun schedulerWindowEndMinute(): Int = prefs.getInt(KEY_SCHEDULER_WINDOW_END_MIN, 360)
    fun setSchedulerWindowEndMinute(value: Int) {
        prefs.edit().putInt(KEY_SCHEDULER_WINDOW_END_MIN, value).apply()
    }

    /** Bit 0 = Sunday .. bit 6 = Saturday. Defaults to every day. */
    fun schedulerDaysMask(): Int = prefs.getInt(KEY_SCHEDULER_DAYS_MASK, 0x7F)
    fun setSchedulerDaysMask(value: Int) {
        prefs.edit().putInt(KEY_SCHEDULER_DAYS_MASK, value).apply()
    }

    /** Turbo Mode: split big direct downloads over Wi-Fi and mobile data at once. */
    fun turboMode(): Boolean = prefs.getBoolean(KEY_TURBO_MODE, false)
    fun setTurboMode(value: Boolean) {
        prefs.edit().putBoolean(KEY_TURBO_MODE, value).apply()
    }

    /** Keep uploading a torrent after it finishes. Off by default: it uses data in the background. */
    fun seedAfterDownload(): Boolean = prefs.getBoolean(KEY_SEED_AFTER_DOWNLOAD, false)
    fun setSeedAfterDownload(value: Boolean) {
        prefs.edit().putBoolean(KEY_SEED_AFTER_DOWNLOAD, value).apply()
    }

    fun wifiOnlyDownloads(): Boolean = prefs.getBoolean(KEY_WIFI_ONLY, false)
    fun setWifiOnlyDownloads(value: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()
    }

    fun showDownloadProgressDialog(): Boolean = prefs.getBoolean(KEY_SHOW_DOWNLOAD_PROGRESS_DIALOG, true)
    fun setShowDownloadProgressDialog(value: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_DOWNLOAD_PROGRESS_DIALOG, value).apply()
    }

    fun showDownloadProgressDialogInApp(): Boolean =
        prefs.getBoolean(KEY_SHOW_DOWNLOAD_PROGRESS_DIALOG_IN_APP, false)
    fun setShowDownloadProgressDialogInApp(value: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_DOWNLOAD_PROGRESS_DIALOG_IN_APP, value).apply()
    }

    /** Whether the live transfer-rate summary banner is shown above tabs on DownloadsScreen. */
    fun showTransferBanner(): Boolean = prefs.getBoolean(KEY_SHOW_TRANSFER_BANNER, true)
    fun setShowTransferBanner(value: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_TRANSFER_BANNER, value).apply()
        _showTransferBannerFlow.value = value
    }

    /** Sentinel [QueueItem.error] text marking a PAUSED item as auto-paused
     *  by the daily data limit -- same idea as [WIFI_WAIT_MARKER], but this
     *  one does NOT auto-resume; the user is only notified, matching the
     *  spec (limit resets at midnight, no automatic resume). */
    const val DATA_LIMIT_WAIT_MARKER = "Daily data limit reached"

    /** Which network(s) count toward [dataLimitBytes]. Replaces the old
     *  "Daily Data Limit (Total)" / "Daily Data Limit (Mobile Only)" pair
     *  of independent toggles with a single toggle whose scope is picked
     *  from a dropdown -- MOBILE and WIFI match the old mobile-only and
     *  (new) wifi-only cases, TOTAL matches the old "Total" toggle. */
    enum class DataLimitScope { MOBILE, WIFI, TOTAL }

    // ── Daily data limit ────────────────────────────────────────────────
    // One on/off switch, one byte cap, and a [DataLimitScope] picking which
    // network(s) count toward it. Hitting the cap pauses every live
    // download (marked with DATA_LIMIT_WAIT_MARKER) and blocks new ones
    // from starting; it resets at local midnight via DataUsageTracker's day
    // rollover, and resuming after that is manual (a notification is
    // shown, nothing auto-resumes).
    fun dataLimitEnabled(): Boolean {
        migrateDataLimitIfNeeded()
        return prefs.getBoolean(KEY_DATA_LIMIT_ENABLED, false)
    }
    fun setDataLimitEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_DATA_LIMIT_ENABLED, value).apply()
    }

    /** Cap in bytes for [dataLimitEnabled]. Default 2 GiB. */
    fun dataLimitBytes(): Long {
        migrateDataLimitIfNeeded()
        return prefs.getLong(KEY_DATA_LIMIT_BYTES, 2L * 1024 * 1024 * 1024)
    }
    fun setDataLimitBytes(bytes: Long) {
        prefs.edit().putLong(KEY_DATA_LIMIT_BYTES, bytes).apply()
    }

    fun dataLimitScope(): DataLimitScope {
        migrateDataLimitIfNeeded()
        val name = prefs.getString(KEY_DATA_LIMIT_SCOPE, DataLimitScope.TOTAL.name)
        return runCatching { DataLimitScope.valueOf(name ?: DataLimitScope.TOTAL.name) }
            .getOrDefault(DataLimitScope.TOTAL)
    }
    fun setDataLimitScope(scope: DataLimitScope) {
        prefs.edit().putString(KEY_DATA_LIMIT_SCOPE, scope.name).apply()
    }

    /** One-time carry-forward from the old total+mobile toggle pair into
     *  the merged key set above, run lazily on first read so it doesn't
     *  need its own spot in Xmd.onCreate. A user who had the "Total"
     *  toggle on keeps an equivalent TOTAL-scoped limit; one who only had
     *  "Mobile Only" on keeps an equivalent MOBILE-scoped limit; a user who
     *  had neither (or, previously, both -- no longer representable as one
     *  toggle) lands on the same off-by-default TOTAL/2 GiB state a fresh
     *  install would see. Guarded by KEY_DATA_LIMIT_ENABLED's presence, so
     *  this only ever runs once per install. */
    private fun migrateDataLimitIfNeeded() {
        if (prefs.contains(KEY_DATA_LIMIT_ENABLED)) return
        val legacyTotalEnabled = prefs.getBoolean(KEY_TOTAL_DATA_LIMIT_ENABLED, false)
        val legacyMobileEnabled = prefs.getBoolean(KEY_MOBILE_DATA_LIMIT_ENABLED, false)
        val (enabled, scope, bytes) = when {
            legacyTotalEnabled -> Triple(
                true,
                DataLimitScope.TOTAL,
                prefs.getLong(KEY_TOTAL_DATA_LIMIT_BYTES, 2L * 1024 * 1024 * 1024),
            )
            legacyMobileEnabled -> Triple(
                true,
                DataLimitScope.MOBILE,
                prefs.getLong(KEY_MOBILE_DATA_LIMIT_BYTES, 500L * 1024 * 1024),
            )
            else -> Triple(false, DataLimitScope.TOTAL, 2L * 1024 * 1024 * 1024)
        }
        prefs.edit()
            .putBoolean(KEY_DATA_LIMIT_ENABLED, enabled)
            .putString(KEY_DATA_LIMIT_SCOPE, scope.name)
            .putLong(KEY_DATA_LIMIT_BYTES, bytes)
            .apply()
    }

    // ── Daily data usage bookkeeping (DataUsageTracker's persisted state) ─
    fun dataUsageBaselineDay(): Long = prefs.getLong(KEY_DATA_USAGE_BASELINE_DAY, -1L)
    fun dataUsageTotalBaseline(): Long = prefs.getLong(KEY_DATA_USAGE_TOTAL_BASELINE, 0L)
    fun dataUsageMobileAccum(): Long = prefs.getLong(KEY_DATA_USAGE_MOBILE_ACCUM, 0L)
    fun dataUsageMobileBaselineAtLastTick(): Long =
        prefs.getLong(KEY_DATA_USAGE_MOBILE_BASELINE_LAST_TICK, 0L)

    fun setDataUsageBaseline(day: Long, totalBaseline: Long, mobileAccum: Long, mobileBaselineAtLastTick: Long) {
        prefs.edit()
            .putLong(KEY_DATA_USAGE_BASELINE_DAY, day)
            .putLong(KEY_DATA_USAGE_TOTAL_BASELINE, totalBaseline)
            .putLong(KEY_DATA_USAGE_MOBILE_ACCUM, mobileAccum)
            .putLong(KEY_DATA_USAGE_MOBILE_BASELINE_LAST_TICK, mobileBaselineAtLastTick)
            .apply()
    }

    fun setDataUsageMobileAccum(value: Long) {
        prefs.edit().putLong(KEY_DATA_USAGE_MOBILE_ACCUM, value).apply()
    }

    fun setDataUsageMobileBaselineAtLastTick(value: Long) {
        prefs.edit().putLong(KEY_DATA_USAGE_MOBILE_BASELINE_LAST_TICK, value).apply()
    }

    // ── Browser: Ad blocker (single ON/OFF switch + per-site allowlist) ─────
    // Off by default -- opt-in; users who already chose a value keep it.
    // Older builds stored a Standard/Aggressive/Off level; read it once so
    // someone who had it Off stays Off, then drop it on the next write.
    private const val KEY_ADBLOCK_LEVEL = "browser_adblock_level"

    fun adblockEnabled(): Boolean {
        prefs.getString(KEY_ADBLOCK_LEVEL, null)?.let { return it != "OFF" }
        return prefs.getBoolean(KEY_ADBLOCK_ENABLED, false)
    }

    fun setAdblockEnabled(enabled: Boolean) {
        prefs.edit()
            .putBoolean(KEY_ADBLOCK_ENABLED, enabled)
            .remove(KEY_ADBLOCK_LEVEL)
            .remove("browser_adblock_filter_set")
            .remove("browser_adblock_lifetime_blocked_count")
            .remove("browser_adblock_list_updated_at")
            .apply()
    }

    // Online block list bookkeeping (see AdBlocker): when the downloaded hosts
    // lists were last refreshed successfully, and when a refresh was last
    // *attempted* (so a failing source isn't retried on every app start).
    // 0L = never.
    private const val KEY_ADBLOCK_REMOTE_UPDATED_AT = "browser_adblock_remote_updated_at"
    private const val KEY_ADBLOCK_REMOTE_ATTEMPT_AT = "browser_adblock_remote_attempt_at"

    fun adblockListUpdatedAt(): Long = prefs.getLong(KEY_ADBLOCK_REMOTE_UPDATED_AT, 0L)
    fun setAdblockListUpdatedAt(value: Long) {
        prefs.edit().putLong(KEY_ADBLOCK_REMOTE_UPDATED_AT, value).apply()
    }
    fun adblockListAttemptAt(): Long = prefs.getLong(KEY_ADBLOCK_REMOTE_ATTEMPT_AT, 0L)
    fun setAdblockListAttemptAt(value: Long) {
        prefs.edit().putLong(KEY_ADBLOCK_REMOTE_ATTEMPT_AT, value).apply()
    }

    // Filter lists (see domain/browser/adblock/FilterLists). The on/off choice
    // and the user's own lists are backed up; download state is device-local
    // ("browser_adblock_remote_" prefix is excluded from backups).
    private const val KEY_ADBLOCK_LIST_ON = "browser_adblock_list_on_"
    private const val KEY_ADBLOCK_CUSTOM_LISTS = "browser_adblock_custom_lists"
    private const val KEY_ADBLOCK_LIST_UPDATED = "browser_adblock_remote_list_updated_"
    private const val KEY_ADBLOCK_LIST_COUNT = "browser_adblock_remote_list_count_"
    private const val KEY_ADBLOCK_LIST_ETAG = "browser_adblock_remote_list_etag_"
    private const val KEY_ADBLOCK_LIST_ERROR = "browser_adblock_remote_list_error_"
    private const val KEY_ADBLOCK_UPDATE_DAYS = "browser_adblock_update_days"
    private const val KEY_ADBLOCK_WIFI_ONLY = "browser_adblock_wifi_only"
    private const val KEY_ADBLOCK_COSMETIC = "browser_adblock_cosmetic"
    private const val KEY_ADBLOCK_SCRIPTLETS = "browser_adblock_scriptlets"

    fun adblockListEnabled(id: String, default: Boolean): Boolean =
        prefs.getBoolean(KEY_ADBLOCK_LIST_ON + id, default)

    fun setAdblockListEnabled(id: String, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ADBLOCK_LIST_ON + id, enabled).apply()
    }

    /** User-added lists, each stored as "id<TAB>title<TAB>url". */
    fun adblockCustomLists(): Set<String> =
        HashSet(prefs.getStringSet(KEY_ADBLOCK_CUSTOM_LISTS, emptySet()).orEmpty())

    fun setAdblockCustomLists(value: Set<String>) {
        prefs.edit().putStringSet(KEY_ADBLOCK_CUSTOM_LISTS, HashSet(value)).apply()
    }

    fun adblockListUpdatedAt(id: String): Long = prefs.getLong(KEY_ADBLOCK_LIST_UPDATED + id, 0L)
    fun adblockListRuleCount(id: String): Int = prefs.getInt(KEY_ADBLOCK_LIST_COUNT + id, 0)
    fun adblockListEtag(id: String): String? = prefs.getString(KEY_ADBLOCK_LIST_ETAG + id, null)
    fun adblockListError(id: String): String? = prefs.getString(KEY_ADBLOCK_LIST_ERROR + id, null)

    fun setAdblockListDownloaded(id: String, updatedAt: Long, etag: String?) {
        prefs.edit()
            .putLong(KEY_ADBLOCK_LIST_UPDATED + id, updatedAt)
            .putString(KEY_ADBLOCK_LIST_ETAG + id, etag)
            .remove(KEY_ADBLOCK_LIST_ERROR + id)
            .apply()
    }

    fun setAdblockListRuleCount(id: String, count: Int) {
        prefs.edit().putInt(KEY_ADBLOCK_LIST_COUNT + id, count).apply()
    }

    fun setAdblockListError(id: String, message: String?) {
        prefs.edit().apply {
            if (message == null) remove(KEY_ADBLOCK_LIST_ERROR + id) else putString(KEY_ADBLOCK_LIST_ERROR + id, message)
        }.apply()
    }

    fun clearAdblockListState(id: String) {
        prefs.edit()
            .remove(KEY_ADBLOCK_LIST_ON + id)
            .remove(KEY_ADBLOCK_LIST_UPDATED + id)
            .remove(KEY_ADBLOCK_LIST_COUNT + id)
            .remove(KEY_ADBLOCK_LIST_ETAG + id)
            .remove(KEY_ADBLOCK_LIST_ERROR + id)
            .apply()
    }

    /** Days between automatic list updates; 0 = manual only. */
    fun adblockUpdateDays(): Int = prefs.getInt(KEY_ADBLOCK_UPDATE_DAYS, 3)
    fun setAdblockUpdateDays(days: Int) {
        prefs.edit().putInt(KEY_ADBLOCK_UPDATE_DAYS, days).apply()
    }

    /** Hide ad / annoyance elements on pages (cosmetic filters from the lists). */
    fun adblockCosmetic(): Boolean = prefs.getBoolean(KEY_ADBLOCK_COSMETIC, true)
    fun setAdblockCosmetic(value: Boolean) {
        prefs.edit().putBoolean(KEY_ADBLOCK_COSMETIC, value).apply()
    }

    /** Run list-supplied scriptlets (anti-adblock / paywall / popup defusers) in pages. */
    fun adblockScriptlets(): Boolean = prefs.getBoolean(KEY_ADBLOCK_SCRIPTLETS, true)
    fun setAdblockScriptlets(value: Boolean) {
        prefs.edit().putBoolean(KEY_ADBLOCK_SCRIPTLETS, value).apply()
    }

    fun adblockUpdateWifiOnly(): Boolean = prefs.getBoolean(KEY_ADBLOCK_WIFI_ONLY, true)
    fun setAdblockUpdateWifiOnly(value: Boolean) {
        prefs.edit().putBoolean(KEY_ADBLOCK_WIFI_ONLY, value).apply()
    }

    // Per-site allowlist -- sites where blocking is off
    // regardless of the global switch, toggled from the Browser's overflow
    // menu and manageable (view/remove) from the Settings screen. Keyed by
    // registrable-ish host with any "www." prefix stripped, so
    // "example.com" and "www.example.com" share one entry the way a user
    // would expect "this site" to mean.
    private const val KEY_ADBLOCK_SITE_ALLOWLIST = "browser_adblock_site_allowlist"

    private fun normalizeSiteHost(host: String): String =
        host.lowercase().removePrefix("www.")

    /** Sites currently allowlisted (shields down), for display in Settings. */
    fun adblockAllowlistedSites(): Set<String> =
        HashSet(prefs.getStringSet(KEY_ADBLOCK_SITE_ALLOWLIST, emptySet()).orEmpty())

    fun isAdblockAllowlisted(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        return adblockAllowlistedSites().contains(normalizeSiteHost(host))
    }

    fun setAdblockAllowlisted(host: String, allowed: Boolean) {
        val normalized = normalizeSiteHost(host)
        // getStringSet's returned Set must be treated as immutable (Android
        // docs warn against mutating it in place and expecting persistence
        // to notice) -- copy into a fresh HashSet before changing it.
        val updated = HashSet(adblockAllowlistedSites())
        if (allowed) updated.add(normalized) else updated.remove(normalized)
        prefs.edit().putStringSet(KEY_ADBLOCK_SITE_ALLOWLIST, updated).apply()
    }

    // Per-site opt-in: with the global ad blocker OFF, a site's Shields switch can still turn blocking on
    // for that site only (Settings stays off). With the global switch ON this list is not consulted.
    private const val KEY_ADBLOCK_SITE_FORCED = "browser_adblock_site_forced"

    fun adblockForcedSites(): Set<String> =
        HashSet(prefs.getStringSet(KEY_ADBLOCK_SITE_FORCED, emptySet()).orEmpty())

    fun isAdblockForced(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        return adblockForcedSites().contains(normalizeSiteHost(host))
    }

    fun setAdblockForced(host: String, forced: Boolean) {
        val normalized = normalizeSiteHost(host)
        val updated = HashSet(adblockForcedSites())
        if (forced) updated.add(normalized) else updated.remove(normalized)
        prefs.edit().putStringSet(KEY_ADBLOCK_SITE_FORCED, updated).apply()
    }

    /** The filter engine has to be loaded: blocking is on everywhere, or on for at least one site. */
    fun adblockEngineWanted(): Boolean = adblockEnabled() || adblockForcedSites().isNotEmpty()

    /** Whether blocking applies to a page on [host]: the global switch minus allowlisted sites, or a per-site opt-in while the global switch is off. */
    fun adblockActiveFor(host: String?): Boolean =
        if (adblockEnabled()) !isAdblockAllowlisted(host) else isAdblockForced(host)

    // Sites where the "videos found" detection is switched off (same host shape as the allowlist).
    private const val KEY_SNIFF_IGNORED_HOSTS = "sniff_ignored_hosts"

    fun sniffIgnoredSites(): Set<String> =
        HashSet(prefs.getStringSet(KEY_SNIFF_IGNORED_HOSTS, emptySet()).orEmpty())

    fun isSniffIgnored(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        return sniffIgnoredSites().contains(normalizeSiteHost(host))
    }

    fun setSniffIgnored(host: String, ignored: Boolean) {
        val normalized = normalizeSiteHost(host)
        val updated = HashSet(sniffIgnoredSites())
        if (ignored) updated.add(normalized) else updated.remove(normalized)
        prefs.edit().putStringSet(KEY_SNIFF_IGNORED_HOSTS, updated).apply()
    }

    fun clearSniffIgnoredSites() {
        prefs.edit().remove(KEY_SNIFF_IGNORED_HOSTS).apply()
    }

    // ── Browser: Background playback ───────────────────────────────────
    // Off by default -- this overrides the page's own Page Visibility API
    // (document.hidden/visibilityState + visibilitychange), which is an
    // opt-in behavior change to how sites see the tab, not a passive
    // toggle like adblock.
    fun backgroundPlaybackEnabled(): Boolean =
        prefs.getBoolean(KEY_BACKGROUND_PLAYBACK_ENABLED, false)
    fun setBackgroundPlaybackEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_BACKGROUND_PLAYBACK_ENABLED, value).apply()
    }

    /** A playing video shrinks into a floating window on leaving the app (see PipController). */
    fun browserPipEnabled(): Boolean = prefs.getBoolean(KEY_BROWSER_PIP_ENABLED, false)
    fun setBrowserPipEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_BROWSER_PIP_ENABLED, value).apply()
    }

    // ── Browser: Bottom navigation bar (Back/Forward/Home/Bookmarks/Downloads) ──
    fun browserBottomBarEnabled(): Boolean =
        prefs.getBoolean(KEY_BROWSER_BOTTOM_BAR_ENABLED, false)
    fun setBrowserBottomBarEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_BROWSER_BOTTOM_BAR_ENABLED, value).apply()
    }

    // ── Browser: detected video on the toolbar's Downloads button instead of the floating button ──
    fun browserMediaButtonInToolbar(): Boolean =
        prefs.getBoolean(KEY_BROWSER_MEDIA_BUTTON_IN_TOOLBAR, false)
    fun setBrowserMediaButtonInToolbar(value: Boolean) {
        prefs.edit().putBoolean(KEY_BROWSER_MEDIA_BUTTON_IN_TOOLBAR, value).apply()
    }

    // ── Browser: sites where the bottom nav bar hides itself after a few seconds ──
    // Full-screen-ish video/social sites (YouTube, Instagram...) where the bar just
    // steals screen space. The bar comes back on scroll-up / Back / a new page and
    // hides again after the delay. Stored as one comma-separated string; an empty
    // list turns the feature off. Entries are bare hosts, subdomains match too.
    val DEFAULT_BOTTOM_BAR_AUTOHIDE_SITES = listOf("youtube.com", "instagram.com", "moctale.in")

    fun browserBottomBarAutoHideSites(): List<String> {
        val raw = prefs.getString(KEY_BROWSER_BOTTOM_BAR_AUTOHIDE_SITES, null)
            ?: return DEFAULT_BOTTOM_BAR_AUTOHIDE_SITES
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }
    fun setBrowserBottomBarAutoHideSites(sites: List<String>) {
        prefs.edit().putString(KEY_BROWSER_BOTTOM_BAR_AUTOHIDE_SITES, sites.joinToString(",")).apply()
    }

    // ── Browser: Back/Forward buttons in the address-bar toolbar ──
    // Default OFF: the toolbar stays compact (address pill + tabs +
    // overflow); back still works via system back + bottom bar when enabled.
    fun browserNavButtonsEnabled(): Boolean =
        prefs.getBoolean(KEY_BROWSER_NAV_BUTTONS_ENABLED, false)
    fun setBrowserNavButtonsEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_BROWSER_NAV_BUTTONS_ENABLED, value).apply()
    }

    // ── Browser: Home history block (Recently visited / Most visited / Recent downloads) ──
    const val HOME_MASTER = "master"
    const val HOME_RECENT = "recent"
    const val HOME_MOST = "most"
    const val HOME_DOWNLOADS = "downloads"
    fun homeSection(name: String): Boolean = prefs.getBoolean("browser_home_section_$name", true)
    fun setHomeSection(name: String, value: Boolean) {
        prefs.edit().putBoolean("browser_home_section_$name", value).apply()
    }

    // ── Browser: "Copy debug log" menu entry, hidden until unlocked (5 taps on the Browser settings header) ──
    fun browserDebugLogEnabled(): Boolean =
        prefs.getBoolean("browser_debug_log_enabled", false)
    fun setBrowserDebugLogEnabled(value: Boolean) {
        prefs.edit().putBoolean("browser_debug_log_enabled", value).apply()
    }

    // ── Verbose app log: the card below GitHub & Sync is hidden until unlocked (7 taps on the Profile title) ──
    fun verboseLogUnlocked(): Boolean =
        prefs.getBoolean("verbose_log_unlocked", false)
    fun setVerboseLogUnlocked(value: Boolean) {
        prefs.edit().putBoolean("verbose_log_unlocked", value).apply()
    }
    fun verboseLogEnabled(): Boolean =
        prefs.getBoolean("verbose_log_enabled", false)
    fun setVerboseLogEnabled(value: Boolean) {
        prefs.edit().putBoolean("verbose_log_enabled", value).apply()
    }

    // ── Browser: Force dark mode for web pages (default OFF) ──
    fun browserForceDark(): Boolean =
        prefs.getBoolean(KEY_BROWSER_FORCE_DARK, false)
    fun setBrowserForceDark(value: Boolean) {
        prefs.edit().putBoolean(KEY_BROWSER_FORCE_DARK, value).apply()
    }

    // ── Browser: Bottom address bar ─────────────────────────────────────────
    fun browserToolbarBottom(): Boolean =
        prefs.getBoolean(KEY_BROWSER_TOOLBAR_BOTTOM, false)
    fun setBrowserToolbarBottom(value: Boolean) {
        prefs.edit().putBoolean(KEY_BROWSER_TOOLBAR_BOTTOM, value).apply()
    }

    // ── Profile (name shown at the top of Settings; photo lives in filesDir, see Profile) ──
    fun profileName(): String = prefs.getString("profile_name", "").orEmpty()
    fun setProfileName(value: String) {
        prefs.edit().putString("profile_name", value).apply()
    }

    // ── Browser: Tab switcher layout mode ──────────────────────────────
    fun isTabsGridMode(): Boolean = prefs.getBoolean(KEY_TABS_GRID_MODE, true)
    fun setTabsGridMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TABS_GRID_MODE, enabled).apply()
    }

    // ── About: Update checks ───────────────────────────────────────────
    // Whether the app silently checks GitHub for a newer version shortly
    // after MainActivity starts (result shown in the UpdateSheet). Default OFF;
    // users who already chose a value keep it.
    // Shortcuts re-pointed by a detected redirect (id -> time). 
    private const val KEY_SHORTCUT_REDIRECTED_PREFIX = "shortcut_redirected_"

    fun markShortcutRedirected(id: String) {
        prefs.edit().putLong(KEY_SHORTCUT_REDIRECTED_PREFIX + id, System.currentTimeMillis()).apply()
    }

    fun shortcutRedirectedRecently(id: String, windowMs: Long): Boolean {
        val at = prefs.getLong(KEY_SHORTCUT_REDIRECTED_PREFIX + id, 0L)
        return at > 0L && System.currentTimeMillis() - at < windowMs
    }

    fun autoCheckForUpdatesEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, false)
    fun setAutoCheckForUpdatesEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATES, value).apply()
    }

    /** Which feed the updater checks -- [STABLE] hits `/releases/latest`
     *  (GitHub's latest-non-prerelease pointer, built by release.yml's
     *  `vX.Y.Z` tags); [PREVIEW] reads the newest successful
     *  preview.yml workflow run (APKs hosted on GitHub Pages, compared by run
     *  number against BuildConfig.PREVIEW_RUN), falling back to the newest hand-cut
     *  `prerelease: true` release. Switching to Preview is an explicit
     *  opt-in to pre-release builds, not "whichever is newest". */
    enum class UpdateChannel { STABLE, PREVIEW }

    fun updateChannel(): UpdateChannel =
        if (prefs.getString(KEY_UPDATE_CHANNEL, null) == UpdateChannel.PREVIEW.name) {
            UpdateChannel.PREVIEW
        } else {
            UpdateChannel.STABLE
        }

    fun setUpdateChannel(value: UpdateChannel) {
        prefs.edit().putString(KEY_UPDATE_CHANNEL, value.name).apply()
    }

    // ── Browser: Search Engine ─────────────────────────────────────────
    enum class SearchEngine(
        val id: String,
        val displayName: String,
        val queryUrlTemplate: String,
        val domain: String,
    ) {
        GOOGLE("google", "Google", "https://www.google.com/search?q=%s", "google.com"),
        DUCKDUCKGO("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q=%s", "duckduckgo.com"),
        BING("bing", "Bing", "https://www.bing.com/search?q=%s", "bing.com"),
        BRAVE("brave", "Brave", "https://search.brave.com/search?q=%s", "search.brave.com"),
        YAHOO("yahoo", "Yahoo", "https://search.yahoo.com/search?p=%s", "search.yahoo.com"),
        ECOSIA("ecosia", "Ecosia", "https://www.ecosia.org/search?q=%s", "ecosia.org"),
        CUSTOM("custom", "Custom", "", "Custom URL");

        companion object {
            fun fromId(id: String?): SearchEngine =
                entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: GOOGLE
        }
    }

    private const val KEY_SEARCH_ENGINE = "browser_search_engine"
    private const val KEY_CUSTOM_SEARCH_URL = "browser_custom_search_url"
    private const val KEY_CUSTOM_SEARCH_NAME = "browser_custom_search_name"

    fun searchEngine(): SearchEngine =
        SearchEngine.fromId(prefs.getString(KEY_SEARCH_ENGINE, SearchEngine.GOOGLE.id))

    fun setSearchEngine(engine: SearchEngine) {
        prefs.edit().putString(KEY_SEARCH_ENGINE, engine.id).apply()
    }

    fun customSearchUrl(): String = prefs.getString(KEY_CUSTOM_SEARCH_URL, "").orEmpty()

    fun setCustomSearchUrl(url: String) {
        prefs.edit().putString(KEY_CUSTOM_SEARCH_URL, url.trim()).apply()
    }

    fun customSearchName(): String = prefs.getString(KEY_CUSTOM_SEARCH_NAME, "").orEmpty()

    fun setCustomSearchName(name: String) {
        prefs.edit().putString(KEY_CUSTOM_SEARCH_NAME, name.trim()).apply()
    }

    /**
     * Builds a full search URL for the given query using the configured search engine.
     * Supports %s or {q} placeholders in custom search URLs, with fallback to Google.
     */
    fun buildSearchUrl(query: String): String {
        val encoded = android.net.Uri.encode(query.trim())
        val engine = searchEngine()
        if (engine == SearchEngine.CUSTOM) {
            val customUrl = customSearchUrl().trim()
            if (customUrl.isNotBlank()) {
                return when {
                    customUrl.contains("%s") -> customUrl.replace("%s", encoded)
                    customUrl.contains("{q}") -> customUrl.replace("{q}", encoded)
                    customUrl.endsWith("=") || customUrl.endsWith("/") || customUrl.endsWith("?") -> "$customUrl$encoded"
                    customUrl.contains("?") -> "$customUrl&$encoded"
                    else -> "$customUrl?q=$encoded"
                }
            }
        }
        val template = engine.queryUrlTemplate.ifBlank { SearchEngine.GOOGLE.queryUrlTemplate }
        return template.replace("%s", encoded)
    }

    // ── Browser: Home Page ──────────────────────────────────────────────
    // What the toolbar's Home button opens. SPEED_DIAL (default) reuses the
    // existing goHome() behavior (reset tab + show the bookmarks/shortcuts
    // grid) -- every other entry is a plain URL loaded like a typed address.
    // Deliberately does NOT affect New Tab or app cold-start, only the Home
    // button, so those keep landing on the Speed Dial regardless of this
    // setting.
    enum class HomePage(
        val id: String,
        val displayName: String,
        val url: String,
        val domain: String,
    ) {
        SPEED_DIAL("speed_dial", "Speed Dial", "", "Bookmarks & shortcuts"),
        GOOGLE("google", "Google", "https://www.google.com", "google.com"),
        DUCKDUCKGO("duckduckgo", "DuckDuckGo", "https://duckduckgo.com", "duckduckgo.com"),
        BRAVE("brave", "Brave Search", "https://search.brave.com", "search.brave.com"),
        BING("bing", "Bing", "https://www.bing.com", "bing.com"),
        YAHOO("yahoo", "Yahoo", "https://www.yahoo.com", "yahoo.com"),
        CUSTOM("custom", "Custom", "", "Custom URL");

        companion object {
            fun fromId(id: String?): HomePage =
                entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: SPEED_DIAL
        }
    }

    private const val KEY_HOME_PAGE = "browser_home_page"
    private const val KEY_CUSTOM_HOME_URL = "browser_custom_home_url"
    private const val KEY_CUSTOM_HOME_NAME = "browser_custom_home_name"

    fun homePage(): HomePage =
        HomePage.fromId(prefs.getString(KEY_HOME_PAGE, HomePage.SPEED_DIAL.id))

    fun setHomePage(page: HomePage) {
        prefs.edit().putString(KEY_HOME_PAGE, page.id).apply()
    }

    fun customHomeUrl(): String = prefs.getString(KEY_CUSTOM_HOME_URL, "").orEmpty()

    fun setCustomHomeUrl(url: String) {
        prefs.edit().putString(KEY_CUSTOM_HOME_URL, url.trim()).apply()
    }

    fun customHomeName(): String = prefs.getString(KEY_CUSTOM_HOME_NAME, "").orEmpty()

    fun setCustomHomeName(name: String) {
        prefs.edit().putString(KEY_CUSTOM_HOME_NAME, name.trim()).apply()
    }

    /** URL the Home button should load, or null when it should show the
     *  Speed Dial instead (SPEED_DIAL, or CUSTOM with a blank URL). */
    fun homePageUrl(): String? {
        val page = homePage()
        return when (page) {
            HomePage.SPEED_DIAL -> null
            HomePage.CUSTOM -> customHomeUrl().trim().ifBlank { null }
            else -> page.url
        }
    }

    // ── Downloads: "Sort & view" sheet (stored as plain strings; the enums live in ui/downloads) ──
    private const val KEY_DL_SORT_BY = "downloads_view_sort_by"
    private const val KEY_DL_SORT_ASC = "downloads_view_sort_asc"
    private const val KEY_DL_GROUP_BY = "downloads_view_group_by"
    private const val KEY_DL_COMPACT = "downloads_view_compact"
    private const val KEY_DL_FIELDS = "downloads_view_fields"
    private const val KEY_DL_HIDDEN_TABS = "downloads_view_hidden_tabs"

    fun downloadsSortBy(): String = prefs.getString(KEY_DL_SORT_BY, "DATE").orEmpty()
    fun downloadsSortAscending(): Boolean = prefs.getBoolean(KEY_DL_SORT_ASC, false)
    fun downloadsGroupBy(): String = prefs.getString(KEY_DL_GROUP_BY, "NONE").orEmpty()
    fun downloadsCompact(): Boolean = prefs.getBoolean(KEY_DL_COMPACT, false)
    /** Comma-separated visible field names, or null when never customised (= all visible). */
    fun downloadsFields(): String? = prefs.getString(KEY_DL_FIELDS, null)

    /** Comma-separated names of the filter tabs the user hid (ALL, Video, ...). Active can't be hidden. */
    fun downloadsHiddenTabs(): String = prefs.getString(KEY_DL_HIDDEN_TABS, "").orEmpty()

    fun setDownloadsView(sortBy: String, ascending: Boolean, groupBy: String, compact: Boolean, fields: String, hiddenTabs: String) {
        prefs.edit()
            .putString(KEY_DL_SORT_BY, sortBy)
            .putBoolean(KEY_DL_SORT_ASC, ascending)
            .putString(KEY_DL_GROUP_BY, groupBy)
            .putBoolean(KEY_DL_COMPACT, compact)
            .putString(KEY_DL_FIELDS, fields)
            .putString(KEY_DL_HIDDEN_TABS, hiddenTabs)
            .apply()
    }

    // ── Browser: Private DNS (DNS-over-HTTPS for in-app browsing only) ────
    enum class DnsMode { ADGUARD, GOOGLE, CLOUDFLARE, CLOUDFLARE_ADBLOCK, OFF, CUSTOM }

    private const val KEY_DNS_MODE = "browser_dns_mode"
    private const val KEY_DNS_CUSTOM_URL = "browser_dns_custom_url"

    // Defaults to OFF (system DNS) -- previously defaulted to ADGUARD, which
    // silently routed every in-app browsing request through a third-party DoH
    // resolver on first launch with no explicit opt-in from the user.
    fun dnsMode(): DnsMode =
        when (prefs.getString(KEY_DNS_MODE, DnsMode.OFF.name)) {
            DnsMode.ADGUARD.name -> DnsMode.ADGUARD
            DnsMode.GOOGLE.name -> DnsMode.GOOGLE
            DnsMode.CLOUDFLARE.name -> DnsMode.CLOUDFLARE
            DnsMode.CLOUDFLARE_ADBLOCK.name -> DnsMode.CLOUDFLARE_ADBLOCK
            DnsMode.CUSTOM.name -> DnsMode.CUSTOM
            else -> DnsMode.OFF
        }

    fun setDnsMode(value: DnsMode) {
        prefs.edit().putString(KEY_DNS_MODE, value.name).apply()
    }

    /** The DoH endpoint URL when dnsMode() == CUSTOM. Blank if never set. */
    fun dnsCustomUrl(): String = prefs.getString(KEY_DNS_CUSTOM_URL, "").orEmpty()
    fun setDnsCustomUrl(value: String) {
        prefs.edit().putString(KEY_DNS_CUSTOM_URL, value.trim()).apply()
    }

    // ── YouTube downloader (yt-dlp) install/update state (Full build only) ─
    private const val KEY_YTDLP_INSTALLED = "ytdlp_installed"
    private const val KEY_YTDLP_LAST_UPDATE_MS = "ytdlp_last_update_ms"
    private const val KEY_YTDLP_NIGHTLY = "ytdlp_use_nightly"
    private const val KEY_YTDLP_VERSION = "ytdlp_version"

    fun ytDlpInstalled(): Boolean = prefs.getBoolean(KEY_YTDLP_INSTALLED, false)
    fun setYtDlpInstalled(value: Boolean) {
        prefs.edit().putBoolean(KEY_YTDLP_INSTALLED, value).apply()
    }

    /** Last time yt-dlp's self-update ran (successfully or not) -- used to throttle to roughly once a day. 0 = never. */
    fun ytDlpLastUpdateMs(): Long = prefs.getLong(KEY_YTDLP_LAST_UPDATE_MS, 0L)
    fun setYtDlpLastUpdateMs(value: Long) {
        prefs.edit().putLong(KEY_YTDLP_LAST_UPDATE_MS, value).apply()
    }

    /**
     * The installed yt-dlp release's own version string (yt-dlp uses CalVer,
     * e.g. "2026.09.26" -- so this string doubles as its build date), as
     * last reported by YoutubeDL.versionName(). Blank if never successfully
     * read (install/update always failed, or ran offline). Shown next to
     * the Stable/Nightly channel label in Settings so it's visible how
     * fresh the installed engine actually is, not just which channel it's on.
     */
    fun ytDlpVersion(): String = prefs.getString(KEY_YTDLP_VERSION, "").orEmpty()
    fun setYtDlpVersion(value: String) {
        prefs.edit().putString(KEY_YTDLP_VERSION, value).apply()
    }

    /**
     * Which yt-dlp release channel Settings' "Use Nightly Build" toggled to
     * (default false = stable). Persisted so ensureReady()'s daily
     * background self-update check keeps updating on whichever channel the
     * user last picked, instead of silently drifting back to stable/nightly
     * on the next process start.
     */
    fun ytDlpUseNightly(): Boolean = prefs.getBoolean(KEY_YTDLP_NIGHTLY, false)
    fun setYtDlpUseNightly(value: Boolean) {
        prefs.edit().putBoolean(KEY_YTDLP_NIGHTLY, value).apply()
    }

    // ── YouTube default quality ─────────────────────────────────────────
    // Blank (the default) means "Ask always" -- resolveYoutube shows the
    // quality picker dialog on every download. Any other value is the
    // exact label of a YtDlpManager.standardQualityOptions() entry (e.g.
    // "1080p", "Audio only (MP3)"), matched back to its QualityOption by
    // label at resolve time, skipping the dialog.
    private const val KEY_YTDLP_DEFAULT_QUALITY = "ytdlp_default_quality_label"

    // "Remember last" mode stores this sentinel in the same key. Callers that
    // *skip* the picker for a fixed default read ytDlpDefaultQualityLabel(),
    // which reports blank (= show the picker) in this mode, so none of them
    // needed to learn about the sentinel; the picker itself pre-selects via
    // ytDlpPickerPreselectLabel().
    private const val REMEMBER_LAST_SENTINEL = "@remember_last"
    private const val KEY_YTDLP_LAST_QUALITY = "ytdlp_last_quality_label"

    /** Raw stored value: blank = ask always, [REMEMBER_LAST_SENTINEL] = remember last, else a fixed label. */
    private fun ytDlpDefaultQualityRaw(): String = prefs.getString(KEY_YTDLP_DEFAULT_QUALITY, "").orEmpty()

    /** Fixed default label, or blank for "Ask always" and "Remember last" (both show the picker). */
    fun ytDlpDefaultQualityLabel(): String = ytDlpDefaultQualityRaw().takeUnless { it == REMEMBER_LAST_SENTINEL }.orEmpty()
    fun setYtDlpDefaultQualityLabel(label: String) {
        prefs.edit().putString(KEY_YTDLP_DEFAULT_QUALITY, label).apply()
    }

    fun ytDlpRememberLast(): Boolean = ytDlpDefaultQualityRaw() == REMEMBER_LAST_SENTINEL
    fun setYtDlpRememberLast() {
        prefs.edit().putString(KEY_YTDLP_DEFAULT_QUALITY, REMEMBER_LAST_SENTINEL).apply()
    }

    /** Label the quality picker should start on: last used in "Remember last" mode, else the fixed default (may be blank). */
    fun ytDlpPickerPreselectLabel(): String =
        if (ytDlpRememberLast()) prefs.getString(KEY_YTDLP_LAST_QUALITY, "").orEmpty()
        else ytDlpDefaultQualityLabel()

    /** Called when a download starts from the picker; no-op unless "Remember last" is on. [label] is a
     *  standard height label (e.g. "1080p") or "Audio". */
    fun noteYtDlpQualityUsed(label: String) {
        if (label.isBlank() || !ytDlpRememberLast()) return
        prefs.edit().putString(KEY_YTDLP_LAST_QUALITY, label).apply()
    }

    // ── YouTube download preset (video container/codec/fps + audio format) ─
    // Independent of the height ladder in YtDlpManager.standardQualityOptions
    // -- these narrow *which* stream at that height gets picked. Left at
    // yt-dlp's own default (whichever's highest bitrate) today, quick picks
    // tend to land on plain 30fps MP4/AVC; setting these lets that ladder
    // prefer e.g. 60fps WebM/VP9 instead. ANY/MP3 are the pre-preset
    // defaults, functionally identical to today's unconstrained behavior.
    enum class ContainerPreset(val ytDlpExt: String?) { ANY(null), MP4("mp4"), WEBM("webm") }
    enum class CodecPreset(val vcodecPrefix: String?) { ANY(null), AVC("avc1"), VP9("vp09"), AV1("av01") }
    enum class FpsPreset(val maxFps: Int?) { ANY(null), FPS30(30), FPS60(60) }
    enum class AudioFormatPreset(val ytDlpFormat: String?) { MP3("mp3"), M4A("m4a"), OPUS("opus"), ORIGINAL(null) }

    private const val KEY_PRESET_CONTAINER = "ytdlp_preset_container"
    private const val KEY_PRESET_CODEC = "ytdlp_preset_codec"
    private const val KEY_PRESET_FPS = "ytdlp_preset_fps"
    private const val KEY_PRESET_AUDIO_FORMAT = "ytdlp_preset_audio_format"

    fun presetContainer(): ContainerPreset =
        when (prefs.getString(KEY_PRESET_CONTAINER, ContainerPreset.ANY.name)) {
            ContainerPreset.MP4.name -> ContainerPreset.MP4
            ContainerPreset.WEBM.name -> ContainerPreset.WEBM
            else -> ContainerPreset.ANY
        }
    fun setPresetContainer(value: ContainerPreset) {
        prefs.edit().putString(KEY_PRESET_CONTAINER, value.name).apply()
    }

    fun presetCodec(): CodecPreset =
        when (prefs.getString(KEY_PRESET_CODEC, CodecPreset.ANY.name)) {
            CodecPreset.AVC.name -> CodecPreset.AVC
            CodecPreset.VP9.name -> CodecPreset.VP9
            CodecPreset.AV1.name -> CodecPreset.AV1
            else -> CodecPreset.ANY
        }
    fun setPresetCodec(value: CodecPreset) {
        prefs.edit().putString(KEY_PRESET_CODEC, value.name).apply()
    }

    fun presetFps(): FpsPreset =
        when (prefs.getString(KEY_PRESET_FPS, FpsPreset.ANY.name)) {
            FpsPreset.FPS30.name -> FpsPreset.FPS30
            FpsPreset.FPS60.name -> FpsPreset.FPS60
            else -> FpsPreset.ANY
        }
    fun setPresetFps(value: FpsPreset) {
        prefs.edit().putString(KEY_PRESET_FPS, value.name).apply()
    }

    fun presetAudioFormat(): AudioFormatPreset =
        when (prefs.getString(KEY_PRESET_AUDIO_FORMAT, AudioFormatPreset.MP3.name)) {
            AudioFormatPreset.M4A.name -> AudioFormatPreset.M4A
            AudioFormatPreset.OPUS.name -> AudioFormatPreset.OPUS
            AudioFormatPreset.ORIGINAL.name -> AudioFormatPreset.ORIGINAL
            else -> AudioFormatPreset.MP3
        }
    fun setPresetAudioFormat(value: AudioFormatPreset) {
        prefs.edit().putString(KEY_PRESET_AUDIO_FORMAT, value.name).apply()
    }

    // ── SponsorBlock + Subtitles defaults (YouTube downloads) ──────────────
    // Only *defaults*: the Add Download dialog prefills its two header chips
    // from these and the user can flip either per download. Off by default so
    // existing behavior (no SponsorBlock, no subtitle muxing) is unchanged.
    private const val KEY_SB_DEFAULT_ON = "yt_sponsorblock_default_on"
    private const val KEY_SB_MODE = "yt_sponsorblock_mode"
    private const val KEY_SB_CATEGORIES = "yt_sponsorblock_categories"
    private const val KEY_SUBS_DEFAULT_ON = "yt_subtitles_default_on"
    private const val KEY_SUBS_AUTO = "yt_subtitles_auto_captions"
    private const val KEY_SUBS_LANGS = "yt_subtitles_languages"
    private const val KEY_YT_FAST = "yt_fast_client"
    private const val KEY_YT_SKIP_TLS = "yt_skip_tls_verify"
    private const val KEY_YT_EMBED_THUMB = "yt_embed_thumbnail"
    private const val KEY_YT_EMBED_META = "yt_embed_metadata"
    private const val KEY_YT_EMBED_CHAPTERS = "yt_embed_chapters"
    private const val KEY_MOVE_SB_SUBS_ADV = "yt_move_sb_subs_to_advanced"

    fun sponsorBlockDefaultOn(): Boolean = prefs.getBoolean(KEY_SB_DEFAULT_ON, false)
    fun setSponsorBlockDefaultOn(value: Boolean) {
        prefs.edit().putBoolean(KEY_SB_DEFAULT_ON, value).apply()
    }

    /** What the dialog's SponsorBlock chip does when on: MARK (chapters only,
     *  the default) or REMOVE (cuts segments out). Never OFF -- "off" is the
     *  chip itself. */
    fun sponsorBlockMode(): com.invictus.xmd.domain.download.YtDlpManager.SponsorBlockMode =
        if (prefs.getString(KEY_SB_MODE, null) == com.invictus.xmd.domain.download.YtDlpManager.SponsorBlockMode.REMOVE.name) {
            com.invictus.xmd.domain.download.YtDlpManager.SponsorBlockMode.REMOVE
        } else {
            com.invictus.xmd.domain.download.YtDlpManager.SponsorBlockMode.MARK
        }
    fun setSponsorBlockMode(value: com.invictus.xmd.domain.download.YtDlpManager.SponsorBlockMode) {
        prefs.edit().putString(KEY_SB_MODE, value.name).apply()
    }

    /** Segment categories to mark/remove. Every category by default; stored
     *  ids that yt-dlp no longer lists are dropped on read, and an empty
     *  result heals back to "all" so the chip never silently does nothing. */
    fun sponsorBlockCategories(): Set<String> {
        val all = com.invictus.xmd.domain.download.YtDlpManager.SPONSORBLOCK_CATEGORIES
        val stored = prefs.getString(KEY_SB_CATEGORIES, null)
            ?.split(",")
            ?.filter { it in all }
            ?.toSet()
            .orEmpty()
        return stored.ifEmpty { all.toSet() }
    }
    fun setSponsorBlockCategories(value: Set<String>) {
        prefs.edit().putString(KEY_SB_CATEGORIES, value.joinToString(",")).apply()
    }

    fun subtitlesDefaultOn(): Boolean = prefs.getBoolean(KEY_SUBS_DEFAULT_ON, false)
    fun setSubtitlesDefaultOn(value: Boolean) {
        prefs.edit().putBoolean(KEY_SUBS_DEFAULT_ON, value).apply()
    }

    /** Also fetch YouTube's auto-generated captions (original language only --
     *  see YtDlpManager.download). Off by default. */
    fun subtitlesAutoCaptions(): Boolean = prefs.getBoolean(KEY_SUBS_AUTO, false)
    fun setSubtitlesAutoCaptions(value: Boolean) {
        prefs.edit().putBoolean(KEY_SUBS_AUTO, value).apply()
    }

    /**
     * Experimental: ask YouTube through a client that needs no (slow, ~40s on a phone) JavaScript
     * challenge solve. Off by default; a failing or empty attempt falls back to the normal client.
     */
    fun ytFastClient(): Boolean = prefs.getBoolean(KEY_YT_FAST, false)
    fun setYtFastClient(value: Boolean) {
        prefs.edit().putBoolean(KEY_YT_FAST, value).apply()
    }

    /**
     * Skip TLS certificate verification for yt-dlp (--no-check-certificates). Off by default:
     * with it on, anyone on the network path can read or alter the traffic. Only for devices
     * whose certificate store is too old to verify YouTube.
     */
    fun ytSkipTlsVerify(): Boolean = prefs.getBoolean(KEY_YT_SKIP_TLS, false)
    fun setYtSkipTlsVerify(value: Boolean) {
        prefs.edit().putBoolean(KEY_YT_SKIP_TLS, value).apply()
    }

    /** What yt-dlp embeds into the finished file. Thumbnail, metadata and chapters all default on. */
    fun ytEmbedThumbnail(): Boolean = prefs.getBoolean(KEY_YT_EMBED_THUMB, true)
    fun setYtEmbedThumbnail(value: Boolean) {
        prefs.edit().putBoolean(KEY_YT_EMBED_THUMB, value).apply()
    }

    fun ytEmbedMetadata(): Boolean = prefs.getBoolean(KEY_YT_EMBED_META, true)
    fun setYtEmbedMetadata(value: Boolean) {
        prefs.edit().putBoolean(KEY_YT_EMBED_META, value).apply()
    }

    fun ytEmbedChapters(): Boolean = prefs.getBoolean(KEY_YT_EMBED_CHAPTERS, true)
    fun setYtEmbedChapters(value: Boolean) {
        prefs.edit().putBoolean(KEY_YT_EMBED_CHAPTERS, value).apply()
    }

    /**
     * Subtitle languages to embed (language codes, e.g. "en", "hi"). Never set -> English plus
     * the phone's language. Asking YouTube for every language ("all") fires dozens of requests
     * and gets HTTP 429, so a short explicit list is the default.
     */
    fun subtitleLanguages(): Set<String> {
        val stored = prefs.getString(KEY_SUBS_LANGS, null)
        if (stored != null) {
            return stored.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
        val device = java.util.Locale.getDefault().language.takeIf { it.isNotBlank() }
        return linkedSetOf("en").also { set -> device?.let { set.add(it) } }
    }
    fun setSubtitleLanguages(value: Set<String>) {
        prefs.edit().putString(KEY_SUBS_LANGS, value.joinToString(",")).apply()
    }

    /** When on, the SponsorBlock + Subtitles toggles leave the Add Download
     *  dialog's main body and live under its Advanced section. Off by default. */
    fun moveSponsorSubsToAdvanced(): Boolean = prefs.getBoolean(KEY_MOVE_SB_SUBS_ADV, false)
    fun setMoveSponsorSubsToAdvanced(value: Boolean) {
        prefs.edit().putBoolean(KEY_MOVE_SB_SUBS_ADV, value).apply()
    }

    // ── Bottom nav: tab order / hidden tabs / default tab ──────────────────
    // Three slots total: two real page tabs (downloads/browser) plus
    // "add" (the center FAB -- not a page, just an action, so it's never a
    // valid default tab). Order and hidden-set are stored as CSV of these
    // ids; unknown/missing ids are healed on read so a future app update
    // that adds/removes a tab id doesn't leave a stale or incomplete list.
    object TabId {
        const val DOWNLOADS = "downloads"
        const val ADD = "add"
        const val BROWSER = "browser"
        val ALL = listOf(DOWNLOADS, ADD, BROWSER)
        val PAGES = listOf(BROWSER, DOWNLOADS)
    }

    private const val KEY_TAB_ORDER = "nav_tab_order"
    private const val KEY_HIDDEN_TABS = "nav_hidden_tabs"
    private const val KEY_DEFAULT_TAB = "nav_default_tab"

    /** Left-to-right order of all three tab slots. Any id missing from a
     *  stored (older/corrupted) list is appended at the end; any unknown
     *  stored id is dropped -- keeps this always a valid permutation of
     *  [TabId.ALL]. */
    fun tabOrder(): List<String> {
        val stored = prefs.getString(KEY_TAB_ORDER, null)
            ?.split(",")
            ?.filter { it.isNotBlank() }
            ?.filter { it in TabId.ALL }
            ?.distinct()
            .orEmpty()
        val pages = (stored.filter { it in TabId.PAGES } + TabId.PAGES).distinct()
        return pages + TabId.ADD
    }

    fun setTabOrder(order: List<String>) {
        val pages = (order.filter { it in TabId.PAGES } + TabId.PAGES).distinct()
        prefs.edit().putString(KEY_TAB_ORDER, (pages + TabId.ADD).joinToString(",")).apply()
    }

    /** Tabs the user has hidden from the bottom nav. At least one entry in
     *  [TabId.PAGES] is always kept visible -- callers should refuse to hide
     *  the last visible page tab rather than relying on this to fix it up,
     *  but as a last-resort guard, a stored set that would hide every page
     *  tab has that constraint dropped on read. */
    fun hiddenTabs(): Set<String> {
        val stored = prefs.getString(KEY_HIDDEN_TABS, "")
            ?.split(",")
            ?.filter { it.isNotBlank() && it in TabId.ALL }
            ?.toSet()
            .orEmpty()
        val wouldHideAllPages = TabId.PAGES.all { it in stored }
        return if (wouldHideAllPages) stored - TabId.PAGES.toSet() else stored
    }

    fun setHiddenTabs(hidden: Set<String>) {
        prefs.edit().putString(KEY_HIDDEN_TABS, hidden.joinToString(",")).apply()
    }

    /** Which page tab the app opens on: always the first visible page tab in [tabOrder] (the one at
     *  the top of the Bottom Tabs list), or [TabId.DOWNLOADS] if nothing is visible at all. There is
     *  no separate choice any more, so reordering or hiding tabs can never leave a stale default. */
    fun defaultTab(): String {
        val hidden = hiddenTabs()
        return tabOrder().firstOrNull { it in TabId.PAGES && it !in hidden } ?: TabId.DOWNLOADS
    }

    fun setDefaultTab(value: String) {
        if (value !in TabId.PAGES) return
        prefs.edit().putString(KEY_DEFAULT_TAB, value).apply()
    }

    // ── Account backup (see domain/account) ─────────────────────────────

    /** Keys that describe this device or app run rather than the user's choices -- never backed up. */
    private val BACKUP_EXCLUDED_KEYS = setOf(
        "onboarding_completed", "default_save_location_path", "profile_name",
        "ytdlp_installed", "ytdlp_last_update_ms", "ytdlp_version",
    )
    private val BACKUP_EXCLUDED_PREFIXES = listOf(
        "data_usage_", "browser_adblock_remote_", "shortcut_redirected_",
    )

    private fun isBackupKey(key: String): Boolean =
        key !in BACKUP_EXCLUDED_KEYS && BACKUP_EXCLUDED_PREFIXES.none { key.startsWith(it) }

    // SharedPreferences holds listeners weakly, so the listener must be kept strongly here.
    private var backupChangeListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** Calls [onChange] whenever a backed-up preference changes (drives the debounced auto-backup). */
    fun setBackupChangeListener(onChange: () -> Unit) {
        backupChangeListener?.let { prefs.unregisterOnSharedPreferenceChangeListener(it) }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && isBackupKey(key)) onChange()
        }
        backupChangeListener = listener
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    /** Every user-facing preference as {key: {t: type, v: value}}. A picked wallpaper file is device-local, so it is skipped. */
    fun exportPrefsForBackup(): org.json.JSONObject {
        val out = org.json.JSONObject()
        for ((key, value) in prefs.all) {
            if (!isBackupKey(key) || value == null) continue
            if (key == KEY_WALLPAPER_URI && (value as? String)?.startsWith("file:") == true) continue
            val entry = org.json.JSONObject()
            when (value) {
                is Boolean -> entry.put("t", "b").put("v", value)
                is Int -> entry.put("t", "i").put("v", value)
                is Long -> entry.put("t", "l").put("v", value)
                is Float -> entry.put("t", "f").put("v", value.toDouble())
                is String -> entry.put("t", "s").put("v", value)
                is Set<*> -> entry.put("t", "set").put("v", org.json.JSONArray(value.filterIsInstance<String>()))
                else -> continue
            }
            out.put(key, entry)
        }
        return out
    }

    /** Applies [json] from [exportPrefsForBackup]; returns how many preferences were written. */
    fun importPrefsFromBackup(json: org.json.JSONObject): Int {
        val editor = prefs.edit()
        var count = 0
        for (key in json.keys()) {
            if (!isBackupKey(key)) continue
            val entry = json.optJSONObject(key) ?: continue
            when (entry.optString("t")) {
                "b" -> editor.putBoolean(key, entry.getBoolean("v"))
                "i" -> editor.putInt(key, entry.getInt("v"))
                "l" -> editor.putLong(key, entry.getLong("v"))
                "f" -> editor.putFloat(key, entry.getDouble("v").toFloat())
                "s" -> {
                    val v = entry.getString("v")
                    if (key == KEY_WALLPAPER_URI && v.startsWith("file:")) continue
                    editor.putString(key, v)
                }
                "set" -> {
                    val arr = entry.getJSONArray("v")
                    editor.putStringSet(key, (0 until arr.length()).mapTo(HashSet()) { arr.getString(it) })
                }
                else -> continue
            }
            count++
        }
        editor.apply()
        // Re-publish the values the UI observes live.
        _themeFlow.value = appTheme()
        _themeModeFlow.value = themeMode()
        _darkModeFlow.value = isDarkMode()
        _amoledModeFlow.value = isAmoledMode()
        _wallpaperFlow.value = wallpaper()
        _showTransferBannerFlow.value = showTransferBanner()
        return count
    }
}
