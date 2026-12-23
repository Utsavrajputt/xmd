package com.invictus.xmd.domain.download

import org.json.JSONArray
import org.json.JSONObject
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.regex.Pattern

typealias ProgressFn = (done: Long, total: Long, speedBps: Double) -> Unit
typealias LogFn = (String) -> Unit

// 1 MiB blocks: far fewer read()/write() syscalls than the old 256 KiB,
// which matters most when the destination sits behind Android's FUSE
// layer (shared/public storage) where every syscall has extra overhead.
private const val STREAM_BLOCK_SIZE = 1024 * 1024
private const val SEGMENT_MAX_RETRIES = 10
private const val SEGMENT_RETRY_DELAY_MS = 1_000L
private const val SEGMENT_RETRY_MAX_DELAY_MS = 5_000L
private val SEGMENT_TRANSIENT_HTTP = Regex("""\(HTTP (408|425|5\d\d)\)|^Download incomplete""")
private const val MULTI_CONNECTION_MIN_BYTES = 4L * 1024 * 1024
// Smart mode: one thread per this many bytes, and chunks of at least this size,
// with up to CHUNKS_PER_THREAD chunks per thread (capped overall) for load balancing.
private const val SMART_BYTES_PER_THREAD = 4L * 1024 * 1024
private const val SMART_MIN_CHUNK_BYTES = 2L * 1024 * 1024
private const val SMART_CHUNKS_PER_THREAD = 4
private const val SMART_MAX_CHUNKS = 96
private const val PROGRESS_THROTTLE_NANOS = 200_000_000L // ~5 UI updates/sec
private const val META_WRITE_INTERVAL_NANOS = 2_000_000_000L // sidecar is fsynced, so write it every ~2s
private const val DURABLE_SYNC_INTERVAL_SEC = 3L // background fsync + sidecar cadence
private val EXPIRED_LINK_CODES = setOf(401, 403, 404, 410)
// Server-side throttling (not a dead link): too many simultaneous connections
// from one client, or the host asking us to slow down.
private val RATE_LIMIT_CODES = setOf(429, 503)
// Turbo Mode (Wi-Fi + mobile data): only files this big, split finer so both links always have work.
private const val TURBO_MIN_BYTES = 50L * 1024 * 1024
private const val TURBO_CHUNK_BYTES = 4L * 1024 * 1024
private const val TURBO_MAX_CHUNKS = 128L

/** A second network path (mobile data while on Wi-Fi). [close] releases the network. */
class TurboLink(
    val client: OkHttpClient,
    /** Told about every chunk that arrived over mobile data, for the daily usage counters. */
    val onBytes: (Int) -> Unit = {},
    val close: () -> Unit,
)

private class RateLimitedException(val httpCode: Int, val retryAfterMs: Long) :
    RuntimeException("Rate limited (HTTP $httpCode)")

/** How a host tolerates parallel segments: HTTP/2 multiplexing and/or fewer concurrent segments. */
private data class HostPlan(val useH2: Boolean, val maxConcurrent: Int)

class DownloadEngine(
    private val client: OkHttpClient,
    private val progress: ProgressFn = { _, _, _ -> },
    private val log: LogFn = {},
    private val connections: Int = 4,
    private val multiThreadMode: MultiThreadMode = MultiThreadMode.CLASSIC,
    private val speedLimitBytesPerSec: Long = 0L,
    private val extraHeaders: Map<String, String> = emptyMap(),
    /** Non-null only when Turbo Mode may be used; returns null when there is no usable mobile network. */
    private val openTurboLink: (() -> TurboLink?)? = null,
) {
    /**
     * Called once, from a download thread, with the file name the server reveals in the real download
     * response (Content-Disposition, or the redirect target's path) -- for links whose name could not be
     * looked up before the download began. The caller renames the queue item / final file.
     */
    @Volatile var onServerFileName: ((String) -> Unit)? = null
    private val serverNameReported = AtomicBoolean(false)

    private fun reportServerName(response: okhttp3.Response) {
        val cb = onServerFileName ?: return
        if (serverNameReported.get()) return
        val name = filenameFromContentDisposition(response.header("Content-Disposition"))
            ?: response.request.url.pathSegments.lastOrNull()
                ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                ?.let { sanitize(it) }
                ?.takeIf { it.matches(Regex(""".+\.[A-Za-z0-9]{2,5}""")) }
            ?: return
        if (serverNameReported.compareAndSet(false, true)) runCatching { cb(name) }
    }

    private val paused    = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val lastProgressEmitNanos = AtomicLong(0L)
    private val limiter   = RateLimiter(speedLimitBytesPerSec)

    // The shared client forces HTTP/1.1 so each segment gets its own TCP flow.
    // Some hosts (Seedr, ...) throttle by TCP connections per IP and answer
    // 429 to the extras, while allowing the same number of range requests as
    // HTTP/2 streams over one connection. newBuilder() shares the dispatcher
    // and pool, so this is cheap.
    @Volatile private var useH2 = false
    private val h2Client: OkHttpClient by lazy {
        client.newBuilder().protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)).build()
    }
    private fun segmentClient(): OkHttpClient = if (useH2) h2Client else client

    private fun newRequestBuilder(url: String): Request.Builder {
        val builder = Request.Builder().url(url)
        extraHeaders.forEach { (name, value) ->
            if (!name.equals("Range", ignoreCase = true)) {
                builder.header(name, value)
            }
        }
        val hasUserAgent = extraHeaders.keys.any { it.equals("User-Agent", ignoreCase = true) }
        if (!hasUserAgent) {
            builder.header("User-Agent", browserUserAgent ?: "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
        }
        val cmCookie = runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
        if (!cmCookie.isNullOrBlank()) {
            val existingCookie = extraHeaders.entries.firstOrNull { it.key.equals("Cookie", ignoreCase = true) }?.value
            val finalCookie = if (existingCookie != null && !existingCookie.contains(cmCookie)) {
                "$existingCookie; $cmCookie"
            } else {
                existingCookie ?: cmCookie
            }
            builder.header("Cookie", finalCookie)
        }
        return builder
    }

    // Every in-flight OkHttp Call (single-connection download, each segment of
    // a multi-connection download, and the range-support probe) registers
    // itself here while running. Cancel.() closes them all directly instead
    // of only flipping a flag -- a blocked InputStream.read() on a stalled
    // connection (e.g. server trickling a byte every 20s, well under the
    // read timeout) never returns to re-check that flag on its own, so the
    // old flag-only cancel() could leave a "stuck" download completely
    // unresponsive to Cancel/Cancel All. Forcing the socket closed makes the
    // blocked read throw immediately.
    private val activeCalls = java.util.concurrent.ConcurrentHashMap.newKeySet<Call>()
    @Volatile private var currentSegments: List<SegmentState>? = null

    fun getParts(): List<DownloadPart> {
        val segs = currentSegments ?: return emptyList()
        return segs.mapIndexed { idx, seg ->
            val len = (seg.end - seg.start + 1).coerceAtLeast(1)
            val done = seg.done.coerceIn(0, len)
            val isDone = done >= len
            DownloadPart(
                id = idx + 1,
                name = "Part ${idx + 1}",
                bytesDone = done,
                totalBytes = len,
                isRunning = !isDone && !paused.get() && !cancelled.get(),
                statusText = when {
                    isDone -> "Completed"
                    paused.get() -> "Paused"
                    done > 0 -> "Receiving data"
                    else -> "Connecting"
                }
            )
        }
    }

    // ── Multi-connection segment resume metadata ────────────────────────
    /**
     * One connection's byte range plus how much of it is already on disk.
     * `done` is only ever mutated by the single thread downloading this
     * segment, but it's read cross-thread when the whole segment list gets
     * serialized to the sidecar file -- @Volatile keeps that read from
     * seeing a stale value without needing a full lock.
     */
    private data class SegmentState(val start: Long, val end: Long, @Volatile var done: Long = 0L) {
        /** Bytes of this segment known to be fsynced to disk. The sidecar records THIS,
         *  not [done]: after an unclean stop (phone restart/crash) the file only
         *  holds what was really flushed, so a sidecar claiming more would resume
         *  past a hole (corrupt file) or, if it can't be trusted, restart from 0. */
        @Volatile var durable: Long = done
    }

    private data class PersistedMultiState(val url: String, val total: Long, val segments: List<SegmentState>)

    private val metaLock = Any()
    private val lastMetaWriteNanos = AtomicLong(0L)

    private fun metaFile(destination: File) = File(destination.parentFile, destination.name + ".xmdparts")
    private fun metaBackupFile(destination: File) = File(destination.parentFile, destination.name + ".xmdparts.bak")

    /**
     * Writes current per-segment progress next to the destination file so a
     * later downloadAuto() call for the same URL can resume each segment
     * from its own last byte instead of restarting the whole download --
     * see the comment on [downloadAuto] for why this exists. Uses a
     * write-to-temp-then-rename so a process death mid-write never leaves a
     * half-written (unparseable) sidecar behind.
     */
    private fun writeSegmentMeta(destination: File, url: String, total: Long, segments: List<SegmentState>) {
        synchronized(metaLock) {
            runCatching {
                val obj = JSONObject()
                obj.put("url", url)
                obj.put("total", total)
                val arr = JSONArray()
                segments.forEach { seg ->
                    arr.put(JSONObject().apply {
                        put("start", seg.start); put("end", seg.end); put("done", seg.durable)
                    })
                }
                obj.put("segments", arr)
                val meta = metaFile(destination)
                val tmp = File(destination.parentFile, meta.name + ".tmp")
                // fsync the new sidecar BEFORE it replaces the old one: a plain
                // write+rename can leave a 0-byte sidecar after a phone restart,
                // which made the resume throw the whole partial file away.
                java.io.FileOutputStream(tmp).use { out ->
                    out.write(obj.toString().toByteArray())
                    out.fd.sync()
                }
                // Keep the previous good sidecar as a backup (read falls back to it).
                if (meta.isFile) {
                    val bak = metaBackupFile(destination)
                    bak.delete()
                    meta.renameTo(bak)
                }
                tmp.renameTo(meta)
            }
        }
    }

    /** Throttled version of [writeSegmentMeta] for the hot per-chunk call site
     *  inside [downloadRange] -- same idea as [emitProgress]'s throttle, just
     *  for disk writes instead of UI callbacks. */
    private fun maybeWriteSegmentMeta(write: () -> Unit) {
        val now = System.nanoTime()
        val last = lastMetaWriteNanos.get()
        if (now - last < META_WRITE_INTERVAL_NANOS) return
        if (lastMetaWriteNanos.compareAndSet(last, now)) write()
    }

    /**
     * Reads back a previously-written sidecar, or null if there isn't one,
     * it doesn't parse, it was for a different URL's resolved link, or the
     * destination file's size no longer matches what it describes (any of
     * which mean it's stale/untrustworthy and a fresh start is safer).
     */
    private fun readPersistedMultiState(destination: File): PersistedMultiState? =
        readPersistedMultiStateFrom(destination, metaFile(destination))
            ?: readPersistedMultiStateFrom(destination, metaBackupFile(destination))

    private fun readPersistedMultiStateFrom(destination: File, file: File): PersistedMultiState? {
        if (!file.isFile) return null
        return try {
            val obj = JSONObject(file.readText())
            val url = obj.getString("url")
            val total = obj.getLong("total")
            if (!destination.isFile || destination.length() != total) return null
            val arr = obj.getJSONArray("segments")
            val segs = (0 until arr.length()).map { i ->
                val s = arr.getJSONObject(i)
                SegmentState(s.getLong("start"), s.getLong("end"), s.getLong("done"))
            }
            if (segs.isEmpty() || segs.first().start != 0L || segs.last().end != total - 1L) return null
            PersistedMultiState(url, total, segs)
        } catch (e: Exception) {
            null
        }
    }

    private fun deleteSegmentMeta(destination: File) {
        runCatching { metaFile(destination).delete() }
        runCatching { metaBackupFile(destination).delete() }
        runCatching { File(destination.parentFile, metaFile(destination).name + ".tmp").delete() }
    }

    // ── Rate limiter (unchanged) ──────────────────────────────────────────
    private class RateLimiter(private val bytesPerSecond: Long) {
        private val lock  = Any()
        private val startNanos = System.nanoTime()
        private var bytesConsumed = 0L

        fun acquire(bytes: Int) {
            if (bytesPerSecond <= 0) return
            var sleepNanos = 0L
            synchronized(lock) {
                bytesConsumed += bytes
                val elapsedNanos  = System.nanoTime() - startNanos
                val expectedNanos = (bytesConsumed.toDouble() / bytesPerSecond * 1_000_000_000L).toLong()
                if (expectedNanos > elapsedNanos) sleepNanos = expectedNanos - elapsedNanos
            }
            if (sleepNanos > 0) Thread.sleep(sleepNanos / 1_000_000, (sleepNanos % 1_000_000).toInt())
        }
    }

    // ── Sliding-window speed meter ────────────────────────────────────────
    /**
     * Thread-safe 3-second sliding window speed meter.
     *
     * Previous code used (totalBytesDownloaded / totalElapsedSeconds), which
     * produced an ever-decaying average dragged down by TCP slow-start at the
     * beginning of the download. This meter only considers bytes received in
     * the last [windowMs] ms, so it tracks the *current* speed the way the
     * system status-bar does — no drift, no slow-start penalty.
     *
     * In multi-connection mode a single shared instance is passed to all
     * segment workers so their bytes are summed into one accurate aggregate.
     */
    /** Turbo Mode's live Wi-Fi / mobile-data speeds; null whenever mobile data isn't being used. */
    fun getTurboSpeeds(): Pair<Double, Double>? = turboMeters?.let { (wifi, mobile) -> wifi.recentBps() to mobile.recentBps() }

    @Volatile private var turboMeters: Pair<SpeedMeter, SpeedMeter>? = null

    private class SpeedMeter(private val windowMs: Long = 3_000L) {
        private val lock    = Any()
        // ArrayDeque of (timestampNanos, bytes) pairs
        private val samples = ArrayDeque<Pair<Long, Long>>()

        fun record(bytes: Long) {
            if (bytes <= 0) return
            val now = System.nanoTime()
            synchronized(lock) {
                samples.addLast(now to bytes)
                val cutoff = now - windowMs * 1_000_000L
                while (samples.isNotEmpty() && samples.first().first < cutoff) {
                    samples.removeFirst()
                }
            }
        }

        /** [bps], but 0 once nothing has arrived for a whole window. */
        fun recentBps(): Double {
            val last = synchronized(lock) { samples.lastOrNull()?.first } ?: return 0.0
            return if (System.nanoTime() - last > windowMs * 1_000_000L) 0.0 else bps()
        }

        /** Returns bytes/sec over the sliding window; 0.0 if fewer than 2 samples. */
        fun bps(): Double {
            synchronized(lock) {
                if (samples.size < 2) return 0.0
                val windowNanos = samples.last().first - samples.first().first
                if (windowNanos <= 0L) return 0.0
                // Sum bytes of every sample EXCEPT the first (it's the window anchor)
                val totalBytes = samples.drop(1).sumOf { it.second }
                return totalBytes * 1_000_000_000.0 / windowNanos
            }
        }
    }

    // ── Public control ────────────────────────────────────────────────────
    fun pause()  { paused.set(true) }
    fun resume() { paused.set(false) }
    fun cancel() {
        cancelled.set(true)
        paused.set(false)
        // Force-close every in-flight connection so a blocked read on a
        // stalled/trickling download is interrupted immediately.
        activeCalls.forEach { it.cancel() }
    }

    private fun checkpoint() {
        if (cancelled.get()) throw DownloadCancelledException()
        while (paused.get()) {
            Thread.sleep(100)
            if (cancelled.get()) throw DownloadCancelledException()
        }
    }

    /**
     * ABDM-style folder pre-flight (see DownloadDestination): mkdirs + verify
     * it exists, is a directory, and is writable. Throws
     * PrepareDestinationFailedException (critical) so callers fail fast
     * instead of downloading into a black hole.
     */
    private fun prepareDestinationFolder(outputFile: File) {
        try {
            val parent = outputFile.parentFile ?: return
            parent.mkdirs()
            val canonical = parent.canonicalFile
            canonical.mkdirs()
            if (!canonical.exists()) error("Couldn't create folder: ${canonical.absolutePath}")
            if (!canonical.isDirectory) error("Not a directory: ${canonical.absolutePath}")
            if (!canonical.canWrite()) error("Folder isn't writable: ${canonical.absolutePath}")
        } catch (e: DownloadValidationException) {
            throw e
        } catch (e: Exception) {
            throw PrepareDestinationFailedException(e)
        }
    }

    private fun emitProgress(done: Long, total: Long, speedBps: Double, force: Boolean = false) {
        val now  = System.nanoTime()
        val last = lastProgressEmitNanos.get()
        if (!force && now - last < PROGRESS_THROTTLE_NANOS) return
        if (lastProgressEmitNanos.compareAndSet(last, now) || force) {
            progress(done, total, speedBps)
        }
    }

    // ── Companions (filename utils) ─────────────────────────────────────
    companion object {
        /** UA of the browser tab a download was captured from; used when the request carries none. */
        @Volatile var browserUserAgent: String? = null

        /** Per-host plan that worked after a 429/503, kept for this process so later downloads skip the failures. */
        private val hostPlans = ConcurrentHashMap<String, HostPlan>()

        private val INVALID_CHARS       = charArrayOf('<', '>', ':', '"', '/', '\\', '|', '?', '*')
        private val CONTENT_RANGE_TOTAL = Pattern.compile("/(\\d+)$")
        private val CONTENT_DISPOSITION_FILENAME =
            Pattern.compile("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", Pattern.CASE_INSENSITIVE)

        private fun sanitize(name: String): String =
            name.map { if (it in INVALID_CHARS) '_' else it }.joinToString("").take(220)

        fun filenameFromUrl(url: String): String {
            val path = com.invictus.xmd.utils.UrlUtils.lenientUri(url)?.path.orEmpty()
            val raw  = path.substringAfterLast('/').let {
                runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it)
            }
            return sanitize(raw.ifBlank { "download.bin" })
        }

        fun filenameFromLink(link: String): String {
            val fragment = com.invictus.xmd.utils.UrlUtils.lenientUri(link)?.fragment?.trim().orEmpty()
            if (fragment.isEmpty()) return ""
            return sanitize(fragment)
        }

        /** Parses a filename out of a raw Content-Disposition header value, e.g.
         *  `attachment; filename="Movie.mkv"` or the RFC 5987
         *  `attachment; filename*=UTF-8''Movie.mkv` form. Null if none found. */
        fun filenameFromContentDisposition(header: String?): String? {
            if (header.isNullOrBlank()) return null
            val matcher = CONTENT_DISPOSITION_FILENAME.matcher(header)
            if (!matcher.find()) return null
            val raw = matcher.group(1)?.trim().orEmpty()
            if (raw.isEmpty()) return null
            val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            return sanitize(decoded).ifBlank { null }
        }

        /** A name already found by an earlier lookup of this URL (e.g. the Add Download dialog's), or null. */
        fun cachedFilename(url: String): String? = nameProbeCache[url]

        private const val RANGE_GET_DELAY_MS = 700L
        private val nameProbeCache = java.util.concurrent.ConcurrentHashMap<String, String>()
        private val nameProbePool: java.util.concurrent.ExecutorService =
            java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r, "name-probe").apply { isDaemon = true } }

        /**
         * Looks up the server's real filename before a download starts, for
         * links whose URL path is just an opaque id rather than the actual
         * filename -- e.g. pixeldrain.dev/api/file/<id>?download or a
         * hubcloud-generated link. filenameFromUrl() alone would name the
         * file after that id (what was happening before this existed); the
         * real name only ever shows up in the response's Content-Disposition
         * header. Tries a cheap HEAD first, then falls back to a 0-byte
         * ranged GET for servers that don't implement HEAD (many CDNs).
         * Returns null (never throws) if neither yields a usable name, so
         * callers can fall back to the URL-based naming as before.
         */
        fun probeRealFilename(
            client: OkHttpClient,
            url: String,
            pageUrl: String? = null,
            headers: Map<String, String> = emptyMap()
        ): String? {
            // Anything that isn't an http(s) URL (typed/pasted plain text, "ftp://...", half a link) makes
            // OkHttp's Request.Builder.url() throw IllegalArgumentException. This runs on a UI coroutine
            // (Add Download dialog), so that exception used to crash the whole app. No URL, no name to probe.
            if (url.trim().toHttpUrlOrNull() == null) return null

            fun createBuilder(): Request.Builder {
                val b = Request.Builder().url(url.trim())
                headers.forEach { (k, v) -> if (!k.equals("Range", ignoreCase = true)) b.header(k, v) }
                if (!headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) {
                    b.header("User-Agent", browserUserAgent ?: "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                }
                val cmCookie = runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
                if (!cmCookie.isNullOrBlank()) {
                    val existingCookie = headers.entries.firstOrNull { it.key.equals("Cookie", ignoreCase = true) }?.value
                    val finalCookie = if (existingCookie != null && !existingCookie.contains(cmCookie)) {
                        "$existingCookie; $cmCookie"
                    } else {
                        existingCookie ?: cmCookie
                    }
                    b.header("Cookie", finalCookie)
                }
                if (!pageUrl.isNullOrBlank() && !headers.keys.any { it.equals("Referer", ignoreCase = true) }) {
                    b.header("Referer", pageUrl)
                }
                return b
            }

            nameProbeCache[url]?.let { return it }

            // HEAD and the 0-byte ranged GET used to run strictly one after the other (up to 2 x the client
            // timeout when the server ignores HEAD). Now the GET overlaps with a slow HEAD; first real name wins.
            val headCall = client.newCall(createBuilder().head().build())
            val getCall = client.newCall(createBuilder().header("Range", "bytes=0-0").build())
            fun nameFrom(call: okhttp3.Call, requireSuccess: Boolean): String? = runCatching {
                call.execute().use { resp ->
                    if (requireSuccess && !resp.isSuccessful) null
                    else filenameFromContentDisposition(resp.header("Content-Disposition"))
                }
            }.getOrNull()

            val ecs = java.util.concurrent.ExecutorCompletionService<String?>(nameProbePool)
            val headDone = java.util.concurrent.atomic.AtomicBoolean(false)
            val headName = java.util.concurrent.atomic.AtomicReference<String?>(null)
            ecs.submit {
                try { nameFrom(headCall, requireSuccess = true).also { headName.set(it) } } finally { headDone.set(true) }
            }
            // The ranged GET is only a backup: it goes out if HEAD is still silent after ~700 ms, or HEAD ended
            // without a name. Servers where HEAD works never see the extra request.
            ecs.submit {
                val deadline = System.currentTimeMillis() + RANGE_GET_DELAY_MS
                while (System.currentTimeMillis() < deadline && !headDone.get()) Thread.sleep(25)
                if (headDone.get() && headName.get() != null) null
                else nameFrom(getCall, requireSuccess = false)
            }
            var result: String? = null
            repeat(2) {
                if (result == null) result = runCatching { ecs.take().get() }.getOrNull()
            }
            headCall.cancel()
            getCall.cancel()
            result?.let {
                if (nameProbeCache.size > 200) nameProbeCache.clear()
                nameProbeCache[url] = it
            }
            return result
        }

        /**
         * Deletes a destination file together with its multi-connection
         * resume sidecar (the ".xmdparts" file written by [writeSegmentMeta])
         * and any ABDM-style incomplete part file (".xmd.part").
         * Call this whenever a download is abandoned for good -- a genuine
         * user Cancel -- so a future download reusing the same temp path
         * doesn't get confused by stale segment metadata. Deliberately NOT
         * called for a merely-FAILED (retries exhausted) item: leaving both
         * files in place is what lets a manual Retry resume instead of
         * starting the whole file over.
         */
        fun deletePartialFiles(destination: File) {
            destination.delete()
            // .xmdparts + its .bak backup + the .tmp used while writing.
            PartialFileCleaner.deleteSidecars(destination)
            // Same stem, incomplete suffix (can't know the id here -- sweep).
            destination.parentFile?.listFiles { f ->
                f.name.startsWith(destination.nameWithoutExtension.take(40)) &&
                    f.name.endsWith(".xmd.part")
            }?.forEach { PartialFileCleaner.deletePartWithSidecars(it) }
            if (IncompleteFileUtil.isIncompleteFile(destination)) {
                destination.delete()
            }
        }
    }

    // ── Smart-mode planning ───────────────────────────────────────────────
    /** One thread per [SMART_BYTES_PER_THREAD], at least 2, never above the user's max threads. */
    private fun smartThreadCount(totalSize: Long): Int {
        val bySize = ((totalSize + SMART_BYTES_PER_THREAD - 1) / SMART_BYTES_PER_THREAD).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val maxThreads = connections.coerceAtLeast(1)
        return bySize.coerceIn(minOf(2, maxThreads), maxThreads)
    }

    /** More chunks than threads, so a finished thread picks up the next unstarted chunk. */
    private fun smartChunkCount(totalSize: Long, threads: Int): Int {
        val bySize = (totalSize / SMART_MIN_CHUNK_BYTES).coerceAtMost(SMART_MAX_CHUNKS.toLong()).toInt()
        return (threads * SMART_CHUNKS_PER_THREAD).coerceAtMost(bySize).coerceIn(threads, SMART_MAX_CHUNKS.coerceAtLeast(threads))
    }

    // ── Entry point ───────────────────────────────────────────────────────
    /**
     * Always checks for resumable multi-connection progress FIRST, before
     * looking at the current [connections] setting at all -- a prior
     * attempt's sidecar (see [writeSegmentMeta]) fully determines the
     * segment layout on resume, so this correctly keeps resuming
     * multi-connection even if the user changed the connections-per-download
     * setting mid-download. Skipping this used to be the whole bug: any
     * exception from a fresh downloadMulti() -- including a plain network
     * drop with most of the file already on disk -- deleted the destination
     * outright and restarted single-connection from byte 0, which is exactly
     * what a network toggle mid-download would trigger.
     *
     * Deliberately does NOT require the sidecar's stored URL to match [url]:
     * a manual Retry on a share link (FuckingFast/pixeldrain/hubcloud/etc.)
     * always re-resolves to a fresh, differently-tokened CDN link (see
     * MainActivity.retrySingle), so gating resume on exact URL equality
     * meant resume silently never worked on the one path users actually hit
     * after a failure. [destination]'s path is already per-item deterministic
     * (same fileName+category each attempt) and readPersistedMultiState
     * already verifies the file's on-disk length still matches the
     * recorded total, so path+size is trusted as "the same download" and
     * the fresh [url] is simply used to fetch whatever ranges are left.
     */
    fun downloadAuto(url: String, destination: File) {
        cancelled.set(false)
        paused.set(false)

        val resumable = readPersistedMultiState(destination)
        if (resumable != null) {
            log("Resuming ${destination.name}: ${resumable.segments.sumOf { it.done }}/${resumable.total} bytes across ${resumable.segments.size} connections")
            val resumeThreads = when (multiThreadMode) {
                MultiThreadMode.SMART -> smartThreadCount(resumable.total).coerceAtMost(resumable.segments.size)
                MultiThreadMode.CLASSIC -> resumable.segments.size.coerceAtMost(connections.coerceAtLeast(1))
            }
            downloadMultiWithFallback(url, destination, resumable.total, resumable.segments, resumeThreads)
            return
        }
        if (metaFile(destination).isFile || metaBackupFile(destination).isFile) {
            // A sidecar exists but readPersistedMultiState still rejected it --
            // corrupt JSON, or destination's on-disk length no longer matches
            // the recorded total (e.g. something else touched the file).
            // destination's on-disk length in that case is a multi-connection
            // pre-allocation that doesn't describe real single-connection
            // progress, so falling through to the plain single-connection
            // resume below with that length would make the server think the
            // file is already complete. Safer to discard both and start clean.
            deleteSegmentMeta(destination)
            destination.delete()
        }

        val alreadyPartial = destination.isFile && destination.length() > 0
        if (connections > 1 && !alreadyPartial) {
            val probe = probeRangeSupport(url)
            // probeRangeSupport() swallows every exception (including a
            // cancellation-triggered IOException) internally, so re-check the
            // flag explicitly here in case Cancel landed while the probe
            // itself was in flight.
            checkpoint()
            if (probe.supportsRanges && probe.totalSize >= MULTI_CONNECTION_MIN_BYTES) {
                val (threads, chunkCount) = when (multiThreadMode) {
                    MultiThreadMode.SMART -> smartThreadCount(probe.totalSize).let { t ->
                        t to smartChunkCount(probe.totalSize, t)
                    }
                    MultiThreadMode.CLASSIC -> connections to connections
                }
                val chunks = if (openTurboLink != null && probe.totalSize >= TURBO_MIN_BYTES) {
                    maxOf(chunkCount, (probe.totalSize / TURBO_CHUNK_BYTES).coerceAtMost(TURBO_MAX_CHUNKS).toInt())
                } else chunkCount
                val segmentSize = probe.totalSize / chunks
                val freshSegments = (0 until chunks).map { i ->
                    val start = i * segmentSize
                    val end = if (i == chunks - 1) probe.totalSize - 1 else (start + segmentSize - 1)
                    SegmentState(start, end)
                }
                try {
                    log("Downloading with $threads parallel connections ($chunks chunks, ${multiThreadMode.name.lowercase()} mode)")
                    downloadMultiWithFallback(url, destination, probe.totalSize, freshSegments, threads)
                    return
                } catch (e: DownloadCancelledException) {
                    throw e
                } catch (e: Exception) {
                    // Only safe to discard the sparse placeholder file and
                    // fall back to single-connection if NOTHING was actually
                    // written yet -- re-read the sidecar (downloadMulti keeps
                    // it current as segments progress) rather than assuming;
                    // if real bytes made it to disk, preserve them and let
                    // the caller's retry resume these exact segments instead.
                    val bytesSoFar = readPersistedMultiState(destination)
                        ?.takeIf { it.url == url }?.segments?.sumOf { it.done } ?: 0L
                    if (bytesSoFar > 0) throw e
                    log("Parallel download failed immediately (${e.message}), falling back to single connection")
                    deleteSegmentMeta(destination)
                    destination.delete()
                    cancelled.set(false)
                }
            }
        }
        downloadWithRetry(url, destination)
    }

    /** Same IDM/ABDM-style recovery as [downloadRangeWithRetry], for the
     *  single-connection path: a dropped connection reconnects and resumes
     *  from the bytes already on disk instead of failing the whole job. */
    private fun downloadWithRetry(url: String, destination: File) {
        var failures = 0
        while (true) {
            val sizeBefore = if (destination.isFile) destination.length() else 0L
            try {
                download(url, destination)
                return
            } catch (e: Exception) {
                if (cancelled.get() || !isTransientSegmentError(e)) throw e
                val sizeNow = if (destination.isFile) destination.length() else 0L
                if (sizeNow > sizeBefore) failures = 0
                failures++
                if (failures > SEGMENT_MAX_RETRIES) throw e
                log("Connection dropped (${e.message}) -- reconnecting ($failures/$SEGMENT_MAX_RETRIES)")
                val waitMs = (failures * SEGMENT_RETRY_DELAY_MS).coerceAtMost(SEGMENT_RETRY_MAX_DELAY_MS)
                var waited = 0L
                while (waited < waitMs) {
                    checkpoint()
                    Thread.sleep(200)
                    waited += 200
                }
            }
        }
    }

    // ── Range probe (unchanged) ───────────────────────────────────────────
    private data class RangeProbe(val totalSize: Long, val supportsRanges: Boolean)

    private fun probeRangeSupport(url: String): RangeProbe {
        val request = newRequestBuilder(url).header("Range", "bytes=0-0").build()
        val call = client.newCall(request)
        activeCalls.add(call)
        return try {
            call.execute().use { response ->
                if (response.isSuccessful) reportServerName(response)
                when (response.code) {
                    206 -> {
                        val contentRange = response.header("Content-Range").orEmpty()
                        val matcher = CONTENT_RANGE_TOTAL.matcher(contentRange)
                        val total = if (matcher.find()) matcher.group(1)!!.toLong() else -1L
                        RangeProbe(total, total > 0)
                    }
                    200 -> {
                        val total = response.header("content-length")?.toLongOrNull() ?: -1L
                        RangeProbe(total, false)
                    }
                    else -> RangeProbe(-1L, false)
                }
            }
        } catch (e: Exception) {
            RangeProbe(-1L, false)
        } finally {
            activeCalls.remove(call)
        }
    }

    // ── Multi-connection download ──────────────────────────────────────────
    /**
     * `segments` fully describes the layout (and, on a resume, how much of
     * each is already downloaded) -- callers build this fresh from
     * [connections] for a brand-new download, or read it back from the
     * sidecar via [readPersistedMultiState] to resume one already in
     * progress. The completion check at the end sums each segment's real
     * `done` count rather than checking `destination.length()`, since the
     * file is pre-sized to `totalSize` up front (see setLength below) and
     * so its length alone can never actually catch a short/truncated
     * download -- that was a second, separate way a corrupted file could
     * previously get marked DONE.
     */
    /**
     * Runs [downloadMulti] at full parallelism, but doesn't automatically
     * trust a 401/403/404/410 as a genuinely dead link. Hosts like pixeldrain
     * cap how many simultaneous connections a free/anonymous download may
     * use -- going over that cap 403s the extra segments even though the URL
     * itself is perfectly valid, which used to surface as the same "Link
     * Expired" dialog a real expired token gets, and Retry kept re-running
     * the same N parallel segments into the same wall every time. On that
     * error, drop to ONE connection and retry the exact same URL for
     * whatever's left before believing the link is actually dead -- if a
     * single connection also gets rejected, it really is expired/unavailable
     * and the caller's Link Expired handling is correct to kick in.
     */
    private fun downloadMultiWithFallback(
        url: String,
        destination: File,
        totalSize: Long,
        segments: List<SegmentState>,
        threads: Int = segments.size,
    ) {
        val host = url.toHttpUrlOrNull()?.host.orEmpty()
        val maxThreads = threads.coerceIn(1, segments.size)
        val default = HostPlan(useH2 = false, maxConcurrent = maxThreads)
        // A plan that already worked for this host earlier this session.
        var plan = hostPlans[host]?.let { it.copy(maxConcurrent = it.maxConcurrent.coerceIn(1, maxThreads)) } ?: default
        while (true) {
            useH2 = plan.useH2
            try {
                // A host that already needed a gentler plan is throttling: don't add a second link to it.
                val turbo = openTurboLink != null && totalSize >= TURBO_MIN_BYTES && plan == default
                downloadMulti(url, destination, totalSize, segments, maxConcurrent = plan.maxConcurrent, turbo = turbo)
                if (host.isNotEmpty() && plan != default) hostPlans[host] = plan
                return
            } catch (e: RateLimitedException) {
                // 429/503 = the host is throttling, not a dead link. First try
                // the same segments as HTTP/2 streams on one connection, then
                // halve the concurrency (6 -> 3 -> 1), honouring Retry-After.
                val next = nextPlan(plan) ?: throw RuntimeException(
                    "Server keeps rejecting requests (HTTP ${e.httpCode}) even on a single connection. Try again in a few minutes."
                )
                log("HTTP ${e.httpCode} from $host -- retrying with ${if (next.useH2) "HTTP/2" else "HTTP/1.1"}, ${next.maxConcurrent} at a time")
                cancelled.set(false)
                var waited = 0L
                while (waited < e.retryAfterMs) {
                    checkpoint()
                    Thread.sleep(200)
                    waited += 200
                }
                plan = next
            } catch (e: ExpiredLinkException) {
                // Per-connection caps (pixeldrain & co.) 403 the extra segments.
                // Retry once on a single connection before believing the link is dead.
                if (plan.maxConcurrent <= 1) throw e
                log("Segment failed with HTTP ${e.httpCode} -- retrying remaining bytes on a single connection in case it's a per-connection limit rather than a dead link")
                cancelled.set(false)
                plan = plan.copy(maxConcurrent = 1)
            }
        }
    }

    private fun nextPlan(plan: HostPlan): HostPlan? = when {
        plan.maxConcurrent > 1 && !plan.useH2 -> plan.copy(useH2 = true)
        plan.maxConcurrent > 1 -> plan.copy(maxConcurrent = plan.maxConcurrent / 2)
        else -> null
    }

    private fun downloadMulti(
        url: String,
        destination: File,
        totalSize: Long,
        segments: List<SegmentState>,
        // Caps how many segments run at once. Defaults to "all of them" (the
        // normal parallel case); [downloadMultiWithFallback] passes 1 to
        // retry sequentially after a per-connection-limit host rejects true
        // parallelism. A fixed-size pool smaller than `pending.size` just
        // queues the rest, so this needs no other change to the run loop.
        maxConcurrent: Int = segments.size,
        turbo: Boolean = false
    ) {
        // ABDM-style pre-flight: validated folder + reserved space before any
        // segment touches the network. EmptyFileCreator throws
        // NoSpaceInStorageException (critical, no retry) when the growth
        // doesn't fit, and sparse-extends instantly instead of a raw
        // setLength so a multi-GB file doesn't pay zero-fill I/O.
        try {
            prepareDestinationFolder(destination)
            EmptyFileCreator.prepareFile(destination, totalSize)
        } catch (e: DownloadValidationException) {
            throw e
        } catch (e: Exception) {
            throw PrepareDestinationFailedException(e)
        }

        currentSegments = segments
        val alreadyDone = segments.sumOf { it.done }
        val doneCounter = AtomicLong(alreadyDone)
        // Seed the UI with real progress immediately on resume instead of a
        // visible jump back to 0% while the still-incomplete segments spin up.
        if (alreadyDone > 0) emitProgress(alreadyDone, totalSize, 0.0, force = true)

        writeSegmentMeta(destination, url, totalSize, segments)

        val pending = segments.filter { it.done < (it.end - it.start + 1) }
        if (pending.isEmpty()) {
            // Every segment already finished in a prior attempt (e.g. the
            // process died right after the last byte landed, before cleanup
            // ran) -- nothing left to download.
            deleteSegmentMeta(destination)
            emitProgress(totalSize, totalSize, 0.0, force = true)
            log("Downloaded ${destination.name}")
            return
        }

        // One shared SpeedMeter so all segment threads contribute to the
        // same sliding window — gives the true aggregate download speed.
        val speedMeter = SpeedMeter()
        val failure    = AtomicReference<Exception?>(null)
        val executor   = Executors.newFixedThreadPool(maxConcurrent.coerceIn(1, pending.size))
        // Crash-safe resume state WITHOUT slowing the download: one background
        // thread snapshots every segment's progress, fsyncs the file (an fsync flushes
        // every dirty page of the file, whichever fd wrote it), and only then records
        // the snapshot as durable in the sidecar. Segment threads keep writing to the
        // page cache and never wait for the disk. Also runs while paused.
        val syncer = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "xmd-durable-sync").apply { isDaemon = true }
        }
        syncer.scheduleWithFixedDelay({
            runCatching {
                val snapshot = LongArray(segments.size) { segments[it].done }
                RandomAccessFile(destination, "rw").use { it.fd.sync() }
                segments.forEachIndexed { i, seg -> if (snapshot[i] > seg.durable) seg.durable = snapshot[i] }
                writeSegmentMeta(destination, url, totalSize, segments)
            }
        }, DURABLE_SYNC_INTERVAL_SEC, DURABLE_SYNC_INTERVAL_SEC, java.util.concurrent.TimeUnit.SECONDS)

        try {
            if (turbo) {
                runTurbo(url, destination, pending, executor, maxConcurrent, doneCounter, totalSize, speedMeter, failure)
            } else {
            val futures = pending.map { seg ->
                executor.submit {
                    try {
                        // Download threads never touch the disk for bookkeeping: the
                        // durable-sync thread above flushes data and writes the sidecar.
                        downloadRangeWithRetry(url, destination, seg, doneCounter, totalSize, speedMeter) { }
                    } catch (e: Exception) {
                        failure.compareAndSet(null, e)
                        cancel()
                    }
                }
            }
            futures.forEach { it.get() }
            }
        } finally {
            executor.shutdownNow()
            syncer.shutdownNow()
            // One last flush now that every segment thread has stopped, so the
            // final snapshot can claim everything that was written.
            runCatching {
                RandomAccessFile(destination, "rw").use { it.fd.sync() }
                segments.forEach { it.durable = it.done }
            }
            // Always snapshot final per-segment state, success or failure --
            // this is what a subsequent downloadAuto() resumes from.
            writeSegmentMeta(destination, url, totalSize, segments)
        }

        failure.get()?.let { throw it }

        val finalDone = segments.sumOf { it.done }
        if (finalDone < totalSize) {
            throw RuntimeException("Parallel download incomplete: $finalDone/$totalSize bytes")
        }
        deleteSegmentMeta(destination)
        emitProgress(totalSize, totalSize, 0.0, force = true)
        log("Downloaded ${destination.name}")
    }

    /**
     * Turbo Mode: the usual Wi-Fi workers plus extra workers on mobile data, all taking chunks from one
     * queue. Anything that goes wrong on mobile data (IP-locked link, data off, odd response) only drops
     * the mobile side; its chunk goes back to the queue and Wi-Fi resumes it from the same byte.
     */
    private fun runTurbo(
        url: String,
        destination: File,
        pending: List<SegmentState>,
        executor: java.util.concurrent.ExecutorService,
        wifiThreads: Int,
        doneCounter: AtomicLong,
        totalSize: Long,
        speedMeter: SpeedMeter,
        failure: AtomicReference<Exception?>,
    ) {
        val queue = java.util.concurrent.ConcurrentLinkedQueue(pending)
        val threads = wifiThreads.coerceIn(1, pending.size)
        val wifiMeter = SpeedMeter()
        val mobileMeter = SpeedMeter()
        fun startWifiWorkers() = (1..threads).map {
            executor.submit {
                while (failure.get() == null && !cancelled.get()) {
                    val seg = queue.poll() ?: break
                    try {
                        downloadRangeWithRetry(url, destination, seg, doneCounter, totalSize, speedMeter, wifiMeter) { }
                    } catch (e: Exception) {
                        failure.compareAndSet(null, e)
                        cancel()
                    }
                }
            }
        }

        val wifi = startWifiWorkers()
        // Asked for after Wi-Fi has started, so waiting for the mobile network never delays the download.
        val link = if (queue.isEmpty()) null else runCatching { openTurboLink?.invoke() }.getOrNull()
        val stopMobile = AtomicBoolean(false)
        val mobileCalls = ConcurrentHashMap.newKeySet<Call>()
        val mobilePool = link?.let { Executors.newFixedThreadPool(threads) }
        try {
            val mobile = if (link == null || mobilePool == null) emptyList() else {
                log("Turbo Mode: also using mobile data")
                turboMeters = wifiMeter to mobileMeter
                (1..threads).map {
                    mobilePool.submit {
                        while (!stopMobile.get() && failure.get() == null && !cancelled.get()) {
                            val seg = queue.poll() ?: break
                            try {
                                downloadRange(
                                    url, destination, seg, doneCounter, totalSize, speedMeter, {},
                                    link = link.client, calls = mobileCalls, linkMeter = mobileMeter,
                                    onLinkBytes = link.onBytes,
                                )
                            } catch (e: Exception) {
                                queue.add(seg)
                                turboMeters = null
                                if (!stopMobile.getAndSet(true) && !cancelled.get()) {
                                    log("Turbo Mode off for this file (${e.message}), continuing on Wi-Fi")
                                }
                            }
                        }
                    }
                }
            }
            wifi.forEach { it.get() }
            // Wi-Fi ran out of work: don't wait on slower mobile chunks, take them over instead.
            stopMobile.set(true)
            turboMeters = null
            while (mobile.any { !it.isDone }) {
                mobileCalls.forEach { it.cancel() }
                Thread.sleep(50)
            }
            if (queue.isNotEmpty() && failure.get() == null && !cancelled.get()) {
                startWifiWorkers().forEach { it.get() }
            }
            if (cancelled.get() && failure.get() == null) throw DownloadCancelledException()
        } finally {
            turboMeters = null
            stopMobile.set(true)
            mobileCalls.forEach { it.cancel() }
            mobilePool?.shutdownNow()
            // Let mobile threads stop writing before the caller snapshots progress.
            runCatching { mobilePool?.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS) }
            runCatching { link?.close?.invoke() }
        }
    }

    /**
     * IDM-style per-segment recovery: when one connection drops (reset,
     * timeout, early EOF, 5xx) only THAT segment reconnects and continues from
     * its own saved offset (`Range: bytes=start+done-end`) while the other
     * segments keep running -- the whole download no longer fails and restarts
     * its retry cycle because a single socket died. Retries up to
     * [SEGMENT_MAX_RETRIES] times in a row (the counter resets whenever an
     * attempt moved the segment forward), waiting 1s, 2s, 3s, 4s, then 5s (mobile networks need longer than ABDM's fixed 1s),
     * pause/cancel-aware. Expired links, rate limits, disk errors and
     * cancellation are never retried here -- they propagate as before.
     */
    private fun downloadRangeWithRetry(
        url: String,
        destination: File,
        seg: SegmentState,
        doneCounter: AtomicLong,
        totalSize: Long,
        speedMeter: SpeedMeter,
        linkMeter: SpeedMeter? = null,
        persist: () -> Unit,
    ) {
        var failures = 0
        while (true) {
            val doneBefore = seg.done
            try {
                downloadRange(url, destination, seg, doneCounter, totalSize, speedMeter, persist, linkMeter = linkMeter)
                return
            } catch (e: Exception) {
                if (cancelled.get() || !isTransientSegmentError(e)) throw e
                if (seg.done > doneBefore) failures = 0
                failures++
                if (failures > SEGMENT_MAX_RETRIES) throw e
                log("Segment ${seg.start}-${seg.end} dropped (${e.message}) -- reconnecting ($failures/$SEGMENT_MAX_RETRIES)")
                persist()
                val waitMs = (failures * SEGMENT_RETRY_DELAY_MS).coerceAtMost(SEGMENT_RETRY_MAX_DELAY_MS)
                var waited = 0L
                while (waited < waitMs) {
                    checkpoint()
                    Thread.sleep(200)
                    waited += 200
                }
            }
        }
    }

    private fun isTransientSegmentError(e: Exception): Boolean {
        if (e is DownloadCancelledException || e is DownloadValidationException ||
            e is ExpiredLinkException || e is RateLimitedException || e is InterruptedException
        ) return false
        if (e is IOException) return true
        return SEGMENT_TRANSIENT_HTTP.containsMatchIn(e.message.orEmpty())
    }

    private fun downloadRange(
        url: String,
        destination: File,
        seg: SegmentState,
        doneCounter: AtomicLong,
        totalSize: Long,
        speedMeter: SpeedMeter,      // ← shared across all segment workers
        persist: () -> Unit,         // ← throttled sidecar write, called per chunk + once at the end
        link: OkHttpClient? = null,  // Turbo Mode's mobile-data client; null = the normal path
        calls: MutableSet<Call>? = null,
        linkMeter: SpeedMeter? = null,
        onLinkBytes: ((Int) -> Unit)? = null,
    ) {
        val resumeStart = seg.start + seg.done
        if (resumeStart > seg.end) return // already fully downloaded in a prior attempt
        val request = newRequestBuilder(url).header("Range", "bytes=$resumeStart-${seg.end}").build()
        val call = (link ?: segmentClient()).newCall(request)
        activeCalls.add(call)
        calls?.add(call)
        try {
            call.execute().use { response ->
                if (response.isSuccessful) reportServerName(response)
                if (response.code != 206 && response.code != 200) {
                    // Same tokenized/time-limited link expiry a single-connection
                    // download can hit mid-file (see EXPIRED_LINK_CODES in
                    // download() below) -- a multi-connection segment is just as
                    // likely to land on a dead token once it expires partway
                    // through a large file (pixeldrain and similar hosts sign
                    // each byte-range request), so it gets the same IDM-style
                    // "Fetch Link" recovery instead of a dead-end "Segment X-Y
                    // failed" error the user can't do anything about.
                    if (response.code in EXPIRED_LINK_CODES) throw ExpiredLinkException(response.code)
                    if (response.code in RATE_LIMIT_CODES) {
                        val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                            ?.times(1000)?.coerceIn(500L, 15_000L) ?: 1_500L
                        throw RateLimitedException(response.code, retryAfter)
                    }
                    throw RuntimeException("Segment ${seg.start}-${seg.end} failed (HTTP ${response.code})")
                }
                // Mobile data is a different IP: accept only exactly the bytes asked for, from the same file.
                if (link != null) {
                    val range = response.header("Content-Range").orEmpty()
                    if (response.code != 206 || !range.startsWith("bytes $resumeStart-") || !range.endsWith("/$totalSize")) {
                        throw RuntimeException("Server answered differently on mobile data")
                    }
                }
                val body = response.body ?: throw RuntimeException("Empty segment body")
                RandomAccessFile(destination, "rw").use { raf ->
                    raf.seek(resumeStart)
                    body.byteStream().use { input ->
                        val buffer = ByteArray(STREAM_BLOCK_SIZE)
                        while (true) {
                            checkpoint()
                            val read = input.read(buffer)
                            if (read == -1) break
                            if (read == 0) continue
                            raf.write(buffer, 0, read)
                            seg.done += read
                            val done = doneCounter.addAndGet(read.toLong())
                            limiter.acquire(read)
                            speedMeter.record(read.toLong())          // ← sliding window
                            linkMeter?.record(read.toLong())
                            onLinkBytes?.invoke(read)
                            emitProgress(done, totalSize, speedMeter.bps())
                            persist()
                        }
                    }
                }
                // A clean EOF (read() == -1) here doesn't guarantee the server
                // actually sent the full requested range -- a proxy/CDN
                // cutting the response short mid-segment looks identical to a
                // normal finish from this side. Verify the byte count
                // explicitly instead of trusting -1 alone, otherwise a
                // truncated segment silently counts as "done" and the file
                // ships corrupted.
                val expected = seg.end - seg.start + 1
                if (seg.done < expected) {
                    throw IOException("Segment ${seg.start}-${seg.end} ended early (${seg.done}/$expected bytes)")
                }
            }
        } catch (e: IOException) {
            // A cancelled Call closes the socket, which surfaces here as a
            // plain IOException (e.g. "Canceled") rather than our own
            // DownloadCancelledException -- translate it back so callers see
            // a clean cancellation instead of a confusing network error.
            if (cancelled.get()) throw DownloadCancelledException()
            throw e
        } finally {
            activeCalls.remove(call)
            calls?.remove(call)
        }
    }

    // ── Single-connection download (with resume) ───────────────────────────
    fun download(url: String, destination: File) {
        destination.parentFile?.mkdirs()
        cancelled.set(false)
        paused.set(false)

        val existingSize    = if (destination.isFile) destination.length() else 0L
        val requestBuilder  = newRequestBuilder(url)
        if (existingSize > 0) requestBuilder.header("Range", "bytes=$existingSize-")

        val call = client.newCall(requestBuilder.build())
        activeCalls.add(call)
        try {
            call.execute().use { response ->
                if (response.isSuccessful) reportServerName(response)
                when (response.code) {
                    416 -> {
                        log("File already complete: ${destination.name}")
                        return
                    }
                    206 -> {
                        val contentRange = response.header("Content-Range").orEmpty()
                        val matcher = CONTENT_RANGE_TOTAL.matcher(contentRange)
                        val totalSize = if (matcher.find()) {
                            matcher.group(1)!!.toLong()
                        } else {
                            existingSize + (response.header("content-length")?.toLongOrNull() ?: 0L)
                        }
                        if (totalSize > 0 && existingSize >= totalSize) {
                            log("File already complete: ${destination.name}"); return
                        }
                        log("Resuming ${destination.name} from $existingSize bytes")
                        streamToFile(response, destination, existingSize, totalSize, append = true, skipBytes = 0L)
                    }
                    200 -> {
                        val totalSize = response.header("content-length")?.toLongOrNull() ?: 0L
                        if (existingSize > 0 && totalSize > 0 && existingSize >= totalSize) {
                            log("File already complete: ${destination.name}"); return
                        }
                        if (existingSize > 0) {
                            // Non-resumable download resume (AB Download Manager behavior):
                            // Server ignored the Range header and is streaming from byte 0.
                            // Rather than discarding the existing partial file and re-writing from scratch,
                            // stream from the server, discard/fast-forward the first `existingSize` bytes,
                            // and resume appending from `existingSize` onwards to completion.
                            log("Server does not support resuming directly; catching up to $existingSize bytes")
                            streamToFile(response, destination, initial = 0L, totalSize = totalSize, append = true, skipBytes = existingSize)
                        } else {
                            streamToFile(response, destination, 0L, totalSize, append = false, skipBytes = 0L)
                        }
                    }
                    else -> {
                        // Any tokenized/time-limited direct link -- not just
                        // FuckingFast's -- can come back with one of these once
                        // its token expires or the CDN drops it. Generalized
                        // from the old dl.fuckingfast.co-only check so every
                        // site's expired link gets the same IDM-style "Fetch
                        // Link" recovery (re-resolve for share links, re-fetch
                        // from the source page for a plain direct URL) instead
                        // of just failing outright.
                        if (response.code in EXPIRED_LINK_CODES) throw ExpiredLinkException(response.code)
                        throw RuntimeException("Failed to download file (HTTP ${response.code})")
                    }
                }
            }
        } catch (e: IOException) {
            // Cancelling closes the socket, which surfaces here as a plain
            // IOException rather than DownloadCancelledException directly --
            // translate it so a Cancel tap reads as "Cancelled", not a
            // confusing network error.
            if (cancelled.get()) throw DownloadCancelledException()
            throw e
        } finally {
            activeCalls.remove(call)
        }
        log("Downloaded ${destination.name}")
    }

    private fun streamToFile(
        response: Response,
        destination: File,
        initial: Long,
        totalSize: Long,
        append: Boolean,
        skipBytes: Long = 0L
    ) {
        val body       = response.body ?: throw RuntimeException("Empty response body")
        var done       = initial
        val speedMeter = SpeedMeter()           // ← per-download sliding window

        // ABDM-style pre-flight for single-connection: validated folder +
        // free-space check for the remaining bytes before streaming. When the
        // total is known and we're starting fresh, sparse-reserve it up front
        // so a full disk fails fast instead of mid-stream.
        try {
            prepareDestinationFolder(destination)
            if (totalSize > 0) {
                val existing = if (destination.isFile) destination.length() else 0L
                val remaining = (totalSize - if (append) existing.coerceAtMost(totalSize) else 0L)
                    .coerceAtLeast(0L)
                if (remaining > 0) {
                    val free = DiskStat.getRemainingSpace(destination)
                    if (free >= 0 && free < remaining) {
                        throw NoSpaceInStorageException(free, remaining)
                    }
                    if (!append) {
                        EmptyFileCreator.prepareFile(destination, totalSize)
                    }
                }
            }
        } catch (e: DownloadValidationException) {
            throw e
        } catch (e: Exception) {
            // Don't wrap validation errors twice.
            if (e is DownloadValidationException) throw e
            throw PrepareDestinationFailedException(e)
        }

        RandomAccessFile(destination, "rw").use { raf ->
            if (append) {
                if (skipBytes > 0) {
                    raf.seek(skipBytes)
                } else {
                    raf.seek(destination.length())
                }
            } else {
                raf.setLength(0)
                raf.seek(0)
            }
            body.byteStream().use { input ->
                val buffer = ByteArray(STREAM_BLOCK_SIZE)
                var skipped = 0L

                // 1. Fast-forward through already-downloaded bytes if server sent full stream (non-resumable resume)
                while (skipped < skipBytes) {
                    checkpoint()
                    val toRead = (skipBytes - skipped).coerceAtMost(STREAM_BLOCK_SIZE.toLong()).toInt()
                    val read = input.read(buffer, 0, toRead)
                    if (read == -1) {
                        throw IOException("Server closed connection while fast-forwarding to resume position ($skipped/$skipBytes bytes)")
                    }
                    if (read == 0) continue
                    skipped += read
                    done += read
                    limiter.acquire(read)
                    speedMeter.record(read.toLong())
                    emitProgress(done, totalSize, speedMeter.bps())
                }

                // 2. Stream remaining content and write directly to file
                while (true) {
                    checkpoint()
                    val read = input.read(buffer)
                    if (read == -1) break
                    if (read == 0) continue
                    raf.write(buffer, 0, read)
                    done += read
                    limiter.acquire(read)
                    speedMeter.record(read.toLong())              // ← sliding window
                    emitProgress(done, totalSize, speedMeter.bps())
                }
            }
        }

        emitProgress(done, totalSize, 0.0, force = true)

        val finalSize = destination.length()
        if (totalSize > 0 && finalSize < totalSize) {
            throw RuntimeException("Download incomplete: $finalSize/$totalSize bytes")
        }
    }
}
