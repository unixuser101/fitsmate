package app.fitsmate.core

/**
 * Turns the light sets of an archive into batch stacking groups, one per target, filter and
 * sub length. Built for archives that grew by hand:
 *
 * - A sub that appears in more than one folder (same file name and size) is used once.
 * - A folder that mixes filters (IRCUT and LP) or sub lengths (10 s and 20 s) is split, so each
 *   stack is made of like subs.
 * - Groups with fewer than two subs are dropped.
 *
 * Sets keep their path, so dark matching, quality checks and saving work as for a whole folder.
 */
object BatchPlan {
    data class Group(val target: String, val filter: String?, val exposureSeconds: Double?, val sets: List<Session>) {
        val subs: Int get() = sets.sumOf { it.lightFrames.size }
        val label: String get() = listOfNotNull(filter, exposureSeconds?.let { if (it == Math.floor(it)) "${it.toInt()}s" else "${it}s" }).joinToString(" ")
    }

    data class Plan(val groups: List<Group>, val duplicateSubs: Int)

    private data class Capture(val filter: String?, val exposure: Double?)

    /** [targetKey] decides which sets are the same target (e.g. "M 31" and "M31"). */
    fun plan(sessions: List<Session>, targetKey: (Session) -> String): Plan {
        val seen = HashSet<String>()
        var duplicates = 0
        val pieces = ArrayList<Pair<Session, Capture>>()
        for (s in sessions.filter { it.kind == SessionKind.ASTRO }.sortedBy { it.path }) {
            val lights = s.lightFrames
            if (lights.isEmpty()) continue
            val unique = lights.filter { seen.add(it.name.lowercase() + "|" + it.size) }
            duplicates += lights.size - unique.size
            if (unique.isEmpty()) continue
            val others = s.files - lights.toSet()
            val byCapture = unique.groupBy { f ->
                DwarfNames.parseFrame(f.name)?.let { Capture(it.filter.uppercase(), it.exposureSeconds) } ?: Capture(null, null)
            }
            for ((c, files) in byCapture) pieces += s.copy(files = others + files) to c
        }
        val groups = pieces.groupBy { (s, c) -> targetKey(s) to c }.values.map { list ->
            val c = list.first().second
            Group(list.first().first.title, c.filter, c.exposure, list.map { it.first })
        }.filter { it.subs >= 2 }
        return Plan(groups.sortedWith(compareBy({ it.target.lowercase() }, { it.filter ?: "" }, { it.exposureSeconds ?: 0.0 })), duplicates)
    }
}
