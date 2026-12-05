package com.invictus.xmd.domain.grabber

import android.webkit.CookieManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * IDM-style "site grabber": breadth-first crawl of same-domain pages starting at one URL
 * (depth-limited, page-limited) that collects every downloadable file link it sees, on any host.
 */
object SiteGrabber {

    enum class Kind { IMAGE, VIDEO, DOCUMENT, AUDIO, ARCHIVE, OTHER }

    data class Found(val url: String, val name: String, val kind: Kind, val ext: String, val pageUrl: String)

    data class Progress(val pages: Int, val files: Int, val current: String)

    const val MAX_PAGES = 200
    const val MAX_DEPTH = 3
    private const val MAX_PROBES = 100
    private val DOWNLOADISH = Regex("(?i)(download|/dl/|[/?&]dl=|attachment|getfile|get_file|/file/|[?&](file|fid|id)=)")

    private val VIDEO = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "flv", "ts", "m3u8", "wmv", "3gp")
    private val AUDIO = setOf("mp3", "m4a", "flac", "wav", "ogg", "opus", "aac")
    private val ARCHIVE = setOf(
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso", "apk",
    )
    private val DOCUMENT = setOf(
        "pdf", "epub", "mobi", "azw3", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "txt", "rtf", "csv", "odt", "ods", "odp",
    )
    private val IMAGE = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")
    private val PAGE_EXT = setOf("", "html", "htm", "php", "asp", "aspx", "jsp", "shtml", "xhtml")
    private val JUNK_IMAGE = Regex("(?i)(sprite|favicon|logo|icon|avatar|emoji|blank|pixel|spacer|badge)")

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    fun kindOf(ext: String): Kind? = when (ext) {
        in VIDEO -> Kind.VIDEO
        in AUDIO -> Kind.AUDIO
        in ARCHIVE -> Kind.ARCHIVE
        in DOCUMENT -> Kind.DOCUMENT
        in IMAGE -> Kind.IMAGE
        else -> null
    }

    private fun extOf(url: String): String {
        val path = runCatching { URI(url).path }.getOrNull().orEmpty()
        val last = path.substringAfterLast('/')
        return if ('.' in last) last.substringAfterLast('.').lowercase() else ""
    }

    fun hostKey(url: String): String =
        runCatching { URI(url).host }.getOrNull().orEmpty().lowercase().removePrefix("www.")

    private fun nameOf(url: String): String {
        val last = runCatching { URI(url).path }.getOrNull().orEmpty().substringAfterLast('/')
        return runCatching { URLDecoder.decode(last, "UTF-8") }.getOrDefault(last).ifBlank { url }
    }

    private fun clean(raw: String): String? {
        val u = raw.trim().substringBefore('#')
        if (!(u.startsWith("http://") || u.startsWith("https://"))) return null
        return u
    }

    /** Best-effort file size in bytes via HEAD (falls back to a 1-byte ranged GET); -1 when unknown. */
    fun fetchSize(url: String, referer: String): Long {
        fun req(head: Boolean): Request {
            val b = Request.Builder().url(url).header("User-Agent", UA).header("Referer", referer)
            runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.let { b.header("Cookie", it) }
            return if (head) b.head().build() else b.get().header("Range", "bytes=0-0").build()
        }
        return runCatching {
            client.newCall(req(true)).execute().use { r ->
                val len = r.header("Content-Length")?.toLongOrNull()
                if (r.isSuccessful && len != null && len > 0) return@use len
                -1L
            }.takeIf { it > 0 } ?: client.newCall(req(false)).execute().use { r ->
                r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    ?: r.header("Content-Length")?.toLongOrNull()?.takeIf { r.code == 200 }
                    ?: -1L
            }
        }.getOrDefault(-1L)
    }

    private val thumbCache = object : android.util.LruCache<String, android.graphics.Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }
    private val thumbGate = java.util.concurrent.Semaphore(4)

    /** Small decoded preview for the photo grid (cached, max 4 at once); null when it can't be decoded. */
    fun thumb(url: String, referer: String, maxPx: Int = 320): android.graphics.Bitmap? {
        thumbCache.get(url)?.let { return it }
        thumbGate.acquire()
        try {
            thumbCache.get(url)?.let { return it }
            val b = Request.Builder().url(url).header("User-Agent", UA).header("Referer", referer)
            runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.let { b.header("Cookie", it) }
            val bytes = client.newCall(b.build()).execute().use { r ->
                if (!r.isSuccessful) return null
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                val input = r.body?.byteStream() ?: return null
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    total += n
                    if (total > 6_000_000) break
                }
                out.toByteArray()
            }
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            thumbCache.put(url, bmp)
            return bmp
        } catch (_: Throwable) {
            return null
        } finally {
            thumbGate.release()
        }
    }

    private fun kindOfMime(mime: String): Kind? = when {
        mime.startsWith("video/") || mime == "application/vnd.apple.mpegurl" || mime == "application/x-mpegurl" -> Kind.VIDEO
        mime.startsWith("audio/") -> Kind.AUDIO
        mime.startsWith("image/") && !mime.contains("svg") -> Kind.IMAGE
        mime == "application/pdf" || mime == "application/epub+zip" || mime == "application/msword" ||
            mime.startsWith("application/vnd.openxmlformats-officedocument") || mime.startsWith("application/vnd.ms-") ||
            mime == "application/rtf" || mime == "text/csv" -> Kind.DOCUMENT
        mime == "application/zip" || mime == "application/x-zip-compressed" ||
            mime == "application/x-rar-compressed" || mime == "application/vnd.rar" || mime == "application/x-7z-compressed" ||
            mime == "application/vnd.android.package-archive" -> Kind.ARCHIVE
        else -> null
    }

    /** A link with no file extension: ask the server (HEAD) whether it actually serves a file. */
    private fun probe(url: String, referer: String): Found? = runCatching {
        val b = Request.Builder().url(url).head().header("User-Agent", UA).header("Referer", referer)
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let { b.header("Cookie", it) }
        client.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) return@use null
            val mime = r.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
            val disp = r.header("Content-Disposition").orEmpty()
            val dispName = Regex("""filename\*?=(?:UTF-8'')?"?([^";]+)"?""", RegexOption.IGNORE_CASE)
                .find(disp)?.groupValues?.get(1)?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            val dispExt = dispName?.substringAfterLast('.', "")?.lowercase().orEmpty()
            val kind = kindOfMime(mime) ?: kindOf(dispExt)
                ?: if (disp.contains("attachment", true) && !mime.startsWith("text/")) Kind.ARCHIVE else null
            kind ?: return@use null
            val name = dispName ?: nameOf(r.request.url.toString())
            val ext = dispExt.ifEmpty { mime.substringAfter('/', "").substringBefore('+').takeIf { it.length in 2..5 } ?: "" }
            Found(url, name, kind, ext, referer)
        }
    }.getOrNull()

    /** Wildcard matcher: comma-separated patterns, `*` = anything, no `*` = substring; case-insensitive. Blank = matches all. */
    fun matcher(patterns: String): (String) -> Boolean {
        val list = patterns.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (list.isEmpty()) return { true }
        val regexes = list.map { p ->
            val body = p.split('*').joinToString(".*") { Regex.escape(it) }
            Regex(if ('*' in p) "^$body$" else body, RegexOption.IGNORE_CASE)
        }
        return { text -> regexes.any { it.containsMatchIn(text) } }
    }

    /**
     * Folder the crawl is confined to: the start page's own directory. `/a/b/` and `/a/b/page.html`
     * → `/a/b/`; `/a/b` (no extension) → `/a/b/`. Parent (`/a/`) and cousin (`/a/x/`) folders are out.
     */
    fun scopeDirOf(startUrl: String): String {
        val path = runCatching { URI(startUrl).path }.getOrNull().orEmpty().ifEmpty { "/" }.lowercase()
        if (path.endsWith("/")) return path
        val last = path.substringAfterLast('/')
        return if ('.' in last) path.substring(0, path.length - last.length) else "$path/"
    }

    private fun inScope(url: String, scopeDir: String?): Boolean {
        if (scopeDir == null) return true
        val path = runCatching { URI(url).path }.getOrNull().orEmpty().ifEmpty { "/" }.lowercase()
        return path.startsWith(scopeDir) || path == scopeDir.trimEnd('/')
    }

    /**
     * Crawls from [startUrl]. [onFound] / [onProgress] may be called from background threads.
     * Cancel the calling coroutine to stop; results found so far stay with the caller.
     */
    suspend fun crawl(
        startUrl: String,
        depth: Int,
        onFound: (Found) -> Unit,
        onProgress: (Progress) -> Unit,
        extraExts: Set<String> = emptySet(),
        detectHidden: Boolean = false,
        scopeOnly: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        val maxDepth = depth.coerceIn(0, MAX_DEPTH)
        val rootHost = hostKey(startUrl)
        val scope = if (scopeOnly) scopeDirOf(startUrl) else null
        val seenPages = ConcurrentHashMap.newKeySet<String>()
        val seenFiles = ConcurrentHashMap.newKeySet<String>()
        val pagesDone = AtomicInteger(0)
        val filesFound = AtomicInteger(0)
        val gate = Semaphore(4)
        val probeBudget = AtomicInteger(if (detectHidden) MAX_PROBES else 0)

        var level = listOf(startUrl).also { seenPages += startUrl }
        var d = 0
        while (level.isNotEmpty() && d <= maxDepth) {
            val next = ConcurrentHashMap.newKeySet<String>()
            coroutineScope {
                level.map { page ->
                    async {
                        gate.withPermit {
                            ensureActive()
                            if (pagesDone.get() >= MAX_PAGES) return@withPermit
                            pagesDone.incrementAndGet()
                            onProgress(Progress(pagesDone.get(), filesFound.get(), page))
                            val links = scanPage(page, rootHost, scope, extraExts, probeBudget) { f ->
                                if (seenFiles.add(f.url)) {
                                    filesFound.incrementAndGet()
                                    onFound(f)
                                }
                            }
                            if (d < maxDepth) links.forEach { if (seenPages.add(it)) next += it }
                            onProgress(Progress(pagesDone.get(), filesFound.get(), page))
                        }
                    }
                }.awaitAll()
            }
            level = next.toList().take((MAX_PAGES - pagesDone.get()).coerceAtLeast(0))
            d++
        }
    }

    /** Fetches one page; emits files via [emit] and returns same-domain page links to follow. */
    private fun scanPage(pageUrl: String, rootHost: String, scopeDir: String?, extraExts: Set<String>, probeBudget: AtomicInteger, emit: (Found) -> Unit): List<String> {
        val builder = Request.Builder().url(pageUrl).header("User-Agent", UA)
        runCatching { CookieManager.getInstance().getCookie(pageUrl) }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let { builder.header("Cookie", it) }
        val html = runCatching {
            client.newCall(builder.build()).execute().use { resp ->
                val type = resp.header("Content-Type").orEmpty().lowercase()
                if (!resp.isSuccessful || !(type.contains("html") || type.contains("xml") || type.isEmpty())) return@use null
                val source = resp.body?.source() ?: return@use null
                source.request(2_000_000)
                source.buffer.clone().readUtf8().let { it to resp.request.url.toString() }
            }
        }.getOrNull() ?: return emptyList()

        val base = html.second
        val doc = Jsoup.parse(html.first, base)
        val pages = LinkedHashSet<String>()

        fun consider(raw: String, fromImgTag: Boolean) {
            val abs = clean(raw) ?: return
            val ext = extOf(abs)
            val kind = kindOf(ext) ?: if (ext.isNotEmpty() && ext in extraExts) Kind.OTHER else null
            if (kind != null) {
                if (fromImgTag && (kind != Kind.IMAGE || JUNK_IMAGE.containsMatchIn(abs))) return
                emit(Found(abs, nameOf(abs), kind, ext, pageUrl))
            } else if (!fromImgTag && ext in PAGE_EXT && hostKey(abs) == rootHost && inScope(abs, scopeDir)) {
                pages += abs
            }
        }

        val hidden = LinkedHashSet<String>()
        doc.select("a[href]").forEach {
            val abs = it.absUrl("href")
            consider(abs, false)
            val c = clean(abs)
            if (c != null && kindOf(extOf(c)) == null && DOWNLOADISH.containsMatchIn(c)) hidden += c
        }
        for (u in hidden) {
            if (probeBudget.get() <= 0) break
            probeBudget.decrementAndGet()
            probe(u, pageUrl)?.let(emit)
        }
        doc.select("video[src], audio[src], source[src], track[src]").forEach { consider(it.absUrl("src"), false) }
        doc.select("meta[property=og:video], meta[property=og:video:url], meta[property=og:audio]").forEach {
            consider(it.absUrl("content"), false)
        }
        doc.select("img[src]").forEach { img ->
            val w = img.attr("width").toIntOrNull()
            val h = img.attr("height").toIntOrNull()
            if ((w != null && w < 120) || (h != null && h < 120)) return@forEach
            consider(img.absUrl("src"), true)
        }
        return pages.toList()
    }
}
