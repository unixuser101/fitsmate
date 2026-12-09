package app.fitsmate.core.sky

import java.io.DataInputStream
import java.io.IOException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private fun rad(d: Double) = d * PI / 180
private fun deg(r: Double) = r * 180 / PI

/** Angle between two sky positions, in degrees. */
fun separation(ra1: Double, dec1: Double, ra2: Double, dec2: Double): Double {
    val c = sin(rad(dec1)) * sin(rad(dec2)) + cos(rad(dec1)) * cos(rad(dec2)) * cos(rad(ra1 - ra2))
    return deg(acos(c.coerceIn(-1.0, 1.0)))
}

/** Gnomonic (tangent-plane) projection around [ra0], [dec0]: standard coordinates in degrees, east to +xi. */
class Tangent(val ra0: Double, val dec0: Double) {
    /** (xi, eta) in degrees, or null for the far hemisphere. */
    fun project(ra: Double, dec: Double): Pair<Double, Double>? {
        val d = rad(ra - ra0)
        val cosc = sin(rad(dec0)) * sin(rad(dec)) + cos(rad(dec0)) * cos(rad(dec)) * cos(d)
        if (cosc <= 0.1) return null
        val xi = cos(rad(dec)) * sin(d) / cosc
        val eta = (cos(rad(dec0)) * sin(rad(dec)) - sin(rad(dec0)) * cos(rad(dec)) * cos(d)) / cosc
        return deg(xi) to deg(eta)
    }

    fun unproject(xiDeg: Double, etaDeg: Double): Pair<Double, Double> {
        val xi = rad(xiDeg); val eta = rad(etaDeg)
        val d0 = rad(dec0)
        val den = cos(d0) - eta * sin(d0)
        val ra = ra0 + deg(atan2(xi, den))
        val dec = deg(atan2(sin(d0) + eta * cos(d0), sqrt(xi * xi + den * den)))
        return ((ra % 360 + 360) % 360) to dec
    }
}

/**
 * The plate-solving star catalogue bundled with FitsMate: Gaia DR3 to magnitude 10 (with
 * Hipparcos 2 for the brightest), and Tycho-2 (from AT-HYG) on to V = 12.5 for the sparse fields
 * of small telescopes: about 2.4 million stars, sorted by declination. See tools/make_star_catalog.py.
 */
object StarCatalog {
    /** A catalogue star: position (epoch 2026.0), Gaia G magnitude, and B-V colour (null when unknown). */
    class Star(val ra: Double, val dec: Double, val mag: Double, val bv: Double? = null)

    /** The records as stored, read in place: version 3 packs a star in 8 bytes. */
    private class Data(val bytes: ByteArray, val version: Int, val n: Int) {
        private val size = when (version) { 1 -> 9; 2 -> 10; else -> 8 }
        private fun int(o: Int) = (bytes[o].toInt() shl 24) or ((bytes[o + 1].toInt() and 0xFF) shl 16) or ((bytes[o + 2].toInt() and 0xFF) shl 8) or (bytes[o + 3].toInt() and 0xFF)
        private fun u24(o: Int) = ((bytes[o].toInt() and 0xFF) shl 16) or ((bytes[o + 1].toInt() and 0xFF) shl 8) or (bytes[o + 2].toInt() and 0xFF)
        private fun at(i: Int) = 12 + i * size
        fun ra(i: Int): Double = if (version < 3) int(at(i)) / 1e6 else u24(at(i)) * (360.0 / (1 shl 24))
        fun dec(i: Int): Double = if (version < 3) int(at(i) + 4) / 1e6 else u24(at(i) + 3) * (180.0 / (1 shl 24)) - 90
        fun mag(i: Int): Double = (bytes[at(i) + (if (version < 3) 8 else 6)].toInt() and 0xFF) / 10.0 - 2
        fun bv(i: Int): Double? {
            if (version < 2) return null
            val c = bytes[at(i) + (if (version == 2) 9 else 7)].toInt() and 0xFF
            return if (c == 255) null else c / 50.0 - 0.5
        }
    }

    private val data: Data by lazy {
        val input = StarCatalog::class.java.getResourceAsStream("/stars.bin") ?: throw IOException("Star catalogue missing")
        val bytes = input.use { it.readBytes() }
        if (bytes.size < 12 || String(bytes, 0, 4, Charsets.US_ASCII) != "FMST") throw IOException("Not a FitsMate star catalogue")
        // Version 1: position and magnitude; 2 adds B-V; 3 packs positions in 24 bits.
        val head = DataInputStream(bytes.inputStream(4, 8))
        val version = head.readInt(); val n = head.readInt()
        Data(bytes, version, n)
    }

    /** The brightest [perCell] stars in each cell about [spacing] degrees square, over the whole sky: an even spread for star-pattern indexes. */
    fun spread(spacing: Double, perCell: Int): List<Star> {
        val d = data
        val out = ArrayList<Star>()
        var band = Int.MIN_VALUE
        var best = Array(0) { IntArray(0) }
        var width = 1.0
        fun flush() { for (cell in best) for (i in cell) if (i >= 0) out += Star(d.ra(i), d.dec(i), d.mag(i), d.bv(i)) }
        for (i in 0 until d.n) {
            val dec = d.dec(i)
            val b = kotlin.math.floor((dec + 90) / spacing).toInt()
            if (b != band) {
                flush()
                band = b
                val mid = (b + 0.5) * spacing - 90
                width = spacing / kotlin.math.max(0.02, kotlin.math.cos(Math.toRadians(mid.coerceIn(-89.99, 89.99))))
                val bins = kotlin.math.ceil(360 / width).toInt().coerceAtLeast(1)
                best = Array(bins) { IntArray(perCell) { -1 } }
            }
            val cell = best[(d.ra(i) / width).toInt().coerceIn(0, best.size - 1)]
            val m = d.mag(i)
            // Keep the brightest: replace the faintest kept (or an empty slot).
            var slot = -1; var worst = -1e9
            for (k in cell.indices) { val v = if (cell[k] < 0) 1e9 else d.mag(cell[k]); if (v > worst) { worst = v; slot = k } }
            if (m < worst) cell[slot] = i
        }
        flush()
        return out
    }

    /** Stars within [radius] degrees of [ra], [dec], brightest first. */
    fun cone(ra: Double, dec: Double, radius: Double): List<Star> {
        val d = data
        val lo = dec - radius; val hi = dec + radius
        // First star at or above [lo].
        var a = 0; var b = d.n
        while (a < b) { val m = (a + b) ushr 1; if (d.dec(m) < lo) a = m + 1 else b = m }
        val out = ArrayList<Star>()
        var i = a
        while (i < d.n) {
            val sd = d.dec(i)
            if (sd > hi) break
            val sr = d.ra(i)
            if (separation(ra, dec, sr, sd) <= radius) out += Star(sr, sd, d.mag(i), d.bv(i))
            i++
        }
        return out.sortedBy { it.mag }
    }
}

/**
 * Deep-sky objects for naming a field: every Messier and Caldwell object and the larger or brighter
 * NGC and IC objects, from OpenNGC (CC BY-SA 4.0). See tools/make_deep_sky.py.
 */
object DeepSky {
    data class Obj(val id: String, val type: String, val ra: Double, val dec: Double, val sizeArcmin: Double, val messier: Int?, val caldwell: Int?, val common: List<String>) {
        /** The name astrophotographers use: Messier first, then NGC/IC (a Caldwell object by its NGC/IC number). */
        val name: String get() = messier?.let { "M $it" } ?: id
        /** Every name it goes by, for matching folder and file names. */
        val names: List<String> get() = listOfNotNull(messier?.let { "M $it" }, id, caldwell?.let { "C $it" }) + common
        /** "M 31 (Andromeda Galaxy)", "NGC 7023 (Iris Nebula)", "NGC 7331". */
        fun describe(): String = name + ((common.firstOrNull() ?: id.takeIf { messier != null })?.let { " ($it)" } ?: "")
    }

    val all: List<Obj> by lazy {
        val input = DeepSky::class.java.getResourceAsStream("/deepsky.tsv") ?: throw IOException("Deep-sky catalogue missing")
        input.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.filter { !it.startsWith("#") }.drop(1).mapNotNull { line ->
                val c = line.split('\t')
                if (c.size < 7) return@mapNotNull null
                Obj(c[0], c[1], c[2].toDouble(), c[3].toDouble(), c[4].toDoubleOrNull() ?: 0.0, c[5].toIntOrNull(), c[6].toIntOrNull(),
                    c.getOrElse(7) { "" }.split(',').map { it.trim() }.filter { it.isNotEmpty() })
            }.toList()
        }
    }

    /** "M31", "m 31", "NGC0224", "ngc 224", "C4", "Caldwell 4", "Sh2-142"… to one key. */
    fun key(name: String): String {
        val s = name.trim().lowercase().replace('_', ' ').replace(Regex("\\s+"), " ")
        Regex("^(m|messier) ?0*(\\d+)$").find(s)?.let { return "m${it.groupValues[2]}" }
        Regex("^(ngc|ic) ?0*(\\d+)([a-z]?)$").find(s)?.let { return it.groupValues[1] + it.groupValues[2] + it.groupValues[3] }
        Regex("^(c|caldwell) ?0*(\\d+)$").find(s)?.let { return "c${it.groupValues[2]}" }
        return s.replace(" ", "").replace("'", "").replace("’", "")
    }

    private val byKey: Map<String, Obj> by lazy {
        val m = HashMap<String, Obj>()
        // Larger objects first, so a shared common name goes to the one people mean.
        for (o in all.sortedByDescending { it.sizeArcmin }) for (n in o.names) m.putIfAbsent(key(n), o)
        m
    }

    /** The object a name refers to (any of its names), or null. */
    fun find(name: String): Obj? = byKey[key(name)]

    /** The usual name for [name] ("C 4" is "NGC 7023", "NGC 224" is "M 31"); null when unknown. */
    fun canonical(name: String): String? = find(name)?.name

    /**
     * Objects in a field centred on [ra], [dec] with [radius] degrees to its corners: the ones whose
     * centre is inside it, the largest and best known first.
     */
    fun inField(ra: Double, dec: Double, radius: Double): List<Obj> =
        all.filter { abs(it.dec - dec) <= radius + 1 && separation(ra, dec, it.ra, it.dec) <= radius }
            .sortedWith(compareBy<Obj> { if (it.messier != null) 0 else if (it.caldwell != null) 1 else 2 }.thenByDescending { it.sizeArcmin })

    /** The object nearest [ra], [dec] within [maxDistance] degrees, weighing big objects as nearer. */
    fun nearest(ra: Double, dec: Double, maxDistance: Double): Obj? =
        all.filter { abs(it.dec - dec) <= maxDistance + 1 }
            .map { it to separation(ra, dec, it.ra, it.dec) }
            .filter { (o, d) -> d <= maxDistance + o.sizeArcmin / 120 }
            .minByOrNull { (o, d) -> d - o.sizeArcmin / 120 + (if (o.messier != null || o.caldwell != null) -0.05 else 0.0) }?.first
}

/** Angle in degrees as RA "00h42m44s". */
fun formatRa(ra: Double): String {
    val t = ((ra / 15) % 24 + 24) % 24
    val h = t.toInt(); val m = ((t - h) * 60).toInt(); val s = ((t - h) * 3600 - m * 60).toInt()
    return "%02dh%02dm%02ds".format(h, m, s)
}

/** Angle in degrees as Dec "+41°16′". */
fun formatDec(dec: Double): String {
    val a = abs(dec); val d = a.toInt(); val m = ((a - d) * 60).toInt()
    return (if (dec < 0) "−" else "+") + "%02d°%02d′".format(d, m)
}

