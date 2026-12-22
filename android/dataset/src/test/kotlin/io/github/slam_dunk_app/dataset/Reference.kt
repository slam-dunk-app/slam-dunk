package io.github.slam_dunk_app.dataset

import com.github.luben.zstd.Zstd
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assumptions.assumeTrue

/** zstd through zstd-jni, as the app uses it. */
object ZstdCompression : Compression {
    override val name = "zstd"

    override fun compress(src: ByteArray, length: Int): ByteArray {
        val dst = ByteArray(Zstd.compressBound(length.toLong()).toInt())
        val n = Zstd.compressByteArray(dst, 0, dst.size, src, 0, length, 1)
        return dst.copyOf(n.toInt())
    }

    override fun decompress(src: ByteArray, uncompressedSize: Int): ByteArray = Zstd.decompress(src, uncompressedSize)
}

/** Runs the Python reference tools (check-dataset, the official MCAP reader) on a dataset. */
object Reference {
    private val repoRoot = File(System.getProperty("slamdunk.repoRoot") ?: "../..")

    private val uv: String? by lazy {
        System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, "uv") }.firstOrNull { it.canExecute() }?.path
    }

    fun requireTools() = assumeTrue(uv != null, "uv not installed: skipping the reference check")

    /** The verifier's JSON output and its exit code. */
    fun verify(dataset: File): Pair<String, Int> {
        requireTools()
        val script = File("src/test/python/verify.py").absoluteFile
        return run(listOf(uv!!, "run", "--quiet", "--project", repoRoot.path, "--with", "mcap", "python", script.path, dataset.absolutePath))
    }

    fun python(code: String, vararg args: String): Pair<String, Int> {
        requireTools()
        return run(listOf(uv!!, "run", "--quiet", "--project", repoRoot.path, "python", "-c", code) + args)
    }

    private fun run(command: List<String>): Pair<String, Int> {
        val process = ProcessBuilder(command).directory(repoRoot).redirectErrorStream(false).start()
        val stdout = process.inputStream.bufferedReader().readText()
        val stderr = process.errorStream.bufferedReader().readText()
        check(process.waitFor(5, TimeUnit.MINUTES)) { "timed out" }
        if (stdout.isBlank()) error("no output from $command:\n$stderr")
        return stdout to process.exitValue()
    }
}

/** Minimal JSON field access for test assertions. */
fun String.jsonHas(fragment: String) = replace(" ", "").contains(fragment.replace(" ", ""))

/** A grayscale JPEG encoder from the JDK (javax.imageio), standing in for Android's in tests. */
object ImageIoJpeg : JpegEncoder {
    override fun encode(src: ByteArray, offset: Int, rowStride: Int, width: Int, height: Int, quality: Int, out: java.io.OutputStream) {
        val image = java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
        val pixels = (image.raster.dataBuffer as java.awt.image.DataBufferByte).data
        for (y in 0 until height) System.arraycopy(src, offset + y * rowStride, pixels, y * width, width)
        val writer = javax.imageio.ImageIO.getImageWritersByFormatName("jpeg").next()
        val param = writer.defaultWriteParam.apply {
            compressionMode = javax.imageio.ImageWriteParam.MODE_EXPLICIT
            compressionQuality = quality / 100f
        }
        javax.imageio.ImageIO.createImageOutputStream(out).use { stream ->
            writer.output = stream
            writer.write(null, javax.imageio.IIOImage(image, null, null), param)
        }
        writer.dispose()
    }
}
