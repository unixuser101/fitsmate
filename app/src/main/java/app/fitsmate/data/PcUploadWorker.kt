package app.fitsmate.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Sends queued phone/USB folders ([PcQueue]) to FitsMate on the PC once it answers, then asks it
 * to file them into the Star Archive (and stack them, as the PC is set to). Only the FITS files go:
 * subs and darks, which is what the archive keeps.
 */
class PcUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val entries = PcQueue.entries(applicationContext)
        if (entries.isEmpty()) return@withContext Result.success()
        val prefs = applicationContext.getSharedPreferences("fitsmate", Context.MODE_PRIVATE)
        val address = prefs.getString("serverAddress", "").orEmpty(); val key = prefs.getString("serverKey", "").orEmpty()
        if (address.isBlank() || key.isBlank()) return@withContext Result.failure(workDataOf(KEY_MESSAGE to "Set up Star Archive on PC first."))
        val server = ArchiveServerClient(address, key)
        // Not home yet (or the PC is off): try again later.
        try { server.hello() } catch (e: IOException) { return@withContext Result.retry() }
        runCatching { setForeground(foregroundInfo("Sending to the PC…", 0, 0)) }

        var waitingForDrive = false
        var sent = 0
        for ((i, entry) in entries.withIndex()) {
            val root = DocumentFile.fromTreeUri(applicationContext, entry.tree)
            val folder = entry.path.fold(root as DocumentFile?) { d, name -> d?.findFile(name) }
            if (root == null || !root.exists() || folder == null) { waitingForDrive = true; continue }
            try {
                val dest = ServerDestination(server, entry.source)
                val files = walk(folder, entry.path).filter { (f, _) -> f.name?.substringAfterLast('.', "")?.lowercase() in setOf("fits", "fit", "fts") }
                val total = files.sumOf { it.first.length() }
                var done = 0L
                for ((file, folders) in files) {
                    coroutineContext.ensureActive()
                    val name = file.name ?: continue
                    if (dest.existingSize(folders, name) == file.length()) { done += file.length(); continue }
                    applicationContext.contentResolver.openInputStream(file.uri)?.use { input ->
                        dest.put(folders, name, file.length(), input) {}
                    } ?: throw IOException("Could not read $name")
                    done += file.length(); sent++
                    runCatching { setForeground(foregroundInfo("Sending ${entry.name} to the PC (${i + 1} of ${entries.size})", (done * 100 / total.coerceAtLeast(1)).toInt(), 100)) }
                }
                PcQueue.remove(applicationContext, entry)
            } catch (e: IOException) {
                // Left home WiFi part-way: try again later; files already sent are skipped.
                return@withContext Result.retry()
            }
        }
        // File (and, as the PC is set, stack) what arrived.
        runCatching { server.fileUploads() }
        if (waitingForDrive) Result.retry() else Result.success(workDataOf(KEY_MESSAGE to "Sent $sent files to the PC."))
    }

    private fun walk(dir: DocumentFile, path: List<String>): List<Pair<DocumentFile, List<String>>> =
        dir.listFiles().flatMap { f ->
            when {
                f.isDirectory -> walk(f, path + (f.name ?: return@flatMap emptyList()))
                f.isFile -> listOf(f to path)
                else -> emptyList()
            }
        }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("Sending to the PC", 0, 0)

    private fun foregroundInfo(text: String, progress: Int, max: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Sending to the PC", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("FitsMate")
            .setContentText(text)
            .setOngoing(true)
            .setProgress(max, progress, max == 0)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(NOTIFICATION_ID, n)
    }

    companion object {
        const val KEY_MESSAGE = "message"
        private const val CHANNEL = "pc-uploads"
        private const val NOTIFICATION_ID = 43
    }
}
