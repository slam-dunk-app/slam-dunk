package io.github.slam_dunk_app.core

import io.github.slam_dunk_app.core.TestSupport.state
import io.github.slam_dunk_app.core.tokens.Tokens
import kotlin.test.Test
import kotlin.test.assertEquals

/** Ported from design/src/core/layout.test.ts. */
class LayoutTest {
    private val phone = Viewport(390.0, 844.0, Insets(47.0, 0.0, 34.0, 0.0))
    private val edge = Tokens.space.edge

    @Test
    fun `drops stay inside the safe area with the edge spacing`() {
        val rest = restingLayout(phone)
        val status = rest.getValue(DropId.STATUS)
        val shutter = rest.getValue(DropId.SHUTTER)
        val settings = rest.getValue(DropId.SETTINGS)
        assertEquals(47 + edge.top, status.y - status.h / 2)
        assertEquals(edge.side, status.x - status.w / 2)
        assertEquals(844 - 34 - edge.bottom, shutter.y + shutter.h / 2)
        assertEquals(195.0, shutter.x)
        assertEquals(shutter.y, rest.getValue(DropId.RECORDINGS).y)
        assertEquals(edge.bottomSide, 390 - (settings.x + settings.w / 2))
    }

    @Test
    fun `the close button mirrors the status drop`() {
        val status = restingLayout(phone).getValue(DropId.STATUS)
        val close = closePosition(phone)
        assertEquals(status.y, close.y)
        assertEquals(status.x, 390 - close.x)
    }

    @Test
    fun `the drop that opened a page becomes the close button, the rest hide`() {
        for (page in PageId.entries.filter { it.parent == null }) {
            val boxes = layout(state(Scenarios.StateSpec(page = page)), phone)
            assertEquals(closePosition(phone), boxes[page.drop()])
            for ((id, box) in boxes) if (id != page.drop()) assertEquals(Tokens.size.drop.hidden, box.w)
        }
    }

    @Test
    fun `on a submenu it goes to the top left, as the back button`() {
        val status = restingLayout(phone).getValue(DropId.STATUS)
        for (page in PageId.entries.filter { it.parent != null }) {
            val box = layout(state(Scenarios.StateSpec(page = page)), phone).getValue(DropId.SETTINGS)
            assertEquals(backPosition(phone), box)
            assertEquals(status.x to status.y, box.x to box.y)
        }
    }

    @Test
    fun `side drops merge into the recording pill`() {
        val boxes = layout(state(Scenarios.StateSpec(recordingFor = 3.0)), phone)
        val shutter = boxes.getValue(DropId.SHUTTER)
        assertEquals(Tokens.size.recordingPill.width, shutter.w)
        assertEquals(Tokens.size.recordingPill.height, shutter.h)
        assertEquals(shutter.x, boxes.getValue(DropId.RECORDINGS).x)
        assertEquals(shutter.x, boxes.getValue(DropId.SETTINGS).x)
        assertEquals(Tokens.size.drop.hidden, boxes.getValue(DropId.STATUS).w)
    }

    @Test
    fun `layout follows the safe area on the sides too`() {
        val wide = phone.copy(safe = Insets(0.0, 44.0, 21.0, 44.0))
        val rest = restingLayout(wide)
        val status = rest.getValue(DropId.STATUS)
        assertEquals(44 + edge.side, status.x - status.w / 2)
        assertEquals(195.0, rest.getValue(DropId.SHUTTER).x)
    }
}
