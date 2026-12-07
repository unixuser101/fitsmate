package app.fitsmate.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Per-frame numbers for judging a sub in a stack sequence. FWHM is in original sensor pixels. */
data class FrameMetrics(
    val stars: Int,
    val fwhm: Double,
    /** Median semiminor/semimajor axis ratio: 1 = round, lower = trailed or shaken. */
    val roundness: Double,
    val background: Double,
    val noise: Double,
    /** Median star flux above background; drops with haze or thin cloud. */
    val flux: Double,
)

/**
 * Star and background metrics for one frame:
 * 1. luminance plane (green / debayered, see [Fits.readLuminance]);
 * 2. background mesh of sigma-clipped medians per box, bilinearly interpolated, and the sky noise
 *    as the median of the boxes' clipped standard deviations;
 * 3. stars = connected regions above [thresholdSigma] x noise with at least [minArea] pixels,
 *    skipping saturated or very large (nebula, galaxy) regions;
 * 4. per star, intensity-weighted second moments give FWHM and the axis ratio b/a;
 * 5. medians across stars.
 */
class FrameAnalyzer(
    private val box: Int = 32,
    private val thresholdSigma: Double = 8.0,
    private val minArea: Int = 5,
    private val maxArea: Int = 2500,
    private val apertureRadius: Int = 6,
) {
    fun analyze(lum: Fits.Luminance): FrameMetrics {
        val w = lum.width
        val h = lum.height
        val img = lum.data
        val (bgMap, noise) = background(img, w, h)
        val sub = FloatArray(w * h) { img[it] - bgMap[it] }
        val thr = (thresholdSigma * noise).toFloat()
        val satLimit = 0.9 * lum.saturation
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val fwhms = ArrayList<Double>()
        val ratios = ArrayList<Double>()
        val fluxes = ArrayList<Double>()

        for (start in 0 until w * h) {
            if (seen[start] || sub[start] <= thr) continue
            // Flood-fill the region above threshold (8-connected).
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var area = 0
            var peakIdx = start
            var saturated = false
            var touchesEdge = false
            while (sp > 0) {
                val p = stack[--sp]
                area++
                if (sub[p] > sub[peakIdx]) peakIdx = p
                if (img[p] >= satLimit) saturated = true
                val px = p % w
                val py = p / w
                if (px == 0 || py == 0 || px == w - 1 || py == h - 1) touchesEdge = true
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = px + dx
                    val ny = py + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val q = ny * w + nx
                    if (!seen[q] && sub[q] > thr) { seen[q] = true; stack[sp++] = q }
                }
            }
            if (area < minArea || area > maxArea || saturated || touchesEdge) continue
            measure(sub, w, h, peakIdx % w, peakIdx / w)?.let { (f, r, flux) ->
                fwhms += f * lum.scale; ratios += r; fluxes += flux
            }
        }
        // The map is smooth, so a strided sample gives the same median without boxing millions of values.
        val stride = max(1, bgMap.size / 100_000)
        val bgMedian = median(List((bgMap.size + stride - 1) / stride) { bgMap[it * stride].toDouble() })
        return FrameMetrics(
            stars = fwhms.size,
            fwhm = if (fwhms.isEmpty()) Double.NaN else median(fwhms),
            roundness = if (ratios.isEmpty()) Double.NaN else median(ratios),
            background = bgMedian,
            noise = noise,
            flux = if (fluxes.isEmpty()) 0.0 else median(fluxes),
        )
    }

    /** Returns (FWHM in analysed pixels, b/a, flux) from moments in a circular aperture, or null. */
    private fun measure(sub: FloatArray, w: Int, h: Int, cx0: Int, cy0: Int): Triple<Double, Double, Double>? {
        val r = apertureRadius
        if (cx0 < r || cy0 < r || cx0 >= w - r || cy0 >= h - r) return null
        var sum = 0.0; var sx = 0.0; var sy = 0.0
        for (dy in -r..r) for (dx in -r..r) {
            if (dx * dx + dy * dy > r * r) continue
            val v = sub[(cy0 + dy) * w + cx0 + dx].toDouble()
            if (v <= 0) continue
            sum += v; sx += v * dx; sy += v * dy
        }
        if (sum <= 0) return null
        val mx = sx / sum
        val my = sy / sum
        var mxx = 0.0; var myy = 0.0; var mxy = 0.0
        for (dy in -r..r) for (dx in -r..r) {
            if (dx * dx + dy * dy > r * r) continue
            val v = sub[(cy0 + dy) * w + cx0 + dx].toDouble()
            if (v <= 0) continue
            val ddx = dx - mx; val ddy = dy - my
            mxx += v * ddx * ddx; myy += v * ddy * ddy; mxy += v * ddx * ddy
        }
        mxx /= sum; myy /= sum; mxy /= sum
        val tr = (mxx + myy) / 2
        val det = sqrt(((mxx - myy) / 2).let { it * it } + mxy * mxy)
        val l1 = tr + det
        val l2 = tr - det
        if (l2 <= 0 || l1 <= 0) return null
        val sigma = sqrt((l1 + l2) / 2)
        return Triple(2.3548 * sigma, sqrt(l2 / l1), sum)
    }

    data class Star(val x: Double, val y: Double, val flux: Double)

    /** Star centroids (brightest first) for alignment; same detection as [analyze]. */
    fun findStars(img: FloatArray, w: Int, h: Int, saturation: Double, max: Int = 60): List<Star> {
        val (bgMap, noise) = background(img, w, h)
        val sub = FloatArray(w * h) { img[it] - bgMap[it] }
        val thr = (thresholdSigma * noise).toFloat()
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val out = ArrayList<Star>()
        for (start in 0 until w * h) {
            if (seen[start] || !(sub[start] > thr)) continue
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var area = 0
            var sum = 0.0; var sx = 0.0; var sy = 0.0
            var saturated = false
            var edge = false
            while (sp > 0) {
                val p = stack[--sp]
                area++
                val px = p % w; val py = p / w
                val v = sub[p].toDouble()
                sum += v; sx += v * px; sy += v * py
                if (img[p] >= 0.9 * saturation) saturated = true
                if (px <= 1 || py <= 1 || px >= w - 2 || py >= h - 2) edge = true
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = px + dx; val ny = py + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val q = ny * w + nx
                    if (!seen[q] && sub[q] > thr) { seen[q] = true; stack[sp++] = q }
                }
            }
            // Stars cut off by the frame edge have biased centroids, which matters most when
            // only a strip of the field overlaps (mosaic panels).
            if (area < minArea || area > maxArea || sum <= 0 || edge) continue
            // Saturated stars still align well, so keep them here.
            out += Star(sx / sum, sy / sum, sum)
        }
        return out.sortedByDescending { it.flux }.take(max)
    }

    /** Background map and global sky noise from sigma-clipped box statistics. */
    fun background(img: FloatArray, w: Int, h: Int): Pair<FloatArray, Double> {
        val nx = max(1, w / box)
        val ny = max(1, h / box)
        val med = DoubleArray(nx * ny)
        val std = ArrayList<Double>()
        for (by in 0 until ny) for (bx in 0 until nx) {
            val x0 = bx * w / nx; val x1 = (bx + 1) * w / nx
            val y0 = by * h / ny; val y1 = (by + 1) * h / ny
            val vals = DoubleArray((x1 - x0) * (y1 - y0))
            var k = 0
            for (y in y0 until y1) for (x in x0 until x1) vals[k++] = img[y * w + x].toDouble()
            val (m, s) = sigmaClip(vals)
            med[by * nx + bx] = m
            std += s
        }
        // Smooth the mesh with a 3x3 median so a bright star or galaxy in one box doesn't dent it.
        val smooth = DoubleArray(nx * ny) { i ->
            val bx = i % nx; val by = i / nx
            val n = ArrayList<Double>(9)
            for (dy in -1..1) for (dx in -1..1) {
                val x = bx + dx; val y = by + dy
                if (x in 0 until nx && y in 0 until ny) n += med[y * nx + x]
            }
            median(n)
        }
        val map = FloatArray(w * h)
        for (y in 0 until h) {
            val fy = ((y + 0.5) / h * ny - 0.5).coerceIn(0.0, (ny - 1).toDouble())
            val y0 = fy.toInt(); val y1 = min(y0 + 1, ny - 1); val ty = fy - y0
            for (x in 0 until w) {
                val fx = ((x + 0.5) / w * nx - 0.5).coerceIn(0.0, (nx - 1).toDouble())
                val x0 = fx.toInt(); val x1 = min(x0 + 1, nx - 1); val tx = fx - x0
                val top = smooth[y0 * nx + x0] * (1 - tx) + smooth[y0 * nx + x1] * tx
                val bot = smooth[y1 * nx + x0] * (1 - tx) + smooth[y1 * nx + x1] * tx
                map[y * w + x] = (top * (1 - ty) + bot * ty).toFloat()
            }
        }
        return map to median(std).coerceAtLeast(1e-6)
    }

    companion object {
        /**
         * 3-sigma clipped median and standard deviation, 5 iterations at most. Sorts once; each
         * clipping pass then just narrows a window of the sorted values (no copies or boxing).
         * [values] is reordered.
         */
        fun sigmaClip(values: DoubleArray, sigma: Double = 3.0): Pair<Double, Double> {
            var n = 0
            for (v in values) if (v.isFinite()) values[n++] = v
            if (n == 0) return 0.0 to 0.0
            java.util.Arrays.sort(values, 0, n)
            var lo = 0
            var hi = n // window [lo, hi)
            var m = 0.0; var s = 0.0
            repeat(5) {
                val k = hi - lo
                if (k == 0) return m to s
                m = if (k % 2 == 1) values[lo + k / 2] else (values[lo + k / 2 - 1] + values[lo + k / 2]) / 2
                var sum = 0.0
                for (i in lo until hi) sum += values[i]
                val mean = sum / k
                var sq = 0.0
                for (i in lo until hi) { val d = values[i] - mean; sq += d * d }
                s = sqrt(sq / k)
                var nlo = lo; var nhi = hi
                while (nlo < nhi && values[nlo] < m - sigma * s) nlo++
                while (nhi > nlo && values[nhi - 1] > m + sigma * s) nhi--
                if (nlo == lo && nhi == hi) return m to s
                lo = nlo; hi = nhi
            }
            return m to s
        }

        fun median(v: List<Double>): Double {
            val f = v.filter { it.isFinite() }.sorted()
            if (f.isEmpty()) return Double.NaN
            return if (f.size % 2 == 1) f[f.size / 2] else (f[f.size / 2 - 1] + f[f.size / 2]) / 2
        }
    }
}

/**
 * Flags outlier frames in a sequence with modified z-scores, z = 0.6745 (x - median) / MAD,
 * which a few terrible frames cannot drag around the way a mean and standard deviation can.
 */
object SequenceFlagger {
    data class Thresholds(
        val fwhmZ: Double = 3.0,
        val roundnessMin: Double = 0.75,
        val roundnessZ: Double = 3.0,
        val backgroundZ: Double = 3.5,
        val starsZ: Double = 3.0,
        val starsFraction: Double = 0.65,
        /** Background is compared with a rolling median of this many frames, so a slow rise
         *  (moonrise, meridian flip, dawn) isn't flagged, only sudden jumps. */
        val backgroundWindow: Int = 11,
        /** Below this many measured frames, only the absolute rules (roundness, star fraction) apply. */
        val minFramesForZ: Int = 8,
    )

    /** How strict the flagging is. Medium is the default; the numbers are the thresholds above. */
    enum class Strictness(val label: String, val thresholds: Thresholds, val describe: String) {
        GENTLE("Gentle", Thresholds(fwhmZ = 5.0, roundnessMin = 0.6, roundnessZ = 5.0, backgroundZ = 6.0, starsZ = 5.0, starsFraction = 0.4),
            "Only clear failures: FWHM z over 5, b/a under 0.60, sky z over 6, under 40% of the usual stars."),
        MEDIUM("Medium", Thresholds(),
            "FWHM z over 3, b/a under 0.75, sky z over 3.5, star z under -3 or under 65% of the usual stars."),
        RUTHLESS("Ruthless", Thresholds(fwhmZ = 2.0, roundnessMin = 0.85, roundnessZ = 2.0, backgroundZ = 2.5, starsZ = 2.0, starsFraction = 0.8),
            "Keeps only the best: FWHM z over 2, b/a under 0.85, sky z over 2.5, star z under -2 or under 80% of the usual stars."),
    }

    data class Result(val reasons: Map<String, List<String>>, val medianFwhm: Double, val medianStars: Double, val medianRoundness: Double)

    fun modifiedZ(values: List<Double>): List<Double> {
        val med = FrameAnalyzer.median(values)
        val mad = FrameAnalyzer.median(values.map { abs(it - med) })
        return values.map { if (!it.isFinite() || !mad.isFinite() || mad <= 0) 0.0 else 0.6745 * (it - med) / mad }
    }

    /** [frames] in capture order: key (e.g. path) to metrics. */
    fun flag(frames: List<Pair<String, FrameMetrics>>, t: Thresholds = Thresholds()): Result {
        val reasons = LinkedHashMap<String, MutableList<String>>()
        fun add(key: String, why: String) = reasons.getOrPut(key) { ArrayList() }.add(why)
        val keys = frames.map { it.first }
        val m = frames.map { it.second }
        val useZ = frames.size >= t.minFramesForZ
        val medStars = FrameAnalyzer.median(m.map { it.stars.toDouble() })

        // Frames with no measurable stars are bad outright (cloud, cap on, lost tracking).
        m.forEachIndexed { i, f -> if (f.stars == 0 || f.fwhm.isNaN()) add(keys[i], "no measurable stars") }

        val fwhmZ = modifiedZ(m.map { it.fwhm })
        val roundZ = modifiedZ(m.map { 1 - it.roundness }) // eccentricity-like: higher = worse
        val starsZ = modifiedZ(m.map { it.stars.toDouble() })
        // Background: residual from a rolling median, then modified z of the residuals.
        val bg = m.map { it.background }
        val half = t.backgroundWindow / 2
        val resid = bg.indices.map { i -> bg[i] - FrameAnalyzer.median(bg.subList(max(0, i - half), min(bg.size, i + half + 1))) }
        val bgZ = modifiedZ(resid)

        m.forEachIndexed { i, f ->
            if (f.stars == 0) return@forEachIndexed
            if (useZ && fwhmZ[i] > t.fwhmZ) add(keys[i], "blurred: FWHM %.2f px (z=%.1f)".format(f.fwhm, fwhmZ[i]))
            if (f.roundness < t.roundnessMin) add(keys[i], "elongated stars: b/a %.2f".format(f.roundness))
            else if (useZ && roundZ[i] > t.roundnessZ) add(keys[i], "less round than the rest: b/a %.2f (z=%.1f)".format(f.roundness, roundZ[i]))
            if (useZ && bgZ[i] > t.backgroundZ) add(keys[i], "bright sky: background %.0f (z=%.1f)".format(f.background, bgZ[i]))
            if (useZ && starsZ[i] < -t.starsZ) add(keys[i], "few stars: %d (z=%.1f)".format(f.stars, starsZ[i]))
            else if (medStars > 0 && f.stars < t.starsFraction * medStars) add(keys[i], "few stars: %d of a typical %.0f".format(f.stars, medStars))
        }
        return Result(reasons, FrameAnalyzer.median(m.map { it.fwhm }), medStars, FrameAnalyzer.median(m.map { it.roundness }))
    }

    /** One row per frame, for spreadsheets or Siril/PixInsight comparisons. */
    fun csv(frames: List<Pair<String, FrameMetrics>>, result: Result): String = buildString {
        fun q(text: String) = "\"" + text.replace("\"", "\"\"") + "\""
        appendLine("file,stars,fwhm_px,roundness_b_over_a,background,noise,median_flux,flagged,reasons")
        for ((k, f) in frames) {
            val r = result.reasons[k].orEmpty()
            appendLine(
                listOf(
                    q(k.substringAfterLast('/')), f.stars.toString(),
                    "%.3f".format(java.util.Locale.US, f.fwhm), "%.3f".format(java.util.Locale.US, f.roundness),
                    "%.1f".format(java.util.Locale.US, f.background), "%.2f".format(java.util.Locale.US, f.noise),
                    "%.1f".format(java.util.Locale.US, f.flux), if (r.isEmpty()) "no" else "yes", q(r.joinToString("; ")),
                ).joinToString(","),
            )
        }
    }
}
