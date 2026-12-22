package io.github.slam_dunk_app.dataset

import java.io.File
import java.io.RandomAccessFile

/**
 * Restores an MCAP file written by [McapWriter] whose writer never finished, e.g. because the
 * process was killed while recording.
 *
 * Keeps every chunk that reached the disk complete with its message indexes and drops the rest.
 * Then it makes the file follow the dataset format again: images (and their metadata) later than
 * the last IMU sample are dropped, so the IMU still covers every image. Finally it writes the
 * summary and footer.
 */
object McapRecovery {
    class Result(
        val counts: Map<Topic, Long>,
        val startTime: Long,
        val endTime: Long,
        /** Messages that were in complete chunks but had to go (images after the last IMU sample). */
        val dropped: Int,
    )

    private class Message(val channel: Int, val time: Long, val offset: Int, val length: Int)

    private class ParsedChunk(
        val offset: Long,
        val end: Long,
        val info: ChunkInfo,
        val messages: List<Message>,
    )

    /** True if [file] ends with a footer and the closing magic, i.e. the writer finished. */
    fun isComplete(file: File): Boolean {
        if (file.length() < MAGIC.size * 2 + 9 + 20) return false
        RandomAccessFile(file, "r").use { raf ->
            val tail = ByteArray(MAGIC.size)
            raf.seek(file.length() - MAGIC.size)
            raf.readFully(tail)
            if (!tail.contentEquals(MAGIC)) return false
            raf.seek(file.length() - MAGIC.size - 29)
            return raf.read() == Op.FOOTER
        }
    }

    /**
     * Repairs [file] in place. [metadata] gives the Metadata records to write (rosbag2's), from the
     * final message counts and time range. Returns null if nothing could be kept: then the file is
     * left as it was, and the caller should delete the recording.
     */
    fun recover(
        file: File,
        compression: Compression,
        metadata: (counts: Map<Topic, Long>, start: Long, end: Long) -> List<Pair<String, Map<String, String>>>,
    ): Result? {
        RandomAccessFile(file, "rw").use { raf ->
            val size = raf.length()
            val magic = ByteArray(MAGIC.size)
            if (size < MAGIC.size) return null
            raf.readFully(magic)
            if (!magic.contentEquals(MAGIC)) throw McapFormatException("not an MCAP file")

            val topics = HashMap<Int, Topic>()
            val chunks = ArrayList<ParsedChunk>()
            var pos = MAGIC.size.toLong()
            val head = ByteArray(9)

            fun recordAt(at: Long): Pair<Int, Long>? {
                if (at + 9 > size) return null
                raf.seek(at)
                raf.readFully(head)
                val r = ByteReader(head)
                val op = r.u8()
                val length = r.u64()
                if (length < 0 || at + 9 + length > size) return null
                return op to length
            }

            scan@ while (true) {
                val (op, length) = recordAt(pos) ?: break
                when (op) {
                    Op.HEADER -> pos += 9 + length
                    Op.CHUNK -> {
                        val body = ByteArray(length.toInt())
                        raf.readFully(body)
                        val chunk = parseChunk(body, compression, topics) ?: break@scan
                        // The message indexes that follow must cover every channel in the chunk.
                        var next = pos + 9 + length
                        val indexOffsets = LinkedHashMap<Int, Long>()
                        while (true) {
                            val (nextOp, nextLength) = recordAt(next) ?: break
                            if (nextOp != Op.MESSAGE_INDEX) break
                            val channel = ByteReader(ByteArray(2).also { raf.readFully(it) }).u16()
                            indexOffsets[channel] = next
                            next += 9 + nextLength
                        }
                        val channels = chunk.second.map { it.channel }.toSet()
                        if (!indexOffsets.keys.containsAll(channels)) break@scan
                        val info = chunk.first
                        val indexStart = pos + 9 + length
                        chunks += ParsedChunk(
                            pos, next,
                            ChunkInfo(
                                info.startTime, info.endTime, pos, 9 + length, indexOffsets,
                                next - indexStart, info.compression, info.compressedSize, info.uncompressedSize,
                            ),
                            chunk.second,
                        )
                        pos = next
                    }
                    // Anything else means the writer got as far as finishing: rewrite the tail.
                    else -> break@scan
                }
            }
            if (chunks.isEmpty()) return null

            // Images and their metadata must not outlast the IMU.
            val imu = topics.entries.firstOrNull { it.value == Topic.IMU }?.key
            val lastImu = if (imu == null) Long.MAX_VALUE else chunks.flatMap { it.messages }.filter { it.channel == imu }.maxOfOrNull { it.time } ?: Long.MIN_VALUE
            fun outlasts(m: Message) =
                m.time > lastImu && topics[m.channel].let { it == Topic.IMAGE || it == Topic.COMPRESSED_IMAGE || it == Topic.FRAME_METADATA }
            val firstBad = chunks.indexOfFirst { c -> c.messages.any(::outlasts) }

            val kept = ArrayList<ChunkInfo>()
            val counts = HashMap<Int, Long>()
            var dropped = 0
            var start = Long.MAX_VALUE
            var end = Long.MIN_VALUE
            fun count(m: Message) {
                counts.merge(m.channel, 1L, Long::plus)
                start = minOf(start, m.time)
                end = maxOf(end, m.time)
            }
            val goodChunks = if (firstBad < 0) chunks else chunks.subList(0, firstBad)
            for (c in goodChunks) {
                kept += c.info
                c.messages.forEach(::count)
            }
            // Rebuild the affected chunks without those messages (read them before truncating).
            class Rebuilt(val records: ByteSink, val start: Long, val end: Long, val indexes: Map<Int, IndexList>)
            val rebuilt = ArrayList<Rebuilt>()
            if (firstBad >= 0) {
                for (c in chunks.subList(firstBad, chunks.size)) {
                    val records = readRecords(raf, c, compression)
                    val out = ByteSink(records.size)
                    val indexes = HashMap<Int, IndexList>()
                    var cStart = Long.MAX_VALUE
                    var cEnd = Long.MIN_VALUE
                    val r = ByteReader(records)
                    val byOffset = c.messages.associateBy { it.offset }
                    while (r.remaining >= 9) {
                        val at = r.pos
                        r.u8()
                        val length = r.u64().toInt()
                        r.skip(length)
                        val m = byOffset[at]
                        if (m != null && outlasts(m)) {
                            dropped++
                            continue
                        }
                        val newOffset = out.size.toLong()
                        out.bytes(records, at, 9 + length)
                        if (m != null) {
                            indexes.getOrPut(m.channel, ::IndexList).add(m.time, newOffset)
                            cStart = minOf(cStart, m.time)
                            cEnd = maxOf(cEnd, m.time)
                            count(m)
                        }
                    }
                    if (out.size == 0) continue
                    if (cStart > cEnd) {
                        cStart = 0
                        cEnd = 0
                    }
                    rebuilt += Rebuilt(out, cStart, cEnd, indexes)
                }
            }

            var writeAt = goodChunks.lastOrNull()?.end ?: chunks.first().offset
            raf.setLength(writeAt)
            raf.seek(writeAt)
            val write: (ByteArray, Int) -> Unit = { b, n -> raf.write(b, 0, n); writeAt += n }
            for (b in rebuilt) kept += emitChunk(b.records, b.start, b.end, b.indexes, compression, writeAt, write)
            if (counts.isEmpty()) return null

            val byTopic = topics.entries.associate { (id, topic) -> topic to (counts[id] ?: 0L) }
            val summary = McapWriter.Summary(
                schemas = topics.entries.sortedBy { it.key }.map { it.key to it.value },
                chunks = kept,
                counts = counts,
                metadata = metadata(byTopic, start, end),
                startTime = start,
                endTime = end,
            )
            McapWriter.writeTail(summary, writeAt, write)
            raf.fd.sync()
            return Result(byTopic, start, end, dropped)
        }
    }

    private fun readRecords(raf: RandomAccessFile, c: ParsedChunk, compression: Compression): ByteArray {
        raf.seek(c.offset + 9)
        val body = ByteArray((c.info.length - 9).toInt())
        raf.readFully(body)
        return decompressChunk(body, compression).first
    }

    /** Returns the uncompressed records and the chunk's header fields. */
    private fun decompressChunk(body: ByteArray, compression: Compression): Pair<ByteArray, ChunkInfo> {
        val r = ByteReader(body)
        val start = r.u64()
        val end = r.u64()
        val uncompressedSize = r.u64()
        r.u32() // CRC
        val name = r.string()
        val compressedSize = r.u64()
        val data = r.bytes(compressedSize.toInt())
        val records = when (name) {
            "" -> data
            compression.name -> compression.decompress(data, uncompressedSize.toInt())
            else -> throw McapFormatException("unsupported compression \"$name\"")
        }
        if (records.size.toLong() != uncompressedSize) throw McapFormatException("chunk size mismatch")
        return records to ChunkInfo(start, end, 0, 0, emptyMap(), 0, name, compressedSize, uncompressedSize)
    }

    /** Decompresses and parses one chunk; returns null if it's damaged. */
    private fun parseChunk(
        body: ByteArray,
        compression: Compression,
        topics: MutableMap<Int, Topic>,
    ): Pair<ChunkInfo, List<Message>>? = try {
        val (records, info) = decompressChunk(body, compression)
        val messages = ArrayList<Message>()
        val r = ByteReader(records)
        while (r.remaining > 0) {
            val at = r.pos
            val op = r.u8()
            val length = r.u64().toInt()
            val end = r.pos + length
            when (op) {
                Op.CHANNEL -> {
                    val id = r.u16()
                    r.u16()
                    val topic = Topic.byTopic(r.string()) ?: throw McapFormatException("unknown topic")
                    topics[id] = topic
                }
                Op.MESSAGE -> {
                    val channel = r.u16()
                    r.u32()
                    val time = r.u64()
                    if (channel !in topics) throw McapFormatException("message before its channel")
                    messages += Message(channel, time, at, 9 + length)
                }
            }
            r.pos = end
        }
        info to messages
    } catch (e: McapFormatException) {
        null
    } catch (e: RuntimeException) {
        // Decompression of a damaged chunk.
        null
    }
}
