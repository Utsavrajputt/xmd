package com.invictus.xmd.ui.qr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Finds a QR code in a picked image. One pass is rarely enough for screenshots and photos, so
 * it tries, in order: the image at up to 4096px, a 2048px and a 1024px downscale (huge
 * modules decode better once shrunk), and a colour-inverted copy (light-on-dark codes).
 * Stops at the first hit. Decoding is ZXing ([QrZxing]), which finds codes at any rotation,
 * so EXIF orientation doesn't matter.
 */
internal object QrImageDecoder {

    suspend fun decode(context: Context, uri: Uri): String? = withContext(Dispatchers.Default) {
        decodeScaled(context, uri, 4096, invert = false)
            ?: decodeScaled(context, uri, 2048, invert = false)
            ?: decodeScaled(context, uri, 1024, invert = false)
            ?: decodeScaled(context, uri, 2048, invert = true)
    }

    private fun decodeScaled(context: Context, uri: Uri, maxSide: Int, invert: Boolean): String? {
        val bitmap = runCatching { loadBitmap(context, uri, maxSide) }.getOrNull() ?: return null
        return try {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            if (invert) QrZxing.decodePixelsInverted(pixels, w, h) else QrZxing.decodePixels(pixels, w, h)
        } catch (e: Throwable) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    private fun loadBitmap(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }
}
