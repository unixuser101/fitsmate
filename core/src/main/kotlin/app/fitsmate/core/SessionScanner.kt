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
        val top = client.list(root)
        val myWorks = top.firstOrNull { it.isDirectory && it.name.equals("MyWorks", ignoreCase = true) }
        if (myWorks != null) {
            sessions += seestarSessions(myWorks.path)
            // Anything else on the Seestar (videos, solar system captures) is walked as usual.
            top.filter { it.isDirectory && it !== myWorks }.forEach { walk(it.path, 1, sessions) }
        } else {
            walk(root, depth = 0, sessions)
        }
        return sessions.sortedWith(
            compareByDescending<Session> { it.info.takenAt }.thenByDescending { s -> s.files.maxOfOrNull { it.modifiedMillis ?: 0 } }
        )
    }

    private fun walk(dir: String, depth: Int, out: MutableList<Session>) {
        val name = dir.substringAfterLast('/')
        // A capture folder (DWARF_RAW_…, DWARF_TELE_…, DWARF_CALIBRATION_…) is one session with
        // everything under it, so selecting it copies the raw frames, stack, JPG and JSON together.
        if (isCaptureFolder(name)) {
            val files = collectFiles(dir, depth)
            if (files.isNotEmpty()) out += refine(Session(dir, kindOf(dir), DwarfNames.parse(name), files))
            return
        }
        val entries = client.list(dir)
        val (dirs, files) = entries.partition { it.isDirectory }
        val thumbDirs = dirs.filter { it.name.lowercase().startsWith("thumbnail") }
        if (files.isNotEmpty()) {
            val collected = files.toMutableList()
            thumbDirs.forEach { td -> collected += client.list(td.path).filter { !it.isDirectory } }
            out += refine(Session(dir, kindOf(dir), DwarfNames.parse(name), collected))
        }
        if (depth < maxDepth) {
            for (d in dirs) if (d !in thumbDirs) walk(d.path, depth + 1, out)
        }
    }

    /**
     * Seestar layout: `MyWorks/<target>/` holds the stacked results and `MyWorks/<target>_sub/` the
     * light frames. Both become one session per target so they are selected and copied together.
     */
    private fun seestarSessions(myWorks: String): List<Session> {
        val dirs = client.list(myWorks).filter { it.isDirectory }
        val byTarget = dirs.groupBy { it.name.removeSuffix("_sub") }
        return byTarget.mapNotNull { (target, folders) ->
            val main = folders.firstOrNull { !it.name.endsWith("_sub") } ?: folders.first()
            val files = folders.flatMap { collectFiles(it.path, 1) }
            if (files.isEmpty()) return@mapNotNull null
            val frames = files.mapNotNull { DwarfNames.parseFrame(it.name) }
            val stackedTimes = files.filter { isStackedResult(it.path) }.mapNotNull { SEESTAR_TIME.find(it.name)?.let { m ->
                runCatching { java.time.LocalDateTime.parse(m.groupValues[1] + m.groupValues[2], java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) }.getOrNull()
            } }
            val info = FolderInfo(
                target = target,
                exposureSeconds = frames.firstOrNull()?.exposureSeconds,
                takenAt = (stackedTimes + frames.mapNotNull { it.takenAt }).maxOrNull(),
            )
            Session(main.path, SessionKind.ASTRO, info, files)
        }
    }

    private fun collectFiles(dir: String, depth: Int): List<RemoteEntry> {
        val result = ArrayList<RemoteEntry>()
        for (e in client.list(dir)) {
            if (!e.isDirectory) result += e
            else if (depth < maxDepth + 2) result += collectFiles(e.path, depth + 1)
        }
        return result
    }

    companion object {
        private val CALIBRATION_NAME = Regex("""(^|[^a-z])(darks?|flats?|bias(es)?|offsets?|calib[a-z]*)([^a-z]|$)""", RegexOption.IGNORE_CASE)

        /**
         * A folder the user made (e.g. `D:\Astro\M31\lights`) has no DWARF or Seestar name, so
         * [kindOf] can't tell it holds light frames. If it has raw FITS subs and its name doesn't
         * say calibration, treat it as a capture session so it shows under Lights and can be
         * reviewed, analysed and stacked. The target comes from the sub names when they have one.
         */
        fun refine(s: Session): Session {
            if (s.kind != SessionKind.OTHER || CALIBRATION_NAME.containsMatchIn(s.path.substringAfterLast('/'))) return s
            val lights = s.lightFrames
            if (lights.isEmpty()) return s
            val frames = lights.mapNotNull { DwarfNames.parseFrame(it.name) }
            FolderScheme.parse(s.path)?.let { sc ->
                return s.copy(kind = SessionKind.ASTRO, info = s.info.copy(
                    target = s.info.target ?: sc.target,
                    takenAt = s.info.takenAt ?: frames.mapNotNull { it.takenAt }.minOrNull() ?: sc.night?.atTime(21, 0),
                    exposureSeconds = s.info.exposureSeconds ?: frames.firstOrNull()?.exposureSeconds,
                    gain = s.info.gain ?: frames.firstOrNull()?.gain,
                ))
            }
            val info = if (s.info.target != null) s.info else s.info.copy(
                target = frames.firstOrNull()?.target ?: targetFromPath(s.path),
                exposureSeconds = s.info.exposureSeconds ?: frames.firstOrNull()?.exposureSeconds,
                gain = s.info.gain ?: frames.firstOrNull()?.gain,
                takenAt = s.info.takenAt ?: frames.mapNotNull { it.takenAt }.minOrNull(),
            )
            return s.copy(kind = SessionKind.ASTRO, info = info)
        }

        private val GENERIC = Regex("""^(lights?|subs?|raw|fits?|frames?|data|images?|night\s*\d*|session\s*\d*|\d{4}[-_.]?\d{2}[-_.]?\d{2}.*|\d+)$""", RegexOption.IGNORE_CASE)
        private val TRAILING_DATE = Regex("""[\s_-]*(night\s*\d+|\d{4}[-_.]?\d{2}[-_.]?\d{2}.*|\d{1,2}[-_.]\d{1,2}[-_.]\d{4}.*)$""", RegexOption.IGNORE_CASE)

        /**
         * The target from a folder path the user made: the deepest folder whose name isn't generic
         * ("lights", "night 2", "2026-12-01"), minus a trailing date. So "M31/night1/lights" and
         * "M31 2026-12-02" both give "M31", and nights of one target match.
         */
        fun targetFromPath(path: String): String? {
            FolderScheme.parse(path)?.let { return it.target }
            val parts = path.trim('/').split('/').filter { it.isNotBlank() }
            for (p in parts.asReversed()) {
                if (GENERIC.matches(p.trim()) || FolderScheme.parseDate(p) != null) continue
                return p.replace(TRAILING_DATE, "").trim().ifEmpty { p }
            }
            return parts.lastOrNull()
        }

        private val SEESTAR_TIME = Regex("""_(\d{8})-(\d{6})""")

        fun isCaptureFolder(name: String): Boolean =
            name.startsWith("DWARF_", ignoreCase = true) && !name.equals("DWARF_DARK", ignoreCase = true) &&
                !name.equals("DWARF_RAW", ignoreCase = true)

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
