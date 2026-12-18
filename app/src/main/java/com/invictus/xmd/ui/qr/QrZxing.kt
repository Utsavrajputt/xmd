package com.invictus.xmd.ui.qr

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.InvertedLuminanceSource
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer

/**
 * Pure-Java QR decoding (ZXing core), replacing ML Kit's bundled barcode model (~5 MB of
 * native code per ABI). QR only; ZXing finds QR codes at any rotation, so camera frames and
 * bitmaps are fed in as-is without rotating them first.
 */
internal object QrZxing {

    private val hardHints = mapOf<DecodeHintType, Any>(DecodeHintType.TRY_HARDER to true)

    /**
     * Decodes one luminance image. [tryHarder] is slower but finds smaller / noisier codes
     * (used for picked images); [tryInverted] also tries a light-on-dark copy.
     */
    fun decode(source: LuminanceSource, tryHarder: Boolean, tryInverted: Boolean): String? {
        decodeOnce(source, tryHarder)?.let { return it }
        return if (tryInverted) decodeOnce(InvertedLuminanceSource(source), tryHarder) else null
    }

    private fun decodeOnce(source: LuminanceSource, tryHarder: Boolean): String? {
        val reader = QRCodeReader()
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), if (tryHarder) hardHints else emptyMap<DecodeHintType, Any>())
                .text
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } catch (e: ReaderException) {
            null
        } finally {
            reader.reset()
        }
    }

    /** Camera frame: the Y (brightness) plane of a YUV_420_888 image is already a grey image. */
    fun decodeYPlane(buffer: ByteBuffer, rowStride: Int, width: Int, height: Int, tryInverted: Boolean = false): String? {
        val data = ByteArray(rowStride * height)
        // The last row of a plane can be shorter than a full stride, so never read past what's there.
        buffer.get(data, 0, minOf(buffer.remaining(), data.size))
        val source = PlanarYUVLuminanceSource(data, rowStride, height, 0, 0, width, height, false)
        return decode(source, tryHarder = false, tryInverted = tryInverted)
    }

    /** Picked image: packed ARGB pixels. */
    fun decodePixels(pixels: IntArray, width: Int, height: Int): String? =
        decode(RGBLuminanceSource(width, height, pixels), tryHarder = true, tryInverted = false)

    /** Same, but for a light-on-dark code. */
    fun decodePixelsInverted(pixels: IntArray, width: Int, height: Int): String? =
        decode(InvertedLuminanceSource(RGBLuminanceSource(width, height, pixels)), tryHarder = true, tryInverted = false)
}
