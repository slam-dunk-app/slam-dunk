package io.github.slam_dunk_app.slamdunk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import io.github.slam_dunk_app.core.AppState
import io.github.slam_dunk_app.core.Context as StateContext
import io.github.slam_dunk_app.core.Event
import io.github.slam_dunk_app.core.ExposureChoice
import io.github.slam_dunk_app.core.Laptop
import io.github.slam_dunk_app.core.PageId
import io.github.slam_dunk_app.core.Scenarios
import io.github.slam_dunk_app.core.Sensor
import io.github.slam_dunk_app.core.Setting
import io.github.slam_dunk_app.core.update
import io.github.slam_dunk_app.slamdunk.ui.gl.GlassRenderer

/**
 * Plays one of the design's scenarios (design/scenarios.json) instead of recording: the state it
 * names, its timed actions, the design's photo in place of the camera, and the mock's simulation
 * of storage. With the same scenario on every platform, stills and videos can be compared.
 */
class ScenarioPlayer(private val context: Context, renderer: GlassRenderer, private val scenarios: Scenarios, name: String) {
    private val main = Handler(Looper.getMainLooper())
    private val scenario = scenarios.find(name) ?: error("no scenario $name")
    private var start = now()
    val state = mutableStateOf<AppState>(scenarios.initialState(scenario.state, start))
    private val scenes = HashMap<String, Bitmap>()

    init {
        renderer.still = scene(scenario.state.feed)
        renderer.overscan = OVERSCAN
        Log.i(TAG, "playing ${scenario.name}: ${scenario.description}")
    }

    private fun now() = System.nanoTime() / 1e6

    fun wallNow(): Long = scenarios.nowMs + (now() - start).toLong()

    fun scene(feed: String): Bitmap? = scenes.getOrPut(feed) {
        runCatching { context.assets.open("design/$feed.jpg").use(BitmapFactory::decodeStream) }.getOrNull() ?: return null
    }

    fun dispatch(e: Event) {
        val ctx = StateContext(
            now = now(),
            wall = wallNow(),
            thumbnail = "scene:${scenario.state.feed}:0.5:0.5:2.4",
            timing = Controller.TIMING,
            newRecordingId = "r${now().toLong()}",
            simulateStorage = true,
            simulateCamera = true,
        )
        state.value = update(state.value, e, ctx)
    }

    private val ticker = object : Runnable {
        override fun run() {
            dispatch(Event.Tick)
            main.postDelayed(this, 50)
        }
    }

    fun start() {
        start = now()
        state.value = scenarios.initialState(scenario.state, start)
        for (a in scenario.actions) main.postDelayed({ act(a) }, a.at.toLong())
        main.post(ticker)
        main.postDelayed({ Log.i(TAG, "ready ${scenario.name}") }, scenario.at.toLong())
    }

    fun stop() {
        main.removeCallbacksAndMessages(null)
    }

    private fun act(a: Scenarios.Action) {
        Log.i(TAG, "action $a")
        when (a) {
            is Scenarios.Action.Back -> dispatch(Event.Back)
            is Scenarios.Action.StorageFull -> dispatch(Event.StorageFull)
            is Scenarios.Action.CalibrationFailed -> dispatch(Event.CalibrationComputed(null))
            is Scenarios.Action.ImportFailed -> dispatch(Event.ImportFailed)
            is Scenarios.Action.Permissions -> dispatch(a.change)
            is Scenarios.Action.FrameRates -> dispatch(Event.FrameRatesChanged(a.frameRates))
            is Scenarios.Action.Cameras -> dispatch(Event.CamerasChanged(a.cameras))
            is Scenarios.Action.Code -> dispatch(Event.CodeSeen(scenarios.codeLaptop(state.value, a.laptop)))
            is Scenarios.Action.Connect -> {
                val id = scenarios.codeLaptop(state.value, a.laptop).id
                dispatch(Event.LaptopsChanged(listOf(Laptop(id, a.laptop, connected = true, lastSeen = scenarios.nowMs))))
            }
            is Scenarios.Action.Tap -> tap(a.target)
        }
    }

    private fun tap(target: String) {
        val s = state.value
        val (kind, arg) = target.split(":", limit = 2).let { it[0] to it.getOrNull(1) }
        when (kind) {
            "status" -> dispatch(Event.TapDrop(PageId.STATUS))
            "recordings" -> dispatch(Event.TapDrop(PageId.RECORDINGS))
            "settings" -> dispatch(Event.TapDrop(PageId.SETTINGS))
            // The close button, or a submenu's back button: the open page alone decides what it does.
            "close" -> s.page?.let { dispatch(Event.TapDrop(it.id)) }
            "shutter" -> dispatch(Event.TapShutter)
            "dismiss" -> dispatch(Event.DismissCard)
            "fix" -> dispatch(Event.RequestAccess(Sensor.valueOf(arg!!.uppercase())))
            // camelCase in the scenarios, e.g. autoFrameRate → AUTO_FRAME_RATE.
            "toggle" -> dispatch(Event.ToggleSetting(Setting.valueOf(arg!!.replace(Regex("([A-Z])"), "_$1").uppercase())))
            "fps" -> dispatch(Event.PickFrameRate(arg!!.toInt()))
            "exposure" -> ExposureChoice.parse(arg!!)?.let { dispatch(Event.PickExposure(it)) }
            "grid" -> dispatch(Event.PickGrid(arg!!.toInt()))
            "compression" -> dispatch(Event.PickCompression(arg == "lossless"))
            "camera" -> dispatch(Event.PickCamera(arg!!))
            "open" -> dispatch(Event.OpenPage(Scenarios.named(arg!!, PageId.entries)))
            "calibration-camera" -> dispatch(Event.ToggleCalibrationCamera(arg!!))
            "new-calibration" -> dispatch(Event.NewCalibration(arg!!))
            "kind" -> dispatch(Event.PickCalibrationKind(arg == "imu"))
            "details" -> dispatch(Event.ToggleDetails(arg!!))
            "ask-delete" -> dispatch(Event.AskDeleteCalibration(arg!!))
            "select" -> s.recordings.getOrNull(arg!!.toInt())?.let { dispatch(Event.SelectRecording(it.id)) }
            "delete" -> s.page?.selected?.let { dispatch(Event.DeleteRecording(it)) }
            "undo" -> dispatch(Event.UndoDelete)
            "pair" -> dispatch(Event.Pair)
            "allowLocalNetwork" -> allowLocalNetwork()
            "remove" -> s.laptops.getOrNull(arg!!.toInt())?.let { dispatch(Event.RemoveLaptop(it.id)) }
            else -> {} // share, folder: nothing to show in a scenario
        }
    }

    /** Allow on a network access card: in a scenario, the system allows it at once. */
    fun allowLocalNetwork() {
        dispatch(Event.AllowLocalNetwork)
        dispatch(Event.PermissionsChanged(localNetwork = io.github.slam_dunk_app.core.NetworkAccess.GRANTED))
    }

    private companion object {
        const val TAG = "Scenario"

        /** As the mock: the photo is drawn a little larger than the screen. */
        const val OVERSCAN = 1.08f
    }
}
