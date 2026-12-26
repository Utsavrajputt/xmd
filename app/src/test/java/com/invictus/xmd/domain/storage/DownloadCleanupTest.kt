package com.invictus.xmd.domain.storage

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class DownloadCleanupTest {

    private val root = File("/s/Xmd")
    private val files = listOf(
        "/s/Xmd/Videos/done.mp4",
        "/s/Xmd/Videos/manual.mp4",
        "/s/Xmd/Videos/running.mp4",
        "/s/Xmd/Videos/x.mp4.dl-1.xmd.part",
        "/s/Xmd/Torrents/busy/a.mp4",
        "/s/Xmd/Status/saved.mp4",
        "/s/Xmd/Torrents/pack/b.mp4",
    ).map(::File)

    private fun pick(onlyTracked: Boolean) = DownloadCleanup.deletable(
        root = root,
        files = files,
        trackedPaths = setOf("/s/Xmd/Videos/done.mp4", "/s/Xmd/Torrents/pack"),
        onlyTracked = onlyTracked,
        keepPaths = setOf("/s/Xmd/Status/saved.mp4"),
        keepNames = setOf("running.mp4", "busy"),
    ).map { it.name }

    @Test
    fun ownFolderClearsEverythingThatIsNotProtected() {
        assertEquals(listOf("done.mp4", "manual.mp4", "b.mp4"), pick(onlyTracked = false))
    }

    @Test
    fun userPickedFolderOnlyClearsXmdDownloads() {
        assertEquals(listOf("done.mp4", "b.mp4"), pick(onlyTracked = true))
    }
}
