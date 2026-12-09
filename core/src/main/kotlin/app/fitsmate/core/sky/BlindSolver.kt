package app.fitsmate.core.sky

import app.fitsmate.core.FrameAnalyzer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Plate solving with no idea where the picture points: the frame's star patterns are looked up
 * in an index of the bundled catalogue's star patterns, then each likely place is checked with
 * [PlateSolver]'s solve near a position.
 *
 * Patterns are quads (four stars) described in a way that doesn't change with size, rotation or
 * position (as astrometry.net does): the two stars furthest apart set a frame, and the other two
 * stars' places in it are the code. The index is built from the brightest stars spread evenly over
 * the sky at a density that suits the frame's size, once per size, in a few seconds.
 */
object BlindSolver {
    /** Spacing of the catalogue stars picked for an index, in degrees; one index per spacing as needed. */
    private val SPACINGS = doubleArrayOf(0.27, 0.4, 0.6, 0.9, 1.35, 2.0)
    private const val PER_CELL = 1
    private const val NEIGHBOURS = 4
    private const val TOLERANCE = 0.012

    private class Index(val ra: DoubleArray, val dec: DoubleArray, val codes: FloatArray, val stars: IntArray, val buckets: Array<IntArray>)
    private val indexes = HashMap<Double, Index>()

    private const val B = 64
    private fun bucket(c0: Double, c1: Double): Int {
        val i = (c0 * B).toInt().coerceIn(0, B - 1); val j = ((c1 + 0.5) * B / 2).toInt().coerceIn(0, B - 1)
        return i * B + j
    }

    /**
     * The code of four points (x, y): A and B the pair furthest apart, C and D in the frame where
     * A is (0,0) and B is (1,1). Returns the code and the order (A, B, C, D) as indexes into the four, or null.
     */
    private fun code(xs: DoubleArray, ys: DoubleArray, out: DoubleArray, order: IntArray): Boolean {
        var a = 0; var b = 1; var best = -1.0
        for (i in 0 until 4) for (j in i + 1 until 4) {
            val d = (xs[i] - xs[j]).let { it * it } + (ys[i] - ys[j]).let { it * it }
            if (d > best) { best = d; a = i; b = j }
        }
        if (best <= 0) return false
        val others = (0 until 4).filter { it != a && it != b }
        fun place(p: Int, aa: Int, bb: Int): Pair<Double, Double> {
            // Similarity taking A to 0 and B to 1+i: z' = (z - A) / (B - A) * (1 + i)
            val dx = xs[bb] - xs[aa]; val dy = ys[bb] - ys[aa]; val n = dx * dx + dy * dy
            val px = xs[p] - xs[aa]; val py = ys[p] - ys[aa]
            val ux = (px * dx + py * dy) / n; val uy = (py * dx - px * dy) / n
            return (ux - uy) to (ux + uy)
        }
        var c = place(others[0], a, b); var d = place(others[1], a, b)
        var ci = others[0]; var di = others[1]
        // Swapping A and B maps (x, y) to (1 - x, 1 - y): keep the one with the smaller x sum.
        if (c.first + d.first > 1) {
            val t = a; a = b; b = t
            c = 1 - c.first to 1 - c.second; d = 1 - d.first to 1 - d.second
        }
        if (c.first > d.first) { val t = c; c = d; d = t; val ti = ci; ci = di; di = ti }
        // A real pattern has C and D inside the circle through A and B.
        if (hypot(c.first - 0.5, c.second - 0.5) > 0.7072 || hypot(d.first - 0.5, d.second - 0.5) > 0.7072) return false
        out[0] = c.first; out[1] = c.second; out[2] = d.first; out[3] = d.second
        order[0] = a; order[1] = b; order[2] = ci; order[3] = di
        return true
    }

    private fun index(spacing: Double): Index = synchronized(indexes) { indexes.getOrPut(spacing) { build(spacing) } }

    private fun build(spacing: Double): Index {
        val picked = StarCatalog.spread(spacing, PER_CELL)
        val ra = DoubleArray(picked.size) { picked[it].ra }; val dec = DoubleArray(picked.size) { picked[it].dec }
        // Grid for neighbour search.
        val cell = spacing * 2
        val grid = HashMap<Long, MutableList<Int>>()
        fun key(r: Double, d: Double): Long {
            val band = floor((d + 90) / cell).toLong()
            val w = cell / max(0.05, cos(Math.toRadians(d)))
            return band * 100_000 + floor(r / w).toLong()
        }
        for (i in ra.indices) grid.getOrPut(key(ra[i], dec[i])) { ArrayList() } += i
        val reach = spacing * 2.6
        val codes = ArrayList<Float>(); val stars = ArrayList<Int>()
        val xs = DoubleArray(4); val ys = DoubleArray(4); val c = DoubleArray(4); val o = IntArray(4)
        val near = ArrayList<Pair<Int, Double>>()
        for (i in ra.indices) {
            near.clear()
            val band = floor((dec[i] + 90) / cell).toLong()
            for (db in -2L..2L) {
                val bd = (band + db) * cell - 90 + cell / 2
                val w = cell / max(0.05, cos(Math.toRadians(bd.coerceIn(-89.9, 89.9))))
                val steps = min(2000L, (reach / w).toLong() + 2)
                val r0 = floor(ra[i] / w).toLong()
                for (dr in -steps..steps) {
                    val bin = Math.floorMod(r0 + dr, max(1L, kotlin.math.ceil(360 / w).toLong()))
                    for (j in grid[(band + db) * 100_000 + bin] ?: continue) {
                        if (j == i) continue
                        val s = separation(ra[i], dec[i], ra[j], dec[j])
                        if (s <= reach) near += j to s
                    }
                }
            }
            if (near.size < 3) continue
            near.sortBy { it.second }
            val nb = near.take(NEIGHBOURS).map { it.first }
            val tan = Tangent(ra[i], dec[i])
            for (x in nb.indices) for (y in x + 1 until nb.size) for (z in y + 1 until nb.size) {
                val q = intArrayOf(i, nb[x], nb[y], nb[z])
                var ok = true
                for (k in 0 until 4) { val p = tan.project(ra[q[k]], dec[q[k]]); if (p == null) { ok = false; break }; xs[k] = p.first; ys[k] = p.second }
                if (!ok || !code(xs, ys, c, o)) continue
                for (k in 0 until 4) codes += c[k].toFloat()
                for (k in 0 until 4) stars += q[o[k]]
            }
        }
        val n = codes.size / 4
        val codeArr = FloatArray(codes.size) { codes[it] }; val starArr = IntArray(stars.size) { stars[it] }
        val lists = Array(B * B) { ArrayList<Int>() }
        for (q in 0 until n) lists[bucket(codeArr[q * 4].toDouble(), codeArr[q * 4 + 1].toDouble())] += q
        return Index(ra, dec, codeArr, starArr, Array(B * B) { lists[it].toIntArray() })
    }

    /** A place the frame might show: the centre and scale from one matched pattern. */
    private data class Guess(val ra: Double, val dec: Double, val scale: Double)

    /**
     * Solves [plane] ([w]×[h]) with no pointing. [scale] (arcseconds per pixel) narrows the search
     * when known; else scales from 0.8 to 12″ are tried. Null when nothing fits.
     */
    fun solve(plane: FloatArray, w: Int, h: Int, scale: Double? = null, log: (String) -> Unit = {}): PlateSolver.Solution? {
        val stars = PlateSolver.detect(plane, w, h) ?: run { log("Blind solve: too few stars."); return null }
        val scales = if (scale != null) listOf(scale) else generateSequence(0.8) { it * 1.5 }.takeWhile { it <= 12.0 }.toList()
        val tried = HashSet<String>()
        for (s in scales) {
            val diag = s * hypot(w.toDouble(), h.toDouble()) / 3600
            // About 6 picked stars across the frame's diagonal.
            val k = SPACINGS.indices.minBy { abs(Math.log(SPACINGS[it] / (diag / 6))) }
            // Then a coarser spread (brighter stars only), for sparse fields where faint stars the catalogue lacks crowd the frame.
            for (spacing in listOfNotNull(SPACINGS[k], SPACINGS.getOrNull(k + 1))) {
                if (!tried.add("$spacing@$s")) continue
                val idx = index(spacing)
                val guesses = lookup(idx, stars, w, h, spacing, s, scale != null)
                log("Blind solve: ${guesses.size} candidate place(s) at about %.1f″ per pixel.".format(s))
                for (g in guesses) PlateSolver.solveNear(stars, w, h, g.ra, g.dec, g.scale)?.let { return it }
            }
        }
        return null
    }

    private fun lookup(idx: Index, stars: List<FrameAnalyzer.Star>, w: Int, h: Int, spacing: Double, scale: Double, scaleKnown: Boolean): List<Guess> {
        // Pick the frame's stars as the index did: the brightest in each cell of that spacing.
        val cellPx = spacing * 3600 / scale
        val cells = HashMap<Long, MutableList<FrameAnalyzer.Star>>()
        for (st in stars.sortedByDescending { it.flux }) {
            val k = floor(st.y / cellPx).toLong() * 10_000 + floor(st.x / cellPx).toLong()
            val l = cells.getOrPut(k) { ArrayList() }
            if (l.size < PER_CELL + 2) l += st
        }
        val pick = cells.values.flatten().sortedByDescending { it.flux }.take(45)
        if (pick.size < 4) return emptyList()
        val votes = HashMap<Long, MutableList<Guess>>()
        val xs = DoubleArray(4); val ys = DoubleArray(4); val c = DoubleArray(4); val o = IntArray(4)
        val reachPx = spacing * 2.6 * 3600 / scale
        for (flip in listOf(1.0, -1.0)) for (i in pick.indices) {
            val nb = pick.indices.filter { it != i }.map { it to hypot(pick[it].x - pick[i].x, pick[it].y - pick[i].y) }
                .filter { it.second <= reachPx * 1.3 }.sortedBy { it.second }.take(NEIGHBOURS + 9).map { it.first }
            for (x in nb.indices) for (y in x + 1 until nb.size) for (z in y + 1 until nb.size) {
                val q = intArrayOf(i, nb[x], nb[y], nb[z])
                // Sky coordinates have east to the left: try the frame both ways round.
                for (k in 0 until 4) { xs[k] = pick[q[k]].x; ys[k] = -flip * pick[q[k]].y }
                if (!code(xs, ys, c, o)) continue
                val b = bucket(c[0], c[1])
                val bi = b / B; val bj = b % B
                for (di in -1..1) for (dj in -1..1) {
                    val ii = bi + di; val jj = bj + dj
                    if (ii !in 0 until B || jj !in 0 until B) continue
                    for (qi in idx.buckets[ii * B + jj]) {
                        val o4 = qi * 4
                        if (abs(idx.codes[o4] - c[0]) > TOLERANCE || abs(idx.codes[o4 + 1] - c[1]) > TOLERANCE ||
                            abs(idx.codes[o4 + 2] - c[2]) > TOLERANCE || abs(idx.codes[o4 + 3] - c[3]) > TOLERANCE) continue
                        val g = place(idx, qi, xs, ys, o, w, h, flip) ?: continue
                        if (scaleKnown && abs(g.scale / scale - 1) > 0.15) continue
                        if (!scaleKnown && (g.scale < scale / 1.6 || g.scale > scale * 1.6)) continue
                        votes.getOrPut(floor(g.ra / 0.5).toLong() * 1000 + floor((g.dec + 90) / 0.5).toLong()) { ArrayList() } += g
                    }
                }
            }
        }
        // Places most patterns agree on first.
        return votes.values.sortedByDescending { it.size }.take(40).map { it.first() }
    }

    /** The frame's centre and scale if image points A, B are the catalogue quad's A, B. */
    private fun place(idx: Index, qi: Int, xs: DoubleArray, ys: DoubleArray, o: IntArray, w: Int, h: Int, flip: Double): Guess? {
        val a = idx.stars[qi * 4]; val b = idx.stars[qi * 4 + 1]
        val tan = Tangent(idx.ra[a], idx.dec[a])
        val (bx, by) = tan.project(idx.ra[b], idx.dec[b]) ?: return null
        // Similarity from image (x, ∓y) to tangent plane (xi, eta), A to (0, 0).
        val ix = xs[o[1]] - xs[o[0]]; val iy = ys[o[1]] - ys[o[0]]
        val n = ix * ix + iy * iy
        if (n <= 0) return null
        val re = (bx * ix + by * iy) / n; val im = (by * ix - bx * iy) / n
        val cx = (w - 1) / 2.0 - xs[o[0]]; val cy = -flip * (h - 1) / 2.0 - ys[o[0]]
        val xi = re * cx - im * cy; val eta = im * cx + re * cy
        val (ra, dec) = tan.unproject(xi, eta)
        return Guess(ra, dec, hypot(re, im) * 3600)
    }
}
