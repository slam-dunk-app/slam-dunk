package io.github.slam_dunk_app.core

import io.github.slam_dunk_app.core.tokens.Tokens

/**
 * Where each drop wants to be (design/src/core/layout.ts). The springs in [Stage] carry the drops
 * there. Positions follow from the screen size, the safe area and the tokens alone, so the same
 * rules hold on every phone. All lengths in dp.
 */
data class Insets(val top: Double, val right: Double, val bottom: Double, val left: Double)

data class Viewport(val width: Double, val height: Double, val safe: Insets)

/** A drop: centre, width and height. */
data class Box(val x: Double, val y: Double, val w: Double, val h: Double)

val DROPS = listOf(DropId.STATUS, DropId.RECORDINGS, DropId.SHUTTER, DropId.SETTINGS)

private fun round(x: Double, y: Double, d: Double) = Box(x, y, d, d)

/** The drops at rest, with no page open and no recording. */
fun restingLayout(v: Viewport): Map<DropId, Box> {
    val drop = Tokens.size.drop
    val edge = Tokens.space.edge
    val left = v.safe.left
    val right = v.width - v.safe.right
    val top = v.safe.top + edge.top
    val bottomY = v.height - v.safe.bottom - edge.bottom - drop.shutter / 2
    return mapOf(
        DropId.STATUS to round(left + edge.side + drop.status / 2, top + drop.status / 2, drop.status),
        DropId.RECORDINGS to round(left + edge.bottomSide + drop.side / 2, bottomY, drop.side),
        DropId.SHUTTER to round((left + right) / 2, bottomY, drop.shutter),
        DropId.SETTINGS to round(right - edge.bottomSide - drop.side / 2, bottomY, drop.side),
    )
}

/** Where the drop that opened a page goes to become its close button: top right. */
fun closePosition(v: Viewport): Box {
    val drop = Tokens.size.drop
    val edge = Tokens.space.edge
    return round(v.width - v.safe.right - edge.side - drop.close / 2, v.safe.top + edge.top + drop.status / 2, drop.close)
}

/** Where that drop goes on a submenu to become its back button: top left, over the status drop's place. */
fun backPosition(v: Viewport): Box = closePosition(v).copy(x = restingLayout(v).getValue(DropId.STATUS).x)

fun PageId.drop(): DropId = when (this) {
    PageId.STATUS -> DropId.STATUS
    PageId.RECORDINGS -> DropId.RECORDINGS
    PageId.SETTINGS, PageId.CALIBRATION, PageId.NEW_CALIBRATION -> DropId.SETTINGS
}

fun layout(s: AppState, v: Viewport): Map<DropId, Box> {
    val rest = restingLayout(v)
    val drop = Tokens.size.drop
    fun hide(b: Box) = b.copy(w = drop.hidden, h = drop.hidden)
    val page = s.page
    if (s.recording != null || s.calibrating != null) {
        // The record button stretches into a pill and swallows the other drops.
        val shutter = rest.getValue(DropId.SHUTTER)
        fun merged(b: Box) = b.copy(x = shutter.x, w = drop.merged, h = drop.merged)
        return mapOf(
            DropId.STATUS to hide(rest.getValue(DropId.STATUS)),
            DropId.RECORDINGS to merged(rest.getValue(DropId.RECORDINGS)),
            DropId.SHUTTER to shutter.copy(w = Tokens.size.recordingPill.width, h = Tokens.size.recordingPill.height),
            DropId.SETTINGS to merged(rest.getValue(DropId.SETTINGS)),
        )
    }
    if (page != null && s.pageOpen()) {
        // Every drop melts away except the one that opened the page, which becomes its close
        // button, or on a submenu its back button.
        val origin = page.id.drop()
        val top = if (page.id.parent != null) backPosition(v) else closePosition(v)
        return DROPS.associateWith { id -> if (id == origin) top else hide(rest.getValue(id)) }
    }
    return rest
}
