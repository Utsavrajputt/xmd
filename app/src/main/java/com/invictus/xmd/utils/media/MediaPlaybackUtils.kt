package com.invictus.xmd.utils.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.invictus.xmd.R
import com.invictus.xmd.utils.LinkParser

object MediaPlaybackUtils {

    /**
     * Dispatches a media URL (direct stream, HLS/DASH manifest, audio/video file,
     * or video sharing page) to an external media player app (e.g. VLC, MX Player, MPV, Just Player).
     *
     * Always goes through the system chooser -- even when the user already set a default player --
     * so a different app can be picked each time.
     *
     * [referer] / [userAgent] / [cookie] are best-effort: sent as the `headers` extra understood by
     * MX Player and its forks (Just Player, Next Player); players that don't read it just ignore it,
     * so hotlink-protected files may still fail there.
     */
    fun openMediaInExternalPlayer(
        context: Context,
        url: String,
        isAudioOnly: Boolean = false,
        referer: String? = null,
        userAgent: String? = null,
        cookie: String? = null,
        title: String? = null,
    ) {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return
        val uri = Uri.parse(trimmed)
        val isYt = LinkParser.isYoutubeLink(trimmed)
        val mime = when {
            isYt -> null
            trimmed.contains(".m3u8", ignoreCase = true) -> "application/x-mpegURL"
            trimmed.contains(".mpd", ignoreCase = true) -> "application/dash+xml"
            isAudioOnly || trimmed.contains(".mp3", ignoreCase = true) || trimmed.contains(".m4a", ignoreCase = true) ||
                trimmed.contains(".aac", ignoreCase = true) || trimmed.contains(".flac", ignoreCase = true) ||
                trimmed.contains(".wav", ignoreCase = true) || trimmed.contains(".ogg", ignoreCase = true) ||
                trimmed.contains(".opus", ignoreCase = true) -> "audio/*"
            else -> "video/*"
        }
        val headers = buildList {
            referer?.takeIf { it.isNotBlank() }?.let { add("Referer"); add(it) }
            userAgent?.takeIf { it.isNotBlank() }?.let { add("User-Agent"); add(it) }
            cookie?.takeIf { it.isNotBlank() }?.let { add("Cookie"); add(it) }
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            if (mime != null) {
                setDataAndType(uri, mime)
            } else {
                data = uri
            }
            if (headers.isNotEmpty()) putExtra("headers", headers.toTypedArray())
            title?.takeIf { it.isNotBlank() }?.let { putExtra("title", it) }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(
                Intent.createChooser(intent, context.getString(R.string.play_external_chooser_title))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Toast.makeText(context, R.string.no_player_found, Toast.LENGTH_SHORT).show()
        }
    }
}
