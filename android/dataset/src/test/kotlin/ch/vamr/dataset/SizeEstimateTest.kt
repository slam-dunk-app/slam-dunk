package ch.vamr.dataset

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SizeEstimateTest {
    private val w = 1024
    private val h = 768

    /** A recording of [frames] frames that took [perPixel] bytes per pixel. */
    private fun summary(frames: Long, perPixel: Double) =
        DatasetWriter.Summary(mapOf(Topic.IMAGE to frames, Topic.IMU to frames * 15), 0, frames * 33_333_333, Math.round(frames * w * h * perPixel))

    @Test
    fun `starts from the initial guess`() {
        assertEquals(SizeEstimate.INITIAL_BYTES_PER_PIXEL, SizeEstimate.INITIAL.bytesPerPixel)
        assertEquals(w * h * 30 * SizeEstimate.INITIAL_BYTES_PER_PIXEL, SizeEstimate.INITIAL.bytesPerSecond(w, h, 30.0), 1e-6)
    }

    @Test
    fun `learns bytes per pixel, so the rate follows the frame rate`() {
        val e = SizeEstimate.INITIAL.learn(summary(2000, 0.56), w, h)
        assertEquals(0.56, e.bytesPerPixel, 1e-6)
        assertEquals(2 * e.bytesPerSecond(w, h, 30.0), e.bytesPerSecond(w, h, 60.0), 1e-6)
    }

    @Test
    fun `takes the most demanding of the recent recordings`() {
        var e = SizeEstimate.INITIAL
        for (p in listOf(0.56, 0.62, 0.50)) e = e.learn(summary(2000, p), w, h)
        assertEquals(0.62, e.bytesPerPixel, 1e-6)
    }

    @Test
    fun `forgets recordings beyond the last few`() {
        var e = SizeEstimate.INITIAL.learn(summary(2000, 0.9), w, h)
        repeat(SizeEstimate.KEEP) { e = e.learn(summary(2000, 0.5), w, h) }
        assertEquals(0.5, e.bytesPerPixel, 1e-6)
    }

    @Test
    fun `ignores recordings too short to tell, and ones without images`() {
        val short = SizeEstimate.INITIAL.learn(summary(SizeEstimate.MIN_FRAMES - 1L, 0.1), w, h)
        assertEquals(SizeEstimate.INITIAL_BYTES_PER_PIXEL, short.bytesPerPixel)
        val imuOnly = DatasetWriter.Summary(mapOf(Topic.IMU to 30_000L), 0, 60_000_000_000, 5_000_000)
        assertEquals(SizeEstimate.INITIAL_BYTES_PER_PIXEL, SizeEstimate.INITIAL.learn(imuOnly, w, h).bytesPerPixel)
    }

    @Test
    fun `survives being stored`() {
        var e = SizeEstimate.INITIAL
        for (p in listOf(0.56, 0.62)) e = e.learn(summary(2000, p), w, h)
        assertEquals(e.bytesPerPixel, SizeEstimate.parse(e.serialize()).bytesPerPixel, 1e-12)
    }

    @Test
    fun `unreadable stored values count as none`() {
        assertEquals(SizeEstimate.INITIAL_BYTES_PER_PIXEL, SizeEstimate.parse(null).bytesPerPixel)
        assertEquals(SizeEstimate.INITIAL_BYTES_PER_PIXEL, SizeEstimate.parse("").bytesPerPixel)
        assertEquals(SizeEstimate.INITIAL_BYTES_PER_PIXEL, SizeEstimate.parse("garbage -1 NaN").bytesPerPixel)
        assertEquals(0.6, SizeEstimate.parse("0.6 x").bytesPerPixel, 1e-12)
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
