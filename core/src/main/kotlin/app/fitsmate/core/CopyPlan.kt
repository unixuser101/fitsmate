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
         */
        fun of(sessions: Collection<Session>, includeThumbnails: Boolean = true): CopyPlan {
            val seen = HashSet<String>()
            val items = sessions.flatMap { it.files }
                .filter { includeThumbnails || !isThumbnail(it.path) }
                .filter { seen.add(it.path) }
                .map { e -> CopyItem(e, e.path.trim('/').split('/').dropLast(1).filter { it.isNotEmpty() }) }
            return CopyPlan(items)
        }
    }
}
