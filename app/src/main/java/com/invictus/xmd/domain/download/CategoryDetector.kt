package com.invictus.xmd.domain.download

import java.util.Locale

/**
 * Auto-categorizes a link/filename into a [DownloadCategory] by file
 * extension, IDM-style -- no manual picker. The extension lists are the
 * user-editable ones in [CategoryStore]. Checked against the pasted
 * URL's path first; DownloadService re-checks against the resolved
 * filename (Content-Disposition / final URL) once that's known, in case
 * the extension wasn't visible in the original share/short link.
 */
object CategoryDetector {

    /**
     * [hint] is checked first when given (e.g. a resolved filename from
     * Content-Disposition), falling back to [url]'s own path -- covers
     * short/share links whose extension only becomes known after resolve.
     */
    fun detect(url: String, hint: String? = null): DownloadCategory {
        val ext = extensionOf(hint) ?: extensionOf(url) ?: return DownloadCategory.default()
        val mapped = CategoryStore.categoryIdForExtension(ext)?.let { DownloadCategory.fromId(it) }
        // Episodes go to Shows/<Show Name>/ -- checked on the resolved file name
        // only (a URL slug like "/ep-5/" isn't reliable enough on its own).
        // Skipped when the user routed this extension to a category of their own.
        val name = hint ?: url.substringBefore('?').substringAfterLast('/')
        if ((mapped == null || mapped == DownloadCategory.VIDEOS) && ShowDetector.isEpisode(name)) {
            return DownloadCategory.SHOWS
        }
        return mapped ?: DownloadCategory.default()
    }

    /**
     * Applies episode detection on top of an already chosen [category]: videos, subtitles and
     * zipped series packs that look like episodes move to Shows, while anything the user
     * routed to another (e.g. custom) category stays where it is.
     */
    fun routeEpisode(category: DownloadCategory, fileName: String?): DownloadCategory {
        val movable = category == DownloadCategory.VIDEOS || category == DownloadCategory.SHOWS ||
            category == DownloadCategory.MOVIES || category == DownloadCategory.default()
        return if (movable && ShowDetector.isEpisode(fileName)) DownloadCategory.SHOWS else category
    }

    private fun extensionOf(value: String?): String? {
        if (value.isNullOrBlank()) return null
        // Strip query string / fragment so "video.mp4?token=..." resolves correctly.
        val path = value.substringBefore('?').substringBefore('#')
        val name = path.substringAfterLast('/')
        if (!name.contains('.')) return null
        return name.substringAfterLast('.', missingDelimiterValue = "")
            .lowercase(Locale.ROOT)
            .takeIf { it.isNotEmpty() && it.length <= 6 } // guard against "1.2.3.4"-style false positives
    }
}
