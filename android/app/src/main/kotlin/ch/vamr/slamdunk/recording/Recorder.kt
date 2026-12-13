package ch.vamr.slamdunk.recording

import android.os.SystemClock
import android.util.Log
import ch.vamr.dataset.AsyncDatasetWriter
import ch.vamr.dataset.DatasetWriter
import ch.vamr.dataset.FrameSample
import ch.vamr.dataset.GpsSample
import ch.vamr.dataset.ImuSample
import ch.vamr.dataset.RecordingInfo
import ch.vamr.slamdunk.capture.CapturedFrame
import java.io.File

/**
 * One recording in progress: takes frames, IMU samples and GPS fixes from the capture threads and
 * hands them to the dataset writer's thread. Thread-safe.
 */
class Recorder(
    val dir: File,
    private val info: RecordingInfo,
    val withImu: Boolean,
    val withGps: Boolean,
    library: String,
    private val onWriteError: (Throwable) -> Unit,
) {
    private val writer = DatasetWriter(dir, info, ZstdCompression, library)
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
            f.exposureTimeS, f.rollingShutterReadoutS, f.iso, f.focusDistanceDiopters,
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
            val hasImu = withImu && writer.counts().keys.any { it == ch.vamr.dataset.Topic.IMU }
            info.copy(
                camera = info.camera?.let { c -> c.copy(rollingShutterReadoutS = c.rollingShutterReadoutS ?: readout?.let { Math.round(it * 1e6) / 1e6 }) },
                imu = if (hasImu) info.imu else null,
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
