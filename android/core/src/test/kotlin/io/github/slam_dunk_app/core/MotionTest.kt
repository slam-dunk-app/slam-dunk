package io.github.slam_dunk_app.core

import io.github.slam_dunk_app.core.tokens.Bezier
import io.github.slam_dunk_app.core.tokens.Transition
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Ported from design/src/core/spring.test.ts and easing.test.ts. */
class MotionTest {
    private fun run(p: SpringParams, steps: Int, dt: Double): Spring {
        val s = Spring(0.0).apply { target = 1.0 }
        repeat(steps) { s.step(p, dt) }
        return s
    }

    @Test
    fun `springs are independent of the frame rate`() {
        for (zeta in listOf(0.678, 1.0, 1.4)) {
            val p = SpringParams(240.0, zeta)
            val at30 = run(p, 9, 1.0 / 30)
            val at120 = run(p, 36, 1.0 / 120)
            assertEquals(at30.value, at120.value, 1e-10)
            assertEquals(at30.velocity, at120.velocity, 1e-9)
        }
    }

    @Test
    fun `an underdamped spring overshoots and settles on the target`() {
        val p = SpringParams(240.0, 0.678)
        val s = Spring(0.0).apply { target = 1.0 }
        var peak = 0.0
        repeat(120) {
            s.step(p, 1.0 / 60)
            peak = maxOf(peak, s.value)
        }
        assertEquals(exp(-0.678 * PI / sqrt(1 - 0.678 * 0.678)), peak - 1, 1e-3)
        assertTrue(s.settled())
    }

    @Test
    fun `a critically damped spring never overshoots`() {
        val s = Spring(0.0).apply { target = 1.0 }
        repeat(240) {
            s.step(SpringParams(240.0, 1.0), 1.0 / 60)
            assertTrue(s.value <= 1 + 1e-12)
        }
    }

    @Test
    fun `a spring follows a target that moves mid-flight without a jump`() {
        val p = SpringParams(240.0, 0.678)
        val s = Spring(0.0).apply { target = 1.0 }
        s.step(p, 0.05)
        val before = s.value
        s.target = -1.0
        s.step(p, 1e-4)
        assertTrue(abs(s.value - before) < 1e-3)
    }

    @Test
    fun `cubic Bezier easing matches CSS ease`() {
        val ease = cubicBezier(Bezier(0.25, 0.1, 0.25, 1.0))
        assertEquals(0.0, ease(0.0))
        assertEquals(1.0, ease(1.0))
        assertEquals(0.40851, ease(0.25), 1e-4)
        val linear = cubicBezier(Bezier(0.0, 0.0, 1.0, 1.0))
        assertEquals(0.3, linear(0.3), 1e-6)
    }

    @Test
    fun `animated values retarget from where they are`() {
        val a = Animated(0.0)
        val t = Transition(100.0, 0.0, Bezier(0.0, 0.0, 1.0, 1.0))
        a.set(1.0, 0.0, t)
        assertEquals(0.5, a.value(50.0), 1e-6)
        a.set(0.0, 50.0, t)
        assertEquals(0.25, a.value(100.0), 1e-6)
        assertTrue(a.done(150.0))
        a.set(1.0, 200.0, null)
        assertEquals(1.0, a.value(200.0))
    }
}
