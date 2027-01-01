package com.invictus.xmd

import android.app.Activity
import android.app.Application
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.invictus.xmd.domain.browser.AdBlocker
import com.invictus.xmd.preferences.Settings
import com.invictus.xmd.repository.BookmarkRepository
import com.invictus.xmd.repository.HistoryRepository
import com.invictus.xmd.repository.QueueRepository
import com.invictus.xmd.repository.ShortcutRepository
import com.invictus.xmd.utils.FaviconLoader
import com.invictus.xmd.utils.GithubAvatarLoader

class Xmd : Application(), Application.ActivityLifecycleCallbacks {

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(com.invictus.xmd.utils.AppLocale.wrap(base))
    }

    companion object {
        const val DOWNLOAD_CHANNEL_ID = "ff_downloads"
        const val DOWNLOAD_COMPLETE_CHANNEL_ID = "ff_downloads_complete"
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Lets "System" theme mode follow the phone's dark/light switch while the app is open.
        Settings.onSystemConfigurationChanged(newConfig.uiMode)
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(this)
        Settings.init(this)
        // Early, so a crash during the rest of start-up is caught too.
        com.invictus.xmd.utils.AppLog.init(
            java.io.File(filesDir, "logs"),
            Settings.verboseLogEnabled(),
            com.invictus.xmd.utils.verboseLogHeader(),
        )
        AdBlocker.init(this)
        // Loads the previously-persisted queue from disk so it survives
        // process restart (see QueueRepository's persistence docs).
        QueueRepository.init(this)
        ShortcutRepository.init(this)
        BookmarkRepository.init(this)
        com.invictus.xmd.domain.account.AccountManager.init(this)
        com.invictus.xmd.domain.download.PartialFileCleaner.init(this)
        com.invictus.xmd.domain.account.GistSync.init(this)
        com.invictus.xmd.domain.grabber.GrabberZip.init(this)
        com.invictus.xmd.domain.account.SyncScheduler.init(this)
        HistoryRepository.init(this)
        FaviconLoader.init(this)
        GithubAvatarLoader.init(this)
        // Keep the home-screen widget's active count / speed live (throttled inside refresh()).
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default).launch {
            QueueRepository.items.collectLatest {
                runCatching { com.invictus.xmd.ui.quickadd.DownloadWidgetProvider.refresh(this@Xmd) }
                // Trailing refresh so the final state isn't lost to the throttle.
                kotlinx.coroutines.delay(2100)
                runCatching { com.invictus.xmd.ui.quickadd.DownloadWidgetProvider.refresh(this@Xmd, force = true) }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                DOWNLOAD_CHANNEL_ID,
                getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.download_channel_description)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
            // Separate, louder channel: the progress channel above is LOW
            // (silent), which is right for a live bar but would make "done" easy to miss.
            manager.createNotificationChannel(
                NotificationChannel(
                    DOWNLOAD_COMPLETE_CHANNEL_ID,
                    getString(R.string.download_complete_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = getString(R.string.download_complete_channel_description)
                    setShowBadge(true)
                }
            )
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        if (activity.javaClass.name.contains("leakcanary", ignoreCase = true)) {
            val rootView = activity.findViewById<View>(android.R.id.content)
            rootView?.let { view ->
                ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
                    val statusBarInsets = insets.getInsets(WindowInsetsCompat.Type.statusBars())
                    val navBarInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
                    v.setPadding(
                        v.paddingLeft,
                        statusBarInsets.top,
                        v.paddingRight,
                        navBarInsets.bottom,
                    )
                    insets
                }
            }
        }
    }

    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityResumed(activity: Activity) {
        // The UI size changed in Settings while this screen was behind it: rebuild at the new size.
        com.invictus.xmd.utils.AppUiScale.recreateIfStale(activity)
    }
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
