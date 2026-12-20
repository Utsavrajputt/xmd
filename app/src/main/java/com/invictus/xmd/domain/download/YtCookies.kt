package com.invictus.xmd.domain.download

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * The cookies.txt (Netscape format) the user imported for yt-dlp, for age-restricted or
 * login-only videos. Kept in the app's no-backup folder so it never lands in a cloud backup,
 * and handed to yt-dlp with --cookies.
 */
object YtCookies {
    private const val FILE_NAME = "ytdlp-cookies.txt"
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val HEADER = "# Netscape HTTP Cookie File"

    fun file(context: Context): File = File(context.noBackupFilesDir, FILE_NAME)

    fun isImported(context: Context): Boolean = file(context).let { it.isFile && it.length() > 0 }

    /** The file to pass to yt-dlp, or null when nothing was imported. */
    fun activeFile(context: Context): File? = file(context).takeIf { it.isFile && it.length() > 0 }

    /** Copies the picked file in. Returns false when it is unreadable or not a cookies.txt. */
    fun importFrom(context: Context, uri: Uri): Boolean = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > MAX_BYTES) return false
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: return false
        if (bytes.isEmpty()) return false
        val text = String(bytes, Charsets.UTF_8)
        // A cookie line has 7 tab-separated fields; "#HttpOnly_" lines are cookies too.
        val hasCookie = text.lineSequence().any { raw ->
            val line = raw.trim().removePrefix("#HttpOnly_")
            line.isNotEmpty() && !line.startsWith("#") && line.split('\t').size >= 7
        }
        if (!hasCookie) return false
        // yt-dlp rejects a cookie file without the Netscape header line.
        val body = if (text.trimStart().startsWith("# Netscape HTTP Cookie File") ||
            text.trimStart().startsWith("# HTTP Cookie File")
        ) text else "$HEADER\n$text"
        file(context).writeText(body)
        true
    }.getOrDefault(false)

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }
}
