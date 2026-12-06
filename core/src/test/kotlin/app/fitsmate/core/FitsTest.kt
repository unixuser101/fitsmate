package app.fitsmate.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class FitsTest {
    @Test
    fun parsesHeaderValuesAndStrings() {
        val bytes = fitsBytes(4, 4, extraCards = listOf(
            "OBJECT  = 'M 31    '           / target",
            "EXPTIME =                 30.0 / seconds",
            "COMMENT stacked by DWARF",
        )) { _, _, _ -> 1000 }
        val h = Fits.readHeader(bytes.inputStream())
        assertEquals(16, h.bitpix)
        assertEquals("M 31", h.string("OBJECT"))
        assertEquals(30.0, h.double("EXPTIME"))
        assertEquals("seconds", h.cards.first { it.key == "EXPTIME" }.comment)
        assertEquals(32768.0, h.bzero)
    }

    @Test
    fun rejectsNonFits() {
        assertFailsWith<java.io.IOException> { Fits.readHeader(ByteArray(2880) { 'x'.code.toByte() }.inputStream()) }
    }

    @Test
    fun unsigned16BitDataIsDecodedAndFlipped() {
        // Top half bright in display terms = high y in FITS (stored bottom-up).
        val bytes = fitsBytes(8, 8) { _, _, y -> if (y >= 4) 60000 else 1000 }
        val p = Fits.readPreview(bytes.inputStream())
        assertEquals(8, p.width)
        val top = p.pixels[0] and 0xFF
        val bottom = p.pixels[7 * 8] and 0xFF
        assertTrue(top > bottom, "top=$top bottom=$bottom")
    }

    @Test
    fun stretchPutsSkyBackgroundNearQuarterBrightness() {
        val rnd = Random(1)
        // Faint noisy sky around 2000 ADU with a few bright stars, like a linear stack.
        val bytes = fitsBytes(200, 200) { _, x, y ->
            if ((x * 7 + y * 13) % 997 == 0) 50000 else 2000 + rnd.nextInt(-40, 40)
        }
        val p = Fits.readPreview(bytes.inputStream())
        val grey = p.pixels.map { it and 0xFF }.sorted()
        val median = grey[grey.size / 2]
        assertTrue(median in 50..80, "median after stretch was $median")
        assertTrue(grey.last() > 240)
    }

    @Test
    fun largeImagesAreSubsampled() {
        val bytes = fitsBytes(3000, 1000) { _, x, _ -> x }
        val p = Fits.readPreview(bytes.inputStream(), maxSide = 1000)
        assertEquals(1000, p.width)
        assertEquals(334, p.height)
    }

    @Test
    fun rgbCubeComesOutInColour() {
        val bytes = fitsBytes(4, 4, planes = 3) { plane, _, _ -> if (plane == 0) 60000 else 1000 + plane }
        val px = Fits.readPreview(bytes.inputStream()).pixels[0]
        val r = (px shr 16) and 0xFF
        val g = (px shr 8) and 0xFF
        assertTrue(r >= g, "r=$r g=$g")
    }

    @Test
    fun countsStarsAndSeesClouds() {
        val rnd = Random(3)
        fun frame(stars: Int, sky: Int) = fitsBytes(400, 400) { _, x, y ->
            val starHere = (0 until stars).any { i -> val sx = 20 + (i * 37) % 360; val sy = 20 + (i * 91) % 360; kotlin.math.abs(x - sx) <= 2 && kotlin.math.abs(y - sy) <= 2 }
            if (starHere) 40000 else sky + rnd.nextInt(-30, 30)
        }
        val clear = Fits.readPreview(frame(40, 2000).inputStream()).stats
        val cloudy = Fits.readPreview(frame(5, 6000).inputStream()).stats
        assertTrue(clear.stars in 35..45, "clear stars ${clear.stars}")
        assertTrue(cloudy.stars < clear.stars / 4, "cloudy stars ${cloudy.stars}")
        assertTrue(cloudy.background > clear.background * 2)
    }
}
