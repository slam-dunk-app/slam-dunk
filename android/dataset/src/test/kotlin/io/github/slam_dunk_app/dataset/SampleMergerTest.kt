package io.github.slam_dunk_app.dataset

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class SampleMergerTest {
    private val dir: File = File(Files.createTempDirectory("merger").toFile(), "rec")
    private val writer = DatasetWriter(dir, RecordingInfo(), Compression.None, "test")

    private fun frame(t: Long, released: MutableList<Long>) =
        FrameSample(t, ByteArray(4), 0, 2, 2, 2) { released += t }

    private fun imu(t: Long) = ImuSample(t, 0.0, 0.0, 0.0, 0.0, 0.0, 9.81)

    @Test
    fun `images before the first and after the last IMU sample are dropped`() {
        val released = mutableListOf<Long>()
        val merger = SampleMerger(writer, withImu = true, delayNs = 100)
        merger.add(frame(10, released))
        merger.add(imu(20))
        merger.add(frame(30, released))
        merger.add(imu(40))
        merger.add(frame(50, released))
        merger.finish()
        val summary = writer.finish()
        assertEquals(1L, summary.counts[Topic.IMAGE])
        assertEquals(1L, merger.stats.framesBeforeImu)
        assertEquals(1L, merger.stats.framesAfterImu)
        assertEquals(listOf(10L, 30L, 50L), released.sorted(), "every frame is released")
    }

    @Test
    fun `sources are interleaved in time order`() {
        val released = mutableListOf<Long>()
        val merger = SampleMerger(writer, withImu = true, delayNs = 1_000)
        // Images arrive 500 late, IMU on time.
        for (t in 0L..3_000L step 100) {
            merger.add(imu(t))
            if (t >= 500 && (t - 500) % 300 == 0L) merger.add(frame(t - 500 + 50, released))
        }
        merger.finish()
        writer.finish()
        assertEquals(0L, merger.stats.late)
    }

    @Test
    fun `IMU long before the first image is dropped, but all kept without images`() {
        val released = mutableListOf<Long>()
        val ms = 1_000_000L
        val withImage = SampleMerger(writer, withImu = true, delayNs = 0)
        for (t in 0L..1_000L step 2) withImage.add(imu(t * ms))
        withImage.add(frame(500 * ms, released))
        withImage.finish()
        val s = writer.finish()
        assertEquals((500 - 50) * ms, s.startNs, "50 ms before the image")
        assertEquals(1L, s.counts[Topic.IMAGE])

        val dir = File(Files.createTempDirectory("merger").toFile(), "rec")
        val noImage = DatasetWriter(dir, RecordingInfo(), Compression.None, "test")
        val merger = SampleMerger(noImage, withImu = true, delayNs = 0)
        for (t in 0L..5_000L step 2) merger.add(imu(t * ms))
        merger.finish()
        assertEquals(2501L, noImage.finish().counts[Topic.IMU], "a recording without images keeps its IMU")
    }

    @Test
    fun `duplicate timestamps are dropped per topic`() {
        val released = mutableListOf<Long>()
        val merger = SampleMerger(writer, withImu = false, delayNs = 0)
        merger.add(frame(10, released))
        merger.add(frame(10, released))
        merger.finish()
        assertEquals(1L, writer.finish().counts[Topic.IMAGE])
        assertEquals(1L, merger.stats.framesOutOfOrder)
    }
}
