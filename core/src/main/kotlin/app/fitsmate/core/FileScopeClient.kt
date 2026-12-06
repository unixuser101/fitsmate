package app.fitsmate.core

import java.io.File
import java.io.IOException
import java.io.InputStream

/** A folder on this computer (or a USB drive) seen as if it were a telescope. */
class FileScopeClient(private val root: File) : ScopeClient {
    override val brand: String = root.name.ifEmpty { root.path }

    private fun f(path: String) = File(root, path.trim('/'))

    /** The real file behind a path, so it can be opened without copying. */
    fun fileOf(path: String): File = f(path)

    override fun list(path: String): List<RemoteEntry> = f(path).listFiles().orEmpty().map {
        RemoteEntry(joinPath(if (path.isEmpty()) "/" else path, it.name), it.isDirectory, if (it.isDirectory) 0 else it.length(), it.lastModified())
    }

    override fun <T> read(path: String, block: (InputStream) -> T): T = f(path).inputStream().buffered(1 shl 16).use(block)

    override fun delete(path: String) {
        if (!f(path).delete()) throw IOException("Could not delete $path")
    }

    override fun removeDirectory(path: String): Boolean = f(path).let { it.isDirectory && it.list().isNullOrEmpty() && it.delete() }

    override fun close() {}
}
