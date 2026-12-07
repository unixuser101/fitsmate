package app.fitsmate.core

import java.io.File
import java.util.Locale

/**
 * The analysis results for the subs in one folder, saved beside them in [FILE_NAME] so that
 * reopening the folder (or stacking it with another) needs no recheck. A sub's numbers are
 * reused only while its size and modified time are unchanged, so a replaced or edited file is
 * measured again. The raw numbers are kept, not the verdict, so any strictness can be applied.
 * The file also remembers the subs left out of (or kept in) the stack by hand.
 */
object AnalysisCache {
    const val FILE_NAME = "fitsmate-analysis.txt"
    private const val HEADER = "# FitsMate analysis v1. Safe to delete: the subs are just measured again."

    /** A choice made by hand, which re-flagging at another strictness leaves alone. */
    enum class Choice { NONE, LEFT_OUT, KEPT }

    data class Entry(val name: String, val size: Long, val modified: Long, val metrics: FrameMetrics?, val choice: Choice = Choice.NONE) {
        fun matches(f: File) = f.length() == size && f.lastModified() == modified
    }

    fun read(dir: File): Map<String, Entry> {
        val f = File(dir, FILE_NAME)
        if (!f.isFile) return emptyMap()
        return runCatching { f.readLines() }.getOrDefault(emptyList()).mapNotNull(::parse).associateBy { it.name }
    }

    /** Writes [entries] (merged over what is there), or does nothing if the folder is read-only. */
    fun write(dir: File, entries: Collection<Entry>): Boolean = runCatching {
        val all = read(dir) + entries.associateBy { it.name }
        val tmp = File(dir, "$FILE_NAME.tmp")
        tmp.writeText(buildString {
            appendLine(HEADER)
            appendLine("# name\tsize\tmodified\tstars\tfwhm\troundness\tbackground\tnoise\tflux\tchoice")
            for (e in all.values.sortedBy { it.name }) appendLine(format(e))
        })
        val target = File(dir, FILE_NAME)
        if (!tmp.renameTo(target)) { target.delete(); if (!tmp.renameTo(target)) error("rename failed") }
        true
    }.getOrDefault(false)

    private fun d(x: Double) = if (x.isNaN()) "NaN" else String.format(Locale.ROOT, "%.6g", x)

    internal fun format(e: Entry): String {
        val m = e.metrics
        val nums = if (m == null) List(6) { "-" } else listOf(m.stars.toString(), d(m.fwhm), d(m.roundness), d(m.background), d(m.noise), d(m.flux))
        return (listOf(e.name, e.size.toString(), e.modified.toString()) + nums + e.choice.name).joinToString("\t")
    }

    internal fun parse(line: String): Entry? {
        if (line.isBlank() || line.startsWith("#")) return null
        val p = line.split('\t')
        if (p.size < 10) return null
        val size = p[1].toLongOrNull() ?: return null
        val modified = p[2].toLongOrNull() ?: return null
        val metrics = if (p[3] == "-") null else runCatching {
            FrameMetrics(p[3].toInt(), p[4].toDouble(), p[5].toDouble(), p[6].toDouble(), p[7].toDouble(), p[8].toDouble())
        }.getOrNull()
        val choice = runCatching { Choice.valueOf(p[9].trim()) }.getOrDefault(Choice.NONE)
        return Entry(p[0], size, modified, metrics, choice)
    }
}
