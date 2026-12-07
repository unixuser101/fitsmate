package app.fitsmate.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class AnalysisCacheTest {
    @Test
    fun savesAndReadsBackNumbersAndChoices() {
        val dir = Files.createTempDirectory("cache").toFile()
        val sub = dir.resolve("sub 01.fits").apply { writeBytes(ByteArray(100)) }
        val m = FrameMetrics(42, 2.345678, 0.91, 1234.5, 12.25, 5678.9)
        assertTrue(AnalysisCache.write(dir, listOf(AnalysisCache.Entry(sub.name, sub.length(), sub.lastModified(), m, AnalysisCache.Choice.LEFT_OUT))))
        AnalysisCache.write(dir, listOf(AnalysisCache.Entry("other.fits", 5, 6, null, AnalysisCache.Choice.KEPT)))
        val back = AnalysisCache.read(dir)
        assertEquals(2, back.size) // merged, not replaced
        val e = back.getValue(sub.name)
        assertEquals(42, e.metrics!!.stars)
        assertEquals(2.345678, e.metrics!!.fwhm, 1e-5)
        assertEquals(AnalysisCache.Choice.LEFT_OUT, e.choice)
        assertTrue(e.matches(sub))
        assertNull(back.getValue("other.fits").metrics)
        sub.setLastModified(sub.lastModified() - 60_000)
        assertFalse(e.matches(sub)) // changed since: measure again
    }

    @Test
    fun ignoresJunkLines() {
        assertNull(AnalysisCache.parse("# comment"))
        assertNull(AnalysisCache.parse("a\tb"))
        assertNull(AnalysisCache.parse("x\tnotanumber\t1\t-\t-\t-\t-\t-\t-\tNONE"))
    }
}
