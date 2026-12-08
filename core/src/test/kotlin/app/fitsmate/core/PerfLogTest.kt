package app.fitsmate.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PerfLogTest {
    private fun entry(target: String = "C 22") = PerfLog.Entry(
        time = "2026-12-08 12:30:05", build = 112, os = "Windows 11", kind = "comet", target = target, subsIn = 600, stacked = 600, outcome = "ok",
        cores = 12, threads = 8, heapMaxGb = 20.0, heapPeakGb = 7.25, subsToDisk = 0, inputMb = 2400.0, source = "D:\\Astronomy\\Star Archive",
        totalSeconds = 60.0,
        stageSeconds = mapOf("Calibrating" to 20.0, "Matching stars" to 1.0, "Joining groups" to 0.5, "Aligning and matching brightness" to 10.0,
            "Comparing methods" to 1.0, "Combining 600 subs (red, green, blue)" to 15.0, "Following the comet" to 3.0, "Comet stack without stars (red, green, blue)" to 4.0, "Done" to 0.1),
        cpuPercent = 55.5, width = 566, height = 980, checkSeconds = 42.0, checkedSubs = 515,
    )

    @Test fun oneLinePerRunUnderOneHeader() {
        val dir = Files.createTempDirectory("perf").toFile()
        PerfLog.append(dir, entry())
        val f = PerfLog.append(dir, entry("M 31, core"))
        val lines = f.readLines()
        assertEquals(3, lines.size)
        assertEquals(PerfLog.header, lines[0])
        val cols = PerfLog.header.split(",")
        val row = lines[1].split(",")
        assertEquals(cols.size, row.size)
        fun v(name: String) = row[cols.indexOf(name)]
        assertEquals("20.0", v("calibrate_s"))
        assertEquals("1.5", v("match_s"))
        assertEquals("15.0", v("combine_s"))
        assertEquals("7.0", v("comet_s"))
        assertEquals("0.1", v("other_s"))
        assertEquals("120.0", v("read_mb_per_s"))
        assertEquals("42.0", v("check_s"))
        assertEquals("515", v("checked_subs"))
        assertTrue(lines[2].contains("\"M 31, core\""))
    }
}
