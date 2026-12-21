package com.invictus.xmd.share

import com.invictus.xmd.share.server.ApprovalManager
import com.invictus.xmd.share.storage.FileStorageAdapter
import com.invictus.xmd.share.storage.Mount
import com.invictus.xmd.share.storage.MultiRootStorage
import com.invictus.xmd.share.storage.StorageError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MultiFolderTest {
    private fun tmp(): File = java.nio.file.Files.createTempDirectory("xmd").toFile()

    /** Two folders: "Xmd" (a.txt) and "Movies" (clips/b.mp4). */
    private fun storage(): Pair<MultiRootStorage, Map<String, File>> {
        val xmd = tmp().also { File(it, "a.txt").writeText("aaa") }
        val movies = tmp().also { File(it, "clips").mkdirs(); File(it, "clips/b.mp4").writeText("bbbb") }
        val s = MultiRootStorage(
            listOf(
                Mount("Xmd", xmd, FileStorageAdapter(xmd)),
                Mount("Movies", movies, FileStorageAdapter(movies)),
            ),
        )
        return s to mapOf("Xmd" to xmd, "Movies" to movies)
    }

    private fun kind(block: () -> Unit): StorageError.Kind? =
        try { block(); null } catch (e: StorageError) { e.kind }

    @Test fun root_lists_every_folder() {
        val (s, _) = storage()
        assertEquals(listOf("Xmd", "Movies"), s.list("").map { it.name })
        assertTrue(s.list("").all { it.isDir })
        assertEquals("Xmd", s.primary)
    }

    @Test fun paths_route_into_a_folder_and_come_back_prefixed() {
        val (s, _) = storage()
        assertEquals(listOf("Movies/clips"), s.list("Movies").map { it.path })
        assertEquals(listOf("Movies/clips/b.mp4"), s.list("Movies/clips").map { it.path })
        assertEquals("b.mp4", s.stat("Movies/clips/b.mp4")?.name)
        assertEquals(4L, s.stat("Movies/clips/b.mp4")?.size)
        assertEquals("Movies", s.stat("Movies")?.name)
        assertEquals("bbbb", s.openRead("Movies/clips/b.mp4", 0).use { String(it.readBytes()) })
        assertEquals(setOf("Xmd/a.txt", "Movies/clips/b.mp4"), s.walk("").toSet())
        assertEquals("b.mp4", s.fileOf("Movies/clips/b.mp4").name)
        assertNull(s.stat("Nope/x"))
        assertEquals(StorageError.Kind.NOT_FOUND, kind { s.list("Nope") })
        assertEquals(StorageError.Kind.INVALID, kind { s.list("../x") })
    }

    @Test fun the_folders_themselves_cannot_be_changed() {
        val (s, _) = storage()
        assertEquals(StorageError.Kind.INVALID, kind { s.mkdir("New") })
        assertEquals(StorageError.Kind.INVALID, kind { s.mkdir("Movies") })
        assertEquals(StorageError.Kind.INVALID, kind { s.rename("Movies", "Films") })
        assertEquals(StorageError.Kind.INVALID, kind { s.delete("Movies") })
        assertEquals(StorageError.Kind.INVALID, kind { s.delete("") })
        s.ensureDir("Movies") // already there: fine
        s.ensureDir("Movies/new/deeper")
        assertTrue(s.stat("Movies/new/deeper")!!.isDir)
    }

    @Test fun nothing_moves_between_folders() {
        val (s, _) = storage()
        assertEquals(StorageError.Kind.INVALID, kind { s.move("Xmd/a.txt", "Movies") })
        // Inside one folder a move works and keeps the folder prefix.
        assertEquals("Xmd/sub/a.txt", s.run { ensureDir("Xmd/sub"); move("Xmd/a.txt", "Xmd/sub") })
    }

    @Test fun uploads_without_a_folder_go_to_the_first_one() {
        val (s, dirs) = storage()
        val t = s.beginWrite("", "new.txt", false)
        t.output.write("hi".toByteArray())
        assertEquals("Xmd/new.txt", t.commit())
        assertTrue(File(dirs.getValue("Xmd"), "new.txt").isFile)
    }

    @Test fun folder_names_are_safe_and_unique() {
        fun f(label: String) = SharedFolder("id-$label", label, File("/x/$label"), false)
        val names = SharedFolders.mountNames(listOf(f("Movies"), f("movies"), f(".hidden"), f("a/b"), f(""))).map { it.first }
        assertEquals(listOf("Movies", "movies (2)", "hidden", "a_b", "Folder"), names)
    }

    @Test fun picker_ids_become_real_paths() {
        val primary = File("/storage/emulated/0")
        assertEquals(File("/storage/emulated/0/Movies/Clips"), SharedFolders.fileForDocId("primary:Movies/Clips", primary))
        assertEquals(primary, SharedFolders.fileForDocId("primary:", primary))
        assertEquals(File("/storage/1A2B-3C4D/Videos"), SharedFolders.fileForDocId("1A2B-3C4D:Videos", primary))
        assertNull(SharedFolders.fileForDocId("primary:../etc", primary))
        assertNull(SharedFolders.fileForDocId(":x", primary))
    }

    @Test fun a_blocked_device_is_refused_without_a_prompt() = runBlocking {
        val m = ApprovalManager(timeoutMs = 5_000)
        m.block("10.0.0.9")
        assertEquals(ApprovalManager.Verdict.DENIED, m.await("10.0.0.9"))
        assertTrue(m.pending.value.isEmpty())
        assertEquals(listOf("10.0.0.9"), m.blocked.value)
        m.allow("10.0.0.5")
        m.block("10.0.0.5") // blocking drops an existing approval
        assertTrue(m.approved.value.isEmpty())
        m.unblock("10.0.0.9")
        assertTrue(m.blocked.value.contains("10.0.0.5") && "10.0.0.9" !in m.blocked.value)
        m.clear()
        assertTrue(m.blocked.value.isEmpty())
    }
}
