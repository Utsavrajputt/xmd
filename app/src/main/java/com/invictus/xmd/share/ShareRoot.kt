package com.invictus.xmd.share

import com.invictus.xmd.share.storage.PathGuard
import java.io.File

/** Which folder Transfer shares: the downloads directory, or one subfolder of it. */
object ShareRoot {
    /**
     * [subfolder] is a single relative path chosen from [listSubfolders]. Anything that doesn't
     * normalise to a plain relative path (".." tricks, absolute paths) falls back to [base].
     */
    fun resolve(base: File, subfolder: String): File {
        if (subfolder.isEmpty()) return base
        val clean = PathGuard.normalize(subfolder)
        if (clean.isNullOrEmpty()) return base
        return File(base, clean)
    }

    /** Immediate, visible subfolders of [base], sorted case-insensitively. */
    fun listSubfolders(base: File): List<String> =
        base.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
            ?.map { it.name }
            ?.sortedBy { it.lowercase() }
            .orEmpty()

    /** Label shown in the UI: "Downloads dir name" or "dir/sub". */
    fun label(base: File, subfolder: String): String {
        val clean = if (subfolder.isEmpty()) "" else PathGuard.normalize(subfolder).orEmpty()
        return if (clean.isEmpty()) base.name else base.name + "/" + clean
    }
}
