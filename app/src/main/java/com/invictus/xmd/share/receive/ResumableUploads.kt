package com.invictus.xmd.share.receive

import com.invictus.xmd.share.server.TransferStats
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** A newer request for the same upload took over, so this one must stop writing. */
class UploadSupersededException : IOException("superseded")

/**
 * State behind chunked, resumable uploads.
 *
 * The bytes received so far live in a hidden partial file inside the destination folder, so its
 * length is the resume offset and it survives a page reload or a server restart. [indexFile]
 * remembers where those partial files are (and which Downloads row belongs to each), so abandoned
 * ones can be deleted after [MAX_AGE_MS].
 */
class ResumableUploads(
    private val indexFile: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    class Upload internal constructor(val part: File) {
        internal var generation = 0
        internal var writers = 0
        internal var lastActiveMs = 0L
        var session: ReceiveRecorder.Session? = null
        var track: TransferStats.Handle? = null
        /** The client's id for its current attempt. */
        var token = ""
        /** Partial length when [track] began; stats count only what arrives after it. */
        var trackBase = 0L
    }

    class Claim internal constructor(val upload: Upload, private val generation: Int) {
        /** Runs [block] only while no newer request has taken this upload over. */
        fun <T> exclusive(block: () -> T): T = synchronized(upload) {
            if (upload.generation != generation) throw UploadSupersededException()
            block()
        }

        val isCurrent: Boolean get() = synchronized(upload) { upload.generation == generation }
    }

    private val lock = Any()
    private val open = HashMap<String, Upload>() // partial path -> state
    private val approved = HashSet<String>()
    private val finished = LinkedHashMap<String, String>() // part path + client token -> saved path
    private val cancelled = LinkedHashSet<String>() // part path + client token, cancelled on the phone
    private val index: LinkedHashMap<String, String> by lazy { readIndex() } // partial path -> row id

    fun isApproved(key: String): Boolean = synchronized(lock) { key in approved }
    fun approve(key: String) { synchronized(lock) { approved.add(key) } }

    /** Saved path of an upload that already completed, for a client that lost the last reply. */
    fun finishedPath(part: File, token: String): String? = synchronized(lock) { finished[part.path + "\n" + token] }

    /**
     * True once the owner cancelled this attempt. The client may only see a dropped connection, so
     * without this it would retry and upload the file again.
     */
    fun wasCancelled(part: File, token: String): Boolean = synchronized(lock) { part.path + "\n" + token in cancelled }

    fun claim(part: File): Claim {
        val u = synchronized(lock) {
            open.getOrPut(part.path) { Upload(part) }.also {
                it.writers++
                it.lastActiveMs = clock()
            }
        }
        // Taken outside [lock]: completed() holds the upload while it takes [lock].
        return Claim(u, synchronized(u) { ++u.generation })
    }

    fun release(claim: Claim) {
        synchronized(lock) {
            claim.upload.writers--
            claim.upload.lastActiveMs = clock()
        }
    }

    /** Downloads row id used for this partial file before, so resuming reuses the same row. */
    fun rowId(part: File): String? = synchronized(lock) { index[part.path]?.takeIf { it.isNotEmpty() } }

    fun remember(part: File, rowId: String) {
        synchronized(lock) {
            if (index[part.path] != rowId) {
                index[part.path] = rowId
                writeIndex()
            }
        }
    }

    /** The connection dropped or the sender went quiet: the row shows Interrupted, the partial file stays. */
    fun interrupted(u: Upload, reason: String = "Interrupted") {
        synchronized(u) {
            u.session?.fail(reason)
            u.track?.finish(false)
            u.session = null
            u.track = null
        }
    }

    /** Cancelled by either side: the partial file is deleted. */
    fun discard(part: File, reason: String = "Cancelled") {
        val u = synchronized(lock) { open.remove(part.path) }
        if (u != null) synchronized(u) {
            if (u.session?.isCancelled == true) synchronized(lock) { cancelled.add(part.path + "\n" + u.token) }
            u.generation++
            interrupted(u, reason)
        }
        part.delete()
        forget(part)
    }

    fun completed(u: Upload, token: String, savedPath: String, saved: File) {
        synchronized(u) {
            u.session?.finish(saved.path, saved.name, saved.length())
            u.track?.finish(true)
            u.session = null
            u.track = null
        }
        synchronized(lock) {
            open.remove(u.part.path)
            finished[u.part.path + "\n" + token] = savedPath
            while (finished.size > 64) finished.remove(finished.keys.first())
        }
        forget(u.part)
    }

    /** Call regularly: closes idle rows and deletes partial files untouched for [MAX_AGE_MS]. */
    fun sweep() {
        val now = clock()
        val (cancelled, idle) = synchronized(lock) {
            val withRow = open.values.filter { it.session != null }
            withRow.filter { it.writers == 0 && it.session?.isCancelled == true } to
                withRow.filter { it.writers == 0 && now - it.lastActiveMs > IDLE_MS }
        }
        cancelled.forEach { discard(it.part) }
        idle.forEach { interrupted(it) }
        val stale = synchronized(lock) {
            index.keys.filter { path ->
                (open[path]?.writers ?: 0) == 0 &&
                    File(path).let { !it.exists() || now - it.lastModified() > MAX_AGE_MS }
            }
        }
        stale.forEach { discard(File(it), "Interrupted") }
    }

    /** Server stopped. Partial files stay for the next run. */
    fun closeAll() {
        val all = synchronized(lock) {
            val v = open.values.toList()
            open.clear()
            approved.clear()
            v
        }
        all.forEach { u -> synchronized(u) { u.generation++; interrupted(u) } }
    }

    private fun forget(part: File) {
        synchronized(lock) { if (index.remove(part.path) != null) writeIndex() }
    }

    private fun readIndex(): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        runCatching {
            indexFile.readLines().forEach { line ->
                val tab = line.indexOf('\t')
                if (tab >= 0) map[line.substring(tab + 1)] = line.substring(0, tab)
            }
        }
        return map
    }

    private fun writeIndex() {
        runCatching { indexFile.writeText(index.entries.joinToString("") { "${it.value}\t${it.key}\n" }) }
    }

    companion object {
        const val INDEX_FILE = "share_resume.txt"

        /**
         * Deletes abandoned partial files while no server is running (a running one does this in
         * [sweep]). Only files this class created, listed in [indexFile], are touched.
         */
        fun deleteStale(indexFile: File, now: Long = System.currentTimeMillis()) {
            if (!indexFile.exists()) return
            val uploads = ResumableUploads(indexFile) { now }
            uploads.index.keys.toList().forEach { path ->
                val part = File(path)
                val ours = part.name.startsWith(".resume-") && part.name.endsWith(".part")
                if (ours && (!part.exists() || now - part.lastModified() > MAX_AGE_MS)) uploads.discard(part, "Interrupted")
            }
        }

        const val IDLE_MS = 60_000L
        const val MAX_AGE_MS = 6L * 60 * 60 * 1000

        /** Hidden (dot) name, so listings and zips skip it. Same file picked again gives the same name. */
        fun partName(dir: String, name: String, size: Long, modified: Long): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$dir\u0000$name\u0000$size\u0000$modified".toByteArray())
            return ".resume-" + digest.take(12).joinToString("") { "%02x".format(it) } + ".part"
        }
    }
}
