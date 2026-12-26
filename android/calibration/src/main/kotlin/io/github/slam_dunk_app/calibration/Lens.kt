package io.github.slam_dunk_app.calibration

import io.github.slam_dunk_app.dataset.RecordingInfo.Distortion
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The camera's projection, pinhole plus distortion, as OpenCV and Kalibr define the two models
 * (radtan: OpenCV's k1, k2, p1, p2[, k3]; equidistant: OpenCV's fisheye k1..k4). Pure Kotlin, so
 * that the spline calibration runs and is tested without OpenCV's native library.
 */
internal class Lens(intrinsics: List<Double>, distortion: Distortion?) {
    private val fx = intrinsics[0]
    private val fy = intrinsics[1]
    private val cx = intrinsics[2]
    private val cy = intrinsics[3]
    private val equidistant = distortion?.model == Distortion.Model.EQUIDISTANT
    private val k = DoubleArray(5).also { k -> distortion?.values?.forEachIndexed { i, v -> k[i] = v } }

    /** Pixel of the point [x] in the camera's frame into [out]; false behind the camera. */
    fun project(x: Double, y: Double, z: Double, out: DoubleArray): Boolean {
        if (z <= 1e-9) return false
        val (dx, dy) = distort(x / z, y / z)
        out[0] = fx * dx + cx
        out[1] = fy * dy + cy
        return true
    }

    /** Normalised image coordinates (focal length 1, no distortion) of pixel [u], [v]. */
    fun undistort(u: Double, v: Double): DoubleArray {
        val xd = (u - cx) / fx
        val yd = (v - cy) / fy
        if (equidistant) {
            val rd = sqrt(xd * xd + yd * yd)
            if (rd < 1e-12) return doubleArrayOf(xd, yd)
            var theta = rd
            repeat(20) {
                val t2 = theta * theta
                val f = theta * (1 + t2 * (k[0] + t2 * (k[1] + t2 * (k[2] + t2 * k[3])))) - rd
                val df = 1 + t2 * (3 * k[0] + t2 * (5 * k[1] + t2 * (7 * k[2] + t2 * 9 * k[3])))
                theta -= f / df
            }
            val s = tan(theta) / rd
            return doubleArrayOf(xd * s, yd * s)
        }
        var x = xd
        var y = yd
        repeat(30) {
            val r2 = x * x + y * y
            val radial = 1 + r2 * (k[0] + r2 * (k[1] + r2 * k[4]))
            val tx = 2 * k[2] * x * y + k[3] * (r2 + 2 * x * x)
            val ty = k[2] * (r2 + 2 * y * y) + 2 * k[3] * x * y
            x = (xd - tx) / radial
            y = (yd - ty) / radial
        }
        return doubleArrayOf(x, y)
    }

    private fun distort(x: Double, y: Double): Pair<Double, Double> {
        if (equidistant) {
            val r = sqrt(x * x + y * y)
            if (r < 1e-12) return x to y
            val theta = atan(r)
            val t2 = theta * theta
            val thetaD = theta * (1 + t2 * (k[0] + t2 * (k[1] + t2 * (k[2] + t2 * k[3]))))
            return x * thetaD / r to y * thetaD / r
        }
        val r2 = x * x + y * y
        val radial = 1 + r2 * (k[0] + r2 * (k[1] + r2 * k[4]))
        return x * radial + 2 * k[2] * x * y + k[3] * (r2 + 2 * x * x) to y * radial + k[2] * (r2 + 2 * y * y) + 2 * k[3] * x * y
    }

    /** The 2 × 3 Jacobian of [project] at the point, row by row, by central differences. */
    fun jacobian(p: Vector, out: DoubleArray) {
        val plus = DoubleArray(2)
        val minus = DoubleArray(2)
        for (c in 0 until 3) {
            val h = 1e-6 * maxOf(1.0, abs(p[2]))
            val q = p.copyOf()
            q[c] += h
            project(q[0], q[1], q[2], plus)
            q[c] -= 2 * h
            project(q[0], q[1], q[2], minus)
            out[c] = (plus[0] - minus[0]) / (2 * h)
            out[3 + c] = (plus[1] - minus[1]) / (2 * h)
        }
    }
}

/**
 * The camera's pose from one view of the flat board, without OpenCV: a homography from the
 * board's plane to the normalised image, split into rotation and position, then refined by
 * Gauss–Newton on the reprojection error. Only a starting point for the spline fit, which
 * weighs every corner itself and so doesn't depend on this pose being right (a board seen at a
 * slant can be placed tilted the wrong way here, the planar ambiguity).
 */
internal object PlanarPose {
    fun estimate(view: View, timeNs: Long, lens: Lens): CameraPose? {
        if (view.size < 6) return null
        val n = view.size
        val bx = DoubleArray(n) { Board.x(view.ids[it]).toDouble() }
        val by = DoubleArray(n) { Board.y(view.ids[it]).toDouble() }
        val img = Array(n) { lens.undistort(view.points[2 * it].toDouble(), view.points[2 * it + 1].toDouble()) }
        val mx = bx.average()
        val my = by.average()
        val sc = sqrt((0 until n).sumOf { (bx[it] - mx) * (bx[it] - mx) + (by[it] - my) * (by[it] - my) } / n).takeIf { it > 1e-9 } ?: return null
        val a = Array(8) { DoubleArray(8) }
        val rhs = DoubleArray(8)
        for (i in 0 until n) {
            val x = (bx[i] - mx) / sc
            val y = (by[i] - my) / sc
            val (u, v) = img[i]
            val r1 = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y)
            val r2 = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y)
            for (p in 0 until 8) {
                rhs[p] += r1[p] * u + r2[p] * v
                for (q in 0 until 8) a[p][q] += r1[p] * r1[q] + r2[p] * r2[q]
            }
        }
        val h = solve(a, rhs) ?: return null
        val hn = doubleArrayOf(h[0], h[1], h[2], h[3], h[4], h[5], h[6], h[7], 1.0)
        val denormalise = doubleArrayOf(1 / sc, 0.0, -mx / sc, 0.0, 1 / sc, -my / sc, 0.0, 0.0, 1.0)
        val hm = multiply(hn, denormalise)
        val c1 = doubleArrayOf(hm[0], hm[3], hm[6])
        val c2 = doubleArrayOf(hm[1], hm[4], hm[7])
        val c3 = doubleArrayOf(hm[2], hm[5], hm[8])
        var scale = 2 / (norm(c1) + norm(c2))
        if (c3[2] * scale < 0) scale = -scale
        val r1 = c1 * scale
        val r2 = c2 * scale
        val r3 = cross(r1, r2)
        val raw = doubleArrayOf(r1[0], r2[0], r3[0], r1[1], r2[1], r3[1], r1[2], r2[2], r3[2])
        var rotation = nearestRotation(raw) ?: return null
        var t = c3 * scale

        // Refinement: camera-from-board rotation and translation.
        fun residuals(r: Matrix, tr: Vector): DoubleArray = DoubleArray(2 * n) { k ->
            val i = k / 2
            val p = transform(r, doubleArrayOf(bx[i], by[i], 0.0)) + tr
            if (p[2] <= 1e-9) 1e3 else (if (k % 2 == 0) p[0] / p[2] - img[i][0] else p[1] / p[2] - img[i][1])
        }
        repeat(10) {
            val r0 = residuals(rotation, t)
            val jac = Array(6) { c ->
                val e = 1e-7
                val d = DoubleArray(3).also { it[c % 3] = e }
                val plus = if (c < 3) residuals(multiply(rotation, rotation(d)), t) else residuals(rotation, t + d)
                DoubleArray(2 * n) { (plus[it] - r0[it]) / e }
            }
            val nm = Array(6) { p -> DoubleArray(6) { q -> (0 until 2 * n).sumOf { jac[p][it] * jac[q][it] } } }
            val g = DoubleArray(6) { p -> -(0 until 2 * n).sumOf { jac[p][it] * r0[it] } }
            val step = solve(nm, g) ?: return@repeat
            rotation = multiply(rotation, rotation(step.sliceArray(0..2)))
            t = t + step.sliceArray(3..5)
        }
        val boardFromCamera = transpose(rotation)
        val position = transform(boardFromCamera, t) * -1.0
        if (!position.all(Double::isFinite)) return null
        return CameraPose(timeNs, boardFromCamera, position)
    }
}
