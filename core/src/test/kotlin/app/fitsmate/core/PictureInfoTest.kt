package app.fitsmate.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class PictureInfoTest {
    @Test fun friendlyNames() {
        assertEquals("M 42 · Orion Nebula", PictureInfo.title("M42"))
        assertEquals("M 45 · Pleiades", PictureInfo.title("M 45"))
        assertEquals("Andromeda Galaxy", PictureInfo.commonName("M 31"))
        assertEquals("My comet", PictureInfo.title("My comet"))
    }

    @Test fun nights() {
        assertEquals("7 Dec 2026", PictureInfo.nightsText(listOf(LocalDate.of(2026, 12, 7))))
        assertEquals("3 nights, 30 Nov – 7 Dec 2026", PictureInfo.nightsText(listOf(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7))))
    }

    @Test fun linesFromTheLibrary() {
        val n = LibraryTree.Night(LocalDate.of(2026, 12, 7), emptyList(), 684, 684 * 15.0, listOf("Astro"), listOf(15.0))
        val t = LibraryTree.Target("M 45", listOf(LibraryTree.Scope("DwarfMini", ScopeIdentity.Kind.DWARF, listOf(n))))
        assertEquals(listOf("M 45 · Pleiades", "Open cluster", "DwarfMini · 7 Dec 2026", "Integration 2.9 h · 684 × 15 s · Filter Astro"), PictureInfo.lines(t))
    }
}
