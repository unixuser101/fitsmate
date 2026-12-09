package app.fitsmate.core

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A FITS header card, e.g. `EXPTIME = 30.0 / exposure`. */
data class FitsCard(val key: String, val value: String?, val comment: String?)

data class FitsHeader(val cards: List<FitsCard>) {
    private val byKey = cards.filter { it.value != null }.associateBy { it.key }

    fun string(key: String): String? = byKey[key]?.value?.let { v ->
        if (v.startsWith("'")) v.removePrefix("'").substringBeforeLast("'").replace("''", "'").trimEnd() else v
    }

    fun int(key: String): Int? = string(key)?.toDoubleOrNull()?.toInt()
    fun double(key: String): Double? = string(key)?.replace('D', 'E')?.toDoubleOrNull()

    val bitpix: Int get() = int("BITPIX") ?: throw IOException("FITS header has no BITPIX")
    val naxis: Int get() = int("NAXIS") ?: 0
    fun axis(n: Int): Int = int("NAXIS$n") ?: 0
    val bzero: Double get() = double("BZERO") ?: 0.0
    val bscale: Double get() = double("BSCALE") ?: 1.0
}

/**
 * A preview of a FITS image: [pixels] are ARGB, [width] x [height], already stretched for display.
 * Planar RGB cubes (NAXIS3 = 3) come out in colour; mono images in grey.
 */
class FitsPreview(val header: FitsHeader, val width: Int, val height: Int, val pixels: IntArray, val stats: FrameStats)

/**
 * Quick quality numbers for spotting bad frames: clouds raise the background and hide stars,
 * trailing or bad focus cuts the star count. Measured on the preview grid, binned 2x2 so a
 * colour (Bayer) sensor's pattern does not count as stars.
 */
data class FrameStats(val background: Double, val noise: Double, val stars: Int)

object Fits {
    private const val BLOCK = 2880
    private const val CARD = 80

    fun readHeader(input: InputStream): FitsHeader {
        val cards = ArrayList<FitsCard>()
        val buf = ByteArray(BLOCK)
        val data = DataInputStream(input)
        var ended = false
        var first = true
        while (!ended) {
            try {
                data.readFully(buf)
            } catch (e: EOFException) {
                throw IOException("File ended inside the FITS header", e)
            }
            if (first) {
                if (String(buf, 0, 6, Charsets.US_ASCII) != "SIMPLE") throw IOException("Not a FITS file")
                first = false
            }
            for (i in 0 until BLOCK / CARD) {
                val card = String(buf, i * CARD, CARD, Charsets.US_ASCII)
                val key = card.substring(0, 8).trim()
                if (key == "END") { ended = true; break }
                if (key.isEmpty()) continue
                cards += parseCard(key, card)
            }
        }
        return FitsHeader(cards)
    }

    private fun parseCard(key: String, card: String): FitsCard {
        if (card.length < 10 || card.substring(8, 10) != "= ") {
            return FitsCard(key, null, card.substring(8).trim().ifEmpty { null })
        }
        val rest = card.substring(10)
        val trimmed = rest.trimStart()
        return if (trimmed.startsWith("'")) {
            // String value: find the closing quote, skipping doubled quotes.
            var i = 1
            while (i < trimmed.length) {
                if (trimmed[i] == '\'') {
                    if (i + 1 < trimmed.length && trimmed[i + 1] == '\'') { i += 2; continue }
                    break
                }
                i++
            }
            val value = trimmed.substring(0, min(i + 1, trimmed.length))
            val comment = trimmed.substring(min(i + 1, trimmed.length)).substringAfter('/', "").trim()
            FitsCard(key, value, comment.ifEmpty { null })
        } else {
            val value = rest.substringBefore('/').trim()
            val comment = if ('/' in rest) rest.substringAfter('/').trim() else ""
            FitsCard(key, value.ifEmpty { null }, comment.ifEmpty { null })
        }
    }

    /**
     * Reads a FITS image and returns a stretched preview no larger than [maxSide] pixels on its
     * longest side. Pixels are subsampled while reading, so a 4K frame never sits in memory whole.
     */
    fun readPreview(input: InputStream, maxSide: Int = 1600): FitsPreview {
        val header = readHeader(input)
        if (header.naxis < 2) throw IOException("FITS file holds no image (NAXIS=${header.naxis})")
        val w = header.axis(1)
        val h = header.axis(2)
        val planes = if (header.naxis >= 3) header.axis(3) else 1
        val bytesPer = when (header.bitpix) {
            8 -> 1; 16 -> 2; 32 -> 4; -32 -> 4; -64 -> 8
            else -> throw IOException("Unsupported BITPIX ${header.bitpix}")
        }
        val step = max(1, ((max(w, h) + maxSide - 1) / maxSide))
        val ow = (w + step - 1) / step
        val oh = (h + step - 1) / step
        val colour = planes == 3
        val usedPlanes = if (colour) 3 else 1
        val values = Array(usedPlanes) { FloatArray(ow * oh) }

        val data = DataInputStream(input.buffered(1 shl 16))
        val row = ByteArray(w * bytesPer)
        val bzero = header.bzero
        val bscale = header.bscale
        for (p in 0 until usedPlanes) {
            val out = values[p]
            for (y in 0 until h) {
                data.readFully(row)
                if (y % step != 0) continue
                val oy = y / step
                var x = 0
                var ox = 0
                while (x < w) {
                    val raw = decode(row, x * bytesPer, header.bitpix)
                    out[oy * ow + ox] = (bzero + bscale * raw).toFloat()
                    x += step; ox++
                }
            }
        }
        // FITS stores the bottom row first; flip so the preview matches the JPG.
        val pixels = IntArray(ow * oh)
        val stretched = values.map { autoStretch(it) }
        for (y in 0 until oh) {
            val src = (oh - 1 - y) * ow
            for (x in 0 until ow) {
                val r = stretched[0][src + x]
                val g = if (colour) stretched[1][src + x] else r
                val b = if (colour) stretched[2][src + x] else r
                pixels[y * ow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val statsPlane = if (colour) values[1] else values[0]
        return FitsPreview(header, ow, oh, pixels, frameStats(statsPlane, ow, oh))
    }

    /**
     * The image as one luminance plane for measuring stars. Colour (Bayer) frames are reduced
     * 2x2 using the mean of the two green pixels, so the Bayer grid doesn't distort star shapes;
     * RGB cubes use the green plane; mono frames are used as they are. [scale] is how many
     * original pixels one output pixel spans (1 or 2).
     */
    class Luminance(val width: Int, val height: Int, val data: FloatArray, val scale: Int, val saturation: Double, val header: FitsHeader)

    fun readLuminance(input: InputStream): Luminance {
        val header = readHeader(input)
        if (header.naxis < 2) throw IOException("FITS file holds no image (NAXIS=${header.naxis})")
        val w = header.axis(1)
        val h = header.axis(2)
        val planes = if (header.naxis >= 3) header.axis(3) else 1
        val bytesPer = when (header.bitpix) { 8 -> 1; 16 -> 2; 32 -> 4; -32 -> 4; -64 -> 8; else -> throw IOException("Unsupported BITPIX ${header.bitpix}") }
        val data = DataInputStream(input.buffered(1 shl 16))
        val row = ByteArray(w * bytesPer)
        val bzero = header.bzero
        val bscale = header.bscale
        fun readPlane(): FloatArray {
            val out = FloatArray(w * h)
            val z = bzero.toFloat()
            val k = bscale.toFloat()
            for (y in 0 until h) {
                data.readFully(row)
                val o = y * w
                if (header.bitpix == 16) {
                    // The usual case (16-bit subs from DWARF and Seestar), decoded inline: about 5x faster.
                    for (x in 0 until w) out[o + x] = z + k * ((row[2 * x].toInt() shl 8) or (row[2 * x + 1].toInt() and 0xFF)).toShort()
                } else {
                    for (x in 0 until w) out[o + x] = (bzero + bscale * decode(row, x * bytesPer, header.bitpix)).toFloat()
                }
            }
            return out
        }
        val saturation = when (header.bitpix) {
            8 -> 255.0
            16 -> if (bzero >= 32768) 65535.0 else 32767.0
            else -> Double.NaN
        }
        if (planes >= 3) {
            readPlane() // red
            val g = readPlane()
            return Luminance(w, h, g, 1, if (saturation.isNaN()) g.max().toDouble() else saturation, header)
        }
        val plane = readPlane()
        val sat = if (saturation.isNaN()) plane.max().toDouble() else saturation
        val bayer = header.string("BAYERPAT")?.trim()?.uppercase() ?: header.string("COLORTYP")?.trim()?.uppercase()
        val isColour = bayer != null && bayer.length == 4 && bayer.all { it in "RGB" }
        if (!isColour) return Luminance(w, h, plane, 1, sat, header)
        // Positions of the two greens inside each 2x2 cell.
        val greens = bayer!!.withIndex().filter { it.value == 'G' }.map { it.index % 2 to it.index / 2 }
        val ow = w / 2
        val oh = h / 2
        val out = FloatArray(ow * oh)
        for (y in 0 until oh) for (x in 0 until ow) {
            var sum = 0f
            for ((gx, gy) in greens) sum += plane[(2 * y + gy) * w + 2 * x + gx]
            out[y * ow + x] = sum / greens.size
        }
        return Luminance(ow, oh, out, 2, sat, header)
    }

    /** Raw pixel planes (1 for mono or Bayer, 3 for an RGB cube), scaled with BZERO/BSCALE. */
    class Image(val width: Int, val height: Int, val planes: List<FloatArray>, val saturation: Double, val header: FitsHeader) {
        /** Bayer pattern such as RGGB, or null for mono or already-colour data. */
        val bayer: String? get() {
            if (planes.size != 1) return null
            val p = (header.string("BAYERPAT") ?: header.string("COLORTYP"))?.trim()?.uppercase() ?: return null
            return p.takeIf { it.length == 4 && it.all { c -> c in "RGB" } }
        }
    }

    fun readImage(input: InputStream): Image {
        val header = readHeader(input)
        if (header.naxis < 2) throw IOException("FITS file holds no image (NAXIS=${header.naxis})")
        val w = header.axis(1)
        val h = header.axis(2)
        val planes = if (header.naxis >= 3) header.axis(3).coerceIn(1, 3) else 1
        val bytesPer = when (header.bitpix) { 8 -> 1; 16 -> 2; 32 -> 4; -32 -> 4; -64 -> 8; else -> throw IOException("Unsupported BITPIX ${header.bitpix}") }
        val data = DataInputStream(input.buffered(1 shl 16))
        val row = ByteArray(w * bytesPer)
        val bzero = header.bzero
        val bscale = header.bscale
        val out = List(planes) {
            val p = FloatArray(w * h)
            for (y in 0 until h) {
                data.readFully(row)
                val o = y * w
                if (header.bitpix == 16) {
                    // The usual case (16-bit subs from DWARF and Seestar), decoded inline: several times faster.
                    for (x in 0 until w) p[o + x] = (bzero + bscale * ((row[2 * x].toInt() shl 8) or (row[2 * x + 1].toInt() and 0xFF)).toShort()).toFloat()
                } else {
                    for (x in 0 until w) p[o + x] = (bzero + bscale * decode(row, x * bytesPer, header.bitpix)).toFloat()
                }
            }
            p
        }
        val saturation = when (header.bitpix) {
            8 -> 255.0
            16 -> if (bzero >= 32768) 65535.0 else 32767.0
            else -> out.maxOf { p -> p.max().toDouble() }
        }
        return Image(w, h, out, saturation, header)
    }

    private fun decode(b: ByteArray, o: Int, bitpix: Int): Double = when (bitpix) {
        8 -> (b[o].toInt() and 0xFF).toDouble()
        16 -> ((b[o].toInt() shl 8) or (b[o + 1].toInt() and 0xFF)).toShort().toDouble()
        32 -> int32(b, o).toDouble()
        -32 -> Float.fromBits(int32(b, o)).toDouble()
        -64 -> Double.fromBits((int32(b, o).toLong() shl 32) or (int32(b, o + 4).toLong() and 0xFFFFFFFFL))
        else -> 0.0
    }

    private fun int32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF shl 24) or (b[o + 1].toInt() and 0xFF shl 16) or
            (b[o + 2].toInt() and 0xFF shl 8) or (b[o + 3].toInt() and 0xFF)

    /**
     * PixInsight-style screen transfer function: clip shadows at median - 2.8 * MAD,
     * then a midtones transfer that puts the median at 25 % brightness.
     */
    /**
     * One stretch for all of [planes], so their balance is kept: for a colour-calibrated stack,
     * whose colours are already right. [autoStretch] on each plane would undo the calibration.
     */
    fun autoStretchLinked(planes: List<FloatArray>, targetBackground: Double = 0.25): List<IntArray> {
        val per = 200_000 / planes.size.coerceAtLeast(1)
        val all = planes.flatMap { p ->
            val f = p.filter { it.isFinite() }
            if (f.size > per) List(per) { f[(it.toLong() * f.size / per).toInt()] } else f
        }.toFloatArray()
        return planes.map { stretchWith(it, all, targetBackground) }
    }

    fun autoStretch(values: FloatArray, targetBackground: Double = 0.25): IntArray = stretchWith(values, values, targetBackground)

    /** Stretches [values] with the black point and midtones found from [stats]. */
    private fun stretchWith(values: FloatArray, stats: FloatArray, targetBackground: Double): IntArray {
        val finite = stats.filter { it.isFinite() }.toFloatArray()
        if (finite.isEmpty()) return IntArray(values.size)
        val sample = if (finite.size > 200_000) FloatArray(200_000) { finite[(it.toLong() * finite.size / 200_000).toInt()] } else finite.copyOf()
        sample.sort()
        val lo = sample.first().toDouble()
        val hi = sample.last().toDouble()
        val range = if (hi > lo) hi - lo else 1.0
        fun norm(v: Double) = ((v - lo) / range).coerceIn(0.0, 1.0)
        val median = norm(sample[sample.size / 2].toDouble())
        val deviations = FloatArray(sample.size) { kotlin.math.abs(norm(sample[it].toDouble()) - median).toFloat() }
        deviations.sort()
        val mad = deviations[deviations.size / 2] * 1.4826
        val shadows = (median - 2.8 * mad).coerceIn(0.0, 1.0)
        val m = mtf(targetBackground, (median - shadows).coerceAtLeast(0.0) / (1 - shadows).coerceAtLeast(1e-9))
        return IntArray(values.size) { i ->
            val v = values[i]
            if (!v.isFinite()) 0 else {
                val n = ((norm(v.toDouble()) - shadows) / (1 - shadows).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
                (mtf(m, n) * 255).roundToInt().coerceIn(0, 255)
            }
        }
    }

    fun frameStats(v: FloatArray, w: Int, h: Int): FrameStats {
        val bw = w / 2
        val bh = h / 2
        if (bw < 3 || bh < 3) return FrameStats(0.0, 0.0, 0)
        val b = FloatArray(bw * bh) { i ->
            val x = (i % bw) * 2
            val y = (i / bw) * 2
            (v[y * w + x] + v[y * w + x + 1] + v[(y + 1) * w + x] + v[(y + 1) * w + x + 1]) / 4f
        }
        val sorted = b.filter { it.isFinite() }.sorted()
        if (sorted.isEmpty()) return FrameStats(0.0, 0.0, 0)
        val median = sorted[sorted.size / 2].toDouble()
        val dev = sorted.map { kotlin.math.abs(it - median) }.sorted()
        val noise = dev[dev.size / 2] * 1.4826
        val threshold = median + 5 * noise.coerceAtLeast(1e-6)
        var stars = 0
        for (y in 1 until bh - 1) for (x in 1 until bw - 1) {
            val c = b[y * bw + x]
            if (c <= threshold) continue
            var peak = true
            loop@ for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val n = b[(y + dy) * bw + x + dx]
                // Ties go to the first pixel in reading order, so a flat-topped star counts once.
                if (n > c || (n == c && (dy < 0 || (dy == 0 && dx < 0)))) { peak = false; break@loop }
            }
            if (peak) stars++
        }
        return FrameStats(median, noise, stars)
    }

    /** Midtones transfer function with balance [m]. */
    private fun mtf(m: Double, x: Double): Double = when {
        x <= 0 -> 0.0
        x >= 1 -> 1.0
        x == m -> 0.5
        else -> ((m - 1) * x) / ((2 * m - 1) * x - m)
    }
}
