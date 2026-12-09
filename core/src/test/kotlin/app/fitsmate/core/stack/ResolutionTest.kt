package app.fitsmate.core.stack

import app.fitsmate.core.fitsBytes
import java.nio.file.Files
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Full-resolution debayering and Bayer drizzle against half size, on raw RGGB subs of a sharp,
 * undersampled sky (stars about 1.6 sensor pixels across, like a Seestar on a good night), dithered
 * by fractions of a pixel and turning a little, as an alt-az smart telescope does.
 */
class ResolutionTest {
    private val w = 240; private val h = 180
    private val bg = 800.0
    private val noise = 6.0
    private val sigma = 0.7 // sensor pixels: FWHM 1.65

    private val stars = Random(7).let { r -> List(70) { Triple(r.nextDouble(12.0, w - 12.0), r.nextDouble(12.0, h - 12.0), r.nextDouble(3000.0, 30000.0)) } }

    private data class Pose(val dx: Double, val dy: Double, val theta: Double)

    private val poses = List(28) { i -> val r = Random(100 + i); Pose(r.nextDouble(-4.0, 4.0), r.nextDouble(-4.0, 4.0), Math.toRadians(r.nextDouble(-1.5, 1.5))) }

    /** Sky position of sensor pixel x, y under pose [p]. */
    private fun toSky(p: Pose, x: Double, y: Double): Pair<Double, Double> {
        val cx = w / 2.0; val cy = h / 2.0
        val ux = x - cx - p.dx; val uy = y - cy - p.dy
        val c = cos(-p.theta); val s = sin(-p.theta)
        return (c * ux - s * uy + cx) to (s * ux + c * uy + cy)
    }

    private fun toSensor(p: Pose, sx: Double, sy: Double): Pair<Double, Double> {
        val cx = w / 2.0; val cy = h / 2.0
        val c = cos(p.theta); val s = sin(p.theta)
        return (c * (sx - cx) - s * (sy - cy) + cx + p.dx) to (s * (sx - cx) + c * (sy - cy) + cy + p.dy)
    }

    /** Light in one sensor pixel (integrated over it, 3×3 samples), white stars on a grey sky. */
    private fun skyAt(p: Pose, x: Int, y: Int): Double {
        var v = 0.0
        for (a in 0 until 3) for (b in 0 until 3) {
            val (sx, sy) = toSky(p, x - 1 / 3.0 + a / 3.0, y - 1 / 3.0 + b / 3.0)
            for ((u, q, f) in stars) {
                val d2 = (sx - u) * (sx - u) + (sy - q) * (sy - q)
                if (d2 < 30) v += f / (2 * Math.PI * sigma * sigma) * exp(-d2 / (2 * sigma * sigma))
            }
        }
        return bg + v / 9
    }

    private fun inputs(): List<Stacker.Input> = poses.mapIndexed { i, p ->
        val r = Random(500 + i)
        val b = fitsBytes(w, h, extraCards = listOf("BAYERPAT= 'RGGB'", "EXPTIME =                 10.0")) { _, x, y ->
            (skyAt(p, x, y) + r.nextDouble(-1.0, 1.0) * noise * sqrt(3.0)).roundToInt().coerceIn(0, 65535)
        }
        Stacker.Input("s$i") { it(b.inputStream()) }
    }

    /** Median FWHM (in sensor pixels) and position error of the brightest isolated stars in the green plane. */
    private fun measure(r: Stacker.Result): Pair<Double, Double> {
        val ref = poses[r.reference.removePrefix("s").toInt()]
        val g = r.channels[1]
        // Output pixels per sensor pixel: half size is 0.5.
        val k = r.scale / 2
        val fwhms = ArrayList<Double>(); val errs = ArrayList<Double>()
        for ((u, q, f) in stars.sortedByDescending { it.third }) {
            if (stars.any { (a, b, _) -> (a != u || b != q) && hypot(a - u, b - q) < 8 }) continue
            val (fx, fy) = toSensor(ref, u, q)
            // Sensor pixel x lies at half-size coordinate (x - 0.5) / 2.
            val ox = (fx - 0.5) * k - r.originX; val oy = (fy - 0.5) * k - r.originY
            val rad = (4 * k).roundToInt().coerceAtLeast(2)
            val cx = ox.roundToInt(); val cy = oy.roundToInt()
            if (cx - rad - 2 < 0 || cy - rad - 2 < 0 || cx + rad + 2 >= r.width || cy + rad + 2 >= r.height) continue
            val ring = ArrayList<Double>()
            for (y in cy - rad - 2..cy + rad + 2) for (x in cx - rad - 2..cx + rad + 2) if (hypot((x - cx).toDouble(), (y - cy).toDouble()) > rad) g[y * r.width + x].takeIf { it.isFinite() }?.let { ring += it.toDouble() }
            val back = ring.sorted()[ring.size / 2]
            var s = 0.0; var sx = 0.0; var sy = 0.0
            for (y in cy - rad..cy + rad) for (x in cx - rad..cx + rad) { val v = g[y * r.width + x] - back; if (v.isFinite() && v > 0) { s += v; sx += v * x; sy += v * y } }
            val mx = sx / s; val my = sy / s
            var m2 = 0.0
            for (y in cy - rad..cy + rad) for (x in cx - rad..cx + rad) { val v = g[y * r.width + x] - back; if (v.isFinite() && v > 0) m2 += v * ((x - mx) * (x - mx) + (y - my) * (y - my)) }
            fwhms += 2.355 * sqrt(m2 / s / 2) / k
            errs += hypot(mx - ox, my - oy) / k
            if (fwhms.size >= 15) break
        }
        return fwhms.sorted()[fwhms.size / 2] to errs.sorted()[errs.size / 2]
    }

    private fun stack(res: Resolution, log: MutableList<String> = ArrayList()) =
        Stacker(Files.createTempDirectory("res").toFile()).stack(inputs(), Stacker.Options(method = RejectMethod.WINSORIZED, resolution = res), log = { log += it })

    @Test fun fullResolutionIsSharperThanHalfAndDrizzleSharperStill() {
        val half = stack(Resolution.HALF)
        val fullLog = ArrayList<String>()
        val full = stack(Resolution.AUTO, fullLog)
        val drizzleLog = ArrayList<String>()
        val drizzle = stack(Resolution.DRIZZLE, drizzleLog)
        assertEquals(1.0, half.scale, 1e-9); assertEquals(2.0, full.scale, 1e-9); assertEquals(4.0, drizzle.scale, 1e-9)
        assertTrue(fullLog.any { "Resolution: Full resolution" in it }, fullLog.joinToString("\n"))
        assertTrue(full.width in 2 * half.width - 4..2 * half.width + 4, "full ${full.width} vs half ${half.width}")
        val (fh, eh) = measure(half); val (ff, ef) = measure(full); val (fd, ed) = measure(drizzle)
        println("FWHM in sensor pixels: half %.2f, full %.2f, drizzle %.2f; position error: %.3f, %.3f, %.3f".format(fh, ff, fd, eh, ef, ed))
        assertTrue(ff < 0.85 * fh, "full resolution should be sharper: $ff vs $fh")
        assertTrue(fd < ff, "drizzle should be sharper than interpolation: $fd vs $ff")
        assertTrue(ef < 0.15 && ed < 0.15, "stars in the right place: full $ef, drizzle $ed")
        // No holes inside the drizzled image, and no colour cast on the grey sky.
        fun inner(r: Stacker.Result) = (r.height / 4 until 3 * r.height / 4).flatMap { y -> (r.width / 4 until 3 * r.width / 4).map { y * r.width + it } }
        for (c in 0 until 3) assertTrue(inner(drizzle).all { drizzle.channels[c][it].isFinite() }, "drizzle colour $c has holes")
        for (r in listOf(full, drizzle)) {
            fun med(c: Int) = inner(r).map { r.channels[c][it] }.sorted().let { it[it.size / 2] }
            assertEquals(1.0, med(0) / med(1).toDouble(), 0.01); assertEquals(1.0, med(2) / med(1).toDouble(), 0.01)
        }
    }

    @Test fun autoDropsToHalfWhenTheCanvasWouldBeTooBig() {
        val log = ArrayList<String>()
        val r = Stacker(Files.createTempDirectory("res").toFile()).stack(inputs().take(6), Stacker.Options(resolution = Resolution.DRIZZLE, maxCanvasPixels = 3L * w * h / 4), log = { log += it })
        assertEquals(1.0, r.scale, 1e-9, log.joinToString("\n"))
        assertTrue(log.any { "Drizzle ×2 left out" in it } && log.any { "Full resolution left out" in it }, log.joinToString("\n"))
    }

    @Test fun fullDebayerKeepsAnEvenFieldEven() {
        val raw = FloatArray(16 * 12) { i -> val x = i % 16; val y = i / 16; when ((y % 2) * 2 + x % 2) { 0 -> 100f; 3 -> 50f; else -> 200f } }
        val (r, g, b) = Stacker.debayerFull(raw, 16, 12, "RGGB")
        for (i in raw.indices) { assertEquals(100f, r[i], 1e-3f); assertEquals(200f, g[i], 1e-3f); assertEquals(50f, b[i], 1e-3f) }
    }
}
