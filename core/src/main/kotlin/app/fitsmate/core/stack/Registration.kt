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
