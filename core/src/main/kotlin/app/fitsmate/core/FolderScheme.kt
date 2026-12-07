package app.fitsmate.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The folder layout FitsMate recommends for copies on a PC or drive:
 *
 *     Target\Scope\YYYY-MM-DD\lights   (darks, flats beside lights)
 *     e.g. M31\S50\2026-12-02\lights and M31\DwarfMini\2026-12-03\lights
 *
 * The date is the evening the night started. Nights and scopes of one target then group together.
 */
object FolderScheme {
    const val EXAMPLE = "M31\\S50\\2026-12-02\\lights"
    const val HELP = "Tip: keep your subs as Target\\Scope\\Date\\lights, with darks and flats folders beside lights. " +
        "For example M31\\S50\\2026-12-02\\lights and M31\\DwarfMini\\2026-12-03\\lights (02-12-2026 works too). " +
        "FitsMate then groups every night and scope of a target, and can stack them together."

    data class Parts(val target: String, val scope: String?, val night: LocalDate?, val kind: String)

    private val YMD = Regex("""^(\d{4})[-_. ]?(\d{1,2})[-_. ]?(\d{1,2})$""")
    private val DMY = Regex("""^(\d{1,2})[-_. ](\d{1,2})[-_. ](\d{4})$""")
    private val DMY8 = Regex("""^(\d{2})(\d{2})(\d{4})$""")

    /**
     * A folder name as a date: year first (2026-12-02, 2026_12_02, 2026.12.02, 20261202) or day
     * first (02-12-2026, 02.12.2026, 02122026). Day first is read as day-month, as in Spain and
     * the UK; if that's impossible (13-25 has no month 25) it is read as month-day.
     */
    fun parseDate(name: String): LocalDate? {
        val n = name.trim()
        fun date(y: Int, m: Int, d: Int) = runCatching { LocalDate.of(y, m, d) }.getOrNull()
        YMD.matchEntire(n)?.let { m -> val (y, mo, d) = m.destructured; if (y.toInt() in 1990..2100) date(y.toInt(), mo.toInt(), d.toInt())?.let { return it } }
        (DMY.matchEntire(n) ?: DMY8.matchEntire(n))?.let { m ->
            val (a, b, y) = m.destructured
            return date(y.toInt(), b.toInt(), a.toInt()) ?: date(y.toInt(), a.toInt(), b.toInt())
        }
        return null
    }
    private val KIND = Regex("""^(lights?|darks?|flats?|bias(es)?|subs?)$""", RegexOption.IGNORE_CASE)

    /** Reads Target/Scope/Date/kind (or Target/Date/kind, or Target/Scope/Date) from a path. */
    fun parse(path: String): Parts? {
        val p = path.trim('/').split('/').filter { it.isNotBlank() }.toMutableList()
        var kind = "lights"
        if (p.isNotEmpty() && KIND.matches(p.last())) {
            kind = p.removeAt(p.lastIndex).lowercase().let { if (it.startsWith("sub") || it.startsWith("light")) "lights" else it.trimEnd('s') + "s" }
        }
        if (p.isEmpty()) return null
        val night = parseDate(p.last()) ?: return null
        p.removeAt(p.lastIndex)
        return when {
            p.size >= 2 -> Parts(p[p.size - 2], p.last(), night, kind)
            p.size == 1 -> Parts(p[0], null, night, kind)
            else -> null
        }
    }

    /** The night a capture belongs to: before noon counts as the previous evening. */
    fun nightOf(t: LocalDateTime): LocalDate = t.minusHours(12).toLocalDate()

    fun clean(name: String): String = name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().trimEnd('.').ifEmpty { "Unknown" }

    /** Folders for a file: Target/Scope/Date[/kind]. */
    fun folders(target: String, scope: String, night: LocalDate?, kind: String?): List<String> =
        listOfNotNull(clean(target), clean(scope), night?.format(DateTimeFormatter.ISO_LOCAL_DATE) ?: "undated", kind)
}
