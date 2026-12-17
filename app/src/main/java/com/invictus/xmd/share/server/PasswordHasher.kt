package com.invictus.xmd.share.server

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Salted PBKDF2 for the optional access password (access control on a LAN, not secrecy). */
object PasswordHasher {
    private const val ITERATIONS = 100_000
    private const val KEY_BITS = 256

    fun hash(password: String): Pair<String, String> {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return Base64.getEncoder().encodeToString(salt) to Base64.getEncoder().encodeToString(derive(password, salt))
    }

    fun verify(password: String, saltB64: String, hashB64: String): Boolean {
        return try {
            val salt = Base64.getDecoder().decode(saltB64)
            val expected = Base64.getDecoder().decode(hashB64)
            MessageDigest.isEqual(expected, derive(password, salt))
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    private fun derive(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_BITS)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }
}
