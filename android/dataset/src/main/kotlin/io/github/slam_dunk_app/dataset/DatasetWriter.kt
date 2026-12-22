package io.github.slam_dunk_app.dataset

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Writes one dataset directory (docs/dataset-format.md):
 *
 * ```
 * <dir>/recording.yaml
 * <dir>/bag/bag.mcap
 * <dir>/bag/metadata.yaml
 * ```
 *
 * recording.yaml is written first, since it holds what is fixed for the whole recording.
 * bag/metadata.yaml is written last: a dataset without it is unfinished, and [recover] can turn it
 * into a valid one. Messages should come in timestamp order (see [SampleMerger]).
 *
 * [images] says how images are stored; recording.yaml's camera.jpeg_quality must say the same.
 */
class DatasetWriter(
    val dir: File,
    private var info: RecordingInfo,
    private val compression: Compression,
    library: String,
    chunkSize: Int = McapWriter.DEFAULT_CHUNK_SIZE,
    val images: Images = Images.Lossless,
) : AutoCloseable {
    private val fileStream: FileOutputStream
    private val mcap: McapWriter
    private var imageSize: Pair<Int, Int>? = null
    private var finished = false
    private val jpeg = JpegBuffer()

    init {
        checkQuality(info)
        require(!dir.exists() || dir.list().isNullOrEmpty()) { "$dir already exists" }
        File(dir, BAG_DIR).mkdirs().also { check(it || File(dir, BAG_DIR).isDirectory) { "can't create $dir" } }
        writeAtomically(File(dir, RECORDING_FILE), info.toYaml())
        fileStream = FileOutputStream(File(dir, "$BAG_DIR/${Rosbag2.BAG_FILE}"))
        mcap = McapWriter(BufferedOutputStream(fileStream, 1 shl 20), compression, chunkSize, library)
    }

    /** Bytes of the dataset so far, including what is still in memory. */
    val bytes: Long
        get() = mcap.bytesWritten + mcap.bytesPending

    /**
     * Bytes on disk so far, compressed, without the chunk still in memory. Unlike [bytes] it never
     * goes down: the chunk in memory is uncompressed and shrinks when it's written.
     */
    val bytesOnDisk: Long
        get() = mcap.bytesWritten

    fun counts(): Map<Topic, Long> = mcap.counts()

    private fun checkQuality(info: RecordingInfo) {
        val quality = (images as? Images.Jpeg)?.quality
        require(info.camera?.jpegQuality == quality) {
            "recording.yaml's camera.jpeg_quality is ${info.camera?.jpegQuality}, but images are $images"
        }
    }

    /**
     * One 8-bit grayscale image: [height] rows of [width] bytes, [rowStride] apart in [src]. Stored
     * as [images] says. With [metadataFollows], the next message (its metadata) is kept in the same
     * chunk, so a cut-off recording never has one without the other.
     */
    fun image(timeNs: Long, src: ByteArray, offset: Int, rowStride: Int, width: Int, height: Int, metadataFollows: Boolean = false) {
        val size = width to height
        check(imageSize == null || imageSize == size) { "image size changed from $imageSize to $size" }
        imageSize = size
        val images = images
        if (images is Images.Jpeg) {
            jpeg.reset()
            images.encoder.encode(src, offset, rowStride, width, height, images.quality, jpeg)
            mcap.message(Topic.COMPRESSED_IMAGE, timeNs, mayFlush = !metadataFollows) {
                header(timeNs, CAMERA_FRAME)
                string(JPEG_FORMAT)
                bytes(jpeg.bytes, 0, jpeg.size)
            }
            return
        }
        mcap.message(Topic.IMAGE, timeNs, mayFlush = !metadataFollows) {
            header(timeNs, CAMERA_FRAME)
            u32(height.toLong())
            u32(width.toLong())
            string("mono8")
            u8(0)
            u32(width.toLong())
            rows(src, offset, rowStride, width, height)
        }
    }

    /** Gyroscope in rad/s and accelerometer in m/s² (gravity included), in the IMU's axes. */
    fun imu(timeNs: Long, gx: Double, gy: Double, gz: Double, ax: Double, ay: Double, az: Double) {
        mcap.message(Topic.IMU, timeNs) {
            header(timeNs, IMU_FRAME)
            f64(0.0)
            f64(0.0)
            f64(0.0)
            f64(1.0)
            f64s(NO_ORIENTATION_COVARIANCE)
            f64(gx)
            f64(gy)
            f64(gz)
            f64s(ZERO_COVARIANCE)
            f64(ax)
            f64(ay)
            f64(az)
            f64s(ZERO_COVARIANCE)
        }
    }

    /** Metadata of the image with the same timestamp. Unknown values are NaN. */
    fun frameMetadata(
        timeNs: Long,
        exposureTimeS: Double,
        rollingShutterReadoutS: Double,
        iso: Float,
        focusDistanceDiopters: Float,
        postRawGain: Float = Float.NaN,
    ) {
        mcap.message(Topic.FRAME_METADATA, timeNs) {
            header(timeNs, CAMERA_FRAME)
            f64(exposureTimeS)
            f64(rollingShutterReadoutS)
            f32(iso)
            f32(focusDistanceDiopters)
            f32(postRawGain)
        }
    }

    /**
     * One GPS fix: degrees, metres above the WGS84 ellipsoid. [status] and [service] as in
     * sensor_msgs/NavSatStatus; [covariance] 3x3 in m² (east, north, up) or null if unknown.
     */
    fun gps(timeNs: Long, latitude: Double, longitude: Double, altitude: Double, status: Int, service: Int, covariance: DoubleArray?, covarianceType: Int) {
        mcap.message(Topic.GPS, timeNs) {
            header(timeNs, GPS_FRAME)
            u8(status)
            u16(service)
            f64(latitude)
            f64(longitude)
            f64(altitude)
            f64s(covariance ?: ZERO_COVARIANCE)
            u8(if (covariance == null) 0 else covarianceType)
        }
    }

    /**
     * One magnetometer sample in tesla, in the IMU's axes. With [bias] (the platform's hard-iron
     * estimate, tesla), it's also written to /imu/mag_bias with the same timestamp.
     */
    fun magneticField(timeNs: Long, x: Double, y: Double, z: Double, bias: DoubleArray? = null) {
        require(bias == null || bias.size == 3) { "bias has 3 values" }
        mcap.message(Topic.MAG, timeNs, mayFlush = bias == null) { vector(timeNs, x, y, z) }
        if (bias != null) mcap.message(Topic.MAG_BIAS, timeNs) { vector(timeNs, bias[0], bias[1], bias[2]) }
    }

    private fun Cdr.vector(timeNs: Long, x: Double, y: Double, z: Double) {
        header(timeNs, IMU_FRAME)
        f64(x)
        f64(y)
        f64(z)
        f64s(ZERO_COVARIANCE)
    }

    /** One barometer sample: air pressure in pascal. */
    fun pressure(timeNs: Long, pascal: Double) {
        mcap.message(Topic.PRESSURE, timeNs) {
            header(timeNs, BAROMETER_FRAME)
            f64(pascal)
            f64(0.0)
        }
    }

    /**
     * Finishes the bag and writes bag/metadata.yaml. [finalInfo] replaces the recording.yaml written
     * at the start, e.g. without the imu section if no IMU data came.
     */
    fun finish(finalInfo: RecordingInfo? = null): Summary {
        check(!finished) { "already finished" }
        finished = true
        val counts = mcap.counts()
        val range = mcap.timeRange() ?: (0L..0L)
        mcap.addMetadata("rosbag2", Rosbag2.mcapMetadata(counts, range.first, range.last).single().second)
        mcap.finish()
        fileStream.fd.sync()
        fileStream.close()
        if (finalInfo != null && finalInfo != info) {
            checkQuality(finalInfo)
            info = finalInfo
            writeAtomically(File(dir, RECORDING_FILE), finalInfo.toYaml())
        }
        writeAtomically(File(dir, "$BAG_DIR/$METADATA_FILE"), Yaml.write(Rosbag2.metadata(counts, range.first, range.last)))
        return Summary(counts, range.first, range.last, size(dir))
    }

    /** Closes the file without finishing it, e.g. after a write error. [recover] can repair it. */
    override fun close() {
        if (finished) return
        finished = true
        runCatching { mcap.flushChunk() }
        runCatching { fileStream.close() }
    }

    data class Summary(val counts: Map<Topic, Long>, val startNs: Long, val endNs: Long, val bytes: Long) {
        val durationNs: Long
            get() = endNs - startNs

        /** Images, lossless or JPEG. */
        val images: Long
            get() = (counts[Topic.IMAGE] ?: 0L) + (counts[Topic.COMPRESSED_IMAGE] ?: 0L)
    }

    companion object {
        const val RECORDING_FILE = "recording.yaml"
        const val BAG_DIR = "bag"
        const val METADATA_FILE = "metadata.yaml"

        /** A dataset is complete when its bag has rosbag2's metadata.yaml. */
        fun isComplete(dir: File): Boolean =
            File(dir, RECORDING_FILE).isFile && File(dir, "$BAG_DIR/$METADATA_FILE").isFile &&
                File(dir, "$BAG_DIR/${Rosbag2.BAG_FILE}").isFile

        /**
         * Makes an unfinished dataset valid, keeping what reached the disk. Returns null if nothing
         * could be kept; the caller should then delete [dir].
         */
        fun recover(dir: File, compression: Compression): Summary? {
            val bag = File(dir, "$BAG_DIR/${Rosbag2.BAG_FILE}")
            if (!bag.isFile || !File(dir, RECORDING_FILE).isFile) return null
            val result = runCatching {
                McapRecovery.recover(bag, compression) { counts, start, end -> Rosbag2.mcapMetadata(counts, start, end) }
            }.getOrNull() ?: return null
            val summary = Summary(result.counts, result.startTime, result.endTime, 0)
            if (summary.images == 0L) return null
            writeAtomically(File(dir, "$BAG_DIR/$METADATA_FILE"), Yaml.write(Rosbag2.metadata(result.counts, result.startTime, result.endTime)))
            return summary.copy(bytes = size(dir))
        }

        /** Reads what a complete dataset's bag/metadata.yaml says. */
        fun readSummary(dir: File): Summary? {
            val text = runCatching { File(dir, "$BAG_DIR/$METADATA_FILE").readText() }.getOrNull() ?: return null
            val start = Regex("""starting_time:\s*\n\s*nanoseconds_since_epoch: (\d+)""").find(text)?.groupValues?.get(1)?.toLong() ?: return null
            val duration = Regex("""duration:\s*\n\s*nanoseconds: (\d+)""").find(text)?.groupValues?.get(1)?.toLong() ?: return null
            val counts = Regex("""- message_count: (\d+)\s*\n\s*topic_metadata:\s*\n\s*name: (\S+)""").findAll(text).mapNotNull { m ->
                Topic.byTopic(m.groupValues[2])?.let { it to m.groupValues[1].toLong() }
            }.toMap()
            return Summary(counts, start, start + duration, size(dir))
        }

        fun size(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

        internal fun writeAtomically(file: File, text: String) {
            val tmp = File(file.parentFile, ".${file.name}.tmp")
            FileOutputStream(tmp).use {
                it.write(text.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            check(tmp.renameTo(file)) { "can't write $file" }
        }
    }
}
