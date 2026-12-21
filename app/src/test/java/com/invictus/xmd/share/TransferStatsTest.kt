package com.invictus.xmd.share

import com.invictus.xmd.share.server.TransferStats
import com.invictus.xmd.share.server.TransferStats.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TransferStatsTest {

    private var now = 10_000L
    private val stats = TransferStats(clock = { now })

    @Test fun speed_is_bytes_per_second_between_ticks_and_returns_to_zero() {
        val h = stats.begin("a.mkv", Direction.SENT, "10.0.0.2", 10_000_000)
        stats.tick() // baseline
        now += 1000
        h.onBytes(4_000_000)
        stats.tick()
        assertEquals(4_000_000L, stats.snapshot.value.downBps)
        assertEquals(0L, stats.snapshot.value.upBps)
        now += 1000
        stats.tick() // nothing moved
        assertEquals(0L, stats.snapshot.value.downBps)
        assertEquals(4_000_000L, stats.snapshot.value.totalSent)
    }

    @Test fun onBytes_takes_cumulative_counts_and_ignores_going_backwards() {
        val h = stats.begin("a", Direction.RECEIVED, "10.0.0.2", 0)
        h.onBytes(100); h.onBytes(300); h.onBytes(200)
        now += 1000
        stats.tick()
        assertEquals(300L, stats.snapshot.value.totalReceived)
    }

    @Test fun finished_transfer_moves_from_active_to_history() {
        val h = stats.begin("a.zip", Direction.SENT, "10.0.0.2", 50)
        assertEquals(1, stats.snapshot.value.active.size)
        h.onBytes(50)
        h.finish(true)
        h.finish(true) // second finish is a no-op
        val s = stats.snapshot.value
        assertTrue(s.active.isEmpty())
        assertEquals(1, s.history.size)
        assertEquals(50L, s.history[0].bytes)
        assertTrue(s.history[0].ok)
    }

    @Test fun failed_transfer_with_no_bytes_leaves_no_history_but_partial_one_is_marked_failed() {
        stats.begin("x", Direction.SENT, "ip", 10).finish(false)
        assertTrue(stats.snapshot.value.history.isEmpty())
        val h = stats.begin("y", Direction.SENT, "ip", 10)
        h.onBytes(5); h.finish(false)
        assertFalse(stats.snapshot.value.history.single().ok)
    }

    @Test fun previews_count_speed_but_stay_out_of_active_and_history() {
        val h = stats.begin("p.mp4", Direction.SENT, "ip", 100, recordHistory = false)
        assertTrue(stats.snapshot.value.active.isEmpty())
        h.onBytes(100); h.finish(true)
        assertTrue(stats.snapshot.value.history.isEmpty())
        assertEquals(100L, stats.snapshot.value.totalSent)
    }

    @Test fun added_files_show_as_active_but_do_not_touch_network_totals() {
        val h = stats.begin("m.pdf", Direction.ADDED, "local", 10, recordHistory = false)
        assertEquals(1, stats.snapshot.value.active.size)
        h.onBytes(10); h.finish(true)
        stats.addEntry("m.pdf", Direction.ADDED, "local", 10, true, "http://x/_s/t")
        val s = stats.snapshot.value
        assertEquals(0L, s.totalSent)
        assertEquals("http://x/_s/t", s.history.single().link)
    }

    @Test fun history_is_newest_first_and_capped() {
        repeat(60) { i -> now += 1; stats.addEntry("f$i", Direction.ADDED, "local", 1, true, null) }
        val h = stats.snapshot.value.history
        assertEquals(50, h.size)
        assertEquals("f59", h.first().name)
        stats.clearHistory()
        assertTrue(stats.snapshot.value.history.isEmpty())
    }

    @Test fun devices_track_last_seen_label_and_bytes() {
        stats.touch("10.0.0.2", "Mozilla/5.0 (Linux; Android 14) Chrome/120 Mobile Safari/537.36")
        now += 5000
        stats.touch("10.0.0.3", null)
        stats.begin("a", Direction.SENT, "10.0.0.2", 0).onBytes(1000)
        stats.begin("b", Direction.RECEIVED, "10.0.0.2", 0).onBytes(400)
        stats.touch("10.0.0.2", null) // a bare request must not wipe the label
        stats.tick()
        val d = stats.snapshot.value.devices
        assertEquals(listOf("10.0.0.2", "10.0.0.3"), d.map { it.ip }) // most recently seen first
        assertEquals("Chrome on Android", d[0].label)
        assertEquals(1000L, d[0].bytesSent)
        assertEquals(400L, d[0].bytesReceived)
        assertEquals(TransferStats.UNKNOWN, d[1].label)
    }

    @Test fun clear_forgets_everything() {
        stats.touch("ip", "curl/8.0")
        stats.begin("a", Direction.SENT, "ip", 1).onBytes(1)
        stats.addEntry("a", Direction.ADDED, "local", 1, true, null)
        stats.clear()
        val s = stats.snapshot.value
        assertTrue(s.devices.isEmpty() && s.history.isEmpty() && s.active.isEmpty())
        assertEquals(0L, s.totalSent)
    }

    @Test fun guessDevice_reads_common_user_agents() {
        val g = TransferStats::guessDevice
        assertEquals("Chrome on Windows", g("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120 Safari/537.36"))
        assertEquals("Edge on Windows", g("Mozilla/5.0 (Windows NT 10.0) Chrome/120 Safari/537.36 Edg/120"))
        assertEquals("Safari on iPhone", g("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit Version/17 Mobile Safari/604.1"))
        assertEquals("Firefox on Linux", g("Mozilla/5.0 (X11; Linux x86_64; rv:120.0) Gecko/20100101 Firefox/120.0"))
        assertEquals("curl", g("curl/8.4.0"))
        assertEquals("VLC", g("VLC/3.0.20 LibVLC/3.0.20"))
        assertEquals(TransferStats.UNKNOWN, g(null))
        assertEquals(TransferStats.UNKNOWN, g("   "))
    }

    // ---- ShareRoot

    @Test fun shareRoot_stays_inside_the_downloads_dir() {
        val base = File("/sdcard/Xmd")
        assertEquals(base, ShareRoot.resolve(base, ""))
        assertEquals(File(base, "Movies"), ShareRoot.resolve(base, "Movies"))
        assertEquals(base, ShareRoot.resolve(base, "../etc"))
        assertEquals(base, ShareRoot.resolve(base, "/etc"))
        assertEquals(base, ShareRoot.resolve(base, ".hidden"))
        assertEquals("Xmd", ShareRoot.label(base, ""))
        assertEquals("Xmd/Movies", ShareRoot.label(base, "Movies"))
        assertEquals("Xmd", ShareRoot.label(base, "../x"))
    }

    @Test fun shareRoot_lists_visible_subfolders_only() {
        val dir = java.nio.file.Files.createTempDirectory("xmd").toFile()
        try {
            File(dir, "beta").mkdir(); File(dir, "Alpha").mkdir(); File(dir, ".cache").mkdir()
            File(dir, "file.txt").writeText("x")
            assertEquals(listOf("Alpha", "beta"), ShareRoot.listSubfolders(dir))
            assertTrue(ShareRoot.listSubfolders(File(dir, "missing")).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
