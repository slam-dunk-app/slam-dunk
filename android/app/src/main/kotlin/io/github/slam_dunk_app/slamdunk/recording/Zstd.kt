package io.github.slam_dunk_app.slamdunk.recording

import io.github.slam_dunk_app.dataset.Compression
import com.github.luben.zstd.Zstd

/**
 * zstd for the bag's chunks, as the dataset format recommends. Level 1: images compress to about
 * half either way, and higher levels cost CPU time the phone needs for recording.
 */
object ZstdCompression : Compression {
    override val name = "zstd"

    private val buffers = ThreadLocal<ByteArray>()

    override fun compress(src: ByteArray, length: Int): ByteArray {
        val bound = Zstd.compressBound(length.toLong()).toInt()
        val dst = buffers.get()?.takeIf { it.size >= bound } ?: ByteArray(bound).also(buffers::set)
        val n = Zstd.compressByteArray(dst, 0, dst.size, src, 0, length, 1)
        check(!Zstd.isError(n)) { Zstd.getErrorName(n) }
        return dst.copyOf(n.toInt())
    }

    override fun decompress(src: ByteArray, uncompressedSize: Int): ByteArray = Zstd.decompress(src, uncompressedSize)
}
