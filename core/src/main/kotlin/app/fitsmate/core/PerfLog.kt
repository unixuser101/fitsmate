package app.fitsmate.core

import java.io.File

/**
 * One performance log for every stack: a CSV with a line per run, so speed can be compared
 * across builds, targets and drives in one place. Columns are only ever added at the end.
 */
object PerfLog {
    const val FILE_NAME = "FitsMate performance log.csv"

    /** Stage names as the stacker reports them, in the order they run, mapped to short column names. */
    val STAGES = listOf(
        "Calibrating" to "calibrate_s",
        "Matching stars" to "match_s",
        "Aligning and matching brightness" to "align_s",
        "Comparing methods" to "compare_s",
        "Combining" to "combine_s",
        "Comet" to "comet_s",
    )

    data class Entry(
        /** Local time, e.g. 2026-12-08 12:30:05. */
        val time: String,
        val build: Int,
        val os: String,
        /** stack, comet, combine. */
        val kind: String,
        val target: String,
        val subsIn: Int,
        val stacked: Int,
        val outcome: String,
        val cores: Int,
        val threads: Int,
        val heapMaxGb: Double,
        val heapPeakGb: Double,
        /** Subs that did not fit in memory and went to the work folder. */
        val subsToDisk: Int,
        /** Bytes of subs read, and the drive or folder they came from. */
        val inputMb: Double,
        val source: String,
        val totalSeconds: Double,
        /** Seconds per stage, by the stacker's stage name (only those that ran). */
        val stageSeconds: Map<String, Double>,
        /** Average CPU over the whole run, as % of all cores (what Task Manager shows). */
        val cpuPercent: Double,
        val width: Int,
        val height: Int,
        /** Checking the subs before stacking (not in [totalSeconds]), and how many were measured rather than cached. */
        val checkSeconds: Double? = null,
        val checkedSubs: Int = 0,
    )

    val header: String get() = (listOf("time", "build", "os", "kind", "target", "subs_in", "stacked", "outcome", "cores", "threads",
        "heap_max_gb", "heap_peak_gb", "subs_to_disk", "input_mb", "read_mb_per_s", "source", "total_s") +
        STAGES.map { it.second } + listOf("other_s", "cpu_percent", "width", "height", "check_s", "checked_subs")).joinToString(",")

    /** Which column a stage reported by the stacker counts towards (comet steps all go to comet_s). */
    fun columnOf(stage: String): String? = when {
        stage.startsWith("Combining") -> "combine_s"
        stage == "Joining groups" -> "match_s"
        COMET_STEPS.any { stage.startsWith(it) } -> "comet_s"
        else -> STAGES.firstOrNull { it.first == stage }?.second
    }

    private val COMET_STEPS = listOf("Finding the comet", "Following the comet", "Modelling the stars", "Shifting subs", "Removing", "Comet", "Star stack")

    fun line(e: Entry): String {
        val cols = HashMap<String, Double>()
        var other = 0.0
        for ((stage, s) in e.stageSeconds) {
            val c = columnOf(stage)
            if (c == null) other += s else cols[c] = (cols[c] ?: 0.0) + s
        }
        val calibrate = cols["calibrate_s"]
        val readRate = if (calibrate != null && calibrate > 0) e.inputMb / calibrate else null
        fun f(v: Double?, digits: Int = 1) = v?.takeIf { it.isFinite() }?.let { "%.${digits}f".format(java.util.Locale.ROOT, it) } ?: ""
        return (listOf(e.time, e.build.toString(), csv(e.os), e.kind, csv(e.target), e.subsIn.toString(), e.stacked.toString(), csv(e.outcome),
            e.cores.toString(), e.threads.toString(), f(e.heapMaxGb), f(e.heapPeakGb), e.subsToDisk.toString(), f(e.inputMb, 0), f(readRate), csv(e.source), f(e.totalSeconds)) +
            STAGES.map { f(cols[it.second]) } + listOf(f(other), f(e.cpuPercent), e.width.toString(), e.height.toString(), f(e.checkSeconds), e.checkedSubs.toString())).joinToString(",")
    }

    /** Adds [e] to the log in [dir], writing the header first when the file is new. */
    fun append(dir: File, e: Entry): File {
        dir.mkdirs()
        val f = File(dir, FILE_NAME)
        val text = (if (!f.isFile || f.length() == 0L) header + "\r\n" else "") + line(e) + "\r\n"
        f.appendText(text)
        return f
    }

    private fun csv(s: String): String = if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"").replace(Regex("[\r\n]+"), " ") + "\"" else s
}
