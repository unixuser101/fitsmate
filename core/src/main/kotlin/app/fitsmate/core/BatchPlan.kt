package app.fitsmate.core

/**
 * Turns the light sets of an archive into batch stacking groups, one per target and kind of
 * filter. Built for archives that grew by hand:
 *
 * - A sub that appears in more than one folder (same file name and size) is used once.
 * - Broadband subs (Seestar IRCUT, DWARF Astro) and dual-band subs (Seestar LP, DWARF duo-band)
 *   are stacked apart, even from one folder. Sub lengths and scopes are not split: the stacker
 *   matches their brightness, so every night and scope of a target still goes into one stack.
 * - Groups with fewer than two subs are dropped.
 *
 * Sets keep their path, so dark matching, quality checks and saving work as for a whole folder.
 */
object BatchPlan {
    data class Group(val target: String, val filter: String?, val sets: List<Session>) {
        val subs: Int get() = sets.sumOf { it.lightFrames.size }
        val label: String get() = filter ?: ""
    }

    /** "dual-band" for light-pollution / duo-band filters, else "broadband"; null when unknown. */
    fun filterClass(filter: String?): String? {
        val f = filter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return if (f == "lp" || "duo" in f || "dual" in f || f == "ir_2" || "nbz" in f || "l-e" in f || "l-pro" in f || "narrow" in f) "dual-band" else "broadband"
    }

    data class Plan(val groups: List<Group>, val duplicateSubs: Int)


    /** [targetKey] decides which sets are the same target (e.g. "M 31" and "M31"). */
    fun plan(sessions: List<Session>, targetKey: (Session) -> String): Plan {
        val seen = HashSet<String>()
        var duplicates = 0
        val pieces = ArrayList<Pair<Session, String?>>()
        for (s in sessions.filter { it.kind == SessionKind.ASTRO }.sortedBy { it.path }) {
            val lights = s.lightFrames
            if (lights.isEmpty()) continue
            val unique = lights.filter { seen.add(it.name.lowercase() + "|" + it.size) }
            duplicates += lights.size - unique.size
            if (unique.isEmpty()) continue
            val others = s.files - lights.toSet()
            val byCapture = unique.groupBy { f -> filterClass(DwarfNames.parseFrame(f.name)?.filter) }
            for ((c, files) in byCapture) pieces += s.copy(files = others + files) to c
        }
        val groups = pieces.groupBy { (s, c) -> targetKey(s) to c }.values.map { list ->
            Group(list.first().first.title, list.first().second, list.map { it.first })
        }.filter { it.subs >= 2 }
        return Plan(groups.sortedWith(compareBy({ it.target.lowercase() }, { it.filter ?: "" })), duplicates)
    }
}
