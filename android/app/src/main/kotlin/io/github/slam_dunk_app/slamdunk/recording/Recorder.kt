package io.github.slam_dunk_app.slamdunk.recording

import android.os.SystemClock
import android.util.Log
import io.github.slam_dunk_app.dataset.AsyncDatasetWriter
import io.github.slam_dunk_app.dataset.DatasetWriter
import io.github.slam_dunk_app.dataset.FrameSample
import io.github.slam_dunk_app.dataset.GpsSample
import io.github.slam_dunk_app.dataset.Images
import io.github.slam_dunk_app.dataset.ImuSample
import io.github.slam_dunk_app.dataset.MagSample
import io.github.slam_dunk_app.dataset.PressureSample
import io.github.slam_dunk_app.dataset.RecordingInfo
import io.github.slam_dunk_app.dataset.Sample
import io.github.slam_dunk_app.dataset.Topic
import io.github.slam_dunk_app.slamdunk.capture.CapturedFrame
import java.io.File

/**
 * One recording in progress: takes frames, IMU samples, GPS fixes and magnetometer and barometer
 * samples from the capture threads and hands them to the dataset writer's thread. Thread-safe.
 * Images are stored as JPEG of [jpegQuality], or lossless if it's null; [info] says the same.
 */
class Recorder(
    val dir: File,
    private val info: RecordingInfo,
    val withImu: Boolean,
    val withGps: Boolean,
    val withMagnetometer: Boolean,
    val withBarometer: Boolean,
    jpegQuality: Int?,
    library: String,
    private val onWriteError: (Throwable) -> Unit,
) {
    private val writer = DatasetWriter(
        dir, info, ZstdCompression, library,
        images = jpegQuality?.let { Images.Jpeg(it, AndroidJpeg()) } ?: Images.Lossless,
    )
    private val async = AsyncDatasetWriter(writer, withImu, onError = onWriteError)

    @Volatile
    private var takingFrames = true

    @Volatile
    var lastFrameNs = Long.MIN_VALUE
        private set

    @Volatile
    var firstFrameNs = Long.MIN_VALUE
        private set

    private val readouts = ArrayList<Double>()

    val startedAtElapsed: Long = SystemClock.elapsedRealtime()

    /** Compressed bytes on disk so far; lags by up to a chunk (about 4 MB uncompressed). */
    val bytesWritten: Long
        get() = async.bytesWritten

    val failure: Throwable?
        get() = async.failure

    fun frame(f: CapturedFrame) {
        if (!takingFrames) {
            f.release()
            return
        }
        val sample = FrameSample(
            f.timeNs, f.data, 0, f.width, f.width, f.height,
            f.exposureTimeS, f.rollingShutterReadoutS, f.iso, f.focusDistanceDiopters, f.postRawGain,
        ) { f.release() }
        if (async.offer(sample)) {
            if (firstFrameNs == Long.MIN_VALUE) firstFrameNs = f.timeNs
            lastFrameNs = f.timeNs
            if (readouts.size < 64 && f.rollingShutterReadoutS.isFinite()) synchronized(readouts) { readouts += f.rollingShutterReadoutS }
        }
    }

    fun imu(s: ImuSample) {
        if (withImu) async.offer(s)
    }

    fun gps(s: GpsSample) {
        if (withGps) async.offer(s)
    }

    private val magRate = Rate()
    private val pressureRate = Rate()

    /** A magnetometer or barometer sample. */
    fun sensor(s: Sample) {
        when (s) {
            is MagSample -> if (withMagnetometer && async.offer(s)) magRate.add(s.timeNs)
            is PressureSample -> if (withBarometer && async.offer(s)) pressureRate.add(s.timeNs)
            else -> Unit
        }
    }

    /** The rate of a stream as recorded. */
    private class Rate {
        private var count = 0L
        private var firstNs = 0L
        private var lastNs = 0L

        @Synchronized
        fun add(timeNs: Long) {
            if (count++ == 0L) firstNs = timeNs
            lastNs = timeNs
        }

        /** In Hz, to 0.1; null with too few samples. */
        @Synchronized
        fun hz(): Double? = if (count >= 2 && lastNs > firstNs) Math.round((count - 1) * 1e10 / (lastNs - firstNs)) / 10.0 else null
    }

    /**
     * Stops taking frames, waits (briefly) for the IMU to pass the last frame, and finishes the
     * dataset. Blocks: call off the main thread. Returns null if writing failed.
     */
    fun finish(imuLastSampleNs: () -> Long, extra: Map<String, Any?>): AsyncDatasetWriter.Result? {
        takingFrames = false
        if (withImu) {
            val deadline = SystemClock.elapsedRealtime() + 500
            while (imuLastSampleNs() < lastFrameNs && SystemClock.elapsedRealtime() < deadline) Thread.sleep(10)
        }
        val readout = synchronized(readouts) { readouts.sorted().getOrNull(readouts.size / 2) }
        return async.finish { stats ->
            val counts = writer.counts()
            val hasImu = withImu && Topic.IMU in counts
            info.copy(
                camera = info.camera?.let { c -> c.copy(rollingShutterReadoutS = c.rollingShutterReadoutS ?: readout?.let { Math.round(it * 1e6) / 1e6 }) },
                imu = if (hasImu) info.imu else null,
                // As delivered over the recording; without data, no section.
                magnetometer = info.magnetometer?.takeIf { Topic.MAG in counts }?.let { it.copy(rateHz = magRate.hz() ?: it.rateHz) },
                barometer = info.barometer?.takeIf { Topic.PRESSURE in counts }?.let { it.copy(rateHz = pressureRate.hz() ?: it.rateHz) },
                extra = info.extra + extra + mapOf(
                    "dropped" to mapOf(
                        "frames_writer_behind" to async.framesDropped,
                        "frames_before_imu" to stats.framesBeforeImu,
                        "frames_after_imu" to stats.framesAfterImu,
                    ),
                ),
            )
        }.also { if (it == null) Log.e("Recorder", "writing failed", async.failure) }
    }
}
