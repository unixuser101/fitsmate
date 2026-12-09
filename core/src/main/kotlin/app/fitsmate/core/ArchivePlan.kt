package app.fitsmate.core

import java.time.LocalDate

/**
 * Plans a clean raw archive from a messy one: every raw sub, dark, flat and bias goes to
 * `Target/Scope/YYYY-MM-DD/lights` (or `darks`, `flats`, `bias`), the layout FitsMate stacks best.
 *
 * - Only raw subs and calibration frames are taken. Stacks, AstroWizard edit steps and DWARF
 *   `failed_` subs stay behind (see [isNotRawSub]).
 * - A sub found in several folders (same name and size) is taken once.
 * - The target comes from the sub's name, corrected by [aliases] (e.g. "NGC 7032" to "NGC 7023").
 *   Mosaic subs (`Light_M 31_mosaic_…`) go under their target, in a `<scope> mosaic` folder, so
 *   batch stacks every night and scope of M 31 together.
 * - The night is the evening the sub was taken (subs before noon belong to the previous evening).
 * - Darks, flats and bias go beside the lights of the set they were found with: in the same
 *   folder, a child folder (`Darks`) or the set's parent. Ones with no set go to `_calibration`.
 *
 * Nothing is read or written here; the caller links or copies [Plan.items].
 */
object ArchivePlan {
    data class Item(val source: RemoteEntry, val folders: List<String>) {
        val target: String get() = folders.first()
        val relativePath: String get() = (folders + source.name).joinToString("/")
    }

    data class Plan(
        val items: List<Item>,
        val duplicates: Int,
        val skippedStacks: Int,
        val renamedTargets: Map<String, String>,
        /** Two different files that would land on the same name; the first is kept. */
        val conflicts: List<Pair<RemoteEntry, RemoteEntry>>,
    ) {
        val bytes: Long get() = items.sumOf { it.source.size }
        val targets: Int get() = items.map { it.target.lowercase() }.distinct().size
        val nights: Int get() = items.filter { it.folders.size >= 3 && it.folders.last() == "lights" }.map { it.folders.take(3) }.distinct().size
    }

    /** Reads "from = to" lines (blank lines and # comments ignored) into a case-insensitive alias map. */
    fun parseAliases(text: String): Map<String, String> = text.lines()
        .map { it.substringBefore('#').trim() }
        .filter { '=' in it }
        .associate { it.substringBefore('=').trim().lowercase() to it.substringAfter('=').trim() }
        .filter { it.key.isNotEmpty() && it.value.isNotEmpty() }

    /** The scope folder name for a set: S50, S30, DwarfMini, Dwarf3, Dwarf or the label as is. */
    fun scopeFolder(scope: ScopeIdentity.Scope?): String {
        val l = scope?.label?.lowercase() ?: return "UnknownScope"
        return when (scope.kind) {
            ScopeIdentity.Kind.SEESTAR -> if ("30" in l) "S30" else "S50"
            ScopeIdentity.Kind.DWARF -> when { "mini" in l -> "DwarfMini"; "3" in l -> "Dwarf3"; "2" in l -> "Dwarf2"; else -> "Dwarf" }
            ScopeIdentity.Kind.OTHER -> FolderScheme.clean(scope.label)
        }
    }

    /** "M 31_mosaic" and "Mosaic_M31" are both the M 31 mosaic. */
    private val MOSAIC = Regex("""^mosaic[ _-]+|[ _-]+mosaic$""", RegexOption.IGNORE_CASE)

    /**
     * [sessions] are every folder of the old archive (lights and calibration alike).
     * [scopeOf] names the scope folder for a set of lights; see [scopeFolder].
     */
    fun plan(
        sessions: List<Session>,
        aliases: Map<String, String> = emptyMap(),
        /** Object folders already in the archive: new subs go into these, whatever their spelling. */
        existingTargets: Collection<String> = emptyList(),
        /** Darks from elsewhere (the DWARF_DARK library) to file beside a set's lights, by set path. */
        extraDarks: Map<String, List<RemoteEntry>> = emptyMap(),
        scopeOf: (Session) -> String,
    ): Plan {
        val seen = HashSet<String>()
        val taken = HashMap<String, RemoteEntry>()
        val items = ArrayList<Item>()
        val conflicts = ArrayList<Pair<RemoteEntry, RemoteEntry>>()
        val renamed = LinkedHashMap<String, String>()
        var duplicates = 0
        var stacks = 0

        fun add(e: RemoteEntry, folders: List<String>) {
            if (!seen.add(e.name.lowercase() + "|" + e.size)) { duplicates++; return }
            val item = Item(e, folders.map(FolderScheme::clean))
            val key = item.relativePath.lowercase()
            val other = taken[key]
            if (other != null) { conflicts += other to e; return }
            taken[key] = e
            items += item
        }

        fun key(name: String) = name.uppercase().replace(Regex("[^A-Z0-9]"), "")
        // One spelling per object, so "M45" (DWARF) and "M 45" (Seestar) share a folder:
        // catalogue style with a space ("M 45") wins, then the most used.
        val spellings = HashMap<String, MutableMap<String, Int>>()
        for (s in sessions) if (s.kind == SessionKind.ASTRO) for (f in s.lightFrames) {
            val raw = (DwarfNames.parseFrame(f.name)?.target ?: s.title).trim().replace(MOSAIC, "").trim()
            spellings.getOrPut(key(raw)) { HashMap() }.merge(raw, 1, Int::plus)
        }
        val catalogue = Regex("""[A-Za-z] \d""")
        val canonical = spellings.mapValues { (_, m) -> m.entries.maxWith(compareBy({ catalogue.containsMatchIn(it.key) }, { it.value })).key }
            .toMutableMap().apply { for (t in existingTargets) put(key(t), t) }

        // One folder per object, whatever it is called: an existing folder keeps its name, and a new
        // one takes the usual name ("C 4" and "NGC 7023" both go to NGC 7023, "NGC 224" to M 31).
        val existingByObject = existingTargets.mapNotNull { t -> app.fitsmate.core.sky.DeepSky.find(t)?.let { it.id to t } }.toMap()
        fun catalogueName(n: String): String {
            val o = app.fitsmate.core.sky.DeepSky.find(n) ?: return n
            return existingByObject[o.id] ?: o.name
        }

        fun targetName(raw: String): Pair<String, Boolean> {
            val mosaic = MOSAIC.containsMatchIn(raw.trim())
            val base = raw.trim().replace(MOSAIC, "").trim()
            val spelled = canonical[key(base)] ?: base
            val fixed = aliases[spelled.lowercase()] ?: aliases[base.lowercase()] ?: catalogueName(spelled)
            if (fixed != spelled) renamed[spelled] = fixed
            return fixed to mosaic
        }

        // Where each set's lights went, so calibration found with it can follow.
        val homes = HashMap<String, List<String>>()
        val sorted = sessions.sortedBy { it.path }
        for (s in sorted) {
            if (s.kind != SessionKind.ASTRO) continue
            val lights = s.lightFrames
            if (lights.isEmpty()) continue
            val scope = scopeOf(s)
            var first: List<String>? = null
            for (f in lights.sortedBy { it.name }) {
                val frame = DwarfNames.parseFrame(f.name)
                val (target, mosaic) = targetName(frame?.target ?: s.title)
                val night: LocalDate? = frame?.takenAt?.let(FolderScheme::nightOf)
                    ?: FolderScheme.parse(s.path)?.night ?: s.info.takenAt?.let(FolderScheme::nightOf)
                val folders = FolderScheme.folders(target, if (mosaic) "$scope mosaic" else scope, night, null)
                if (first == null) first = folders
                add(f, folders + "lights")
            }
            first?.let { homes[s.path.trimEnd('/')] = it }
        }

        fun homeFor(dir: String): List<String>? {
            homes[dir]?.let { return it }
            val parent = dir.substringBeforeLast('/', "")
            homes[parent]?.let { return it }
            // A Darks folder beside the lights' folder: any set under the same parent.
            return homes.entries.filter { it.key.substringBeforeLast('/', "") == parent }.minByOrNull { it.key }?.value
        }

        for ((setPath, darks) in extraDarks) {
            val home = homes[setPath.trimEnd('/')] ?: continue
            for (d in darks) add(d, home + "darks")
        }

        for (s in sorted) for (f in s.files) {
            if (fileKindOf(f.name) != FileKind.FITS || isThumbnail(f.path)) continue
            val cal = DwarfNames.parseCalibration(f.name)
            if (cal == null) {
                if (isNotRawSub(f.path)) stacks++
                continue
            }
            val dir = f.path.substringBeforeLast('/')
            val kind = when (cal.type) { "dark" -> "darks"; "flat" -> "flats"; else -> "bias" }
            val home = homeFor(dir)
            if (home != null) add(f, home + kind)
            else add(f, listOf("_calibration") + dir.trim('/').split('/').filter { it.isNotBlank() })
        }
        return Plan(items, duplicates, stacks, renamed, conflicts)
    }
}
