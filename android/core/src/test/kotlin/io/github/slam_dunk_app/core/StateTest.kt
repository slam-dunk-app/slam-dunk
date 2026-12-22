package io.github.slam_dunk_app.core

import io.github.slam_dunk_app.core.TestSupport.context
import io.github.slam_dunk_app.core.TestSupport.run
import io.github.slam_dunk_app.core.TestSupport.state
import io.github.slam_dunk_app.core.tokens.Tokens
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The behaviour rules as scenarios: ported from design/src/core/state.test.ts. */
class StateTest {
    private val UNDO = Tokens.motion.recordings.undoWindow

    private val close = Tokens.motion.page.closeDuration

    private fun tap(p: PageId) = Event.TapDrop(p)

    private fun spec(
        page: PageId? = null,
        camera: CameraAccess = CameraAccess.GRANTED,
        motion: Access = Access.GRANTED,
        location: LocationAccess = LocationAccess.GRANTED,
        recordingFor: Double? = null,
    ) = Scenarios.StateSpec(page = page, camera = camera, motion = motion, location = location, recordingFor = recordingFor)

    // Pages

    @Test
    fun `pages open from their drop and close from the same drop`() {
        var s = run(state(), 0 to tap(PageId.RECORDINGS))
        assertEquals(PageId.RECORDINGS, s.page?.id)
        assertEquals(Page.Phase.OPEN, s.page?.phase)
        s = run(s, 1000 to tap(PageId.RECORDINGS))
        assertEquals(Page.Phase.CLOSING, s.page?.phase)
        s = run(s, 1000 + close to Event.Tick)
        assertNull(s.page)
    }

    @Test
    fun `pages close with the platform's back, which otherwise isn't ours`() {
        var s = state()
        assertFalse(s.handlesBack())
        s = run(s, 0 to tap(PageId.SETTINGS))
        assertTrue(s.handlesBack())
        s = run(s, 500 to Event.Back)
        assertFalse(s.pageOpen())
        assertFalse(s.handlesBack())
    }

    @Test
    fun `a page can be opened again while the previous one is still closing`() {
        val s = run(state(), 0 to tap(PageId.STATUS), 500 to tap(PageId.STATUS), 600 to tap(PageId.SETTINGS))
        assertEquals(PageId.SETTINGS, s.page?.id)
        assertEquals(Page.Phase.OPEN, s.page?.phase)
    }

    @Test
    fun `pages can't open while recording`() {
        val s = run(state(spec(recordingFor = 5.0)), 0 to tap(PageId.STATUS))
        assertNull(s.page)
    }

    @Test
    fun `opening a page dismisses the card`() {
        var s = run(state(), 0 to Event.PermissionsChanged(motion = Access.DENIED))
        assertNotNull(s.card)
        s = run(s, 100 to tap(PageId.STATUS))
        assertNull(s.card)
    }

    // Recording

    @Test
    fun `recording starts and stops with the record button and keeps the recording`() {
        val s = run(state(), 0 to Event.TapShutter, 42_000 to Event.TapShutter)
        assertNull(s.recording)
        assertEquals(42_000, s.recordings[0].durationMs)
        assertEquals(6, s.recordings.size)
        assertNull(s.card)
    }

    @Test
    fun `recording is impossible without the camera`() {
        for (camera in listOf(CameraAccess.DENIED, CameraAccess.BUSY)) {
            val s = run(state(spec(camera = camera)), 0 to Event.TapShutter)
            assertNull(s.recording)
            assertEquals(Overall.ERROR, overall(s))
        }
    }

    @Test
    fun `recording stops cleanly when storage runs out, and says so until dismissed`() {
        var s = run(state(), 0 to Event.TapShutter, 42_000 to Event.StorageFull)
        assertNull(s.recording)
        assertEquals(42_000, s.recordings[0].durationMs)
        assertEquals(Level.ERROR, s.card?.level)
        assertEquals(true, s.card?.sticky)
        assertEquals("Recording stopped: storage full. 42 s saved.", s.card?.text)
        s = run(s, 600_000 to Event.Tick)
        assertNotNull(s.card)
        s = run(s, 600_001 to Event.DismissCard)
        assertNull(s.card)
    }

    @Test
    fun `recording stops cleanly when the user leaves the app`() {
        val s = run(state(), 0 to Event.TapShutter, 7_000 to Event.AppClosed)
        assertNull(s.recording)
        assertEquals(6, s.recordings.size)
        assertEquals("Recording stopped: app closed. 7 s saved.", s.card?.text)
        assertEquals(true, s.card?.sticky)
    }

    @Test
    fun `recording stops cleanly when writing fails`() {
        val s = run(state(), 0 to Event.TapShutter, 3_000 to Event.WriteFailed)
        assertNull(s.recording)
        assertEquals("Recording stopped: can't write to storage. 3 s saved.", s.card?.text)
    }

    @Test
    fun `a recording whose exposure can't be fixed stops and is discarded`() {
        val before = state()
        val s = run(before, 0 to Event.TapShutter, 3_000 to Event.ExposureNotFixed)
        assertNull(s.recording)
        assertEquals(before.recordings, s.recordings)
        assertEquals(before.measurements.freeBytes, s.measurements.freeBytes)
        assertEquals(Level.ERROR, s.card?.level)
        assertEquals("Recording stopped: couldn't fix the exposure. Nothing saved. Try Adaptive exposure.", s.card?.text)
    }

    @Test
    fun `leaving the app when not recording changes nothing`() {
        val before = state()
        assertEquals(before, run(before, 0 to Event.AppClosed))
    }

    @Test
    fun `recording stops cleanly when the camera is lost`() {
        val s = run(state(), 0 to Event.TapShutter, 10_000 to Event.PermissionsChanged(camera = CameraAccess.BUSY))
        assertNull(s.recording)
        assertEquals("Recording stopped: camera lost. 10 s saved.", s.card?.text)
    }

    @Test
    fun `recording uses up storage, and deleting gives it back`() {
        val before = state()
        val s = run(before, 0 to Event.TapShutter, 60_000 to Event.TapShutter)
        val used = before.measurements.freeBytes - s.measurements.freeBytes
        assertEquals(s.recordings[0].sizeBytes, used)
        val id = s.recordings[0].id
        val deleted = run(s, 61_000 to Event.DeleteRecording(id), 61_000 + UNDO to Event.Tick)
        assertEquals(before.measurements.freeBytes, deleted.measurements.freeBytes)
    }

    // Storage

    /** A state with room for [seconds] of recording. */
    private fun room(seconds: Double): AppState {
        val s = state()
        return s.copy(measurements = s.measurements.copy(freeBytes = (seconds * s.measurements.dataRate).roundToLong()))
    }

    @Test
    fun `storage goes down while recording and stops the recording when full`() {
        val start = room(10.0)
        var s = run(start, 0 to Event.TapShutter, 5_000 to Event.Tick)
        assertTrue(abs(s.measurements.freeBytes - start.measurements.freeBytes / 2.0) < 100)
        s = run(s, 12_000 to Event.Tick)
        assertNull(s.recording)
        assertTrue(abs(s.recordings[0].durationMs - 10_000) <= 5)
        assertTrue(s.recordings[0].sizeBytes <= start.measurements.freeBytes)
        assertTrue(s.measurements.freeBytes >= 0)
        assertEquals("Recording stopped: storage full. 10 s saved.", s.card?.text)
    }

    @Test
    fun `can't record when not even a second fits`() {
        val s = run(room(0.5), 0 to Event.TapShutter)
        assertNull(s.recording)
        assertEquals(Overall.ERROR, overall(s))
    }

    @Test
    fun `warns once when less than two minutes are left`() {
        var s = run(room(150.0), 0 to Event.TapShutter)
        assertNull(s.card)
        s = run(s, 31_000 to Event.Tick)
        assertEquals(Level.WARNING, s.card?.level)
        assertEquals("2 min of storage left", s.card?.text)
        assertEquals(Overall.WARNING, overall(s))
    }

    @Test
    fun `never gives back more than a recording used`() {
        val before = room(60.0)
        var s = run(before, 0 to Event.TapShutter, 20_000 to Event.StorageFull)
        assertEquals(0, s.measurements.freeBytes)
        val r = s.recordings[0]
        s = run(s, 21_000 to Event.DeleteRecording(r.id), 21_000 + UNDO to Event.Tick)
        assertEquals(r.sizeBytes, s.measurements.freeBytes)
        assertTrue(s.measurements.freeBytes <= before.measurements.freeBytes)
    }

    // Problems

    @Test
    fun `problems announce themselves once with a card that fades`() {
        var s = run(state(), 0 to Event.PermissionsChanged(motion = Access.DENIED))
        assertEquals(Level.WARNING, s.card?.level)
        assertEquals(false, s.card?.sticky)
        assertEquals(Overall.WARNING, overall(s))
        s = run(s, Tokens.motion.card.autoDismiss to Event.Tick)
        assertNull(s.card)
        assertEquals(Overall.WARNING, overall(s))
    }

    @Test
    fun `problems show no card while a page is open`() {
        val s = run(state(spec(page = PageId.SETTINGS)), 0 to Event.PermissionsChanged(location = LocationAccess.DENIED))
        assertNull(s.card)
    }

    @Test
    fun `problems go away when the sensor is turned off, and come back when it's turned on`() {
        var s = state(spec(motion = Access.DENIED))
        assertEquals(Overall.WARNING, overall(s))
        s = run(s, 0 to Event.ToggleSetting(Setting.IMU))
        assertEquals(Overall.OK, overall(s))
        s = run(s, 0 to Event.ToggleSetting(Setting.IMU))
        assertEquals(Overall.WARNING, overall(s))
    }

    @Test
    fun `problems are solved by their fix`() {
        val s = run(
            state(spec(camera = CameraAccess.DENIED, location = LocationAccess.DENIED)),
            0 to Event.RequestAccess(Sensor.CAMERA),
            0 to Event.RequestAccess(Sensor.GPS),
        )
        assertEquals(Overall.OK, overall(s))
    }

    // Recordings page

    @Test
    fun `selects one recording at a time and deselects on a second tap`() {
        val s = state(spec(page = PageId.RECORDINGS))
        val (a, b) = s.recordings
        val ctx = context(0.0)
        val one = update(s, Event.SelectRecording(a.id), ctx)
        assertEquals(a.id, one.page?.selected)
        val other = update(one, Event.SelectRecording(b.id), ctx)
        assertEquals(b.id, other.page?.selected)
        assertNull(update(other, Event.SelectRecording(b.id), ctx).page?.selected)
    }

    @Test
    fun `hides a deleted recording at once and forgets it after the undo window`() {
        var s = state(spec(page = PageId.RECORDINGS))
        val a = s.recordings[0]
        val free = s.measurements.freeBytes
        s = run(s, 0 to Event.SelectRecording(a.id), 100 to Event.DeleteRecording(a.id))
        assertTrue(s.recordings.none { it.id == a.id })
        assertEquals(a.id, s.deleted?.recording?.id)
        assertNull(s.page?.selected)
        assertEquals(free, s.measurements.freeBytes)
        val later = run(s, 100 + UNDO - 1 to Event.Tick)
        assertNotNull(later.deleted)
        val gone = run(later, 100 + UNDO to Event.Tick)
        assertNull(gone.deleted)
        assertEquals(free + a.sizeBytes, gone.measurements.freeBytes)
        assertEquals(a.id, forgotten(later, gone))
    }

    @Test
    fun `puts an undone recording back where it was`() {
        val before = state(spec(page = PageId.RECORDINGS))
        val middle = before.recordings[1]
        val deleted = run(before, 0 to Event.DeleteRecording(middle.id))
        val s = run(deleted, 1000 to Event.UndoDelete)
        assertEquals(before.recordings, s.recordings)
        assertNull(s.deleted)
        assertNull(forgotten(deleted, s))
    }

    @Test
    fun `forgets the previous deletion when another recording is deleted`() {
        val start = state(spec(page = PageId.RECORDINGS))
        val (a, b) = start.recordings
        val one = run(start, 0 to Event.DeleteRecording(a.id))
        val two = run(one, 1000 to Event.DeleteRecording(b.id))
        assertEquals(b.id, two.deleted?.recording?.id)
        assertEquals(a.id, forgotten(one, two))
        assertTrue(run(two, 2000 to Event.UndoDelete).recordings.any { it.id == b.id })
    }

    @Test
    fun `forgets a deletion when the page closes`() {
        val start = state(spec(page = PageId.RECORDINGS))
        val a = start.recordings[0]
        val one = run(start, 0 to Event.DeleteRecording(a.id))
        val closed = run(one, 1000 to Event.Back)
        assertNull(closed.deleted)
        assertEquals(a.id, forgotten(one, closed))
        assertEquals(closed, run(closed, 1100 to Event.UndoDelete))
    }

    @Test
    fun `keeps a deleted recording hidden when the disk still lists it`() {
        val start = state(spec(page = PageId.RECORDINGS))
        val a = start.recordings[0]
        val one = run(start, 0 to Event.DeleteRecording(a.id))
        val listed = run(one, 10 to Event.RecordingsChanged(start.recordings))
        assertTrue(listed.recordings.none { it.id == a.id })
    }

    // Storage full

    @Test
    fun `storage full is announced with an error card that stays`() {
        val s = run(state(), 0 to Event.StorageFull)
        assertEquals(Level.ERROR, s.card?.level)
        assertEquals(true, s.card?.sticky)
        assertEquals("Storage full – free up space to record", s.card?.text)
        assertNotNull(run(s, 600_000 to Event.Tick).card)
    }

    @Test
    fun `storage full replaces a low-storage warning`() {
        val s0 = state()
        val low = s0.copy(measurements = s0.measurements.copy(freeBytes = (60 * s0.measurements.dataRate).roundToLong()))
        val s = run(low, 0 to Event.StorageFull)
        assertEquals(Level.ERROR, s.card?.level)
        assertEquals(true, s.card?.sticky)
    }

    // Android: what the platform reports

    @Test
    fun `the app's measurements replace the fixtures, and saved recordings replace their placeholders`() {
        var s = run(state(), 0 to Event.TapShutter, 5_000 to Event.TapShutter)
        val placeholder = s.recordings[0]
        val saved = placeholder.copy(durationMs = 4_960, sizeBytes = 123)
        s = run(s, 6_000 to Event.RecordingsChanged(listOf(saved) + s.recordings.drop(1)))
        assertEquals(saved, s.recordings[0])
        assertEquals(6, s.recordings.size)
        val m = s.measurements.copy(freeBytes = 42)
        assertEquals(42, run(s, 7_000 to Event.Measured(m)).measurements.freeBytes)
    }

    @Test
    fun `a newly measured problem is announced`() {
        val s = state()
        val m = s.measurements.copy(freeBytes = (60 * s.measurements.dataRate).toLong())
        val after = run(s, 0 to Event.Measured(m))
        assertEquals("1 min of storage left", after.card?.text)
    }

    // Exposure

    private fun pickExposure(c: ExposureChoice) = Event.PickExposure(c)
    private val one = ExposureChoice.Periods(1)
    private val two = ExposureChoice.Periods(2)

    @Test
    fun `exposure is one flicker period by default and takes taps on the choices`() {
        var s = state()
        assertEquals(one, s.settings.exposure)
        assertEquals(10.0, s.heldExposure())
        s = run(s, 0 to pickExposure(two))
        assertEquals(two, s.settings.exposure)
        assertEquals(20.0, s.heldExposure())
        s = run(s, 0 to pickExposure(ExposureChoice.AtStart))
        assertEquals(ExposureChoice.AtStart, s.settings.exposure)
        assertNull(s.heldExposure())
    }

    @Test
    fun `exposure takes Adaptive like any other choice`() {
        val s = run(state(), 0 to pickExposure(ExposureChoice.Adaptive))
        assertEquals(ExposureChoice.Adaptive, s.settings.exposure)
        assertNull(s.heldExposure())
    }

    @Test
    fun `compression is JPEG by default and takes taps`() {
        var s = state()
        assertFalse(s.settings.losslessImages)
        s = run(s, 0 to Event.PickCompression(true))
        assertTrue(s.settings.losslessImages)
        s = run(s, 0 to Event.PickCompression(false))
        assertFalse(s.settings.losslessImages)
    }

    @Test
    fun `exposure takes no times without manual exposure`() {
        val spec = Scenarios.StateSpec(profile = "laptop", exposure = ExposureChoice.AtStart)
        val s = run(state(spec), 0 to pickExposure(one))
        assertEquals(ExposureChoice.AtStart, s.settings.exposure)
    }

    @Test
    fun `the phone's frame rates apply while the phone exposes`() {
        var s = state(Scenarios.StateSpec(frameRates = listOf(10, 15, 30, 60), autoFrameRates = listOf(10, 15, 30)))
        assertEquals(60, s.frameRate())
        s = run(s, 0 to pickExposure(ExposureChoice.Adaptive))
        assertEquals(30, s.frameRate())
        s = run(s, 0 to pickExposure(ExposureChoice.AtStart))
        assertEquals(30, s.frameRate())
        s = run(s, 0 to pickExposure(one))
        assertEquals(60, s.frameRate())
    }

    // Power grid

    private val toggleAutoGrid = Event.ToggleSetting(Setting.AUTO_GRID)

    @Test
    fun `the grid is automatic by default, the one guessed, and taps don't change it`() {
        var s = run(state(Scenarios.StateSpec(mainsHz = 60)), 0 to Event.PickGrid(50))
        assertEquals(GridSetting.Auto, s.settings.grid)
        assertEquals(60, s.grid())
        assertEquals(1000.0 / 120, s.heldExposure()!!, 1e-12)
        s = run(s, 100 to Event.MainsChanged(50))
        assertEquals(50, s.grid())
    }

    @Test
    fun `a recording keeps the grid it started with`() {
        var s = run(state(Scenarios.StateSpec(mainsHz = 50)), 0 to Event.TapShutter)
        assertNotNull(s.recording)
        s = run(s, 100 to Event.MainsChanged(60))
        assertEquals(50, s.grid())
        s = run(s, 5000 to Event.TapShutter)
        assertNull(s.recording)
        s = run(s, 5100 to Event.MainsChanged(60))
        assertEquals(60, s.grid())
    }

    @Test
    fun `turning the automatic grid off keeps the grid in use, and taps count then`() {
        var s = run(state(Scenarios.StateSpec(mainsHz = 60)), 0 to toggleAutoGrid)
        assertEquals(GridSetting.Set(60), s.settings.grid)
        s = run(s, 100 to Event.PickGrid(50), 200 to Event.MainsChanged(60))
        assertEquals(50, s.grid())
        s = run(s, 300 to toggleAutoGrid)
        assertEquals(60, s.grid())
    }

    @Test
    fun `the grid changes the exposure time, not the choice`() {
        val spec = Scenarios.StateSpec(grid = GridSetting.Set(50), exposure = two)
        val s = run(state(spec), 0 to Event.PickGrid(60))
        assertEquals(two, s.settings.exposure)
        assertEquals(1000.0 / 60, s.heldExposure()!!, 1e-12)
    }

    // Frame rate and exposure time

    private fun both(rate: FrameRateSetting, choice: ExposureChoice, mainsHz: Int? = null) =
        Scenarios.StateSpec(frameRate = rate, exposure = choice, mainsHz = mainsHz)

    @Test
    fun `automatic picks the fastest rate the time fits`() {
        assertEquals(60, state().frameRate())
        assertEquals(30, state(both(FrameRateSetting.Auto, two)).frameRate())
        assertEquals(30, state(both(FrameRateSetting.Auto, two, mainsHz = 60)).frameRate())
        // With automatic, any time can be picked; the rate follows.
        val s = run(state(), 0 to pickExposure(two))
        assertEquals(two, s.settings.exposure)
        assertEquals(30, s.frameRate())
    }

    @Test
    fun `at a manual 60 fps two periods can't be picked`() {
        val s = run(state(rates(FrameRateSetting.Manual(60))), 0 to pickExposure(two))
        assertEquals(one, s.settings.exposure)
        assertFalse(s.exposureFits(two))
        assertTrue(s.exposureFits(one))
    }

    @Test
    fun `at two periods a manual 60 fps can't be picked`() {
        val s = run(state(both(FrameRateSetting.Manual(30), two)), 0 to Event.PickFrameRate(60))
        assertEquals(FrameRateSetting.Manual(30), s.settings.frameRate)
        assertEquals(listOf(10, 15, 30), s.possibleRates())
    }

    @Test
    fun `the time comes first where both are set and conflict, the rate chosen is kept`() {
        val s = state(both(FrameRateSetting.Manual(60), two))
        assertEquals(FrameRateSetting.Manual(60), s.settings.frameRate)
        assertEquals(30, s.frameRate())
        assertEquals(20.0, s.heldExposure())
        assertEquals(Overall.WARNING, overall(s))
    }

    @Test
    fun `the time puts no limit on the rate while the phone exposes`() {
        assertEquals(60, state(both(FrameRateSetting.Manual(60), ExposureChoice.Adaptive)).frameRate())
    }

    // Frame rate

    private val toggleAuto = Event.ToggleSetting(Setting.AUTO_FRAME_RATE)

    private fun rates(
        frameRate: FrameRateSetting = FrameRateSetting.Auto,
        frameRates: List<Int>? = null,
        page: PageId? = null,
    ) = Scenarios.StateSpec(frameRate = frameRate, frameRates = frameRates, page = page)

    @Test
    fun `frame rate is automatic by default and ignores taps on the rates`() {
        val s = run(state(), 0 to Event.PickFrameRate(15))
        assertEquals(FrameRateSetting.Auto, s.settings.frameRate)
        assertEquals(60, s.frameRate())
    }

    @Test
    fun `turning automatic off keeps the rate in use`() {
        val s = run(state(rates(frameRates = listOf(10, 15, 30))), 0 to toggleAuto)
        assertEquals(FrameRateSetting.Manual(30), s.settings.frameRate)
    }

    @Test
    fun `a rate the camera can do is taken, and only such a rate`() {
        var s = run(state(rates(FrameRateSetting.Manual(30), listOf(10, 15, 30))), 0 to Event.PickFrameRate(15))
        assertEquals(15, s.frameRate())
        s = run(s, 100 to Event.PickFrameRate(60))
        assertEquals(FrameRateSetting.Manual(15), s.settings.frameRate)
    }

    @Test
    fun `a manual choice the camera can no longer do is kept, and used again when it can`() {
        var s = run(state(rates(FrameRateSetting.Manual(60))), 0 to Event.FrameRatesChanged(listOf(10, 15, 30)))
        assertEquals(FrameRateSetting.Manual(60), s.settings.frameRate)
        assertEquals(30, s.frameRate())
        s = run(s, 100 to Event.FrameRatesChanged(FRAME_RATES))
        assertEquals(60, s.frameRate())
    }

    @Test
    fun `automatic again takes the fastest`() {
        var s = run(state(rates(FrameRateSetting.Manual(15))), 0 to toggleAuto)
        assertEquals(FrameRateSetting.Auto, s.settings.frameRate)
        assertEquals(60, s.frameRate())
        s = run(s, 100 to Event.MainsChanged(60))
        assertEquals(60, s.frameRate())
    }

    @Test
    fun `the data written per second scales with the rate`() {
        val s0 = state(rates(FrameRateSetting.Manual(30)))
        val s = run(s0, 0 to Event.PickFrameRate(15))
        assertEquals(15, s.measurements.camera.fps)
        assertEquals(s0.measurements.dataRate / 2, s.measurements.dataRate, 1.0)
    }

    @Test
    fun `a camera that can do none of the rates can't record`() {
        // A webcam: its one camera is the only one to fall back on.
        val s = run(state(Scenarios.StateSpec(cameraSet = "webcam")), 0 to Event.FrameRatesChanged(emptyList()), 100 to Event.TapShutter)
        assertNull(s.recording)
        assertEquals(Overall.ERROR, overall(s))
    }

    @Test
    fun `a recording keeps the rate it started with, a change takes effect when it stops`() {
        val s0 = state(rates(FrameRateSetting.Manual(30)))
        var s = run(s0, 0 to Event.TapShutter, 10_000 to Event.FrameRatesChanged(listOf(10, 15)))
        assertEquals(30, s.measurements.camera.fps)
        assertEquals(s0.measurements.dataRate, s.measurements.dataRate)
        s = run(s, 20_000 to Event.TapShutter)
        assertEquals((20 * s0.measurements.dataRate).roundToLong(), s.recordings.first().sizeBytes)
        assertEquals(15, s.measurements.camera.fps)
    }

    @Test
    fun `an unavailable manual choice warns once, outside the settings page`() {
        val s = run(state(rates(FrameRateSetting.Manual(60))), 0 to Event.FrameRatesChanged(listOf(10, 15, 30)))
        assertEquals(Overall.WARNING, overall(s))
        assertEquals("60 fps not available – recording at 30 fps", s.card?.text)
    }

    @Test
    fun `an unavailable manual choice made on the settings page warns without a card`() {
        var s = run(
            state(rates(FrameRateSetting.Manual(60), page = PageId.SETTINGS)),
            0 to Event.FrameRatesChanged(listOf(10, 15, 30)),
            100 to tap(PageId.SETTINGS),
        )
        s = run(s, 100 + close to Event.Tick)
        assertNull(s.page)
        assertEquals(Overall.WARNING, overall(s))
        assertNull(s.card)
    }

    @Test
    fun `the warning goes once automatic is on`() {
        val s = run(state(rates(FrameRateSetting.Manual(60), listOf(10, 15, 30))), 0 to toggleAuto)
        assertEquals(Overall.OK, overall(s))
    }

    @Test
    fun `the warning on the status page leads straight to settings`() {
        var s = run(
            state(rates(FrameRateSetting.Manual(60), listOf(10, 15, 30), PageId.STATUS)),
            0 to Event.OpenPage(PageId.SETTINGS),
        )
        assertEquals(PageId.SETTINGS, s.page?.id)
        assertEquals(Page.Phase.OPEN, s.page?.phase)
        // No stack: closing it leads to the main screen.
        s = run(s, 500 to Event.Back, 500 + close to Event.Tick)
        assertNull(s.page)
    }

    // Camera

    private val toggleAutoCamera = Event.ToggleSetting(Setting.AUTO_CAMERA)

    @Test
    fun `the camera is automatic by default, picks the widest back camera and ignores taps`() {
        val s = run(state(), 0 to Event.PickCamera("0"))
        assertEquals(CameraSetting.Auto, s.settings.camera)
        assertEquals("0/3", s.camera()?.id)
    }

    @Test
    fun `turning automatic camera off keeps the camera in use, with its name`() {
        val s = run(state(), 0 to toggleAutoCamera)
        assertEquals(CameraSetting.Chosen("0/3", "Ultra-wide"), s.settings.camera)
    }

    @Test
    fun `a camera that can record is taken, and only such a camera`() {
        var s = run(state(), 0 to toggleAutoCamera, 100 to Event.PickCamera("1"))
        assertEquals(Facing.FRONT, s.camera()?.facing)
        s = run(s, 200 to Event.FrameRatesChanged(emptyList()))
        s = run(s, 300 to Event.PickCamera("1"))
        assertEquals("0/3", s.camera()?.id)
    }

    @Test
    fun `a new camera brings its frame rate along`() {
        val s = run(state(), 0 to toggleAutoCamera, 100 to Event.PickCamera("1"))
        // The front camera does 10, 15 and 30: automatic takes the fastest.
        assertEquals(30, s.frameRate())
        assertEquals(30, s.measurements.camera.fps)
    }

    @Test
    fun `automatic falls back to the next camera when its own can't record`() {
        val s = run(state(), 0 to Event.FrameRatesChanged(emptyList()))
        assertEquals("0", s.camera()?.id)
        assertEquals(Overall.OK, overall(s))
    }

    @Test
    fun `a choice that isn't on the phone is kept, records with automatic's, and warns once`() {
        var s = state(Scenarios.StateSpec(cameraChoice = CameraSetting.Chosen("0/5", "Telephoto 3×")))
        assertEquals("0/3", s.camera()?.id)
        assertEquals(Overall.WARNING, overall(s))
        s = run(s, 0 to Event.CamerasChanged(TestSupport.scenarios.cameraSet("flagship")))
        assertEquals("0/5", s.camera()?.id)
        s = run(s, 100 to Event.CamerasChanged(TestSupport.scenarios.measurements.cameras))
        assertEquals(CameraSetting.Chosen("0/5", "Telephoto 3×"), s.settings.camera)
        assertEquals("Telephoto 3× not available – recording with the ultra-wide", s.card?.text)
    }

    @Test
    fun `a device without a camera can't record`() {
        val s = run(state(), 0 to Event.CamerasChanged(emptyList()), 100 to Event.TapShutter)
        assertNull(s.recording)
        assertEquals(Overall.ERROR, overall(s))
    }

    @Test
    fun `a recording keeps the camera it started with, whatever happens to the cameras meanwhile`() {
        var s = run(state(), 0 to Event.TapShutter, 1000 to Event.FrameRatesChanged(emptyList()))
        // The ultra-wide failed its check mid-recording: the recording goes on with it.
        assertEquals("0/3", s.camera()?.id)
        s = run(s, 2000 to Event.TapShutter)
        assertEquals("0", s.camera()?.id)
    }

    @Test
    fun `a restored choice isn't taken for another phone's camera with the same id`() {
        val s = state(Scenarios.StateSpec(cameraSet = "single", cameraChoice = CameraSetting.Chosen("0", "Telephoto 3×")))
        assertEquals("0", s.camera()?.id)
        assertEquals(Overall.WARNING, overall(s))
    }

    // Laptops (behaviour.md, "Laptops")

    private val reoffer = Tokens.motion.pairing.reofferAfter
    private val charge = LaptopCode("hub1", "charge")
    private val seen = Event.CodeSeen(charge)

    @Test
    fun `a pairing code in the feed offers to pair, without turning the status dot`() {
        val s = run(state(), 0 to seen)
        assertEquals(Card.Kind.PAIR, s.card?.kind)
        assertEquals("Pair with charge?", s.card?.text)
        assertEquals(charge, s.card?.laptop)
        assertEquals(Overall.OK, overall(s))
    }

    @Test
    fun `a pairing code isn't offered while recording or with a page open`() {
        assertNull(run(state(Scenarios.StateSpec(recordingFor = 5.0)), 0 to seen).card)
        assertNull(run(state(Scenarios.StateSpec(page = PageId.SETTINGS)), 0 to seen).card)
    }

    @Test
    fun `the card stays while its code is in view, and goes once it isn't`() {
        val auto = Tokens.motion.card.autoDismiss
        var s = run(state(), *Array(12) { (it * 500) to seen })
        assertTrue(5500 > auto)
        assertEquals(Card.Kind.PAIR, s.card?.kind)
        s = run(s, (5500 + auto) to Event.Tick)
        assertNull(s.card)
    }

    @Test
    fun `a code that stays in view is offered once, again after it was gone a while`() {
        var s = run(state(), 0 to seen, 100 to Event.DismissCard)
        s = run(s, 300 to seen, 600 to seen)
        assertNull(s.card)
        s = run(s, 600 + reoffer to seen)
        assertEquals(Card.Kind.PAIR, s.card?.kind)
    }

    private val opened = Event.CodeOpened(charge)

    @Test
    fun `a pairing link offers the code at once, over a page, and longer than a code in view`() {
        val auto = Tokens.motion.card.autoDismiss
        val within = Tokens.motion.pairing.openedOfferFor
        var s = run(state(Scenarios.StateSpec(page = PageId.SETTINGS)), 0 to opened)
        assertNull(s.page)
        assertEquals(Card.Kind.PAIR, s.card?.kind)
        assertEquals("Pair with charge?", s.card?.text)
        assertEquals(charge, s.card?.laptop)
        assertTrue(within > auto)
        s = run(s, (auto + 100) to Event.Tick)
        assertEquals(Card.Kind.PAIR, s.card?.kind)
        s = run(s, within to Event.Tick)
        assertNull(s.card)
    }

    @Test
    fun `a pairing link keeps a deleted recording's undo window`() {
        var s = state(spec(page = PageId.RECORDINGS))
        val id = s.recordings[0].id
        s = run(s, 0 to Event.DeleteRecording(id), 200 to opened)
        assertNull(s.page)
        assertEquals(id, s.deleted?.recording?.id)
        assertNull(run(s, UNDO to Event.Tick).deleted)
    }

    @Test
    fun `a pairing link isn't offered while recording`() {
        assertNull(run(state(Scenarios.StateSpec(recordingFor = 5.0)), 0 to opened).card)
    }

    @Test
    fun `a pairing link says so when only the settings can allow network access`() {
        val s = run(state(Scenarios.StateSpec(localNetwork = NetworkAccess.BLOCKED)), 0 to opened)
        assertEquals(Card.Kind.LOCAL_NETWORK, s.card?.kind)
        assertEquals(charge, s.card?.laptop)
        assertTrue(s.card?.opened == true)
    }

    @Test
    fun `a pairing link of a connected laptop says it's paired`() {
        var s = run(state(), 0 to seen, 500 to Event.Pair, reaches(600))
        s = run(s, 60_000 to opened)
        assertEquals(Card.Kind.PAIRED, s.card?.kind)
        assertEquals("Paired with charge", s.card?.text)
    }

    private fun reaches(at: Number) = at to Event.LaptopsChanged(listOf(Laptop("hub1", "charge", connected = true, lastSeen = 1)))

    @Test
    fun `Pair waits for the laptop, paired once it reaches the phone`() {
        var s = run(state(), 0 to seen, 500 to Event.Pair)
        assertEquals(listOf(Laptop("hub1", "charge")), s.laptops)
        assertEquals(Card.Kind.WAITING, s.card?.kind)
        assertEquals("Waiting for charge…", s.card?.text)
        // The code still in view isn't offered again, and the card doesn't go by itself.
        s = run(s, 1000 to seen, (500 + Tokens.motion.card.autoDismiss + 100) to seen)
        assertEquals(Card.Kind.WAITING, s.card?.kind)
        s = run(s, reaches(6000))
        assertEquals(Card.Kind.PAIRED, s.card?.kind)
        assertEquals("Paired with charge", s.card?.text)
        assertEquals(Overall.OK, overall(s))
    }

    @Test
    fun `a laptop that doesn't reach the phone - connect it to the hotspot, paired when it does`() {
        val within = Tokens.motion.pairing.confirmWithin
        var s = run(state(), 0 to seen, 500 to Event.Pair, (500 + within) to Event.Tick)
        assertEquals(Card.Kind.HOTSPOT, s.card?.kind)
        assertEquals("Connect charge to this phone's hotspot", s.card?.text)
        assertTrue(s.card?.sticky == true)
        s = run(s, (600 + 3 * within) to Event.Tick)
        assertEquals(Card.Kind.HOTSPOT, s.card?.kind)
        s = run(s, reaches(700 + 3 * within))
        assertEquals(Card.Kind.PAIRED, s.card?.kind)
    }

    @Test
    fun `a connected laptop's code isn't offered again`() {
        var s = run(state(), 0 to seen, 500 to Event.Pair, reaches(600))
        s = run(s, 600 + 2 * reoffer to Event.DismissCard, 700 + 3 * reoffer to seen)
        assertNull(s.card)
    }

    @Test
    fun `a paired laptop that isn't connected can be paired again`() {
        val s = run(
            state(Scenarios.StateSpec(laptops = listOf(Scenarios.LaptopSpec("charge")))),
            0 to Event.CodeSeen(LaptopCode("laptop0", "charge")),
            500 to Event.Pair,
        )
        assertEquals(1, s.laptops.size)
        // A new key: not seen with it yet.
        assertNull(s.laptops[0].lastSeen)
        assertEquals(Card.Kind.WAITING, s.card?.kind)
    }

    private val allowed = Event.PermissionsChanged(localNetwork = NetworkAccess.GRANTED)
    private val blocked = Event.PermissionsChanged(localNetwork = NetworkAccess.BLOCKED)

    @Test
    fun `without network access, Pair keeps no key - the card asks for access`() {
        // The system's dialog was refused: Pair goes on to the card.
        val s = run(state(Scenarios.StateSpec(localNetwork = NetworkAccess.DENIED)), 0 to seen, 500 to Event.Pair)
        assertEquals(emptyList<Laptop>(), s.laptops)
        assertEquals(Card.Kind.LOCAL_NETWORK, s.card?.kind)
        assertEquals(charge, s.card?.laptop)
        assertEquals(charge, s.pendingPair?.laptop)
        assertEquals("Network access off – needed to pair with charge", s.card?.text)
        assertEquals(Overall.OK, overall(s))
    }

    @Test
    fun `access allowed after Pair - pairing goes on at once`() {
        var s = run(state(Scenarios.StateSpec(localNetwork = NetworkAccess.DENIED)), 0 to seen, 500 to Event.Pair)
        s = run(s, 800 to allowed)
        assertEquals(1, s.laptops.size)
        assertEquals(Card.Kind.WAITING, s.card?.kind)
        assertEquals(charge, s.card?.laptop)
    }

    @Test
    fun `where only the app's settings can allow access, the code's card says so at once`() {
        val dismiss = Tokens.motion.card.autoDismiss
        var s = run(state(Scenarios.StateSpec(localNetwork = NetworkAccess.BLOCKED)), 0 to seen)
        assertEquals(Card.Kind.LOCAL_NETWORK, s.card?.kind)
        assertEquals(charge, s.card?.laptop)
        assertNull(s.pendingPair)
        // It stays while the code is in view, like the card offering it.
        s = run(s, (dismiss + 500) to seen)
        assertEquals(Card.Kind.LOCAL_NETWORK, s.card?.kind)
        // Open settings, allowed there, back in the app: paired without another tap.
        s = run(s, (dismiss + 600) to Event.AllowLocalNetwork, (dismiss + 700) to allowed)
        assertEquals(Card.Kind.WAITING, s.card?.kind)
        assertEquals(1, s.laptops.size)
    }

    @Test
    fun `back from the settings without access - the card still asks`() {
        var s = run(state(Scenarios.StateSpec(localNetwork = NetworkAccess.BLOCKED)), 0 to seen, 500 to Event.AllowLocalNetwork)
        s = run(s, 800 to blocked)
        assertEquals(Card.Kind.LOCAL_NETWORK, s.card?.kind)
        assertEquals(charge, s.pendingPair?.laptop)
        assertEquals(emptyList<Laptop>(), s.laptops)
    }

    @Test
    fun `access allowed elsewhere while the code is offered - the card offers Pair again`() {
        var s = run(state(Scenarios.StateSpec(localNetwork = NetworkAccess.BLOCKED)), 0 to seen)
        s = run(s, 500 to allowed)
        assertEquals(Card.Kind.PAIR, s.card?.kind)
        assertEquals(emptyList<Laptop>(), s.laptops)
    }

    @Test
    fun `access lost for good while Pair is offered - the card asks for it instead`() {
        var s = run(state(), 0 to seen)
        s = run(s, 500 to blocked)
        assertEquals(Card.Kind.LOCAL_NETWORK, s.card?.kind)
        assertNull(s.pendingPair)
    }

    @Test
    fun `access allowed after the card has gone still pairs, for a while`() {
        val within = Tokens.motion.pairing.allowWithin
        val gone = 500 + Tokens.motion.card.autoDismiss + 100
        // A slow answer: the card went meanwhile.
        var s = run(state(Scenarios.StateSpec(localNetwork = NetworkAccess.DENIED)), 0 to seen, 500 to Event.Pair, gone to Event.Tick)
        assertNull(s.card)
        s = run(s, within to allowed)
        assertEquals(Card.Kind.WAITING, s.card?.kind)
        assertEquals(charge, s.card?.laptop)
        // Much later, it doesn't any more.
        s = run(
            state(Scenarios.StateSpec(localNetwork = NetworkAccess.DENIED)),
            0 to seen, 500 to Event.Pair, (500 + within) to Event.Tick, (600 + within) to allowed,
        )
        assertNull(s.card)
        assertEquals(emptyList<Laptop>(), s.laptops)
    }

    @Test
    fun `back from the settings after too long - nothing is paired, even before time is counted`() {
        // The app counts no time while away: the answer arrives before any tick.
        var s = run(state(Scenarios.StateSpec(localNetwork = NetworkAccess.BLOCKED)), 0 to seen, 500 to Event.AllowLocalNetwork)
        s = update(s, allowed, context(600 + Tokens.motion.pairing.allowWithin))
        assertNull(s.pendingPair)
        assertEquals(emptyList<Laptop>(), s.laptops)
        assertTrue(s.card?.kind != Card.Kind.WAITING)
    }

    @Test
    fun `another laptop's code offered - what was asked for before doesn't pair`() {
        val gone = 500 + Tokens.motion.card.autoDismiss + 100
        var s = run(
            state(Scenarios.StateSpec(localNetwork = NetworkAccess.DENIED)),
            0 to seen, 500 to Event.Pair, gone to Event.Tick, (gone + 100) to Event.CodeSeen(LaptopCode("hub2", "other")),
        )
        assertNull(s.pendingPair)
        s = run(s, (gone + 200) to allowed)
        assertEquals(Card.Kind.PAIR, s.card?.kind)
        assertEquals("hub2", s.card?.laptop?.id)
        assertEquals(emptyList<Laptop>(), s.laptops)
    }

    @Test
    fun `a recording a laptop fetched is marked, and removing the laptop removes the mark`() {
        var s = state(Scenarios.StateSpec(laptops = listOf(Scenarios.LaptopSpec("charge"))))
        val id = s.recordings[0].id
        s = run(s, 0 to Event.SendingChanged(Sending(id, "laptop0", 0.5)))
        assertEquals(0.5, s.sending?.fraction)
        s = run(s, 100 to Event.RecordingFetched(id, "laptop0"))
        assertEquals(listOf("laptop0"), s.recordings[0].onLaptops)
        assertNull(s.sending)
        s = run(s, 200 to Event.RemoveLaptop("laptop0"))
        assertEquals(emptyList(), s.laptops)
        assertEquals(emptyList(), s.recordings[0].onLaptops)
    }

    @Test
    fun `recording pauses sending, and nothing is sent while it runs`() {
        var s = state(
            Scenarios.StateSpec(
                laptops = listOf(Scenarios.LaptopSpec("charge")),
                sending = Scenarios.SendingSpec(0, 0, 0.3),
            ),
        )
        s = run(s, 0 to Event.TapShutter)
        assertNull(s.sending)
        val id = s.recordings[0].id
        s = run(s, 100 to Event.SendingChanged(Sending(id, "laptop0", 0.4)))
        assertNull(s.sending)
    }
}
