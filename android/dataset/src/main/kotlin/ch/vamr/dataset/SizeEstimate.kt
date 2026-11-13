package ch.vamr.dataset

/**
 * How many bytes a recording takes per second, learned from earlier recordings on the same phone.
 *
 * It learns bytes per image pixel, not bytes per second. Images are compressed a few frames per
 * chunk, so bytes per pixel barely depend on the frame rate or the resolution, and the rate for any
 * camera setting follows from them. The IMU and GPS are counted in (about 1% at 30 fps), which
 * errs slightly high at higher frame rates.
 *
 * How well images compress depends on the scene: dark, noisy scenes compress worse. So the estimate
 * is the largest of the last few recordings. A time left that is a little short costs nothing; one
 * that is too long stops a recording early.
 */
class SizeEstimate private constructor(private val recent: List<Double>) {
    /** Bytes of dataset per image pixel, IMU and GPS included. */
    val bytesPerPixel: Double
        get() = recent.maxOrNull() ?: INITIAL_BYTES_PER_PIXEL

    fun bytesPerSecond(width: Int, height: Int, fps: Double): Double = width.toDouble() * height * fps * bytesPerPixel

    /** Adds what a finished recording took; recordings too short to tell are ignored. */
    fun learn(summary: DatasetWriter.Summary, width: Int, height: Int): SizeEstimate {
        val frames = summary.counts[Topic.IMAGE] ?: 0
        if (frames < MIN_FRAMES || width <= 0 || height <= 0 || summary.bytes <= 0) return this
        val perPixel = summary.bytes.toDouble() / (frames.toDouble() * width * height)
        return SizeEstimate((recent + perPixel).takeLast(KEEP))
    }

    /** For storing, e.g. in preferences; [parse] reads it back. */
    fun serialize(): String = recent.joinToString(" ")

    companion object {
        /**
         * Before the first recording. Two 67 s recordings on a Pixel 9a (1024 × 768, 30 fps) took
         * 0.56 (bright) and 0.62 (partly dark).
         */
        const val INITIAL_BYTES_PER_PIXEL = 0.65

        /** How many recordings the estimate remembers. */
        const val KEEP = 5

        /** About 2 s at 30 fps: shorter recordings say too little. */
        const val MIN_FRAMES = 60

        val INITIAL = SizeEstimate(emptyList())

        /** Reads what [serialize] wrote; anything unreadable counts as no recordings yet. */
        fun parse(text: String?): SizeEstimate = SizeEstimate(
            text.orEmpty().split(' ')
                .mapNotNull { it.toDoubleOrNull()?.takeIf { v -> v.isFinite() && v > 0 } }
                .takeLast(KEEP),
        )
    }
}

/**
 * A recording's own rate over its last [windowMs], from the bytes written so far, sampled now and
 * then. Recent rather than since the start, so a dark stretch after a long bright one shows at once.
 */
class RecentRate(private val windowMs: Long = 10_000, private val minSpanMs: Long = 3_000) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    fun add(timeMs: Long, bytes: Long) {
        samples.addLast(timeMs to bytes)
        // Keep the newest sample at or before the window's start, so the window stays full.
        while (samples.size > 2 && samples[1].first <= timeMs - windowMs) samples.removeFirst()
    }

    /** Null until the samples span [minSpanMs]. */
    fun bytesPerSecond(): Double? {
        if (samples.size < 2) return null
        val (t0, b0) = samples.first()
        val (t1, b1) = samples.last()
        if (t1 - t0 < minSpanMs) return null
        return (b1 - b0) * 1000.0 / (t1 - t0)
    }
}
