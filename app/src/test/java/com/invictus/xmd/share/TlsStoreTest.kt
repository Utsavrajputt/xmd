package com.invictus.xmd.share

import com.invictus.xmd.share.tls.SelfSignedCert
import com.invictus.xmd.share.tls.TlsStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.cert.X509Certificate

class TlsStoreTest {
    private var now = 1_800_000_000_000L
    private fun tmp(): File = java.nio.file.Files.createTempDirectory("tls").toFile()

    private fun X509Certificate.sans(): Set<String> =
        subjectAlternativeNames.orEmpty().map { it[1].toString() }.toSet()

    @Test fun certificate_has_the_addresses_and_verifies_against_itself() {
        val c = SelfSignedCert.generate(listOf("127.0.0.1", "localhost", "192.168.1.7"), now).certificate
        assertEquals(setOf("127.0.0.1", "localhost", "192.168.1.7"), c.sans())
        c.verify(c.publicKey) // self-signed signature is valid
        c.checkValidity(java.util.Date(now))
        assertEquals(-1, c.basicConstraints) // not a CA
        assertTrue(c.extendedKeyUsage.contains("1.3.6.1.5.5.7.3.1"))
        assertTrue(c.keyUsage[0] && c.keyUsage[2]) // digitalSignature, keyEncipherment
        assertTrue(c.notAfter.time - now in 360L * 86_400_000L..370L * 86_400_000L)
    }

    @Test fun ipv4_parsing_is_strict() {
        assertArrayEquals(byteArrayOf(10, 0, 0, 1), SelfSignedCert.ipv4("10.0.0.1"))
        assertNull(SelfSignedCert.ipv4("256.0.0.1"))
        assertNull(SelfSignedCert.ipv4("1.2.3"))
        assertNull(SelfSignedCert.ipv4("localhost"))
    }

    @Test fun saved_certificate_is_reused_while_it_covers_the_ips() {
        val dir = tmp()
        try {
            val s = TlsStore(dir) { now }
            val a = s.load(listOf("192.168.1.7"))
            val b = TlsStore(dir) { now }.load(listOf("192.168.1.7"))
            assertEquals(a.fingerprint, b.fingerprint)
            assertNotNull(b.keyStore.getKey(TlsStore.ALIAS, b.password))
        } finally { dir.deleteRecursively() }
    }

    @Test fun new_ip_makes_a_new_certificate_that_keeps_the_old_addresses() {
        val dir = tmp()
        try {
            val a = TlsStore(dir) { now }.load(listOf("192.168.1.7"))
            val b = TlsStore(dir) { now }.load(listOf("10.1.2.3"))
            assertTrue(a.fingerprint != b.fingerprint)
            assertTrue("192.168.1.7" in b.hosts && "10.1.2.3" in b.hosts)
            // going back to the first network needs no new certificate
            val c = TlsStore(dir) { now }.load(listOf("192.168.1.7"))
            assertEquals(b.fingerprint, c.fingerprint)
        } finally { dir.deleteRecursively() }
    }

    @Test fun expiring_or_corrupt_certificate_is_replaced() {
        val dir = tmp()
        try {
            val a = TlsStore(dir) { now }.load(listOf("192.168.1.7"))
            val later = now + 340L * 86_400_000L // inside the 30-day renewal window
            val b = TlsStore(dir) { later }.load(listOf("192.168.1.7"))
            assertTrue(a.fingerprint != b.fingerprint)
            File(dir, "transfer.p12").writeText("garbage")
            val c = TlsStore(dir) { later }.load(listOf("192.168.1.7"))
            assertNotNull(c.keyStore.getKey(TlsStore.ALIAS, c.password))
        } finally { dir.deleteRecursively() }
    }

    @Test fun reset_forgets_the_certificate() {
        val dir = tmp()
        try {
            val a = TlsStore(dir) { now }.load(emptyList())
            TlsStore(dir) { now }.reset()
            assertFalse(File(dir, "transfer.p12").exists())
            assertTrue(a.hosts.containsAll(listOf("127.0.0.1", "localhost")))
        } finally { dir.deleteRecursively() }
    }

    @Test fun host_list_is_capped_but_keeps_current_ips() {
        val many = LinkedHashSet<String>().apply { repeat(30) { add("10.0.0.$it") } }
        val kept = TlsStore.trim(many, listOf("10.0.0.29"))
        assertEquals(16, kept.size)
        assertTrue("10.0.0.29" in kept && "localhost" in kept && "127.0.0.1" in kept)
    }

    /** Dumps a PEM for the openssl cross-check script. */
    @Test fun write_pem_when_asked() {
        val out = System.getProperty("tls.pem.out") ?: return
        val c = SelfSignedCert.generate(listOf("127.0.0.1", "localhost", "192.168.1.7"), System.currentTimeMillis())
        File(out).writeText(
            "-----BEGIN CERTIFICATE-----\n" +
                java.util.Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(c.certificate.encoded) +
                "\n-----END CERTIFICATE-----\n",
        )
    }
}
