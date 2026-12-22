package io.github.slam_dunk_app.dataset

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val LOSSLESS = SizeEstimate.initial(jpeg = false)

class SizeEstimateTest {
    private val w = 1024
    private val h = 768

    /** A recording of [frames] frames that took [perPixel] bytes per pixel. */
    private fun summary(frames: Long, perPixel: Double) =
        DatasetWriter.Summary(mapOf(Topic.IMAGE to frames, Topic.IMU to frames * 15), 0, frames * 33_333_333, Math.round(frames * w * h * perPixel))

    @Test
    fun `starts from the initial guess`() {
        assertEquals(SizeEstimate.INITIAL_LOSSLESS, LOSSLESS.bytesPerPixel)
        assertEquals(w * h * 30 * SizeEstimate.INITIAL_LOSSLESS, LOSSLESS.bytesPerSecond(w, h, 30.0), 1e-6)
    }

    @Test
    fun `JPEG recordings start from their own, smaller guess and learn from JPEG recordings`() {
        val jpeg = SizeEstimate.initial(jpeg = true)
        assertEquals(SizeEstimate.INITIAL_JPEG, jpeg.bytesPerPixel)
        assertTrue(SizeEstimate.INITIAL_JPEG < SizeEstimate.INITIAL_LOSSLESS / 3)
        val jpegSummary = DatasetWriter.Summary(mapOf(Topic.COMPRESSED_IMAGE to 2000L), 0, 2000 * 33_333_333L, Math.round(2000.0 * w * h * 0.1))
        assertEquals(0.1, jpeg.learn(jpegSummary, w, h).bytesPerPixel, 1e-6)
        assertEquals(SizeEstimate.INITIAL_JPEG, SizeEstimate.parse("", jpeg = true).bytesPerPixel)
    }

    @Test
    fun `learns bytes per pixel, so the rate follows the frame rate`() {
        val e = LOSSLESS.learn(summary(2000, 0.56), w, h)
        assertEquals(0.56, e.bytesPerPixel, 1e-6)
        assertEquals(2 * e.bytesPerSecond(w, h, 30.0), e.bytesPerSecond(w, h, 60.0), 1e-6)
    }

    @Test
    fun `takes the most demanding of the recent recordings`() {
        var e = LOSSLESS
        for (p in listOf(0.56, 0.62, 0.50)) e = e.learn(summary(2000, p), w, h)
        assertEquals(0.62, e.bytesPerPixel, 1e-6)
    }

    @Test
    fun `forgets recordings beyond the last few`() {
        var e = LOSSLESS.learn(summary(2000, 0.9), w, h)
        repeat(SizeEstimate.KEEP) { e = e.learn(summary(2000, 0.5), w, h) }
        assertEquals(0.5, e.bytesPerPixel, 1e-6)
    }

    @Test
    fun `ignores recordings too short to tell, and ones without images`() {
        val short = LOSSLESS.learn(summary(SizeEstimate.MIN_FRAMES - 1L, 0.1), w, h)
        assertEquals(SizeEstimate.INITIAL_LOSSLESS, short.bytesPerPixel)
        val imuOnly = DatasetWriter.Summary(mapOf(Topic.IMU to 30_000L), 0, 60_000_000_000, 5_000_000)
        assertEquals(SizeEstimate.INITIAL_LOSSLESS, LOSSLESS.learn(imuOnly, w, h).bytesPerPixel)
    }

    @Test
    fun `survives being stored`() {
        var e = LOSSLESS
        for (p in listOf(0.56, 0.62)) e = e.learn(summary(2000, p), w, h)
        assertEquals(e.bytesPerPixel, SizeEstimate.parse(e.serialize(), jpeg = false).bytesPerPixel, 1e-12)
    }

    @Test
    fun `unreadable stored values count as none`() {
        assertEquals(SizeEstimate.INITIAL_LOSSLESS, SizeEstimate.parse(null, jpeg = false).bytesPerPixel)
        assertEquals(SizeEstimate.INITIAL_LOSSLESS, SizeEstimate.parse("", jpeg = false).bytesPerPixel)
        assertEquals(SizeEstimate.INITIAL_LOSSLESS, SizeEstimate.parse("garbage -1 NaN", jpeg = false).bytesPerPixel)
        assertEquals(0.6, SizeEstimate.parse("0.6 x", jpeg = false).bytesPerPixel, 1e-12)
    }
}

class RecentRateTest {
    @Test
    fun `nothing until the samples span a few seconds`() {
        val r = RecentRate()
        assertEquals(null, r.bytesPerSecond())
        r.add(0, 0)
        r.add(2_000, 20_000_000)
        assertEquals(null, r.bytesPerSecond())
        r.add(3_000, 30_000_000)
        assertEquals(10e6, r.bytesPerSecond()!!, 1e-6)
    }

    @Test
    fun `a demanding stretch shows within the window, however long the easy one before it`() {
        val r = RecentRate(windowMs = 10_000)
        var bytes = 0L
        for (t in 0..600) {
            r.add(t * 1_000L, bytes)
            bytes += 10_000_000
        }
        assertEquals(10e6, r.bytesPerSecond()!!, 1e-6)
        for (t in 601..611) {
            r.add(t * 1_000L, bytes)
            bytes += 15_000_000
        }
        assertEquals(15e6, r.bytesPerSecond()!!, 1e-6)
    }
}

class BytesOnDiskTest {
    @Test
    fun `the bytes a recording's rate is measured from never go down, across chunk flushes`() {
        val s = Synthetic(durationS = 5.0)
        val dir = Files.createTempDirectory("bytes-on-disk").toFile()
        val writer = DatasetWriter(dir, s.info, ZstdCompression, "test", 16 * 1024)
        val merger = SampleMerger(writer, withImu = true)
        val seen = ArrayList<Long>()
        var withPendingWentDown = false
        var lastWithPending = 0L
        for (sample in s.arrivals()) {
            merger.add(sample)
            seen += writer.bytesOnDisk
            if (writer.bytes < lastWithPending) withPendingWentDown = true
            lastWithPending = writer.bytes
        }
        merger.finish()
        writer.finish()
        dir.deleteRecursively()
        assertTrue(seen.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(seen.distinct().size > 10, "several chunks were written")
        // The case this guards against: the uncompressed chunk in memory shrinks when written.
        assertTrue(withPendingWentDown)
    }
}
