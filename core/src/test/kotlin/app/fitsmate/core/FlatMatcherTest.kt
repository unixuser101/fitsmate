package app.fitsmate.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FlatMatcherTest {
    private fun f(path: String) = RemoteEntry(path, false, 1000, null)
    private fun session(path: String, vararg names: String) = Session(path, SessionKind.ASTRO, FolderInfo(), names.map { f("$path/$it") })

    @Test fun dwarfFlatsLooseAmongTheLightsWithBiasInAFolder() {
        val home = "/Star Data/M31/DwarfMini-2026-11-30"
        val lights = session(home, "M 31_15s60_Astro_20261130-200314884_23C.fits", "M 31_15s60_Astro_20261130-200405286_23C.fits",
            "flat_gain_2_bin_1_ir_1.fits", "flat_gain_2_bin_1_ir_2.fits")
        val bias = session("$home/Bias", "bias_gain_2_bin_1.fits")
        val darks = session("$home/Darks", "dark_exp_15.000000_gain_60_bin_1_23C_stack_20.fits")
        // Flats are not lights.
        assertEquals(2, lights.lightFrames.size)
        val m = FlatMatcher.match(lights, (listOf(lights, bias, darks)).flatMap { it.files })!!
        assertEquals(listOf("flat_gain_2_bin_1_ir_1.fits"), m.flats.map { it.name }, "the Astro filter's flat only")
        assertEquals("bias_gain_2_bin_1.fits", m.bias?.name)
    }

    @Test fun duoBandLightsGetTheDuoBandFlat() {
        val home = "/D/M 42"
        val lights = session(home, "M 42_15s60_Duo-band_20261130-200314884_23C.fits", "flat_gain_2_bin_1_ir_1.fits", "flat_gain_2_bin_1_ir_2.fits")
        assertEquals(listOf("flat_gain_2_bin_1_ir_2.fits"), FlatMatcher.match(lights, lights.files)!!.flats.map { it.name })
    }

    @Test fun starArchiveFlatsAndBiasBesideTheLights() {
        val night = "/Star Archive/M 45/S50/2025-11-18"
        val lights = session("$night/lights", "Light_M 45_10.0s_IRCUT_20251118-203015.fit", "Light_M 45_10.0s_IRCUT_20251118-203025.fit")
        val flats = session("$night/flats", "f1.fit", "f2.fit", "f3.fit")
        val bias = session("$night/bias", "b1.fit")
        val otherNight = session("/Star Archive/M 45/S50/2025-11-20/flats", "old.fit")
        assertEquals(3, flats.files.size)
        assertTrue(flats.lightFrames.isEmpty(), "files in a flats folder are not lights")
        val m = FlatMatcher.match(lights, listOf(lights, flats, bias, otherNight).flatMap { it.files })!!
        assertEquals(listOf("f1.fit", "f2.fit", "f3.fit"), m.flats.map { it.name })
        assertEquals("b1.fit", m.bias?.name)
    }

    @Test fun noFlatsFromAnotherNightOrObject() {
        val lights = session("/A/M 45/S50/2025-11-18/lights", "Light_M 45_10.0s_IRCUT_20251118-203015.fit")
        val elsewhere = session("/A/M 31/S50/2025-11-18/flats", "f1.fit")
        assertNull(FlatMatcher.match(lights, listOf(lights, elsewhere).flatMap { it.files }))
    }

    @Test fun unknownFilterWithFlatsForSeveralFiltersUsesNone() {
        val lights = session("/X", "Light_M 45_10.0s_IRCUT_20251118-203015.fit", "flat_gain_2_bin_1_ir_1.fits", "flat_gain_2_bin_1_ir_2.fits")
        assertNull(FlatMatcher.match(lights, lights.files))
    }
}
