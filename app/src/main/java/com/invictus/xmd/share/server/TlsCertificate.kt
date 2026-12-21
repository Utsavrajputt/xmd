package com.invictus.xmd.share.server

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date

/**
 * Self-signed certificate for the optional HTTPS mode. Generated once, kept in a PKCS12 file in the
 * app's private storage and reused until it is within a month of expiring. Browsers will warn that
 * it is not trusted (nobody signed it); the traffic itself is still encrypted.
 */
object TlsCertificate {
    const val ALIAS = "xmd-transfer"
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val VALID_DAYS = 3650L
    private const val RENEW_BEFORE_DAYS = 30L

    class Material(val keyStore: KeyStore, val alias: String, val password: CharArray)

    /** Loads the stored certificate, or creates (and stores) a new one. Slow the first time; call off the main thread. */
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
        val bc = BouncyCastleProvider()
        val keys = KeyPairGenerator.getInstance("RSA", bc).apply { initialize(2048, SecureRandom()) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val name = X500Name("CN=XMD Transfer")
        val builder = JcaX509v3CertificateBuilder(
            name, BigInteger(64, SecureRandom()), Date(now - DAY_MS), Date(now + VALID_DAYS * DAY_MS), name, keys.public,
        )
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment))
        builder.addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
        builder.addExtension(
            Extension.subjectAlternativeName, false,
            GeneralNames(arrayOf(GeneralName(GeneralName.dNSName, "localhost"), GeneralName(GeneralName.iPAddress, "127.0.0.1"))),
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").setProvider(bc).build(keys.private)
        val der = builder.build(signer).encoded
        // Re-parse with the platform factory so the keystore holds a plain platform certificate.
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
}
