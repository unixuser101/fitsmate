package app.fitsmate.core.sky

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Photometric colour calibration, as Siril's PCC: the stars of a plate-solved colour stack are
 * measured in each colour and compared with the colours the catalogue gives them (B-V, from Gaia
 * and Hipparcos). The red and blue channels are then scaled so the stars come out their true
 * colour, with a Sun-like (G2V) star white. The sky is left where it is: scaling is about each
 * channel's own background level, so a neutral background stays neutral.
 */
object ColourCalibration {
    class Report(
        /** Factors applied to red, green and blue (green is 1). */
        val factors: DoubleArray,
        val stars: Int,
        /** Spread of the stars' colour after calibration, in magnitudes of B-V-like colour (0.1 is good). */
        val scatter: Double,
    ) {
        fun describe(): String = "Colour calibrated on $stars catalogue stars: red ×%.3f, blue ×%.3f, scatter %.2f mag.".format(factors[0], factors[2], scatter)
    }

    /** The fewest measured stars to trust a calibration. */
    const val MIN_STARS = 6

    /**
     * Measures and corrects [planes] (red, green, blue; [w]×[h]) in place. [wcs] places the
     * catalogue stars. Null, leaving the image as it was, when too few stars could be measured.
     */
    fun calibrate(
        planes: List<FloatArray>, w: Int, h: Int, wcs: Wcs,
        /** The stars to measure; null: the bundled catalogue's in the field. */
        stars: List<StarCatalog.Star>? = null,
        log: (String) -> Unit = {},
    ): Report? {
        if (planes.size != 3) return null
        val (ra, dec) = wcs.sky((w - 1) / 2.0, (h - 1) / 2.0)
        val radius = wcs.scaleArcsec * hypot(w.toDouble(), h.toDouble()) / 2 / 3600
        // Stars' sizes: the aperture takes in a seeing disc several times over.
        val aperture = max(3.0, 6.0 / max(wcs.scaleArcsec, 0.5))
        val annulusIn = aperture + 3; val annulusOut = aperture + 9
        val margin = annulusOut.toInt() + 2
        // A star reaching the level where the sensor clipped has the wrong colour. Clipping shows as
        // many pixels at the very top of the range; without them nothing is clipped.
        val top = planes.map { p ->
            var m = Float.NEGATIVE_INFINITY
            for (v in p) if (v.isFinite() && v > m) m = v
            val near = m - abs(m) * 0.005f
            if (p.count { it.isFinite() && it >= near } >= 10) m * 0.97f else Float.POSITIVE_INFINITY
        }
        val g2v = expected(0.65)

        class Measured(val bv: Double, val mr: Double, val mb: Double, val er: Double, val eb: Double)
        val measured = ArrayList<Measured>()
        val ann = FloatArray(((2 * annulusOut + 1) * (2 * annulusOut + 1)).toInt() + 4)
        for (st in stars ?: StarCatalog.cone(ra, dec, radius)) {
            val bv = st.bv ?: continue
            if (bv < -0.3 || bv > 2.0) continue
            val (x, y) = wcs.pixel(st.ra, st.dec) ?: continue
            if (x < margin || y < margin || x > w - 1 - margin || y > h - 1 - margin) continue
            val flux = DoubleArray(3)
            var ok = true
            for (c in 0 until 3) {
                val p = planes[c]
                // Sky: median of the annulus.
                var n = 0
                for (yy in (y - annulusOut).toInt()..(y + annulusOut).toInt()) for (xx in (x - annulusOut).toInt()..(x + annulusOut).toInt()) {
                    val d = hypot(xx - x, yy - y)
                    if (d < annulusIn || d > annulusOut) continue
                    val v = p[yy * w + xx]
                    if (v.isFinite()) ann[n++] = v
                }
                if (n < 20) { ok = false; break }
                ann.sort(0, n)
                val sky = ann[n / 2].toDouble()
                var f = 0.0
                for (yy in (y - aperture).toInt()..(y + aperture + 1).toInt()) for (xx in (x - aperture).toInt()..(x + aperture + 1).toInt()) {
                    if (hypot(xx - x, yy - y) > aperture) continue
                    val v = p[yy * w + xx]
                    if (!v.isFinite() || v >= top[c]) { ok = false; break }
                    f += v - sky
                }
                if (!ok || f <= 0) { ok = false; break }
                flux[c] = f
            }
            if (!ok) continue
            val e = expected(bv)
            measured += Measured(bv, ln(flux[0] / flux[1]), ln(flux[2] / flux[1]), ln(e[0] / e[1]) - ln(g2v[0] / g2v[1]), ln(e[2] / e[1]) - ln(g2v[2] / g2v[1]))
        }
        if (measured.size < MIN_STARS) {
            log("Colour calibration: only ${measured.size} catalogue stars with colours could be measured (needs $MIN_STARS), colours left as they were.")
            return null
        }
        // The camera's colour balance, per channel: the median offset between measured and true
        // colour, then again on the stars that agree (a double star or a galaxy's core can't sway it).
        fun offset(d: List<Double>): Double {
            val s = d.sorted(); val m = s[s.size / 2]
            val spread = s.map { abs(it - m) }.sorted()[s.size / 2] * 1.4826
            val kept = s.filter { abs(it - m) <= max(3 * spread, 0.05) }
            return kept[kept.size / 2]
        }
        val or = offset(measured.map { it.mr - it.er })
        val ob = offset(measured.map { it.mb - it.eb })
        val factors = doubleArrayOf(exp(-or), 1.0, exp(-ob))
        val scatter = sqrt(measured.map { val a = it.mr - it.er - or; val b = it.mb - it.eb - ob; (a * a + b * b) / 2 }.sorted().let { it[it.size / 2] }) * 1.0857

        // Scale about each channel's background, so the sky stays where gradient removal put it.
        for (c in listOf(0, 2)) {
            val p = planes[c]
            val bg = background(p)
            val k = factors[c].toFloat()
            for (i in p.indices) if (p[i].isFinite()) p[i] = (p[i] - bg) * k + bg
        }
        return Report(factors, measured.size, scatter)
    }

    /** A channel's background: the median of a sample of its pixels. */
    private fun background(p: FloatArray): Float {
        val step = max(1, p.size / 200_000)
        val s = ArrayList<Float>()
        var i = 0
        while (i < p.size) { if (p[i].isFinite()) s += p[i]; i += step }
        if (s.isEmpty()) return 0f
        s.sort()
        return s[s.size / 2]
    }

    /**
     * A star's colour in linear sRGB from its B-V: its temperature (Ballesteros, 2012), then a
     * black body through the CIE 1931 colour matching functions (Wyman, Sloan and Shirley's fit).
     */
    fun expected(bv: Double): DoubleArray {
        val t = 4600 * (1 / (0.92 * bv + 1.7) + 1 / (0.92 * bv + 0.62))
        var x = 0.0; var y = 0.0; var z = 0.0
        var nm = 380.0
        while (nm <= 780.0) {
            val l = nm * 1e-9
            val planck = 1 / (l * l * l * l * l * (exp(1.4387769e-2 / (l * t)) - 1))
            x += planck * cieX(nm); y += planck * cieY(nm); z += planck * cieZ(nm)
            nm += 5.0
        }
        val r = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
        val g = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z
        val b = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z
        // Very hot or cool stars fall a little outside sRGB: keep every channel positive.
        val m = max(r, max(g, b))
        return doubleArrayOf(max(r, m * 1e-3), max(g, m * 1e-3), max(b, m * 1e-3))
    }

    private fun g(x: Double, mu: Double, s1: Double, s2: Double): Double { val t = (x - mu) / (if (x < mu) s1 else s2); return exp(-0.5 * t * t) }
    private fun cieX(nm: Double) = 1.056 * g(nm, 599.8, 37.9, 31.0) + 0.362 * g(nm, 442.0, 16.0, 26.7) - 0.065 * g(nm, 501.1, 20.4, 26.2)
    private fun cieY(nm: Double) = 0.821 * g(nm, 568.8, 46.9, 40.5) + 0.286 * g(nm, 530.9, 16.3, 31.1)
    private fun cieZ(nm: Double) = 1.217 * g(nm, 437.0, 11.8, 36.0) + 0.681 * g(nm, 459.0, 26.0, 13.8)
}
