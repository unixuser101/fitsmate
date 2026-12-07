package app.fitsmate.desktop

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.zip.ZipInputStream

/**
 * Updates FitsMate in place from the "latest" GitHub release, so a new build doesn't need a
 * manual download:
 * - installed with the MSI: downloads the new MSI and runs it (Windows upgrades the install),
 * - the no-install ZIP: downloads the new ZIP and copies it over the app's folder.
 * Either way a small script waits for this app to close, applies the update and starts it again.
 */
object Updater {
    data class Release(val build: Int, val msiUrl: String?, val zipUrl: String?)

    private const val API = "https://api.github.com/repos/${BuildInfo.REPO}/releases/tags/latest"

    fun latest(): Release? {
        val c = URI(API).toURL().openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.connectTimeout = 8000; c.readTimeout = 8000
        val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        val build = Regex("build: ?(\\d+)").find(json.optString("body"))?.groupValues?.get(1)?.toInt() ?: return null
        val assets = json.optJSONArray("assets")
        fun url(name: String): String? {
            if (assets == null) return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").equals(name, true)) return a.optString("browser_download_url").ifEmpty { null }
            }
            return null
        }
        return Release(build, url("FitsMate-windows.msi"), url("FitsMate-windows.zip"))
    }

    val isWindows get() = System.getProperty("os.name").orEmpty().startsWith("Windows", true)

    /** The folder holding FitsMate.exe, when running from a packaged app (not a dev run). */
    val appDir: File? get() = (System.getProperty("jpackage.app-path") ?: ProcessHandle.current().info().command().orElse(null))
        ?.let { File(it).absoluteFile }?.takeIf { it.name.equals("FitsMate.exe", true) }?.parentFile

    /** True when the MSI installed this copy (under Program Files); false for the unzipped portable copy. */
    fun installedWithMsi(dir: File): Boolean {
        val roots = listOf("ProgramFiles", "ProgramW6432", "ProgramFiles(x86)").mapNotNull { System.getenv(it) }.map { File(it).absolutePath.lowercase() }
        val p = dir.absolutePath.lowercase()
        return roots.any { p.startsWith(it + File.separator) } || !File(dir, "app").canWrite()
    }

    /** Can this copy update itself? Otherwise the banner opens the download page. */
    val canSelfUpdate get() = isWindows && appDir != null

    /**
     * Downloads the update and starts the script that applies it once the app exits.
     * Returns normally when the app should now quit.
     */
    fun downloadAndApply(
        r: Release,
        dir: File = appDir ?: throw IOException("This copy of FitsMate can't update itself. Download the new build instead."),
        msi: Boolean = installedWithMsi(dir),
        onProgress: (Float) -> Unit,
    ): File {
        val work = File(System.getProperty("java.io.tmpdir"), "FitsMate-update-${r.build}").apply { deleteRecursively(); mkdirs() }
        val pid = ProcessHandle.current().pid()
        val exe = File(dir, "FitsMate.exe")
        val apply: String
        val useMsi = r.msiUrl != null && (msi || r.zipUrl == null)
        if (useMsi) {
            val msi = File(work, "FitsMate-windows.msi")
            download(r.msiUrl!!, msi, onProgress)
            apply = "msiexec /i \"${msi.path}\" /passive /norestart"
        } else {
            val url = r.zipUrl ?: throw IOException("The latest release has no Windows download.")
            val zip = File(work, "FitsMate-windows.zip")
            download(url, zip, onProgress)
            val out = File(work, "unzipped")
            unzip(zip, out)
            val newApp = out.walkTopDown().maxDepth(3).firstOrNull { File(it, "FitsMate.exe").isFile }
                ?: throw IOException("The download doesn't contain FitsMate.exe.")
            apply = "robocopy \"${newApp.path}\" \"${dir.path}\" /MIR /R:5 /W:1 /NFL /NDL /NJH /NJS /NP >nul"
        }
        val script = File(work, "update.cmd")
        script.writeText(
            """
            @echo off
            title Updating FitsMate
            :wait
            tasklist /FI "PID eq $pid" 2>nul | find "$pid" >nul && (timeout /t 1 /nobreak >nul & goto wait)
            $apply
            start "" "${exe.path}"
            """.trimIndent().replace("\n", "\r\n") + "\r\n",
        )
        // "start" detaches the script so it outlives this process.
        ProcessBuilder("cmd.exe", "/c", "start", "\"FitsMate update\"", "/min", "cmd.exe", "/c", script.path)
            .directory(work).start()
        return script
    }

    private fun download(url: String, to: File, onProgress: (Float) -> Unit) {
        var u = url
        repeat(5) {
            val c = URI(u).toURL().openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000; c.readTimeout = 30000
            val code = c.responseCode
            if (code in 300..399) { u = c.getHeaderField("Location") ?: throw IOException("Download redirect without a location"); c.disconnect(); return@repeat }
            if (code != 200) throw IOException("Download failed: HTTP $code")
            val total = c.contentLengthLong
            val part = File(to.path + ".part")
            c.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (total > 0) onProgress(done.toFloat() / total)
                    }
                }
            }
            if (total > 0 && part.length() != total) throw IOException("Download was cut short. Try again.")
            if (!part.renameTo(to)) throw IOException("Could not save the download")
            return
        }
        throw IOException("Too many redirects")
    }

    private fun unzip(zip: File, dest: File) {
        val root = dest.canonicalFile
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val f = File(root, e.name).canonicalFile
                if (!f.path.startsWith(root.path + File.separator)) throw IOException("Bad entry in the download: ${e.name}")
                if (e.isDirectory) f.mkdirs() else { f.parentFile.mkdirs(); f.outputStream().use { z.copyTo(it) } }
            }
        }
    }
}
