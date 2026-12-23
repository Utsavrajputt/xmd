package com.invictus.xmd.share.receive

/**
 * Turns a running byte count into throttled progress samples with a smoothed speed,
 * so the Downloads row updates about twice a second instead of on every buffer.
 */
class ProgressMeter(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val intervalMs: Long = 500,
    startBytes: Long = 0,
) {
    data class Sample(val bytes: Long, val speedBps: Double)

    private var lastMs = clock()
    private var lastBytes = startBytes
    private var speed = 0.0

    /** Returns a sample when it is time to publish one, otherwise null. [totalBytes] is cumulative. */
    fun onBytes(totalBytes: Long): Sample? {
        val now = clock()
        val dtMs = now - lastMs
        if (dtMs < intervalMs) return null
        val instant = (totalBytes - lastBytes) * 1000.0 / dtMs
        speed = if (speed == 0.0) instant else 0.6 * speed + 0.4 * instant
        lastMs = now
        lastBytes = totalBytes
        return Sample(totalBytes, speed)
    }
}
