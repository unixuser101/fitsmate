package app.fitsmate.core

/**
 * Checks a clean archive (`Object/Scope/Date/lights|darks|flats|bias/file`): is each sub in the
 * folder of the object it shows, and in the folder of the telescope that took it?
 *
 * The object comes from the sub's name, else the FITS OBJECT card, with [aliases] applied as when
 * the archive was built. The telescope comes from the header (INSTRUME / TELESCOP), else from the
 * kind of name (Seestar `Light_…` or DWARF). Stacked, Final and `_calibration` are not checked.
 * Nothing is moved here; [Issue.suggested] is where the file belongs, when that is clear.
 */
object ArchiveCheck {
    data class Entry(
        /** Relative to the archive, with `/`. */
        val path: String,
        val size: Long,
        val headerObject: String? = null,
        val headerScope: String? = null,
        /** Where the telescope pointed (RA, DEC in the header), in degrees. */
        val headerRa: Double? = null,
        val headerDec: Double? = null,
    )

    data class Issue(val entry: Entry, val problems: List<String>, val suggested: String?)

    private val KINDS = setOf("lights", "darks", "flats", "bias")
    private val MOSAIC = Regex("""^mosaic[ _-]+|[ _-]+mosaic$""", RegexOption.IGNORE_CASE)
    private fun key(n: String) = n.uppercase().replace(Regex("[^A-Z0-9]"), "")

    /** Whether [path] is a file this check looks at. */
    fun isChecked(path: String): Boolean {
        val p = path.trim('/').split('/')
        return p.size == 5 && p[3].lowercase() in KINDS && !p[0].startsWith("_") && fileKindOf(p[4]) == FileKind.FITS
    }

    fun check(entries: List<Entry>, aliases: Map<String, String> = emptyMap()): List<Issue> {
        val all = entries.filter { isChecked(it.path) }
        val objects = all.map { it.path.trim('/').substringBefore('/') }.distinct()
        val objectByKey = objects.associateBy(::key)
        // Scope folders each object already has, to place a sub whose header names no exact model.
        val scopesOf = all.groupBy({ key(it.path.trim('/').substringBefore('/')) }) { it.path.trim('/').split('/')[1] }.mapValues { it.value.distinct() }
        val out = ArrayList<Issue>()
        for (e in all) {
            val p = e.path.trim('/').split('/')
            val (obj, scopeDir, date, kind, name) = p
            val problems = ArrayList<String>()
            var newObj = obj
            var newScope = scopeDir
            if (kind.lowercase() == "lights") {
                val frame = DwarfNames.parseFrame(name)
                val named = (frame?.target ?: e.headerObject)?.trim()
                // A "Mosaic_M31" folder (or sub) is the M31 mosaic: it belongs in M31, in a "<scope> mosaic" folder.
                val raw = (named?.replace(MOSAIC, "")?.trim()?.takeIf { it.isNotEmpty() })
                    ?: obj.trim().replace(MOSAIC, "").trim().takeIf { MOSAIC.containsMatchIn(obj.trim()) && it.isNotEmpty() }
                val isMosaic = (named != null && MOSAIC.containsMatchIn(named)) || MOSAIC.containsMatchIn(obj.trim())
                // Two names for one object ("C 4" and "NGC 7023") are the same object.
                fun same(a: String, b: String) = key(a) == key(b) || app.fitsmate.core.sky.DeepSky.find(a)?.let { it == app.fitsmate.core.sky.DeepSky.find(b) } == true
                if (raw != null) {
                    val fixed = aliases[raw.lowercase()] ?: raw
                    if (!same(fixed, obj) && !same(raw, obj)) {
                        newObj = objectByKey[key(fixed)] ?: FolderScheme.clean(fixed)
                        problems += "is $fixed, in the $obj folder"
                        if (isMosaic && !MOSAIC.containsMatchIn(scopeDir.trim())) newScope = "$scopeDir mosaic"
                    }
                }
                // Where it pointed: far from the folder's object means a mislabelled sub (or folder).
                if (problems.isEmpty() && e.headerRa != null && e.headerDec != null) {
                    val known = app.fitsmate.core.sky.DeepSky.find(aliases[obj.lowercase()] ?: obj)
                    val there = app.fitsmate.core.sky.DeepSky.nearest(e.headerRa, e.headerDec, 1.0)
                    val where = "RA ${app.fitsmate.core.sky.formatRa(e.headerRa)} Dec ${app.fitsmate.core.sky.formatDec(e.headerDec)}"
                    if (known != null) {
                        val off = app.fitsmate.core.sky.separation(known.ra, known.dec, e.headerRa, e.headerDec)
                        if (off > 2.0 + known.sizeArcmin / 120) {
                            problems += "points at $where" + (there?.let { ", which is ${it.describe()}" } ?: "") + ", %.0f° from ${known.name}".format(off)
                            if (there != null) newObj = objects.firstOrNull { app.fitsmate.core.sky.DeepSky.find(it) == there } ?: there.name
                        }
                    } else if (obj.lowercase().startsWith("unknown") && there != null) {
                        problems += "points at $where, which is ${there.describe()}"
                        newObj = objects.firstOrNull { app.fitsmate.core.sky.DeepSky.find(it) == there } ?: there.name
                    }
                }
            }
            // Darks, flats and bias in a "Mosaic_M31" folder follow its lights into M31.
            if (kind.lowercase() != "lights" && MOSAIC.containsMatchIn(obj.trim())) {
                val base = obj.trim().replace(MOSAIC, "").trim()
                if (base.isNotEmpty()) {
                    val aliased = aliases[base.lowercase()] ?: base
                    newObj = objectByKey[key(aliased)] ?: FolderScheme.clean(aliased)
                    if (!MOSAIC.containsMatchIn(scopeDir.trim())) newScope = "$scopeDir mosaic"
                    problems += "belongs with the $newObj mosaic, in the $obj folder"
                }
            }
            val baseScope = newScope.replace(MOSAIC, "").trim()
            val mosaic = baseScope != newScope.trim()
            val headerKind = e.headerScope?.let(ScopeIdentity::kindOf)
            val expectedFolder = if (headerKind != null) ArchivePlan.scopeFolder(ScopeIdentity.Scope(headerKind, e.headerScope)) else null
            val nameKind = DwarfNames.parseFrame(name)?.let { if (name.startsWith("Light_", true)) ScopeIdentity.Kind.SEESTAR else ScopeIdentity.Kind.DWARF }
            val folderKind = ScopeIdentity.kindOf(baseScope) ?: if (baseScope.lowercase().startsWith("dwarf")) ScopeIdentity.Kind.DWARF else null
            val siblings = scopesOf[key(newObj)].orEmpty()
            fun ofKind(k: ScopeIdentity.Kind) = siblings.filter { s -> s.replace(MOSAIC, "").let { ScopeIdentity.kindOf(it) == k || (k == ScopeIdentity.Kind.DWARF && it.lowercase().startsWith("dwarf")) } && MOSAIC.containsMatchIn(s) == mosaic }
            when {
                expectedFolder != null && expectedFolder != "Dwarf" && !expectedFolder.equals(baseScope, true) && folderKind != null -> {
                    problems += "was taken with ${e.headerScope}, in the $scopeDir folder"
                    newScope = expectedFolder + if (mosaic) " mosaic" else ""
                }
                (headerKind ?: nameKind).let { k -> k != null && folderKind != null && k != folderKind } -> {
                    val k = (headerKind ?: nameKind)!!
                    problems += "is a ${if (k == ScopeIdentity.Kind.DWARF) "DWARF" else "Seestar"} sub, in the $scopeDir folder"
                    newScope = ofKind(k).singleOrNull() ?: if (k == ScopeIdentity.Kind.SEESTAR) "S50" + (if (mosaic) " mosaic" else "") else ""
                }
            }
            if (problems.isEmpty()) continue
            val suggested = if (newScope.isEmpty()) null else listOf(newObj, newScope, date, kind, name).joinToString("/")
            out += Issue(e, problems, suggested?.takeIf { it != e.path.trim('/') })
        }
        return out.sortedBy { it.entry.path }
    }
}
