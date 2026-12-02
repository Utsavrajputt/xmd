package com.invictus.xmd.ui.quickadd

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.invictus.xmd.R
import com.invictus.xmd.domain.download.ItemStatus
import com.invictus.xmd.repository.QueueRepository
import com.invictus.xmd.ui.MainActivity
import com.invictus.xmd.utils.formatSpeed

/** Home-screen widget: a Paste button (opens Add Download with the clipboard link) plus live active count / speed. */
class DownloadWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { manager.updateAppWidget(it, build(context)) }
    }

    companion object {
        private var lastPushMs = 0L

        fun hasWidgets(context: Context): Boolean =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, DownloadWidgetProvider::class.java)).isNotEmpty()

        /** Throttled refresh, safe to call on every queue change. */
        fun refresh(context: Context, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastPushMs < 2000L) return
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, DownloadWidgetProvider::class.java))
            if (ids.isEmpty()) return
            lastPushMs = now
            val views = build(context)
            ids.forEach { manager.updateAppWidget(it, views) }
        }

        private fun build(context: Context): RemoteViews {
            val items = QueueRepository.current()
            val active = items.filter { it.status == ItemStatus.DOWNLOADING }
            val queued = items.count { it.status == ItemStatus.READY || it.status == ItemStatus.PENDING || it.status == ItemStatus.RESOLVING }
            val speed = active.sumOf { it.speedBps }
            val (title, subtitle) = when {
                active.isNotEmpty() -> context.resources.getQuantityString(R.plurals.widget_downloading, active.size, active.size) to
                    formatSpeed(speed) + if (queued > 0) " · " + context.getString(R.string.widget_queued, queued) else ""
                queued > 0 -> context.getString(R.string.widget_queued, queued) to context.getString(R.string.widget_tap_to_paste)
                else -> context.getString(R.string.widget_idle) to context.getString(R.string.widget_tap_to_paste)
            }
            val views = RemoteViews(context.packageName, R.layout.widget_downloads)
            views.setTextViewText(R.id.widget_title, title)
            views.setTextViewText(R.id.widget_subtitle, subtitle)

            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            views.setOnClickPendingIntent(
                R.id.widget_paste,
                PendingIntent.getActivity(context, 1, QuickAddTileService.quickAddIntent(context), flags),
            )
            val open = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_DOWNLOADS, true)
            val openPi = PendingIntent.getActivity(context, 2, open, flags)
            views.setOnClickPendingIntent(R.id.widget_root, openPi)
            views.setOnClickPendingIntent(R.id.widget_texts, openPi)
            return views
        }
    }
}
