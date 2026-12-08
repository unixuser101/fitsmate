package app.fitsmate.core.stack

import app.fitsmate.core.Fits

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
