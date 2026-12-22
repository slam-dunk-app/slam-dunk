package io.github.slam_dunk_app.dataset

import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.io.OutputStream
import java.util.Calendar
import java.util.zip.CRC32

/**
 * Writes a zip of files without compression ("stored"): the bag is compressed already, so
 * compressing again would only cost time. Uses Zip64 throughout, since recordings can exceed 4 GB,
 * and UTF-8 names. Every common unzip tool reads it.
 */
object StoredZip {
    /** A file in the zip: its name there, its size and time, and how to read it from the start. */
    class Entry(val name: String, val size: Long, val lastModified: Long, val open: () -> InputStream) {
        constructor(name: String, file: File) : this(name, file.length(), file.lastModified(), { file.inputStream() })
    }

    /**
     * Entries whose files are opened now and stay open until [close]. An open file stays readable
     * when it's deleted or moved, so a zip written from these is complete whatever happens to the
     * folder meanwhile.
     */
    class Pinned(val entries: List<Entry>, private val files: List<RandomAccessFile>) : Closeable {
        override fun close() = files.forEach { runCatching { it.close() } }
    }

    private fun pin(entries: List<Entry>, files: List<File>): Pinned {
        val opened = ArrayList<RandomAccessFile>()
        try {
            val pinned = entries.zip(files) { e, f ->
                val raf = RandomAccessFile(f, "r").also { opened += it }
                val channel = raf.channel
                Entry(e.name, raf.length(), e.lastModified) {
                    channel.position(0)
                    // Reading starts over each time; closing the stream leaves the file open.
                    object : FilterInputStream(Channels.newInputStream(channel)) {
                        override fun close() {}
                    }
                }
            }
            return Pinned(pinned, opened)
        } catch (e: Exception) {
            opened.forEach { runCatching { it.close() } }
            throw e
        }
    }

    /** [datasetEntries] of [dir], pinned. */
    fun pinDataset(dir: File): Pinned {
        val files = datasetFiles(dir)
        return pin(files.map { Entry(entryName(dir, it), it) }, files)
    }

    private const val VERSION = 45 // 4.5: Zip64
    private const val FLAG_UTF8 = 0x0800
    private const val ZIP64_EXTRA_LOCAL = 4 + 16
    private const val ZIP64_EXTRA_CENTRAL = 4 + 24

    /** The exact size of the zip of [entries], to check free space before writing it. */
    fun size(entries: List<Entry>): Long {
        var size = 0L
        var central = 0L
        for (e in entries) {
            val name = e.name.toByteArray(Charsets.UTF_8).size
            size += 30 + name + ZIP64_EXTRA_LOCAL + e.size
            central += 46 + name + ZIP64_EXTRA_CENTRAL
        }
        return size + central + 56 + 20 + 22
    }

    /**
     * Writes the zip to [out] (not closed). Reads each file twice: once for its checksum, which
     * the local header needs, and once to copy it. [progress] gets the bytes written so far.
     */
    fun write(out: OutputStream, entries: List<Entry>, progress: (Long) -> Unit = {}) {
        val sink = ByteSink(4096)
        var position = 0L
        val buffer = ByteArray(1 shl 20)
        fun flush() {
            out.write(sink.array, 0, sink.size)
            position += sink.size
            sink.clear()
        }

        class Written(val name: ByteArray, val crc: Long, val size: Long, val offset: Long, val time: Int, val date: Int)
        val written = ArrayList<Written>()
        for (e in entries) {
            val name = e.name.toByteArray(Charsets.UTF_8)
            val crc = CRC32()
            e.open().use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    crc.update(buffer, 0, n)
                }
            }
            val size = e.size
            val (time, date) = dosTime(e.lastModified)
            val offset = position
            sink.i32(0x04034b50)
            sink.u16(VERSION)
            sink.u16(FLAG_UTF8)
            sink.u16(0) // stored
            sink.u16(time)
            sink.u16(date)
            sink.u32(crc.value)
            sink.i32(-1) // sizes in the Zip64 extra field
            sink.i32(-1)
            sink.u16(name.size)
            sink.u16(ZIP64_EXTRA_LOCAL)
            sink.bytes(name)
            sink.u16(0x0001)
            sink.u16(16)
            sink.u64(size)
            sink.u64(size)
            flush()
            var copied = 0L
            e.open().use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    copied += n
                    position += n
                    progress(position)
                }
            }
            check(copied == size) { "${e.name} changed while zipping" }
            written += Written(name, crc.value, size, offset, time, date)
        }

        val centralStart = position
        for (w in written) {
            sink.i32(0x02014b50)
            sink.u16(VERSION or (3 shl 8)) // made by: Unix
            sink.u16(VERSION)
            sink.u16(FLAG_UTF8)
            sink.u16(0)
            sink.u16(w.time)
            sink.u16(w.date)
            sink.u32(w.crc)
            sink.i32(-1)
            sink.i32(-1)
            sink.u16(w.name.size)
            sink.u16(ZIP64_EXTRA_CENTRAL)
            sink.u16(0) // comment
            sink.u16(0) // disk
            sink.u16(0) // internal attributes
            sink.i32(0b1_000_000_110_100_100 shl 16) // regular file, rw-r--r--
            sink.i32(-1) // offset in the Zip64 extra field
            sink.bytes(w.name)
            sink.u16(0x0001)
            sink.u16(24)
            sink.u64(w.size)
            sink.u64(w.size)
            sink.u64(w.offset)
        }
        flush()
        val centralSize = position - centralStart

        val zip64End = position
        sink.i32(0x06064b50)
        sink.u64(44)
        sink.u16(VERSION or (3 shl 8))
        sink.u16(VERSION)
        sink.i32(0)
        sink.i32(0)
        sink.u64(written.size.toLong())
        sink.u64(written.size.toLong())
        sink.u64(centralSize)
        sink.u64(centralStart)
        sink.i32(0x07064b50)
        sink.i32(0)
        sink.u64(zip64End)
        sink.i32(1)
        sink.i32(0x06054b50)
        sink.u16(0)
        sink.u16(0)
        sink.u16(0xffff)
        sink.u16(0xffff)
        sink.i32(-1)
        sink.i32(-1)
        sink.u16(0)
        flush()
        out.flush()
    }

    private fun dosTime(millis: Long): Pair<Int, Int> {
        val c = Calendar.getInstance().apply { timeInMillis = millis }
        val year = (c.get(Calendar.YEAR) - 1980).coerceIn(0, 127)
        val time = (c.get(Calendar.HOUR_OF_DAY) shl 11) or (c.get(Calendar.MINUTE) shl 5) or (c.get(Calendar.SECOND) / 2)
        val date = (year shl 9) or ((c.get(Calendar.MONTH) + 1) shl 5) or c.get(Calendar.DAY_OF_MONTH)
        return time to date
    }

    /** The entries of a dataset directory, under a top-level folder named like the dataset. */
    fun datasetEntries(dir: File): List<Entry> = datasetFiles(dir).map { Entry(entryName(dir, it), it) }

    private fun datasetFiles(dir: File): List<File> =
        dir.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }.sortedBy { it.relativeTo(dir).path }.toList()

    private fun entryName(dir: File, file: File) = "${dir.name}/${file.relativeTo(dir).invariantSeparatorsPath}"
}
