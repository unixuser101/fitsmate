package app.fitsmate.core.stack

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BackgroundTest {
    private val w = 600
    private val h = 400
    private val noise = 3.0

    private class Scene(val planes: List<FloatArray>, val objectOnly: List<FloatArray>, val skyMask: BooleanArray)

    /**
     * A stack with light pollution (a different gradient in each colour), leftover vignetting,
     * stars, and a big galaxy covering about a fifth of the frame.
     */
    private fun scene(seed: Int, galaxy: Boolean = true, cx: Double = 380.0, cy: Double = 170.0): Scene {
        val r = Random(seed)
        val stars = List(300) { Triple(r.nextDouble(w.toDouble()), r.nextDouble(h.toDouble()), r.nextDouble(50.0, 5000.0)) }
        val colourSky = doubleArrayOf(1.3, 1.0, 0.7)
        val planes = List(3) { FloatArray(w * h) }
        val objectOnly = List(3) { FloatArray(w * h) }
        val skyMask = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val u = x / w.toDouble() * 2 - 1; val v = y / h.toDouble() * 2 - 1
            // Elongated galaxy, bright core and faint outskirts, 0.6 of the frame across.
            val gx = (x - cx) * 0.8 + (y - cy) * 0.6; val gy = -(x - cx) * 0.6 + (y - cy) * 0.8
            val g = if (galaxy) 60 * exp(-hypot(gx / 120, gy / 45) * 3) + 400 * exp(-(gx * gx + gy * gy) / 200.0) else 0.0
            var s = 0.0
            for ((sx, sy, f) in stars) { val d2 = (x - sx) * (x - sx) + (y - sy) * (y - sy); if (d2 < 49) s += f / 12.6 * exp(-d2 / 4.0) }
            skyMask[y * w + x] = g < 0.5 && stars.none { (sx, sy, _) -> abs(x - sx) < 6 && abs(y - sy) < 6 }
            for (c in 0 until 3) {
                val pollution = colourSky[c] * (200 + 70 * u + 40 * v + 25 * u * v - 30 * v * v)
                val vignette = 1 - 0.12 * (u * u + v * v)
                val obj = g * doubleArrayOf(1.1, 1.0, 0.8)[c] + s
                objectOnly[c][y * w + x] = obj.toFloat()
                planes[c][y * w + x] = ((pollution + obj) * vignette + r.nextDouble(-1.0, 1.0) * noise * 1.732).toFloat()
            }
        }
        return Scene(planes, objectOnly, skyMask)
    }

    private fun skyStats(p: FloatArray, mask: BooleanArray): Pair<Double, Double> {
        // Means in 20×20 blocks of sky: their spread is the gradient left.
        val means = ArrayList<Double>()
        for (by in 0 until h / 20) for (bx in 0 until w / 20) {
            var s = 0.0; var n = 0
            for (y in by * 20 until by * 20 + 20) for (x in bx * 20 until bx * 20 + 20) if (mask[y * w + x]) { s += p[y * w + x]; n++ }
            if (n > 200) means += s / n
        }
        val m = means.average()
        return m to (means.maxOf { it } - means.minOf { it })
    }

    @Test fun removesGradientsAndKeepsTheGalaxy() {
        val sc = scene(1)
        val before = sc.planes.map { skyStats(it, sc.skyMask) }
        val rep = assertNotNull(Background.remove(sc.planes, w, h))
        println(rep.describe())
        val after = sc.planes.map { skyStats(it, sc.skyMask) }
        for (c in 0 until 3) println("channel $c: sky range %.1f -> %.1f, level %.1f -> %.1f".format(before[c].second, after[c].second, before[c].first, after[c].first))
        for (c in 0 until 3) {
            assertTrue(after[c].second < 6.0, "channel $c: gradient left ${after[c].second} (was ${before[c].second})")
        }
        // Neutral: every channel's sky at the same level.
        val levels = after.map { it.first }
        assertTrue(levels.max() - levels.min() < 2.0, "sky is grey: $levels")
        // The galaxy keeps its light: summed over its outskirts and core, against the truth (after vignetting).
        val g = sc.planes[1]
        var got = 0.0; var want = 0.0
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val o = sc.objectOnly[1][i]
            if (o in 2.0f..1000f && !sc.skyMask[i]) {
                val u = x / w.toDouble() * 2 - 1; val v = y / h.toDouble() * 2 - 1
                got += g[i] - levels[1]; want += o * (1 - 0.12 * (u * u + v * v))
            }
        }
        println("galaxy light kept: %.1f%%".format(100 * got / want))
        assertTrue(got / want in 0.85..1.1, "galaxy light kept: ${got / want}")
    }

    @Test fun flatSkyIsLeftFlat() {
        val r = Random(2)
        val planes = List(3) { c -> FloatArray(w * h) { (500 + 50 * c + r.nextDouble(-1.0, 1.0) * noise * 1.732).toFloat() } }
        val rep = assertNotNull(Background.remove(planes, w, h))
        println(rep.describe())
        for (p in planes) {
            val m = p.average()
            val rms = sqrt(p.sumOf { (it - m) * (it - m) } / p.size)
            assertTrue(rms < noise * 1.05, "noise only: $rms")
        }
        assertTrue(rep.gradientPercent.all { it < 0.5 }, "no gradient found: ${rep.gradientPercent.toList()}")
    }

    @Test fun mosaicEdgesWithNoDataAreSkipped() {
        val sc = scene(3, galaxy = false)
        for (p in sc.planes) for (y in 0 until h) for (x in 0 until 90) p[y * w + x] = Float.NaN
        val rep = assertNotNull(Background.remove(sc.planes, w, h))
        assertTrue(sc.planes[0][5 * w + 5].isNaN(), "no data stays no data")
        val after = skyStats(sc.planes[1], BooleanArray(w * h) { i -> sc.skyMask[i] && i % w >= 90 })
        assertTrue(after.second < 6.0, "gradient left ${after.second}: ${rep.describe()}")
    }
}
