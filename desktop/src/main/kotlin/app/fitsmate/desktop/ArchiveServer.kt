package app.fitsmate.desktop

import app.fitsmate.core.FinalCrop
import app.fitsmate.core.LibrarySections
import app.fitsmate.core.PictureInfo
import app.fitsmate.core.ArchivePlan
import app.fitsmate.core.DarkMatcher
import app.fitsmate.core.STACKED_FOLDER
import app.fitsmate.core.STACKS_FOLDER_NAMES
import app.fitsmate.core.sky.DeepSky
import app.fitsmate.core.FtpScopeClient
import app.fitsmate.core.ScopeClient
import app.fitsmate.core.ScopePull
import app.fitsmate.core.ShotsInfo
import app.fitsmate.core.SmbScopeClient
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
    private val pulling = AtomicBoolean(false)
    @Volatile private var pullCancel = false
    @Volatile private var pullStatus: String? = null
    @Volatile private var lastPull: String? = null
    /** Object\Scope\Date folders (as "Object/Scope/Date") the last filing put subs into. */
    @Volatile private var lastFiledFolders: Set<String> = emptySet()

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
            // The phone's pass code check: answered here, without waiting for FitsMate's window (as /api/status does).
            path == "/api/auth" -> send(ex, 200, json("ok" to true, "build" to BuildInfo.BUILD))
            path == "/api/status" -> send(ex, 200, status())
            path == "/api/library" -> send(ex, 200, library())
            path == "/api/library/refresh" && method == "POST" -> send(ex, 200, json("ok" to onMain { app.reloadLibraryForServer() }))
            path == "/api/stack" && method == "POST" -> stack(ex)
            path == "/api/stack/cancel" && method == "POST" -> { onMain { app.cancelBatch() }; send(ex, 200, json("ok" to true)) }
            path == "/api/thumb" -> thumb(ex, query["object"].orEmpty())
            path == "/api/live.jpg" -> live(ex)
            path == "/api/file" -> archiveFile(ex, query["path"].orEmpty(), query["download"] != null)
            path == "/api/signature" -> markImage(ex, method, app.signatureImageFile, logo = false)
            path == "/api/logo" -> markImage(ex, method, app.logoImageFile, logo = true)
            path == "/api/card/settings" -> cardSettings(ex, method)
            path == "/api/identify" -> {
                val t = onMain { app.libraryTree.firstOrNull { it.name == query["object"] } } ?: return send(ex, 404, json("error" to "No such object in the Library."))
                val g = runBlocking { app.identifyObject(t) }
                send(ex, 200, json("name" to g?.name, "why" to (g?.why ?: "The subs' headers don't say what they are (no OBJECT and no RA/Dec)."),
                    "common" to g?.name?.let { PictureInfo.commonName(it) }))
            }
            path == "/api/rename" && method == "POST" -> {
                val b = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                val err = onMain {
                    val t = app.libraryTree.firstOrNull { it.name == b.optString("object") }
                    if (t == null) "No object ${b.optString("object")} in the Library."
                    else { app.error = null; app.renameObject(t, b.optString("name")); app.error.also { if (it != null) app.error = null } }
                }
                if (err != null) send(ex, 400, json("error" to err)) else send(ex, 200, json("ok" to true))
            }
            path == "/api/sections" && method == "POST" -> {
                val b = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                val obj = b.optString("object"); val sec = b.optString("section").trim()
                if (sec.isEmpty() || sec.length > 60) return send(ex, 400, json("error" to "Give the section a name (up to 60 letters)."))
                val err = onMain {
                    if (app.libraryTree.none { it.name == obj }) "No object $obj in the Library."
                    else { app.error = null; if (b.optBoolean("make")) app.newSection(sec, obj) else app.moveToSection(obj, sec); app.error.also { app.error = null } }
                }
                if (err != null) send(ex, 400, json("error" to err)) else send(ex, 200, json("ok" to true))
            }
            path == "/api/final/settings" -> {
                val f = servable(query["path"].orEmpty()) ?: return send(ex, 404, json("error" to "Not found"))
                val steps = SasProWorkflows.readSteps(f).map { st ->
                    JSONObject().put("label", st.label).put("settings", st.how).put("kind", st.kind).put("note", st.note ?: JSONObject.NULL)
                        .put("picture", st.picture?.takeIf { it.isFile }?.path ?: JSONObject.NULL)
                        .put("step", st.step ?: JSONObject.NULL).put("knobs", JSONArray(st.sliders.map { sl ->
                            JSONObject().put("key", sl.key).put("label", sl.label).put("min", sl.min).put("max", sl.max).put("value", sl.value)
                                .put("whole", sl.whole).put("default", sl.default).put("help", sl.help ?: JSONObject.NULL).put("advanced", sl.advanced)
                        }))
                }
                val meta = app.finalFits(f)?.let { SasProWorkflows.readMeta(it) }
                send(ex, 200, json("settings" to app.finalSettings(f), "steps" to JSONArray(steps),
                    "profile" to meta?.profile?.let { SasProWorkflows.profileLabels[it] ?: it }, "profileWhy" to meta?.profileWhy, "object" to meta?.objectName,
                    "canRerun" to (meta != null && app.sasPro != null),
                    "grade" to (runCatching { app.finalGrade(f) }.getOrNull() ?: JSONObject.NULL), "rating" to app.finalRating(f), "ratings" to app.ratingSummary()))
            }
            path == "/api/final/rate" && method == "POST" -> {
                // The person's grade of a result (good, ok, poor), kept with its settings and FitsMate's grade.
                val b = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                val f = servable(b.optString("path")) ?: return send(ex, 404, json("error" to "Not found"))
                runCatching { app.rateFinal(f, b.optString("rating")) }
                    .onSuccess { send(ex, 200, json("ok" to true, "ratings" to app.ratingSummary())) }
                    .onFailure { e -> send(ex, 400, json("error" to (e.message ?: e.toString()))) }
            }
            path == "/api/final/defaults" && method == "POST" -> {
                val b = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                val f = servable(b.optString("path")) ?: return send(ex, 404, json("error" to "Not found"))
                runCatching { onMain { app.useAsDefaults(f) } }
                    .onSuccess { p -> send(ex, 200, json("ok" to true, "profile" to p)) }
                    .onFailure { e -> send(ex, 400, json("error" to (e.message ?: e.toString()))) }
            }
            path == "/api/final/adjust" && method == "POST" -> {
                val b = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                val f = servable(b.optString("path")) ?: return send(ex, 404, json("error" to "Not found"))
                if (targetOf(f) == null) return send(ex, 400, json("error" to "Only Final pictures can be adjusted."))
                val adj = SasProWorkflows.adjustments.firstOrNull { it.id == b.optString("look") } ?: return send(ex, 400, json("error" to "No such look."))
                val r = runCatching { runBlocking(Dispatchers.Main) { app.adjustFinal(f, adj) } }
                r.onSuccess { jpg -> app.serverActivity = "Made ${jpg.name}"; send(ex, 200, json("path" to jpg.path, "name" to jpg.name)) }
                    .onFailure { e -> send(ex, 400, json("error" to (e.message ?: e.toString()))) }
            }
            path == "/api/finish" && method == "POST" -> {
                // Finish in SASpro, started from the phone: it runs on the PC; the picture appears in the object's Final.
                val b = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                val f = servable(b.optString("path")) ?: return send(ex, 404, json("error" to "Not found"))
                // A workflow built on the PC's Workflows page runs the same way.
                onMain { app.pipeById(b.optString("workflow")) }?.let { pipe ->
                    if (onMain { app.sasProWorking != null }) return send(ex, 409, json("error" to "The PC is busy: ${onMain { app.sasProWorking }}"))
                    onMain { app.runPipeNow(f, pipe) }
                    app.serverActivity = "Running ${pipe.name} on ${f.name}"
                    return send(ex, 202, json("ok" to true, "message" to "The PC is running ${pipe.name} on ${f.name}. It takes a few minutes; the picture appears under Final."))
                }
                val wf = SasProWorkflows.byId(b.optString("workflow")) ?: return send(ex, 400, json("error" to "No such workflow."))
                if (onMain { app.sasPro == null }) return send(ex, 400, json("error" to "SASpro isn't on the PC."))
                if (onMain { app.sasProWorking != null }) return send(ex, 409, json("error" to "SASpro is busy: ${onMain { app.sasProWorking }}"))
                onMain { app.finishInSasProNow(f, wf) }
                app.serverActivity = "Finishing ${f.name} in SASpro (${wf.name})"
                send(ex, 202, json("ok" to true, "message" to "SASpro is running ${wf.name} on ${f.name} on the PC. It takes a few minutes; the picture appears under Final."))
            }
            path == "/api/train" && method == "GET" -> send(ex, 200, trainingJson())
            path == "/api/train" && method == "POST" -> {
                // Training mode from the phone: 4 versions of a stack on the PC; the person picks the best.
                val b = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                val f = servable(b.optString("path")) ?: return send(ex, 404, json("error" to "Not found"))
                if (onMain { app.sasPro == null }) return send(ex, 400, json("error" to "SASpro isn't on the PC."))
                if (onMain { app.sasProWorking != null }) return send(ex, 409, json("error" to "SASpro is busy: ${onMain { app.sasProWorking }}"))
                val wf = SasProWorkflows.byId(if (onMain { app.rcAstro } != null) "osc_rc" else "quick")!!
                onMain { app.startTraining(f, wf) }
                app.serverActivity = "Training on ${f.name}"
                send(ex, 202, json("ok" to true))
            }
            path == "/api/train/pick" && method == "POST" -> {
                val b = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                runCatching { runBlocking(Dispatchers.Main) { app.pickTraining(b.optString("name")) } }
                    .onSuccess { jpg -> send(ex, 200, json("path" to jpg.path, "name" to jpg.name)) }
                    .onFailure { e -> send(ex, 400, json("error" to (e.message ?: e.toString()))) }
            }
            path == "/api/train/again" && method == "POST" -> { onMain { app.trainAgain() }; send(ex, 202, json("ok" to true)) }
            path == "/api/train/allbad" && method == "POST" -> send(ex, 200, json("note" to onMain { app.trainingAllBad() }))
            path == "/api/train/wider" && method == "POST" -> { onMain { app.trainWider() }; send(ex, 202, json("ok" to true)) }
            path == "/api/train/end" && method == "POST" -> { onMain { app.endTraining() }; send(ex, 200, json("ok" to true)) }
            path == "/api/final/rerun" && method == "POST" -> {
                val b = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                val f = servable(b.optString("path")) ?: return send(ex, 404, json("error" to "Not found"))
                if (targetOf(f) == null) return send(ex, 400, json("error" to "Only Final pictures can be run again."))
                val vals = b.optJSONObject("values") ?: JSONObject()
                val values = vals.keySet().associateWith { vals.getDouble(it) }
                val r = runCatching { runBlocking(Dispatchers.Main) { app.rerunFinal(f, b.optString("step"), values, b.optBoolean("onlyThis")) } }
                r.onSuccess { jpg -> app.serverActivity = "Ran ${jpg.name} again"; send(ex, 200, json("path" to jpg.path, "name" to jpg.name)) }
                    .onFailure { e -> send(ex, 400, json("error" to (e.message ?: e.toString()))) }
            }
            path == "/api/final/crop" && method == "POST" -> {
                val b = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                val f = servable(b.optString("path")) ?: return send(ex, 404, json("error" to "Not found"))
                if (targetOf(f) == null) return send(ex, 400, json("error" to "Only Final pictures can be cropped here."))
                val c = FinalCrop.Fractions(b.optDouble("left", 0.0), b.optDouble("top", 0.0), b.optDouble("right", 1.0), b.optDouble("bottom", 1.0)).normalised()
                if (c.right - c.left < 0.05 || c.bottom - c.top < 0.05) return send(ex, 400, json("error" to "Draw a bigger box to crop to."))
                val out = try { runBlocking { app.saveFinalCrop(f, c) } } catch (e: Exception) { return send(ex, 500, json("error" to (e.message ?: e.toString()))) }
                runBlocking(Dispatchers.Main) { app.refreshFinals(always = true) }
                app.serverActivity = "Cropped ${f.name} to ${out.name}"
                send(ex, 200, json("path" to out.path, "name" to out.name))
            }
            path == "/api/final/delete" && method == "POST" -> {
                val b = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                val f = servable(b.optString("path")) ?: return send(ex, 404, json("error" to "Not found"))
                if (targetOf(f) == null) return send(ex, 400, json("error" to "Only Final pictures can be deleted here."))
                val said = runBlocking(Dispatchers.Main) { app.deleteFinal(f) }
                app.serverActivity = said
                send(ex, 200, json("ok" to true, "message" to said))
            }
            path == "/api/card" && method == "GET" -> cardInfo(ex, query["path"].orEmpty())
            path == "/api/card" && method == "POST" -> makeCard(ex)
            path == "/api/preview" -> preview(ex, query["path"].orEmpty(), query["max"]?.toIntOrNull() ?: 2400)
            path == "/api/upload" -> upload(ex, method, query["path"].orEmpty())
            path == "/api/ingest" && method == "POST" -> {
                // The phone says whether to stack what it sent; else the PC's own setting.
                val stack = query["stack"]?.let { it == "1" || it == "true" } ?: onMain { app.stackUploads }
                send(ex, if (startFiling(stack)) 202 else 409, status())
            }
            path == "/api/scope/pull" && method == "POST" -> {
                val body = JSONObject(ex.requestBody.readNBytes(1 shl 16).toString(Charsets.UTF_8).ifBlank { "{}" })
                val why = startPull(body.optBoolean("stack", true))
                send(ex, if (why == null) 202 else 409, if (why == null) status() else json("error" to why))
            }
            path == "/api/scope/pull/cancel" && method == "POST" -> { pullCancel = true; send(ex, 200, json("ok" to true)) }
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
            put("sasPro", app.sasProWorking ?: JSONObject.NULL)
            if (app.sasProWorking != null) {
                put("sasProDone", app.sasProDone); put("sasProTotal", app.sasProTotal)
                put("sasProSeconds", (System.currentTimeMillis() - app.sasProSince) / 1000)
            }
            put("filing", filing.get())
            put("filingStatus", filingStatus ?: JSONObject.NULL)
            put("lastFiled", lastFiled ?: JSONObject.NULL)
            put("uploading", uploading ?: JSONObject.NULL)
            put("scopeHost", app.host)
            put("pulling", pulling.get())
            put("pullStatus", pullStatus ?: JSONObject.NULL)
            put("lastPull", lastPull ?: JSONObject.NULL)
            put("analysing", app.analysing?.let { "${it.first} of ${it.second}" } ?: JSONObject.NULL)
            put("stackProgress", app.stack.progress?.let { p -> p.toString() } ?: JSONObject.NULL)
            // For the progress bars: which object, how far the stage is, and how many objects are done.
            put("stackObject", app.stackingObject ?: JSONObject.NULL)
            put("stackDoing", app.stackDoing ?: JSONObject.NULL)
            put("stackFraction", app.stackFraction?.toDouble() ?: JSONObject.NULL)
            put("batchDone", app.batch.count { it.done }); put("batchTotal", app.batch.size)
            if (app.batchRunning) put("stackSeconds", (System.currentTimeMillis() - app.batchSince) / 1000)
            put("sasProObject", app.sasProObject ?: JSONObject.NULL)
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
                // Finish in SASpro from the phone: the workflows the PC can run.
                put("sasWorkflows", JSONArray((if (app.sasPro == null) emptyList() else SasProWorkflows.all.filter { !it.needsRcAstro || app.rcAstro != null }
                    .map { JSONObject().put("id", it.id).put("name", it.name) }) + app.pipes.map { JSONObject().put("id", it.id).put("name", it.name + " (mine)") }))
                val secs = app.librarySections
                put("sections", JSONArray(secs.order(app.libraryTree.map { it.name })))
                put("ownSections", JSONArray(secs.sections))
                put("catalogues", JSONArray(LibrarySections.CATALOGUES))
            }
        }
    }

    private fun target(t: LibraryTree.Target): JSONObject = JSONObject().apply {
        put("name", t.name)
        put("subs", t.subs)
        put("time", LibraryTree.minutes(t.seconds))
        put("nights", t.nights)
        put("common", PictureInfo.commonName(t.name) ?: JSONObject.NULL)
        put("section", app.librarySections.sectionOf(t.name))
        put("catalogue", LibrarySections.catalogue(t.name))
        put("stale", app.staleReason(t) ?: JSONObject.NULL)
        val used = app.stackedSubNames(t)
        put("stacksCount", app.stacksOf(t).size)
        put("finalsCount", t.finals.size)
        put("scopes", JSONArray(t.scopes.map { s ->
            JSONObject().put("name", s.name).put("subs", s.subs).put("time", LibraryTree.minutes(s.seconds))
                .put("nights", JSONArray(s.nights.sortedByDescending { it.night }.map { n ->
                    JSONObject().put("id", app.libraryId(t, s, n)).put("night", n.night?.toString() ?: "Undated").put("subs", n.subs).put("describe", n.describe)
                        .put("stacked", app.nightStacked(n, used))
                }))
        }))
        // The newest stack, which Finish in SASpro starts from.
        put("finishFrom", (app.libraryOutputs[t.name].orEmpty().map { it.file } + t.stacks.map { it.file }).filter { it.isFile }.maxByOrNull { it.lastModified() }?.path ?: JSONObject.NULL)
        put("earlierStacks", JSONArray(t.stacks.map { st ->
            JSONObject().put("id", app.libraryStackId(t, st)).put("name", st.file.name).put("own", app.isOwnStack(st)).put("path", st.file.path)
                .put("nights", nightLabels(st.file)).put("jpg", File(st.file.path.substringBeforeLast('.') + ".jpg").takeIf { it.isFile }?.path ?: JSONObject.NULL)
        }))
        put("outputs", JSONArray(app.libraryOutputs[t.name].orEmpty().take(10).map { o ->
            JSONObject().put("name", o.file.name).put("path", o.file.path).put("subs", o.subs ?: JSONObject.NULL)
                .put("saved", o.savedAt.toString().take(16).replace('T', ' ')).put("jpg", o.jpg.takeIf { it.isFile }?.path ?: JSONObject.NULL)
                .put("nights", nightLabels(o.file))
        }))
        put("finals", JSONArray(t.finals.take(10).map { f -> JSONObject().put("name", f.name).put("path", f.path) }))
    }

    /** The nights a stack was made from, e.g. "S50 2025-11-18 (40)", for the phone's Stacks section. */
    private fun nightLabels(f: File): JSONArray = JSONArray(runCatching { app.stackNights(f) }.getOrNull().orEmpty().map { "${it.label} (${it.subs})" })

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

    /** [path] if it is a file inside the archive or the stacks folder, else null. */
    private fun servable(path: String): File? {
        if (path.isBlank()) return null
        val f = File(path).canonicalFile
        val roots = listOfNotNull(app.serverArchive, app.batchOutput.takeIf { it.isNotBlank() }?.let(::File)).map { it.canonicalFile }
        return f.takeIf { roots.any { r -> f.path.startsWith(r.path + File.separator) } && f.isFile }
    }

    /** A JPG of a picture of any type (a TIFF or FITS Final), sized for a phone screen. */
    private fun preview(ex: HttpExchange, path: String, max: Int) {
        val f = servable(path) ?: return send(ex, 404, json("error" to "Not found"))
        val jpg = app.previewJpeg(f, max.coerceIn(120, 4096))
            // Java can't read every JPG (CMYK, some colour profiles): the phone's browser usually can.
            ?: return if (f.extension.lowercase() in setOf("jpg", "jpeg", "png")) sendFile(ex, f, if (f.extension.lowercase() == "png") "image/png" else "image/jpeg", download = false)
                else send(ex, 415, json("error" to "Can't read ${f.name} as a picture"))
        ex.responseHeaders.set("Cache-Control", "private, max-age=86400")
        sendFile(ex, jpg, "image/jpeg", download = false)
    }

    /** Training mode as it stands, for the phone. */
    private fun trainingJson(): JSONObject = onMain {
        val t = app.training ?: return@onMain JSONObject().put("active", false)
        JSONObject().put("active", true).put("running", t.running).put("round", t.round).put("profile", t.profileLabel).put("object", t.objectName ?: t.stack.name)
            .put("picked", t.picked ?: JSONObject.NULL).put("allBad", t.allBad ?: JSONObject.NULL).put("wider", t.spread > 1.5).put("error", t.error ?: JSONObject.NULL).put("status", app.sasProWorking ?: JSONObject.NULL)
            .put("done", app.sasProDone).put("total", app.sasProTotal)
            .put("versions", JSONArray(t.versions.map { v -> JSONObject().put("name", v.variant.name).put("about", v.variant.about).put("path", v.jpg.path)
                .put("stamp", v.jpg.lastModified()).put("grade", v.grade?.summary() ?: JSONObject.NULL) }))
    }

    /** The object a Final picture belongs to. */
    private fun targetOf(f: File) = onMain { app.libraryTree.firstOrNull { t -> t.finals.any { it.canonicalFile == f } } }

    /** What the signature and info box would say for a Final, for the person to edit. */
    private fun cardInfo(ex: HttpExchange, path: String) {
        val f = servable(path) ?: return send(ex, 404, json("error" to "Not found"))
        val t = targetOf(f) ?: LibraryTree.Target(f.parentFile?.parentFile?.name ?: f.nameWithoutExtension, emptyList())
        // The newest stack of the object: its FITS header has the kit, filter, subs and sub length.
        val stackFile = onMain { app.libraryOutputs[t.name]?.firstOrNull()?.file } ?: t.stacks.firstOrNull()?.file
        val header = stackFile?.takeIf { it.isFile }?.let { s -> runCatching { s.inputStream().buffered().use { Fits.readHeader(it) } }.getOrNull() }
        val fields = PictureInfo.fields(t, header, onMain { app.cardLocation }, onMain { app.cardFields })
        send(ex, 200, json("signature" to onMain { app.signature }, "signatureImage" to app.signatureImageFile.isFile, "logoImage" to app.logoImageFile.isFile,
            "signed" to onMain { app.cardFlag("signed", true) }, "sigImage" to onMain { app.cardFlag("sigImage", false) },
            "logo" to onMain { app.cardFlag("logo", false) }, "info" to onMain { app.cardFlag("info", true) },
            "lines" to JSONArray(PictureInfo.compose(fields)), "stack" to stackFile?.name,
            "fields" to JSONArray(fields.map { JSONObject().put("key", it.key).put("label", it.label).put("value", it.value).put("on", it.on) })))
    }

    /** Picture settings: the signature, logo, location and info box details Sign & info starts with. */
    private fun cardSettings(ex: HttpExchange, method: String) {
        if (method == "POST" || method == "PUT") {
            val body = JSONObject(ex.requestBody.readNBytes(1 shl 20).toString(Charsets.UTF_8).ifBlank { "{}" })
            onMain {
                if (body.has("signature")) app.signature = body.optString("signature").trim()
                if (body.has("location")) app.cardLocation = body.optString("location").trim()
                body.optJSONArray("fields")?.let { a -> app.cardFields = (0 until a.length()).map { a.optString(it) }.toSet() }
                for (k in listOf("signed", "sigImage", "logo", "info")) if (body.has(k)) app.setCardFlag(k, body.optBoolean(k))
            }
        }
        val chosen = onMain { app.cardFields }
        val labels = PictureInfo.fields(LibraryTree.Target("", emptyList()), null, "", chosen)
        send(ex, 200, json("signature" to onMain { app.signature }, "location" to onMain { app.cardLocation },
            "signatureImage" to app.signatureImageFile.isFile, "logoImage" to app.logoImageFile.isFile,
            "signed" to onMain { app.cardFlag("signed", true) }, "sigImage" to onMain { app.cardFlag("sigImage", false) },
            "logo" to onMain { app.cardFlag("logo", false) }, "info" to onMain { app.cardFlag("info", true) },
            "fields" to JSONArray(labels.map { JSONObject().put("key", it.key).put("label", it.label).put("on", it.on) })))
    }

    /** The signature picture: GET shows it, PUT (a PNG, at most 8 MB) replaces it, DELETE removes it. */
    private fun markImage(ex: HttpExchange, method: String, f: File, logo: Boolean) {
        when (method) {
            "GET", "HEAD" -> if (f.isFile) sendFile(ex, f, "image/png", download = false) else send(ex, 404, json("error" to "Nothing uploaded yet"))
            "PUT", "POST" -> {
                val bytes = ex.requestBody.readNBytes(8 shl 20)
                val img = runCatching { javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(bytes)) }.getOrNull()
                    ?: return send(ex, 415, json("error" to "That isn't a picture FitsMate can read. Use a PNG."))
                val part = File(f.parentFile, f.name + ".part")
                javax.imageio.ImageIO.write(if (logo) FinalCard.trimLogo(img) else FinalCard.trim(img), "png", part)
                if (f.exists()) f.delete()
                part.renameTo(f)
                send(ex, 200, json("ok" to true, "width" to img.width, "height" to img.height))
            }
            "DELETE" -> { f.delete(); send(ex, 200, json("ok" to true)) }
            else -> send(ex, 405, json("error" to "Method not allowed"))
        }
    }

    /** Draws the signature and/or info box onto a Final and saves it beside it, in the Final folder. */
    private fun makeCard(ex: HttpExchange) {
        val body = JSONObject(ex.requestBody.readNBytes(1 shl 20).toString(Charsets.UTF_8).ifBlank { "{}" })
        val f = servable(body.optString("path")) ?: return send(ex, 404, json("error" to "Not found"))
        val lines = body.optJSONArray("lines")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val out = try {
            app.makeSignedVersion(f, body.optBoolean("signed", false), body.optString("signature"), body.optBoolean("signatureImage", false),
                body.optBoolean("logo", false), body.optBoolean("info", false), lines)
        } catch (e: IOException) { return send(ex, 400, json("error" to (e.message ?: e.toString()))) }
          catch (e: Exception) { return send(ex, 500, json("error" to (e.message ?: e.toString()))) }
        runBlocking(Dispatchers.Main) { app.useSignedVersion(out) }
        app.serverActivity = "Made ${out.name}"
        send(ex, 200, json("path" to out.path, "name" to out.name))
    }

    /** A stack, picture or sub, only from inside the archive or the stacks folder. */
    private fun archiveFile(ex: HttpExchange, path: String, download: Boolean) {
        val f = servable(path) ?: return send(ex, 404, json("error" to "Not found"))
        val type = when (f.extension.lowercase()) { "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "tif", "tiff" -> "image/tiff"; "fits", "fit", "fts" -> "application/fits"; "txt" -> "text/plain; charset=utf-8"; else -> "application/octet-stream" }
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

    // ---- Pulling from the telescope ----

    /**
     * Copies the telescope's new subs (and their darks) into the inbox, files them into the archive
     * and, with [stack], stacks each night that came in: the whole night's work from the phone,
     * with the PC on the telescope's network. Runs in the background; returns why it can't start.
     */
    fun startPull(stack: Boolean): String? {
        val inbox = inbox() ?: return "Open your Star Archive in the Library on the PC first."
        if (onMain { app.batchRunning || app.stack.running }) return "A stack is running on the PC. Pull from the telescope when it has finished."
        if (filing.get()) return "The PC is filing uploads into the archive. Try again when it has finished."
        if (!pulling.compareAndSet(false, true)) return "Already pulling from the telescope."
        pullCancel = false
        pullStatus = "Connecting to the telescope"
        Thread({
            try {
                lastPull = pull(inbox, stack)
            } catch (e: InterruptedException) {
                lastPull = "Stopped. Pull again to carry on; files already copied are skipped."
            } catch (e: Exception) {
                lastPull = "Pulling stopped: ${e.message ?: e}"
            } finally {
                pullStatus = null
                pulling.set(false)
            }
            app.serverActivity = lastPull
        }, "fitsmate-pull").apply { isDaemon = true }.start()
        return null
    }

    private fun pull(inbox: File, stack: Boolean): String {
        val host = onMain { app.host }.trim()
        val client: ScopeClient = connectScope(host)
        val (plan, brand) = client.use { c ->
            pullStatus = "Reading the telescope's folders"
            val sessions = SessionScanner(c).scan("/")
            // Each light session's dark, matched as when copying from the PC.
            val darkFiles = DarkMatcher.darkFiles(sessions)
            val darks = sessions.filter { it.kind == SessionKind.ASTRO }.associate { s ->
                val shots = s.files.firstOrNull { it.name.equals("shotsInfo.json", true) }?.let { e ->
                    runCatching { ShotsInfo.parse(c.read(e.path) { it.readBytes() }.toString(Charsets.UTF_8)) }.getOrNull()
                }
                s.path to listOfNotNull(DarkMatcher.target(s, shots)?.let { DarkMatcher.match(it, darkFiles) }?.dark)
            }
            val filedFile = File(inbox, FILED_LIST)
            val filed = if (filedFile.isFile) filedFile.useLines { ScopePull.filedLookup(it.toList().asSequence()) } else { _, _ -> false }
            val plan = ScopePull.plan(sessions, darks, c.brand, filed)
            if (plan.items.isNotEmpty()) {
                inbox.mkdirs()
                val r = Copier(c).copy(plan, inbox, emptySet(), { pullCancel }) { p ->
                    pullStatus = "Copying ${p.filesDone + 1} of ${p.filesTotal} from the telescope (%.1f of %.1f GB)".format(p.bytesDone / 1e9, p.bytesTotal / 1e9)
                }
                if (r.failed.isNotEmpty()) throw IOException("${r.failed.size} files could not be copied, e.g. ${r.failed.first()}")
            }
            plan to c.brand
        }
        if (plan.items.isEmpty()) return "No new subs on the $brand: everything there is in the archive already."
        val copied = "Copied ${plan.items.size} files (%.1f GB) from the $brand.".format(plan.totalBytes / 1e9)
        // File them, as the phone's uploads are.
        if (!filing.compareAndSet(false, true)) return "$copied The PC is filing other uploads; they will be filed with them."
        val filedSummary = try {
            filingStatus = "Filing the subs into the archive"; pullStatus = filingStatus
            fileInbox().also { lastFiled = it }
        } finally { filingStatus = null; filing.set(false) }
        pullStatus = "Reading the archive"
        if (!onMain { app.reloadLibraryForServer() }) return "$copied $filedSummary The Library refreshes when the running job finishes."
        waitForLibrary()
        if (!stack || lastFiledFolders.isEmpty()) return "$copied $filedSummary"
        return "$copied $filedSummary " + stackFiled()
    }

    /** The telescope at [host]: a DWARF over FTP, else a Seestar over its network share. */
    private fun connectScope(host: String): ScopeClient {
        if (host.isBlank()) throw IOException("No telescope address yet. Connect to the telescope once in FitsMate on the PC.")
        val ftp = FtpScopeClient(host = host, timeoutMillis = 5000)
        val ftpError = try { ftp.connect(); return ftp } catch (e: IOException) { ftp.close(); e }
        val smb = SmbScopeClient(host, timeoutSeconds = 8)
        try { smb.connect(); return smb } catch (e: Exception) {
            smb.close()
            throw IOException("The PC could not reach a telescope at $host. Is the PC on the telescope's WiFi, or the telescope on your home WiFi? (DWARF: ${ftpError.message}; Seestar: ${e.message})", e)
        }
    }

    /** Waits (up to two minutes) for the Library to finish loading after a reload. */
    private fun waitForLibrary() {
        Thread.sleep(300)
        val until = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < until && onMain { app.busy || app.screen != Screen.Library }) Thread.sleep(200)
    }

    /** Starts filing the inbox into the archive in the background; false when it is already running. */
    fun startFiling(stack: Boolean = false): Boolean {
        if (!filing.compareAndSet(false, true)) return false
        filingStatus = "Filing uploads into the archive"
        Thread({
            var ok = false
            try {
                lastFiled = fileInbox(); ok = true
            } catch (e: Exception) {
                lastFiled = "Filing stopped: ${e.message ?: e}"
            } finally {
                filingStatus = null
                filing.set(false)
            }
            app.serverActivity = lastFiled
            val reloaded = onMain { app.reloadLibraryForServer() }
            if (!reloaded) { lastFiled += " The Library refreshes when the running stack finishes."; return@Thread }
            if (!ok || !stack || lastFiledFolders.isEmpty()) return@Thread
            waitForLibrary()
            lastFiled += " " + stackFiled()
            app.serverActivity = lastFiled
        }, "fitsmate-filing").apply { isDaemon = true }.start()
        return true
    }

    /** Stacks the nights the last filing brought in; a line saying so. */
    private fun stackFiled(): String {
        val ids = onMain { app.libraryIdsUnder(lastFiledFolders) }
        if (ids.isEmpty()) return "No night to stack."
        return if (onMain { app.stackForServer(ids) }) "Stacking ${ids.size} night(s)." else "Not stacked: a stack is already running."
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
        val folders = LinkedHashSet<String>()
        val filedLog = File(inbox, FILED_LIST)
        // Each top folder is one source (the phone names it after the telescope), scanned on its own
        // so a Seestar's MyWorks layout is recognised under it.
        val phoneStacks = filePhoneStacks(inbox, archive, existing)
        for (source in inbox.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("_") && !it.name.startsWith(".") && it.name != PHONE_STACKS }) {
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
                        // Only nights with new subs are worth stacking again.
                        folders += item.folders.filter { it != "lights" && it != "darks" }.joinToString("/")
                    }
                    objects += item.target
                    filedLog.appendText(from.relativeTo(inbox).invariantSeparatorsPath + "\t" + item.source.size + "\n")
                } catch (e: Exception) {
                    failed++
                }
            }
        }
        lastFiledFolders = folders
        // Folders the filing emptied.
        inbox.walkBottomUp().filter { it.isDirectory && it != inbox && it.listFiles().isNullOrEmpty() }.forEach { it.delete() }
        val left = inbox.walkTopDown().count { it.isFile && it.name != FILED_LIST }
        return buildString {
            if (moved + already == 0) append("No new subs to file.") else append("Filed ${moved + already} subs and darks into ${objects.joinToString()}.")
            if (phoneStacks > 0) append(" The phone's stack is in the object's Stacked folder.")
            if (already > 0) append(" $already were already in the archive.")
            if (failed > 0) append(" $failed could not be moved.")
            if (left > 0) append(" $left other files (stacks, pictures) stay in ${inbox.path}.")
        }
    }

    /**
     * Moves the phone's own stacks (inbox `Phone stacks\Object\…`) into each object's Stacked
     * folder in the archive, joining an existing object folder of the same object. Returns how many.
     */
    private fun filePhoneStacks(inbox: File, archive: File, existing: List<String>): Int {
        val root = File(inbox, PHONE_STACKS).takeIf { it.isDirectory } ?: return 0
        fun key(n: String) = n.uppercase().replace(Regex("[^A-Z0-9]"), "")
        var n = 0
        for (dir in root.listFiles().orEmpty().filter { it.isDirectory }) {
            val obj = DeepSky.find(dir.name)
            val folder = existing.firstOrNull { key(it) == key(dir.name) }
                ?: obj?.let { o -> existing.firstOrNull { DeepSky.find(it)?.id == o.id } }
                ?: obj?.name ?: dir.name
            val objectDir = File(archive, FolderScheme.clean(folder))
            val stacked = objectDir.listFiles().orEmpty().firstOrNull { it.isDirectory && it.name.trim().lowercase() in STACKS_FOLDER_NAMES }
                ?: File(objectDir, STACKED_FOLDER)
            for (f in dir.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".part") }) {
                stacked.mkdirs()
                runCatching { Files.move(f.toPath(), File(stacked, f.name).toPath(), StandardCopyOption.REPLACE_EXISTING); n++ }
            }
        }
        return n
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
        /** Where the phone puts its own stacks in the inbox (as ArchiveServerClient.PHONE_STACKS). */
        const val PHONE_STACKS = "Phone stacks"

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
