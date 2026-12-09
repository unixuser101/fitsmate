package app.fitsmate.core.stack

import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test

/** Real subs stacked as they come and with gradient removal and colour calibration, saved side by side. Runs only when FITSMATE_REAL_FLATS names a folder of lights and FITSMATE_REAL_OUT a folder for the picture. */
class RealGradientTest {
    @Test fun compare() {
        val dir = System.getenv("FITSMATE_REAL_FLATS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val out = System.getenv("FITSMATE_REAL_OUT")?.let(::File) ?: return
        val subs = dir.listFiles { f -> f.isFile && f.name.endsWith(".fits", true) }!!.sorted()
        val inputs = subs.map { f -> Stacker.Input(f.name, local = true) { it(f.inputStream()) } }
        val results = listOf(false, true).map { on ->
            Stacker(Files.createTempDirectory("rg").toFile()).stack(inputs, Stacker.Options(resolution = Resolution.FULL, removeGradient = on, colourCalibrate = on), log = { if ("radient" in it || "olour" in it || "Plate" in it || "istortion" in it) println(it) })
        }
        val w = results[0].width; val h = results[0].height
        val img = BufferedImage(2 * w + 10, h, BufferedImage.TYPE_INT_RGB)
        for ((k, r) in results.withIndex()) {
            val px = r.preview()
            for (y in 0 until minOf(h, r.height)) for (x in 0 until minOf(w, r.width)) img.setRGB(k * (w + 10) + x, y, px[y * r.width + x])
        }
        out.mkdirs()
        ImageIO.write(img, "png", File(out, "gradient-compare.png"))
    }
}
