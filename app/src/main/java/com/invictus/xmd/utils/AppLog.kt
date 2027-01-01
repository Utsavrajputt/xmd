package com.invictus.xmd.utils

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Verbose log of the whole app, off unless switched on from the hidden card below GitHub & Sync on the Profile page.
 *
 * Kept in two files under the app's private storage (about 2 MB together, oldest dropped) so it survives
 * a crash or restart. Every line is redacted before it is written.
 */
object AppLog {
    private const val MAX_BYTES = 1_000_000L

    @Volatile var enabled = false
        private set
    private var dir: File? = null
    private val lock = Any()
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "app-log").apply { isDaemon = true } }
    private var logcat: Process? = null
    private var crashHandlerSet = false

    /** [header] is the first line written each time logging starts (app and device version). */
    fun init(logDir: File, on: Boolean, header: String) {
        dir = logDir
        setCrashHandler()
        setEnabled(on, header)
    }

    fun setEnabled(on: Boolean, header: String = "") {
        if (on == enabled) return
        enabled = on
        if (on) {
            add("app", "logging on $header")
            startLogcat()
        } else {
            logcat?.destroy()
            logcat = null
        }
    }

    fun add(tag: String, message: String) {
        if (!enabled) return
        val line = format(tag, message)
        writer.execute { append(line) }
    }

    fun error(tag: String, message: String, cause: Throwable) {
        if (enabled) add(tag, "$message\n${cause.stackTraceToString().take(4000)}")
    }

    /** Everything kept, oldest first. Waits for lines still being written. */
    fun read(): String {
        runCatching { writer.submit {}.get() }
        return synchronized(lock) {
            files().filter { it.exists() }.joinToString("") { it.readText() }
        }
    }

    fun clear() {
        runCatching { writer.submit {}.get() }
        synchronized(lock) { files().forEach { it.delete() } }
    }

    /** Takes out what must not leave the phone: tokens, cookies, auth headers and URL parameter values. */
    fun redact(text: String): String = text
        .replace(SECRET_HEADER) { "${it.groupValues[1]}: <removed>" }
        .replace(TOKEN, "<token>")
        .replace(URL_PARAM) {
            val (separator, name) = it.destructured
            // Which video or playlist it was is what a report is usually about.
            if (name == "v" || name == "list") it.value else "$separator$name=<removed>"
        }
        .replace(URL_LOGIN, "://<removed>@")

    // chromium: page console output, private tabs included. The rest floods the log with graphics chatter.
    private val NOISE = listOf("chromium", "GPUAUX", "libEGL", "/Parcel")

    private val SECRET_HEADER = Regex("(?i)\\b(authorization|proxy-authorization|set-cookie|cookie)\\s*[:=][^\\n]*")
    private val TOKEN = Regex("(gh[pousr]_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{20,}|(?i:bearer)\\s+[A-Za-z0-9._~+/=-]{8,})")
    private val URL_PARAM = Regex("([?&#])([A-Za-z0-9_.\\-\\[\\]%]+)=[^&#\\s\"']*")
    private val URL_LOGIN = Regex("://[^/\\s@\"']+@")

    private fun format(tag: String, message: String): String {
        val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        return "$time $tag: ${redact(message.take(6000))}\n"
    }

    private fun files(): List<File> = dir?.let { listOf(File(it, "verbose.1.log"), File(it, "verbose.log")) }.orEmpty()

    private fun append(line: String) {
        runCatching {
            synchronized(lock) {
                val folder = dir ?: return
                folder.mkdirs()
                val current = File(folder, "verbose.log")
                if (current.length() + line.length > MAX_BYTES) {
                    val old = File(folder, "verbose.1.log")
                    old.delete()
                    current.renameTo(old)
                }
                current.appendText(line)
            }
        }
    }

    private fun setCrashHandler() {
        if (crashHandlerSet) return
        crashHandlerSet = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, cause ->
            // Written right here: the process is about to die.
            if (enabled) append(format("crash", "on ${thread.name}\n${cause.stackTraceToString().take(5000)}"))
            previous?.uncaughtException(thread, cause)
        }
    }

    /** This app's own system log: warnings from Android, libraries and native code. */
    private fun startLogcat() {
        runCatching {
            val pid = android.os.Process.myPid()
            val process = ProcessBuilder("logcat", "-v", "brief", "-T", "1", "--pid=$pid", "*:W")
                .redirectErrorStream(true)
                .start()
            logcat = process
            thread(name = "app-log-logcat", isDaemon = true) {
                runCatching {
                    process.inputStream.bufferedReader().forEachLine { line ->
                        if (NOISE.none { line.contains(it, ignoreCase = true) }) add("logcat", line)
                    }
                }
            }
        }
    }
}
