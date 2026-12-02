package app.fitsmate.core

import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Names as David's DWARF mini writes them (2 Dec 2026). */
class RealLayoutTest {
    private val dir = "/Astronomy/DWARF_RAW_TELE_M 45_EXP_15_GAIN_60_2026-12-01-02-58-59-681"
    private fun e(name: String, size: Long) = RemoteEntry("$dir/$name", false, size, null)
    private val session = Session(
        dir, SessionKind.ASTRO, DwarfNames.parse(dir.substringAfterLast('/')),
        listOf(
            e("M45_15s60_Astro_20261201-043710742_17C.fits", 4_000_000),
            e("M45_15s60_Astro_20261201-043726101_16C.fits", 4_000_000),
            e("shotsInfo.json", 900),
            e("stacked.jpg", 2_000_000),
            e("stacked_thumbnail.jpg", 40_000),
            e("stacked.fits", 24_000_000),
            e("stacked.png", 12_000_000),
        ),
    )

    @Test
    fun folderName() {
        assertEquals("M 45", session.info.target)
        assertEquals(15.0, session.info.exposureSeconds)
        assertEquals(60, session.info.gain)
    }

    @Test
    fun frameName() {
        val f = DwarfNames.parseFrame("M45_15s60_Astro_20261201-043710742_17C.fits")!!
        assertEquals("M45", f.target); assertEquals(15.0, f.exposureSeconds); assertEquals(60, f.gain)
        assertEquals("Astro", f.filter); assertEquals(17, f.temperatureC)
        assertEquals(LocalDateTime.of(2026, 12, 1, 4, 37, 10, 742_000_000), f.takenAt)
        assertEquals("15s · gain 60 · Astro · 17°C · 04:37:10", f.describe())
        assertNull(DwarfNames.parseFrame("stacked.fits"))
    }

    @Test
    fun picksStackedFiles() {
        assertEquals("stacked_thumbnail.jpg", session.thumbnail?.name)
        assertEquals("stacked.jpg", session.mainImage?.name)
        assertEquals(2, session.lightFrames.size)
    }

    @Test
    fun stackedOnlyCopySkipsFrames() {
        val plan = CopyPlan.of(listOf(session), skipLightFrames = true)
        assertEquals(listOf("shotsInfo.json", "stacked.jpg", "stacked_thumbnail.jpg", "stacked.fits", "stacked.png"), plan.items.map { it.name })
        assertEquals(7, CopyPlan.of(listOf(session)).items.size)
    }
}
