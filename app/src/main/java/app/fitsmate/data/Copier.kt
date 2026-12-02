package app.fitsmate.data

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
 * Copies a [CopyPlan] from the scope into a [Destination], recreating DWARF's folders. Files already
 * there with the same size are skipped, so an interrupted copy can simply be started again.
 */
class Copier(private val client: ScopeClient) {
    /**
     * With [deleteAfterCopy], each listed scope file is deleted once its copy is verified (same size),
     * making this a move. Files not listed (such as the shared dark library) are never deleted.
     */
    suspend fun copy(
        plan: CopyPlan,
        dest: Destination,
        deleteAfterCopy: Set<String> = emptySet(),
        onProgress: (CopyProgress) -> Unit,
    ): CopyResult {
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
                if (dest.existingSize(item.folders, item.name) == item.entry.size) {
                    skipped++
                    bytesDone += item.entry.size
                    removeFromScope(item.entry.path)
                    return@forEachIndexed
                }
                val startBytes = bytesDone
                val ctx = currentCoroutineContext()
                var lastReport = 0L
                val written = client.read(item.entry.path) { input ->
                    dest.put(item.folders, item.name, item.entry.size, input) { n ->
                        ctx.ensureActive()
                        if (n - lastReport > 1_000_000) {
                            lastReport = n
                            onProgress(CopyProgress(index, plan.items.size, startBytes + n, total, item.name, skipped))
                        }
                    }
                }
                if (written != item.entry.size) {
                    runCatching { dest.remove(item.folders, item.name) }
                    throw IOException("size mismatch ($written of ${item.entry.size} bytes)")
                }
                bytesDone = startBytes + written
                copied++
                removeFromScope(item.entry.path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: DriveAuthException) {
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
}
