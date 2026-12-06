package app.fitsmate.desktop

import app.fitsmate.core.CopyPlan
import app.fitsmate.core.DeleteRefusedException
import app.fitsmate.core.ScopeClient
import java.io.File
import java.io.IOException

data class CopyProgress(val filesDone: Int, val filesTotal: Int, val bytesDone: Long, val bytesTotal: Long, val currentFile: String?)

data class CopyResult(val copied: Int, val skipped: Int, val failed: List<String>, val bytes: Long, val deleted: Int, val deleteRefused: String?)

/**
 * Copies a [CopyPlan] into a folder on this computer, recreating the telescope's folders. Files
 * already there with the same size are skipped, so an interrupted copy can be started again.
 * With [deleteAfterCopy], each listed file is deleted from the telescope once its copy is verified.
 */
class Copier(private val client: ScopeClient) {
    fun copy(
        plan: CopyPlan,
        dest: File,
        deleteAfterCopy: Set<String>,
        isCancelled: () -> Boolean,
        onProgress: (CopyProgress) -> Unit,
    ): CopyResult {
        var bytesDone = 0L
        var copied = 0; var skipped = 0; var deleted = 0
        var deleteRefused: String? = null
        val failed = ArrayList<String>()
        val deletedPaths = ArrayList<String>()
        fun removeFromScope(path: String) {
            if (path !in deleteAfterCopy || deleteRefused != null) return
            try { client.delete(path); deleted++; deletedPaths += path } catch (e: DeleteRefusedException) { deleteRefused = e.message } catch (e: IOException) { failed += "$path: copied but not deleted (${e.message})" }
        }
        val total = plan.totalBytes
        plan.items.forEachIndexed { index, item ->
            if (isCancelled()) throw InterruptedException("Cancelled")
            onProgress(CopyProgress(index, plan.items.size, bytesDone, total, item.name))
            val dir = File(dest, item.folders.joinToString(File.separator)).apply { mkdirs() }
            val target = File(dir, item.name)
            try {
                if (target.isFile && target.length() == item.entry.size) {
                    skipped++; bytesDone += item.entry.size; removeFromScope(item.entry.path); return@forEachIndexed
                }
                val tmp = File(dir, item.name + ".part")
                val start = bytesDone
                var last = 0L
                val written = client.read(item.entry.path) { input ->
                    tmp.outputStream().buffered(1 shl 16).use { out ->
                        val buf = ByteArray(1 shl 16)
                        var n = 0L
                        while (true) {
                            val r = input.read(buf); if (r < 0) break
                            out.write(buf, 0, r); n += r
                            if (n - last > 1_000_000) {
                                if (isCancelled()) throw InterruptedException("Cancelled")
                                last = n; onProgress(CopyProgress(index, plan.items.size, start + n, total, item.name))
                            }
                        }
                        n
                    }
                }
                if (written != item.entry.size) { tmp.delete(); throw IOException("size mismatch ($written of ${item.entry.size} bytes)") }
                target.delete()
                if (!tmp.renameTo(target)) throw IOException("could not rename ${tmp.name}")
                bytesDone = start + written
                copied++
                removeFromScope(item.entry.path)
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                failed += "${item.entry.path}: ${e.message}"
                bytesDone += item.entry.size
            }
        }
        deletedPaths.flatMap { p -> generateSequence(p.substringBeforeLast('/')) { it.substringBeforeLast('/', "").ifEmpty { null } }.take(3).toList() }
            .distinct().filter { it.count { c -> c == '/' } >= 2 }.sortedByDescending { it.length }
            .forEach { runCatching { client.removeDirectory(it) } }
        onProgress(CopyProgress(plan.items.size, plan.items.size, bytesDone, total, null))
        return CopyResult(copied, skipped, failed, bytesDone, deleted, deleteRefused)
    }
}
