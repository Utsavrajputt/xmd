@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.invictus.xmd.ui.settings

import com.invictus.xmd.ui.components.XmdTopBar
import androidx.compose.ui.draw.clip
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.invictus.xmd.R
import com.invictus.xmd.ui.theme.rememberThemeTransitionState
import com.invictus.xmd.ui.components.AppChoiceDialog
import kotlinx.coroutines.flow.first
import com.invictus.xmd.ui.icons.Icon
import com.invictus.xmd.ui.icons.Icons
import com.invictus.xmd.ui.theme.LocalThemeTransitionState
import com.invictus.xmd.ui.theme.XmdTheme
import com.invictus.xmd.ui.theme.resolveCurrentXmdColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.invictus.xmd.Xmd
import com.invictus.xmd.domain.download.YtDlpManager
import com.invictus.xmd.network.NetworkMonitor
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.repository.ShortcutRepository
import com.invictus.xmd.service.DownloadService
import com.invictus.xmd.ui.ChallengeActivity
import com.invictus.xmd.ui.MainActivity
import com.invictus.xmd.ui.downloads.AddDownloadDialog
import com.invictus.xmd.ui.downloads.AddTorrentDialog
import com.invictus.xmd.utils.storage.StorageUtils

/**
 * Dedicated Settings screen -- replaces the old single-dialog Settings UI.
 * Fully Compose now: a self-drawn header (back button + title) plus a
 * navigation-compose [NavHost], one route per category -- replaces the old
 * manual-FragmentManager + addToBackStack push/pop that every other screen
 * in this codebase still uses (Settings is the first screen to move to
 * real Jetpack Navigation; Home/Downloads/Browser/History stay on the
 * manual pattern, untouched by this phase).
 *
 * Each `*Screen.kt` composable (SettingsRootScreen, SettingsAppearanceScreen,
 * etc.) is unchanged from the Fragment-hosted era -- they were already pure
 * state-in/callback-out composables with no Fragment/Activity API calls, so
 * they drop into route bodies as-is. Only their old ComposeView-hosting
 * Fragment wrappers (SettingsRootFragment, SettingsAppearanceFragment, ...)
 * are retired by this phase, along with activity_settings.xml.
 */
class SettingsActivity : ComponentActivity() {

    private lateinit var navController: NavHostController
    private var importCandidates: List<File>? by mutableStateOf(null)
    private var batteryOptimizationDisabled by mutableStateOf(true)

    // Must be registered before onStart -- declared as a property so it's
    // set up during Activity construction, same requirement as any other
    // registerForActivityResult() call.
    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) writeAndShareExport(uri)
    }

    private var appliedEdgeToEdgeDarkMode: Boolean? = null

    private var appliedEdgeToEdgeAmoled: Boolean? = null

    private fun applyEdgeToEdge(isDarkMode: Boolean) {
        val amoledNow = com.invictus.xmd.preferences.Settings.isAmoledMode()
        if (appliedEdgeToEdgeDarkMode == isDarkMode && appliedEdgeToEdgeAmoled == amoledNow) return

        val synchronizedBarStyle = SystemBarStyle.auto(
            lightScrim = Color(0xFFF4F6F9).toArgb(),
            darkScrim = (if (com.invictus.xmd.preferences.Settings.isAmoledMode()) Color.Black else Color(0xFF0E1521)).toArgb(),
        ) { isDarkMode }
        enableEdgeToEdge(
            statusBarStyle = synchronizedBarStyle,
            navigationBarStyle = synchronizedBarStyle,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        appliedEdgeToEdgeDarkMode = isDarkMode
        appliedEdgeToEdgeAmoled = amoledNow
    }

    override fun onResume() {
        super.onResume()
        batteryOptimizationDisabled = hasBatteryOptimizationDisabled(this)
    }

    override fun attachBaseContext(newBase: android.content.Context?) {
        // Before super: the override configuration must be applied ahead of the base context.
        com.invictus.xmd.utils.AppUiScale.attach(this, newBase)
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Must run before super.onCreate() -- Activity.setTheme() only
        // takes effect if called before the window/decor is created. Same
        // theme/dark-mode resolution as MainActivity/ChallengeActivity, so
        // this screen (and SettingsAppearanceScreen's recreate() calls)
        // actually repaint instead of recreating with the default theme.
        com.invictus.xmd.ui.theme.AppTheme.applyTo(this)
        super.onCreate(savedInstanceState)
        batteryOptimizationDisabled = hasBatteryOptimizationDisabled(this)
        applyEdgeToEdge(isDarkMode = com.invictus.xmd.preferences.Settings.isDarkMode())

        // Deep-link straight into a category (e.g. the "Install now" button
        // on the yt-dlp-not-installed dialog) instead of always landing on
        // the root list -- see EXTRA_OPEN_CATEGORY. Resolved once up front
        // (rather than via LaunchedEffect after first composition) so the
        // NavHost's startDestination is correct on the very first frame --
        // avoids a root->youtube flash that a post-composition navigate()
        // would cause.
        val startRoute = if (intent.getStringExtra(EXTRA_OPEN_CATEGORY) == CATEGORY_YOUTUBE) {
            Route.YOUTUBE
        } else {
            Route.ROOT
        }

        setContent {
            val isDark by com.invictus.xmd.preferences.Settings.darkModeFlow.collectAsState()
            val themeTransitionState = rememberThemeTransitionState()

            LaunchedEffect(isDark) {
                if (themeTransitionState.isAnimating) {
                    snapshotFlow {
                        themeTransitionState.animationProgress.value to themeTransitionState.isAnimating
                    }.first { (progress, isAnimating) ->
                        !isAnimating || progress >= SYSTEM_BAR_THEME_SWITCH_PROGRESS
                    }
                }
                applyEdgeToEdge(isDark)
            }

            navController = rememberNavController()
            XmdTheme(transitionState = themeTransitionState) {
                SettingsScreenRoot(
                    navController = navController,
                    startRoute = startRoute,
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    onImportWebsites = ::startWebImportFlow,
                    onExportWebsites = ::startWebExportFlow,
                )
                importCandidates?.let { files ->
                    val storageRoot = Environment.getExternalStorageDirectory().path
                    AppChoiceDialog(
                        title = stringResource(R.string.import_websites_title),
                        choices = files.map { it.path.removePrefix(storageRoot).trimStart('/') },
                        dismissLabel = stringResource(android.R.string.cancel),
                        onChoice = { index ->
                            val selected = files.getOrNull(index)
                            importCandidates = null
                            if (selected != null) runWebImport(selected)
                        },
                        onDismiss = { importCandidates = null },
                    )
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SettingsScreenRoot(
        navController: NavHostController,
        startRoute: String,
        onBack: () -> Unit,
        onImportWebsites: () -> Unit,
        onExportWebsites: () -> Unit,
    ) {
        val context = LocalContext.current
        val configuration = LocalConfiguration.current
        val isTablet = configuration.smallestScreenWidthDp >= 600

        var batteryWarningDismissed by remember { mutableStateOf(false) }
        // Wallpaper editor slides in over the whole screen, in-window (no Dialog window flash).
        var showWallpaperEditor by rememberSaveable { mutableStateOf(false) }

        val showBatteryWarning = !batteryOptimizationDisabled && !batteryWarningDismissed

        // Settings search (root list only): inline field in the top bar + results list.
        var searching by rememberSaveable { mutableStateOf(false) }
        var searchQuery by rememberSaveable { mutableStateOf("") }
        val closeSearch = { searching = false; searchQuery = "" }
        BackHandler(enabled = searching) { closeSearch() }

        Box(modifier = Modifier.fillMaxSize()) {
        if (isTablet) {
            var selectedRoute by remember {
                mutableStateOf(if (startRoute == Route.ROOT) Route.APPEARANCE else startRoute)
            }

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                ) {
                    // Left Pane (Master: Category List)
                    Column(
                        modifier = Modifier
                            .weight(0.38f)
                            .fillMaxHeight(),
                    ) {
                        XmdTopBar(
                            title = {
                                if (searching) {
                                    SettingsSearchField(query = searchQuery, onQueryChange = { searchQuery = it })
                                } else {
                                    Text(
                                        text = stringResource(R.string.settings_title),
                                    )
                                }
                            },
                            navigationIcon = {
                                IconButton(shapes = androidx.compose.material3.IconButtonDefaults.shapes(), onClick = if (searching) closeSearch else onBack) {
                                    Icon(
                                        imageVector = Icons.ArrowBack,
                                        contentDescription = stringResource(R.string.action_back),
                                    )
                                }
                            },
                            actions = {
                                SettingsSearchAction(
                                    searching = searching,
                                    onStart = { searching = true },
                                )
                            },
                        )
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            SettingsRootScreen(
                                showYoutubeRow = com.invictus.xmd.BuildConfig.HAS_YOUTUBE_SUPPORT,
                                selectedRoute = when (selectedRoute) { Route.ADBLOCK, Route.ADBLOCK_RULES -> Route.BROWSER; Route.GITHUB -> Route.PROFILE; Route.CATEGORIES -> Route.DOWNLOADS; else -> selectedRoute },
                                showBatteryWarning = showBatteryWarning,
                                onDismissBatteryWarning = { batteryWarningDismissed = true },
                                onFixBatteryOptimization = { requestDisableBatteryOptimization(context) },
                                onOpenAppearance = { selectedRoute = Route.APPEARANCE },
                                onOpenConnections = { selectedRoute = Route.CONNECTIONS },
                                onOpenBrowser = { selectedRoute = Route.BROWSER },
                                onOpenDownloads = { selectedRoute = Route.DOWNLOADS },
                                onOpenYoutube = { selectedRoute = Route.YOUTUBE },
                                onOpenAbout = { selectedRoute = Route.ABOUT },
                                onOpenProfile = { selectedRoute = Route.PROFILE },
                                onOpenStatusSaver = {
                                    context.startActivity(android.content.Intent(context, com.invictus.xmd.ui.status.StatusSaverActivity::class.java))
                                },
                                onOpenStorage = { selectedRoute = Route.STORAGE },
                            )
                            SettingsSearchResults(
                                    visible = searching,
                                    query = searchQuery,
                                    onQueryChange = { searchQuery = it },
                                    onOpen = { route, title -> SettingsSearchNavigation.open(title); selectedRoute = route; closeSearch() },
                                )
                        }
                    }

                    // Vertical Divider between Master and Detail panes
                    VerticalDivider(
                        modifier = Modifier.fillMaxHeight(),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        thickness = 1.dp,
                    )

                    // Right Pane (Detail: Active Settings Screen)
                    Column(
                        modifier = Modifier
                            .weight(0.62f)
                            .fillMaxHeight(),
                    ) {
                        val detailTitleRes = routeTitles[selectedRoute] ?: R.string.settings_title
                        XmdTopBar(
                            title = {
                                SettingsHeaderTitle(stringResource(detailTitleRes), selectedRoute)
                            },
                        )
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            when (selectedRoute) {
                                Route.PROFILE -> SettingsProfileScreen(onOpenGithub = { selectedRoute = Route.GITHUB })
                                Route.GITHUB -> SettingsGithubScreen()
                                Route.APPEARANCE -> AppearanceRoute(onOpenWallpaper = { showWallpaperEditor = true })
                                Route.CONNECTIONS -> ConnectionsRoute()
                                Route.DOWNLOADS -> DownloadsRoute(onOpenCategories = { selectedRoute = Route.CATEGORIES })
                                Route.CATEGORIES -> SettingsCategoriesScreen()
                                Route.BROWSER -> BrowserRoute(
                                    onImportWebsites = onImportWebsites,
                                    onExportWebsites = onExportWebsites,
                                    onOpenAdblock = { selectedRoute = Route.ADBLOCK },
                                )
                                Route.ADBLOCK -> AdblockRoute(onOpenRules = { selectedRoute = Route.ADBLOCK_RULES })
                                Route.ADBLOCK_RULES -> AdblockRulesRoute()
                                Route.YOUTUBE -> YoutubeRoute()
                                Route.ABOUT -> AboutRoute(
                                    onLibrariesClick = { selectedRoute = Route.LIBRARIES },
                                )
                                Route.LIBRARIES -> LibrariesRoute()
                                Route.STORAGE -> SettingsStorageScreen()
                                else -> AppearanceRoute(onOpenWallpaper = { showWallpaperEditor = true })
                            }
                        }
                    }
                }
            }
        } else {
            val backStackEntry by navController.currentBackStackEntryAsState()
            val currentRoute = backStackEntry?.destination?.route ?: startRoute
            val titleRes = routeTitles[currentRoute] ?: R.string.settings_title

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                ) {
                    val searchActive = searching && currentRoute == Route.ROOT
                    XmdTopBar(
                        title = {
                            if (searchActive) {
                                SettingsSearchField(query = searchQuery, onQueryChange = { searchQuery = it })
                            } else {
                                SettingsHeaderTitle(stringResource(titleRes), currentRoute)
                            }
                        },
                        navigationIcon = {
                            IconButton(shapes = androidx.compose.material3.IconButtonDefaults.shapes(), onClick = if (searchActive) closeSearch else onBack) {
                                Icon(
                                    imageVector = Icons.ArrowBack,
                                    contentDescription = stringResource(R.string.action_back),
                                )
                            }
                        },
                        actions = {
                            if (currentRoute == Route.ROOT) {
                                SettingsSearchAction(
                                    searching = searchActive,
                                    onStart = { searching = true },
                                )
                            }
                        },
                    )

                    Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    NavHost(
                        navController = navController,
                        startDestination = startRoute,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        composable(Route.ROOT) {
                            SettingsRootScreen(
                                showYoutubeRow = com.invictus.xmd.BuildConfig.HAS_YOUTUBE_SUPPORT,
                                selectedRoute = null,
                                showBatteryWarning = showBatteryWarning,
                                onDismissBatteryWarning = { batteryWarningDismissed = true },
                                onFixBatteryOptimization = { requestDisableBatteryOptimization(context) },
                                onOpenAppearance = { navController.navigate(Route.APPEARANCE) },
                                onOpenConnections = { navController.navigate(Route.CONNECTIONS) },
                                onOpenBrowser = { navController.navigate(Route.BROWSER) },
                                onOpenDownloads = { navController.navigate(Route.DOWNLOADS) },
                                onOpenYoutube = { navController.navigate(Route.YOUTUBE) },
                                onOpenAbout = { navController.navigate(Route.ABOUT) },
                                onOpenProfile = { navController.navigate(Route.PROFILE) },
                                onOpenStatusSaver = {
                                    context.startActivity(android.content.Intent(context, com.invictus.xmd.ui.status.StatusSaverActivity::class.java))
                                },
                                onOpenStorage = { navController.navigate(Route.STORAGE) },
                            )
                        }
                        composable(Route.PROFILE) { SettingsProfileScreen(onOpenGithub = { navController.navigate(Route.GITHUB) }) }
                        composable(Route.GITHUB) { SettingsGithubScreen() }
                        composable(Route.APPEARANCE) { AppearanceRoute(onOpenWallpaper = { showWallpaperEditor = true }) }
                        composable(Route.CONNECTIONS) { ConnectionsRoute() }
                        composable(Route.DOWNLOADS) { DownloadsRoute(onOpenCategories = { navController.navigate(Route.CATEGORIES) }) }
                        composable(Route.CATEGORIES) { SettingsCategoriesScreen() }
                        composable(Route.BROWSER) {
                            BrowserRoute(
                                onImportWebsites = onImportWebsites,
                                onExportWebsites = onExportWebsites,
                                onOpenAdblock = { navController.navigate(Route.ADBLOCK) },
                            )
                        }
                        composable(Route.ADBLOCK) { AdblockRoute(onOpenRules = { navController.navigate(Route.ADBLOCK_RULES) }) }
                        composable(Route.ADBLOCK_RULES) { AdblockRulesRoute() }
                        composable(Route.YOUTUBE) { YoutubeRoute() }
                        composable(Route.ABOUT) {
                            AboutRoute(
                                onLibrariesClick = { navController.navigate(Route.LIBRARIES) },
                            )
                        }
                        composable(Route.LIBRARIES) { LibrariesRoute() }
                        composable(Route.STORAGE) { SettingsStorageScreen() }
                    }
                    SettingsSearchResults(
                            visible = searchActive,
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            onOpen = { route, title -> SettingsSearchNavigation.open(title); closeSearch(); navController.navigate(route) },
                        )
                    }
                }
            }
        }

        BackHandler(enabled = showWallpaperEditor) { showWallpaperEditor = false }
        // Slide only, no fade: the editor stays fully opaque all the way, so its wallpaper preview never
        // ghosts over the Appearance screen while it opens or closes.
        AnimatedVisibility(
            visible = showWallpaperEditor,
            enter = slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { it },
            exit = slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { it },
        ) {
            WallpaperDialog(onDismiss = { showWallpaperEditor = false })
        }
        }
    }

    // ── website source-pack import ────────────────────────────────────
    // Moved verbatim from MainActivity.startWebImportFlow() / friends -- the
    // Import Websites action lives in the Downloads settings screen now, and
    // this logic is fully self-contained (ShortcutRepository only), so it's
    // relocated here rather than delegated back across Activities.

    private fun startWebImportFlow() {
        Toast.makeText(this, R.string.import_websites_scanning, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val files = withContext(Dispatchers.IO) { ShortcutRepository.findImportCandidates() }
            if (files.isEmpty()) {
                Toast.makeText(this@SettingsActivity, R.string.import_websites_not_found, Toast.LENGTH_LONG).show()
            } else {
                showImportCandidatesDialog(files)
            }
        }
    }

    private fun showImportCandidatesDialog(files: List<File>) {
        importCandidates = files
    }

    private fun runWebImport(file: File) {
        lifecycleScope.launch {
            val result = ShortcutRepository.importWebsites(file)
            val message = if (result.imported > 0) {
                getString(R.string.import_websites_success, result.imported)
            } else {
                getString(R.string.import_websites_none_new)
            }
            Toast.makeText(this@SettingsActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    // ── website source-pack export ────────────────────────────────────
    // User picks the save location via SAF (Save As) rather than a fixed
    // Downloads/Xmd path, then the file is shared immediately after saving
    // so it's one tap from "Export Now" to sending it to someone.

    private fun startWebExportFlow() {
        lifecycleScope.launch {
            val count = ShortcutRepository.count()
            if (count == 0) {
                Toast.makeText(this@SettingsActivity, R.string.export_websites_empty, Toast.LENGTH_SHORT).show()
            } else {
                exportLauncher.launch(defaultExportFileName())
            }
        }
    }

    private fun defaultExportFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "xmd_web_$stamp.json"
    }

    private fun writeAndShareExport(uri: Uri) {
        lifecycleScope.launch {
            val json = ShortcutRepository.exportWebsitesJson()
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { output ->
                        output.write(json.toByteArray())
                        true
                    } ?: false
                }.getOrDefault(false)
            }
            if (!written) {
                Toast.makeText(this@SettingsActivity, R.string.export_websites_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            Toast.makeText(this@SettingsActivity, R.string.export_websites_success, Toast.LENGTH_SHORT).show()
            shareExportedFile(uri)
        }
    }

    private fun shareExportedFile(uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.export_websites_share_title)))
    }

    override fun finish() {
        super.finish()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        private const val SYSTEM_BAR_THEME_SWITCH_PROGRESS = 0.55f

        /** Intent extra: which category to land on directly, skipping the
         *  root list. See [CATEGORY_YOUTUBE]. */
        const val EXTRA_OPEN_CATEGORY = "open_category"
        const val CATEGORY_YOUTUBE = "youtube"
    }
}

/** NavHost route strings, one per Settings category screen. */
internal object Route {
    const val ROOT = "root"
    const val PROFILE = "profile"
    const val GITHUB = "github"
    const val APPEARANCE = "appearance"
    const val CONNECTIONS = "connections"
    const val DOWNLOADS = "downloads"
    const val BROWSER = "browser"
    const val ADBLOCK = "adblock"
    const val ADBLOCK_RULES = "adblock_rules"
    const val YOUTUBE = "youtube"
    const val ABOUT = "about"
    const val LIBRARIES = "libraries"
    const val STORAGE = "storage"
    const val CATEGORIES = "categories"
}

/** Route -> header title, replaces the old syncHeaderTitle()'s Fragment-type switch. */
internal val routeTitles: Map<String, Int> = mapOf(
    Route.PROFILE to R.string.settings_profile_title,
    Route.GITHUB to R.string.github_title,
    Route.APPEARANCE to R.string.settings_category_appearance,
    Route.CONNECTIONS to R.string.settings_category_connections,
    Route.BROWSER to R.string.settings_category_browser,
    Route.ADBLOCK to R.string.settings_adblock_title,
    Route.ADBLOCK_RULES to R.string.settings_adblock_rules_title,
    Route.DOWNLOADS to R.string.settings_category_downloads,
    Route.YOUTUBE to R.string.settings_category_youtube,
    Route.ABOUT to R.string.settings_category_about,
    Route.LIBRARIES to R.string.about_libraries_title,
    Route.STORAGE to R.string.settings_storage_title,
    Route.CATEGORIES to R.string.settings_categories_title,
)

// ── Route bodies ──────────────────────────────────────────────────────────
// Each wraps the matching *Screen.kt composable exactly as its retired
// Fragment did, replacing Fragment-scoped calls (getString/requireContext/
// requireActivity/lifecycleScope/startActivity) with their Compose
// equivalents (stringResource/LocalContext.current/rememberCoroutineScope).
// The *Screen.kt composables themselves are untouched -- same signatures.

@Composable
private fun AppearanceRoute(onOpenWallpaper: () -> Unit) {
    val themeTransition = LocalThemeTransitionState.current
    val coroutineScope = rememberCoroutineScope()

    val currentTheme by com.invictus.xmd.preferences.Settings.themeFlow.collectAsState()
    val themeMode by com.invictus.xmd.preferences.Settings.themeModeFlow.collectAsState()
    val isDark by com.invictus.xmd.preferences.Settings.darkModeFlow.collectAsState()
    val isAmoled by com.invictus.xmd.preferences.Settings.amoledModeFlow.collectAsState()

    var tabOrder by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.tabOrder())
    }
    var hiddenTabs by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.hiddenTabs())
    }

    SettingsAppearanceScreen(
        onOpenWallpaper = onOpenWallpaper,
        currentTheme = currentTheme,
        themeMode = themeMode,
        isDark = isDark,
        isAmoled = isAmoled,
        onThemeSelected = { theme, position ->
            if (theme != currentTheme && themeTransition?.isAnimating != true) {
                themeTransition?.startTransition(position)
                coroutineScope.launch {
                    kotlinx.coroutines.delay(50)
                    com.invictus.xmd.preferences.Settings.setAppTheme(theme)
                }
            }
        },
        onThemeModeChanged = { mode ->
            if (themeTransition?.isAnimating != true) {
                themeTransition?.startTransition(androidx.compose.ui.geometry.Offset.Zero)
                coroutineScope.launch {
                    kotlinx.coroutines.delay(50)
                    com.invictus.xmd.preferences.Settings.setThemeMode(mode)
                }
            }
        },
        onAmoledModeChanged = { checked ->
            if (themeTransition?.isAnimating != true) {
                themeTransition?.startTransition(androidx.compose.ui.geometry.Offset.Zero)
                coroutineScope.launch {
                    kotlinx.coroutines.delay(50)
                    com.invictus.xmd.preferences.Settings.setAmoledMode(checked)
                }
            }
        },
        tabOrder = tabOrder,
        hiddenTabs = hiddenTabs,
        onMoveTab = { fromIndex, toIndex ->
            val pages = tabOrder.filter { it != com.invictus.xmd.preferences.Settings.TabId.ADD }.toMutableList()
            if (fromIndex in pages.indices && toIndex in pages.indices) {
                val moved = pages.removeAt(fromIndex)
                pages.add(toIndex, moved)
                val updated = pages + com.invictus.xmd.preferences.Settings.TabId.ADD
                tabOrder = updated
                com.invictus.xmd.preferences.Settings.setTabOrder(updated)
            }
        },
        onToggleTabVisible = { tabId, visible ->
            val updated = hiddenTabs.toMutableSet()
            if (visible) updated -= tabId else updated += tabId
            hiddenTabs = updated
            com.invictus.xmd.preferences.Settings.setHiddenTabs(updated)
        },
    )
}

@Composable
private fun ConnectionsRoute() {
    var connections by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.connectionsPerDownload())
    }
    var multiThreadMode by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.multiThreadMode())
    }
    var speedLimitKBps by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.speedLimitKBps())
    }
    var speedUnitMb by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.speedLimitUnitMb())
    }
    var maxConcurrent by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.maxConcurrentDownloads())
    }

    SettingsConnectionsScreen(
        connections = connections,
        multiThreadMode = multiThreadMode,
        speedLimitKBps = speedLimitKBps,
        speedUnitMb = speedUnitMb,
        maxConcurrent = maxConcurrent,
        onConnectionsChanged = { value ->
            connections = value
            com.invictus.xmd.preferences.Settings.setConnectionsPerDownload(value)
        },
        onMultiThreadModeChanged = { mode ->
            multiThreadMode = mode
            com.invictus.xmd.preferences.Settings.setMultiThreadMode(mode)
        },
        onSpeedLimitChanged = { value ->
            speedLimitKBps = value
            com.invictus.xmd.preferences.Settings.setSpeedLimitKBps(value)
        },
        onSpeedUnitChanged = { useMb ->
            speedUnitMb = useMb
            com.invictus.xmd.preferences.Settings.setSpeedLimitUnitMb(useMb)
        },
        onMaxConcurrentChanged = { value ->
            maxConcurrent = value
            com.invictus.xmd.preferences.Settings.setMaxConcurrentDownloads(value)
        },
    )
}

@Composable
private fun DownloadsRoute(onOpenCategories: () -> Unit = {}) {
    val context = LocalContext.current
    var autoRetry by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.autoRetryEnabled())
    }
    var autoClearMode by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.autoClearMode())
    }
    var defaultLocationPath by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.defaultSaveLocation())
    }
    var categorizeIntoFolders by remember {
        mutableStateOf(!com.invictus.xmd.preferences.Settings.categorizationDisabled())
    }
    var showNameFolders by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.showNameFoldersEnabled())
    }
    var wifiOnly by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.wifiOnlyDownloads())
    }
    var seedAfterDownload by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.seedAfterDownload())
    }
    var turboMode by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.turboMode())
    }
    var showProgressDialog by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.showDownloadProgressDialog())
    }
    var showProgressDialogInApp by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.showDownloadProgressDialogInApp())
    }
    var showTransferBanner by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.showTransferBanner())
    }
    var dataLimitEnabled by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.dataLimitEnabled())
    }
    var dataLimitBytes by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.dataLimitBytes())
    }
    var dataLimitScope by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.dataLimitScope())
    }
    var schedulerEnabled by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.schedulerEnabled())
    }
    var schedulerWindowStartMinute by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.schedulerWindowStartMinute())
    }
    var schedulerWindowEndMinute by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.schedulerWindowEndMinute())
    }
    var schedulerDaysMask by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.schedulerDaysMask())
    }

    fun hasExactAlarmPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(android.app.AlarmManager::class.java)
        return alarmManager?.canScheduleExactAlarms() ?: true
    }
    var exactAlarmPermissionGranted by remember { mutableStateOf(hasExactAlarmPermission()) }

    // The exact-alarm grant/deny only happens in a system screen, so there's no callback --
    // just re-check whenever this screen comes back into the foreground.
    val lifecycleOwner = LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                exactAlarmPermissionGranted = hasExactAlarmPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Same SAF folder-picker flow as the per-download "Change" button in
    // AddDownloadDialog/AddTorrentDialog (MainActivity's pickSaveDirLauncher) --
    // resolved back to a plain path via the shared StorageUtils helper.
    val pickDefaultLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val path = com.invictus.xmd.utils.storage.StorageUtils.resolveTreeUriToPath(uri)
        if (path != null) {
            defaultLocationPath = path
            com.invictus.xmd.preferences.Settings.setDefaultSaveLocation(path)
        } else {
            Toast.makeText(context, R.string.torrent_dialog_save_path_failed, Toast.LENGTH_LONG).show()
        }
    }

    SettingsDownloadsScreen(
        autoRetry = autoRetry,
        autoClearMode = autoClearMode,
        defaultLocationPath = defaultLocationPath,
        categorizeIntoFolders = categorizeIntoFolders,
        showNameFolders = showNameFolders,
        wifiOnly = wifiOnly,
        turboMode = turboMode,
        seedAfterDownload = seedAfterDownload,
        showProgressDialog = showProgressDialog,
        showProgressDialogInApp = showProgressDialogInApp,
        showTransferBanner = showTransferBanner,
        dataLimitEnabled = dataLimitEnabled,
        dataLimitBytes = dataLimitBytes,
        dataLimitScope = dataLimitScope,
        schedulerEnabled = schedulerEnabled,
        schedulerWindowStartMinute = schedulerWindowStartMinute,
        schedulerWindowEndMinute = schedulerWindowEndMinute,
        schedulerDaysMask = schedulerDaysMask,
        exactAlarmPermissionGranted = exactAlarmPermissionGranted,
        onAutoRetryChanged = { checked ->
            autoRetry = checked
            com.invictus.xmd.preferences.Settings.setAutoRetryEnabled(checked)
        },
        onAutoClearModeChanged = { mode ->
            autoClearMode = mode
            com.invictus.xmd.preferences.Settings.setAutoClearMode(mode)
            com.invictus.xmd.repository.QueueRepository.purgeExpiredFinished()
        },
        onChangeDefaultLocation = {
            pickDefaultLocationLauncher.launch(null)
        },
        onCategorizeIntoFoldersChanged = { checked ->
            categorizeIntoFolders = checked
            com.invictus.xmd.preferences.Settings.setCategorizationDisabled(!checked)
        },
        onShowNameFoldersChanged = { checked ->
            showNameFolders = checked
            com.invictus.xmd.preferences.Settings.setShowNameFoldersEnabled(checked)
        },
        onWifiOnlyChanged = { checked ->
            val wifiOnlyJustEnabled = checked && !com.invictus.xmd.preferences.Settings.wifiOnlyDownloads()
            wifiOnly = checked
            com.invictus.xmd.preferences.Settings.setWifiOnlyDownloads(checked)
            if (wifiOnlyJustEnabled && !com.invictus.xmd.network.NetworkMonitor.isOnWifi(context)) {
                // Turned ON while already on cellular -- the setting only
                // reacts to a live network *transition* otherwise, so
                // without this any download already in flight would keep
                // running on cellular until the next Wi-Fi drop/regain.
                com.invictus.xmd.service.DownloadService.pauseForWifiOnly(context)
            }
        },
        onSeedAfterDownloadChanged = { checked ->
            seedAfterDownload = checked
            com.invictus.xmd.preferences.Settings.setSeedAfterDownload(checked)
        },
        onTurboModeChanged = { checked ->
            turboMode = checked
            com.invictus.xmd.preferences.Settings.setTurboMode(checked)
        },
        onShowProgressDialogChanged = { checked ->
            showProgressDialog = checked
            com.invictus.xmd.preferences.Settings.setShowDownloadProgressDialog(checked)
        },
        onShowProgressDialogInAppChanged = { checked ->
            showProgressDialogInApp = checked
            com.invictus.xmd.preferences.Settings.setShowDownloadProgressDialogInApp(checked)
        },
        onShowTransferBannerChanged = { checked ->
            showTransferBanner = checked
            com.invictus.xmd.preferences.Settings.setShowTransferBanner(checked)
        },
        onDataLimitEnabledChanged = { checked ->
            dataLimitEnabled = checked
            com.invictus.xmd.preferences.Settings.setDataLimitEnabled(checked)
        },
        onDataLimitBytesChanged = { bytes ->
            dataLimitBytes = bytes
            com.invictus.xmd.preferences.Settings.setDataLimitBytes(bytes)
        },
        onDataLimitScopeChanged = { scope ->
            dataLimitScope = scope
            com.invictus.xmd.preferences.Settings.setDataLimitScope(scope)
        },
        onSchedulerEnabledChanged = { checked ->
            schedulerEnabled = checked
            com.invictus.xmd.preferences.Settings.setSchedulerEnabled(checked)
            com.invictus.xmd.domain.download.ScheduleAlarmManager.rearm(context)
        },
        onSchedulerWindowChanged = { start, end, mask ->
            schedulerWindowStartMinute = start
            schedulerWindowEndMinute = end
            schedulerDaysMask = mask
            com.invictus.xmd.preferences.Settings.setSchedulerWindowStartMinute(start)
            com.invictus.xmd.preferences.Settings.setSchedulerWindowEndMinute(end)
            com.invictus.xmd.preferences.Settings.setSchedulerDaysMask(mask)
            com.invictus.xmd.domain.download.ScheduleAlarmManager.rearm(context)
        },
        onGrantExactAlarmPermission = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val intent = Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    .setData(Uri.parse("package:${context.packageName}"))
                context.startActivity(intent)
            }
        },
        onOpenCategories = onOpenCategories,
    )
}

fun hasBatteryOptimizationDisabled(context: Context): Boolean {
    val powerManager = context.getSystemService(android.os.PowerManager::class.java)
    return powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: true
}

fun requestDisableBatteryOptimization(context: Context) {
    val intent = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        .setData(Uri.parse("package:${context.packageName}"))
    try {
        context.startActivity(intent)
    } catch (e: android.content.ActivityNotFoundException) {
        // Some OEMs (MIUI, ColorOS, etc.) block the direct-request
        // dialog -- fall back to the generic list screen where the
        // user finds the app themselves.
        try {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            )
        } catch (e: android.content.ActivityNotFoundException) {
            Toast.makeText(
                context,
                R.string.settings_battery_optimization_settings_unavailable,
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}

@Composable
private fun BrowserRoute(
    onImportWebsites: () -> Unit,
    onExportWebsites: () -> Unit,
    onOpenAdblock: () -> Unit,
) {
    val context = LocalContext.current
    var searchEngine by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.searchEngine())
    }
    var customSearchUrl by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.customSearchUrl())
    }
    var customSearchName by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.customSearchName())
    }
    var showSearchEngineDialog by remember { mutableStateOf(false) }

    var homePage by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.homePage())
    }
    var customHomeUrl by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.customHomeUrl())
    }
    var customHomeName by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.customHomeName())
    }
    var showHomePageDialog by remember { mutableStateOf(false) }

    var adblockEnabled by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.adblockEnabled())
    }
    var sniffIgnoredCount by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.sniffIgnoredSites().size)
    }
    var backgroundPlaybackEnabled by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.backgroundPlaybackEnabled())
    }
    var pipEnabled by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.browserPipEnabled())
    }
    var toolbarBottom by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.browserToolbarBottom())
    }
    var bottomBarEnabled by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.browserBottomBarEnabled())
    }
    var navButtonsEnabled by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.browserNavButtonsEnabled())
    }
    var mediaButtonInToolbar by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.browserMediaButtonInToolbar())
    }
    var forceDarkEnabled by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.browserForceDark())
    }
    var autoHideSites by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.browserBottomBarAutoHideSites())
    }
    if (showSearchEngineDialog) {
        SearchEngineDialog(
            currentEngine = searchEngine,
            currentCustomUrl = customSearchUrl,
            currentCustomName = customSearchName,
            onDismiss = { showSearchEngineDialog = false },
            onSave = { engine, customUrl, customName ->
                searchEngine = engine
                customSearchUrl = customUrl
                customSearchName = customName
                com.invictus.xmd.preferences.Settings.setSearchEngine(engine)
                com.invictus.xmd.preferences.Settings.setCustomSearchUrl(customUrl)
                com.invictus.xmd.preferences.Settings.setCustomSearchName(customName)
                showSearchEngineDialog = false
            },
            onInvalidCustomUrl = {
                android.widget.Toast.makeText(context, R.string.search_engine_invalid_url, android.widget.Toast.LENGTH_SHORT).show()
            },
        )
    }

    if (showHomePageDialog) {
        HomePageDialog(
            currentPage = homePage,
            currentCustomUrl = customHomeUrl,
            currentCustomName = customHomeName,
            onDismiss = { showHomePageDialog = false },
            onSave = { page, customUrl, customName ->
                homePage = page
                customHomeUrl = customUrl
                customHomeName = customName
                com.invictus.xmd.preferences.Settings.setHomePage(page)
                com.invictus.xmd.preferences.Settings.setCustomHomeUrl(customUrl)
                com.invictus.xmd.preferences.Settings.setCustomHomeName(customName)
                showHomePageDialog = false
            },
            onInvalidCustomUrl = {
                android.widget.Toast.makeText(context, R.string.home_page_invalid_url, android.widget.Toast.LENGTH_SHORT).show()
            },
        )
    }

    SettingsBrowserScreen(
        searchEngine = searchEngine,
        customSearchName = customSearchName,
        onSearchEngineClick = { showSearchEngineDialog = true },
        homePage = homePage,
        customHomeName = customHomeName,
        onHomePageClick = { showHomePageDialog = true },
        adblockEnabled = adblockEnabled,
        onOpenAdblock = onOpenAdblock,
        sniffIgnoredCount = sniffIgnoredCount,
        onClearSniffIgnored = {
            com.invictus.xmd.preferences.Settings.clearSniffIgnoredSites()
            sniffIgnoredCount = 0
        },
        backgroundPlaybackEnabled = backgroundPlaybackEnabled,
        onBackgroundPlaybackChanged = { checked ->
            backgroundPlaybackEnabled = checked
            com.invictus.xmd.preferences.Settings.setBackgroundPlaybackEnabled(checked)
        },
        pipEnabled = pipEnabled,
        onPipChanged = { checked ->
            pipEnabled = checked
            com.invictus.xmd.preferences.Settings.setBrowserPipEnabled(checked)
        },
        toolbarBottom = toolbarBottom,
        onToolbarBottomChanged = { checked ->
            toolbarBottom = checked
            com.invictus.xmd.preferences.Settings.setBrowserToolbarBottom(checked)
        },
        bottomBarEnabled = bottomBarEnabled,
        onBottomBarChanged = { checked ->
            bottomBarEnabled = checked
            com.invictus.xmd.preferences.Settings.setBrowserBottomBarEnabled(checked)
        },
        navButtonsEnabled = navButtonsEnabled,
        onNavButtonsChanged = { checked ->
            navButtonsEnabled = checked
            com.invictus.xmd.preferences.Settings.setBrowserNavButtonsEnabled(checked)
        },
        mediaButtonInToolbar = mediaButtonInToolbar,
        onMediaButtonInToolbarChanged = { checked ->
            mediaButtonInToolbar = checked
            com.invictus.xmd.preferences.Settings.setBrowserMediaButtonInToolbar(checked)
        },
        forceDarkEnabled = forceDarkEnabled,
        onForceDarkChanged = { checked ->
            forceDarkEnabled = checked
            com.invictus.xmd.preferences.Settings.setBrowserForceDark(checked)
        },
        autoHideSites = autoHideSites,
        onAutoHideSitesChanged = { sites ->
            autoHideSites = sites
            com.invictus.xmd.preferences.Settings.setBrowserBottomBarAutoHideSites(sites)
        },
        onImportWebsites = onImportWebsites,
        onExportWebsites = onExportWebsites,
    )
}

@Composable
private fun AdblockRulesRoute() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val initial = remember { com.invictus.xmd.domain.browser.AdBlocker.userRules(context) }
    SettingsAdblockRulesScreen(
        initialText = initial,
        onSave = { text -> com.invictus.xmd.domain.browser.AdBlocker.saveUserRules(context, text) },
    )
}

@Composable
private fun AdblockRoute(onOpenRules: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = com.invictus.xmd.preferences.Settings
    var adblockEnabled by remember { mutableStateOf(settings.adblockEnabled()) }
    var allowlistedSites by remember { mutableStateOf(settings.adblockAllowlistedSites().sorted()) }
    var updateDays by remember { mutableStateOf(settings.adblockUpdateDays()) }
    var wifiOnly by remember { mutableStateOf(settings.adblockUpdateWifiOnly()) }
    var cosmeticEnabled by remember { mutableStateOf(settings.adblockCosmetic()) }
    var scriptletsEnabled by remember { mutableStateOf(settings.adblockScriptlets()) }
    var listUpdating by remember { mutableStateOf(false) }
    var listUpdateResultRes by remember { mutableStateOf<Int?>(null) }

    // AdBlocker bumps this whenever a list is toggled/downloaded or the engine rebuilds.
    val changeTick by com.invictus.xmd.domain.browser.AdBlocker.changes.collectAsState()
    val dateFormat = remember { android.text.format.DateFormat.getMediumDateFormat(context) }
    val downloading = com.invictus.xmd.domain.browser.AdBlocker.downloading

    val rows = remember(changeTick) {
        com.invictus.xmd.domain.browser.adblock.FilterLists.all().map { info ->
            val updated = settings.adblockListUpdatedAt(info.id)
            AdblockListRow(
                id = info.id,
                title = info.title,
                description = info.description,
                groupRes = when (info.group) {
                    com.invictus.xmd.domain.browser.adblock.FilterLists.Group.ADS -> R.string.adblock_group_ads
                    com.invictus.xmd.domain.browser.adblock.FilterLists.Group.PRIVACY -> R.string.adblock_group_privacy
                    com.invictus.xmd.domain.browser.adblock.FilterLists.Group.BRAVE -> R.string.adblock_group_brave
                    com.invictus.xmd.domain.browser.adblock.FilterLists.Group.ANNOYANCES -> R.string.adblock_group_annoyances
                    com.invictus.xmd.domain.browser.adblock.FilterLists.Group.SECURITY -> R.string.adblock_group_security
                    com.invictus.xmd.domain.browser.adblock.FilterLists.Group.HOSTS -> R.string.adblock_group_hosts
                    com.invictus.xmd.domain.browser.adblock.FilterLists.Group.REGIONAL -> R.string.adblock_group_regional
                    com.invictus.xmd.domain.browser.adblock.FilterLists.Group.CUSTOM -> R.string.adblock_group_custom
                },
                enabled = com.invictus.xmd.domain.browser.adblock.FilterLists.isEnabled(info),
                ruleCount = settings.adblockListRuleCount(info.id),
                updatedText = if (updated > 0L) dateFormat.format(java.util.Date(updated)) else null,
                error = settings.adblockListError(info.id),
                downloading = info.id in downloading,
                custom = info.custom,
            )
        }
    }
    val lastUpdated = rows.filter { it.enabled }.mapNotNull { r ->
        settings.adblockListUpdatedAt(r.id).takeIf { it > 0L }
    }.maxOrNull()

    SettingsAdblockScreen(
        adblockEnabled = adblockEnabled,
        allowlistedSites = allowlistedSites,
        onAdblockEnabledChanged = { enabled ->
            adblockEnabled = enabled
            com.invictus.xmd.domain.browser.AdBlocker.setEnabled(context, enabled)
        },
        ruleCount = com.invictus.xmd.domain.browser.AdBlocker.ruleCount(),
        building = com.invictus.xmd.domain.browser.AdBlocker.building,
        listUpdatedText = lastUpdated?.let { dateFormat.format(java.util.Date(it)) },
        lists = rows,
        updateDays = updateDays,
        wifiOnly = wifiOnly,
        listUpdating = listUpdating,
        listUpdateResultRes = listUpdateResultRes,
        onUpdateList = {
            if (!listUpdating) {
                listUpdating = true
                listUpdateResultRes = null
                scope.launch {
                    val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.invictus.xmd.domain.browser.AdBlocker.updateNowBlocking(context)
                    }
                    listUpdateResultRes = if (ok) R.string.settings_adblock_list_update_ok else R.string.settings_adblock_list_update_failed
                    listUpdating = false
                }
            }
        },
        onListToggled = { id, enabled ->
            com.invictus.xmd.domain.browser.AdBlocker.setListEnabled(context, id, enabled)
        },
        onAddList = { name, url ->
            com.invictus.xmd.domain.browser.AdBlocker.addCustomList(context, name, url)
        },
        onRemoveList = { id ->
            com.invictus.xmd.domain.browser.AdBlocker.removeCustomList(context, id)
        },
        onUpdateDaysChanged = { days ->
            updateDays = days
            settings.setAdblockUpdateDays(days)
        },
        onWifiOnlyChanged = { value ->
            wifiOnly = value
            settings.setAdblockUpdateWifiOnly(value)
        },
        cosmeticEnabled = cosmeticEnabled,
        scriptletsEnabled = scriptletsEnabled,
        onCosmeticChanged = { value ->
            cosmeticEnabled = value
            settings.setAdblockCosmetic(value)
            com.invictus.xmd.domain.browser.AdBlocker.clearCosmeticCache()
        },
        onScriptletsChanged = { value ->
            scriptletsEnabled = value
            settings.setAdblockScriptlets(value)
            com.invictus.xmd.domain.browser.AdBlocker.clearCosmeticCache()
        },
        userRuleCount = remember(changeTick) { com.invictus.xmd.domain.browser.AdBlocker.userRuleCount(context) },
        onOpenRules = onOpenRules,
        onRemoveAllowlistedSite = { site ->
            settings.setAdblockAllowlisted(site, allowed = false)
            allowlistedSites = settings.adblockAllowlistedSites().sorted()
        },
        onAddAllowlistedSite = { site ->
            settings.setAdblockAllowlisted(site, allowed = true)
            allowlistedSites = settings.adblockAllowlistedSites().sorted()
        },
    )
}

@Composable
private fun YoutubeRoute() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val containerOptions = listOf(
        stringResource(R.string.preset_any) to com.invictus.xmd.preferences.Settings.ContainerPreset.ANY,
        stringResource(R.string.preset_container_mp4) to com.invictus.xmd.preferences.Settings.ContainerPreset.MP4,
        stringResource(R.string.preset_container_webm) to com.invictus.xmd.preferences.Settings.ContainerPreset.WEBM
    )
    val fpsOptions = listOf(
        stringResource(R.string.preset_any) to com.invictus.xmd.preferences.Settings.FpsPreset.ANY,
        stringResource(R.string.preset_fps_30) to com.invictus.xmd.preferences.Settings.FpsPreset.FPS30,
        stringResource(R.string.preset_fps_60) to com.invictus.xmd.preferences.Settings.FpsPreset.FPS60
    )
    val codecOptions = listOf(
        stringResource(R.string.preset_any) to com.invictus.xmd.preferences.Settings.CodecPreset.ANY,
        stringResource(R.string.preset_codec_avc) to com.invictus.xmd.preferences.Settings.CodecPreset.AVC,
        stringResource(R.string.preset_codec_vp9) to com.invictus.xmd.preferences.Settings.CodecPreset.VP9,
        stringResource(R.string.preset_codec_av1) to com.invictus.xmd.preferences.Settings.CodecPreset.AV1
    )
    val audioFormatOptions = listOf(
        stringResource(R.string.audio_format_mp3) to com.invictus.xmd.preferences.Settings.AudioFormatPreset.MP3,
        stringResource(R.string.audio_format_m4a) to com.invictus.xmd.preferences.Settings.AudioFormatPreset.M4A,
        stringResource(R.string.audio_format_opus) to com.invictus.xmd.preferences.Settings.AudioFormatPreset.OPUS,
        stringResource(R.string.audio_format_original) to com.invictus.xmd.preferences.Settings.AudioFormatPreset.ORIGINAL
    )

    // "Ask always" (blank stored value) first, then one entry per
    // standardQualityOptions() label, same order as the picker dialog
    // itself so the two stay visually consistent.
    val askAlwaysLabel = stringResource(R.string.quality_ask_always)
    val rememberLastLabel = stringResource(R.string.quality_remember_last)
    val qualityLabels = listOf(askAlwaysLabel, rememberLastLabel) +
        com.invictus.xmd.domain.download.YtDlpManager.standardQualityOptions().map { it.label }

    fun resolveInitialQualityLabel(): String {
        val savedLabel = com.invictus.xmd.preferences.Settings.ytDlpDefaultQualityLabel()
        return when {
            com.invictus.xmd.preferences.Settings.ytDlpRememberLast() -> rememberLastLabel
            savedLabel.isBlank() -> askAlwaysLabel
            qualityLabels.contains(savedLabel) -> savedLabel
            // Saved before the audio format preset changed (see the
            // matching resolveYoutube() fallback) -- show the current
            // audio-only label instead of a stale "(MP3)" that's no longer
            // in the list.
            savedLabel.startsWith("Audio only") ->
                qualityLabels.firstOrNull { it.startsWith("Audio only") } ?: savedLabel
            else -> savedLabel
        }
    }

    var selectedQualityLabel by remember {
        mutableStateOf(resolveInitialQualityLabel())
    }
    var selectedContainerLabel by remember {
        mutableStateOf(containerOptions.first { it.second == com.invictus.xmd.preferences.Settings.presetContainer() }.first)
    }
    var selectedFpsLabel by remember {
        mutableStateOf(fpsOptions.first { it.second == com.invictus.xmd.preferences.Settings.presetFps() }.first)
    }
    var selectedCodecLabel by remember {
        mutableStateOf(codecOptions.first { it.second == com.invictus.xmd.preferences.Settings.presetCodec() }.first)
    }
    var selectedAudioFormatLabel by remember {
        mutableStateOf(audioFormatOptions.first { it.second == com.invictus.xmd.preferences.Settings.presetAudioFormat() }.first)
    }

    var sponsorBlockDefaultOn by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.sponsorBlockDefaultOn())
    }
    var sponsorBlockMode by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.sponsorBlockMode())
    }
    var sponsorBlockCategories by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.sponsorBlockCategories())
    }
    var subtitlesDefaultOn by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.subtitlesDefaultOn())
    }
    var subtitlesAutoCaptions by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.subtitlesAutoCaptions())
    }
    var moveSbSubsToAdvanced by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.moveSponsorSubsToAdvanced())
    }

    var ytDlpInstalled by remember {
        mutableStateOf(com.invictus.xmd.domain.download.YtDlpManager.isInstalled(context))
    }
    var ytDlpUsingNightly by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.ytDlpUseNightly())
    }
    var ytDlpVersion by remember {
        mutableStateOf(com.invictus.xmd.preferences.Settings.ytDlpVersion())
    }
    var ytDlpOpState by remember {
        mutableStateOf<YtDlpOpState>(YtDlpOpState.Idle)
    }

    fun refreshYtDlpStatus() {
        ytDlpInstalled = com.invictus.xmd.domain.download.YtDlpManager.isInstalled(context)
        ytDlpUsingNightly = com.invictus.xmd.preferences.Settings.ytDlpUseNightly()
        ytDlpVersion = com.invictus.xmd.preferences.Settings.ytDlpVersion()
    }

    SettingsYoutubeScreen(
        liteMode = !com.invictus.xmd.BuildConfig.HAS_YOUTUBE_SUPPORT,
        hintText = stringResource(R.string.settings_ytdlp_hint),
        qualityLabels = qualityLabels,
        selectedQualityLabel = selectedQualityLabel,
        onQualityChanged = { index ->
            val chosenLabel = qualityLabels[index]
            selectedQualityLabel = chosenLabel
            when (chosenLabel) {
                askAlwaysLabel -> com.invictus.xmd.preferences.Settings.setYtDlpDefaultQualityLabel("")
                rememberLastLabel -> com.invictus.xmd.preferences.Settings.setYtDlpRememberLast()
                else -> com.invictus.xmd.preferences.Settings.setYtDlpDefaultQualityLabel(chosenLabel)
            }
        },
        containerOptions = containerOptions.map { it.first },
        selectedContainer = selectedContainerLabel,
        onContainerChanged = { index ->
            selectedContainerLabel = containerOptions[index].first
            com.invictus.xmd.preferences.Settings.setPresetContainer(containerOptions[index].second)
        },
        fpsOptions = fpsOptions.map { it.first },
        selectedFps = selectedFpsLabel,
        onFpsChanged = { index ->
            selectedFpsLabel = fpsOptions[index].first
            com.invictus.xmd.preferences.Settings.setPresetFps(fpsOptions[index].second)
        },
        codecOptions = codecOptions.map { it.first },
        selectedCodec = selectedCodecLabel,
        onCodecChanged = { index ->
            selectedCodecLabel = codecOptions[index].first
            com.invictus.xmd.preferences.Settings.setPresetCodec(codecOptions[index].second)
        },
        audioFormatOptions = audioFormatOptions.map { it.first },
        selectedAudioFormat = selectedAudioFormatLabel,
        onAudioFormatChanged = { index ->
            selectedAudioFormatLabel = audioFormatOptions[index].first
            com.invictus.xmd.preferences.Settings.setPresetAudioFormat(audioFormatOptions[index].second)
        },
        sponsorBlockDefaultOn = sponsorBlockDefaultOn,
        onSponsorBlockDefaultChanged = { value ->
            sponsorBlockDefaultOn = value
            com.invictus.xmd.preferences.Settings.setSponsorBlockDefaultOn(value)
        },
        sponsorBlockMode = sponsorBlockMode,
        onSponsorBlockModeChanged = { value ->
            sponsorBlockMode = value
            com.invictus.xmd.preferences.Settings.setSponsorBlockMode(value)
        },
        sponsorBlockCategories = sponsorBlockCategories,
        onSponsorBlockCategoryToggled = { category ->
            // Keep at least one category on -- an empty set would read back
            // as "all" (see Settings.sponsorBlockCategories), silently
            // diverging from what the chips show as picked.
            val updated = if (category in sponsorBlockCategories) {
                if (sponsorBlockCategories.size > 1) sponsorBlockCategories - category else sponsorBlockCategories
            } else {
                sponsorBlockCategories + category
            }
            sponsorBlockCategories = updated
            com.invictus.xmd.preferences.Settings.setSponsorBlockCategories(updated)
        },
        subtitlesDefaultOn = subtitlesDefaultOn,
        onSubtitlesDefaultChanged = { value ->
            subtitlesDefaultOn = value
            com.invictus.xmd.preferences.Settings.setSubtitlesDefaultOn(value)
        },
        subtitlesAutoCaptions = subtitlesAutoCaptions,
        onSubtitlesAutoCaptionsChanged = { value ->
            subtitlesAutoCaptions = value
            com.invictus.xmd.preferences.Settings.setSubtitlesAutoCaptions(value)
        },
        moveSbSubsToAdvanced = moveSbSubsToAdvanced,
        onMoveSbSubsToAdvancedChanged = { value ->
            moveSbSubsToAdvanced = value
            com.invictus.xmd.preferences.Settings.setMoveSponsorSubsToAdvanced(value)
        },
        ytDlpInstalled = ytDlpInstalled,
        ytDlpUsingNightly = ytDlpUsingNightly,
        ytDlpVersion = ytDlpVersion,
        ytDlpOpState = ytDlpOpState,
        onInstallOrDeleteClick = {
            if (ytDlpInstalled) {
                com.invictus.xmd.domain.download.YtDlpManager.delete(context)
                Toast.makeText(context, R.string.settings_ytdlp_removed, Toast.LENGTH_SHORT).show()
                refreshYtDlpStatus()
            } else {
                ytDlpOpState = YtDlpOpState.Installing
                scope.launch {
                    val error = withContext(Dispatchers.IO) { com.invictus.xmd.domain.download.YtDlpManager.install(context) }
                    // Show the exact failure reason instead of a generic
                    // message -- install() only unpacks bundled assets, no
                    // network involved, so a guessed "check your
                    // connection" message would usually be wrong.
                    Toast.makeText(
                        context,
                        error?.let { "Install failed: $it" } ?: "yt-dlp installed",
                        Toast.LENGTH_LONG
                    ).show()
                    refreshYtDlpStatus()
                    ytDlpOpState = YtDlpOpState.Idle
                }
            }
        },
        onUpdateClick = {
            ytDlpOpState = YtDlpOpState.Updating
            scope.launch {
                val result = withContext(Dispatchers.IO) { com.invictus.xmd.domain.download.YtDlpManager.update(context) }
                Toast.makeText(
                    context,
                    result?.let { "yt-dlp: $it" } ?: "Update failed — check your connection",
                    Toast.LENGTH_LONG
                ).show()
                refreshYtDlpStatus()
                ytDlpOpState = YtDlpOpState.Idle
            }
        },
        onNightlyToggleClick = {
            val switchingToNightly = !ytDlpUsingNightly
            ytDlpOpState = YtDlpOpState.SwitchingChannel(switchingToNightly)
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    com.invictus.xmd.domain.download.YtDlpManager.switchChannel(context, switchingToNightly)
                }
                Toast.makeText(
                    context,
                    result?.let { "yt-dlp: $it" } ?: "Switch failed — check your connection",
                    Toast.LENGTH_LONG
                ).show()
                refreshYtDlpStatus()
                ytDlpOpState = YtDlpOpState.Idle
            }
        },
    )
}

@Composable
private fun AboutRoute(onLibrariesClick: () -> Unit) {
    val context = LocalContext.current
    // The startup auto-check belongs to MainActivity's controller; this one
    // only serves the manual "Check for updates now" flow and its sheet.
    val updateController = com.invictus.xmd.domain.update.rememberUpdateController(
        context,
        autoCheckOnStart = false,
    )
    val updateState = updateController.state

    // Transient outcomes (up to date / check failed) are toasts, not sheet
    // content, so they don't leave a stale card sitting in Settings.
    LaunchedEffect(updateState) {
        when (updateState) {
            is com.invictus.xmd.domain.update.UpdateState.NoUpdate -> {
                Toast.makeText(context, R.string.about_up_to_date, Toast.LENGTH_SHORT).show()
                updateController.dismissStatus()
            }
            is com.invictus.xmd.domain.update.UpdateState.Error -> {
                // Surface the real reason (HTTP code, rate-limited, timeout...)
                // instead of always blaming "your connection".
                val message = if (updateState.reason != null) {
                    context.getString(R.string.about_update_check_failed_detail, updateState.reason)
                } else {
                    context.getString(R.string.about_update_check_failed)
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                updateController.dismissStatus()
            }
            else -> Unit
        }
    }

    val updateRelease = when (updateState) {
        is com.invictus.xmd.domain.update.UpdateState.Available -> updateState.release
        is com.invictus.xmd.domain.update.UpdateState.ReadyToInstall -> updateState.release
        else -> null
    }
    if (updateRelease != null && updateController.sheetVisible) {
        val isInstallReady = updateState is com.invictus.xmd.domain.update.UpdateState.ReadyToInstall
        com.invictus.xmd.ui.update.UpdateSheet(
            release = updateRelease,
            sizeBytes = updateController.apkSize(updateRelease),
            isDownloading = updateController.isDownloading,
            progress = updateController.downloadProgress,
            isInstallReady = isInstallReady,
            currentVersion = com.invictus.xmd.BuildConfig.VERSION_NAME,
            downloadError = updateController.downloadError,
            onDismiss = { updateController.dismiss() },
            onAction = {
                if (isInstallReady) {
                    updateController.installUpdate(updateRelease)
                } else {
                    updateController.downloadUpdate(updateRelease)
                }
            },
            onIgnore = { updateController.ignoreVersion(updateRelease.tagName) },
        )
    }

    AboutScreen(
        versionText = stringResource(R.string.about_version_format, com.invictus.xmd.BuildConfig.VERSION_NAME),
        onGithubClick = {
            val url = context.getString(R.string.about_github_url)
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        },
        onLibrariesClick = onLibrariesClick,
        autoCheckForUpdates = updateController.autoCheckEnabled,
        onAutoCheckForUpdatesChanged = { updateController.setAutoCheck(it) },
        updateChannel = updateController.updateChannel,
        onUpdateChannelChanged = { updateController.setChannel(it) },
        isCheckingForUpdate = updateState is com.invictus.xmd.domain.update.UpdateState.Loading,
        onCheckForUpdateClick = { updateController.checkForUpdate(manual = true) },
    )
}

/**
 * The open-source libraries Xmd is built on -- split out of AboutRoute so
 * it can be its own NavHost destination (see [LibrariesScreen]), reached
 * via About's "Libraries" action button instead of scrolling to an inline
 * section.
 */
@Composable
private fun LibrariesRoute() {
    val libraries = buildList {
        add("libtorrent4j" to stringResource(R.string.about_credit_libtorrent_desc))
        if (com.invictus.xmd.BuildConfig.HAS_YOUTUBE_SUPPORT) {
            add("yt-dlp (youtubedl-android)" to stringResource(R.string.about_credit_ytdlp_desc))
        }
        add("OkHttp" to stringResource(R.string.about_credit_okhttp_desc))
        add("jsoup" to stringResource(R.string.about_credit_jsoup_desc))
        add("Room" to stringResource(R.string.about_credit_room_desc))
        add("Kotlin Coroutines" to stringResource(R.string.about_credit_coroutines_desc))
        add("Transfer (matan-h)" to stringResource(R.string.about_credit_transfer_desc))
        add("Ktor" to stringResource(R.string.share_credit_ktor_desc))
        add("ZXing" to stringResource(R.string.share_credit_zxing_desc))
    }

    LibrariesScreen(libraries = libraries)
}


/**
 * Title text for the settings header, with two hidden switches: 5 quick taps on Browser show or hide the
 * "Copy debug log" menu entry, 7 on Profile show or hide the verbose log card below GitHub & Sync.
 */
@Composable
private fun SettingsHeaderTitle(text: String, route: String?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var taps by remember(route) { mutableStateOf(0) }
    var lastTap by remember { mutableStateOf(0L) }
    val needed = when (route) {
        Route.BROWSER -> 5
        Route.PROFILE -> 7
        else -> 0
    }
    val modifier = if (needed == 0) Modifier else Modifier.clickable(
        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
        indication = null,
    ) {
        val now = System.currentTimeMillis()
        taps = if (now - lastTap > 1500) 1 else taps + 1
        lastTap = now
        if (taps >= needed) {
            taps = 0
            val message = if (route == Route.PROFILE) toggleVerboseLogCard() else toggleBrowserDebugLog()
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
    Text(text = text, modifier = modifier)
}

private fun toggleBrowserDebugLog(): String {
    val enabled = !com.invictus.xmd.preferences.Settings.browserDebugLogEnabled()
    com.invictus.xmd.preferences.Settings.setBrowserDebugLogEnabled(enabled)
    return if (enabled) "Debug log enabled" else "Debug log hidden"
}

/** Hiding the card also stops logging, so nothing keeps recording where it can't be seen. */
private fun toggleVerboseLogCard(): String {
    val unlocked = !com.invictus.xmd.preferences.Settings.verboseLogUnlocked()
    com.invictus.xmd.preferences.Settings.setVerboseLogUnlocked(unlocked)
    VerboseLogVisibility.shown = unlocked
    if (!unlocked) {
        com.invictus.xmd.preferences.Settings.setVerboseLogEnabled(false)
        com.invictus.xmd.utils.AppLog.setEnabled(false)
    }
    return if (unlocked) "Verbose logging shown below GitHub & Sync" else "Verbose logging off and hidden"
}
