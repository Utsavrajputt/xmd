package com.invictus.xmd.utils.storage

import java.io.File
import java.security.MessageDigest

/** Computes and compares file hashes; the algorithm is guessed from the expected hash's length. */
object ChecksumVerifier {

    enum class Algo(val jca: String, val label: String, val hexLength: Int) {
        MD5("MD5", "MD5", 32),
        SHA1("SHA-1", "SHA-1", 40),
        SHA256("SHA-256", "SHA-256", 64),
    }

    /** Strips spaces/colons and an optional "sha256:" prefix, lowercases. */
    fun normalize(raw: String): String =
        raw.trim().substringAfter(':', raw.trim()).filter { !it.isWhitespace() && it != ':' }.lowercase()

    fun detect(raw: String): Algo? {
        val h = normalize(raw)
        if (h.isEmpty() || !h.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return Algo.values().firstOrNull { it.hexLength == h.length }
    }

    /** Blocking; call off the main thread. [onProgress] gets 0..1. */
    fun compute(file: File, algo: Algo, onProgress: (Float) -> Unit = {}): String {
        val md = MessageDigest.getInstance(algo.jca)
        val total = file.length().coerceAtLeast(1L)
        var done = 0L
        file.inputStream().buffered(1 shl 16).use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                done += n
                onProgress((done.toFloat() / total).coerceIn(0f, 1f))
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
