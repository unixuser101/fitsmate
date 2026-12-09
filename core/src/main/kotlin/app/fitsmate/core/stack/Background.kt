package app.fitsmate.core.stack

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Background extraction: removes light pollution, moonlight and leftover vignetting from a stack,
 * as Siril's background extraction does, and makes the sky the same grey in every colour.
 *
 * The sky is sampled in a grid of boxes, each box's level taken with its stars clipped away. A
 * smooth surface (a polynomial, as Siril's) is fitted to the samples, again and again, each time
 * leaving out the boxes that stand above it: those hold a galaxy or nebula, not sky. The surface is
 * then taken off every colour and the same sky level put back, so the data stays linear and the
 * object keeps all its light.
 */
object Background {
    class Report(
        /** The polynomial's degree, and the boxes used as sky out of all those sampled. */
        val degree: Int, val samplesUsed: Int, val samples: Int,
        /** How much the sky varied across the frame before, as a percentage of its level, per channel. */
        val gradientPercent: DoubleArray,
        /** The sky level every channel was put on. */
        val pedestal: Double,
    ) {
        fun describe(): String =
            "Gradient removed: the sky varied by " + gradientPercent.joinToString(" / ") { "%.1f%%".format(it) } +
                " across the frame${if (gradientPercent.size == 3) " (R / G / B)" else ""}; fitted with a degree $degree surface on $samplesUsed of $samples sky samples."
    }

    /**
     * Removes the background from [planes] ([w]×[h], NaN where there is no data) in place. Null
     * when there isn't enough sky to fit (a small or nearly empty image), leaving it as it was.
     */
    fun remove(planes: List<FloatArray>, w: Int, h: Int, maxDegree: Int = 4): Report? {
        if (w < 64 || h < 64) return null
        // Boxes: about 24 along the long side.
        val box = max(8, max(w, h) / 24)
        val nx = w / box; val ny = h / box
        class Sample(val u: Double, val v: Double, val level: DoubleArray)
        val samples = ArrayList<Sample>()
        val buf = FloatArray(box * box)
        for (by in 0 until ny) for (bx in 0 until nx) {
            val levels = DoubleArray(planes.size)
            var ok = true
            for ((c, p) in planes.withIndex()) {
                var n = 0
                for (y in by * box until (by + 1) * box) for (x in bx * box until (bx + 1) * box) {
                    val v = p[y * w + x]
                    if (v.isFinite()) buf[n++] = v
                }
                // Boxes mostly outside the data (a mosaic's edges) are left out.
                if (n < box * box / 2) { ok = false; break }
                levels[c] = clippedLevel(buf, n).first
            }
            if (!ok) continue
            samples += Sample(((bx + 0.5) * box) / w * 2 - 1, ((by + 0.5) * box) / h * 2 - 1, levels)
        }
        if (samples.size < 12) return null
        val lum = samples.map { s -> s.level.average() }

        // Fit with rejection: boxes well above the surface are the object (or a bright star's halo).
        fun fitWith(degree: Int): Pair<DoubleArray, BooleanArray>? {
            val use = BooleanArray(samples.size) { true }
            var coef: DoubleArray? = null
            repeat(8) {
                val idx = samples.indices.filter { use[it] }
                if (idx.size < 2 * terms(degree)) return null
                coef = fit(degree, idx.map { samples[it].u }, idx.map { samples[it].v }, idx.map { lum[it] }) ?: return null
                val res = samples.indices.map { lum[it] - eval(coef!!, degree, samples[it].u, samples[it].v) }
                val spread = mad(idx.map { res[it] }).coerceAtLeast(1e-9)
                var changed = false
                for (i in samples.indices) {
                    // Above by 2.5σ: object. Far below: a dark lane or dust, not sky either.
                    val keep = res[i] < 2.5 * spread && res[i] > -4.0 * spread
                    if (keep != use[i]) { use[i] = keep; changed = true }
                }
                if (!changed) return coef!! to use
            }
            return coef?.let { it to use }
        }
        // The lowest degree that fits nearly as well as the highest: a smoother surface can't eat the object.
        val fits = (1..maxDegree).mapNotNull { d -> fitWith(d)?.let { (c, use) -> Triple(d, c, use) } }
        if (fits.isEmpty()) return null
        fun residualOf(f: Triple<Int, DoubleArray, BooleanArray>): Double =
            mad(samples.indices.filter { f.third[it] }.map { lum[it] - eval(f.second, f.first, samples[it].u, samples[it].v) })
        val best = fits.minOf(::residualOf)
        val chosen = fits.first { residualOf(it) <= best * 1.25 }
        val degree = chosen.first
        val use = chosen.third
        val idx = samples.indices.filter { use[it] }

        // Each channel's own surface on the sky boxes found above.
        val us = idx.map { samples[it].u }; val vs = idx.map { samples[it].v }
        val coefs = planes.indices.map { c -> fit(degree, us, vs, idx.map { samples[it].level[c] }) ?: return null }
        // Put back one sky level for all channels: the brightest channel's median sky, so nothing goes negative.
        val skyLevels = planes.indices.map { c -> idx.map { samples[it].level[c] }.sorted()[idx.size / 2] }
        val pedestal = skyLevels.max()
        val gradient = DoubleArray(planes.size)
        val xs = DoubleArray(w) { (it + 0.5) / w * 2 - 1 }
        for ((c, p) in planes.withIndex()) {
            var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
            val row = DoubleArray(w)
            for (y in 0 until h) {
                val v = (y + 0.5) / h * 2 - 1
                for (x in 0 until w) row[x] = eval(coefs[c], degree, xs[x], v)
                for (x in 0 until w) {
                    val i = y * w + x
                    if (!p[i].isFinite()) continue
                    val m = row[x]
                    lo = min(lo, m); hi = max(hi, m)
                    p[i] = (p[i] - m + pedestal).toFloat()
                }
            }
            gradient[c] = if (skyLevels[c] > 0 && hi > lo) 100 * (hi - lo) / skyLevels[c] else 0.0
        }
        return Report(degree, idx.size, samples.size, gradient, pedestal)
    }

    /** The sky in a box: median and spread, with stars clipped away. */
    private fun clippedLevel(buf: FloatArray, n: Int): Pair<Double, Double> {
        java.util.Arrays.sort(buf, 0, n)
        var lo = 0; var hi = n
        var med = 0.0; var sigma = 0.0
        repeat(4) {
            val m = hi - lo
            med = buf[lo + m / 2].toDouble()
            // MAD from the sorted range around the median.
            val devs = DoubleArray(m) { abs(buf[lo + it] - med) }
            devs.sort()
            sigma = devs[m / 2] * 1.4826
            if (sigma <= 0) return med to 0.0
            var a = lo; var b = hi
            while (a < b && buf[a] < med - 3 * sigma) a++
            while (b > a && buf[b - 1] > med + 2.5 * sigma) b--
            if (a == lo && b == hi || b - a < n / 4) return med to sigma
            lo = a; hi = b
        }
        return med to sigma
    }

    private fun mad(xs: List<Double>): Double {
        if (xs.isEmpty()) return 0.0
        val s = xs.sorted(); val m = s[s.size / 2]
        val d = s.map { abs(it - m) }.sorted()
        return d[d.size / 2] * 1.4826
    }

    private fun terms(degree: Int) = (degree + 1) * (degree + 2) / 2

    private fun eval(c: DoubleArray, degree: Int, u: Double, v: Double): Double {
        var s = 0.0; var k = 0
        var ui = 1.0
        for (i in 0..degree) {
            var vj = 1.0
            for (j in 0..degree - i) { s += c[k++] * ui * vj; vj *= v }
            ui *= u
        }
        return s
    }

    /** Least-squares polynomial of [degree] in u, v (terms u^i v^j, i + j ≤ degree). */
    private fun fit(degree: Int, u: List<Double>, v: List<Double>, z: List<Double>): DoubleArray? {
        val m = terms(degree)
        val a = Array(m) { DoubleArray(m + 1) }
        val row = DoubleArray(m)
        for (n in u.indices) {
            var k = 0; var ui = 1.0
            for (i in 0..degree) { var vj = 1.0; for (j in 0..degree - i) { row[k++] = ui * vj; vj *= v[n] }; ui *= u[n] }
            for (r in 0 until m) { for (c in 0 until m) a[r][c] += row[r] * row[c]; a[r][m] += row[r] * z[n] }
        }
        // Gaussian elimination with partial pivoting.
        for (col in 0 until m) {
            val piv = (col until m).maxBy { abs(a[it][col]) }
            if (abs(a[piv][col]) < 1e-12) return null
            val t = a[col]; a[col] = a[piv]; a[piv] = t
            for (r in 0 until m) if (r != col) {
                val f = a[r][col] / a[col][col]
                if (f != 0.0) for (c in col..m) a[r][c] -= f * a[col][c]
            }
        }
        return DoubleArray(m) { a[it][m] / a[it][it] }
    }
}
