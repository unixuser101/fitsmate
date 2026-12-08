package app.fitsmate.core.stack

import app.fitsmate.core.FileScopeClient
import app.fitsmate.core.FrameAnalyzer
import app.fitsmate.core.SessionKind
import app.fitsmate.core.SessionScanner
import java.io.File
import java.nio.file.Files
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.test.Test

/** Stacks real subs at each resolution and prints star sizes. Runs only when FITSMATE_REAL_FLATS names a folder of lights. */
class RealResolutionTest {
    @Test fun realSubsAtEachResolution() {
        val dir = System.getenv("FITSMATE_REAL_FLATS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val client = FileScopeClient(dir)
        val lights = SessionScanner(client).scan("/").first { it.kind == SessionKind.ASTRO && it.lightFrames.isNotEmpty() }
        val inputs = lights.lightFrames.sortedBy { it.name }.map { e -> Stacker.Input(e.name, local = true) { b -> client.read(e.path) { b(it) } } }
        for (res in listOf(Resolution.HALF, Resolution.FULL, Resolution.DRIZZLE)) {
            val t0 = System.currentTimeMillis()
            val r = Stacker(Files.createTempDirectory("realres").toFile()).stack(inputs, Stacker.Options(method = RejectMethod.WINSORIZED, resolution = res))
            val secs = (System.currentTimeMillis() - t0) / 1000.0
            val g = r.channels[1]
            val clean = FloatArray(g.size) { if (g[it].isFinite()) g[it] else 0f }
            val stars = FrameAnalyzer().findStars(clean, r.width, r.height, 1e9, max = 60)
            val k = r.scale / 2 // output pixels per sensor pixel
            val rad = (5 * k).roundToInt().coerceAtLeast(3)
            val fwhm = stars.mapNotNull { s ->
                val cx = s.x.roundToInt(); val cy = s.y.roundToInt()
                if (cx - rad - 3 < 0 || cy - rad - 3 < 0 || cx + rad + 3 >= r.width || cy + rad + 3 >= r.height) return@mapNotNull null
                val ring = ArrayList<Float>()
                for (y in cy - rad - 3..cy + rad + 3) for (x in cx - rad - 3..cx + rad + 3) { val dx = x - cx; val dy = y - cy; if (dx * dx + dy * dy > rad * rad) ring += clean[y * r.width + x] }
                ring.sort(); val back = ring[ring.size / 2]
                var sum = 0.0; var sx = 0.0; var sy = 0.0
                for (y in cy - rad..cy + rad) for (x in cx - rad..cx + rad) { val v = clean[y * r.width + x] - back; if (v > 0) { sum += v; sx += v * x; sy += v * y } }
                val mx = sx / sum; val my = sy / sum; var m2 = 0.0
                for (y in cy - rad..cy + rad) for (x in cx - rad..cx + rad) { val v = clean[y * r.width + x] - back; if (v > 0) m2 += v * ((x - mx) * (x - mx) + (y - my) * (y - my)) }
                2.355 * sqrt(m2 / sum / 2) / k
            }.sorted()
            println("${res.label}: ${r.width}x${r.height}, ${r.stacked} subs in %.1f s, median star FWHM %.2f sensor pixels (%d stars)".format(secs, fwhm[fwhm.size / 2], fwhm.size))
            System.getenv("FITSMATE_REAL_OUT")?.let { File(it).mkdirs(); File(it, "${res.name.lowercase()}.fits").outputStream().use { o -> r.writeFits(o) } }
        }
    }
}
