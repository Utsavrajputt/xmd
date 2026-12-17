package com.invictus.xmd.share.server

import android.webkit.MimeTypeMap

object MimeTypes {
    private val EXTRA = mapOf(
        "mkv" to "video/x-matroska", "webm" to "video/webm", "m4a" to "audio/mp4",
        "opus" to "audio/ogg", "flac" to "audio/flac", "apk" to "application/vnd.android.package-archive",
    )

    fun of(name: String): String? {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return null
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: EXTRA[ext]
    }
}
