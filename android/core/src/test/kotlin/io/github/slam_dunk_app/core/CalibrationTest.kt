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
    private val desk = Calibration("2026-11-12_10-00-00", "Desk", 1_000, 0.31, lens)
    private val wall = Calibration("2026-11-12_11-00-00", "Wall", 2_000, 0.62, lens)
    private val result = CalibrationResult(0.4, null, lens)

    private fun progress(views: Int, sight: BoardSight = BoardSight.SEEN) = Event.CalibrationProgress(views, sight)

    /** The calibration page, opened from the settings page. */
    private fun onCalibrationPage(s: AppState = state()) = run(s, 0 to Event.TapDrop(PageId.SETTINGS), 100 to Event.NewCalibration)

    /** Views are collected, for the camera alone unless [withImu]. */
    private fun collecting(views: Int, withImu: Boolean = false, s: AppState = state()) =
        run(onCalibrationPage(s), 200 to Event.StartCalibration(withImu), 300 to progress(views))

    /** All views are in and the phone is moved about, since 400. */
    private fun moving() = run(collecting(CALIBRATION_VIEWS - 1, withImu = true), 400 to progress(CALIBRATION_VIEWS))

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
    fun `a new calibration is named by what it calibrated and when`() {
        val at = java.time.ZonedDateTime.of(2026, 11, 17, 16, 11, 0, 0, TestSupport.zone).toInstant().toEpochMilli()
        assertEquals("Camera, 17 Nov 16:11", calibrationName(result, at, TestSupport.zone))
        assertEquals("Camera and IMU, 17 Nov 16:11", calibrationName(result.copy(moved = true), at, TestSupport.zone))
    }

    @Test
    fun `while recording it says which calibration the recording carries`() {
        assertEquals("Calibration: phone's own values", recordingCalibration(state()))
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
                "Lens model: fisheye (equidistant)",
                "Focal length: 358.2 × 357.9 px (phone: 357.4 × 357.4)",
                "Optical centre: 511.6, 383.1 px (phone: 512.2, 384.8, 1.7 px apart)",
                "Distortion: 0.0120, -0.0041, 0.0013, -0.0002 (phone: -0.0007, -0.0003, 0.0003, -0.0006, 0.0004)",
                "Views: 30",
                "Camera axes along the IMU's: x = -y, y = -x, z = -z (0.3° off)",
                "Against the phone's rotation: 0.4° apart",
                "Camera from IMU: 1.2, -3.4, 0.2 cm (phone: not reported)",
                "Time offset: 3.1 ms (phone: not reported)",
                "Board squares: 35.1 mm",
            ),
            calibrationValues(lens.copy(imu = imu), own),
        )
        // A phone that reports nothing: nothing to set beside the values.
        assertEquals(calibrationValues(lens.copy(imu = imu)), calibrationValues(lens.copy(imu = imu), OwnValues()))
        // One that reports its lens only.
        assertEquals("Against the phone's rotation: not reported", calibrationValues(lens.copy(imu = imu.copy(phoneDiffDeg = null)), own.copy(transform = null))[6])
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
        assertEquals(
            listOf(
                "Camera axes along the IMU's: x = -y, y = -x, z = -z (0.3° off)",
                "Against the phone's rotation: 0.4° apart",
                "Camera from IMU: 1.2, -3.4, 0.2 cm",
                "Time offset: 3.1 ms",
                "Board squares: 35.1 mm",
            ),
            calibrationValues(lens.copy(imu = imu)).drop(5),
        )
        // Without the phone's own rotation to set it against, nor a square size.
        assertEquals(
            listOf("Camera axes along the IMU's: x = -y, y = -x, z = -z (0.3° off)", "Camera from IMU: distance not found – shift the phone further, to and fro", "Time offset: 3.1 ms"),
            calibrationValues(lens.copy(imu = imu.copy(distanceMeasured = false, squareM = null, phoneDiffDeg = null))).drop(5),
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
        assertEquals("Keep moving: turn and shift the phone", calibrationHint(s.calibrating!!))
        s = run(s, 5000 to progress(CALIBRATION_VIEWS, BoardSight.NONE))
        assertEquals("Board lost: slow down, keep it in view", calibrationHint(s.calibrating!!))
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
    fun `a result says why moving about told nothing of the IMU`() {
        assertFalse(resultSummary(CalibrationResult(0.3, null, lens)).second.any { it.startsWith("Camera to IMU: not found") })
        for ((problem, advice) in listOf(ImuProblem.FEW_FRAMES to "move slower", ImuProblem.LITTLE_TURNING to "Turn the phone more", ImuProblem.NO_MATCH to "move more smoothly")) {
            val last = resultSummary(CalibrationResult(0.3, null, lens, moved = true, imuProblem = problem)).second.last()
            assertTrue(last.startsWith("Camera to IMU: not found") && advice in last, last)
        }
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
        assertEquals(PageId.CALIBRATION, s.page?.id)
    }

    @Test
    fun `giving up the moving again brings the result back`() {
        val found = CalibrationResult(0.3, null, lens, moved = true, imuProblem = ImuProblem.NO_MATCH)
        val again = run(moving(), 5000 to Event.TapShutter, 5100 to Event.CalibrationComputed(found), 6000 to Event.MoveAgain)
        for (givenUp in listOf(Event.Back, Event.AppClosed, Event.PermissionsChanged(camera = CameraAccess.BUSY))) {
            val s = run(again, 7000 to givenUp)
            assertNull(s.calibrating)
            assertEquals(found, s.calibrationResult)
            assertEquals(PageId.CALIBRATION, s.page?.id)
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
        val turned = OwnValues(transform = imu.transform.map { row -> row.take(3) + 0.0 }.dropLast(1) + listOf(imu.transform[3]))
        assertEquals("This phone reports no intrinsics", ownValuesDetail(turned))
        assertEquals(
            listOf("Intrinsics: not reported", "Distortion: not reported", "Camera axes along the IMU's: x = -y, y = -x, z = -z (0.3° off)", "Camera from IMU: not reported"),
            ownValues(turned),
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
    fun `an exact square size always shows a decimal`() {
        assertEquals("28.0", boardSquareText(Settings(boardSquareMm = 28.0, boardSquareFrom = BoardSquareFrom.SCREEN)))
        assertEquals("28", boardSquareText(Settings(boardSquareMm = 28.0)))
        assertEquals("34.8", boardSquareText(Settings(boardSquareMm = 34.8, boardSquareFrom = BoardSquareFrom.USER)))
    }
}
