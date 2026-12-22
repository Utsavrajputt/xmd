package com.invictus.xmd.share.server

import android.util.Log
import com.invictus.xmd.share.AppCatalog
import com.invictus.xmd.share.ShareSettings
import com.invictus.xmd.share.receive.ReceiveCancelledException
import com.invictus.xmd.share.receive.ReceiveLocation
import com.invictus.xmd.share.receive.ReceiveRecorder
import com.invictus.xmd.share.receive.copyReceiving
import com.invictus.xmd.share.storage.FileStorageAdapter
import com.invictus.xmd.share.storage.PathGuard
import com.invictus.xmd.share.storage.StorageAdapter
import com.invictus.xmd.share.storage.StorageError
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.MultiPartData
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.http.withCharset
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.EngineConnectorBuilder
import io.ktor.server.engine.EngineSSLConnectorBuilder
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.contentLength
import io.ktor.server.request.contentType
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveMultipart
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.utils.io.jvm.javaio.toOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ShareContext(
    val settings: ShareSettings,
    val apps: AppCatalog,
    val storage: StorageAdapter,
    /** Shared folder (top-level name) that default upload locations live in. */
    val receiveBase: String,
    val security: ShareSecurity,
    val assets: ShareAssets,
    val approvals: ApprovalManager,
    val fileApprovals: FileApprovalManager,
    val receiver: ReceiveRecorder,
    val thumbs: ThumbnailProvider,
    val shares: ShareLinks,
    val stats: TransferStats,
    /** Folder name XMD's classifier gives a file (Videos, Audio, ...); null when unknown. */
    val categoryFolder: (String) -> String?,
) {
    /** True while the server is listening over HTTPS (set by [ShareServer.start]); adds Secure to cookies. */
    @Volatile var secure: Boolean = false
}

/** Embedded Ktor (CIO) server. Binds 0.0.0.0 so IP changes never need a rebind. */
class ShareServer(private val ctx: ShareContext) {
    @Volatile private var engine: EmbeddedServer<*, *>? = null

    /** [tls] non-null serves HTTPS on [port] instead of plain HTTP (never both). */
    fun start(port: Int, tls: com.invictus.xmd.share.tls.TlsStore.Loaded? = null) {
        // CIO throws this from a background coroutine (crashing the app) if it is handed an SSL connector,
        // so refuse here, where the caller can catch it and carry on over HTTP.
        if (tls != null) throw UnsupportedOperationException("HTTPS is not supported by the CIO engine")
        val bindPort = port
        ctx.secure = tls != null
        // Ktor 3.x: port/host go in as a connector inside configure (the old port=/host= arguments
        // can't be combined with configure =).
        val e = embeddedServer(
            CIO,
            configure = {
                if (tls != null) {
                    connectors.add(
                        EngineSSLConnectorBuilder(tls.keyStore, tls.alias, { tls.password }, { tls.password }).apply {
                            this.port = bindPort
                            this.host = "0.0.0.0"
                        },
                    )
                } else {
                    connectors.add(
                        EngineConnectorBuilder().apply {
                            this.port = bindPort
                            this.host = "0.0.0.0"
                        },
                    )
                }
                reuseAddress = true
                connectionIdleTimeoutSeconds = 45
            },
        ) { shareModule(ctx) }
        try {
            e.start(wait = false)
        } catch (t: Throwable) {
            runCatching { e.stop(0, 300) }
            throw t
        }
        engine = e
    }

    fun stop() {
        val e = engine ?: return
        engine = null
        e.stop(gracePeriodMillis = 300, timeoutMillis = 1500)
    }
}

private const val TAG = "XmdShare"

/** The owner rejected the file, or never answered. */
private class ReceiveRefused(val timedOut: Boolean) : Exception()
private const val MAX_ACTIVE = 32
private const val MAX_JSON = 64 * 1024
private const val BUF = 256 * 1024
private val NO_COMPRESS = setOf(
    "mkv", "mp4", "avi", "mov", "webm", "mp3", "m4a", "aac", "flac", "ogg", "opus",
    "jpg", "jpeg", "png", "gif", "webp", "heic", "zip", "7z", "rar", "apk", "gz", "xz",
)

// ---------------------------------------------------------------- pipeline

private fun Application.shareModule(ctx: ShareContext) {
    val active = Semaphore(MAX_ACTIVE)
    intercept(ApplicationCallPipeline.Plugins) {
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("Referrer-Policy", "no-referrer")
        call.response.header("X-Frame-Options", "DENY")
        call.response.header(
            "Content-Security-Policy",
            "default-src 'self'; img-src 'self' data: blob:; media-src 'self'; " +
                "frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
        )
        if (!active.tryAcquire()) {
            call.reply(HttpStatusCode.ServiceUnavailable, "Busy")
            finish(); return@intercept
        }
        try {
            if (!screen(call, ctx)) { finish(); return@intercept }
            try {
                proceed()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                handleFailure(call, e)
            }
        } finally {
            active.release()
        }
    }
    routing { shareRoutes(ctx) }
}

/** Host / origin / auth / read-only checks. Returns false when a response was already sent. */
private suspend fun screen(call: ApplicationCall, ctx: ShareContext): Boolean {
    val req = call.request
    val hostHeader = req.headers[HttpHeaders.Host]
    if (!ShareHttp.hostAllowed(hostHeader)) { call.reply(HttpStatusCode.Forbidden, "Not allowed"); return false }

    val method = req.httpMethod
    val mutating = method != HttpMethod.Get && method != HttpMethod.Head
    if (mutating) {
        val origin = req.headers[HttpHeaders.Origin]
        if (origin != null && !ShareHttp.sameOrigin(origin, hostHeader)) {
            call.reply(HttpStatusCode.Forbidden, "Not allowed"); return false
        }
    }

    // Who may connect at all: runs before the password check so strangers can't probe it.
    val ip = req.local.remoteAddress
    if (ctx.settings.requireApproval && !ShareHttp.isLoopback(ip)) {
        when (ctx.approvals.await(ip)) {
            ApprovalManager.Verdict.ALLOWED -> Unit
            ApprovalManager.Verdict.DENIED -> { call.reply(HttpStatusCode.Forbidden, "Denied"); return false }
            ApprovalManager.Verdict.TIMEOUT -> { call.reply(HttpStatusCode.RequestTimeout, "Timed out waiting for approval"); return false }
        }
    }

    ctx.stats.touch(ip, req.headers[HttpHeaders.UserAgent])

    // A share link is its own credential (192-bit token, one item, expires), so it skips the
    // password. Device approval above still applies: the owner sees who opens it.
    // Only the exact single-token form qualifies, so nothing under a folder can ride on it.
    val isShareLink = !mutating && ShareHttp.isShareLinkPath(req.path())
    if (isShareLink) return true

    val ua = req.headers[HttpHeaders.UserAgent]
    val decision = ctx.security.check(
        ip = ip,
        authHeader = req.headers[HttpHeaders.Authorization],
        sessionToken = req.cookies[ShareSecurity.COOKIE_NAME],
        wantsSession = !ShareHttp.isCurl(ua),
    )
    when (decision) {
        is ShareSecurity.Decision.Unauthorized -> {
            call.response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"XMD Transfer\", charset=\"UTF-8\"")
            call.reply(HttpStatusCode.Unauthorized, "Unauthorized"); return false
        }
        is ShareSecurity.Decision.Locked -> {
            call.response.header(HttpHeaders.RetryAfter, decision.retryAfterSec.toString())
            call.reply(HttpStatusCode.TooManyRequests, "Too many attempts"); return false
        }
        is ShareSecurity.Decision.Allowed ->
            decision.newSession?.let { call.response.header(HttpHeaders.SetCookie, ShareSecurity.cookieHeader(it, ctx.secure)) }
    }

    // POST /api/zip and /api/share only read or hand out read access, so they stay available in read-only mode.
    if (mutating && ctx.settings.readOnly && req.path() != "/api/zip" && req.path() != "/api/share") {
        call.reply(HttpStatusCode.Forbidden, "Read-only"); return false
    }
    return true
}

private suspend fun handleFailure(call: ApplicationCall, e: Throwable) {
    if (e is ReceiveRefused) {
        runCatching {
            if (e.timedOut) call.reply(HttpStatusCode.RequestTimeout, "Timed out waiting for approval")
            else call.reply(HttpStatusCode.Forbidden, "Rejected")
        }
        return
    }
    if (e is ReceiveCancelledException) {
        runCatching { call.reply(HttpStatusCode(499, "Cancelled"), "Cancelled by receiver") }
        return
    }
    val (status, msg) = when ((e as? StorageError)?.kind) {
        StorageError.Kind.NOT_FOUND -> HttpStatusCode.NotFound to "Not found"
        StorageError.Kind.INVALID -> HttpStatusCode.BadRequest to "Bad request"
        StorageError.Kind.CONFLICT -> HttpStatusCode.Conflict to "Already exists"
        else -> HttpStatusCode.InternalServerError to "Error"
    }
    if (status == HttpStatusCode.InternalServerError) Log.w(TAG, "request failed: ${e.javaClass.simpleName}")
    // If the body already started (client dropped mid-transfer) this throws; nothing more to do then.
    runCatching { call.reply(status, msg) }
}

// ---------------------------------------------------------------- helpers

private suspend fun ApplicationCall.reply(status: HttpStatusCode, text: String) {
    response.header(HttpHeaders.CacheControl, "no-store")
    respondText(text, ContentType.Text.Plain, status)
}

private suspend fun ApplicationCall.json(obj: JSONObject, status: HttpStatusCode = HttpStatusCode.OK) {
    response.header(HttpHeaders.CacheControl, "no-store")
    respondText(obj.toString(), ContentType.Application.Json, status)
}

private fun ApplicationCall.pathParam(): String? = PathGuard.normalize(request.queryParameters["path"])

private suspend fun ApplicationCall.jsonBody(): JSONObject? {
    val len = request.contentLength()
    if (len != null && len > MAX_JSON) { reply(HttpStatusCode.PayloadTooLarge, "Too large"); return null }
    return try {
        JSONObject(receiveText())
    } catch (e: JSONException) {
        reply(HttpStatusCode.BadRequest, "Bad request"); null
    }
}

private fun contentTypeOf(mime: String?): ContentType =
    if (mime == null) ContentType.Application.OctetStream
    else runCatching { ContentType.parse(mime) }.getOrDefault(ContentType.Application.OctetStream)

// ---------------------------------------------------------------- routes

private fun Route.shareRoutes(ctx: ShareContext) {
    get("/") {
        if (ShareHttp.isCurl(call.request.headers[HttpHeaders.UserAgent])) {
            curlListing(call, ctx, ""); return@get
        }
        serveAsset(call, ctx, "index.html")
    }
    get("/_ui/{name}") { serveAsset(call, ctx, call.parameters["name"].orEmpty()) }

    get("/api/ping") {
        val o = JSONObject().put("ok", true).put("readOnly", ctx.settings.readOnly).put("apps", ctx.settings.shareApps)
        storageSpace()?.let { (free, total) -> o.put("free", free).put("total", total) }
        call.json(o)
    }

    // "Share my apps": off by default. Read per request, so the switch applies without a restart.
    get("/api/apps") {
        if (!ctx.settings.shareApps) return@get call.reply(HttpStatusCode.NotFound, "Not found")
        val arr = JSONArray()
        withContext(Dispatchers.IO) { ctx.apps.list() }.forEach { a ->
            arr.put(
                JSONObject().put("pkg", a.pkg).put("name", a.name).put("version", a.version)
                    .put("size", a.size).put("splits", a.splits).put("updated", a.updated),
            )
        }
        call.json(JSONObject().put("items", arr))
    }
    get("/api/app-icon") {
        if (!ctx.settings.shareApps) return@get call.reply(HttpStatusCode.NotFound, "Not found")
        val pkg = call.request.queryParameters["pkg"].orEmpty()
        val png = withContext(Dispatchers.IO) { ctx.apps.icon(pkg) }
            ?: return@get call.reply(HttpStatusCode.NotFound, "Not found")
        call.response.header(HttpHeaders.CacheControl, "private, max-age=600")
        call.respondBytes(png, ContentType.Image.PNG)
    }
    get("/api/app") {
        if (!ctx.settings.shareApps) return@get call.reply(HttpStatusCode.NotFound, "Not found")
        serveApp(call, ctx, call.request.queryParameters["pkg"].orEmpty())
    }

    get("/api/list") {
        val path = call.pathParam() ?: return@get call.reply(HttpStatusCode.BadRequest, "Bad request")
        val arr = JSONArray()
        for (e in ctx.storage.list(path)) {
            val o = JSONObject().put("name", e.name).put("type", if (e.isDir) "dir" else "file")
                .put("size", e.size).put("modified", e.modified)
            if (!e.isDir) o.put("mime", MimeTypes.of(e.name))
            arr.put(o)
        }
        call.json(JSONObject().put("path", path).put("items", arr))
    }

    get("/api/file") {
        val path = call.pathParam() ?: return@get call.reply(HttpStatusCode.BadRequest, "Bad request")
        serveFile(call, ctx, path, inline = call.request.queryParameters["inline"] == "1")
    }

    get("/api/thumb") {
        val path = call.pathParam() ?: return@get call.reply(HttpStatusCode.BadRequest, "Bad request")
        val st = ctx.storage.stat(path)
        if (st == null || st.isDir) return@get call.reply(HttpStatusCode.NotFound, "Not found")
        // stat() already proved the path resolves inside the shared root.
        val bytes = ctx.thumbs.get(path, ctx.storage.fileOf(path), st.modified, MimeTypes.of(st.name))
            ?: return@get call.reply(HttpStatusCode.NotFound, "Not found")
        call.response.header(HttpHeaders.CacheControl, "private, max-age=600")
        call.respondBytes(bytes, ContentType.Image.JPEG)
    }

    post("/api/share") {
        val b = call.jsonBody() ?: return@post
        val path = PathGuard.normalize(b.optString("path"))
        if (path.isNullOrEmpty()) return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        val st = ctx.storage.stat(path) ?: return@post call.reply(HttpStatusCode.NotFound, "Not found")
        val link = ctx.shares.create(path, st.name, st.isDir, b.optLong("ttl", 3600L))
        call.json(
            JSONObject().put("url", "/_s/" + link.token).put("name", link.name)
                .put("expiresAt", link.expiresAt),
            HttpStatusCode.Created,
        )
    }

    get("/_s/{token}") {
        val link = ctx.shares.resolve(call.parameters["token"].orEmpty())
            ?: return@get call.reply(HttpStatusCode.NotFound, "Not found")
        // The target may have been deleted or renamed since the link was made.
        val st = ctx.storage.stat(link.path) ?: return@get call.reply(HttpStatusCode.NotFound, "Not found")
        if (st.isDir) serveZip(call, ctx, listOf(link.path)) else serveFile(call, ctx, link.path, inline = false)
    }

    get("/api/zip") {
        val raw = call.request.queryParameters.getAll("path").orEmpty()
        val paths = raw.map { PathGuard.normalize(it) ?: return@get call.reply(HttpStatusCode.BadRequest, "Bad request") }
        serveZip(call, ctx, paths)
    }
    post("/api/zip") {
        val body = call.jsonBody() ?: return@post
        val arr = body.optJSONArray("paths") ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        val paths = (0 until arr.length()).map {
            PathGuard.normalize(arr.optString(it)) ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        }
        serveZip(call, ctx, paths)
    }

    post("/api/upload") {
        val dir = call.pathParam() ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        if (!call.request.contentType().match(ContentType.MultiPart.FormData)) {
            return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        }
        val saved = JSONArray()
        val expected = call.request.contentLength() ?: 0L
        val multipart: MultiPartData = call.receiveMultipart()
        multipart.forEachPart { part ->
            try {
                if (part is PartData.FileItem) {
                    saved.put(
                        receiveOne(call, ctx, dir, part.originalFileName, expected, overwrite = false) {
                            part.provider().toInputStream()
                        },
                    )
                }
            } finally {
                part.dispose()
            }
        }
        call.json(JSONObject().put("saved", saved), HttpStatusCode.Created)
    }

    post("/api/mkdir") {
        val b = call.jsonBody() ?: return@post
        ctx.storage.mkdir(PathGuard.normalize(b.optString("path")) ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request"))
        call.json(JSONObject().put("ok", true))
    }
    post("/api/rename") {
        val b = call.jsonBody() ?: return@post
        val p = PathGuard.normalize(b.optString("path")) ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        val newPath = ctx.storage.rename(p, b.optString("name"))
        call.json(JSONObject().put("path", newPath))
    }
    post("/api/move") {
        val b = call.jsonBody() ?: return@post
        val p = PathGuard.normalize(b.optString("path")) ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        val to = PathGuard.normalize(b.optString("to")) ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        call.json(JSONObject().put("path", ctx.storage.move(p, to)))
    }
    post("/api/delete") {
        val b = call.jsonBody() ?: return@post
        val p = PathGuard.normalize(b.optString("path")) ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        ctx.storage.delete(p)
        call.json(JSONObject().put("ok", true))
    }

    // curl -T file http://ip:port/  ->  PUT /file ; replaces an existing file via temp name + rename.
    put("/{path...}") {
        val segs = call.parameters.getAll("path").orEmpty()
        val norm = PathGuard.normalize(segs.joinToString("/"))
        if (norm.isNullOrEmpty()) return@put call.reply(HttpStatusCode.BadRequest, "Bad request")
        val dir = norm.substringBeforeLast('/', "")
        val name = norm.substringAfterLast('/')
        // Replacing is only for an explicit folder; a bare `curl -T file host:port/` lands in the
        // receive location and gets a unique name so it never overwrites an earlier file.
        receiveOne(call, ctx, dir, name, call.request.contentLength() ?: 0L, overwrite = dir.isNotEmpty()) {
            call.receiveChannel().toInputStream()
        }
        call.reply(HttpStatusCode.Created, "Saved\n")
    }

    // curl http://ip:port/some/file  -> download ; directories list (curl) or open the UI (browser).
    get("/{path...}") {
        val segs = call.parameters.getAll("path").orEmpty()
        val path = PathGuard.normalize(segs.joinToString("/")) ?: return@get call.reply(HttpStatusCode.BadRequest, "Bad request")
        val st = ctx.storage.stat(path) ?: return@get call.reply(HttpStatusCode.NotFound, "Not found")
        if (st.isDir) {
            if (ShareHttp.isCurl(call.request.headers[HttpHeaders.UserAgent])) curlListing(call, ctx, path)
            else call.respondRedirect("/")
            return@get
        }
        serveFile(call, ctx, path, inline = false)
    }
}

private suspend fun serveAsset(call: ApplicationCall, ctx: ShareContext, name: String) {
    val bytes = ctx.assets.get(name) ?: return call.reply(HttpStatusCode.NotFound, "Not found")
    val type = when {
        name.endsWith(".html") -> ContentType.Text.Html.withCharset(Charsets.UTF_8)
        name.endsWith(".js") -> ContentType.parse("application/javascript; charset=utf-8")
        name.endsWith(".svg") -> ContentType.parse("image/svg+xml; charset=utf-8")
        else -> ContentType.Text.CSS.withCharset(Charsets.UTF_8)
    }
    call.response.header(HttpHeaders.CacheControl, "private, max-age=300")
    call.respondBytes(bytes, type)
}

private suspend fun curlListing(call: ApplicationCall, ctx: ShareContext, path: String) {
    val sb = StringBuilder()
    for (e in ctx.storage.list(path)) {
        sb.append(e.name).append(if (e.isDir) "/" else "").append('\t')
            .append(if (e.isDir) "-" else e.size.toString()).append('\n')
    }
    call.reply(HttpStatusCode.OK, sb.toString())
}

private suspend fun serveFile(call: ApplicationCall, ctx: ShareContext, path: String, inline: Boolean) {
    val st = ctx.storage.stat(path) ?: return call.reply(HttpStatusCode.NotFound, "Not found")
    if (st.isDir) return call.reply(HttpStatusCode.BadRequest, "Bad request")
    val size = st.size

    val start: Long
    val length: Long
    val code: HttpStatusCode
    when (val r = RangeParser.parse(call.request.headers[HttpHeaders.Range], size)) {
        is RangeParser.Result.None -> { start = 0; length = size; code = HttpStatusCode.OK }
        is RangeParser.Result.Unsatisfiable -> {
            call.response.header(HttpHeaders.ContentRange, "bytes */$size")
            return call.reply(HttpStatusCode.RequestedRangeNotSatisfiable, "Range not satisfiable")
        }
        is RangeParser.Result.Partial -> {
            start = r.start; length = r.end - r.start + 1; code = HttpStatusCode.PartialContent
            call.response.header(HttpHeaders.ContentRange, "bytes ${r.start}-${r.end}/$size")
        }
    }

    val mime = MimeTypes.of(st.name)
    val showInline = inline && ShareHttp.isSafeInline(mime)
    call.response.header(HttpHeaders.AcceptRanges, "bytes")
    call.response.header(HttpHeaders.CacheControl, "no-store")
    call.response.header(HttpHeaders.ContentDisposition, ShareHttp.contentDisposition(st.name, showInline))

    val type = contentTypeOf(mime)
    // Previews and video seeking would flood the history; they still count towards speed.
    val track = ctx.stats.begin(st.name, TransferStats.Direction.SENT, call.request.local.remoteAddress, length, recordHistory = !inline)
    call.respond(object : OutgoingContent.WriteChannelContent() {
        override val status: HttpStatusCode = code
        override val contentLength: Long = length
        override val contentType: ContentType = type
        override suspend fun writeTo(channel: ByteWriteChannel) {
            var ok = false
            try {
                withContext(Dispatchers.IO) {
                    val out = channel.toOutputStream()
                    ctx.storage.openRead(path, start).use { copyLimited(it, out, length, track) }
                    out.flush()
                }
                ok = true
            } finally {
                track.finish(ok)
            }
        }
    })
}

private fun copyLimited(input: InputStream, out: OutputStream, limit: Long, track: TransferStats.Handle? = null) {
    val buf = ByteArray(BUF)
    var left = limit
    var sent = 0L
    while (left > 0) {
        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
        if (n < 0) break
        out.write(buf, 0, n)
        left -= n
        sent += n
        track?.onBytes(sent)
    }
}

/** Reports every byte read to [track] (cumulative), for uploads. */
private class TrackedInput(input: InputStream, private val track: TransferStats.Handle) : FilterInputStream(input) {
    private var total = 0L
    override fun read(): Int = super.read().also { if (it >= 0) track.onBytes(++total) }
    override fun read(b: ByteArray, off: Int, len: Int): Int =
        super.read(b, off, len).also { if (it > 0) { total += it; track.onBytes(total) } }
}

/** One app: its APK as is, or base + splits in a zip when it has splits (installers like SAI take that). */
private suspend fun serveApp(call: ApplicationCall, ctx: ShareContext, pkg: String) {
    val app = withContext(Dispatchers.IO) { ctx.apps.find(pkg) } ?: return call.reply(HttpStatusCode.NotFound, "Not found")
    val files = withContext(Dispatchers.IO) { ctx.apps.files(pkg) } ?: return call.reply(HttpStatusCode.NotFound, "Not found")
    val ip = call.request.local.remoteAddress
    val name = AppCatalog.downloadName(app.name, app.version, split = files.size > 1)
    call.response.header(HttpHeaders.CacheControl, "no-store")
    call.response.header(HttpHeaders.ContentDisposition, ShareHttp.contentDisposition(name, false))

    if (files.size > 1) {
        val total = files.sumOf { it.length() }
        call.respond(object : OutgoingContent.WriteChannelContent() {
            override val contentType: ContentType = ContentType.Application.Zip
            override suspend fun writeTo(channel: ByteWriteChannel) {
                val track = ctx.stats.begin(name, TransferStats.Direction.SENT, ip, total)
                var ok = false
                try {
                    withContext(Dispatchers.IO) {
                        ZipOutputStream(channel.toOutputStream().buffered(BUF)).use { zip ->
                            var done = 0L
                            val buf = ByteArray(BUF)
                            for (f in files) {
                                zip.setLevel(Deflater.NO_COMPRESSION) // an APK is already compressed
                                zip.putNextEntry(ZipEntry(f.name).apply { time = f.lastModified() })
                                f.inputStream().use { input ->
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        zip.write(buf, 0, n)
                                        done += n
                                        track.onBytes(done)
                                    }
                                }
                                zip.closeEntry()
                            }
                        }
                    }
                    ok = true
                } finally {
                    track.finish(ok)
                }
            }
        })
        return
    }

    val file = files[0]
    val size = file.length()
    val start: Long
    val length: Long
    val code: HttpStatusCode
    when (val r = RangeParser.parse(call.request.headers[HttpHeaders.Range], size)) {
        is RangeParser.Result.None -> { start = 0; length = size; code = HttpStatusCode.OK }
        is RangeParser.Result.Unsatisfiable -> {
            call.response.header(HttpHeaders.ContentRange, "bytes */$size")
            return call.reply(HttpStatusCode.RequestedRangeNotSatisfiable, "Range not satisfiable")
        }
        is RangeParser.Result.Partial -> {
            start = r.start; length = r.end - r.start + 1; code = HttpStatusCode.PartialContent
            call.response.header(HttpHeaders.ContentRange, "bytes ${r.start}-${r.end}/$size")
        }
    }
    call.response.header(HttpHeaders.AcceptRanges, "bytes")
    val track = ctx.stats.begin(name, TransferStats.Direction.SENT, ip, length)
    call.respond(object : OutgoingContent.WriteChannelContent() {
        override val status: HttpStatusCode = code
        override val contentLength: Long = length
        override val contentType: ContentType = contentTypeOf(AppCatalog.APK_MIME)
        override suspend fun writeTo(channel: ByteWriteChannel) {
            var ok = false
            try {
                withContext(Dispatchers.IO) {
                    val out = channel.toOutputStream()
                    java.io.FileInputStream(file).use { input ->
                        if (start > 0) input.channel.position(start)
                        copyLimited(input, out, length, track)
                    }
                    out.flush()
                }
                ok = true
            } finally {
                track.finish(ok)
            }
        }
    })
}

private suspend fun serveZip(call: ApplicationCall, ctx: ShareContext, paths: List<String>) {
    if (paths.isEmpty() || paths.size > 500) return call.reply(HttpStatusCode.BadRequest, "Bad request")
    // Resolve everything up front so bad paths fail with a proper status, not a broken zip.
    val entries = ArrayList<Pair<String, String>>() // zip name to relative path
    for (p in paths) {
        if (p.isEmpty()) return call.reply(HttpStatusCode.BadRequest, "Bad request")
        val parent = p.substringBeforeLast('/', "")
        for (f in ctx.storage.walk(p)) {
            entries.add((if (parent.isEmpty()) f else f.removePrefix("$parent/")) to f)
        }
    }
    if (entries.isEmpty()) return call.reply(HttpStatusCode.NotFound, "Not found")

    val totalBytes = entries.sumOf { (_, rel) -> ctx.storage.stat(rel)?.size ?: 0L }
    val ip = call.request.local.remoteAddress
    val zipName = (if (paths.size == 1) paths[0].substringAfterLast('/') else "xmd-transfer") + ".zip"
    call.response.header(HttpHeaders.CacheControl, "no-store")
    call.response.header(HttpHeaders.ContentDisposition, ShareHttp.contentDisposition(zipName, false))
    call.respond(object : OutgoingContent.WriteChannelContent() {
        override val contentType: ContentType = ContentType.Application.Zip
        override suspend fun writeTo(channel: ByteWriteChannel) {
            val track = ctx.stats.begin(zipName, TransferStats.Direction.SENT, ip, totalBytes)
            var ok = false
            try {
                withContext(Dispatchers.IO) {
                    ZipOutputStream(channel.toOutputStream().buffered(BUF)).use { zip ->
                        var done = 0L
                        val buf = ByteArray(BUF)
                        for ((zipEntryName, rel) in entries) {
                            val ext = zipEntryName.substringAfterLast('.', "").lowercase()
                            zip.setLevel(if (ext in NO_COMPRESS) Deflater.NO_COMPRESSION else Deflater.DEFAULT_COMPRESSION)
                            val ze = ZipEntry(zipEntryName)
                            ctx.storage.stat(rel)?.let { ze.time = it.modified }
                            zip.putNextEntry(ze)
                            ctx.storage.openRead(rel, 0).use { input ->
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    zip.write(buf, 0, n)
                                    done += n
                                    track.onBytes(done)
                                }
                            }
                            zip.closeEntry()
                        }
                    }
                }
                ok = true
            } finally {
                track.finish(ok)
            }
        }
    })
}


/**
 * Saves one incoming file: optional approval (Direct save off), location by setting, a visible Downloads row
 * with progress, and a temp-file-then-rename write that never leaves a partial file behind.
 * Returns the saved path relative to the shared root.
 */
private suspend fun receiveOne(
    call: ApplicationCall,
    ctx: ShareContext,
    requestedDir: String,
    rawName: String?,
    expectedBytes: Long,
    overwrite: Boolean,
    open: suspend () -> InputStream,
): String {
    val ip = call.request.local.remoteAddress
    val name = FileStorageAdapter.sanitizeName(rawName)

    if (!ctx.settings.directSave && !ShareHttp.isLoopback(ip)) {
        when (ctx.fileApprovals.await(ip, name, expectedBytes)) {
            FileApprovalManager.Verdict.ACCEPTED -> Unit
            FileApprovalManager.Verdict.REJECTED -> throw ReceiveRefused(timedOut = false)
            FileApprovalManager.Verdict.TIMEOUT -> throw ReceiveRefused(timedOut = true)
        }
    }

    val dir = ReceiveLocation.dirFor(requestedDir, ctx.settings.receiveMode, ctx.categoryFolder(name), ctx.receiveBase)
    ctx.storage.ensureDir(dir)
    val target = ctx.storage.beginWrite(dir, name, overwrite)
    val session = ctx.receiver.begin(ip, name, ctx.storage.fileOf(dir).path, expectedBytes)
    val track = ctx.stats.begin(name, TransferStats.Direction.RECEIVED, ip, expectedBytes)
    var ok = false
    try {
        withContext(Dispatchers.IO) { TrackedInput(open(), track).use { copyReceiving(it, target.output, session) } }
        val rel = target.commit()
        val saved = ctx.storage.fileOf(rel)
        session.finish(saved.path, saved.name, saved.length())
        ok = true
        return rel
    } catch (t: Throwable) {
        target.abort()
        session.fail(if (t is ReceiveCancelledException) "Cancelled" else "Interrupted")
        throw t
    } finally {
        track.finish(ok)
    }
}

/** Free and total bytes of the volume that holds the shared downloads, or null when unknown. */
private fun storageSpace(): Pair<Long, Long>? = runCatching {
    var dir: java.io.File? = java.io.File(com.invictus.xmd.preferences.Settings.defaultSaveLocation())
    while (dir != null && !dir.exists()) dir = dir.parentFile
    dir?.let { it.usableSpace to it.totalSpace }?.takeIf { it.second > 0 }
}.getOrNull()
