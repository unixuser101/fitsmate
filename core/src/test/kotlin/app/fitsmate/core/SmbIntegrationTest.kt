package app.fitsmate.core

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Runs against a real SMB server when SMB_TEST_PORT is set, e.g. impacket's smbserver.py serving
 * the Seestar layout as "EMMC Images". Skipped otherwise.
 */
class SmbIntegrationTest {
    @Test
    fun readsSeestarShare() {
        val port = System.getenv("SMB_TEST_PORT")?.toIntOrNull() ?: return
        SmbScopeClient("127.0.0.1", port = port).use { c ->
            c.connect()
            val sessions = SessionScanner(c).scan("/")
            assertEquals(listOf("M 45", "M 42"), sessions.map { it.title })
            val bytes = c.read(sessions[0].mainImage!!.path) { it.readBytes() }
            assertEquals(800, bytes.size)
            c.delete("/MyWorks/M 42/Stacked_30_M 42_10.0s_LP_20241102-221000.jpg")
            assertEquals(1, c.list("/MyWorks/M 42").size)
        }
    }
}
