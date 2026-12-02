package app.fitsmate.core

/**
 * Turns the scope's folder tree into a list of [Session]s, newest first.
 *
 * The DWARF layout is `Astronomy/<session>/…`, `Burst/<session>/…`, `Normal Photos/…`, `Videos/…`.
 * Rather than hard-code every level, a session is any folder holding files directly, and its kind
 * comes from the top-level folder and its own name. Thumbnail sub-folders fold into their parent.
 */
class SessionScanner(private val client: ScopeClient, private val maxDepth: Int = 4) {

    fun scan(root: String = "/"): List<Session> {
        val sessions = ArrayList<Session>()
        walk(root, depth = 0, sessions)
        return sessions.sortedWith(
            compareByDescending<Session> { it.info.takenAt }.thenByDescending { s -> s.files.maxOfOrNull { it.modifiedMillis ?: 0 } }
        )
    }

    private fun walk(dir: String, depth: Int, out: MutableList<Session>) {
        val entries = client.list(dir)
        val (dirs, files) = entries.partition { it.isDirectory }
        val thumbDirs = dirs.filter { it.name.lowercase().startsWith("thumbnail") }
        val collected = files.toMutableList()
        if (collected.isNotEmpty() || thumbDirs.isNotEmpty()) {
            thumbDirs.forEach { td -> collected += client.list(td.path).filter { !it.isDirectory } }
        }
        if (files.isNotEmpty() && dir != "/" ) {
            out += Session(dir, kindOf(dir), DwarfNames.parse(dir.substringAfterLast('/')), collected)
        }
        if (depth < maxDepth) {
            for (d in dirs) if (d !in thumbDirs) walk(d.path, depth + 1, out)
        }
    }

    companion object {
        fun kindOf(path: String): SessionKind {
            val parts = path.trim('/').split('/')
            val top = parts.firstOrNull()?.lowercase() ?: ""
            val joined = path.lowercase()
            return when {
                top == "burst" -> SessionKind.BURST
                top == "videos" -> SessionKind.VIDEO
                top.startsWith("normal") -> SessionKind.PHOTO
                "solving_failed" in joined -> SessionKind.SOLVING_FAILED
                "startrails" in joined -> SessionKind.STAR_TRAILS
                "restacked" in joined -> SessionKind.RESTACK
                "dwarf_dark" in joined -> SessionKind.DARK
                "cali_frame" in joined -> SessionKind.CALIBRATION
                "dwarf_raw" in joined -> SessionKind.ASTRO
                else -> SessionKind.OTHER
            }
        }
    }
}
