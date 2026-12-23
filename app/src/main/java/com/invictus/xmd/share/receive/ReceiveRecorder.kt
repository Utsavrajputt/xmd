package com.invictus.xmd.share.receive

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/** Where receive progress is recorded (the Downloads queue in the app; a fake in tests). */
interface ReceiveSink {
    fun start(id: String, fileName: String, source: String, saveDir: String, bytesTotal: Long, startedAtMs: Long)
    fun progress(id: String, bytesDone: Long, bytesTotal: Long, speedBps: Double)
    fun finish(id: String, filePath: String, fileName: String, sizeBytes: Long)
    fun fail(id: String, error: String)
}

/** The receiving user cancelled this upload from the Downloads list. */
class ReceiveCancelledException : IOException("cancelled")

/** Creates one [Session] per incoming file and keeps the sink up to date. */
class ReceiveRecorder(
    private val sink: ReceiveSink,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    inner class Session internal constructor(
        val id: String,
        private val expectedBytes: Long,
        startBytes: Long,
    ) {
        private val meter = ProgressMeter(clock, startBytes = startBytes)
        private var closed = false

        val isCancelled: Boolean get() = ReceiveRegistry.isCancelled(id)

        /** Cumulative bytes received so far. Publishes at most every ~500 ms. */
        fun onBytes(total: Long) {
            val sample = meter.onBytes(total) ?: return
            val expected = if (expectedBytes > 0) maxOf(expectedBytes, total) else 0L
            sink.progress(id, sample.bytes, expected, sample.speedBps)
        }

        fun finish(filePath: String, fileName: String, sizeBytes: Long) {
            if (closed) return
            closed = true
            ReceiveRegistry.unregister(id)
            sink.finish(id, filePath, fileName, sizeBytes)
        }

        fun fail(error: String) {
            if (closed) return
            closed = true
            ReceiveRegistry.unregister(id)
            sink.fail(id, error)
        }
    }

    /** [expectedBytes] is the request size when known (0 otherwise); it only drives the progress bar. */
    fun begin(
        ip: String,
        fileName: String,
        saveDir: String,
        expectedBytes: Long,
        /** Reuses an earlier row (a resumed upload) instead of adding a second one. */
        reuseId: String? = null,
        /** Bytes already on disk, so they don't count towards the speed. */
        startBytes: Long = 0,
    ): Session {
        val id = reuseId ?: newId()
        ReceiveRegistry.register(id)
        sink.start(id, fileName, "wifi://$ip/$fileName", saveDir, expectedBytes, clock())
        return Session(id, expectedBytes, startBytes)
    }
}

/** Copies [input] to [out], reporting progress and stopping with [ReceiveCancelledException] when cancelled. */
fun copyReceiving(input: InputStream, out: OutputStream, session: ReceiveRecorder.Session, bufferSize: Int = 256 * 1024): Long {
    val buf = ByteArray(bufferSize)
    var total = 0L
    while (true) {
        if (session.isCancelled) throw ReceiveCancelledException()
        val n = input.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
        total += n
        session.onBytes(total)
    }
    if (session.isCancelled) throw ReceiveCancelledException()
    return total
}
