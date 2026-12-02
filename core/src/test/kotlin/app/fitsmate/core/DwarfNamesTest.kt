package app.fitsmate.core

import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DwarfNamesTest {
    @Test
    fun parsesRawSessionFolder() {
        val info = DwarfNames.parse("DWARF_RAW_TELE_M 31_EXP_30_GAIN_70_2025-10-24-22-41-19-941")
        assertEquals(Lens.TELE, info.lens)
        assertEquals("M 31", info.target)
        assertEquals(30.0, info.exposureSeconds)
        assertEquals(70, info.gain)
        assertEquals(LocalDateTime.of(2025, 10, 24, 22, 41, 19, 941_000_000), info.takenAt)
    }

    @Test
    fun parsesBurstAndVideoFolders() {
        assertEquals(Lens.WIDE, DwarfNames.parse("DWARF_WIDE_2025-11-02-09-00-01-005").lens)
        assertEquals(Lens.TELE, DwarfNames.parse("DWARF_TELE_TL_2025-11-02-09-00-01").lens)
    }

    @Test
    fun unknownNamesAreHarmless() {
        val info = DwarfNames.parse("Restacked")
        assertNull(info.lens); assertNull(info.target); assertNull(info.takenAt)
    }

    @Test
    fun classifiesKinds() {
        assertEquals(SessionKind.ASTRO, SessionScanner.kindOf("/Astronomy/DWARF_RAW_TELE_M 42_EXP_15_GAIN_80_2025-01-01-00-00-00-000"))
        assertEquals(SessionKind.BURST, SessionScanner.kindOf("/Burst/DWARF_TELE_2025-01-01-00-00-00"))
        assertEquals(SessionKind.VIDEO, SessionScanner.kindOf("/Videos"))
        assertEquals(SessionKind.STAR_TRAILS, SessionScanner.kindOf("/Astronomy/StarTrails/run1"))
    }

    @Test
    fun shotsInfoIsReadLoosely() {
        val info = ShotsInfo.parse("""{"target":"M 31","exp":"30","gain":70,"stackedShotsCount":118,"shotsTaken":120,"extra":{"temp":12}}""")
        assertEquals("M 31", info.target)
        assertEquals(118, info.framesStacked)
        assertEquals(120, info.framesTotal)
        assertEquals("12", info.temperature)
    }
}
