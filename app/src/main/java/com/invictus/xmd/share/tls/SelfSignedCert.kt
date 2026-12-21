package com.invictus.xmd.share.tls

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Builds a self-signed X.509 v3 certificate by hand (DER) so Transfer needs no extra crypto library.
 * No public CA issues certificates for private IPs, so a self-signed one with the phone's addresses
 * in the Subject Alternative Name is the only option; browsers show a one-time warning for it.
 */
object SelfSignedCert {
    class Generated(val keyPair: KeyPair, val certificate: X509Certificate)

    const val VALID_DAYS = 365L

    /** [hosts]: IPv4 literals become iPAddress entries, everything else a dNSName. */
    fun generate(hosts: Collection<String>, nowMs: Long = System.currentTimeMillis(), random: SecureRandom = SecureRandom()): Generated {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, random) }.generateKeyPair()
        val name = name("XMD Transfer")
        val serial = BigInteger(63, random).add(BigInteger.ONE)
        val notBefore = nowMs - DAY_MS // tolerate clients whose clock is a little behind
        val notAfter = nowMs + VALID_DAYS * DAY_MS

        val sigAlg = Der.seq(Der.oid("1.2.840.113549.1.1.11"), Der.NULL) // sha256WithRSAEncryption
        val tbs = Der.seq(
            Der.tlv(0xA0, Der.int(BigInteger.valueOf(2))), // version v3
            Der.int(serial),
            sigAlg,
            name,
            Der.seq(Der.utcTime(notBefore), Der.utcTime(notAfter)),
            name,
            kp.public.encoded, // SubjectPublicKeyInfo, already DER
            Der.tlv(0xA3, Der.seq(*extensions(hosts))),
        )
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(kp.private)
            update(tbs)
            sign()
        }
        val der = Der.seq(tbs, sigAlg, Der.bitString(sig))
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        return Generated(kp, cert)
    }

    private fun name(cn: String) = Der.seq(Der.tlv(0x31, Der.seq(Der.oid("2.5.4.3"), Der.tlv(0x0C, cn.toByteArray()))))

    private fun extensions(hosts: Collection<String>): Array<ByteArray> {
        val san = Der.seq(*hosts.distinct().map { h ->
            val ip = ipv4(h)
            if (ip != null) Der.tlv(0x87, ip) else Der.tlv(0x82, h.toByteArray(Charsets.US_ASCII))
        }.toTypedArray())
        return arrayOf(
            ext("2.5.29.19", critical = true, value = Der.seq()),                       // basicConstraints: not a CA
            ext("2.5.29.15", critical = true, value = byteArrayOf(0x03, 0x02, 0x05, 0xA0.toByte())), // digitalSignature, keyEncipherment
            ext("2.5.29.37", critical = false, value = Der.seq(Der.oid("1.3.6.1.5.5.7.3.1"))),       // serverAuth
            ext("2.5.29.17", critical = false, value = san),
        )
    }

    private fun ext(oid: String, critical: Boolean, value: ByteArray): ByteArray {
        val parts = ArrayList<ByteArray>()
        parts += Der.oid(oid)
        if (critical) parts += Der.tlv(0x01, byteArrayOf(0xFF.toByte()))
        parts += Der.tlv(0x04, value)
        return Der.seq(*parts.toTypedArray())
    }

    internal fun ipv4(s: String): ByteArray? {
        val p = s.split('.')
        if (p.size != 4) return null
        val out = ByteArray(4)
        for (i in 0..3) {
            val n = p[i].toIntOrNull() ?: return null
            if (n !in 0..255 || p[i].length > 3) return null
            out[i] = n.toByte()
        }
        return out
    }

    private const val DAY_MS = 86_400_000L

    internal object Der {
        val NULL = byteArrayOf(0x05, 0x00)

        fun length(n: Int): ByteArray = when {
            n < 0x80 -> byteArrayOf(n.toByte())
            n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
            n < 0x10000 -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
            else -> error("too long")
        }

        fun tlv(tag: Int, vararg parts: ByteArray): ByteArray {
            val body = ByteArrayOutputStream().also { o -> parts.forEach { o.write(it) } }.toByteArray()
            return ByteArrayOutputStream().also { it.write(tag); it.write(length(body.size)); it.write(body) }.toByteArray()
        }

        fun seq(vararg parts: ByteArray) = tlv(0x30, *parts)
        fun int(v: BigInteger) = tlv(0x02, v.toByteArray())
        fun bitString(b: ByteArray) = tlv(0x03, byteArrayOf(0), b)

        fun oid(s: String): ByteArray {
            val a = s.split('.').map { it.toLong() }
            val out = ByteArrayOutputStream()
            out.write((a[0] * 40 + a[1]).toInt())
            for (i in 2 until a.size) {
                var v = a[i]
                val chunk = ArrayList<Int>()
                chunk += (v and 0x7F).toInt()
                v = v shr 7
                while (v > 0) { chunk += ((v and 0x7F) or 0x80).toInt(); v = v shr 7 }
                chunk.reversed().forEach { out.write(it) }
            }
            return tlv(0x06, out.toByteArray())
        }

        /** UTCTime covers 1950-2049, enough for a certificate that lives a year. */
        fun utcTime(ms: Long): ByteArray {
            val f = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            return tlv(0x17, f.format(Date(ms)).toByteArray(Charsets.US_ASCII))
        }
    }
}
