package app.fitsmate.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.foundation.layout.fillMaxSize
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
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import kotlin.system.exitProcess

/** Writes a DWARF-like folder of synthetic frames: drift, field rotation, a satellite trail, a dark. */
fun demoData(root: File): File {
    root.deleteRecursively()
    val w = 320; val h = 240
    val rnd = Random(1)
    val stars = List(70) { Triple(rnd.nextDouble(5.0, w - 5.0), rnd.nextDouble(5.0, h - 5.0), rnd.nextDouble(800.0, 25000.0)) }
    val neb = { x: Double, y: Double -> 220 * exp(-((x - 170) * (x - 170) + (y - 110) * (y - 110)) / (2 * 45.0 * 45.0)) }
    fun fits(file: File, cards: List<String>, value: (Int, Int) -> Int) {
        val out = ByteArrayOutputStream()
        val hdr = StringBuilder()
        (listOf("SIMPLE  =                    T", "BITPIX  =                   16", "NAXIS   =                    2",
            "NAXIS1  = ${(2 * w).toString().padStart(20)}", "NAXIS2  = ${(2 * h).toString().padStart(20)}",
            "BZERO   =                32768", "BSCALE  =                    1") + cards + "END").forEach { hdr.append(it.padEnd(80)) }
        while (hdr.length % 2880 != 0) hdr.append(' ')
        out.write(hdr.toString().toByteArray())
        for (y in 0 until 2 * h) for (x in 0 until 2 * w) { val s = value(x, y).coerceIn(0, 65535) - 32768; out.write(s shr 8 and 0xFF); out.write(s and 0xFF) }
        while (out.size() % 2880 != 0) out.write(0)
        file.parentFile.mkdirs(); file.writeBytes(out.toByteArray())
    }
    val dir = File(root, "Astronomy/DWARF_RAW_TELE_M 45_EXP_15_GAIN_60_2026-12-01-02-58-59-681")
    val darkPattern = { x: Int, y: Int -> 120 + (x * 7 + y * 13) % 40 }
    for (i in 0 until 16) {
        val r = Random(10 + i)
        val dx = r.nextDouble(-5.0, 5.0); val dy = r.nextDouble(-5.0, 5.0); val th = Math.toRadians(i * 0.2)
        val cells = Array(h) { y -> DoubleArray(w) { x ->
            val ux = x - w / 2.0 - dx; val uy = y - h / 2.0 - dy
            val sx = cos(-th) * ux - sin(-th) * uy + w / 2.0; val sy = sin(-th) * ux + cos(-th) * uy + h / 2.0
            var v = 900.0 + neb(sx, sy)
            for ((a, b, f) in stars) { val d2 = (sx - a) * (sx - a) + (sy - b) * (sy - b); if (d2 < 100) v += f / (2 * Math.PI * 2.0) * exp(-d2 / (2 * 1.4 * 1.4)) }
            v
        } }
        val name = "M45_15s60_Astro_20261201-0437%02d000_17C.fits".format(i * 3)
        fits(File(dir, name), listOf("BAYERPAT= 'RGGB'", "EXPTIME =                 15.0", "OBJECT  = 'M 45'")) { x, y ->
            val c = if ((x % 2) + (y % 2) == 0) 0.8 else if (x % 2 == 1 && y % 2 == 1) 1.15 else 1.0
            var v = (cells[y / 2][x / 2] - 900) * c + 900 + r.nextDouble(-35.0, 35.0) + darkPattern(x, y)
            if (i == 4 && kotlin.math.abs(y / 2 - (0.5 * (x / 2) + 40)) < 1.3) v += 900
            v.toInt()
        }
    }
    File(dir, "shotsInfo.json").writeText("""{"exp":"15","gain":"60","binning":"1","shotsTaken":16,"target":"M 45"}""")
    fits(File(root, "Astronomy/DWARF_DARK/cam_0/dark_exp_15.000000_gain_60_bin_1_17C_stack_20.fits"), emptyList()) { x, y -> darkPattern(x, y) }
    return root
}

/** Opens the demo data, runs the reviewer and a stack, and saves screenshots. Run under Xvfb. */
fun main(args: Array<String>) {
    val data = demoData(File(args.getOrElse(0) { "/tmp/fitsmate-demo" }))
    val shots = File(args.getOrElse(1) { "/tmp/fitsmate-shots" }).apply { mkdirs() }
    val state = AppState()
    application {
        Window(onCloseRequest = ::exitApplication, title = "FitsMate", state = rememberWindowState(size = DpSize(1280.dp, 820.dp))) {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { App(state) } }
            val win = window
            state.scope.launch {
                suspend fun shot(name: String) {
                    delay(1500)
                    withContext(Dispatchers.IO) {
                        val r = java.awt.Robot()
                        val b = win.bounds
                        javax.imageio.ImageIO.write(r.createScreenCapture(b), "png", File(shots, "$name.png"))
                    }
                }
                shot("1-connect")
                state.openLocal(data)
                while (state.sessions.isEmpty()) delay(200)
                shot("2-sessions")
                val s = state.sessions.first { it.lightFrames.isNotEmpty() }
                state.screen = Screen.Detail(s); shot("3-detail")
                state.screen = Screen.Review(s, 4)
                state.analyse(s)
                delay(500)
                while (state.analysing != null) delay(200)
                state.notice = null
                shot("4-review")
                state.openStack(s)
                state.startStack(s)
                delay(300)
                while (state.stack.running) delay(200)
                shot("5-stack")
                // Crop and save as the Save dialog would.
                val st = state.stack
                val r = st.result
                if (r != null) {
                    state.setCrop(app.fitsmate.core.stack.CropRect(r.width / 8, r.height / 8, r.width * 3 / 4, r.height * 3 / 4))
                    shot("6-stack-crop")
                    val out = File(shots.parentFile, "saved/test stack.fits").apply { parentFile.mkdirs() }
                    state.saveStack(out)
                    delay(300)
                    while (state.busy) delay(200)
                    val jpg = File(out.parentFile, "test stack.jpg")
                    val back = out.inputStream().buffered().use { app.fitsmate.core.Fits.readImage(it) }
                    val img = javax.imageio.ImageIO.read(jpg)
                    val logFile = File(out.parentFile, "test stack_log.txt")
                    val logText = if (logFile.isFile) logFile.readText() else ""
                    println("STACK LOG (${state.stackLog.size} lines, window shown=${state.showStackLog}):\n$logText")
                    val logOk = state.showStackLog && listOf("Calibrated", "Matched stars", "Combining", "Stacked", "Saved").all { it in logText } && state.lastStackLogFile.isFile
                    println("STACK LOG OK: $logOk")
                    val ok = logOk && back.width == r.width * 3 / 4 && back.height == r.height * 3 / 4 && img.width == back.width && img.height == back.height
                    println("SAVE CHECK: fits ${back.width}x${back.height} jpg ${img.width}x${img.height} auto=${st.autoCrop} ok=$ok notice=${state.notice}")
                    state.notice = null
                    if (!ok) exitProcess(1)
                }
                println("STACK: ${state.stack.result?.let { "${it.stacked} frames, ${it.method}, ${it.reason}, skipped=${it.skipped}" } ?: state.stack.error}")
                println("FLAGGED: ${state.flagReasons}")
                exitProcess(0)
            }
        }
    }
}
