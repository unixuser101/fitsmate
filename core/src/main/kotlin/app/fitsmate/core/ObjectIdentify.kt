package app.fitsmate.core

import app.fitsmate.core.sky.DeepSky
import app.fitsmate.core.sky.PlateSolver
import app.fitsmate.core.sky.formatDec
import app.fitsmate.core.sky.formatRa

/**
 * What a sub was a picture of, from its FITS header: the OBJECT the telescope wrote, else the
 * deep-sky object nearest where it pointed (RA/DEC, OBJCTRA/OBJCTDEC or a plate solution).
 * For folders named "unknown" (or anything else) to get a proper object name.
 */
object ObjectIdentify {
    /** [name] is the suggested object folder name, null when the header says nothing useful. */
    data class Guess(val name: String?, val why: String)

    private val VAGUE = Regex("""^(unknown|object|target|light|lights|none|null|untitled|new target|-+|\?+|\d+)$""", RegexOption.IGNORE_CASE)

    fun fromHeader(h: FitsHeader): Guess? {
        val written = h.string("OBJECT")?.trim()?.takeIf { it.isNotEmpty() && !VAGUE.matches(it) }
        val pointing = PlateSolver.hint(h)
        val near = pointing?.let { (ra, dec) -> DeepSky.nearest(ra, dec, 1.0) }
        val where = pointing?.let { (ra, dec) -> "RA ${formatRa(ra)}, Dec ${formatDec(dec)}" }
        if (written != null) {
            val known = DeepSky.find(written)
            val name = known?.name ?: written
            return Guess(name, "The telescope wrote OBJECT = $written" + (known?.let { " (${it.describe()})" } ?: "") + (where?.let { ", pointing at $it" } ?: "") + ".")
        }
        if (near != null) return Guess(near.name, "The subs point at $where: ${near.describe()}.")
        if (where != null) return Guess(null, "The subs point at $where, but there is no catalogue object within 1° of it.")
        return null
    }

    /**
     * What is in a plate-solved field centred on [ra], [dec] with corners [radius] degrees out: the
     * catalogue object nearest the centre, else the biggest well-known one in the field. [how] says
     * where the position came from ("SASpro plate solved x.fits").
     */
    fun fromSky(ra: Double, dec: Double, radius: Double, how: String): Guess {
        val where = "RA ${formatRa(ra)}, Dec ${formatDec(dec)}"
        val near = DeepSky.nearest(ra, dec, minOf(1.0, maxOf(radius / 2, 0.1)))
            ?: DeepSky.inField(ra, dec, radius).firstOrNull()
        return if (near != null) Guess(near.name, "$how: the field is centred on $where, on ${near.describe()}.")
        else Guess(null, "$how: the field is centred on $where, but no catalogue object is in it.")
    }

    /** The most common guess over several subs' headers, so one odd frame doesn't decide. */
    fun fromHeaders(headers: List<FitsHeader>): Guess? {
        val guesses = headers.mapNotNull(::fromHeader)
        val named = guesses.filter { it.name != null }
        return named.groupBy { it.name }.maxByOrNull { it.value.size }?.value?.first() ?: guesses.firstOrNull()
    }

    /**
     * Plate solves a sub or stack with no pointing ([app.fitsmate.core.sky.BlindSolver]) and names
     * what is in the field. For subs whose headers don't say where the telescope pointed. Slow:
     * seconds, more the first time.
     */
    fun fromImage(input: java.io.InputStream, log: (String) -> Unit = {}): Guess? {
        val im = Fits.readImage(input)
        val (w, h, planes) = app.fitsmate.core.stack.Stacker.debayer(im)
        val plane = if (planes.size == 1) planes[0] else FloatArray(w * h) { i -> planes.sumOf { it[i].toDouble() }.toFloat() / planes.size }
        // Superpixel debayer halves the size: twice the sensor's pixel scale.
        val scale = PlateSolver.sensorScale(im.header)?.times(if (im.bayer != null) 2.0 else 1.0)
        val s = app.fitsmate.core.sky.BlindSolver.solve(plane, w, h, scale, log) ?: return null
        val (ra, dec) = s.centre
        val where = "RA ${formatRa(ra)}, Dec ${formatDec(dec)}"
        val inField = s.objects.firstOrNull()
        if (inField != null) return Guess(inField.name, "Plate solved from the stars: the picture is centred on $where, with ${s.objects.take(4).joinToString("; ") { it.describe() }} in the field.")
        val near = DeepSky.nearest(ra, dec, 2.0)
        return Guess(near?.name, "Plate solved from the stars: the picture is centred on $where." +
            (near?.let { " No catalogue object is in the frame itself; the nearest is ${it.describe()}." } ?: " No catalogue object is near."))
    }
}
