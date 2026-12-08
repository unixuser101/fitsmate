package app.fitsmate.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.fitsmate.core.ArchiveBackup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Backups of the Star Archive: settings, the daily schedule (while FitsMate is open, and through
 * Windows Task Scheduler when it is closed), and running a backup. Settings live in their own file
 * so `FitsMate.exe --backup` can run a backup without opening the window.
 */
class BackupManager(private val home: File = File(System.getProperty("user.home"), ".fitsmate").apply { mkdirs() }) {
    private val file = File(home, "backup.properties")
    private val props = java.util.Properties().apply { runCatching { file.inputStream().use { load(it) } } }
    private fun save() { runCatching { file.outputStream().use { props.store(it, "FitsMate backup") } } }
    private fun set(k: String, v: String) { props.setProperty(k, v); save() }
    val logFile = File(home, "backup log.txt")

    var archive by mutableStateOf(props.getProperty("archive", ""))
        private set
    var destination by mutableStateOf(props.getProperty("destination", ""))
        private set
    var daily by mutableStateOf(props.getProperty("daily", "false") == "true")
        private set
    var time by mutableStateOf(props.getProperty("time", "02:00"))
        private set
    var whenClosed by mutableStateOf(props.getProperty("whenClosed", "false") == "true")
        private set
    var fullEveryDays by mutableStateOf(props.getProperty("fullEveryDays", "0").toIntOrNull() ?: 0)
        private set
    var keepFulls by mutableStateOf(props.getProperty("keepFulls", "2").toIntOrNull() ?: 2)
        private set
    var keepDifferentials by mutableStateOf(props.getProperty("keepDifferentials", "7").toIntOrNull() ?: 7)
        private set

    var running by mutableStateOf(false)
    var progress by mutableStateOf<ArchiveBackup.Progress?>(null)
    var status by mutableStateOf<String?>(props.getProperty("lastStatus"))
    var statusIsError by mutableStateOf(props.getProperty("lastStatusError", "false") == "true")
    var sets by mutableStateOf<List<ArchiveBackup.BackupSet>>(emptyList())
    @Volatile private var stop = false

    val archiveDir: File? get() = archive.takeIf { it.isNotBlank() }?.let(::File)
    val destinationDir: File? get() = destination.takeIf { it.isNotBlank() }?.let(::File)
    val setsDir: File? get() = archiveDir?.let { a -> destinationDir?.let { ArchiveBackup.setsDir(it, a) } }
    val googleDrives: List<File> by lazy { ArchiveBackup.googleDriveFolders() }

    /** First use: back up the archive the Library has open. */
    fun suggestArchive(f: File?) { if (archive.isBlank() && f != null) chooseArchive(f) }
    fun chooseArchive(f: File) { archive = f.path; set("archive", archive); refreshSets() }
    fun chooseDestination(f: File) { destination = f.path; set("destination", destination); refreshSets(); reinstallTask() }
    fun chooseDaily(on: Boolean) { daily = on; set("daily", on.toString()); reinstallTask() }
    fun chooseTime(t: String): Boolean {
        val p = parseTime(t) ?: return false
        time = p.format(hhmm); set("time", time); reinstallTask(); return true
    }
    fun chooseWhenClosed(on: Boolean) {
        whenClosed = on; set("whenClosed", on.toString())
        if (!on) runCatching { TaskScheduler.remove() }
        reinstallTask()
    }
    fun chooseFullEveryDays(n: Int) { fullEveryDays = n.coerceIn(0, 3650); set("fullEveryDays", fullEveryDays.toString()) }
    fun chooseKeep(fulls: Int, diffs: Int) {
        keepFulls = fulls.coerceIn(1, 20); keepDifferentials = diffs.coerceIn(1, 365)
        set("keepFulls", keepFulls.toString()); set("keepDifferentials", keepDifferentials.toString())
    }

    fun refreshSets() { sets = setsDir?.let { d -> runCatching { ArchiveBackup.sets(d) }.getOrNull() } ?: emptyList() }

    val nextKind: ArchiveBackup.Kind get() = setsDir?.let { ArchiveBackup.nextKind(it, fullEveryDays) } ?: ArchiveBackup.Kind.FULL

    fun stop() { stop = true }

    /** Runs one backup and records the outcome. Blocking; call off the UI thread. */
    fun runNow(kind: ArchiveBackup.Kind, scheduled: Boolean = false): ArchiveBackup.Result? {
        val a = archiveDir ?: return fail("Choose the archive folder to back up.")
        val d = destinationDir ?: return fail("Choose where to put the backup.")
        if (!d.isDirectory) return fail("The backup folder ${d.path} isn't there. Is the drive plugged in?")
        stop = false
        running = true
        progress = null
        var lastUi = 0L
        return try {
            val r = ArchiveBackup.run(a, d, kind, keepFulls, keepDifferentials, cancelled = { stop }) { p ->
                val t = System.currentTimeMillis()
                if (t - lastUi > 250 || p.filesDone == p.files) { lastUi = t; progress = p }
            }
            done((if (scheduled) "Daily run: " else "") + r.summary + " Took ${duration(r.seconds)}.", false)
            r
        } catch (x: InterruptedException) {
            fail(x.message ?: "Backup stopped.")
        } catch (x: Exception) {
            fail("Backup failed: ${x.message ?: x.javaClass.simpleName}")
        } finally {
            running = false
            progress = null
            set("lastAttempt", LocalDate.now().toString())
            refreshSets()
        }
    }

    private fun fail(msg: String): ArchiveBackup.Result? { done(msg, true); return null }

    private fun done(msg: String, error: Boolean) {
        val line = "${LocalDateTime.now().format(logTime)}  $msg"
        status = line; statusIsError = error
        props.setProperty("lastStatus", line); props.setProperty("lastStatusError", error.toString()); save()
        runCatching { logFile.appendText(line + System.lineSeparator()) }
    }

    /** True once today's scheduled time has passed and no backup or attempt has been made since. */
    fun isDue(now: LocalDateTime = LocalDateTime.now()): Boolean {
        if (!daily || running) return false
        val at = parseTime(time) ?: return false
        val due = now.toLocalDate().atTime(at)
        if (now < due) return false
        if (props.getProperty("lastAttempt") == now.toLocalDate().toString()) return false
        return sets.none { it.finished >= due }
    }

    /** While the window is open: checks once a minute whether the daily backup is due. */
    fun startScheduler(scope: CoroutineScope) {
        scope.launch {
            withContext(Dispatchers.IO) { refreshSets() }
            while (true) {
                // With Task Scheduler on, Windows starts it (even while the window is open).
                if (!(whenClosed && TaskScheduler.available) && isDue()) withContext(Dispatchers.IO) { runNow(nextKind, scheduled = true) }
                delay(60_000)
            }
        }
    }

    fun startNow(scope: CoroutineScope, kind: ArchiveBackup.Kind) {
        if (running) return
        scope.launch(Dispatchers.IO) { runNow(kind) }
    }

    /** Copies one backup set (with the full backup it needs) back out as a complete archive. */
    fun restore(scope: CoroutineScope, s: ArchiveBackup.BackupSet, into: File) {
        if (running) return
        scope.launch(Dispatchers.IO) {
            stop = false; running = true
            try {
                val n = ArchiveBackup.restore(s, into, cancelled = { stop }) { progress = it }
                done("Restored ${s.name} ($n files) into ${into.path}.", false)
            } catch (x: Exception) {
                done("Restore failed: ${x.message ?: x.javaClass.simpleName}", true)
            } finally { running = false; progress = null }
        }
    }

    /** Keeps the Windows task in step with the settings. */
    private fun reinstallTask() {
        if (!TaskScheduler.available) return
        val r = runCatching {
            if (whenClosed && daily && destination.isNotBlank()) TaskScheduler.install(parseTime(time) ?: LocalTime.of(2, 0))
            else if (!whenClosed || !daily) TaskScheduler.remove()
        }
        r.exceptionOrNull()?.let { done("Could not set up Windows Task Scheduler: ${it.message}", true) }
    }

    companion object {
        private val hhmm = DateTimeFormatter.ofPattern("HH:mm")
        private val logTime = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm")
        fun parseTime(t: String): LocalTime? {
            val m = Regex("""^\s*(\d{1,2})[:.]?(\d{2})\s*$""").find(t) ?: return null
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
            return if (h in 0..23 && min in 0..59) LocalTime.of(h, min) else null
        }

        /** `FitsMate.exe --backup`: the run Windows Task Scheduler starts. No window; writes the backup log. */
        fun runHeadless(): Int {
            val m = BackupManager()
            m.refreshSets()
            val r = m.runNow(m.nextKind, scheduled = true)
            return if (r == null) 1 else 0
        }
    }
}

/** The "FitsMate Backup" task in Windows Task Scheduler, which runs `FitsMate.exe --backup` daily. */
object TaskScheduler {
    const val NAME = "FitsMate Backup"
    private val exe: File? get() = Updater.appDir?.let { File(it, "FitsMate.exe") }?.takeIf { it.isFile }
    /** Only from the installed or unzipped Windows app; a development run has no FitsMate.exe. */
    val available: Boolean get() = Updater.isWindows && exe != null

    fun install(at: LocalTime) {
        val e = exe ?: throw IOException("FitsMate.exe not found.")
        val start = LocalDate.now().atTime(at).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        // StartWhenAvailable: if the PC was off or asleep at that time, run when it is next on.
        val xml = """
            <?xml version="1.0" encoding="UTF-16"?>
            <Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
              <RegistrationInfo><Description>FitsMate daily Star Archive backup</Description></RegistrationInfo>
              <Triggers><CalendarTrigger><StartBoundary>$start</StartBoundary><ScheduleByDay><DaysInterval>1</DaysInterval></ScheduleByDay></CalendarTrigger></Triggers>
              <Settings>
                <StartWhenAvailable>true</StartWhenAvailable>
                <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
                <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
                <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
                <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
              </Settings>
              <Actions Context="Author"><Exec><Command>${xmlEscape(e.path)}</Command><Arguments>--backup</Arguments></Exec></Actions>
            </Task>
        """.trimIndent()
        val f = File.createTempFile("fitsmate-task", ".xml")
        try {
            f.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + xml.toByteArray(Charsets.UTF_16LE))
            schtasks("/Create", "/F", "/TN", NAME, "/XML", f.path)
        } finally { f.delete() }
    }

    fun remove() { if (installed()) schtasks("/Delete", "/F", "/TN", NAME) }

    fun installed(): Boolean = available && runCatching { schtasks("/Query", "/TN", NAME); true }.getOrDefault(false)

    private fun xmlEscape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun schtasks(vararg args: String): String {
        val p = ProcessBuilder(listOf("schtasks") + args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (p.waitFor() != 0) throw IOException(out.trim().ifEmpty { "schtasks failed" })
        return out
    }
}
