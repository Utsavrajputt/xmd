package com.invictus.xmd.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.invictus.xmd.domain.download.TurboLink
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Turbo Mode: a mobile-data link that stays usable while the phone is on Wi-Fi. */
object TurboNetwork {
    private const val WAIT_SECONDS = 5L
    private const val FLUSH_BYTES = 1L shl 20

    /** Null when not on Wi-Fi, a VPN is active, or mobile data isn't available. Blocks up to 5s. */
    fun open(context: Context, base: OkHttpClient): TurboLink? {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return null
        if (!NetworkMonitor.isOnWifi(context)) return null
        // Binding to mobile data would bypass a VPN and expose the real IP.
        val active = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return null
        if (active.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null

        val found = AtomicReference<Network?>(null)
        val latch = CountDownLatch(1)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                found.set(network)
                latch.countDown()
            }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        if (runCatching { cm.requestNetwork(request, callback) }.isFailure) return null
        val release = { runCatching { cm.unregisterNetworkCallback(callback) }; Unit }

        val arrived = runCatching { latch.await(WAIT_SECONDS, TimeUnit.SECONDS) }.getOrDefault(false)
        val network = found.get()
        if (!arrived || network == null) {
            release()
            return null
        }
        val pool = ConnectionPool(8, 1, TimeUnit.MINUTES)
        val client = base.newBuilder()
            .socketFactory(network.socketFactory)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
            })
            .proxy(Proxy.NO_PROXY)
            .connectionPool(pool)
            .build()
        // Batched: the counters live in SharedPreferences, too slow to touch for every 64KB block.
        val pending = AtomicLong()
        return TurboLink(
            client = client,
            onBytes = { read ->
                if (pending.addAndGet(read.toLong()) >= FLUSH_BYTES) DataUsageTracker.addMobileBytes(pending.getAndSet(0))
            },
        ) {
            DataUsageTracker.addMobileBytes(pending.getAndSet(0))
            pool.evictAll()
            release()
        }
    }
}
