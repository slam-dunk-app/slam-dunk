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
    private val lens = CalibrationValues("equidistant", listOf(358.21, 357.9, 511.62, 383.12), listOf(0.012, -0.0041, 0.0013, -0.0002), 30)

    /** The same with five of its views kept out of the fit. */
    private val tested = lens.copy(testViews = 5, fitErrorPx = 0.19)
    /** Nearly an exchange of axes, as a camera and an IMU mounted square to the phone give it: 0.3° off. */
    private val transform = listOf(listOf(0.002, -0.99999, -0.004, 0.0118), listOf(-0.99999, -0.002, -0.001, -0.0342), listOf(0.001, 0.004, -0.99999, 0.0021), listOf(0.0, 0.0, 0.0, 1.0))
    private val desk = Calibration("2026-11-12_10-00-00", "Desk", 1_000, 0.31, lens)
    private val wall = Calibration("2026-11-12_11-00-00", "Wall", 2_000, 0.62, lens)
    private val result = CalibrationResult(0.4, null, lens)

    private fun progress(views: Int, sight: BoardSight = BoardSight.SEEN) = Event.CalibrationProgress(views, sight)

    /** The calibration page, opened from the settings page. */
    private fun onCalibrationPage(s: AppState = state()) = run(s, 0 to Event.TapDrop(PageId.SETTINGS), 100 to Event.NewCalibration)

    private fun collecting(views: Int, s: AppState = state()) = run(onCalibrationPage(s), 200 to Event.StartCalibration, 300 to progress(views))

    private fun reporting(own: OwnValues) = state().let { it.copy(measurements = it.measurements.copy(camera = it.measurements.camera.copy(own = own))) }

    private fun uncalibrated() = reporting(OwnValues())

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
        val s = collecting(15)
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
        assertEquals("12 / 30", calibrationCount(s.calibrating!!))
        assertEquals("Now another place or angle", calibrationHint(s.calibrating!!))
        assertEquals("Hold still", calibrationHint(run(s, 400 to progress(12, BoardSight.MOVING)).calibrating!!))
        assertEquals("Working it out…", calibrationHint(run(s, 400 to progress(CALIBRATION_VIEWS)).calibrating!!))
    }

    @Test
    fun `a result is judged by its error and shows what was found`() {
        val (verdict, facts) = resultSummary(CalibrationResult(0.31, null, lens))
        assertEquals("Good calibration", verdict)
        assertEquals(listOf("Accuracy: 0.31 px (below 0.5 is good)") + calibrationValues(lens), facts)
        assertEquals("Usable calibration", resultSummary(CalibrationResult(0.7, null, lens)).first)
        val poor = resultSummary(CalibrationResult(1.8, 2.4, lens))
        assertEquals("Poor calibration – better try again", poor.first)
        assertEquals(listOf("Accuracy: 1.80 px (below 0.5 is good)", "With the phone's own values: 2.40 px"), poor.second.take(2))
    }

    @Test
    fun `a calibration tested on views kept out of the fit says so`() {
        val (_, facts) = resultSummary(CalibrationResult(0.31, null, tested))
        assertEquals("Accuracy: 0.31 px on the test views (below 0.5 is good)", facts.first())
        assertEquals(listOf("Views: 25 to calibrate, 5 to test", "Fit to the views calibrated with: 0.19 px"), calibrationValues(tested).drop(4))
    }

    @Test
    fun `a calibration's values are shown a line each`() {
        assertEquals(
            listOf(
                "Lens model: fisheye (equidistant)",
                "Focal length: 358.2 × 357.9 px",
                "Optical centre: 511.6, 383.1 px",
                "Distortion: 0.0120, -0.0041, 0.0013, -0.0002",
                "Views: 30",
            ),
            calibrationValues(lens),
        )
        assertEquals("Lens model: standard (radtan)", calibrationValues(lens.copy(model = "radtan")).first())
    }

    @Test
    fun `a saved calibration says when it was made and how good it is`() {
        assertEquals("Today, 14:59 · 0.31 px", calibrationDetail(desk.copy(createdAt = TestSupport.scenarios.nowMs - 60_000), TestSupport.scenarios.nowMs, TestSupport.zone))
    }

    @Test
    fun `what the phone itself reports is shown, and what it doesn't is named`() {
        val all = OwnValues(listOf(347.5, 347.4, 512.0, 384.2), listOf(0.0137, -0.0239, 0.0, 0.0007), transform)
        assertEquals("As the phone reports them", ownValuesDetail(all))
        assertEquals(
            listOf(
                "Focal length: 347.5 × 347.4 px",
                "Optical centre: 512.0, 384.2 px",
                "Distortion: 0.0137, -0.0239, 0.0000, 0.0007",
                "Camera axes along the IMU's: x = -y, y = -x, z = -z (0.3° off)",
                "Camera from IMU: 1.2, -3.4, 0.2 cm",
            ),
            ownValues(all),
        )
        // A phone that says how the camera sits to the IMU but not where, and nothing of the lens.
        val turned = OwnValues(transform = transform.map { row -> row.take(3) + 0.0 }.dropLast(1) + listOf(transform[3]))
        assertEquals("This phone reports no intrinsics", ownValuesDetail(turned))
        assertEquals(
            listOf("Intrinsics: not reported", "Distortion: not reported", "Camera axes along the IMU's: x = -y, y = -x, z = -z (0.3° off)", "Camera from IMU: not reported"),
            ownValues(turned),
        )
        assertTrue(issues(reporting(turned)).any { it.title == "Camera not calibrated" }, "without intrinsics a recording needs a calibration")
        assertEquals("This phone reports none", ownValuesDetail(OwnValues()))
        assertEquals(emptyList(), ownValues(OwnValues()))
    }
}
