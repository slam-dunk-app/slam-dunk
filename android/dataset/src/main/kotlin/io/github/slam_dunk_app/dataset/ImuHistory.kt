package io.github.slam_dunk_app.dataset

/**
 * The most recent IMU samples, kept while the IMU runs, whether or not something is recording.
 *
 * - A recording starts with the samples from just before it ([since]). Camera frames reach the app
 *   about 100 ms after their timestamp, IMU samples within a few ms, so without these the first
 *   frames of a recording would come before its first IMU sample.
 * - The kept samples' span gives the rate the IMU actually delivers ([rateHz]). It can differ from
 *   the sensor's nominal rate by a few percent (463 Hz instead of 480 Hz on the Pixel 9a), and is
 *   known before a recording starts, so it can go in a header that's sent first.
 *
 * A gap of more than [MAX_GAP_NS] (the IMU was stopped, or stalled) starts the history over, so
 * both are only ever from samples without a gap. A sample not newer than the newest is ignored.
 * Not thread-safe.
 */
class ImuHistory(private val capacity: Int = CAPACITY) {
    private val samples = arrayOfNulls<ImuSample>(capacity)
    private var added = 0L

    init {
        require(capacity >= 2)
    }

    /** Number of samples kept. */
    val size: Int
        get() = minOf(added, capacity.toLong()).toInt()

    /** The newest sample's timestamp, or null if there's none. */
    val newestNs: Long?
        get() = if (added == 0L) null else at(size - 1).timeNs

    fun add(sample: ImuSample) {
        val newest = newestNs
        if (newest != null && sample.timeNs <= newest) return
        if (newest != null && sample.timeNs - newest > MAX_GAP_NS) clear()
        samples[(added % capacity).toInt()] = sample
        added++
    }

    fun clear() {
        samples.fill(null)
        added = 0
    }

    /**
     * The average rate over the kept samples, in Hz: (n − 1) over the time from the first to the
     * last. Null with fewer than [minSamples], which would make it imprecise.
     */
    fun rateHz(minSamples: Int = MIN_SAMPLES_FOR_RATE): Double? {
        val n = size
        if (n < maxOf(2, minSamples)) return null
        val span = at(n - 1).timeNs - at(0).timeNs
        return if (span > 0) (n - 1) * 1e9 / span else null
    }

    /** The kept samples at or after [fromNs], oldest first. */
    fun since(fromNs: Long): List<ImuSample> {
        val n = size
        var first = n
        while (first > 0 && at(first - 1).timeNs >= fromNs) first--
        return List(n - first) { at(first + it) }
    }

    /** The [i]th kept sample, oldest first. */
    private fun at(i: Int): ImuSample {
        val oldest = if (added <= capacity) 0L else added - capacity
        return samples[((oldest + i) % capacity).toInt()]!!
    }

    companion object {
        /** About 2 s at 480 Hz; 1 s even at 1 kHz. */
        const val CAPACITY = 1024

        /**
         * Half a second at 480 Hz. The rate over that many samples is within 0.02 % of the
         * rate over a whole minute (measured on the Pixel 9a).
         */
        const val MIN_SAMPLES_FOR_RATE = 250

        /**
         * How far back from its start a recording is given IMU samples: well beyond the camera's
         * delay (about 100 ms on the Pixel 9a), so its first frames are covered. The writer keeps
         * only those from shortly before the first frame ([SampleMerger.IMU_LEAD_NS]).
         */
        const val PREROLL_NS = 500_000_000L

        /** A gap that starts the history over: far beyond the jitter of any phone IMU. */
        const val MAX_GAP_NS = 100_000_000L
    }
}
