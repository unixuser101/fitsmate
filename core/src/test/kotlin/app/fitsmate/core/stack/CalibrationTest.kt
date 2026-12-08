package app.fitsmate.core.stack

import app.fitsmate.core.Fits
import app.fitsmate.core.fitsBytes
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalibrationTest {
    private val w = 64; private val h = 48
    private val offset = 200

    /** Vignetting (1 in the centre, 0.7 in the corners) and a dust shadow, per raw pixel. */
    private fun optics(x: Int, y: Int): Double {
        val r = hypot(x - w / 2.0, y - h / 2.0) / hypot(w / 2.0, h / 2.0)
        val dust = if (hypot(x - 20.0, y - 15.0) < 5) 0.8 else 1.0
        return (1 - 0.3 * r * r) * dust
    }
    /** RGGB colour response of the flat panel. */
    private fun cfa(x: Int, y: Int) = when ((y % 2) * 2 + x % 2) { 0 -> 0.6; 3 -> 0.5; else -> 1.0 }

    private fun read(b: ByteArray) = Fits.readImage(b.inputStream())

    @Test fun flatRemovesVignettingAndDustWithoutChangingColour() {
        val rnd = Random(1)
        val flats = (0 until 3).map { read(fitsBytes(w, h, extraCards = listOf("BAYERPAT= 'RGGB'")) { _, x, y -> (offset + 2500 * cfa(x, y) * optics(x, y) + rnd.nextDouble(-5.0, 5.0)).toInt() }) }
        val bias = read(fitsBytes(w, h, extraCards = listOf("BAYERPAT= 'RGGB'")) { _, _, _ -> offset })
        val (m, how) = Calibration.masterFlat(flats, bias)
        assertNotNull(m, how)
        assertTrue("median of 3 flats" in how && "bias subtracted" in how && "Bayer" in how, how)
        assertTrue(m.vignettingPercent in 20.0..35.0, "vignetting ${m.vignettingPercent}")

        // A sky of 1000 (red), 1000 (green), 1000 (blue) seen through the optics, plus the offset.
        val light = read(fitsBytes(w, h, extraCards = listOf("BAYERPAT= 'RGGB'")) { _, x, y -> (offset + 1000 * optics(x, y)).toInt() })
        for (i in light.planes[0].indices) light.planes[0][i] -= bias.planes[0][i]
        assertTrue(Calibration.applyFlat(light.planes, w, h, m))
        // Even everywhere, and the same in every colour: the flat's colour doesn't tint the light.
        val p = light.planes[0]
        val level = p[(h / 2) * w + w / 2]
        for (y in 0 until h) for (x in 0 until w) assertTrue(abs(p[y * w + x] / level - 1) < 0.015, "pixel $x,$y = ${p[y * w + x]}, centre $level")
    }

    @Test fun flatWithoutBiasUsesTheOffset() {
        val flat = read(fitsBytes(w, h) { _, x, y -> (offset + 2000 * optics(x, y)).toInt() })
        val (m, how) = Calibration.masterFlat(listOf(flat), null, offset.toFloat())
        assertNotNull(m); assertTrue("offset 200" in how, how)
        // Normalised to a median of 1, and the offset gone: the corners keep their 0.7 of the centre.
        val centre = m.planes[0][(h / 2) * w + w / 2]
        val corner = m.planes[0][0]
        assertEquals(0.7f, corner / centre, 0.02f)
        assertEquals(1.0f, m.planes[0].sorted()[w * h / 2], 0.01f)
    }

    @Test fun darkFrameAsFlatIsRefused() {
        val dark = read(fitsBytes(w, h) { _, _, _ -> offset })
        val bias = read(fitsBytes(w, h) { _, _, _ -> offset })
        assertNull(Calibration.masterFlat(listOf(dark), bias).first)
    }

    @Test fun mismatchedSizeIsNotApplied() {
        val flat = read(fitsBytes(w, h) { _, _, _ -> 2000 })
        val m = Calibration.masterFlat(listOf(flat), null).first!!
        assertTrue(!Calibration.applyFlat(listOf(FloatArray(10)), 5, 2, m))
    }
}
