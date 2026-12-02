package app.fitsmate.data

import android.content.Context
import android.content.Intent
import android.net.Network
import androidx.core.content.FileProvider
import app.fitsmate.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Checks the repo's "latest" GitHub release and installs it over this app (same signing key). */
object Updater {
    data class Release(val build: Int, val apkUrl: String, val size: Long)

    suspend fun latest(network: Network?): Release = withContext(Dispatchers.IO) {
        val c = open(network, "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/tags/latest")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        if (c.responseCode == 404) throw IOException("No release found. The repository must be public for in-app updates.")
        if (c.responseCode !in 200..299) throw IOException("GitHub answered ${c.responseCode}")
        val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        val build = Regex("""build:\s*(\d+)""").find(json.optString("body"))?.groupValues?.get(1)?.toInt()
            ?: Regex("""Build (\d+)""").find(json.optString("name"))?.groupValues?.get(1)?.toInt() ?: 0
        val assets = json.getJSONArray("assets")
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.getString("name").endsWith(".apk") }
            ?: throw IOException("The latest release has no APK")
        Release(build, apk.getString("browser_download_url"), apk.optLong("size"))
    }

    val currentBuild: Int get() = BuildConfig.VERSION_CODE

    /** Downloads the APK and opens Android's installer. */
    suspend fun install(context: Context, release: Release, network: Network?, onProgress: (Float) -> Unit) {
        val dir = File(context.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, "fitsmate-${release.build}.apk")
        withContext(Dispatchers.IO) {
            var url = release.apkUrl
            var c: HttpURLConnection
            // GitHub redirects to its download host; follow by hand so it stays on the chosen network.
            var hops = 0
            while (true) {
                c = open(network, url)
                c.instanceFollowRedirects = false
                if (c.responseCode in 300..399 && hops++ < 5) { url = c.getHeaderField("Location"); c.disconnect(); continue }
                break
            }
            if (c.responseCode !in 200..299) throw IOException("Download failed (${c.responseCode})")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: release.size
            c.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress(done.toFloat() / total)
                    }
                }
            }
        }
        val uri = FileProvider.getUriForFile(context, "app.fitsmate.files", file)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun open(network: Network?, url: String): HttpURLConnection =
        ((network?.openConnection(URL(url)) ?: URL(url).openConnection()) as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
        }
}
