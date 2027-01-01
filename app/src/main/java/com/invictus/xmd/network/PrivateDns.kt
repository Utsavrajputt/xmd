package com.invictus.xmd.network

import android.content.Context
import android.net.ConnectivityManager
import androidx.core.content.ContextCompat
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.invictus.xmd.preferences.Settings
import java.io.File
import java.net.InetAddress

/**
 * Applies the Browser's Private DNS setting by pointing every WebView in the app at [LocalDnsProxy].
 *
 * The system DNS is used instead (no proxy) when the setting is off, when the device already has an
 * HTTP proxy (overriding it would cut off that network), or when the installed WebView is too old to
 * support a proxy override. Call [apply] from the main thread.
 */
object PrivateDns {

    @Volatile private var resolver: DnsOverHttpsResolver? = null
    private var resolverUrl: String? = null
    private var proxy: LocalDnsProxy? = null
    private var overriddenPort: Int? = null

    fun apply(context: Context) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
        val app = context.applicationContext
        val url = dohUrl()
        if (url == null || hasSystemProxy(app)) {
            clear(app)
            return
        }
        runCatching {
            val server = proxy?.takeIf { !it.isClosed } ?: LocalDnsProxy(::resolve).also { created ->
                proxy = created
                // Left over from the old request-refetching implementation.
                created.background { File(app.cacheDir, "browser_doh_cache").deleteRecursively() }
            }
            if (url != resolverUrl) {
                val next = DnsOverHttpsResolver(url)
                resolver = next
                resolverUrl = url
                server.background { next.warmUp() }
            }
            if (overriddenPort != server.port) {
                val config = ProxyConfig.Builder().addProxyRule("127.0.0.1:${server.port}").build()
                ProxyController.getInstance()
                    .setProxyOverride(config, ContextCompat.getMainExecutor(app), Runnable {})
                overriddenPort = server.port
            }
        }.onFailure {
            com.invictus.xmd.utils.AppLog.error("dns", "proxy setup failed", it)
            clear(app)
        }
    }

    /** Resolves [host] ahead of the navigation that will need it. */
    fun prefetch(host: String) {
        if (overriddenPort == null) return
        proxy?.background { resolve(host) }
    }

    private fun clear(context: Context) {
        if (overriddenPort == null) return
        runCatching {
            ProxyController.getInstance()
                .clearProxyOverride(ContextCompat.getMainExecutor(context), Runnable {})
            overriddenPort = null
        }
    }

    private fun resolve(host: String): List<InetAddress> {
        // IP literals and local-network names mean nothing to a public DoH server.
        val local = ':' in host || host.all { it.isDigit() || it == '.' } ||
            '.' !in host.trimEnd('.') || host.endsWith(".local", ignoreCase = true)
        val current = resolver
        return try {
            if (local || current == null) InetAddress.getAllByName(host).toList() else current.lookup(host)
        } catch (e: Exception) {
            com.invictus.xmd.utils.AppLog.add("dns", "lookup failed: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private fun hasSystemProxy(context: Context): Boolean =
        context.getSystemService(ConnectivityManager::class.java)?.defaultProxy
            // Our own override isn't a system proxy, but don't let it count if a WebView reports it.
            ?.let { it.host != "127.0.0.1" || it.port != overriddenPort } == true

    private fun dohUrl(): String? = when (Settings.dnsMode()) {
        Settings.DnsMode.OFF -> null
        Settings.DnsMode.ADGUARD -> DnsOverHttpsResolver.ADGUARD_DOH_URL
        Settings.DnsMode.GOOGLE -> DnsOverHttpsResolver.GOOGLE_DOH_URL
        Settings.DnsMode.CLOUDFLARE -> DnsOverHttpsResolver.CLOUDFLARE_DOH_URL
        Settings.DnsMode.CLOUDFLARE_ADBLOCK -> DnsOverHttpsResolver.CLOUDFLARE_ADBLOCK_DOH_URL
        Settings.DnsMode.CUSTOM -> Settings.dnsCustomUrl().ifBlank { DnsOverHttpsResolver.ADGUARD_DOH_URL }
    }
}
