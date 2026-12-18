package com.invictus.xmd.share.receive

import com.invictus.xmd.share.storage.PathGuard

/** Where a file uploaded without an explicit folder is saved. */
enum class ReceiveMode {
    /** One "Received" folder inside the downloads directory. */
    FOLDER,
    /** The folder of the category XMD would give the file (Videos, Audio, ...). */
    CATEGORIES;

    companion object {
        fun parse(value: String?): ReceiveMode = entries.firstOrNull { it.name == value } ?: FOLDER
    }
}

object ReceiveLocation {
    const val FOLDER_NAME = "Received"

    /**
     * Relative folder (inside the shared root) for an incoming file.
     * An explicit folder chosen by the client always wins; otherwise the user's setting decides.
     * [categoryFolder] is the folder name XMD's classifier gives this file, if any.
     */
    fun dirFor(requestedDir: String, mode: ReceiveMode, categoryFolder: String?): String {
        if (requestedDir.isNotEmpty()) return requestedDir
        return when (mode) {
            ReceiveMode.FOLDER -> FOLDER_NAME
            ReceiveMode.CATEGORIES -> PathGuard.normalize(categoryFolder)?.takeIf { it.isNotEmpty() } ?: FOLDER_NAME
        }
    }
}
