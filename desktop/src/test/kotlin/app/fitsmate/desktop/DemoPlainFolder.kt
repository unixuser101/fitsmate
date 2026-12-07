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
import java.io.File
import kotlin.system.exitProcess

/**
 * The same subs copied into a folder the user named themselves ("My astro/M45 lights/sub_01.fits"),
 * as on a Windows PC: opens it, analyses from the session page, then from "Open FITS files".
 */
fun main(args: Array<String>) {
    val dwarf = demoData(File(args.getOrElse(0) { "/tmp/fitsmate-demo" } + "-src"))
    val root = File(args.getOrElse(0) { "/tmp/fitsmate-demo" } + "-plain").apply { deleteRecursively() }
    val lights = File(root, "My astro/M45 lights").apply { mkdirs() }
    dwarf.walkTopDown().filter { it.name.startsWith("M45_") }.sortedBy { it.name }.forEachIndexed { i, f -> f.copyTo(File(lights, "sub_%02d.fits".format(i + 1))) }
    val shots = File(args.getOrElse(1) { "/tmp/fitsmate-shots" }).apply { mkdirs() }
    val state = AppState()
    application {
        Window(onCloseRequest = ::exitApplication, title = "FitsMate", state = rememberWindowState(size = DpSize(1280.dp, 820.dp))) {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { App(state) } }
            val win = window
            state.scope.launch {
                suspend fun shot(name: String) {
                    delay(1500)
                    withContext(Dispatchers.IO) { javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(win.bounds), "png", File(shots, "$name.png")) }
                }
                state.openLocal(root)
                while (state.screen !is Screen.Detail) delay(200)
                shot("plain-1-detail")
                val s = (state.screen as Screen.Detail).session
                println("SESSION: ${s.title} kind=${s.kind} lights=${s.lightFrames.size}")
                state.reviewAndAnalyse(s)
                delay(500)
                while (state.analysing != null) delay(200)
                println("NOTICE: ${state.notice} ERROR: ${state.error}")
                println("METRICS: ${state.metrics.size} FLAGGED: ${state.flagReasons.keys.map { it.substringAfterLast('/') }}")
                val folderOk = s.kind == app.fitsmate.core.SessionKind.ASTRO && state.metrics.size == 16
                shot("plain-2-analysed")
                state.notice = null
                shot("plain-3-review")
                // Open FITS files… with one file picked: the folder button.
                state.metrics.clear(); state.flagReasons.clear()
                state.screen = Screen.Connect
                state.openFiles(listOf(File(lights, "sub_03.fits")))
                shot("plain-4-files")
                state.analyseFiles(lights.listFiles()!!.sortedBy { it.name })
                delay(800)
                while (state.analysing != null || state.busy) delay(200)
                println("FILES NOTICE: ${state.notice} ERROR: ${state.error} METRICS: ${state.metrics.size}")
                val filesOk = state.metrics.size == 16
                println(if (folderOk && filesOk) "PLAIN FOLDER CHECK: OK" else "PLAIN FOLDER CHECK: FAILED")
                exitProcess(if (folderOk && filesOk) 0 else 1)
            }
        }
    }
}
