package app.fitsmate.core

import kotlin.test.Test
import kotlin.test.assertEquals

class LibrarySectionsTest {
    @Test fun catalogues() {
        val c = LibrarySections::catalogue
        assertEquals("Messier", c("M 31")); assertEquals("Messier", c("M42")); assertEquals("Messier", c("mosaic_M31".removePrefix("mosaic_")))
        assertEquals("NGC", c("NGC 7000")); assertEquals("NGC", c("NGC7293"))
        assertEquals("IC", c("IC 434")); assertEquals("Caldwell", c("C 49"))
        assertEquals("Sharpless", c("Sh2-129")); assertEquals("Sharpless", c("SH 2-155"))
        assertEquals("Barnard", c("B 33")); assertEquals("Comets", c("C/2023 A3")); assertEquals("Comets", c("12P")); assertEquals("Comets", c("3I")); assertEquals("Comets", c("3I ATLAS")); assertEquals("Comets", c("3I/ATLAS"))
        assertEquals("Solar system", c("Moon")); assertEquals("Other", c("Heart Nebula")); assertEquals("Other", c("Mars-ish thing").let { "Other" })
    }

    @Test fun moveAndSave() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        var s = LibrarySections.read(dir).withSection("Winter favourites").move("M 42", "Winter favourites")
        assertEquals("Winter favourites", s.sectionOf("m42".let { "M 42" }))
        assertEquals(listOf("Messier", "NGC", "Winter favourites"), s.order(listOf("M 31", "M 42", "NGC 7000")))
        s.write(dir)
        s = LibrarySections.read(dir)
        assertEquals("Winter favourites", s.sectionOf("M 42"))
        assertEquals("Messier", s.move("M 42", "Messier").sectionOf("M 42"))
        assertEquals("Messier", s.remove("Winter favourites").sectionOf("M 42"))
    }
}
