package app.fitsmate.core.stack

import app.fitsmate.core.Fits
import app.fitsmate.core.FrameAnalyzer
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** Cosmetic correction on real subs: how many pixels it fixes, and that it leaves stars alone. Runs only when FITSMATE_REAL_FLATS names a folder of lights. */
class RealCosmeticTest {
    @Test fun fixesRealHotPixelsAndLeavesStars() {
        val dir = System.getenv("FITSMATE_REAL_FLATS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val subs = dir.listFiles { f -> f.isFile && f.name.endsWith(".fits", true) && !f.name.startsWith("flat", true) }!!.sorted().take(6)
        var last: Set<Int>? = null
        for (f in subs) {
            val im = f.inputStream().use { Fits.readImage(it) }
            val before = im.planes[0].copyOf()
            val t = System.nanoTime()
            val fixed = Cosmetic.correct(im.planes[0], im.width, im.height, cfa = im.bayer != null)
            val ms = (System.nanoTime() - t) / 1e6
            // Stars at half size; any changed pixel within 3 raw pixels of a star centre counts as a star hit.
            val (hw, hh, planes) = Stacker.debayer(Fits.Image(im.width, im.height, listOf(before), im.saturation, im.header))
            val stars = FrameAnalyzer().findStars(planes[1], hw, hh, im.saturation, max = 300)
            val changed = before.indices.filter { before[it] != im.planes[0][it] }
            val hits = changed.count { i -> stars.any { s -> abs(i % im.width - (2 * s.x + 0.5)) < 3 && abs(i / im.width - (2 * s.y + 0.5)) < 3 } }
            println("${f.name}: ${im.width}x${im.height}, ${fixed.hot} hot, ${fixed.cold} cold fixed in %.0f ms; ${stars.size} stars, $hits changed pixels on stars".format(ms))
            val set = changed.toSet()
            last?.let { l -> println("  same pixels as the previous sub: ${set.count { it in l }} of ${set.size}") }
            last = set
            assertTrue(hits <= maxOf(2, stars.size / 50), "stars touched: $hits")
        }
    }
}
