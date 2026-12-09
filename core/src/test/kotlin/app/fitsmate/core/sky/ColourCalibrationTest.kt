package app.fitsmate.core.sky

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ColourCalibrationTest {
    private fun wcsAt(ra: Double, dec: Double, w: Int, h: Int, scale: Double, rotDeg: Double): Wcs {
        val s = scale / 3600; val t = Math.toRadians(rotDeg)
        return Wcs(ra, dec, (w - 1) / 2.0, (h - 1) / 2.0, -s * cos(t), s * sin(t), s * sin(t), s * cos(t))
    }

    /** A colour stack of the real sky: each catalogue star its true colour, seen through a camera with a colour cast [cast]. */
    private fun render(wcs: Wcs, w: Int, h: Int, cast: DoubleArray, seed: Int = 1): List<FloatArray> {
        val r = Random(seed)
        val planes = List(3) { c -> FloatArray(w * h) { (300f + r.nextDouble(-4.0, 4.0).toFloat()) } }
        val (ra, dec) = wcs.sky(w / 2.0, h / 2.0)
        val white = ColourCalibration.expected(0.65)
        for (st in StarCatalog.cone(ra, dec, 1.5)) {
            val (x, y) = wcs.pixel(st.ra, st.dec) ?: continue
            val e = ColourCalibration.expected(st.bv ?: 0.65)
            val flux = 30000 * 10.0.pow(-0.4 * (st.mag - 9))
            val s = 1.6
            for (yy in (y - 8).toInt()..(y + 8).toInt()) for (xx in (x - 8).toInt()..(x + 8).toInt()) {
                if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue
                val psf = flux / (2 * Math.PI * s * s) * exp(-((xx - x) * (xx - x) + (yy - y) * (yy - y)) / (2 * s * s))
                // Normalised so a G2V star has the same flux in every channel before the cast.
                for (c in 0 until 3) planes[c][yy * w + xx] += (psf * e[c] / e[1] * white[1] / white[c] * cast[c]).toFloat()
            }
        }
        return planes
    }

    @Test fun starColoursFollowTemperature() {
        val hot = ColourCalibration.expected(0.0); val sun = ColourCalibration.expected(0.65); val cool = ColourCalibration.expected(1.5)
        fun rb(e: DoubleArray) = e[0] / e[2]
        println("R/B: B-V 0.0 %.2f, 0.65 %.2f, 1.5 %.2f".format(rb(hot), rb(sun), rb(cool)))
        assertTrue(rb(hot) < rb(sun) && rb(sun) < rb(cool), "hotter stars are bluer")
        assertTrue(rb(hot) < 1 && rb(cool) > 1.5)
    }

    @Test fun catalogueHasColours() {
        val stars = StarCatalog.cone(10.68, 41.27, 1.0)
        val withColour = stars.count { it.bv != null }
        println("near M 31: ${stars.size} stars, $withColour with B-V")
        assertTrue(withColour > stars.size * 0.8, "most stars have a colour")
        // Mirach (β And), a red giant: B-V about 1.58.
        val mirach = StarCatalog.cone(17.433, 35.621, 0.05).minBy { it.mag }
        assertEquals(1.58, mirach.bv!!, 0.1)
    }

    @Test fun removesACameraColourCast() {
        val w = 2000; val h = 1100
        val wcs = wcsAt(10.68, 41.27, w, h, 3.0, 25.0)
        val cast = doubleArrayOf(0.62, 1.0, 1.45)
        val planes = render(wcs, w, h, cast)
        val rep = assertNotNull(ColourCalibration.calibrate(planes, w, h, wcs) { println(it) })
        println(rep.describe())
        assertTrue(rep.stars >= 15, "stars measured: ${rep.stars}")
        assertEquals(1 / cast[0], rep.factors[0], 0.03 / cast[0])
        assertEquals(1 / cast[2], rep.factors[2], 0.03 / cast[2])
        // The background stays at its level.
        val bgR = planes[0].sorted()[planes[0].size / 2]
        assertEquals(300.0, bgR.toDouble(), 2.0)
    }

    @Test fun tooFewStarsLeavesTheImageAlone() {
        val w = 200; val h = 150
        val wcs = wcsAt(10.68, 41.27, w, h, 2.0, 0.0)
        val planes = List(3) { FloatArray(w * h) { 300f } }
        assertNull(ColourCalibration.calibrate(planes, w, h, wcs))
        assertTrue(planes.all { p -> p.all { it == 300f } })
    }
}
