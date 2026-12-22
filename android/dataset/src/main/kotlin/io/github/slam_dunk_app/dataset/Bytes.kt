package io.github.slam_dunk_app.dataset

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A growable little-endian byte buffer. MCAP and CDR (as ROS 2 writes it) are both little-endian.
 * Reused across records to avoid garbage: [clear] keeps the capacity.
 */
class ByteSink(initialCapacity: Int = 1024) {
    var array: ByteArray = ByteArray(initialCapacity)
        private set

    var size: Int = 0
        private set

    fun clear() {
        size = 0
    }

    fun ensure(extra: Int) {
        val needed = size + extra
        if (needed <= array.size) return
        var capacity = array.size.coerceAtLeast(16)
        while (capacity < needed) {
            capacity = if (capacity > Int.MAX_VALUE / 2) Int.MAX_VALUE - 8 else capacity * 2
            require(capacity >= needed) { "buffer too large: $needed bytes" }
        }
        array = array.copyOf(capacity)
    }

    fun u8(v: Int) {
        ensure(1)
        array[size++] = v.toByte()
    }

    fun u16(v: Int) {
        ensure(2)
        array[size++] = v.toByte()
        array[size++] = (v ushr 8).toByte()
    }

    fun u32(v: Long) = i32(v.toInt())

    fun i32(v: Int) {
        ensure(4)
        array[size++] = v.toByte()
        array[size++] = (v ushr 8).toByte()
        array[size++] = (v ushr 16).toByte()
        array[size++] = (v ushr 24).toByte()
    }

    fun u64(v: Long) {
        ensure(8)
        var x = v
        repeat(8) {
            array[size++] = x.toByte()
            x = x ushr 8
        }
    }

    fun f64(v: Double) = u64(java.lang.Double.doubleToRawLongBits(v))

    fun f32(v: Float) = i32(java.lang.Float.floatToRawIntBits(v))

    fun bytes(src: ByteArray, offset: Int = 0, length: Int = src.size - offset) {
        ensure(length)
        System.arraycopy(src, offset, array, size, length)
        size += length
    }

    /** Overwrites 4 bytes at [at], for lengths known only after the content. */
    fun putI32At(at: Int, v: Int) {
        array[at] = v.toByte()
        array[at + 1] = (v ushr 8).toByte()
        array[at + 2] = (v ushr 16).toByte()
        array[at + 3] = (v ushr 24).toByte()
    }

    /** Overwrites 8 bytes at [at]. */
    fun putU64At(at: Int, v: Long) {
        var x = v
        for (i in 0 until 8) {
            array[at + i] = x.toByte()
            x = x ushr 8
        }
    }

    /** Reserves [n] bytes and returns their offset, to be filled in later. */
    fun skip(n: Int): Int {
        ensure(n)
        val at = size
        size += n
        return at
    }

    fun toByteArray(): ByteArray = array.copyOf(size)
}

/** Little-endian reads from a byte array, for parsing MCAP when recovering a file. */
class ByteReader(val array: ByteArray, var pos: Int = 0, val limit: Int = array.size) {
    private val buffer: ByteBuffer = ByteBuffer.wrap(array).order(ByteOrder.LITTLE_ENDIAN)

    val remaining: Int
        get() = limit - pos

    private fun need(n: Int) {
        if (n < 0 || pos + n > limit) throw McapFormatException("unexpected end of data")
    }

    fun u8(): Int {
        need(1)
        return array[pos++].toInt() and 0xff
    }

    fun u16(): Int {
        need(2)
        return (buffer.getShort(pos).toInt() and 0xffff).also { pos += 2 }
    }

    fun u32(): Long {
        need(4)
        return (buffer.getInt(pos).toLong() and 0xffffffffL).also { pos += 4 }
    }

    fun u64(): Long {
        need(8)
        return buffer.getLong(pos).also { pos += 8 }
    }

    fun string(): String {
        val n = u32().toInt()
        need(n)
        return String(array, pos, n, Charsets.UTF_8).also { pos += n }
    }

    fun bytes(n: Int): ByteArray {
        need(n)
        return array.copyOfRange(pos, pos + n).also { pos += n }
    }

    fun skip(n: Int) {
        need(n)
        pos += n
    }
}

class McapFormatException(message: String) : Exception(message)
