package app.fitsmate.core

/**
 * What the PC copies from the telescope when asked from the web page ("Pull from the telescope"):
 * the light frames of every deep-sky session and the darks matched to them, into the Star Archive's
 * inbox under the telescope's name, as the phone uploads them. Subs filed into the archive before
 * are left out, so pulling again only brings the new nights.
 */
object ScopePull {
    /**
     * [darks] maps a session's path to its matched darks; [source] is the inbox folder (the
     * telescope's name); [filed] says whether an inbox path ("source/…/name") of that size was
     * filed already.
     */
    fun plan(sessions: List<Session>, darks: Map<String, List<RemoteEntry>>, source: String, filed: (path: String, size: Long) -> Boolean): CopyPlan {
        val astro = sessions.filter { it.kind == SessionKind.ASTRO && it.lightFrames.isNotEmpty() }
        val lights = astro.flatMap { it.lightFrames }.map { it.path }.toSet()
        val darkPaths = darks.values.flatten().map { it.path }.toSet()
        val items = CopyPlan.of(astro, includeThumbnails = false, darks = darks).items
            .filter { it.entry.path in lights || it.entry.path in darkPaths }
            .map { it.copy(folders = listOf(FolderScheme.clean(source)) + it.folders) }
            .filter { !filed((it.folders + it.name).joinToString("/"), it.entry.size) }
        return CopyPlan(items)
    }

    /** The inbox's record of filed files ("path\tsize" lines) as a lookup. */
    fun filedLookup(lines: Sequence<String>): (String, Long) -> Boolean {
        val m = HashMap<String, Long>()
        for (l in lines) { val p = l.substringBefore('\t'); l.substringAfter('\t', "").toLongOrNull()?.let { m[p] = it } }
        return { path, size -> m[path] == size }
    }
}
