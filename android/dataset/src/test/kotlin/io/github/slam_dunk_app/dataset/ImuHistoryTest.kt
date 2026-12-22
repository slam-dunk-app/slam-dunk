package io.github.slam_dunk_app.dataset

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImuHistoryTest {
    private fun sample(t: Long) = ImuSample(t, 0.0, 0.0, 0.0, 0.0, 0.0, 9.8)

    @Test
    fun `rate is the measured one, not a nominal one`() {
        val h = ImuHistory(capacity = 600)
        // 463 Hz with ±30 µs jitter, as the Pixel 9a delivers.
        val period = 1e9 / 463
        for (i in 0 until 1000) h.add(sample((i * period).toLong() + if (i % 2 == 0) 30_000 else -30_000))
        assertEquals(600, h.size)
        assertEquals(463.0, h.rateHz()!!, 0.05)
    }

    @Test
    fun `no rate from too few samples`() {
        val h = ImuHistory()
        for (i in 0 until 249) h.add(sample(i * 2_000_000L))
        assertNull(h.rateHz())
        h.add(sample(249 * 2_000_000L))
        assertEquals(500.0, h.rateHz()!!, 1e-9)
    }

    @Test
    fun `since gives the newest samples in order, across the wrap`() {
        val h = ImuHistory(capacity = 4)
        for (t in 1L..6L) h.add(sample(t * 10))
        assertEquals(listOf(30L, 40L, 50L, 60L), h.since(0).map { it.timeNs })
        assertEquals(listOf(50L, 60L), h.since(45).map { it.timeNs })
        assertEquals(listOf(50L, 60L), h.since(50).map { it.timeNs })
        assertEquals(emptyList(), h.since(61).map { it.timeNs })
        assertEquals(60L, h.newestNs)
    }

    @Test
    fun `clear forgets everything`() {
        val h = ImuHistory(capacity = 4)
        for (t in 1L..6L) h.add(sample(t))
        h.clear()
        assertEquals(0, h.size)
        assertNull(h.newestNs)
        assertEquals(emptyList(), h.since(Long.MIN_VALUE))
        h.add(sample(100))
        assertEquals(listOf(100L), h.since(0).map { it.timeNs })
    }

    @Test
    fun `a gap starts the history over`() {
        val h = ImuHistory()
        for (i in 0 until 300) h.add(sample(i * 2_000_000L))
        h.add(sample(10_000_000_000L)) // stopped and started again
        assertEquals(1, h.size)
        assertNull(h.rateHz())
        h.add(sample(9_000_000_000L)) // back in time: a late one from before
        assertEquals(listOf(10_000_000_000L), h.since(0).map { it.timeNs })
    }

    private class Started(val framesBeforeImu: Long, val images: Long, val bagStartNs: Long, val firstImageNs: Long)

    /**
     * Records from 1 s on, as the app does: frames arrive 100 ms after their timestamp, IMU
     * samples 2 ms after. The IMU runs from [imuFromNs]. With [withHistory], the recording starts
     * with the IMU samples from before it.
     */
    private fun start(withHistory: Boolean, imuFromNs: Long = 0): Started {
        val pressNs = 1_000_000_000L
        val arrivals = ArrayList<Pair<Long, Sample>>()
        for (t in imuFromNs..3_000_000_000L step 2_160_000L) arrivals += t + 2_000_000 to sample(t)
        val frames = (0L..3_000_000_000L step 33_333_333L).toList()
        for (t in frames) arrivals += t + 100_000_000 to FrameSample(t, ByteArray(4), 0, 2, 2, 2) {}
        arrivals.sortBy { it.first }

        val dir = File(Files.createTempDirectory("history").toFile(), "rec")
        val writer = DatasetWriter(dir, RecordingInfo(), Compression.None, "test")
        val merger = SampleMerger(writer, withImu = true)
        val history = ImuHistory()
        var started = false
        for ((arrival, s) in arrivals) {
            if (arrival < pressNs) {
                if (s is ImuSample) history.add(s)
                continue
            }
            if (!started) {
                started = true
                val newest = history.newestNs
                if (withHistory && newest != null) history.since(newest - ImuHistory.PREROLL_NS).forEach(merger::add)
            }
            merger.add(s)
        }
        merger.finish()
        val summary = writer.finish()
        val firstTaken = frames.first { it + 100_000_000 >= pressNs }
        val firstImage = frames[frames.indexOf(firstTaken) + merger.stats.framesBeforeImu.toInt()]
        return Started(merger.stats.framesBeforeImu, summary.counts[Topic.IMAGE] ?: 0, summary.startNs, firstImage)
    }

    @Test
    fun `samples from before a recording cover its first frames`() {
        val without = start(withHistory = false)
        assertEquals(3L, without.framesBeforeImu, "what the first recordings lost")
        val with = start(withHistory = true)
        assertEquals(0L, with.framesBeforeImu)
        assertEquals(without.images + 3, with.images)
    }

    @Test
    fun `the recording begins shortly before its first image, not half a second`() {
        val r = start(withHistory = true)
        val lead = r.firstImageNs - r.bagStartNs
        assertTrue(lead in 0..SampleMerger.IMU_LEAD_NS, "IMU begins $lead ns before the first image")
    }

    @Test
    fun `an IMU started just before the recording covers what it can`() {
        // On 20 ms before the press: not enough to cover the first frames, nor for a rate.
        val r = start(withHistory = true, imuFromNs = 980_000_000L)
        assertEquals(true, r.framesBeforeImu in 1L..2L, "dropped ${r.framesBeforeImu}")
        assertTrue(r.bagStartNs <= r.firstImageNs)
    }
}
