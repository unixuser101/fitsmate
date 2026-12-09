package app.fitsmate.core.planetary

import app.fitsmate.core.stack.Stacker
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lucky imaging for the Moon, Sun and planets, as AutoStakkert and Siril's planetary stacking do:
 * every frame of a video is graded on its sharpness, the sharpest are kept, each is aligned on the
 * reference (centre of brightness first, then phase correlation to a fraction of a pixel, over the
 * whole disc and again over a grid of patches across it), and they are averaged. The average is then
 * sharpened with wavelets, as RegiStax does, since a stack of the sharpest frames is still soft.
 */
object Planetary {
    enum class Sharpen(val label: String, val gains: DoubleArray) {
        OFF("None", doubleArrayOf()),
        MILD("Mild", doubleArrayOf(1.6, 1.4, 1.2, 1.05)),
        STRONG("Strong", doubleArrayOf(2.4, 2.0, 1.5, 1.15)),
    }

    data class Options(
        /** Share of the frames kept, sharpest first. */
        val keepPercent: Int = 25,
        val sharpen: Sharpen = Sharpen.MILD,
        /** Align patches across a big disc (the Moon, the Sun) separately, for the seeing's local warping. */
        val multiPoint: Boolean = true,
    )

    class Result(
        val width: Int, val height: Int,
        /** The average of the kept frames, linear. */
        val stacked: List<FloatArray>,
        /** [stacked] sharpened with wavelets (the same as [stacked] with sharpening off). */
        val sharpened: List<FloatArray>,
        val framesTotal: Int, val framesUsed: Int,
        /** Sharpness of the best, the last kept and the median frame, relative to the best. */
        val qualityCut: Double, val qualityMedian: Double,
        val patches: Int,
    )

    /**
     * [r] as a stack result, for the screens that show and save stacks: the sharpened image, with
     * the plain average kept beside it.
     */
    fun asStackResult(r: Result, name: String, options: Options): Stacker.Result = Stacker.Result(
        r.width, r.height, r.sharpened, app.fitsmate.core.FitsHeader(emptyList()), app.fitsmate.core.stack.RejectMethod.AUTO,
        "Lucky imaging: the sharpest ${r.framesUsed} of ${r.framesTotal} frames (${options.keepPercent}%%), aligned${if (r.patches > 0) " on ${r.patches} patches" else ""} and averaged; ${options.sharpen.label.lowercase()} wavelet sharpening.".replace("%%", "%"),
        emptyList(), r.framesUsed, emptyList(), 0.0, 0.0, name,
        planetary = Stacker.PlanetaryInfo(r.stacked, r.framesTotal, options.sharpen.label),
    )

    private class Graded(val index: Int, val quality: Double, val cx: Double, val cy: Double)

    fun stack(
        video: Video, options: Options = Options(),
        onProgress: (Stacker.Progress) -> Unit = {}, isCancelled: () -> Boolean = { false }, log: (String) -> Unit = {},
    ): Result {
        val n = video.frames
        require(n >= 2) { "The video has only $n frame(s)" }
        val w = video.width; val h = video.height
        val colour = video.bayer != null || video.planes == 3
        log("Planetary: $n frames of ${w}×$h, ${if (video.bayer != null) "colour (raw ${video.bayer})" else if (video.planes == 3) "colour" else "mono"}.")

        // Grade every frame: sharpness of its luminance (gradient energy over brightness), and its centre of brightness.
        val done = AtomicInteger()
        val graded = arrayOfNulls<Graded>(n)
        IntStream.range(0, n).parallel().forEach { i ->
            if (isCancelled()) return@forEach
            val lum = luminance(video.read(i), w, h, video.bayer)
            val (cx, cy) = centroid(lum, w, h)
            graded[i] = Graded(i, sharpness(lum, w, h), cx, cy)
            onProgress(Stacker.Progress("Grading frames", done.incrementAndGet(), n))
        }
        if (isCancelled()) throw InterruptedException("Stacking cancelled")
        val all = graded.filterNotNull().sortedByDescending { it.quality }
        val keep = max(min(10, n), (n * options.keepPercent / 100.0).toInt()).coerceAtMost(n)
        val chosen = all.take(keep)
        val best = all.first().quality
        log("Kept the sharpest $keep of $n frames (${options.keepPercent}%%): the last kept is %.0f%%, the median frame %.0f%% as sharp as the best.".format(
            100 * chosen.last().quality / best, 100 * all[all.size / 2].quality / best))

        // Reference: the 10 sharpest, aligned on the sharpest, averaged.
        val ref0 = chosen.first()
        val refFrames = chosen.take(min(10, chosen.size))
        val lumRef0 = luminance(video.read(ref0.index), w, h, video.bayer)
        val win = window(lumRef0, w, h, ref0.cx, ref0.cy)
        var refLum = FloatArray(w * h)
        run {
            val acc = DoubleArray(w * h)
            for (g in refFrames) {
                val lum = luminance(video.read(g.index), w, h, video.bayer)
                val (sx, sy) = shiftOf(lumRef0, lum, w, h, win, g.cx - ref0.cx, g.cy - ref0.cy)
                val moved = shift(lum, w, h, sx, sy)
                for (i in acc.indices) acc[i] += moved[i]
            }
            refLum = FloatArray(w * h) { (acc[it] / refFrames.size).toFloat() }
        }

        // Patches for multi-point alignment: a grid over the disc, where there is detail.
        val patches = if (options.multiPoint) patchesOn(refLum, w, h) else emptyList()
        if (patches.isNotEmpty()) log("Multi-point alignment on ${patches.size} patches of ${patches.first().size} pixels.")

        // Stack: align each kept frame on the reference and add it up, in colour.
        val outPlanes = if (colour) 3 else 1
        val sum = Array(outPlanes) { DoubleArray(w * h) }
        val weight = DoubleArray(w * h)
        val added = AtomicInteger()
        val lock = Any()
        IntStream.range(0, chosen.size).parallel().forEach { k ->
            if (isCancelled()) return@forEach
            val g = chosen[k]
            val raw = video.read(g.index)
            val lum = luminance(raw, w, h, video.bayer)
            val (sx, sy) = shiftOf(refLum, lum, w, h, win, g.cx - ref0.cx, g.cy - ref0.cy)
            val planes = when {
                video.bayer != null -> Stacker.debayerFull(raw[0], w, h, video.bayer!!)
                else -> raw
            }
            // Local shifts per patch, smoothed into a field over the frame; else one shift for the whole frame.
            val field = if (patches.isNotEmpty()) localField(refLum, shift(lum, w, h, sx, sy), w, h, patches)?.dense(w, h) else null
            val moved = planes.map { p -> warp(p, w, h, sx, sy, field) }
            synchronized(lock) {
                for (c in 0 until outPlanes) {
                    val src = moved[if (moved.size == 1) 0 else c]
                    val dst = sum[c]
                    for (i in dst.indices) { val v = src[i]; if (v.isFinite()) { dst[i] += v; if (c == 0) weight[i] += 1.0 } }
                }
            }
            onProgress(Stacker.Progress("Aligning and stacking", added.incrementAndGet(), chosen.size))
        }
        if (isCancelled()) throw InterruptedException("Stacking cancelled")
        val stacked = sum.map { s -> FloatArray(w * h) { i -> if (weight[i] > 0) (s[i] / weight[i]).toFloat() else Float.NaN } }
        val sharpened = if (options.sharpen == Sharpen.OFF) stacked else stacked.map { waveletSharpen(it, w, h, options.sharpen.gains) }
        if (options.sharpen != Sharpen.OFF) log("Sharpened with wavelets (${options.sharpen.label.lowercase()}).")
        onProgress(Stacker.Progress("Done", 1, 1))
        return Result(w, h, stacked, sharpened, n, keep, chosen.last().quality / best, all[all.size / 2].quality / best, patches.size)
    }

    /** Luminance for grading and alignment: a raw mosaic's 2×2 cells averaged (at full size), or the mean of RGB. */
    fun luminance(planes: List<FloatArray>, w: Int, h: Int, bayer: String?): FloatArray {
        if (planes.size == 3) return FloatArray(w * h) { (planes[0][it] + planes[1][it] + planes[2][it]) / 3 }
        val p = planes[0]
        if (bayer == null) return p
        // Each pixel with its right, lower and diagonal neighbour: one of each colour, so the mosaic's pattern goes.
        return FloatArray(w * h) { i ->
            val x = i % w; val y = i / w
            val x1 = if (x + 1 < w) x + 1 else x - 1; val y1 = if (y + 1 < h) y + 1 else y - 1
            (p[i] + p[y * w + x1] + p[y1 * w + x] + p[y1 * w + x1]) / 4
        }
    }

    /** Centre of brightness of what stands above the background. */
    private fun centroid(p: FloatArray, w: Int, h: Int): Pair<Double, Double> {
        var peak = 0f; var lo = Float.MAX_VALUE
        for (v in p) { if (v > peak) peak = v; if (v < lo) lo = v }
        val thr = lo + (peak - lo) * 0.2f
        var sx = 0.0; var sy = 0.0; var s = 0.0
        for (y in 0 until h) for (x in 0 until w) { val v = p[y * w + x] - thr; if (v > 0) { sx += v * x; sy += v * y; s += v } }
        return if (s > 0) (sx / s) to (sy / s) else (w / 2.0) to (h / 2.0)
    }

    /** Sharpness: mean squared gradient over the bright part, divided by its brightness squared. */
    private fun sharpness(p: FloatArray, w: Int, h: Int): Double {
        var peak = 0f; var lo = Float.MAX_VALUE
        for (v in p) { if (v > peak) peak = v; if (v < lo) lo = v }
        val thr = lo + (peak - lo) * 0.15f
        var g = 0.0; var b = 0.0; var n = 0
        // A light blur first, so noise (which every frame has alike) counts for less than detail.
        for (y in 2 until h - 2 step 1) for (x in 2 until w - 2) {
            val i = y * w + x
            if (p[i] < thr) continue
            val gx = (p[i + 2] - p[i - 2]).toDouble(); val gy = (p[i + 2 * w] - p[i - 2 * w]).toDouble()
            g += gx * gx + gy * gy; b += p[i]; n++
        }
        if (n == 0) return 0.0
        val mean = b / n
        return g / n / (mean * mean)
    }

    /** A square window (power of two) around the object for phase correlation. */
    private class Window(val x0: Int, val y0: Int, val size: Int)

    private fun window(p: FloatArray, w: Int, h: Int, cx: Double, cy: Double): Window {
        // The object's extent above the threshold.
        var peak = 0f; var lo = Float.MAX_VALUE
        for (v in p) { if (v > peak) peak = v; if (v < lo) lo = v }
        val thr = lo + (peak - lo) * 0.2f
        var x0 = w; var x1 = 0; var y0 = h; var y1 = 0
        for (y in 0 until h) for (x in 0 until w) if (p[y * w + x] > thr) { x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }
        val extent = max(x1 - x0, y1 - y0) + 32
        var size = 64
        while (size < extent && size < 1024 && size * 2 <= min(w, h)) size *= 2
        size = min(size, Integer.highestOneBit(min(w, h)))
        val wx = (cx - size / 2).toInt().coerceIn(0, w - size); val wy = (cy - size / 2).toInt().coerceIn(0, h - size)
        return Window(wx, wy, size)
    }

    /** Shift of [img] against [ref] (where [img] has the feature at ref + shift), from a centroid guess and phase correlation. */
    private fun shiftOf(ref: FloatArray, img: FloatArray, w: Int, h: Int, win: Window, gx: Double, gy: Double): Pair<Double, Double> {
        val ix = Math.round(gx).toInt(); val iy = Math.round(gy).toInt()
        val (dx, dy) = phaseCorrelate(ref, img, w, h, win.x0, win.y0, win.size, ix, iy) ?: return gx to gy
        return (ix + dx) to (iy + dy)
    }

    /**
     * Phase correlation of [ref] at ([x0], [y0]) against [img] at the same box moved by ([ox], [oy]):
     * the remaining shift, to a fraction of a pixel. Null when the box leaves the frame.
     */
    private fun phaseCorrelate(ref: FloatArray, img: FloatArray, w: Int, h: Int, x0: Int, y0: Int, size: Int, ox: Int, oy: Int): Pair<Double, Double>? {
        if (x0 + ox < 0 || y0 + oy < 0 || x0 + ox + size > w || y0 + oy + size > h) return null
        val n = size * size
        val ar = DoubleArray(n); val ai = DoubleArray(n); val br = DoubleArray(n); val bi = DoubleArray(n)
        // Hann window, so the box's edges don't dominate.
        val hann = DoubleArray(size) { 0.5 - 0.5 * cos(2 * Math.PI * it / (size - 1)) }
        var ma = 0.0; var mb = 0.0
        for (y in 0 until size) for (x in 0 until size) { ma += ref[(y0 + y) * w + x0 + x]; mb += img[(y0 + oy + y) * w + x0 + ox + x] }
        ma /= n; mb /= n
        for (y in 0 until size) for (x in 0 until size) {
            val k = hann[x] * hann[y]
            ar[y * size + x] = (ref[(y0 + y) * w + x0 + x] - ma) * k
            br[y * size + x] = (img[(y0 + oy + y) * w + x0 + ox + x] - mb) * k
        }
        fft2(ar, ai, size, false); fft2(br, bi, size, false)
        // Cross-power spectrum, normalised: only the phase (the shift) is left.
        for (i in 0 until n) {
            val re = br[i] * ar[i] + bi[i] * ai[i]; val im = bi[i] * ar[i] - br[i] * ai[i]
            val m = sqrt(re * re + im * im) + 1e-12
            ar[i] = re / m; ai[i] = im / m
        }
        fft2(ar, ai, size, true)
        var best = 0; for (i in 1 until n) if (ar[i] > ar[best]) best = i
        val px = best % size; val py = best / size
        fun at(x: Int, y: Int) = ar[((y + size) % size) * size + (x + size) % size]
        // Parabola through the peak and its neighbours, for the fraction.
        fun frac(m: Double, c: Double, p: Double) = (m - p) / (2 * (m - 2 * c + p)).let { if (abs(it) < 1e-12) 1e12 else it }
        val fx = frac(at(px - 1, py), at(px, py), at(px + 1, py)).coerceIn(-0.5, 0.5)
        val fy = frac(at(px, py - 1), at(px, py), at(px, py + 1)).coerceIn(-0.5, 0.5)
        val sx = (if (px > size / 2) px - size else px) + fx
        val sy = (if (py > size / 2) py - size else py) + fy
        return sx to sy
    }

    /** In-place 2D FFT of a [size]×[size] complex array (size a power of two). */
    private fun fft2(re: DoubleArray, im: DoubleArray, size: Int, inverse: Boolean) {
        val r = DoubleArray(size); val i = DoubleArray(size)
        for (y in 0 until size) {
            System.arraycopy(re, y * size, r, 0, size); System.arraycopy(im, y * size, i, 0, size)
            fft(r, i, inverse)
            System.arraycopy(r, 0, re, y * size, size); System.arraycopy(i, 0, im, y * size, size)
        }
        for (x in 0 until size) {
            for (y in 0 until size) { r[y] = re[y * size + x]; i[y] = im[y * size + x] }
            fft(r, i, inverse)
            for (y in 0 until size) { re[y * size + x] = r[y]; im[y * size + x] = i[y] }
        }
    }

    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = 2 * Math.PI / len * (if (inverse) 1 else -1)
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val tr = re[b] * cr - im[b] * ci; val ti = re[b] * ci + im[b] * cr
                    re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) for (k in 0 until n) { re[k] /= n; im[k] /= n }
    }

    /** [p] moved so that what was at (x + sx, y + sy) is at (x, y), bilinear; NaN off the frame. */
    private fun shift(p: FloatArray, w: Int, h: Int, sx: Double, sy: Double): FloatArray = warp(p, w, h, sx, sy, null)

    /** A field of local shifts: per patch centre, interpolated between them. */
    private class Field(val xs: DoubleArray, val ys: DoubleArray, val dx: DoubleArray, val dy: DoubleArray, val spacing: Double) {
        /** Inverse-distance blend of the patches near [x], [y]. */
        fun at(x: Double, y: Double, out: DoubleArray) {
            var sx = 0.0; var sy = 0.0; var sw = 0.0
            for (k in xs.indices) {
                val d2 = (xs[k] - x) * (xs[k] - x) + (ys[k] - y) * (ys[k] - y)
                val wgt = kotlin.math.exp(-d2 / (2 * spacing * spacing))
                sx += wgt * dx[k]; sy += wgt * dy[k]; sw += wgt
            }
            if (sw > 1e-6) { out[0] = sx / sw; out[1] = sy / sw } else { out[0] = 0.0; out[1] = 0.0 }
        }

        /** The field at every pixel: worked out every 8 pixels and interpolated between. */
        fun dense(w: Int, h: Int): Pair<FloatArray, FloatArray> {
            val step = 8
            val gw = w / step + 2; val gh = h / step + 2
            val gx = FloatArray(gw * gh); val gy = FloatArray(gw * gh)
            val o = DoubleArray(2)
            for (j in 0 until gh) for (i in 0 until gw) { at(i * step.toDouble(), j * step.toDouble(), o); gx[j * gw + i] = o[0].toFloat(); gy[j * gw + i] = o[1].toFloat() }
            val dx = FloatArray(w * h); val dy = FloatArray(w * h)
            for (y in 0 until h) {
                val j = y / step; val fy = (y % step) / step.toFloat()
                for (x in 0 until w) {
                    val i = x / step; val fx = (x % step) / step.toFloat()
                    val a = j * gw + i
                    fun lerp(g: FloatArray) = (g[a] * (1 - fx) + g[a + 1] * fx) * (1 - fy) + (g[a + gw] * (1 - fx) + g[a + gw + 1] * fx) * fy
                    dx[y * w + x] = lerp(gx); dy[y * w + x] = lerp(gy)
                }
            }
            return dx to dy
        }
    }

    private class Patch(val x0: Int, val y0: Int, val size: Int)

    /** Patches on a grid over the object, where it has detail; none for a small disc (a planet), where one shift is enough. */
    private fun patchesOn(ref: FloatArray, w: Int, h: Int): List<Patch> {
        val size = 64
        var peak = 0f; var lo = Float.MAX_VALUE
        for (v in ref) if (v.isFinite()) { if (v > peak) peak = v; if (v < lo) lo = v }
        val thr = lo + (peak - lo) * 0.2f
        val out = ArrayList<Patch>()
        var y = 8
        while (y + size + 8 <= h) {
            var x = 8
            while (x + size + 8 <= w) {
                var bright = 0; var g = 0.0
                for (yy in y until y + size step 2) for (xx in x until x + size step 2) {
                    val v = ref[yy * w + xx]
                    if (v > thr) bright++
                    if (xx + 2 < w) g += abs(ref[yy * w + xx + 2] - v)
                }
                if (bright > size * size / 4 * 0.9 && g / (size * size / 4) > (peak - lo) * 0.01) out += Patch(x, y, size)
                x += size / 2
            }
            y += size / 2
        }
        // Worth it on a big disc only.
        return if (out.size >= 6) out else emptyList()
    }

    private fun localField(ref: FloatArray, img: FloatArray, w: Int, h: Int, patches: List<Patch>): Field? {
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>(); val dx = ArrayList<Double>(); val dy = ArrayList<Double>()
        val clean = FloatArray(img.size) { val v = img[it]; if (v.isFinite()) v else 0f }
        for (p in patches) {
            val s = phaseCorrelate(ref, clean, w, h, p.x0, p.y0, p.size, 0, 0) ?: continue
            // Seeing moves patches by a few pixels; more is a bad match.
            if (abs(s.first) > 4 || abs(s.second) > 4) continue
            xs += p.x0 + p.size / 2.0; ys += p.y0 + p.size / 2.0; dx += s.first; dy += s.second
        }
        if (xs.size < 4) return null
        return Field(xs.toDoubleArray(), ys.toDoubleArray(), dx.toDoubleArray(), dy.toDoubleArray(), patches.first().size / 1.5)
    }

    private fun warp(p: FloatArray, w: Int, h: Int, sx: Double, sy: Double, field: Pair<FloatArray, FloatArray>?): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var fx = x + sx; var fy = y + sy
            if (field != null) { fx += field.first[y * w + x]; fy += field.second[y * w + x] }
            val x0 = floor(fx).toInt(); val y0 = floor(fy).toInt()
            if (x0 < 0 || y0 < 0 || x0 >= w - 1 || y0 >= h - 1) { out[y * w + x] = Float.NaN; continue }
            val ax = (fx - x0).toFloat(); val ay = (fy - y0).toFloat()
            val i = y0 * w + x0
            val top = p[i] + (p[i + 1] - p[i]) * ax
            val bot = p[i + w] + (p[i + w + 1] - p[i + w]) * ax
            out[y * w + x] = top + (bot - top) * ay
        }
        return out
    }

    /**
     * Wavelet sharpening (à trous, B3 spline), as RegiStax: the image split into detail layers of
     * 1, 2, 4 and 8 pixels and a smooth rest; each layer multiplied by its gain and added back.
     */
    fun waveletSharpen(p: FloatArray, w: Int, h: Int, gains: DoubleArray): FloatArray {
        val kernel = floatArrayOf(1f / 16, 4f / 16, 6f / 16, 4f / 16, 1f / 16)
        val clean = FloatArray(p.size) { if (p[it].isFinite()) p[it] else 0f }
        var cur = clean
        val out = FloatArray(p.size)
        for ((level, gain) in gains.withIndex()) {
            val step = 1 shl level
            val tmp = FloatArray(p.size); val next = FloatArray(p.size)
            for (y in 0 until h) for (x in 0 until w) {
                var s = 0f
                for (k in -2..2) { val xx = (x + k * step).coerceIn(0, w - 1); s += kernel[k + 2] * cur[y * w + xx] }
                tmp[y * w + x] = s
            }
            for (y in 0 until h) for (x in 0 until w) {
                var s = 0f
                for (k in -2..2) { val yy = (y + k * step).coerceIn(0, h - 1); s += kernel[k + 2] * tmp[yy * w + x] }
                next[y * w + x] = s
            }
            for (i in out.indices) out[i] += ((cur[i] - next[i]) * gain).toFloat()
            cur = next
        }
        for (i in out.indices) out[i] = if (p[i].isFinite()) max(0f, out[i] + cur[i]) else Float.NaN
        return out
    }
}
