package io.github.slam_dunk_app.core

import io.github.slam_dunk_app.core.tokens.Tokens
import kotlin.math.abs

/** 0 = sharp feed, 1 = fully frosted; [dim] how much the feed is darkened, 0–1. */
data class Backdrop(val blur: Double, val dim: Double)

/**
 * Everything on screen that moves continuously: the drops on their springs and the backdrop that
 * frosts behind an open page (design/src/core/stage.ts). Advanced once per frame.
 */
class Stage(initial: Map<DropId, Box>, backdrop: Backdrop = Backdrop(0.0, 0.0)) {
    private class Springs(b: Box) {
        val x = Spring(b.x)
        val y = Spring(b.y)
        val w = Spring(b.w)
        val h = Spring(b.h)
        val all = listOf(x, y, w, h)
    }

    private val drops = DROPS.associateWith { Springs(initial.getValue(it)) }
    private var blur = backdrop.blur
    private var dim = backdrop.dim

    private val spring = SpringParams(Tokens.motion.spring.drop.stiffness, Tokens.motion.spring.drop.dampingRatio)

    /** Advances by [dtMs] towards the targets; with [reducedMotion] everything jumps. */
    fun step(dtMs: Double, targets: Map<DropId, Box>, backdrop: Backdrop, reducedMotion: Boolean) {
        for (id in DROPS) {
            val d = drops.getValue(id)
            val t = targets.getValue(id)
            d.x.target = t.x
            d.y.target = t.y
            d.w.target = t.w
            d.h.target = t.h
            for (s in d.all) if (reducedMotion) s.snap() else s.step(spring, dtMs / 1000)
        }
        val tau = if (reducedMotion) 0.0 else Tokens.motion.backdrop.timeConstant
        blur = approach(blur, backdrop.blur, dtMs, tau)
        dim = approach(dim, backdrop.dim, dtMs, tau)
    }

    fun drop(id: DropId): Box {
        val d = drops.getValue(id)
        return Box(d.x.value, d.y.value, d.w.value, d.h.value)
    }

    val backdrop: Backdrop
        get() = Backdrop(blur, dim)

    /** True when nothing moves any more, so the renderer may stop drawing frames. */
    fun settled(backdrop: Backdrop): Boolean =
        drops.values.all { d -> d.all.all { it.settled() } } && abs(blur - backdrop.blur) < 1e-3 && abs(dim - backdrop.dim) < 1e-3
}

/** The backdrop's target: frosted and dimmed while a page is open. */
fun backdropTarget(s: AppState): Backdrop =
    if (s.pageOpen()) Backdrop(1.0, Tokens.backdrop.dim) else Backdrop(0.0, 0.0)

private fun clamp01(v: Double) = v.coerceIn(0.0, 1.0)

/**
 * Opacity of a drop's icon. Fully visible above `visible` of the drop's resting size, gone below
 * `hidden`, so icons vanish as their drop melts away and appear as it drips back.
 */
fun iconOpacity(box: Box, restingSize: Double): Double {
    val visible = Tokens.opacity.dropIconVisible
    val hidden = Tokens.opacity.dropIconHidden
    return clamp01((box.w / restingSize - hidden) / (visible - hidden))
}

/** The red disc or stop square, relative to the drop's left and top edges. */
data class Disc(val x: Double, val y: Double, val size: Double, val radius: Double)

data class ShutterLook(
    /** 0 = round record button, 1 = recording pill. */
    val progress: Double,
    val disc: Disc,
    val timerOpacity: Double,
)

/**
 * The record button's inside follows its width: the red disc shrinks into a rounded stop square
 * that slides to the right end of the pill, and the timer fades in on the left.
 */
fun shutterLook(box: Box): ShutterLook {
    val disc = Tokens.size.shutterDisc
    val shutter = Tokens.size.drop.shutter
    val k = clamp01((box.w - shutter) / (Tokens.size.recordingPill.width - shutter))
    val idle = disc.idle
    val size = idle + (disc.stop - idle) * k
    return ShutterLook(
        k,
        Disc(
            x = box.w / 2 + k * (box.w / 2 - disc.stopInset),
            y = box.h / 2,
            size = size,
            radius = idle / 2 + (disc.stopRadius - idle / 2) * k,
        ),
        clamp01(2 * k - 1),
    )
}
