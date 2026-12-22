package io.github.slam_dunk_app.core

import kotlin.math.ceil
import kotlin.math.exp

/** Gaussian blur kernels for blur.frag.glsl (port of design/src/render/gl/kernel.ts). */
class Kernel(val offsets: FloatArray, val weights: FloatArray, val taps: Int) {
    companion object {
        const val MAX_TAPS = 16

        /** A Gaussian with standard deviation [sigma] texels, cut at 3σ, two texels per tap. */
        fun gaussian(sigma: Double): Kernel {
            val radius = ceil(3 * sigma).toInt()
            require(ceil(radius / 2.0).toInt() + 1 <= MAX_TAPS) { "blur of σ = $sigma texels needs too many taps" }
            val discrete = DoubleArray(radius + 1) { i -> if (sigma > 0) exp(-(i * i) / (2 * sigma * sigma)) else if (i == 0) 1.0 else 0.0 }
            val total = discrete.withIndex().sumOf { (i, w) -> if (i == 0) w else 2 * w }
            val w = discrete.map { it / total }
            val offsets = mutableListOf(0.0)
            val weights = mutableListOf(w.getOrElse(0) { 1.0 })
            var i = 1
            while (i <= radius) {
                val a = w.getOrElse(i) { 0.0 }
                val b = w.getOrElse(i + 1) { 0.0 }
                offsets += if (a + b > 0) (i * a + (i + 1) * b) / (a + b) else i.toDouble()
                weights += a + b
                i += 2
            }
            return Kernel(
                FloatArray(MAX_TAPS) { offsets.getOrElse(it) { 0.0 }.toFloat() },
                FloatArray(MAX_TAPS) { weights.getOrElse(it) { 0.0 }.toFloat() },
                offsets.size,
            )
        }
    }
}
