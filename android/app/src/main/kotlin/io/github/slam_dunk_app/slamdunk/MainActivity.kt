package io.github.slam_dunk_app.slamdunk

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import androidx.print.PrintHelper
import io.github.slam_dunk_app.calibration.boardBitmap
import io.github.slam_dunk_app.core.CameraAccess
import io.github.slam_dunk_app.core.LocationAccess
import io.github.slam_dunk_app.core.Sensor
import io.github.slam_dunk_app.core.Text
import io.github.slam_dunk_app.core.tokens.Tokens
import io.github.slam_dunk_app.slamdunk.calibration.CalibrationFiles
import io.github.slam_dunk_app.slamdunk.ui.RecorderScreen
import io.github.slam_dunk_app.slamdunk.ui.ScreenHost
import io.github.slam_dunk_app.slamdunk.ui.TouchTargets
import io.github.slam_dunk_app.slamdunk.ui.gl.GlassRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The one screen of the app. Normally it records; started with `--es scenario <name>` (debug
 * builds) it plays one of the design's scenarios over the design's photo instead of the camera,
 * for comparing with the mock's stills and videos.
 */
class MainActivity : ComponentActivity() {
    private lateinit var renderer: GlassRenderer
    private var controller: Controller? = null
    private var scenario: ScenarioPlayer? = null

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        controller?.refreshPermissions()
    }
    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        controller?.refreshPermissions()
    }

    /** The file picked to import as a calibration; nothing happens if none was picked. */
    private val calibrationFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller?.importCalibration(uri)
    }

    /** What to do once the local network question is answered (pairing goes on either way). */
    private var afterLocalNetwork: (() -> Unit)? = null
    private val localNetworkPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        controller?.refreshPermissions()
        afterLocalNetwork?.invoke()
        afterLocalNetwork = null
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        io.github.slam_dunk_app.slamdunk.capture.Overrides.read(intent)
        renderer = GlassRenderer(assets, resources.displayMetrics.density)
        val name = intent.getStringExtra("scenario")
        val scenarios = runCatching { assets.open("design/scenarios.json").bufferedReader().readText() }.getOrNull()
        if (name != null && scenarios != null) {
            scenario = ScenarioPlayer(this, renderer, io.github.slam_dunk_app.core.Scenarios(scenarios), name)
        } else {
            val c = Controller(applicationContext, renderer)
            renderer.onCameraTexture = c::onCameraTexture
            c.localNetworkAskable = { !blocked(LOCAL_NETWORK) }
            controller = c
            askOnFirstLaunch()
            // Not again when the activity is recreated with the link it was opened with.
            val handled = savedInstanceState?.getString(HANDLED_LINK)
            if (intent.dataString != handled) openLink(intent) else handledLink = handled
        }
        val host = ScreenHost(
            renderer = renderer,
            dispatch = { e -> controller?.dispatch(e) ?: scenario?.dispatch(e) },
            fix = ::fix,
            share = { id -> controller?.share(id) { startActivity(it) } },
            delete = { id -> controller?.delete(id) ?: scenario?.dispatch(io.github.slam_dunk_app.core.Event.DeleteRecording(id)) },
            showFolder = { id -> controller?.storage?.showFolder(id) },
            pair = { pair() },
            allowLocalNetwork = { controller?.allowLocalNetwork(::askLocalNetwork) ?: scenario?.allowLocalNetwork() },
            removeLaptop = { id -> (controller?.let { it::dispatch } ?: scenario?.let { it::dispatch })?.invoke(io.github.slam_dunk_app.core.Event.RemoveLaptop(id)) },
            now = { System.nanoTime() / 1e6 },
            wallNow = { scenario?.wallNow() ?: System.currentTimeMillis() },
            reducedMotion = ::reducedMotion,
            thumbnail = { key -> thumbnail(key) },
            printBoard = ::printBoard,
            importCalibration = { calibrationFile.launch(CalibrationFiles.IMPORTED_MIMES) },
            shareCalibration = { id -> controller?.shareCalibration(id) { startActivity(it) } },
            saveCalibration = { name -> controller?.saveCalibration(name) },
            coverage = { controller?.coverage?.value },
            cameraRotation = { controller?.cameraRotation ?: 0 },
        )
        setContent {
            val state by (controller?.state ?: scenario!!.state)
            // Keep the screen on while recording or calibrating.
            val capturing = state.recording != null || state.calibrating != null
            LaunchedEffect(capturing) {
                if (capturing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            TouchTargets { RecorderScreen(state, host) }
        }
    }

    // The app runs as one task (singleTask): a link opened later comes here.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openLink(intent)
    }

    /** The link offered last: a recreated activity gets it again as its intent. */
    private var handledLink: String? = null

    /** A pairing link (docs/phone-transfer.md) offers its code like one in the feed. */
    private fun openLink(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW) return
        val link = intent.dataString ?: return
        handledLink = link
        controller?.opened(link)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(HANDLED_LINK, handledLink)
    }

    override fun onStart() {
        super.onStart()
        controller?.start()
        scenario?.start()
    }

    override fun onResume() {
        super.onResume()
        if (controller != null) io.github.slam_dunk_app.slamdunk.transfer.Transfer.visible(true)
        // The server just tried to listen: whether the system let it shows network access at once.
        controller?.refreshPermissions()
    }

    override fun onPause() {
        // A transfer that started goes on in the background (behaviour.md, "Laptops").
        if (controller != null) io.github.slam_dunk_app.slamdunk.transfer.Transfer.visible(false)
        super.onPause()
    }

    override fun onStop() {
        if (controller != null) io.github.slam_dunk_app.slamdunk.transfer.Transfer.hidden()
        controller?.stop()
        scenario?.stop()
        super.onStop()
    }

    override fun onDestroy() {
        renderer.release()
        super.onDestroy()
    }

    /** Asks for the camera and location once, on the first launch; later through the fixes. */
    private fun askOnFirstLaunch() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.getBoolean("asked", false)) return
        prefs.edit { putBoolean("asked", true) }
        cameraPermission.launch(Manifest.permission.CAMERA)
        locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    /** The one fix of a problem: Grant access, Retry, Allow, Turn on. */
    private fun fix(sensor: Sensor) {
        val c = controller
        if (c == null) {
            scenario?.dispatch(io.github.slam_dunk_app.core.Event.RequestAccess(sensor))
            return
        }
        val p = c.state.value.permissions
        when (sensor) {
            Sensor.CAMERA -> when {
                p.camera == CameraAccess.BUSY -> c.retryCamera()
                // The system asks at most twice; after that only the app's settings can grant it.
                askedTwice(Manifest.permission.CAMERA) -> openAppSettings()
                else -> cameraPermission.launch(Manifest.permission.CAMERA)
            }
            Sensor.GPS -> when {
                p.location == LocationAccess.OFF -> startActivity(c.locationSettingsIntent())
                askedTwice(Manifest.permission.ACCESS_FINE_LOCATION) -> openAppSettings()
                else -> locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
            Sensor.IMU, Sensor.MAGNETOMETER, Sensor.BAROMETER -> {}
        }
    }

    /**
     * Network access, for laptops to pair and fetch recordings: the system's dialog while it may
     * still ask, the app's settings once only they can allow it (the dialog refused for good, or
     * network access as a whole off, which has no dialog). [then] runs once the dialog is
     * answered, or right away when the settings open: the app reports what was allowed there
     * once it's back.
     */
    private fun askLocalNetwork(then: () -> Unit) {
        if (controller?.localNetworkAccess() == io.github.slam_dunk_app.core.NetworkAccess.DENIED) {
            asked(LOCAL_NETWORK)
            afterLocalNetwork = then
            localNetworkPermission.launch(LOCAL_NETWORK)
        } else {
            openAppSettings()
            then()
        }
    }

    /**
     * Pair on the pairing card; then, once, the notification question (behaviour.md, "Sending"):
     * laptops are why the app shows one. After the network dialog where that comes first.
     */
    private fun pair() {
        val c = controller ?: return run { scenario?.dispatch(io.github.slam_dunk_app.core.Event.Pair) }
        var networkAsked = false
        c.pair { then ->
            networkAsked = true
            askLocalNetwork {
                then()
                askNotificationsOnce()
            }
        }
        if (!networkAsked) askNotificationsOnce()
    }

    /**
     * The notification permission (Android 13 and later), asked once: refused, sending still works
     * in the background, only without its progress notification.
     */
    private fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.getInt("asked:$permission", 0) > 0) return
        asked(permission)
        notificationPermission.launch(permission)
    }

    /** The system shows its dialog at most twice; after that only the app's settings can grant. */
    private fun askedTwice(permission: String): Boolean = blocked(permission).also { asked(permission) }

    private fun blocked(permission: String): Boolean {
        val count = getSharedPreferences("settings", MODE_PRIVATE).getInt("asked:$permission", 0)
        // Before the first answer the rationale flag is false too; count our own requests.
        return count >= 1 && !shouldShowRequestPermissionRationale(permission)
    }

    private fun asked(permission: String) {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        prefs.edit { putInt("asked:$permission", prefs.getInt("asked:$permission", 0) + 1) }
    }

    /** The calibration board through the system's print dialog, as large as the paper allows. */
    private fun printBoard() {
        PrintHelper(this).apply { scaleMode = PrintHelper.SCALE_MODE_FIT }.printBitmap(Text.BOARD_PRINT_NAME, boardBitmap(BOARD_SQUARE_PX))
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    /** The system's "remove animations" setting. */
    private fun reducedMotion(): Boolean =
        Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f ||
            Settings.Global.getFloat(contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) == 0f

    private val thumbnails = HashMap<String, ImageBitmap?>()

    @Composable
    private fun thumbnail(key: String?): ImageBitmap? {
        if (key == null) return null
        val image by produceState(thumbnails[key], key) {
            if (value == null) {
                value = withContext(Dispatchers.IO) { loadThumbnail(key) }
                thumbnails[key] = value
            }
        }
        return image
    }

    private fun loadThumbnail(key: String): ImageBitmap? {
        if (!key.startsWith("scene:")) return controller?.storage?.loadThumbnail(key)?.asImageBitmap()
        // A crop of a scene photo, in grayscale like a recording (as the mock's thumbnails).
        val (_, feed, x, y, zoom) = key.split(":")
        val photo = scenario?.scene(feed) ?: return null
        val px = (Tokens.size.thumbnail * resources.displayMetrics.density).toInt()
        val scale = maxOf(px.toFloat() / photo.width, px.toFloat() / photo.height) * zoom.toFloat()
        val w = photo.width * scale
        val h = photo.height * scale
        fun clamp(v: Float, lo: Float) = minOf(0f, maxOf(lo, v))
        val left = clamp(px / 2f - x.toFloat() * w, px - w)
        val top = clamp(px / 2f - y.toFloat() * h, px - h)
        val out = createBitmap(px, px)
        val canvas = android.graphics.Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }
        canvas.translate(left, top)
        canvas.scale(scale, scale)
        canvas.drawBitmap(photo, 0f, 0f, paint)
        return out.asImageBitmap()
    }

    private companion object {
        const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val HANDLED_LINK = "handledLink"

        /** A square of the printed board in pixels: about 230 per inch on A4 paper. */
        const val BOARD_SQUARE_PX = 320
    }
}
