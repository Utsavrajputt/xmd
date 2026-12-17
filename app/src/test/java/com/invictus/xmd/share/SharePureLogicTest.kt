package com.invictus.xmd.share

import com.invictus.xmd.share.server.PasswordHasher
import com.invictus.xmd.share.server.PasswordStore
import com.invictus.xmd.share.server.RangeParser
import com.invictus.xmd.share.server.ShareHttp
import com.invictus.xmd.share.server.ShareSecurity
import com.invictus.xmd.share.storage.FileStorageAdapter
import com.invictus.xmd.share.storage.PathGuard
import com.invictus.xmd.share.storage.StorageError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

class SharePureLogicTest {

    // ---- PathGuard
    @Test fun pathGuard_accepts_normal_paths() {
        assertEquals("", PathGuard.normalize(null))
        assertEquals("", PathGuard.normalize(""))
        assertEquals("Videos/a b.mkv", PathGuard.normalize("Videos/a b.mkv"))
        assertEquals("a/b", PathGuard.normalize("a//b/"))
    }

    @Test fun pathGuard_rejects_bad_paths() {
        for (bad in listOf("/etc/passwd", "../x", "a/../b", "a/./b", "a\\b", ".hidden", "a/.part-1.tmp", "a\u0000b", "a\nb")) {
            assertNull("should reject: $bad", PathGuard.normalize(bad))
        }
    }

    // ---- RangeParser
    @Test fun range_cases() {
        assertEquals(RangeParser.Result.None, RangeParser.parse(null, 100))
        assertEquals(RangeParser.Result.None, RangeParser.parse("items=0-5", 100))
        assertEquals(RangeParser.Result.None, RangeParser.parse("bytes=0-5,10-20", 100))
        assertEquals(RangeParser.Result.None, RangeParser.parse("bytes=abc-", 100))
        assertEquals(RangeParser.Result.Partial(0, 9), RangeParser.parse("bytes=0-9", 100))
        assertEquals(RangeParser.Result.Partial(50, 99), RangeParser.parse("bytes=50-", 100))
        assertEquals(RangeParser.Result.Partial(90, 99), RangeParser.parse("bytes=-10", 100))
        assertEquals(RangeParser.Result.Partial(0, 99), RangeParser.parse("bytes=-500", 100))
        assertEquals(RangeParser.Result.Partial(10, 99), RangeParser.parse("bytes=10-5000", 100))
        assertEquals(RangeParser.Result.Unsatisfiable, RangeParser.parse("bytes=100-", 100))
        assertEquals(RangeParser.Result.Unsatisfiable, RangeParser.parse("bytes=9-3", 100))
        assertEquals(RangeParser.Result.Unsatisfiable, RangeParser.parse("bytes=-0", 100))
        assertEquals(RangeParser.Result.Unsatisfiable, RangeParser.parse("bytes=0-0", 0))
    }

    // ---- ShareHttp
    @Test fun http_helpers() {
        assertTrue(ShareHttp.hostAllowed("192.168.1.5:8000"))
        assertTrue(ShareHttp.hostAllowed("localhost:8000"))
        assertFalse(ShareHttp.hostAllowed("evil.example.com:8000"))
        assertFalse(ShareHttp.hostAllowed(null))
        assertTrue(ShareHttp.sameOrigin("http://192.168.1.5:8000", "192.168.1.5:8000"))
        assertFalse(ShareHttp.sameOrigin("http://evil.com", "192.168.1.5:8000"))
        assertFalse(ShareHttp.sameOrigin("null", "192.168.1.5:8000"))
        assertTrue(ShareHttp.isCurl("curl/8.5.0"))
        assertFalse(ShareHttp.isCurl("Mozilla/5.0"))
        assertFalse(ShareHttp.isSafeInline("image/svg+xml"))
        assertFalse(ShareHttp.isSafeInline("text/html"))
        assertTrue(ShareHttp.isSafeInline("video/mp4"))
        val cd = ShareHttp.contentDisposition("t\"é.mkv", false)
        assertTrue(cd, cd.startsWith("attachment; filename=\"t_"))
        assertTrue(cd, cd.contains("filename*=UTF-8''t%22%C3%A9.mkv"))
    }

    // ---- PasswordHasher / ShareSecurity
    @Test fun password_hash_roundtrip() {
        val (salt, hash) = PasswordHasher.hash("hunter2")
        assertTrue(PasswordHasher.verify("hunter2", salt, hash))
        assertFalse(PasswordHasher.verify("hunter3", salt, hash))
        assertFalse(PasswordHasher.verify("x", "not-base64!!", hash))
    }

    private class FakeStore(var pw: String?) : PasswordStore {
        override val hasPassword get() = pw != null
        override fun verifyPassword(password: String) = password == pw
    }

    private fun basic(pw: String) = "Basic " + Base64.getEncoder().encodeToString("x:$pw".toByteArray())

    @Test fun security_open_when_no_password() {
        val s = ShareSecurity(FakeStore(null))
        assertTrue(s.check("1.1.1.1", null, null, true) is ShareSecurity.Decision.Allowed)
    }

    @Test fun security_basic_session_and_throttle() {
        var now = 1_000_000L
        val s = ShareSecurity(FakeStore("pw"), clock = { now })
        assertTrue(s.check("1.1.1.1", null, null, true) is ShareSecurity.Decision.Unauthorized)

        val ok = s.check("1.1.1.1", basic("pw"), null, true) as ShareSecurity.Decision.Allowed
        assertTrue(ok.newSession != null)
        assertTrue(s.check("1.1.1.1", null, ok.newSession, true) is ShareSecurity.Decision.Allowed)
        assertNull((s.check("1.1.1.1", basic("pw"), null, false) as ShareSecurity.Decision.Allowed).newSession)

        repeat(4) { assertTrue(s.check("2.2.2.2", basic("bad"), null, true) is ShareSecurity.Decision.Unauthorized) }
        assertTrue(s.check("2.2.2.2", basic("bad"), null, true) is ShareSecurity.Decision.Locked)
        // even the right password is refused while locked
        assertTrue(s.check("2.2.2.2", basic("pw"), null, true) is ShareSecurity.Decision.Locked)
        now += 61_000
        assertTrue(s.check("2.2.2.2", basic("pw"), null, true) is ShareSecurity.Decision.Allowed)
        // other IPs were never affected
        assertTrue(s.check("3.3.3.3", basic("pw"), null, true) is ShareSecurity.Decision.Allowed)
    }

    @Test fun security_invalidate_drops_sessions() {
        val s = ShareSecurity(FakeStore("pw"))
        val tok = (s.check("1.1.1.1", basic("pw"), null, true) as ShareSecurity.Decision.Allowed).newSession
        s.invalidateAll()
        assertTrue(s.check("1.1.1.1", null, tok, true) is ShareSecurity.Decision.Unauthorized)
    }

    // ---- FileStorageAdapter
    private fun tmpRoot(): File = Files.createTempDirectory("xmdshare").toFile()

    private fun expectKind(kind: StorageError.Kind, block: () -> Unit) {
        try { block(); fail("expected $kind") } catch (e: StorageError) { assertEquals(kind, e.kind) }
    }

    @Test fun storage_sanitize() {
        assertEquals("file", FileStorageAdapter.sanitizeName(null))
        assertEquals("file", FileStorageAdapter.sanitizeName("..."))
        assertEquals("passwd", FileStorageAdapter.sanitizeName("../../etc/passwd"))
        assertEquals("a_b.txt", FileStorageAdapter.sanitizeName("a:b.txt"))
        assertEquals("x.txt", FileStorageAdapter.sanitizeName("  .x.txt. "))
        assertTrue(FileStorageAdapter.sanitizeName("é".repeat(300) + ".mkv").toByteArray().size <= 240)
        assertTrue(FileStorageAdapter.sanitizeName("é".repeat(300) + ".mkv").endsWith(".mkv"))
    }

    @Test fun storage_basic_flow() {
        val root = tmpRoot()
        val st = FileStorageAdapter(root)
        st.mkdir("Videos")
        expectKind(StorageError.Kind.CONFLICT) { st.mkdir("Videos") }

        val t = st.beginWrite("Videos", "a.mkv", overwrite = false)
        t.output.write(ByteArray(1000) { it.toByte() })
        assertEquals("Videos/a.mkv", t.commit())
        val t2 = st.beginWrite("Videos", "a.mkv", overwrite = false)
        t2.output.write(1)
        assertEquals("Videos/a (1).mkv", t2.commit())

        // overwrite replaces
        val t3 = st.beginWrite("Videos", "a.mkv", overwrite = true)
        t3.output.write(ByteArray(5))
        t3.commit()
        assertEquals(5L, st.stat("Videos/a.mkv")!!.size)

        // aborted uploads leave nothing, and temp files are never listed
        val t4 = st.beginWrite("Videos", "b.mkv", overwrite = false)
        t4.output.write(1); t4.abort()
        assertEquals(listOf("a (1).mkv", "a.mkv"), st.list("Videos").map { it.name })
        assertTrue(File(root, "Videos").listFiles()!!.none { it.name.startsWith(".part-") })

        // dirs first, sorted
        st.mkdir("Zed"); st.mkdir("alpha")
        assertEquals(listOf("alpha", "Videos", "Zed"), st.list("").map { it.name })

        // range-style read
        val ins = st.openRead("Videos/a.mkv", 2); assertEquals(3, ins.readBytes().size)

        assertEquals(listOf("Videos/a (1).mkv", "Videos/a.mkv"), st.walk("Videos"))
        assertEquals("Videos/b.mkv", st.rename("Videos/a (1).mkv", "b.mkv"))
        assertEquals("alpha/b.mkv", st.move("Videos/b.mkv", "alpha"))
        st.delete("Videos")
        assertNull(st.stat("Videos"))
    }

    @Test fun storage_blocks_escapes() {
        val root = tmpRoot()
        val outside = tmpRoot()
        File(outside, "secret.txt").writeText("nope")
        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        val st = FileStorageAdapter(root)

        expectKind(StorageError.Kind.INVALID) { st.stat("../x") }
        expectKind(StorageError.Kind.INVALID) { st.openRead("link/secret.txt", 0) }
        expectKind(StorageError.Kind.INVALID) { st.list("link") }
        assertTrue(st.list("").none { it.name == "link" })       // escaping symlink is hidden
        assertTrue(st.walk("").isEmpty())

        expectKind(StorageError.Kind.INVALID) { st.delete("") }   // root can't be deleted
        expectKind(StorageError.Kind.INVALID) { st.mkdir("") }
        st.mkdir("a"); st.mkdir("a/b")
        expectKind(StorageError.Kind.INVALID) { st.move("a", "a/b") } // folder into itself
        assertTrue(File(outside, "secret.txt").exists())
    }
}
