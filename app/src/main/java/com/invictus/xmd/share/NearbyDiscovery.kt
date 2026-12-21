package com.invictus.xmd.share

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.net.Inet4Address

/** Another XMD phone found on the same network. [host] is its IPv4 address. */
data class NearbyPeer(val name: String, val host: String, val port: Int, val https: Boolean) {
    val url: String get() = "${if (https) "https" else "http"}://$host:$port"
}

private const val SERVICE_TYPE = "_xmd-transfer._tcp."

/**
 * Tells other XMD phones on the Wi-Fi that this one is sharing (mDNS / NSD). Idempotent:
 * [update] only touches the registration when something about it changed.
 */
class NearbyAdvertiser(context: Context) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val lock = Any()
    private var listener: NsdManager.RegistrationListener? = null
    private var key: String? = null

    fun update(enabled: Boolean, port: Int, https: Boolean) {
        synchronized(lock) { updateLocked(enabled, port, https) }
    }

    private fun updateLocked(enabled: Boolean, port: Int, https: Boolean) {
        val wanted = if (enabled) "$port/$https" else null
        if (wanted == key) return
        stopLocked()
        if (wanted == null) return
        val info = NsdServiceInfo().apply {
            serviceName = "XMD ${Build.MODEL}".take(48)
            serviceType = SERVICE_TYPE
            this.port = port
            setAttribute("v", "1")
            setAttribute("https", if (https) "1" else "0")
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        if (runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }.isSuccess) {
            listener = l
            key = wanted
        }
    }

    fun stop() {
        synchronized(lock) { stopLocked() }
    }

    private fun stopLocked() {
        listener?.let { runCatching { nsd.unregisterService(it) } }
        listener = null
        key = null
    }
}

/**
 * Live list of nearby XMD phones. Collect only while the Transfer screen is open: discovery
 * runs exactly as long as the flow is collected. Services are resolved one at a time (NSD
 * only allows one resolve in flight on most Android versions).
 */
@Suppress("DEPRECATION")
fun nearbyPeers(context: Context): Flow<List<NearbyPeer>> = callbackFlow {
    val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    val lock = Any()
    val peers = LinkedHashMap<String, NearbyPeer>()
    val queue = ArrayDeque<NsdServiceInfo>()
    var resolving = false

    fun publish() {
        trySend(synchronized(lock) { peers.values.toList() })
    }

    fun pump() {
        val next = synchronized(lock) {
            if (resolving) return
            val n = queue.removeFirstOrNull() ?: return
            resolving = true
            n
        }
        val started = runCatching {
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    synchronized(lock) { resolving = false }
                    pump()
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val addr = serviceInfo.host as? Inet4Address
                    synchronized(lock) {
                        if (addr != null) {
                            val https = serviceInfo.attributes["https"]?.let { String(it) } == "1"
                            peers[serviceInfo.serviceName] =
                                NearbyPeer(serviceInfo.serviceName, addr.hostAddress.orEmpty(), serviceInfo.port, https)
                        }
                        resolving = false
                    }
                    publish()
                    pump()
                }
            })
        }.isSuccess
        if (!started) {
            synchronized(lock) { resolving = false }
        }
    }

    val discovery = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {}
        override fun onDiscoveryStopped(serviceType: String) {}
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            synchronized(lock) {
                if (queue.none { it.serviceName == serviceInfo.serviceName }) queue.addLast(serviceInfo)
            }
            pump()
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            synchronized(lock) {
                queue.removeAll { it.serviceName == serviceInfo.serviceName }
                peers.remove(serviceInfo.serviceName)
            }
            publish()
        }
    }

    trySend(emptyList())
    runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery) }
    awaitClose { runCatching { nsd.stopServiceDiscovery(discovery) } }
}
