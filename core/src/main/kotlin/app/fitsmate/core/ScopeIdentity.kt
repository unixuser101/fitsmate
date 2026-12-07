package app.fitsmate.core

/**
 * Which telescope took a set of subs, for the small picture beside each set. Taken from the
 * folder layout (Target\Scope\Date) first, then the FITS header (TELESCOP / INSTRUME), then the
 * sub names, which differ between DWARF and Seestar.
 */
object ScopeIdentity {
    enum class Kind { SEESTAR, DWARF, OTHER }

    data class Scope(val kind: Kind, val label: String)

    fun kindOf(text: String): Kind? {
        val t = text.lowercase()
        return when {
            "seestar" in t || Regex("""\bs[35]0\b""").containsMatchIn(t) || t == "s50" || t == "s30" -> Kind.SEESTAR
            "dwarf" in t -> Kind.DWARF
            else -> null
        }
    }

    /** [header] is the first sub's header when it was cheap to read, else null. */
    fun of(session: Session, header: FitsHeader? = null): Scope? {
        val fromFolder = FolderScheme.parse(session.path)?.scope?.takeIf { it.isNotBlank() }
        val fromHeader = header?.let { h -> (h.string("TELESCOP") ?: h.string("INSTRUME"))?.trim()?.takeIf { it.isNotBlank() } }
        val names = session.lightFrames.take(5).map { it.name }
        val fromNames = when {
            names.any { it.startsWith("Light_") && DwarfNames.parseFrame(it) != null } -> Kind.SEESTAR
            names.any { DwarfNames.parseFrame(it) != null } -> Kind.DWARF
            else -> null
        }
        val label = fromFolder ?: fromHeader ?: when (fromNames) { Kind.SEESTAR -> "Seestar"; Kind.DWARF -> "DWARF"; else -> null } ?: return null
        val kind = kindOf(label) ?: fromHeader?.let(::kindOf) ?: fromNames ?: Kind.OTHER
        return Scope(kind, label)
    }
}
