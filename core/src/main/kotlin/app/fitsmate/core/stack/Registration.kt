package app.fitsmate.core.stack

import app.fitsmate.core.FrameAnalyzer.Star
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.random.Random

/** Similarity transform mapping reference coordinates to a frame's coordinates. */
data class Transform(val a: Double, val b: Double, val tx: Double, val ty: Double) {
    fun x(x: Double, y: Double) = a * x - b * y + tx
    fun y(x: Double, y: Double) = b * x + a * y + ty
    val scale: Double get() = hypot(a, b)
    val rotationDegrees: Double get() = Math.toDegrees(kotlin.math.atan2(b, a))

    companion object {
        val IDENTITY = Transform(1.0, 0.0, 0.0, 0.0)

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
            return Transform(a, b, mxt - (a * mxr - b * myr), myt - (b * mxr + a * myr))
        }
    }
}

/**
 * Aligns a frame to the reference by matching star triangles (scale-, shift- and rotation-
 * invariant, so field rotation on an alt-az mount is fine), then a RANSAC similarity fit.
 */
object Registration {
    private data class Tri(val i: Int, val j: Int, val k: Int, val r1: Double, val r2: Double)

    private fun triangles(s: List<Star>): List<Tri> {
        val out = ArrayList<Tri>()
        for (i in s.indices) for (j in i + 1 until s.size) for (k in j + 1 until s.size) {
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

    fun align(ref: List<Star>, frame: List<Star>, tolerancePx: Double = 1.5, seed: Int = 7): Pair<Transform, Int>? {
        val r = ref.take(25)
        val f = frame.take(25)
        if (r.size < 4 || f.size < 4) return null
        val rt = triangles(r).sortedBy { it.r1 }
        val ft = triangles(f)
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
        val rnd = Random(seed)
        var best: Transform? = null
        var bestInliers = emptyList<Pair<Star, Star>>()
        repeat(300) {
            val p1 = pairs[rnd.nextInt(pairs.size)]
            val p2 = pairs[rnd.nextInt(pairs.size)]
            if (p1 === p2) return@repeat
            val t = Transform.fit(listOf(p1, p2)) ?: return@repeat
            if (abs(t.scale - 1) > 0.05) return@repeat
            val inl = pairs.filter { (a, b) -> hypot(t.x(a.x, a.y) - b.x, t.y(a.x, a.y) - b.y) < tolerancePx }
            if (inl.size > bestInliers.size) { bestInliers = inl; best = t }
        }
        if (best == null || bestInliers.size < 4) return null
        // Refine on all stars that agree, not just the voted pairs.
        val t0 = Transform.fit(bestInliers) ?: return null
        val all = r.mapNotNull { a ->
            val px = t0.x(a.x, a.y); val py = t0.y(a.x, a.y)
            f.minByOrNull { hypot(it.x - px, it.y - py) }?.takeIf { hypot(it.x - px, it.y - py) < tolerancePx }?.let { a to it }
        }
        val t1 = Transform.fit(all) ?: t0
        return t1 to all.size
    }
}
