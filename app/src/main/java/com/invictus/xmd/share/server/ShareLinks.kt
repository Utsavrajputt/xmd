package com.invictus.xmd.share.server

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom
import java.util.Base64

/**
 * Expiring links that give read-only access to exactly one file or folder (as a zip), without
 * the password. They live in memory only: stopping the server, or the app being killed, ends them.
 * The token is 192 random bits, so it can't be guessed; it never encodes the path.
 */
class ShareLinks(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val random: SecureRandom = SecureRandom(),
) {
    data class Link(
        val token: String,
        /** Path relative to the shared root; never empty (the whole root can't be shared). */
        val path: String,
        val name: String,
        val isDir: Boolean,
        val expiresAt: Long,
    )

    private val lock = Any()
    private val map = LinkedHashMap<String, Link>()
    private val _links = MutableStateFlow<List<Link>>(emptyList())

    /** Active links, oldest first, for the Transfer screen. */
    val links: StateFlow<List<Link>> = _links.asStateFlow()

    /** [ttlSec] is clamped to [MIN_TTL_SEC]..[MAX_TTL_SEC]. */
    fun create(path: String, name: String, isDir: Boolean, ttlSec: Long): Link {
        val ttl = ttlSec.coerceIn(MIN_TTL_SEC, MAX_TTL_SEC)
        val bytes = ByteArray(24).also { random.nextBytes(it) }
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val link = Link(token, path, name, isDir, clock() + ttl * 1000)
        synchronized(lock) {
            if (map.size >= MAX_LINKS) map.remove(map.keys.first())
            map[token] = link
            publish()
        }
        return link
    }

    /** The live link for [token], or null when unknown or expired. */
    fun resolve(token: String): Link? = synchronized(lock) {
        val l = map[token] ?: return null
        if (l.expiresAt <= clock()) {
            map.remove(token); publish(); return null
        }
        l
    }

    fun revoke(token: String) {
        synchronized(lock) { if (map.remove(token) != null) publish() }
    }

    /** Drops expired links so the list on the phone doesn't show dead ones. */
    fun prune() {
        synchronized(lock) { publish() }
    }

    /** Server stopped: every link dies with it. */
    fun clear() {
        synchronized(lock) { map.clear(); publish() }
    }

    private fun publish() {
        val now = clock()
        map.entries.removeIf { it.value.expiresAt <= now }
        _links.value = map.values.toList()
    }

    companion object {
        const val MIN_TTL_SEC = 60L
        const val MAX_TTL_SEC = 7L * 24 * 3600
        private const val MAX_LINKS = 100
    }
}
