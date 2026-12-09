package app.fitsmate.core

import java.io.File

/**
 * The Library's collapsible sections. Each object falls into its catalogue's section (Messier, NGC,
 * IC, Caldwell, Sharpless…) unless it was moved into one of the photographer's own sections. The
 * choices live in the archive folder as `fitsmate-sections.txt`, so the PC and the phone's Star
 * Archive page share them:
 *
 *     section=Comets
 *     section=Winter favourites
 *     M 42=Winter favourites
 */
class LibrarySections(val sections: List<String>, val moved: Map<String, String>) {

    /** The section an object is in: where it was moved to, else its catalogue's. */
    fun sectionOf(objectName: String): String = moved[key(objectName)] ?: catalogue(objectName)

    /** Every section to show for these objects, catalogues in their usual order, then own sections in the order made. */
    fun order(objectNames: List<String>): List<String> {
        val used = objectNames.map(::sectionOf).toSet()
        return (CATALOGUES.filter { it in used } + sections + used.filter { it !in CATALOGUES && it !in sections }.sorted()).distinct()
    }

    fun withSection(name: String): LibrarySections =
        if (name.isBlank() || name.trim() in sections || name.trim() in CATALOGUES) this else LibrarySections(sections + name.trim(), moved)

    /** Moves an object into a section; back into its own catalogue's section drops the move. */
    fun move(objectName: String, section: String): LibrarySections {
        val s = section.trim()
        val m = if (s.isEmpty() || s == catalogue(objectName)) moved - key(objectName) else moved + (key(objectName) to s)
        return LibrarySections(if (s.isEmpty() || s in sections || s in CATALOGUES) sections else sections + s, m)
    }

    /** Removes an own section; its objects go back to their catalogues. */
    fun remove(section: String): LibrarySections = LibrarySections(sections - section, moved.filterValues { it != section })

    fun write(archive: File) {
        val f = File(archive, FILE)
        if (sections.isEmpty() && moved.isEmpty()) { f.delete(); return }
        f.writeText((sections.map { "section=$it" } + moved.map { (k, v) -> "$k=$v" }).joinToString("\n", postfix = "\n"))
    }

    companion object {
        const val FILE = "fitsmate-sections.txt"
        val CATALOGUES = listOf("Messier", "NGC", "IC", "Caldwell", "Sharpless", "Barnard", "Abell", "LDN / LBN", "Comets", "Solar system", "Other")
        private val EMPTY = LibrarySections(emptyList(), emptyMap())

        fun read(archive: File?): LibrarySections {
            val f = archive?.let { File(it, FILE) }?.takeIf { it.isFile } ?: return EMPTY
            val sections = mutableListOf<String>(); val moved = linkedMapOf<String, String>()
            for (line in runCatching { f.readLines() }.getOrElse { emptyList() }) {
                val i = line.indexOf('='); if (i <= 0) continue
                val k = line.substring(0, i).trim(); val v = line.substring(i + 1).trim()
                if (v.isEmpty()) continue
                if (k == "section") { if (v !in sections) sections += v } else moved[key(k)] = v
            }
            return LibrarySections(sections, moved)
        }

        private fun key(name: String) = name.trim().uppercase().replace(Regex("\\s+"), " ")

        private val PLANETS = setOf("SUN", "MOON", "MERCURY", "VENUS", "MARS", "JUPITER", "SATURN", "URANUS", "NEPTUNE", "PLUTO")

        /** The catalogue section for an object name such as "M 31", "NGC7000", "IC 434", "Sh2-129" or "C/2023 A3". */
        fun catalogue(objectName: String): String {
            val n = objectName.trim().uppercase().replace('_', ' ')
            return when {
                Regex("^M\\s*-?\\d{1,3}\\b.*").matches(n) || n.startsWith("MESSIER") -> "Messier"
                Regex("^NGC\\s*-?\\d+.*").matches(n) -> "NGC"
                Regex("^IC\\s*-?\\d+.*").matches(n) -> "IC"
                Regex("^(C|CALDWELL)\\s*-?\\d{1,3}\\b.*").matches(n) -> "Caldwell"
                Regex("^(SH\\s*2|SH2|SHARPLESS)\\b.*|^SH\\s*2?\\s*-\\s*\\d+.*").matches(n) -> "Sharpless"
                Regex("^(B|BARNARD)\\s*-?\\d+\\b.*").matches(n) -> "Barnard"
                Regex("^(ABELL|ARP)\\s*-?\\d+.*").matches(n) -> "Abell"
                Regex("^(LDN|LBN)\\s*-?\\d+.*").matches(n) -> "LDN / LBN"
                Regex("^(C|P|I)/\\d{4}.*|^\\d+[PI]\\b.*|^COMET\\b.*|.*\\bCOMET$|.*\\bATLAS\\b.*").matches(n) -> "Comets"
                n.split(' ', '-').first() in PLANETS -> "Solar system"
                else -> "Other"
            }
        }
    }
}
