package com.invictus.xmd.share.server

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Self-signed certificate for the optional HTTPS mode. Generated once, kept in a PKCS12 file in the
 * app's private storage and reused until it is within a month of expiring. Browsers will warn that
 * it is not trusted (nobody signed it); the traffic itself is still encrypted.
 *
 * The X.509 structure is written by hand (DER) and signed with the platform's own RSA, so no
 * crypto library has to ship in the APK. [Der] only knows the few shapes this certificate needs.
 */
object TlsCertificate {
    const val ALIAS = "xmd-transfer"
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val VALID_DAYS = 3650L
    private const val RENEW_BEFORE_DAYS = 30L

    class Material(val keyStore: KeyStore, val alias: String, val password: CharArray)

    /** Loads the stored certificate, or creates (and stores) a new one. Call off the main thread. */
    fun load(file: File, password: CharArray): Material {
        if (file.isFile) {
            val existing = runCatching {
                val ks = KeyStore.getInstance("PKCS12")
                file.inputStream().use { ks.load(it, password) }
                val cert = ks.getCertificate(ALIAS) as X509Certificate
                cert.checkValidity(Date(System.currentTimeMillis() + RENEW_BEFORE_DAYS * DAY_MS))
                checkNotNull(ks.getKey(ALIAS, password))
                Material(ks, ALIAS, password)
            }.getOrNull()
            if (existing != null) return existing
        }
        return generate(file, password)
    }

    private fun generate(file: File, password: CharArray): Material {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val der = buildCertificate(
            publicKeyInfo = keys.public.encoded,
            notBefore = Date(now - DAY_MS),
            notAfter = Date(now + VALID_DAYS * DAY_MS),
            serial = BigInteger(64, SecureRandom()).setBit(62), // never zero
            sign = { data -> Signature.getInstance("SHA256withRSA").run { initSign(keys.private); update(data); sign() } },
        )
        // Parsing it back both validates the structure and gives a plain platform certificate.
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der))

        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry(ALIAS, keys.private, password, arrayOf(cert))
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.outputStream().use { ks.store(it, password) }
        file.delete()
        check(tmp.renameTo(file)) { "could not store certificate" }
        return Material(ks, ALIAS, password)
    }

    /**
     * v3 certificate: CN=XMD Transfer, self-issued, sha256WithRSA, extensions: basicConstraints
     * (CA:false), keyUsage (digitalSignature, keyEncipherment), extKeyUsage (serverAuth),
     * subjectAltName (DNS:localhost, IP:127.0.0.1). [publicKeyInfo] is the key's X.509
     * SubjectPublicKeyInfo encoding; [sign] returns an RSA-SHA256 signature of the given bytes.
     */
    internal fun buildCertificate(
        publicKeyInfo: ByteArray,
        notBefore: Date,
        notAfter: Date,
        serial: BigInteger,
        sign: (ByteArray) -> ByteArray,
    ): ByteArray {
        val sigAlg = Der.sequence(Der.oid(OID_SHA256_RSA), Der.nullValue())
        val name = Der.sequence(Der.set(Der.sequence(Der.oid(OID_CN), Der.utf8("XMD Transfer"))))

        val extensions = Der.sequence(
            extension(OID_BASIC_CONSTRAINTS, critical = true, value = Der.sequence()),
            extension(OID_KEY_USAGE, critical = true, value = byteArrayOf(0x03, 0x02, 0x05, 0xA0.toByte())),
            extension(OID_EXT_KEY_USAGE, critical = false, value = Der.sequence(Der.oid(OID_SERVER_AUTH))),
            extension(
                OID_SAN, critical = false,
                value = Der.sequence(
                    Der.tagged(0x82, "localhost".toByteArray(Charsets.US_ASCII)),
                    Der.tagged(0x87, byteArrayOf(127, 0, 0, 1)),
                ),
            ),
        )

        val tbs = Der.sequence(
            Der.tagged(0xA0, Der.integer(BigInteger.valueOf(2))), // version: v3
            Der.integer(serial),
            sigAlg,
            name,
            Der.sequence(Der.utcTime(notBefore), Der.utcTime(notAfter)),
            name,
            publicKeyInfo,
            Der.tagged(0xA3, extensions),
        )
        val signature = sign(tbs)
        return Der.sequence(tbs, sigAlg, Der.bitString(signature))
    }

    private fun extension(oid: ByteArray, critical: Boolean, value: ByteArray): ByteArray =
        if (critical) Der.sequence(Der.oid(oid), Der.tagged(0x01, byteArrayOf(0xFF.toByte())), Der.tagged(0x04, value))
        else Der.sequence(Der.oid(oid), Der.tagged(0x04, value))

    // OID contents (the bytes after the 0x06 tag and length).
    private val OID_SHA256_RSA = bytes(0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x0B) // 1.2.840.113549.1.1.11
    private val OID_CN = bytes(0x55, 0x04, 0x03) // 2.5.4.3
    private val OID_BASIC_CONSTRAINTS = bytes(0x55, 0x1D, 0x13) // 2.5.29.19
    private val OID_KEY_USAGE = bytes(0x55, 0x1D, 0x0F) // 2.5.29.15
    private val OID_EXT_KEY_USAGE = bytes(0x55, 0x1D, 0x25) // 2.5.29.37
    private val OID_SAN = bytes(0x55, 0x1D, 0x11) // 2.5.29.17
    private val OID_SERVER_AUTH = bytes(0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x01) // 1.3.6.1.5.5.7.3.1

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** Minimal DER writer: just the types a certificate uses. */
    private object Der {
        fun tagged(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            val n = content.size
            when {
                n < 0x80 -> out.write(n)
                n < 0x100 -> { out.write(0x81); out.write(n) }
                else -> { out.write(0x82); out.write(n shr 8); out.write(n and 0xFF) }
            }
            out.write(content)
            return out.toByteArray()
        }

        private fun concat(parts: Array<out ByteArray>): ByteArray {
            val out = ByteArrayOutputStream()
            parts.forEach { out.write(it) }
            return out.toByteArray()
        }

        fun sequence(vararg parts: ByteArray) = tagged(0x30, concat(parts))
        fun set(vararg parts: ByteArray) = tagged(0x31, concat(parts))
        fun oid(content: ByteArray) = tagged(0x06, content)
        fun nullValue() = byteArrayOf(0x05, 0x00)
        fun utf8(s: String) = tagged(0x0C, s.toByteArray(Charsets.UTF_8))

        /** Positive integers only; toByteArray() already adds the leading zero when the top bit is set. */
        fun integer(v: BigInteger) = tagged(0x02, v.toByteArray())

        /** UTCTime (yyMMddHHmmssZ); valid for years 1950-2049, which covers a ten-year certificate. */
        fun utcTime(d: Date): ByteArray {
            val f = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            return tagged(0x17, f.format(d).toByteArray(Charsets.US_ASCII))
        }

        fun bitString(content: ByteArray) = tagged(0x03, byteArrayOf(0) + content)
    }
}
