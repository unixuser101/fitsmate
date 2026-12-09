package app.fitsmate.core.sky

import app.fitsmate.core.Fits
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull

/** Solves real stacks. Runs only when FITSMATE_REAL_STACKS names a folder of FitsMate stacks (FITS). */
class RealSolveTest {
    @Test fun solvesRealStacks() {
        val dir = System.getenv("FITSMATE_REAL_STACKS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        for (f in dir.listFiles { x -> x.name.endsWith(".fits") }!!.sortedBy { it.name }) {
            val im = f.inputStream().buffered().use { Fits.readImage(it) }
            val (ra, dec) = PlateSolver.hint(im.header)!!
            val t0 = System.currentTimeMillis()
            // Stacks don't record their resolution: let the solver try the scales.
            val s = PlateSolver.solve(im.planes[if (im.planes.size == 3) 1 else 0], im.width, im.height, ra, dec, null) { println(it) }
            println("${f.name}: " + (s?.describe() ?: "not solved") + " (${System.currentTimeMillis() - t0} ms)")
            assertNotNull(s, f.name)
        }
    }
}
