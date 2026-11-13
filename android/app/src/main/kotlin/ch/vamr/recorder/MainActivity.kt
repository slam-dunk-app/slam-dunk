package ch.vamr.recorder

import android.hardware.SensorManager
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.BasicText
import ch.vamr.dataset.RecordingInfo
import ch.vamr.recorder.capture.CameraChoice
import ch.vamr.recorder.capture.CameraClock
import ch.vamr.recorder.capture.CapturedFrame
import ch.vamr.recorder.capture.Camera
import ch.vamr.recorder.capture.Imu
import ch.vamr.recorder.recording.Recorder
import java.io.File
import kotlin.concurrent.thread

/** Temporary: records a few seconds when started with --ei probe <seconds>. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { BasicText("Probe") }
        val seconds = intent.getIntExtra("probe", 0)
        if (seconds > 0) probe(seconds)
    }

    private fun probe(seconds: Int) {
        val cameras = getSystemService(CameraManager::class.java)
        val choices = CameraChoice.choose(cameras)
        for (c in choices) Log.i(TAG, "candidate ${c.datasetId} ${c.size} fov=${"%.1f".format(c.horizontalFovDeg)} manual=${c.hasManualSensor} boot=${c.timestampOnBootClock} fixedFocus=${c.fixedFocus} ois=${c.hasOis}")
        val choice = choices.first()
        val dir = File(getExternalFilesDir("probe"), "probe-${System.currentTimeMillis()}")
        val info = RecordingInfo(
            device = RecordingInfo.Device("${Build.MANUFACTURER} ${Build.MODEL}", "android ${Build.VERSION.RELEASE}", "vamr-recorder probe"),
            camera = RecordingInfo.Camera(
                id = choice.datasetId,
                facing = RecordingInfo.Facing.BACK,
                timestampRefersTo = RecordingInfo.TimestampRefersTo.START_OF_EXPOSURE,
                device = choice.deviceParameters(),
            ),
            imu = RecordingInfo.Imu(null, false),
        )
        val recorder = Recorder(dir, info, withImu = true, withGps = false, library = "vamr-recorder probe") { Log.e(TAG, "write error", it) }
        val imu = Imu(getSystemService(SensorManager::class.java)) { recorder.imu(it) }
        Log.i(TAG, "imu ${imu.description()} raw=${imu.raw} rate=${imu.nominalRateHz}")
        var frames = 0
        val camera = Camera(cameras, choice, object : Camera.Listener {
            override fun onFrame(frame: CapturedFrame) {
                frames++
                if (frames % 30 == 0) Log.i(TAG, "frame t=${frame.timeNs} exp=${frame.exposureTimeS} iso=${frame.iso} skew=${frame.rollingShutterReadoutS} focus=${frame.focusDistanceDiopters}")
                recorder.frame(frame)
            }

            override fun onClosed(inUse: Boolean, error: Boolean) {
                Log.e(TAG, "camera closed inUse=$inUse error=$error")
            }

            override fun onClock(clock: CameraClock) {
                Log.i(TAG, "clock $clock")
            }
        })
        imu.start()
        camera.open(null)
        thread {
            Thread.sleep(seconds * 1000L)
            val result = recorder.finish({ imu.lastSampleNs }, emptyMap())
            camera.close()
            imu.stop()
            Log.i(TAG, "done ${dir.path} counts=${result?.summary?.counts} bytes=${result?.summary?.bytes} stats=${result?.stats} dropped=${result?.framesDropped}")
        }
    }

    private companion object {
        const val TAG = "Probe"
    }
}
