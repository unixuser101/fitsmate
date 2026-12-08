package app.fitsmate.desktop

import app.fitsmate.core.ArchivePlan
import app.fitsmate.core.FileScopeClient
import app.fitsmate.core.Fits
import app.fitsmate.core.FolderScheme
import app.fitsmate.core.LibraryTree
import app.fitsmate.core.ScopeIdentity
import app.fitsmate.core.SessionKind
import app.fitsmate.core.SessionScanner
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Star Archive server: FitsMate on the PC listens on a port so the phone app (or any browser on
 * the home network or over Tailscale) can upload subs into the archive, see the Library, and stack.
 *
 * Plain HTTP, because one port carries uploads, the Library and the web page alike, works through
 * Tailscale and home routers without FTP's extra data ports, and can resume: the phone asks what is
 * already there before sending a file. Every request but [hello][handle] needs the pass code, as the
 * `X-FitsMate-Key` header or the `fitsmate_key` cookie the web page sets.
 *
 * Uploads land in an inbox beside the archive (`FitsMate Incoming`), then [fileInbox] files the
 * raw subs and darks into the archive as Object\Scope\Date\lights, as Add to archive does.
 */
class ArchiveServer(private val app: AppState) {
    private var http: HttpServer? = null
    private var pool: ExecutorService? = null
    private val filing = AtomicBoolean(false)
    @Volatile private var filingStatus: String? = null
    @Volatile private var lastFiled: String? = null
    @Volatile private var uploading: String? = null

    val running: Boolean get() = http != null

    @Synchronized
    fun start(bind: String, port: Int) {
        stop()
        val address = if (bind.isBlank()) InetSocketAddress(port) else InetSocketAddress(InetAddress.getByName(bind), port)
        val server = HttpServer.create(address, 32)
        val threads = Executors.newFixedThreadPool(8) { r -> Thread(r, "fitsmate-server").apply { isDaemon = true } }
        server.executor = threads
        server.createContext("/") { ex -> runCatching { handle(ex) }.onFailure { e -> runCatching { send(ex, 500, json("error" to (e.message ?: e.toString()))) } }; ex.close() }
        server.start()
        http = server; pool = threads
    }

    @Synchronized
    fun stop() {
        http?.stop(0); http = null
        pool?.shutdownNow(); pool = null
    }

    /** Where uploads wait to be filed: beside the archive, on the same drive, so filing only renames. */
    fun inbox(): File? = app.serverArchive?.absoluteFile?.let { a ->
        val parent = a.parentFile
        if (parent != null) File(parent, INBOX_NAME) else File(System.getProperty("user.home"), ".fitsmate/incoming")
    }

    // ---- Requests ----

    private fun handle(ex: HttpExchange) {
        val path = ex.requestURI.rawPath.trimEnd('/').ifEmpty { "/" }
        val method = ex.requestMethod.uppercase()
        val query = parseQuery(ex.requestURI.rawQuery)
        ex.responseHeaders.add("Cache-Control", "no-store")
        if (path == "/api/hello") return send(ex, 200, json("app" to "FitsMate", "build" to BuildInfo.BUILD, "archive" to (app.serverArchive != null)))
        if (path == "/login" && method == "POST") return login(ex)
        // A link with the pass code in it (shown on the PC) logs in and is easy to bookmark.
        if (path == "/" && query["key"] != null) {
            val key = query["key"].orEmpty().trim()
            if (!MessageDigest.isEqual(key.toByteArray(), app.serverKey.toByteArray())) return redirect(ex, "/?wrong=1")
            setKeyCookie(ex, key)
            return redirect(ex, "/")
        }
        if (!authorised(ex)) {
            return if (path.startsWith("/api/")) send(ex, 401, json("error" to "Wrong or missing pass code. It is shown in FitsMate on the PC, under Star Archive server."))
            else sendHtml(ex, 200, loginPage(query["wrong"] != null))
        }
        when {
            path == "/" || path == "/index.html" -> sendHtml(ex, 200, resource("server/index.html"))
            path == "/api/status" -> send(ex, 200, status())
            path == "/api/library" -> send(ex, 200, library())
            path == "/api/library/refresh" && method == "POST" -> send(ex, 200, json("ok" to onMain { app.reloadLibraryForServer() }))
            path == "/api/stack" && method == "POST" -> stack(ex)
            path == "/api/stack/cancel" && method == "POST" -> { onMain { app.cancelBatch() }; send(ex, 200, json("ok" to true)) }
            path == "/api/thumb" -> thumb(ex, query["object"].orEmpty())
            path == "/api/live.jpg" -> live(ex)
            path == "/api/file" -> archiveFile(ex, query["path"].orEmpty(), query["download"] != null)
            path == "/api/upload" -> upload(ex, method, query["path"].orEmpty())
            path == "/api/ingest" && method == "POST" -> send(ex, if (startFiling()) 202 else 409, status())
            path == "/api/update" && method == "GET" -> send(ex, 200, updateInfo(check = query["check"] != null))
            path == "/api/update" && method == "POST" -> {
                val why = onMain { app.updateForServer() }
                send(ex, if (why == null) 202 else 409, if (why == null) updateInfo(check = false) else json("error" to why))
            }
            path == "/logout" -> { ex.responseHeaders.add("Set-Cookie", "$COOKIE=; Path=/; Max-Age=0"); redirect(ex, "/") }
            else -> send(ex, 404, json("error" to "Not found"))
        }
    }

    private fun authorised(ex: HttpExchange): Boolean {
        val given = ex.requestHeaders.getFirst("X-FitsMate-Key")
            ?: ex.requestHeaders["Cookie"].orEmpty().flatMap { it.split(';') }.map { it.trim() }
                .firstOrNull { it.startsWith("$COOKIE=") }?.substringAfter('=')?.let { URLDecoder.decode(it, "UTF-8") }
            ?: return false
        return MessageDigest.isEqual(given.trim().toByteArray(), app.serverKey.toByteArray())
    }

    private fun login(ex: HttpExchange) {
        val form = parseQuery(ex.requestBody.readNBytes(4096).toString(Charsets.UTF_8))
        val key = form["key"].orEmpty().trim()
        if (!MessageDigest.isEqual(key.toByteArray(), app.serverKey.toByteArray())) return redirect(ex, "/?wrong=1")
        setKeyCookie(ex, key)
        redirect(ex, "/")
    }

    /**
     * Remembers the pass code in the browser for a year. Lax, not Strict: a Strict cookie is not sent
     * when the page is opened from a link in another app (a chat, Tailscale, the home screen on
     * some phones), so the browser asked for the pass code again although it had it.
     */
    private fun setKeyCookie(ex: HttpExchange, key: String) {
        ex.responseHeaders.add("Set-Cookie", "$COOKIE=${java.net.URLEncoder.encode(key, "UTF-8")}; Path=/; Max-Age=31536000; HttpOnly; SameSite=Lax")
    }

    /** This build, the newest one released, and the download while updating. */
    private fun updateInfo(check: Boolean): JSONObject {
        if (check) app.checkForUpdateNow()
        return onMain {
            JSONObject().put("build", BuildInfo.BUILD).put("latest", app.update ?: BuildInfo.BUILD)
                .put("canUpdate", app.canSelfUpdate).put("updating", app.updating?.toDouble() ?: JSONObject.NULL)
        }
    }

    // ---- Library and stacking ----

    private fun status(): JSONObject = onMain {
        JSONObject().apply {
            put("archive", app.serverArchive?.path ?: JSONObject.NULL)
            put("inbox", inbox()?.path ?: JSONObject.NULL)
            put("libraryLoaded", app.libraryTree.isNotEmpty())
            put("busy", app.busy)
            put("stacking", app.batchRunning)
            put("filing", filing.get())
            put("filingStatus", filingStatus ?: JSONObject.NULL)
            put("lastFiled", lastFiled ?: JSONObject.NULL)
            put("uploading", uploading ?: JSONObject.NULL)
            put("analysing", app.analysing?.let { "${it.first} of ${it.second}" } ?: JSONObject.NULL)
            put("stackProgress", app.stack.progress?.let { p -> p.toString() } ?: JSONObject.NULL)
            // The live view of the stack being made: fetch /api/live.jpg?v=<liveVersion> when it changes.
            val liveNow = app.stack.running && app.liveJpeg != null
            put("liveVersion", if (liveNow) app.liveVersion else JSONObject.NULL)
            put("liveCaption", if (liveNow) app.liveCaptionNow ?: JSONObject.NULL else JSONObject.NULL)
            put("batch", JSONArray(app.batch.map { b ->
                JSONObject().put("target", b.target).put("status", b.status).put("done", b.done).put("ok", b.ok)
                    .put("output", b.output ?: JSONObject.NULL)
                    .put("jpg", b.output?.let { File(it.substringBeforeLast('.') + ".jpg") }?.takeIf { it.isFile }?.path ?: JSONObject.NULL)
            }))
        }
    }

    /** Opens the archive's Library when it isn't open (FitsMate just started, or the window is elsewhere). */
    private fun ensureLibrary() {
        val needs = onMain { app.serverArchive != null && app.libraryTree.isEmpty() && !app.busy }
        if (!needs) return
        onMain { app.reloadLibraryForServer() }
        val until = System.currentTimeMillis() + 120_000
        Thread.sleep(300)
        while (System.currentTimeMillis() < until && onMain { app.busy || (app.libraryTree.isEmpty() && app.screen != Screen.Library) }) Thread.sleep(200)
    }

    private fun library(): JSONObject {
        ensureLibrary()
        return onMain {
            JSONObject().apply {
                put("archive", app.serverArchive?.path ?: JSONObject.NULL)
                put("stacking", app.batchRunning)
                put("objects", JSONArray(app.libraryTree.map { t -> target(t) }))
            }
        }
    }

    private fun target(t: LibraryTree.Target): JSONObject = JSONObject().apply {
        put("name", t.name)
        put("subs", t.subs)
        put("time", LibraryTree.minutes(t.seconds))
        put("nights", t.nights)
        put("stale", app.staleReason(t) ?: JSONObject.NULL)
        put("scopes", JSONArray(t.scopes.map { s ->
            JSONObject().put("name", s.name).put("subs", s.subs).put("time", LibraryTree.minutes(s.seconds))
                .put("nights", JSONArray(s.nights.sortedByDescending { it.night }.map { n ->
                    JSONObject().put("id", app.libraryId(t, s, n)).put("night", n.night?.toString() ?: "Undated").put("subs", n.subs).put("describe", n.describe)
                }))
        }))
        put("earlierStacks", JSONArray(t.stacks.map { st ->
            JSONObject().put("id", app.libraryStackId(t, st)).put("name", st.file.name).put("own", app.isOwnStack(st)).put("path", st.file.path)
        }))
        put("outputs", JSONArray(app.libraryOutputs[t.name].orEmpty().take(10).map { o ->
            JSONObject().put("name", o.file.name).put("path", o.file.path).put("subs", o.subs ?: JSONObject.NULL)
                .put("saved", o.savedAt.toString().take(16).replace('T', ' ')).put("jpg", o.jpg.takeIf { it.isFile }?.path ?: JSONObject.NULL)
        }))
        put("finals", JSONArray(t.finals.take(10).map { f -> JSONObject().put("name", f.name).put("path", f.path) }))
    }

    private fun stack(ex: HttpExchange) {
        val body = JSONObject(ex.requestBody.readNBytes(1 shl 20).toString(Charsets.UTF_8).ifBlank { "{}" })
        val ids = body.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty().toSet()
        ensureLibrary()
        val comet = body.optBoolean("comet", false)
        val started = onMain { app.stackForServer(ids, comet) }
        send(ex, if (started) 202 else 409, if (started) status() else json("error" to "Nothing to stack, or a stack is already running. Tick at least one night with 2 or more subs."))
    }

    private fun thumb(ex: HttpExchange, name: String) {
        val t = onMain { app.libraryTree.firstOrNull { it.name == name } } ?: return send(ex, 404, json("error" to "No such object"))
        val f = runBlocking { app.objectThumbnailFile(t) } ?: return send(ex, 404, json("error" to "No picture yet"))
        sendFile(ex, f, "image/jpeg", download = false)
    }

    /** The live view of the stack being made, as a JPG. */
    private fun live(ex: HttpExchange) {
        val bytes = app.liveJpeg ?: return send(ex, 404, json("error" to "Not stacking"))
        ex.responseHeaders.set("Content-Type", "image/jpeg")
        ex.sendResponseHeaders(200, if (ex.requestMethod.equals("HEAD", true)) -1 else bytes.size.toLong())
        if (!ex.requestMethod.equals("HEAD", true)) ex.responseBody.use { it.write(bytes) }
    }

    /** A stack, picture or sub, only from inside the archive or the stacks folder. */
    private fun archiveFile(ex: HttpExchange, path: String, download: Boolean) {
        val f = File(path).canonicalFile
        val roots = listOfNotNull(app.serverArchive, app.batchOutput.takeIf { it.isNotBlank() }?.let(::File)).map { it.canonicalFile }
        if (roots.none { r -> f.path.startsWith(r.path + File.separator) } || !f.isFile) return send(ex, 404, json("error" to "Not found"))
        val type = when (f.extension.lowercase()) { "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "tif", "tiff" -> "image/tiff"; "fits", "fit", "fts" -> "application/fits"; else -> "application/octet-stream" }
        sendFile(ex, f, type, download)
    }

    // ---- Uploads ----

    private fun upload(ex: HttpExchange, method: String, rawPath: String) {
        val inbox = inbox() ?: return send(ex, 409, json("error" to "Open your Star Archive in the Library on the PC first, so FitsMate knows where to put uploads."))
        val rel = safeRelative(rawPath) ?: return send(ex, 400, json("error" to "Bad file path"))
        val target = File(inbox, rel.joinToString(File.separator))
        when (method) {
            "GET", "HEAD" -> {
                val size = target.takeIf { it.isFile }?.length() ?: filedSize(inbox, rel)
                if (size == null) send(ex, 404, json("error" to "Not here")) else send(ex, 200, json("size" to size))
            }
            "PUT", "POST" -> {
                val expected = ex.requestHeaders.getFirst("Content-Length")?.toLongOrNull()
                target.parentFile.mkdirs()
                val part = File(target.parentFile, target.name + ".part")
                uploading = rel.joinToString("/")
                var written = 0L
                try {
                    part.outputStream().buffered(1 shl 20).use { out ->
                        val buf = ByteArray(1 shl 18)
                        val input = ex.requestBody
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n); written += n
                        }
                    }
                    if (expected != null && written != expected) { part.delete(); return send(ex, 400, json("error" to "Upload cut short ($written of $expected bytes)")) }
                    Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    part.delete(); uploading = null
                }
                app.serverActivity = "Received ${target.name} from the phone"
                send(ex, 200, json("size" to written))
            }
            "DELETE" -> { target.delete(); send(ex, 200, json("ok" to true)) }
            else -> send(ex, 405, json("error" to "Method not allowed"))
        }
    }

    /** Uploaded files already filed into the archive, so sending them again is skipped. */
    private fun filedSize(inbox: File, rel: List<String>): Long? {
        val f = File(inbox, FILED_LIST).takeIf { it.isFile } ?: return null
        val key = rel.joinToString("/") + "\t"
        return f.useLines { lines -> lines.lastOrNull { it.startsWith(key) }?.substringAfter('\t')?.toLongOrNull() }
    }

    /** Starts filing the inbox into the archive in the background; false when it is already running. */
    fun startFiling(): Boolean {
        if (!filing.compareAndSet(false, true)) return false
        filingStatus = "Filing uploads into the archive"
        Thread({
            try {
                lastFiled = fileInbox()
            } catch (e: Exception) {
                lastFiled = "Filing stopped: ${e.message ?: e}"
            } finally {
                filingStatus = null
                filing.set(false)
            }
            app.serverActivity = lastFiled
            val reloaded = onMain { app.reloadLibraryForServer() }
            if (!reloaded) lastFiled += " The Library refreshes when the running stack finishes."
        }, "fitsmate-filing").apply { isDaemon = true }.start()
        return true
    }

    /**
     * Files every raw sub and dark in the inbox into the archive as Object\Scope\Date\lights (and
     * darks beside them), joining the archive's existing object and scope folders. Files are moved;
     * stacks, JPGs and other files stay in the inbox. Returns a one-line summary.
     */
    fun fileInbox(): String {
        val archive = app.serverArchive?.absoluteFile ?: throw IOException("No archive is open on the PC.")
        val inbox = inbox()?.takeIf { it.isDirectory } ?: return "Nothing to file."
        val aliases = ArchivePlan.parseAliases(runCatching { app.targetNamesFile.readText() }.getOrDefault(""))
        val existing = archive.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("_") }.map { it.name }
        val existingScopes = archive.listFiles().orEmpty().filter { it.isDirectory }.flatMap { d -> d.listFiles().orEmpty().filter { it.isDirectory }.map { it.name } }.distinct()
        fun known(folder: String): String {
            if (folder != "Dwarf") return folder
            return existingScopes.filter { it.startsWith("Dwarf", ignoreCase = true) && !it.contains("mosaic", true) }.singleOrNull() ?: folder
        }
        val client = FileScopeClient(inbox)
        var moved = 0; var already = 0; var failed = 0
        val objects = LinkedHashSet<String>()
        val filedLog = File(inbox, FILED_LIST)
        // Each top folder is one source (the phone names it after the telescope), scanned on its own
        // so a Seestar's MyWorks layout is recognised under it.
        for (source in inbox.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("_") && !it.name.startsWith(".") }) {
            val sessions = SessionScanner(client).scan("/" + source.name)
            val brandKind = ScopeIdentity.kindOf(source.name)
            val plan = ArchivePlan.plan(sessions, aliases, existing) { s ->
                val header = s.lightFrames.firstOrNull()?.let { e -> runCatching { client.fileOf(e.path).inputStream().buffered().use { Fits.readHeader(it) } }.getOrNull() }
                val folder = ArchivePlan.scopeFolder(ScopeIdentity.of(s, header))
                when {
                    folder != "UnknownScope" -> known(folder)
                    brandKind == ScopeIdentity.Kind.DWARF -> known("Dwarf")
                    brandKind == ScopeIdentity.Kind.SEESTAR -> "S50"
                    else -> folder
                }
            }
            for (item in plan.items) {
                val from = client.fileOf(item.source.path)
                val to = File(archive, (item.folders + item.source.name).joinToString(File.separator))
                filingStatus = "Filing ${from.name} into ${item.folders.joinToString("\\")}"
                try {
                    if (to.isFile && to.length() == from.length()) { from.delete(); already++ }
                    else {
                        to.parentFile.mkdirs()
                        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
                        moved++
                    }
                    objects += item.target
                    filedLog.appendText(from.relativeTo(inbox).invariantSeparatorsPath + "\t" + item.source.size + "\n")
                } catch (e: Exception) {
                    failed++
                }
            }
        }
        // Folders the filing emptied.
        inbox.walkBottomUp().filter { it.isDirectory && it != inbox && it.listFiles().isNullOrEmpty() }.forEach { it.delete() }
        val left = inbox.walkTopDown().count { it.isFile && it.name != FILED_LIST }
        return buildString {
            if (moved + already == 0) append("No new subs to file.") else append("Filed ${moved + already} subs and darks into ${objects.joinToString()}.")
            if (already > 0) append(" $already were already in the archive.")
            if (failed > 0) append(" $failed could not be moved.")
            if (left > 0) append(" $left other files (stacks, pictures) stay in ${inbox.path}.")
        }
    }

    // ---- Helpers ----

    private fun <T> onMain(block: () -> T): T = runBlocking(Dispatchers.Main) { block() }

    private fun json(vararg pairs: Pair<String, Any?>): JSONObject = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }

    private fun send(ex: HttpExchange, code: Int, body: JSONObject) {
        val bytes = body.toString().toByteArray()
        ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(code, if (ex.requestMethod.equals("HEAD", true)) -1 else bytes.size.toLong())
        if (!ex.requestMethod.equals("HEAD", true)) ex.responseBody.use { it.write(bytes) }
    }

    private fun sendHtml(ex: HttpExchange, code: Int, html: String) {
        val bytes = html.toByteArray()
        ex.responseHeaders.set("Content-Type", "text/html; charset=utf-8")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun sendFile(ex: HttpExchange, f: File, type: String, download: Boolean) {
        ex.responseHeaders.set("Content-Type", type)
        if (download) ex.responseHeaders.set("Content-Disposition", "attachment; filename=\"" + f.name.replace("\"", "") + "\"")
        ex.sendResponseHeaders(200, f.length())
        ex.responseBody.use { out -> f.inputStream().use { it.copyTo(out, 1 shl 18) } }
    }

    private fun redirect(ex: HttpExchange, to: String) {
        ex.responseHeaders.set("Location", to)
        ex.sendResponseHeaders(303, -1)
    }

    private fun resource(name: String): String =
        ArchiveServer::class.java.classLoader.getResourceAsStream(name)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "<h1>FitsMate</h1>"

    private fun loginPage(wrong: Boolean): String = """<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>FitsMate Star Archive</title><style>body{font-family:system-ui,sans-serif;background:#111418;color:#e6e6e6;display:flex;min-height:90vh;align-items:center;justify-content:center}
form{background:#1c2128;padding:28px;border-radius:12px;max-width:340px}input{font-size:18px;padding:10px;width:100%;box-sizing:border-box;margin:12px 0;border-radius:8px;border:1px solid #444;background:#0d1014;color:#fff}
button{font-size:16px;padding:10px 18px;border:0;border-radius:8px;background:#8ab4f8;color:#000}.e{color:#f28b82}</style></head><body>
<form method="post" action="/login" id="f"><h2>FitsMate Star Archive</h2><p>Type the pass code shown in FitsMate on your PC, under Star Archive server. This browser remembers it.</p>
${if (wrong) "<p class=\"e\">That pass code is not right.</p>" else ""}<input type="text" name="user" value="FitsMate" autocomplete="username" hidden>
<input type="password" name="key" id="k" autocomplete="current-password" autofocus><button>Open</button></form>
<script>
// Kept here as well as in the cookie, so a browser that dropped the cookie logs straight back in.
var f = document.getElementById('f'), k = document.getElementById('k');
f.addEventListener('submit', function () { try { localStorage.fitsmateKey = k.value.trim(); } catch (e) {} });
try {
  if (${wrong}) localStorage.removeItem('fitsmateKey');
  else if (localStorage.fitsmateKey) { k.value = localStorage.fitsmateKey; f.submit(); }
} catch (e) {}
</script></body></html>"""

    companion object {
        const val DEFAULT_PORT = 8642
        const val INBOX_NAME = "FitsMate Incoming"
        const val COOKIE = "fitsmate_key"
        private const val FILED_LIST = ".filed.tsv"

        /** Eight letters and digits, without ones that look alike. */
        fun newKey(): String {
            val chars = "abcdefghjkmnpqrstuvwxyz23456789"
            val r = SecureRandom()
            return (1..8).map { chars[r.nextInt(chars.length)] }.joinToString("")
        }

        fun parseQuery(raw: String?): Map<String, String> = raw.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }

        /** An upload's folders and name, each safe as a Windows name; null for anything that climbs out. */
        fun safeRelative(raw: String): List<String>? {
            val parts = raw.replace('\\', '/').split('/').filter { it.isNotEmpty() }
            if (parts.isEmpty() || parts.size > 16 || parts.any { it == "." || it == ".." }) return null
            val clean = parts.map(FolderScheme::clean)
            if (clean.last().endsWith(".part", true) || clean.first().startsWith(".")) return null
            return clean
        }
    }
}
