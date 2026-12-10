package app.fitsmate.core

import java.io.File

/**
 * What a stack was made from, kept beside it as `<stack>_sources.csv`: every sub, dark, flat, bias and earlier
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
    const val FLAT = "flat"
    const val BIAS = "bias"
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

    /** One night of subs in a stack: the telescope folder and date (from `Object/Scope/Date/lights`), and how many subs. */
    data class Night(val scope: String?, val date: String?, val folder: String, val subs: Int) {
        val label: String get() = listOfNotNull(scope, date).joinToString(" ").ifEmpty { folder.substringAfterLast('/').substringAfterLast('\\') }
    }

    private val DATE = Regex("""^\d{4}-\d{2}-\d{2}$""")

    /**
     * The nights of subs that went into a stack. For an earlier stack that went in, its own
     * sources are read with [nested] (one level is enough: a combined stack lists the stacks it
     * combined, and each of those lists its subs). Nights are oldest first.
     */
    fun nights(sources: List<Source>, nested: (String) -> List<Source>? = { null }): List<Night> {
        val subs = subsOf(sources, nested)
        return subs.groupBy { it.folder }.map { (folder, list) ->
            val parts = folder.replace('\\', '/').trimEnd('/').split('/')
            val i = parts.indexOfLast { DATE.matches(it) }
            Night(if (i >= 1) parts[i - 1] else null, if (i >= 0) parts[i] else null, folder, list.distinctBy { it.name.lowercase() + "|" + it.bytes }.size)
        }.sortedWith(compareBy({ it.date ?: "9999" }, { it.scope ?: "" }))
    }

    /** Every sub used, directly or through earlier stacks (read with [nested]); stacks with no record are left out. */
    fun subsOf(sources: List<Source>, nested: (String) -> List<Source>? = { null }): List<Source> =
        sources.filter { it.used }.flatMap { s ->
            when (s.role) {
                SUB -> listOf(s)
                STACK -> nested(s.path).orEmpty().filter { it.used && it.role == SUB }
                else -> emptyList()
            }
        }

    /** The file names (lower case) of every sub that went into a stack, to tell which nights are stacked already. */
    fun usedSubNames(sources: List<Source>, nested: (String) -> List<Source>? = { null }): Set<String> =
        subsOf(sources, nested).map { it.name.lowercase() }.toSet()

    /** Subs (by name and size) that two or more of [stacks] each used: combining those counts them twice. */
    fun shared(stacks: List<List<Source>>): Set<String> {
        val seen = HashMap<String, Int>()
        for (list in stacks) for (k in list.map { it.name.lowercase() + "|" + it.bytes }.toSet()) seen.merge(k, 1, Int::plus)
        return seen.filterValues { it > 1 }.keys
    }

    fun read(stack: File): List<Source>? = fileFor(stack).takeIf { it.isFile }?.let { runCatching { parse(it.readText()) }.getOrNull() }
}
