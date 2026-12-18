package com.invictus.xmd.share

import com.invictus.xmd.share.receive.ProgressMeter
import com.invictus.xmd.share.receive.ReceiveCancelledException
import com.invictus.xmd.share.receive.ReceiveLocation
import com.invictus.xmd.share.receive.ReceiveMode
import com.invictus.xmd.share.receive.ReceiveRecorder
import com.invictus.xmd.share.receive.ReceiveRegistry
import com.invictus.xmd.share.receive.ReceiveSink
import com.invictus.xmd.share.receive.copyReceiving
import com.invictus.xmd.share.server.FileApprovalManager
import com.invictus.xmd.share.server.FileApprovalManager.Verdict
import com.invictus.xmd.share.storage.FileStorageAdapter
import com.invictus.xmd.share.storage.StorageError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class ReceiveLogicTest {

    @Test fun location_rules() {
        assertEquals("Received", ReceiveLocation.dirFor("", ReceiveMode.FOLDER, "Videos"))
        assertEquals("Videos", ReceiveLocation.dirFor("", ReceiveMode.CATEGORIES, "Videos"))
        assertEquals("Received", ReceiveLocation.dirFor("", ReceiveMode.CATEGORIES, null))
        assertEquals("Received", ReceiveLocation.dirFor("", ReceiveMode.CATEGORIES, "../evil")) // unsafe folder name falls back
        assertEquals("Music/Mine", ReceiveLocation.dirFor("Music/Mine", ReceiveMode.CATEGORIES, "Videos")) // explicit folder wins
        assertEquals(ReceiveMode.FOLDER, ReceiveMode.parse(null))
        assertEquals(ReceiveMode.CATEGORIES, ReceiveMode.parse("CATEGORIES"))
        assertEquals(ReceiveMode.FOLDER, ReceiveMode.parse("garbage"))
    }

    @Test fun meter_throttles_and_smooths() {
        var now = 0L
        val m = ProgressMeter(clock = { now }, intervalMs = 500)
        now = 100; assertEquals(null, m.onBytes(1_000))
        now = 500
        val s1 = m.onBytes(5_000)!!
        assertEquals(5_000L, s1.bytes)
        assertEquals(10_000.0, s1.speedBps, 0.001)               // 5000 B in 0.5 s
        now = 700; assertEquals(null, m.onBytes(6_000))
        now = 1_000
        val s2 = m.onBytes(15_000)!!                               // 10000 B in 0.5 s = 20000 B/s, smoothed
        assertEquals(0.6 * 10_000.0 + 0.4 * 20_000.0, s2.speedBps, 0.001)
    }

    private class FakeSink : ReceiveSink {
        val log = ArrayList<String>()
        override fun start(id: String, fileName: String, source: String, saveDir: String, bytesTotal: Long, startedAtMs: Long) {
            log += "start:$fileName:$source:$saveDir:$bytesTotal"
        }
        override fun progress(id: String, bytesDone: Long, bytesTotal: Long, speedBps: Double) { log += "progress:$bytesDone:$bytesTotal" }
        override fun finish(id: String, filePath: String, fileName: String, sizeBytes: Long) { log += "finish:$fileName:$sizeBytes" }
        override fun fail(id: String, error: String) { log += "fail:$error" }
    }

    @Test fun recorder_success_and_progress() {
        var now = 0L
        val sink = FakeSink()
        val rec = ReceiveRecorder(sink, clock = { now }, newId = { "id-ok" })
        val s = rec.begin("10.0.0.5", "a.mp4", "/sdcard/Xmd/Received", expectedBytes = 100)
        assertEquals("start:a.mp4:wifi://10.0.0.5/a.mp4:/sdcard/Xmd/Received:100", sink.log[0])
        now = 600
        s.onBytes(50)
        assertEquals("progress:50:100", sink.log[1])
        s.onBytes(80)                                              // inside the throttle window: no new sample
        assertEquals(2, sink.log.size)
        s.finish("/sdcard/Xmd/Received/a.mp4", "a.mp4", 100)
        s.fail("late")                                            // ignored once closed
        s.finish("x", "x", 1)
        assertEquals("finish:a.mp4:100", sink.log[2])
        assertEquals(3, sink.log.size)
        assertFalse(ReceiveRegistry.isCancelled("id-ok"))
    }

    @Test fun copy_reports_bytes_and_stops_on_cancel() {
        val sink = FakeSink()
        val rec = ReceiveRecorder(sink, newId = { "id-copy" })
        val s = rec.begin("1.1.1.1", "b.bin", "/x", 0)
        val out = ByteArrayOutputStream()
        assertEquals(1000L, copyReceiving(ByteArrayInputStream(ByteArray(1000)), out, s, bufferSize = 100))
        assertEquals(1000, out.size())

        val rec2 = ReceiveRecorder(sink, newId = { "id-cancel" })
        val s2 = rec2.begin("1.1.1.1", "c.bin", "/x", 0)
        ReceiveRegistry.cancel("id-cancel")
        assertTrue(s2.isCancelled)
        try {
            copyReceiving(ByteArrayInputStream(ByteArray(1000)), ByteArrayOutputStream(), s2, bufferSize = 100)
            fail("expected cancel")
        } catch (e: ReceiveCancelledException) {
            s2.fail("Cancelled")
        }
        assertTrue(sink.log.contains("fail:Cancelled"))
        assertFalse(ReceiveRegistry.isCancelled("id-cancel"))     // unregistered after fail
    }

    @Test fun registry_cancel_all() {
        ReceiveRegistry.register("r1"); ReceiveRegistry.register("r2")
        ReceiveRegistry.cancelAll()
        assertTrue(ReceiveRegistry.isCancelled("r1") && ReceiveRegistry.isCancelled("r2"))
        ReceiveRegistry.unregister("r1"); ReceiveRegistry.unregister("r2")
        ReceiveRegistry.cancel("ghost")                           // unknown id: no entry created
        assertFalse(ReceiveRegistry.isCancelled("ghost"))
    }

    @Test fun file_approval_accept_reject_timeout_clear() = runBlocking {
        var n = 0
        val m = FileApprovalManager(timeoutMs = 200, newId = { "req-${n++}" })

        val a = async(Dispatchers.Default) { m.await("1.1.1.1", "a.mp4", 10) }
        while (m.pending.value.isEmpty()) delay(5)
        assertEquals("a.mp4", m.pending.value[0].name)
        m.accept("req-0")
        assertEquals(Verdict.ACCEPTED, a.await())
        assertTrue(m.pending.value.isEmpty())

        val b = async(Dispatchers.Default) { m.await("1.1.1.1", "b.mp4", 0) }
        while (m.pending.value.isEmpty()) delay(5)
        m.reject("req-1")
        assertEquals(Verdict.REJECTED, b.await())

        assertEquals(Verdict.TIMEOUT, m.await("1.1.1.1", "c.mp4", 0)) // nobody answers
        assertTrue(m.pending.value.isEmpty())

        val m2 = FileApprovalManager(timeoutMs = 5_000)
        val d = async(Dispatchers.Default) { m2.await("2.2.2.2", "d.mp4", 0) }
        while (m2.pending.value.isEmpty()) delay(5)
        m2.clear()
        assertEquals(Verdict.REJECTED, d.await())

        val m3 = FileApprovalManager(timeoutMs = 5_000)
        val j = launch(Dispatchers.Default) { m3.await("3.3.3.3", "e.mp4", 0) }
        while (m3.pending.value.isEmpty()) delay(5)
        j.cancel(); j.join()                                       // client went away
        assertTrue(m3.pending.value.isEmpty())
    }

    @Test fun storage_ensure_dir() {
        val root = Files.createTempDirectory("xmdrecv").toFile()
        val st = FileStorageAdapter(root)
        st.ensureDir("Received")
        st.ensureDir("Received")                                   // idempotent
        st.ensureDir("Music/Mine/Deep")
        assertTrue(java.io.File(root, "Music/Mine/Deep").isDirectory)
        java.io.File(root, "file.txt").writeText("x")
        try { st.ensureDir("file.txt"); fail("expected conflict") } catch (e: StorageError) { assertEquals(StorageError.Kind.CONFLICT, e.kind) }
        try { st.ensureDir("../outside"); fail("expected invalid") } catch (e: StorageError) { assertEquals(StorageError.Kind.INVALID, e.kind) }

        // end to end: a received file lands in the Received folder with a unique name and no temp leftovers
        st.ensureDir("Received")
        val t = st.beginWrite("Received", "pic.jpg", overwrite = false); t.output.write(1)
        assertEquals("Received/pic.jpg", t.commit())
        val t2 = st.beginWrite("Received", "pic.jpg", overwrite = false); t2.output.write(2)
        assertEquals("Received/pic (1).jpg", t2.commit())
        assertTrue(java.io.File(root, "Received").listFiles()!!.none { it.name.startsWith(".part-") })
    }
}
