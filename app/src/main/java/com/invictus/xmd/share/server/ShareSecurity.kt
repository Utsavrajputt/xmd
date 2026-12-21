package com.invictus.xmd.share.server

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

interface PasswordStore {
    val hasPassword: Boolean
    fun verifyPassword(password: String): Boolean
}

/**
 * Password gate for the server: Basic auth (curl) or a random session cookie (browser),
 * with per-IP throttling after repeated failures. No password set means open access
 * (the server is still read-only by default).
 */
class ShareSecurity(
    private val store: PasswordStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    sealed interface Decision {
        /** [newSession] is a token to set as a cookie, when one was issued. */
        data class Allowed(val newSession: String? = null) : Decision
        data object Unauthorized : Decision
        data class Locked(val retryAfterSec: Int) : Decision
    }

    private class Fail { var count = 0; var lockedUntil = 0L }

    private val sessions = ConcurrentHashMap<String, Long>()
    private val verified = ConcurrentHashMap<String, Long>()
    private val fails = ConcurrentHashMap<String, Fail>()
    private val rng = SecureRandom()

    fun check(ip: String, authHeader: String?, sessionToken: String?, wantsSession: Boolean): Decision {
        if (!store.hasPassword) return Decision.Allowed()
        val now = clock()
        prune(now)

        fails[ip]?.let { f ->
            if (f.lockedUntil > now) return Decision.Locked(((f.lockedUntil - now + 999) / 1000).toInt())
        }
        if (sessionToken != null && (sessions[sessionToken] ?: 0L) > now) return Decision.Allowed()

        val password = basicPassword(authHeader) ?: return Decision.Unauthorized
        val key = sha256Hex(authHeader!!)
        val ok = (verified[key] ?: 0L) > now || store.verifyPassword(password)
        if (ok) {
            verified[key] = now + SESSION_MS
            fails.remove(ip)
            if (!wantsSession) return Decision.Allowed()
            val token = newToken()
            sessions[token] = now + SESSION_MS
            return Decision.Allowed(token)
        }

        val f = fails.getOrPut(ip) { Fail() }
        synchronized(f) {
            f.count++
            if (f.count >= MAX_FAILS) {
                f.count = 0
                f.lockedUntil = now + LOCK_MS
            }
        }
        return if (f.lockedUntil > now) Decision.Locked((LOCK_MS / 1000).toInt()) else Decision.Unauthorized
    }

    /** Call when the password changes or is cleared: drops every session and cached login. */
    fun invalidateAll() {
        sessions.clear(); verified.clear(); fails.clear()
    }

    private fun basicPassword(header: String?): String? {
        if (header == null || !header.startsWith("Basic ", ignoreCase = true)) return null
        return try {
            val decoded = String(Base64.getDecoder().decode(header.substring(6).trim()), Charsets.UTF_8)
            val i = decoded.indexOf(':')
            if (i < 0) null else decoded.substring(i + 1)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun newToken(): String {
        val b = ByteArray(24); rng.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    private fun sha256Hex(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun prune(now: Long) {
        if (sessions.size > 256) sessions.entries.removeIf { it.value <= now }
        if (verified.size > 256) verified.entries.removeIf { it.value <= now }
        if (fails.size > 256) fails.entries.removeIf { it.value.lockedUntil <= now && it.value.count == 0 }
    }

    companion object {
        const val COOKIE_NAME = "xmd_session"
        const val SESSION_MS = 12L * 60 * 60 * 1000
        private const val MAX_FAILS = 5
        private const val LOCK_MS = 60_000L

        fun cookieHeader(token: String, secure: Boolean = false): String =
            "$COOKIE_NAME=$token; Path=/; HttpOnly; SameSite=Strict; Max-Age=${SESSION_MS / 1000}" + if (secure) "; Secure" else ""
    }
}
