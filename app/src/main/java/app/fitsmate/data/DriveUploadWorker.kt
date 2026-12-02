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

/** Uploads queued phone/USB folders to My Drive/FitsMate, keeping the folder layout. */
class DriveUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val entries = DriveQueue.entries(applicationContext)
        if (entries.isEmpty()) return@withContext Result.success()
        val token = DriveAuth.silentToken(applicationContext)
            ?: return@withContext Result.failure(workDataOf(KEY_MESSAGE to "Sign in to Google again: open FitsMate and tap Upload now."))
        runCatching { setForeground(foregroundInfo("Preparing upload…", 0, 0)) }

        val dest = DriveDestination(token, null)
        var waitingForDrive = false
        for ((i, entry) in entries.withIndex()) {
            val root = DocumentFile.fromTreeUri(applicationContext, entry.tree)
            val folder = entry.path.fold(root as DocumentFile?) { d, name -> d?.findFile(name) }
            if (root == null || !root.exists() || folder == null) {
                // The USB drive is probably unplugged: keep the entry and try again later.
                waitingForDrive = true
                continue
            }
            try {
                val files = walk(folder, entry.path)
                var done = 0L
                val total = files.sumOf { it.first.length() }
                for ((file, folders) in files) {
                    coroutineContext.ensureActive()
                    val name = file.name ?: continue
                    if (dest.existingSize(folders, name) == file.length()) { done += file.length(); continue }
                    val label = "${entry.name} (${i + 1} of ${entries.size})"
                    applicationContext.contentResolver.openInputStream(file.uri)?.use { input ->
                        val start = done
                        dest.put(folders, name, file.length(), input) { n ->
                            val pct = if (total > 0) ((start + n) * 100 / total).toInt() else 0
                            setProgressAsync(workDataOf(KEY_MESSAGE to "Uploading $label: $pct%", KEY_PERCENT to pct))
                        }
                    } ?: throw IOException("Could not read $name")
                    done += file.length()
                    runCatching { setForeground(foregroundInfo("Uploading $label", (done * 100 / total.coerceAtLeast(1)).toInt(), 100)) }
                }
                DriveQueue.remove(applicationContext, entry)
            } catch (e: DriveAuthException) {
                return@withContext Result.failure(workDataOf(KEY_MESSAGE to "Sign in to Google again: open FitsMate and tap Upload now."))
            } catch (e: IOException) {
                // Lost internet part-way: try again later; finished files are skipped next time.
                return@withContext Result.retry()
            }
        }
        if (waitingForDrive) Result.retry() else Result.success()
    }

    /** All files under [dir], each with its folder path relative to the destination root. */
    private fun walk(dir: DocumentFile, path: List<String>): List<Pair<DocumentFile, List<String>>> =
        dir.listFiles().flatMap { f ->
            when {
                f.isDirectory -> walk(f, path + (f.name ?: return@flatMap emptyList()))
                f.isFile -> listOf(f to path)
                else -> emptyList()
            }
        }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("Uploading to Google Drive", 0, 0)

    private fun foregroundInfo(text: String, progress: Int, max: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Google Drive uploads", NotificationManager.IMPORTANCE_LOW))
        }
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("FitsMate")
            .setContentText(text)
            .setOngoing(true)
            .setProgress(max, progress, max == 0)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, n)
    }

    companion object {
        const val KEY_MESSAGE = "message"
        const val KEY_PERCENT = "percent"
        private const val CHANNEL = "uploads"
        private const val NOTIFICATION_ID = 42
    }
}
