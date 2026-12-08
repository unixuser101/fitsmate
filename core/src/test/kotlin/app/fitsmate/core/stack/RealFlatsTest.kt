package app.fitsmate.core.stack

import app.fitsmate.core.DarkMatcher
import app.fitsmate.core.FileScopeClient
import app.fitsmate.core.FlatMatcher
import app.fitsmate.core.SessionKind
import app.fitsmate.core.SessionScanner
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Stacks a real DWARF night with and without its flats. Runs only when FITSMATE_REAL_FLATS names
 * a folder of DWARF lights with their `flat_…` files, `Bias` and `Darks` folders.
 */
class RealFlatsTest {
    @Test fun realDwarfNightWithFlats() {
        val dir = System.getenv("FITSMATE_REAL_FLATS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val client = FileScopeClient(dir)
        val all = SessionScanner(client).scan("/")
        val lights = all.first { it.kind == SessionKind.ASTRO && it.lightFrames.isNotEmpty() }
        val files = all.flatMap { it.files }
        val fm = FlatMatcher.match(lights, files)
        assertNotNull(fm, "flats beside the lights")
        println("Flats: ${fm.describe()}")
        val dark = DarkMatcher.target(lights, null)?.let { DarkMatcher.match(it, DarkMatcher.darkFiles(all)) }?.dark
        println("Dark: ${dark?.name}")
        fun inp(e: app.fitsmate.core.RemoteEntry) = Stacker.Input(e.name, local = true) { b -> client.read(e.path) { b(it) } }
        val di = dark?.let(::inp); val fi = fm.flats.map(::inp); val bi = fm.bias?.let(::inp)
        fun stack(withFlats: Boolean): Stacker.Result {
            val log = ArrayList<String>()
            val r = Stacker(Files.createTempDirectory("real").toFile()).stack(
                lights.lightFrames.sortedBy { it.name }.map { e -> Stacker.Input(e.name, di, local = true, flats = if (withFlats) fi else emptyList(), bias = if (withFlats) bi else null) { b -> client.read(e.path) { b(it) } } },
                log = { log += it })
            log.filter { "flat" in it.lowercase() || "Master" in it }.take(3).forEach(::println)
            return r
        }
        // Sky level in the four corners against the centre, per colour, on the median of each box.
        fun profile(r: Stacker.Result): String = r.channels.mapIndexed { c, g ->
            fun med(x0: Int, y0: Int): Double {
                val s = 40
                return (y0 until y0 + s).flatMap { y -> (x0 until x0 + s).map { x -> g[y * r.width + x] } }.filter { it.isFinite() }.sorted().let { it[it.size / 2].toDouble() }
            }
            val centre = med(r.width / 2 - 20, r.height / 2 - 20)
            val corners = listOf(med(10, 10), med(r.width - 50, 10), med(10, r.height - 50), med(r.width - 50, r.height - 50))
            "RGB"[c] + ": corners/centre " + corners.joinToString(" ") { "%.3f".format(it / centre) }
        }.joinToString("; ")
        val plain = stack(false); val flat = stack(true)
        println("Without flats: " + profile(plain))
        println("With flats:    " + profile(flat))
        val out = System.getenv("FITSMATE_REAL_OUT")?.let(::File)
        if (out != null) {
            out.mkdirs()
            File(out, "noflat.fits").outputStream().use { plain.writeFits(it) }
            File(out, "flat.fits").outputStream().use { flat.writeFits(it) }
        }
        assertTrue(flat.stacked >= 2)
    }
}
