package io.github.slam_dunk_app.dataset

import java.io.OutputStream
import java.util.zip.CRC32

/** Chunk compression. The app uses zstd (as the format recommends); tests can use either. */
interface Compression {
    /** As MCAP names it: "zstd", "lz4" or "" for none. */
    val name: String

    fun compress(src: ByteArray, length: Int): ByteArray

    fun decompress(src: ByteArray, uncompressedSize: Int): ByteArray

    object None : Compression {
        override val name = ""

        override fun compress(src: ByteArray, length: Int) = src.copyOf(length)

        override fun decompress(src: ByteArray, uncompressedSize: Int) = src
    }
}

/** MCAP record opcodes (https://mcap.dev/spec). */
internal object Op {
    const val HEADER = 0x01
    const val FOOTER = 0x02
    const val SCHEMA = 0x03
    const val CHANNEL = 0x04
    const val MESSAGE = 0x05
    const val CHUNK = 0x06
    const val MESSAGE_INDEX = 0x07
    const val CHUNK_INDEX = 0x08
    const val STATISTICS = 0x0B
    const val METADATA = 0x0C
    const val METADATA_INDEX = 0x0D
    const val SUMMARY_OFFSET = 0x0E
    const val DATA_END = 0x0F
}

internal val MAGIC = byteArrayOf(0x89.toByte(), 'M'.code.toByte(), 'C'.code.toByte(), 'A'.code.toByte(), 'P'.code.toByte(), '0'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())

/** What the summary needs to know about one chunk. */
internal class ChunkInfo(
    val startTime: Long,
    val endTime: Long,
    val offset: Long,
    val length: Long,
    val messageIndexOffsets: Map<Int, Long>,
    val messageIndexLength: Long,
    val compression: String,
    val compressedSize: Long,
    val uncompressedSize: Long,
)

/** Growable list of (time, offset) pairs, for one channel's message index in the current chunk. */
internal class IndexList {
    var data = LongArray(64)
    var size = 0

    fun add(time: Long, offset: Long) {
        if (size + 2 > data.size) data = data.copyOf(data.size * 2)
        data[size++] = time
        data[size++] = offset
    }
}

/**
 * Writes an MCAP file with the "ros2" profile, the way rosbag2's MCAP storage plugin does: messages
 * in compressed chunks, each followed by its message indexes, and a summary at the end with schemas,
 * channels, statistics and chunk indexes, so readers can seek.
 *
 * Schemas and channels are written when their topic gets its first message, so a topic appears in
 * the file only if it has messages. Messages should come in timestamp order.
 *
 * The chunk in progress is kept in memory; everything before it is on disk. If the process dies,
 * [McapRecovery] can restore a valid file from what reached the disk.
 */
class McapWriter(
    private val out: OutputStream,
    private val compression: Compression,
    private val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    library: String,
) : AutoCloseable {
    private var position = 0L
    private val record = ByteSink(256)
    private val chunk = ByteSink(chunkSize + chunkSize / 4)
    private var chunkStart = Long.MAX_VALUE
    private var chunkEnd = Long.MIN_VALUE
    private val chunkIndexes = HashMap<Int, IndexList>()
    private val chunks = ArrayList<ChunkInfo>()
    private val channels = LinkedHashMap<Topic, Int>()
    private val sequences = HashMap<Int, Long>()
    private val counts = LinkedHashMap<Int, Long>()
    private val metadata = ArrayList<Pair<String, Map<String, String>>>()
    private var startTime = Long.MAX_VALUE
    private var endTime = Long.MIN_VALUE
    private var closed = false

    /** Bytes written to the output so far (not counting the chunk in memory). */
    val bytesWritten: Long
        get() = position

    /** Bytes in the chunk not yet written. */
    val bytesPending: Int
        get() = chunk.size

    val messageCount: Long
        get() = counts.values.sum()

    init {
        write(MAGIC, MAGIC.size)
        record.clear()
        record.record(Op.HEADER) {
            record.string("ros2")
            record.string(library)
        }
        write(record.array, record.size)
    }

    /** Messages per topic so far. */
    fun counts(): Map<Topic, Long> = channels.entries.associate { (topic, id) -> topic to (counts[id] ?: 0L) }

    /** Time of the first and last message so far, or null if none. */
    fun timeRange(): LongRange? = if (startTime <= endTime) startTime..endTime else null

    /**
     * Adds one message. [payload] writes the CDR body; this writes header and length around it,
     * straight into the chunk buffer (no copy of large images).
     */
    fun message(topic: Topic, timeNs: Long, payload: Cdr.() -> Unit) = message(topic, timeNs, true, payload)

    /**
     * As [message]; with [mayFlush] false the chunk isn't written out after this message even if
     * it's full, so that the next message lands in the same chunk (an image and its metadata).
     */
    fun message(topic: Topic, timeNs: Long, mayFlush: Boolean, payload: Cdr.() -> Unit) {
        check(!closed) { "writer is closed" }
        val channel = channelFor(topic)
        val sequence = sequences.merge(channel, 1L, Long::plus)!! - 1
        val offset = chunk.size.toLong()
        chunk.u8(Op.MESSAGE)
        val lengthAt = chunk.skip(8)
        chunk.u16(channel)
        chunk.u32(sequence and 0xffffffffL)
        chunk.u64(timeNs)
        chunk.u64(timeNs)
        Cdr(chunk).payload()
        chunk.putU64At(lengthAt, (chunk.size - lengthAt - 8).toLong())
        chunkIndexes.getOrPut(channel, ::IndexList).add(timeNs, offset)
        counts.merge(channel, 1L, Long::plus)
        chunkStart = minOf(chunkStart, timeNs)
        chunkEnd = maxOf(chunkEnd, timeNs)
        startTime = minOf(startTime, timeNs)
        endTime = maxOf(endTime, timeNs)
        if (mayFlush && chunk.size >= chunkSize) flushChunk()
    }

    /** A Metadata record, written at close (rosbag2 stores its metadata.yaml this way). */
    fun addMetadata(name: String, values: Map<String, String>) {
        metadata += name to values
    }

    private fun channelFor(topic: Topic): Int {
        channels[topic]?.let { return it }
        val id = channels.size + 1
        channels[topic] = id
        // Schema id = channel id. Topics of the same type (the magnetometer's two) each get their
        // own copy of the schema, which MCAP allows.
        schemaRecord(chunk, id, topic)
        channelRecord(chunk, id, topic)
        return id
    }

    /** Writes the chunk in memory to the output, followed by its message indexes. */
    fun flushChunk() {
        if (chunk.size == 0) return
        chunks += emitChunk(chunk, chunkStart, chunkEnd, chunkIndexes, compression, position) { b, n -> write(b, n) }
        out.flush()
        chunk.clear()
        chunkIndexes.clear()
        chunkStart = Long.MAX_VALUE
        chunkEnd = Long.MIN_VALUE
    }

    /** Writes the rest of the data, the summary and the footer. Doesn't close [out]. */
    fun finish() {
        if (closed) return
        flushChunk()
        val summary = Summary(
            schemas = channels.map { (topic, id) -> id to topic },
            chunks = chunks,
            counts = counts,
            metadata = metadata,
            startTime = startTime,
            endTime = endTime,
        )
        position = writeTail(summary, position) { bytes, n -> write(bytes, n) }
        out.flush()
        closed = true
    }

    override fun close() {
        finish()
        out.close()
    }

    private fun write(bytes: ByteArray, n: Int) {
        out.write(bytes, 0, n)
        position += n
    }

    internal class Summary(
        val schemas: List<Pair<Int, Topic>>,
        val chunks: List<ChunkInfo>,
        val counts: Map<Int, Long>,
        val metadata: List<Pair<String, Map<String, String>>>,
        val startTime: Long,
        val endTime: Long,
    )

    companion object {
        const val DEFAULT_CHUNK_SIZE = 4 * 1024 * 1024

        /**
         * Writes metadata records, DataEnd, the summary, footer and closing magic, starting at file
         * offset [start]. Shared with [McapRecovery]. Returns the new end offset.
         */
        internal fun writeTail(s: Summary, start: Long, write: (ByteArray, Int) -> Unit): Long {
            var pos = start
            val r = ByteSink(4096)
            fun emit() {
                write(r.array, r.size)
                pos += r.size
                r.clear()
            }

            val metadataIndexes = ArrayList<Triple<Long, Long, String>>()
            for ((name, values) in s.metadata) {
                val at = pos
                r.record(Op.METADATA) {
                    r.string(name)
                    r.map(values)
                }
                val length = r.size.toLong()
                emit()
                metadataIndexes += Triple(at, length, name)
            }
            r.record(Op.DATA_END) {
                r.u32(0) // data section CRC not computed
            }
            emit()

            val summaryStart = pos
            val groups = ArrayList<Triple<Int, Long, Long>>()
            fun group(op: Int, body: () -> Unit) {
                val at = pos
                body()
                if (r.size == 0) return
                val length = r.size.toLong()
                emit()
                groups += Triple(op, at, length)
            }
            group(Op.SCHEMA) { for ((id, topic) in s.schemas) schemaRecord(r, id, topic) }
            group(Op.CHANNEL) { for ((id, topic) in s.schemas) channelRecord(r, id, topic) }
            group(Op.STATISTICS) {
                r.record(Op.STATISTICS) {
                    r.u64(s.counts.values.sum())
                    r.u16(s.schemas.size)
                    r.u32(s.schemas.size.toLong())
                    r.u32(0) // attachments
                    r.u32(s.metadata.size.toLong())
                    r.u32(s.chunks.size.toLong())
                    val empty = s.startTime > s.endTime
                    r.u64(if (empty) 0 else s.startTime)
                    r.u64(if (empty) 0 else s.endTime)
                    val countsAt = r.skip(4)
                    for ((id, n) in s.counts.toSortedMap()) {
                        r.u16(id)
                        r.u64(n)
                    }
                    r.putI32At(countsAt, r.size - countsAt - 4)
                }
            }
            group(Op.CHUNK_INDEX) {
                for (c in s.chunks) {
                    r.record(Op.CHUNK_INDEX) {
                        r.u64(c.startTime)
                        r.u64(c.endTime)
                        r.u64(c.offset)
                        r.u64(c.length)
                        val mapAt = r.skip(4)
                        for ((channel, offset) in c.messageIndexOffsets) {
                            r.u16(channel)
                            r.u64(offset)
                        }
                        r.putI32At(mapAt, r.size - mapAt - 4)
                        r.u64(c.messageIndexLength)
                        r.string(c.compression)
                        r.u64(c.compressedSize)
                        r.u64(c.uncompressedSize)
                    }
                }
            }
            group(Op.METADATA_INDEX) {
                for ((offset, length, name) in metadataIndexes) {
                    r.record(Op.METADATA_INDEX) {
                        r.u64(offset)
                        r.u64(length)
                        r.string(name)
                    }
                }
            }

            val summaryOffsetStart = pos
            for ((op, at, length) in groups) {
                r.record(Op.SUMMARY_OFFSET) {
                    r.u8(op)
                    r.u64(at)
                    r.u64(length)
                }
            }
            r.record(Op.FOOTER) {
                r.u64(summaryStart)
                r.u64(summaryOffsetStart)
                r.u32(0) // summary CRC not computed
            }
            r.bytes(MAGIC)
            emit()
            return pos
        }

        private fun schemaRecord(r: ByteSink, id: Int, topic: Topic) {
            r.record(Op.SCHEMA) {
                r.u16(id)
                r.string(topic.type)
                r.string("ros2msg")
                val data = topic.schema.toByteArray(Charsets.UTF_8)
                r.u32(data.size.toLong())
                r.bytes(data)
            }
        }

        private fun channelRecord(r: ByteSink, id: Int, topic: Topic) {
            r.record(Op.CHANNEL) {
                r.u16(id)
                r.u16(id)
                r.string(topic.topic)
                r.string("cdr")
                r.map(mapOf("offered_qos_profiles" to ""))
            }
        }
    }
}

/**
 * Writes a Chunk record holding [records] (uncompressed), followed by one MessageIndex record per
 * channel, starting at file offset [offset]. Returns what the chunk index needs.
 */
internal fun emitChunk(
    records: ByteSink,
    start: Long,
    end: Long,
    indexes: Map<Int, IndexList>,
    compression: Compression,
    offset: Long,
    write: (ByteArray, Int) -> Unit,
): ChunkInfo {
    val crc = CRC32().apply { update(records.array, 0, records.size) }.value
    val compressed = compression.compress(records.array, records.size)
    val r = ByteSink(256 + 16 * indexes.values.sumOf { it.size })
    r.u8(Op.CHUNK)
    r.skip(8)
    r.u64(start)
    r.u64(end)
    r.u64(records.size.toLong())
    r.u32(crc)
    r.string(compression.name)
    r.u64(compressed.size.toLong())
    // The compressed records follow; the record length includes them.
    r.putU64At(1, (r.size - 9 + compressed.size).toLong())
    write(r.array, r.size)
    write(compressed, compressed.size)
    val chunkLength = r.size.toLong() + compressed.size
    r.clear()

    val indexOffsets = LinkedHashMap<Int, Long>()
    for (channel in indexes.keys.sorted()) {
        val list = indexes.getValue(channel)
        indexOffsets[channel] = offset + chunkLength + r.size
        r.record(Op.MESSAGE_INDEX) {
            u16(channel)
            u32(list.size * 8L)
            for (i in 0 until list.size) u64(list.data[i])
        }
    }
    write(r.array, r.size)
    return ChunkInfo(
        start, end, offset, chunkLength, indexOffsets, r.size.toLong(),
        compression.name, compressed.size.toLong(), records.size.toLong(),
    )
}

/** Writes one record: opcode, length, and the content written by [body]. */
internal inline fun ByteSink.record(op: Int, body: ByteSink.() -> Unit) {
    u8(op)
    val at = skip(8)
    body()
    putU64At(at, (size - at - 8).toLong())
}

internal fun ByteSink.string(s: String) {
    val bytes = s.toByteArray(Charsets.UTF_8)
    u32(bytes.size.toLong())
    bytes(bytes)
}

internal fun ByteSink.map(values: Map<String, String>) {
    val at = skip(4)
    for ((k, v) in values) {
        string(k)
        string(v)
    }
    putI32At(at, size - at - 4)
}
