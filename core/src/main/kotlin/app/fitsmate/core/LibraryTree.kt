package app.fitsmate.core

import java.time.LocalDate

/**
 * The archive as a tree for the Library screen: each object, the telescopes that shot it, and
 * the nights under each telescope, with sub counts and integration time.
 *
 * Each night node holds its subs as [Session] pieces (same folder path, only that night's lights),
 * so any selection of nodes can go straight to stacking. A sub found in several folders (same
 * name and size) is counted once.
 */
object LibraryTree {
    data class Night(
        val night: LocalDate?,
        val sets: List<Session>,
        val subs: Int,
        val seconds: Double,
        val filters: List<String>,
        val exposures: List<Double>,
    ) {
        /** Unique within its object and scope. */
        val id: String get() = night?.toString() ?: "undated"
        val describe: String get() = listOfNotNull(
            "$subs subs",
            exposures.takeIf { it.isNotEmpty() }?.joinToString("/") { if (it == Math.floor(it)) "${it.toInt()}s" else "${it}s" },
            filters.takeIf { it.isNotEmpty() }?.joinToString("/"),
            minutes(seconds),
        ).joinToString(" · ")
    }

    data class Scope(val name: String, val kind: ScopeIdentity.Kind, val nights: List<Night>) {
        val subs: Int get() = nights.sumOf { it.subs }
        val seconds: Double get() = nights.sumOf { it.seconds }
    }

    /** A finished stack of the object from its Stacked folder, to combine with new stacks. */
    data class OldStack(val file: java.io.File) {
        val id: String get() = "stack:" + file.name
    }

    data class Target(val name: String, val scopes: List<Scope>, val stacks: List<OldStack> = emptyList()) {
        val subs: Int get() = scopes.sumOf { it.subs }
        val seconds: Double get() = scopes.sumOf { it.seconds }
        val nights: Int get() = scopes.sumOf { it.nights.size }
    }

    fun minutes(seconds: Double): String =
        if (seconds >= 5400) "%.1f h".format(seconds / 3600) else "%.0f min".format(seconds / 60)

    /**
     * [targetKey] says which sets are one object (e.g. "M 31" and "M31"), [scopeOf] which telescope
     * took a set. Objects are sorted by name, scopes by sub count, nights newest first.
     */
    fun build(
        sessions: List<Session>,
        targetKey: (Session) -> String,
        scopeOf: (Session) -> ScopeIdentity.Scope?,
    ): List<Target> {
        data class Key(val target: String, val scope: String, val night: LocalDate?)
        class Acc(val title: String, val kind: ScopeIdentity.Kind) {
            val pieces = LinkedHashMap<String, Pair<Session, MutableList<RemoteEntry>>>()
            var seconds = 0.0
            val filters = LinkedHashSet<String>()
            val exposures = sortedSetOf<Double>()
        }
        val seen = HashSet<String>()
        val acc = LinkedHashMap<Key, Acc>()
        for (s in sessions.filter { it.kind == SessionKind.ASTRO }.sortedBy { it.path }) {
            val lights = s.lightFrames
            if (lights.isEmpty()) continue
            val scope = scopeOf(s)
            val scopeName = scope?.label?.let { l -> ArchivePlan.scopeFolder(scope) + if ("mosaic" in l.lowercase()) " mosaic" else "" } ?: "Unknown scope"
            val schemeNight = FolderScheme.parse(s.path)?.night
            val tk = targetKey(s)
            for (f in lights) {
                if (!seen.add(f.name.lowercase() + "|" + f.size)) continue
                val frame = DwarfNames.parseFrame(f.name)
                val night = schemeNight ?: frame?.takenAt?.let(FolderScheme::nightOf) ?: s.info.takenAt?.let(FolderScheme::nightOf)
                val a = acc.getOrPut(Key(tk, scopeName, night)) { Acc(s.title, scope?.kind ?: ScopeIdentity.Kind.OTHER) }
                a.pieces.getOrPut(s.path) { s to ArrayList() }.second += f
                val exp = frame?.exposureSeconds ?: s.info.exposureSeconds
                if (exp != null) { a.seconds += exp; a.exposures += exp }
                frame?.filter?.let { a.filters += it.uppercase() }
            }
        }
        return acc.entries.groupBy { it.key.target }.map { (_, byTarget) ->
            val title = byTarget.first().value.title
            val scopes = byTarget.groupBy { it.key.scope }.map { (scopeName, list) ->
                val nights = list.map { (k, a) ->
                    val sets = a.pieces.values.map { (s, files) ->
                        val lights = s.lightFrames.toSet()
                        s.copy(files = s.files.filter { it !in lights } + files)
                    }
                    Night(k.night, sets, a.pieces.values.sumOf { it.second.size }, a.seconds, a.filters.toList(), a.exposures.toList())
                }.sortedByDescending { it.night ?: LocalDate.MIN }
                Scope(scopeName, list.first().value.kind, nights)
            }.sortedByDescending { it.subs }
            Target(title, scopes)
        }.sortedWith(compareBy(NaturalOrder) { it.name })
    }

    /**
     * Adds each object's earlier stacks. [stacks] maps an object folder's name (e.g. "M1" or "M 1")
     * to the FITS files in its Stacked folder; [key] makes names comparable, as for subs. An object
     * with stacks but no subs left (originals lost) is added on its own.
     */
    fun withStacks(tree: List<Target>, stacks: Map<String, List<java.io.File>>, key: (String) -> String): List<Target> {
        val byKey = LinkedHashMap<String, Pair<String, MutableList<java.io.File>>>()
        for ((folder, files) in stacks) if (files.isNotEmpty()) byKey.getOrPut(key(folder)) { folder to ArrayList() }.second += files
        val used = HashSet<String>()
        val out = tree.map { t ->
            val k = key(t.name)
            val found = byKey[k] ?: return@map t
            used += k
            t.copy(stacks = (t.stacks.map { it.file } + found.second).distinctBy { it.absolutePath }.sortedBy { it.name.lowercase() }.map(::OldStack))
        } + byKey.filterKeys { it !in used }.values.map { (folder, files) ->
            Target(folder, emptyList(), files.distinctBy { it.absolutePath }.sortedBy { it.name.lowercase() }.map(::OldStack))
        }
        return out.sortedWith(compareBy(NaturalOrder) { it.name })
    }

    /** "M 2" before "M 10", case ignored. */
    object NaturalOrder : Comparator<String> {
        private val parts = Regex("""\d+|\D+""")
        override fun compare(a: String, b: String): Int {
            val x = parts.findAll(a.lowercase()).map { it.value }.toList()
            val y = parts.findAll(b.lowercase()).map { it.value }.toList()
            for (i in 0 until minOf(x.size, y.size)) {
                val c = if (x[i][0].isDigit() && y[i][0].isDigit()) x[i].toBigInteger().compareTo(y[i].toBigInteger()) else x[i].compareTo(y[i])
                if (c != 0) return c
            }
            return x.size - y.size
        }
    }
}
