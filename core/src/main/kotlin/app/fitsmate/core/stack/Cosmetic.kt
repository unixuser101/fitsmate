package app.fitsmate.core.stack

import kotlin.math.abs
import kotlin.math.max

/**
 * Cosmetic correction: hot and cold (dead) pixels in a sub, found without a dark, as Siril's
 * cosmetic correction does. Without it, the hot pixels of an undithered sensor (most Seestar and
 * DWARF sessions shoot no darks) drift across the sky with the field and stack into coloured
 * streaks ("walking noise") that rejection can't remove, since every sub has them.
 *
 * A pixel is hot when it stands more than [SIGMA] noise above its own colour's neighbours, and
 * alone: the pixels right next to it (other colours, on a colour sensor) are not raised with it.
 * A star, however sharp, lights its neighbours too, so stars are left alone. A hot pixel takes the
 * median of its same-colour neighbours.
 */
object Cosmetic {
    /** How far above (or below) its neighbours a pixel must be, in noise. */
    const val SIGMA = 5.0

    /** How much of its own excess a pixel's next-door neighbours may share and it still be a lone pixel. */
    private const val SHARED = 0.06

    class Fixed(val hot: Int, val cold: Int) {
        val total get() = hot + cold
    }

    /**
     * Corrects [plane] ([w]×[h]) in place. [cfa]: a raw Bayer mosaic, where each colour is
     * compared with its own colour two pixels away; else (mono, or one debayered colour) with the
     * pixels around it.
     */
    fun correct(plane: FloatArray, w: Int, h: Int, cfa: Boolean, sigma: Double = SIGMA): Fixed {
        val step = if (cfa) 2 else 1
        // Noise per colour (one value for mono), from same-colour pixels side by side.
        val phases = if (cfa) 4 else 1
        val noise = DoubleArray(phases) { k -> noiseOf(plane, w, h, step, k % 2, k / 2) }
        fun noiseAt(x: Int, y: Int) = if (cfa) noise[(y % 2) * 2 + x % 2] else noise[0]
        val margin = 2 * step
        if (w <= 2 * margin || h <= 2 * margin) return Fixed(0, 0)

        // Same-colour neighbours (the ring [step] away) and their median: the pixel's local sky.
        val ring = FloatArray(16)
        val near = FloatArray(8)
        fun ringOf(x: Int, y: Int): Int {
            var n = 0
            if (cfa) {
                for (dy in -2..2 step 2) for (dx in -2..2 step 2) if (dx != 0 || dy != 0) ring[n++] = plane[(y + dy) * w + x + dx]
            } else {
                // The ring two pixels out, past the pixels a star would light.
                for (dy in -2..2) for (dx in -2..2) if (abs(dx) == 2 || abs(dy) == 2) ring[n++] = plane[(y + dy) * w + x + dx]
            }
            return n
        }
        fun median(n: Int): Double { ring.sort(0, n); return if (n % 2 == 1) ring[n / 2].toDouble() else (ring[n / 2 - 1] + ring[n / 2]) / 2.0 }
        fun localSky(x: Int, y: Int) = median(ringOf(x, y))

        val fixes = ArrayList<Pair<Int, Float>>()
        var hot = 0; var cold = 0
        for (y in margin until h - margin) {
            val row = y * w
            for (x in margin until w - margin) {
                val v = plane[row + x]
                val s = noiseAt(x, y)
                if (s <= 0) continue
                // Quick test first: beyond every same-colour neighbour by a good part of the threshold.
                // (The second highest and lowest, so a hot pixel next to another is still caught.)
                var hi = Float.NEGATIVE_INFINITY; var hi1 = Float.NEGATIVE_INFINITY
                var lo = Float.POSITIVE_INFINITY; var lo1 = Float.POSITIVE_INFINITY
                for (dy in -step..step step step) for (dx in -step..step step step) {
                    if (dx == 0 && dy == 0) continue
                    val q = plane[row + dy * w + x + dx]
                    if (q > hi1) { hi = hi1; hi1 = q } else if (q > hi) hi = q
                    if (q < lo1) { lo = lo1; lo1 = q } else if (q < lo) lo = q
                }
                val quick = (sigma - 3) * s
                if (v - hi <= quick && lo - v <= quick) continue
                val sky = localSky(x, y)
                val e = v - sky
                if (abs(e) <= sigma * s) continue
                // Alone? The pixels right next to it, each against its own colour's local sky. The
                // median of the eight, so a second hot pixel next door doesn't hide this one.
                var k = 0
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx; val ny = y + dy
                    near[k++] = (plane[ny * w + nx] - if (cfa) localSky(nx, ny) else sky).toFloat()
                }
                near.sort()
                // The third brightest (or, for a dead pixel, darkest) of the eight: a star lights at
                // least the pixels beside its peak, however sharp, while up to two hot pixels nearby
                // are ignored.
                val shared = if (e > 0) near[5].toDouble() else near[2].toDouble()
                val sharedNoise = if (cfa) noise.average() else s
                val alone = if (e > 0) shared < SHARED * e + 0.7 * sharedNoise else shared > SHARED * e - 0.7 * sharedNoise
                if (!alone) continue
                if (e > 0) hot++ else cold++
                // Replace with the same-colour neighbours (the immediate ring for mono).
                var n = 0
                for (dy in -step..step step step) for (dx in -step..step step step) if (dx != 0 || dy != 0) ring[n++] = plane[row + dy * w + x + dx]
                fixes += (row + x) to median(n).toFloat()
            }
        }
        // Applied afterwards, so a fix never feeds into the test of the next pixel.
        for ((i, v) in fixes) plane[i] = v
        return Fixed(hot, cold)
    }

    /** Robust noise of one colour: the spread of differences between same-colour neighbours along rows. */
    private fun noiseOf(plane: FloatArray, w: Int, h: Int, step: Int, px: Int, py: Int): Double {
        val diffs = ArrayList<Float>()
        val rowStride = max(step, ((h / step) / 200) * step)
        val colStride = max(step, ((w / step) / 400) * step)
        var y = py
        while (y < h) {
            var x = px
            while (x + step < w) {
                diffs += abs(plane[y * w + x + step] - plane[y * w + x])
                x += colStride
            }
            y += rowStride
        }
        if (diffs.size < 20) return 0.0
        diffs.sort()
        // MAD of a difference of two pixels: σ√2 · 0.6745.
        return diffs[diffs.size / 2] / (0.6745 * 1.41421356)
    }
}
