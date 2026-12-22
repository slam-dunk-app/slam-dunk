package io.github.slam_dunk_app.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Ported from design/src/core/cameras.test.ts. */
class CamerasTest {
    private fun cam(id: String, facing: Facing, fovDeg: Double, main: Boolean = false, rates: Boolean = true) =
        DeviceCamera(id, facing, fovDeg, main, if (rates) listOf(10, 15, 30) else emptyList())

    private val phone = listOf(cam("1", Facing.FRONT, 74.0, true), cam("0", Facing.BACK, 72.0, true), cam("0/3", Facing.BACK, 108.0))

    @Test
    fun `cameras are named by kind, relative to the main camera of their side`() {
        assertEquals(mapOf("1" to "Front", "0" to "Main", "0/3" to "Ultra-wide"), cameraNames(phone))
    }

    @Test
    fun `two of a kind are told apart by zoom, and numbered where even that is the same`() {
        val all = listOf(cam("0", Facing.BACK, 72.0, true), cam("a", Facing.BACK, 27.2), cam("b", Facing.BACK, 16.5))
        assertEquals(listOf("Main", "Telephoto 3×", "Telephoto 5×"), cameraNames(all).values.toList())
        val twins = listOf(cam("0", Facing.BACK, 72.0, true), cam("a", Facing.BACK, 27.0), cam("b", Facing.BACK, 27.0))
        assertEquals(listOf("Main", "Telephoto 3× 1", "Telephoto 3× 2"), cameraNames(twins).values.toList())
    }

    @Test
    fun `the only front camera is Front, several are named by kind`() {
        val two = listOf(cam("1", Facing.FRONT, 72.0, true), cam("2", Facing.FRONT, 96.0))
        assertEquals(listOf("Front main", "Front ultra-wide"), cameraNames(two).values.toList())
    }

    @Test
    fun `without the platform's mark, the main camera is the one with the most normal view`() {
        val all = listOf(cam("x", Facing.BACK, 110.0), cam("y", Facing.BACK, 75.0), cam("z", Facing.BACK, 25.0))
        assertEquals(listOf(Kind.ULTRA_WIDE, Kind.MAIN, Kind.TELEPHOTO), all.map { kind(it, all) })
    }

    @Test
    fun `a camera without a field of view is named by its facing`() {
        val web = listOf(DeviceCamera("b", Facing.BACK, null, false, FRAME_RATES), DeviceCamera("f", Facing.FRONT, null, false, FRAME_RATES))
        assertEquals(listOf("Back camera", "Front camera"), cameraNames(web).values.toList())
    }

    @Test
    fun `names read well in a sentence`() {
        assertEquals(
            listOf("the ultra-wide", "the main camera", "the front camera", "the front main camera", "the telephoto 3×"),
            listOf("Ultra-wide", "Main", "Front", "Front main", "Telephoto 3×").map(::phrase),
        )
    }

    @Test
    fun `zoom is formatted as camera apps do`() {
        assertEquals(listOf("0.6×", "1×", "2.5×", "3×"), listOf(0.55, 1.0, 2.5, 3.04).map(::formatZoom))
    }

    @Test
    fun `back cameras are listed before front ones, wide to narrow`() {
        assertEquals(listOf("0/3", "0", "1"), orderCameras(phone).map { it.id })
    }

    @Test
    fun `automatic picks the widest back camera that can record, else the front, else the widest`() {
        assertEquals("0/3", autoCamera(phone)?.id)
        val noUltraWide = phone.map { if (it.id == "0/3") it.copy(frameRates = emptyList()) else it }
        assertEquals("0", autoCamera(noUltraWide)?.id)
        assertEquals("u", autoCamera(listOf(cam("u", Facing.FRONT, 64.0, true)))?.id)
        assertEquals("0", autoCamera(listOf(cam("0", Facing.BACK, 70.0, true, rates = false)))?.id)
        assertNull(autoCamera(emptyList()))
    }

    @Test
    fun `a manual choice is used only where it can record, and says when it can't`() {
        val main = CameraSetting.Chosen("0", "Main")
        assertEquals("0", cameraInUse(main, phone)?.id)
        assertNull(unavailableCamera(main, phone))
        val gone = CameraSetting.Chosen("9", "Telephoto")
        assertEquals("0/3", cameraInUse(gone, phone)?.id)
        assertEquals(gone, unavailableCamera(gone, phone))
        val broken = phone.map { if (it.id == "0") it.copy(frameRates = emptyList()) else it }
        assertEquals(main, unavailableCamera(main, broken))
        assertNull(unavailableCamera(CameraSetting.Auto, emptyList()))
    }
}
