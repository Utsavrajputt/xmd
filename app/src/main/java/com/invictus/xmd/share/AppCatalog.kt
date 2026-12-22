package com.invictus.xmd.share

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The apps this phone can hand out over Transfer: the ones the user installed (plus system apps the
 * user has updated, like Chrome) that have a launcher icon. Nothing else is ever listed or served, so
 * a package name sent by a browser can't be used to pull a system or hidden app.
 */
class AppCatalog(context: Context) {
    private val pm: PackageManager = context.applicationContext.packageManager
    private val icons = ConcurrentHashMap<String, ByteArray>()

    class Entry(
        val pkg: String,
        val name: String,
        val version: String,
        /** Total bytes of the base APK and every split. */
        val size: Long,
        /** Number of split APKs next to the base one (0 for a plain app). */
        val splits: Int,
        val updated: Long,
    )

    /** Every shareable app, A to Z. */
    fun list(): List<Entry> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val seen = HashSet<String>()
        val out = ArrayList<Entry>()
        for (ri in pm.queryIntentActivities(launcher, 0)) {
            val ai = ri.activityInfo?.applicationInfo ?: continue
            if (!isShareable(ai.flags) || !seen.add(ai.packageName)) continue
            entryOf(ai)?.let { out.add(it) }
        }
        return sortByName(out)
    }

    /** The app for [pkg] if it may be shared, otherwise null. */
    fun find(pkg: String): Entry? {
        val ai = appInfo(pkg) ?: return null
        return entryOf(ai)
    }

    /** Base APK first, then the splits. Null when [pkg] isn't shareable. */
    fun files(pkg: String): List<File>? {
        val ai = appInfo(pkg) ?: return null
        return apkFiles(ai).takeIf { it.isNotEmpty() && it.all { f -> f.isFile && f.canRead() } }
    }

    /** A small PNG of the launcher icon, or null if it can't be drawn. */
    fun icon(pkg: String): ByteArray? {
        val entry = find(pkg) ?: return null
        val key = "$pkg:${entry.updated}"
        icons[key]?.let { return it }
        return runCatching {
            val d = pm.getApplicationIcon(pkg)
            val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, ICON_PX, ICON_PX)
            d.draw(Canvas(bmp))
            val bytes = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            bmp.recycle()
            bytes
        }.getOrNull()?.also {
            if (icons.size > MAX_CACHED_ICONS) icons.clear()
            icons[key] = it
        }
    }

    private fun appInfo(pkg: String): ApplicationInfo? {
        if (pkg.isEmpty() || pkg.length > 255) return null
        val ai = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return null
        if (!isShareable(ai.flags) || pm.getLaunchIntentForPackage(pkg) == null) return null
        return ai
    }

    private fun entryOf(ai: ApplicationInfo): Entry? {
        val files = apkFiles(ai)
        if (files.isEmpty()) return null
        val pi = runCatching { pm.getPackageInfo(ai.packageName, 0) }.getOrNull()
        return Entry(
            pkg = ai.packageName,
            name = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(ai.packageName).ifBlank { ai.packageName },
            version = pi?.versionName.orEmpty(),
            size = files.sumOf { it.length() },
            splits = files.size - 1,
            updated = pi?.lastUpdateTime ?: 0L,
        )
    }

    private fun apkFiles(ai: ApplicationInfo): List<File> =
        buildList {
            ai.sourceDir?.let { add(File(it)) }
            ai.splitSourceDirs?.forEach { add(File(it)) }
        }

    companion object {
        private const val ICON_PX = 96
        private const val MAX_CACHED_ICONS = 400
        const val APK_MIME = "application/vnd.android.package-archive"

        /** Installed by the user, or a system app the user has since updated. Plain system apps are never shared. */
        fun isShareable(flags: Int): Boolean =
            (flags and ApplicationInfo.FLAG_SYSTEM) == 0 || (flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

        fun sortByName(apps: List<Entry>): List<Entry> =
            apps.sortedWith(compareBy<Entry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.pkg })

        /** Name of the file a browser saves: `Name-1.2.3.apk`, or `.zip` when the app has splits. */
        fun downloadName(name: String, version: String, split: Boolean): String {
            val clean = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifEmpty { "app" }
            val v = version.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}\\s]"), "_")
            return clean + (if (v.isNotEmpty()) "-$v" else "") + if (split) ".zip" else ".apk"
        }
    }
}
