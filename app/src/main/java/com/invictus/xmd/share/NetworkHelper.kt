package com.invictus.xmd.share

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Finds the phone's Wi-Fi and hotspot IPv4 addresses. A hotspot raises no connectivity
 * callback, so a light 2s poll runs alongside the callback.
 */
class NetworkHelper(context: Context) {
    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    @OptIn(FlowPreview::class)
    fun ipFlow(): Flow<List<String>> = callbackFlow {
        val trigger = Channel<Unit>(Channel.CONFLATED)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trigger.trySend(Unit) }
            override fun onLost(network: Network) { trigger.trySend(Unit) }
        }
        val registered = runCatching { cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb) }.isSuccess
        val poller = launch(Dispatchers.IO) {
            while (isActive) {
                trySend(scan())
                withTimeoutOrNull(POLL_MS) { trigger.receive() }
            }
        }
        awaitClose {
            poller.cancel()
            if (registered) runCatching { cm.unregisterNetworkCallback(cb) }
        }
    }.distinctUntilChanged().debounce(500)

    companion object {
        private const val POLL_MS = 2000L
        private val WIFI_NAMES = Regex("^(wlan|ap|swlan|wifi)\\d*$")

        fun scan(): List<String> = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback && WIFI_NAMES.matches(it.name) }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLinkLocalAddress && !it.isLoopbackAddress }
                .mapNotNull { it.hostAddress }
                .distinct()
                .sorted()
        } catch (e: Exception) {
            emptyList()
        }
    }
}
