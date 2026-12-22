package io.github.slam_dunk_app.slamdunk.recording

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import io.github.slam_dunk_app.dataset.JpegEncoder
import java.io.OutputStream

/**
 * JPEG through Android's own encoder (libjpeg-turbo, native), which takes YUV images only. The
 * grayscale image becomes the luma of an NV21 image whose colour is neutral, so the JPEG is YCbCr
 * with neutral colour: about 5 % larger than a grayscale one, and its luma is the image exactly
 * (docs/dataset-format.md, "/camera/image_raw/compressed"). Native code keeps it fast enough for
 * weaker phones; a JPEG encoder in Kotlin would be several times slower.
 *
 * One per recording: it reuses its buffer, so it's for the dataset writer's thread only.
 */
class AndroidJpeg : JpegEncoder {
    private var nv21 = ByteArray(0)
    private var size = 0 to 0

    override fun encode(src: ByteArray, offset: Int, rowStride: Int, width: Int, height: Int, quality: Int, out: OutputStream) {
        // NV21: the luma, then rows of interleaved V and U at half resolution.
        val chromaStride = width + (width and 1)
        if (size != width to height) {
            size = width to height
            nv21 = ByteArray(width * height + chromaStride * ((height + 1) / 2))
            nv21.fill(NEUTRAL, width * height, nv21.size)
        }
        if (rowStride == width) {
            System.arraycopy(src, offset, nv21, 0, width * height)
        } else {
            for (y in 0 until height) System.arraycopy(src, offset + y * rowStride, nv21, y * width, width)
        }
        val ok = YuvImage(nv21, ImageFormat.NV21, width, height, intArrayOf(width, chromaStride))
            .compressToJpeg(Rect(0, 0, width, height), quality, out)
        check(ok) { "JPEG encoding failed" }
    }

    private companion object {
        /** Colour difference 0: no colour. */
        const val NEUTRAL: Byte = 0x80.toByte()
    }
}
