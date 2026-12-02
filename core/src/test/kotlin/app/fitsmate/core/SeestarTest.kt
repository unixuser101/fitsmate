package app.fitsmate.core

import java.io.File
import java.io.InputStream
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A ScopeClient over a local folder, for layout tests. */
class LocalScopeClient(private val root: File) : ScopeClient {
    private fun f(path: String) = File(root, path.trim('/'))
    override fun list(path: String) = f(path).listFiles().orEmpty().map {
        RemoteEntry(joinPath(path, it.name), it.isDirectory, if (it.isDirectory) 0 else it.length(), it.lastModified())
    }
    override fun <T> read(path: String, block: (InputStream) -> T): T = f(path).inputStream().use(block)
    override fun delete(path: String) { f(path).delete() }
    override fun removeDirectory(path: String) = f(path).delete()
    override fun close() {}
}

/** Builds the Seestar S50 layout in [dir]. */
fun seestarLayout(dir: File): File {
    fun put(path: String, size: Int) = File(dir, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(size)) }
    put("MyWorks/M 45/Stacked_120_M 45_10.0s_IRCUT_20241230-205501.fit", 5000)
    put("MyWorks/M 45/Stacked_120_M 45_10.0s_IRCUT_20241230-205501.jpg", 800)
    put("MyWorks/M 45/Stacked_120_M 45_10.0s_IRCUT_20241230-205501_thn.jpg", 50)
    put("MyWorks/M 45_sub/Light_M 45_10.0s_IRCUT_20241230-203015.fit", 2000)
    put("MyWorks/M 45_sub/Light_M 45_10.0s_IRCUT_20241230-203025.fit", 2000)
    put("MyWorks/M 42/Stacked_30_M 42_10.0s_LP_20241102-221000.fit", 4000)
    put("MyWorks/M 42/Stacked_30_M 42_10.0s_LP_20241102-221000.jpg", 700)
    return dir
}

class SeestarTest {
    @Test
    fun framesAndTargets() {
        val f = DwarfNames.parseFrame("Light_M 45_10.0s_IRCUT_20241230-203015.fit")!!
        assertEquals("M 45", f.target); assertEquals(10.0, f.exposureSeconds); assertEquals("IRCUT", f.filter)
        assertEquals(LocalDateTime.of(2024, 12, 30, 20, 30, 15), f.takenAt)
        assertEquals(null, DwarfNames.parseFrame("Stacked_120_M 45_10.0s_IRCUT_20241230-205501.fit"))
    }

    @Test
    fun targetAndSubFolderAreOneSession() {
        val dir = seestarLayout(kotlin.io.path.createTempDirectory().toFile())
        val sessions = SessionScanner(LocalScopeClient(dir)).scan("/")
        assertEquals(listOf("M 45", "M 42"), sessions.map { it.title })
        val m45 = sessions[0]
        assertEquals(5, m45.files.size)
        assertEquals(2, m45.lightFrames.size)
        assertEquals("Stacked_120_M 45_10.0s_IRCUT_20241230-205501_thn.jpg", m45.thumbnail?.name)
        assertEquals("Stacked_120_M 45_10.0s_IRCUT_20241230-205501.jpg", m45.mainImage?.name)
        assertEquals(10.0, m45.info.exposureSeconds)
        val stackedOnly = CopyPlan.of(listOf(m45), skipLightFrames = true)
        assertTrue(stackedOnly.items.none { it.name.startsWith("Light_") })
        assertEquals(listOf("MyWorks", "M 45_sub"), CopyPlan.of(listOf(m45)).items.first { it.name.startsWith("Light_") }.folders)
    }
}
