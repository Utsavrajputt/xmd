package com.invictus.xmd.share.server

/** Parses a single HTTP `Range: bytes=...` header against a known file size. */
object RangeParser {
    sealed interface Result {
        /** No (usable) range: send the whole body with 200. */
        data object None : Result
        /** Valid syntax but outside the file: 416. */
        data object Unsatisfiable : Result
        data class Partial(val start: Long, val end: Long) : Result
    }

    fun parse(header: String?, size: Long): Result {
        if (header == null) return Result.None
        val h = header.trim()
        if (!h.startsWith("bytes=", ignoreCase = true)) return Result.None
        val spec = h.substring(6).trim()
        // Multi-range is optional in the RFC; answer with the full body instead.
        if (spec.contains(',')) return Result.None
        val dash = spec.indexOf('-')
        if (dash < 0) return Result.None
        val a = spec.substring(0, dash).trim()
        val b = spec.substring(dash + 1).trim()

        if (a.isEmpty()) {
            val n = b.toLongOrNull() ?: return Result.None
            if (n <= 0L || size == 0L) return Result.Unsatisfiable
            return Result.Partial(maxOf(0L, size - n), size - 1)
        }
        val start = a.toLongOrNull() ?: return Result.None
        if (start < 0L) return Result.None
        val end = if (b.isEmpty()) size - 1 else (b.toLongOrNull() ?: return Result.None)
        if (b.isNotEmpty() && end < start) return Result.Unsatisfiable
        if (start >= size) return Result.Unsatisfiable
        return Result.Partial(start, minOf(end, size - 1))
    }
}
