package app.fitsmate.core

import app.fitsmate.core.sky.DeepSky
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The lines of a picture's info box, from what the Library knows about its object: the name and
 * its friendly name ("M 42 · Orion Nebula"), what it is, the telescopes and nights, and the time
 * spent on it. The person can edit the lines before they are drawn.
 */
object PictureInfo {
    private val TYPES = mapOf(
        "G" to "Galaxy", "GPair" to "Galaxy pair", "GTrpl" to "Galaxy triplet", "GGroup" to "Galaxy group",
        "OCl" to "Open cluster", "GCl" to "Globular cluster", "PN" to "Planetary nebula", "Neb" to "Nebula",
        "Cl+N" to "Nebula and star cluster", "HII" to "Emission nebula", "EmN" to "Emission nebula",
        "RfN" to "Reflection nebula", "SNR" to "Supernova remnant", "*Ass" to "Stellar association", "DrkN" to "Dark nebula",
    )

    fun typeName(code: String): String? = TYPES[code]

    /** The friendly name people use ("Orion Nebula" for M 42, "Pleiades" for M 45), or null. */
    fun commonName(objectName: String): String? {
        val o = DeepSky.find(objectName) ?: return null
        return o.common.firstOrNull { !it.startsWith("Great ", true) } ?: o.common.firstOrNull()
    }

    /** "M 42 · Orion Nebula", else the folder's name. */
    fun title(objectName: String): String {
        val o = DeepSky.find(objectName) ?: return objectName
        return o.name + (commonName(objectName)?.let { " · $it" } ?: if (o.messier != null) " · ${o.id}" else "")
    }

    fun lines(t: LibraryTree.Target): List<String> {
        val out = ArrayList<String>()
        out += title(t.name)
        DeepSky.find(t.name)?.let { o -> typeName(o.type)?.let { out += it } }
        val nights = t.scopes.flatMap { it.nights }
        val dates = nights.mapNotNull { it.night }.distinct().sorted()
        val scopes = t.scopes.filter { it.subs > 0 }.map { it.name }
        val where = listOfNotNull(
            scopes.takeIf { it.isNotEmpty() }?.joinToString(", "),
            dates.takeIf { it.isNotEmpty() }?.let { nightsText(it) },
        )
        if (where.isNotEmpty()) out += where.joinToString(" · ")
        if (t.subs > 0) {
            val exposures = nights.flatMap { it.exposures }.distinct().sorted()
            val filters = nights.flatMap { it.filters }.distinct()
            out += listOfNotNull(
                "Integration " + LibraryTree.minutes(t.seconds),
                if (exposures.size == 1) "${t.subs} × ${seconds(exposures[0])}" else "${t.subs} subs",
                filters.takeIf { it.isNotEmpty() }?.joinToString("/")?.let { "Filter $it" },
            ).joinToString(" · ")
        }
        return out
    }

    private fun seconds(s: Double) = if (s == Math.floor(s)) "${s.toInt()} s" else "$s s"

    /** "7 Dec 2026", "3 nights, 30 Nov – 7 Dec 2026", "2 nights, 18 Nov 2025 – 30 Nov 2026". */
    fun nightsText(dates: List<LocalDate>): String {
        val day = DateTimeFormatter.ofPattern("d MMM", Locale.UK)
        val full = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)
        val a = dates.first(); val b = dates.last()
        if (dates.size == 1) return a.format(full)
        val range = if (a.year == b.year) a.format(day) + " – " + b.format(full) else a.format(full) + " – " + b.format(full)
        return "${dates.size} nights, $range"
    }
}
