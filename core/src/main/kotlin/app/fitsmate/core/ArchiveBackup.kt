package app.fitsmate.core

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Backs up the Star Archive to another folder (an external drive, a NAS share, or the Google Drive
 * for desktop "My Drive" folder) as full and differential backup sets.
 *
 * Layout under the destination:
 * ```
 * FitsMate Backup\<archive name>\
 *     Full 2026-12-08 0200\            every file of the archive
 *     Differential 2026-12-09 0200\    only files new or changed since that full backup
 *     Differential 2026-12-10 0200\    (again everything changed since the full, so only the newest is needed)
 * ```
 * Every set holds `_fitsmate_backup.tsv`, listing every archive file at that time and which set
 * holds its copy, so restoring needs only the full backup and one differential.
 */
object ArchiveBackup {
    const val ROOT = "FitsMate Backup"
    const val MANIFEST = "_fitsmate_backup.tsv"
    private const val PART = ".fitsmate-part"
    private const val UNFINISHED = " (unfinished)"
    private val stamp: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HHmm")
    private val iso: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME

    enum class Kind { FULL, DIFFERENTIAL }

    /** One archive file: path relative to the archive with '/' separators, size and modified time (ms). */
    data class Entry(val path: String, val size: Long, val modified: Long) {
        fun sameAs(o: Entry) = size == o.size && modified / 2000 == o.modified / 2000 // FAT/exFAT keep 2 s times
    }

    /** A finished backup set read back from its manifest. */
    data class BackupSet(
        val dir: File,
        val kind: Kind,
        /** For a differential, the name of the full backup it builds on; for a full, its own name. */
        val base: String,
        val started: LocalDateTime,
        val finished: LocalDateTime,
        /** Every archive file at backup time, mapped to the name of the set folder holding its copy. */
        val files: Map<Entry, String>,
        /** Files copied into this set. */
        val copied: Int,
        val copiedBytes: Long,
    ) {
        val name: String get() = dir.name
        val totalBytes: Long get() = files.keys.sumOf { it.size }
    }

    data class Progress(val file: String, val filesDone: Int, val files: Int, val bytesDone: Long, val bytes: Long, val startedAt: Long)

    data class Result(val set: BackupSet?, val kind: Kind, val copied: Int, val bytes: Long, val unchanged: Int, val removed: Int, val seconds: Double, val deletedSets: List<String>, val failed: List<String>) {
        val summary: String get() = buildString {
            append(if (kind == Kind.FULL) "Full backup" else "Differential backup")
            append(": $copied file${if (copied == 1) "" else "s"} copied (${mb(bytes)})")
            if (kind == Kind.DIFFERENTIAL) append(", $unchanged unchanged since the full backup")
            if (removed > 0) append(", $removed gone from the archive since then")
            if (failed.isNotEmpty()) append(". ${failed.size} could not be read: ${failed.take(3).joinToString()}")
            if (deletedSets.isNotEmpty()) append(". Removed old sets: ${deletedSets.joinToString()}")
            append(".")
        }
    }

    private fun mb(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(b / (1L shl 30).toDouble()) else "%.1f MB".format(b / (1L shl 20).toDouble())

    /** The folder holding this archive's backup sets. */
    fun setsDir(destination: File, archive: File): File = File(File(destination, ROOT), archive.absoluteFile.name.ifEmpty { "Star Archive" })

    private val skipNames = setOf("thumbs.db", "desktop.ini", ".ds_store")

    /** Every file of the archive. Skips Windows' thumbnail/desktop files and half-written copies. */
    fun scan(archive: File): List<Entry> {
        val root = archive.absoluteFile.toPath()
        return archive.walkTopDown()
            .onEnter { d -> d == archive || !(d.name.startsWith("\$RECYCLE", true) || d.name.equals("System Volume Information", true)) }
            .filter { it.isFile && it.name.lowercase() !in skipNames && !it.name.endsWith(PART) }
            .map { Entry(root.relativize(it.absoluteFile.toPath()).joinToString("/"), it.length(), it.lastModified()) }
            .sortedBy { it.path }
            .toList()
    }

    /** Finished sets, oldest first. Unfinished ones are left out. */
    fun sets(setsDir: File): List<BackupSet> =
        (setsDir.listFiles() ?: emptyArray()).filter { it.isDirectory && !it.name.endsWith(UNFINISHED) }
            .mapNotNull { runCatching { readManifest(it) }.getOrNull() }
            .sortedBy { it.finished }

    /** The newest full backup and the differentials built on it, oldest first. */
    fun latestChain(setsDir: File): Pair<BackupSet, List<BackupSet>>? {
        val all = sets(setsDir)
        val full = all.lastOrNull { it.kind == Kind.FULL } ?: return null
        return full to all.filter { it.kind == Kind.DIFFERENTIAL && it.base == full.name && it.finished >= full.finished }
    }

    /** What a scheduled run should do: a full backup when there is none (or it is older than [fullEveryDays]), else a differential. */
    fun nextKind(setsDir: File, fullEveryDays: Int, now: LocalDateTime = LocalDateTime.now()): Kind {
        val full = latestChain(setsDir)?.first ?: return Kind.FULL
        return if (fullEveryDays > 0 && full.started.plusDays(fullEveryDays.toLong()) <= now) Kind.FULL else Kind.DIFFERENTIAL
    }

    /**
     * Makes a backup set. A differential copies only files new or changed since the newest full
     * backup (and falls back to a full one when there is none). A full backup interrupted part
     * way is resumed next time: files already copied are kept.
     */
    fun run(
        archive: File,
        destination: File,
        kind: Kind,
        keepFulls: Int = 2,
        keepDifferentials: Int = 7,
        now: LocalDateTime = LocalDateTime.now(),
        cancelled: () -> Boolean = { false },
        onProgress: (Progress) -> Unit = {},
    ): Result {
        val src = archive.absoluteFile
        if (!src.isDirectory) throw IOException("The archive folder ${src.path} isn't there.")
        if (!destination.isDirectory) throw IOException("The backup folder ${destination.path} isn't there. Is the drive plugged in?")
        val dst = destination.absoluteFile.canonicalFile
        if (dst.path.startsWith(src.canonicalPath + File.separator) || dst == src.canonicalFile)
            throw IOException("The backup folder is inside the archive. Choose a folder on another drive.")
        val setsDir = setsDir(dst, src).apply { mkdirs() }
        lock(setsDir).use {
            val started = System.currentTimeMillis()
            val chain = latestChain(setsDir)
            val doKind = if (kind == Kind.DIFFERENTIAL && chain == null) Kind.FULL else kind
            val current = scan(src)
            val baseFiles: Map<String, Pair<Entry, String>> = if (doKind == Kind.FULL) emptyMap()
                else chain!!.first.files.entries.associate { (e, set) -> e.path to (e to set) }
            // Files the newest differential already holds can be copied from the backup drive instead of the slow archive.
            val lastDiff = chain?.second?.lastOrNull()?.takeIf { doKind == Kind.DIFFERENTIAL }
            val inLastDiff: Map<String, Entry> = lastDiff?.files?.filter { it.value == lastDiff.name }?.keys?.associateBy { it.path } ?: emptyMap()

            val name = (if (doKind == Kind.FULL) "Full " else "Differential ") + now.format(stamp)
            // Resume an unfinished full backup, or start a new set.
            val work = (if (doKind == Kind.FULL) setsDir.listFiles()?.filter { it.isDirectory && it.name.startsWith("Full ") && it.name.endsWith(UNFINISHED) }?.maxByOrNull { it.name } else null)
                ?: File(setsDir, uniqueName(setsDir, name) + UNFINISHED)
            work.mkdirs()
            val setName = work.name.removeSuffix(UNFINISHED)
            val holder = LinkedHashMap<Entry, String>()
            val toCopy = ArrayList<Entry>()
            var unchanged = 0
            for (e in current) {
                val b = baseFiles[e.path]
                if (b != null && b.first.sameAs(e)) { holder[e] = b.second; unchanged++ } else { holder[e] = setName; toCopy += e }
            }
            val currentPaths = current.mapTo(HashSet()) { it.path }
            val removed = if (doKind == Kind.FULL) 0 else baseFiles.keys.count { it !in currentPaths }
            val total = toCopy.sumOf { it.size }
            var done = 0L
            var copied = 0
            val failed = ArrayList<String>()
            for ((i, e) in toCopy.withIndex()) {
                if (cancelled()) throw InterruptedException("Backup stopped. Start it again to carry on.")
                onProgress(Progress(e.path, i, toCopy.size, done, total, started))
                val target = File(work, e.path)
                if (target.isFile && Entry(e.path, target.length(), target.lastModified()).sameAs(e)) { done += e.size; copied++; continue }
                val from = inLastDiff[e.path]?.takeIf { it.sameAs(e) }?.let { File(lastDiff!!.dir, e.path) }?.takeIf { it.isFile && it.length() == e.size }
                    ?: File(src, e.path)
                try {
                    copyFile(from, target, e.modified)
                    copied++
                } catch (x: IOException) {
                    if (!File(src, e.path).exists()) { holder.remove(e); continue } // deleted while backing up
                    failed += e.path
                    holder.remove(e)
                }
                done += e.size
            }
            onProgress(Progress("", toCopy.size, toCopy.size, done, total, started))
            val finishedAt = LocalDateTime.now()
            writeManifest(work, doKind, if (doKind == Kind.FULL) setName else chain!!.first.name, now, finishedAt, holder, copied, done)
            val finalDir = File(setsDir, setName)
            if (!work.renameTo(finalDir)) throw IOException("Could not rename ${work.path} to ${finalDir.name}.")
            val deleted = prune(setsDir, keepFulls, keepDifferentials)
            return Result(readManifest(finalDir), doKind, copied, done, unchanged, removed, (System.currentTimeMillis() - started) / 1000.0, deleted, failed)
        }
    }

    /** Rebuilds the archive as it was at [set] into the empty folder [target]. Returns the number of files written. */
    fun restore(set: BackupSet, target: File, cancelled: () -> Boolean = { false }, onProgress: (Progress) -> Unit = {}): Int {
        target.mkdirs()
        if ((target.listFiles() ?: emptyArray()).isNotEmpty()) throw IOException("Choose an empty folder to restore into; ${target.path} has files in it.")
        val setsDir = set.dir.parentFile
        val total = set.files.keys.sumOf { it.size }
        var done = 0L
        val started = System.currentTimeMillis()
        for ((i, pair) in set.files.entries.withIndex()) {
            if (cancelled()) throw InterruptedException("Restore stopped.")
            val (e, holder) = pair
            onProgress(Progress(e.path, i, set.files.size, done, total, started))
            val from = File(File(setsDir, holder), e.path)
            if (!from.isFile) throw IOException("The backup is missing ${from.path}.")
            copyFile(from, File(target, e.path), e.modified)
            done += e.size
        }
        return set.files.size
    }

    /** Keeps the newest [keepFulls] full backups (with their differentials) and the newest [keepDifferentials] differentials of each. */
    fun prune(setsDir: File, keepFulls: Int, keepDifferentials: Int): List<String> {
        val all = sets(setsDir)
        val fulls = all.filter { it.kind == Kind.FULL }
        val dropFulls = fulls.dropLast(keepFulls.coerceAtLeast(1)).map { it.name }.toSet()
        val gone = ArrayList<String>()
        for (s in all) {
            val drop = if (s.kind == Kind.FULL) s.name in dropFulls
                else s.base in dropFulls || s.base !in fulls.map { it.name } ||
                    all.filter { it.kind == Kind.DIFFERENTIAL && it.base == s.base }.dropLast(keepDifferentials.coerceAtLeast(1)).any { it.name == s.name }
            if (drop && s.dir.deleteRecursively()) gone += s.name
        }
        return gone
    }

    fun copyFile(from: File, to: File, modified: Long) {
        to.parentFile.mkdirs()
        val part = File(to.parentFile, to.name + PART)
        try {
            Files.copy(from.toPath(), part.toPath(), StandardCopyOption.REPLACE_EXISTING)
            if (part.length() != from.length()) throw IOException("Copy of ${from.name} came out the wrong size.")
            part.setLastModified(modified)
            Files.move(part.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
            to.setLastModified(modified)
        } finally { part.delete() }
    }

    private fun uniqueName(dir: File, name: String): String {
        if (!File(dir, name).exists() && !File(dir, name + UNFINISHED).exists()) return name
        var n = 2
        while (File(dir, "$name ($n)").exists() || File(dir, "$name ($n)$UNFINISHED").exists()) n++
        return "$name ($n)"
    }

    private fun lock(setsDir: File): AutoCloseable {
        val ch = FileChannel.open(File(setsDir, ".lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        val l = runCatching { ch.tryLock() }.getOrNull()
        if (l == null) { ch.close(); throw IOException("Another backup to this folder is already running.") }
        return AutoCloseable { runCatching { l.release() }; ch.close() }
    }

    private fun esc(s: String) = s.replace("\t", " ").replace("\n", " ")

    fun writeManifest(dir: File, kind: Kind, base: String, started: LocalDateTime, finished: LocalDateTime, files: Map<Entry, String>, copied: Int, copiedBytes: Long) {
        val f = File(dir, MANIFEST)
        f.bufferedWriter().use { w ->
            w.write("# FitsMate backup\n")
            w.write("# kind\t$kind\n# base\t${esc(base)}\n# started\t${started.format(iso)}\n# finished\t${finished.format(iso)}\n")
            w.write("# copied\t$copied\t$copiedBytes\n")
            w.write("path\tsize\tmodified\tset\n")
            for ((e, s) in files) w.write("${esc(e.path)}\t${e.size}\t${e.modified}\t${esc(s)}\n")
        }
    }

    fun readManifest(dir: File): BackupSet {
        val lines = File(dir, MANIFEST).readLines()
        val meta = lines.filter { it.startsWith("# ") }.map { it.removePrefix("# ").split('\t') }.filter { it.size >= 2 }.associate { it[0] to it.drop(1) }
        val files = LinkedHashMap<Entry, String>()
        for (l in lines) {
            if (l.startsWith("#") || l.startsWith("path\t")) continue
            val p = l.split('\t')
            if (p.size < 4) continue
            files[Entry(p[0], p[1].toLong(), p[2].toLong())] = p[3]
        }
        return BackupSet(
            dir, Kind.valueOf(meta.getValue("kind")[0]), meta.getValue("base")[0],
            LocalDateTime.parse(meta.getValue("started")[0], iso), LocalDateTime.parse(meta.getValue("finished")[0], iso),
            files, meta["copied"]?.getOrNull(0)?.toIntOrNull() ?: 0, meta["copied"]?.getOrNull(1)?.toLongOrNull() ?: 0,
        )
    }

    /** The Google Drive for desktop "My Drive" folders on this PC (usually G:\My Drive). */
    fun googleDriveFolders(): List<File> {
        val roots = File.listRoots().toList()
        val names = listOf("My Drive", "Meine Ablage", "Mon Drive", "Mi unidad", "Il mio Drive")
        val home = System.getProperty("user.home")?.let(::File)
        val candidates = roots.flatMap { r -> names.map { File(r, it) } } + listOfNotNull(home?.let { File(it, "Google Drive/My Drive") }, home?.let { File(it, "My Drive") })
        return candidates.filter { runCatching { it.isDirectory }.getOrDefault(false) }.distinctBy { it.absolutePath.lowercase() }
    }
}
