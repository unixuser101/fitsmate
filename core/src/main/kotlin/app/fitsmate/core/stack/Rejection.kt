package app.fitsmate.core.stack

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

enum class RejectMethod(val label: String) {
    AUTO("Auto"),
    WINSORIZED("Winsorized sigma clipping"),
    GESDT("Generalized ESD"),
}

/**
 * Per-pixel combine of a stack of values with rejection. Values are sorted (carrying their
 * weights), rejection trims the ends, then the kept values are averaged with weights.
 * Instances hold scratch buffers, so use one per thread.
 */
class Combiner(maxFrames: Int, private val gesd: GesdTable) {
    private val v = DoubleArray(maxFrames)
    private val w = DoubleArray(maxFrames)
    private val win = DoubleArray(maxFrames)
    private val side = BooleanArray(maxFrames)
    var lastRejected = 0
        private set
    /** How many finite values the last pixel had (frames covering it). */
    var lastCount = 0
        private set

    /** Combines [n] values; NaN inputs are skipped. Returns NaN if nothing is left. */
    fun combine(values: FloatArray, weights: DoubleArray, n: Int, method: RejectMethod, reject: Boolean = true, median: Boolean = false): Float {
        var m = 0
        for (i in 0 until n) {
            val x = values[i]
            if (!x.isFinite()) continue
            // Insertion sort; stacks are small.
            var j = m
            while (j > 0 && v[j - 1] > x) { v[j] = v[j - 1]; w[j] = w[j - 1]; j-- }
            v[j] = x.toDouble(); w[j] = weights[i]
            m++
        }
        lastCount = m
        if (m == 0) { lastRejected = 0; return Float.NaN }
        if (median) { lastRejected = 0; return median(0, m).toFloat() }
        val (lo, hi) = when {
            m < 3 || !reject -> 0 to m
            // Where few frames overlap (mosaic edges), GESD is unreliable, so use Winsorized there.
            method == RejectMethod.GESDT && m >= 15 -> gesdt(m)
            else -> winsorized(m)
        }
        lastRejected = m - (hi - lo)
        var sw = 0.0; var s = 0.0
        for (i in lo until hi) { sw += w[i]; s += w[i] * v[i] }
        return if (sw > 0) (s / sw).toFloat() else v[m / 2].toFloat()
    }

    private fun median(lo: Int, hi: Int): Double {
        val n = hi - lo
        return if (n % 2 == 1) v[lo + n / 2] else 0.5 * (v[lo + n / 2 - 1] + v[lo + n / 2])
    }

    /** Siril-style Winsorized sigma clipping, k = 3 low and high. */
    private fun winsorized(m: Int, kLow: Double = 3.0, kHigh: Double = 3.0): Pair<Int, Int> {
        var lo = 0; var hi = m
        repeat(10) {
            val n = hi - lo
            if (n < 3) return lo to hi
            val med = median(lo, hi)
            var sigma = std(v, lo, hi)
            for (i in lo until hi) win[i] = v[i]
            // Winsorize at 1.5 sigma until sigma settles.
            for (k in 0 until 10) {
                val a = med - 1.5 * sigma; val b = med + 1.5 * sigma
                for (i in lo until hi) win[i] = win[i].coerceIn(a, b)
                val s2 = 1.134 * std(win, lo, hi)
                val done = abs(s2 - sigma) <= 5e-4 * sigma
                sigma = s2
                if (done) break
            }
            val a = med - kLow * sigma; val b = med + kHigh * sigma
            var nlo = lo; var nhi = hi
            while (nlo < nhi && v[nlo] < a) nlo++
            while (nhi > nlo && v[nhi - 1] > b) nhi--
            if (nlo == lo && nhi == hi) return lo to hi
            lo = nlo; hi = nhi
        }
        return lo to hi
    }

    /** Generalized extreme Studentized deviate test (Rosner 1983), up to 30 % outliers. */
    private fun gesdt(m: Int): Pair<Int, Int> {
        val r = (m * 0.3).toInt()
        if (r < 1) return 0 to m
        var lo = 0; var hi = m
        var sum = 0.0; var sq = 0.0
        for (i in 0 until m) { sum += v[i]; sq += v[i] * v[i] }
        var outliers = 0
        for (i in 1..r) {
            val n = hi - lo
            val mean = sum / n
            val sd = sqrt(((sq - sum * mean) / (n - 1)).coerceAtLeast(0.0))
            if (sd <= 0) break
            val dLo = mean - v[lo]; val dHi = v[hi - 1] - mean
            val high = dHi >= dLo
            val stat = (if (high) dHi else dLo) / sd
            side[i - 1] = high
            if (stat > gesd.lambda(m, i)) outliers = i
            val x = if (high) v[--hi] else v[lo++]
            sum -= x; sq -= x * x
        }
        lo = 0; hi = m
        for (i in 0 until outliers) if (side[i]) hi-- else lo++
        return lo to hi
    }

    companion object {
        fun std(a: DoubleArray, lo: Int, hi: Int): Double {
            val n = hi - lo
            if (n < 2) return 0.0
            var s = 0.0
            for (i in lo until hi) s += a[i]
            val mean = s / n
            var q = 0.0
            for (i in lo until hi) { val d = a[i] - mean; q += d * d }
            return sqrt(q / (n - 1))
        }
    }
}

/** Critical values for the GESD test, computed once per stack size. */
class GesdTable(private val alpha: Double = 0.05) {
    private val cache = HashMap<Int, DoubleArray>()

    @Synchronized
    private fun table(n: Int): DoubleArray = cache.getOrPut(n) {
        val r = (n * 0.3).toInt().coerceAtLeast(1)
        DoubleArray(r + 1) { i ->
            if (i == 0) 0.0 else {
                val p = 1 - alpha / (2.0 * (n - i + 1))
                val df = n - i - 1
                if (df < 1) Double.POSITIVE_INFINITY else {
                    val t = tQuantile(p, df.toDouble())
                    (n - i) * t / sqrt((df + t * t) * (n - i + 1))
                }
            }
        }
    }

    fun lambda(n: Int, i: Int): Double = table(n)[i]

    companion object {
        /** Student t quantile from the normal quantile (Cornish-Fisher expansion). */
        fun tQuantile(p: Double, df: Double): Double {
            val z = normalQuantile(p)
            val z2 = z * z
            val g1 = (z2 + 1) * z / 4
            val g2 = ((5 * z2 + 16) * z2 + 3) * z / 96
            val g3 = (((3 * z2 + 19) * z2 + 17) * z2 - 15) * z / 384
            val g4 = ((((79 * z2 + 776) * z2 + 1482) * z2 - 1920) * z2 - 945) * z / 92160
            return z + g1 / df + g2 / (df * df) + g3 / (df * df * df) + g4 / (df * df * df * df)
        }

        /** Acklam's rational approximation to the inverse normal CDF. */
        fun normalQuantile(p: Double): Double {
            val a = doubleArrayOf(-3.969683028665376e+01, 2.209460984245205e+02, -2.759285104469687e+02, 1.383577518672690e+02, -3.066479806614716e+01, 2.506628277459239e+00)
            val b = doubleArrayOf(-5.447609879822406e+01, 1.615858368580409e+02, -1.556989798598866e+02, 6.680131188771972e+01, -1.328068155288572e+01)
            val c = doubleArrayOf(-7.784894002430293e-03, -3.223964580411365e-01, -2.400758277161838e+00, -2.549732539343734e+00, 4.374664141464968e+00, 2.938163982698783e+00)
            val d = doubleArrayOf(7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996e+00, 3.754408661907416e+00)
            val pl = 0.02425
            return when {
                p < pl -> { val q = sqrt(-2 * ln(p)); (((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1) }
                p > 1 - pl -> { val q = sqrt(-2 * ln(1 - p)); -(((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1) }
                else -> { val q = p - 0.5; val r = q * q; (((((a[0] * r + a[1]) * r + a[2]) * r + a[3]) * r + a[4]) * r + a[5]) * q / (((((b[0] * r + b[1]) * r + b[2]) * r + b[3]) * r + b[4]) * r + 1) }
            }
        }
    }
}
