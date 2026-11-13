package ch.vamr.core

import ch.vamr.core.TestSupport.scenarios
import ch.vamr.core.TestSupport.state
import ch.vamr.core.TestSupport.zone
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
                listOf("Camera", "Healthy", "Ultra-wide · 720p · 30 fps · focus locked"),
                listOf("IMU", "Healthy", "200 Hz · synced with camera"),
                listOf("GPS", "Healthy", "±4 m · once a second"),
                listOf("Storage", "≈ 14 min left", "23.0 GB free"),
            ),
            rows(state()).map { listOf(it.name, it.word, it.detail) },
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
        assertEquals(Row(Sensor.IMU, IconName.IMU, "IMU", RowState.WARNING, "Can't sync", "Camera only"), rows(s)[1])
        val issue = issues(s)[0]
        assertEquals(Sensor.IMU, issue.id)
        assertEquals("Recording camera only.", issue.detail)
        assertNull(issue.action)
    }

    private fun measured(f: (Measurements) -> Measurements): AppState = state().let { it.copy(measurements = f(it.measurements)) }

    @Test
    fun `a lens that keeps its stabilisation is a warning`() {
        val s = measured { it.copy(camera = it.camera.copy(stabilisationOff = false)) }
        assertEquals(RowState.WARNING, rows(s)[0].state)
        assertEquals("Stabilised", rows(s)[0].word)
        assertEquals(Sensor.CAMERA, issues(s)[0].id)
    }

    @Test
    fun `camera only on a phone without motion sensors`() {
        val s = measured { it.copy(imu = Measurements.Imu(false, 0, false)) }
        assertEquals("Missing", rows(s)[1].word)
        assertEquals(listOf("No motion sensors"), issues(s).map { it.title })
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
        assertEquals("5 recordings · 12.9 GB", recordingsSummary(state().recordings))
        assertEquals("", recordingsSummary(emptyList()))
    }
}
