package com.invictus.xmd.domain.browser

/** Netscape cookies.txt reading/writing. Pure Kotlin, see BrowserCookies for the WebView side. */
data class CookieEntry(
    /** Leading dot = domain cookie (sent to subdomains too), otherwise host-only. */
    val domain: String,
    val path: String,
    val secure: Boolean,
    val httpOnly: Boolean,
    /** Unix seconds, 0 for a session cookie. */
    val expires: Long,
    val name: String,
    val value: String,
)

object CookieText {
    private const val HEADER = "# Netscape HTTP Cookie File"
    private const val HTTP_ONLY = "#HttpOnly_"

    fun write(cookies: List<CookieEntry>): String = buildString {
        appendLine(HEADER)
        cookies.forEach { c ->
            if (c.httpOnly) append(HTTP_ONLY)
            appendLine(
                listOf(
                    c.domain,
                    flag(c.domain.startsWith(".")),
                    c.path,
                    flag(c.secure),
                    c.expires.toString(),
                    c.name,
                    c.value,
                ).joinToString("\t"),
            )
        }
    }

    /** Cookie lines of [text]; comments, malformed lines and cookies expired at [nowSeconds] are left out. */
    fun parse(text: String, nowSeconds: Long): List<CookieEntry> = text.removePrefix("\uFEFF").lineSequence().mapNotNull { raw ->
        var line = raw.trimEnd('\r', '\n')
        val httpOnly = line.startsWith(HTTP_ONLY)
        if (httpOnly) line = line.removePrefix(HTTP_ONLY)
        if (line.isBlank() || line.startsWith("#")) return@mapNotNull null
        val f = line.split('\t')
        // A cookie with an empty value may lose its trailing tab in some exporters.
        if (f.size < 6 || f[0].isBlank() || f[5].isBlank()) return@mapNotNull null
        val expires = f[4].trim().substringBefore('.').toLongOrNull() ?: return@mapNotNull null
        if (expires in 1 until nowSeconds) return@mapNotNull null
        val bare = f[0].trim().removePrefix(".")
        CookieEntry(
            domain = if (f[1].equals("TRUE", ignoreCase = true)) ".$bare" else bare,
            path = f[2].ifBlank { "/" },
            secure = f[3].equals("TRUE", ignoreCase = true),
            httpOnly = httpOnly,
            expires = expires,
            name = f[5],
            value = f.drop(6).joinToString("\t"),
        )
    }.toList()

    /** True when a cookie stored for [domain] is sent to [host]. */
    fun matchesHost(domain: String, host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        val d = domain.lowercase()
        if (!d.startsWith(".")) return h == d
        return h == d.substring(1) || h.endsWith(d)
    }

    /** The (url, Set-Cookie value) pair that recreates [c] through Android's CookieManager. */
    fun toSetCookie(c: CookieEntry): Pair<String, String> {
        val url = "https://" + c.domain.removePrefix(".") + c.path
        val header = buildString {
            append(c.name).append('=').append(c.value)
            append("; Path=").append(c.path)
            if (c.domain.startsWith(".")) append("; Domain=").append(c.domain)
            if (c.expires > 0) append("; Expires=").append(httpDate(c.expires))
            if (c.secure) append("; Secure")
            if (c.httpOnly) append("; HttpOnly")
            // cookies.txt has no SameSite column; "3P" cookies are cross-site by definition.
            if (c.secure && c.name.startsWith("__Secure-3P")) append("; SameSite=None")
        }
        return url to header
    }

    private fun flag(value: Boolean) = if (value) "TRUE" else "FALSE"

    private fun httpDate(seconds: Long): String =
        java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("GMT") }
            .format(java.util.Date(seconds * 1000))
}
