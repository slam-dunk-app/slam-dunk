package io.github.slam_dunk_app.dataset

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
 *
 * Lossless and JPEG images differ about sixfold, so each way of storing them has its own estimate.
 */
class SizeEstimate private constructor(private val recent: List<Double>, private val initial: Double) {
    /** Bytes of dataset per image pixel, IMU and GPS included. */
    val bytesPerPixel: Double
        get() = recent.maxOrNull() ?: initial

    fun bytesPerSecond(width: Int, height: Int, fps: Double): Double = width.toDouble() * height * fps * bytesPerPixel

    /** Adds what a finished recording took; recordings too short to tell are ignored. */
    fun learn(summary: DatasetWriter.Summary, width: Int, height: Int): SizeEstimate {
        val frames = summary.images
        if (frames < MIN_FRAMES || width <= 0 || height <= 0 || summary.bytes <= 0) return this
        val perPixel = summary.bytes.toDouble() / (frames.toDouble() * width * height)
        return SizeEstimate((recent + perPixel).takeLast(KEEP), initial)
    }

    /** For storing, e.g. in preferences; [parse] reads it back. */
    fun serialize(): String = recent.joinToString(" ")

    companion object {
        /**
         * Before the first lossless recording. Two 67 s recordings on a Pixel 9a (1024 × 768,
         * 30 fps) took 0.56 (bright) and 0.62 (partly dark).
         */
        const val INITIAL_LOSSLESS = 0.65

        /**
         * Before the first JPEG recording (quality 90). A bright 10 s recording on a Pixel 9a took
         * 0.10; dark, noisy scenes take more.
         */
        const val INITIAL_JPEG = 0.15

        /** How many recordings the estimate remembers. */
        const val KEEP = 5

        /** About 2 s at 30 fps: shorter recordings say too little. */
        const val MIN_FRAMES = 60

        /** No recordings yet, for images stored as [jpeg] says. */
        fun initial(jpeg: Boolean) = SizeEstimate(emptyList(), if (jpeg) INITIAL_JPEG else INITIAL_LOSSLESS)

        /** Reads what [serialize] wrote; anything unreadable counts as no recordings yet. */
        fun parse(text: String?, jpeg: Boolean): SizeEstimate = SizeEstimate(
            text.orEmpty().split(' ')
                .mapNotNull { it.toDoubleOrNull()?.takeIf { v -> v.isFinite() && v > 0 } }
                .takeLast(KEEP),
            if (jpeg) INITIAL_JPEG else INITIAL_LOSSLESS,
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
