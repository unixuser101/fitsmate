package app.fitsmate.core

import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FrameAnalyzerTest {
    /** A synthetic sub: Gaussian stars on a noisy sky. */
    private fun frame(
        stars: Int = 60, sigmaX: Double = 1.5, sigmaY: Double = sigmaX, sky: Double = 1000.0, noise: Double = 10.0,
        peak: Double = 3000.0, w: Int = 400, h: Int = 300, seed: Int = 1, bayer: String? = null,
    ): ByteArray {
        val rnd = Random(seed)
        val pos = Random(99) // same star positions in every frame
        val starsXY = List(stars) { Triple(15 + pos.nextInt(w - 30), 15 + pos.nextInt(h - 30), 0.5 + pos.nextDouble()) }
        val img = DoubleArray(w * h) { sky + rnd.nextDouble(-1.0, 1.0) * noise * 1.73 }
        for ((sx, sy, b) in starsXY) for (dy in -12..12) for (dx in -12..12) {
            val x = sx + dx; val y = sy + dy
            if (x !in 0 until w || y !in 0 until h) continue
            img[y * w + x] += peak * b * exp(-(dx * dx) / (2 * sigmaX * sigmaX) - (dy * dy) / (2 * sigmaY * sigmaY))
        }
        val extra = bayer?.let { listOf("BAYERPAT= '$it'") } ?: emptyList()
        return fitsBytes(w, h, extraCards = extra) { _, x, y -> img[y * w + x].toInt().coerceIn(0, 65535) }
    }

    private fun metrics(bytes: ByteArray) = FrameAnalyzer().analyze(Fits.readLuminance(bytes.inputStream()))

    @Test
    fun measuresFwhmAndRoundness() {
        val m = metrics(frame(sigmaX = 1.5))
        assertTrue(m.stars in 45..60, "stars ${m.stars}")
        assertEquals(2.3548 * 1.5, m.fwhm, 0.4)
        assertTrue(m.roundness > 0.85, "roundness ${m.roundness}")
        assertEquals(1000.0, m.background, 5.0)
    }

    @Test
    fun seesTrailedStars() {
        val m = metrics(frame(sigmaX = 3.0, sigmaY = 1.4))
        assertTrue(m.roundness < 0.6, "roundness ${m.roundness}")
    }

    @Test
    fun bayerFramesReportFwhmInSensorPixels() {
        val m = metrics(frame(sigmaX = 2.0, bayer = "RGGB", w = 600, h = 400))
        assertEquals(2.3548 * 2.0, m.fwhm, 0.9)
    }

    @Test
    fun flagsTheBadFramesOnly() {
        // 24 good frames with a slow sky rise (moonrise), plus one blurred, one cloudy, one trailed.
        val frames = (0 until 27).map { i ->
            val sky = 1000.0 + i * 15
            val bytes = when (i) {
                5 -> frame(sigmaX = 3.2, sky = sky, seed = i)              // bad seeing / focus
                12 -> frame(stars = 60, sky = sky + 900, peak = 700.0, seed = i) // cloud: bright sky, faint stars
                20 -> frame(sigmaX = 3.0, sigmaY = 1.4, sky = sky, seed = i) // trailing
                else -> frame(sky = sky, seed = i, sigmaX = 1.5 + (i % 3) * 0.05)
            }
            "f$i" to metrics(bytes)
        }
        val r = SequenceFlagger.flag(frames)
        assertEquals(setOf("f5", "f12", "f20"), r.reasons.keys, r.reasons.toString())
        assertTrue(r.reasons["f5"]!!.any { "blurred" in it })
        assertTrue(r.reasons["f12"]!!.any { "bright sky" in it || "few stars" in it })
        assertTrue(r.reasons["f20"]!!.any { "elongated" in it })
        val csv = SequenceFlagger.csv(frames, r)
        assertTrue(csv.lines().first().startsWith("file,stars,fwhm_px"))
        assertEquals(28, csv.trim().lines().size)
    }

    @Test
    fun modifiedZIgnoresAFewTerribleValues() {
        val z = SequenceFlagger.modifiedZ(listOf(3.0, 3.1, 2.9, 3.0, 3.05, 2.95, 9.0, 12.0))
        assertTrue(z[6] > 3 && z[7] > 3)
        assertTrue(z.take(6).all { kotlin.math.abs(it) < 2 })
    }
}
