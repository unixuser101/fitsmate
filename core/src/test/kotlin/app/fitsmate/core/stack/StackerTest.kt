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
    private val noise = 20.0
    /** Half size: these tests check positions and noise in half-size pixels. */
    private val half = Stacker.Options(resolution = Resolution.HALF)

    private data class Pose(
        val dx: Double, val dy: Double, val theta: Double, val bg: Double = 1000.0, val trail: Boolean = false,
        val night: Int = 0, val hot: Boolean = true,
        /** Another telescope: frame pixels per sky unit, flipped sensor, frame size, brightness. */
        val scale: Double = 1.0, val mirror: Boolean = false, val fw: Int = 220, val fh: Int = 170, val gain: Double = 1.0,
        /** Vignetting and a dust shadow, fixed on the sensor, as a flat would record them. */
        val vignette: Boolean = false,
        /** Barrel distortion of the lens, fixed on the sensor: a frame point r from the centre shows the sky at r (1 + k r²). */
        val barrel: Double = 0.0,
        /** Warm pixels' dark current, as a multiple of [warmPixels] (the dark has 1×). */
        val warm: Double = 0.0,
    )

    /** A synthetic sky (stars spread wider than one frame) and frames looking at it. */
    private class Sky(seed: Int, x0: Double, y0: Double, x1: Double, y1: Double, count: Int) {
        val rnd = Random(seed)
        val stars = List(count) { Triple(rnd.nextDouble(x0, x1), rnd.nextDouble(y0, y1), rnd.nextDouble(1500.0, 20000.0)) }
    }

    private val sky = Sky(3, 8.0, 8.0, 212.0, 162.0, 55)
    private val bigSky = Sky(4, -10.0, -10.0, 390.0, 300.0, 200)
    /** Warm pixels with their dark current in a reference dark: fixed on the sensor. */
    private val warmPixels = Random(19).let { r -> (0 until 600).associate { (r.nextInt(2 * w) to r.nextInt(2 * h)) to r.nextDouble(150.0, 2500.0) } }
    private val hotPixels = Random(9).let { r -> List(30) { r.nextInt(2 * w) to r.nextInt(2 * h) }.toSet() }

    /** Frame position of a sky point: rotation about the frame centre, then a shift. */
    private fun toFrame(p: Pose, x: Double, y: Double): Pair<Double, Double> {
        val cx = w / 2.0; val cy = h / 2.0
        val c = cos(p.theta) * p.scale; val s = sin(p.theta) * p.scale
        var u = c * (x - cx) - s * (y - cy)
        val v = s * (x - cx) + c * (y - cy)
        if (p.mirror) u = -u
        return (u + p.fw / 2.0 + p.dx) to (v + p.fh / 2.0 + p.dy)
    }

    private fun toSky(p: Pose, x: Double, y: Double): Pair<Double, Double> {
        val cx = w / 2.0; val cy = h / 2.0
        var ux = x - p.fw / 2.0 - p.dx; val uy = y - p.fh / 2.0 - p.dy
        if (p.mirror) ux = -ux
        val c = cos(-p.theta) / p.scale; val s = sin(-p.theta) / p.scale
        return (c * ux - s * uy + cx) to (s * ux + c * uy + cy)
    }

    private fun skyValue(sky: Sky, sx: Double, sy: Double): Double {
        var v = 0.0
        for ((a, b, f) in sky.stars) {
            val d2 = (sx - a) * (sx - a) + (sy - b) * (sy - b)
            if (d2 < 100) v += f / (2 * Math.PI * 1.4 * 1.4) * exp(-d2 / (2 * 1.4 * 1.4))
        }
        return v
    }

    /** Dark current pattern per night (fixed in sensor coordinates). */
    private fun darkLevel(night: Int, x: Int, y: Int) = if (night == 0) 0.0 else 150.0 + ((x * 7 + y * 13 * night) % 50)

    /** RGGB raw frame at twice the resolution. */
    private fun frame(sky: Sky, p: Pose, seed: Int): ByteArray {
        val r = Random(seed)
        // Flux per frame pixel: sky density times pixel area, times the telescope's throughput.
        val cells = Array(p.fh) { y -> DoubleArray(p.fw) { x -> val (ux, uy) = lens(p, x.toDouble(), y.toDouble()); val (sx, sy) = toSky(p, ux, uy); p.bg + p.gain * skyValue(sky, sx, sy) / (p.scale * p.scale) } }
        return fitsBytes(2 * p.fw, 2 * p.fh, extraCards = listOf("BAYERPAT= 'RGGB'", "EXPTIME =                 15.0", "OBJECT  = 'M45'")) { _, x, y ->
            var v = cells[y / 2][x / 2] * (if (p.vignette) optics(x, y, p) else 1.0) + r.nextDouble(-1.0, 1.0) * noise * sqrt(3.0) + darkLevel(p.night, x, y)
            if (p.trail && abs(y / 2 - (0.6 * (x / 2) + 20)) < 1.2) v += 600
            if (p.hot && (x to y) in hotPixels) v += 8000
            if (p.warm > 0) v += p.warm * (warmPixels[x to y] ?: 0.0)
            v.roundToInt().coerceIn(0, 65535)
        }
    }

    /** Where frame point x, y would be without the lens's distortion. */
    private fun lens(p: Pose, x: Double, y: Double): Pair<Double, Double> {
        if (p.barrel == 0.0) return x to y
        val dx = x - p.fw / 2.0; val dy = y - p.fh / 2.0
        val f = 1 + p.barrel * (dx * dx + dy * dy)
        return (p.fw / 2.0 + dx * f) to (p.fh / 2.0 + dy * f)
    }

    /** Light reaching raw pixel x, y: 1 in the centre, 0.6 in the corners, 0.75 under a dust mote. */
    private fun optics(x: Int, y: Int, p: Pose): Double {
        val r = hypot(x - p.fw.toDouble(), y - p.fh.toDouble()) / hypot(p.fw.toDouble(), p.fh.toDouble())
        val dust = if (hypot(x - 150.0, y - 120.0) < 18) 0.75 else 1.0
        return (1 - 0.4 * r * r) * dust
    }

    /** A flat: an even light through the optics, with the panel's colour, plus the camera offset 200. */
    private fun flatFrame(p: Pose, seed: Int): ByteArray {
        val r = Random(seed)
        return fitsBytes(2 * p.fw, 2 * p.fh, extraCards = listOf("BAYERPAT= 'RGGB'")) { _, x, y ->
            val panel = when ((y % 2) * 2 + x % 2) { 0 -> 0.7; 3 -> 0.55; else -> 1.0 }
            (200 + 20000 * panel * optics(x, y, p) + r.nextDouble(-30.0, 30.0)).roundToInt()
        }
    }

    private fun darkFrame(night: Int, fw: Int, fh: Int) = fitsBytes(2 * fw, 2 * fh, extraCards = listOf("BAYERPAT= 'RGGB'")) { _, x, y -> darkLevel(night, x, y).roundToInt() }

    private fun inputs(sky: Sky, poses: List<Pose>): List<Stacker.Input> {
        val darks = poses.distinctBy { it.night }.associate { p -> p.night to darkFrame(p.night, p.fw, p.fh).let { b -> Stacker.Input("dark${p.night}") { it(b.inputStream()) } } }
        return poses.mapIndexed { i, p -> val b = frame(sky, p, 100 + i); Stacker.Input("f$i", darks[p.night]) { it(b.inputStream()) } }
    }

    /**
     * Checks the stack against the noise-free sky: residual noise away from stars, worst
     * residual (trails, hot pixels, darks) and where the stars landed.
     */
    private fun check(result: Stacker.Result, sky: Sky, poses: List<Pose>, maxRms: Double, label: String, minCoverage: Int = 1) {
        val ref = poses[result.reference.removePrefix("f").toInt()]
        val g = result.channels[1]
        val res = ArrayList<Double>()
        var worst = 0.0
        for (y in 10 until result.height - 10) for (x in 10 until result.width - 10) {
            val v = g[y * result.width + x]
            if (!v.isFinite() || result.coverage[y * result.width + x] < minCoverage) continue
            val (sx, sy) = toSky(ref, (x + result.originX) / result.scale, (y + result.originY) / result.scale)
            if (sky.stars.any { hypot(it.first - sx, it.second - sy) < 6 }) continue
            val d = v - (ref.bg + ref.gain * skyValue(sky, sx, sy) / (ref.scale * ref.scale))
            res += d
            worst = maxOf(worst, abs(d))
        }
        val rms = sqrt(res.sumOf { it * it } / res.size)
        println("$label ${result.method}: ${result.width}x${result.height} panels=${result.panels} rms=%.2f worst=%.1f rejected=%.2f%%".format(rms, worst, result.rejectedPercent) + " reason=" + result.reason)
        assertTrue(rms < maxRms, "$label residual noise $rms")
        // About 6 sigma of the expected stack noise: anything bigger is an artefact.
        assertTrue(worst < maxOf(30.0, 6 * maxRms / 1.6), "$label: trail, hot pixels and darks should be gone, worst residual $worst")
        // The brightest detections in deep (overlapping) areas grow into blends, so use many stars.
        val found = FrameAnalyzer().findStars(g.map { if (it.isFinite()) it else ref.bg.toFloat() }.toFloatArray(), result.width, result.height, 1e9, max = 80)
        val errs = found.map { s ->
            sky.stars.minOf { (a, b, _) -> val (fx, fy) = toFrame(ref, a, b); hypot(fx * result.scale - result.originX - s.x, fy * result.scale - result.originY - s.y) }
        }
        // Median, since a few close pairs blend into one detection.
        val med = errs.sorted()[errs.size / 2]
        assertTrue(med < 0.1, "$label star positions off by $med")
    }

    private val singlePoses = List(20) { i ->
        val r = Random(50 + i)
        Pose(r.nextDouble(-6.0, 6.0), r.nextDouble(-6.0, 6.0), Math.toRadians(i * 0.15), trail = i == 5)
    }

    /** Several subs at once, in memory or on disk, must give exactly the one-at-a-time stack, and show it growing. */
    @Test fun parallelAndInMemoryMatchSerialOnDisk() {
        val frames = inputs(sky, singlePoses)
        val serial = Stacker(Files.createTempDirectory("stack1").toFile()).stack(frames, Stacker.Options(method = RejectMethod.WINSORIZED, threads = 1, memoryBudget = 0, resolution = Resolution.HALF))
        val previews = java.util.Collections.synchronizedList(ArrayList<Stacker.LivePreview>())
        val parallel = Stacker(Files.createTempDirectory("stack4").toFile()).stack(frames, Stacker.Options(method = RejectMethod.WINSORIZED, threads = 4, resolution = Resolution.HALF),
            onPreview = { previews += it })
        assertEquals(serial.width, parallel.width); assertEquals(serial.height, parallel.height)
        assertEquals(serial.reference, parallel.reference)
        for (c in serial.channels.indices) assertTrue(serial.channels[c].contentEquals(parallel.channels[c]), "channel $c differs")
        assertTrue(previews.isNotEmpty(), "no live preview")
        val last = previews.last()
        assertEquals(20, last.added)
        assertEquals(last.width * last.height, last.argb.size)
        assertTrue(last.argb.any { it and 0xFFFFFF != 0 }, "live preview is black")
    }

    /** Nothing from a stack stays reachable afterwards: memory after many stacks is back where it started. */
    @Test fun memoryIsReleasedAfterStacking() {
        val frames = inputs(sky, singlePoses)
        val rt = Runtime.getRuntime()
        fun used(): Long { repeat(3) { System.gc(); Thread.sleep(50) }; return rt.totalMemory() - rt.freeMemory() }
        Stacker(Files.createTempDirectory("warm").toFile()).stack(frames, Stacker.Options(method = RejectMethod.WINSORIZED, comet = true))
        val before = used()
        repeat(5) { Stacker(Files.createTempDirectory("leak").toFile()).stack(frames, Stacker.Options(method = RejectMethod.WINSORIZED, comet = true), onPreview = {}) }
        val after = used()
        println("memory before %.1f MB, after 5 stacks %.1f MB".format(before / 1e6, after / 1e6))
        assertTrue(after - before < 20_000_000, "memory grew by ${(after - before) / 1e6} MB over 5 stacks")
    }

    @Test fun stacksWithEachMethod() {
        val dir = Files.createTempDirectory("stack").toFile()
        val frames = inputs(sky, singlePoses)
        for (m in listOf(RejectMethod.WINSORIZED, RejectMethod.GESDT, RejectMethod.AUTO)) {
            val r = Stacker(dir).stack(frames, Stacker.Options(method = m, resolution = Resolution.HALF))
            assertEquals(20, r.stacked)
            assertEquals(300.0, r.totalExposure)
            assertTrue(!r.isMosaic)
            check(r, sky, singlePoses, noise / sqrt(2.0) / sqrt(20.0) * 1.6, "single")
            if (m == RejectMethod.AUTO) {
                assertEquals(2, r.trials.size)
                assertTrue(r.method != RejectMethod.AUTO && r.reason.isNotBlank())
            }
        }
        assertTrue(dir.listFiles()!!.isEmpty(), "work files cleaned up")
    }

    /**
     * Undithered subs drifting slowly, no darks: each hot pixel lands on nearly the same sky in
     * many subs in a row, so rejection can't see it as an outlier and it stacks into a streak
     * ("walking noise"). Cosmetic correction removes them before stacking.
     */
    @Test fun cosmeticCorrectionStopsWalkingNoise() {
        val poses = List(16) { i -> Pose(-1.0 + i * 0.07, -0.5 + i * 0.04, 0.0) }
        val frames = poses.mapIndexed { i, p -> val b = frame(sky, p, 300 + i); Stacker.Input("f$i") { it(b.inputStream()) } }
        fun worst(r: Stacker.Result): Double {
            val ref = poses[r.reference.removePrefix("f").toInt()]
            var worst = 0.0
            for (c in r.channels.indices) for (y in 10 until r.height - 10) for (x in 10 until r.width - 10) {
                val v = r.channels[c][y * r.width + x]
                if (!v.isFinite()) continue
                val (sx, sy) = toSky(ref, (x + r.originX) / r.scale, (y + r.originY) / r.scale)
                if (sky.stars.any { hypot(it.first - sx, it.second - sy) < 6 }) continue
                worst = maxOf(worst, abs(v - (ref.bg + skyValue(sky, sx, sy))))
            }
            return worst
        }
        val opts = Stacker.Options(method = RejectMethod.WINSORIZED, resolution = Resolution.HALF)
        val without = Stacker(Files.createTempDirectory("hot0").toFile()).stack(frames, opts.copy(cosmetic = false))
        val log = ArrayList<String>()
        val with = Stacker(Files.createTempDirectory("hot1").toFile()).stack(frames, opts, log = { log += it })
        println("walking noise: worst residual %.0f without cosmetic correction, %.0f with".format(worst(without), worst(with)))
        assertTrue(worst(without) > 300, "the test should show walking noise without correction: ${worst(without)}")
        assertTrue(worst(with) < 60, "hot pixels gone: ${worst(with)}")
        assertTrue(log.any { "hot and" in it && "cold pixels fixed" in it }, "the log says what was fixed")
    }

    /**
     * A wide field that drifts across the sensor over the night (an alt-az mount re-centring, or a
     * long session with big dithers) while the lens's barrel distortion stays put: the same star sits
     * in differently distorted parts of the lens from sub to sub, up to 2 px apart at the edges, and
     * stacks into a smear. The distortion correction lines them up again.
     */
    @Test fun distortionCorrectionSharpensTheEdges() {
        val k = 1.0e-6 // 2.6 px at the corners (half-size pixels)
        val poses = List(14) { i -> val r = Random(700 + i); Pose(r.nextDouble(-20.0, 20.0), r.nextDouble(-15.0, 15.0), Math.toRadians(i * 1.2), hot = false, barrel = k) }
        val wideSky = Sky(11, -40.0, -40.0, 260.0, 210.0, 420)
        val frames = poses.mapIndexed { i, p -> val b = frame(wideSky, p, 800 + i); Stacker.Input("f$i") { it(b.inputStream()) } }
        val opts = Stacker.Options(method = RejectMethod.WINSORIZED, resolution = Resolution.HALF, removeGradient = false)
        fun edgeError(r: Stacker.Result): Double {
            val ref = poses[r.reference.removePrefix("f").toInt()]
            val g = r.channels[1]
            var sum = 0.0; var n = 0
            for (y in 0 until r.height) for (x in 0 until r.width) {
                val v = g[y * r.width + x]
                if (!v.isFinite()) continue
                val fx = (x + r.originX) / r.scale; val fy = (y + r.originY) / r.scale
                // The outer part of the reference frame, where distortion is largest.
                if (hypot(fx - ref.fw / 2.0, fy - ref.fh / 2.0) < 70) continue
                val (ux, uy) = lens(ref, fx, fy); val (sx, sy) = toSky(ref, ux, uy)
                val d = v - (ref.bg + skyValue(wideSky, sx, sy))
                sum += d * d; n++
            }
            return sqrt(sum / n)
        }
        val plain = Stacker(Files.createTempDirectory("dist0").toFile()).stack(frames, opts.copy(distortion = false))
        val lines = ArrayList<String>()
        val fixed = Stacker(Files.createTempDirectory("dist1").toFile()).stack(frames, opts, log = { lines += it })
        println(lines.filter { "distortion" in it }.joinToString("\n"))
        println("edge residual: %.1f without distortion correction, %.1f with".format(edgeError(plain), edgeError(fixed)))
        assertTrue(lines.any { "Lens distortion corrected" in it }, "distortion found")
        assertTrue(edgeError(fixed) < 0.6 * edgeError(plain), "edges sharper: ${edgeError(fixed)} vs ${edgeError(plain)}")
    }

    /** Lights twice as long as the dark: unscaled, the dark takes off only half of each warm pixel. */
    @Test fun darkOfAnotherExposureIsScaled() {
        val poses = singlePoses.take(10).map { it.copy(hot = false, trail = false, warm = 2.0, dx = it.dx / 6, dy = it.dy / 6, theta = 0.0) }
        val dark = fitsBytes(2 * w, 2 * h, extraCards = listOf("BAYERPAT= 'RGGB'")) { _, x, y -> (100 + (warmPixels[x to y] ?: 0.0)).roundToInt() }
            .let { b -> Stacker.Input("dark") { it(b.inputStream()) } }
        val frames = poses.mapIndexed { i, p -> val b = frame(sky, p, 900 + i); Stacker.Input("f$i", dark) { it(b.inputStream()) } }
        fun worst(r: Stacker.Result): Double {
            val ref = poses[r.reference.removePrefix("f").toInt()]
            var worst = 0.0
            for (y in 10 until r.height - 10) for (x in 10 until r.width - 10) {
                val v = r.channels[1][y * r.width + x]
                if (!v.isFinite()) continue
                val (sx, sy) = toSky(ref, (x + r.originX) / r.scale, (y + r.originY) / r.scale)
                if (sky.stars.any { hypot(it.first - sx, it.second - sy) < 6 }) continue
                worst = maxOf(worst, abs(v - (ref.bg - 100 + skyValue(sky, sx, sy))))
            }
            return worst
        }
        // Cosmetic correction off, so only the dark takes the warm pixels out.
        val opts = Stacker.Options(method = RejectMethod.WINSORIZED, resolution = Resolution.HALF, removeGradient = false, cosmetic = false)
        val plain = Stacker(Files.createTempDirectory("ds0").toFile()).stack(frames, opts.copy(darkScaling = false))
        val lines = ArrayList<String>()
        val scaled = Stacker(Files.createTempDirectory("ds1").toFile()).stack(frames, opts, log = { lines += it })
        println("warm pixels left: %.0f with the dark as it is, %.0f scaled".format(worst(plain), worst(scaled)))
        assertTrue(lines.any { "scaled ×2.0" in it || "scaled ×1.9" in it }, lines.filter { "dark" in it }.take(3).joinToString("\n"))
        assertTrue(worst(plain) > 150, "the test needs warm pixels left: ${worst(plain)}")
        assertTrue(worst(scaled) < 40, "warm pixels gone: ${worst(scaled)}")
    }

    private fun mosaicPoses(): List<Pose> {
        val poses = ArrayList<Pose>()
        for ((pi, off) in listOf(0.0 to 0.0, 150.0 to 0.0, 0.0 to 115.0, 150.0 to 115.0).withIndex()) for (k in 0 until 5) {
            val r = Random(pi * 10 + k)
            poses += Pose(-off.first + r.nextDouble(-4.0, 4.0), -off.second + r.nextDouble(-4.0, 4.0), Math.toRadians(r.nextDouble(-0.5, 0.5)), hot = false)
        }
        return poses
    }

    @Test fun stacksAMosaic() {
        // 2x2 panels with about a third overlap, 5 frames each, small drift and rotation.
        val poses = mosaicPoses()
        val r = Stacker(Files.createTempDirectory("mosaic").toFile()).stack(inputs(bigSky, poses), half)
        assertEquals(20, r.stacked, r.skipped.toString())
        assertTrue(r.isMosaic)
        assertTrue(r.width > 340 && r.height > 260, "canvas ${r.width}x${r.height}")
        check(r, bigSky, poses, noise / sqrt(2.0) / sqrt(5.0) * 1.6, "mosaic", minCoverage = 5)

        // Auto crop keeps a big, fully covered middle and drops the ragged edges.
        val c = r.autoCrop()
        val cropped = r.crop(c)
        println("mosaic ${r.width}x${r.height}, auto crop $c")
        assertTrue(c.w * c.h > 0.6 * r.width * r.height, "crop too small: $c of ${r.width}x${r.height}")
        assertTrue(c.w < r.width || c.h < r.height, "nothing trimmed")
        val typical = r.coverage.filter { it > 0 }.sorted().let { it[it.size / 2] }
        assertTrue(cropped.coverage.all { it * 2 >= typical } && cropped.channels.all { ch -> ch.all { it.isFinite() } })
        assertEquals(r.originX + c.x, cropped.originX)
        val buf = java.io.ByteArrayOutputStream(); cropped.writeFits(buf)
        val back = Fits.readImage(buf.toByteArray().inputStream())
        assertEquals(c.w to c.h, back.width to back.height)
    }

    /**
     * A mosaic through a lens with barrel distortion: a star in an overlap sits near the right edge
     * of one panel and the left edge of the next, pushed out opposite ways, so a shift and rotation
     * alone leave it doubled at the seams. The shared lens model straightens every panel.
     */
    @Test fun mosaicSeamsLineUpThroughALens() {
        val k = 1.6e-6 // 4.3 px in the corners (half-size pixels)
        val poses = mosaicPoses().map { it.copy(barrel = k) }
        val frames = inputs(bigSky, poses)
        val opts = Stacker.Options(method = RejectMethod.WINSORIZED, resolution = Resolution.HALF, removeGradient = false)
        /** Residual against the true sky, where at least two panels overlap. */
        fun seamError(r: Stacker.Result, straightened: Boolean): Double {
            val ref = poses[r.reference.removePrefix("f").toInt()]
            val g = r.channels[1]
            var sum = 0.0; var n = 0
            for (y in 0 until r.height) for (x in 0 until r.width) {
                val v = g[y * r.width + x]
                if (!v.isFinite() || r.coverage[y * r.width + x] < 8) continue
                val fx = (x + r.originX) / r.scale; val fy = (y + r.originY) / r.scale
                // The canvas is the reference panel's frame: straightened, or as its lens saw it.
                val (ux, uy) = if (straightened) fx to fy else lens(ref, fx, fy)
                val (sx, sy) = toSky(ref, ux, uy)
                val d = v - (ref.bg + skyValue(bigSky, sx, sy))
                sum += d * d; n++
            }
            assertTrue(n > 2000, "overlap pixels: $n")
            return sqrt(sum / n)
        }
        val plain = Stacker(Files.createTempDirectory("mlens0").toFile()).stack(frames, opts.copy(distortion = false))
        val lines = ArrayList<String>()
        val fixed = Stacker(Files.createTempDirectory("mlens1").toFile()).stack(frames, opts, log = { lines += it })
        println(lines.filter { "distortion" in it || "Linked" in it }.joinToString("\n"))
        assertEquals(20, fixed.stacked, fixed.skipped.toString())
        assertTrue(lines.any { "Mosaic lens distortion corrected" in it }, "lens found")
        val before = seamError(plain, false); val after = seamError(fixed, true)
        println("seam residual: %.1f without the lens model, %.1f with".format(before, after))
        assertTrue(after < 0.6 * before, "seams sharper: $after vs $before")
    }

    /** A mosaic without distortion keeps its plain links. */
    @Test fun straightMosaicNeedsNoLens() {
        val lines = ArrayList<String>()
        Stacker(Files.createTempDirectory("mlens2").toFile()).stack(inputs(bigSky, mosaicPoses()), half, log = { lines += it })
        assertTrue(lines.none { "Mosaic lens distortion" in it }, lines.joinToString("\n"))
    }

    @Test fun largestRectFindsTheBlock() {
        // 10x8 with a hole at (2,2) and a full block on the right.
        val w = 10; val h = 8
        val r = largestRect(w, h) { i -> !(i % w == 2 && i / w == 2) && i % w != 0 }!!
        assertEquals(CropRect(3, 0, 7, 8), r)
    }

    @Test fun combinesNightsWithTheirOwnDarks() {
        // Night 2: framed 40 px off, rotated 25 degrees, brighter sky and its own dark current.
        val poses = List(16) { i ->
            val r = Random(200 + i)
            if (i < 8) Pose(r.nextDouble(-3.0, 3.0), r.nextDouble(-3.0, 3.0), 0.0, trail = i == 2, hot = false)
            else Pose(40 + r.nextDouble(-3.0, 3.0), 10 + r.nextDouble(-3.0, 3.0), Math.toRadians(25.0), bg = 1300.0, night = 1, hot = false)
        }
        val r = Stacker(Files.createTempDirectory("nights").toFile()).stack(inputs(sky, poses), half)
        assertEquals(16, r.stacked, r.skipped.toString())
        // Background is normalised to the reference night, so compare against its level.
        val ref = poses[r.reference.removePrefix("f").toInt()]
        check(r, sky, poses.map { it.copy(bg = ref.bg) }, noise / sqrt(2.0) / sqrt(8.0) * 1.6, "nights", minCoverage = 8)
    }

    @Test fun flatsRemoveVignettingAndDust() {
        // The flats carry an offset of 200, which their bias takes off.
        val poses = List(12) { i -> val r = Random(400 + i); Pose(r.nextDouble(-3.0, 3.0), r.nextDouble(-3.0, 3.0), 0.0, hot = false, vignette = true) }
        val bias = fitsBytes(2 * 220, 2 * 170, extraCards = listOf("BAYERPAT= 'RGGB'")) { _, _, _ -> 200 }.let { b -> Stacker.Input("bias") { it(b.inputStream()) } }
        val flats = (0 until 5).map { k -> flatFrame(poses[0], 900 + k).let { b -> Stacker.Input("flat$k") { it(b.inputStream()) } } }
        // The lights' dark (no dark current, no offset), which also stands for their bias.
        val dark = darkFrame(0, 220, 170).let { b -> Stacker.Input("dark0") { it(b.inputStream()) } }
        val lines = ArrayList<String>()
        // Without gradient removal, which would hide the vignetting (and is checked at the end).
        val asStacked = half.copy(removeGradient = false)
        val plain = Stacker(Files.createTempDirectory("noflat").toFile()).stack(inputs(sky, poses), asStacked)
        val withFlats = Stacker(Files.createTempDirectory("flat").toFile()).stack(
            poses.mapIndexed { i, p -> val b = frame(sky, p, 100 + i); Stacker.Input("f$i", dark, flats = flats, bias = bias) { it(b.inputStream()) } },
            asStacked, log = { lines += it })
        assertTrue(lines.any { "Master flat" in it && "median of 5 flats" in it && "bias subtracted" in it }, lines.joinToString("\n"))
        assertTrue(lines.any { "flat applied" in it }, lines.joinToString("\n"))
        // Background in a corner against the centre: vignetted without flats, even with them.
        fun cornerToCentre(r: Stacker.Result): Double {
            val g = r.channels[1]
            fun med(x0: Int, y0: Int) = (y0 until y0 + 12).flatMap { y -> (x0 until x0 + 12).map { x -> g[y * r.width + x] } }.filter { it.isFinite() }.sorted().let { it[it.size / 2] }
            return med(4, 4) / med(r.width / 2 - 6, r.height / 2 - 6).toDouble()
        }
        // The dust shadow (raw 150,120 is 75,60 after debayering) against the sky just beside it.
        fun dustToSky(r: Stacker.Result): Double {
            val g = r.channels[1]
            fun med(cx: Int, cy: Int) = (cy - 3..cy + 3).flatMap { y -> (cx - 3..cx + 3).map { x -> g[y * r.width + x] } }.filter { it.isFinite() }.sorted().let { it[it.size / 2] }
            val x = 75 - r.originX; val y = 60 - r.originY
            return med(x, y) / med(x + 16, y).toDouble()
        }
        println("corner/centre without flats %.3f, with flats %.3f; dust/sky without %.3f, with %.3f".format(cornerToCentre(plain), cornerToCentre(withFlats), dustToSky(plain), dustToSky(withFlats)))
        assertTrue(cornerToCentre(plain) < 0.8, "the test needs visible vignetting")
        assertTrue(dustToSky(plain) < 0.85, "the test needs a visible dust shadow")
        assertEquals(1.0, cornerToCentre(withFlats), 0.03)
        assertEquals(1.0, dustToSky(withFlats), 0.05)
        // Without flats, gradient removal still evens out the vignetting (though not the small dust shadow).
        val evened = Stacker(Files.createTempDirectory("grad").toFile()).stack(inputs(sky, poses), half)
        println("gradient removal without flats: corner/centre %.3f".format(cornerToCentre(evened)))
        assertTrue(evened.gradientRemoved != null && evened.gradientRemoved!! > 20, "gradient found: ${evened.gradientRemoved}")
        // Vignetting dims the stars too, which subtraction can't undo, but the sky is even.
        assertEquals(1.0, cornerToCentre(evened), 0.05)
    }

    @Test fun combinesTwoTelescopes() {
        // Scope A: 10 frames. Scope B: coarser pixels (0.7x), turned 90 degrees, flipped sensor,
        // portrait frame, 2.5x brighter, different sky level and its own dark.
        val poses = List(10) { i -> val r = Random(300 + i); Pose(r.nextDouble(-3.0, 3.0), r.nextDouble(-3.0, 3.0), 0.0, hot = false) } +
            List(10) { i ->
                val r = Random(400 + i)
                Pose(r.nextDouble(-2.0, 2.0), r.nextDouble(-2.0, 2.0), Math.toRadians(90.0 + r.nextDouble(-0.3, 0.3)),
                    bg = 400.0, night = 2, hot = false, scale = 0.7, mirror = true, fw = 140, fh = 180, gain = 2.5)
            }
        val r = Stacker(Files.createTempDirectory("scopes").toFile()).stack(inputs(sky, poses), half)
        assertEquals(20, r.stacked, r.skipped.toString())
        assertEquals(2, r.scopes)
        val ref = poses[r.reference.removePrefix("f").toInt()]
        assertEquals(1.0 / ref.scale, r.scale, 0.02) // canvas at scope A's finer scale
        // Where both scopes overlap, noise drops below either alone; check against scope A's model.
        check(r, sky, poses.map { it.copy(bg = ref.bg) }, noise / sqrt(2.0) / sqrt(10.0) * 1.6, "scopes", minCoverage = 20)
    }

    /** Pixel-to-pixel noise in the middle of an image (median absolute neighbour difference). */
    private fun midNoise(g: FloatArray, w: Int, h: Int): Double {
        val d = ArrayList<Double>()
        for (y in h / 4 until 3 * h / 4) for (x in w / 4 until 3 * w / 4 - 1) {
            val a = g[y * w + x]; val b = g[y * w + x + 1]
            if (a.isFinite() && b.isFinite()) d += abs((a - b).toDouble())
        }
        return d.sorted()[d.size / 2]
    }

    @Test fun combinesStackedImages() {
        val dir = Files.createTempDirectory("stack").toFile()
        val stacks = listOf(singlePoses.take(10), singlePoses.drop(10)).mapIndexed { k, poses ->
            val r = Stacker(dir).stack(inputs(sky, poses), Stacker.Options(method = RejectMethod.WINSORIZED, resolution = Resolution.HALF))
            val bytes = ByteArrayOutputStream().also { r.writeFits(it) }.toByteArray()
            r to Stacker.Input("stack$k") { it(bytes.inputStream()) }
        }
        val c = Stacker(dir).stack(stacks.map { it.second }, Stacker.Options(average = true))
        assertEquals(2, c.stacked)
        assertTrue("Weighted average" in c.reason)
        assertEquals(0.0, c.rejectedPercent)
        val each = stacks.map { (r, _) -> midNoise(r.channels[1], r.width, r.height) }
        val both = midNoise(c.channels[1], c.width, c.height)
        println("combined stacks: noise each=$each combined=$both size ${c.width}x${c.height}")
        assertTrue(both < each.min() * 0.9, "combining two stacks should lower the noise: $each -> $both")
    }

    @Test fun writesReadableFits() {
        val dir = Files.createTempDirectory("stack").toFile()
        val r = Stacker(dir).stack(inputs(sky, singlePoses.take(6)), Stacker.Options(method = RejectMethod.AUTO, resolution = Resolution.HALF))
        assertEquals(RejectMethod.WINSORIZED, r.method) // too few frames for GESD
        val out = ByteArrayOutputStream()
        r.writeFits(out)
        assertEquals(0, out.size() % 2880)
        val img = Fits.readImage(out.toByteArray().inputStream())
        assertEquals(3, img.planes.size)
        assertEquals(r.width, img.width)
        assertEquals(6, img.header.int("STACKCNT"))
        assertEquals(Stacker.ENGINE_VERSION, img.header.int("STACKVER"))
        assertEquals("M45", img.header.string("OBJECT"))
        val i = r.width * (r.height / 2) + r.width / 2
        assertEquals(r.channels[1][i], img.planes[1][i])
        assertEquals(r.width * r.height, r.preview().size)
    }

    @Test fun transformsComposeAndInvert() {
        val a = Transform.similarity(cos(0.3), sin(0.3), 12.0, -4.0)
        val b = Transform.similarity(0.99 * cos(-1.1), 0.99 * sin(-1.1), -30.0, 7.5).then(Transform.MIRROR_X)
        val ab = a.then(b)
        assertEquals(b.x(a.x(5.0, 9.0), a.y(5.0, 9.0)), ab.x(5.0, 9.0), 1e-9)
        assertEquals(b.y(a.x(5.0, 9.0), a.y(5.0, 9.0)), ab.y(5.0, 9.0), 1e-9)
        val id = a.then(a.inverse())
        assertEquals(5.0, id.x(5.0, 9.0), 1e-9)
        assertEquals(9.0, id.y(5.0, 9.0), 1e-9)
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
