package com.invictus.xmd.share.server

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * Small JPEG previews for the web UI. Thumbnails are re-encoded from pixels, so no EXIF
 * (GPS, camera, owner) survives. They are cached in the app cache folder and wiped when the
 * server stops. At most two are decoded at once to keep memory use low.
 */
class ThumbnailProvider(private val cacheDir: File) {
    private val gate = Semaphore(2)

    /** JPEG bytes for [file], or null when the type has no preview or decoding failed. */
    suspend fun get(relPath: String, file: File, modified: Long, mime: String?): ByteArray? {
        val kind = kindOf(mime) ?: return null
        val cached = File(cacheDir, key(relPath, file.length(), modified) + ".jpg")
        if (cached.isFile) return runCatching { cached.readBytes() }.getOrNull()

        return gate.withPermit {
            withContext(Dispatchers.IO) {
                val decoded: Bitmap? = try {
                    when (kind) {
                        Kind.IMAGE -> decodeImage(file)
                        Kind.VIDEO -> decodeVideo(file)
                        Kind.AUDIO -> decodeCover(file)
                    }
                } catch (e: Throwable) { // OutOfMemoryError included: no preview is better than a crash
                    null
                }
                if (decoded == null) return@withContext null
                val bmp: Bitmap = decoded
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                bmp.recycle()
                val bytes = out.toByteArray()
                runCatching {
                    cacheDir.mkdirs()
                    if (totalSize() > MAX_CACHE_BYTES) clear()
                    cached.writeBytes(bytes)
                }
                bytes
            }
        }
    }

    fun clear() {
        cacheDir.listFiles()?.forEach { it.delete() }
    }

    private fun totalSize(): Long = cacheDir.listFiles()?.sumOf { it.length() } ?: 0L

    private enum class Kind { IMAGE, VIDEO, AUDIO }

    private fun kindOf(mime: String?): Kind? = when {
        mime == null -> null
        mime.equals("image/svg+xml", ignoreCase = true) -> null // scriptable, never decoded
        mime.startsWith("image/") -> Kind.IMAGE
        mime.startsWith("video/") -> Kind.VIDEO
        mime.startsWith("audio/") -> Kind.AUDIO
        else -> null
    }

    private fun decodeImage(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= SIZE && bounds.outHeight / (sample * 2) >= SIZE) sample *= 2
        val raw = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val rotation = when (
            runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
        ) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        return fit(raw, rotation)
    }

    private fun decodeVideo(file: File): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.path)
            val frame = if (Build.VERSION.SDK_INT >= 27) {
                r.getScaledFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIZE, SIZE)
            } else {
                r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: r.getFrameAtTime(0L)
            frame?.let { fit(it, 0f) }
        } finally {
            runCatching { r.release() }
        }
    }

    private fun decodeCover(file: File): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.path)
            val art = r.embeddedPicture ?: return null
            val raw = BitmapFactory.decodeByteArray(art, 0, art.size) ?: return null
            fit(raw, 0f)
        } finally {
            runCatching { r.release() }
        }
    }

    /** Scales so the longest side is [SIZE] (never up) and applies [rotation]; recycles the input when it makes a copy. */
    private fun fit(src: Bitmap, rotation: Float): Bitmap {
        val scale = minOf(1f, SIZE.toFloat() / maxOf(src.width, src.height))
        if (scale == 1f && rotation == 0f) return src
        val m = Matrix().apply { postScale(scale, scale); if (rotation != 0f) postRotate(rotation) }
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        if (out !== src) src.recycle()
        return out
    }

    private fun key(path: String, size: Long, modified: Long): String =
        MessageDigest.getInstance("SHA-256").digest("$path|$size|$modified".toByteArray())
            .joinToString("") { "%02x".format(it) }.take(40)

    companion object {
        private const val SIZE = 320
        private const val MAX_CACHE_BYTES = 40L * 1024 * 1024
    }
}
