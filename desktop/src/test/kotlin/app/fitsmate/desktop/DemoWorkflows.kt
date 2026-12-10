package app.fitsmate.desktop

import androidx.compose.foundation.layout.Row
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
 * The workflow builder: a workflow of boxes from several programs runs on a synthetic stack
 * (Siril for real when siril-cli is on the PATH; GraXpert and StarNet2 by stand-in scripts that
 * answer their command lines), re-runs only from a changed box, and the Workflows page is
 * screenshotted (run under Xvfb).
 */
fun main(args: Array<String>) {
    val base = File(args.getOrElse(0) { "/tmp/fitsmate-demo" } + "-workflows").apply { deleteRecursively(); mkdirs() }
    val shots = File(args.getOrElse(1) { "/tmp/fitsmate-shots" }).apply { mkdirs() }
    System.setProperty("user.home", File(base, "home").apply { mkdirs() }.path)
    val problems = ArrayList<String>()
    fun check(ok: Boolean, what: String) { println((if (ok) "OK   " else "FAIL ") + what); if (!ok) problems += what }

    val d = pipesCheck(base, ::check)
    val pipe = d.pipe; val fromOsc = d.fromOsc; val split = d.split; val bg = d.bg
    // The Workflows page.
    val state = AppState()
    state.savePipe(pipe)
    state.savePipe(fromOsc)
    check(state.pipes.size == 2, "both workflows are saved and listed")
    application {
        Window(onCloseRequest = ::exitApplication, title = "FitsMate", state = rememberWindowState(size = DpSize(1400.dp, 880.dp))) {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { Row { MainMenu(state); WorkflowsScreen(state) } } }
            val win = window
            state.scope.launch {
                suspend fun snap(name: String) {
                    delay(1500)
                    withContext(Dispatchers.IO) { javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(win.bounds), "png", File(shots, "$name.png")) }
                }
                try {
                    state.notice = null
                    state.screen = Screen.Workflows
                    state.pipeDraft = state.pipeById(fromOsc.id)
                    snap("workflows-1-from-saspro")
                    state.pipeDraft = state.pipeById(pipe.id)
                    state.pipeSelected = split.id
                    snap("workflows-2-three-programs")
                    state.pipeSelected = bg.id
                    snap("workflows-3-graxpert-settings")
                    state.pipeSelected = null
                    state.pipeDraft = Pipes.blank()
                    snap("workflows-4-blank")
                } catch (x: Throwable) { x.printStackTrace(); problems += x.toString() }
                if (problems.isNotEmpty()) { println("WORKFLOWS DEMO FAILED: " + problems.joinToString("; ")); exitProcess(1) }
                println("WORKFLOWS DEMO OK")
                exitProcess(0)
            }
        }
    }
}
