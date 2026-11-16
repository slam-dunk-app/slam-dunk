package ch.vamr.core

import ch.vamr.core.TestSupport.run
import ch.vamr.core.TestSupport.state
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of calibrating (design/behaviour.md, "Calibration"). */
class CalibrationTest {
    private val desk = Calibration("2026-11-12_10-00-00", "Desk", 1_000, 0.31)
    private val wall = Calibration("2026-11-12_11-00-00", "Wall", 2_000, 0.62)
    private val result = CalibrationResult(0.4, null)

    private fun progress(views: Int, sight: BoardSight = BoardSight.SEEN) = Event.CalibrationProgress(views, sight)

    /** The calibration page, opened from the settings page. */
    private fun onCalibrationPage(s: AppState = state()) = run(s, 0 to Event.TapDrop(PageId.SETTINGS), 100 to Event.NewCalibration)

    /** A phone without an IMU that could be used: the calibration is of the camera alone. */
    private fun cameraOnly() = state().let { it.copy(settings = it.settings.copy(imu = false)) }

    private fun collecting(views: Int, s: AppState = cameraOnly()) = run(onCalibrationPage(s), 200 to Event.StartCalibration, 300 to progress(views))

    /** All views are in and the phone is moved about, since 400. */
    private fun moving() = run(collecting(CALIBRATION_VIEWS - 1, state()), 400 to progress(CALIBRATION_VIEWS))

    private fun uncalibrated() = state().let { it.copy(measurements = it.measurements.copy(camera = it.measurements.camera.copy(ownCalibration = false))) }

    @Test
    fun `the calibration page opens from the settings page only`() {
        assertNull(run(state(), 0 to Event.NewCalibration).page)
        assertEquals(PageId.STATUS, run(state(), 0 to Event.TapDrop(PageId.STATUS), 100 to Event.NewCalibration).page?.id)
        val s = onCalibrationPage()
        assertEquals(PageId.CALIBRATION, s.page?.id)
        assertEquals(DropId.SETTINGS, s.page?.id?.drop(), "the settings drop stays its close button")
    }

    @Test
    fun `Start closes the page and collects views, with every other control gone`() {
        val s = run(onCalibrationPage(), 200 to Event.StartCalibration)
        assertFalse(s.pageOpen())
        assertEquals(Calibrating(200.0), s.calibrating)
        assertEquals(s, run(s, 300 to Event.TapDrop(PageId.STATUS)), "no page opens meanwhile")
        assertTrue(s.shutterEnabled())
    }

    @Test
    fun `Start needs the camera`() {
        val s = run(onCalibrationPage(), 150 to Event.PermissionsChanged(camera = CameraAccess.DENIED), 200 to Event.StartCalibration)
        assertNull(s.calibrating)
    }

    @Test
    fun `it ends by itself with all views and waits for the values`() {
        var s = collecting(CALIBRATION_VIEWS - 1)
        assertEquals(false, s.calibrating?.computing)
        s = run(s, 400 to progress(CALIBRATION_VIEWS))
        assertEquals(true, s.calibrating?.computing)
        assertEquals(s, run(s, 500 to progress(CALIBRATION_VIEWS + 1)), "later frames change nothing")
        s = run(s, 600 to Event.CalibrationComputed(result))
        assertNull(s.calibrating)
        assertEquals(PageId.CALIBRATION, s.page?.id)
        assertEquals(result, s.calibrationResult)
    }

    @Test
    fun `ended by hand it is worked out with enough views and dropped with too few`() {
        assertEquals(true, run(collecting(CALIBRATION_MIN_VIEWS), 400 to Event.TapShutter).calibrating?.computing)
        val dropped = run(collecting(CALIBRATION_MIN_VIEWS - 1), 400 to Event.TapShutter)
        assertNull(dropped.calibrating)
        assertNull(dropped.recording, "the tap ended the calibration and started nothing")
    }

    @Test
    fun `back, leaving the app and losing the camera give it up`() {
        val s = collecting(20)
        assertTrue(s.handlesBack())
        assertNull(run(s, 400 to Event.Back).calibrating)
        assertNull(run(s, 400 to Event.AppClosed).calibrating)
        assertNull(run(s, 400 to Event.PermissionsChanged(camera = CameraAccess.BUSY)).calibrating)
    }

    @Test
    fun `views that allow no calibration end in a card`() {
        val s = run(collecting(CALIBRATION_VIEWS), 400 to Event.CalibrationComputed(null))
        assertNull(s.calibrating)
        assertFalse(s.pageOpen())
        assertEquals(Text.CALIBRATION_FAILED, s.card?.text)
    }

    @Test
    fun `values that come after it was given up are ignored`() {
        val s = run(collecting(CALIBRATION_VIEWS), 400 to Event.Back)
        assertEquals(s, run(s, 500 to Event.CalibrationComputed(result)))
    }

    @Test
    fun `saving lists the calibration, chooses it and goes back to the settings`() {
        val computed = run(collecting(CALIBRATION_VIEWS), 400 to Event.CalibrationComputed(result))
        val s = run(computed.copy(calibrations = listOf(desk)), 500 to Event.CalibrationSaved(wall))
        assertEquals(listOf(wall, desk), s.calibrations, "newest first")
        assertEquals(wall.id, s.settings.calibration)
        assertEquals(wall, s.chosenCalibration())
        assertNull(s.calibrationResult)
        assertEquals(PageId.SETTINGS, s.page?.id)
    }

    @Test
    fun `closing the page drops a result that wasn't saved`() {
        val s = run(collecting(CALIBRATION_VIEWS), 400 to Event.CalibrationComputed(result), 500 to Event.Back)
        assertNull(s.calibrationResult)
        assertFalse(s.pageOpen())
    }

    @Test
    fun `recordings carry the chosen calibration or the phone's own values`() {
        var s = state().copy(calibrations = listOf(wall, desk))
        assertNull(s.chosenCalibration())
        s = run(s, 0 to Event.ChooseCalibration(desk.id))
        assertEquals(desk, s.chosenCalibration())
        assertEquals(s, run(s, 100 to Event.ChooseCalibration("gone")), "only what is listed can be chosen")
        assertNull(run(s, 100 to Event.ChooseCalibration(null)).chosenCalibration())
    }

    @Test
    fun `deleting asks first`() {
        var s = run(state().copy(calibrations = listOf(wall, desk), settings = Settings(calibration = desk.id)), 0 to Event.TapDrop(PageId.SETTINGS))
        s = run(s, 100 to Event.AskDeleteCalibration(desk.id))
        assertEquals(desk.id, s.page?.selected)
        assertEquals(2, s.calibrations.size)
        assertNull(run(s, 200 to Event.AskDeleteCalibration(desk.id)).page?.selected, "asked again, the question goes")
        s = run(s, 200 to Event.DeleteCalibration(desk.id))
        assertEquals(listOf(wall), s.calibrations)
        assertNull(s.page?.selected)
        assertNull(s.settings.calibration, "the deleted one can't stay chosen")
    }

    @Test
    fun `a calibration whose file is gone is forgotten`() {
        val s = run(state().copy(calibrations = listOf(wall, desk), settings = Settings(calibration = wall.id)), 0 to Event.CalibrationsChanged(listOf(desk)))
        assertEquals(listOf(desk), s.calibrations)
        assertNull(s.settings.calibration)
    }

    @Test
    fun `a file that isn't a calibration of this camera gives way to a card`() {
        val s = run(state(), 0 to Event.TapDrop(PageId.SETTINGS), 100 to Event.ImportFailed)
        assertFalse(s.pageOpen())
        assertEquals(Text.IMPORT_FAILED, s.card?.text)
    }

    @Test
    fun `a camera without values of its own is a problem until a calibration is chosen`() {
        val problem = "Camera not calibrated"
        assertFalse(issues(state()).any { it.title == problem })
        var s = uncalibrated().copy(calibrations = listOf(desk))
        assertTrue(issues(s).any { it.title == problem && it.level == Level.WARNING })
        assertEquals(Overall.WARNING, overall(s))
        s = run(s, 0 to Event.ChooseCalibration(desk.id))
        assertFalse(issues(s).any { it.title == problem })
    }

    @Test
    fun `while views are collected the pill counts them and a hint says what to do`() {
        val s = collecting(12)
        assertEquals("12 / 30", calibrationCount(s.calibrating!!, 350.0))
        assertEquals("Now another place or angle", calibrationHint(s.calibrating!!))
        assertEquals("Hold still", calibrationHint(run(s, 400 to progress(12, BoardSight.MOVING)).calibrating!!))
        assertEquals("Working it out…", calibrationHint(run(s, 400 to progress(CALIBRATION_VIEWS)).calibrating!!))
    }

    @Test
    fun `a result is judged by its error`() {
        assertEquals("Good calibration" to listOf("Error: 0.31 px"), resultSummary(CalibrationResult(0.31, null)))
        assertEquals("Usable calibration", resultSummary(CalibrationResult(0.7, null)).first)
        assertEquals(
            "Poor calibration – better try again" to listOf("Error: 1.80 px", "The phone's own values: 2.40 px"),
            resultSummary(CalibrationResult(1.8, 2.4)),
        )
    }

    @Test
    fun `with an IMU the phone is moved about after the views, for a set time`() {
        var s = moving()
        assertEquals(400.0, s.calibrating?.movingSince)
        assertEquals(false, s.calibrating?.computing)
        assertEquals("00:20", calibrationCount(s.calibrating!!, 400.0))
        assertEquals("00:05", calibrationCount(s.calibrating!!, 400.0 + CALIBRATION_MOTION_MS - 4500))
        assertEquals("Keep the board in view", calibrationHint(s.calibrating!!))
        s = run(s, 1000 to progress(CALIBRATION_VIEWS + 3, BoardSight.MOVING))
        assertEquals(CALIBRATION_VIEWS, s.calibrating?.views, "no more views are taken")
        assertEquals("Keep moving: turn and shift the phone", calibrationHint(s.calibrating!!))
        s = run(s, 400 + CALIBRATION_MOTION_MS - 1 to Event.Tick)
        assertEquals(false, s.calibrating?.computing)
        s = run(s, 400 + CALIBRATION_MOTION_MS to Event.Tick)
        assertEquals(true, s.calibrating?.computing)
    }

    @Test
    fun `the record button ends the moving about early`() {
        val s = run(moving(), 5000 to Event.TapShutter)
        assertEquals(true, s.calibrating?.computing)
    }

    @Test
    fun `without a usable IMU the camera alone is calibrated`() {
        for (unusable in listOf<(AppState) -> AppState>(
            { it.copy(settings = it.settings.copy(imu = false)) },
            { it.copy(permissions = it.permissions.copy(motion = Access.DENIED)) },
            { it.copy(measurements = it.measurements.copy(imu = it.measurements.imu.copy(available = false))) },
            { it.copy(measurements = it.measurements.copy(imu = it.measurements.imu.copy(onCameraClock = false))) },
        )) {
            val s = collecting(CALIBRATION_VIEWS, unusable(state()))
            assertNull(s.calibrating?.movingSince)
            assertEquals(true, s.calibrating?.computing)
        }
    }

    @Test
    fun `a result says what was found about the IMU`() {
        fun imuLine(r: CalibrationResult) = resultSummary(r).second.lastOrNull { it.startsWith("Camera to IMU") }
        assertNull(imuLine(CalibrationResult(0.3, null)))
        assertEquals("Camera to IMU: not found – too little motion", imuLine(CalibrationResult(0.3, null, moved = true)))
        assertEquals(
            "Camera to IMU: rotation, distance, time offset 3 ms",
            imuLine(CalibrationResult(0.3, null, ImuResult(3.2, true), moved = true)),
        )
        assertEquals(
            "Camera to IMU: rotation, time offset -12 ms; too little motion for the distance",
            imuLine(CalibrationResult(0.3, null, ImuResult(-12.4, false), moved = true)),
        )
    }

    @Test
    fun `a saved calibration says if it knows the IMU`() {
        assertEquals("Today, 14:59 · 0.31 px · with IMU", calibrationDetail(desk.copy(createdAt = TestSupport.scenarios.nowMs - 60_000, withImu = true), TestSupport.scenarios.nowMs, TestSupport.zone))
    }
}
