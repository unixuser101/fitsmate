package app.fitsmate.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArchiveCheckTest {
    private fun e(path: String, obj: String? = null, scope: String? = null) = ArchiveCheck.Entry(path, 1000, obj, scope)

    @Test
    fun wrongObjectAndWrongTelescopeAreFound() {
        val issues = ArchiveCheck.check(listOf(
            e("M 45/S50/2025-11-18/lights/Light_M 45_10.0s_IRCUT_20251118-220000.fit", scope = "Seestar S50"),
            e("SH2-142/S50/2025-12-07/lights/Light_M 45_10.0s_IRCUT_20251118-220010.fit", scope = "Seestar S50"),
            e("M 45/S50/2025-11-18/lights/M45_15s60_Astro_20261130-192001033_11C.fits"),
            e("M 45/DwarfMini/2026-11-30/lights/M 45_15s60_Astro_20261130-192001033_11C.fits", scope = "DWARF mini"),
            e("M 45/DwarfMini/2026-11-30/darks/dark_15s60_11C.fits", scope = "DWARF mini"),
            e("NGC 7023/S50/2026-10-13/lights/Light_NGC 7032_10.0s_IRCUT_20261014-010000.fit", scope = "Seestar S50"),
            e("M 31/S30/2026-01-01/lights/Light_M 31_10.0s_IRCUT_20260101-220000.fit", scope = "Seestar S50"),
            e("M 45/Stacked/x.fits"),
        ), aliases = mapOf("ngc 7032" to "NGC 7023"))
        assertEquals(listOf(
            "M 31/S30/2026-01-01/lights/Light_M 31_10.0s_IRCUT_20260101-220000.fit" to "M 31/S50/2026-01-01/lights/Light_M 31_10.0s_IRCUT_20260101-220000.fit",
            "M 45/S50/2025-11-18/lights/M45_15s60_Astro_20261130-192001033_11C.fits" to "M 45/DwarfMini/2025-11-18/lights/M45_15s60_Astro_20261130-192001033_11C.fits",
            "SH2-142/S50/2025-12-07/lights/Light_M 45_10.0s_IRCUT_20251118-220010.fit" to "M 45/S50/2025-12-07/lights/Light_M 45_10.0s_IRCUT_20251118-220010.fit",
        ), issues.map { it.entry.path to it.suggested })
        assertTrue(issues[1].problems.single().contains("DWARF"))
    }

    @Test
    fun mosaicFolderMovesIntoItsObject() {
        val issues = ArchiveCheck.check(listOf(
            e("M 31/DwarfMini/2026-11-30/lights/M 31_15s60_Astro_20261130-192001033_11C.fits", scope = "DWARF mini"),
            e("Mosaic_M31/DwarfMini/2026-12-01/lights/Mosaic_M31_15s60_Astro_20261201-200000000_10C.fits", scope = "DWARF mini"),
            e("mosaic_M 31/S50/2025-10-21/lights/sub_0001.fit", obj = "M 31", scope = "Seestar S50"),
            e("Mosaic_M31/DwarfMini/2026-12-01/darks/dark_15s60_10C.fits", scope = "DWARF mini"),
        ))
        assertEquals(listOf(
            "Mosaic_M31/DwarfMini/2026-12-01/darks/dark_15s60_10C.fits" to "M 31/DwarfMini mosaic/2026-12-01/darks/dark_15s60_10C.fits",
            "Mosaic_M31/DwarfMini/2026-12-01/lights/Mosaic_M31_15s60_Astro_20261201-200000000_10C.fits" to "M 31/DwarfMini mosaic/2026-12-01/lights/Mosaic_M31_15s60_Astro_20261201-200000000_10C.fits",
            "mosaic_M 31/S50/2025-10-21/lights/sub_0001.fit" to "M 31/S50 mosaic/2025-10-21/lights/sub_0001.fit",
        ), issues.map { it.entry.path to it.suggested })
    }

    @Test
    fun nightsOfAStackIncludeThoseOfTheStacksItCombined() {
        fun sub(p: String) = StackSources.Source(p, 100, StackSources.SUB, true)
        val a = listOf(sub("D:\\Star Archive\\M 45\\S50\\2025-11-18\\lights\\a1.fit"), sub("D:\\Star Archive\\M 45\\S50\\2025-11-18\\lights\\a2.fit"),
            StackSources.Source("D:\\Star Archive\\M 45\\S50\\2025-11-18\\lights\\bad.fit", 100, StackSources.SUB, false, "too few stars"))
        val b = listOf(sub("/arch/M 45/DwarfMini/2026-11-30/lights/b1.fits"), sub("D:\\Star Archive\\M 45\\S50\\2025-11-18\\lights\\a1.fit"))
        val combined = listOf(StackSources.Source("A.fits", 1, StackSources.STACK, true), StackSources.Source("B.fits", 1, StackSources.STACK, true),
            StackSources.Source("old.fits", 1, StackSources.STACK, true))
        val nights = StackSources.nights(combined) { mapOf("A.fits" to a, "B.fits" to b)[it] }
        assertEquals(listOf("S50 2025-11-18" to 2, "DwarfMini 2026-11-30" to 1), nights.map { it.label to it.subs })
        assertEquals(setOf("a1.fit|100"), StackSources.shared(listOf(a, b)))
    }

    @Test
    fun sourcesRoundTrip() {
        val s = listOf(
            StackSources.Source("D:\\Star Archive\\M 45\\S50\\2025-11-18\\lights\\Light_M 45, \"a\".fit", 123, StackSources.SUB, true),
            StackSources.Source("/x/dark.fits", 9, StackSources.DARK, true),
        )
        val marked = StackSources.markSkipped(s, listOf("Light_M 45, \"a\".fit (too few stars)"))
        val back = StackSources.parse(StackSources.format(marked))
        assertEquals(marked, back)
        assertEquals(false, back[0].used)
        assertEquals("too few stars", back[0].note)
        assertEquals("D:\\Star Archive\\M 45\\S50\\2025-11-18\\lights", back[0].folder)
    }
}
