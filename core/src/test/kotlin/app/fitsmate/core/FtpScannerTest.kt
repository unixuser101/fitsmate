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
        listOf("/", "/Astronomy", m31, "$m31/thumbnail", m42, "/Burst", "/Videos").forEach { fs.add(DirectoryEntry(it)) }
        fs.add(FileEntry("$m31/stacked.jpg", "J".repeat(5000)))
        fs.add(FileEntry("$m31/stacked_thumbnail.jpg", "t".repeat(100)))
        fs.add(FileEntry("$m31/thumbnail/raw_0001.jpg", "r".repeat(50)))
        fs.add(FileEntry("$m31/shotsInfo.json", """{"target":"M 31"}"""))
        fs.add(FileEntry("$m31/stacked.fits").also { it.setContents(fits) })
        fs.add(FileEntry("$m42/stacked.jpg", "J".repeat(4000)))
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
            assertEquals(listOf("M 42", "M 31", "Videos"), sessions.map { it.title })
            val s31 = sessions[1]
            assertEquals(SessionKind.ASTRO, s31.kind)
            assertEquals("stacked_thumbnail.jpg", s31.thumbnail?.name)
            assertEquals("stacked.jpg", s31.mainImage?.name)
            assertEquals(1, s31.count(FileKind.FITS))
        }
    }

    @Test
    fun downloadsFilesAndKeepsConnectionUsable() {
        client().use { c ->
            val bytes = c.read("$m31/stacked.fits") { it.readBytes() }
            assertContentEquals(fits, bytes)
            val preview = c.read("$m31/stacked.fits") { Fits.readPreview(it) }
            assertEquals(16, preview.width)
            assertEquals(5, c.list(m31).size) // 4 files + thumbnail folder
        }
    }
}
