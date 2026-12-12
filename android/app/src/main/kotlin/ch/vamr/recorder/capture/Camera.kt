package ch.vamr.recorder.capture

import android.annotation.SuppressLint
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.view.Surface
import ch.vamr.core.Measurements
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ln
import kotlin.math.exp

/** One image from the camera, on the dataset's clock (boot time), with its metadata. */
class CapturedFrame(
    val timeNs: Long,
    val data: ByteArray,
    val width: Int,
    val height: Int,
    val exposureTimeS: Double,
    val rollingShutterReadoutS: Double,
    val iso: Float,
    val focusDistanceDiopters: Float,
    private val onRelease: (ByteArray) -> Unit,
) {
    private var released = false

    /** Gives the buffer back. Call exactly once, from any thread. */
    @Synchronized
    fun release() {
        if (released) return
        released = true
        onRelease(data)
    }
}

/** How the camera's timestamps relate to the IMU's clock (boot time). */
enum class CameraClock {
    /** Not known yet: no frame seen. */
    UNKNOWN,

    /** The camera stamps frames with boot time, like the IMU. */
    BOOT_TIME,

    /** The camera uses the monotonic clock; frames are converted to boot time by a measured offset. */
    CONVERTED,

    /** The camera's clock can't be related to the IMU's: record the camera only. */
    NOT_COMPARABLE,
}

/**
 * The camera, configured for recording: fixed focus, stabilisation and distortion
 * correction off, at [fps] frames per second, and our own auto-exposure with exposure time capped at
 * [Exposure.MAX_EXPOSURE_NS] (see [Exposure]). Frames are copied out as 8-bit grayscale (the Y
 * plane), in sensor orientation.
 *
 * All camera work happens on a thread of its own; [Listener] callbacks come on it too.
 */
class Camera(
    private val manager: CameraManager,
    /** The camera it runs. */
    val choice: CameraChoice,
    /** One of the choice's [CameraChoice.frameRates]. */
    val fps: Int,
    private val listener: Listener,
) {
    interface Listener {
        fun onOpened() {}

        /** Called for every frame; the receiver must [CapturedFrame.release] it. */
        fun onFrame(frame: CapturedFrame)

        /** The camera is gone: [inUse] if another app took it, otherwise an error. */
        fun onClosed(inUse: Boolean, error: Boolean) {}

        fun onClock(clock: CameraClock) {}
    }

    private val capture = choice.capture(fps)
    /** Frames from the camera, before keeping every n-th (camera thread). */
    private var sourceFrames = 0L
    /** Timestamps of the frames kept over the last few seconds, for [measuredFps]. */
    private val recent = ArrayDeque<Long>()
    private var firstFrameNs = 0L

    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val width = choice.size.width
    private val height = choice.size.height
    private val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 6)
    private val poolSize = maxOf(POOL_SIZE, fps)
    private val pool = ArrayBlockingQueue<ByteArray>(poolSize)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private val results = LinkedHashMap<Long, CaptureResult>()
    private val pending = LinkedHashMap<Long, PendingImage>()
    private val exposure = Exposure(choice.characteristics)
    private var awbLocked = false
    private var framesSeen = 0
    private var clock = if (choice.timestampOnBootClock && Overrides.bootClock) CameraClock.BOOT_TIME else CameraClock.UNKNOWN
    private var clockOffsetNs = 0L
    private var clockReported = false
    private val clockSamples = ArrayList<Pair<Long, Long>>()
    private var closed = false

    /** Frames dropped because no buffer was free (the consumer fell behind). */
    val framesDropped = AtomicLong()

    /** The rolling shutter's readout time the last frame reported, in ms; null if frames don't. */
    @Volatile
    var readoutMs: Double? = null
        private set

    /**
     * Stabilisation as the capture results show it: on once any result shows optical or video
     * stabilisation on; off while results confirm both off; unknown until then, or where they
     * don't say.
     */
    @Volatile
    var stabilisation = Measurements.Stabilisation.UNKNOWN
        private set

    /**
     * Exposes for the bright parts of the image rather than its mean: while the main screen looks
     * for pairing codes, a code on a laptop screen in a dim room would otherwise burn out.
     */
    @Volatile
    var protectHighlights = false

    /** The app sets exposure time and ISO itself. */
    val manualExposure: Boolean
        get() = exposure.manual != null

    private class PendingImage(val timeNs: Long, val data: ByteArray)

    init {
        repeat(poolSize) { pool.add(ByteArray(width * height)) }
        reader.setOnImageAvailableListener(::onImage, handler)
    }

    /** Opens the camera and starts streaming, with the preview into [preview] if given. */
    @SuppressLint("MissingPermission") // the caller checks the camera permission
    fun open(preview: SurfaceTexture?) {
        handler.post {
            if (closed) return@post
            preview?.setDefaultBufferSize(width, height)
            previewSurface = preview?.let(::Surface)
            try {
                manager.openCamera(choice.logicalId, executor, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (closed) {
                            camera.close()
                            return
                        }
                        device = camera
                        startSession(camera)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        device = null
                        if (!closed) listener.onClosed(inUse = true, error = false)
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        device = null
                        val inUse = error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE
                        if (!closed) listener.onClosed(inUse = inUse, error = !inUse)
                    }
                })
            } catch (e: CameraAccessException) {
                Log.w(TAG, "can't open camera", e)
                listener.onClosed(inUse = e.reason == CameraAccessException.CAMERA_IN_USE || e.reason == CameraAccessException.MAX_CAMERAS_IN_USE, error = true)
            } catch (e: SecurityException) {
                listener.onClosed(inUse = false, error = true)
            }
        }
    }

    private fun startSession(camera: CameraDevice) {
        val outputs = listOfNotNull(reader.surface, previewSurface).map { surface ->
            OutputConfiguration(surface).apply {
                choice.physicalId?.let(::setPhysicalCameraId)
                // A front camera's preview isn't mirrored: it shows what is recorded (behaviour.md,
                // "Camera"). Before Android 13 the system mirrors it; the renderer undoes that.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) mirrorMode = OutputConfiguration.MIRROR_MODE_NONE
            }
        }
        val config = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (closed) return
                session = s
                listener.onOpened()
                repeat()
            }

            override fun onConfigureFailed(s: CameraCaptureSession) {
                Log.e(TAG, "session configuration failed")
                if (!closed) listener.onClosed(inUse = false, error = true)
            }
        })
        try {
            camera.createCaptureSession(config)
        } catch (e: Exception) {
            Log.e(TAG, "can't create session", e)
            listener.onClosed(inUse = false, error = true)
        }
    }

    /** (Re)issues the repeating request with the current exposure. */
    private fun repeat() {
        val camera = device ?: return
        val s = session ?: return
        val b = try {
            camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        } catch (e: Exception) {
            return
        }
        b.addTarget(reader.surface)
        previewSurface?.let(b::addTarget)
        configure(b)
        try {
            s.setRepeatingRequest(b.build(), captureCallback, handler)
        } catch (e: Exception) {
            Log.w(TAG, "repeating request failed", e)
        }
    }

    private fun configure(b: CaptureRequest.Builder) {
        val c = choice.characteristics
        fun <T> set(key: CaptureRequest.Key<T>, value: T) {
            b.set(key, value)
            // Physical camera streams take some settings per physical camera.
            choice.physicalId?.let { id -> runCatching { b.setPhysicalCameraKey(key, value, id) } }
        }
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        if (choice.canDisableOis) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        if (c.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)?.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_OFF) == true) {
            b.set(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraMetadata.DISTORTION_CORRECTION_MODE_OFF)
        }
        if (c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)?.contains(CameraMetadata.EDGE_MODE_OFF) == true) {
            b.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
        }
        val range = Range(capture.sourceFps, capture.sourceFps)
        if (c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.contains(range) == true) {
            b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
        }
        // Focus: fixed (see CameraChoice.focusDiopters). Ultra-wides are usually fixed-focus anyway.
        if (!choice.fixedFocus) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            set(CaptureRequest.LENS_FOCUS_DISTANCE, choice.focusDiopters)
        }
        // White balance: automatic until it settles, then locked (it shifts the gray levels).
        b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        b.set(CaptureRequest.CONTROL_AWB_LOCK, awbLocked)
        // Exposure: ours where the camera allows manual control, otherwise the camera's own.
        val manual = exposure.manual
        if (manual != null) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            set(CaptureRequest.SENSOR_EXPOSURE_TIME, manual.exposureNs)
            set(CaptureRequest.SENSOR_SENSITIVITY, manual.iso)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, 1_000_000_000L / capture.sourceFps)
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO)
        }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val t = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            @Suppress("DEPRECATION") // the replacement needs API 31
            val physical = choice.physicalId?.let { result.physicalCameraResults[it] }
            val r = physical ?: result
            results[t] = r
            readoutMs = r.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW)?.let { it / 1e6 }
            observeStabilisation(result, physical)
            while (results.size > 16) results.remove(results.keys.first())
            pending.remove(t)?.let { deliver(it.timeNs, it.data, r) }
            if (!awbLocked && result.get(CaptureResult.CONTROL_AWB_STATE) == CameraMetadata.CONTROL_AWB_STATE_CONVERGED && framesSeen > 30) {
                awbLocked = true
                repeat()
            }
        }
    }

    /**
     * Optical stabilisation is the recording lens's (the physical camera's result, if any); video
     * stabilisation is set on the logical camera's request and reported in its result. A lens
     * without optical stabilisation may leave its mode out.
     */
    private fun observeStabilisation(logical: CaptureResult, physical: CaptureResult?) {
        if (stabilisation == Measurements.Stabilisation.ON) return
        val ois = physical?.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE) ?: logical.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)
        val video = logical.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)
        stabilisation = when {
            ois == CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON -> Measurements.Stabilisation.ON
            video != null && video != CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF -> Measurements.Stabilisation.ON
            video == CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF &&
                (ois == CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF || (ois == null && !choice.hasOis)) -> Measurements.Stabilisation.OFF
            else -> Measurements.Stabilisation.UNKNOWN
        }
    }

    private fun onImage(reader: ImageReader) {
        val image = runCatching { reader.acquireNextImage() }.getOrNull() ?: return
        image.use {
            val t = image.timestamp
            // Rates the camera's auto-exposure doesn't offer: every n-th frame of a faster one.
            if (sourceFrames++ % capture.keepEvery != 0L) return
            count(t)
            framesSeen++
            val buffer = pool.poll()
            if (buffer == null) {
                framesDropped.incrementAndGet()
                return
            }
            val plane = image.planes[0]
            val src = plane.buffer
            val stride = plane.rowStride
            // Y plane: pixel stride 1 by definition of YUV_420_888's luma.
            for (row in 0 until height) {
                src.position(row * stride)
                src.get(buffer, row * width, width)
            }
            // The new exposure takes effect a few frames later; adjust every third frame.
            if (framesSeen % 3 == 0 && exposure.observeFrame(buffer, width, height, protectHighlights)) repeat()
            val result = results[t]
            if (result != null) deliver(t, buffer, result) else pending[t] = PendingImage(t, buffer)
            while (pending.size > 4) pending.remove(pending.keys.first())?.let { pool.offer(it.data) }
        }
    }

    private fun deliver(sensorTimeNs: Long, data: ByteArray, r: CaptureResult) {
        val t = toBootTime(sensorTimeNs)
        if (t == null) {
            // Clock not settled yet: don't hand out frames on an unknown clock.
            pool.offer(data)
            return
        }
        listener.onFrame(
            CapturedFrame(
                timeNs = t,
                data = data,
                width = width,
                height = height,
                exposureTimeS = r.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { it / 1e9 } ?: Double.NaN,
                rollingShutterReadoutS = r.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW)?.let { it / 1e9 } ?: Double.NaN,
                iso = r.get(CaptureResult.SENSOR_SENSITIVITY)?.toFloat() ?: Float.NaN,
                focusDistanceDiopters = r.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: Float.NaN,
                onRelease = { pool.offer(it) },
            ),
        )
    }

    /**
     * Frame time on boot time, or null while the clock is still being determined. Cameras whose
     * timestamp source is "unknown" mostly use the monotonic clock: if frames arrive a plausible
     * time after their timestamp on it, convert; if on neither clock, give up on the IMU.
     */
    private fun toBootTime(sensorTimeNs: Long): Long? {
        when (clock) {
            CameraClock.BOOT_TIME -> {
                if (!clockReported) {
                    clockReported = true
                    listener.onClock(clock)
                }
                return sensorTimeNs
            }
            CameraClock.CONVERTED -> return sensorTimeNs + clockOffsetNs
            CameraClock.NOT_COMPARABLE -> return sensorTimeNs
            CameraClock.UNKNOWN -> {
                val mono = System.nanoTime()
                val boot = SystemClock.elapsedRealtimeNanos()
                clockSamples += (mono - sensorTimeNs) to (boot - sensorTimeNs)
                if (clockSamples.size < 10) return null
                val plausible = 0L..1_000_000_000L
                clock = when {
                    clockSamples.all { it.second in plausible } -> CameraClock.BOOT_TIME
                    clockSamples.all { it.first in plausible } -> {
                        clockOffsetNs = SystemClock.elapsedRealtimeNanos() - System.nanoTime()
                        CameraClock.CONVERTED
                    }
                    else -> CameraClock.NOT_COMPARABLE
                }
                Log.i(TAG, "camera clock: $clock")
                clockReported = true
                listener.onClock(clock)
                return toBootTime(sensorTimeNs)
            }
        }
    }

    /** Remembers a kept frame's time for [measuredFps] (camera thread). */
    private fun count(t: Long) {
        synchronized(recent) {
            if (recent.isEmpty() && firstFrameNs == 0L) firstFrameNs = t
            // The first second is the camera settling; it doesn't count.
            if (t - firstFrameNs < SETTLE_NS) return
            recent.addLast(t)
            while (t - recent.first() > WINDOW_NS) recent.removeFirst()
        }
    }

    /**
     * Frames per second the camera delivered over the last [WINDOW_NS], or null until it has run
     * that long (after settling). Any thread.
     */
    fun measuredFps(): Double? = synchronized(recent) {
        if (recent.size < 2) return null
        val span = recent.last() - recent.first()
        if (span < WINDOW_NS - 2 * 1_000_000_000L / fps) null else (recent.size - 1) * 1e9 / span
    }

    val currentClock: CameraClock
        get() = clock

    /** Closes the camera; [then] runs on the camera's thread once it's released. */
    fun close(then: (() -> Unit)? = null) {
        handler.post {
            closed = true
            exposure.remember()
            runCatching { session?.close() }
            runCatching { device?.close() }
            session = null
            device = null
            reader.close()
            previewSurface?.release()
            thread.quitSafely()
            then?.invoke()
        }
    }

    private companion object {
        const val TAG = "Camera"

        /**
         * Frame buffers, at least; at least a second's worth at higher rates. The dataset writer
         * holds up to half a second of frames to sort them, and frames arrive late.
         */
        const val POOL_SIZE = 32

        /** The frame rate is measured over this long, after the camera settles for [SETTLE_NS]. */
        const val WINDOW_NS = 3_000_000_000L
        const val SETTLE_NS = 1_000_000_000L
    }
}

/**
 * Our auto-exposure. Phones' own auto-exposure lets exposure times grow to a whole frame (33 ms)
 * in dim light, which blurs images whenever the phone moves. This one keeps the exposure time at
 * most [MAX_EXPOSURE_NS] and raises the sensitivity (ISO) instead: a noisy image tracks better than
 * a blurred one. 10 ms is also a whole number of flicker periods of 50 Hz lighting.
 *
 * It steers the mean brightness of the image towards [TARGET], smoothly so that consecutive frames
 * look alike. With highlights protected, it also keeps bright areas (a screen) from clipping.
 * Phones without manual sensor control keep their own auto-exposure.
 */
class Exposure(characteristics: CameraCharacteristics) {
    class Manual(val exposureNs: Long, val iso: Int)

    private val canManual = Overrides.manualExposure && characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
    private val exposureRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
    private val isoRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)

    /** Exposure time × ISO, in ns. */
    private var product = 0.0

    var manual: Manual? = null
        private set

    init {
        // Ours from the first frame, starting where the last session ended (or at a typical
        // indoor exposure), so no frame is ever exposed longer than the cap.
        if (canManual && exposureRange != null && isoRange != null) manual = split(lastProduct)
    }

    /** Remembers where exposure ended, for the next session. */
    fun remember() {
        if (manual != null) lastProduct = product
    }

    /** With our auto-exposure on: adjust to the frame's brightness. Returns true on change. */
    fun observeFrame(y: ByteArray, width: Int, height: Int, protectHighlights: Boolean = false): Boolean {
        val current = manual ?: return false
        var sum = 0L
        var n = 0
        var clipped = 0
        var bright = 0
        // Every 8th pixel of every 8th row: plenty for a mean.
        var row = 0
        while (row < height) {
            var i = row * width
            val end = i + width
            while (i < end) {
                val v = y[i].toInt() and 0xff
                sum += v
                if (v >= CLIPPED) clipped++
                if (v >= BRIGHT) bright++
                n++
                i += 8
            }
            row += 8
        }
        val mean = (sum.toDouble() / n).coerceAtLeast(1.0)
        // Gray levels are roughly gamma 2.2 of light; move a third of the way per adjustment.
        var error = ln(TARGET / mean) * 2.2
        if (protectHighlights) {
            // Clipped areas: darker, whatever the mean. Areas close to clipping: no brighter.
            if (clipped > n * HIGHLIGHT_AREA) {
                error = minOf(error, -0.5)
            } else if (bright > n * HIGHLIGHT_AREA) {
                error = minOf(error, 0.0)
            }
        }
        if (kotlin.math.abs(error) < 0.08) return false
        // Far off (e.g. just started): bigger steps.
        product *= exp(error.coerceIn(-2.0, 2.0) / if (kotlin.math.abs(error) > 0.7) 1.5 else 3.0)
        val next = split(product)
        if (next.exposureNs == current.exposureNs && next.iso == current.iso) return false
        manual = next
        return true
    }

    private fun split(target: Double): Manual {
        val minE = exposureRange!!.lower
        val maxE = minOf(exposureRange.upper, MAX_EXPOSURE_NS)
        val minIso = isoRange!!.lower
        val maxIso = isoRange.upper
        product = target.coerceIn(minE.toDouble() * minIso, maxE.toDouble() * maxIso)
        // Longest exposure (up to the cap) at the lowest ISO; then raise the ISO.
        val e = (product / minIso).toLong().coerceIn(minE, maxE)
        val iso = Math.round(product / e).toInt().coerceIn(minIso, maxIso)
        return Manual(e, iso)
    }

    companion object {
        const val MAX_EXPOSURE_NS = 10_000_000L
        const val TARGET = 110.0

        /** Gray levels that count as clipped, and as close to it, when protecting highlights. */
        private const val CLIPPED = 245
        private const val BRIGHT = 215

        /** The share of the image that has to be that bright to matter (a small specular glint doesn't). */
        private const val HIGHLIGHT_AREA = 0.002

        private var lastProduct = 10_000_000.0 * 400
    }
}
