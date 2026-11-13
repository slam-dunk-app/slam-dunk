package ch.vamr.recorder.capture

import android.content.Intent
import ch.vamr.recorder.BuildConfig

/**
 * Debug builds only: make this phone behave like phones that lack something, to test the
 * fallbacks without those phones. Set with intent extras, e.g.
 * `adb shell am start -n ch.vamr.recorder/.MainActivity --es camera main --ez manual_exposure false --ez boot_clock false`.
 */
object Overrides {
    /** "main" to record with the main camera instead of the widest one. */
    var camera: String? = null
        private set

    /** False: use the camera's own auto-exposure, as on phones without manual sensor control. */
    var manualExposure = true
        private set

    /** False: treat the camera's timestamps as "unknown" source, as on many phones. */
    var bootClock = true
        private set

    fun read(intent: Intent) {
        if (!BuildConfig.DEBUG) return
        camera = intent.getStringExtra("camera")
        manualExposure = intent.getBooleanExtra("manual_exposure", true)
        bootClock = intent.getBooleanExtra("boot_clock", true)
    }
}
