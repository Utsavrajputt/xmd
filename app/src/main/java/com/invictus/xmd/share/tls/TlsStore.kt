package com.invictus.xmd.share.tls

import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate

/**
 * Keeps the Transfer certificate on disk and reuses it, so browsers only warn once. The phone's
 * Wi-Fi address changes between networks and a certificate only matches the addresses it was made
 * for, so the address list accumulates (newest first, capped) and a new certificate is made only
 * when an address shows up that the saved one doesn't cover.
 */
class TlsStore(private val dir: File, private val clock: () -> Long = { System.currentTimeMillis() }) {

    class Loaded(
        val keyStore: KeyStore,
        val alias: String,
        val password: CharArray,
        /** Addresses/names the certificate is valid for. */
        val hosts: Set<String>,
        /** SHA-256 of the certificate, "AA:BB:..." (what a browser's certificate viewer shows). */
        val fingerprint: String,
    )

    fun load(ips: List<String>): Loaded {
        val saved = readSaved()
        if (saved != null && covers(saved.hosts, ips) && !expiresSoon(saved.cert)) {
            return Loaded(saved.keyStore, ALIAS, PASSWORD.toCharArray(), saved.hosts, fingerprint(saved.cert))
        }
        val hosts = LinkedHashSet<String>().apply {
            addAll(BASE_HOSTS)
            addAll(ips)
            saved?.hosts?.let { addAll(it) } // keep earlier networks valid too
        }.let { all -> trim(all, ips) }
        return create(hosts)
    }

    /** Drops the saved certificate; the next start makes a fresh one. */
    fun reset() {
        File(dir, KEYSTORE).delete()
        File(dir, HOSTS).delete()
    }

    private fun create(hosts: Set<String>): Loaded {
        val gen = SelfSignedCert.generate(hosts, clock())
        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry(ALIAS, gen.keyPair.private, PASSWORD.toCharArray(), arrayOf(gen.certificate))
        dir.mkdirs()
        // Write to a temp file first so a crash can't leave a half-written keystore.
        val tmp = File(dir, "$KEYSTORE.tmp")
        tmp.outputStream().use { ks.store(it, PASSWORD.toCharArray()) }
        val target = File(dir, KEYSTORE)
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
        File(dir, HOSTS).writeText(hosts.joinToString("\n"))
        return Loaded(ks, ALIAS, PASSWORD.toCharArray(), hosts, fingerprint(gen.certificate))
    }

    private class Saved(val keyStore: KeyStore, val cert: X509Certificate, val hosts: Set<String>)

    private fun readSaved(): Saved? = try {
        val ksFile = File(dir, KEYSTORE)
        val hostsFile = File(dir, HOSTS)
        if (!ksFile.isFile || !hostsFile.isFile) null else {
            val ks = KeyStore.getInstance("PKCS12")
            ksFile.inputStream().use { ks.load(it, PASSWORD.toCharArray()) }
            val cert = ks.getCertificate(ALIAS) as? X509Certificate
            if (cert == null || ks.getKey(ALIAS, PASSWORD.toCharArray()) == null) null
            else Saved(ks, cert, hostsFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet())
        }
    } catch (e: Exception) {
        null // unreadable or corrupt: just make a new one
    }

    private fun expiresSoon(c: X509Certificate) = c.notAfter.time - clock() < RENEW_BEFORE_MS

    companion object {
        const val ALIAS = "xmd-transfer"
        private const val PASSWORD = "xmd-transfer" // the file lives in the app's private storage
        private const val KEYSTORE = "transfer.p12"
        private const val HOSTS = "hosts.txt"
        private const val MAX_HOSTS = 16
        private const val RENEW_BEFORE_MS = 30L * 86_400_000L
        private val BASE_HOSTS = listOf("127.0.0.1", "localhost")

        fun covers(hosts: Set<String>, ips: List<String>) = ips.all { it in hosts }

        /** Cap the list, always keeping the current [ips] and the base names. */
        internal fun trim(all: LinkedHashSet<String>, ips: List<String>): Set<String> {
            if (all.size <= MAX_HOSTS) return all
            val keep = LinkedHashSet<String>().apply { addAll(BASE_HOSTS); addAll(ips) }
            for (h in all) { if (keep.size >= MAX_HOSTS) break; keep.add(h) }
            return keep
        }

        fun fingerprint(c: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString(":") { "%02X".format(it) }
    }
}
