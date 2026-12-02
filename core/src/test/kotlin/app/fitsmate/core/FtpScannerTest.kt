package app.fitsmate.core

import org.mockftpserver.fake.FakeFtpServer
import org.mockftpserver.fake.UserAccount
import org.mockftpserver.fake.filesystem.DirectoryEntry
import org.mockftpserver.fake.filesystem.FileEntry
import org.mockftpserver.fake.filesystem.UnixFakeFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** Runs the real FTP client against a fake server laid out like a DWARF mini. */
class FtpScannerTest {
    private val server = FakeFtpServer()
    private val m31 = "/Astronomy/DWARF_RAW_TELE_M 31_EXP_30_GAIN_70_2025-10-24-22-41-19-941"
    private val m42 = "/Astronomy/DWARF_RAW_TELE_M 42_EXP_15_GAIN_80_2025-11-01-21-00-00-000"
    private val fits = fitsBytes(16, 16) { _, x, y -> 1000 + x * y }

    @BeforeTest
    fun start() {
        val fs = UnixFakeFileSystem()
        listOf("/", "/Astronomy", m31, "$m31/thumbnail", "$m31/raw", m42, "/Astronomy/DWARF_DARK", "/Astronomy/DWARF_DARK/cam_0", "/Burst", "/Videos").forEach { fs.add(DirectoryEntry(it)) }
        fs.add(FileEntry("$m31/stacked.jpg", "J".repeat(5000)))
        fs.add(FileEntry("$m31/stacked_thumbnail.jpg", "t".repeat(100)))
        fs.add(FileEntry("$m31/thumbnail/raw_0001.jpg", "r".repeat(50)))
        fs.add(FileEntry("$m31/shotsInfo.json", """{"target":"M 31"}"""))
        fs.add(FileEntry("$m31/stacked.fits").also { it.setContents(fits) })
        fs.add(FileEntry("$m31/raw/frame_0001.fits", "f".repeat(300)))
        fs.add(FileEntry("$m42/stacked.jpg", "J".repeat(4000)))
        fs.add(FileEntry("/Astronomy/DWARF_DARK/cam_0/dark_exp_30.000000_gain_70_bin_1_10C_stack_2.fits", "d".repeat(200)))
        fs.add(FileEntry("/Videos/DWARF_TELE_2025-11-02-09-00-01.mp4", "v".repeat(10)))
        server.fileSystem = fs
        server.addUserAccount(UserAccount("anonymous", "fitsmate@", "/").also { it.isPasswordRequiredForLogin = false })
        server.serverControlPort = 0
        server.start()
    }

    @AfterTest
    fun stop() = server.stop()

    private fun client() = FtpScopeClient(host = "127.0.0.1", port = server.serverControlPort).also { it.connect() }

    @Test
    fun scansSessionsNewestFirst() {
        client().use { c ->
            val sessions = SessionScanner(c).scan("/")
            assertEquals(listOf("M 42", "M 31"), sessions.take(2).map { it.title })
            assertEquals(setOf("cam_0", "Videos"), sessions.drop(2).map { it.title }.toSet())
            assertEquals(SessionKind.DARK, sessions.first { it.title == "cam_0" }.kind)
            val s31 = sessions[1]
            assertEquals(SessionKind.ASTRO, s31.kind)
            // Everything under a capture folder belongs to it, raw frames included.
            assertEquals(6, s31.files.size)
            val plan = CopyPlan.of(listOf(s31))
            assertEquals(listOf("Astronomy", "DWARF_RAW_TELE_M 31_EXP_30_GAIN_70_2025-10-24-22-41-19-941", "raw"),
                plan.items.first { it.name == "frame_0001.fits" }.folders)
            assertEquals(s31.totalBytes, plan.totalBytes)
            assertEquals("stacked_thumbnail.jpg", s31.thumbnail?.name)
            assertEquals("stacked.jpg", s31.mainImage?.name)
            assertEquals(2, s31.count(FileKind.FITS)) // stack + one raw frame
        }
    }

    @Test
    fun downloadsFilesAndKeepsConnectionUsable() {
        client().use { c ->
            val bytes = c.read("$m31/stacked.fits") { it.readBytes() }
            assertContentEquals(fits, bytes)
            val preview = c.read("$m31/stacked.fits") { Fits.readPreview(it) }
            assertEquals(16, preview.width)
            assertEquals(6, c.list(m31).size) // 4 files + thumbnail and raw folders
        }
    }

    @Test
    fun deletesFilesAndEmptyFolders() {
        client().use { c ->
            c.delete("$m42/stacked.jpg")
            assertEquals(0, c.list(m42).size)
            assertEquals(true, c.removeDirectory(m42))
        }
    }

    @Test
    fun readOnlyServerRefusesDelete() {
        val ro = FakeFtpServer()
        val fs = UnixFakeFileSystem()
        fs.add(DirectoryEntry("/").also { it.permissions = org.mockftpserver.fake.filesystem.Permissions("r-xr-xr-x") })
        fs.add(FileEntry("/a.jpg", "x").also { it.permissions = org.mockftpserver.fake.filesystem.Permissions("r--r--r--") })
        ro.fileSystem = fs
        ro.addUserAccount(UserAccount("anonymous", "fitsmate@", "/").also { it.isPasswordRequiredForLogin = false })
        ro.serverControlPort = 0
        ro.start()
        try {
            FtpScopeClient(host = "127.0.0.1", port = ro.serverControlPort).also { it.connect() }.use { c ->
                kotlin.test.assertFailsWith<DeleteRefusedException> { c.delete("/a.jpg") }
            }
        } finally { ro.stop() }
    }

    @Test
    fun reconnectsAfterTheServerDropsTheConnection() {
        client().use { c ->
            c.list(m31)
            // Restart the server: the client's sockets die, like the scope dropping an idle session.
            val port = server.serverControlPort
            server.stop()
            server.serverControlPort = port
            server.start()
            assertEquals(6, c.list(m31).size)
            c.ensureAlive()
            assertEquals(4000, c.read("$m42/stacked.jpg") { it.readBytes() }.size)
        }
    }

    @Test
    fun finderRecognisesTheScope() {
        val found = ScopeFinder(port = server.serverControlPort, smbPort = 1).scan(listOf("127.0.0.1", "192.0.2.1"))
        assertEquals(1, found.size)
        assertEquals(true, found[0].looksLikeDwarf)
        assertEquals("127.0.0.1", found[0].host)
    }
}
