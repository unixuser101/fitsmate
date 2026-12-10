package app.fitsmate.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Grades a finished (stretched) picture the way a person looks at it first: is the sky neutral and
 * dark but not crushed, is one colour taking over, has the core burnt out to white, is the sky
 * grainy,. Each problem comes with
 * the slider to try. Pixels are 0..1, one plane for mono or three (R, G, B).
 */
object ResultGrade {
    enum class Level(val label: String) { GOOD("Good"), CHECK("Check"), POOR("Poor") }

    class Issue(val key: String, val level: Level, val text: String)

    class Grade(val level: Level, val issues: List<Issue>, val measures: Map<String, Double>) {
        /** One line for logs and lists: "Good" or "Check: colour cast (red sky); core burning out". */
        fun summary(): String = level.label + if (issues.isEmpty()) "" else ": " + issues.joinToString("; ") { it.text.substringBefore(':') }
        fun lines(): List<String> = listOf("Grade: ${level.label}") + issues.map { "  ${if (it.level == Level.POOR) "✗" else "!"} ${it.text}" } +
            ("  measured: " + measures.entries.joinToString(", ") { "${it.key} %.3f".format(it.value) })
    }

    private fun median(a: FloatArray, n: Int = a.size): Float { if (n == 0) return 0f; val s = a.copyOf(n); s.sort(); return s[n / 2] }

    fun grade(planes: List<FloatArray>, w: Int, h: Int): Grade {
        val colour = planes.size >= 3
        val r = planes[0]; val g = if (colour) planes[1] else r; val b = if (colour) planes[2] else r
        val n = w * h
        // Work on block means (about 1/120 of the short side): stars and single-pixel noise fade, shapes stay. Grain is measured on the full pixels.
        val bs = max(1, min(w, h) / 120)
        val bw = w / bs; val bh = h / bs
        val R = FloatArray(bw * bh); val G = FloatArray(bw * bh); val B = FloatArray(bw * bh); val L = FloatArray(bw * bh)
        for (by in 0 until bh) for (bx in 0 until bw) {
            var sr = 0.0; var sg = 0.0; var sb = 0.0; var c = 0
            for (y in by * bs until (by + 1) * bs) for (x in bx * bs until (bx + 1) * bs) {
                val i = y * w + x
                val vr = r[i]; val vg = g[i]; val vb = b[i]
                if (vr.isNaN() || vg.isNaN() || vb.isNaN()) continue
                sr += vr; sg += vg; sb += vb; c++
            }
            val k = by * bw + bx
            if (c > 0) { R[k] = (sr / c).toFloat(); G[k] = (sg / c).toFloat(); B[k] = (sb / c).toFloat() }
            L[k] = (R[k] + G[k] + B[k]) / 3f
        }
        val m = bw * bh
        val order = (0 until m).sortedBy { L[it] }
        val sky = order.subList(0, m * 30 / 100)          // the darkest 30%: the sky
        val obj = order.subList(m * 85 / 100, m)           // the brightest 15%: the object
        fun med(idx: List<Int>, a: FloatArray): Float { val t = FloatArray(idx.size) { a[idx[it]] }; return median(t) }
        val skyL = med(sky, L)
        val skyR = med(sky, R); val skyG = med(sky, G); val skyB = med(sky, B)
        val issues = ArrayList<Issue>()
        val ms = LinkedHashMap<String, Double>()

        // Sky brightness: washed out, or crushed to black (a third of the picture at pure black).
        ms["sky"] = skyL.toDouble()
        val black = (0 until m).count { L[it] < 0.004f }.toDouble() / m
        ms["black"] = black
        if (skyL > 0.30f) issues += Issue("sky", Level.POOR, "Sky far too bright: lower Brightness (sky median) in Statistical Stretch")
        else if (skyL > 0.20f) issues += Issue("sky", Level.CHECK, "Sky rather bright: lower Brightness (sky median) in Statistical Stretch")
        else if (black > 0.35) issues += Issue("sky", Level.CHECK, "Sky crushed to black: raise Sky darkness (black point) in Statistical Stretch")

        // Sky colour: it should be close to grey. The cast is the channel spread against the sky's own level.
        if (colour) {
            val hi = maxOf(skyR, skyG, skyB); val lo = minOf(skyR, skyG, skyB)
            val cast = (hi - lo) / (skyL + 0.03f)
            ms["skyCast"] = cast.toDouble()
            val which = when (hi) { skyR -> if (skyB > skyG * 1.15f) "magenta" else "red"; skyG -> "green"; else -> if (skyG > skyR * 1.15f) "teal" else "blue" }
            if (cast > 0.7f) issues += Issue("cast", Level.POOR, "Strong colour cast ($which sky): check Background Neutralization and White Balance ran, and lower Saturation")
            else if (cast > 0.45f) issues += Issue("cast", Level.CHECK, "Colour cast ($which sky): lower Saturation, or check the stack's colour")

            // One colour taking over the object: how far the brightest parts are from grey, on average.
            var chroma = 0.0; var redShare = 0.0
            for (k in obj) { val s = R[k] + G[k] + B[k] + 1e-4f; chroma += (maxOf(R[k], G[k], B[k]) - minOf(R[k], G[k], B[k])) / s * 3; redShare += R[k] / s }
            chroma /= obj.size; redShare /= obj.size
            ms["objChroma"] = chroma; ms["objRed"] = redShare
            if (chroma > 2.0) issues += Issue("colour", Level.POOR, "One colour takes over the picture: lower Saturation and Remove Green (SCNR)")
            else if (chroma > 1.7) issues += Issue("colour", Level.CHECK, "Colour is very strong: try lower Saturation")
        }

        // Burnt core: bright areas (not single stars, which the blocks average away) gone pale, cream or white,
        // so the structure inside is lost. Calibrated on David's M 42 and M 8: burnt cores 0.028 to 0.033, good ones 0.004 or less.
        val burnt = (0 until m).count { k ->
            val s3 = R[k] + G[k] + B[k] + 1e-4f
            L[k] > 0.70f && (maxOf(R[k], G[k], B[k]) - minOf(R[k], G[k], B[k])) / s3 * 3 < 0.6f
        }.toDouble() / m
        ms["burnt"] = burnt
        if (burnt > 0.015) issues += Issue("core", Level.POOR, "Core burnt out to white: raise Core protection (or Highlight protection in the stretch) and lower Contrast")
        else if (burnt > 0.0045) issues += Issue("core", Level.CHECK, "Core close to burning out: raise Core protection or Highlight protection")

        // Grain in the sky: the pixel-to-pixel step in sky areas, against the sky's level.
        run {
            val lim = skyL * 1.4f + 0.01f
            val d = FloatArray(n / 4 + 1); var c = 0
            var y = 1
            while (y < h - 1 && c < d.size) {
                for (x in 1 until w - 1 step 2) {
                    val i = y * w + x
                    val l = (r[i] + g[i] + b[i]) / 3f; val l2 = (r[i + 1] + g[i + 1] + b[i + 1]) / 3f
                    if (l.isNaN() || l2.isNaN() || l > lim || c >= d.size) continue
                    d[c++] = abs(l - l2)
                }
                y += 2
            }
            val grain = median(d, c) / (skyL + 0.02f)
            ms["grain"] = grain.toDouble()
            if (grain > 0.06f) issues += Issue("noise", Level.CHECK, "Grainy sky: raise NoiseXTerminator, or lower Brightness (sky median)")
        }

        val level = when { issues.any { it.level == Level.POOR } -> Level.POOR; issues.isNotEmpty() -> Level.CHECK; else -> Level.GOOD }
        return Grade(level, issues, ms)
    }

}
