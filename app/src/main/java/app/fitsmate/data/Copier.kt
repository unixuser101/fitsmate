package app.fitsmate.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import app.fitsmate.core.CopyPlan
import app.fitsmate.core.DeleteRefusedException
import app.fitsmate.core.ScopeClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

data class CopyProgress(
    val filesDone: Int,
    val filesTotal: Int,
    val bytesDone: Long,
    val bytesTotal: Long,
    val currentFile: String?,
    val skipped: Int,
)

data class CopyResult(
    val copied: Int,
    val skipped: Int,
    val failed: List<String>,
    val bytes: Long,
    val deleted: Int = 0,
    /** Set when the scope refused to delete, so files were copied but not moved. */
    val deleteRefused: String? = null,
)

/**
 * Copies a [CopyPlan] from the scope into a folder the user picked (phone storage or a USB drive),
 * recreating DWARF's folders. Files already there with the same size are skipped, so a copy that
 * was interrupted can simply be started again.
 */
class Copier(private val context: Context, private val client: ScopeClient) {
    private val resolver = context.contentResolver
    /** Children of each destination folder, listed once: DocumentFile.findFile is slow. */
    private val listings = HashMap<Uri, MutableMap<String, DocumentFile>>()

    /**
     * With [deleteAfterCopy], each listed scope file is deleted once its copy is verified (same size),
     * making this a move. Files not listed (such as the shared dark library) are never deleted.
     */
    suspend fun copy(
        plan: CopyPlan,
        destination: Uri,
        deleteAfterCopy: Set<String> = emptySet(),
        onProgress: (CopyProgress) -> Unit,
    ): CopyResult {
        val root = DocumentFile.fromTreeUri(context, destination) ?: throw IOException("Can't open the chosen folder")
        if (!root.canWrite()) throw IOException("FitsMate can't write to the chosen folder. Pick it again.")
        var bytesDone = 0L
        var copied = 0
        var skipped = 0
        val failed = ArrayList<String>()
        var deleted = 0
        var deleteRefused: String? = null
        val deletedPaths = ArrayList<String>()
        fun removeFromScope(path: String) {
            if (path !in deleteAfterCopy || deleteRefused != null) return
            try {
                client.delete(path); deleted++; deletedPaths += path
            } catch (e: DeleteRefusedException) {
                deleteRefused = e.message
            } catch (e: IOException) {
                failed += "$path: copied but not deleted (${e.message})"
            }
        }
        val total = plan.totalBytes
        plan.items.forEachIndexed { index, item ->
            currentCoroutineContext().ensureActive()
            onProgress(CopyProgress(index, plan.items.size, bytesDone, total, item.name, skipped))
            try {
                val dir = item.folders.fold(root) { parent, name -> childDir(parent, name) }
                val existing = children(dir)[item.name]
                if (existing != null && existing.isFile && existing.length() == item.entry.size) {
                    skipped++
                    bytesDone += item.entry.size
                    removeFromScope(item.entry.path)
                    return@forEachIndexed
                }
                existing?.delete()
                val target = dir.createFile("application/octet-stream", item.name)
                    ?: throw IOException("Could not create ${item.name}")
                // Some providers append an extension to the name; put the real name back.
                if (target.name != item.name) target.renameTo(item.name)
                children(dir)[item.name] = target
                val startBytes = bytesDone
                var written = 0L
                val ctx = currentCoroutineContext()
                client.read(item.entry.path) { input ->
                    (resolver.openOutputStream(target.uri, "w") ?: throw IOException("Could not write ${item.name}")).use { out ->
                        val buf = ByteArray(256 * 1024)
                        var lastReport = 0L
                        while (true) {
                            ctx.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            written += n
                            if (written - lastReport > 1_000_000) {
                                lastReport = written
                                onProgress(CopyProgress(index, plan.items.size, startBytes + written, total, item.name, skipped))
                            }
                        }
                    }
                }
                if (written != item.entry.size) {
                    target.delete()
                    children(dir).remove(item.name)
                    throw IOException("size mismatch ($written of ${item.entry.size} bytes)")
                }
                bytesDone = startBytes + written
                copied++
                removeFromScope(item.entry.path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += "${item.entry.path}: ${e.message}"
                bytesDone += item.entry.size
            }
        }
        // Tidy up folders a move emptied, deepest first. Folders that still hold files stay.
        deletedPaths.flatMap { p -> generateSequence(p.substringBeforeLast('/')) { it.substringBeforeLast('/', "").ifEmpty { null } }.take(3).toList() }
            .distinct().filter { it.count { c -> c == '/' } >= 2 }.sortedByDescending { it.length }
            .forEach { runCatching { client.removeDirectory(it) } }
        onProgress(CopyProgress(plan.items.size, plan.items.size, bytesDone, total, null, skipped))
        return CopyResult(copied, skipped, failed, bytesDone, deleted, deleteRefused)
    }

    private fun children(dir: DocumentFile): MutableMap<String, DocumentFile> =
        listings.getOrPut(dir.uri) { dir.listFiles().filter { it.name != null }.associateBy { it.name!! }.toMutableMap() }

    private fun childDir(parent: DocumentFile, name: String): DocumentFile {
        val kids = children(parent)
        kids[name]?.takeIf { it.isDirectory }?.let { return it }
        val created = parent.createDirectory(name) ?: throw IOException("Could not create folder $name")
        kids[name] = created
        return created
    }
}
