package app.fitsmate.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import app.fitsmate.core.RemoteEntry
import app.fitsmate.core.ScopeClient
import app.fitsmate.core.joinPath
import java.io.IOException
import java.io.InputStream

/**
 * A phone or USB folder seen as if it were a telescope, so copies can be browsed, reviewed and
 * cleaned up with the same screens. Paths are `/`-rooted inside the picked folder.
 */
class DocumentScopeClient(private val context: Context, tree: Uri) : ScopeClient {
    private val root = DocumentFile.fromTreeUri(context, tree) ?: throw IOException("Can't open that folder")
    private val cache = HashMap<String, DocumentFile>()

    override val brand: String = root.name ?: "Folder"

    private fun find(path: String): DocumentFile {
        val clean = path.trim('/')
        if (clean.isEmpty()) return root
        cache[clean]?.let { return it }
        val parent = find(clean.substringBeforeLast('/', ""))
        val name = clean.substringAfterLast('/')
        val f = parent.listFiles().firstOrNull { it.name == name } ?: throw IOException("Not found: $path")
        cache[clean] = f
        return f
    }

    override fun list(path: String): List<RemoteEntry> {
        val dir = find(path)
        return dir.listFiles().mapNotNull { f ->
            val name = f.name ?: return@mapNotNull null
            val p = joinPath(if (path.isEmpty()) "/" else path, name)
            cache[p.trim('/')] = f
            RemoteEntry(p, f.isDirectory, if (f.isDirectory) 0 else f.length(), f.lastModified())
        }
    }

    override fun <T> read(path: String, block: (InputStream) -> T): T =
        (context.contentResolver.openInputStream(find(path).uri) ?: throw IOException("Can't read $path")).use(block)

    override fun delete(path: String) {
        if (!find(path).delete()) throw IOException("Could not delete $path")
        cache.remove(path.trim('/'))
    }

    override fun removeDirectory(path: String): Boolean {
        val d = runCatching { find(path) }.getOrNull() ?: return false
        if (d.listFiles().isNotEmpty()) return false
        return d.delete().also { if (it) cache.remove(path.trim('/')) }
    }

    override fun close() {}
}
