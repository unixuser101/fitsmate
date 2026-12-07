package app.fitsmate.core

import java.io.File
import java.nio.file.Files
import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Subs the user copied into folders of their own naming, as on a Windows PC. */
class UserFolderTest {
    /** A realistic OSC sub: RGGB Bayer, 16-bit with BZERO, sky gradient, hot pixels and Gaussian stars. */
    private fun bayerSub(w: Int, h: Int, seed: Int, sigma: Double = 1.6, sigmaY: Double = sigma): ByteArray {
        val rnd = Random(seed)
        val pos = Random(7)
        val stars = List(150) { Triple(20 + pos.nextInt(w - 40), 20 + pos.nextInt(h - 40), 0.3 + pos.nextDouble()) }
        val img = DoubleArray(w * h) { i ->
            val x = i % w; val y = i / w
            val gain = if ((x + y) % 2 == 1) 1.0 else 0.6 // greens brighter than red/blue
            gain * (1800 + 0.05 * x + rnd.nextDouble(-1.0, 1.0) * 25)
        }
        for ((sx, sy, b) in stars) for (dy in -14..14) for (dx in -14..14) {
            val x = sx + dx; val y = sy + dy
            if (x !in 0 until w || y !in 0 until h) continue
            val gain = if ((x + y) % 2 == 1) 1.0 else 0.6
            img[y * w + x] += gain * 9000 * b * exp(-(dx * dx) / (2 * sigma * sigma) - (dy * dy) / (2 * sigmaY * sigmaY))
        }
        repeat(300) { img[rnd.nextInt(w * h)] = 60000.0 } // hot pixels
        return fitsBytes(w, h, extraCards = listOf("BAYERPAT= 'RGGB'", "EXPTIME =                 15.0")) { _, x, y -> img[y * w + x].toInt().coerceIn(0, 65535) }
    }

    @Test
    fun ownFolderOfSubsIsALightSessionAndFlagsTheBadSub() {
        val root = Files.createTempDirectory("fitsmate").toFile()
        val lights = File(root, "Astro/M31 2026-12-01/lights").apply { mkdirs() }
        File(root, "Astro/M31 2026-12-01/darks").apply { mkdirs() }.let { File(it, "dark_001.fits").writeBytes(bayerSub(64, 48, 1)) }
        for (i in 0 until 10) {
            File(lights, "sub_%03d.fit".format(i)).writeBytes(if (i == 6) bayerSub(800, 600, i, sigma = 3.6, sigmaY = 1.6) else bayerSub(800, 600, i))
        }
        val sessions = SessionScanner(FileScopeClient(root)).scan("/")
        val s = sessions.single { it.path.endsWith("/lights") }
        assertEquals(SessionKind.ASTRO, s.kind)
        assertEquals(10, s.lightFrames.size)
        assertTrue(sessions.single { it.path.endsWith("/darks") }.kind != SessionKind.ASTRO)

        val client = FileScopeClient(root)
        val seq = s.lightFrames.sortedBy { it.name }.map { e -> e.path to client.read(e.path) { FrameAnalyzer().analyze(Fits.readLuminance(it)) } }
        seq.forEach { (_, m) -> assertTrue(m.stars > 50, "stars ${m.stars}") }
        val r = SequenceFlagger.flag(seq)
        assertEquals(setOf(s.lightFrames.sortedBy { it.name }[6].path), r.reasons.keys, r.reasons.toString())
        root.deleteRecursively()
    }

    @Test
    fun seestarAndDwarfNamedSubsInAPlainFolderGetTheirTarget() {
        val s = SessionScanner.refine(Session("/my subs", SessionKind.OTHER, FolderInfo(), listOf(
            RemoteEntry("/my subs/Light_M 45_10.0s_IRCUT_20241230-203015.fit", false, 1, 0),
            RemoteEntry("/my subs/Light_M 45_10.0s_IRCUT_20241230-203025.fit", false, 1, 0),
        )))
        assertEquals(SessionKind.ASTRO, s.kind)
        assertEquals("M 45", s.title)
        assertEquals(SessionKind.OTHER, SessionScanner.refine(Session("/Flats", SessionKind.OTHER, FolderInfo(), listOf(RemoteEntry("/Flats/a.fits", false, 1, 0)))).kind)
        assertEquals(SessionKind.ASTRO, SessionScanner.refine(Session("/California Nebula", SessionKind.OTHER, FolderInfo(), listOf(RemoteEntry("/California Nebula/a.fits", false, 1, 0)))).kind)
    }

    @Test
    fun fourKSubIsQuick() {
        val bytes = bayerSub(3840, 2160, 3)
        Fits.readLuminance(bytes.inputStream()).let { FrameAnalyzer().analyze(it) } // warm up
        val t0 = System.nanoTime()
        val m = FrameAnalyzer().analyze(Fits.readLuminance(bytes.inputStream()))
        val ms = (System.nanoTime() - t0) / 1e6
        println("4K sub: $ms ms, $m")
        assertTrue(m.stars > 50)
        assertEquals(2.3548 * 1.6, m.fwhm, 0.8)
    }
}

class TargetFromPathTest {
    @Test
    fun nightsOfOneTargetGetTheSameName() {
        assertEquals("M31", SessionScanner.targetFromPath("/M31/night1"))
        assertEquals("M31", SessionScanner.targetFromPath("/Astro/M31/Night 2/lights"))
        assertEquals("M31", SessionScanner.targetFromPath("/M31 2026-12-02"))
        assertEquals("M31", SessionScanner.targetFromPath("/M31/2026-12-01/subs"))
        assertEquals("California Nebula", SessionScanner.targetFromPath("/California Nebula"))
        assertEquals("lights", SessionScanner.targetFromPath("/lights"))
    }
}

class StrictnessTest {
    @Test
    fun stricterFlagsMoreAndGentlerFewer() {
        val rnd = kotlin.random.Random(3)
        // 30 subs with a spread of seeing, plus one wrecked frame.
        val seq = (0 until 30).map { i ->
            val fwhm = if (i == 17) 9.0 else 3.0 + rnd.nextDouble(-0.4, 0.4) + if (i % 7 == 0) 0.6 else 0.0
            "f$i" to FrameMetrics(stars = 200 + rnd.nextInt(-30, 30), fwhm = fwhm, roundness = 0.9 + rnd.nextDouble(-0.08, 0.05), background = 1000.0 + rnd.nextDouble(-5.0, 5.0), noise = 10.0, flux = 1000.0)
        }
        val n = SequenceFlagger.Strictness.entries.associateWith { SequenceFlagger.flag(seq, it.thresholds).reasons.keys }
        assertTrue("f17" in n[SequenceFlagger.Strictness.GENTLE]!!, n.toString())
        assertTrue(n[SequenceFlagger.Strictness.GENTLE]!!.size <= n[SequenceFlagger.Strictness.MEDIUM]!!.size)
        assertTrue(n[SequenceFlagger.Strictness.MEDIUM]!!.size < n[SequenceFlagger.Strictness.RUTHLESS]!!.size, n.toString())
        assertTrue(n[SequenceFlagger.Strictness.MEDIUM]!!.containsAll(n[SequenceFlagger.Strictness.GENTLE]!!))
    }
}

class FolderSchemeTest {
    @Test
    fun parsesTheScheme() {
        assertEquals(FolderScheme.Parts("M31", "S50", java.time.LocalDate.of(2026, 12, 2), "lights"), FolderScheme.parse("/M31/S50/2026-12-02/lights"))
        assertEquals(FolderScheme.Parts("M31", "DwarfMini", java.time.LocalDate.of(2026, 12, 3), "darks"), FolderScheme.parse("/Astro/M31/DwarfMini/2026-12-03/darks"))
        assertEquals(FolderScheme.Parts("M31", null, java.time.LocalDate.of(2026, 12, 3), "lights"), FolderScheme.parse("/M31/20261203"))
        assertEquals(null, FolderScheme.parse("/M31/night1"))
        val d = java.time.LocalDate.of(2026, 12, 2)
        for (name in listOf("2026-12-02", "2026_12_02", "2026.12.02", "20261202", "2026-12-2", "02-12-2026", "02.12.2026", "2.12.2026", "02_12_2026", "02122026"))
            assertEquals(d, FolderScheme.parseDate(name), name)
        // Day first unless that can't be a date: 12-25-2026 can only be month-day.
        assertEquals(java.time.LocalDate.of(2026, 12, 25), FolderScheme.parseDate("12-25-2026"))
        assertEquals(java.time.LocalDate.of(2026, 3, 4), FolderScheme.parseDate("04-03-2026"))
        assertEquals(null, FolderScheme.parseDate("M31"))
        assertEquals(FolderScheme.Parts("M31", "S50", d, "lights"), FolderScheme.parse("/M31/S50/02-12-2026/lights"))
        assertEquals("M31", SessionScanner.targetFromPath("/M31 02-12-2026"))
        // Subs straight in the date folder, without a lights folder.
        assertEquals(FolderScheme.Parts("M31", "S50", d, "lights"), FolderScheme.parse("/M31/S50/2026-12-02"))
        assertEquals("M31", SessionScanner.targetFromPath("/M31/S50/2026-12-02/lights"))
    }

    @Test
    fun nightsAndScopesOfATargetGroupAndDarksStayApart() {
        val root = Files.createTempDirectory("scheme").toFile()
        for (p in listOf("M31/S50/2026-12-02/lights", "M31/DwarfMini/2026-12-03/lights", "M31/DwarfMini/2026-12-03/darks", "M42/S50/2026-12-04/lights"))
            File(root, p).mkdirs().also { File(root, "$p/a.fits").writeBytes(fitsBytes(8, 8) { _, _, _ -> 1000 }); File(root, "$p/b.fits").writeBytes(fitsBytes(8, 8) { _, _, _ -> 1000 }) }
        val s = SessionScanner(FileScopeClient(root)).scan("/")
        val lights = s.filter { it.kind == SessionKind.ASTRO }
        assertEquals(listOf("M31", "M31", "M42"), lights.map { it.title }.sorted())
        assertEquals(java.time.LocalDate.of(2026, 12, 3), lights.first { it.path.contains("DwarfMini") }.info.takenAt?.toLocalDate())
        assertTrue(s.single { it.path.endsWith("darks") }.kind != SessionKind.ASTRO)
        root.deleteRecursively()
    }

    @Test
    fun copyFilesIntoTheScheme() {
        val files = listOf(
            RemoteEntry("/Astronomy/DWARF_RAW_TELE_M 31_EXP_15_GAIN_60_2026-12-03-01-10-00-000/M 31_15s60_Astro_20261203-011000000_17C.fits", false, 1, 0),
            RemoteEntry("/Astronomy/DWARF_RAW_TELE_M 31_EXP_15_GAIN_60_2026-12-03-01-10-00-000/stacked.fits", false, 1, 0),
        )
        val session = Session("/Astronomy/DWARF_RAW_TELE_M 31_EXP_15_GAIN_60_2026-12-03-01-10-00-000", SessionKind.ASTRO,
            DwarfNames.parse("DWARF_RAW_TELE_M 31_EXP_15_GAIN_60_2026-12-03-01-10-00-000"), files)
        val dark = RemoteEntry("/DWARF_DARK/dark_exp_15.000000_gain_60_bin_1_17C_stack_20.fits", false, 1, 0)
        val plan = CopyPlan.organised(listOf(session), "DwarfMini", darks = mapOf(session.path to listOf(dark)))
        val where = plan.items.associate { it.name to it.folders.joinToString("/") }
        // 01:10 on the 3rd belongs to the night of the 2nd.
        assertEquals("M 31/DwarfMini/2026-12-02/lights", where["M 31_15s60_Astro_20261203-011000000_17C.fits"])
        assertEquals("M 31/DwarfMini/2026-12-02", where["stacked.fits"])
        assertEquals("M 31/DwarfMini/2026-12-02/darks", where["dark_exp_15.000000_gain_60_bin_1_17C_stack_20.fits"])
    }
}

class ScopeIdentityTest {
    private fun s(path: String, vararg names: String) = Session(path, SessionKind.ASTRO, FolderInfo(), names.map { RemoteEntry("$path/$it", false, 10, 0) })

    @Test
    fun fromFolderHeaderOrNames() {
        assertEquals(ScopeIdentity.Scope(ScopeIdentity.Kind.SEESTAR, "S50"), ScopeIdentity.of(s("/M31/S50/2026-12-02/lights", "a.fits", "b.fits")))
        assertEquals(ScopeIdentity.Kind.DWARF, ScopeIdentity.of(s("/M31/DwarfMini/2026-12-03", "a.fits"))?.kind)
        assertEquals(ScopeIdentity.Kind.SEESTAR, ScopeIdentity.of(s("/M 45_sub", "Light_M 45_10.0s_IRCUT_20241230-203015.fit"))?.kind)
        assertEquals(ScopeIdentity.Kind.DWARF, ScopeIdentity.of(s("/DWARF_RAW_M45", "M45_10s80_Astro_20241230-203015123_9C.fits"))?.kind)
        assertEquals(ScopeIdentity.Kind.OTHER, ScopeIdentity.of(s("/M31/Redcat/2026-12-03", "a.fits"))?.kind)
        assertEquals(null, ScopeIdentity.of(s("/stuff", "a.fits")))
    }
}
