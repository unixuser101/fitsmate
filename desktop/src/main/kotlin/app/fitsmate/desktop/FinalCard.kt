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

    /**
     * A signature picture as white ink on transparent, cropped to the ink, for dark astro pictures.
     * A PNG with a transparent background keeps its shape; one on white paper (a photo or scan) uses
     * the dark strokes as the ink.
     */
    fun trim(img: BufferedImage): BufferedImage {
        val w = img.width; val h = img.height
        val px = IntArray(w * h).also { img.getRGB(0, 0, w, h, it, 0, w) }
        val clear = px.count { (it ushr 24) < 128 }
        val transparent = img.colorModel.hasAlpha() && clear > px.size / 20
        val alpha = IntArray(px.size) { i ->
            val p = px[i]; val a = p ushr 24
            if (transparent) a else {
                val lum = (0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)).toInt()
                // Paper is not pure white: anything lighter than 85% of the paper is no ink.
                ((215 - lum).coerceIn(0, 215) * 255 / 215) * a / 255
            }
        }
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if (alpha[y * w + x] > 24) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
        if (x1 < 0) { x0 = 0; y0 = 0; x1 = w - 1; y1 = h - 1 }
        val out = BufferedImage(x1 - x0 + 1, y1 - y0 + 1, BufferedImage.TYPE_INT_ARGB)
        for (y in y0..y1) for (x in x0..x1) out.setRGB(x - x0, y - y0, (alpha[y * w + x] shl 24) or 0xFFFFFF)
        return out
    }

    /** Draws [ink] scaled into [maxW]×[maxH], its right edge at [right]; returns its left edge. */
    private fun drawInk(g: java.awt.Graphics2D, ink: BufferedImage, right: Int, centreY: Int, maxW: Int, maxH: Int, shadow: Boolean): Int {
        val k = minOf(maxW.toDouble() / ink.width, maxH.toDouble() / ink.height)
        val w = maxOf(1, (ink.width * k).toInt()); val h = maxOf(1, (ink.height * k).toInt())
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        if (shadow) {
            val off = maxOf(1, h / 40)
            val dark = BufferedImage(ink.width, ink.height, BufferedImage.TYPE_INT_ARGB)
            for (y in 0 until ink.height) for (x in 0 until ink.width) dark.setRGB(x, y, ((ink.getRGB(x, y) ushr 24) * 150 / 255) shl 24)
            g.drawImage(dark, right - w + off, centreY - h / 2 + off, w, h, null)
        }
        g.drawImage(ink, right - w, centreY - h / 2, w, h, null)
        return right - w
    }

    /** A logo as it is (its colours kept), cropped to what isn't see-through. */
    fun trimLogo(img: BufferedImage): BufferedImage {
        val w = img.width; val h = img.height
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if ((img.getRGB(x, y) ushr 24) > 16) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
        if (x1 < 0) return img
        val out = BufferedImage(x1 - x0 + 1, y1 - y0 + 1, BufferedImage.TYPE_INT_ARGB)
        out.createGraphics().apply { drawImage(img, -x0, -y0, null); dispose() }
        return out
    }

    fun render(src: BufferedImage, info: List<String>, signature: String?, signatureImage: BufferedImage? = null, logo: BufferedImage? = null): BufferedImage {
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
            // Right of the band: the signature, the logo to its left.
            var right = w - pad
            val mid = h + band / 2
            if (signatureImage != null) right = drawInk(g, signatureImage, right, mid, w / 4, band - pad, shadow = false) - pad
            else if (sig != null) {
                g.font = sigFont; g.color = Color(236, 238, 242)
                val m = g.fontMetrics
                g.drawString(sig, right - m.stringWidth(sig), mid + (m.ascent - m.descent) / 2)
                right -= m.stringWidth(sig) + pad
            }
            if (logo != null) drawInk(g, logo, right, mid, w / 6, band - pad, shadow = false)
        } else {
            // On the picture: the signature bottom right, the logo bottom left.
            if (signatureImage != null) drawInk(g, signatureImage, w - fs * 2, h - fs * 4, w / 5, fs * 4, shadow = true)
            else if (sig != null) {
                g.font = sigFont
                val m = g.fontMetrics
                val x = w - fs * 2 - m.stringWidth(sig); val y = h - fs * 2
                g.color = Color(0, 0, 0, 150); g.drawString(sig, x + maxOf(1, fs / 10), y + maxOf(1, fs / 10))
                g.color = Color(255, 255, 255, 225); g.drawString(sig, x, y)
            }
            if (logo != null) {
                val k = minOf((w / 6).toDouble() / logo.width, (fs * 5).toDouble() / logo.height)
                val lw = maxOf(1, (logo.width * k).toInt())
                drawInk(g, logo, fs * 2 + lw, h - fs * 2 - (logo.height * k).toInt() / 2, w / 6, fs * 5, shadow = false)
            }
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
