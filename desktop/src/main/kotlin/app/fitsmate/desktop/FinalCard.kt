package app.fitsmate.desktop

import java.awt.Color
import java.awt.Font
import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/**
 * A Final picture with the photographer's signature and an info box: the info goes in a dark band
 * under the picture (so no stars are covered), the signature at its right. A signature alone is
 * written into the picture's bottom right corner.
 */
object FinalCard {
    private val fonts by lazy { GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.toSet() }
    private fun family(vararg wanted: String, fallback: String) = wanted.firstOrNull { it in fonts } ?: fallback
    private val textFamily by lazy { family("Segoe UI", "Helvetica Neue", "Arial", fallback = Font.SANS_SERIF) }
    private val scriptFamily by lazy { family("Segoe Script", "Brush Script MT", "Lucida Handwriting", "Monotype Corsiva", fallback = Font.SERIF) }

    fun render(src: BufferedImage, info: List<String>, signature: String?): BufferedImage {
        val w = src.width; val h = src.height
        val sig = signature?.trim()?.takeIf { it.isNotEmpty() }
        val lines = info.map { it.trim() }.filter { it.isNotEmpty() }
        val fs = (minOf(w, h * 3 / 2) / 60).coerceAtLeast(12)
        val pad = fs
        val titleSize = fs * 135 / 100
        val lineGap = fs * 145 / 100
        val band = if (lines.isEmpty()) 0 else pad * 2 + titleSize * 13 / 10 + (lines.size - 1) * lineGap
        val out = BufferedImage(w, h + band, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.drawImage(src, 0, 0, null)
        val sigFont = Font(scriptFamily, if (scriptFamily == Font.SERIF) Font.ITALIC else Font.PLAIN, if (lines.isEmpty()) fs * 2 else fs * 22 / 10)
        if (lines.isNotEmpty()) {
            g.color = Color(11, 13, 18); g.fillRect(0, h, w, band)
            g.color = Color(60, 66, 80); g.fillRect(0, h, w, maxOf(1, fs / 12))
            var y = h + pad + titleSize
            g.font = Font(textFamily, Font.BOLD, titleSize); g.color = Color(236, 238, 242)
            g.drawString(lines[0], pad, y)
            g.font = Font(textFamily, Font.PLAIN, fs); g.color = Color(168, 174, 186)
            for (l in lines.drop(1)) { y += lineGap; g.drawString(l, pad, y) }
            if (sig != null) {
                g.font = sigFont; g.color = Color(236, 238, 242)
                val m = g.fontMetrics
                g.drawString(sig, w - pad - m.stringWidth(sig), h + band / 2 + (m.ascent - m.descent) / 2)
            }
        } else if (sig != null) {
            g.font = sigFont
            val m = g.fontMetrics
            val x = w - fs * 2 - m.stringWidth(sig); val y = h - fs * 2
            g.color = Color(0, 0, 0, 150); g.drawString(sig, x + maxOf(1, fs / 10), y + maxOf(1, fs / 10))
            g.color = Color(255, 255, 255, 225); g.drawString(sig, x, y)
        }
        g.dispose()
        return out
    }

    /** Where the new picture goes: beside [source], `_signed`, `_info` or `_signed_info` added. */
    fun target(source: File, signed: Boolean, info: Boolean): File {
        val tag = listOfNotNull("signed".takeIf { signed && "signed" !in source.nameWithoutExtension.lowercase() }, "info".takeIf { info }).joinToString("_")
        return File(source.parentFile, source.nameWithoutExtension + (if (tag.isEmpty()) "_copy" else "_$tag") + ".jpg")
    }

    fun writeJpeg(img: BufferedImage, to: File, quality: Float = 0.95f) {
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        val part = File(to.parentFile, to.name + ".part")
        try {
            ImageIO.createImageOutputStream(part).use { out ->
                writer.output = out
                val p = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = quality }
                writer.write(null, IIOImage(img, null, null), p)
            }
        } finally { writer.dispose() }
        if (to.exists()) to.delete()
        if (!part.renameTo(to)) { part.delete(); throw java.io.IOException("Could not save ${to.name}") }
    }
}
