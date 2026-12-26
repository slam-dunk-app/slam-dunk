package io.github.slam_dunk_app.dataset

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

private fun RecordingInfo.withJpeg(quality: Int) = copy(camera = camera!!.copy(jpegQuality = quality))

class DatasetWriterTest {
    private val tmp: File = Files.createTempDirectory("dataset").toFile()

    private fun write(
        synthetic: Synthetic,
        dir: File = File(tmp, "rec"),
        chunkSize: Int = 64 * 1024,
        images: Images = Images.Lossless,
    ): DatasetWriter.Summary {
        val info = if (images is Images.Jpeg) synthetic.info.withJpeg(images.quality) else synthetic.info
        val writer = DatasetWriter(dir, info, ZstdCompression, "slam-dunk test", chunkSize, images)
        val merger = SampleMerger(writer, synthetic.withImu)
        synthetic.arrivals().forEach(merger::add)
        merger.finish()
        return writer.finish()
    }

    private fun verify(dir: File): JsonObject {
        val (json, code) = Reference.verify(dir)
        val result = Json.parseToJsonElement(json).jsonObject
        assertEquals(0, code, "check-dataset failed: $json")
        return result
    }

    @Test
    fun `writes a dataset the reference tools accept`() {
        val s = Synthetic()
        val summary = write(s)
        assertTrue(DatasetWriter.isComplete(File(tmp, "rec")))
        assertEquals(s.frames.size.toLong(), summary.counts[Topic.IMAGE])
        assertEquals(s.frames.size.toLong(), summary.counts[Topic.FRAME_METADATA])

        val r = verify(File(tmp, "rec"))
        assertEquals(emptyList(), r["errors"]!!.jsonArray.toList())
        assertEquals(emptyList(), r["warnings"]!!.jsonArray.toList(), "no warnings expected")
        assertTrue(r["file_order"]!!.jsonPrimitive.boolean, "messages in time order")
        assertEquals(listOf("rosbag2"), r["metadata"]!!.jsonArray.map { it.jsonPrimitive.content })
        val channels = r["statistics"]!!.jsonObject["channels"]!!.jsonObject
        assertEquals(s.frames.size, channels["/camera/image_raw"]!!.jsonPrimitive.int)
        assertEquals(s.gps.size, channels["/gps/fix"]!!.jsonPrimitive.int)
        assertEquals(s.mag.size, channels["/imu/mag"]!!.jsonPrimitive.int)
        assertEquals(s.mag.size, channels["/imu/mag_bias"]!!.jsonPrimitive.int)
        assertEquals(s.pressure.size, channels["/baro/pressure"]!!.jsonPrimitive.int)
        val info = r["info"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(info.any { "median |B| 47.4 uT" in it }, info.toString())
        assertTrue(info.any { "median 965.0 hPa" in it }, info.toString())

        val image = r["first_image"]!!.jsonObject
        assertEquals(s.width, image["width"]!!.jsonPrimitive.int)
        assertEquals(s.height, image["height"]!!.jsonPrimitive.int)
        assertEquals(s.width, image["step"]!!.jsonPrimitive.int)
        assertEquals("mono8", image["encoding"]!!.jsonPrimitive.content)
        assertEquals(s.pixelSum(0), image["sum"]!!.jsonPrimitive.long)
        assertEquals(s.frames[0].timeNs, image["stamp"]!!.jsonPrimitive.long)

        // Message definitions exactly as rosbags writes them.
        val expected = Json.parseToJsonElement(javaClass.getResource("/rosbags-schemas.json")!!.readText()).jsonObject
        val schemas = r["schemas"]!!.jsonObject
        // (JPEG images' in the JPEG test: a dataset has one of the two image topics.)
        for (topic in Topic.entries - Topic.COMPRESSED_IMAGE) {
            assertEquals(expected[topic.type]!!.jsonPrimitive.content, schemas[topic.type]!!.jsonPrimitive.content, topic.type)
        }
        // Type hashes as ROS computes them (they cover the type's name, too).
        val hashes = r["type_hashes"]!!.jsonObject
        assertEquals((Topic.entries - Topic.COMPRESSED_IMAGE).map { it.type }.toSet(), hashes.keys)
        for ((type, hash) in hashes) {
            val h = hash.jsonObject
            assertEquals(h["expected"]!!.jsonPrimitive.content, h["written"]!!.jsonPrimitive.content, type)
        }
    }

    @Test
    fun `writes JPEG images the reference tools accept`() {
        val s = Synthetic(width = 160, height = 120, rowStride = 176)
        val summary = write(s, images = Images.Jpeg(90, ImageIoJpeg))
        assertEquals(s.frames.size.toLong(), summary.counts[Topic.COMPRESSED_IMAGE])
        assertEquals(s.frames.size.toLong(), summary.images)
        assertNull(summary.counts[Topic.IMAGE])

        val r = verify(File(tmp, "rec"))
        assertEquals(emptyList(), r["errors"]!!.jsonArray.toList())
        assertEquals(emptyList(), r["warnings"]!!.jsonArray.toList(), "no warnings expected")
        val channels = r["statistics"]!!.jsonObject["channels"]!!.jsonObject
        assertEquals(s.frames.size, channels["/camera/image_raw/compressed"]!!.jsonPrimitive.int)
        assertFalse(channels.containsKey("/camera/image_raw"))
        val info = r["info"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(info.any { "/camera/image_raw/compressed: 160x120 JPEG quality 90" in it }, info.toString())

        val image = r["first_image"]!!.jsonObject
        assertEquals(s.width, image["width"]!!.jsonPrimitive.int)
        assertEquals(s.height, image["height"]!!.jsonPrimitive.int)
        assertEquals("mono8; jpeg compressed mono8", image["format"]!!.jsonPrimitive.content)
        assertEquals(s.frames[0].timeNs, image["stamp"]!!.jsonPrimitive.long)
        // Lossy, but close: the padding between rows was skipped.
        val meanError = (image["sum"]!!.jsonPrimitive.long - s.pixelSum(0)).toDouble() / (s.width * s.height)
        assertTrue(kotlin.math.abs(meanError) < 2.0, "mean error $meanError")

        val expected = Json.parseToJsonElement(javaClass.getResource("/rosbags-schemas.json")!!.readText()).jsonObject
        assertEquals(
            expected["sensor_msgs/msg/CompressedImage"]!!.jsonPrimitive.content,
            r["schemas"]!!.jsonObject["sensor_msgs/msg/CompressedImage"]!!.jsonPrimitive.content,
        )
        assertTrue("  jpeg_quality: 90\n" in File(tmp, "rec/recording.yaml").readText())
    }

    @Test
    fun `recovers a cut-off JPEG recording`() {
        val s = Synthetic(durationS = 4.0, width = 160, height = 120, rowStride = 160)
        val dir = File(tmp, "jpeg-cut")
        DatasetWriter(dir, s.info.withJpeg(90), ZstdCompression, "test", 16 * 1024, Images.Jpeg(90, ImageIoJpeg)).apply {
            val merger = SampleMerger(this, true)
            s.arrivals().forEach(merger::add)
            merger.finish()
            close()
        }
        RandomAccessFile(File(dir, "bag/bag.mcap"), "rw").use { it.setLength(it.length() * 2 / 3) }
        val summary = assertNotNull(DatasetWriter.recover(dir, ZstdCompression))
        assertTrue(summary.images in 1 until s.frames.size)
        assertEquals(summary.counts[Topic.COMPRESSED_IMAGE], summary.counts[Topic.FRAME_METADATA])
        assertEquals(emptyList(), verify(dir)["errors"]!!.jsonArray.toList())
    }

    @Test
    fun `recording yaml must say how images are stored`() {
        val s = Synthetic()
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            DatasetWriter(File(tmp, "a"), s.info, ZstdCompression, "test", images = Images.Jpeg(90, ImageIoJpeg))
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            DatasetWriter(File(tmp, "b"), s.info.withJpeg(90), ZstdCompression, "test")
        }
        val w = DatasetWriter(File(tmp, "c"), s.info.withJpeg(90), ZstdCompression, "test", images = Images.Jpeg(90, ImageIoJpeg))
        kotlin.test.assertFailsWith<IllegalArgumentException> { w.finish(s.info) }
    }

    @Test
    fun `summary can be read back from metadata yaml`() {
        val s = Synthetic()
        val written = write(s)
        val read = assertNotNull(DatasetWriter.readSummary(File(tmp, "rec")))
        assertEquals(written.counts, read.counts)
        assertEquals(written.startNs, read.startNs)
        assertEquals(written.endNs, read.endNs)
    }

    @Test
    fun `camera only recording has no IMU topic`() {
        val s = Synthetic(withImu = false, withGps = false)
        write(s)
        val r = verify(File(tmp, "rec"))
        assertTrue(r["info"]!!.jsonArray.any { "no IMU data" in it.jsonPrimitive.content })
        assertFalse(r["read_counts"]!!.jsonObject.containsKey("/imu/data_raw"))
        assertFalse(r["read_counts"]!!.jsonObject.containsKey("/gps/fix"))
    }

    @Test
    fun `recovers a recording cut off anywhere`() {
        val s = Synthetic(durationS = 4.0)
        val full = File(tmp, "full")
        // An unfinished recording: chunks on disk, no summary.
        DatasetWriter(full, s.info, ZstdCompression, "test", 64 * 1024).apply {
            val merger = SampleMerger(this, true)
            s.arrivals().forEach(merger::add)
            merger.finish()
            close()
        }
        assertFalse(DatasetWriter.isComplete(full))
        val bag = File(full, "bag/bag.mcap")
        val size = bag.length()
        for (fraction in listOf(0.25, 0.5, 0.77, 0.999, 1.0)) {
            val dir = File(tmp, "cut$fraction")
            full.copyRecursively(dir)
            RandomAccessFile(File(dir, "bag/bag.mcap"), "rw").use { it.setLength((size * fraction).toLong()) }
            val summary = assertNotNull(DatasetWriter.recover(dir, ZstdCompression), "recover at $fraction")
            assertTrue(DatasetWriter.isComplete(dir))
            assertTrue(McapRecovery.isComplete(File(dir, "bag/bag.mcap")))
            assertTrue(summary.counts.getValue(Topic.IMAGE) > 0)
            val r = verify(dir)
            assertEquals(emptyList(), r["errors"]!!.jsonArray.toList(), "at $fraction")
            assertEquals(
                r["statistics"]!!.jsonObject["messages"]!!.jsonPrimitive.long,
                r["read_counts"]!!.jsonObject.values.sumOf { it.jsonPrimitive.long },
            )
        }
    }

    @Test
    fun `recovery drops images the IMU no longer covers`() {
        val s = Synthetic(durationS = 2.0, withGps = false)
        val dir = File(tmp, "late")
        DatasetWriter(dir, s.info, ZstdCompression, "test", 16 * 1024).apply {
            // The IMU stops early; images go on (e.g. the sensor died).
            val cutoff = s.startNs + 1_000_000_000L
            val merger = SampleMerger(this, true)
            s.arrivals().filter { it !is ImuSample || it.timeNs < cutoff }.forEach(merger::add)
            // No finish(): simulate the process dying after these were written.
            close()
        }
        val summary = assertNotNull(DatasetWriter.recover(dir, ZstdCompression))
        assertTrue(summary.counts.getValue(Topic.IMAGE) < s.frames.size)
        verify(dir)
    }

    @Test
    fun `GPS fixes arriving very late are still written`() {
        val s = Synthetic(gpsLatencyNs = 1_500_000_000L)
        val summary = write(s)
        assertEquals(s.gps.size.toLong(), summary.counts[Topic.GPS])
        val r = verify(File(tmp, "rec"))
        assertEquals(emptyList(), r["errors"]!!.jsonArray.toList())
    }

    @Test
    fun `a clean finish after the IMU stopped early still covers every image`() {
        val s = Synthetic(durationS = 5.0, withGps = true)
        val dir = File(tmp, "imu-stops")
        val writer = DatasetWriter(dir, s.info, ZstdCompression, "test", 64 * 1024)
        val merger = SampleMerger(writer, withImu = true)
        val cutoff = s.startNs + 1_000_000_000L
        s.arrivals().filter { it !is ImuSample || it.timeNs < cutoff }.forEach(merger::add)
        merger.finish()
        val summary = writer.finish()
        assertTrue(summary.counts.getValue(Topic.IMAGE) < s.frames.size)
        assertTrue(merger.stats.framesAfterImu > 0)
        val r = verify(dir)
        assertEquals(emptyList(), r["errors"]!!.jsonArray.toList())
    }

    @Test
    fun `a recording cut at any chunk keeps images and their metadata together`() {
        // Camera only: with IMU, recovery's coverage rule would hide a lost metadata message.
        val s = Synthetic(durationS = 2.0, width = 160, height = 120, rowStride = 160, withImu = false, withGps = false)
        val full = File(tmp, "pairs")
        // Chunks of about one image, so chunk boundaries fall between images and metadata often.
        DatasetWriter(full, s.info, ZstdCompression, "test", 160 * 120).apply {
            val merger = SampleMerger(this, false)
            s.arrivals().forEach(merger::add)
            merger.finish()
            close()
        }
        val bag = File(full, "bag/bag.mcap")
        val size = bag.length()
        for (k in 1..9) {
            val dir = File(tmp, "pairs$k")
            full.copyRecursively(dir)
            RandomAccessFile(File(dir, "bag/bag.mcap"), "rw").use { it.setLength(size * k / 10) }
            val summary = DatasetWriter.recover(dir, ZstdCompression) ?: continue
            assertEquals(summary.counts[Topic.IMAGE], summary.counts[Topic.FRAME_METADATA], "cut at $k/10")
        }
    }

    @Test
    fun `nothing to recover from an empty bag`() {
        val s = Synthetic()
        val dir = File(tmp, "empty")
        DatasetWriter(dir, s.info, ZstdCompression, "test").close()
        assertNull(DatasetWriter.recover(dir, ZstdCompression))
    }

    @Test
    fun `recording yaml validates against the schema`() {
        val s = Synthetic()
        write(s)
        val yaml = File(tmp, "rec/recording.yaml").readText()
        assertTrue("T_imu_camera:\n    - [0.0, -1.0, 0.0, 0.01]" in yaml, yaml)
        assertTrue("values: [0.0137, -0.0239, 0.00003, 0.00067, 0.0107]" in yaml, yaml)
        assertTrue("magnetometer:\n  rate_hz: 50.0\n  bias_corrected: false\nbarometer:\n  rate_hz: 25.0" in yaml, yaml)
        val (out, code) = Reference.python(
            "import sys; from slam_dunk_dataset.recording import load_recording; d = load_recording(sys.argv[1]); print(d['extra']['app']['note'], d['camera']['id'])",
            File(tmp, "rec/recording.yaml").path,
        )
        assertEquals(0, code, out)
        assertEquals("synthetic: test back ultra-wide (3)", out.trim())
    }

    @Test
    fun `a calibration's time offset is written as the frames need it, and the reference tools accept it`() {
        val s = Synthetic()
        val dir = File(tmp, "rec")
        // As the app's recorder does: the calibration as saved, with the clocks' offset alone; the
        // header by what the camera reported at the start, then by the frames at the end.
        val saved = s.info.copy(
            camera = s.info.camera!!.copy(
                calibration = RecordingInfo.CameraParameters(intrinsics = listOf(50.0, 50.0, 32.0, 24.0), timeOffsetS = 0.001456),
            ),
            extra = s.info.extra + ("calibration" to mapOf("source" to "app", "kind" to "camera_imu")),
        )
        val writer = DatasetWriter(dir, saved.withFrameTimeOffset(0.008, 0.012, RecordingInfo.ExposureKnown.AT_START), ZstdCompression, "slam-dunk test")
        assertTrue("time_offset_s: 0.011456" in File(dir, "recording.yaml").readText())
        val merger = SampleMerger(writer, s.withImu)
        s.arrivals().forEach(merger::add)
        merger.finish()
        writer.finish(saved.withFrameTimeOffset(0.010, 0.012, RecordingInfo.ExposureKnown.FIXED))

        val yaml = File(dir, "recording.yaml").readText()
        assertTrue("time_offset_s: 0.012456" in yaml, yaml)
        assertTrue("time_offset:\n      clocks_s: 0.001456\n      exposure_s: 0.01\n      readout_s: 0.012\n      exposure: fixed" in yaml, yaml)
        Reference.requireTools()
        verify(dir)
        val (out, code) = Reference.python(
            "import sys; from slam_dunk_dataset.recording import load_recording; d = load_recording(sys.argv[1]); " +
                "print(d['camera']['calibration']['time_offset_s'], d['extra']['calibration']['time_offset']['clocks_s'], d['extra']['calibration']['kind'])",
            File(dir, "recording.yaml").path,
        )
        assertEquals(0, code, out)
        assertEquals("0.012456 0.001456 camera_imu", out.trim())
    }

    @Test
    fun `zip holds the dataset under its name`() {
        val s = Synthetic()
        val dir = File(tmp, "2026-11-13_01-20-00")
        write(s, dir)
        val entries = StoredZip.datasetEntries(dir)
        val zip = File(tmp, "out.zip")
        zip.outputStream().use { StoredZip.write(it, entries) }
        assertEquals(StoredZip.size(entries), zip.length())
        java.util.zip.ZipFile(zip).use { z ->
            assertEquals(
                listOf("2026-11-13_01-20-00/bag/bag.mcap", "2026-11-13_01-20-00/bag/metadata.yaml", "2026-11-13_01-20-00/recording.yaml"),
                z.entries().toList().map { it.name },
            )
        }
        val (out, code) = Reference.python(
            "import sys, zipfile; z = zipfile.ZipFile(sys.argv[1]); print(z.testzip()); z.extractall(sys.argv[2])",
            zip.path, File(tmp, "unzipped").path,
        )
        assertEquals(0, code, out)
        assertEquals("None", out.trim())
        verify(File(tmp, "unzipped/2026-11-13_01-20-00"))
    }

    @Test
    fun `a pinned zip is complete even when the folder is deleted while it's written`() {
        val s = Synthetic()
        val dir = File(tmp, "2026-11-13_01-30-00")
        write(s, dir)
        val expected = File(tmp, "expected.zip")
        expected.outputStream().use { StoredZip.write(it, StoredZip.datasetEntries(dir)) }
        val zip = File(tmp, "pinned.zip")
        StoredZip.pinDataset(dir).use { pinned ->
            assertTrue(dir.deleteRecursively())
            assertEquals(expected.length(), StoredZip.size(pinned.entries))
            zip.outputStream().use { StoredZip.write(it, pinned.entries) }
        }
        java.util.zip.ZipFile(zip).use { z ->
            java.util.zip.ZipFile(expected).use { e ->
                assertEquals(e.entries().toList().map { it.name to it.crc }, z.entries().toList().map { it.name to it.crc })
            }
        }
    }
}
