package com.invictus.xmd.share.storage

/**
 * Validates and normalizes client-supplied paths. Everything the server touches is
 * relative to the shared root; absolute paths, traversal and hidden names never get through.
 */
object PathGuard {
    private const val MAX_LEN = 4096

    /**
     * Returns the normalized relative path ("" for the root) or null when [raw] is not allowed:
     * absolute paths, backslashes, control chars / NUL, "." / ".." segments, hidden (dot) segments.
     */
    fun normalize(raw: String?): String? {
        if (raw == null || raw.isEmpty()) return ""
        if (raw.length > MAX_LEN) return null
        if (raw.startsWith("/")) return null
        for (c in raw) {
            if (c == '\\' || c.code < 0x20 || c.code == 0x7f) return null
        }
        val parts = raw.split('/').filter { it.isNotEmpty() }
        if (parts.any { it.startsWith(".") }) return null
        return parts.joinToString("/")
    }
}
