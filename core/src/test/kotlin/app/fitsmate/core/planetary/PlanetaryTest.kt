package app.fitsmate.core.planetary

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlanetaryTest {
    private val w = 320
    private val h = 240

    /** A banded planet (Jupiter-like) with a few spots, in colour: R, G, B brightness at x, y (planet centre cx, cy). */
    private fun planet(x: Double, y: Double, cx: Double, cy: Double): DoubleArray {
        val r = hypot(x - cx, y - cy)
        if (r > 70) return doubleArrayOf(4.0, 4.0, 5.0)
        val limb = sqrt(1 - (r / 70) * (r / 70)).coerceAtLeast(0.0)
        val lat = (y - cy) / 70
        val bands = 0.75 + 0.25 * sin(lat * 18) + 0.1 * sin(lat * 47)
        var spot = 0.0
        for ((sx, sy) in listOf(20.0 to 15.0, -30.0 to -20.0, 5.0 to -40.0)) spot += 0.35 * exp(-((x - cx - sx) * (x - cx - sx) + (y - cy - sy) * (y - cy - sy)) / 18.0)
        val v = 180 * limb * (bands - spot) + 4
        return doubleArrayOf(v * 1.1, v, v * 0.75)
    }

    /** A frame: the planet moved by the mount and the seeing, blurred by [blur] (pixels), with noise. */
    private fun frame(dx: Double, dy: Double, blur: Double, seed: Int): List<DoubleArray> {
        val r = Random(seed)
        val sharp = List(3) { DoubleArray(w * h) }
        for (y in 0 until h) for (x in 0 until w) { val c = planet(x.toDouble(), y.toDouble(), w / 2.0 + dx, h / 2.0 + dy); for (k in 0 until 3) sharp[k][y * w + x] = c[k] }
        val out = sharp.map { blurred(it, blur) }
        return out.map { p -> DoubleArray(p.size) { (p[it] + r.nextDouble(-1.0, 1.0) * 4).coerceIn(0.0, 255.0) } }
    }

    private fun blurred(p: DoubleArray, s: Double): DoubleArray {
        if (s < 0.3) return p
        val rad = (3 * s).toInt() + 1
        val k = DoubleArray(2 * rad + 1) { exp(-((it - rad) * (it - rad)) / (2 * s * s)) }.let { a -> val t = a.sum(); DoubleArray(a.size) { a[it] / t } }
        val tmp = DoubleArray(p.size); val out = DoubleArray(p.size)
        for (y in 0 until h) for (x in 0 until w) { var v = 0.0; for (i in -rad..rad) v += k[i + rad] * p[y * w + (x + i).coerceIn(0, w - 1)]; tmp[y * w + x] = v }
        for (y in 0 until h) for (x in 0 until w) { var v = 0.0; for (i in -rad..rad) v += k[i + rad] * tmp[(y + i).coerceIn(0, h - 1) * w + x]; out[y * w + x] = v }
        return out
    }

    /** A SER file of RGGB raw frames, 8 bits. */
    private fun ser(frames: List<List<DoubleArray>>): File {
        val out = ByteArrayOutputStream()
        val head = ByteBuffer.allocate(178).order(ByteOrder.LITTLE_ENDIAN)
        head.put("LUCAM-RECORDER".toByteArray()); head.putInt(0); head.putInt(8); head.putInt(0)
        head.putInt(w); head.putInt(h); head.putInt(8); head.putInt(frames.size)
        out.write(head.array())
        for (f in frames) {
            val b = ByteArray(w * h)
            for (y in 0 until h) for (x in 0 until w) { val c = when ((y % 2) * 2 + x % 2) { 0 -> 0; 3 -> 2; else -> 1 }; b[y * w + x] = f[c][y * w + x].roundToInt().toByte() }
            out.write(b)
        }
        return Files.createTempFile("planet", ".ser").toFile().also { it.writeBytes(out.toByteArray()) }
    }

    /** An uncompressed 24-bit AVI (bottom-up BGR rows), as a minimal RIFF. */
    private fun avi(frames: List<List<DoubleArray>>): File {
        fun le(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
        fun chunk(id: String, data: ByteArray) = id.toByteArray() + le(data.size) + data + (if (data.size % 2 == 1) byteArrayOf(0) else byteArrayOf())
        fun list(type: String, data: ByteArray) = chunk("LIST", type.toByteArray() + data)
        val strf = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).putInt(40).putInt(w).putInt(h).putShort(1).putShort(24).putInt(0).array()
        val stride = (w * 3 + 3) / 4 * 4
        val movi = ByteArrayOutputStream()
        for (f in frames) {
            val b = ByteArray(stride * h)
            for (y in 0 until h) for (x in 0 until w) { val j = (h - 1 - y) * stride + x * 3; for (c in 0 until 3) b[j + 2 - c] = f[c][y * w + x].roundToInt().toByte() }
            movi.write(chunk("00db", b))
        }
        val body = "AVI ".toByteArray() + list("hdrl", chunk("avih", ByteArray(56)) + list("strl", chunk("strh", ByteArray(56)) + chunk("strf", strf))) + list("movi", movi.toByteArray())
        return Files.createTempFile("planet", ".avi").toFile().also { it.writeBytes(chunk("RIFF", body)) }
    }

    /** Sharpness of the planet's detail against the truth: correlation of the band and spot pattern. */
    private fun likeness(p: FloatArray, truthCx: Double, truthCy: Double): Double {
        // Compare inside the disc, after aligning by centre of brightness.
        val truth = DoubleArray(w * h) { planet((it % w).toDouble(), (it / w).toDouble(), truthCx, truthCy)[1] }
        var sa = 0.0; var sb = 0.0; var n = 0
        val idx = (0 until w * h).filter { hypot(it % w - truthCx, it / w - truthCy) < 55 && p[it].isFinite() }
        for (i in idx) { sa += p[i]; sb += truth[i]; n++ }
        val ma = sa / n; val mb = sb / n
        var cov = 0.0; var va = 0.0; var vb = 0.0
        for (i in idx) { val a = p[i] - ma; val b = truth[i] - mb; cov += a * b; va += a * a; vb += b * b }
        return cov / sqrt(va * vb)
    }

    private fun video(seedBase: Int): Triple<List<List<DoubleArray>>, List<Double>, List<Pair<Double, Double>>> {
        val r = Random(seedBase)
        val n = 60
        // Seeing: most frames blurred, a few sharp; the mount drifts and the air shakes the image.
        val blurs = List(n) { if (r.nextDouble() < 0.2) r.nextDouble(0.0, 0.6) else r.nextDouble(1.5, 3.5) }
        val shifts = List(n) { (it * 0.3 + r.nextDouble(-4.0, 4.0)) to (it * -0.2 + r.nextDouble(-4.0, 4.0)) }
        return Triple(List(n) { frame(shifts[it].first, shifts[it].second, blurs[it], seedBase + it) }, blurs, shifts)
    }

    @Test fun stacksTheSharpestFramesOfASerVideo() {
        val (frames, blurs, _) = video(100)
        val file = ser(frames)
        Video.open(file).use { v ->
            assertEquals("RGGB", v.bayer); assertEquals(60, v.frames); assertEquals(w, v.width)
            val lines = ArrayList<String>()
            val r = Planetary.stack(v, Planetary.Options(keepPercent = 20, sharpen = Planetary.Sharpen.OFF), log = { lines += it })
            lines.forEach(::println)
            assertEquals(12, r.framesUsed)
            // The result sits where the sharpest frame had the planet.
            val best = blurs.indices.minBy { blurs[it] }
            val (cx, cy) = centreOf(r.stacked[1])
            val (bx, by) = centreOf(frames[best][1].map { it.toFloat() }.toFloatArray())
            println("stack centre %.1f, %.1f; sharpest frame's %.1f, %.1f".format(cx, cy, bx, by))
            val stackLike = likeness(r.stacked[1], cx, cy)
            val typical = blurs.indices.sortedBy { blurs[it] }[30]
            val (tx, ty) = centreOf(frames[typical][1].map { it.toFloat() }.toFloatArray())
            val frameLike = likeness(frames[typical][1].map { it.toFloat() }.toFloatArray(), tx, ty)
            println("likeness to the true planet: stack %.3f, a typical frame %.3f".format(stackLike, frameLike))
            assertTrue(stackLike > 0.97, "stack sharp and aligned: $stackLike")
            assertTrue(stackLike > frameLike + 0.02, "better than a typical frame")
            // Colour kept: red above blue on the disc.
            val i = cy.toInt() * w + cx.toInt()
            assertTrue(r.stacked[0][i] > r.stacked[2][i] * 1.2, "colour: ${r.stacked[0][i]} vs ${r.stacked[2][i]}")
        }
        file.delete()
    }

    /** The Moon's surface filling the frame, each frame warped locally by the seeing: multi-point alignment undoes it. */
    @Test fun multiPointAlignmentFollowsTheSeeingOnTheMoon() {
        val r = Random(5)
        val craters = List(140) { Triple(r.nextDouble(0.0, w.toDouble()), r.nextDouble(0.0, h.toDouble()), r.nextDouble(2.0, 9.0)) }
        fun moon(x: Double, y: Double): Double {
            var v = 120.0 + 20 * sin(x / 23) * sin(y / 31)
            for ((cx, cy, rad) in craters) { val d = hypot(x - cx, y - cy); if (d < rad * 1.3) v += if (d < rad) -40.0 * (1 - d / rad) else 35.0 }
            return v
        }
        val truth = FloatArray(w * h) { moon((it % w).toDouble(), (it / w).toDouble()).toFloat() }
        val frames = List(30) { k ->
            val ax = r.nextDouble(-2.5, 2.5); val ay = r.nextDouble(-2.5, 2.5); val px = r.nextDouble(0.0, 6.0); val py = r.nextDouble(0.0, 6.0)
            val gx = r.nextDouble(-3.0, 3.0); val gy = r.nextDouble(-3.0, 3.0)
            val g = DoubleArray(w * h) { i -> val x = i % w; val y = i / w
                // A local seeing warp of up to 2.5 px over about 100 px, plus a global shift.
                moon(x + gx + ax * sin(y / 35.0 + px), y + gy + ay * sin(x / 40.0 + py)) + r.nextDouble(-3.0, 3.0) }
            listOf(g, g, g)
        }
        val file = ser(frames)
        fun likeness(p: FloatArray): Double {
            val idx = (0 until w * h).filter { val x = it % w; val y = it / w; x in 30 until w - 30 && y in 30 until h - 30 && p[it].isFinite() }
            // Best over small shifts (the stack sits on its reference frame, not the truth).
            var best = -1.0
            for (dy in -4..4) for (dx in -4..4) {
                var sa = 0.0; var sb = 0.0; var saa = 0.0; var sbb = 0.0; var sab = 0.0
                for (i in idx) { val a = p[i].toDouble(); val b = truth[i + dy * w + dx].toDouble(); sa += a; sb += b; saa += a * a; sbb += b * b; sab += a * b }
                val n = idx.size
                val c = (sab - sa * sb / n) / sqrt((saa - sa * sa / n) * (sbb - sb * sb / n))
                if (c > best) best = c
            }
            return best
        }
        Video.open(file).use { v ->
            val lines = ArrayList<String>()
            val single = Planetary.stack(v, Planetary.Options(keepPercent = 100, sharpen = Planetary.Sharpen.OFF, multiPoint = false))
            val multi = Planetary.stack(v, Planetary.Options(keepPercent = 100, sharpen = Planetary.Sharpen.OFF, multiPoint = true), log = { lines += it })
            lines.forEach(::println)
            val a = likeness(single.stacked[1]); val b = likeness(multi.stacked[1])
            println("Moon: one shift per frame %.3f, multi-point %.3f".format(a, b))
            assertTrue(multi.patches > 0, "patches used")
            assertTrue(b > a + 0.01, "multi-point sharper: $b vs $a")
        }
        file.delete()
    }

    @Test fun readsAnUncompressedAvi() {
        val (frames, _, _) = video(200)
        val file = avi(frames.take(12))
        Video.open(file).use { v ->
            assertEquals(12, v.frames); assertEquals(3, v.planes); assertNull(v.bayer)
            val f = v.read(3)
            for (k in listOf(0, w * 100 + 160, w * h - 1)) for (c in 0 until 3) assertEquals(frames[3][c][k].roundToInt().toFloat(), f[c][k], 0.01f)
            val r = Planetary.stack(v, Planetary.Options(keepPercent = 50))
            assertEquals(3, r.sharpened.size)
        }
        file.delete()
    }

    @Test fun waveletsSharpenWithoutShiftingLevels() {
        val p = FloatArray(w * h) { i -> planet((i % w).toDouble(), (i / w).toDouble(), 160.0, 120.0)[1].toFloat() }
        val soft = blurred(p.map { it.toDouble() }.toDoubleArray(), 1.5).map { it.toFloat() }.toFloatArray()
        val sharp = Planetary.waveletSharpen(soft, w, h, Planetary.Sharpen.STRONG.gains)
        val before = likeness(soft, 160.0, 120.0); val after = likeness(sharp, 160.0, 120.0)
        println("wavelets: likeness %.3f -> %.3f".format(before, after))
        assertTrue(after > before, "sharper")
        // The disc's brightness overall stays put.
        assertEquals(soft.average(), sharp.average(), soft.average() * 0.02)
    }

    @Test fun guessesTheBayerPattern() {
        val (frames, _, _) = video(300)
        val raw = FloatArray(w * h) { i -> val x = i % w; val y = i / w; frames[0][when ((y % 2) * 2 + x % 2) { 0 -> 0; 3 -> 2; else -> 1 }][i].toFloat() }
        assertEquals("RGGB", Video.guessBayer(raw, w, h))
        assertNull(Video.guessBayer(FloatArray(w * h) { i -> frames[0][1][i].toFloat() }, w, h))
    }

    private fun centreOf(p: FloatArray): Pair<Double, Double> {
        var sx = 0.0; var sy = 0.0; var s = 0.0
        for (i in p.indices) { val v = p[i] - 30; if (v > 0 && v.isFinite()) { sx += v * (i % w); sy += v * (i / w); s += v } }
        return (sx / s) to (sy / s)
    }

}
