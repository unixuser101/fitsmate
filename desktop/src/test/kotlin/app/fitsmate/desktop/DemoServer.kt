package app.fitsmate.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.system.exitProcess

/**
 * The Star Archive server end to end, as the phone uses it: the pass code, uploading a new DWARF
 * night (with its dark), filing it into the archive, the Library over the network, stacking, and
 * fetching the stack. Saves a screenshot of the server panel (run under Xvfb).
 */
fun main(args: Array<String>) {
    val base = args.getOrElse(0) { "/tmp/fitsmate-demo" }
    val src = demoData(File("$base-server-src"))
    val subs = src.walkTopDown().filter { it.name.startsWith("M45_") }.sortedBy { it.name }.toList()
    val dark = src.walkTopDown().first { it.name.startsWith("dark_") }
    val archive = File("$base-server-archive").apply { deleteRecursively() }
    subs.take(8).forEach { it.copyTo(File(archive, "M 45/DwarfMini/2026-12-01/lights/${it.name}")) }
    File(archive.parentFile, ArchiveServer.INBOX_NAME).deleteRecursively()
    val shots = File(args.getOrElse(1) { "/tmp/fitsmate-shots" }).apply { mkdirs() }
    val port = 18642
    val state = AppState()
    val problems = ArrayList<String>()
    fun check(ok: Boolean, what: String) { println((if (ok) "OK   " else "FAIL ") + what); if (!ok) problems += what }

    // -Dfitsmate.headless=true checks the server without a window (no screenshot).
    if (System.getProperty("fitsmate.headless") == "true") {
        state.scope.launch {
            serverChecks(state, archive, subs, dark, port, ::check) {}
            // -Dfitsmate.keep=true leaves the server running on the demo archive, to look at the web page.
            if (System.getProperty("fitsmate.keep") == "true") { state.openLibraryAt(archive); println("KEY " + state.serverKey); delay(Long.MAX_VALUE) }
            finish(state, problems)
        }
        Thread.sleep(Long.MAX_VALUE)
    }
    application {
        Window(onCloseRequest = ::exitApplication, title = "FitsMate", state = rememberWindowState(size = DpSize(1280.dp, 900.dp))) {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { App(state) } }
            val win = window
            state.scope.launch {
                serverChecks(state, archive, subs, dark, port, ::check) {
                    delay(1500)
                    withContext(Dispatchers.IO) { javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(win.bounds), "png", File(shots, "server-1-panel.png")) }
                }
                finish(state, problems)
            }
        }
    }
}

private fun finish(state: AppState, problems: List<String>) {
    state.setServer(false, port = ArchiveServer.DEFAULT_PORT, bind = "")
    if (problems.isNotEmpty()) { println("SERVER DEMO FAILED: " + problems.joinToString("; ")); exitProcess(1) }
    println("SERVER DEMO OK")
    exitProcess(0)
}

private suspend fun serverChecks(state: AppState, archive: File, subs: List<File>, dark: File, port: Int, check: (Boolean, String) -> Unit, shot: suspend () -> Unit) {
    suspend fun idle() { delay(300); while (state.busy) delay(100) }
    state.chooseBatchOutput(null); state.chooseAstroWizardFolder(null); state.chooseAstroWizardExe("")
    state.openLibraryAt(archive)
    delay(500); idle(); while (state.screen != Screen.Library) delay(200)
    state.setServer(true, port = port, bind = "127.0.0.1")
    check(state.server.running, "server starts: ${state.serverStatus}")
    val key = state.serverKey
    val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
    val root = "http://127.0.0.1:$port"
    fun q(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    suspend fun call(method: String, path: String, body: HttpRequest.BodyPublisher = HttpRequest.BodyPublishers.noBody(), withKey: Boolean = true, type: String? = null): HttpResponse<ByteArray> =
        withContext(Dispatchers.IO) {
            val b = HttpRequest.newBuilder(URI("$root$path")).method(method, body)
            if (withKey) b.header("X-FitsMate-Key", key)
            if (type != null) b.header("Content-Type", type)
            http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray())
        }
    fun HttpResponse<ByteArray>.json() = JSONObject(String(body()))

    try {
        val hello = call("GET", "/api/hello", withKey = false)
        check(hello.statusCode() == 200 && hello.json().getString("app") == "FitsMate", "hello answers without a pass code")
        check(call("GET", "/api/library", withKey = false).statusCode() == 401, "the Library needs the pass code")
        check(call("GET", "/", withKey = false).let { it.statusCode() == 200 && "pass code" in String(it.body()) }, "the web page asks for the pass code")
        val wrong = call("POST", "/login", HttpRequest.BodyPublishers.ofString("key=nope"), withKey = false, type = "application/x-www-form-urlencoded")
        check(wrong.statusCode() == 303 && wrong.headers().firstValue("Location").orElse("").contains("wrong"), "a wrong pass code is refused")
        val right = call("POST", "/login", HttpRequest.BodyPublishers.ofString("key=$key"), withKey = false, type = "application/x-www-form-urlencoded")
        check(right.headers().firstValue("Set-Cookie").orElse("").startsWith(ArchiveServer.COOKIE + "="), "the right pass code sets the cookie")
    check(right.headers().firstValue("Set-Cookie").orElse("").contains("SameSite=Lax"), "the cookie is still sent when the page is opened from another app")
    val link = call("GET", "/?key=$key", withKey = false)
    check(link.statusCode() == 303 && link.headers().firstValue("Set-Cookie").orElse("").startsWith(ArchiveServer.COOKIE + "="), "a link with the pass code logs in")
    check(call("GET", "/", withKey = false).let { "localStorage" in String(it.body()) && "current-password" in String(it.body()) }, "the login page remembers the pass code")
    val upd = call("GET", "/api/update").json()
    check(upd.getInt("build") == BuildInfo.BUILD && upd.has("latest"), "the phone can see the PC's build")
        check(call("GET", "/").let { "FitsMate Star Archive" in String(it.body()) && "api/library" in String(it.body()) }, "the web page loads")

        val lib1 = call("GET", "/api/library").json()
        check(lib1.getJSONArray("objects").length() == 1, "the Library lists M 45: " + lib1.getJSONArray("objects").length())

        // Upload a new night as the phone does: the telescope's own folders under the telescope's name.
        val night = "DWARF/Astronomy/DWARF_RAW_TELE_M 45_EXP_15_GAIN_60_2026-12-08-20-00-00-000"
        val names = (0 until 6).map { "M45_15s60_Astro_20261208-2001%02d000_9C.fits".format(it * 15) }
        names.forEachIndexed { i, n ->
            val r = call("PUT", "/api/upload?path=" + q("$night/$n"), HttpRequest.BodyPublishers.ofFile(subs[8 + i % 8].toPath()))
            if (r.statusCode() != 200) check(false, "upload $n: ${r.statusCode()} ${String(r.body())}")
        }
        call("PUT", "/api/upload?path=" + q("$night/stacked.fits"), HttpRequest.BodyPublishers.ofFile(subs[0].toPath()))
        call("PUT", "/api/upload?path=" + q("$night/darks/${dark.name}"), HttpRequest.BodyPublishers.ofFile(dark.toPath()))
        val size = call("GET", "/api/upload?path=" + q("$night/${names[0]}"))
        check(size.statusCode() == 200 && size.json().getLong("size") == subs[8].length(), "the phone can ask what is already uploaded")
        check(call("PUT", "/api/upload?path=" + q("../escape.fits"), HttpRequest.BodyPublishers.ofString("x")).statusCode() == 400, "a path that climbs out is refused")

        // stack=0: this demo starts the stack itself below (the PC would otherwise stack the upload on its own).
        check(call("POST", "/api/ingest?stack=0").statusCode() == 202, "filing starts")
        while (call("GET", "/api/status").json().getBoolean("filing")) delay(300)
        delay(500); idle()
        val status = call("GET", "/api/status").json()
        println("FILED " + status.opt("lastFiled"))
        val lights = File(archive, "M 45/DwarfMini/2026-12-08/lights").list()?.size ?: 0
        val darks = File(archive, "M 45/DwarfMini/2026-12-08/darks").list()?.size ?: 0
        check(lights == 6 && darks == 1, "uploads filed as M 45\\DwarfMini\\2026-12-08\\lights and darks: $lights lights, $darks darks")
        val again = call("GET", "/api/upload?path=" + q("$night/${names[1]}"))
        check(again.statusCode() == 200, "a filed sub is not sent again")

        val libDeadline = System.currentTimeMillis() + 120_000
        while ((state.screen != Screen.Library || state.busy) && System.currentTimeMillis() < libDeadline) delay(200)
        check(state.screen == Screen.Library, "back on the Library after filing (screen: ${state.screen})")
        val lib2 = call("GET", "/api/library").json()
        val m45 = lib2.getJSONArray("objects").getJSONObject(0)
        val nightIds = (0 until m45.getJSONArray("scopes").length()).flatMap { s ->
            val ns = m45.getJSONArray("scopes").getJSONObject(s).getJSONArray("nights"); (0 until ns.length()).map { ns.getJSONObject(it).getString("id") }
        }
        check(nightIds.size == 2 && m45.getInt("subs") == 14, "the Library shows both nights: $nightIds, ${m45.getInt("subs")} subs")

        val started = call("POST", "/api/stack", HttpRequest.BodyPublishers.ofString(JSONObject().put("ids", nightIds).toString()), type = "application/json")
        check(started.statusCode() == 202, "stacking starts from the phone")
        delay(500)
        while (call("GET", "/api/status").json().getBoolean("stacking")) delay(500)
        val done = call("GET", "/api/status").json().getJSONArray("batch").getJSONObject(0)
        println("STACK " + done)
        check(done.getBoolean("ok"), "the stack finished: " + done.getString("status"))
        val jpg = done.optString("jpg")
        val pic = call("GET", "/api/file?path=" + q(jpg))
        check(pic.statusCode() == 200 && pic.headers().firstValue("Content-Type").orElse("") == "image/jpeg" && pic.body().size > 1000, "the stack's picture comes back")
        check(call("GET", "/api/file?path=" + q(File(archive.parentFile, "outside.txt").also { it.writeText("x") }.path)).statusCode() == 404, "files outside the archive are not served")
        delay(1500); idle()
        check(call("GET", "/api/thumb?object=" + q("M 45")).statusCode() == 200, "the object's picture comes back")
    } catch (e: Throwable) {
        e.printStackTrace(); check(false, "error: $e")
    }
    state.back(); delay(500); idle()
    state.disconnect(); delay(500)
    shot()
}
