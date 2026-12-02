package app.fitsmate.data

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Folders copied to the phone or a USB drive that still need to go to Google Drive. Kept in
 * preferences so they survive restarts; [DriveUploadWorker] empties it when there is internet.
 */
object DriveQueue {
    /** [tree] is the folder picked as destination; [path] the copied folder inside it, e.g. Astronomy/DWARF_RAW_…. */
    data class Entry(val tree: Uri, val path: List<String>) {
        val name: String get() = path.lastOrNull() ?: ""
    }

    const val WORK = "drive-upload"
    private const val KEY = "driveQueue"

    @Synchronized
    fun entries(context: Context): List<Entry> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val p = o.getJSONArray("path")
            Entry(Uri.parse(o.getString("tree")), (0 until p.length()).map { p.getString(it) })
        }
    }

    @Synchronized
    fun add(context: Context, items: List<Entry>) {
        val all = (entries(context) + items).distinct()
        save(context, all)
    }

    @Synchronized
    fun remove(context: Context, entry: Entry) = save(context, entries(context) - entry)

    @Synchronized
    fun clear(context: Context) = save(context, emptyList())

    private fun save(context: Context, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { e -> arr.put(JSONObject().put("tree", e.tree.toString()).put("path", JSONArray(e.path))) }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
    }

    /** Starts (or keeps) the upload job; it waits for a network and retries with backoff. */
    fun schedule(context: Context, expedite: Boolean = false) {
        val req = OneTimeWorkRequestBuilder<DriveUploadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 1, java.util.concurrent.TimeUnit.MINUTES)
            .apply { if (expedite) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, if (expedite) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
    }

    fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(WORK)

    private fun prefs(context: Context) = context.getSharedPreferences("fitsmate", Context.MODE_PRIVATE)
}
