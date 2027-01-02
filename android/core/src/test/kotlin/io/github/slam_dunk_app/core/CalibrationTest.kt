package io.github.slam_dunk_app.core

import io.github.slam_dunk_app.core.TestSupport.run
import io.github.slam_dunk_app.core.TestSupport.state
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
    private val imu = ImuValues(
        // Nearly an exchange of axes, as a camera and an IMU mounted square to the phone give it: 0.3° off.
        listOf(listOf(0.002, -0.99999, -0.004, 0.0118), listOf(-0.99999, -0.002, -0.001, -0.0342), listOf(0.001, 0.004, -0.99999, 0.0021), listOf(0.0, 0.0, 0.0, 1.0)),
        timeOffsetMs = 3.14,
        distanceMeasured = true,
        squareM = 0.0351,
        phoneDiffDeg = 0.42,
    )
    private val desk = Calibration("2026-11-12_10-00-00", "0/3", "Desk", 1_000, 0.31, lens)
    private val wall = Calibration("2026-11-12_11-00-00", "0/3", "Wall", 2_000, 0.62, lens)
    private val result = CalibrationResult(0.4, null, lens)

    private fun progress(views: Int, sight: BoardSight = BoardSight.SEEN) = Event.CalibrationProgress(views, sight)

    /** The new calibration page, opened from the settings page by way of the calibration page. */
    private fun onCalibrationPage(s: AppState = state()) =
        run(s, 0 to Event.TapDrop(PageId.SETTINGS), 50 to Event.OpenPage(PageId.CALIBRATION), 100 to Event.NewCalibration(desk.camera))

    /** Views are collected, for the camera alone unless [withImu]. */
    private fun collecting(views: Int, withImu: Boolean = false, s: AppState = state()) =
        run(onCalibrationPage(s), 200 to Event.StartCalibration(withImu), 300 to progress(views))

    /** All views are in and the phone is moved about, since 400. */
    private fun moving() = run(collecting(CALIBRATION_VIEWS - 1, withImu = true), 400 to progress(CALIBRATION_VIEWS))

    /** A result waits to be saved, since 400. */
    private fun computed(s: AppState = state()) = run(collecting(CALIBRATION_VIEWS, s = s), 400 to Event.CalibrationComputed(result))

    /** With these calibrations saved, and [chosen] chosen for its camera. */
    private fun withCalibrations(vararg saved: Calibration, chosen: Calibration? = null) =
        state().let { it.copy(calibrations = saved.toList(), settings = it.settings.copy(calibrations = listOfNotNull(chosen).associate { c -> c.camera to c.id })) }

    /** "Label: value | factory": details as one line each, to compare. */
    private fun lines(facts: List<Fact>) = facts.map { f -> "${f.label}: ${f.value.joinToString(", ")}${f.factory?.let { " | ${it.joinToString(", ")}" }.orEmpty()}" }

    private fun reporting(own: OwnValues) = state().let { it.copy(measurements = it.measurements.copy(camera = it.measurements.camera.copy(own = own))) }

    private fun uncalibrated() = reporting(OwnValues())

    @Test
    fun `the calibration page is a submenu of the settings, and starting one a submenu of it`() {
        assertNull(run(state(), 0 to Event.NewCalibration(desk.camera)).page)
        assertEquals(PageId.STATUS, run(state(), 0 to Event.TapDrop(PageId.STATUS), 100 to Event.NewCalibration(desk.camera)).page?.id)
        var s = onCalibrationPage()
        assertEquals(PageId.NEW_CALIBRATION, s.page?.id)
        for (page in listOf(PageId.CALIBRATION, PageId.NEW_CALIBRATION)) assertEquals(DropId.SETTINGS, page.drop(), "the settings drop stays, as the back button")
        // It and the platform's back both lead one level up.
        s = run(s, 200 to Event.TapDrop(PageId.SETTINGS))
        assertEquals(PageId.CALIBRATION, s.page?.id)
        assertTrue(s.pageOpen())
        s = run(s, 300 to Event.Back)
        assertEquals(PageId.SETTINGS, s.page?.id)
        assertTrue(s.pageOpen())
        assertFalse(run(s, 400 to Event.Back).pageOpen())
    }

    @Test
    fun `one calibration shows its details at a time, or the factory calibration`() {
        fun at(s: AppState, id: String) = run(s, 200 to Event.ToggleDetails(id))
        val s = at(run(withCalibrations(wall, desk), 0 to Event.OpenPage(PageId.CALIBRATION)), desk.id)
        assertEquals(desk.id, s.page?.selected)
        assertEquals(factoryId(desk.camera), at(s, factoryId(desk.camera)).page?.selected)
        assertNull(at(s, desk.id).page?.selected)
        assertNull(s.chosenCalibration(), "showing details chooses nothing")
    }

    @Test
    fun `details stay open when the recordings change`() {
        val s = run(withCalibrations(desk), 0 to Event.OpenPage(PageId.CALIBRATION), 100 to Event.ToggleDetails(desk.id), 200 to Event.RecordingsChanged(emptyList()))
        assertEquals(desk.id, s.page?.selected)
    }

    @Test
    fun `what to calibrate is kept for the next time`() {
        val s = run(onCalibrationPage(), 200 to Event.PickCalibrationKind(withImu = false))
        assertFalse(onCalibrationPage(s).settings.calibrationWithImu)
    }

    @Test
    fun `a poor result can be started over from`() {
        val s = run(computed(), 500 to Event.TryAgain)
        assertNull(s.calibrationResult)
        assertEquals(Page(PageId.NEW_CALIBRATION, Page.Phase.OPEN, 500.0), s.page)
    }

    @Test
    fun `Camera closes the page and collects views, with every other control gone`() {
        val s = run(onCalibrationPage(), 200 to Event.StartCalibration(withImu = false))
        assertFalse(s.pageOpen())
        assertEquals(Calibrating(200.0), s.calibrating)
        assertEquals(Calibrating(200.0, withImu = true), run(onCalibrationPage(), 200 to Event.StartCalibration(withImu = true)).calibrating)
        assertEquals(s, run(s, 300 to Event.TapDrop(PageId.STATUS)), "no page opens meanwhile")
        assertTrue(s.shutterEnabled())
    }

    @Test
    fun `starting needs the camera`() {
        val s = run(onCalibrationPage(), 150 to Event.PermissionsChanged(camera = CameraAccess.DENIED), 200 to Event.StartCalibration(withImu = false))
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
        assertEquals(PageId.NEW_CALIBRATION, s.page?.id)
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
    fun `saving lists the calibration, chooses it and goes back to the calibration page`() {
        val s = run(computed().copy(calibrations = listOf(desk)), 500 to Event.CalibrationSaved(wall))
        assertEquals(listOf(wall, desk), s.calibrations, "newest first")
        assertEquals(wall, s.chosenCalibration())
        assertNull(s.calibrationResult)
        assertEquals(PageId.CALIBRATION, s.page?.id)
    }

    @Test
    fun `a pairing link that closes the page drops the result too`() {
        val s = run(collecting(CALIBRATION_VIEWS), 400 to Event.CalibrationComputed(result), 500 to Event.CodeOpened(LaptopCode("hub1", "charge")))
        assertNull(s.page)
        assertNull(s.calibrationResult)
    }

    @Test
    fun `a board square that is no size is ignored`() {
        val s = state()
        assertEquals(s, run(s, 0 to Event.SetBoardSquare(0.0), 10 to Event.SetBoardSquare(Double.NaN)))
        assertEquals(25.0, run(s, 0 to Event.SetBoardSquare(25.0)).settings.boardSquareMm)
    }

    @Test
    fun `leaving the page drops a result that wasn't saved`() {
        val s = run(computed(), 500 to Event.Back)
        assertNull(s.calibrationResult)
        assertEquals(PageId.CALIBRATION, s.page?.id)
    }

    @Test
    fun `recordings carry the chosen calibration or the factory calibration`() {
        var s = withCalibrations(wall, desk)
        assertNull(s.chosenCalibration())
        s = run(s, 0 to Event.ChooseCalibration(desk.id))
        assertEquals(desk, s.chosenCalibration())
        assertEquals(s, run(s, 100 to Event.ChooseCalibration("gone")), "only what is listed can be chosen")
        assertNull(run(s, 100 to Event.ChooseFactoryCalibration(desk.camera)).chosenCalibration())
    }

    @Test
    fun `calibrations are of one camera, and each camera keeps its choice`() {
        val main = desk.copy(id = "main", name = "Main", camera = "0")
        fun use(s: AppState, id: String) = run(s, 0 to Event.PickCamera(id))
        var s = use(run(withCalibrations(wall, desk, main, chosen = desk), 0 to Event.ToggleSetting(Setting.AUTO_CAMERA)), "0")
        assertEquals(listOf(main), s.savedCalibrations())
        assertNull(s.chosenCalibration(), "none is chosen for it yet")
        s = run(s, 0 to Event.ChooseCalibration(main.id))
        assertEquals(main, s.chosenCalibration())
        // Another camera's is chosen for that one, whichever is in use.
        val other = run(s, 0 to Event.ChooseCalibration(wall.id))
        assertEquals(main, other.chosenCalibration())
        assertEquals(wall, use(other, desk.camera).chosenCalibration())
        assertTrue(s.factoryValues() != state().factoryValues())
        s = use(s, desk.camera)
        assertEquals(listOf(wall, desk), s.savedCalibrations())
        assertEquals(desk, s.chosenCalibration())
    }

    @Test
    fun `an imported factory calibration has no error, views or time offset`() {
        val now = TestSupport.scenarios.nowMs
        val values = lens.copy(views = 0, imu = imu.copy(timeOffsetMs = null, squareM = null))
        val factory = desk.copy(createdAt = now - 60_000, errorPx = null, values = values)
        assertEquals("Today, 14:59 · with IMU", calibrationDetail(factory, now, TestSupport.zone))
        val labels = calibrationValues(values).map { it.label }
        assertTrue("Camera from IMU (cm)" in labels)
        for (l in listOf("Error", "Views", "Time offset")) assertFalse(l in labels, l)
        assertEquals(Note("Desk", NoteLevel.INFO), calibrationInUse(withCalibrations(factory, chosen = factory)))
    }

    @Test
    fun `deleting asks first`() {
        var s = run(withCalibrations(wall, desk, chosen = desk), 0 to Event.OpenPage(PageId.CALIBRATION), 50 to Event.AskDeleteCalibration(desk.id), 60 to Event.ToggleDetails(desk.id))
        assertEquals(false, s.page?.confirming, "Delete is among its details: nothing to ask about without them")
        s = run(s, 100 to Event.AskDeleteCalibration(desk.id))
        assertEquals(true, s.page?.confirming)
        assertEquals(2, s.calibrations.size)
        assertEquals(false, run(s, 200 to Event.AskDeleteCalibration(desk.id)).page?.confirming, "asked again, the question goes")
        s = run(s, 200 to Event.DeleteCalibration(desk.id))
        assertEquals(listOf(wall), s.calibrations)
        assertNull(s.page?.selected)
        assertEquals(emptyMap(), s.settings.calibrations, "the deleted one can't stay chosen")
    }

    @Test
    fun `a calibration whose file is gone is forgotten`() {
        val s = run(withCalibrations(wall, desk, chosen = wall), 0 to Event.CalibrationsChanged(listOf(desk)))
        assertEquals(listOf(desk), s.calibrations)
        assertEquals(emptyMap(), s.settings.calibrations)
    }

    /** Calibrating the main camera, which isn't in use, has been chosen. */
    private fun onOtherCamerasPage(s: AppState = state()) =
        run(s, 0 to Event.OpenPage(PageId.CALIBRATION), 50 to Event.ToggleCalibrationCamera("0"), 100 to Event.NewCalibration("0"))

    @Test
    fun `calibrating a camera that isn't in use switches to it until the result is saved`() {
        var s = onOtherCamerasPage()
        assertEquals("0", s.camera()?.id)
        s = run(s, 200 to Event.StartCalibration(withImu = false), 300 to progress(CALIBRATION_VIEWS))
        // The page has gone; the calibration goes on with that camera.
        s = run(s, 5000 to Event.Tick)
        assertEquals("0", s.camera()?.id)
        s = run(s, 5100 to Event.CalibrationComputed(result))
        assertEquals("0", s.camera()?.id)
        s = run(s, 5200 to Event.CalibrationSaved(desk.copy(id = "main", camera = "0")))
        assertEquals(desk.camera, s.camera()?.id)
        assertEquals(CameraSetting.Auto, s.settings.camera)
        assertEquals(mapOf("0" to "main"), s.settings.calibrations)
        assertEquals(PageId.CALIBRATION, s.page?.id)
        assertEquals("0", s.page?.camera, "its calibrations are shown")
    }

    @Test
    fun `given up, it switches back, without a card`() {
        val back = run(onOtherCamerasPage(), 200 to Event.Back)
        assertEquals(desk.camera, back.camera()?.id)
        assertEquals("0", back.page?.camera)
        val started = run(onOtherCamerasPage(), 200 to Event.StartCalibration(withImu = false), 5000 to Event.Tick, 5100 to Event.Back)
        assertNull(started.calibrating)
        assertEquals(desk.camera, started.camera()?.id)
        assertNull(started.card)
        // Also while the page is still closing.
        val recorded = run(onOtherCamerasPage(), 200 to Event.StartCalibration(withImu = false), 300 to Event.Back, 400 to Event.TapShutter)
        assertEquals(desk.camera, recorded.recording?.cameraId)
    }

    @Test
    fun `it ends if that camera goes, not if the one in use does`() {
        fun without(s: AppState, id: String) = run(s, 600 to Event.CamerasChanged(s.measurements.cameras.filter { it.id != id }))
        assertEquals(PageId.CALIBRATION, without(onOtherCamerasPage(), "0").page?.id)
        val started = run(onOtherCamerasPage(), 200 to Event.StartCalibration(withImu = false))
        assertNull(without(started, "0").calibrating)
        assertTrue(without(started, desk.camera).calibrating != null)
    }

    @Test
    fun `a camera that can't record any more ends its calibration`() {
        fun only(s: AppState) = s.copy(measurements = s.measurements.copy(cameras = s.measurements.cameras.take(1)))
        assertNull(run(only(collecting(5)), 600 to Event.FrameRatesChanged(emptyList())).calibrating)
        val s = run(only(computed()), 600 to Event.FrameRatesChanged(emptyList()))
        assertNull(s.calibrationResult)
        assertEquals(PageId.CALIBRATION, s.page?.id)
    }

    @Test
    fun `the calibrated camera going still says that the chosen one has gone`() {
        val manual = run(state(), 0 to Event.ToggleSetting(Setting.AUTO_CAMERA))
        val s = run(collecting(5, s = manual), 5000 to Event.Tick)
        val gone = run(s, 5100 to Event.CamerasChanged(s.measurements.cameras.filter { it.id != s.camera()?.id }))
        assertNull(gone.calibrating)
        assertTrue("not available" in gone.card?.text.orEmpty(), gone.card?.text)
    }

    @Test
    fun `the calibration page has the camera in use first, then the others with what they go by`() {
        val main = desk.copy(id = "main", camera = "0")
        val shown = calibrationCameras(run(withCalibrations(wall, main), 0 to Event.ChooseCalibration("main")))
        assertEquals(desk.camera, shown.inUse?.camera?.id)
        assertEquals("Desk · 0.31 px", shown.others.first { it.camera.id == "0" }.detail)
        assertTrue(shown.others.none { it.camera.id == desk.camera })
    }

    @Test
    fun `a shared calibration's file is named like it, without what names can't have`() {
        assertEquals("Pixel 9 Pro, desk.json", calibrationFileName("Pixel 9 Pro, desk"))
        assertEquals("a-b-c.json", calibrationFileName("a/b:c"))
        assertEquals("Calibration.json", calibrationFileName(" .."))
    }

    @Test
    fun `a file that isn't a calibration for this phone gives way to a card`() {
        val s = run(state(), 0 to Event.TapDrop(PageId.SETTINGS), 100 to Event.ImportFailed)
        assertFalse(s.pageOpen())
        assertEquals(Text.IMPORT_FAILED, s.card?.text)
    }

    @Test
    fun `a camera without values of its own is a problem until a calibration is chosen`() {
        val problem = "Camera not calibrated"
        assertFalse(issues(state()).any { it.title == problem })
        var s = uncalibrated().copy(calibrations = listOf(desk))
        assertTrue(issues(s).any { it.title == problem && it.level == Level.WARNING && it.action == "Calibrate" && it.opens == PageId.CALIBRATION })
        assertEquals(Note(Text.NOT_CALIBRATED, NoteLevel.WARNING), calibrationInUse(s))
        assertEquals(Overall.WARNING, overall(s))
        s = run(s, 0 to Event.ChooseCalibration(desk.id))
        assertFalse(issues(s).any { it.title == problem })
        assertEquals(Note("Desk · 0.31 px", NoteLevel.INFO), calibrationInUse(s))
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
    fun `a result is judged by its error and shows what was found`() {
        assertEquals(
            ResultSummary(null, "Good calibration", "0.31 px", listOf("Error on the views. Below 0.5 px is good."), null, calibrationValues(lens)),
            resultSummary(CalibrationResult(0.31, null, lens)),
        )
        assertEquals("Usable calibration", resultSummary(CalibrationResult(0.7, null, lens)).verdict)
        val poor = resultSummary(CalibrationResult(1.8, 2.4, lens))
        assertEquals("Poor calibration", poor.verdict)
        assertEquals(Level.ERROR, poor.level)
        assertEquals(listOf("Error on the views. Below 0.5 px is good.", "Factory calibration: 2.40 px.", "Better try again, with more varied views."), poor.lines)
    }

    @Test
    fun `a calibration tested on views kept out of the fit says so`() {
        val summary = resultSummary(CalibrationResult(0.31, null, tested))
        assertEquals("Error on views kept for testing. Below 0.5 px is good.", summary.lines.first())
        assertEquals(listOf("Views: 25 + 5 to test", "Error on the other views: 0.19 px"), lines(summary.facts).drop(4))
    }

    @Test
    fun `a new calibration is named by what it calibrated and when`() {
        val at = java.time.ZonedDateTime.of(2026, 11, 17, 16, 11, 0, 0, TestSupport.zone).toInstant().toEpochMilli()
        assertEquals("Camera, 17 Nov 16:11", calibrationName(result, at, TestSupport.zone))
        assertEquals("Camera and IMU, 17 Nov 16:11", calibrationName(result.copy(moved = true), at, TestSupport.zone))
    }

    @Test
    fun `while recording it says which calibration the recording carries`() {
        assertEquals("Calibration: factory", recordingCalibration(state()))
        assertEquals("Calibration: Desk", recordingCalibration(state().copy(calibrations = listOf(desk)).let { run(it, 0 to Event.ChooseCalibration(desk.id)) }))
        assertEquals("Calibration: none", recordingCalibration(uncalibrated()))
    }

    @Test
    fun `each value is shown beside what the phone reports for it`() {
        // A phone that reports its lens and how the camera is turned, but not where it is.
        val turnedOnly = imu.transform.mapIndexed { r, row -> if (r < 3) row.take(3) + 0.0 else row }
        val own = OwnValues(listOf(357.43, 357.43, 512.19, 384.77), listOf(-0.0007, -0.0003, 0.0003, -0.0006, 0.0004), turnedOnly)
        assertEquals(
            listOf(
                "Error: 0.31 px | 1.84 px",
                "Focal length (px): 358.2 × 357.9 | 357.4 × 357.4",
                "Optical centre (px): 511.6, 383.1 | 512.2, 384.8",
                "Lens model: equidistant | radtan",
                // The models' coefficients mean different things, so they are named.
                "Distortion: k1 0.0120, k2 -0.0041, k3 0.0013, k4 -0.0002 | k1 -0.0007, k2 -0.0003, p1 0.0003, p2 -0.0006, k3 0.0004",
                "Camera axes in IMU's: x = -y, y = -x, z = -z | x = -y, y = -x, z = -z",
                "Off square: 0.3° | 0.3°",
                "Rotation from factory's: 0.4°",
                // The phone doesn't say where the camera is, so nothing stands beside it.
                "Camera from IMU (cm): 1.2, -3.4, 0.2",
                "Time offset: 3.1 ms",
                "Views: 30",
                "Board squares: 35.1 mm",
            ),
            lines(calibrationValues(lens.copy(imu = imu), own, 0.31, 1.84)),
        )
    }

    @Test
    fun `a calibration's values stand alone where the phone reports nothing or the IMU wasn't looked for`() {
        assertEquals(
            listOf(
                "Focal length (px): 358.2 × 357.9",
                "Optical centre (px): 511.6, 383.1",
                "Lens model: equidistant",
                "Distortion: k1 0.0120, k2 -0.0041, k3 0.0013, k4 -0.0002",
                "Views: 30",
            ),
            lines(calibrationValues(lens)),
        )
        // Without a factory rotation to set it against, nor a square size.
        assertEquals(
            listOf("Camera axes in IMU's: x = -y, y = -x, z = -z", "Off square: 0.3°", "Camera from IMU (cm): not found", "Time offset: 3.1 ms", "Views: 30"),
            lines(calibrationValues(lens.copy(imu = imu.copy(distanceMeasured = false, squareM = null, phoneDiffDeg = null)))).drop(4),
        )
    }

    @Test
    fun `with the IMU the phone is moved about after the views, for a set time, held still at first`() {
        var s = moving()
        assertEquals(400.0, s.calibrating?.movingSince)
        assertEquals(false, s.calibrating?.computing)
        assertEquals("01:00", calibrationCount(s.calibrating!!, 400.0))
        assertEquals("00:05", calibrationCount(s.calibrating!!, 400.0 + CALIBRATION_MOTION_MS - 4500))
        assertEquals("Hold still", calibrationHint(s.calibrating!!))
        s = run(s, 1000 to progress(CALIBRATION_VIEWS + 3, BoardSight.MOVING))
        assertEquals(CALIBRATION_VIEWS, s.calibrating?.views, "no more views are taken")
        assertEquals("Hold still", calibrationHint(s.calibrating!!))
        s = run(s, 400 + CALIBRATION_STILL_MS - 1 to Event.Tick)
        assertEquals(true, s.calibrating?.still)
        s = run(s, 400 + CALIBRATION_STILL_MS to Event.Tick)
        assertEquals(false, s.calibrating?.still)
        assertEquals("Keep turning and shifting", calibrationHint(s.calibrating!!))
        s = run(s, 5000 to progress(CALIBRATION_VIEWS, BoardSight.NONE))
        assertEquals("Board lost – slow down", calibrationHint(s.calibrating!!))
        s = run(s, 400 + CALIBRATION_MOTION_MS - 1 to Event.Tick)
        assertEquals(false, s.calibrating?.computing)
        s = run(s, 400 + CALIBRATION_MOTION_MS to Event.Tick)
        assertEquals(true, s.calibrating?.computing)
    }

    @Test
    fun `the record button ends the moving about early, even while held still`() {
        for (at in listOf(1000, 5000)) {
            val s = run(moving(), at to Event.TapShutter)
            assertEquals(true, s.calibrating?.computing)
            assertEquals(false, s.calibrating?.still)
        }
    }

    @Test
    fun `for the camera alone there is no moving about, even with a usable IMU`() {
        val s = collecting(CALIBRATION_VIEWS)
        assertNull(s.calibrating?.movingSince)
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
            val s = collecting(CALIBRATION_VIEWS, withImu = true, s = unusable(state()))
            assertNull(s.calibrating?.movingSince)
            assertEquals(true, s.calibrating?.computing)
        }
    }

    @Test
    fun `a result says what moving about didn't tell of the IMU, and what to do`() {
        for ((problem, advice) in listOf(ImuProblem.FEW_FRAMES to "Move slower", ImuProblem.LITTLE_TURNING to "Turn the phone more", ImuProblem.NO_MATCH to "Move more smoothly")) {
            val missing = resultSummary(CalibrationResult(0.3, null, lens, moved = true, imuProblem = problem)).missing
            assertTrue(advice in missing?.detail.orEmpty(), missing?.detail)
        }
        val noDistance = lens.copy(imu = imu.copy(distanceMeasured = false))
        assertEquals(Text.DISTANCE_NOT_FOUND, resultSummary(CalibrationResult(0.3, null, noDistance, moved = true)).missing?.name)
        assertNull(resultSummary(CalibrationResult(0.3, null, lens.copy(imu = imu), moved = true)).missing)
    }

    @Test
    fun `the steps are only those the kind of calibration needs`() {
        assertEquals(Step.Id.entries, calibrationSteps(withImu = true, BoardSquareFrom.GUESS).map { it.id })
        assertEquals(listOf(Step.Id.BOARD, Step.Id.POINT, Step.Id.VIEWS), calibrationSteps(withImu = false, BoardSquareFrom.GUESS).map { it.id })
    }

    @Test
    fun `only the moving about can be done again, with the views as they are`() {
        val found = CalibrationResult(0.3, null, lens.copy(views = 27), moved = true, imuProblem = ImuProblem.FEW_FRAMES)
        val onResult = run(moving(), 5000 to Event.TapShutter, 5100 to Event.CalibrationComputed(found))
        var s = run(onResult, 6000 to Event.MoveAgain)
        assertFalse(s.pageOpen())
        assertNull(s.calibrationResult)
        assertEquals(Calibrating(6000.0, withImu = true, views = 27, movingSince = 6000.0, still = true, redoOf = found), s.calibrating)
        assertEquals("01:00", calibrationCount(s.calibrating!!, 6000.0))
        // It ends as the first time, and the new result takes the old one's place.
        s = run(s, 6000 + CALIBRATION_MOTION_MS to Event.Tick)
        assertEquals(true, s.calibrating?.computing)
        val better = found.copy(values = lens.copy(views = 27, imu = imu), imuProblem = null)
        s = run(s, 30_000 to Event.CalibrationComputed(better))
        assertEquals(better, s.calibrationResult)
        assertEquals(PageId.NEW_CALIBRATION, s.page?.id)
    }

    @Test
    fun `giving up the moving again brings the result back`() {
        val found = CalibrationResult(0.3, null, lens, moved = true, imuProblem = ImuProblem.NO_MATCH)
        val again = run(moving(), 5000 to Event.TapShutter, 5100 to Event.CalibrationComputed(found), 6000 to Event.MoveAgain)
        for (givenUp in listOf(Event.Back, Event.AppClosed, Event.PermissionsChanged(camera = CameraAccess.BUSY))) {
            val s = run(again, 7000 to givenUp)
            assertNull(s.calibrating)
            assertEquals(found, s.calibrationResult)
            assertEquals(PageId.NEW_CALIBRATION, s.page?.id)
        }
    }

    @Test
    fun `moving again needs a result that was moved for, and a usable IMU`() {
        val still = run(collecting(CALIBRATION_VIEWS), 400 to Event.CalibrationComputed(result))
        assertEquals(still, run(still, 500 to Event.MoveAgain), "the camera alone was calibrated")
        assertEquals(onCalibrationPage(), run(onCalibrationPage(), 500 to Event.MoveAgain), "nothing is worked out yet")
    }

    @Test
    fun `the square size is the printed one until it is measured, and is kept`() {
        val s = onCalibrationPage()
        assertEquals(BOARD_SQUARE_MM, s.settings.boardSquareMm)
        assertEquals(34.8, run(s, 150 to Event.SetBoardSquare(34.8)).settings.boardSquareMm)
    }

    @Test
    fun `the square size is read from what is typed, with a point or a comma`() {
        assertEquals(34.8, boardSquareMm("34.8"))
        assertEquals(34.8, boardSquareMm(" 34,8 "))
        assertEquals(35.0, boardSquareMm("35"))
        for (text in listOf("", "0", "-3", "3 cm", "1e3", ",")) assertNull(boardSquareMm(text), text)
    }

    @Test
    fun `a saved calibration says if it knows the IMU`() {
        assertEquals("Today, 14:59 · 0.31 px · with IMU", calibrationDetail(desk.copy(createdAt = TestSupport.scenarios.nowMs - 60_000, values = lens.copy(imu = imu)), TestSupport.scenarios.nowMs, TestSupport.zone))
    }

    @Test
    fun `what the phone itself reports is shown, and what it doesn't is named`() {
        val all = OwnValues(listOf(347.5, 347.4, 512.0, 384.2), listOf(0.0137, -0.0239, 0.0, 0.0007), imu.transform)
        assertEquals("Reported by the phone", ownValuesDetail(all))
        assertTrue(canShareOwnValues(all))
        assertEquals(
            listOf(
                "Focal length (px): 347.5 × 347.4",
                "Optical centre (px): 512.0, 384.2",
                "Lens model: radtan",
                "Distortion: k1 0.0137, k2 -0.0239, p1 0.0000, p2 0.0007",
                "Camera axes in IMU's: x = -y, y = -x, z = -z",
                "Off square: 0.3°",
                "Camera from IMU (cm): 1.2, -3.4, 0.2",
            ),
            lines(ownValues(all)),
        )
        // A phone that says how the camera sits to the IMU but not where, and nothing of the lens.
        val turned = OwnValues(transform = imu.transform.mapIndexed { r, row -> if (r < 3) row.take(3) + 0.0 else row })
        assertEquals("This phone reports no lens values", ownValuesDetail(turned))
        assertFalse(canShareOwnValues(turned))
        assertEquals(
            listOf(
                "Focal length (px): not reported",
                "Optical centre (px): not reported",
                "Distortion: not reported",
                "Camera axes in IMU's: x = -y, y = -x, z = -z",
                "Off square: 0.3°",
                "Camera from IMU (cm): not reported",
            ),
            lines(ownValues(turned)),
        )
        assertTrue(issues(reporting(turned)).any { it.title == "Camera not calibrated" }, "without intrinsics a recording needs a calibration")
        assertEquals("This phone reports none", ownValuesDetail(OwnValues()))
        assertEquals(emptyList(), ownValues(OwnValues()))
    }

    @Test
    fun `a laptop's guess of the square size never replaces what the user entered`() {
        val s = Settings()
        assertTrue(takesBoardSquare(s.boardSquareFrom, BoardSquareFrom.GUESS))
        // Also when it is the print's size.
        val entered = run(state(), 0 to Event.SetBoardSquare(BOARD_SQUARE_MM)).settings
        assertFalse(takesBoardSquare(entered.boardSquareFrom, BoardSquareFrom.GUESS))
        assertTrue(takesBoardSquare(entered.boardSquareFrom, BoardSquareFrom.SCREEN))
        // Shown in another size, a board once measured is no longer that large.
        assertTrue(takesBoardSquare(BoardSquareFrom.SCREEN, BoardSquareFrom.GUESS))
    }

    @Test
    fun `a size worked out from the screen needs no ruler`() {
        fun step(from: BoardSquareFrom) = calibrationSteps(withImu = true, from).single { it.id == Step.Id.SQUARE }.name
        assertEquals("Check square size", step(BoardSquareFrom.SCREEN))
        assertEquals("Measure square size", step(BoardSquareFrom.GUESS))
        assertEquals("Measure square size", step(BoardSquareFrom.USER))
    }

    @Test
    fun `an exact square size always shows a decimal`() {
        assertEquals("28.0", boardSquareText(Settings(boardSquareMm = 28.0, boardSquareFrom = BoardSquareFrom.SCREEN)))
        assertEquals("28", boardSquareText(Settings(boardSquareMm = 28.0)))
        assertEquals("34.8", boardSquareText(Settings(boardSquareMm = 34.8, boardSquareFrom = BoardSquareFrom.USER)))
    }
}
