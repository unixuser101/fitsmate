package app.fitsmate.core.stack

import app.fitsmate.core.Fits
import kotlin.math.abs

/**
 * Flat-field calibration, done the way Siril and DeepSkyStacker do it:
 *
 *     calibrated = (light − dark) / normalised(master flat − bias)
 *
 * A master flat is the per-pixel median of one or more flats, each with its bias (or offset)
 * taken off. It is normalised so its median is 1, separately for each cell of the Bayer pattern,
 * so dividing by it fixes vignetting and dust without changing the colour balance.
 */
object Calibration {
    /** Flat pixels below this fraction of the median are dead or masked: they are left as they are. */
    const val MIN_FLAT = 0.2f

    class MasterFlat(val width: Int, val height: Int, val planes: List<FloatArray>, val flats: Int, val note: String) {
        /** How much the corners are darker than the centre, in percent: how much vignetting the flat corrects. */
        val vignettingPercent: Double get() {
            val p = planes[0]
            fun mean(x0: Int, y0: Int, s: Int): Double {
                var sum = 0.0; var n = 0
                for (y in y0 until minOf(height, y0 + s)) for (x in x0 until minOf(width, x0 + s)) { val v = p[y * width + x]; if (v > 0) { sum += v; n++ } }
                return if (n > 0) sum / n else 1.0
            }
            val s = maxOf(4, minOf(width, height) / 10)
            val centre = mean(width / 2 - s / 2, height / 2 - s / 2, s)
            val corners = listOf(mean(0, 0, s), mean(width - s, 0, s), mean(0, height - s, s), mean(width - s, height - s, s)).average()
            return if (centre > 0) 100.0 * (1 - corners / centre) else 0.0
        }
    }

    /**
     * Builds a master flat from [flats]. [bias] is taken off each flat; without one, [offset] (a
     * constant, such as a dark's level) is. Returns null with a reason when the flats can't be used.
     */
    fun masterFlat(flats: List<Fits.Image>, bias: Fits.Image?, offset: Float = 0f): Pair<MasterFlat?, String> {
        if (flats.isEmpty()) return null to "no flats"
        val w = flats[0].width; val h = flats[0].height; val np = flats[0].planes.size
        val same = flats.filter { it.width == w && it.height == h && it.planes.size == np }
        if (same.size < flats.size) return null to "flats differ in size"
        val biasOk = bias != null && bias.width == w && bias.height == h && bias.planes.size == np
        val bayer = flats[0].bayer
        val planes = List(np) { c ->
            val out = FloatArray(w * h)
            val vals = FloatArray(same.size)
            for (i in out.indices) {
                val off = if (biasOk) bias!!.planes[c][i] else offset
                for (k in same.indices) vals[k] = same[k].planes[c][i] - off
                out[i] = if (vals.size == 1) vals[0] else median(vals)
            }
            out
        }
        // Normalise: each Bayer cell (or each colour plane) to a median of 1.
        val cells = if (bayer != null && np == 1) 4 else 1
        for (c in 0 until np) {
            val p = planes[c]
            for (cell in 0 until cells) {
                val step = if (cells == 4) 2 else 1
                val x0 = if (cells == 4) cell % 2 else 0; val y0 = if (cells == 4) cell / 2 else 0
                // Every pixel of this cell; a sample of about 100k is plenty for the median.
                val count = ((w - x0 + step - 1) / step).toLong() * ((h - y0 + step - 1) / step)
                val every = maxOf(1L, count / 100_000).toInt()
                val sample = ArrayList<Float>()
                var k = 0
                for (y in y0 until h step step) for (x in x0 until w step step) { if (k++ % every == 0) sample += p[y * w + x] }
                sample.sort()
                val med = sample[sample.size / 2]
                if (!(med > 0)) return null to "the flat holds no light once its bias is taken off (level ${"%.0f".format(med)})"
                for (y in y0 until h step step) for (x in x0 until w step step) { val i = y * w + x; p[i] = p[i] / med }
            }
        }
        val how = (if (same.size == 1) "1 flat" else "median of ${same.size} flats") +
            (if (biasOk) ", bias subtracted" else if (offset != 0f) ", offset ${"%.0f".format(offset)} subtracted (no bias)" else ", no bias") +
            (if (cells == 4) ", normalised per Bayer colour" else "")
        return MasterFlat(w, h, planes, same.size, how) to how
    }

    /** Divides [planes] (raw, before debayering) by [flat] in place; false if the sizes don't match. */
    fun applyFlat(planes: List<FloatArray>, width: Int, height: Int, flat: MasterFlat): Boolean {
        if (flat.width != width || flat.height != height || flat.planes.size != planes.size) return false
        for (c in planes.indices) {
            val p = planes[c]; val f = flat.planes[c]
            for (i in p.indices) { val v = f[i]; if (v >= MIN_FLAT) p[i] = p[i] / v }
        }
        return true
    }

    private fun median(a: FloatArray): Float {
        a.sort()
        val n = a.size
        return if (n % 2 == 1) a[n / 2] else (a[n / 2 - 1] + a[n / 2]) / 2
    }
}

/**
 * Dark scaling (Siril's dark optimisation): a dark taken at another exposure or temperature has
 * more or less dark current than the lights. Its hot and warm pixels are matched to the same pixels
 * in each light, and the dark current scaled by the factor that takes them out. The dark's level
 * (the camera's offset and mean dark current, the same everywhere) is subtracted as it is.
 */
class DarkModel private constructor(
    private val medians: List<FloatArray>, private val cfa: Boolean,
    /** Per plane: the warm pixels (indices) and their dark current above the dark's level. */
    private val hot: List<IntArray>, private val current: List<FloatArray>,
) {
    private fun level(c: Int, i: Int, w: Int) = if (cfa) medians[c][((i / w) % 2) * 2 + (i % w) % 2] else medians[c][0]

    /**
     * The factor that best removes this dark's warm pixels from [light] (same size): 1 for a dark
     * that fits, about 2 for a dark of half the exposure. 1 when there are too few warm pixels.
     */
    fun scaleFor(light: List<FloatArray>, w: Int, h: Int): Double {
        var num = 0.0; var den = 0.0
        val r = ArrayList<Double>(); val t = ArrayList<Double>()
        val step = if (cfa) 2 else 1
        val ring = FloatArray(8)
        for (c in light.indices) {
            val p = light[c]
            val idx = hot[c]; val cur = current[c]
            for (k in idx.indices) {
                val i = idx[k]; val x = i % w; val y = i / w
                if (x < step || y < step || x >= w - step || y >= h - step) continue
                // The light's own sky around the pixel: its same-colour neighbours.
                var n = 0
                for (dy in -step..step step step) for (dx in -step..step step step) if (dx != 0 || dy != 0) ring[n++] = p[(y + dy) * w + x + dx]
                ring.sort(0, n)
                val sky = (ring[3] + ring[4]) / 2.0
                r += p[i] - sky; t += cur[k].toDouble()
            }
        }
        if (r.size < MIN_WARM) return 1.0
        for (i in r.indices) { num += r[i] * t[i]; den += t[i] * t[i] }
        var k = if (den > 0) num / den else 1.0
        // Again without the pixels that don't fit (a star on a warm pixel, a cosmic ray).
        val res = r.indices.map { abs(r[it] - k * t[it]) }.sorted()
        val cut = maxOf(5 * res[res.size / 2] * 1.4826, 1e-6)
        num = 0.0; den = 0.0
        for (i in r.indices) if (abs(r[i] - k * t[i]) <= cut) { num += r[i] * t[i]; den += t[i] * t[i] }
        if (den > 0) k = num / den
        return k.coerceIn(0.0, 5.0)
    }

    /** Subtracts the dark, its dark current scaled by [k], from [light] in place. */
    fun subtract(light: List<FloatArray>, dark: List<FloatArray>, w: Int, k: Double) {
        val kf = k.toFloat()
        for (c in light.indices) {
            val p = light[c]; val q = dark[c]
            if (cfa) {
                val m = medians[c]
                for (i in p.indices) { val l = m[((i / w) % 2) * 2 + (i % w) % 2]; p[i] -= l + kf * (q[i] - l) }
            } else {
                val l = medians[c][0]
                for (i in p.indices) p[i] -= l + kf * (q[i] - l)
            }
        }
    }

    companion object {
        /** Warm pixels needed to measure the scale. */
        const val MIN_WARM = 30
        private const val MAX_WARM = 20_000

        fun of(dark: List<FloatArray>, w: Int, h: Int, cfa: Boolean): DarkModel {
            val phases = if (cfa) 4 else 1
            val medians = dark.map { p ->
                FloatArray(phases) { ph ->
                    val px = ph % 2; val py = ph / 2
                    val s = ArrayList<Float>()
                    val stride = if (cfa) 2 else 1
                    val skip = maxOf(1, (p.size / phases) / 200_000)
                    var n = 0
                    for (y in py until h step stride) for (x in px until w step stride) { if (n++ % skip == 0) s += p[y * w + x] }
                    s.sort(); s[s.size / 2]
                }
            }
            val hot = ArrayList<IntArray>(); val current = ArrayList<FloatArray>()
            for ((c, p) in dark.withIndex()) {
                val m = medians[c]
                fun lv(i: Int) = if (cfa) m[((i / w) % 2) * 2 + (i % w) % 2] else m[0]
                // Spread of the dark around its level, robustly.
                val sample = FloatArray(minOf(p.size, 100_000)) { j -> val i = (j.toLong() * p.size / minOf(p.size, 100_000)).toInt(); abs(p[i] - lv(i)) }
                sample.sort()
                val sigma = sample[sample.size / 2] * 1.4826f
                val thr = maxOf(6 * sigma, 1e-3f)
                val idx = ArrayList<Int>()
                for (i in p.indices) if (p[i] - lv(i) > thr) idx += i
                // The warmest, if there are very many.
                val chosen = if (idx.size > MAX_WARM) idx.sortedByDescending { p[it] - lv(it) }.take(MAX_WARM) else idx
                hot += chosen.toIntArray()
                current += FloatArray(chosen.size) { p[chosen[it]] - lv(chosen[it]) }
            }
            return DarkModel(medians, cfa, hot, current)
        }
    }
}
