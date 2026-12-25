package io.github.slam_dunk_app.slamdunk.capture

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
import io.github.slam_dunk_app.core.FLICKER_FRAMES
import io.github.slam_dunk_app.core.FlickerRun
import io.github.slam_dunk_app.core.Measurements
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import io.github.slam_dunk_app.core.maxExposureMs
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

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
    /** Gain the image processor adds after the sensor; 1 = none, NaN if the camera doesn't say. */
    val postRawGain: Float,
    /** Taken with the exposure fixed ([Camera.lockExposure]). */
    val exposureFixed: Boolean,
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
 * correction off, at [fps] frames per second. Exposure (behaviour.md, "Exposure"): the camera's own
 * auto-exposure where [exposureTimeNs] is null, else that exposure time with the ISO from
 * [IsoControl]; [lockExposure] fixes either. Frames are copied out as 8-bit grayscale (the Y
 * plane), in sensor orientation.
 *
 * All camera work happens on a thread of its own; [Listener] callbacks come on it too.
 */
class Camera(
    private val manager: CameraManager,
    /** The camera it runs. */
    val choice: CameraChoice,
    /** One of the rates the choice can do with this exposure. */
    val fps: Int,
    /** The exposure time the app holds, in ns; null for the camera's own auto-exposure. */
    exposureTimeNs: Long?,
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

    /** The camera's own auto-exposure runs it, and so its frame rate. */
    val phoneExposes = exposureTimeNs == null || !choice.manualFrameDuration
    private val capture = choice.capture(fps, phoneExposes)
    private val iso = if (phoneExposes) {
        null
    } else {
        IsoControl(choice.characteristics, exposureTimeNs!!, (maxExposureMs(fps) * 1e6).toLong())
    }

    /** The exposure can be fixed: by the app, or by locking the camera's auto-exposure. */
    val canFix = choice.canFix(phoneExposes)

    /** What a request asked for: the app's ISO ([IsoControl.version]), and whether fixed. */
    private data class Tag(val version: Int, val locked: Boolean)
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

    /** The exposure time the last frame reported, in s; null if frames don't. */
    @Volatile
    var exposureS: Double? = null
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
     * Distortion correction as the capture results show it: on once any result shows a mode other
     * than off; off while results show it off; unknown until then, or where they don't say.
     */
    @Volatile
    var distortionCorrection = Measurements.DistortionCorrection.UNKNOWN
        private set

    /**
     * Edge enhancement as the capture results show it: on once any result shows a mode other than
     * off; off while results show it off; unknown until then, or where they don't say.
     */
    @Volatile
    var edgeEnhancement = Measurements.EdgeEnhancement.UNKNOWN
        private set

    /** The frames in a row whose results showed one grid's flicker (camera thread). */
    private var flickerRun = FlickerRun.NONE

    /**
     * The grid whose flicker the capture results last showed in enough frames in a row
     * ([FLICKER_FRAMES]): it stays while they show none. Null until then, or where they don't say.
     * Not always from a measurement: a Pixel 9a reports 50 Hz in the dark too.
     */
    @Volatile
    var flicker: Int? = null
        private set

    /** White balance locked as it is (a recording is running). */
    @Volatile
    private var awbLocked = false

    /** Locks the white balance as it is now, or lets it follow the light again. */
    fun lockWhiteBalance(on: Boolean) = handler.post {
        if (awbLocked == on) return@post
        awbLocked = on
        repeat()
    }

    /** Exposure fixed as it is (a recording that started with it fixed): no more adjusting. */
    @Volatile
    private var locked = false

    /** The exposure time the app holds, in ns (with [phoneExposes] off); applies at once. */
    fun setExposureTime(ns: Long) = handler.post {
        if (iso?.setTime(ns) == true) repeat()
    }

    /** Fixes the exposure as it is now, or lets it adjust again; [again] asks once more. */
    fun lockExposure(on: Boolean, again: Boolean = false) = handler.post {
        if (locked == on && !again) return@post
        locked = on
        repeat()
    }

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
        // Tagged with the exposure it asks for, to tell which frames show it.
        b.setTag(Tag(iso?.version ?: 0, locked && canFix))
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
        // Off where the camera that records allows it, for it as well as the logical camera.
        if (choice.canDisableDistortionCorrection) {
            set(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraMetadata.DISTORTION_CORRECTION_MODE_OFF)
        }
        // Sharpening off where the camera that records allows it, for it as well as the logical one.
        if (choice.canDisableEdgeEnhancement) set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
        val range = Range(capture.sourceFps, capture.sourceFps)
        if (c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.contains(range) == true) {
            b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
        }
        // Focus: fixed (see CameraChoice.focusDiopters). Ultra-wides are usually fixed-focus anyway.
        if (!choice.fixedFocus) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            set(CaptureRequest.LENS_FOCUS_DISTANCE, choice.focusDiopters)
        }
        // White balance: follows the light until recording starts, then locked as it is, settled
        // or not (it shifts the gray levels; only that it stays the same matters).
        b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        if (choice.awbLockAvailable) b.set(CaptureRequest.CONTROL_AWB_LOCK, awbLocked)
        // Exposure: the time the app holds, with its ISO; or the camera's own auto-exposure,
        // which avoids flicker itself, locked where it's fixed.
        val held = iso
        if (held != null) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            set(CaptureRequest.SENSOR_EXPOSURE_TIME, held.timeNs)
            set(CaptureRequest.SENSOR_SENSITIVITY, held.iso)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, 1_000_000_000L / capture.sourceFps)
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AE_LOCK, locked)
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
            exposureS = r.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { it / 1e9 }
            observeStabilisation(result, physical)
            observeDistortionCorrection(result, physical)
            observeEdgeEnhancement(result, physical)
            observeFlicker(result, physical)
            while (results.size > 16) results.remove(results.keys.first())
            pending.remove(t)?.let {
                observeExposure(it.data, r)
                deliver(it.timeNs, it.data, r)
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

    /**
     * Distortion correction of the recording camera: the physical camera's result, if any and if
     * it says, else the logical camera's.
     */
    private fun observeDistortionCorrection(logical: CaptureResult, physical: CaptureResult?) {
        if (distortionCorrection == Measurements.DistortionCorrection.ON) return
        val mode = physical?.get(CaptureResult.DISTORTION_CORRECTION_MODE) ?: logical.get(CaptureResult.DISTORTION_CORRECTION_MODE)
        distortionCorrection = when (mode) {
            null -> Measurements.DistortionCorrection.UNKNOWN
            CameraMetadata.DISTORTION_CORRECTION_MODE_OFF -> Measurements.DistortionCorrection.OFF
            else -> Measurements.DistortionCorrection.ON
        }
    }

    /**
     * Edge enhancement of the recording camera: the physical camera's result, if any and if it
     * says, else the logical camera's.
     */
    private fun observeEdgeEnhancement(logical: CaptureResult, physical: CaptureResult?) {
        if (edgeEnhancement == Measurements.EdgeEnhancement.ON) return
        val mode = physical?.get(CaptureResult.EDGE_MODE) ?: logical.get(CaptureResult.EDGE_MODE)
        edgeEnhancement = when (mode) {
            null -> Measurements.EdgeEnhancement.UNKNOWN
            CameraMetadata.EDGE_MODE_OFF -> Measurements.EdgeEnhancement.OFF
            else -> Measurements.EdgeEnhancement.ON
        }
    }

    /**
     * The lights' flicker the recording camera reports: the physical camera's result, if any and
     * if it says, else the logical camera's.
     */
    private fun observeFlicker(logical: CaptureResult, physical: CaptureResult?) {
        val seen = physical?.get(CaptureResult.STATISTICS_SCENE_FLICKER) ?: logical.get(CaptureResult.STATISTICS_SCENE_FLICKER)
        flickerRun = flickerRun.next(
            when (seen) {
                CameraMetadata.STATISTICS_SCENE_FLICKER_50HZ -> 50
                CameraMetadata.STATISTICS_SCENE_FLICKER_60HZ -> 60
                else -> null
            },
        )
        flickerRun.reported?.let { flicker = it }
    }

    private fun onImage(reader: ImageReader) {
        val image = runCatching { reader.acquireNextImage() }.getOrNull() ?: return
        image.use {
            val t = image.timestamp
            // Rates the camera's auto-exposure doesn't offer: every n-th frame of a faster one.
            if (sourceFrames++ % capture.keepEvery != 0L) return
            count(t)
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
            val result = results[t]
            if (result != null) {
                observeExposure(buffer, result)
                deliver(t, buffer, result)
            } else {
                pending[t] = PendingImage(t, buffer)
            }
            while (pending.size > 4) pending.remove(pending.keys.first())?.let { pool.offer(it.data) }
        }
    }

    /**
     * With a held time and not locked: adjusts the ISO to a frame taken with the last ISO asked
     * for. A change reaches the frames several frames after it is asked for; adjusting on the
     * frames before would overshoot, and swing between too dark and too bright.
     */
    private fun observeExposure(data: ByteArray, r: CaptureResult) {
        val control = iso ?: return
        if (locked || (r.request.tag as? Tag)?.version != control.version) return
        if (control.observe(data, width, height)) repeat()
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
                // In ISO units, 100 = none (Android's post-RAW sensitivity boost).
                postRawGain = r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)?.let { it / 100f } ?: Float.NaN,
                exposureFixed = (r.request.tag as? Tag)?.locked == true,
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
            iso?.remember()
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
 * The ISO for an exposure time the app holds (behaviour.md, "Exposure"): it steers the middle of
 * the image to a middle grey, smoothly so that consecutive frames look alike. Only where even the
 * lowest ISO is too bright does the time get shorter. Each change is judged on a frame that shows
 * it ([version] tags the requests).
 */
class IsoControl(
    characteristics: CameraCharacteristics,
    private var wantedNs: Long,
    /** The longest exposure that fits in a frame at the rate in use. */
    private val fitsNs: Long,
) {
    private val exposureRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)!!
    private val isoRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)!!

    /** Exposure time × ISO, in ns: the brightness. */
    private var product = lastProduct

    var timeNs = 0L
        private set
    var iso = 0
        private set

    /** Counts the changes of [timeNs] and [iso]. */
    var version = 0
        private set

    init {
        split()
    }

    /** Remembers the brightness, for the next camera. */
    fun remember() {
        lastProduct = product
    }

    /** Holds another time; true if the exposure changed. */
    fun setTime(ns: Long): Boolean {
        wantedNs = ns
        return split()
    }

    /** Adjusts to a frame (8-bit luma, rows [width] long). True if the exposure changed. */
    fun observe(y: ByteArray, width: Int, height: Int): Boolean {
        // The middle half in each direction, every 8th pixel of every 8th row.
        var sum = 0L
        var n = 0
        var row = height / 4
        while (row < height * 3 / 4) {
            var i = row * width + width / 4
            val end = row * width + width * 3 / 4
            while (i < end) {
                sum += y[i].toInt() and 0xff
                n++
                i += 8
            }
            row += 8
        }
        if (n == 0) return false
        val mean = (sum.toDouble() / n).coerceAtLeast(1.0)
        // Gray levels are roughly gamma 2.2 of light; move a third of the way per change, further
        // when far off (just started, the light changed a lot).
        val error = ln(TARGET / mean) * 2.2
        if (abs(error) < 0.08) return false
        product *= exp(error.coerceIn(-2.0, 2.0) / if (abs(error) > 0.7) 1.5 else 3.0)
        return split()
    }

    /** The time and ISO for [product]: the time held, or shorter at the lowest ISO. */
    private fun split(): Boolean {
        val minIso = isoRange.lower
        val maxNs = minOf(wantedNs, fitsNs).coerceIn(exposureRange.lower, exposureRange.upper)
        product = product.coerceIn(exposureRange.lower.toDouble() * minIso, maxNs.toDouble() * isoRange.upper)
        val t = (product / minIso).toLong().coerceIn(exposureRange.lower, maxNs)
        val i = Math.round(product / t).toInt().coerceIn(minIso, isoRange.upper)
        if (t == timeNs && i == iso) return false
        timeNs = t
        iso = i
        version++
        return true
    }

    private companion object {
        /** A middle grey. */
        const val TARGET = 110.0

        /** Where the last camera's brightness ended (a typical indoor one at first). */
        var lastProduct = 10_000_000.0 * 400
    }
}
