package com.invictus.xmd.share.server

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * In-memory picture of what the Transfer server is doing right now: live speed, running
 * transfers, a history of this session and per-device activity. Nothing is persisted;
 * stopping the server ([clear]) forgets it all.
 *
 * Byte counters are lock-free so the hot copy loops stay cheap. The published [snapshot]
 * only changes on [tick] (called about once a second while the screen is open) and when a
 * transfer starts or ends.
 */
class TransferStats(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    enum class Direction { SENT, RECEIVED, ADDED }

    data class Active(
        val id: Long,
        val name: String,
        val direction: Direction,
        val ip: String,
        val done: Long,
        /** 0 when unknown. */
        val total: Long,
    )

    data class Entry(
        val id: Long,
        val name: String,
        val direction: Direction,
        val ip: String,
        val bytes: Long,
        val atMs: Long,
        val ok: Boolean,
        /** Share-link URL created for this entry, when there is one. */
        val link: String? = null,
    )

    data class Device(
        val ip: String,
        val label: String,
        val lastSeenMs: Long,
        val bytesSent: Long,
        val bytesReceived: Long,
    )

    data class Snapshot(
        val downBps: Long = 0, // phone -> others (what they download)
        val upBps: Long = 0,   // others -> phone (what they upload)
        val totalSent: Long = 0,
        val totalReceived: Long = 0,
        val active: List<Active> = emptyList(),
        val history: List<Entry> = emptyList(),
        val devices: List<Device> = emptyList(),
    )

    /** One running transfer. [onBytes] takes the cumulative byte count. */
    inner class Handle internal constructor(
        val id: Long,
        val name: String,
        val direction: Direction,
        val ip: String,
        val total: Long,
        private val recordHistory: Boolean,
    ) {
        @Volatile internal var done = 0L
        @Volatile private var closed = false

        fun onBytes(cumulative: Long) {
            val delta = cumulative - done
            if (delta <= 0) return
            done = cumulative
            when (direction) {
                Direction.SENT -> { sentCounter.addAndGet(delta); addDevice(ip, delta, 0) }
                Direction.RECEIVED -> { receivedCounter.addAndGet(delta); addDevice(ip, 0, delta) }
                Direction.ADDED -> Unit
            }
        }

        fun finish(ok: Boolean) {
            if (closed) return
            closed = true
            synchronized(lock) {
                running.remove(id)
                if (recordHistory && (ok || done > 0)) {
                    history.add(0, Entry(id, name, direction, ip, done, clock(), ok))
                    while (history.size > MAX_HISTORY) history.removeAt(history.lastIndex)
                }
                publishLocked()
            }
        }
    }

    private class Dev(var label: String, var lastSeen: Long, var sent: Long = 0, var received: Long = 0)

    private val lock = Any()
    private val sentCounter = AtomicLong()
    private val receivedCounter = AtomicLong()
    private val running = LinkedHashMap<Long, Handle>()
    private val history = ArrayList<Entry>()
    private val devs = LinkedHashMap<String, Dev>()
    private var nextId = 1L

    private var lastTickMs = clock()
    private var lastSent = 0L
    private var lastReceived = 0L
    private var downBps = 0.0
    private var upBps = 0.0

    private val _snapshot = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    /**
     * Starts tracking a transfer. [recordHistory] false keeps it out of the history list
     * (video streaming ranges, previews) while still counting speed and bytes.
     */
    fun begin(name: String, direction: Direction, ip: String, total: Long, recordHistory: Boolean = true): Handle {
        synchronized(lock) {
            val h = Handle(nextId++, name, direction, ip, total.coerceAtLeast(0), recordHistory)
            if (recordHistory || direction == Direction.ADDED) running[h.id] = h
            publishLocked()
            return h
        }
    }

    /** Adds a finished entry directly (files added from the phone, with their share link). */
    fun addEntry(name: String, direction: Direction, ip: String, bytes: Long, ok: Boolean, link: String?) {
        synchronized(lock) {
            history.add(0, Entry(nextId++, name, direction, ip, bytes, clock(), ok, link))
            while (history.size > MAX_HISTORY) history.removeAt(history.lastIndex)
            publishLocked()
        }
    }

    /** A request from [ip] was seen (called for every approved request; cheap, no publish). */
    fun touch(ip: String, userAgent: String?) {
        synchronized(lock) {
            val d = devs[ip]
            if (d == null) {
                if (devs.size >= MAX_DEVICES) devs.remove(devs.keys.first())
                devs[ip] = Dev(guessDevice(userAgent), clock())
            } else {
                d.lastSeen = clock()
                // Keep the first specific guess; a later bare request (e.g. a thumbnail fetch) shouldn't downgrade it.
                if (userAgent != null) guessDevice(userAgent).takeIf { it != UNKNOWN }?.let { d.label = it }
            }
        }
    }

    private fun addDevice(ip: String, sent: Long, received: Long) {
        synchronized(lock) {
            val d = devs.getOrPut(ip) { Dev(UNKNOWN, clock()) }
            d.sent += sent
            d.received += received
        }
    }

    /** Recomputes the speeds and publishes. Call about once a second. */
    fun tick() {
        synchronized(lock) {
            val now = clock()
            val dt = now - lastTickMs
            if (dt < 200) return
            val s = sentCounter.get()
            val r = receivedCounter.get()
            val instDown = (s - lastSent) * 1000.0 / dt
            val instUp = (r - lastReceived) * 1000.0 / dt
            downBps = if (instDown == 0.0) 0.0 else if (downBps == 0.0) instDown else 0.5 * downBps + 0.5 * instDown
            upBps = if (instUp == 0.0) 0.0 else if (upBps == 0.0) instUp else 0.5 * upBps + 0.5 * instUp
            lastTickMs = now; lastSent = s; lastReceived = r
            publishLocked()
        }
    }

    fun clearHistory() {
        synchronized(lock) { history.clear(); publishLocked() }
    }

    /** Server stopped: forget everything. */
    fun clear() {
        synchronized(lock) {
            running.clear(); history.clear(); devs.clear()
            sentCounter.set(0); receivedCounter.set(0)
            lastSent = 0; lastReceived = 0; downBps = 0.0; upBps = 0.0
            lastTickMs = clock()
            publishLocked()
        }
    }

    private fun publishLocked() {
        _snapshot.value = Snapshot(
            downBps = downBps.toLong(),
            upBps = upBps.toLong(),
            totalSent = sentCounter.get(),
            totalReceived = receivedCounter.get(),
            active = running.values.map { Active(it.id, it.name, it.direction, it.ip, it.done, it.total) },
            history = history.toList(),
            devices = devs.map { (ip, d) -> Device(ip, d.label, d.lastSeen, d.sent, d.received) }
                .sortedByDescending { it.lastSeenMs },
        )
    }

    companion object {
        const val UNKNOWN = "Device"
        private const val MAX_HISTORY = 50
        private const val MAX_DEVICES = 50

        /** "Chrome on Android" style label from a User-Agent; only a rough guess, never trusted for anything. */
        fun guessDevice(ua: String?): String {
            if (ua.isNullOrBlank()) return UNKNOWN
            val u = ua.lowercase()
            val os = when {
                "android" in u -> "Android"
                "iphone" in u -> "iPhone"
                "ipad" in u -> "iPad"
                "windows" in u -> "Windows"
                "mac os x" in u || "macintosh" in u -> "Mac"
                "cros" in u -> "ChromeOS"
                "linux" in u || "x11" in u -> "Linux"
                else -> null
            }
            val app = when {
                u.startsWith("curl/") -> "curl"
                u.startsWith("wget/") -> "wget"
                "vlc" in u -> "VLC"
                "edg/" in u || "edga/" in u || "edgios/" in u -> "Edge"
                "opr/" in u || "opera" in u -> "Opera"
                "firefox" in u || "fxios" in u -> "Firefox"
                "samsungbrowser" in u -> "Samsung Internet"
                "chrome" in u || "crios" in u -> "Chrome"
                "safari" in u -> "Safari"
                else -> null
            }
            return when {
                app != null && os != null && app != "curl" && app != "wget" -> "$app on $os"
                app != null -> app
                os != null -> os
                else -> UNKNOWN
            }
        }
    }
}
