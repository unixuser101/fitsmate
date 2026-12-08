package app.fitsmate.core

import java.io.File

/** Cropping a Final picture into a new Final picture: the rectangle maths and the new file's name. */
object FinalCrop {
    /** A crop as fractions (0..1) of the picture as shown: left, top, right, bottom. */
    data class Fractions(val left: Double, val top: Double, val right: Double, val bottom: Double) {
        fun normalised() = Fractions(minOf(left, right).coerceIn(0.0, 1.0), minOf(top, bottom).coerceIn(0.0, 1.0),
            maxOf(left, right).coerceIn(0.0, 1.0), maxOf(top, bottom).coerceIn(0.0, 1.0))
    }

    /**
     * The crop in the file's own pixels, as x, y, width, height. FITS stores the bottom row first,
     * so with [bottomUp] the rows are counted from the bottom.
     */
    fun pixels(f: Fractions, width: Int, height: Int, bottomUp: Boolean = false): IntArray {
        val n = f.normalised()
        val x0 = Math.round(n.left * width).toInt().coerceIn(0, width - 1)
        val x1 = Math.round(n.right * width).toInt().coerceIn(x0 + 1, width)
        val t = Math.round(n.top * height).toInt().coerceIn(0, height - 1)
        val b = Math.round(n.bottom * height).toInt().coerceIn(t + 1, height)
        val y0 = if (bottomUp) height - b else t
        return intArrayOf(x0, y0, x1 - x0, b - t)
    }

    /** `name_crop.ext`, then `name_crop2.ext`, … : a name not yet used in [dir]. */
    fun newName(dir: File, source: String): String {
        val base = source.substringBeforeLast('.')
        val ext = source.substringAfterLast('.', "")
        fun n(i: Int) = base + "_crop" + (if (i > 1) "$i" else "") + if (ext.isNotEmpty()) ".$ext" else ""
        return generateSequence(1) { it + 1 }.map(::n).first { !File(dir, it).exists() }
    }
}
