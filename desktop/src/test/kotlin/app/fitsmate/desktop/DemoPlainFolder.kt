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
                val noticeOk = state.notice?.contains("%") == false
                val counts = app.fitsmate.core.SequenceFlagger.Strictness.entries.associateWith { st ->
                    state.changeStrictness(s, st); state.stackFrames(s).size
                }
                println("STRICTNESS (subs kept): $counts")
                state.changeStrictness(s, app.fitsmate.core.SequenceFlagger.Strictness.RUTHLESS)
                state.notice = null
                shot("plain-2b-ruthless")
                state.changeStrictness(s, app.fitsmate.core.SequenceFlagger.Strictness.MEDIUM)
                val strictOk = counts.values.toList().let { it[0] >= it[1] && it[1] >= it[2] }
                val folderOk = s.kind == app.fitsmate.core.SessionKind.ASTRO && state.metrics.size == 16 && noticeOk && strictOk
                println("NOTICE OK: $noticeOk STRICT OK: $strictOk")
                shot("plain-2-analysed")
                state.notice = null
                shot("plain-3-review")
                // Open FITS files… with one file picked: the folder button.
                state.metrics.clear(); state.flagReasons.clear()
                state.screen = Screen.Connect
                state.openFiles(listOf(File(lights, "sub_03.fits")))
                shot("plain-4-files")
                state.analyseFiles(lights.listFiles()!!.filter { it.extension == "fits" }.sortedBy { it.name })
                delay(800)
                while (state.analysing != null || state.busy) delay(200)
                println("FILES NOTICE: ${state.notice} ERROR: ${state.error} METRICS: ${state.metrics.size}")
                val filesOk = state.metrics.size == 16
                state.notice = null
                shot("plain-5-table")
                // Leaving subs out of the stack and putting them all back touches no files.
                val s2 = state.sessions.first()
                s2.lightFrames.take(3).forEach { if (it.path !in state.badFrames) state.toggleBad(it.path) }
                val leftOut = state.stackFrames(s2).size
                state.putAllBack(s2)
                val putBackOk = leftOut == 13 && state.stackFrames(s2).size == 16 && lights.listFiles()!!.count { it.isFile && it.extension == "fits" } == 16
                println("PUT BACK CHECK: leftOut=$leftOut after=${state.stackFrames(s2).size} ok=$putBackOk")
                // Removing a left-out frame from a PC folder must not delete it for good.
                val victim = s2.lightFrames.sortedBy { it.name }.first()
                if (victim.path !in state.badFrames) state.toggleBad(victim.path)
                state.badFrames.filter { it != victim.path }.forEach { state.toggleBad(it) }
                state.deleteBad(s2)
                delay(500)
                while (state.busy) delay(200)
                println("REMOVE NOTICE: ${state.notice} ERROR: ${state.error}")
                val gone = !File(lights, victim.name).exists()
                val kept = File(lights, "rejected/${victim.name}").exists() || (state.notice ?: "").contains("Recycle Bin")
                val removeOk = gone && kept
                println("REMOVE CHECK: gone=$gone kept=$kept")
                // Two nights in folders the user named: offered together and stacked as one.
                val nightsRoot = File(root.parentFile, root.name + "-nights").apply { deleteRecursively() }
                dwarf.walkTopDown().filter { it.name.startsWith("M45_") }.sortedBy { it.name }.forEachIndexed { i, f ->
                    f.copyTo(File(nightsRoot, "M45/night${if (i < 8) 1 else 2}/sub_%02d.fits".format(i + 1)))
                }
                state.openLocal(nightsRoot)
                delay(300)
                while (state.busy) delay(200)
                val n1 = state.sessions.first { it.path.endsWith("night1") }
                val nights = state.otherNights(n1)
                println("NIGHTS: ${state.sessions.map { it.title + "@" + it.path }} other nights of ${n1.title}: ${nights.size}")
                state.openStack(n1, nights)
                state.startStack(n1)
                delay(300)
                while (state.stack.running) delay(200)
                shot("plain-6-two-nights")
                val stacked = state.stack.result?.stacked
                println("TWO NIGHTS: stacked=$stacked error=${state.stack.error}")
                val nightsOk = n1.title == "M45" && nights.size == 1 && (stacked ?: 0) > 8
                // The suggested layout: two scopes and nights of one target, plus darks.
                val schemeRoot = File(root.parentFile, root.name + "-scheme").apply { deleteRecursively() }
                dwarf.walkTopDown().filter { it.name.startsWith("M45_") }.sortedBy { it.name }.forEachIndexed { i, f ->
                    f.copyTo(File(schemeRoot, (if (i < 8) "M45/S50/2026-12-01/lights" else "M45/DwarfMini/2026-12-02/lights") + "/sub_%02d.fits".format(i + 1)))
                }
                dwarf.walkTopDown().first { it.name.startsWith("dark_") }.copyTo(File(schemeRoot, "M45/DwarfMini/2026-12-02/darks/dark.fits"))
                state.openLocal(schemeRoot)
                delay(300)
                while (state.busy) delay(200)
                val lightSets = state.sessions.filter { it.kind == app.fitsmate.core.SessionKind.ASTRO }
                println("SCHEME: ${state.sessions.map { "${it.title}/${it.kind}@${it.path}" }}")
                val schemeOk = lightSets.size == 2 && lightSets.all { it.title == "M45" } && state.otherNights(lightSets[0]).size == 1
                shot("plain-7-scheme")
                // Both scopes' nights are analysed, each on its own, before stacking.
                val first = lightSets.firstOrNull()
                var checksOk = false
                if (first != null) {
                    state.openStack(first, state.otherNights(first))
                    // No button: opening the Stack screen checks every set going in.
                    delay(1500)
                    while (state.analysing != null || state.analysingSet != null) delay(200)
                    println("SET CHECKS: ${state.setChecks.map { (k, v) -> "$k measured=${v.measured}/${v.total} leftOut=${v.leftOut}" }}")
                    checksOk = state.stackSessions(first).all { state.setChecks[it.path]?.measured == 8 }
                    shot("plain-7b-stack-checks")
                    // Both scopes and nights stacked as one, for the README.
                    state.startStack(first)
                    delay(300)
                    while (state.stack.running) delay(200)
                    state.showStackLog = false
                    state.notice = null
                    println("TWO SCOPES: stacked=${state.stack.result?.stacked} error=${state.stack.error}")
                    shot("plain-7d-two-scopes-stacked")
                }
                println("SET CHECKS OK: $checksOk")
                // Reopening the folder reuses the saved results: nothing is measured again.
                var savedOk = false
                if (first != null) {
                    val saved = schemeRoot.walkTopDown().filter { it.name == app.fitsmate.core.AnalysisCache.FILE_NAME }.toList()
                    val handSub = first.lightFrames.sortedBy { it.name }.first { it.path !in state.badFrames }.path
                    state.toggleBad(handSub)
                    state.openLocal(schemeRoot)
                    delay(300)
                    while (state.busy) delay(200)
                    val again = state.sessions.filter { it.kind == app.fitsmate.core.SessionKind.ASTRO }
                    val a0 = again.first { it.path == first.path }
                    state.openStack(a0, state.otherNights(a0))
                    val restored = state.stackSessions(a0).map { state.setChecks[it.path]?.measured }
                    println("SAVED ANALYSIS: files=${saved.map { it.parentFile.name }} restored=$restored handLeftOut=${handSub in state.badFrames} measuring=${state.analysing}")
                    savedOk = saved.size == 2 && restored.all { it == 8 } && handSub in state.badFrames && state.analysing == null
                    shot("plain-7c-restored")
                }
                println("SAVED ANALYSIS OK: $savedOk")
                // Batch: every target in the folder stacked, cropped and saved with no questions.
                state.openLocal(schemeRoot)
                delay(300)
                while (state.busy) delay(200)
                val targets = state.batchTargets()
                state.startBatch(targets)
                delay(500)
                while (state.batchRunning) delay(300)
                shot("plain-7d-batch")
                println("BATCH: ${state.batch.map { "${it.target} sets=${it.sets.size} ok=${it.ok} ${it.status} -> ${it.output}" }}")
                val saved = state.batch.firstOrNull()?.output?.let(::File)
                val batchOk = targets.size == 1 && state.batch.all { it.ok } && saved != null && saved.isFile && saved.parentFile.name == "M45" &&
                    File(saved.parentFile, saved.nameWithoutExtension + ".jpg").isFile && File(saved.parentFile, saved.nameWithoutExtension + "_log.txt").isFile
                println("BATCH OK: $batchOk")
                // Combine stacked images: two stacks in one folder, aligned and averaged.
                var combineOk = false
                if (saved != null && saved.isFile) {
                    val cdir = File(root.parentFile, root.name + "-combine").apply { deleteRecursively(); mkdirs() }
                    saved.copyTo(File(cdir, "night1_stack.fits")); saved.copyTo(File(cdir, "night2_stack.fits"))
                    state.openCombine(cdir)
                    val cs = state.screen as? Screen.Combine
                    if (cs != null) {
                        state.startCombine(cs.files)
                        delay(500)
                        while (state.stack.running) delay(200)
                        shot("plain-7e-combine")
                        val r = state.stack.result
                        println("COMBINE: stacked=${r?.stacked} ${r?.width}x${r?.height} reason=${r?.reason} error=${state.stack.error}")
                        combineOk = r != null && r.stacked == 2 && "Weighted average" in r.reason
                    }
                    state.showStackLog = false
                }
                println("COMBINE OK: $combineOk")
                state.startOver()
                val startOverOk = state.screen == Screen.Connect
                println("START OVER OK: $startOverOk")
                state.screen = Screen.Connect
                shot("plain-8-start")
                println("SCHEME CHECK: $schemeOk")
                val ok = folderOk && filesOk && removeOk && putBackOk && nightsOk && schemeOk && checksOk && savedOk && batchOk && startOverOk && combineOk
                println(if (ok) "PLAIN FOLDER CHECK: OK" else "PLAIN FOLDER CHECK: FAILED")
                exitProcess(if (ok) 0 else 1)
            }
        }
    }
}
