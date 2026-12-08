package app.fitsmate.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class FinalCropTest {
    @Test
    fun fractionsBecomePixels() {
        assertContentEquals(intArrayOf(25, 10, 50, 20), FinalCrop.pixels(FinalCrop.Fractions(0.25, 0.25, 0.75, 0.75), 100, 40))
        // Dragged from bottom right to top left: same crop.
        assertContentEquals(intArrayOf(25, 10, 50, 20), FinalCrop.pixels(FinalCrop.Fractions(0.75, 0.75, 0.25, 0.25), 100, 40))
        // FITS: the top quarter of the picture is the last rows in the file.
        assertContentEquals(intArrayOf(0, 30, 100, 10), FinalCrop.pixels(FinalCrop.Fractions(0.0, 0.0, 1.0, 0.25), 100, 40, bottomUp = true))
        // Never empty.
        assertContentEquals(intArrayOf(50, 20, 1, 1), FinalCrop.pixels(FinalCrop.Fractions(0.5, 0.5, 0.5, 0.5), 100, 40))
    }

    @Test
    fun cropsGetNewNames() {
        val dir = Files.createTempDirectory("final").toFile()
        assertEquals("M45_signed_crop.jpg", FinalCrop.newName(dir, "M45_signed.jpg"))
        java.io.File(dir, "M45_signed_crop.jpg").writeText("x")
        assertEquals("M45_signed_crop2.jpg", FinalCrop.newName(dir, "M45_signed.jpg"))
        dir.deleteRecursively()
    }
}
