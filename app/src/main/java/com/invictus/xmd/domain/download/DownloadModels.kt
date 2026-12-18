package com.invictus.xmd.domain.download

import com.invictus.xmd.domain.torrent.TorrentEngine

/** Status of a single queued link as it moves through resolve -> download. */
enum class ItemStatus {
    PENDING,
    RESOLVING,
    NEEDS_CHALLENGE,
    READY,
    DOWNLOADING,
    PAUSED,
    RETRYING,
    SAVING,
    /** Wi-Fi Transfer: a file is being uploaded to this phone (see com.invictus.xmd.share.receive). */
    RECEIVING,
    DONE,
    FAILED
}

/**
 * Where a queue item's bytes actually come from. DIRECT covers everything
 * the app already handled (FuckingFast share links, generic direct URLs,
 * fitgirl-expanded links, magnet/.torrent via TorrentEngine) via their own
 * existing engines. YOUTUBE is downloaded/merged by yt-dlp itself (see
 * YtDlpManager) instead -- no directUrl, its own percent-based progress.
 */
enum class MediaPlatform {
    DIRECT,
    YOUTUBE,
    /** A file received over Wi-Fi Transfer; never touched by the download engines. */
    WIFI
}

/**
 * User-facing download category. Each maps to its own subfolder under the
 * app's downloads directory (auto-created on first download in that
 * category). Auto-detected per link from its file extension by
 * [CategoryDetector] -- not user-picked anymore (IDM-style auto-categorization).
 *
 * Identified by a stable [name] (what the database stores). The folder, label and
 * extensions are user-editable and come from [CategoryStore]; users can also add
 * custom categories, so this is no longer a closed enum.
 */
class DownloadCategory private constructor(val name: String) {

    /** Subfolder under the save location (user-editable). */
    val folderName: String get() = CategoryStore.folderOf(name)

    /** Own save folder chosen for this category (files go straight into it), or null for the default. */
    val savePath: String? get() = CategoryStore.pathOf(name)

    /** Display name in the Downloads screen (user-editable). */
    val label: String get() = CategoryStore.labelOf(name)

    override fun equals(other: Any?): Boolean = other is DownloadCategory && other.name == name
    override fun hashCode(): Int = name.hashCode()
    override fun toString(): String = name

    companion object {
        // Long-form video (>= MOVIE_DURATION_THRESHOLD_SECONDS, see MediaDurationUtils) gets
        // split out of VIDEOS into MOVIES -- never assigned at queue time by CategoryDetector.
        // SHOWS: episodes/season packs (ShowDetector), saved under Shows/<Show Name>/.
        val VIDEOS = DownloadCategory("VIDEOS")
        val MOVIES = DownloadCategory("MOVIES")
        val SHOWS = DownloadCategory("SHOWS")
        val MUSIC = DownloadCategory("MUSIC")
        val DOCUMENTS = DownloadCategory("DOCUMENTS")
        val APPS = DownloadCategory("APPS")
        val OTHERS = DownloadCategory("OTHERS")

        private val BUILT_IN = listOf(VIDEOS, MOVIES, SHOWS, MUSIC, DOCUMENTS, APPS, OTHERS)

        fun default() = OTHERS

        /** Built-ins plus the user's custom categories, in display order. */
        fun values(): List<DownloadCategory> = CategoryStore.all().map { of(it.id) }

        /** Category for a stored id; unknown/deleted ids fall back to [default]. */
        fun fromId(id: String): DownloadCategory {
            BUILT_IN.firstOrNull { it.name == id }?.let { return it }
            return if (CategoryStore.get(id) != null) DownloadCategory(id) else default()
        }

        private fun of(id: String): DownloadCategory = BUILT_IN.firstOrNull { it.name == id } ?: DownloadCategory(id)
    }
}

class ResolutionError(message: String) : Exception(message)
class DownloadCancelledException(message: String = "Download cancelled") : Exception(message)

/**
 * Thrown by [DownloadEngine.download] when a direct link comes back
 * 401/403/404/410 -- the classic "link has expired" signature for any
 * tokenized/time-limited CDN URL, not just FuckingFast's. Kept distinct
 * from a plain RuntimeException so callers (DownloadService) can recognize
 * it by type rather than string-matching the message, while still
 * surfacing a message containing "expired" for MainActivity's existing
 * `item.error?.contains("expired")` dialog trigger.
 */
class ExpiredLinkException(val httpCode: Int) :
    Exception("This link has expired or is unavailable (HTTP $httpCode).")

/**
 * Real-time progress snapshot of an individual segment/part/thread of a multi-threaded
 * HTTP download or an individual file/piece-group in a torrent download.
 */
data class DownloadPart(
    val id: Int,
    val name: String,
    val bytesDone: Long,
    val totalBytes: Long,
    val isRunning: Boolean = false,
    val statusText: String = "",
) {
    val percent: Int?
        get() = if (totalBytes > 0) ((bytesDone.toDouble() / totalBytes.toDouble()) * 100.0).toInt().coerceIn(0, 100) else null

    val progressFraction: Float
        get() = if (totalBytes > 0) (bytesDone.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}
