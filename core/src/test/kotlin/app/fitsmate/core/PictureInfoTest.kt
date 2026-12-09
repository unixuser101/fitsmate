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

    @Test fun fieldsFromTheStackHeader() {
        val n = LibraryTree.Night(LocalDate.of(2026, 12, 7), emptyList(), 684, 684 * 15.0, listOf("Astro"), listOf(15.0))
        val t = LibraryTree.Target("M 42", listOf(LibraryTree.Scope("DwarfMini", ScopeIdentity.Kind.DWARF, listOf(n))))
        val h = FitsHeader(listOf(FitsCard("STACKCNT", "650", null), FitsCard("EXPTIME", "9750.", null), FitsCard("SUBEXP", "15.", null),
            FitsCard("TELESCOP", "'DWARF mini'", null), FitsCard("FOCALLEN", "150.", null), FitsCard("FILTER", "'Astro'", null)))
        val f = PictureInfo.fields(t, h, "Girona, Spain")
        assertEquals("M 42 / NGC 1976", f.first { it.key == "catalogue" }.value)
        assertEquals("Orion Nebula", f.first { it.key == "name" }.value)
        assertEquals("DWARF mini · 150 mm · Astro filter", f.first { it.key == "kit" }.value)
        assertEquals("650 × 15 s", f.first { it.key == "exposures" }.value)
        assertEquals(listOf("M 42 / NGC 1976 · Orion Nebula", "Nebula and star cluster", "7 Dec 2026 · Girona, Spain", "DWARF mini · 150 mm · Astro filter",
            "650 × 15 s · 2.7 h"), PictureInfo.compose(f))
    }
}
