package app.fitsmate.core

/** One file to copy, with the folders to create under the destination (keeps DWARF's layout). */
data class CopyItem(val entry: RemoteEntry, val folders: List<String>) {
    val name: String get() = entry.name
}

data class CopyPlan(val items: List<CopyItem>) {
    val totalBytes: Long get() = items.sumOf { it.entry.size }

    companion object {
        /**
         * Files of the chosen sessions, each placed at its path on the scope relative to the root,
         * e.g. `Astronomy/DWARF_RAW_TELE_M 31_…/stacked.fits`. Duplicates across sessions are dropped.
         * With [skipLightFrames] only the stacked results, JSON and other non-frame files are copied.
         */
        fun of(
            sessions: Collection<Session>,
            includeThumbnails: Boolean = true,
            skipLightFrames: Boolean = false,
            darks: Map<String, List<RemoteEntry>> = emptyMap(),
        ): CopyPlan {
            val seen = HashSet<String>()
            val items = sessions.flatMap { s ->
                    val frames = if (skipLightFrames) s.lightFrames.map { it.path }.toSet() else emptySet()
                    s.files.filter { it.path !in frames }
                }
                .filter { includeThumbnails || !isThumbnail(it.path) }
                .filter { seen.add(it.path) }
                .map { e -> CopyItem(e, e.path.trim('/').split('/').dropLast(1).filter { it.isNotEmpty() }) }
            // Matched darks go inside each session's folder, under darks/, so the folder is self-contained.
            val darkItems = sessions.flatMap { s ->
                darks[s.path].orEmpty().map { d -> CopyItem(d, s.path.trim('/').split('/').filter { it.isNotEmpty() } + "darks") }
            }
            return CopyPlan(items + darkItems)
        }
    }
}
