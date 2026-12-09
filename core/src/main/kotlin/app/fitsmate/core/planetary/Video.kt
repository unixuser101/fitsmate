package app.fitsmate.core.planetary

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * A planetary capture: many short frames of the Moon, Sun or a planet. Read from a SER file (the
 * planetary cameras' format, which FireCapture, SharpCap and ASIStudio write) or an uncompressed
 * AVI (the smart telescopes' raw video). Compressed video (MP4, H.264) loses the fine detail lucky
 * imaging is after and isn't read.
 */
interface Video : AutoCloseable {
    val width: Int
    val height: Int
    val frames: Int
    /** Bayer pattern of a colour sensor's raw frames (RGGB, …), or null: mono, or already colour. */
    val bayer: String?
    /** 3 for frames already in colour (RGB), else 1. */
    val planes: Int
    /** Frame [i] as [planes] float planes (0 to 65535 for 16-bit, 0 to 255 for 8-bit). */
    fun read(i: Int): List<FloatArray>

    companion object {
        fun open(file: File, bayer: String? = null): Video = when (file.extension.lowercase()) {
            "ser" -> SerVideo(file, bayer)
            "avi" -> AviVideo(file, bayer)
            else -> throw IOException("${file.name}: not a SER or uncompressed AVI video. Record SER or AVI, or convert MP4 with PIPP.")
        }

        fun isVideo(name: String) = name.substringAfterLast('.', "").lowercase() in setOf("ser", "avi")

        /**
         * Guesses whether a mono-looking frame is really a colour sensor's raw mosaic, and its
         * pattern: neighbouring pixels then differ far more than pixels two apart, and the two
         * green cells match. The brighter of the other two is taken as red (planets and the Moon
         * are redder than blue).
         */
        fun guessBayer(p: FloatArray, w: Int, h: Int): String? {
            var d1 = 0.0; var d2 = 0.0; var n = 0
            val sums = DoubleArray(4); val counts = IntArray(4)
            var peak = 0f
            for (v in p) if (v > peak) peak = v
            val bright = peak * 0.15f
            for (y in 0 until h - 2 step 1) for (x in 0 until w - 2) {
                val v = p[y * w + x]
                if (v < bright) continue
                d1 += abs(v - p[y * w + x + 1]); d2 += abs(v - p[y * w + x + 2]); n++
                val k = (y % 2) * 2 + x % 2
                sums[k] += v; counts[k]++
            }
            if (n < 200 || d1 < 1.6 * d2) return null
            val m = DoubleArray(4) { sums[it] / counts[it].coerceAtLeast(1) }
            // Greens on the diagonal 0-3 (GRBG/GBRG) or 1-2 (RGGB/BGGR): the pair that matches.
            val diag03 = abs(m[0] - m[3]) / (m[0] + m[3]); val diag12 = abs(m[1] - m[2]) / (m[1] + m[2])
            return if (diag12 < diag03) { if (m[0] >= m[3]) "RGGB" else "BGGR" } else { if (m[1] >= m[2]) "GRBG" else "GBRG" }
        }
    }
}

/** SER: a 178-byte header, then the frames back to back. */
class SerVideo(file: File, bayerOverride: String? = null) : Video {
    private val raf = RandomAccessFile(file, "r")
    override val width: Int
    override val height: Int
    override val frames: Int
    override val bayer: String?
    override val planes: Int
    private val bytes: Int
    private val bgr: Boolean
    private val frameSize: Long
    private var bigEndian: Boolean? = null

    init {
        val h = ByteArray(178)
        raf.readFully(h)
        if (String(h, 0, 14, Charsets.US_ASCII) != "LUCAM-RECORDER") throw IOException("${file.name}: not a SER file")
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val colour = b.getInt(18)
        width = b.getInt(26); height = b.getInt(30)
        val depth = b.getInt(34)
        bytes = if (depth > 8) 2 else 1
        frames = b.getInt(38)
        planes = if (colour >= 100) 3 else 1
        bgr = colour == 101
        bayer = bayerOverride ?: when (colour) { 8 -> "RGGB"; 9 -> "GRBG"; 10 -> "GBRG"; 11 -> "BGGR"; else -> null }
        frameSize = width.toLong() * height * planes * bytes
        if (width <= 0 || height <= 0 || frames <= 0) throw IOException("${file.name}: empty SER file")
        val available = ((file.length() - 178) / frameSize).toInt()
        if (available < frames) throw IOException("${file.name}: holds $available of its $frames frames (cut short?)")
    }

    override fun read(i: Int): List<FloatArray> {
        val buf = ByteArray(frameSize.toInt())
        synchronized(raf) { raf.seek(178 + i * frameSize); raf.readFully(buf) }
        // 16-bit byte order: the header's flag is set the wrong way round by many programs, so the
        // order that gives the smoother image wins (decided once, on the first frame read).
        if (bytes == 2 && bigEndian == null) bigEndian = smoother(buf)
        val out = List(planes) { FloatArray(width * height) }
        val n = width * height
        if (bytes == 1) {
            for (k in 0 until n) for (c in 0 until planes) out[if (bgr) planes - 1 - c else c][k] = (buf[k * planes + c].toInt() and 0xFF).toFloat()
        } else {
            val be = bigEndian == true
            for (k in 0 until n) for (c in 0 until planes) {
                val j = (k * planes + c) * 2
                val v = if (be) ((buf[j].toInt() and 0xFF) shl 8) or (buf[j + 1].toInt() and 0xFF) else ((buf[j + 1].toInt() and 0xFF) shl 8) or (buf[j].toInt() and 0xFF)
                out[if (bgr) planes - 1 - c else c][k] = v.toFloat()
            }
        }
        return out
    }

    private fun smoother(buf: ByteArray): Boolean {
        var le = 0.0; var be = 0.0
        val step = planes * 2
        var j = 0
        while (j + step + 1 < buf.size && j < 2_000_000) {
            val l0 = ((buf[j + 1].toInt() and 0xFF) shl 8) or (buf[j].toInt() and 0xFF); val l1 = ((buf[j + step + 1].toInt() and 0xFF) shl 8) or (buf[j + step].toInt() and 0xFF)
            val b0 = ((buf[j].toInt() and 0xFF) shl 8) or (buf[j + 1].toInt() and 0xFF); val b1 = ((buf[j + step].toInt() and 0xFF) shl 8) or (buf[j + step + 1].toInt() and 0xFF)
            le += abs(l0 - l1); be += abs(b0 - b1)
            j += step
        }
        return be < le
    }

    override fun close() = raf.close()
}

/**
 * Uncompressed AVI (and its OpenDML extension past 1 GB): 8-bit grey or raw mosaic (Y800, GREY,
 * paletted 8-bit), 16-bit grey (Y16), or 24-bit BGR.
 */
class AviVideo(file: File, bayerOverride: String? = null) : Video {
    private val raf = RandomAccessFile(file, "r")
    override val width: Int
    override val height: Int
    override val frames: Int get() = offsets.size
    override val bayer: String?
    override val planes: Int
    private val bits: Int
    private val bottomUp: Boolean
    private val padded: Boolean
    private val offsets = ArrayList<Long>()
    private val sizes = ArrayList<Int>()

    init {
        val head = ByteArray(12)
        raf.readFully(head)
        if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF" || String(head, 8, 4, Charsets.US_ASCII) != "AVI ") throw IOException("${file.name}: not an AVI file")
        var w = 0; var h = 0; var bitCount = 0; var compression = ""
        // Walk every chunk: the stream format in hdrl, the frames in each movi list.
        fun walk(start: Long, end: Long) {
            var pos = start
            val hdr = ByteArray(12)
            while (pos + 8 <= end) {
                raf.seek(pos)
                if (raf.read(hdr, 0, 8) < 8) break
                val id = String(hdr, 0, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(hdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                when (id) {
                    "RIFF", "LIST" -> { raf.seek(pos + 8); raf.read(hdr, 0, 4); walk(pos + 12, minOf(end, pos + 8 + size)) }
                    "strf" -> if (w == 0) {
                        val f = ByteArray(minOf(size, 40).toInt()); raf.seek(pos + 8); raf.readFully(f)
                        val b = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
                        w = b.getInt(4); h = b.getInt(8); bitCount = b.getShort(14).toInt(); compression = String(f, 16, 4, Charsets.US_ASCII)
                    }
                    else -> if (id.length == 4 && id[2] == 'd' && (id[3] == 'b' || id[3] == 'c') && size > 0) { offsets += pos + 8; sizes += size.toInt() }
                }
                pos += 8 + size + (size and 1)
            }
        }
        walk(12, raf.length())
        if (w == 0 || offsets.isEmpty()) throw IOException("${file.name}: no video frames found")
        // BI_RGB (0) or a grey FOURCC; anything else is a codec.
        val rgb = compression.all { it == '\u0000' }
        val code = compression.trimEnd(' ', '\u0000')
        if (!rgb && code !in setOf("Y800", "Y8", "GREY", "Y16", "RAW"))
            throw IOException("${file.name}: compressed AVI ($code). Record uncompressed (raw) AVI or SER.")
        width = w; height = abs(h)
        // BI_RGB rows are stored bottom to top (unless the height is negative) and padded to 4 bytes.
        bottomUp = rgb && h > 0
        padded = rgb
        bits = if (code == "Y16") 16 else bitCount
        planes = if (bits == 24) 3 else 1
        bayer = if (planes == 1) bayerOverride ?: runCatching { Video.guessBayer(read(minOf(frames - 1, frames / 2))[0], width, height) }.getOrNull() else null
    }

    override fun read(i: Int): List<FloatArray> {
        val buf = ByteArray(sizes[i])
        synchronized(raf) { raf.seek(offsets[i]); raf.readFully(buf) }
        val n = width * height
        val bpp = bits / 8
        val stride = if (padded) (width * bpp + 3) / 4 * 4 else width * bpp
        val out = List(if (bits == 24) 3 else 1) { FloatArray(n) }
        for (y in 0 until height) {
            val row = (if (bottomUp) height - 1 - y else y) * stride
            for (x in 0 until width) {
                val j = row + x * bpp
                if (j + bpp - 1 >= buf.size) continue
                val k = y * width + x
                when (bits) {
                    8 -> out[0][k] = (buf[j].toInt() and 0xFF).toFloat()
                    16 -> out[0][k] = (((buf[j + 1].toInt() and 0xFF) shl 8) or (buf[j].toInt() and 0xFF)).toFloat()
                    24 -> { out[2][k] = (buf[j].toInt() and 0xFF).toFloat(); out[1][k] = (buf[j + 1].toInt() and 0xFF).toFloat(); out[0][k] = (buf[j + 2].toInt() and 0xFF).toFloat() }
                    else -> throw IOException("AVI with $bits bits per pixel is not supported")
                }
            }
        }
        return out
    }
    override fun close() = raf.close()
}
