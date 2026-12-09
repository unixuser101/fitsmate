package app.fitsmate.core

/**
 * Plans copying finished stacks out of an old archive into each object's `Stacked` folder of the
 * clean archive (`Star Archive/M 1/Stacked/…`), so the Library can combine them with new subs.
 *
 * - Stacks are FITS files that [isNotRawSub] calls stacks: Seestar `Stacked_*`, `DSO_Stacked_*`,
 *   DWARF `stacked*`, AstroWizard `*wizardstack*`, Siril-style `M_1_220x10sec_*` and FitsMate's own.
 *   AstroWizard edit steps (`_AW3_`), DWARF `failed_` subs, thumbnails and anything in a Final
 *   folder are left out. Seestar's own `Stacked` folders are read like any other.
 * - The object comes from the stack's name when it has one, else from its folder, then gets the
 *   archive's own spelling ([existingTargets]) and [aliases], as for subs.
 * - A stack found twice (same name and size) is taken once.
 *
 * Nothing is read or written here.
 */
object StackImport {
    data class Item(val source: RemoteEntry, val target: String) {
        val relativePath: String get() = "$target/$STACKED_FOLDER/${source.name}"
    }

    data class Plan(
        val items: List<Item>,
        val duplicates: Int,
        val editSteps: Int,
        /** Stacks whose object couldn't be told from the name or folder. */
        val unknown: List<RemoteEntry>,
    ) {
        val bytes: Long get() = items.sumOf { it.source.size }
        val targets: List<String> get() = items.map { it.target }.distinct()
    }

    private val SEESTAR = Regex("""^(?:DSO_)?Stacked_\d+_(.+?)_\d+(?:\.\d+)?s(?:_|$)""", RegexOption.IGNORE_CASE)
    private val DWARF = Regex("""^stacked-\d+_(.+?)_\d+s\d+_""", RegexOption.IGNORE_CASE)
    private val FITSMATE = Regex("""^FitsMate_(.+?)(?:_mosaic)?_(?:\d+x_|combined_)""")
    private val SUMMARY = Regex("""^(.+?)_\d+x\d+(?:\.\d+)?s(?:ec)?_""", RegexOption.IGNORE_CASE)
    private val GENERIC = Regex("""^(stacked|stacks?|old stacks|final|results?|output|seestar.*|dwarf.*|my ?works|astronomy|star ?data|\s*)$""", RegexOption.IGNORE_CASE)
    private val MOSAIC = Regex("""^mosaic[ _-]+|[ _-]+mosaic$""", RegexOption.IGNORE_CASE)

    /** The object a stack is of, from its file name alone, or null. */
    fun targetFromName(name: String): String? {
        val base = name.substringBeforeLast('.')
        SEESTAR.find(base)?.let { return it.groupValues[1] }
        DWARF.find(base)?.let { return it.groupValues[1] }
        FITSMATE.find(base)?.let { return it.groupValues[1] }
        SUMMARY.find(base)?.let { return it.groupValues[1].replace('_', ' ') }
        return null
    }

    fun plan(
        sessions: List<Session>,
        existingTargets: Collection<String> = emptyList(),
        aliases: Map<String, String> = emptyMap(),
    ): Plan {
        fun key(n: String) = n.uppercase().replace(Regex("[^A-Z0-9]"), "")
        val existing = existingTargets.associateBy(::key)
        val seen = HashSet<String>()
        val items = ArrayList<Item>()
        val unknown = ArrayList<RemoteEntry>()
        var duplicates = 0
        var edits = 0
        for (s in sessions.sortedBy { it.path }) for (f in s.files) {
            if (fileKindOf(f.name) != FileKind.FITS || isThumbnail(f.path) || !isNotRawSub(f.path)) continue
            if (isInFinalFolder(f.path) || f.name.startsWith("failed_", ignoreCase = true)) continue
            if (isEditStep(f.path)) { edits++; continue }
            val raw = targetFromName(f.name)
                ?: s.info.target?.takeIf { !GENERIC.matches(it.trim()) }
                ?: DwarfNames.parse(s.path.trimEnd('/').substringAfterLast('/')).target
                ?: SessionScanner.targetFromPath(s.path)?.takeIf { !GENERIC.matches(it.trim()) }
                ?: s.title.takeIf { !GENERIC.matches(it.trim()) }
            if (raw == null) { unknown += f; continue }
            val base = raw.trim().replace(MOSAIC, "").trim().replace(Regex("""_sub$""", RegexOption.IGNORE_CASE), "").trim()
            val spelled = existing[key(base)] ?: base
            val target = FolderScheme.clean(aliases[spelled.lowercase()] ?: aliases[base.lowercase()] ?: spelled)
            if (!seen.add(f.name.lowercase() + "|" + f.size)) { duplicates++; continue }
            items += Item(f, target)
        }
        return Plan(items, duplicates, edits, unknown)
    }
}
