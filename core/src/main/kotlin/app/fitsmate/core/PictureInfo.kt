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

    /** One detail the person can put in the info box. */
    data class Field(val key: String, val label: String, val value: String, val on: Boolean)

    /** The details offered, in order, with the ones on by default. */
    val KEYS = listOf("catalogue", "name", "type", "date", "location", "kit", "exposures", "integration", "gain", "software")
    val DEFAULT_ON = setOf("catalogue", "name", "type", "date", "location", "kit", "exposures", "integration")

    /**
     * The details for a picture of [t], taken from its newest stack's FITS header ([stack]) where it
     * has them, else from the Library. [location] is the place the person typed last time.
     */
    fun fields(t: LibraryTree.Target, stack: FitsHeader?, location: String, chosen: Set<String> = DEFAULT_ON): List<Field> {
        val o = DeepSky.find(t.name) ?: stack?.string("OBJECT")?.let { DeepSky.find(it) }
        val nights = t.scopes.flatMap { it.nights }
        val dates = nights.mapNotNull { it.night }.distinct().sorted().ifEmpty {
            listOfNotNull(stack?.string("DATE-OBS")?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() })
        }
        val catalogue = o?.let { listOfNotNull(it.name, it.id.takeIf { id -> it.messier != null && !id.startsWith("Mel") }).joinToString(" / ") } ?: t.name
        val subs = stack?.double("STACKCNT")?.toInt() ?: t.subs
        val totalSec = stack?.double("EXPTIME") ?: t.seconds
        val subExp = stack?.double("SUBEXP") ?: nights.flatMap { it.exposures }.distinct().singleOrNull() ?: if (subs > 0 && totalSec > 0) totalSec / subs else null
        val scope = stack?.let { (it.string("TELESCOP") ?: it.string("INSTRUME"))?.trim() } ?: t.scopes.filter { it.subs > 0 }.joinToString(", ") { it.name }
        val filter = stack?.string("FILTER")?.trim()?.takeIf { it.isNotEmpty() } ?: nights.flatMap { it.filters }.distinct().joinToString("/").takeIf { it.isNotEmpty() }
        val focal = stack?.double("FOCALLEN")?.takeIf { it > 0 }?.let { "${it.toInt()} mm" }
        val kit = listOfNotNull(scope.takeIf { it.isNotBlank() }, focal, filter?.let { "$it filter" }).joinToString(" · ")
        val site = location.trim().ifEmpty {
            val lat = stack?.double("SITELAT"); val lon = stack?.double("SITELONG")
            if (lat != null && lon != null) "%.2f° %s, %.2f° %s".format(Math.abs(lat), if (lat >= 0) "N" else "S", Math.abs(lon), if (lon >= 0) "E" else "W") else ""
        }
        val values = linkedMapOf(
            "catalogue" to ("Catalogue number" to catalogue),
            "name" to ("Object name" to (commonName(t.name) ?: "")),
            "type" to ("Object type" to (o?.let { typeName(it.type) } ?: "")),
            "date" to ("Date" to (dates.takeIf { it.isNotEmpty() }?.let { nightsText(it) } ?: "")),
            "location" to ("Location" to site),
            "kit" to ("Kit used" to kit),
            "exposures" to ("Exposures" to (if (subs > 0) "$subs × " + (subExp?.let { seconds(Math.round(it * 10) / 10.0) } ?: "") else "").trim().removeSuffix("×").trim()),
            "integration" to ("Total integration" to (if (totalSec > 0) LibraryTree.minutes(totalSec) else "")),
            "gain" to ("Gain" to (stack?.double("GAIN")?.let { "Gain ${it.toInt()}" } ?: "")),
            "software" to ("Processing" to "Stacked in FitsMate"),
        )
        return KEYS.map { k -> val (label, v) = values.getValue(k); Field(k, label, v, k in chosen) }
    }

    /** The info box's lines from the chosen [fields]: the title, then the details grouped. */
    fun compose(fields: List<Field>): List<String> {
        val on = fields.filter { it.on && it.value.isNotBlank() }.associate { it.key to it.value.trim() }
        fun join(vararg k: String) = k.mapNotNull { on[it] }.joinToString(" · ").takeIf { it.isNotEmpty() }
        return listOfNotNull(
            join("catalogue", "name"), join("type"), join("date", "location"), join("kit"),
            join("exposures", "integration", "gain"), join("software"),
        )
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
