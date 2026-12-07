package app.fitsmate.core

import java.io.File

/**
 * What a stack was made from, kept beside it as `<stack>_sources.csv`: every sub, dark and earlier
 * stack that went in, whether it was used or left out (and why), with its full path and size.
 */
object StackSources {
    data class Source(val path: String, val bytes: Long, val role: String, val used: Boolean, val note: String = "") {
        val name: String get() = path.substringAfterLast('/').substringAfterLast('\\')
        /** The folder the file was in, e.g. `M 45\S50\2025-11-18\lights`. */
        val folder: String get() = path.substring(0, maxOf(0, path.length - name.length)).trimEnd('/', '\\')
    }

    const val SUB = "sub"
    const val DARK = "dark"
    const val STACK = "stack"

    fun fileFor(stack: File): File = File(stack.parentFile, stack.name.substringBeforeLast('.') + "_sources.csv")

    /** Marks inputs the stacker left out ([skipped] holds "name (reason)") as unused. */
    fun markSkipped(sources: List<Source>, skipped: List<String>): List<Source> {
        val why = skipped.associate { it.substringBefore(" (").trim() to it.substringAfter(" (", "").removeSuffix(")") }
        return sources.map { s -> why[s.name]?.let { s.copy(used = false, note = it) } ?: s }
    }

    private fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""

    fun format(sources: List<Source>): String = buildString {
        appendLine("used,role,file,bytes,note")
        for (s in sources) appendLine(listOf(if (s.used) "yes" else "no", s.role, q(s.path), s.bytes.toString(), q(s.note)).joinToString(","))
    }

    fun parse(text: String): List<Source> = text.lines().drop(1).filter { it.isNotBlank() }.mapNotNull { line ->
        val cells = ArrayList<String>()
        val cur = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { cur.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { cells += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
            i++
        }
        cells += cur.toString()
        if (cells.size < 4) null else Source(cells[2], cells[3].toLongOrNull() ?: 0, cells[1], cells[0] == "yes", cells.getOrElse(4) { "" })
    }

    fun read(stack: File): List<Source>? = fileFor(stack).takeIf { it.isFile }?.let { runCatching { parse(it.readText()) }.getOrNull() }
}
