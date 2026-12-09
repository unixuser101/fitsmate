package app.fitsmate.core.stack

import app.fitsmate.core.FrameAnalyzer.Star
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Affine map from reference coordinates to a frame's coordinates:
 * x' = a x + b y + tx, y' = c x + d y + ty. Built from similarities (shift, rotation, scale)
 * and mirror flips, since another telescope's sensor may be flipped.
 */
data class Transform(val a: Double, val b: Double, val c: Double, val d: Double, val tx: Double, val ty: Double) {
    fun x(x: Double, y: Double) = a * x + b * y + tx
    fun y(x: Double, y: Double) = c * x + d * y + ty
    private val det: Double get() = a * d - b * c
    /** Frame pixels per reference pixel. */
    val scale: Double get() = sqrt(abs(det))
    val mirrored: Boolean get() = det < 0
    val rotationDegrees: Double get() = Math.toDegrees(kotlin.math.atan2(c, a))

    /** This transform followed by [next]. */
    fun then(next: Transform) = Transform(
        next.a * a + next.b * c, next.a * b + next.b * d,
        next.c * a + next.d * c, next.c * b + next.d * d,
        next.a * tx + next.b * ty + next.tx, next.c * tx + next.d * ty + next.ty,
    )

    fun inverse(): Transform {
        val k = det
        val ia = d / k; val ib = -b / k; val ic = -c / k; val id = a / k
        return Transform(ia, ib, ic, id, -(ia * tx + ib * ty), -(ic * tx + id * ty))
    }

    companion object {
        val IDENTITY = Transform(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        val MIRROR_X = Transform(-1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

        /** Rotation and scale given as (a, b) = scale * (cos, sin), plus a shift. */
        fun similarity(a: Double, b: Double, tx: Double, ty: Double) = Transform(a, -b, b, a, tx, ty)
        fun scaling(s: Double) = Transform(s, 0.0, 0.0, s, 0.0, 0.0)

        /** Least-squares similarity from point pairs (reference -> frame). */
        fun fit(pairs: List<Pair<Star, Star>>): Transform? {
            val n = pairs.size
            if (n < 2) return null
            val mxr = pairs.sumOf { it.first.x } / n; val myr = pairs.sumOf { it.first.y } / n
            val mxt = pairs.sumOf { it.second.x } / n; val myt = pairs.sumOf { it.second.y } / n
            var sxx = 0.0; var sab = 0.0; var sba = 0.0
            for ((r, t) in pairs) {
                val xr = r.x - mxr; val yr = r.y - myr; val xt = t.x - mxt; val yt = t.y - myt
                sxx += xr * xr + yr * yr
                sab += xr * xt + yr * yt
                sba += xr * yt - yr * xt
            }
            if (sxx <= 0) return null
            val a = sab / sxx
            val b = sba / sxx
            return similarity(a, b, mxt - (a * mxr - b * myr), myt - (b * mxr + a * myr))
        }
    }
}

/**
 * Aligns a frame to the reference by matching star triangles (scale-, shift- and rotation-
 * invariant, so field rotation on an alt-az mount is fine), then a RANSAC similarity fit.
 */
object Registration {
    private data class Tri(val i: Int, val j: Int, val k: Int, val r1: Double, val r2: Double)

    /**
     * Every triangle of the stars, or with [neighbours] > 0 only triangles of each star and its
     * nearest neighbours. Local triangles keep false matches rare when many stars are used and
     * only part of the field is shared, as between mosaic panels.
     */
    private fun triangles(s: List<Star>, neighbours: Int = 0): List<Tri> {
        val triples = LinkedHashSet<Triple<Int, Int, Int>>()
        if (neighbours <= 0) {
            for (i in s.indices) for (j in i + 1 until s.size) for (k in j + 1 until s.size) triples += Triple(i, j, k)
        } else {
            for (i in s.indices) {
                val near = s.indices.filter { it != i }.sortedBy { hypot(s[it].x - s[i].x, s[it].y - s[i].y) }.take(neighbours)
                for (a in near.indices) for (b in a + 1 until near.size) {
                    val t = listOf(i, near[a], near[b]).sorted()
                    triples += Triple(t[0], t[1], t[2])
                }
            }
        }
        val out = ArrayList<Tri>()
        for ((i, j, k) in triples) {
            // Order the vertices by the opposite side so matching triangles list them in the same order.
            val dij = hypot(s[i].x - s[j].x, s[i].y - s[j].y)
            val djk = hypot(s[j].x - s[k].x, s[j].y - s[k].y)
            val dik = hypot(s[i].x - s[k].x, s[i].y - s[k].y)
            val sides = listOf(djk to i, dik to j, dij to k).sortedBy { it.first }
            val c = sides[2].first
            if (c < 10) continue
            if (sides[0].first / c < 0.15) continue // too flat to be reliable
            out += Tri(sides[0].second, sides[1].second, sides[2].second, sides[0].first / c, sides[1].first / c)
        }
        return out
    }

    /**
     * Finds the transform from [ref] star positions to [frame] star positions, with the number
     * of stars that agree. [scales] bounds the pixel-scale ratio (wide for another telescope) and
     * [allowMirror] also tries a flipped sensor.
     */
    fun align(
        ref: List<Star>,
        frame: List<Star>,
        tolerancePx: Double = 1.5,
        seed: Int = 7,
        maxStars: Int = 25,
        scales: ClosedFloatingPointRange<Double> = 0.95..1.05,
        allowMirror: Boolean = false,
    ): Pair<Transform, Int>? {
        val r = ref.take(maxStars)
        val f = frame.take(maxStars)
        if (r.size < 4 || f.size < 4) return null
        val local = maxStars > 30
        val rt = triangles(r, if (local) 6 else 0).sortedBy { it.r1 }
        val ft = triangles(f, if (local) 6 else 0)
        val votes = Array(r.size) { IntArray(f.size) }
        for (t in ft) {
            // Binary search the reference triangles with a similar first ratio.
            var lo = 0; var hi = rt.size
            while (lo < hi) { val m = (lo + hi) / 2; if (rt[m].r1 < t.r1 - 0.008) lo = m + 1 else hi = m }
            var idx = lo
            while (idx < rt.size && rt[idx].r1 <= t.r1 + 0.008) {
                val q = rt[idx]
                if (abs(q.r2 - t.r2) < 0.008) {
                    votes[q.i][t.i]++; votes[q.j][t.j]++; votes[q.k][t.k]++
                }
                idx++
            }
        }
        val pairs = ArrayList<Pair<Star, Star>>()
        for (i in r.indices) {
            val j = votes[i].indices.maxByOrNull { votes[i][it] } ?: continue
            if (votes[i][j] >= 2) pairs += r[i] to f[j]
        }
        if (pairs.size < 3) return null
        // Side-ratio triangles match whether or not the sensor is flipped, so the pairs above
        // hold either way; fit both handednesses and keep the better one.
        val flips = if (allowMirror) listOf(false, true) else listOf(false)
        var best: Pair<Transform, Int>? = null
        for (flip in flips) {
            fun m(s: Star) = if (flip) Star(-s.x, s.y, s.flux) else s
            val fp = pairs.map { it.first to m(it.second) }
            val fr = frame.map { m(it) }
            val res = ransac(fp, ref, fr, tolerancePx, seed, scales) ?: continue
            val t = if (flip) res.first.then(Transform.MIRROR_X) else res.first
            if (best == null || res.second > best.second) best = t to res.second
        }
        return best
    }

    private fun ransac(
        pairs: List<Pair<Star, Star>>, ref: List<Star>, frame: List<Star>,
        tolerancePx: Double, seed: Int, scales: ClosedFloatingPointRange<Double>,
    ): Pair<Transform, Int>? {
        val rnd = Random(seed)
        var best: Transform? = null
        var bestInliers = emptyList<Pair<Star, Star>>()
        repeat(300) {
            val p1 = pairs[rnd.nextInt(pairs.size)]
            val p2 = pairs[rnd.nextInt(pairs.size)]
            if (p1 === p2) return@repeat
            val t = Transform.fit(listOf(p1, p2)) ?: return@repeat
            if (t.scale !in scales) return@repeat
            val inl = pairs.filter { (a, b) -> hypot(t.x(a.x, a.y) - b.x, t.y(a.x, a.y) - b.y) < tolerancePx }
            if (inl.size > bestInliers.size) { bestInliers = inl; best = t }
        }
        if (best == null || bestInliers.size < 4) return null
        // Refine on all stars that agree, not just the voted pairs.
        val t0 = Transform.fit(bestInliers) ?: return null
        val all = ref.mapNotNull { a ->
            val px = t0.x(a.x, a.y); val py = t0.y(a.x, a.y)
            frame.minByOrNull { hypot(it.x - px, it.y - py) }?.takeIf { hypot(it.x - px, it.y - py) < tolerancePx }?.let { a to it }
        }
        val t1 = Transform.fit(all) ?: t0
        return t1 to all.size
    }
}

/**
 * Lens distortion between a sub and its reference, as Siril's polynomial registration: what a
 * rotation, scale and shift leave over, a smooth polynomial shift of each frame pixel. Wide fields
 * need it, above all on an alt-az mount, where the sky turns in the frame: a star near the edge then
 * sits in a differently distorted part of the lens in each sub, and comes out doubled or smeared.
 *
 * [shift] gives the correction at a frame position (the sub's half-size star coordinates): add it
 * to where the similarity transform puts a reference pixel to find it in the sub.
 */
class Distortion private constructor(
    private val cx: Double, private val cy: Double, private val s: Double, private val degree: Int,
    private val px: DoubleArray, private val py: DoubleArray,
    /** Star residuals, in pixels, before and after the correction. */
    val rmsBefore: Double, val rmsAfter: Double, val stars: Int,
    /** Largest correction anywhere in the frame, in pixels. */
    val largest: Double,
) {
    /** Adds the correction for frame position [x], [y] to [out] (x, y). */
    fun apply(x: Double, y: Double, out: DoubleArray) {
        val u = (x - cx) / s; val v = (y - cy) / s
        var dx = 0.0; var dy = 0.0; var k = 0
        var ui = 1.0
        for (i in 0..degree) {
            var vj = 1.0
            for (j in 0..degree - i) { val t = ui * vj; dx += px[k] * t; dy += py[k] * t; k++; vj *= v }
            ui *= u
        }
        out[0] = x + dx; out[1] = y + dy
    }

    companion object {
        /** The fewest matched stars to fit a distortion on. */
        const val MIN_STARS = 30

        /**
         * Fits the distortion left after [t] maps [ref] stars onto [frame] stars ([w]×[h] frame).
         * Null when there are too few stars, or the correction doesn't clearly help: the frames
         * then just use [t].
         */
        fun fit(ref: List<Star>, frame: List<Star>, t: Transform, w: Int, h: Int, tolerancePx: Double = 3.0): Distortion? {
            val pairs = ref.mapNotNull { a ->
                val px = t.x(a.x, a.y); val py = t.y(a.x, a.y)
                val b = frame.minByOrNull { hypot(it.x - px, it.y - py) } ?: return@mapNotNull null
                if (hypot(b.x - px, b.y - py) < tolerancePx) Triple(px, py, b) else null
            }
            if (pairs.size < MIN_STARS) return null
            val before = sqrt(pairs.sumOf { (x, y, b) -> (b.x - x) * (b.x - x) + (b.y - y) * (b.y - y) } / pairs.size)
            // Below a tenth of a pixel there is nothing worth correcting.
            if (before < 0.1) return null
            val cx = w / 2.0; val cy = h / 2.0; val s = maxOf(w, h) / 2.0
            // Degree 3 where there are stars enough, else 2.
            for (degree in (if (pairs.size >= 60) listOf(3, 2) else listOf(2))) {
                var use = pairs
                var model: Distortion? = null
                repeat(2) {
                    val m = fitWith(use, cx, cy, s, degree, before) ?: return@repeat
                    model = m
                    // Drop mismatched stars (beyond 3× the fit's spread) and fit again.
                    val res = use.map { (x, y, b) -> val o = DoubleArray(2); m.apply(x, y, o); hypot(b.x - o[0], b.y - o[1]) }
                    val cut = maxOf(3 * m.rmsAfter, 0.3)
                    val kept = use.filterIndexed { i, _ -> res[i] <= cut }
                    if (kept.size == use.size || kept.size < MIN_STARS) return@repeat
                    use = kept
                }
                val m = model ?: continue
                // Worth it, and tame: a clear gain, and no wild swings at the frame's edges, where
                // a polynomial can run away from the stars that hold it.
                if (m.rmsAfter < 0.75 * before && m.largest < 6.0) return m
            }
            return null
        }

        private fun fitWith(pairs: List<Triple<Double, Double, Star>>, cx: Double, cy: Double, s: Double, degree: Int, before: Double): Distortion? {
            val m = (degree + 1) * (degree + 2) / 2
            if (pairs.size < 2 * m) return null
            val ax = Array(m) { DoubleArray(m + 1) }; val ay = Array(m) { DoubleArray(m + 1) }
            val row = DoubleArray(m)
            for ((x, y, b) in pairs) {
                val u = (x - cx) / s; val v = (y - cy) / s
                var k = 0; var ui = 1.0
                for (i in 0..degree) { var vj = 1.0; for (j in 0..degree - i) { row[k++] = ui * vj; vj *= v }; ui *= u }
                for (r in 0 until m) {
                    for (c in 0 until m) { ax[r][c] += row[r] * row[c]; ay[r][c] += row[r] * row[c] }
                    ax[r][m] += row[r] * (b.x - x); ay[r][m] += row[r] * (b.y - y)
                }
            }
            val px = solve(ax, m) ?: return null
            val py = solve(ay, m) ?: return null
            val probe = Distortion(cx, cy, s, degree, px, py, before, 0.0, pairs.size, 0.0)
            val o = DoubleArray(2)
            val after = sqrt(pairs.sumOf { (x, y, b) -> probe.apply(x, y, o); (b.x - o[0]) * (b.x - o[0]) + (b.y - o[1]) * (b.y - o[1]) } / pairs.size)
            var largest = 0.0
            for (gy in 0..10) for (gx in 0..10) {
                val x = gx / 10.0 * 2 * cx; val y = gy / 10.0 * 2 * cy
                probe.apply(x, y, o)
                largest = maxOf(largest, hypot(o[0] - x, o[1] - y))
            }
            return Distortion(cx, cy, s, degree, px, py, before, after, pairs.size, largest)
        }

        private fun solve(a: Array<DoubleArray>, m: Int): DoubleArray? {
            for (col in 0 until m) {
                val piv = (col until m).maxBy { abs(a[it][col]) }
                if (abs(a[piv][col]) < 1e-12) return null
                val t = a[col]; a[col] = a[piv]; a[piv] = t
                for (r in 0 until m) if (r != col) {
                    val f = a[r][col] / a[col][col]
                    if (f != 0.0) for (c in col..m) a[r][c] -= f * a[col][c]
                }
            }
            return DoubleArray(m) { a[it][m] / a[it][it] }
        }
    }
}
