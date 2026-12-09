package app.fitsmate.core.sky

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.cos
import kotlin.math.max

/**
 * Deeper Gaia DR3 stars for one field, downloaded when a stack is finished: down to [faintest]
 * (G = 16 by default) where the bundled catalogue stops at 12.5. They help a small field (a long
 * focal length, or a crop) plate solve, and give colour calibration many more stars, each with
 * Gaia's own colour (BP-RP) rather than Tycho's.
 *
 * Asks ESA's Gaia archive first, then the CDS VizieR copy of Gaia DR3; each field is kept in
 * [cacheDir], so stacking the same target again needs no internet. [fetch] posts a form to a URL
 * and returns the reply (tests replace it).
 */
class GaiaDownload(
    private val cacheDir: File,
    val faintest: Double = 16.0,
    private val fetch: (url: String, form: Map<String, String>) -> String = ::post,
) {
    /**
     * Stars within [radius] degrees of [ra], [dec], brightest first, at most [MAX_STARS]. Null when
     * neither archive answers (no internet): the caller then keeps to the bundled catalogue.
     */
    fun cone(ra: Double, dec: Double, radius: Double, log: (String) -> Unit = {}): List<StarCatalog.Star>? {
        val r = (kotlin.math.ceil(radius * 20) / 20).coerceIn(0.05, MAX_RADIUS)
        val key = "gaia_%.2f_%+.2f_%.2f_%.1f.csv".format(java.util.Locale.ROOT, ra, dec, r, faintest)
        val cached = File(cacheDir, key)
        if (cached.isFile) runCatching { return parse(cached.readText()).also { log("Gaia stars: ${it.size} for this field, from the download kept earlier.") } }
        for ((name, url, query) in listOf(
            Triple("ESA Gaia archive", ESA, "SELECT TOP $MAX_STARS ra, dec, pmra, pmdec, phot_g_mean_mag, bp_rp FROM gaiadr3.gaia_source " +
                "WHERE 1 = CONTAINS(POINT('ICRS', ra, dec), CIRCLE('ICRS', ${fmt(ra)}, ${fmt(dec)}, ${fmt(r)})) AND phot_g_mean_mag < ${fmt(faintest)} ORDER BY phot_g_mean_mag"),
            Triple("CDS VizieR", VIZIER, "SELECT TOP $MAX_STARS RA_ICRS AS ra, DE_ICRS AS dec, pmRA AS pmra, pmDE AS pmdec, Gmag AS phot_g_mean_mag, \"BP-RP\" AS bp_rp FROM \"I/355/gaiadr3\" " +
                "WHERE 1 = CONTAINS(POINT('ICRS', RA_ICRS, DE_ICRS), CIRCLE('ICRS', ${fmt(ra)}, ${fmt(dec)}, ${fmt(r)})) AND Gmag < ${fmt(faintest)} ORDER BY Gmag"),
        )) {
            val text = try {
                fetch(url, mapOf("REQUEST" to "doQuery", "LANG" to "ADQL", "FORMAT" to "csv", "QUERY" to query))
            } catch (e: Exception) {
                log("Gaia stars: $name did not answer (${e.message ?: e.javaClass.simpleName})."); continue
            }
            val stars = try { parse(text) } catch (e: Exception) { log("Gaia stars: $name sent something unreadable (${e.message})."); continue }
            runCatching { cacheDir.mkdirs(); File(cacheDir, "$key.part").apply { writeText(text) }.renameTo(cached) }
            log("Gaia stars: ${stars.size} to G ${fmt(faintest)} within %.2f° downloaded from $name.".format(r))
            return stars
        }
        return null
    }

    companion object {
        const val ESA = "https://gea.esac.esa.int/tap-server/tap/sync"
        const val VIZIER = "https://tapvizier.cds.unistra.fr/TAPVizieR/tap/sync"
        /** Most stars a field downloads: about 2 MB. */
        const val MAX_STARS = 30_000
        const val MAX_RADIUS = 3.0

        private fun fmt(v: Double) = "%.5f".format(java.util.Locale.ROOT, v)

        /** CSV with a header naming ra, dec, pmra, pmdec, phot_g_mean_mag and bp_rp (Gaia DR3, epoch 2016.0). */
        fun parse(csv: String): List<StarCatalog.Star> {
            val lines = csv.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (lines.isEmpty()) throw IOException("empty reply")
            val head = lines[0].split(',').map { it.trim().trim('"').lowercase() }
            fun col(n: String) = head.indexOf(n).also { if (it < 0) throw IOException("no column $n") }
            val cRa = col("ra"); val cDec = col("dec"); val cPmRa = col("pmra"); val cPmDec = col("pmdec"); val cG = col("phot_g_mean_mag"); val cC = col("bp_rp")
            val years = 2026.0 - 2016.0
            return lines.drop(1).mapNotNull { line ->
                val f = line.split(',').map { it.trim().trim('"') }
                if (f.size < head.size) return@mapNotNull null
                val ra = f[cRa].toDoubleOrNull() ?: return@mapNotNull null
                val dec = f[cDec].toDoubleOrNull() ?: return@mapNotNull null
                val g = f[cG].toDoubleOrNull() ?: return@mapNotNull null
                val pmRa = f[cPmRa].toDoubleOrNull() ?: 0.0; val pmDec = f[cPmDec].toDoubleOrNull() ?: 0.0
                val d = (dec + pmDec * years / 3.6e6).coerceIn(-90.0, 90.0)
                val r = ((ra + pmRa * years / 3.6e6 / max(cos(Math.toRadians(dec)), 1e-6)) % 360 + 360) % 360
                StarCatalog.Star(r, d, g, f[cC].toDoubleOrNull()?.let(::bvFromBpRp))
            }.sortedBy { it.mag }
        }

        /**
         * B-V from Gaia's BP-RP, through the star's temperature: Mucciarelli, Bellazzini & Massari
         * (2021) for dwarfs at solar metallicity, then Ballesteros (2012) backwards, the formula
         * colour calibration turns B-V into a temperature with.
         */
        fun bvFromBpRp(c: Double): Double {
            val x = c.coerceIn(-0.3, 3.5)
            val t = 5040 / (0.4929 + 0.5092 * x - 0.0353 * x * x)
            // 4600 (1/(a+1.7) + 1/(a+0.62)) = t with a = 0.92 B-V: k a² + (2.32 k - 9200) a + (1.054 k - 10672) = 0, k = t.
            val k = t
            val qb = 2.32 * k - 9200; val qc = 1.054 * k - 10672
            val a = (-qb + kotlin.math.sqrt(qb * qb - 4 * k * qc)) / (2 * k)
            return a / 0.92
        }

        /** Posts [form] to [url]; the reply as text. */
        fun post(url: String, form: Map<String, String>): String {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.requestMethod = "POST"; c.doOutput = true
                c.connectTimeout = 15_000; c.readTimeout = 90_000
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.setRequestProperty("User-Agent", "FitsMate")
                val body = form.entries.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }
                c.outputStream.use { it.write(body.toByteArray()) }
                if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
                return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } finally { c.disconnect() }
        }
    }
}
