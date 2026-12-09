package app.fitsmate.data

import android.content.Context
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Field mode: folders copied to the phone or a USB drive that still need to go to FitsMate on the
 * PC (Star Archive server). [PcUploadWorker] sends them once the phone is on WiFi and the PC
 * answers, so a night backed up in the field reaches the archive, and is stacked, when you get home.
 */
object PcQueue {
    /** [tree] is the folder picked as destination; [path] the copied folder inside it; [source] the telescope it came from. */
    data class Entry(val tree: Uri, val path: List<String>, val source: String) {
        val name: String get() = path.lastOrNull() ?: ""
    }

    const val WORK = "pc-upload"
    private const val KEY = "pcQueue"

    @Synchronized
    fun entries(context: Context): List<Entry> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val p = o.getJSONArray("path")
            Entry(Uri.parse(o.getString("tree")), (0 until p.length()).map { p.getString(it) }, o.optString("source", "Telescope"))
        }
    }

    @Synchronized
    fun add(context: Context, items: List<Entry>) = save(context, (entries(context) + items).distinct())

    @Synchronized
    fun remove(context: Context, entry: Entry) = save(context, entries(context) - entry)

    @Synchronized
    fun clear(context: Context) = save(context, emptyList())

    private fun save(context: Context, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { e -> arr.put(JSONObject().put("tree", e.tree.toString()).put("path", JSONArray(e.path)).put("source", e.source)) }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
    }

    /**
     * Starts (or keeps) the job. It runs on WiFi only (subs are big, and home is WiFi) and tries
     * again with backoff while the PC can't be reached, e.g. on the telescope's own WiFi.
     */
    fun schedule(context: Context, now: Boolean = false) {
        val req = OneTimeWorkRequestBuilder<PcUploadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 2, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, if (now) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
    }

    fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(WORK)

    private fun prefs(context: Context) = context.getSharedPreferences("fitsmate", Context.MODE_PRIVATE)
}
