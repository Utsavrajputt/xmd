package com.invictus.xmd.share.server

import java.net.URLEncoder

/** Small pure helpers for the HTTP layer. */
object ShareHttp {
    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /**
     * Only literal IPs (and localhost for adb forwarding) are accepted as the Host header,
     * which blocks DNS-rebinding style access from web pages on other sites.
     */
    fun hostAllowed(hostHeader: String?): Boolean {
        if (hostHeader.isNullOrEmpty()) return false
        if (hostHeader.startsWith("[")) return hostHeader.contains(']')
        val host = hostHeader.substringBefore(':')
        return host == "localhost" || IPV4.matches(host)
    }

    /** True when an Origin header points at the same host:port the request was sent to. */
    fun sameOrigin(origin: String, hostHeader: String?): Boolean {
        if (hostHeader == null) return false
        return origin.substringAfter("://", "") == hostHeader
    }

    /** Requests from the phone itself (adb forward, local browser) never need approval. */
    fun isLoopback(ip: String): Boolean =
        ip == "127.0.0.1" || ip == "::1" || ip == "0:0:0:0:0:0:0:1" || ip.startsWith("127.")

    private val SHARE_LINK_PATH = Regex("^/_s/[A-Za-z0-9_-]{16,64}$")

    /** True only for `/_s/<token>` exactly: one segment of URL-safe characters, nothing after it. */
    fun isShareLinkPath(path: String): Boolean = SHARE_LINK_PATH.matches(path)

    fun isCurl(userAgent: String?): Boolean = userAgent?.startsWith("curl/", ignoreCase = true) == true

    /** Only plain media may be shown inline; everything else is forced to download. SVG is excluded (scriptable). */
    fun isSafeInline(mime: String?): Boolean {
        if (mime == null) return false
        if (mime.equals("image/svg+xml", ignoreCase = true)) return false
        return mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/")
    }

    /** Content-Disposition with an ASCII fallback plus RFC 5987 `filename*` for non-ASCII names. */
    fun contentDisposition(name: String, inline: Boolean): String {
        val ascii = buildString {
            for (c in name) append(if (c.code in 0x20..0x7e && c != '"' && c != '\\') c else '_')
        }
        val star = URLEncoder.encode(name, "UTF-8").replace("+", "%20").replace("*", "%2A")
        return "${if (inline) "inline" else "attachment"}; filename=\"$ascii\"; filename*=UTF-8''$star"
    }
}
