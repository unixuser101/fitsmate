package app.fitsmate.desktop

import app.fitsmate.core.ScopeIdentity
import org.json.JSONArray
import org.json.JSONObject
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import java.util.Locale

/** What a piece of kit is, for grouping the kit list and picking its little picture. */
enum class KitKind(val label: String, val plural: String) {
    SMART_SCOPE("Smart telescope", "Smart telescopes"),
    TELESCOPE("Telescope", "Telescopes"),
    CAMERA("Camera", "Cameras"),
    MOUNT("Mount", "Mounts"),
    FILTER("Filter", "Filters"),
    GUIDING("Guiding", "Guiding"),
    ACCESSORY("Accessory", "Accessories"),
    SOFTWARE("Software", "Software"),
}

/** One line of the kit list: "DWARF 3", "Optolong L-eXtreme 2\"", "SASpro". */
data class KitItem(val kind: KitKind, val name: String, val notes: String = "") {
    /** For a smart telescope, which drawing to use (DWARF, Seestar or a plain refractor). */
    val scopeKind: ScopeIdentity.Kind get() = ScopeIdentity.kindOf(name) ?: ScopeIdentity.Kind.OTHER
}

/** How exactly the map in the gallery shows where you observe from. */
enum class MapDetail(val label: String, val decimals: Int, val zoom: Int) {
    EXACT("Exact spot", 4, 13),
    KM("Within about 1 km", 2, 11),
    TOWN("Within about 10 km", 1, 9),
}

/**
 * The astronomer behind the pictures: shown on the Profile page and in the About part of the
 * web gallery. The photo is kept beside it as `profile-photo.jpg`.
 */
data class Profile(
    val name: String = "",
    /** One line under the name: "Backyard astrophotographer in Kent". */
    val headline: String = "",
    val bio: String = "",
    /** The place in words: "Canterbury, England". */
    val place: String = "",
    val lat: Double? = null,
    val lon: Double? = null,
    val showMap: Boolean = false,
    val mapDetail: MapDetail = MapDetail.TOWN,
    val website: String = "",
    val astrobin: String = "",
    val instagram: String = "",
    val kit: List<KitItem> = emptyList(),
) {
    val isEmpty: Boolean get() = name.isBlank() && bio.isBlank() && kit.isEmpty() && headline.isBlank()
    val hasLocation: Boolean get() = lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0

    /** The latitude and longitude, rounded to [mapDetail] so the gallery doesn't give away more than you chose. */
    fun shownLatLon(): Pair<Double, Double>? {
        if (!hasLocation) return null
        val k = Math.pow(10.0, mapDetail.decimals.toDouble())
        return Math.round(lat!! * k) / k to Math.round(lon!! * k) / k
    }

    /** Kit grouped by kind, in [KitKind] order, blank names left out. */
    fun kitGroups(): List<Pair<KitKind, List<KitItem>>> =
        KitKind.entries.mapNotNull { k -> kit.filter { it.kind == k && it.name.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { k to it } }

    fun json(): JSONObject = JSONObject().put("version", 1).put("name", name).put("headline", headline).put("bio", bio)
        .put("place", place).put("lat", lat ?: JSONObject.NULL).put("lon", lon ?: JSONObject.NULL)
        .put("showMap", showMap).put("mapDetail", mapDetail.name)
        .put("website", website).put("astrobin", astrobin).put("instagram", instagram)
        .put("kit", JSONArray(kit.map { JSONObject().put("kind", it.kind.name).put("name", it.name).put("notes", it.notes) }))

    companion object {
        fun from(j: JSONObject): Profile {
            fun d(k: String) = if (j.isNull(k)) null else j.optDouble(k).takeIf { !it.isNaN() }
            val ks = j.optJSONArray("kit") ?: JSONArray()
            return Profile(
                name = j.optString("name"), headline = j.optString("headline"), bio = j.optString("bio"),
                place = j.optString("place"), lat = d("lat"), lon = d("lon"),
                showMap = j.optBoolean("showMap", false),
                mapDetail = runCatching { MapDetail.valueOf(j.optString("mapDetail")) }.getOrDefault(MapDetail.TOWN),
                website = j.optString("website"), astrobin = j.optString("astrobin"), instagram = j.optString("instagram"),
                kit = (0 until ks.length()).map { ks.getJSONObject(it) }.map { o ->
                    KitItem(runCatching { KitKind.valueOf(o.optString("kind")) }.getOrDefault(KitKind.ACCESSORY), o.optString("name"), o.optString("notes"))
                },
            )
        }

        fun load(f: File): Profile = runCatching { from(JSONObject(f.readText())) }.getOrDefault(Profile())

        fun save(f: File, p: Profile) {
            f.parentFile?.mkdirs()
            val part = File(f.parentFile, f.name + ".part")
            part.writeText(p.json().toString(2))
            if (f.exists()) f.delete()
            if (!part.renameTo(f)) throw IOException("Could not save ${f.name}")
        }

        /**
         * "51.28, 1.08", "51.28 N 1.08 E", "51°16'N 1°05'E" or a map link with @lat,lon → the two numbers.
         * Null when it doesn't read as a place.
         */
        fun parseLatLon(text: String): Pair<Double, Double>? {
            val t = text.trim()
            Regex("""@(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)""").find(t)?.let { m -> return check(m.groupValues[1].toDouble(), m.groupValues[2].toDouble()) }
            Regex("""[?&](?:mlat|lat)=(-?\d+(?:\.\d+)?)&(?:mlon|lon)=(-?\d+(?:\.\d+)?)""").find(t)?.let { m -> return check(m.groupValues[1].toDouble(), m.groupValues[2].toDouble()) }
            // Degrees, optional minutes and seconds, optional hemisphere letter.
            val part = """(-?\d+(?:\.\d+)?)\s*°?\s*(?:(\d+(?:\.\d+)?)\s*['′]\s*)?(?:(\d+(?:\.\d+)?)\s*(?:"|″|'')\s*)?([NSEWnsew])?"""
            val m = Regex("""^\s*$part\s*[,;\s]\s*$part\s*$""").find(t) ?: return null
            val g = m.groupValues
            fun value(i: Int): Double {
                var v = Math.abs(g[i].toDouble()) + (g[i + 1].toDoubleOrNull() ?: 0.0) / 60 + (g[i + 2].toDoubleOrNull() ?: 0.0) / 3600
                if (g[i].startsWith("-") || g[i + 3].uppercase() in setOf("S", "W")) v = -v
                return v
            }
            return check(value(1), value(5))
        }

        private fun check(lat: Double, lon: Double) = (lat to lon).takeIf { lat in -90.0..90.0 && lon in -180.0..180.0 }

        fun formatLatLon(lat: Double, lon: Double, decimals: Int = 4): String =
            "%.${decimals}f° %s, %.${decimals}f° %s".format(Locale.UK, Math.abs(lat), if (lat >= 0) "N" else "S", Math.abs(lon), if (lon >= 0) "E" else "W")

        /** A chosen photo as a square, centred, at most [size] pixels: what the profile keeps. */
        fun squarePhoto(src: BufferedImage, size: Int = 800): BufferedImage {
            val side = minOf(src.width, src.height)
            val x = (src.width - side) / 2; val y = (src.height - side) / 3
            val n = minOf(size, side)
            val out = BufferedImage(n, n, BufferedImage.TYPE_INT_RGB)
            out.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                drawImage(src, 0, 0, n, n, x, y, x + side, y + side, null); dispose()
            }
            return out
        }
    }
}
