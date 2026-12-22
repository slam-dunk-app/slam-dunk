package io.github.slam_dunk_app.core

import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Ported from design/src/render/gl/kernel.test.ts. */
class KernelTest {
    private fun sum(k: Kernel) = k.weights.withIndex().sumOf { (i, w) -> if (i == 0) w.toDouble() else 2.0 * w }

    @Test
    fun `kernels are normalised`() {
        for (sigma in listOf(0.0, 1.0, 2.5, 4.0, 5.4)) assertEquals(1.0, sum(Kernel.gaussian(sigma)), 1e-6)
    }

    @Test
    fun `kernels keep the variance of the Gaussian`() {
        val k = Kernel.gaussian(4.0)
        var variance = 0.0
        for (i in 1 until k.taps) variance += 2 * k.weights[i] * k.offsets[i] * k.offsets[i]
        assertTrue(sqrt(variance) in 3.8..4.05)
    }

    @Test
    fun `kernels that don't fit the shader are refused`() {
        assertFailsWith<IllegalArgumentException> { Kernel.gaussian(12.0) }
        assertTrue(Kernel.gaussian(10.0).taps <= Kernel.MAX_TAPS)
    }
}
