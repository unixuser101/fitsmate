package app.fitsmate.core

/**
 * Finds the flats and bias that belong to a set of lights. Flats depend on the optics (dust,
 * vignetting) and the filter, so they are only taken from the set's own night:
 *
 * - the set's folder (DWARF keeps `flat_…_ir_1.fits` loose among the lights),
 * - a folder inside it (`Flats`, `Bias`),
 * - a folder beside it (`lights`, `flats` and `bias` under one date in the Star Archive),
 * - or the folder above it.
 *
 * A file is a flat when DWARF names it `flat_…`, or when it sits in a folder called `flat(s)`;
 * the same for bias (`bias_…`, `bias`, `offset(s)`). DWARF flats name their filter (`ir_1` is
 * Astro, `ir_2` duo-band, `ir_0` VIS); only the flats for the lights' filter are used, and
 * flats with no filter in their name fit any.
 */
object FlatMatcher {
    data class Match(val flats: List<RemoteEntry>, val bias: RemoteEntry?) {
        fun describe(): String = (if (flats.size == 1) flats[0].name else "${flats.size} flats") + (bias?.let { " + bias ${it.name}" } ?: "")
    }

    private val FLAT_DIRS = setOf("flat", "flats", "flatfield", "flatfields")
    private val BIAS_DIRS = setOf("bias", "biases", "offset", "offsets")

    private fun dirOf(path: String) = path.substringBeforeLast('/', "")
    private fun folderName(path: String) = dirOf(path).substringAfterLast('/').lowercase()

    fun isFlat(e: RemoteEntry): Boolean = fileKindOf(e.name) == FileKind.FITS &&
        (DwarfNames.parseCalibration(e.name)?.type == "flat" || folderName(e.path) in FLAT_DIRS)

    fun isBias(e: RemoteEntry): Boolean = fileKindOf(e.name) == FileKind.FITS &&
        (DwarfNames.parseCalibration(e.name)?.type == "bias" || folderName(e.path) in BIAS_DIRS)

    /** DWARF filter number for a light's filter name, as in `flat_…_ir_1`; null when unknown. */
    fun irOf(filter: String?): String? {
        val f = filter?.trim()?.lowercase() ?: return null
        return when {
            f.startsWith("ir_") -> f
            f == "vis" -> "ir_0"
            f == "astro" -> "ir_1"
            "duo" in f || "dual" in f -> "ir_2"
            else -> null
        }
    }

    /** How close [dir] is to the lights' folder [home]: 0 same, 1 inside, 2 beside, 3 above; null otherwise. */
    fun distance(home: String, dir: String): Int? {
        val parent = dirOf(home)
        return when {
            dir == home -> 0
            dirOf(dir) == home -> 1
            home.isNotEmpty() && dirOf(dir) == parent -> 2
            home.isNotEmpty() && dir == parent -> 3
            else -> null
        }
    }

    /** Flats and bias for [session], chosen from [files] (every file the scan found). Null when there are no flats. */
    fun match(session: Session, files: List<RemoteEntry>): Match? {
        val home = session.path.trimEnd('/')
        val filters = session.lightFrames.mapNotNull { DwarfNames.parseFrame(it.name)?.filter }.distinct()
        val ir = filters.singleOrNull()?.let(::irOf)
        val lens = session.info.lens
        val cam = when (lens) { Lens.TELE -> "/cam_0"; Lens.WIDE -> "/cam_1"; null -> null }
        fun near(e: RemoteEntry) = distance(home, dirOf(e.path))
        fun tag(e: RemoteEntry) = DwarfNames.parseCalibration(e.name)?.filter
        val nearby = files.filter { isFlat(it) && near(it) != null }
        // Flats for the lights' filter, or with no filter named. With the lights' filter unknown,
        // flats for several filters can't be told apart, so none of those are used.
        val flats = (if (ir != null) nearby.filter { tag(it) == null || tag(it) == ir }
            else nearby.filter { tag(it) == null }.ifEmpty { nearby.takeIf { n -> n.mapNotNull(::tag).distinct().size <= 1 } ?: emptyList() })
            .let { list -> if (cam != null && list.any { cam in it.path }) list.filter { cam in it.path } else list }
        if (flats.isEmpty()) return null
        // Only the closest folder's flats: one night's set, not two.
        val best = flats.minOf { near(it)!! }
        val chosenDir = flats.filter { near(it) == best }.groupBy { dirOf(it.path) }.maxBy { it.value.size }
        val chosen = chosenDir.value.sortedBy { it.name }
        // Bias: closest to the flats' own folder or to the lights; DWARF's bias at the flats' gain.
        val flatGain = DwarfNames.parseCalibration(chosen[0].name)?.gain
        val bias = files.filter { isBias(it) }
            .mapNotNull { e -> listOfNotNull(near(e), distance(chosenDir.key, dirOf(e.path))).minOrNull()?.let { e to it } }
            .sortedWith(compareBy<Pair<RemoteEntry, Int>> { it.second }.thenBy { (e, _) -> if (flatGain != null && DwarfNames.parseCalibration(e.name)?.gain == flatGain) 0 else 1 })
            .firstOrNull()?.first
        return Match(chosen, bias)
    }
}
