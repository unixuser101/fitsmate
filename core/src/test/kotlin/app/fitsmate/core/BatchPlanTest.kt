package app.fitsmate.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Shapes taken from a real archive that grew by hand: copies, stacks among subs, mixed filters. */
class BatchPlanTest {
    private fun f(path: String, size: Long = 4_000_000) = RemoteEntry(path, false, size, null)
    private fun set(path: String, vararg names: String) = SessionScanner.refine(
        Session(path, SessionKind.OTHER, FolderInfo(), names.map { f("$path/$it") }))
    private val key: (Session) -> String = { it.title.uppercase().replace(Regex("[^A-Z0-9]"), "") }

    @Test
    fun stacksEditStepsAndFailedSubsAreNotRawSubs() {
        listOf(
            "Stacked_213_161PHartley-IRAS_10.0s_IRCUT_20261025-215000.fit",
            "DSO_Stacked_61_C 53_30.0s_IRCUT_20250407.fit",
            "stacked-16_M 31_15s60_Astro_20261130-191932230.fits",
            "M_31_drizzle2x_wizardstack_646f.fits",
            "C_9_1350x20sec_T26degC_2025-10-24.fit",
            "M_1_220x10sec_T19degC_2024-11-30.fit",
            "FitsMate_M 45_mosaic_684x_gesdt.fits",
            "FitsMate_M 45_mosaic_684x_gesdt_AW3_stretch.fits",
            "failed_M 31_15s60_Astro_20261130-192016033_11C.fits",
        ).forEach { assertTrue(isNotRawSub(it), it) }
        listOf(
            "Light_C 22_20.0s_IRCUT_20251110-203044.fit",
            "M 31_15s60_Astro_20261130-192001033_11C.fits",
        ).forEach { assertFalse(isNotRawSub(it), it) }
    }

    @Test
    fun anythingInAnObjectsStackedFolderIsAStackNotASub() {
        val s = set("/Star Archive/M 1/Stacked", "M1.fits", "Light_M 1_10.0s_IRCUT_20241130-203044.fit")
        // Seestar keeps subs under its own Stacked folder, so a sub's name still makes it a sub.
        assertEquals(listOf("Light_M 1_10.0s_IRCUT_20241130-203044.fit"), s.lightFrames.map { it.name })
        assertTrue(isNotRawSub("/Star Archive/M 1/Stacked/M1.fits"))
        assertFalse(isNotRawSub("/Seestar S50/Stacked/M 1_sub/Light_M 1_10.0s_IRCUT_20241130-203044.fit"))
        assertTrue(isInStacksFolder("M 1/Old stacks/m1_final.fit"))
        assertTrue(isNotRawSub("_trash/20261208-100000/M 45/S50/2025-11-18/lights/Light_M 45_10.0s_IRCUT_20251118-220000.fit"))
        assertFalse(isInStacksFolder("M 1/Stacked/old/m1_final.fit"))
        assertTrue(isInStacksFolder("M 45/Stacked/stacked-16_M45_15s60_Astro_20261201-043700000.fits"))
        assertFalse(isInStacksFolder("M 1/S50/2024-11-30/lights/Light_M 1_10.0s_IRCUT_20241130-203044.fit"))
        assertFalse(isNotRawSub("Stacked Nights/M 1/S50/Light_M 1_10.0s_IRCUT_20241130-203044.fit"))
    }

    @Test
    fun objectsGetTheirOldStacksAndStackOnlyObjectsAppear() {
        val tree = listOf(LibraryTree.Target("M 31", emptyList()), LibraryTree.Target("M 45", emptyList()))
        val k = { n: String -> n.uppercase().replace(Regex("[^A-Z0-9]"), "") }
        val out = LibraryTree.withStacks(tree, mapOf(
            "M31" to listOf(java.io.File("/a/M31/Stacked/b.fits"), java.io.File("/a/M31/Stacked/a.fits")),
            "M 1" to listOf(java.io.File("/a/M 1/Stacked/m1.fits")),
            "M 45" to emptyList()), k)
        assertEquals(listOf("M 1", "M 31", "M 45"), out.map { it.name })
        assertEquals(listOf("a.fits", "b.fits"), out[1].stacks.map { it.file.name })
        assertTrue(out[0].scopes.isEmpty() && out[0].stacks.size == 1)
        assertTrue(out[2].stacks.isEmpty())
    }

    @Test
    fun aStackedFolderOfStacksIsNotABatchTarget() {
        val s = set("/Seestar S50/Stacked/SH2-142",
            "Stacked_1403_SH2-142_20.0s_IRCUT_20251207-230000.fit",
            "DSO_Stacked_1166_SH2-142_20.0s.fit",
            "SH2-142_IRCUT_20s_wizardstack_859f.fits",
            "SH2-142_combined_wizardstack.fits")
        assertTrue(s.lightFrames.isEmpty())
        assertTrue(BatchPlan.plan(listOf(s), key).groups.isEmpty())
    }

    @Test
    fun copiesOfTheSameSubsAreUsedOnce() {
        val subs = (0 until 5).map { "M 31_15s60_Astro_20261130-19%02d01033_11C.fits".format(it) }.toTypedArray()
        val a = set("/Dwarf Mini/Raw Data/DWARF_RAW_TELE_M 31_EXP_15_GAIN_60_2026-11-30-19-18-55-549", *subs)
        val b = set("/M31/DwarfMini-2026-11-30", *subs)
        val plan = BatchPlan.plan(listOf(a, b), key)
        assertEquals(1, plan.groups.size)
        assertEquals(5, plan.groups[0].subs)
        assertEquals(5, plan.duplicateSubs)
    }

    @Test
    fun broadbandAndDualBandAreStackedApart() {
        val s = set("/Seestar S50/Raw Data/SH2-142_sub",
            "Light_SH2-142_20.0s_IRCUT_20251207-230000.fit",
            "Light_SH2-142_20.0s_IRCUT_20251207-230020.fit",
            "Light_SH2-142_10.0s_LP_20261012-220000.fit",
            "Light_SH2-142_10.0s_LP_20261012-220010.fit",
            "Light_SH2-142_10.0s_LP_20261012-220020.fit",
            "SH2-142_LP_10s_wizardstack_323f.fits")
        val groups = BatchPlan.plan(listOf(s), key).groups
        assertEquals(listOf("broadband" to 2, "dual-band" to 3), groups.map { it.label to it.subs })
        assertTrue(groups.all { it.sets.single().path == s.path })
    }

    @Test
    fun scopesAndSubLengthsOfOneTargetStackTogether() {
        val dwarf = set("/M45/DwarfMini-2026-12-01", "M45_15s60_Astro_20261201-043710742_17C.fits", "M45_15s60_Astro_20261201-043726101_16C.fits")
        val s50 = set("/Seestar S50/Raw Data/M 45_sub", "Light_M 45_10.0s_IRCUT_20251118-220000.fit", "Light_M 45_20.0s_IRCUT_20251119-220000.fit")
        val groups = BatchPlan.plan(listOf(dwarf, s50), key).groups
        assertEquals(1, groups.size)
        assertEquals(4, groups.single().subs)
        assertEquals("DwarfMini", ScopeIdentity.of(dwarf)?.label)
        assertEquals(ScopeIdentity.Kind.SEESTAR, ScopeIdentity.of(s50)?.kind)
    }

    @Test
    fun darksBesideTheLightsAreFound() {
        val root = "/M31/DwarfMini-2026-11-30"
        val lights = set(root, "M 31_15s60_Astro_20261130-192001033_11C.fits", "M 31_15s60_Astro_20261130-192016033_12C.fits",
            "flat_gain_2_bin_1_ir_1.fits")
        val darks = Session("$root/Darks", SessionKind.OTHER, FolderInfo(), listOf(
            f("$root/Darks/dark_exp_15.000000_gain_60_bin_1_11C_stack_1.fits"),
            f("$root/Darks/dark_exp_15.000000_gain_60_bin_1_20C_stack_1.fits"),
        ))
        assertEquals(2, lights.lightFrames.size)
        val m = DarkMatcher.match(DarkMatcher.target(lights, null)!!, DarkMatcher.darkFiles(listOf(lights, darks)))!!
        assertEquals("dark_exp_15.000000_gain_60_bin_1_11C_stack_1.fits", m.dark.name)
    }
}
