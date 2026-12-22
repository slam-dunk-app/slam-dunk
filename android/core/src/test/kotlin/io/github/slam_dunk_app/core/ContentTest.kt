package io.github.slam_dunk_app.core

import io.github.slam_dunk_app.core.TestSupport.scenarios
import io.github.slam_dunk_app.core.TestSupport.state
import io.github.slam_dunk_app.core.TestSupport.zone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ported from design/src/core/content.test.ts. */
class ContentTest {
    @Test
    fun `status rows show healthy sensors with their measured numbers`() {
        assertEquals(
            listOf(
                listOf("Camera", "Healthy", "Ultra-wide · 720p · 60 fps"),
                listOf("IMU", "Healthy", "200 Hz · synced with camera"),
                listOf("GPS", "Healthy", "±4 m · once a second"),
                listOf("Magnetometer", "Healthy", "100 Hz · synced with camera"),
                listOf("Barometer", "Healthy", "25 Hz · synced with camera"),
                listOf("Storage", "≈ 14 min left", "23.0 GB free"),
            ),
            rows(state()).map { listOf(it.name, it.word, it.detail) },
        )
    }

    @Test
    fun `magnetometer and barometer rows only where the device has them`() {
        val ids = rows(state(Scenarios.StateSpec(profile = "no-barometer"))).map { it.id }
        assertTrue(Sensor.MAGNETOMETER in ids)
        assertTrue(Sensor.BAROMETER !in ids)
        val off = rows(state(Scenarios.StateSpec(magnetometer = false))).single { it.id == Sensor.MAGNETOMETER }
        assertEquals(RowState.OFF to "Off", off.state to off.word)
    }

    @Test
    fun `magnetometer and barometer aren't recorded off the camera's clock either`() {
        val s = measured { it.copy(imu = it.imu.copy(onCameraClock = false)) }
        assertEquals(
            Row(Sensor.BAROMETER, IconName.BAROMETER, "Barometer", RowState.INFO, "Can't sync", "Not recorded"),
            rows(s).single { it.id == Sensor.BAROMETER },
        )
    }

    @Test
    fun `sensors that are off are grey, even without permission`() {
        val s = state(Scenarios.StateSpec(gps = false, location = LocationAccess.DENIED))
        assertEquals(RowState.OFF, rows(s)[2].state)
        assertEquals("Off", rows(s)[2].word)
        assertEquals(emptyList(), issues(s))
    }

    @Test
    fun `rows are amber without permission, red for the camera`() {
        val r = rows(state(Scenarios.StateSpec(camera = CameraAccess.DENIED, motion = Access.DENIED)))
        assertEquals(RowState.ERROR, r[0].state)
        assertEquals(RowState.WARNING, r[1].state)
    }

    @Test
    fun `camera only when the IMU's clock can't be matched to the camera's`() {
        val s = state(Scenarios.StateSpec(imuOnCameraClock = false))
        // Nothing the user can do: a limitation, said in the row, not a warning.
        assertEquals(Row(Sensor.IMU, IconName.IMU, "IMU", RowState.INFO, "Can't sync", "Camera only"), rows(s)[1])
        assertEquals(emptyList(), issues(s))
        assertEquals(emptyList(), capabilities(s)[Sensor.IMU])
    }

    private fun measured(f: (Measurements) -> Measurements): AppState = state().let { it.copy(measurements = f(it.measurements)) }

    @Test
    fun `a lens that keeps its stabilisation is a limitation, not a warning`() {
        val s = measured { it.copy(camera = it.camera.copy(stabilisation = Measurements.Stabilisation.ON)) }
        assertEquals(RowState.HEALTHY, rows(s)[0].state)
        assertEquals("Healthy", rows(s)[0].word)
        assertEquals(emptyList(), issues(s))
        assertEquals(
            Capability("stabilisation", "Stabilisation off", Has.NO, "Always on"),
            capabilities(s).getValue(Sensor.CAMERA).single { it.id == "stabilisation" },
        )
    }

    @Test
    fun `a camera that keeps its distortion correction is a limitation, not a warning`() {
        val s = measured { it.copy(camera = it.camera.copy(distortionCorrection = Measurements.DistortionCorrection.ON)) }
        assertEquals(RowState.HEALTHY, rows(s)[0].state)
        assertEquals("Healthy", rows(s)[0].word)
        assertEquals(emptyList(), issues(s))
        assertEquals(
            Capability("distortion-correction", "Distortion correction off", Has.NO, "Always on"),
            capabilities(s).getValue(Sensor.CAMERA).single { it.id == "distortion-correction" },
        )
    }

    @Test
    fun `a camera that keeps its edge enhancement is a limitation, not a warning`() {
        val s = measured { it.copy(camera = it.camera.copy(edgeEnhancement = Measurements.EdgeEnhancement.ON)) }
        assertEquals(RowState.HEALTHY, rows(s)[0].state)
        assertEquals(emptyList(), issues(s))
        assertEquals(
            Capability("edge-enhancement", "Edge enhancement off", Has.NO, "Always on"),
            capabilities(s).getValue(Sensor.CAMERA).single { it.id == "edge-enhancement" },
        )
    }

    @Test
    fun `a camera whose white balance can't be locked is a limitation, not a warning`() {
        val s = measured { it.copy(camera = it.camera.copy(whiteBalance = Measurements.WhiteBalance.AUTOMATIC)) }
        assertEquals(RowState.HEALTHY, rows(s)[0].state)
        assertEquals(emptyList(), issues(s))
        assertEquals(
            Capability("white-balance", "White balance locked", Has.NO, "Automatic"),
            capabilities(s).getValue(Sensor.CAMERA).single { it.id == "white-balance" },
        )
    }

    @Test
    fun `camera only on a phone without motion sensors, without a warning`() {
        val s = measured { it.copy(imu = it.imu.copy(available = false)) }
        assertEquals(Row(Sensor.IMU, IconName.IMU, "IMU", RowState.INFO, "None", "Camera only"), rows(s)[1])
        assertEquals(emptyList(), issues(s))
    }

    private fun lines(s: AppState) = capabilities(s).mapValues { (_, v) -> v.map { listOf(it.name, it.has.name, it.value) } }

    @Test
    fun `capabilities are all there on a good phone, with no storage line in the app`() {
        assertEquals(
            mapOf(
                Sensor.CAMERA to listOf(
                    listOf("Manual exposure", "YES", "Exposure time and ISO"),
                    listOf("Focus locked", "YES", "At infinity"),
                    listOf("Stabilisation off", "YES", "Off"),
                    listOf("Distortion correction off", "YES", "Off"),
                    listOf("Edge enhancement off", "YES", "Off"),
                    listOf("White balance locked", "YES", "At start"),
                    listOf("Frame timing", "YES", "Start of exposure"),
                    listOf("Rolling-shutter readout", "YES", "12.4 ms"),
                ),
                Sensor.IMU to listOf(
                    listOf("Raw sensors", "YES", "Uncalibrated"),
                    listOf("Sample timing", "YES", "Per sample"),
                ),
                Sensor.GPS to emptyList(),
                Sensor.MAGNETOMETER to emptyList(),
                Sensor.BAROMETER to emptyList(),
                null to emptyList(),
            ),
            lines(state()),
        )
    }

    @Test
    fun `capabilities say what a device can't do, with a question mark where it can't tell`() {
        val s = state(Scenarios.StateSpec(profile = "firefox-android"))
        assertEquals(
            listOf(
                listOf("Manual exposure", "NO", "Auto-exposure only"),
                listOf("Focus locked", "UNKNOWN", "Can't be controlled"),
                listOf("Stabilisation off", "UNKNOWN", "May be on"),
                listOf("Distortion correction off", "UNKNOWN", "May be on"),
                listOf("Edge enhancement off", "UNKNOWN", "May be on"),
                listOf("White balance locked", "UNKNOWN", "May change"),
                listOf("Frame timing", "NO", "Arrival time"),
                listOf("Rolling-shutter readout", "NO", "Not reported"),
            ),
            lines(s)[Sensor.CAMERA],
        )
        assertEquals(
            listOf(listOf("Raw sensors", "NO", "Bias-corrected"), listOf("Sample timing", "NO", "Arrival time")),
            lines(s)[Sensor.IMU],
        )
        assertEquals("Bias-corrected, rounded", capabilities(state(Scenarios.StateSpec(profile = "chrome-android")))[Sensor.IMU]?.first()?.value)
    }

    @Test
    fun `capabilities say where a locked focus is when it isn't at infinity`() {
        val s = measured { it.copy(camera = it.camera.copy(focusM = 1.46)) }
        assertEquals(Capability("focus", "Focus locked", Has.YES, "At 1.5 m"), capabilities(s).getValue(Sensor.CAMERA)[1])
    }

    @Test
    fun `capabilities are only there for what is recorded`() {
        assertEquals(emptyList(), capabilities(state(Scenarios.StateSpec(camera = CameraAccess.DENIED)))[Sensor.CAMERA])
        assertEquals(emptyList(), capabilities(state(Scenarios.StateSpec(imu = false)))[Sensor.IMU])
        assertEquals(emptyList(), capabilities(state(Scenarios.StateSpec(motion = Access.DENIED)))[Sensor.IMU])
    }

    @Test
    fun `capabilities never make the status amber on their own`() {
        for (profile in listOf("chrome-android", "firefox-android", "laptop", "stabilised-lens", "distortion-corrected", "edge-enhanced", "white-balance-automatic")) {
            assertEquals(Overall.OK, overall(state(Scenarios.StateSpec(profile = profile))), profile)
        }
    }

    @Test
    fun `location turned off differs from no permission`() {
        val s = state(Scenarios.StateSpec(location = LocationAccess.OFF))
        assertEquals("Location off", rows(s)[2].word)
        assertEquals("Turn on", issues(s)[0].action)
    }

    @Test
    fun `GPS searches until the first fix`() {
        val s = measured { it.copy(gps = Measurements.Gps(null, 1)) }
        assertEquals(RowState.INFO, rows(s)[2].state)
        assertEquals("Searching", rows(s)[2].word)
        assertEquals(emptyList(), issues(s))
    }

    @Test
    fun `issues put the camera first and offer one fix each`() {
        val list = issues(state(Scenarios.StateSpec(camera = CameraAccess.BUSY, motion = Access.DENIED, location = LocationAccess.DENIED)))
        assertEquals(
            listOf(Triple(Sensor.CAMERA, Level.ERROR, "Retry"), Triple(Sensor.IMU, Level.WARNING, "Allow"), Triple(Sensor.GPS, Level.WARNING, "Allow")),
            list.map { Triple(it.id, it.level, it.action) },
        )
    }

    @Test
    fun `the feed message only appears when recording is impossible`() {
        assertNull(feedMessage(state()))
        assertEquals("Grant access", feedMessage(state(Scenarios.StateSpec(camera = CameraAccess.DENIED)))?.action)
        assertEquals("Retry", feedMessage(state(Scenarios.StateSpec(camera = CameraAccess.BUSY)))?.action)
    }

    @Test
    fun formatting() {
        assertEquals(listOf("00:00", "01:24", "60:00"), listOf(0.0, 84_900.0, 3_600_000.0).map(::formatTimer))
        assertEquals(listOf("1:42", "0:12", "1:02:03"), listOf(102_000L, 12_000L, 3_723_000L).map(::formatDuration))
        assertEquals(listOf("850 MB", "2.8 GB", "23.0 GB"), listOf(850_000_000L, 2_820_000_000L, 23_000_000_000L).map(::formatSize))
        assertEquals(listOf("14 min", "2 h 5 min", "2 h"), listOf(831.0, 7500.0, 7200.0).map(::formatMinutes))
    }

    @Test
    fun `recordings are dated relative to today, in local time`() {
        val now = scenarios.nowMs
        assertTrue(Regex("^Today, \\d\\d:\\d\\d$").matches(formatWhen(now - 28 * 60_000, now, zone)))
        assertTrue(formatWhen(now - 86_400_000, now, zone).startsWith("Yesterday, "))
        assertTrue(formatWhen(now - 3 * 86_400_000L, now, zone).startsWith("9 Nov, "))
        assertTrue(Regex("^\\d+ \\w{3} 2025, .*").matches(formatWhen(now - 400 * 86_400_000L, now, zone)))
    }

    @Test
    fun `the recordings are summed up`() {
        assertEquals("5 recordings · 13.1 GB", recordingsSummary(state().recordings))
        assertEquals("", recordingsSummary(emptyList()))
    }

    // Cameras

    private fun chosen(id: String, name: String) = CameraSetting.Chosen(id, name)

    @Test
    fun `a device without a camera says so in place of the feed`() {
        val s0 = state()
        val s = s0.copy(measurements = s0.measurements.copy(cameras = emptyList()))
        assertEquals(FeedMessage("No camera", "This device has none the app can use.", null), feedMessage(s))
        assertEquals(RowState.ERROR to "Missing", rows(s)[0].let { it.state to it.word })
    }

    @Test
    fun `the capability lines are the camera in use's`() {
        val main = state(Scenarios.StateSpec(cameraChoice = chosen("0", "Main")))
        assertEquals("At 1.5 m", capabilities(main).getValue(Sensor.CAMERA).first { it.id == "focus" }.value)
        val tele = state(Scenarios.StateSpec(cameraSet = "flagship", cameraChoice = chosen("0/5", "Telephoto 3×")))
        assertEquals("Always on", capabilities(tele).getValue(Sensor.CAMERA).first { it.id == "stabilisation" }.value)
    }

    @Test
    fun `a browser's cameras are named by facing`() {
        assertTrue(rows(state(Scenarios.StateSpec(profile = "chrome-android")))[0].detail.startsWith("Back camera · "))
    }

    @Test
    fun `the camera list shows every camera, back before front`() {
        assertEquals(
            listOf(
                listOf("Ultra-wide", "108° · up to 60 fps", true),
                listOf("Main", "72° · up to 60 fps", false),
                listOf("Front", "74° · up to 30 fps", false),
            ),
            cameraOptions(state()).map { listOf(it.name, it.detail, it.inUse) },
        )
        assertNull(cameraNote(state()))
        assertEquals(CameraChoiceView.List, cameraChoice(state()))
    }

    @Test
    fun `a flagship's cameras are named by kind and zoom, and a telephoto is narrow`() {
        val s = state(Scenarios.StateSpec(cameraSet = "flagship", cameraChoice = chosen("0/5", "Telephoto 3×")))
        assertEquals(
            listOf(
                "Ultra-wide: 112° · up to 60 fps",
                "Main: 72° · up to 60 fps",
                "Telephoto 3×: 27° · narrow view",
                "Telephoto 5×: 17° · narrow view",
                "Front ultra-wide: 96° · up to 30 fps",
                "Front main: 72° · up to 30 fps",
            ),
            cameraOptions(s).map { "${it.name}: ${it.detail}" },
        )
        assertEquals(Note("A narrow view gives tracking little to hold on to.", NoteLevel.INFO), cameraNote(s))
    }

    @Test
    fun `a chosen camera that isn't on this device stays in the list, and the note says what records`() {
        val s = state(Scenarios.StateSpec(cameraChoice = chosen("0/5", "Telephoto 3×")))
        val last = cameraOptions(s).last()
        assertEquals(CameraOption("0/5", "Telephoto 3×", "Not on this device", inUse = false, available = false, chosenButUnavailable = true), last)
        assertEquals("Telephoto 3×, Not on this device, chosen, not available", cameraLabel(last))
        assertEquals("The telephoto 3× isn't on this device. Recording with the ultra-wide.", cameraNote(s)?.text)
        assertEquals(listOf("camera", "Telephoto 3× not available", "Change"), issues(s).map { listOf(it.id?.name?.lowercase(), it.title, it.action) }.single())
    }

    @Test
    fun `the only camera is a row, and without access a note takes the list's place`() {
        assertEquals(CameraChoiceView.Only("Front camera · the only one"), cameraChoice(state(Scenarios.StateSpec(profile = "laptop"))))
        assertEquals(
            CameraChoiceView.NoAccess("The cameras show here once the app may use the camera."),
            cameraChoice(state(Scenarios.StateSpec(camera = CameraAccess.DENIED))),
        )
    }

    @Test
    fun `a time without manual exposure gets a note`() {
        assertNull(exposureNote(state()))
        assertEquals(
            Note("10 ms needs manual exposure, which this camera doesn't have. Using Locked instead.", NoteLevel.WARNING),
            exposureNote(state(Scenarios.StateSpec(profile = "laptop"))),
        )
    }

    @Test
    fun `a frame rate that needs an exposure time says so`() {
        val spec = Scenarios.StateSpec(
            frameRate = FrameRateSetting.Manual(15),
            frameRates = listOf(10, 15, 30),
            autoFrameRates = listOf(10, 30),
            exposure = ExposureChoice.Adaptive,
        )
        assertEquals(Note("15 fps needs an exposure time set. Recording at 10 fps.", NoteLevel.WARNING), frameRateNote(state(spec)))
    }

    @Test
    fun `the exposure times are named for the grid in use`() {
        val choices = ExposureChoice.ALL
        assertEquals(listOf("Adaptive", "Locked", "10 ms", "20 ms"), choices.map { exposureSegment(it, 50) })
        assertEquals(listOf("Adaptive", "Locked", "8.3 ms", "16.7 ms"), choices.map { exposureSegment(it, 60) })
        assertEquals("8.3 milliseconds", exposureLabel(ExposureChoice.Periods(1), 60, false))
        assertEquals(listOf("50 Hz", "60 Hz"), GRIDS.map(::gridSegment))
    }

    @Test
    fun `the line under the exposure control says what the choice does`() {
        assertEquals("Adjusts exposure automatically during recording.", exposureLine(ExposureChoice.Adaptive, 50))
        assertEquals("Selects a fixed exposure automatically at the start of a recording.", exposureLine(ExposureChoice.AtStart, 50))
        assertEquals("Fixed exposure time of 10 ms.", exposureLine(ExposureChoice.Periods(1), 50))
        assertEquals("Fixed exposure time of 16.7 ms.", exposureLine(ExposureChoice.Periods(2), 60))
    }

    @Test
    fun `the settings are named for what they set, with Automatic only for screen readers`() {
        assertEquals(
            listOf("Camera" to "Automatic camera", "Frame rate" to "Automatic frame rate", "Power grid" to "Automatic power grid"),
            listOf(Setting.AUTO_CAMERA, Setting.AUTO_FRAME_RATE, Setting.AUTO_GRID).map { Text.settings.getValue(it).let { t -> t.name to t.label } },
        )
        assertEquals(listOf("JPEG", "Lossless"), Text.COMPRESSION.map { it.text })
    }

    @Test
    fun `a manual 60 fps rules out two periods, with a note under the exposure`() {
        val spec = Scenarios.StateSpec(frameRate = FrameRateSetting.Manual(60))
        assertEquals(Note("20 ms needs 30 fps or less.", NoteLevel.INFO), exposureNote(state(spec)))
        assertEquals(Note("16.7 ms needs 30 fps or less.", NoteLevel.INFO), exposureNote(state(spec.copy(mainsHz = 60))))
        assertNull(frameRateNote(state(spec)))
    }

    @Test
    fun `two periods rule out 60 fps, with a note under the frame rate`() {
        val spec = Scenarios.StateSpec(frameRate = FrameRateSetting.Manual(30), exposure = ExposureChoice.Periods(2))
        assertEquals(Note("60 fps needs an exposure of 10 ms.", NoteLevel.INFO), frameRateNote(state(spec)))
        assertEquals(Note("60 fps needs an exposure of 8.3 ms.", NoteLevel.INFO), frameRateNote(state(spec.copy(mainsHz = 60))))
        assertNull(exposureNote(state(spec)))
    }

    @Test
    fun `a conflict from a backup keeps the rate chosen and says what it records at`() {
        val spec = Scenarios.StateSpec(frameRate = FrameRateSetting.Manual(60), exposure = ExposureChoice.Periods(2))
        assertEquals(Note("60 fps needs an exposure of 10 ms. Recording at 30 fps.", NoteLevel.WARNING), frameRateNote(state(spec)))
    }
}
