package com.invictus.xmd.domain.storage

import java.io.File

/** Picks which downloaded files a category "Clear" may delete. Pure file logic, unit tested. */
object DownloadCleanup {

    /** Working files of a download that may still be resumed. */
    private fun isPartial(name: String): Boolean =
        name.contains(".xmd.part") || name.contains(".xmdparts") ||
            name.endsWith(".part") || name.endsWith(".ytdl") || name.endsWith(".aria2")

    /**
     * @param files candidates of one category.
     * @param trackedPaths paths of finished downloads (a file, or a torrent's folder).
     * @param onlyTracked true when the save folder is one the user picked: it may hold their own
     *   files, so only what XMD itself downloaded is touched.
     * @param keepPaths saved statuses and the targets of unfinished downloads.
     * @param keepNames names of unfinished downloads (file or torrent folder).
     */
    fun deletable(
        root: File,
        files: List<File>,
        trackedPaths: Set<String>,
        onlyTracked: Boolean,
        keepPaths: Set<String>,
        keepNames: Set<String>,
    ): List<File> {
        val rootPath = root.absolutePath
        return files.filter { file ->
            val path = file.absolutePath
            // The file itself and every folder between it and the save root.
            val chain = generateSequence(file.absoluteFile) { it.parentFile }
                .takeWhile { it.path != rootPath }
                .toList()
            !isPartial(file.name) &&
                path.startsWith(rootPath + File.separator) &&
                chain.none { it.path in keepPaths || it.name in keepNames } &&
                (!onlyTracked || chain.any { it.path in trackedPaths })
        }
    }
}
