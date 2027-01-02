package com.invictus.xmd.utils

import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URI
import java.util.regex.Pattern
import com.invictus.xmd.BuildConfig
import com.invictus.xmd.domain.browser.MediaSniffer
import com.invictus.xmd.domain.download.ResolutionError
import com.invictus.xmd.service.DownloadService
import com.invictus.xmd.ui.MainActivity
import com.invictus.xmd.ui.ShareReceiverActivity

/**
 * Parses/validates FuckingFast links and expands fitgirl-repacks source
 * pages into the FuckingFast share links they contain.
 *
 * Kotlin port of ff_downloader/core/resolver.py's non-browser pieces
 * (_file_id, _is_direct_link, _is_share_link, extract_fitgirl_links,
 * expand_sources).
 */
object LinkParser {

    private val SHARE_HOSTS = setOf("fuckingfast.co", "www.fuckingfast.co")
    private const val DIRECT_HOST = "dl.fuckingfast.co"
    private val FITGIRL_HOSTS = setOf("fitgirl-repacks.site", "www.fitgirl-repacks.site")

    // yt-dlp-backed platforms. Kept as its own set (rather than folding into
    // isGenericDownloadUrl) since these need the quality-picker flow instead
    // of a plain resolve -- future platforms (Instagram, Terabox, ...) will
    // likely get their own similar set + isXLink() check alongside this one.
    private val YOUTUBE_HOSTS = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com",
        "music.youtube.com", "youtu.be"
    )

    // Instagram (reels/posts/stories) -- like YouTube, these need yt-dlp to
    // actually resolve+download rather than a plain byte-for-byte fetch, so
    // they get routed through the same quality-picker flow (see needsYtDlp).
    // Full-build only, same as YouTube (see BuildConfig.HAS_YOUTUBE_SUPPORT
    // checks at the resolveYoutube/triggerDownloadYoutubeCustom call sites).
    private val INSTAGRAM_HOSTS = setOf("instagram.com", "www.instagram.com")

    // Facebook (videos/reels/posts/photos) -- same reasoning as Instagram
    // above: needs yt-dlp to resolve+download, so routed through the same
    // quality-picker flow (see needsYtDlp). fb.watch is FB's own short-link
    // domain for videos (distinct host, not a facebook.com subdomain), and
    // fb.com is a short alias domain -- both included alongside the main
    // facebook.com/m.facebook.com/web.facebook.com hosts.
    private val FACEBOOK_HOSTS = setOf(
        "facebook.com", "www.facebook.com", "m.facebook.com", "web.facebook.com",
        "fb.watch", "fb.com", "www.fb.com"
    )

    // Other popular video sites yt-dlp handles. Only their video/post pages count (matched against
    // the path), so home, profile and search pages keep opening in the Browser tab.
    private val SOCIAL_VIDEO_PAGES: List<Pair<Regex, Regex>> = listOf(
        // X (Twitter)
        Regex("""(www\.|mobile\.)?(x|twitter)\.com""") to
            Regex("""/([^/]+|i/web)/status/\d+(/.*)?"""),
        // Reddit posts, share links and its video host
        Regex("""((www|old|new|m)\.)?reddit\.com""") to
            Regex("""(/(r|user|u)/[^/]+)?/comments/\w+(/.*)?|/(r|u|user)/[^/]+/s/\w+/?"""),
        Regex("""v\.redd\.it|redd\.it""") to Regex("""/\w+/?"""),
        // TikTok
        Regex("""((www|m)\.)?tiktok\.com""") to
            Regex("""/@[^/]+/video/\d+/?|/v/\d+(\.html)?|/t/\w+/?"""),
        Regex("""(vm|vt)\.tiktok\.com""") to Regex("""/\w+/?"""),
        // Snapchat Spotlight
        Regex("""(www\.)?snapchat\.com""") to Regex("""(/@[^/]+)?/spotlight/[\w-]+/?"""),
        // Pinterest pins, including the country domains
        Regex("""([a-z]{2,3}\.)?pinterest\.(com|[a-z]{2}|co\.[a-z]{2}|com\.[a-z]{2})""") to
            Regex("""/pin/[\w-]+/?"""),
        Regex("""pin\.it""") to Regex("""/\w+/?"""),
        // Vimeo
        Regex("""(www\.)?vimeo\.com""") to
            Regex("""/\d+(/\w+)?/?|/channels/[^/]+/\d+/?|/groups/[^/]+/videos/\d+/?|/showcase/\d+/video/\d+/?"""),
        Regex("""player\.vimeo\.com""") to Regex("""/video/\d+/?"""),
        // Dailymotion
        Regex("""(www\.)?dailymotion\.com""") to Regex("""/video/\w+/?"""),
        Regex("""dai\.ly""") to Regex("""/\w+/?"""),
        // Twitch VODs and clips (live channels are left to the browser)
        Regex("""((www|m)\.)?twitch\.tv""") to Regex("""/videos/\d+/?|/[^/]+/clip/[\w-]+/?"""),
        Regex("""clips\.twitch\.tv""") to Regex("""/[\w-]+/?"""),
    )

    private val FILE_ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]+")
    private val SHARE_LINK_PATTERN = Pattern.compile(
        "https?://(?:www\\.)?fuckingfast\\.co/(?:f/)?[A-Za-z0-9_-]+[^\\s\"'<>]*",
        Pattern.CASE_INSENSITIVE
    )

    fun isDirectLink(link: String): Boolean {
        val uri = UrlUtils.lenientUri(link) ?: return false
        return (uri.scheme == "http" || uri.scheme == "https") && uri.host == DIRECT_HOST
    }

    /** True for a magnet: URI (magnet:?xt=urn:btih:...). */
    fun isMagnetLink(link: String): Boolean =
        link.trim().startsWith("magnet:?", ignoreCase = true)

    /**
     * True for an http(s) link that points straight at a .torrent file, or
     * a content:// URI for a .torrent file picked from local storage via
     * the system file picker ("Pick .torrent file" button --
     * the picker's mime filter already restricts choices to .torrent, so
     * any content:// URI reaching here is trusted to be one).
     */
    fun isTorrentFileLink(link: String): Boolean {
        val uri = UrlUtils.lenientUri(link) ?: return false
        if (uri.scheme == "content") return true
        if (uri.scheme != "http" && uri.scheme != "https") return false
        val name = uri.path?.substringAfterLast('/')?.substringBefore('?').orEmpty()
        return name.endsWith(".torrent", ignoreCase = true)
    }

    fun isTorrentLink(link: String): Boolean = isMagnetLink(link) || isTorrentFileLink(link)

    // Mirrors AndroidManifest.xml's http/https pathPattern intent-filter --
    // these are the extensions xmd registers itself as an external
    // download-manager target for. Kept in sync manually since manifest
    // pathPatterns can't be read at runtime. Video/audio extensions
    // (mkv/mp4/... below) aren't in the manifest's pathPatterns -- those
    // links only reach xmd via the generic */* mimeType filter, which
    // doesn't key off extension at all -- but they still need to count as
    // downloads here, or a direct media-file link would wrongly open in
    // Browser instead of the Add Download dialog.
    private val KNOWN_DOWNLOAD_EXTENSIONS = setOf(
        // Archives / installers / documents (manifest pathPatterns)
        "apk", "zip", "rar", "7z", "exe", "msi", "iso", "pdf",
        // Video
        "mkv", "mp4", "avi", "mov", "wmv", "flv", "webm", "m4v", "ts",
        // Audio
        "mp3", "m4a", "wav", "flac", "aac", "ogg", "wma"
    )

    /**
     * True if [link]'s path ends in one of [KNOWN_DOWNLOAD_EXTENSIONS] --
     * i.e. a link the manifest's VIEW intent-filter would already have
     * matched by file extension, as opposed to a plain webpage URL that
     * only matched because of the generic http/https filter. Used to decide
     * whether an externally-launched http(s) VIEW intent is an actual file
     * download (open the Add Download dialog) or just a normal link tapped
     * in another app's chooser (open it in the Browser tab instead).
     */
    fun hasKnownDownloadExtension(link: String): Boolean {
        val uri = UrlUtils.lenientUri(link) ?: return false
        val name = uri.path?.substringAfterLast('/').orEmpty()
        val ext = name.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return ext.isNotEmpty() && ext in KNOWN_DOWNLOAD_EXTENSIONS
    }

    /**
     * True for an http(s) link that should just be opened in xmd's Browser
     * tab rather than routed through the Add Download flow -- i.e. it's not
     * a torrent/magnet link, doesn't need the ShareReceiverActivity ->
     * MainActivity Cloudflare-challenge WebView hop (isShareLink /
     * isFitgirlPage), and has no known download extension. Shared by
     * ShareReceiverActivity (deciding how to handle an incoming VIEW intent)
     * and MainActivity (deciding what to do once forwarded there) so the two
     * stay in sync.
     */
    fun isPlainWebpageLink(link: String): Boolean {
        val isHttp = link.startsWith("http://", ignoreCase = true) ||
            link.startsWith("https://", ignoreCase = true)
        if (!isHttp) return false
        return !isTorrentLink(link) &&
            !isShareLink(link) &&
            !isFitgirlPage(link) &&
            !hasKnownDownloadExtension(link)
    }

    /**
     * Conservative "this is a website, not a file" check for the Add Download
     * dialog: a plain webpage link (see [isPlainWebpageLink]) that isn't a
     * yt-dlp link and looks page-like -- no query string and a last path
     * segment without a file extension (google.com, gofile.io/d/abc).
     * Extensionless/tokenized CDN direct links usually carry a query string,
     * so they keep the normal Start button.
     */
    fun isLikelyWebpage(link: String): Boolean {
        val trimmed = link.trim()
        if (!isPlainWebpageLink(trimmed) || needsYtDlp(trimmed)) return false
        val uri = UrlUtils.lenientUri(trimmed) ?: return false
        if (!uri.rawQuery.isNullOrEmpty()) return false
        val path = uri.path.orEmpty().trimEnd('/')
        if (path.substringAfterLast('/').contains('.')) return false
        // Extensionless file endpoints (pixeldrain /api/file/<id>, /download/<id>,
        // release assets, raw blobs...) are downloads even though they look page-like.
        val segments = path.lowercase().split('/').filter { it.isNotEmpty() }
        return segments.none { it in DOWNLOAD_PATH_HINTS }
    }

    private val DOWNLOAD_PATH_HINTS = setOf(
        "download", "downloads", "dl", "file", "files", "get", "api",
        "raw", "attachment", "attachments", "releases", "cdn", "media", "storage"
    )

    /**
     * True for a link received through the system "Share" sheet that should
     * open in xmd's Browser tab: a plain webpage that is NOT something the
     * download flow handles itself (YouTube / Instagram / Facebook / HLS /
     * DASH keep the Add Download sheet so yt-dlp can pick quality).
     */
    fun isSharedWebpageForBrowser(link: String): Boolean =
        isPlainWebpageLink(link) && !needsYtDlp(link)

    /**
     * True for any well-formed http(s) URL that isn't a FuckingFast share
     * link or a fitgirl-repacks page — i.e. something already downloadable
     * as-is (dl.fuckingfast.co, but also R2/S3/other CDN direct links a
     * user might paste after resolving elsewhere). Magnet/.torrent links are
     * "generic" in the same sense — nothing to resolve, DownloadService can
     * pick them up and start immediately — even though they don't use an
     * http(s) scheme themselves (magnet: has no host at all).
     */
    fun isGenericDownloadUrl(link: String): Boolean {
        val trimmed = link.trim()
        if (isTorrentLink(trimmed)) return true
        val uri = UrlUtils.lenientUri(trimmed) ?: return false
        if (uri.scheme != "http" && uri.scheme != "https") return false
        if (uri.host.isNullOrBlank()) return false
        if (isShareLink(link)) return false
        if (uri.host in FITGIRL_HOSTS) return false
        if (uri.host in YOUTUBE_HOSTS) return false
        if (uri.host in INSTAGRAM_HOSTS) return false
        if (uri.host in FACEBOOK_HOSTS) return false
        if (isSocialVideoLink(trimmed)) return false
        // HLS (.m3u8) / DASH (.mpd) manifests aren't downloadable as-is --
        // the "file" at that URL is just a text playlist pointing at the
        // real media segments, so these need yt-dlp (needsYtDlp) instead of
        // a plain byte-for-byte download like every other generic URL here.
        if (isHlsOrDashLink(link)) return false
        return true
    }

    fun isShareLink(link: String): Boolean {
        val uri = UrlUtils.lenientUri(link) ?: return false
        return uri.host in SHARE_HOSTS
    }

    fun isFitgirlPage(link: String): Boolean {
        val uri = UrlUtils.lenientUri(link) ?: return false
        return uri.host in FITGIRL_HOSTS
    }

    /** True for a youtube.com/youtu.be link (or music.youtube.com) -- routed to the yt-dlp quality-picker flow instead of a normal resolve. */
    fun isYoutubeLink(link: String): Boolean {
        val uri = UrlUtils.lenientUri(link) ?: return false
        return uri.host in YOUTUBE_HOSTS
    }

    /**
     * True only for a YouTube page that's actually playing a single video
     * -- /watch (regular + music.youtube.com), youtu.be/<id>, and /shorts/<id>
     * -- as opposed to the homepage, search results, or a channel page,
     * none of which have a video to sniff. Used to gate the browser's
     * "video detected" FAB on YouTube: MediaSniffer's URL/extension
     * matching never catches YouTube's own signed googlevideo.com segment
     * URLs, so that FAB is driven off the page URL itself here instead,
     * and only once a video page is actually open.
     */
    fun isYoutubeVideoPage(link: String): Boolean {
        val uri = UrlUtils.lenientUri(link) ?: return false
        if (uri.host !in YOUTUBE_HOSTS) return false
        if (uri.host == "youtu.be") return uri.path.trim('/').isNotEmpty()
        val path = uri.path.orEmpty()
        return path == "/watch" || path.startsWith("/shorts/")
    }

    /**
     * For a YouTube *embed* iframe request (youtube.com/embed/<id>, also the
     * youtube-nocookie.com variant) returns the regular watch URL of that
     * video, else null. Lets the browser offer a download for videos that
     * are embedded inside other sites (blogs etc.), where the page URL
     * itself isn't a YouTube page.
     */
    fun youtubeEmbedWatchUrl(link: String): String? {
        val uri = UrlUtils.lenientUri(link) ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
        if (host != "youtube.com" && host != "youtube-nocookie.com") return null
        val segs = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        if (segs.size < 2 || segs[0] != "embed") return null
        val id = segs[1]
        if (!Regex("[A-Za-z0-9_-]{11}").matches(id)) return null
        return "https://www.youtube.com/watch?v=$id"
    }

    /** True for an instagram.com link (reel/post/story) -- routed to the yt-dlp quality-picker flow instead of a normal resolve. */
    fun isInstagramLink(link: String): Boolean {
        val uri = UrlUtils.lenientUri(link) ?: return false
        return uri.host in INSTAGRAM_HOSTS
    }

    /** True for a facebook.com/fb.watch/fb.com link (video/reel/post/photo) -- routed to the yt-dlp quality-picker flow instead of a normal resolve. */
    fun isFacebookLink(link: String): Boolean {
        val uri = UrlUtils.lenientUri(link) ?: return false
        return uri.host in FACEBOOK_HOSTS
    }

    /**
     * True for a video/post page on one of the [SOCIAL_VIDEO_PAGES] sites -- routed to the yt-dlp
     * quality picker. Always false without yt-dlp (lite), where these stay ordinary web pages.
     */
    fun isSocialVideoLink(link: String): Boolean {
        if (!BuildConfig.HAS_YOUTUBE_SUPPORT) return false
        val uri = UrlUtils.lenientUri(link.trim()) ?: return false
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return false
        val host = uri.host?.lowercase() ?: return false
        val path = uri.path.orEmpty()
        return SOCIAL_VIDEO_PAGES.any { (hosts, paths) -> hosts.matches(host) && paths.matches(path) }
    }

    /**
     * True for a direct HLS (.m3u8) or DASH (.mpd) manifest link -- these
     * are streams, not a single file, so (like YouTube) they need yt-dlp to
     * fetch every segment and mux them into one playable file rather than a
     * plain byte-for-byte download.
     *
     * Deliberately uses [MediaSniffer.classifyUrlStrict] (extension-only),
     * not [MediaSniffer.classifyUrl] -- a pasted/shared link has no page
     * context, so the sniffer's loose "master"/"index"/"playlist"
     * path-segment heuristic (fine for in-page WebView sniffing) would
     * misclassify things like a GitHub `master`-branch codeload/raw URL as
     * an HLS stream and wrongly route it into the yt-dlp flow instead of
     * downloading it directly. See [MediaSniffer.classifyUrlStrict].
     */
    fun isHlsOrDashLink(link: String): Boolean {
        val kind = MediaSniffer.classifyUrlStrict(link.trim())?.kind ?: return false
        return kind == MediaSniffer.Kind.HLS || kind == MediaSniffer.Kind.DASH
    }

    /**
     * True for anything that needs the yt-dlp quality-picker flow instead
     * of a normal resolve -- YouTube, Instagram, Facebook, plus any plain
     * HLS/DASH link pasted or shared directly (not just ones caught by the
     * in-browser sniffer). Every routing decision (MainActivity,
     * ShareReceiverActivity) should check this rather than isYoutubeLink
     * alone, or a pasted .m3u8 link falls through to isGenericDownloadUrl
     * and gets "downloaded" as the raw manifest text instead of the actual
     * video.
     */
    /**
     * True for a YouTube link that's a playlist -- either a bare
     * /playlist?list=... page or a /watch?v=...&list=... video-in-playlist
     * link. Drives the Add Download dialog's playlist picker (checkbox
     * list of entries) instead of the normal single-video quality flow.
     */
    fun isYoutubePlaylistLink(link: String): Boolean {
        if (!isYoutubeLink(link)) return false
        val uri = UrlUtils.lenientUri(link) ?: return false
        val query = uri.rawQuery ?: return false
        return query.split('&').any { it.startsWith("list=") && it.length > "list=".length }
    }

    /**
     * True for a playlist link with no specific video attached -- a bare
     * /playlist?list=... page, as opposed to a /watch?v=...&list=... link
     * that's playing one particular video from inside a playlist. There's
     * no "this video" to speak of on a bare playlist link, so the Add
     * Download dialog skips the "Just this video" vs "Choose videos"
     * toggle for it and jumps straight to the picker list -- see
     * AddDownloadDialog's playlist-picker block.
     */
    fun isBareYoutubePlaylistLink(link: String): Boolean {
        if (!isYoutubePlaylistLink(link)) return false
        val uri = UrlUtils.lenientUri(link) ?: return false
        val query = uri.rawQuery ?: return false
        return query.split('&').none { it.startsWith("v=") && it.length > "v=".length }
    }

    fun needsYtDlp(link: String): Boolean =
        isYoutubeLink(link) || isInstagramLink(link) || isFacebookLink(link) ||
            isSocialVideoLink(link) || isHlsOrDashLink(link)

    /**
     * True for anything the "direct download" fast-path (the plain
     * Download button, skipping Prepare) can actually act on --
     * a generic downloadable URL/magnet/.torrent, or a link that needs
     * yt-dlp. False for share/fitgirl links (those need Prepare first,
     * handled separately) and for plain garbage text like "uu", which
     * used to sail through untouched and get "downloaded" as a literal
     * URL.
     */
    fun isSupportedDirectInput(link: String): Boolean =
        isGenericDownloadUrl(link) || needsYtDlp(link)

    /** Extracts the file id from a fuckingfast.co share URL, e.g. fuckingfast.co/f/abc123 -> abc123 */
    fun fileId(link: String): String {
        val uri = UrlUtils.lenientUri(link) ?: throw ResolutionError("Invalid URL: $link")
        if (uri.host !in SHARE_HOSTS) {
            throw ResolutionError("Unsupported FuckingFast URL: $link")
        }
        var path = uri.path.trim('/')
        path = if (path.startsWith("f/")) {
            path.removePrefix("f/").substringBefore('/')
        } else {
            path.substringBefore('/')
        }
        if (path.isEmpty() || !FILE_ID_PATTERN.matcher(path).matches()) {
            throw ResolutionError("Could not determine file id from: $link")
        }
        return path
    }

    /** Scans a fitgirl-repacks page for embedded fuckingfast.co share links. */
    fun extractFitgirlLinks(url: String, client: OkHttpClient): List<String> {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0")
            .build()

        val body = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ResolutionError("Could not read source page: HTTP ${response.code}")
            }
            response.body?.string() ?: ""
        }

        val candidates = LinkedHashSet<String>()

        val doc = Jsoup.parse(body)
        for (anchor in doc.select("a[href]")) {
            val href = anchor.attr("href").trim()
            if (href.isNotEmpty()) candidates.add(href)
        }

        val matcher = SHARE_LINK_PATTERN.matcher(body)
        while (matcher.find()) candidates.add(matcher.group())

        val unique = candidates
            .map { it.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}') }
            .filter { isShareLink(it) }
            .distinct()

        if (unique.isEmpty()) {
            throw ResolutionError("No FuckingFast share links were found on that page")
        }
        return unique
    }

    /** Expands a list of raw pasted links/pages into concrete fuckingfast links. */
    fun expandSources(links: List<String>, client: OkHttpClient): List<String> {
        val expanded = LinkedHashSet<String>()
        for (raw in links) {
            val link = raw.trim().trim('"').trim('\'')
            if (link.isEmpty()) continue
            val host = UrlUtils.lenientUri(link)?.host
            if (host in FITGIRL_HOSTS) {
                expanded.addAll(extractFitgirlLinks(link, client))
            } else {
                expanded.add(link)
            }
        }
        return expanded.toList()
    }
}
