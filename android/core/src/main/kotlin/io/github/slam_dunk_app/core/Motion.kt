package io.github.slam_dunk_app.core

import io.github.slam_dunk_app.core.tokens.Bezier
import io.github.slam_dunk_app.core.tokens.Transition
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Damped springs with unit mass, solved exactly (design/src/core/spring.ts).
 *
 * Stepping the closed-form solution instead of integrating numerically makes the motion
 * independent of the frame rate: 60 Hz, 90 Hz and 120 Hz displays show the same curve.
 */
data class SpringParams(
    /** Stiffness k in 1/s². */
    val stiffness: Double,
    /** Damping ratio ζ: below 1 overshoots, 1 is critical, above 1 creeps. */
    val dampingRatio: Double,
)

class Spring(var value: Double) {
    var velocity = 0.0
    var target = value

    /** Advances by [dt] seconds towards the target. */
    fun step(p: SpringParams, dt: Double) {
        if (dt <= 0) return
        val w0 = sqrt(p.stiffness)
        val zeta = p.dampingRatio
        val y0 = value - target
        val v0 = velocity
        val y: Double
        val v: Double
        if (zeta < 1) {
            val wd = w0 * sqrt(1 - zeta * zeta)
            val decay = exp(-zeta * w0 * dt)
            val c = cos(wd * dt)
            val s = sin(wd * dt)
            val b = (v0 + zeta * w0 * y0) / wd
            y = decay * (y0 * c + b * s)
            v = decay * (v0 * c - (wd * y0 + zeta * w0 * b) * s)
        } else if (zeta == 1.0) {
            val decay = exp(-w0 * dt)
            val b = v0 + w0 * y0
            y = decay * (y0 + b * dt)
            v = decay * (v0 - w0 * b * dt)
        } else {
            val root = w0 * sqrt(zeta * zeta - 1)
            val r1 = -zeta * w0 + root
            val r2 = -zeta * w0 - root
            val a = (v0 - r2 * y0) / (r1 - r2)
            val b = y0 - a
            val e1 = exp(r1 * dt)
            val e2 = exp(r2 * dt)
            y = a * e1 + b * e2
            v = a * r1 * e1 + b * r2 * e2
        }
        value = target + y
        velocity = v
    }

    /** Jumps to the target (reduced motion). */
    fun snap() {
        value = target
        velocity = 0.0
    }

    fun settled(tolerance: Double = 0.01) = abs(value - target) < tolerance && abs(velocity) < tolerance * 10
}

/** The easing function of a cubic Bézier curve from (0,0) to (1,1) (design/src/core/easing.ts). */
fun cubicBezier(b: Bezier): (Double) -> Double {
    val cx = 3 * b.x1
    val bx = 3 * (b.x2 - b.x1) - cx
    val ax = 1 - cx - bx
    val cy = 3 * b.y1
    val by = 3 * (b.y2 - b.y1) - cy
    val ay = 1 - cy - by
    fun sampleX(u: Double) = ((ax * u + bx) * u + cx) * u
    fun sampleY(u: Double) = ((ay * u + by) * u + cy) * u
    fun slopeX(u: Double) = (3 * ax * u + 2 * bx) * u + cx
    fun solve(x: Double): Double {
        var u = x
        for (i in 0 until 8) {
            val error = sampleX(u) - x
            if (abs(error) < 1e-7) return u
            val slope = slopeX(u)
            if (abs(slope) < 1e-6) break
            u -= error / slope
        }
        var lo = 0.0
        var hi = 1.0
        u = x
        var i = 0
        while (i < 40 && hi - lo > 1e-7) {
            if (sampleX(u) < x) lo = u else hi = u
            u = (lo + hi) / 2
            i++
        }
        return u
    }
    return { t -> if (t <= 0) 0.0 else if (t >= 1) 1.0 else sampleY(solve(t)) }
}

/**
 * A number that moves to a new target over a transition. Retargeting mid-way starts the new
 * transition from the current value, as CSS transitions do. Times in ms.
 */
class Animated(value: Double) {
    private var from = value
    private var to = value
    private var start = 0.0
    private var transition: Transition? = null
    private var ease: (Double) -> Double = { it }

    val target: Double
        get() = to

    /** Starts moving to [target]. With no transition (or reduced motion) it jumps. */
    fun set(target: Double, now: Double, transition: Transition?) {
        if (target == to) return
        from = value(now)
        to = target
        start = now
        this.transition = transition
        ease = transition?.let { cubicBezier(it.easing) } ?: { it }
    }

    fun jump(target: Double) {
        from = target
        to = target
        transition = null
    }

    fun value(now: Double): Double {
        val t = transition ?: return to
        val elapsed = now - start - t.delayMs
        if (elapsed <= 0) return from
        if (t.durationMs <= 0 || elapsed >= t.durationMs) return to
        return from + (to - from) * ease(elapsed / t.durationMs)
    }

    fun done(now: Double): Boolean {
        val t = transition ?: return true
        return now - start >= t.delayMs + t.durationMs
    }
}

/** Moves [value] towards [target] exponentially with time constant [tau] (both in ms). */
fun approach(value: Double, target: Double, dt: Double, tau: Double): Double =
    if (tau <= 0) target else target + (value - target) * exp(-dt / tau)
