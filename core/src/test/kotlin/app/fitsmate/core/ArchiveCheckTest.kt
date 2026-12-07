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
