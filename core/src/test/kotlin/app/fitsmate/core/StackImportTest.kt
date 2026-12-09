package app.fitsmate.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StackImportTest {
    private fun f(path: String, size: Long = 50_000_000) = RemoteEntry(path, false, size, null)
    private fun set(path: String, vararg names: String) = SessionScanner.refine(
        Session(path, SessionKind.OTHER, FolderInfo(), names.map { f("$path/$it") }))

    @Test
    fun objectsComeFromStackNames() {
        assertEquals("C 53", StackImport.targetFromName("DSO_Stacked_61_C 53_30.0s_IRCUT_20250407.fit"))
        assertEquals("161PHartley-IRAS", StackImport.targetFromName("Stacked_213_161PHartley-IRAS_10.0s_IRCUT_20261025-215000.fit"))
        assertEquals("M 31", StackImport.targetFromName("stacked-16_M 31_15s60_Astro_20261130-191932230.fits"))
        assertEquals("M 45", StackImport.targetFromName("FitsMate_M 45_mosaic_684x_gesdt.fits"))
        assertEquals("M 1", StackImport.targetFromName("FitsMate_M 1_combined_2_stacks.fits"))
        assertEquals("M 51", StackImport.targetFromName("FitsMate_M 51_120x_winsorized_v2.fits"))
        assertEquals("M 1", StackImport.targetFromName("M_1_220x10sec_T19degC_2024-11-30.fit"))
        assertEquals(null, StackImport.targetFromName("Light_M 1_10.0s_IRCUT_20241130-203044.fit"))
    }

    @Test
    fun stacksGoToTheArchivesObjectFolders() {
        val plan = StackImport.plan(listOf(
            set("/Seestar S50/Stacked/M 1", "Stacked_120_M 1_10.0s_IRCUT_20241130-220000.fit", "M_1_220x10sec_T19degC_2024-11-30.fit", "Light_M 1_10.0s_IRCUT_20241130-203044.fit"),
            set("/Seestar S50/Stacked/M 1 copy", "Stacked_120_M 1_10.0s_IRCUT_20241130-220000.fit"),
            set("/Seestar S50/Stacked/NGC 7032", "Stacked_50_NGC 7032_10.0s_IRCUT_20261014-010000.fit", "Stacked_50_NGC 7032_10.0s_IRCUT_20261014-010000_AW3_stretch.fits"),
            set("/M45/DWARF_RAW_TELE_M45_EXP_15_GAIN_60_2026-12-01-20-00-00-000", "stacked.fits", "failed_M45_15s60_Astro_20261201-200000000.fits"),
            set("/M 1/Final", "M1_signed.fits"),
            set("/Stacked", "mystery.fits"),
        ), existingTargets = listOf("M1", "M 45", "NGC 7023"), aliases = mapOf("ngc 7032" to "NGC 7023"))
        assertEquals(listOf(
            "M1/Stacked/Stacked_120_M 1_10.0s_IRCUT_20241130-220000.fit",
            "M1/Stacked/M_1_220x10sec_T19degC_2024-11-30.fit",
            "NGC 7023/Stacked/Stacked_50_NGC 7032_10.0s_IRCUT_20261014-010000.fit",
            "M 45/Stacked/stacked.fits",
        ).sorted(), plan.items.map { it.relativePath }.sorted())
        assertEquals(1, plan.duplicates)
        assertEquals(1, plan.editSteps)
        assertEquals(listOf("mystery.fits"), plan.unknown.map { it.name })
    }

    @Test
    fun finalFoldersHoldNoSubs() {
        val s = set("/Star Archive/M 1/Final", "M1_signed.fits", "Light_M 1_10.0s_IRCUT_20241130-203044.fit")
        assertTrue(s.lightFrames.isEmpty())
    }
}
