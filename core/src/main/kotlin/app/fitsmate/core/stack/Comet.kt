package app.fitsmate.core.stack

import app.fitsmate.core.FitsHeader
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The pieces of comet stacking that don't depend on how frames are stored: when each sub was
 * taken, finding the comet's motion against the stars, following its nucleus from sub to sub,
 * and outlining the comet (coma and tail) in a stack.
 *
 * The method is the one dedicated tools use (DeepSkyStacker's "comet and stars", PixInsight's
 * CometAlignment, Siril's comet registration): align on the stars, measure where the comet is in
 * each sub against time, shift every sub so the nucleus lines up, stack with rejection so the
 * star trails drop out, then put the sharp comet back onto the sharp star field. The difference is
 * that the comet is found automatically instead of being clicked on in the first and last sub.
 */
object Comet {

    /** Mid-exposure time of a sub in seconds, from DATE-OBS (plus half of EXPTIME), else from a time in its file name. */
    fun timeOf(header: FitsHeader?, name: String): Double? {
        val start = header?.string("DATE-OBS")?.let(::parseIso) ?: header?.string("DATE-BEG")?.let(::parseIso)
        if (start != null) return start + (header?.let { Stacker.exposureOf(it) } ?: 0.0) / 2
        return timeFromName(name)
    }

    private fun parseIso(s: String): Double? {
        val t = s.trim()
        runCatching { return OffsetDateTime.parse(t).toInstant().toEpochMilli() / 1000.0 }
        val local = t.removeSuffix("Z")
        runCatching { return LocalDateTime.parse(local).toInstant(ZoneOffset.UTC).toEpochMilli() / 1000.0 }
        runCatching { return LocalDateTime.parse(local, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss[.SSS]")).toInstant(ZoneOffset.UTC).toEpochMilli() / 1000.0 }
        return null
    }

    private val NAME_TIME = Regex("""(20\d{2})-?(\d{2})-?(\d{2})[-_T ]?(\d{2})[-:]?(\d{2})[-:]?(\d{2})""")

    /** A time like 20241012-190322 or 2024-10-12T19-03-22 in a file name (Seestar, Dwarf, ASIAIR names carry one). */
    fun timeFromName(name: String): Double? {
        val m = NAME_TIME.find(name) ?: return null
        val g = m.groupValues.drop(1).map { it.toInt() }
        return runCatching { LocalDateTime.of(g[0], g[1], g[2], g[3], g[4], g[5]).toInstant(ZoneOffset.UTC).toEpochMilli() / 1000.0 }.getOrNull()
    }

    /** Gaussian blur that ignores NaN pixels (their weight is left out). */
    fun smooth(a: FloatArray, w: Int, h: Int, sigma: Double): FloatArray {
        val r = max(1, (3 * sigma).toInt())
        val k = DoubleArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }
        val tmpV = FloatArray(w * h); val tmpW = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0.0; var ws = 0.0
            for (d in -r..r) {
                val xx = x + d
                if (xx < 0 || xx >= w) continue
                val v = a[y * w + xx]
                if (!v.isFinite()) continue
                s += k[d + r] * v; ws += k[d + r]
            }
            tmpV[y * w + x] = s.toFloat(); tmpW[y * w + x] = ws.toFloat()
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0.0; var ws = 0.0
            for (d in -r..r) {
                val yy = y + d
                if (yy < 0 || yy >= h) continue
                s += k[d + r] * tmpV[yy * w + x]; ws += k[d + r] * tmpW[yy * w + x]
            }
            out[y * w + x] = if (ws > 0.2) (s / ws).toFloat() else Float.NaN
        }
        return out
    }

    /** Median and MAD-based sigma of the finite values, sampled. */
    fun stats(a: FloatArray): Pair<Double, Double> {
        val step = max(1, a.size / 200_000)
        val s = ArrayList<Double>()
        var i = 0
        while (i < a.size) { val v = a[i]; if (v.isFinite()) s += v.toDouble(); i += step }
        if (s.isEmpty()) return 0.0 to 1.0
        s.sort()
        val med = s[s.size / 2]
        val dev = s.map { abs(it - med) }.sorted()
        return med to max(1e-9, 1.4826 * dev[dev.size / 2])
    }

    data class Peak(val x: Double, val y: Double, val value: Double)

    /** Local maxima of [a] above [floor], strongest first, at least [sep] pixels apart. */
    fun peaks(a: FloatArray, w: Int, h: Int, floor: Double, count: Int, sep: Double = 3.0): List<Peak> {
        val cand = ArrayList<Peak>()
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val v = a[y * w + x]
            if (!v.isFinite() || v <= floor) continue
            var isMax = true
            loop@ for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val u = a[(y + dy) * w + x + dx]
                if (u.isFinite() && u > v) { isMax = false; break@loop }
            }
            if (isMax) cand += refine(a, w, h, x, y)
        }
        cand.sortByDescending { it.value }
        val out = ArrayList<Peak>()
        for (p in cand) {
            if (out.any { hypot(it.x - p.x, it.y - p.y) < sep }) continue
            out += p
            if (out.size >= count) break
        }
        return out
    }

    /** Sub-pixel position of the maximum at ([x], [y]) from a parabola through its neighbours. */
    private fun refine(a: FloatArray, w: Int, h: Int, x: Int, y: Int): Peak {
        val c = a[y * w + x].toDouble()
        fun at(xx: Int, yy: Int) = a[yy.coerceIn(0, h - 1) * w + xx.coerceIn(0, w - 1)].toDouble().takeIf { it.isFinite() } ?: c
        val l = at(x - 1, y); val r = at(x + 1, y); val u = at(x, y - 1); val d = at(x, y + 1)
        val dx = (l - r) / (2 * (l - 2 * c + r)).let { if (it == 0.0) 1e9 else it }
        val dy = (u - d) / (2 * (u - 2 * c + d)).let { if (it == 0.0) 1e9 else it }
        return Peak(x + dx.coerceIn(-0.5, 0.5), y + dy.coerceIn(-0.5, 0.5), c)
    }

    /**
     * Where the comet was early and late in the session, from the difference of the early and late
     * star-aligned medians: the stars cancel and the comet leaves a bright spot where it was early
     * and a dark one where it was late. Returns (early, late, strength in noise sigmas).
     */
    fun findMotion(early: FloatArray, late: FloatArray, w: Int, h: Int, minMove: Double = 2.0): Triple<Peak, Peak, Double>? {
        val d = FloatArray(w * h) { i -> val a = early[i]; val b = late[i]; if (a.isFinite() && b.isFinite()) a - b else Float.NaN }
        val s = smooth(d, w, h, 1.5)
        val (med, sigma) = stats(s)
        for (i in s.indices) if (s[i].isFinite()) s[i] -= med.toFloat()
        val neg = FloatArray(s.size) { -s[it] }
        val pos = peaks(s, w, h, 5 * sigma, 15)
        val negs = peaks(neg, w, h, 5 * sigma, 15)
        val maxMove = 0.6 * min(w, h)
        var best: Triple<Peak, Peak, Double>? = null
        for (p in pos) for (q in negs) {
            val dist = hypot(p.x - q.x, p.y - q.y)
            if (dist < minMove || dist > maxMove) continue
            // The comet's early and late spots are about equally bright; a star that changed with
            // the seeing leaves a ring around itself instead.
            val ratio = max(p.value, q.value) / min(p.value, q.value)
            if (ratio > 3) continue
            val score = min(p.value, q.value) / sigma
            if (best == null || score > best.third) best = Triple(p, Peak(q.x, q.y, -q.value), score)
        }
        return best?.takeIf { it.third >= 8 }
    }

    /** The brightest smoothed point within [r] pixels of ([cx], [cy]) in [a], or null if it touches the window's edge. */
    fun nucleusNear(a: FloatArray, w: Int, h: Int, cx: Double, cy: Double, r: Int, sigma: Double = 1.5): Peak? {
        val pad = r + (3 * sigma).toInt() + 2
        val x0 = max(0, floor(cx).toInt() - pad); val y0 = max(0, floor(cy).toInt() - pad)
        val x1 = min(w, floor(cx).toInt() + pad + 1); val y1 = min(h, floor(cy).toInt() + pad + 1)
        if (x1 - x0 < 5 || y1 - y0 < 5) return null
        val sw = x1 - x0; val sh = y1 - y0
        val sub = FloatArray(sw * sh) { i -> a[(y0 + i / sw) * w + x0 + i % sw] }
        val s = smooth(sub, sw, sh, sigma)
        var best = -1; var bv = Float.NEGATIVE_INFINITY
        for (y in 0 until sh) for (x in 0 until sw) {
            if (hypot(x + x0 - cx, y + y0 - cy) > r) continue
            val v = s[y * sw + x]
            if (v.isFinite() && v > bv) { bv = v; best = y * sw + x }
        }
        if (best < 0) return null
        val bx = best % sw; val by = best / sw
        if (hypot(bx + x0 - cx, by + y0 - cy) > r - 1) return null
        val p = refine(s, sw, sh, bx, by)
        return Peak(p.x + x0, p.y + y0, p.value)
    }

    /** Straight-line fit v = a + b t with outliers clipped; returns (a, b, kept mask). */
    fun fitLine(t: DoubleArray, v: DoubleArray, use: BooleanArray, clip: Double = 2.5, floorSigma: Double = 0.3): Triple<Double, Double, BooleanArray> {
        val keep = use.copyOf()
        var a = 0.0; var b = 0.0
        repeat(5) {
            var n = 0; var st = 0.0; var sv = 0.0
            for (i in t.indices) if (keep[i]) { n++; st += t[i]; sv += v[i] }
            if (n == 0) return Triple(a, b, keep)
            val mt = st / n; val mv = sv / n
            var stt = 0.0; var stv = 0.0
            for (i in t.indices) if (keep[i]) { stt += (t[i] - mt) * (t[i] - mt); stv += (t[i] - mt) * (v[i] - mv) }
            b = if (stt > 0) stv / stt else 0.0
            a = mv - b * mt
            val res = t.indices.filter { keep[it] }.map { abs(v[it] - a - b * t[it]) }.sorted()
            val sigma = max(floorSigma, 1.4826 * (res.getOrNull(res.size / 2) ?: 0.0))
            var changed = false
            for (i in t.indices) if (use[i]) {
                val k = abs(v[i] - a - b * t[i]) <= clip * sigma
                if (k != keep[i]) { keep[i] = k; changed = true }
            }
            if (!changed) return Triple(a, b, keep)
        }
        return Triple(a, b, keep)
    }

    /**
     * The comet's pixels in a comet-aligned image: everything connected to the nucleus that stands
     * [k] sigma above the sky after smoothing, out to [maxR] pixels, grown by [grow] pixels.
     */
    fun region(lum: FloatArray, w: Int, h: Int, cx: Double, cy: Double, maxR: Double, k: Double = 2.5, grow: Int = 3): BooleanArray {
        val s = smooth(lum, w, h, 2.0)
        val (bg, sigma) = stats(s)
        val thr = bg + k * sigma
        val inside = BooleanArray(w * h)
        val sx = cx.toInt().coerceIn(0, w - 1); val sy = cy.toInt().coerceIn(0, h - 1)
        val queue = ArrayDeque<Int>()
        // Start from the brightest pixel next to the nucleus position.
        var start = sy * w + sx
        for (dy in -2..2) for (dx in -2..2) {
            val x = sx + dx; val y = sy + dy
            if (x in 0 until w && y in 0 until h && s[y * w + x].isFinite() && (!s[start].isFinite() || s[y * w + x] > s[start])) start = y * w + x
        }
        if (!(s[start] > thr)) return inside
        inside[start] = true; queue += start
        while (queue.isNotEmpty()) {
            val i = queue.removeFirst()
            val x = i % w; val y = i / w
            for ((dx, dy) in NEIGHBOURS) {
                val xx = x + dx; val yy = y + dy
                if (xx !in 0 until w || yy !in 0 until h) continue
                val j = yy * w + xx
                if (inside[j]) continue
                val v = s[j]
                if (!v.isFinite() || v <= thr || hypot(xx - cx, yy - cy) > maxR) continue
                inside[j] = true; queue += j
            }
        }
        return dilate(inside, w, h, grow)
    }

    private val NEIGHBOURS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

    fun dilate(m: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        if (r <= 0) return m
        val rows = BooleanArray(w * h)
        for (y in 0 until h) {
            var last = -10_000
            for (x in 0 until w) { if (m[y * w + x]) last = x; if (x - last <= r) rows[y * w + x] = true }
            last = 10_000
            for (x in w - 1 downTo 0) { if (m[y * w + x]) last = x; if (last - x <= r) rows[y * w + x] = true }
        }
        val out = BooleanArray(w * h)
        for (x in 0 until w) {
            var last = -10_000
            for (y in 0 until h) { if (rows[y * w + x]) last = y; if (y - last <= r) out[y * w + x] = true }
            last = 10_000
            for (y in h - 1 downTo 0) { if (rows[y * w + x]) last = y; if (last - y <= r) out[y * w + x] = true }
        }
        return out
    }

    /** Minimum (or maximum) over a (2r+1)-square window, done as two 1-D passes; NaN counts as missing. */
    fun rankFilter(a: FloatArray, w: Int, h: Int, r: Int, max: Boolean): FloatArray {
        fun better(x: Float, y: Float) = if (max) x > y else x < y
        val tmp = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var b = Float.NaN
            for (xx in max(0, x - r)..min(w - 1, x + r)) { val v = a[y * w + xx]; if (v.isFinite() && (b.isNaN() || better(v, b))) b = v }
            tmp[y * w + x] = b
        }
        val out = FloatArray(w * h)
        for (x in 0 until w) for (y in 0 until h) {
            var b = Float.NaN
            for (yy in max(0, y - r)..min(h - 1, y + r)) { val v = tmp[yy * w + x]; if (v.isFinite() && (b.isNaN() || better(v, b))) b = v }
            out[y * w + x] = b
        }
        return out
    }

    /**
     * The stars alone: what stands above a morphological opening of the image (which keeps
     * anything wider than [r] pixels, like a coma, sky glow or nebula), where that is clearly
     * above the noise. [exclude] marks pixels never to count as stars.
     */
    fun compactLight(planes: List<FloatArray>, lumC: Int, w: Int, h: Int, r: Int = 6, exclude: BooleanArray? = null): List<FloatArray> {
        val res = planes.map { p ->
            val s = smooth(p, w, h, 0.8)
            val open = rankFilter(rankFilter(s, w, h, r, max = false), w, h, r, max = true)
            FloatArray(p.size) { j -> val v = p[j]; val o = open[j]; if (v.isFinite() && o.isFinite()) v - o else 0f }
        }
        val sm = smooth(res[lumC], w, h, 1.0)
        val (med, sigma) = stats(sm)
        val mask = dilate(BooleanArray(w * h) { sm[it].isFinite() && sm[it] > med + 3 * sigma }, w, h, 2)
        return res.map { p -> FloatArray(p.size) { j -> if (mask[j] && (exclude == null || !exclude[j])) p[j] else 0f } }
    }

    /** Bilinear sample of [a] at ([x], [y]); NaN outside or next to a NaN. */
    fun sample(a: FloatArray, w: Int, h: Int, x: Double, y: Double): Float {
        val x0 = floor(x).toInt(); val y0 = floor(y).toInt()
        if (x0 < 0 || y0 < 0 || x0 >= w || y0 >= h) return Float.NaN
        val fx = x - x0; val fy = y - y0
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        if ((x0 + 1 >= w && fx > 1e-6) || (y0 + 1 >= h && fy > 1e-6)) return Float.NaN
        val a00 = a[y0 * w + x0]; val a10 = a[y0 * w + x1]; val a01 = a[y1 * w + x0]; val a11 = a[y1 * w + x1]
        return ((a00 * (1 - fx) + a10 * fx) * (1 - fy) + (a01 * (1 - fx) + a11 * fx) * fy).toFloat()
    }

    /** Elongation of the blob at ([cx], [cy]): ratio of the second-moment axes (1 is round). */
    fun elongation(a: FloatArray, w: Int, h: Int, cx: Double, cy: Double, r: Int): Double {
        var sw = 0.0; var sxx = 0.0; var syy = 0.0; var sxy = 0.0; var mx = 0.0; var my = 0.0
        val (bg, _) = stats(a)
        val pts = ArrayList<Triple<Int, Int, Double>>()
        for (y in (cy.toInt() - r)..(cy.toInt() + r)) for (x in (cx.toInt() - r)..(cx.toInt() + r)) {
            if (x !in 0 until w || y !in 0 until h || hypot(x - cx, y - cy) > r) continue
            val v = a[y * w + x] - bg
            if (v.isFinite() && v > 0) { pts += Triple(x, y, v); sw += v; mx += v * x; my += v * y }
        }
        if (sw <= 0) return 1.0
        mx /= sw; my /= sw
        for ((x, y, v) in pts) { sxx += v * (x - mx) * (x - mx); syy += v * (y - my) * (y - my); sxy += v * (x - mx) * (y - my) }
        sxx /= sw; syy /= sw; sxy /= sw
        val tr = sxx + syy; val det = sxx * syy - sxy * sxy
        val disc = sqrt(max(0.0, tr * tr / 4 - det))
        val l1 = tr / 2 + disc; val l2 = max(1e-9, tr / 2 - disc)
        return sqrt(l1 / l2)
    }
}

/**
 * What comet mode made. [cometOnly] is stacked on the nucleus with the stars taken out;
 * [starsOnly] is stacked on the stars with the comet taken out; the stack's own channels are the
 * two put together. When [found] is false the comet could not be followed and the stack is a
 * normal star-aligned one; [message] says why.
 */
data class CometOutput(
    val found: Boolean,
    val message: String,
    val cometOnly: List<FloatArray>?,
    val starsOnly: List<FloatArray>?,
    /** Nucleus position in the output image, pixels from the top-left. */
    val nucleusX: Double,
    val nucleusY: Double,
    /** Motion against the stars, NaN when the subs carry no times. */
    val pixelsPerHour: Double,
    /** Subs whose nucleus was measured and agreed with the fitted motion. */
    val tracked: Int,
    val angleDegrees: Double,
)
