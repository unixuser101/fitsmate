package app.fitsmate.core

import kotlin.test.Test
import kotlin.test.assertEquals

class ScopePullTest {
    private val light = "/Astronomy/DWARF_RAW_TELE_M 45_EXP_15_GAIN_60_2026-12-01-02-58-59-681"
    private fun f(path: String, size: Long = 1000) = RemoteEntry(path, false, size, null)
    private val lights = Session(light, SessionKind.ASTRO, DwarfNames.parse(light.substringAfterLast('/')), listOf(
        f("$light/M45_15s60_Astro_20261201-043710742_17C.fits"),
        f("$light/M45_15s60_Astro_20261201-043726101_16C.fits"),
        f("$light/stacked.fits"),
        f("$light/stacked_thumbnail.jpg"),
    ))
    private val dark = f("/Astronomy/DWARF_DARK/cam_0/dark_exp_15.000000_gain_60_bin_1_17C_stack_20.fits")
    private val darkLib = Session("/Astronomy/DWARF_DARK/cam_0", SessionKind.DARK, FolderInfo(), listOf(dark))

    @Test fun takesTheSubsAndTheirDarkUnderTheTelescopesName() {
        val p = ScopePull.plan(listOf(lights, darkLib), mapOf(light to listOf(dark)), "DWARF") { _, _ -> false }
        assertEquals(3, p.items.size, p.items.toString())
        assertEquals(listOf("DWARF", "Astronomy", "DWARF_RAW_TELE_M 45_EXP_15_GAIN_60_2026-12-01-02-58-59-681"), p.items[0].folders)
        assertEquals("darks", p.items.last().folders.last())
    }

    @Test fun leavesOutWhatWasFiledBefore() {
        val filed = ScopePull.filedLookup(sequenceOf(
            "DWARF/Astronomy/DWARF_RAW_TELE_M 45_EXP_15_GAIN_60_2026-12-01-02-58-59-681/M45_15s60_Astro_20261201-043710742_17C.fits\t1000",
            // Same name, other size: a different file, copied again.
            "DWARF/Astronomy/DWARF_RAW_TELE_M 45_EXP_15_GAIN_60_2026-12-01-02-58-59-681/M45_15s60_Astro_20261201-043726101_16C.fits\t999",
        ))
        val p = ScopePull.plan(listOf(lights), emptyMap(), "DWARF", filed)
        assertEquals(listOf("M45_15s60_Astro_20261201-043726101_16C.fits"), p.items.map { it.name })
    }
}
