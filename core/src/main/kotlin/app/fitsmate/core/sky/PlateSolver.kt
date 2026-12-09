package app.fitsmate.core.sky

import app.fitsmate.core.FitsHeader
import app.fitsmate.core.FrameAnalyzer
import app.fitsmate.core.stack.Registration
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Where an image is on the sky: a FITS world coordinate system (gnomonic, RA---TAN / DEC--TAN).
 * Pixels are 0-based here; [crpixX], [crpixY] are written to FITS as CRPIX + 1.
 */
data class Wcs(
    val crval1: Double, val crval2: Double, val crpixX: Double, val crpixY: Double,
    val cd11: Double, val cd12: Double, val cd21: Double, val cd22: Double,
) {
    /** Sky position (RA, Dec in degrees) of pixel [x], [y]. */
    fun sky(x: Double, y: Double): Pair<Double, Double> {
        val dx = x - crpixX; val dy = y - crpixY
        return Tangent(crval1, crval2).unproject(cd11 * dx + cd12 * dy, cd21 * dx + cd22 * dy)
    }

    /** Pixel of a sky position, or null for the far side of the sky. */
    fun pixel(ra: Double, dec: Double): Pair<Double, Double>? {
        val (xi, eta) = Tangent(crval1, crval2).project(ra, dec) ?: return null
        val det = cd11 * cd22 - cd12 * cd21
        return (crpixX + (cd22 * xi - cd12 * eta) / det) to (crpixY + (-cd21 * xi + cd11 * eta) / det)
    }

    /** Arcseconds per pixel. */
    val scaleArcsec: Double get() = sqrt(abs(cd11 * cd22 - cd12 * cd21)) * 3600
    /** True when north-up has east to the right (a flipped image). */
    val mirrored: Boolean get() = cd11 * cd22 - cd12 * cd21 > 0
    /** Position angle of the image's up direction, degrees east of north. */
    val rotationDegrees: Double get() = Math.toDegrees(atan2(cd12, cd22)).let { if (it < 0) it + 360 else it }

    /** The same sky on a cut-out starting at pixel [x0], [y0]. */
    fun shifted(x0: Int, y0: Int) = copy(crpixX = crpixX - x0, crpixY = crpixY - y0)

    /** FITS cards; numbers already formatted to full precision. */
    fun cards(): List<Pair<String, Any>> = listOf(
        "CTYPE1" to "'RA---TAN'", "CTYPE2" to "'DEC--TAN'", "EQUINOX" to "2000.0", "RADESYS" to "'ICRS'",
        "CRVAL1" to num(crval1), "CRVAL2" to num(crval2), "CRPIX1" to num(crpixX + 1), "CRPIX2" to num(crpixY + 1),
        "CD1_1" to num(cd11), "CD1_2" to num(cd12), "CD2_1" to num(cd21), "CD2_2" to num(cd22),
    )

    companion object {
        fun num(v: Double): String = "%.12G".format(java.util.Locale.ROOT, v)
    }
}

/**
 * Plate solving with a hint, as Siril and ASTAP do for smart-telescope images: the telescope's
 * pointing (RA, DEC in the FITS header) and pixel scale (FOCALLEN, XPIXSZ) say roughly where to
 * look; the image's brightest stars are matched to the catalogue's by their triangles, at any
 * rotation and either way up, and the match gives the exact centre, scale and rotation.
 */
object PlateSolver {
    data class Solution(val wcs: Wcs, val width: Int, val height: Int, val matched: Int, val rmsArcsec: Double) {
        val centre: Pair<Double, Double> get() = wcs.sky((width - 1) / 2.0, (height - 1) / 2.0)
        /** Degrees from the centre to a corner. */
        val radius: Double get() = wcs.scaleArcsec * hypot(width.toDouble(), height.toDouble()) / 2 / 3600
        val fieldWidth: Double get() = wcs.scaleArcsec * width / 3600
        val fieldHeight: Double get() = wcs.scaleArcsec * height / 3600
        val objects: List<DeepSky.Obj> get() = centre.let { (ra, dec) -> DeepSky.inField(ra, dec, radius) }.filter { o ->
            // Inside the frame itself, not just the circle around it.
            wcs.pixel(o.ra, o.dec)?.let { (x, y) -> x in 0.0..width.toDouble() && y in 0.0..height.toDouble() } ?: false
        }

        fun describe(): String {
            val (ra, dec) = centre
            val names = objects.take(6).joinToString("; ") { it.describe() }
            return "centre RA ${formatRa(ra)} Dec ${formatDec(dec)}, %.2f″ per pixel, rotated %.1f°, field %.2f°×%.2f°, %d stars matched (%.1f″ rms).".format(
                wcs.scaleArcsec, wcs.rotationDegrees, fieldWidth, fieldHeight, matched, rmsArcsec) +
                (if (names.isNotEmpty()) " In the field: $names." else "")
        }
    }

    /** Pointing in degrees from a FITS header: RA/DEC as numbers, or OBJCTRA/OBJCTDEC as "hh mm ss" and "dd mm ss". */
    fun hint(h: FitsHeader): Pair<Double, Double>? {
        fun sexa(s: String): Double? {
            val p = s.trim().split(Regex("[\\s:hdms°'\"]+")).filter { it.isNotEmpty() }.mapNotNull { it.toDoubleOrNull() }
            if (p.isEmpty()) return null
            val sign = if (s.trim().startsWith("-")) -1 else 1
            return sign * (abs(p[0]) + p.getOrElse(1) { 0.0 } / 60 + p.getOrElse(2) { 0.0 } / 3600)
        }
        val ra = h.string("RA")?.toDoubleOrNull() ?: h.string("OBJCTRA")?.let(::sexa)?.times(15) ?: h.string("CRVAL1")?.toDoubleOrNull()
        val dec = h.string("DEC")?.toDoubleOrNull() ?: h.string("OBJCTDEC")?.let(::sexa) ?: h.string("CRVAL2")?.toDoubleOrNull()
        if (ra == null || dec == null || dec !in -90.0..90.0) return null
        return ((ra % 360 + 360) % 360) to dec
    }

    /** Sensor pixel scale in arcseconds from FOCALLEN (mm) and XPIXSZ (µm), or null. */
    fun sensorScale(h: FitsHeader): Double? {
        val f = h.string("FOCALLEN")?.toDoubleOrNull()?.takeIf { it > 0 } ?: return null
        val p = h.string("XPIXSZ")?.toDoubleOrNull()?.takeIf { it > 0 } ?: return null
        return 206.265 * p / f
    }

    /**
     * Solves [plane] ([w]×[h]; NaN where there's no data) near [ra], [dec]. [scale] is the expected
     * arcseconds per pixel; when null, smart-telescope scales from 1 to 8″ are tried. [catalogue]
     * gives the stars around a point (the bundled catalogue, or a download of deeper Gaia stars).
     */
    fun solve(
        plane: FloatArray, w: Int, h: Int, ra: Double, dec: Double, scale: Double?,
        catalogue: (ra: Double, dec: Double, radius: Double) -> List<StarCatalog.Star> = StarCatalog::cone,
        log: (String) -> Unit = {},
    ): Solution? {
        val sample = FloatArray(minOf(plane.size, 20_000)) { i -> plane[(i.toLong() * plane.size / minOf(plane.size, 20_000)).toInt()] }.filter { it.isFinite() }.sorted()
        if (sample.size < 100) return null
        val fill = sample[sample.size / 2]
        val img = FloatArray(plane.size) { i -> plane[i].takeIf { it.isFinite() } ?: fill }
        val stars = FrameAnalyzer().findStars(img, w, h, 1e12, max = 80).map { FrameAnalyzer.Star(it.x, it.y, it.flux) }
        if (stars.size < 6) { log("Plate solving: only ${stars.size} stars found."); return null }
        val scales = if (scale != null) listOf(scale) else generateSequence(1.0) { it * 1.25 }.takeWhile { it <= 8.0 }.toList()
        for (s in scales) solveAt(stars, w, h, ra, dec, s, catalogue)?.let { return it }
        return null
    }

    /** The frame's stars for solving, or null with too few (NaN where there's no data). */
    fun detect(plane: FloatArray, w: Int, h: Int, max: Int = 80): List<FrameAnalyzer.Star>? {
        val sample = FloatArray(minOf(plane.size, 20_000)) { i -> plane[(i.toLong() * plane.size / minOf(plane.size, 20_000)).toInt()] }.filter { it.isFinite() }.sorted()
        if (sample.size < 100) return null
        val fill = sample[sample.size / 2]
        val img = FloatArray(plane.size) { i -> plane[i].takeIf { it.isFinite() } ?: fill }
        return FrameAnalyzer().findStars(img, w, h, 1e12, max = max).map { FrameAnalyzer.Star(it.x, it.y, it.flux) }.takeIf { it.size >= 6 }
    }

    /** Solves already found [stars] near [ra], [dec] at about [scale] arcseconds per pixel, on the bundled catalogue. */
    fun solveNear(stars: List<FrameAnalyzer.Star>, w: Int, h: Int, ra: Double, dec: Double, scale: Double): Solution? =
        solveAt(stars, w, h, ra, dec, scale, StarCatalog::cone)

    private fun solveAt(stars: List<FrameAnalyzer.Star>, w: Int, h: Int, ra: Double, dec: Double, scale: Double, catalogue: (Double, Double, Double) -> List<StarCatalog.Star>): Solution? {
        val radius = scale * hypot(w.toDouble(), h.toDouble()) / 2 / 3600
        // The frame's own circle first (fewest stray catalogue stars), then wider in case the
        // pointing is off by part of a field; few stars matched globally, then more locally.
        for ((wider, most) in listOf(1.0 to 28, 1.0 to 40, 1.5 to 40)) {
            // A margin for the pointing being off: 0.05°, or less on a small field, where it would bring in more stray stars than the frame holds.
            val cat = catalogue(ra, dec, radius * wider + minOf(0.05, radius * 0.25))
            if (cat.size < 6) continue
            solveWith(stars, cat, w, h, ra, dec, scale, most)?.let { return it }
        }
        return null
    }

    private fun solveWith(stars: List<FrameAnalyzer.Star>, cat: List<StarCatalog.Star>, w: Int, h: Int, ra: Double, dec: Double, scale: Double, most: Int): Solution? {
        val tan = Tangent(ra, dec)
        // The cone holds more sky than the frame: as many more of its brightest stars as it has more area,
        // so the frame's brightest are among them.
        val conePx = cat.maxOf { st -> tan.project(st.ra, st.dec)?.let { (xi, eta) -> hypot(xi, eta) * 3600 / scale } ?: 0.0 }
        val refMost = (most * Math.PI * conePx * conePx / (w.toDouble() * h)).toInt().coerceIn(most, 100)
        val catPx = cat.take(maxOf(60, refMost)).mapNotNull { st -> tan.project(st.ra, st.dec)?.let { (xi, eta) -> FrameAnalyzer.Star(xi * 3600 / scale, -eta * 3600 / scale, 10.0 - st.mag) } }
        val (t, n) = Registration.align(catPx, stars, tolerancePx = 2.5, maxStars = most, scales = 0.85..1.18, allowMirror = true, maxRefStars = refMost) ?: return null
        if (n < 6) return null
        // Fit the WCS on the stars that agree, twice: the second time around the solved centre.
        var tangent = tan
        var map: (Double, Double) -> Pair<Double, Double> = { x, y ->
            val inv = t.inverse(); val cx = inv.x(x, y); val cy = inv.y(x, y)
            tan.unproject(cx * scale / 3600, -cy * scale / 3600)
        }
        var wcs: Wcs? = null
        var rms = 0.0; var matched = 0
        repeat(2) {
            val cx = (w - 1) / 2.0; val cy = (h - 1) / 2.0
            val (cra, cdec) = map(cx, cy)
            tangent = Tangent(cra, cdec)
            // Pairs: each catalogue star in the frame with the image star within 3 pixels of where it should be.
            val pairs = ArrayList<Triple<Double, Double, Pair<Double, Double>>>()
            val guess = wcs
            for (st in cat) {
                val p = if (guess != null) guess.pixel(st.ra, st.dec) else tan.project(st.ra, st.dec)?.let { (xi, eta) -> t.x(xi * 3600 / scale, -eta * 3600 / scale) to t.y(xi * 3600 / scale, -eta * 3600 / scale) }
                p ?: continue
                if (p.first !in 0.0..w.toDouble() || p.second !in 0.0..h.toDouble()) continue
                val near = stars.minByOrNull { hypot(it.x - p.first, it.y - p.second) } ?: continue
                if (hypot(near.x - p.first, near.y - p.second) > 3.0) continue
                val std = tangent.project(st.ra, st.dec) ?: continue
                pairs += Triple(near.x - cx, near.y - cy, std)
            }
            if (pairs.size < 6) return null
            val fx = fitAffine(pairs.map { Triple(it.first, it.second, it.third.first) }) ?: return null
            val fy = fitAffine(pairs.map { Triple(it.first, it.second, it.third.second) }) ?: return null
            // Recentre on the tangent point exactly.
            val (ra0, dec0) = tangent.unproject(fx[2], fy[2])
            val solved = Wcs(ra0, dec0, cx, cy, fx[0], fx[1], fy[0], fy[1])
            rms = sqrt(pairs.sumOf { (x, y, s) -> val ex = fx[0] * x + fx[1] * y + fx[2] - s.first; val ey = fy[0] * x + fy[1] * y + fy[2] - s.second; ex * ex + ey * ey } / pairs.size) * 3600
            matched = pairs.size
            wcs = solved
            map = { x, y -> solved.sky(x, y) }
        }
        val result = wcs ?: return null
        // A real match lands the stars within a pixel or so; a chance one doesn't.
        if (rms > 2.0 * result.scaleArcsec) return null
        return Solution(result, w, h, matched, rms)
    }

    /** Least squares v = a x + b y + c over [pts] (x, y, v); null when degenerate. */
    private fun fitAffine(pts: List<Triple<Double, Double, Double>>): DoubleArray? {
        var sxx = 0.0; var sxy = 0.0; var syy = 0.0; var sx = 0.0; var sy = 0.0; val n = pts.size.toDouble()
        var sxv = 0.0; var syv = 0.0; var sv = 0.0
        for ((x, y, v) in pts) { sxx += x * x; sxy += x * y; syy += y * y; sx += x; sy += y; sxv += x * v; syv += y * v; sv += v }
        val m = arrayOf(doubleArrayOf(sxx, sxy, sx), doubleArrayOf(sxy, syy, sy), doubleArrayOf(sx, sy, n))
        val r = doubleArrayOf(sxv, syv, sv)
        // Gaussian elimination with partial pivoting.
        for (c in 0 until 3) {
            val p = (c until 3).maxBy { abs(m[it][c]) }
            if (abs(m[p][c]) < 1e-12) return null
            val tm = m[c]; m[c] = m[p]; m[p] = tm; val tr = r[c]; r[c] = r[p]; r[p] = tr
            for (k in c + 1 until 3) { val f = m[k][c] / m[c][c]; for (j in c until 3) m[k][j] -= f * m[c][j]; r[k] -= f * r[c] }
        }
        val out = DoubleArray(3)
        for (c in 2 downTo 0) { var v = r[c]; for (j in c + 1 until 3) v -= m[c][j] * out[j]; out[c] = v / m[c][c] }
        return out
    }
}
