package app.fitsmate.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.fitsmate.core.ArchiveBackup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.system.exitProcess

/**
 * Star Archive backup as the user runs it: a full backup to another drive, a new night added,
 * a differential backup, and a restore that matches the archive. Saves a screenshot of the
 * backup panel (run under Xvfb).
 */
fun main(args: Array<String>) {
    val base = args.getOrElse(0) { "/tmp/fitsmate-demo" }
    val src = demoData(File("$base-backup-src"))
    val subs = src.walkTopDown().filter { it.name.startsWith("M45_") }.sortedBy { it.name }.toList()
    val archive = File("$base-backup/Star Archive").apply { parentFile.deleteRecursively() }
    subs.take(8).forEach { it.copyTo(File(archive, "M 45/DwarfMini/2026-12-01/lights/${it.name}")) }
    val drive = File("$base-backup/E").apply { mkdirs() }
    val restored = File("$base-backup/restored")
    val shots = File(args.getOrElse(1) { "/tmp/fitsmate-shots" }).apply { mkdirs() }
    val home = File("$base-backup/home").apply { mkdirs() }
    val state = AppState()
    val b = BackupManager(home)
    val problems = ArrayList<String>()
    fun check(ok: Boolean, what: String) { println((if (ok) "OK   " else "FAIL ") + what); if (!ok) problems += what }

    application {
        Window(onCloseRequest = ::exitApplication, title = "FitsMate", state = rememberWindowState(size = DpSize(1000.dp, 860.dp))) {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { BackupPanel(state, b, Modifier.padding(16.dp).width(900.dp)) } }
            val win = window
            state.scope.launch {
                try {
                    b.chooseArchive(archive); b.chooseDestination(drive); b.chooseDaily(true); b.chooseTime("2:30")
                    check(b.time == "02:30", "the time is read as 02:30")
                    val full = withContext(Dispatchers.IO) { b.runNow(ArchiveBackup.Kind.DIFFERENTIAL) }
                    check(full?.kind == ArchiveBackup.Kind.FULL && full.copied == 8, "the first backup is a full one of 8 subs: ${b.status}")
                    subs.drop(8).take(4).forEach { it.copyTo(File(archive, "M 45/DwarfMini/2026-12-08/lights/${it.name}")) }
                    val diff = withContext(Dispatchers.IO) { b.runNow(b.nextKind) }
                    check(diff?.kind == ArchiveBackup.Kind.DIFFERENTIAL && diff.copied == 4 && diff.unchanged == 8, "the differential copies only the 4 new subs: ${b.status}")
                    check(!b.isDue(java.time.LocalDate.now().atTime(23, 0)) || b.sets.none { it.finished.toLocalDate() == java.time.LocalDate.now() }, "not due again today once it has run")
                    withContext(Dispatchers.IO) { ArchiveBackup.restore(b.sets.last(), restored) }
                    val same = archive.walkTopDown().filter { it.isFile }.all { f -> File(restored, f.relativeTo(archive).path).let { it.isFile && it.readBytes().contentEquals(f.readBytes()) } }
                    check(same && restored.walkTopDown().count { it.isFile } == 12, "restoring the newest differential gives back all 12 subs")
                    delay(1500)
                    withContext(Dispatchers.IO) { javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(win.bounds), "png", File(shots, "backup-1-panel.png")) }
                } catch (x: Throwable) { x.printStackTrace(); problems += x.toString() }
                if (problems.isNotEmpty()) { println("BACKUP DEMO FAILED: " + problems.joinToString("; ")); exitProcess(1) }
                println("BACKUP DEMO OK")
                exitProcess(0)
            }
        }
    }
}
