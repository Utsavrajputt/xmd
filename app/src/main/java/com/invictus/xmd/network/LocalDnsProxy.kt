package com.invictus.xmd.network

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Small forward proxy listening on 127.0.0.1 so the WebView can use the app's Private DNS.
 *
 * The WebView sends `CONNECT host:443`, the proxy resolves the host with [resolve] and then only
 * copies bytes both ways. TLS stays end to end between the WebView and the site, so the proxy never
 * sees page contents and sites see the same browser as without it. Plain http:// requests are
 * forwarded one per connection.
 */
class LocalDnsProxy(private val resolve: (String) -> List<InetAddress>) {

    private val server = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
    private val pool: ExecutorService = Executors.newCachedThreadPool { task ->
        Thread(task, "dns-proxy").apply { isDaemon = true }
    }

    val port: Int get() = server.localPort
    val isClosed: Boolean get() = server.isClosed

    init {
        pool.execute {
            while (!server.isClosed) {
                runCatching {
                    val client = server.accept()
                    pool.execute { serve(client) }
                }.onFailure { runCatching { Thread.sleep(50) } }
            }
        }
    }

    /** Runs [task] on the proxy's background threads. */
    fun background(task: () -> Unit) {
        pool.execute { runCatching(task) }
    }

    fun close() {
        runCatching { server.close() }
        pool.shutdown()
    }

    private fun serve(client: Socket) {
        var upstream: Socket? = null
        try {
            client.tcpNoDelay = true
            client.soTimeout = HEAD_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()
            val head = readHead(input) ?: return
            val lines = head.split("\r\n")
            val parts = lines.first().split(" ")
            if (parts.size != 3) return reply(output, "400 Bad Request")
            val (method, target, version) = parts

            if (method == "CONNECT") {
                val (host, port) = splitHostPort(target) ?: return reply(output, "400 Bad Request")
                upstream = open(host, port, output) ?: return
                output.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray())
                output.flush()
            } else {
                // Only absolute-form requests are proxy requests.
                val uri = runCatching { URI(target) }.getOrNull()
                    ?.takeIf { it.scheme.equals("http", ignoreCase = true) && it.host != null }
                    ?: URI_FALLBACK.find(target)?.let { runCatching { URI("http://${it.groupValues[1]}/") }.getOrNull() }
                        ?.takeIf { it.host != null }
                    ?: return reply(output, "400 Bad Request")
                val host = uri.host.removePrefix("[").removeSuffix("]")
                upstream = open(host, if (uri.port == -1) 80 else uri.port, output) ?: return
                // Cut the scheme and authority off the raw target so its escaping is left as sent.
                val pathStart = target.indexOf('/', target.indexOf("//") + 2)
                val path = if (pathStart == -1) "/" else target.substring(pathStart)
                val request = StringBuilder("$method $path $version\r\n")
                lines.drop(1)
                    .filter { it.isNotEmpty() }
                    .filterNot {
                        it.startsWith("Proxy-Connection:", ignoreCase = true) ||
                            it.startsWith("Connection:", ignoreCase = true)
                    }
                    .forEach { request.append(it).append("\r\n") }
                // One request per connection, so a reused socket can't reach the wrong host.
                request.append("Connection: close\r\n\r\n")
                upstream.getOutputStream().write(request.toString().toByteArray(Charsets.ISO_8859_1))
                upstream.getOutputStream().flush()
            }

            client.soTimeout = 0
            val remote = upstream
            pool.execute {
                // The other direction may already have closed the socket; nothing here may escape the thread.
                runCatching { pipe(input, remote.getOutputStream()) }
                closeQuietly(client, remote)
            }
            pipe(remote.getInputStream(), output)
        } catch (_: Exception) {
            // A dropped connection only affects this request; the WebView reports or retries it.
        } finally {
            closeQuietly(client, upstream)
        }
    }

    /** Connects to the first address that answers, or replies with an error and returns null. */
    private fun open(host: String, port: Int, client: OutputStream): Socket? {
        val addresses = try {
            resolve(host)
        } catch (_: DnsBlockedException) {
            reply(client, "403 Forbidden")
            return null
        } catch (_: Exception) {
            reply(client, "502 Bad Gateway")
            return null
        }
        connectAny(addresses, port)?.let { return it }
        // The DoH answer may be unusable on this network (IPv6-only, captive portal): try the system's.
        val system = runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
            .filter { it !in addresses && !it.isAnyLocalAddress }
        connectAny(system, port)?.let { return it }
        reply(client, "502 Bad Gateway")
        return null
    }

    private fun connectAny(addresses: List<InetAddress>, port: Int): Socket? {
        for (address in addresses.take(MAX_ADDRESSES)) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
                socket.tcpNoDelay = true
                return socket
            } catch (_: Exception) {
                closeQuietly(socket)
            }
        }
        return null
    }

    private fun readHead(input: InputStream): String? {
        val head = ByteArrayOutputStream()
        var matched = 0
        while (head.size() < MAX_HEAD_BYTES) {
            val byte = input.read()
            if (byte == -1) return null
            head.write(byte)
            matched = when {
                byte == END[matched].code -> matched + 1
                byte == '\r'.code -> 1
                else -> 0
            }
            if (matched == END.length) return head.toString("ISO-8859-1").removeSuffix(END)
        }
        return null
    }

    private fun splitHostPort(target: String): Pair<String, Int>? {
        val colon = target.lastIndexOf(':')
        if (colon <= 0) return null
        val port = target.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val host = target.substring(0, colon).removePrefix("[").removeSuffix("]")
        return if (host.isEmpty()) null else host to port
    }

    private fun reply(output: OutputStream, status: String) {
        runCatching {
            output.write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            output.flush()
        }
    }

    private fun pipe(from: InputStream, to: OutputStream) {
        val buffer = ByteArray(16 * 1024)
        runCatching {
            while (true) {
                val count = from.read(buffer)
                if (count == -1) break
                to.write(buffer, 0, count)
                to.flush()
            }
        }
    }

    private fun closeQuietly(vararg sockets: Socket?) {
        sockets.forEach { runCatching { it?.close() } }
    }

    private companion object {
        const val END = "\r\n\r\n"
        const val MAX_HEAD_BYTES = 64 * 1024
        const val HEAD_TIMEOUT_MS = 60_000
        const val CONNECT_TIMEOUT_MS = 8_000
        const val MAX_ADDRESSES = 4

        // java.net.URI rejects some characters real URLs carry (|, {, }); the authority is all we need.
        val URI_FALLBACK = Regex("^http://([^/?#]+)", RegexOption.IGNORE_CASE)
    }
}
