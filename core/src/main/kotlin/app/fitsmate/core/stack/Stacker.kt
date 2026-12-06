package app.fitsmate.core.stack

import app.fitsmate.core.Fits
import app.fitsmate.core.FitsHeader
import app.fitsmate.core.FrameAnalyzer
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Stacks light frames: dark subtraction, superpixel debayer, star alignment, additive-with-
 * scaling normalisation, noise weighting and pixel rejection. Frames are spilled to [workDir]
 * so memory stays at a few frames regardless of how many are stacked.
 */
class Stacker(private val workDir: File) {

    class Input(val name: String, val read: ((InputStream) -> Unit) -> Unit)

    data class Options(
        val method: RejectMethod = RejectMethod.AUTO,
        val dark: Input? = null,
    )

    data class Progress(val stage: String, val done: Int, val total: Int)

    data class MethodTrial(val method: RejectMethod, val noise: Double, val rejectedPercent: Double)

    data class Result(
        val width: Int,
        val height: Int,
        val channels: List<FloatArray>,
        val header: FitsHeader?,
        val method: RejectMethod,
        val reason: String,
        val trials: List<MethodTrial>,
        val stacked: Int,
        val skipped: List<String>,
        val rejectedPercent: Double,
        val totalExposure: Double,
        val reference: String,
    ) {
        /** Display preview as ARGB, stretched per channel so the sky comes out neutral. */
        fun preview(): IntArray {
            val s = channels.map { Fits.autoStretch(it) }
            return IntArray(width * height) { i ->
                val r = s[0][i]; val g = s.getOrElse(1) { s[0] }[i]; val b = s.getOrElse(2) { s[0] }[i]
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        fun writeFits(out: OutputStream) = FitsWriter.write(out, width, height, channels, buildList {
            add("STACKCNT" to stacked)
            add("EXPTIME" to totalExposure)
            add("REJECT" to "'${method.name}'")
            add("STACKREF" to "'${reference.take(60).replace("'", "")}'")
            for (k in listOf("OBJECT", "TELESCOP", "INSTRUME", "DATE-OBS", "GAIN", "FOCALLEN", "XPIXSZ", "RA", "DEC")) {
                header?.string(k)?.let { v -> add(k to (v.toDoubleOrNull() ?: "'${v.take(60).replace("'", "")}'")) }
            }
        })
    }

    private class Prepared(val name: String, val file: File, val stars: List<FrameAnalyzer.Star>, val header: FitsHeader, val noise: Double)

    fun stack(
        frames: List<Input>,
        options: Options = Options(),
        onProgress: (Progress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): Result {
        require(frames.size >= 2) { "Need at least 2 frames to stack" }
        workDir.mkdirs()
        workDir.listFiles()?.forEach { it.delete() }
        normStats.clear()
        val skipped = ArrayList<String>()
        fun checkCancel() { if (isCancelled()) { workDir.listFiles()?.forEach { it.delete() }; throw InterruptedException("Stacking cancelled") } }

        var dark: Fits.Image? = null
        options.dark?.read { dark = Fits.readImage(it) }

        // Pass 1: calibrate, debayer, find stars, spill to disk.
        var w = 0; var h = 0; var channels = 0
        val prepared = ArrayList<Prepared>()
        val analyzer = FrameAnalyzer()
        frames.forEachIndexed { idx, f ->
            checkCancel()
            onProgress(Progress("Calibrating", idx, frames.size))
            try {
                var img: Fits.Image? = null
                f.read { img = Fits.readImage(it) }
                val im = img ?: throw IOException("unreadable")
                val d = dark
                if (d != null && d.width == im.width && d.height == im.height && d.planes.size == im.planes.size) {
                    for (c in im.planes.indices) { val p = im.planes[c]; val q = d.planes[c]; for (i in p.indices) p[i] -= q[i] }
                }
                val (cw, ch, planes) = debayer(im)
                if (prepared.isEmpty()) { w = cw; h = ch; channels = planes.size }
                if (cw != w || ch != h || planes.size != channels) { skipped += "${f.name} (different size)"; return@forEachIndexed }
                val lum = planes[if (planes.size == 3) 1 else 0]
                val stars = analyzer.findStars(lum, w, h, im.saturation * (if (im.bayer != null) 1.0 else 1.0))
                if (stars.size < 4) { skipped += "${f.name} (too few stars)"; return@forEachIndexed }
                val file = File(workDir, "raw_$idx.f32")
                writePlanes(file, planes)
                prepared += Prepared(f.name, file, stars, im.header, diffNoise(lum, w, h))
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                skipped += "${f.name} (${e.message ?: e.javaClass.simpleName})"
            }
        }
        if (prepared.size < 2) throw IOException("Not enough usable frames to stack (${prepared.size}). " + skipped.joinToString("; "))

        // Reference: the frame with the most stars, ties broken by lower noise.
        val ref = prepared.maxWith(compareBy<Prepared> { it.stars.size }.thenBy { -it.noise })

        // Pass 2: align, normalise, weight.
        val aligned = ArrayList<File>()
        val weights = ArrayList<DoubleArray>()
        var refStats: List<Pair<Double, Double>>? = null
        var totalExposure = 0.0
        val plane = w * h
        prepared.forEachIndexed { idx, p ->
            checkCancel()
            onProgress(Progress("Aligning", idx, prepared.size))
            val t = if (p === ref) Transform.IDENTITY to p.stars.size else Registration.align(ref.stars, p.stars)
            if (t == null) { skipped += "${p.name} (could not align)"; p.file.delete(); return@forEachIndexed }
            val src = readPlanes(p.file, channels, plane)
            p.file.delete()
            val warped = src.map { warp(it, w, h, t.first) }
            val stats = warped.map { locScale(it) }
            if (p === ref) refStats = stats
            val out = File(workDir, "al_${aligned.size}.f32")
            writePlanes(out, warped)
            aligned += out
            weights += DoubleArray(channels) { 0.0 }.also { arr -> arr[0] = p.noise } // placeholder, filled below
            normStats += stats
            totalExposure += exposureOf(p.header)
        }
        if (aligned.size < 2) throw IOException("Not enough frames could be aligned (${aligned.size}). " + skipped.joinToString("; "))

        // Normalisation (additive with scaling against the reference) and noise weights.
        val rs = refStats ?: normStats.first()
        val norm = normStats.map { st -> Array(channels) { c -> val (loc, sc) = st[c]; val k = if (sc > 0) rs[c].second / sc else 1.0; doubleArrayOf(k, rs[c].first - loc * k) } }
        val frameWeights = DoubleArray(aligned.size) { i ->
            val n = weights[i][0] * norm[i][if (channels == 3) 1 else 0][0]
            if (n > 0) 1.0 / (n * n) else 1.0
        }
        normStats.clear()

        val n = aligned.size
        val files = aligned.map { RandomAccessFile(it, "r") }
        try {
            val gesd = GesdTable()
            // Decide the rejection method.
            var method = options.method
            var reason: String
            val trials = ArrayList<MethodTrial>()
            if (method == RejectMethod.AUTO) {
                onProgress(Progress("Comparing methods", 0, 1))
                if (n < 15) {
                    method = RejectMethod.WINSORIZED
                    reason = "$n frames is too few for Generalized ESD to be reliable, so Winsorized sigma clipping was used."
                } else {
                    val c = if (channels == 3) 1 else 0
                    for (m in listOf(RejectMethod.WINSORIZED, RejectMethod.GESDT)) trials += trial(files, norm, frameWeights, w, h, c, m, gesd)
                    val ws = trials[0]; val gs = trials[1]
                    val gain = (ws.noise - gs.noise) / ws.noise
                    when {
                        gs.noise < ws.noise && !(gs.rejectedPercent > 2 * ws.rejectedPercent + 0.5 && gain < 0.01) -> {
                            method = RejectMethod.GESDT
                            reason = "Generalized ESD gave %.1f%% lower noise (rejecting %.1f%% vs %.1f%% of pixels).".format(gain * 100, gs.rejectedPercent, ws.rejectedPercent)
                        }
                        gs.noise < ws.noise -> {
                            method = RejectMethod.WINSORIZED
                            reason = "Both gave similar noise, but Generalized ESD rejected far more data (%.1f%% vs %.1f%%), so Winsorized was kept.".format(gs.rejectedPercent, ws.rejectedPercent)
                        }
                        else -> {
                            method = RejectMethod.WINSORIZED
                            reason = "Winsorized sigma clipping gave %.1f%% lower noise (rejecting %.1f%% vs %.1f%% of pixels).".format(-gain * 100, ws.rejectedPercent, gs.rejectedPercent)
                        }
                    }
                }
            } else {
                reason = "${method.label} was chosen manually."
            }

            // Full combine, strip by strip.
            val result = List(channels) { FloatArray(plane) }
            val rejected = AtomicLong(); val total = AtomicLong()
            val stripRows = (4_000_000 / (n.toLong() * w)).toInt().coerceIn(1, 64)
            val strips = (h + stripRows - 1) / stripRows
            for (c in 0 until channels) for (s in 0 until strips) {
                checkCancel()
                onProgress(Progress("Stacking", c * strips + s, channels * strips))
                val y0 = s * stripRows; val y1 = minOf(h, y0 + stripRows)
                val buf = readStrip(files, norm, c, w, h, y0, y1)
                combineRows(buf, n, w, y0, y1, frameWeights, method, gesd, result[c], rejected, total)
            }
            for (p in result) for (i in p.indices) if (!p[i].isFinite()) p[i] = 0f
            onProgress(Progress("Done", 1, 1))
            return Result(w, h, result, ref.header, method, reason, trials, n, skipped,
                if (total.get() > 0) 100.0 * rejected.get() / total.get() else 0.0, totalExposure, ref.name)
        } finally {
            files.forEach { it.close() }
            workDir.listFiles()?.forEach { it.delete() }
        }
    }

    private val normStats = ArrayList<List<Pair<Double, Double>>>()

    private fun trial(files: List<RandomAccessFile>, norm: List<Array<DoubleArray>>, weights: DoubleArray, w: Int, h: Int, c: Int, method: RejectMethod, gesd: GesdTable): MethodTrial {
        // Eight 16-row strips spread down the frame, away from the edges.
        val n = files.size
        val rows = minOf(16, h / 10).coerceAtLeast(1)
        val noises = ArrayList<Double>()
        val rejected = AtomicLong(); val total = AtomicLong()
        for (k in 1..8) {
            val y0 = (h * k / 9 - rows / 2).coerceIn(0, h - rows)
            val out = FloatArray(w * h)
            val buf = readStrip(files, norm, c, w, h, y0, y0 + rows)
            combineRows(buf, n, w, y0, y0 + rows, weights, method, gesd, out, rejected, total)
            val x0 = w / 10; val x1 = w - w / 10
            val d = ArrayList<Double>()
            for (y in y0 until y0 + rows) for (x in x0 until x1 - 1) {
                val a = out[y * w + x]; val b = out[y * w + x + 1]
                if (a.isFinite() && b.isFinite()) d += (a - b).toDouble()
            }
            if (d.size > 10) noises += mad(d) / sqrt(2.0)
        }
        val noise = if (noises.isEmpty()) Double.MAX_VALUE else noises.sorted()[noises.size / 2]
        return MethodTrial(method, noise, if (total.get() > 0) 100.0 * rejected.get() / total.get() else 0.0)
    }

    /** Reads rows [y0, y1) of channel [c] from every frame, normalised; layout [row][x][frame]. */
    private fun readStrip(files: List<RandomAccessFile>, norm: List<Array<DoubleArray>>, c: Int, w: Int, h: Int, y0: Int, y1: Int): FloatArray {
        val n = files.size
        val rows = y1 - y0
        val buf = FloatArray(rows * w * n)
        val bytes = ByteArray(rows * w * 4)
        val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        for ((i, f) in files.withIndex()) {
            f.seek((c.toLong() * w * h + y0.toLong() * w) * 4)
            f.readFully(bytes)
            fb.rewind()
            val k = norm[i][c][0]; val add = norm[i][c][1]
            for (p in 0 until rows * w) {
                val v = fb.get(p)
                buf[p * n + i] = if (v.isFinite()) (v * k + add).toFloat() else Float.NaN
            }
        }
        return buf
    }

    private fun combineRows(buf: FloatArray, n: Int, w: Int, y0: Int, y1: Int, weights: DoubleArray, method: RejectMethod, gesd: GesdTable, out: FloatArray, rejected: AtomicLong, total: AtomicLong) {
        IntStream.range(0, y1 - y0).parallel().forEach { r ->
            val comb = Combiner(n, gesd)
            val vals = FloatArray(n)
            var rej = 0L; var tot = 0L
            for (x in 0 until w) {
                System.arraycopy(buf, (r * w + x) * n, vals, 0, n)
                out[(y0 + r) * w + x] = comb.combine(vals, weights, n, method)
                rej += comb.lastRejected
                tot += n
            }
            rejected.addAndGet(rej); total.addAndGet(tot)
        }
    }

    companion object {
        /** Superpixel debayer: one RGB pixel per 2x2 Bayer cell (greens averaged). */
        fun debayer(im: Fits.Image): Triple<Int, Int, List<FloatArray>> {
            val bayer = im.bayer ?: return Triple(im.width, im.height, im.planes)
            val w = im.width; val ow = w / 2; val oh = im.height / 2
            val src = im.planes[0]
            val r = FloatArray(ow * oh); val g = FloatArray(ow * oh); val b = FloatArray(ow * oh)
            for (y in 0 until oh) for (x in 0 until ow) {
                var gs = 0f
                for (k in 0 until 4) {
                    val v = src[(2 * y + k / 2) * w + 2 * x + k % 2]
                    when (bayer[k]) { 'R' -> r[y * ow + x] = v; 'B' -> b[y * ow + x] = v; else -> gs += v }
                }
                g[y * ow + x] = gs / 2
            }
            return Triple(ow, oh, listOf(r, g, b))
        }

        /** Bilinear resample of [src] onto the reference grid; outside pixels become NaN. */
        fun warp(src: FloatArray, w: Int, h: Int, t: Transform): FloatArray {
            if (t == Transform.IDENTITY) return src.copyOf()
            val out = FloatArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                val sx = t.x(x.toDouble(), y.toDouble()); val sy = t.y(x.toDouble(), y.toDouble())
                val x0 = floor(sx).toInt(); val y0 = floor(sy).toInt()
                if (x0 < 0 || y0 < 0 || x0 >= w - 1 || y0 >= h - 1) { out[y * w + x] = Float.NaN; continue }
                val fx = (sx - x0).toFloat(); val fy = (sy - y0).toFloat()
                val i = y0 * w + x0
                val top = src[i] + (src[i + 1] - src[i]) * fx
                val bot = src[i + w] + (src[i + w + 1] - src[i + w]) * fx
                out[y * w + x] = top + (bot - top) * fy
            }
            return out
        }

        /** Robust location (median) and scale (MAD) from a sample of the finite pixels. */
        fun locScale(p: FloatArray): Pair<Double, Double> {
            val step = maxOf(1, p.size / 200_000)
            val s = ArrayList<Double>(p.size / step + 1)
            var i = 0
            while (i < p.size) { val v = p[i]; if (v.isFinite()) s += v.toDouble(); i += step }
            if (s.isEmpty()) return 0.0 to 1.0
            s.sort()
            val med = s[s.size / 2]
            return med to 1.4826 * mad(s, med)
        }

        /** Sky noise from neighbouring-pixel differences, which ignores gradients and nebulosity. */
        fun diffNoise(p: FloatArray, w: Int, h: Int): Double {
            val d = ArrayList<Double>()
            val step = maxOf(1, (w * h) / 100_000)
            var i = 0
            while (i < w * h - 1) { if ((i + 1) % w != 0) { val a = p[i]; val b = p[i + 1]; if (a.isFinite() && b.isFinite()) d += (a - b).toDouble() }; i += step }
            return if (d.isEmpty()) 0.0 else 1.4826 * mad(d) / sqrt(2.0)
        }

        private fun mad(d: List<Double>, center: Double? = null): Double {
            val s = d.sorted()
            val m = center ?: s[s.size / 2]
            val dev = s.map { abs(it - m) }.sorted()
            return dev[dev.size / 2]
        }

        fun exposureOf(h: FitsHeader): Double = h.double("EXPTIME") ?: h.double("EXPOSURE") ?: 0.0

        private fun writePlanes(file: File, planes: List<FloatArray>) {
            file.outputStream().buffered(1 shl 16).use { out ->
                val bb = ByteBuffer.allocate(planes[0].size * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (p in planes) { bb.clear(); bb.asFloatBuffer().put(p); out.write(bb.array()) }
            }
        }

        private fun readPlanes(file: File, channels: Int, size: Int): List<FloatArray> {
            val bytes = ByteArray(size * 4)
            return file.inputStream().buffered(1 shl 16).use { input ->
                List(channels) {
                    var off = 0
                    while (off < bytes.size) { val r = input.read(bytes, off, bytes.size - off); if (r < 0) throw IOException("short file"); off += r }
                    FloatArray(size).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
                }
            }
        }
    }
}

/** Minimal FITS writer: 32-bit float, 2D for mono or a 3-plane cube for RGB. */
object FitsWriter {
    fun write(out: OutputStream, w: Int, h: Int, planes: List<FloatArray>, extra: List<Pair<String, Any>>) {
        val cards = ArrayList<String>()
        fun card(k: String, v: Any) {
            val value = when (v) { is String -> v; is Double -> "%.6G".format(v); else -> v.toString() }
            cards += "%-8s= %20s".format(k, value).padEnd(80).take(80)
        }
        card("SIMPLE", "T"); card("BITPIX", -32); card("NAXIS", if (planes.size > 1) 3 else 2)
        card("NAXIS1", w); card("NAXIS2", h)
        if (planes.size > 1) card("NAXIS3", planes.size)
        card("BZERO", 0); card("BSCALE", 1)
        if (planes.size == 3) card("CTYPE3", "'RGB'")
        card("CREATOR", "'FitsMate'")
        for ((k, v) in extra) card(k, v)
        cards += "END".padEnd(80)
        val header = cards.joinToString("").let { it.padEnd((it.length + 2879) / 2880 * 2880) }
        out.write(header.toByteArray(Charsets.US_ASCII))
        val data = DataOutputStream(out.buffered(1 shl 16))
        for (p in planes) for (v in p) data.writeFloat(v)
        val written = planes.size.toLong() * w * h * 4
        val pad = ((2880 - written % 2880) % 2880).toInt()
        data.write(ByteArray(pad))
        data.flush()
    }
}
