package com.invictus.xmd.domain.download

import android.content.Context
import java.io.File

/**
 * TEMPORARY debug helper: keeps the per-phase timing log of each yt-dlp download in a small
 * text file (one per download id) so the Details dialog can show it ("Took" row -> tap).
 * Files only, no database change. Delete this file (and its two callers) once the slow
 * "Connecting & preparing..." step has been found.
 */
object DownloadTimingStore {
    private const val DIR = "ytdlp_timing"
    private const val KEEP = 30

    private fun dir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }

    private fun fileFor(context: Context, id: String): File =
        File(dir(context), id.filter { it.isLetterOrDigit() || it == '-' || it == '_' } + ".txt")

    fun save(context: Context, id: String, text: String) {
        runCatching {
            fileFor(context, id).writeText(text)
            dir(context).listFiles()
                ?.sortedByDescending { it.lastModified() }
                ?.drop(KEEP)
                ?.forEach { it.delete() }
        }
    }

    fun read(context: Context, id: String): String? =
        runCatching { fileFor(context, id).takeIf { it.isFile }?.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
}
