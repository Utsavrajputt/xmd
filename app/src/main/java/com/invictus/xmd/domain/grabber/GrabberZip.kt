package com.invictus.xmd.domain.grabber

import android.app.NotificationManager
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.invictus.xmd.R
import com.invictus.xmd.Xmd
import com.invictus.xmd.domain.download.ItemStatus
import com.invictus.xmd.repository.QueueRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Optional "pack into one .zip" for Site-grabber batches. The files are downloaded normally by
 * the queue; once every member of a batch has finished (or failed), the finished ones are zipped
 * next to each other. Batches are stored in prefs so a restart doesn't lose a pending zip.
 */
object GrabberZip {

    private const val PREFS = "grabber_zip"
    private const val KEY = "batches"
    private val lock = Any()
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())

    // Already-compressed media: store, don't waste CPU deflating.
    private val STORED_EXT = setOf(
        "zip", "rar", "7z", "gz", "tgz", "bz2", "xz", "jpg", "jpeg", "png", "webp", "gif", "avif",
        "mp4", "mkv", "webm", "mov", "m4v", "mp3", "m4a", "aac", "ogg", "opus", "flac", "apk", "docx", "xlsx", "pptx", "epub",
    )

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        scope.launch {
            QueueRepository.items.collectLatest { check(it) }
        }
    }

    /** Registers a batch whose queue items (by id) should be zipped to [zipName] when all finish. */
    fun register(context: Context, zipName: String, deleteOriginals: Boolean, itemIds: List<String>) {
        if (itemIds.isEmpty()) return
        if (!::app.isInitialized) app = context.applicationContext
        val obj = JSONObject()
            .put("name", safeName(zipName))
            .put("del", deleteOriginals)
            .put("ids", JSONArray(itemIds))
        synchronized(lock) {
            val arr = load()
            arr.put(obj)
            save(arr)
        }
    }

    fun safeName(raw: String): String {
        val base = raw.trim().removeSuffix(".zip").replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim('.', ' ')
        return (base.ifEmpty { "grabbed" }.take(80)) + ".zip"
    }

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun load(): JSONArray = runCatching { JSONArray(prefs().getString(KEY, "[]")) }.getOrDefault(JSONArray())
    private fun save(arr: JSONArray) { prefs().edit().putString(KEY, arr.toString()).apply() }

    private fun check(items: List<com.invictus.xmd.database.entities.QueueItem>) {
        val ready = ArrayList<JSONObject>()
        synchronized(lock) {
            val arr = load()
            if (arr.length() == 0) return
            val byId = items.associateBy { it.id }
            val keep = JSONArray()
            for (i in 0 until arr.length()) {
                val b = arr.getJSONObject(i)
                val ids = (0 until b.getJSONArray("ids").length()).map { b.getJSONArray("ids").getString(it) }
                val members = ids.mapNotNull { byId[it] }
                val allTerminal = members.all { it.status == ItemStatus.DONE || it.status == ItemStatus.FAILED }
                if (allTerminal) ready += b else keep.put(b)
            }
            if (ready.isEmpty()) return
            save(keep)
        }
        for (b in ready) runCatching { pack(b, items) }
    }

    private fun pack(b: JSONObject, items: List<com.invictus.xmd.database.entities.QueueItem>) {
        val byId = items.associateBy { it.id }
        val ids = (0 until b.getJSONArray("ids").length()).map { b.getJSONArray("ids").getString(it) }
        val done = ids.mapNotNull { byId[it] }
            .filter { it.status == ItemStatus.DONE && !it.filePath.isNullOrBlank() && File(it.filePath!!).isFile }
        if (done.isEmpty()) return
        val files = done.map { File(it.filePath!!) }
        val dir = commonParent(files)
        var out = File(dir, b.getString("name"))
        var n = 1
        while (out.exists()) { out = File(dir, b.getString("name").removeSuffix(".zip") + "_$n.zip"); n++ }

        val used = HashSet<String>()
        try {
            ZipOutputStream(BufferedOutputStream(out.outputStream(), 1 shl 16)).use { zos ->
                for (f in files) {
                    var entry = f.name
                    var k = 1
                    while (!used.add(entry.lowercase())) {
                        entry = f.nameWithoutExtension + "_$k" + (if (f.extension.isNotEmpty()) "." + f.extension else "")
                        k++
                    }
                    zos.setLevel(if (f.extension.lowercase() in STORED_EXT) Deflater.NO_COMPRESSION else Deflater.DEFAULT_COMPRESSION)
                    zos.putNextEntry(ZipEntry(entry).apply { time = f.lastModified() })
                    f.inputStream().use { it.copyTo(zos, 1 shl 16) }
                    zos.closeEntry()
                }
            }
        } catch (e: Exception) {
            runCatching { out.delete() }
            notify(app.getString(R.string.grabber_zip_failed), null)
            return
        }

        if (b.optBoolean("del")) {
            done.forEachIndexed { i, it ->
                runCatching { files[i].delete() }
                QueueRepository.removeItem(it.id)
            }
            MediaScannerConnection.scanFile(app, (files.map { it.absolutePath } + out.absolutePath).toTypedArray(), null, null)
        } else {
            MediaScannerConnection.scanFile(app, arrayOf(out.absolutePath), null, null)
        }
        notify(app.getString(R.string.grabber_zip_done, out.name, files.size), out)
    }

    private fun commonParent(files: List<File>): File {
        var common = files.first().parentFile ?: return files.first()
        for (f in files.drop(1)) {
            while (common.absolutePath.let { p -> !(f.absolutePath.startsWith("$p/")) }) {
                common = common.parentFile ?: return common
            }
        }
        return common
    }

    private fun notify(text: String, file: File?) {
        main.post { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
        runCatching {
            val nm = app.getSystemService(NotificationManager::class.java)
            val n = NotificationCompat.Builder(app, Xmd.DOWNLOAD_COMPLETE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(app.getString(R.string.grabber_title))
                .setContentText(text)
                .setAutoCancel(true)
                .build()
            nm.notify(("zip" + (file?.name ?: "err")).hashCode(), n)
        }
    }
}
