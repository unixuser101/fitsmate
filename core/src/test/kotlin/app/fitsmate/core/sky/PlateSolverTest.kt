package app.fitsmate.core.sky

import app.fitsmate.core.ArchiveCheck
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

class PlateSolverTest {
    /** A synthetic Seestar-like frame of the real sky (catalogue stars), seen through [wcs]. */
    private fun render(wcs: Wcs, w: Int, h: Int, seed: Int = 1, faint: Int = 40, faintFlux: ClosedFloatingPointRange<Double> = 2000.0..15000.0): FloatArray {
        val r = Random(seed)
        val img = FloatArray(w * h) { 500f + r.nextDouble(-8.0, 8.0).toFloat() }
        val (ra, dec) = wcs.sky(w / 2.0, h / 2.0)
        fun blob(x: Double, y: Double, flux: Double) {
            val s = 1.3
            for (yy in (y - 6).toInt()..(y + 6).toInt()) for (xx in (x - 6).toInt()..(x + 6).toInt()) {
                if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue
                img[yy * w + xx] += (flux / (2 * Math.PI * s * s) * exp(-((xx - x) * (xx - x) + (yy - y) * (yy - y)) / (2 * s * s))).toFloat()
            }
        }
        for (st in StarCatalog.cone(ra, dec, 2.0)) {
            val (x, y) = wcs.pixel(st.ra, st.dec) ?: continue
            blob(x, y, 40000 * 10.0.pow(-0.4 * (st.mag - 9)))
        }
        // Fainter stars the catalogue doesn't have, and a hot pixel or two.
        repeat(faint) { blob(r.nextDouble(0.0, w.toDouble()), r.nextDouble(0.0, h.toDouble()), r.nextDouble(faintFlux.start, faintFlux.endInclusive)) }
        return img
    }

    private fun wcsAt(ra: Double, dec: Double, w: Int, h: Int, scale: Double, rotDeg: Double, mirror: Boolean): Wcs {
        val s = scale / 3600; val t = Math.toRadians(rotDeg); val m = if (mirror) -1 else 1
        return Wcs(ra, dec, (w - 1) / 2.0, (h - 1) / 2.0, -s * cos(t) * m, s * sin(t), s * sin(t) * m, s * cos(t))
    }

    @Test fun solvesASeestarFieldNearAndromeda() {
        val w = 1080; val h = 1920
        for ((rot, mirror) in listOf(30.0 to false, 200.0 to true)) {
            val truth = wcsAt(10.9, 41.0, w, h, 2.39, rot, mirror)
            val img = render(truth, w, h)
            // The pointing in the header is off by a quarter of a degree.
            val inField = StarCatalog.cone(10.9, 41.0, 1.0).count { st -> truth.pixel(st.ra, st.dec)?.let { (x, y) -> x in 0.0..w.toDouble() && y in 0.0..h.toDouble() } == true }
            val found = app.fitsmate.core.FrameAnalyzer().findStars(img, w, h, 1e12, max = 80)
            println("catalogue stars in the frame: $inField, stars found: ${found.size}")
            val s = PlateSolver.solve(img, w, h, 11.15, 40.85, 2.4) { println(it) }
            assertNotNull(s, "rotation $rot mirror $mirror")
            val (ra, dec) = s.centre
            val err = separation(ra, dec, 10.9, 41.0) * 3600
            println("rot $rot mirror $mirror: ${s.describe()} centre off by %.1f″".format(err))
            assertTrue(err < 3, "centre off by $err″")
            assertEquals(2.39, s.wcs.scaleArcsec, 0.01)
            assertEquals(truth.mirrored, s.wcs.mirrored)
            assertTrue(s.objects.any { it.name == "M 31" }, s.objects.toString())
        }
    }

    /**
     * Galaxy fields far from the Milky Way, a Seestar's favourite targets, hold only 2 or 3 stars
     * to magnitude 10. Tycho-2 to 12.5 gives the triangles enough to go on, among the hundreds of
     * fainter stars a stack shows.
     */
    @Test fun solvesSparseGalaxyFields() {
        val w = 1080; val h = 1920
        for ((name, at) in listOf("M 51" to (202.47 to 47.2), "M 101" to (210.80 to 54.35), "M 64" to (194.18 to 21.68))) {
            val (ra0, dec0) = at
            val truth = wcsAt(ra0, dec0, w, h, 2.39, 65.0, false)
            val bright = StarCatalog.cone(ra0, dec0, 1.2).count { st -> st.mag <= 10 && truth.pixel(st.ra, st.dec)?.let { (x, y) -> x in 0.0..w.toDouble() && y in 0.0..h.toDouble() } == true }
            val all = StarCatalog.cone(ra0, dec0, 1.2).count { st -> truth.pixel(st.ra, st.dec)?.let { (x, y) -> x in 0.0..w.toDouble() && y in 0.0..h.toDouble() } == true }
            // Plenty of stars fainter than the catalogue (magnitude 12.3 to 14.5), as a stack of a few minutes shows.
            val img = render(truth, w, h, 5, faint = 300, faintFlux = 200.0..2000.0)
            val s = PlateSolver.solve(img, w, h, ra0 + 0.1, dec0 - 0.1, 2.4) { println(it) }
            println("$name: $bright catalogue stars to G 10 and $all in all in the frame; " + s?.describe())
            assertNotNull(s, name)
            assertTrue(separation(s.centre.first, s.centre.second, ra0, dec0) * 3600 < 3, name)
            assertTrue(s.objects.any { it.name == name }, s.objects.toString())
        }
    }

    @Test fun findsTheScaleWhenTheHeaderHasNone() {
        val w = 1920; val h = 1080
        val truth = wcsAt(10.68, 41.27, w, h, 3.99, 77.0, true)
        val img = render(truth, w, h, 2)
        println("with the scale: " + PlateSolver.solve(img, w, h, 10.68, 41.27, 3.99)?.describe())
        val s = PlateSolver.solve(img, w, h, 10.68, 41.27, null)
        println("searching: " + s?.describe())
        assertNotNull(s)
        assertEquals(3.99, s.wcs.scaleArcsec, 0.02)
    }

    @Test fun emptySkyIsNotSolved() {
        val w = 600; val h = 400
        val r = Random(3)
        assertNull(PlateSolver.solve(FloatArray(w * h) { 500f + r.nextFloat() }, w, h, 10.68, 41.27, 2.39))
    }

    @Test fun wcsRoundTrips() {
        val wcs = wcsAt(315.4, 68.17, 1080, 1920, 2.39, 12.0, false)
        val (ra, dec) = wcs.sky(100.0, 1700.0)
        val (x, y) = wcs.pixel(ra, dec)!!
        assertEquals(100.0, x, 1e-6); assertEquals(1700.0, y, 1e-6)
        assertEquals(12.0, wcs.rotationDegrees, 1e-6)
        val shifted = wcs.shifted(50, 60)
        assertEquals(wcs.sky(100.0, 100.0), shifted.sky(50.0, 40.0))
    }

    @Test fun deepSkyNames() {
        assertEquals("NGC 7023", DeepSky.canonical("C 4"))
        assertEquals("NGC 7023", DeepSky.canonical("Caldwell 4"))
        assertEquals("M 31", DeepSky.canonical("NGC224"))
        assertEquals("M 31", DeepSky.canonical("m31"))
        assertEquals("M 45", DeepSky.canonical("Pleiades"))
        assertEquals("NGC 7380", DeepSky.canonical("NGC 7380"))
        assertNull(DeepSky.canonical("3I"))
        assertEquals("M 42 (Great Orion Nebula)", DeepSky.find("M 42")!!.describe())
        // IC 1396 is where the survey found the "Unknown" mosaic.
        assertEquals("IC 1396", DeepSky.nearest(324.7, 57.5, 1.0)?.name)
    }

    @Test fun archiveCheckCatchesSubsPointedElsewhere() {
        val e = listOf(
            // NGC 7380's folder, but pointed 10° away (as with the 3I subs).
            ArchiveCheck.Entry("NGC 7380/S50/2025-11-02/lights/Light_NGC 7380_10.0s_IRCUT_20251102-203015.fit", 10, headerRa = 350.0, headerDec = 50.0),
            // Pointed right at it: fine.
            ArchiveCheck.Entry("NGC 7380/S50/2025-11-02/lights/Light_NGC 7380_10.0s_IRCUT_20251102-203025.fit", 10, headerRa = 341.84, headerDec = 58.13),
            // An Unknown target that is really IC 1396.
            ArchiveCheck.Entry("Unknown/S50/2025-10-01/lights/Light_Unknown_10.0s_IRCUT_20251001-203015.fit", 10, headerRa = 324.6, headerDec = 57.5),
            // C 4 subs in the NGC 7023 folder are the same object.
            ArchiveCheck.Entry("NGC 7023/S50/2025-10-13/lights/Light_C 4_10.0s_IRCUT_20251013-203015.fit", 10, headerRa = 315.4, headerDec = 68.17),
        )
        val issues = ArchiveCheck.check(e)
        println(issues.joinToString("\n") { it.entry.path + ": " + it.problems + " -> " + it.suggested })
        assertEquals(2, issues.size)
        assertTrue(issues.any { "NGC 7380" in it.entry.path && "points at" in it.problems.single() })
        assertEquals("IC 1396/S50/2025-10-01/lights/Light_Unknown_10.0s_IRCUT_20251001-203015.fit", issues.single { "Unknown" in it.entry.path }.suggested)
    }

    /** No pointing at all: the star patterns alone find the field (Guess from FITS on an "Unknown" folder). */
    @Test fun solvesBlindWithNoPointing() {
        val w = 1080; val h = 1920
        for ((name, at, rot) in listOf(Triple("M 31", 10.9 to 41.0, 30.0), Triple("M 13", 250.42 to 36.46, 65.0), Triple("IC 2118", 76.4 to -7.2, 179.0))) {
            val (ra0, dec0) = at
            for (mirror in listOf(false, true)) {
                val truth = wcsAt(ra0, dec0, w, h, 2.39, rot, mirror)
                val img = render(truth, w, h, 3, faint = 150, faintFlux = 300.0..3000.0)
                val t0 = System.currentTimeMillis()
                val s = BlindSolver.solve(img, w, h, null) { println(it) }
                println("$name mirror $mirror: ${s?.describe()} in ${System.currentTimeMillis() - t0} ms")
                assertNotNull(s, "$name mirror $mirror")
                assertTrue(separation(s.centre.first, s.centre.second, ra0, dec0) * 3600 < 5, name)
            }
        }
    }
}
