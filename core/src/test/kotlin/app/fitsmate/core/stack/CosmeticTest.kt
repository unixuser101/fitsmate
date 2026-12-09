package app.fitsmate.core.stack

import kotlin.math.abs
import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CosmeticTest {
    private val w = 400
    private val h = 300
    private val noise = 20.0

    /** Sky with a gradient, stars from very sharp (FWHM 1.3 px) to soft, a nebula, then hot and cold pixels. */
    private class Field(val plane: FloatArray, val clean: FloatArray, val hot: Set<Int>, val cold: Set<Int>, val stars: List<Pair<Int, Int>>)

    private fun field(seed: Int, cfa: Boolean): Field {
        val r = Random(seed)
        val clean = FloatArray(w * h)
        val stars = List(120) { Triple(r.nextDouble(6.0, w - 6.0), r.nextDouble(6.0, h - 6.0), r.nextDouble(0.55, 1.6)) }
        val peaks = List(stars.size) { r.nextDouble(150.0, 20000.0) }
        for (y in 0 until h) for (x in 0 until w) {
            // Colour: the R and B pixels see less sky than G.
            val colour = if (!cfa) 1.0 else when ((y % 2) * 2 + x % 2) { 0 -> 0.6; 3 -> 0.5; else -> 1.0 }
            var v = 800.0 + x * 0.8 + 300 * exp(-((x - 300.0) * (x - 300.0) + (y - 80.0) * (y - 80.0)) / 2000.0)
            for ((i, s) in stars.withIndex()) {
                val d2 = (x - s.first) * (x - s.first) + (y - s.second) * (y - s.second)
                if (d2 < 64) v += peaks[i] * exp(-d2 / (2 * s.third * s.third))
            }
            clean[y * w + x] = (v * colour).toFloat()
        }
        val plane = FloatArray(w * h) { clean[it] + (r.nextDouble(-1.0, 1.0) * noise * 1.732).toFloat() }
        val starPix = stars.map { it.first.toInt() to it.second.toInt() }
        fun nearStar(i: Int) = stars.any { s -> abs(i % w - s.first) < 6 && abs(i / w - s.second) < 6 }
        val hot = HashSet<Int>(); val cold = HashSet<Int>()
        while (hot.size < 150) {
            val i = (r.nextInt(5, h - 5)) * w + r.nextInt(5, w - 5)
            if (nearStar(i)) continue
            // Warm to saturated, as real sensors have.
            plane[i] += r.nextDouble(8 * noise, 30000.0).toFloat(); hot += i
        }
        while (cold.size < 20) {
            val i = (r.nextInt(5, h - 5)) * w + r.nextInt(5, w - 5)
            if (nearStar(i) || i in hot) continue
            plane[i] = 0f; cold += i
        }
        return Field(plane, clean, hot, cold, starPix)
    }

    private fun run(cfa: Boolean) {
        val f = field(if (cfa) 7 else 8, cfa)
        val before = f.plane.copyOf()
        val fixed = Cosmetic.correct(f.plane, w, h, cfa)
        val changed = f.plane.indices.filter { f.plane[it] != before[it] }.toSet()
        val missed = f.hot.filter { abs(f.plane[it] - f.clean[it]) > 6 * noise }
        // Star pixels: anything within 2 px of a star centre that was changed.
        val starHits = changed.filter { i -> f.stars.any { (sx, sy) -> abs(i % w - sx) <= 2 && abs(i / w - sy) <= 2 } }
        val falsePositives = changed - f.hot - f.cold
        println("cfa=$cfa: fixed ${fixed.hot} hot, ${fixed.cold} cold; missed ${missed.size}; star pixels touched ${starHits.size}; other pixels changed ${falsePositives.size}")
        for (i in missed) println("missed at ${i % w},${i / w}: was ${before[i] - f.clean[i]} over, now ${f.plane[i] - f.clean[i]}; hot neighbours ${(-2..2).flatMap { dy -> (-2..2).map { dx -> i + dy * w + dx } }.count { it != i && it in f.hot }}")
        assertTrue(missed.isEmpty(), "every hot pixel fixed, missed ${missed.size}")
        assertTrue(f.cold.all { abs(f.plane[it] - f.clean[it]) < 6 * noise }, "dead pixels filled in")
        assertEquals(0, starHits.size, "stars left alone")
        // Noise alone at 5 sigma: a handful in 120,000 pixels at most.
        assertTrue(falsePositives.size <= 10, "few sky pixels changed: ${falsePositives.size}")
    }

    @Test fun fixesHotPixelsOnAColourSensorAndLeavesStars() = run(cfa = true)

    @Test fun fixesHotPixelsOnAMonoSensorAndLeavesStars() = run(cfa = false)

    @Test fun cleanSkyIsUntouched() {
        val r = Random(3)
        val p = FloatArray(w * h) { (1000 + r.nextGaussian() * noise).toFloat() }
        val fixed = Cosmetic.correct(p, w, h, cfa = true)
        assertTrue(fixed.total <= 3, "pure noise: ${fixed.total} pixels changed")
    }

    private fun Random.nextGaussian(): Double {
        val u = nextDouble(1e-12, 1.0); val v = nextDouble()
        return kotlin.math.sqrt(-2 * kotlin.math.ln(u)) * kotlin.math.cos(2 * Math.PI * v)
    }
}
