package app.fitsmate.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DarkMatcherTest {
    private val light = "/Astronomy/DWARF_RAW_TELE_M 45_EXP_15_GAIN_60_2026-12-01-02-58-59-681"
    private fun f(path: String) = RemoteEntry(path, false, 1000, null)
    private val lights = Session(light, SessionKind.ASTRO, DwarfNames.parse(light.substringAfterLast('/')), listOf(
        f("$light/M45_15s60_Astro_20261201-043710742_17C.fits"),
        f("$light/M45_15s60_Astro_20261201-043726101_16C.fits"),
        f("$light/M45_15s60_Astro_20261201-043741101_17C.fits"),
        f("$light/stacked.fits"),
    ))
    private val dd = "/Astronomy/DWARF_DARK"
    private val darkLib = Session("$dd/cam_0", SessionKind.DARK, FolderInfo(), listOf(
        f("$dd/cam_0/dark_exp_15.000000_gain_60_bin_1_10C_stack_20.fits"),
        f("$dd/cam_0/dark_exp_15.000000_gain_60_bin_1_18C_stack_20.fits"),
        f("$dd/cam_0/dark_exp_15.000000_gain_80_bin_1_17C_stack_20.fits"),
        f("$dd/cam_0/dark_exp_30.000000_gain_60_bin_1_17C_stack_20.fits"),
    ))
    private val wideLib = Session("$dd/cam_1", SessionKind.DARK, FolderInfo(), listOf(
        f("$dd/cam_1/dark_exp_15.000000_gain_60_bin_1_17C_stack_20.fits"),
    ))

    @Test
    fun picksSameSettingsSameCameraClosestTemperature() {
        val t = DarkMatcher.target(lights, null)!!
        assertEquals(17.0, t.temperatureC)
        val m = DarkMatcher.match(t, DarkMatcher.darkFiles(listOf(lights, darkLib, wideLib)))!!
        assertEquals("$dd/cam_0/dark_exp_15.000000_gain_60_bin_1_18C_stack_20.fits", m.dark.path)
        assertEquals(1.0, m.temperatureDelta)
    }

    @Test
    fun noMatchWhenGainDiffers() {
        val t = DarkMatcher.Target(15.0, 120, null, 17.0, Lens.TELE)
        assertNull(DarkMatcher.match(t, DarkMatcher.darkFiles(listOf(darkLib))))
    }

    @Test
    fun anotherExposureIsScaled() {
        val t = DarkMatcher.Target(60.0, 60, null, 17.0, Lens.TELE)
        val m = DarkMatcher.match(t, DarkMatcher.darkFiles(listOf(darkLib)))!!
        assertEquals("$dd/cam_0/dark_exp_30.000000_gain_60_bin_1_17C_stack_20.fits", m.dark.path)
        assertEquals(30.0, m.scaledFrom)
        assertNull(DarkMatcher.match(DarkMatcher.target(lights, null)!!, DarkMatcher.darkFiles(listOf(darkLib)))!!.scaledFrom)
    }

    @Test
    fun darksAreCopiedIntoTheSessionFolder() {
        val m = DarkMatcher.match(DarkMatcher.target(lights, null)!!, DarkMatcher.darkFiles(listOf(darkLib)))!!
        val plan = CopyPlan.of(listOf(lights), skipLightFrames = true, darks = mapOf(light to listOf(m.dark)))
        val item = plan.items.last()
        assertEquals(listOf("Astronomy", light.substringAfterLast('/'), "darks"), item.folders)
    }
}
