package app.fitsmate.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ArchiveBackupTest {
    private val t0 = LocalDateTime.of(2026, 12, 8, 2, 0)

    private fun tree(): Pair<File, File> {
        val tmp = Files.createTempDirectory("backup").toFile()
        val archive = File(tmp, "Star Archive")
        write(archive, "M 45/S50/2026-12-01/lights/a.fit", "aaaa", 1_000_000)
        write(archive, "M 45/S50/2026-12-01/lights/b.fit", "bbbb", 1_000_000)
        write(archive, "M 45/Stacked/m45.fits", "stack1", 1_000_000)
        write(archive, "M 45/S50/2026-12-01/lights/Thumbs.db", "x", 1_000_000)
        val drive = File(tmp, "E").apply { mkdirs() }
        return archive to drive
    }

    private fun write(root: File, path: String, text: String, modified: Long) {
        val f = File(root, path); f.parentFile.mkdirs(); f.writeText(text); f.setLastModified(modified)
    }

    private fun files(dir: File) = dir.walkTopDown().filter { it.isFile && it.name != ArchiveBackup.MANIFEST }
        .map { it.relativeTo(dir).invariantSeparatorsPath to it.readText() }.toMap()

    @Test
    fun fullThenDifferentialCopiesOnlyChangesAndRestores() {
        val (archive, drive) = tree()
        val full = ArchiveBackup.run(archive, drive, ArchiveBackup.Kind.DIFFERENTIAL, now = t0)
        assertEquals(ArchiveBackup.Kind.FULL, full.kind, "no full backup yet, so a differential becomes a full one")
        assertEquals(3, full.copied)
        val setsDir = ArchiveBackup.setsDir(drive, archive)
        assertEquals(setOf("M 45/S50/2026-12-01/lights/a.fit", "M 45/S50/2026-12-01/lights/b.fit", "M 45/Stacked/m45.fits"),
            files(File(setsDir, "Full 2026-12-08 0200")).keys)

        // Day 2: a new night and a changed stack; b.fit deleted.
        write(archive, "M 45/S50/2026-12-08/lights/c.fit", "cccc", 2_000_000)
        write(archive, "M 45/Stacked/m45.fits", "stack2!", 2_000_000)
        File(archive, "M 45/S50/2026-12-01/lights/b.fit").delete()
        val d1 = ArchiveBackup.run(archive, drive, ArchiveBackup.Kind.DIFFERENTIAL, now = t0.plusDays(1))
        assertEquals(ArchiveBackup.Kind.DIFFERENTIAL, d1.kind)
        assertEquals(2, d1.copied); assertEquals(1, d1.unchanged); assertEquals(1, d1.removed)
        assertEquals(mapOf("M 45/S50/2026-12-08/lights/c.fit" to "cccc", "M 45/Stacked/m45.fits" to "stack2!"),
            files(File(setsDir, "Differential 2026-12-09 0200")))

        // Day 3: one more file. The differential again holds everything changed since the full backup.
        write(archive, "M 31/S50/2026-12-09/lights/d.fit", "dddd", 3_000_000)
        val d2 = ArchiveBackup.run(archive, drive, ArchiveBackup.Kind.DIFFERENTIAL, now = t0.plusDays(2))
        assertEquals(3, d2.copied)
        assertEquals(3, files(File(setsDir, "Differential 2026-12-10 0200")).size)

        // Restore from the full backup and the newest differential only.
        val out = File(archive.parentFile, "restored")
        ArchiveBackup.restore(d2.set!!, out)
        assertEquals(files(archive).filterKeys { !it.endsWith("Thumbs.db") }, files(out))
        assertFailsWith<IOException> { ArchiveBackup.restore(d2.set!!, out) }
    }

    @Test
    fun keepsTheNewestDifferentialsAndFulls() {
        val (archive, drive) = tree()
        ArchiveBackup.run(archive, drive, ArchiveBackup.Kind.FULL, now = t0)
        for (d in 1..4) {
            write(archive, "M 45/new$d.fit", "n$d", 2_000_000L * d)
            ArchiveBackup.run(archive, drive, ArchiveBackup.Kind.DIFFERENTIAL, keepDifferentials = 2, now = t0.plusDays(d.toLong()))
        }
        val setsDir = ArchiveBackup.setsDir(drive, archive)
        assertEquals(listOf("Full 2026-12-08 0200", "Differential 2026-12-11 0200", "Differential 2026-12-12 0200"), ArchiveBackup.sets(setsDir).map { it.name })

        ArchiveBackup.run(archive, drive, ArchiveBackup.Kind.FULL, keepFulls = 1, now = t0.plusDays(5))
        assertEquals(listOf("Full 2026-12-13 0200"), ArchiveBackup.sets(setsDir).map { it.name }, "old full and its differentials go")
    }

    @Test
    fun nextKindStartsANewFullWhenDue() {
        val (archive, drive) = tree()
        val setsDir = ArchiveBackup.setsDir(drive, archive)
        assertEquals(ArchiveBackup.Kind.FULL, ArchiveBackup.nextKind(setsDir, 30))
        ArchiveBackup.run(archive, drive, ArchiveBackup.Kind.FULL, now = t0)
        assertEquals(ArchiveBackup.Kind.DIFFERENTIAL, ArchiveBackup.nextKind(setsDir, 30, t0.plusDays(29)))
        assertEquals(ArchiveBackup.Kind.FULL, ArchiveBackup.nextKind(setsDir, 30, t0.plusDays(30)))
        assertEquals(ArchiveBackup.Kind.DIFFERENTIAL, ArchiveBackup.nextKind(setsDir, 0, t0.plusDays(300)))
    }

    @Test
    fun anInterruptedFullBackupCarriesOn() {
        val (archive, drive) = tree()
        var n = 0
        assertFailsWith<InterruptedException> {
            ArchiveBackup.run(archive, drive, ArchiveBackup.Kind.FULL, now = t0, cancelled = { n++ >= 2 })
        }
        val setsDir = ArchiveBackup.setsDir(drive, archive)
        assertTrue(ArchiveBackup.sets(setsDir).isEmpty(), "an unfinished set doesn't count")
        val r = ArchiveBackup.run(archive, drive, ArchiveBackup.Kind.FULL, now = t0.plusHours(1))
        assertEquals("Full 2026-12-08 0200", r.set!!.name, "the unfinished one is finished, not a second one started")
        assertEquals(3, r.set!!.files.size)
    }

    @Test
    fun refusesABackupFolderInsideTheArchive() {
        val (archive, _) = tree()
        assertFailsWith<IOException> { ArchiveBackup.run(archive, File(archive, "M 45").apply { mkdirs() }, ArchiveBackup.Kind.FULL) }
    }
}
