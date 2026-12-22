package io.github.slam_dunk_app.dataset

import java.util.PriorityQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** One measurement on its way into a dataset. All times are on the one clock of the dataset. */
sealed class Sample(val timeNs: Long) {
    internal abstract val order: Int
}

class ImuSample(
    timeNs: Long,
    val gx: Double, val gy: Double, val gz: Double,
    val ax: Double, val ay: Double, val az: Double,
) : Sample(timeNs) {
    override val order = 0
}

/**
 * An image and its metadata. [release] is called once the image is written or dropped, so the
 * caller can reuse [data].
 */
class FrameSample(
    timeNs: Long,
    val data: ByteArray,
    val offset: Int,
    val rowStride: Int,
    val width: Int,
    val height: Int,
    val exposureTimeS: Double = Double.NaN,
    val rollingShutterReadoutS: Double = Double.NaN,
    val iso: Float = Float.NaN,
    val focusDistanceDiopters: Float = Float.NaN,
    /** Gain the image processor adds after the sensor; 1 = none. */
    val postRawGain: Float = Float.NaN,
    val release: () -> Unit = {},
) : Sample(timeNs) {
    override val order = 1
}

class GpsSample(
    timeNs: Long,
    val latitude: Double,
    val longitude: Double,
    val altitude: Double,
    val status: Int = 0,
    val service: Int = 0,
    val covariance: DoubleArray? = null,
    val covarianceType: Int = 0,
) : Sample(timeNs) {
    override val order = 2
}

/**
 * One magnetometer sample in tesla, in the IMU's axes. [bias] is the platform's estimate of the
 * phone's own field (hard-iron bias) for raw values, in tesla, or null.
 */
class MagSample(
    timeNs: Long,
    val x: Double, val y: Double, val z: Double,
    val bias: DoubleArray? = null,
) : Sample(timeNs) {
    override val order = 3
}

/** One barometer sample: air pressure in pascal. */
class PressureSample(timeNs: Long, val pascal: Double) : Sample(timeNs) {
    override val order = 4
}

/** Counts of what didn't make it into the dataset, and why. */
data class MergeStats(
    val framesBeforeImu: Long = 0,
    val framesAfterImu: Long = 0,
    val framesOutOfOrder: Long = 0,
    val imuOutOfOrder: Long = 0,
    val late: Long = 0,
)

/**
 * Puts samples from several sources (each in its own time order, arriving with some delay) into
 * one time order, and enforces the format's rule that the IMU covers every image: images before
 * the first IMU sample and after the last one are dropped. IMU samples more than [IMU_LEAD_NS]
 * before the first image are dropped too: a recorder may pass some from before its start, so its
 * first images are covered, but the dataset needn't begin long before them. If no image comes
 * within [LEAD_WAIT_NS] of IMU data, the IMU is all kept (no image may ever come).
 *
 * A sample is written once a sample [delayNs] newer has arrived from any source, or at [finish].
 * Samples arriving later than that are still written, but out of order (counted in
 * [MergeStats.late]). With IMU, an image is written only once an IMU sample at or after it has
 * arrived; if none comes within [imuWaitNs], the image is dropped. Not thread-safe: use it from
 * one thread.
 */
class SampleMerger(
    private val writer: DatasetWriter,
    /** Whether images need IMU coverage, i.e. whether IMU data is being recorded. */
    private val withImu: Boolean,
    private val delayNs: Long = DEFAULT_DELAY_NS,
    private val imuWaitNs: Long = 2_000_000_000L,
) {
    private var newestImu = Long.MIN_VALUE
    private var sequence = 0L
    private val queue = PriorityQueue<Pair<Sample, Long>>(
        compareBy<Pair<Sample, Long>>({ it.first.timeNs }, { it.first.order }, { it.second }),
    )
    private var newest = Long.MIN_VALUE
    private var lastWritten = Long.MIN_VALUE
    private var lastImu = Long.MIN_VALUE
    private var lastFrame = Long.MIN_VALUE
    /**
     * With IMU, the IMU samples and other sensors' samples before the first image, in time order:
     * the first image decides which IMU samples are kept, and the rest waits to stay in time order.
     */
    private val lead = ArrayDeque<Sample>()
    /** Whether samples before the first image still wait in [lead]. */
    private var leading = withImu
    var stats = MergeStats()
        private set

    fun add(sample: Sample) {
        if (sample.timeNs < lastWritten) stats = stats.copy(late = stats.late + 1)
        queue.add(sample to sequence++)
        newest = maxOf(newest, sample.timeNs)
        if (sample is ImuSample) newestImu = maxOf(newestImu, sample.timeNs)
        while (queue.isNotEmpty()) {
            val head = queue.peek().first
            if (head.timeNs > newest - delayNs) break
            if (withImu && head is FrameSample && newestImu < head.timeNs) {
                // Not yet covered by the IMU: wait, unless the IMU seems to have stopped.
                if (newest - head.timeNs < imuWaitNs) break
                queue.poll()
                stats = stats.copy(framesAfterImu = stats.framesAfterImu + 1)
                head.release()
                continue
            }
            write(queue.poll().first, coverUntil = Long.MAX_VALUE)
        }
    }

    companion object {
        /** Long enough for GPS fixes, which arrive a few hundred ms after their timestamp. */
        const val DEFAULT_DELAY_NS = 500_000_000L

        /**
         * How long before the first image the IMU data begins: beyond any plausible offset
         * between the camera's and the IMU's timestamps (tens of ms), which odometry may estimate.
         */
        const val IMU_LEAD_NS = 50_000_000L

        /**
         * How long the IMU waits for the first image before it's all kept: well beyond the half
         * second a recorder passes from before its start, and the camera's delay.
         */
        const val LEAD_WAIT_NS = 2_000_000_000L
    }

    /** Writes everything still waiting. Images after the last IMU sample are dropped. */
    fun finish() {
        val lastImuQueued = queue.filter { it.first is ImuSample }.maxOfOrNull { it.first.timeNs } ?: Long.MIN_VALUE
        val coverUntil = if (withImu) maxOf(lastImu, lastImuQueued) else Long.MAX_VALUE
        while (queue.isNotEmpty()) write(queue.poll().first, coverUntil)
        // No image at all: keep the IMU.
        flushLead(Long.MIN_VALUE)
    }

    /** Writes what waited for the first image: the IMU from [fromNs] on (its newest sample in any case), and the rest. */
    private fun flushLead(fromNs: Long) {
        val newestImu = lead.lastOrNull { it is ImuSample }?.timeNs ?: Long.MIN_VALUE
        for (s in lead) {
            when (s) {
                is ImuSample -> if (s.timeNs >= minOf(fromNs, newestImu)) writeImu(s)
                is FrameSample -> Unit
                else -> writeOther(s)
            }
        }
        lead.clear()
        leading = false
    }

    private fun writeImu(s: ImuSample) = writer.imu(s.timeNs, s.gx, s.gy, s.gz, s.ax, s.ay, s.az)

    private fun writeGps(s: GpsSample) = writer.gps(
        s.timeNs, s.latitude, s.longitude, s.altitude, s.status, s.service, s.covariance, s.covarianceType,
    )

    /** GPS, magnetometer and barometer: written as they come, no rules about the images. */
    private fun writeOther(s: Sample) {
        when (s) {
            is GpsSample -> writeGps(s)
            is MagSample -> writer.magneticField(s.timeNs, s.x, s.y, s.z, s.bias)
            is PressureSample -> writer.pressure(s.timeNs, s.pascal)
            is ImuSample, is FrameSample -> error("not another sensor's sample")
        }
    }

    /** Releases waiting images without writing them, e.g. after a write error. */
    fun discard() {
        while (queue.isNotEmpty()) (queue.poll().first as? FrameSample)?.release?.invoke()
        lead.clear()
    }

    private fun write(sample: Sample, coverUntil: Long) {
        lastWritten = maxOf(lastWritten, sample.timeNs)
        when (sample) {
            is ImuSample -> {
                if (sample.timeNs <= lastImu) {
                    stats = stats.copy(imuOutOfOrder = stats.imuOutOfOrder + 1)
                    return
                }
                lastImu = sample.timeNs
                if (leading) {
                    // Before the first image: wait to see which are needed. All of them are kept
                    // if no image comes for long; until then they're only collected.
                    lead.addLast(sample)
                    val first = lead.first { it is ImuSample }.timeNs
                    if (sample.timeNs - first > LEAD_WAIT_NS) flushLead(Long.MIN_VALUE)
                } else {
                    writeImu(sample)
                }
            }
            is FrameSample -> try {
                when {
                    sample.timeNs <= lastFrame -> stats = stats.copy(framesOutOfOrder = stats.framesOutOfOrder + 1)
                    withImu && lastImu == Long.MIN_VALUE -> stats = stats.copy(framesBeforeImu = stats.framesBeforeImu + 1)
                    sample.timeNs > coverUntil -> stats = stats.copy(framesAfterImu = stats.framesAfterImu + 1)
                    else -> {
                        if (leading) flushLead(sample.timeNs - IMU_LEAD_NS)
                        lastFrame = sample.timeNs
                        writer.image(sample.timeNs, sample.data, sample.offset, sample.rowStride, sample.width, sample.height, metadataFollows = true)
                        writer.frameMetadata(
                            sample.timeNs, sample.exposureTimeS, sample.rollingShutterReadoutS,
                            sample.iso, sample.focusDistanceDiopters, sample.postRawGain,
                        )
                    }
                }
            } finally {
                sample.release()
            }
            is GpsSample, is MagSample, is PressureSample -> if (leading) lead.addLast(sample) else writeOther(sample)
        }
    }
}

/**
 * Writes samples on a thread of its own, so that cameras and sensors never wait for the disk.
 *
 * [offer] never blocks. If the writer falls behind by more than [maxQueuedFrames] images, new
 * images are dropped (and counted) rather than running out of memory. A write error stops the
 * writer; [failure] then holds it and [onError] is called once, on the writer thread.
 */
class AsyncDatasetWriter(
    private val writer: DatasetWriter,
    withImu: Boolean,
    private val maxQueuedFrames: Int = 8,
    private val onError: (Throwable) -> Unit = {},
) {
    private val merger = SampleMerger(writer, withImu)
    private val queue = LinkedBlockingQueue<Any>()
    private val queuedFrames = AtomicLong()
    private val droppedFrames = AtomicLong()
    private val bytes = AtomicLong()

    @Volatile
    var failure: Throwable? = null
        private set

    @Volatile
    private var accepting = true

    private val thread = Thread(::run, "dataset-writer").apply {
        priority = Thread.NORM_PRIORITY + 1
        start()
    }

    /** Compressed bytes on disk so far, updated about once per image. Never goes down. */
    val bytesWritten: Long
        get() = bytes.get()

    /** Images dropped because the writer couldn't keep up. */
    val framesDropped: Long
        get() = droppedFrames.get()

    private val lock = Any()

    /** Returns false (and releases a frame) if the sample wasn't taken. */
    fun offer(sample: Sample): Boolean {
        synchronized(lock) {
            // Under the lock, so no sample can slip in behind the finish marker.
            if (accepting && failure == null) {
                if (sample !is FrameSample) {
                    queue.put(sample)
                    return true
                }
                if (queuedFrames.get() < maxQueuedFrames) {
                    queuedFrames.incrementAndGet()
                    queue.put(sample)
                    return true
                }
                droppedFrames.incrementAndGet()
            }
        }
        (sample as? FrameSample)?.release?.invoke()
        return false
    }

    /**
     * Stops taking samples, writes everything taken and finishes the dataset. Returns null if the
     * writer failed (see [failure]); the dataset is then left unfinished, for recovery.
     */
    fun finish(finalInfo: (MergeStats) -> RecordingInfo?): Result? {
        synchronized(lock) {
            accepting = false
            queue.put(Finish(finalInfo))
        }
        thread.join()
        return result
    }

    class Result(val summary: DatasetWriter.Summary, val stats: MergeStats, val framesDropped: Long)

    private class Finish(val finalInfo: (MergeStats) -> RecordingInfo?)

    @Volatile
    private var result: Result? = null

    private fun releaseQueued() {
        while (true) {
            val item = queue.poll() ?: break
            (item as? FrameSample)?.release?.invoke()
        }
    }

    private fun run() {
        try {
            while (true) {
                when (val item = queue.poll(1, TimeUnit.SECONDS) ?: continue) {
                    is Finish -> {
                        merger.finish()
                        val summary = writer.finish(item.finalInfo(merger.stats))
                        result = Result(summary, merger.stats, droppedFrames.get())
                        releaseQueued()
                        return
                    }
                    is Sample -> {
                        if (item is FrameSample) queuedFrames.decrementAndGet()
                        merger.add(item)
                        if (item is FrameSample) bytes.set(writer.bytesOnDisk)
                    }
                }
            }
        } catch (t: Throwable) {
            failure = t
            accepting = false
            merger.discard()
            releaseQueued()
            writer.close()
            onError(t)
        }
    }
}
