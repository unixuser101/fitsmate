package app.fitsmate.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArchivePlanTest {
    private fun f(path: String, size: Long = 4_000_000) = RemoteEntry(path, false, size, null)
    private fun set(path: String, vararg names: String) = SessionScanner.refine(
        Session(path, SessionKind.OTHER, FolderInfo(), names.map { f("$path/$it") }))
    private fun cal(path: String, vararg names: String) = Session(path, SessionKind.OTHER, FolderInfo(), names.map { f("$path/$it") })
    private val scope: (Session) -> String = { s -> if (s.lightFrames.any { it.name.startsWith("Light_") }) "S50" else "DwarfMini" }

    private val old = listOf(
        set("/Seestar S50/Raw Data/NGC 7032_sub",
            "Light_NGC 7032_10.0s_IRCUT_20261013-213000.fit",
            "Light_NGC 7032_10.0s_IRCUT_20261014-013000.fit"),
        set("/Seestar S50/Raw Data/M 31_mosaic_sub/Lights",
            "Light_M 31_mosaic_20.0s_IRCUT_20251021-220000.fit",
            "Light_M 31_mosaic_20.0s_IRCUT_20251021-220020.fit"),
        set("/M31/S50-2025-10-21",
            "Light_M 31_mosaic_20.0s_IRCUT_20251021-220000.fit",
            "Light_M 31_mosaic_20.0s_IRCUT_20251021-220020.fit"),
        set("/M31/DwarfMini-2026-11-30",
            "M 31_15s60_Astro_20261130-192001033_11C.fits",
            "M 31_15s60_Astro_20261201-010001033_20C.fits",
            "failed_M 31_15s60_Astro_20261130-192016033_11C.fits",
            "stacked-16_M 31_15s60_Astro_20261130-191932230.fits",
            "flat_gain_2_bin_1_ir_1.fits"),
        cal("/M31/DwarfMini-2026-11-30/Darks", "dark_exp_15.000000_gain_60_bin_1_11C_stack_1.fits"),
        cal("/M31/DwarfMini-2026-11-30/Bias", "bias_gain_2_bin_1.fits"),
        set("/Seestar S50/Stacked/M 45", "Stacked_147_M 45_10.0s_IRCUT_20241125-230000.fit", "DSO_Stacked_81_M 45.fit"),
    )

    @Test
    fun mosaicNamedFirstGoesUnderItsObject() {
        val plan = ArchivePlan.plan(listOf(
            set("/Mosaic_M31/DwarfMini-2026-12-01", "Mosaic_M31_15s60_Astro_20261201-200000000_10C.fits"),
            set("/M31/DwarfMini-2026-11-30", "M 31_15s60_Astro_20261130-192001033_11C.fits"),
        ), scopeOf = scope)
        val paths = plan.items.map { it.relativePath }.toSet()
        assertTrue("M 31/DwarfMini mosaic/2026-12-01/lights/Mosaic_M31_15s60_Astro_20261201-200000000_10C.fits" in paths, paths.toString())
        assertTrue("M 31/DwarfMini/2026-11-30/lights/M 31_15s60_Astro_20261130-192001033_11C.fits" in paths)
    }

    @Test
    fun buildsTargetScopeNightLayout() {
        val plan = ArchivePlan.plan(old, ArchivePlan.parseAliases("# typos\nNGC 7032 = NGC 7023\n"), scopeOf = scope)
        val paths = plan.items.map { it.relativePath }.toSet()
        assertTrue("NGC 7023/S50/2026-10-13/lights/Light_NGC 7032_10.0s_IRCUT_20261013-213000.fit" in paths)
        // After midnight still belongs to the evening before.
        assertTrue("NGC 7023/S50/2026-10-13/lights/Light_NGC 7032_10.0s_IRCUT_20261014-013000.fit" in paths)
        assertTrue("M 31/S50 mosaic/2025-10-21/lights/Light_M 31_mosaic_20.0s_IRCUT_20251021-220000.fit" in paths)
        assertTrue("M 31/DwarfMini/2026-11-30/lights/M 31_15s60_Astro_20261201-010001033_20C.fits" in paths)
        assertTrue("M 31/DwarfMini/2026-11-30/darks/dark_exp_15.000000_gain_60_bin_1_11C_stack_1.fits" in paths)
        assertTrue("M 31/DwarfMini/2026-11-30/flats/flat_gain_2_bin_1_ir_1.fits" in paths)
        assertTrue("M 31/DwarfMini/2026-11-30/bias/bias_gain_2_bin_1.fits" in paths)
        assertEquals(2, plan.duplicates)
        assertEquals(4, plan.skippedStacks) // failed_, stacked-16, Stacked_, DSO_Stacked
        assertEquals(mapOf("NGC 7032" to "NGC 7023"), plan.renamedTargets)
        assertEquals(9, plan.items.size)
        assertEquals(2, plan.targets)
    }

    @Test
    fun theNewLayoutReadsBackAsOneTreePerObject() {
        val plan = ArchivePlan.plan(old, emptyMap(), scopeOf = scope)
        // Rebuild sessions as the scanner would see the new archive.
        val sessions = plan.items.groupBy { it.folders }.map { (folders, items) ->
            val dir = "/" + folders.joinToString("/")
            set(dir, *items.map { it.source.name }.toTypedArray())
        }
        val key: (Session) -> String = { it.title.uppercase().replace(Regex("[^A-Z0-9]"), "") }
        val tree = LibraryTree.build(sessions, key) { ScopeIdentity.of(it) }
        assertEquals(listOf("M 31", "NGC 7032"), tree.map { it.name })
        val m31 = tree.first()
        assertEquals(listOf("DwarfMini", "S50 mosaic"), m31.scopes.map { it.name }.sorted())
        val dwarf = m31.scopes.first { it.name == "DwarfMini" }
        assertEquals(LocalDate.of(2026, 11, 30), dwarf.nights.single().night)
        assertEquals(2, dwarf.nights.single().subs)
        assertEquals(30.0, dwarf.nights.single().seconds)
        assertEquals(4, m31.subs)
    }

    @Test
    fun oneFolderPerObjectWhateverTheSpelling() {
        val plan = ArchivePlan.plan(listOf(
            set("/M45/DwarfMini-2026-12-01", "M45_15s60_Astro_20261201-043710742_17C.fits", "M45_15s60_Astro_20261201-043726101_16C.fits"),
            set("/Seestar S50/Raw Data/M 45_sub", "Light_M 45_10.0s_IRCUT_20251118-220000.fit"),
        ), emptyMap(), scopeOf = scope)
        assertEquals(setOf("M 45"), plan.items.map { it.target }.toSet())
    }

    @Test
    fun newSubsJoinTheArchivesExistingFolders() {
        val fromScope = Session("/Astronomy/DWARF_RAW_TELE_M45_EXP_15_GAIN_60_2026-12-08-20-00-00-000", SessionKind.ASTRO,
            DwarfNames.parse("DWARF_RAW_TELE_M45_EXP_15_GAIN_60_2026-12-08-20-00-00-000"),
            listOf(f("/Astronomy/DWARF_RAW_TELE_M45_EXP_15_GAIN_60_2026-12-08-20-00-00-000/M45_15s60_Astro_20261208-200101000_9C.fits"),
                f("/Astronomy/DWARF_RAW_TELE_M45_EXP_15_GAIN_60_2026-12-08-20-00-00-000/stacked.fits")))
        val dark = f("/Astronomy/DWARF_DARK/cam_0/dark_exp_15.000000_gain_60_bin_1_9C_stack_20.fits")
        val plan = ArchivePlan.plan(listOf(fromScope), existingTargets = listOf("M 45", "NGC 7023"),
            extraDarks = mapOf(fromScope.path to listOf(dark))) { "DwarfMini" }
        assertEquals(listOf(
            "M 45/DwarfMini/2026-12-08/lights/M45_15s60_Astro_20261208-200101000_9C.fits",
            "M 45/DwarfMini/2026-12-08/darks/dark_exp_15.000000_gain_60_bin_1_9C_stack_20.fits",
        ), plan.items.map { it.relativePath })
    }

    @Test
    fun naturalOrder() {
        assertEquals(listOf("C 4", "IC 434", "M 2", "M 10", "M 101", "NGC 281"),
            listOf("M 101", "NGC 281", "M 10", "C 4", "M 2", "IC 434").sortedWith(LibraryTree.NaturalOrder))
    }
}
