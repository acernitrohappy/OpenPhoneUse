package com.phoneuse.pc

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import java.nio.ByteBuffer

/**
 * GOLOS K79: one camera frame's brightness in, the QR code's text out (ZXing core, Apache-2.0). Plain JVM code, so
 * the unit tests read ГОЛОС ПК's own QR codes through exactly what the camera screen uses. Not thread-safe: one
 * reader per camera thread. Nothing read is logged.
 */
class QrFrameReader {
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                // The bridge's console draws the code light on dark.
                DecodeHintType.ALSO_INVERTED to true,
                DecodeHintType.CHARACTER_SET to "UTF-8",
            ),
        )
    }

    /** [luma]: [width]×[height] bytes, one per pixel, row after row. Null when the frame holds no readable code. */
    fun read(luma: ByteArray, width: Int, height: Int): String? = try {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)))).text
    } catch (e: ReaderException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    } finally {
        reader.reset()
    }

    companion object {
        /**
         * The Y plane of a YUV_420_888 frame as [width]×[height] bytes: rows padded to [rowStride], pixels
         * [pixelStride] apart; the last row may be shorter than the stride.
         */
        fun luma(buf: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): ByteArray {
            val out = ByteArray(width * height)
            if (pixelStride == 1 && rowStride == width) {
                buf.get(out, 0, minOf(out.size, buf.remaining()))
                return out
            }
            val start = buf.position()
            val row = ByteArray(rowStride)
            for (line in 0 until height) {
                if (start + line * rowStride >= buf.limit()) break
                buf.position(start + line * rowStride)
                val n = minOf(rowStride, buf.remaining())
                buf.get(row, 0, n)
                for (x in 0 until width) {
                    val i = x * pixelStride
                    if (i < n) out[line * width + x] = row[i]
                }
            }
            return out
        }
    }
}
