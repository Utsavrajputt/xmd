package com.invictus.xmd.network

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** The DoH provider answered 0.0.0.0 / :: for this host: it is blocked by the resolver (ad / tracker lists). */
class DnsBlockedException(host: String) : UnknownHostException(host)

/**
 * DNS-over-HTTPS resolver behind the Browser's Private DNS setting (see [PrivateDns]). Uses the DoH
 * JSON API (`application/dns-json`), so a custom provider has to support that format; when a lookup
 * gets no usable answer the system DNS is used instead.
 */
class DnsOverHttpsResolver(private val dohUrl: String) : Dns {

    companion object {
        private const val CACHE_TTL_MS = 5 * 60 * 1000L
        const val ADGUARD_DOH_URL = "https://dns.adguard-dns.com/resolve"
        const val GOOGLE_DOH_URL = "https://dns.google/resolve"
        // Cloudflare's plain resolver (1.1.1.1) -- no filtering, matches Google/AdGuard's role here.
        const val CLOUDFLARE_DOH_URL = "https://cloudflare-dns.com/dns-query"
        // Cloudflare's malware+ad blocking resolver (1.1.1.2) -- separate hostname per
        // Cloudflare's docs, not a query param on the plain endpoint.
        const val CLOUDFLARE_ADBLOCK_DOH_URL = "https://security.cloudflare-dns.com/dns-query"
    }

    // Short timeouts: a slow provider must not stall page loads for long before the system fallback.
    private val lookupClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .build()

    // Answers are kept for CACHE_TTL_MS so a network change or a moved host is picked up.
    private val cache = ConcurrentHashMap<String, Pair<List<InetAddress>, Long>>()

    // Hosts that just failed to resolve via DoH, so a page that hammers a
    // broken/blocked/unreachable host with many sub-resource requests pays
    // the DoH timeout once per short window instead of once per request --
    // without this, a single dead DoH provider turns every request on the
    // page into its own multi-second stall before falling back to system
    // DNS. Deliberately short-lived (a few seconds) since this is purely an
    // anti-hammering guard, not a real negative-result cache.
    private val negativeCache = ConcurrentHashMap<String, Long>()
    private val negativeCacheTtlMs = 5_000L

    // Hosts the provider blocks by answering 0.0.0.0 / ::, with the time that was seen.
    private val blockedHosts = ConcurrentHashMap<String, Long>()

    private fun cached(hostname: String): List<InetAddress>? {
        val now = System.currentTimeMillis()
        blockedHosts[hostname]?.let { if (now - it < CACHE_TTL_MS) throw DnsBlockedException(hostname) }
        return cache[hostname]?.takeIf { now - it.second < CACHE_TTL_MS }?.first
    }

    /** Opens the connection to the DoH provider (system DNS + TLS) ahead of the first real lookup. */
    fun warmUp() {
        runCatching { queryDoh("example.com", "A") }
    }

    // De-dupes concurrent lookups for the same host.
    private val inFlight = ConcurrentHashMap<String, Any>()

    override fun lookup(hostname: String): List<InetAddress> {
        cached(hostname)?.let { return it }

        val recentFailure = negativeCache[hostname]
        if (recentFailure != null) {
            if (System.currentTimeMillis() - recentFailure < negativeCacheTtlMs) {
                return systemFallback(hostname)
            }
            negativeCache.remove(hostname)
        }

        val lock = inFlight.computeIfAbsent(hostname) { Any() }
        try {
            synchronized(lock) {
                // Another thread may have just finished resolving this host
                // while we were waiting on the lock -- reuse its result.
                cached(hostname)?.let { return it }

                val resolved = runCatching { queryDoh(hostname, type = "A") }.getOrDefault(emptyList())
                    .ifEmpty { runCatching { queryDoh(hostname, type = "AAAA") }.getOrDefault(emptyList()) }

                if (resolved.isEmpty()) {
                    // DoH gave nothing usable (provider down, hostname
                    // genuinely doesn't resolve, etc.) -- remember that
                    // briefly and fall back to the system resolver rather
                    // than failing the whole page load.
                    negativeCache[hostname] = System.currentTimeMillis()
                    return systemFallback(hostname)
                }

                // AdGuard / Cloudflare-security style blocking: the answer is 0.0.0.0 or ::.
                // Report it as blocked so the caller refuses at once.
                if (resolved.all { it.isAnyLocalAddress }) {
                    blockedHosts[hostname] = System.currentTimeMillis()
                    throw DnsBlockedException(hostname)
                }

                cache[hostname] = resolved to System.currentTimeMillis()
                return resolved
            }
        } finally {
            inFlight.remove(hostname, lock)
        }
    }

    private fun systemFallback(hostname: String): List<InetAddress> =
        runCatching { Dns.SYSTEM.lookup(hostname) }
            .getOrElse { throw UnknownHostException(hostname) }

    private fun queryDoh(hostname: String, type: String): List<InetAddress> {
        val url = dohUrl.toHttpUrl().newBuilder()
            .addQueryParameter("name", hostname)
            .addQueryParameter("type", type)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/dns-json")
            .build()

        lookupClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string().orEmpty()
            val json = JSONObject(body)
            val answers = json.optJSONArray("Answer") ?: return emptyList()
            val addresses = mutableListOf<InetAddress>()
            for (i in 0 until answers.length()) {
                val entry = answers.getJSONObject(i)
                // type 1 = A, 28 = AAAA -- only take address records, DoH
                // responses can interleave CNAME (type 5) entries too.
                if (entry.optInt("type") !in setOf(1, 28)) continue
                val ip = entry.optString("data").takeIf { it.isNotBlank() } ?: continue
                runCatching { InetAddress.getByName(ip) }.getOrNull()?.let { addresses.add(it) }
            }
            return addresses
        }
    }
}
