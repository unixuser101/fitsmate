package app.fitsmate.core.sky

import java.io.IOException
import java.nio.file.Files
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GaiaDownloadTest {
    private val csv = """
        ra,dec,pmra,pmdec,phot_g_mean_mag,bp_rp
        202.5,47.2,100.0,-360.0,11.2,0.82
        202.6,47.25,,,9.8,
        202.4,47.1,0,0,14.1,1.9
    """.trimIndent()

    @Test fun readsGaiaRowsAndMovesThemToNow() {
        val s = GaiaDownload.parse(csv)
        assertEquals(listOf(9.8, 11.2, 14.1), s.map { it.mag })
        // 360 mas a year south for 10 years: 3.6 arcseconds.
        assertEquals(47.2 - 3.6 / 3600, s[1].dec, 1e-9)
        assertNull(s[0].bv)
        // The Sun's BP-RP (0.82) is its B-V of 0.65; red dwarfs are redder.
        assertEquals(0.65, s[1].bv!!, 0.08)
        assertTrue(s[2].bv!! > 1.3)
        assertTrue(GaiaDownload.bvFromBpRp(0.2) < GaiaDownload.bvFromBpRp(0.6))
    }

    @Test fun fallsBackToVizierAndKeepsTheField() {
        val asked = ArrayList<String>()
        val dir = Files.createTempDirectory("gaia").toFile()
        val g = GaiaDownload(dir) { url, form ->
            asked += url
            assertTrue("CIRCLE" in form["QUERY"]!!)
            if (url == GaiaDownload.ESA) throw IOException("down") else csv
        }
        assertEquals(3, g.cone(202.5, 47.2, 0.4)!!.size)
        assertEquals(listOf(GaiaDownload.ESA, GaiaDownload.VIZIER), asked)
        // Again: from the kept copy, with nothing asked.
        assertEquals(3, g.cone(202.5, 47.2, 0.4)!!.size)
        assertEquals(2, asked.size)
    }

    @Test fun offlineGivesNothing() {
        val g = GaiaDownload(Files.createTempDirectory("gaia").toFile()) { _, _ -> throw IOException("offline") }
        assertNull(g.cone(10.0, 41.0, 0.3))
    }

    /**
     * A small field (0.6″ per pixel, 0.17° across) in a sparse part of the sky: too few bundled
     * stars to solve on, but plenty of Gaia stars to G 16.
     */
    @Test fun deeperStarsSolveASmallField() {
        val w = 1000; val h = 700; val scale = 0.6
        val ra0 = 202.47; val dec0 = 47.25
        val t = Math.toRadians(40.0); val s = scale / 3600
        val truth = Wcs(ra0, dec0, (w - 1) / 2.0, (h - 1) / 2.0, -s * cos(t), s * sin(t), s * sin(t), s * cos(t))
        // "Gaia": the bundled stars, and fainter ones down to 16.
        val r = Random(4)
        val deep = StarCatalog.cone(ra0, dec0, 0.5) + List(1500) {
            StarCatalog.Star(ra0 + r.nextDouble(-0.7, 0.7), dec0 + r.nextDouble(-0.5, 0.5), r.nextDouble(12.6, 16.0), r.nextDouble(0.3, 1.4))
        }
        val bundled = StarCatalog.cone(ra0, dec0, 0.12).count { st -> truth.pixel(st.ra, st.dec)?.let { (x, y) -> x in 0.0..w.toDouble() && y in 0.0..h.toDouble() } == true }
        val img = FloatArray(w * h) { 500f + r.nextDouble(-6.0, 6.0).toFloat() }
        for (st in deep) {
            val (x, y) = truth.pixel(st.ra, st.dec) ?: continue
            if (x < -10 || y < -10 || x > w + 10 || y > h + 10) continue
            val flux = 400000 * 10.0.pow(-0.4 * (st.mag - 9)); val sg = 2.2
            for (yy in (y - 9).toInt()..(y + 9).toInt()) for (xx in (x - 9).toInt()..(x + 9).toInt()) {
                if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue
                img[yy * w + xx] += (flux / (2 * Math.PI * sg * sg) * exp(-((xx - x) * (xx - x) + (yy - y) * (yy - y)) / (2 * sg * sg))).toFloat()
            }
        }
        val plain = PlateSolver.solve(img, w, h, ra0 + 0.02, dec0 - 0.02, scale)
        println("bundled stars in the field: $bundled; solved on them: ${plain != null}")
        val g = GaiaDownload(Files.createTempDirectory("gaia").toFile()) { _, _ ->
            "ra,dec,pmra,pmdec,phot_g_mean_mag,bp_rp\n" + deep.joinToString("\n") { "${it.ra},${it.dec},0,0,${it.mag},0.8" }
        }
        val cat = g.cone(ra0, dec0, 0.3)!!
        val inFrame = cat.count { st -> truth.pixel(st.ra, st.dec)?.let { (x, y) -> x in 0.0..w.toDouble() && y in 0.0..h.toDouble() } == true }
        val found = app.fitsmate.core.FrameAnalyzer().findStars(img, w, h, 1e12, max = 80)
        println("Gaia stars in the frame: $inFrame, found in the image: ${found.size}")
        val sol = PlateSolver.solve(img, w, h, ra0 + 0.02, dec0 - 0.02, scale, { ra, dec, r -> cat.filter { separation(ra, dec, it.ra, it.dec) <= r } }) { println(it) }
        println("with Gaia: " + sol?.describe())
        assertNull(plain, "the bundled catalogue should be too thin here")
        assertNotNull(sol)
        assertTrue(separation(sol.centre.first, sol.centre.second, ra0, dec0) * 3600 < 1.5)
    }
}
