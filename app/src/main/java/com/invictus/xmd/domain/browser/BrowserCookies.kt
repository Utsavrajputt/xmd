package com.invictus.xmd.domain.browser

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.webkit.CookieManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Export / import of the in-app browser's cookies as cookies.txt.
 *
 * CookieManager can't list cookies (nor their domain / expiry), so export reads a copy of
 * WebView's own cookie database. That layout is Chromium's, not a public API: if a WebView
 * update changes it, export fails with a message instead of writing a partial file.
 * Import only uses CookieManager.
 */
object BrowserCookies {
    private const val MAX_IMPORT_BYTES = 5 * 1024 * 1024
    /** Seconds between 1601-01-01 (Chromium's epoch) and 1970-01-01. */
    private const val CHROMIUM_EPOCH_OFFSET = 11_644_473_600L

    /** Writes the cookies of [host] (all cookies when null) to [target]; returns how many. */
    suspend fun export(context: Context, target: Uri, host: String?): Int {
        withContext(Dispatchers.IO) { CookieManager.getInstance().flush() }
        return withContext(Dispatchers.IO) {
            val cookies = read(context).filter { host == null || CookieText.matchesHost(it.domain, host) }
            if (cookies.isNotEmpty()) {
                val stream = context.contentResolver.openOutputStream(target, "wt")
                    ?: throw IOException("Cannot open the file")
                stream.use { it.write(CookieText.write(cookies).toByteArray()) }
            }
            cookies.size
        }
    }

    /** Adds the cookies in [source] to the browser; returns how many WebView accepted. */
    suspend fun import(context: Context, source: Uri): Int {
        val cookies = withContext(Dispatchers.IO) {
            val bytes = context.contentResolver.openInputStream(source)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > MAX_IMPORT_BYTES) throw IOException("File too large")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            } ?: throw IOException("Cannot open the file")
            CookieText.parse(String(bytes, Charsets.UTF_8), System.currentTimeMillis() / 1000)
        }
        var accepted = 0
        withContext(Dispatchers.Main) {
            val manager = CookieManager.getInstance()
            // An open incognito tab leaves cookies switched off; switch on for the import only.
            val wasAccepting = manager.acceptCookie()
            manager.setAcceptCookie(true)
            try {
                for (cookie in cookies) {
                    val (url, header) = CookieText.toSetCookie(cookie)
                    val ok = suspendCoroutine { cont -> manager.setCookie(url, header) { cont.resume(it == true) } }
                    if (ok) accepted++
                }
            } finally {
                manager.setAcceptCookie(wasAccepting)
            }
        }
        withContext(Dispatchers.IO) { CookieManager.getInstance().flush() }
        return accepted
    }

    private fun read(context: Context): List<CookieEntry> {
        val dataDir = File(context.applicationInfo.dataDir)
        val source = listOf("app_webview/Default/Cookies", "app_webview/Cookies")
            .map { File(dataDir, it) }
            .firstOrNull { it.isFile }
            ?: throw IOException("Cookie database not found")
        // Work on a private copy so the live database is never touched.
        val tmp = File(context.cacheDir, "cookie-export").apply { deleteRecursively(); mkdirs() }
        try {
            listOf("", "-wal", "-journal").forEach { suffix ->
                val from = File(source.path + suffix)
                if (from.isFile) from.copyTo(File(tmp, "Cookies$suffix"), overwrite = true)
            }
            val db = SQLiteDatabase.openDatabase(File(tmp, "Cookies").path, null, SQLiteDatabase.OPEN_READWRITE)
            return db.use { it.rawQuery("SELECT * FROM cookies", null).use(::readRows) }
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun readRows(c: Cursor): List<CookieEntry> {
        fun column(name: String) = c.getColumnIndexOrThrow(name)
        val host = column("host_key")
        val name = column("name")
        val value = column("value")
        val path = column("path")
        val expires = column("expires_utc")
        val secure = column("is_secure")
        val httpOnly = column("is_httponly")
        val encrypted = c.getColumnIndex("encrypted_value")
        val partition = c.getColumnIndex("top_frame_site_key")
        val now = System.currentTimeMillis() / 1000
        var unreadable = 0
        val out = ArrayList<CookieEntry>()
        while (c.moveToNext()) {
            // Partitioned (CHIPS) cookies can't be expressed in cookies.txt.
            if (partition >= 0 && !c.getString(partition).isNullOrEmpty()) continue
            val text = c.getString(value).orEmpty()
            if (text.isEmpty() && encrypted >= 0 && (c.getBlob(encrypted)?.size ?: 0) > 0) {
                unreadable++
                continue
            }
            val micros = c.getLong(expires)
            val seconds = if (micros == 0L) 0L else micros / 1_000_000 - CHROMIUM_EPOCH_OFFSET
            if (micros != 0L && seconds < now) continue
            out += CookieEntry(
                domain = c.getString(host),
                path = c.getString(path),
                secure = c.getInt(secure) != 0,
                httpOnly = c.getInt(httpOnly) != 0,
                expires = seconds,
                name = c.getString(name),
                value = text,
            )
        }
        if (out.isEmpty() && unreadable > 0) throw IOException("This WebView encrypts its cookies")
        return out
    }
}
