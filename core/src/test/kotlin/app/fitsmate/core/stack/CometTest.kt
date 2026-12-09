package app.fitsmate.core.stack

import app.fitsmate.core.FrameAnalyzer
import app.fitsmate.core.fitsBytes
import java.nio.file.Files
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Comet mode on synthetic subs: a comet drifting across a star field that is dithered and slowly rotating. */
class CometTest {
    private val w = 240
    private val h = 180
    private val bg = 1000.0
    private val stars = Random(11).let { r -> List(60) { Triple(r.nextDouble(5.0, 235.0), r.nextDouble(5.0, 175.0), r.nextDouble(2000.0, 20000.0)) } }

    private data class Pose(val dx: Double, val dy: Double, val theta: Double)

    private fun poses(n: Int) = List(n) { i -> val r = Random(70 + i); Pose(r.nextDouble(-5.0, 5.0), r.nextDouble(-5.0, 5.0), Math.toRadians(i * 0.1)) }

    /** Where the comet's nucleus is on the sky in sub [i]: steady motion against the stars. */
    private fun cometAt(i: Int, speed: Double) = (85.0 + speed * i) to (75.0 + 0.4 * speed * i)

    private fun toSky(p: Pose, x: Double, y: Double): Pair<Double, Double> {
        val ux = x - w / 2.0 - p.dx; val uy = y - h / 2.0 - p.dy
        val c = cos(-p.theta); val s = sin(-p.theta)
        return (c * ux - s * uy + w / 2.0) to (s * ux + c * uy + h / 2.0)
    }

    private fun toFrame(p: Pose, x: Double, y: Double): Pair<Double, Double> {
        val c = cos(p.theta); val s = sin(p.theta)
        val ux = x - w / 2.0; val uy = y - h / 2.0
        return (c * ux - s * uy + w / 2.0 + p.dx) to (s * ux + c * uy + h / 2.0 + p.dy)
    }

    private fun starLight(sx: Double, sy: Double): Double {
        var v = 0.0
        for ((a, b, f) in stars) {
            val d2 = (sx - a) * (sx - a) + (sy - b) * (sy - b)
            if (d2 < 100) v += f / (2 * Math.PI * 1.4 * 1.4) * exp(-d2 / (2 * 1.4 * 1.4))
        }
        return v
    }

    /** A coma (wide glow), a bright compact nucleus, and a short tail pointing up-left. */
    private fun cometLight(sx: Double, sy: Double, cx: Double, cy: Double): Double {
        val dx = sx - cx; val dy = sy - cy
        val d2 = dx * dx + dy * dy
        var v = 900 * exp(-d2 / (2 * 5.0 * 5.0)) + 2500 * exp(-d2 / (2 * 1.3 * 1.3))
        // Tail along (-1, -0.3), 25 px long.
        val along = -(dx * 0.958 + dy * 0.287); val across = -dx * 0.287 + dy * 0.958
        if (along > 0 && along < 25) v += 250 * exp(-along / 12) * exp(-across * across / (2 * 3.0 * 3.0))
        return v
    }

    private fun sub(p: Pose, i: Int, speed: Double, withComet: Boolean, seed: Int): ByteArray {
        val r = Random(seed)
        val (cx, cy) = cometAt(i, speed)
        val cells = Array(h) { y -> DoubleArray(w) { x ->
            val (sx, sy) = toSky(p, x.toDouble(), y.toDouble())
            bg + starLight(sx, sy) + if (withComet) cometLight(sx, sy, cx, cy) else 0.0
        } }
        val time = "2025-01-%02dT%02d:%02d:%02d".format(14, 20 + (i * 30) / 3600, (i * 30 / 60) % 60, (i * 30) % 60)
        return fitsBytes(2 * w, 2 * h, extraCards = listOf("BAYERPAT= 'RGGB'", "EXPTIME =                 30.0", "DATE-OBS= '$time'", "OBJECT  = 'C/2025 A1'")) { _, x, y ->
            (cells[y / 2][x / 2] + r.nextDouble(-1.0, 1.0) * 20 * kotlin.math.sqrt(3.0)).roundToInt().coerceIn(0, 65535)
        }
    }

    private fun inputs(n: Int, speed: Double, withComet: Boolean = true, timed: Boolean = true): List<Stacker.Input> {
        val ps = poses(n)
        return ps.mapIndexed { i, p ->
            var b = sub(p, i, speed, withComet, 300 + i)
            if (!timed) b = String(b, Charsets.ISO_8859_1).replace(Regex("DATE-OBS= '[^']*'")) { m -> "COMMENT".padEnd(m.value.length) }.toByteArray(Charsets.ISO_8859_1)
            Stacker.Input("c$i") { it(b.inputStream()) }
        }
    }

    private fun expectedNucleus(r: Stacker.Result, speed: Double): Pair<Double, Double> {
        val ref = r.reference.removePrefix("c").toInt()
        val (cx, cy) = cometAt(ref, speed)
        val (fx, fy) = toFrame(poses(20)[ref], cx, cy)
        return fx - r.originX to fy - r.originY
    }

    @Test fun stacksOnTheMovingComet() {
        val dir = Files.createTempDirectory("comet").toFile()
        val speed = 0.9
        val log = ArrayList<String>()
        val plain = Stacker(dir).stack(inputs(20, speed), Stacker.Options(resolution = Resolution.HALF))
        val r = Stacker(dir).stack(inputs(20, speed), Stacker.Options(comet = true), log = { log += it })
        log.filter { it.startsWith("Comet") }.forEach(::println)
        val c = assertNotNull(r.comet)
        assertTrue(c.found, c.message)
        assertTrue(c.tracked >= 16, "nucleus followed in ${c.tracked} subs")
        // 0.9 px per 30 s sub, along (1, 0.4): about 116 px an hour.
        assertTrue(kotlin.math.abs(c.pixelsPerHour - 0.9 * 120 * hypot(1.0, 0.4)) < 8, "speed ${c.pixelsPerHour}")

        val (ex, ey) = expectedNucleus(r, speed)
        assertTrue(hypot(c.nucleusX - ex, c.nucleusY - ey) < 0.7, "nucleus at ${c.nucleusX},${c.nucleusY}, expected $ex,$ey")

        // In the normal stack the comet is a streak; on the comet it is round.
        val g = 1
        val (pex, pey) = expectedNucleus(plain, speed)
        val streak = Comet.elongation(plain.channels[g], plain.width, plain.height, pex + 8.5, pey + 3.4, 12)
        val round = Comet.elongation(c.cometOnly!![g], r.width, r.height, ex, ey, 6)
        val combined = Comet.elongation(r.channels[g], r.width, r.height, ex, ey, 6)
        println("elongation: star stack %.2f, comet stack %.2f, combined %.2f".format(streak, round, combined))
        assertTrue(streak > 1.3, "plain stack should smear the comet ($streak)")
        assertTrue(round < 1.4, "comet stack should keep it round ($round)")
        assertTrue(combined < 1.4, "combined image should keep it round ($combined)")

        // Stars are still sharp and where they belong in the combined image, and the star-only
        // image has no comet left at the nucleus.
        val ref = poses(20)[r.reference.removePrefix("c").toInt()]
        val found = FrameAnalyzer().findStars(r.channels[g].map { if (it.isFinite()) it else bg.toFloat() }.toFloatArray(), r.width, r.height, 1e9, max = 40)
        val errs = found.mapNotNull { s ->
            if (hypot(s.x - ex, s.y - ey) < 20) return@mapNotNull null
            stars.minOf { (a, b, _) -> val (fx, fy) = toFrame(ref, a, b); hypot(fx - r.originX - s.x, fy - r.originY - s.y) }
        }
        assertTrue(errs.sorted()[errs.size / 2] < 0.15, "stars off by ${errs.sorted()[errs.size / 2]}")
        val so = c.starsOnly!![g]
        val i = ey.roundToInt() * r.width + ex.roundToInt()
        val skyLevel = Comet.stats(so).first
        assertTrue(so[i] - skyLevel < 60, "comet left in the star-only image: ${so[i] - skyLevel} above the sky")
        assertTrue(r.channels[g][i] - skyLevel > 1500, "comet missing from the combined image")
        dir.deleteRecursively()
    }

    @Test fun usesSubOrderWithoutTimes() {
        val dir = Files.createTempDirectory("comet").toFile()
        val r = Stacker(dir).stack(inputs(20, 0.9, timed = false), Stacker.Options(comet = true))
        val c = assertNotNull(r.comet)
        assertTrue(c.found, c.message)
        assertTrue(c.pixelsPerHour.isNaN())
        val (ex, ey) = expectedNucleus(r, 0.9)
        assertTrue(hypot(c.nucleusX - ex, c.nucleusY - ey) < 0.7, "nucleus at ${c.nucleusX},${c.nucleusY}, expected $ex,$ey")
        dir.deleteRecursively()
    }

    @Test fun followsAFastComet() {
        val dir = Files.createTempDirectory("comet").toFile()
        val r = Stacker(dir).stack(inputs(20, 3.0), Stacker.Options(comet = true))
        val c = assertNotNull(r.comet)
        assertTrue(c.found, c.message)
        val (ex, ey) = expectedNucleus(r, 3.0)
        assertTrue(hypot(c.nucleusX - ex, c.nucleusY - ey) < 0.7, "nucleus at ${c.nucleusX},${c.nucleusY}, expected $ex,$ey")
        assertTrue(Comet.elongation(c.cometOnly!![1], r.width, r.height, ex, ey, 6) < 1.4)
        dir.deleteRecursively()
    }

    @Test fun saysSoWhenThereIsNoComet() {
        val dir = Files.createTempDirectory("comet").toFile()
        val r = Stacker(dir).stack(inputs(12, 0.0, withComet = false), Stacker.Options(comet = true))
        val c = assertNotNull(r.comet)
        assertFalse(c.found)
        assertEquals(12, r.stacked)
        dir.deleteRecursively()
    }

    @Test fun readsCaptureTimes() {
        assertEquals(1736886202.0 + 15, Comet.timeOf(app.fitsmate.core.FitsHeader(listOf(
            app.fitsmate.core.FitsCard("DATE-OBS", "'2025-01-14T20:23:22'", null), app.fitsmate.core.FitsCard("EXPTIME", "30", null))), "x"))
        assertEquals(1736886202.0, Comet.timeFromName("Light_C2025 A1_30.0s_IRCUT_20250114-202322.fit"))
    }
}
