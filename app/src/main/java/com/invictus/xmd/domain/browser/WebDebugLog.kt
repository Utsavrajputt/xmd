package com.invictus.xmd.domain.browser

/** Small in-memory ring buffer of WebView console messages and failed requests,
 *  copied to the clipboard from the browser overflow menu ("Copy debug log"). */
object WebDebugLog {
    private const val MAX = 300
    private val lines = ArrayDeque<String>()

    /** [toVerboseLog] is false for private tabs: their pages stay out of the file kept on disk. */
    fun add(line: String, toVerboseLog: Boolean = true) {
        if (toVerboseLog) com.invictus.xmd.utils.AppLog.add("web", line)
        synchronized(lines) {
            if (lines.size >= MAX) lines.removeFirst()
            lines.addLast(line.take(400))
        }
    }

    /** Timestamped playback trace, kept only while the debug log is unlocked. */
    fun media(line: String) {
        if (!tracing()) return
        add("M ${android.os.SystemClock.uptimeMillis() % 1_000_000} $line")
    }

    fun tracing(): Boolean =
        com.invictus.xmd.preferences.Settings.browserDebugLogEnabled() || com.invictus.xmd.utils.AppLog.enabled

    fun dump(): String = synchronized(lines) { lines.joinToString("\n") }
}
