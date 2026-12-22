package io.github.slam_dunk_app.dataset

import java.io.OutputStream

/** How a dataset stores its images (docs/dataset-format.md, "Images"). */
sealed interface Images {
    /** As the camera delivered them, on /camera/image_raw. Large. */
    data object Lossless : Images

    /** JPEG of [quality] (1–100), on /camera/image_raw/compressed, encoded by [encoder]. */
    class Jpeg(val quality: Int, val encoder: JpegEncoder) : Images {
        init {
            require(quality in 1..100) { "JPEG quality is 1-100" }
        }

        override fun toString() = "JPEG of quality $quality"
    }
}

/**
 * Encodes 8-bit grayscale images as JPEG. The JPEG is either grayscale or YCbCr with neutral colour
 * (docs/dataset-format.md, "/camera/image_raw/compressed"). The app uses Android's encoder; this
 * module stays free of Android.
 */
fun interface JpegEncoder {
    /** Writes the JPEG of [height] rows of [width] bytes, [rowStride] apart in [src], to [out]. */
    fun encode(src: ByteArray, offset: Int, rowStride: Int, width: Int, height: Int, quality: Int, out: OutputStream)
}

/** CompressedImage.format of a JPEG of a mono8 image, as ROS's image_transport names it. */
const val JPEG_FORMAT = "mono8; jpeg compressed mono8"

/** An output stream whose bytes can be read without copying them; reused from image to image. */
internal class JpegBuffer : OutputStream() {
    var bytes = ByteArray(256 * 1024)
        private set
    var size = 0
        private set

    fun reset() {
        size = 0
    }

    override fun write(b: Int) {
        grow(1)
        bytes[size++] = b.toByte()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        grow(len)
        System.arraycopy(b, off, bytes, size, len)
        size += len
    }

    private fun grow(extra: Int) {
        if (size + extra > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + extra))
    }
}
