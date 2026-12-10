package app.fitsmate.core

/**
 * A crop box being dragged with a finger or the mouse. Everything is in fractions (0..1) of the picture, and every
 * box that comes out of here lies inside the picture: moving stops at the edges, and resizing pins an edge to the
 * picture's edge. The box has eight handles, one on each corner and one in the middle of each side.
 */
object CropBox {
    /** What a press grabbed: a corner or side handle (which edges it moves), the whole box, or nothing (draw a new box). */
    enum class Grab(val l: Boolean, val t: Boolean, val r: Boolean, val b: Boolean) {
        TopLeft(true, true, false, false), Top(false, true, false, false), TopRight(false, true, true, false),
        Right(false, false, true, false), BottomRight(false, false, true, true), Bottom(false, false, false, true),
        BottomLeft(true, false, false, true), Left(true, false, false, false),
        Move(false, false, false, false), New(false, false, false, false);

        val isHandle get() = l || t || r || b
    }

    /** The eight handles' places, as fractions of the picture. */
    fun handles(f: FinalCrop.Fractions): List<Pair<Grab, Pair<Double, Double>>> {
        val n = f.normalised(); val cx = (n.left + n.right) / 2; val cy = (n.top + n.bottom) / 2
        return listOf(
            Grab.TopLeft to (n.left to n.top), Grab.Top to (cx to n.top), Grab.TopRight to (n.right to n.top),
            Grab.Right to (n.right to cy), Grab.BottomRight to (n.right to n.bottom), Grab.Bottom to (cx to n.bottom),
            Grab.BottomLeft to (n.left to n.bottom), Grab.Left to (n.left to cy),
        )
    }

    /**
     * What a press at ([x], [y]) grabs. [tolX] and [tolY] are how near counts, as fractions (so a fixed number of
     * screen pixels works the same on a wide or a tall picture). The nearest handle wins; then anywhere along an
     * edge resizes that side; inside moves the box; outside draws a new one.
     */
    fun grab(f: FinalCrop.Fractions, x: Double, y: Double, tolX: Double, tolY: Double): Grab {
        val n = f.normalised()
        fun d(p: Pair<Double, Double>) = Math.hypot((p.first - x) / tolX, (p.second - y) / tolY)
        handles(n).minByOrNull { d(it.second) }?.takeIf { d(it.second) <= 1.0 }?.let { return it.first }
        val inY = y > n.top - tolY && y < n.bottom + tolY; val inX = x > n.left - tolX && x < n.right + tolX
        val nl = inY && Math.abs(x - n.left) < tolX; val nr = inY && Math.abs(x - n.right) < tolX
        val nt = inX && Math.abs(y - n.top) < tolY; val nb = inX && Math.abs(y - n.bottom) < tolY
        // A thin box has both edges in reach: take the nearer one.
        val l = nl && (!nr || Math.abs(x - n.left) <= Math.abs(x - n.right)); val r = nr && !l
        val t = nt && (!nb || Math.abs(y - n.top) <= Math.abs(y - n.bottom)); val b = nb && !t
        Grab.entries.firstOrNull { it.isHandle && it.l == l && it.t == t && it.r == r && it.b == b }?.let { return it }
        return if (x > n.left && x < n.right && y > n.top && y < n.bottom) Grab.Move else Grab.New
    }

    /**
     * The box after dragging [g] of [start] from the press at ([x0], [y0]) to ([x], [y]). The points may be outside
     * the picture (a finger past its edge); the box never is. A box is at least [minW] by [minH].
     */
    fun drag(start: FinalCrop.Fractions, g: Grab, x0: Double, y0: Double, x: Double, y: Double,
             minW: Double = 0.02, minH: Double = 0.02): FinalCrop.Fractions {
        val s = start.normalised()
        val px = x.coerceIn(0.0, 1.0); val py = y.coerceIn(0.0, 1.0)
        val mw = minW.coerceIn(0.0, 1.0); val mh = minH.coerceIn(0.0, 1.0)
        return when (g) {
            Grab.New -> {
                val sx = x0.coerceIn(0.0, 1.0); val sy = y0.coerceIn(0.0, 1.0)
                atLeast(FinalCrop.Fractions(minOf(sx, px), minOf(sy, py), maxOf(sx, px), maxOf(sy, py)), mw, mh)
            }
            Grab.Move -> {
                val dx = (x - x0).coerceIn(-s.left, 1 - s.right); val dy = (y - y0).coerceIn(-s.top, 1 - s.bottom)
                FinalCrop.Fractions(s.left + dx, s.top + dy, s.right + dx, s.bottom + dy)
            }
            else -> {
                val dx = x - x0; val dy = y - y0
                var l = s.left; var t = s.top; var r = s.right; var b = s.bottom
                if (g.l) l = (s.left + dx).coerceIn(0.0, maxOf(0.0, r - mw))
                if (g.r) r = (s.right + dx).coerceIn(minOf(1.0, l + mw), 1.0)
                if (g.t) t = (s.top + dy).coerceIn(0.0, maxOf(0.0, b - mh))
                if (g.b) b = (s.bottom + dy).coerceIn(minOf(1.0, t + mh), 1.0)
                FinalCrop.Fractions(l, t, r, b)
            }
        }
    }

    /** [f] inside the picture and at least [minW] by [minH], grown away from the picture's edge where it must. */
    fun atLeast(f: FinalCrop.Fractions, minW: Double, minH: Double): FinalCrop.Fractions {
        val n = f.normalised()
        fun span(a: Double, b: Double, m: Double): Pair<Double, Double> {
            if (b - a >= m) return a to b
            val lo = minOf(a, 1 - m).coerceAtLeast(0.0)
            return lo to minOf(1.0, lo + m)
        }
        val (l, r) = span(n.left, n.right, minW); val (t, b) = span(n.top, n.bottom, minH)
        return FinalCrop.Fractions(l, t, r, b)
    }
}
