package app.fitsmate.core.stack

import app.fitsmate.core.Fits
import app.fitsmate.core.FrameAnalyzer
import app.fitsmate.core.fitsBytes
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.math.abs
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

class StackerTest {
    private val w = 220
    private val h = 170
    private val bg = 1000.0
    private val noise = 20.0
    private val rnd = Random(3)
    private val stars = List(55) { Triple(rnd.nextDouble(8.0, w - 8.0), rnd.nextDouble(8.0, h - 8.0), rnd.nextDouble(1500.0, 20000.0)) }

    private data class Pose(val dx: Double, val dy: Double, val theta: Double)

    /** Frame position of a sky point (field rotation about the centre plus drift). */
    private fun toFrame(p: Pose, x: Double, y: Double): Pair<Double, Double> {
        val cx = w / 2.0; val cy = h / 2.0
        val c = cos(p.theta); val s = sin(p.theta)
        return (c * (x - cx) - s * (y - cy) + cx + p.dx) to (s * (x - cx) + c * (y - cy) + cy + p.dy)
    }

    private fun toSky(p: Pose, x: Double, y: Double): Pair<Double, Double> {
        val cx = w / 2.0; val cy = h / 2.0
        val c = cos(-p.theta); val s = sin(-p.theta)
        val ux = x - cx - p.dx; val uy = y - cy - p.dy
        return (c * ux - s * uy + cx) to (s * ux + c * uy + cy)
    }

    private fun model(p: Pose, x: Double, y: Double): Double {
        val (sx, sy) = toSky(p, x, y)
        var v = bg
        for ((a, b, f) in stars) {
            val d2 = (sx - a) * (sx - a) + (sy - b) * (sy - b)
            if (d2 < 100) v += f / (2 * Math.PI * 1.4 * 1.4) * exp(-d2 / (2 * 1.4 * 1.4))
        }
        return v
    }

    private val poses = List(20) { i -> Pose(rnd.nextDouble(-6.0, 6.0), rnd.nextDouble(-6.0, 6.0), Math.toRadians(i * 0.15)) }
    private val hotPixels = List(30) { rnd.nextInt(2 * w) to rnd.nextInt(2 * h) }

    /** RGGB raw frame at twice the resolution; frame 5 carries a satellite trail. */
    private fun frame(i: Int): ByteArray {
        val p = poses[i]
        val r = Random(100 + i)
        val cells = Array(h) { y -> DoubleArray(w) { x -> model(p, x.toDouble(), y.toDouble()) } }
        return fitsBytes(2 * w, 2 * h, extraCards = listOf("BAYERPAT= 'RGGB'", "EXPTIME =                 15.0", "OBJECT  = 'M45'")) { _, x, y ->
            var v = cells[y / 2][x / 2] + r.nextDouble(-1.0, 1.0) * noise * sqrt(3.0)
            if (i == 5 && abs(y / 2 - (0.6 * (x / 2) + 20)) < 1.2) v += 600
            if ((x to y) in hotPixels) v += 8000
            v.roundToInt().coerceIn(0, 65535)
        }
    }

    private val frames by lazy { List(poses.size) { i -> frame(i) } }

    private fun inputs() = frames.mapIndexed { i, b -> Stacker.Input("f$i") { block -> block(b.inputStream()) } }

    private fun check(result: Stacker.Result) {
        val refIdx = result.reference.removePrefix("f").toInt()
        val ref = poses[refIdx]
        val g = result.channels[1]
        // Residual against the noise-free sky, away from stars and the edges.
        val res = ArrayList<Double>()
        var worst = 0.0
        for (y in 15 until h - 15) for (x in 15 until w - 15) {
            val (sx, sy) = toSky(ref, x.toDouble(), y.toDouble())
            if (stars.any { hypot(it.first - sx, it.second - sy) < 6 }) continue
            val d = g[y * w + x] - model(ref, x.toDouble(), y.toDouble())
            res += d
            worst = maxOf(worst, abs(d))
        }
        val rms = sqrt(res.sumOf { it * it } / res.size)
        val single = noise / sqrt(2.0)
        println("${result.method}: rms=%.2f worst=%.1f single=%.1f rejected=%.2f%%".format(rms, worst, single, result.rejectedPercent) + " reason=" + result.reason)
        assertTrue(rms < single / sqrt(20.0) * 1.6, "noise should drop by about sqrt(N): $rms")
        assertTrue(worst < 25, "trail and hot pixels should be rejected, worst residual $worst")
        // Stars land where they should.
        val found = FrameAnalyzer().findStars(g, w, h, 1e9)
        val errs = found.take(20).map { s ->
            stars.minOf { (a, b, _) -> val (fx, fy) = toFrame(ref, a, b); hypot(fx - s.x, fy - s.y) }
        }
        // Median, since a few close pairs blend into one detection.
        val med = errs.sorted()[errs.size / 2]
        assertTrue(med < 0.1, "star positions off by $med")
    }

    @Test fun stacksWithEachMethod() {
        val dir = Files.createTempDirectory("stack").toFile()
        for (m in listOf(RejectMethod.WINSORIZED, RejectMethod.GESDT, RejectMethod.AUTO)) {
            val r = Stacker(dir).stack(inputs(), Stacker.Options(method = m))
            assertEquals(20, r.stacked)
            assertEquals(300.0, r.totalExposure)
            check(r)
            if (m == RejectMethod.AUTO) {
                assertEquals(2, r.trials.size)
                assertTrue(r.method != RejectMethod.AUTO && r.reason.isNotBlank())
            }
        }
        assertTrue(dir.listFiles()!!.isEmpty(), "work files cleaned up")
    }

    @Test fun writesReadableFits() {
        val dir = Files.createTempDirectory("stack").toFile()
        val r = Stacker(dir).stack(inputs().take(6), Stacker.Options(method = RejectMethod.AUTO))
        assertEquals(RejectMethod.WINSORIZED, r.method) // too few frames for GESD
        val out = ByteArrayOutputStream()
        r.writeFits(out)
        assertEquals(0, out.size() % 2880)
        val img = Fits.readImage(out.toByteArray().inputStream())
        assertEquals(3, img.planes.size)
        assertEquals(w, img.width)
        assertEquals(6, img.header.int("STACKCNT"))
        assertEquals("M45", img.header.string("OBJECT"))
        assertEquals(r.channels[1][w * 80 + 100], img.planes[1][w * 80 + 100])
        assertEquals(w * h, r.preview().size)
    }

    @Test fun gesdCriticalValuesMatchRosnerTable() {
        val t = GesdTable()
        assertEquals(2.71, t.lambda(20, 1), 0.02)
        assertEquals(3.13, t.lambda(50, 1), 0.02)
        assertEquals(1.96, GesdTable.normalQuantile(0.975), 0.001)
        assertEquals(2.228, GesdTable.tQuantile(0.975, 10.0), 0.01)
    }

    @Test fun bothMethodsRejectAnOutlier() {
        val vals = floatArrayOf(100f, 101f, 99f, 102f, 98f, 100f, 101f, 99f, 500f, 100f, 101f, 99f, 100f, 98f, 102f, 100f)
        val wts = DoubleArray(vals.size) { 1.0 }
        val c = Combiner(vals.size, GesdTable())
        for (m in listOf(RejectMethod.WINSORIZED, RejectMethod.GESDT)) {
            assertEquals(100.0, c.combine(vals, wts, vals.size, m).toDouble(), 0.5)
            assertEquals(1, c.lastRejected, "$m")
        }
    }
}
