package app.fitsmate.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.fitsmate.core.CopyPlan
import app.fitsmate.core.DarkMatcher
import app.fitsmate.core.FlatMatcher
import app.fitsmate.core.DwarfNames
import app.fitsmate.core.FileScopeClient
import app.fitsmate.core.Fits
import app.fitsmate.core.FitsHeader
import app.fitsmate.core.AnalysisCache
import app.fitsmate.core.FrameAnalyzer
import app.fitsmate.core.FrameMetrics
import app.fitsmate.core.FtpScopeClient
import app.fitsmate.core.RemoteEntry
import app.fitsmate.core.ScopeClient
import app.fitsmate.core.ScopeFinder
import app.fitsmate.core.SequenceFlagger
import app.fitsmate.core.Session
import app.fitsmate.core.SessionKind
import app.fitsmate.core.SessionScanner
import app.fitsmate.core.ShotsInfo
import app.fitsmate.core.SmbScopeClient
import app.fitsmate.core.stack.RejectMethod
import app.fitsmate.core.stack.Stacker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.security.MessageDigest

/** The left menu's sections. */
enum class Section(val label: String) { LIBRARY("Library"), TELESCOPE("Telescope"), STACKING("Stacking"), PICTURES("Pictures"), GALLERY("Gallery"), WORKFLOWS("Workflows"), ARCHIVE("Archive tools"), PROFILE("Profile"), SETTINGS("Settings") }

sealed interface Screen {
    data object Connect : Screen
    data object Sessions : Screen
    data class Detail(val session: Session) : Screen
    data class Review(val session: Session, val index: Int, val back: Screen? = null) : Screen
    data class Stack(val session: Session) : Screen
    /** Lucky imaging of one planetary video (SER or raw AVI) in [session]. */
    data class Planetary(val session: Session, val video: RemoteEntry) : Screen
    /** Combining already-stacked FITS files from one folder; [chosen] holds the ticked paths. */
    data class Combine(val dir: File, val files: List<File>, val chosen: Set<String>) : Screen
    /** Stacking every target in the folder, one after another. */
    data object Batch : Screen
    /** The open folder as object → telescope → night, with tick-boxes to stack any part. */
    data object Library : Screen
    /** Section pages of the left menu. */
    data object Telescope : Screen
    data object Stacking : Screen
    data object Pictures : Screen
    /** The workflow builder: boxes for tools from SASpro, RC Astro, Siril, GraXpert and StarNet, joined by pipes. */
    data object Workflows : Screen
    /** The web gallery: a page of your Final pictures with the info boxes, telescopes and your profile. */
    data object Gallery : Screen
    /** About you: name, photo, bio, where you observe from and your kit. */
    data object Profile : Screen
    data object ArchiveTools : Screen
    data object Settings : Screen
    /** FITS files opened one by one (Open FITS files…, or "Open with" from Explorer). */
    data class Files(val files: List<File>, val index: Int, val back: Screen) : Screen
}

class FitsView(val image: ImageBitmap, val header: FitsHeader, val width: Int, val height: Int)

data class StackFolder(
    val id: String, val name: String, val client: ScopeClient, val frames: List<Pair<RemoteEntry, RemoteEntry?>>, val sessions: Int, val darks: Int,
    /** Flats (and bias) for each light frame's path, where its night has them. */
    val flats: Map<String, FlatMatcher.Match> = emptyMap(),
)

data class CopyJob(val progress: CopyProgress? = null, val result: CopyResult? = null, val error: String? = null, val destination: String = "", val move: Boolean = false)

/** A planetary stack: its progress, then the result and preview. */
data class PlanetaryJob(
    val running: Boolean = false,
    val progress: Stacker.Progress? = null,
    val result: Stacker.Result? = null,
    val preview: ImageBitmap? = null,
    val previewArgb: IntArray? = null,
    val log: List<String> = emptyList(),
    val error: String? = null,
    val savedTo: String? = null,
)

data class StackJob(
    val running: Boolean = false,
    val progress: Stacker.Progress? = null,
    val result: Stacker.Result? = null,
    val preview: ImageBitmap? = null,
    val previewArgb: IntArray? = null,
    val darks: String? = null,
    val flats: String? = null,
    val nights: Int = 1,
    val error: String? = null,
    val savedTo: String? = null,
    /** The files written by the last save. */
    val savedFiles: List<String> = emptyList(),
    /** The part of the stack that is saved; starts as the auto crop. */
    val crop: app.fitsmate.core.stack.CropRect? = null,
    val autoCrop: app.fitsmate.core.stack.CropRect? = null,
    /** When stacking started and when the current stage started (System.currentTimeMillis). */
    val startedAt: Long = 0,
    val stageStartedAt: Long = 0,
    val finishedAt: Long = 0,
    /** Every file that went in, for the `_sources.csv` saved beside the stack. */
    val sources: List<app.fitsmate.core.StackSources.Source> = emptyList(),
    /** For a comet stack, which of its images the preview shows. */
    val cometView: AppState.CometView = AppState.CometView.COMBINED,
    /** The live view while stacking: the sub being prepared, then the stack as it grows. */
    val live: ImageBitmap? = null,
    val liveCaption: String? = null,
    /** Time spent checking subs just before this stack (not counted in [startedAt]..[finishedAt]). */
    val checkSeconds: Double? = null,
) {
    /** "Stacked in 21 s" style time, once finished; with the sub check before it when there was one. */
    val took: String? get() = finishedAt.takeIf { it > 0 && startedAt > 0 }?.let { end ->
        "in " + duration((end - startedAt) / 1000.0) + (checkSeconds?.let { " (plus ${duration(it)} checking subs first)" } ?: "")
    }
}

/** 21 s, or 2 min 5 s. */
fun duration(seconds: Double): String {
    val s = kotlin.math.round(seconds).toLong()
    return if (s < 90) "$s s" else "${s / 60} min ${s % 60} s"
}

/** Everything the window shows, and the work behind it. Runs work off the UI thread. */
class AppState {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lock = Mutex()
    private var client: ScopeClient? = null
    private val home = File(System.getProperty("user.home"), ".fitsmate").apply { mkdirs() }
    private val cacheDir = File(home, "cache").apply { mkdirs() }
    private val prefsFile = File(home, "settings.properties")
    private val prefs = java.util.Properties().apply { runCatching { prefsFile.inputStream().use { load(it) } } }
    private fun savePrefs() { runCatching { prefsFile.outputStream().use { prefs.store(it, "FitsMate") } } }

    /** Star Archive backups and their daily schedule. */
    val backup = BackupManager(home).also { it.startScheduler(scope) }

    var screen by mutableStateOf<Screen>(Screen.Connect)

    /** True while the Library's archive is the open folder (connecting a telescope or opening another folder replaces it). */
    val libraryLoaded get() = isLocal && libraryTree.isNotEmpty()

    /** The left menu section that [screen] belongs to. */
    val section: Section get() = when (screen) {
        Screen.Connect, Screen.Library -> Section.LIBRARY
        Screen.Telescope -> Section.TELESCOPE
        Screen.Stacking, Screen.Batch, is Screen.Combine, is Screen.Files -> Section.STACKING
        Screen.Pictures -> Section.PICTURES
        Screen.Workflows -> Section.WORKFLOWS
        Screen.Gallery -> Section.GALLERY
        Screen.Profile -> Section.PROFILE
        Screen.ArchiveTools -> Section.ARCHIVE
        Screen.Settings -> Section.SETTINGS
        Screen.Sessions, is Screen.Detail, is Screen.Review, is Screen.Stack, is Screen.Planetary -> if (isLocal) Section.STACKING else Section.TELESCOPE
    }

    /** The last work screen of each section (a telescope's nights, a running stack), to come back to from the menu. */
    private val sectionWork = mutableMapOf<Section, Screen>()
    private fun isSectionPage(s: Screen) = s == Screen.Connect || s == Screen.Telescope || s == Screen.Stacking || s == Screen.Pictures || s == Screen.Workflows || s == Screen.Gallery || s == Screen.Profile || s == Screen.ArchiveTools || s == Screen.Settings

    /** A click on the left menu: the section's work in progress if there is one, else its page. A second click shows the page. */
    fun goTo(sec: Section) {
        val here = section
        if (!isSectionPage(screen)) sectionWork[here] = screen
        val work = sectionWork[sec]?.takeIf { sec != here && stillValid(it, sec) }
        screen = work ?: when (sec) {
            Section.LIBRARY -> when {
                libraryLoaded -> Screen.Library
                libraryRoot != null && !busy && !stack.running && !batchRunning -> { openLibraryAt(libraryRoot!!); Screen.Connect }
                else -> Screen.Connect
            }
            Section.TELESCOPE -> Screen.Telescope
            Section.STACKING -> Screen.Stacking
            Section.PICTURES -> Screen.Pictures
            Section.WORKFLOWS -> Screen.Workflows
            Section.GALLERY -> Screen.Gallery
            Section.PROFILE -> Screen.Profile
            Section.ARCHIVE -> Screen.ArchiveTools
            Section.SETTINGS -> Screen.Settings
        }
        if (sec == Section.LIBRARY && screen == Screen.Library) sectionWork.remove(Section.LIBRARY)
    }

    private fun stillValid(s: Screen, sec: Section): Boolean = when (s) {
        Screen.Library -> libraryLoaded
        Screen.Sessions, is Screen.Detail, is Screen.Review, is Screen.Stack, is Screen.Planetary ->
            client != null && sessions.isNotEmpty() && (if (isLocal) Section.STACKING else Section.TELESCOPE) == sec && !(isLocal && libraryTree.isNotEmpty())
        else -> true
    }
    /** The first screen shows only the Library and the server until Other tools is pressed. */
    var showTools by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    var host by mutableStateOf(prefs.getProperty("host", FtpScopeClient.DEFAULT_HOST))
    var sourceName by mutableStateOf("")
    var sessions by mutableStateOf<List<Session>>(emptyList())
    var filter by mutableStateOf("Lights")
    var selected by mutableStateOf<Set<String>>(emptySet())
    var includeDarks by mutableStateOf(true)
    var stackedOnly by mutableStateOf(false)
    /** Copy into Target\Scope\Date\lights instead of the scope's own layout. */
    var organise by mutableStateOf(prefs.getProperty("organise", "true") == "true")
    /** The scope's name in that layout, remembered per kind of telescope. */
    var scopeName by mutableStateOf("")
    fun defaultScopeName(): String = prefs.getProperty("scopeName.$brand") ?: when (brand) { "DWARF" -> "DwarfMini"; "Seestar" -> "S50"; else -> brand.replace(" ", "") }
    var scanProgress by mutableStateOf<Float?>(null)
    var scanResults by mutableStateOf<List<ScopeFinder.Found>?>(null)
    var update by mutableStateOf<Int?>(null)
    private var latestRelease: Updater.Release? = null
    /** Download progress while updating, 0..1; null when not updating. */
    var updating by mutableStateOf<Float?>(null)
    var copyJob by mutableStateOf<CopyJob?>(null)
    var badFrames by mutableStateOf(prefs.getProperty("badFrames", "").split('\n').filter { it.isNotBlank() }.toSet())
    /** Subs left out by the analysis (not by hand), so a stricter or gentler setting can redo them. */
    private var autoFlagged = prefs.getProperty("autoFlagged", "").split('\n').filter { it.isNotBlank() }.toSet()
    /** Subs the analysis flagged but that were put back by hand, so re-flagging leaves them in. */
    private var keptFrames = prefs.getProperty("keptFrames", "").split('\n').filter { it.isNotBlank() }.toSet()
    var strictness by mutableStateOf(runCatching { SequenceFlagger.Strictness.valueOf(prefs.getProperty("strictness", "MEDIUM")) }.getOrDefault(SequenceFlagger.Strictness.MEDIUM))
    val metrics = mutableStateMapOf<String, FrameMetrics>()
    val flagReasons = mutableStateMapOf<String, List<String>>()
    var analysing by mutableStateOf<Pair<Int, Int>?>(null)
    var stackMethod by mutableStateOf(RejectMethod.AUTO)
    /** How finely colour subs are stacked: remembered, and used by the Library, batch and the server too. */
    var stackResolution by mutableStateOf(runCatching { app.fitsmate.core.stack.Resolution.valueOf(prefs.getProperty("resolution", "AUTO")) }.getOrDefault(app.fitsmate.core.stack.Resolution.AUTO))
        private set
    fun chooseResolution(r: app.fitsmate.core.stack.Resolution) { stackResolution = r; prefs.setProperty("resolution", r.name); savePrefs() }
    /** Take gradients (light pollution, moon, vignetting) out of each new stack. */
    var removeGradient by mutableStateOf(prefs.getProperty("removeGradient", "true") == "true")
    fun chooseRemoveGradient(on: Boolean) { removeGradient = on; prefs.setProperty("removeGradient", on.toString()); savePrefs() }
    /** Calibrate each new colour stack's colours on the catalogue's star colours (needs plate solving). */
    var colourCalibrate by mutableStateOf(prefs.getProperty("colourCalibrate", "true") == "true")
    fun chooseColourCalibrate(on: Boolean) { colourCalibrate = on; prefs.setProperty("colourCalibrate", on.toString()); savePrefs() }
    /**
     * When SASpro is on this PC, leave gradient removal and colour calibration to its workflows
     * (Finish in SASpro), so they aren't done twice: the stack stays as it came off the sensor.
     */
    var leaveToSasPro by mutableStateOf(prefs.getProperty("leaveToSasPro", "true") == "true")
    fun chooseLeaveToSasPro(on: Boolean) { leaveToSasPro = on; prefs.setProperty("leaveToSasPro", on.toString()); savePrefs() }
    /** True when SASpro will do the gradient and colour instead of the stacker. */
    val sasProDoesBackground: Boolean get() = leaveToSasPro && sasPro != null
    /** Download deeper Gaia stars for each new stack's field (plate solving small fields, colour calibration). Off: the bundled catalogue only. */
    var gaiaDownload by mutableStateOf(prefs.getProperty("gaiaDownload", "false") == "true")
    fun chooseGaiaDownload(on: Boolean) { gaiaDownload = on; prefs.setProperty("gaiaDownload", on.toString()); savePrefs() }
    var stackExtra by mutableStateOf<Set<String>>(emptySet())
    var stackFolders by mutableStateOf<List<StackFolder>>(emptyList())
    var stack by mutableStateOf(StackJob())
    @Volatile private var cancelFlag = false
    private var analyseJob: Job? = null
    private var analyseRun = 0

    val isLocal get() = client is FileScopeClient
    val brand get() = client?.brand ?: ""

    init { checkForUpdate() }

    private fun task(block: suspend () -> Unit): Job =
        scope.launch {
            busy = true; error = null
            try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { error = e.message ?: e.toString() } finally { busy = false }
        }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
    private suspend fun <T> scoped(block: (ScopeClient) -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { val c = client ?: throw IOException("Not connected"); c.ensureAlive(); block(c) }
    }

    // ---- Connecting ----

    /** Checks GitHub for a newer build; [manual] also says so when this one is the latest. */
    fun checkForUpdate(manual: Boolean = false) {
        scope.launch {
            val r = io { runCatching { Updater.latest() } }
            r.getOrNull()?.let { latestRelease = it }
            val latest = r.getOrNull()?.build
            when {
                latest != null && latest > BuildInfo.BUILD -> update = latest
                !manual -> {}
                r.isFailure -> error = "Couldn't check for updates: ${r.exceptionOrNull()?.message}"
                else -> notice = "You have the latest build (${BuildInfo.BUILD})."
            }
        }
    }

    val canSelfUpdate get() = Updater.canSelfUpdate

    /** Checks GitHub now and waits for the answer (the Star Archive server's update check; not on the UI thread). */
    fun checkForUpdateNow() {
        val r = runCatching { Updater.latest() }.getOrNull() ?: return
        runBlocking(Dispatchers.Main) {
            latestRelease = r
            if (r.build > BuildInfo.BUILD) update = r.build
        }
    }

    /** Updates from the phone or a browser: null when the update started, else why not. */
    fun updateForServer(): String? = when {
        updating != null -> null
        latestRelease == null || (update ?: 0) <= BuildInfo.BUILD -> "This PC already has the newest build (${BuildInfo.BUILD})."
        !Updater.canSelfUpdate -> "This copy of FitsMate can't update itself. Update it on the PC."
        stack.running || batchRunning -> "A stack is running on the PC. Update when it has finished."
        copyJob != null || archiveJob?.running == true -> "FitsMate on the PC is copying files. Update when it has finished."
        else -> { updateNow { kotlin.system.exitProcess(0) }; null }
    }

    /** Downloads and installs the new build, then closes so it can restart as the new version. */
    fun updateNow(exit: () -> Unit) {
        val r = latestRelease ?: return openDownloadPage()
        if (!Updater.canSelfUpdate) return openDownloadPage()
        if (stack.running) { error = "Wait for the stack to finish, then update."; return }
        updating = 0f
        scope.launch {
            try {
                io { Updater.downloadAndApply(r) { p -> scope.launch { updating = p } } }
                updating = 1f
                delay(1500)
                exit()
            } catch (e: Exception) {
                updating = null
                error = "Update failed: ${e.message ?: e}. You can download it instead."
            }
        }
    }

    fun openDownloadPage() = browse("https://github.com/${BuildInfo.REPO}/releases/latest")

    fun browse(url: String) { runCatching { java.awt.Desktop.getDesktop().browse(URI(url)) } }
    fun openFolder(f: File) { runCatching { java.awt.Desktop.getDesktop().open(f) } }

    /** This computer's IPv4 networks (WiFi, Ethernet, a phone hotspot), for the scope search. */
    private fun localSubnets(): List<Pair<Inet4Address, Int>> = NetworkInterface.getNetworkInterfaces().toList()
        .filter { runCatching { it.isUp && !it.isLoopback && !it.isVirtual }.getOrDefault(false) }
        .flatMap { it.interfaceAddresses }
        .mapNotNull { a -> (a.address as? Inet4Address)?.takeIf { !it.isLinkLocalAddress }?.let { it to a.networkPrefixLength.toInt() } }

    fun findScopes() {
        scope.launch {
            scanProgress = 0f; scanResults = null; error = null
            try {
                val subnets = localSubnets()
                if (subnets.isEmpty()) throw IOException("This computer is not on a network. Join the telescope's WiFi, or the network it uses in station mode.")
                val jobs = subnets.map { it to ScopeFinder.candidates(it.first, it.second) }
                val total = jobs.sumOf { it.second.size }.coerceAtLeast(1)
                var offset = 0
                val found = io {
                    jobs.flatMap { (_, hosts) ->
                        val base = offset; offset += hosts.size
                        ScopeFinder().scan(hosts) { done, _ -> scope.launch { scanProgress = (base + done).toFloat() / total } }
                    }.sortedByDescending { it.looksLikeDwarf }
                }
                scanResults = found
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            } finally {
                scanProgress = null
            }
        }
    }

    fun connect(to: String = host) = task {
        host = to.trim()
        io {
            runBlocking { lock.withLock { client?.close(); client = null } }
            val ftp = FtpScopeClient(host = host, timeoutMillis = 5000)
            val ftpError = try { ftp.connect(); client = ftp; null } catch (e: IOException) { ftp.close(); e }
            if (client == null) {
                val smb = SmbScopeClient(host, timeoutSeconds = 8)
                try { smb.connect(); client = smb } catch (e: Exception) {
                    smb.close()
                    throw IOException("Could not reach a telescope at $host. Check this computer is on the telescope's WiFi (or the same network in station mode). (DWARF: ${ftpError?.message}; Seestar: ${e.message})", e)
                }
            }
        }
        prefs.setProperty("host", host); savePrefs()
        forgetAnalysis()
        sourceName = "${brand} at $host"
        rescan(Screen.Sessions)
    }

    fun openLocal(dir: File) = task {
        io { runBlocking { lock.withLock { client?.close(); client = FileScopeClient(dir) } } }
        forgetAnalysis()
        prefs.setProperty("lastFolder", dir.path); savePrefs()
        sourceName = dir.path
        libraryTree = emptyList(); librarySelected = emptySet(); libraryOpen = emptySet()
        rescan(Screen.Sessions)
        showLightsIfAny()
    }

    /** Lights filter when there are light frames, else everything, so a folder never looks empty. */
    private fun showLightsIfAny() {
        val lights = sessions.filter { it.kind == SessionKind.ASTRO || it.kind == SessionKind.RESTACK }
        filter = if (lights.isNotEmpty()) "Lights" else "All"
        // One folder of subs: go straight to it.
        val withSubs = sessions.filter { it.lightFrames.isNotEmpty() }
        if (withSubs.size == 1) screen = Screen.Detail(withSubs.first())
    }

    /** Shows single FITS files without opening a telescope or a whole folder. */
    fun openFiles(files: List<File>) {
        val ok = files.filter { it.isFile }
        if (ok.isEmpty()) { if (files.isNotEmpty()) error = "Can't find ${files.first().path}"; return }
        ok.first().parentFile?.let { prefs.setProperty("lastFileFolder", it.path); savePrefs() }
        val back = (screen as? Screen.Files)?.back ?: screen
        screen = Screen.Files(ok, 0, back)
    }

    /**
     * Treats FITS files opened one by one as a session, so the reviewer can measure and flag them.
     * Uses the folder they share as the source; frames are read in place, never copied.
     */
    fun analyseFiles(files: List<File>) = task {
        val root = commonFolder(files) ?: throw IOException("These files are on different drives. Open them from one folder.")
        val entries = files.map { f ->
            val rel = root.toPath().relativize(f.absoluteFile.toPath()).joinToString("/")
            RemoteEntry("/$rel", false, f.length(), f.lastModified())
        }
        io { runBlocking { lock.withLock { client?.close(); client = FileScopeClient(root) } } }
        forgetAnalysis()
        sourceName = root.path
        val name = root.name.ifEmpty { root.path }
        val session = SessionScanner.refine(Session("/", SessionKind.OTHER, app.fitsmate.core.FolderInfo(), entries)).let { s ->
            if (s.info.target == null) s.copy(info = s.info.copy(target = name)) else s
        }
        if (session.lightFrames.size < 2) throw IOException("Pick at least two light frames to compare.")
        sessions = listOf(session)
        reviewAndAnalyse(session)
    }

    private fun commonFolder(files: List<File>): File? {
        var dir: File? = files.firstOrNull()?.absoluteFile?.parentFile ?: return null
        while (dir != null && files.any { !it.absoluteFile.toPath().startsWith(dir!!.toPath()) }) dir = dir.parentFile
        return dir
    }

    fun showFile(index: Int) {
        val s = screen as? Screen.Files ?: return
        screen = s.copy(index = index.coerceIn(0, s.files.lastIndex))
    }

    val lastFileFolder: File? get() = prefs.getProperty("lastFileFolder")?.let(::File)?.takeIf { it.isDirectory }

    suspend fun fits(f: File, maxSide: Int = 2000): FitsView = withContext(Dispatchers.IO) {
        val p = f.inputStream().buffered(1 shl 16).use { Fits.readPreview(it, maxSide) }
        FitsView(argbToImage(p.pixels, p.width, p.height), p.header, p.width, p.height)
    }

    val lastFolder: File? get() = prefs.getProperty("lastFolder")?.let(::File)?.takeIf { it.isDirectory }

    private suspend fun rescan(next: Screen? = null) {
        val s = scoped { SessionScanner(it).scan("/") }
        sessions = s
        selected = selected.filter { p -> s.any { it.path == p } }.toSet()
        if (next != null) screen = next
    }

    fun refresh() = task { rescan() }

    fun disconnect() {
        scope.launch { io { runBlocking { lock.withLock { client?.close(); client = null } } } }
        sessions = emptyList(); selected = emptySet(); screen = Screen.Connect
    }

    // ---- Files ----

    private fun key(e: RemoteEntry): String {
        val d = MessageDigest.getInstance("SHA-1").digest("$sourceName|${e.path}|${e.size}|${e.modifiedMillis}".toByteArray())
        return d.joinToString("") { "%02x".format(it) }.take(24)
    }

    private fun cacheFile(e: RemoteEntry) = File(cacheDir, key(e) + "." + e.name.substringAfterLast('.', "bin"))

    /** The file on disk: the original for a local folder, else a cached download. */
    suspend fun local(e: RemoteEntry): File {
        (client as? FileScopeClient)?.let { c -> return c.fileOf(e.path) }
        val f = cacheFile(e)
        if (f.isFile && f.length() == e.size) return f
        scoped { c ->
            val tmp = File(f.path + ".part")
            c.read(e.path) { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!tmp.renameTo(f)) throw IOException("Could not cache ${e.name}")
        }
        return f
    }

    suspend fun image(e: RemoteEntry): ImageBitmap = withContext(Dispatchers.IO) {
        val f = local(e)
        org.jetbrains.skia.Image.makeFromEncoded(f.readBytes()).toComposeImageBitmap()
    }

    suspend fun fits(e: RemoteEntry, maxSide: Int = 2000): FitsView = withContext(Dispatchers.IO) {
        val f = local(e)
        val p = f.inputStream().buffered().use { Fits.readPreview(it, maxSide) }
        FitsView(argbToImage(p.pixels, p.width, p.height), p.header, p.width, p.height)
    }

    suspend fun shotsInfo(s: Session): ShotsInfo? = s.files.firstOrNull { it.name.equals("shotsInfo.json", true) }?.let { e ->
        runCatching { ShotsInfo.parse(local(e).readText()) }.getOrNull()
    }

    suspend fun matchDark(s: Session): DarkMatcher.Match? {
        if (s.kind != SessionKind.ASTRO) return null
        val t = DarkMatcher.target(s, shotsInfo(s)) ?: return null
        return DarkMatcher.match(t, DarkMatcher.darkFiles(sessions))
    }

    /** The flats (and bias for them) kept with a light session's night, if any. */
    fun matchFlats(s: Session): FlatMatcher.Match? =
        if (s.kind != SessionKind.ASTRO) null else FlatMatcher.match(s, sessions.flatMap { it.files })

    // ---- Selection and copying ----

    fun toggleSelected(s: Session) { selected = if (s.path in selected) selected - s.path else selected + s.path }
    val selectedSessions get() = sessions.filter { it.path in selected }

    fun copySelected(dest: File, move: Boolean) {
        val chosen = selectedSessions
        cancelFlag = false
        copyJob = CopyJob(destination = dest.path, move = move)
        scope.launch {
            try {
                val darks = if (includeDarks) chosen.associate { s -> s.path to listOfNotNull(matchDark(s)?.dark) } else emptyMap()
                val scopeLabel = scopeName.trim().ifEmpty { defaultScopeName() }
                prefs.setProperty("organise", organise.toString())
                if (organise) prefs.setProperty("scopeName.$brand", scopeLabel)
                savePrefs()
                val plan = (if (organise) CopyPlan.organised(chosen, scopeLabel, includeThumbnails = true, skipLightFrames = stackedOnly, darks = darks)
                    else CopyPlan.of(chosen, includeThumbnails = true, skipLightFrames = stackedOnly, darks = darks))
                    .let { p -> p.copy(items = p.items.filter { it.entry.path !in badFrames }) }
                val deletable = if (move) chosen.flatMap { it.files }.map { it.path }.toSet() else emptySet()
                val result = withContext(Dispatchers.IO) {
                    lock.withLock {
                        val c = client ?: throw IOException("Not connected"); c.ensureAlive()
                        Copier(c).copy(plan, dest, deletable, { cancelFlag }) { p -> scope.launch { copyJob = copyJob?.copy(progress = p) } }
                    }
                }
                copyJob = copyJob?.copy(result = result)
                prefs.setProperty("dest", dest.path); savePrefs()
                if (move) rescan()
            } catch (e: InterruptedException) {
                copyJob = copyJob?.copy(error = "Cancelled. Start again to carry on; files already copied are skipped.")
            } catch (e: Exception) {
                copyJob = copyJob?.copy(error = e.message ?: e.toString())
            }
        }
    }

    val lastDestination: File? get() = prefs.getProperty("dest")?.let(::File)?.takeIf { it.isDirectory }
    fun cancel() { cancelFlag = true }

    // ---- Reviewing ----

    private fun setBad(set: Set<String>) {
        badFrames = set
        prefs.setProperty("badFrames", set.joinToString("\n")); savePrefs()
    }

    fun toggleBad(path: String) {
        setAuto(autoFlagged - path) // a choice made by hand stays, whatever the strictness
        if (path in badFrames) { setBad(badFrames - path); setKept(keptFrames + path) }
        else { setBad(badFrames + path); setKept(keptFrames - path) }
        saveAnalysis(listOf(path))
    }

    private fun setKept(set: Set<String>) {
        keptFrames = set
        prefs.setProperty("keptFrames", set.joinToString("\n")); savePrefs()
    }

    /** Another folder or telescope: paths are relative to it, so earlier numbers no longer apply. */
    private fun forgetAnalysis() {
        analyseJob?.cancel()
        metrics.clear(); flagReasons.clear(); setChecks.clear(); scopes.clear()
        autoChecked = emptySet()
    }

    /**
     * Loads the results saved beside [session]'s subs (see [AnalysisCache]) for the subs that are
     * unchanged since, with the choices made by hand. Returns how many subs it found numbers for.
     */
    private fun loadSaved(session: Session): Int {
        val c = client as? FileScopeClient ?: return 0
        var n = 0
        val bad = badFrames.toMutableSet(); val kept = keptFrames.toMutableSet(); val auto = autoFlagged.toMutableSet()
        session.lightFrames.groupBy { c.fileOf(it.path).parentFile }.forEach { (dir, frames) ->
            val saved = runCatching { AnalysisCache.read(dir) }.getOrDefault(emptyMap())
            if (saved.isEmpty()) return@forEach
            for (f in frames) {
                val e = saved[f.name] ?: continue
                if (!e.matches(c.fileOf(f.path))) continue
                e.metrics?.let { metrics[f.path] = it; n++ }
                // The saved file is the record for this folder: its choices win over old settings.
                auto.remove(f.path)
                when (e.choice) {
                    AnalysisCache.Choice.LEFT_OUT -> { bad += f.path; kept -= f.path }
                    AnalysisCache.Choice.KEPT -> { bad -= f.path; kept += f.path }
                    AnalysisCache.Choice.NONE -> { bad -= f.path; kept -= f.path }
                }
            }
        }
        if (bad != badFrames) setBad(bad)
        if (kept != keptFrames) setKept(kept)
        if (auto != autoFlagged) setAuto(auto)
        return n
    }

    /** Saves the numbers and hand choices for [paths] beside the subs, if the folder is writable. */
    private fun saveAnalysis(paths: Collection<String>) {
        val c = client as? FileScopeClient ?: return
        paths.map { c.fileOf(it) to it }.filter { it.first.isFile }.groupBy { it.first.parentFile }.forEach { (dir, files) ->
            AnalysisCache.write(dir, files.map { (f, p) ->
                val choice = when {
                    p in badFrames && p !in autoFlagged -> AnalysisCache.Choice.LEFT_OUT
                    p in keptFrames -> AnalysisCache.Choice.KEPT
                    else -> AnalysisCache.Choice.NONE
                }
                AnalysisCache.Entry(f.name, f.length(), f.lastModified(), metrics[p], choice)
            })
        }
    }

    /**
     * Shows a set's saved analysis without measuring anything: the red marks in the reviewer and
     * the summary on the Stack screen. Does nothing for a set that was never analysed.
     */
    fun restore(session: Session) {
        if (session.path in setChecks || loadSaved(session) == 0) return
        val r = reflag(session)
        val frames = session.lightFrames
        setChecks[session.path] = SetCheck(sequence(session).size, frames.size, frames.count { it.path in badFrames }, 0, null, r)
    }

    private fun setAuto(set: Set<String>) {
        autoFlagged = set
        prefs.setProperty("autoFlagged", set.joinToString("\n")); savePrefs()
    }

    /**
     * Flags [session]'s measured subs at the current strictness. Subs the analysis left out before
     * are put back first; subs left out by hand stay out. Files are never touched.
     */
    private fun reflag(session: Session): SequenceFlagger.Result? {
        val seq = sequence(session)
        if (seq.isEmpty()) return null
        val r = SequenceFlagger.flag(seq, strictness.thresholds)
        val paths = session.lightFrames.map { it.path }.toSet()
        paths.forEach { flagReasons.remove(it) }
        flagReasons.putAll(r.reasons)
        val previousAuto = autoFlagged.filter { it in paths }.toSet()
        val manual = badFrames.filter { it in paths && it !in previousAuto }.toSet()
        val newAuto = r.reasons.keys - manual - keptFrames
        setBad(badFrames - previousAuto + newAuto)
        setAuto(autoFlagged - previousAuto + newAuto)
        return r
    }

    /** Gentle / Medium / Ruthless: re-flags at once from the numbers already measured. */
    fun changeStrictness(session: Session, s: SequenceFlagger.Strictness) {
        strictness = s
        prefs.setProperty("strictness", s.name); savePrefs()
        reflag(session)
        refreshCheck(session)
    }

    /** Re-flags every analysed set going into the stack at the current strictness. */
    fun changeStrictnessForStack(sets: List<Session>, st: SequenceFlagger.Strictness) {
        strictness = st
        prefs.setProperty("strictness", st.name); savePrefs()
        for (s in sets) if (s.path in setChecks) { reflag(s); refreshCheck(s) }
    }

    private fun refreshCheck(session: Session) {
        val old = setChecks[session.path] ?: return
        setChecks[session.path] = old.copy(leftOut = session.lightFrames.count { it.path in badFrames }, result = SequenceFlagger.flag(sequence(session), strictness.thresholds).takeIf { sequence(session).isNotEmpty() })
    }

    fun putAllBack(session: Session) {
        val paths = session.lightFrames.map { it.path }.toSet()
        setKept(keptFrames + (badFrames intersect paths))
        setAuto(autoFlagged - paths)
        setBad(badFrames - paths)
        saveAnalysis(paths)
    }

    /** Opens the frame reviewer on [session] and starts measuring every sub straight away. */
    fun reviewAndAnalyse(session: Session) {
        screen = Screen.Review(session, 0)
        analyse(session)
    }

    /** What one set's analysis found, for the summary before stacking. */
    data class SetCheck(val measured: Int, val total: Int, val leftOut: Int, val failed: Int, val firstProblem: String?, val result: SequenceFlagger.Result?)

    /** The last analysis of each set (session path), shown on the Stack screen. */
    val setChecks = mutableStateMapOf<String, SetCheck>()
    /** Which telescope took each set (session path), for the picture beside it. */
    val scopes = mutableStateMapOf<String, app.fitsmate.core.ScopeIdentity.Scope?>()

    /** Works out [session]'s telescope once: folder name, else the first sub's header (local only), else sub names. */
    suspend fun identifyScope(session: Session): app.fitsmate.core.ScopeIdentity.Scope? {
        if (session.path in scopes) return scopes[session.path]
        val header = (client as? FileScopeClient)?.let { c ->
            session.lightFrames.firstOrNull()?.let { e -> withContext(Dispatchers.IO) { runCatching { c.fileOf(e.path).inputStream().buffered().use { Fits.readHeader(it) } }.getOrNull() } }
        }
        val id = app.fitsmate.core.ScopeIdentity.of(session, header)
        scopes[session.path] = id
        return id
    }

    /** Sets already checked automatically, so a stopped or failed check isn't restarted on its own. */
    private var autoChecked = emptySet<String>()

    /** Checks the sets going into a stack that haven't been analysed, without a button press. */
    fun autoCheck(sets: List<Session>) {
        sets.forEach(::restore)
        if (analysing != null || stack.running) return
        val todo = sets.filter { it.path !in setChecks && it.path !in autoChecked && it.lightFrames.size >= 2 }
        if (todo.isEmpty()) return
        autoChecked = autoChecked + todo.map { it.path }
        analyseSets(todo)
    }

    /** While several sets are analysed: which one (1-based) of how many. */
    var analysingSet by mutableStateOf<Pair<Int, Int>?>(null)

    fun analyse(session: Session) {
        analyseJob?.cancel()
        val run = ++analyseRun
        analyseJob = scope.launch {
            try {
                val c = measure(session)
                val r = c.result
                val problems = if (c.failed > 0) "\n\nCould not measure ${c.failed} of ${c.total} frames. First problem: ${c.firstProblem}" else ""
                if (r != null) {
                    notice = ("Measured ${c.measured} frames. Typical: FWHM %.2f px, b/a %.2f, %.0f stars. ${strictness.label}: flagged %d and left them out of the stack (shown in red). " +
                        "Your files are not touched. Check them, and press B or Put all back for any you want to keep.")
                        .format(r.medianFwhm, r.medianRoundness, r.medianStars, r.reasons.size) + problems
                } else {
                    error = "None of the ${c.total} frames could be measured.$problems"
                }
            } finally {
                if (run == analyseRun) analysing = null
            }
        }
    }

    /**
     * Analyses every set going into a stack, one after another. Each set (a night on one scope)
     * is judged against itself, since FWHM and star counts differ between scopes and nights.
     */
    fun analyseSets(sets: List<Session>) {
        analyseJob?.cancel()
        val run = ++analyseRun
        analysing = 0 to sets.sumOf { it.lightFrames.size }
        analysingSet = 1 to sets.size
        analyseJob = scope.launch {
            try {
                sets.forEachIndexed { i, s ->
                    analysingSet = (i + 1) to sets.size
                    measure(s)
                }
            } finally {
                // A newer check may have replaced this one; leave its progress showing.
                if (run == analyseRun) { analysing = null; analysingSet = null }
            }
        }
    }

    /** Measures the set's unmeasured subs on every core, then flags at the current strictness. */
    /** How long checking a set's subs took, for the next stack's log and the performance log. */
    data class CheckTiming(val seconds: Double, val analysed: Int, val fromEarlier: Int, val workers: Int,
        val readMsPerSub: Double = 0.0, val measureMsPerSub: Double = 0.0, val readMb: Double = 0.0) {
        /** e.g. "reading 310 ms per sub (13 MB/s), measuring 60 ms per sub" */
        val split: String get() = if (analysed == 0) "" else
            ", reading %.0f ms per sub (%.0f MB/s), measuring %.0f ms per sub".format(readMsPerSub, if (seconds > 0) readMb / seconds else 0.0, measureMsPerSub)
    }
    private val checkTimings = java.util.concurrent.ConcurrentHashMap<String, CheckTiming>()

    /** Checks [session]'s subs; with [toLog], each sub's numbers and every sub left out (and why) go to the details log. */
    private suspend fun measure(session: Session, toLog: Boolean = false): SetCheck {
        val frames = session.lightFrames.sortedBy { it.name }
        var failed = 0
        var firstProblem: String? = null
        loadSaved(session)
        val todo = frames.filter { it.path !in metrics }
        val done = frames.size - todo.size
        analysing = done to frames.size
        val number = frames.withIndex().associate { (i, f) -> f.path to i + 1 }
        val lines = java.util.concurrent.ConcurrentLinkedQueue<String>()
        if (toLog) {
            logLine("Checking ${frames.size} subs in ${session.path}.")
            if (done > 0) logLine("$done sub(s) were checked before; using their saved results.")
        }
        // Files are read by one thread, in name order, and measured on all the cores. Twelve
        // threads reading at once made a hard disk (or a slow SSD) seek back and forth between
        // files: reading fell to about 12 MB/s while measuring took under 30 ms per sub. Each
        // measure needs a few arrays the size of the frame, so the heap caps the count too.
        val cores = Runtime.getRuntime().availableProcessors()
        val byMemory = (Runtime.getRuntime().maxMemory() / (250L shl 20)).toInt()
        val workers = minOf(cores, byMemory, todo.size).coerceAtLeast(1)
        val readQueue = kotlinx.coroutines.channels.Channel<Pair<RemoteEntry, Result<ByteArray>>>(workers * 2)
        // Workers never wait for the window: results collect here and are shown four times a
        // second. Handing each sub to the UI thread one by one kept the cores idle.
        val started = System.currentTimeMillis()
        val found = java.util.concurrent.ConcurrentHashMap<String, FrameMetrics>()
        val doneCount = java.util.concurrent.atomic.AtomicInteger(done)
        val failedCount = java.util.concurrent.atomic.AtomicInteger()
        val readNanos = java.util.concurrent.atomic.AtomicLong()
        val measureNanos = java.util.concurrent.atomic.AtomicLong()
        val readBytes = java.util.concurrent.atomic.AtomicLong()
        val problem = java.util.concurrent.atomic.AtomicReference<String?>(null)
        fun flush() {
            for (k in found.keys.toList()) found.remove(k)?.let { metrics[k] = it }
            analysing = doneCount.get() to frames.size
            while (true) logLine(lines.poll() ?: break)
        }
        kotlinx.coroutines.coroutineScope {
            val ticker = launch(Dispatchers.Main) { while (true) { delay(250); flush() } }
            kotlinx.coroutines.coroutineScope {
                launch(Dispatchers.IO) {
                    try {
                        for (f in todo) {
                            val r = try {
                                val file = local(f)
                                val t0 = System.nanoTime()
                                val bytes = file.readBytes()
                                readNanos.addAndGet(System.nanoTime() - t0); readBytes.addAndGet(bytes.size.toLong())
                                Result.success(bytes)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                Result.failure(e)
                            }
                            readQueue.send(f to r)
                        }
                    } finally {
                        readQueue.close()
                    }
                }
                repeat(workers) {
                    launch(Dispatchers.Default) {
                        for ((f, read) in readQueue) {
                            try {
                                val bytes = read.getOrThrow()
                                val t1 = System.nanoTime()
                                val m = FrameAnalyzer().analyze(Fits.readLuminance(bytes.inputStream()))
                                measureNanos.addAndGet(System.nanoTime() - t1)
                                found[f.path] = m
                                if (toLog) lines += "Sub ${number[f.path]} of ${frames.size} ${f.name}: ${m.stars} stars, FWHM %.2f, roundness %.2f, sky %.0f, noise %.1f".format(m.fwhm, m.roundness, m.background, m.noise)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                failedCount.incrementAndGet()
                                problem.compareAndSet(null, "${f.name}: " + if (e is OutOfMemoryError) "ran out of memory" else e.message ?: e.toString())
                                if (toLog) lines += "Sub ${number[f.path]} of ${frames.size} ${f.name}: could not be read (${e.message ?: e.javaClass.simpleName})"
                            }
                            doneCount.incrementAndGet()
                        }
                    }
                }
            }
            ticker.cancel()
        }
        withContext(Dispatchers.Main) { flush() }
        failed = failedCount.get()
        firstProblem = problem.get()
        checkTimings[session.path] = CheckTiming((System.currentTimeMillis() - started) / 1000.0, todo.size, frames.size - todo.size, workers,
            readMsPerSub = if (todo.isNotEmpty()) readNanos.get() / 1e6 / todo.size else 0.0,
            measureMsPerSub = if (todo.isNotEmpty()) measureNanos.get() / 1e6 / todo.size else 0.0,
            readMb = readBytes.get() / 1e6)
        val r = reflag(session)
        if (toLog) {
            r?.let { logLine("Typical sub: FWHM %.2f, %.0f stars, roundness %.2f. Strictness: ${strictness.label}.".format(it.medianFwhm, it.medianStars, it.medianRoundness)) }
            var out = 0
            for (f in frames) {
                if (f.path !in badFrames) continue
                out++
                val why = flagReasons[f.path]?.takeIf { it.isNotEmpty() }?.joinToString("; ")
                    ?: if (f.path in autoFlagged) "flagged" else "left out by hand"
                logLine("Sub ${number[f.path]} ${f.name}: left out, $why")
            }
            logLine("Kept ${frames.size - out} of ${frames.size} subs; $out left out." + if (failedCount.get() > 0) " ${failedCount.get()} could not be read." else "")
            if (todo.isNotEmpty()) logLine("Reading the files took %.0f ms per sub (one at a time), measuring them %.0f ms per sub (per thread).".format(readNanos.get() / 1e6 / todo.size, measureNanos.get() / 1e6 / todo.size))
        }
        withContext(Dispatchers.IO) { saveAnalysis(frames.map { it.path }) }
        val check = SetCheck(sequence(session).size, frames.size, frames.count { it.path in badFrames }, failed, firstProblem, r)
        setChecks[session.path] = check
        return check
    }

    fun stopAnalysing() { analyseJob?.cancel() }

    private fun sequence(session: Session) = session.lightFrames.sortedBy { it.name }.mapNotNull { f -> metrics[f.path]?.let { f.path to it } }

    fun saveCsv(session: Session, file: File) {
        val seq = sequence(session)
        if (seq.isEmpty()) { error = "Analyse the frames first."; return }
        file.writeText(SequenceFlagger.csv(seq, SequenceFlagger.flag(seq, strictness.thresholds)))
        notice = "Saved ${file.name}."
    }

    /**
     * Removes the marked frames. From a folder on this computer they go to the Recycle Bin (or a
     * "rejected" subfolder where there is none), so they can be restored. On a telescope they are
     * deleted for good.
     */
    fun deleteBad(session: Session) = task {
        val targets = session.lightFrames.map { it.path }.filter { it in badFrames }
        var n = 0
        var trashed = 0
        var problem: String? = null
        val local = client as? FileScopeClient
        if (local != null) {
            io {
                val desktop = runCatching { java.awt.Desktop.getDesktop().takeIf { it.isSupported(java.awt.Desktop.Action.MOVE_TO_TRASH) } }.getOrNull()
                for (p in targets) {
                    val f = local.fileOf(p)
                    if (!f.exists()) { n++; continue }
                    if (desktop != null && runCatching { desktop.moveToTrash(f) }.getOrDefault(false)) { n++; trashed++; continue }
                    val rejected = File(f.parentFile, "rejected").apply { mkdirs() }
                    if (f.renameTo(File(rejected, f.name))) n++ else { problem = "Could not move ${f.name}."; break }
                }
            }
        } else scoped { c ->
            for (p in targets) {
                try { c.delete(p); n++ } catch (e: app.fitsmate.core.DeleteRefusedException) { problem = "${c.brand} doesn't allow deleting over the network."; break } catch (e: IOException) { problem = e.message; break }
            }
        }
        setBad(badFrames - targets.take(n).toSet())
        rescan()
        val updated = sessions.firstOrNull { it.path == session.path }
        screen = updated?.let { Screen.Detail(it) } ?: Screen.Sessions
        val done = when {
            local == null -> "Deleted $n bad frames."
            trashed == n -> "Moved $n bad frames to the Recycle Bin."
            else -> "Moved $trashed bad frames to the Recycle Bin and ${n - trashed} to a \"rejected\" subfolder."
        }
        notice = when {
            problem == null -> done
            n == 0 -> "$problem The marked frames stay marked and are skipped when copying or stacking."
            else -> "$done ${targets.size - n} not removed: $problem"
        }
    }

    // ---- Stacking ----

    fun stackFrames(s: Session) = s.lightFrames.filter { it.path !in badFrames }.sortedBy { it.name }

    /** One key per object, whatever it is called: "C 4" and "NGC 7023" are the same target. */
    private fun targetKey(s: Session) = (app.fitsmate.core.sky.DeepSky.find(s.title)?.id ?: s.title).uppercase().replace(Regex("[^A-Z0-9]"), "")

    fun otherNights(s: Session): List<Session> = lightSets(s).filter {
        targetKey(it) == targetKey(s) && (it.info.lens == null || s.info.lens == null || it.info.lens == s.info.lens)
    }

    /** Every other set of light frames from this source, whatever it is called, newest first. */
    fun lightSets(s: Session): List<Session> = sessions.filter {
        it.kind == SessionKind.ASTRO && it.path != s.path && it.lightFrames.isNotEmpty()
    }.sortedByDescending { it.info.takenAt }

    fun stackSessions(s: Session) = listOf(s) + lightSets(s).filter { it.path in stackExtra }

    fun stackFrameCount(s: Session) = stackSessions(s).sumOf { stackFrames(it).size } + stackFolders.sumOf { it.frames.size }

    fun openStack(s: Session, with: Collection<Session> = emptyList()) {
        if (!stack.running) { stack = StackJob(); stackExtra = with.map { it.path }.toSet() - s.path; stackFolders = emptyList() }
        (listOf(s) + lightSets(s)).forEach(::restore)
        screen = Screen.Stack(s)
    }

    /** Adds the light frames from another folder: another telescope's copied session, or another night. */
    fun addStackFolder(session: Session, dir: File) = task {
        val f = io {
            val c = FileScopeClient(dir)
            val all = SessionScanner(c).scan("/")
            val lights = all.filter { it.kind == SessionKind.ASTRO && it.lightFrames.isNotEmpty() }
            val chosen = lights.filter { targetKey(it) == targetKey(session) }.ifEmpty { lights }
            if (chosen.isEmpty()) throw IOException("No light frames (FITS) found in ${dir.path}.")
            val darkLib = (DarkMatcher.darkFiles(all) + all.flatMap { it.files }.filter { it.path.contains("/darks/") }
                .mapNotNull { e -> DwarfNames.parseCalibration(e.name)?.takeIf { it.type == "dark" }?.let { e to it } }).distinctBy { it.first.path }
            var darks = 0
            val allFiles = all.flatMap { it.files }
            val flats = HashMap<String, FlatMatcher.Match>()
            val frames = chosen.flatMap { s ->
                val d = DarkMatcher.target(s, null)?.let { DarkMatcher.match(it, darkLib) }?.dark
                if (d != null) darks++
                FlatMatcher.match(s, allFiles)?.let { m -> s.lightFrames.forEach { flats[it.path] = m } }
                s.lightFrames.sortedBy { it.name }.map { it to d }
            }
            StackFolder(dir.path, dir.name, c, frames, chosen.size, darks, flats)
        }
        stackFolders = stackFolders.filter { it.id != f.id } + f
    }

    fun removeStackFolder(id: String) { stackFolders = stackFolders.filter { it.id != id } }

    private fun input(e: RemoteEntry, dark: Stacker.Input?, flats: List<Stacker.Input> = emptyList(), bias: Stacker.Input? = null): Stacker.Input = Stacker.Input(e.name, dark,
        local = client is FileScopeClient || cacheFile(e).let { it.isFile && it.length() == e.size }, flats = flats, bias = bias) { block ->
        val f = (client as? FileScopeClient)?.fileOf(e.path) ?: cacheFile(e).takeIf { it.isFile && it.length() == e.size }
        if (f != null) f.inputStream().buffered(1 shl 16).use(block)
        else runBlocking { lock.withLock { client!!.also { it.ensureAlive() }.read(e.path) { block(it) } } }
    }

    /**
     * Where the performance log lives: beside the archive (D:\Astronomy\FitsMate logs when the
     * archive is D:\Astronomy\Star Archive), or in FitsMate's own folder when there is no archive.
     */
    val perfLogDir: File get() = libraryRoot?.absoluteFile?.parentFile?.let { File(it, "FitsMate logs") } ?: home
    val perfLogFile: File get() = File(perfLogDir, app.fitsmate.core.PerfLog.FILE_NAME)

    /** The folder all [paths] share, e.g. the night's lights folder, or the first path's folder. */
    private fun sharedFolder(paths: List<String>): String {
        if (paths.isEmpty()) return ""
        var prefix = paths.first().substringBeforeLast('/').substringBeforeLast('\\')
        for (p in paths) while (prefix.isNotEmpty() && !p.startsWith(prefix)) prefix = prefix.dropLast(1)
        return prefix.trimEnd('/', '\\').ifEmpty { paths.first() }
    }

    /**
     * CPU time FitsMate has used, in nanoseconds, or -1 when this Java can't tell. It needs the
     * jdk.management module, which older installs don't bundle, so a missing class is not an error.
     */
    private fun processCpuNanos(): Long = try {
        (java.lang.management.ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean)?.processCpuTime ?: -1L
    } catch (e: Throwable) {
        -1L
    }

    /**
     * After a stack, hands the memory its subs used back to Windows: a full collection lets the
     * heap shrink at once, instead of FitsMate looking like it holds gigabytes while idle.
     */
    private fun releaseMemory() {
        scope.launch(Dispatchers.IO) { delay(500); System.gc() }
    }

    /** The live view as a JPG, for the phone's Star Archive page; [liveVersion] changes with each new one. */
    @Volatile var liveJpeg: ByteArray? = null
        private set
    @Volatile var liveVersion: Long = 0
        private set
    @Volatile var liveCaptionNow: String? = null
        private set

    /** Called from the stacking threads about once a second. */
    private fun showLive(lp: Stacker.LivePreview) {
        val bitmap = argbToImage(lp.argb, lp.width, lp.height)
        runCatching {
            val img = java.awt.image.BufferedImage(lp.width, lp.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
            img.setRGB(0, 0, lp.width, lp.height, lp.argb, 0, lp.width)
            val out = java.io.ByteArrayOutputStream()
            javax.imageio.ImageIO.write(img, "jpg", out)
            liveJpeg = out.toByteArray(); liveCaptionNow = lp.caption; liveVersion = System.currentTimeMillis()
        }
        scope.launch { if (stack.running) stack = stack.copy(live = bitmap, liveCaption = lp.caption) }
    }

    /** What the last stack did, line by line, for the stacking window and the saved log. */
    val stackLog = androidx.compose.runtime.mutableStateListOf<String>()
    /** Whether the stacking window is open. It opens on Start stacking. */
    var showStackLog by mutableStateOf(false)
    val lastStackLogFile get() = File(home, "last-stack-log.txt")

    private fun logLine(text: String) {
        val t = stack.startedAt.takeIf { it > 0 }?.let { (System.currentTimeMillis() - it) / 1000 } ?: 0
        stackLog += "[%d:%02d] %s".format(t / 60, t % 60, text)
    }

    fun stackLogText() = stackLog.joinToString(System.lineSeparator())

    /** Stacks [session]; with [comet], also stacks on the comet and puts it back on the stars. */
    fun startStack(session: Session, comet: Boolean = false) {
        val list = stackSessions(session)
        cancelFlag = false
        scope.launch { runStack(session.title, list, stackFolders, showWindow = true, comet = comet) }
    }

    // ---- Planetary (lucky imaging) ----

    var planetary by mutableStateOf(PlanetaryJob())
    var planetaryKeep by mutableStateOf(prefs.getProperty("planetaryKeep", "25").toIntOrNull() ?: 25)
    var planetarySharpen by mutableStateOf(runCatching { app.fitsmate.core.planetary.Planetary.Sharpen.valueOf(prefs.getProperty("planetarySharpen", "MILD")) }.getOrDefault(app.fitsmate.core.planetary.Planetary.Sharpen.MILD))
    fun choosePlanetary(keep: Int = planetaryKeep, sharpen: app.fitsmate.core.planetary.Planetary.Sharpen = planetarySharpen) {
        planetaryKeep = keep; planetarySharpen = sharpen
        prefs.setProperty("planetaryKeep", keep.toString()); prefs.setProperty("planetarySharpen", sharpen.name); savePrefs()
    }

    /** The planetary videos in [s]: SER and AVI files. */
    fun planetaryVideos(s: Session): List<RemoteEntry> = s.files.filter { app.fitsmate.core.planetary.Video.isVideo(it.name) }.sortedBy { it.name }

    fun openPlanetary(s: Session, video: RemoteEntry) {
        if (!planetary.running) planetary = PlanetaryJob()
        screen = Screen.Planetary(s, video)
    }

    fun startPlanetary(video: RemoteEntry) {
        cancelFlag = false
        val options = app.fitsmate.core.planetary.Planetary.Options(keepPercent = planetaryKeep, sharpen = planetarySharpen)
        planetary = PlanetaryJob(running = true)
        scope.launch {
            try {
                planetary = planetary.copy(progress = Stacker.Progress("Reading ${video.name}", 0, 1))
                val file = local(video)
                val result = withContext(Dispatchers.Default) {
                    app.fitsmate.core.planetary.Video.open(file).use { v ->
                        val r = app.fitsmate.core.planetary.Planetary.stack(v, options,
                            onProgress = { p -> scope.launch { planetary = planetary.copy(progress = p) } },
                            isCancelled = { cancelFlag },
                            log = { line -> scope.launch { planetary = planetary.copy(log = planetary.log + line) } })
                        app.fitsmate.core.planetary.Planetary.asStackResult(r, video.name, options)
                    }
                }
                val argb = withContext(Dispatchers.Default) { result.preview() }
                planetary = planetary.copy(running = false, result = result, previewArgb = argb, preview = argbToImage(argb, result.width, result.height))
            } catch (e: InterruptedException) {
                planetary = planetary.copy(running = false, error = "Stacking cancelled.")
            } catch (e: OutOfMemoryError) {
                planetary = planetary.copy(running = false, error = "Ran out of memory.")
            } catch (e: Throwable) {
                planetary = planetary.copy(running = false, error = e.message ?: e.toString())
            }
        }
    }

    fun cancelPlanetary() { cancelFlag = true }

    /** Saves the sharpened stack as [fitsFile], the plain average beside it (`_linear.fits`) and a PNG. */
    fun savePlanetary(fitsFile: File) = task {
        val r = planetary.result ?: return@task
        val argb = planetary.previewArgb ?: return@task
        val fits = if (fitsFile.name.contains('.')) fitsFile else File(fitsFile.path + ".fits")
        val base = fits.name.substringBeforeLast('.')
        val linear = File(fits.parentFile, "${base}_linear.fits")
        val png = File(fits.parentFile, "$base.png")
        io {
            fits.outputStream().buffered().use { r.writeFits(it) }
            r.planetary?.let { k -> linear.outputStream().buffered().use { r.copy(channels = k.linear).writeFits(it) } }
            val img = java.awt.image.BufferedImage(r.width, r.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
            img.setRGB(0, 0, r.width, r.height, argb, 0, r.width)
            javax.imageio.ImageIO.write(img, "png", png)
        }
        prefs.setProperty("stackDest", fits.parentFile.path); savePrefs()
        planetary = planetary.copy(savedTo = fits.parentFile.path)
        notice = "Saved the planetary stack:\n${fits.path}\n${linear.path} (not sharpened)\n${png.path}"
    }

    /** Which image of a comet stack the preview shows. */
    enum class CometView(val label: String) { COMBINED("Comet + stars"), COMET("Comet only"), STARS("Stars only") }

    fun showCometView(v: CometView) {
        val r = stack.result ?: return
        val k = r.comet?.takeIf { it.found } ?: return
        scope.launch {
            val argb = withContext(Dispatchers.Default) {
                when (v) { CometView.COMBINED -> r; CometView.COMET -> r.variant(k.cometOnly!!); CometView.STARS -> r.variant(k.starsOnly!!) }.preview()
            }
            stack = stack.copy(cometView = v, preview = argbToImage(argb, r.width, r.height))
        }
    }

    // ---- Combining images that are already stacks ----

    /** FITS files directly in [dir], biggest first: the stacks to combine. */
    fun stackedFitsIn(dir: File): List<File> = dir.listFiles().orEmpty()
        .filter { it.isFile && it.extension.lowercase() in setOf("fit", "fits", "fts") && it.length() > 2880 }
        .sortedBy { it.name.lowercase() }

    /** Opens the Combine screen on [dir]'s FITS files, all ticked. */
    fun openCombine(dir: File) {
        val files = stackedFitsIn(dir)
        if (files.size < 2) { error = "Found ${files.size} FITS file(s) in ${dir.path}. Put at least two stacked images in one folder."; return }
        prefs.setProperty("combineFolder", dir.path); savePrefs()
        if (!stack.running) stack = StackJob()
        screen = Screen.Combine(dir, files, files.map { it.path }.toSet())
    }

    val lastCombineFolder: File? get() = prefs.getProperty("combineFolder")?.let(::File)?.takeIf { it.isDirectory }

    /** Aligns the chosen stacks and averages them, weighted by noise; no rejection. */
    fun startCombine(files: List<File>) {
        cancelFlag = false
        scope.launch { runStack(files.first().parentFile?.name ?: "Combined", emptyList(), emptyList(), showWindow = true, files = files) }
    }

    fun combineFileName(dir: File) = "FitsMate_${dir.name.replace(Regex("[^A-Za-z0-9 _-]"), "_").trim()}_combined_${stack.result?.stacked ?: 0}${app.fitsmate.core.stack.Stacker.VERSION_TAG}.fits"

    /** Stacks [list] (plus [folders]) into [stack]; true if it produced an image. */
    private suspend fun runStack(title: String, list: List<Session>, folders: List<StackFolder>, showWindow: Boolean, files: List<File> = emptyList(), comet: Boolean = false, keepLog: Boolean = false): Boolean {
        run {
            val now = System.currentTimeMillis()
            stack = StackJob(running = true, nights = list.size + folders.sumOf { it.sessions }, startedAt = now, stageStartedAt = now)
            liveJpeg = null; liveCaptionNow = null
            if (keepLog) stackLog += "---- Stacking (times from here count from the start of the stack) ----" else stackLog.clear()
            if (showWindow) showStackLog = true
            logLine("FitsMate build ${BuildInfo.BUILD}, ${System.getProperty("os.name")}. ${if (files.isEmpty()) "Target" else "Combining stacked images:"} $title." + if (comet) " Comet mode." else "")
            for (f in files) logLine("Image ${f.path} (%.1f MB)".format(f.length() / 1e6))
            for (s in list) logLine("Set ${s.path}: ${stackFrames(s).size} of ${s.lightFrames.size} subs used (${s.lightFrames.size - stackFrames(s).size} left out).")
            // Checking the subs (which chose the ones above) happens before this log's clock starts.
            val checks = list.mapNotNull { checkTimings.remove(it.path) }
            if (checks.isNotEmpty()) stack = stack.copy(checkSeconds = checks.sumOf { it.seconds })
            for (c in checks) logLine("Checking subs took %.1f s: %d measured on %d threads, %d from earlier analysis".format(c.seconds, c.analysed, c.workers, c.fromEarlier) + c.split + ".")
            for (f in folders) logLine("Folder ${f.id}: ${f.frames.size} subs from ${f.sessions} session(s).")
            // For the performance log: when each stage started, the most memory in use, and CPU time.
            val marks = ArrayList<Pair<String, Long>>()
            val heapPeak = java.util.concurrent.atomic.AtomicLong()
            fun sampleHeap() { val rt = Runtime.getRuntime(); heapPeak.accumulateAndGet(rt.totalMemory() - rt.freeMemory()) { a, b -> maxOf(a, b) } }
            val cpuStart = processCpuNanos()
            var subsIn = 0
            var inputBytes = 0L
            val sourcePaths = ArrayList<String>()
            try {
                val inputs = ArrayList<Stacker.Input>()
                val sources = ArrayList<app.fitsmate.core.StackSources.Source>()
                fun where(e: RemoteEntry, c: ScopeClient? = client) = (c as? FileScopeClient)?.fileOf(e.path)?.absolutePath ?: (sourceName + e.path)
                for (f in files) { inputs += Stacker.Input(f.name, local = true) { b -> f.inputStream().buffered(1 shl 16).use(b) }; sources += app.fitsmate.core.StackSources.Source(f.absolutePath, f.length(), app.fitsmate.core.StackSources.STACK, true) }
                val darkNames = ArrayList<String>()
                val flatNames = ArrayList<String>()
                // One input per calibration file, shared by every sub that uses it, so its master is built once.
                val calInputs = HashMap<String, Stacker.Input>()
                fun calInput(e: RemoteEntry, role: String, c: ScopeClient?, read: (RemoteEntry) -> Stacker.Input): Stacker.Input = calInputs.getOrPut(e.path) {
                    sources += app.fitsmate.core.StackSources.Source(where(e, c), e.size, role, true)
                    read(e)
                }
                for (s in list) {
                    val d = runCatching { matchDark(s) }.getOrNull()
                    d?.let { darkNames += it.dark.name }
                    val di = d?.dark?.let { calInput(it, app.fitsmate.core.StackSources.DARK, client) { e -> input(e, null) } }
                    val fm = runCatching { matchFlats(s) }.getOrNull()
                    fm?.let { flatNames += it.describe() }
                    val fi = fm?.flats.orEmpty().map { calInput(it, app.fitsmate.core.StackSources.FLAT, client) { e -> input(e, null) } }
                    val bi = fm?.bias?.let { calInput(it, app.fitsmate.core.StackSources.BIAS, client) { e -> input(e, null) } }
                    val frames = stackFrames(s)
                    inputs += frames.map { input(it, di, fi, bi) }
                    sources += frames.map { app.fitsmate.core.StackSources.Source(where(it), it.size, app.fitsmate.core.StackSources.SUB, true) }
                }
                for (f in folders) {
                    val local = f.client is FileScopeClient
                    fun read(e: RemoteEntry) = Stacker.Input(e.name, local = local) { b -> f.client.read(e.path) { b(it) } }
                    for ((e, d) in f.frames) {
                        val di = d?.let { dk -> darkNames += dk.name; calInput(dk, app.fitsmate.core.StackSources.DARK, f.client, ::read) }
                        val fm = f.flats[e.path]
                        fm?.let { flatNames += it.describe() }
                        val fi = fm?.flats.orEmpty().map { calInput(it, app.fitsmate.core.StackSources.FLAT, f.client, ::read) }
                        val bi = fm?.bias?.let { calInput(it, app.fitsmate.core.StackSources.BIAS, f.client, ::read) }
                        inputs += Stacker.Input(e.name, di, local = local, flats = fi, bias = bi) { b -> f.client.read(e.path) { b(it) } }
                        sources += app.fitsmate.core.StackSources.Source(where(e, f.client), e.size, app.fitsmate.core.StackSources.SUB, true)
                    }
                }
                stack = stack.copy(sources = sources.distinctBy { it.path })
                stack = stack.copy(darks = darkNames.distinct().joinToString(", ").ifEmpty { null }, flats = flatNames.distinct().joinToString(", ").ifEmpty { null })
                if (files.isEmpty()) logLine("Darks: " + (stack.darks ?: "none matched"))
                if (files.isEmpty()) logLine("Flats: " + (stack.flats ?: "none beside the lights"))
                subsIn = inputs.size
                sources.filter { it.role == app.fitsmate.core.StackSources.SUB || it.role == app.fitsmate.core.StackSources.STACK }.let { s -> inputBytes = s.sumOf { it.bytes }; sourcePaths += s.map { it.path } }
                val result = withContext(Dispatchers.Default) {
                    Stacker(File(home, "stackwork")).stack(inputs, Stacker.Options(stackMethod, average = files.isNotEmpty(), comet = comet && files.isEmpty(), resolution = stackResolution, removeGradient = removeGradient && !sasProDoesBackground, colourCalibrate = colourCalibrate && !sasProDoesBackground,
                        gaia = if (gaiaDownload) app.fitsmate.core.sky.GaiaDownload(File(home, "gaia")) else null),
                        onProgress = { p ->
                            synchronized(marks) { if (marks.lastOrNull()?.first != p.stage) marks += p.stage to System.currentTimeMillis() }
                            sampleHeap()
                            scope.launch {
                            if (p.stage != stack.progress?.stage) { stack = stack.copy(stageStartedAt = System.currentTimeMillis()); logLine("== ${p.stage}") }
                            stack = stack.copy(progress = p)
                        } },
                        isCancelled = { cancelFlag },
                        log = { line -> scope.launch { logLine(line) } },
                        onPreview = { lp -> sampleHeap(); showLive(lp) })
                }
                val argb = withContext(Dispatchers.Default) { result.preview() }
                val auto = withContext(Dispatchers.Default) { result.autoCrop() }
                logLine("Auto crop: " + (auto?.let { "${it.w}×${it.h} at ${it.x},${it.y}" } ?: "none"))
                stack = stack.copy(sources = app.fitsmate.core.StackSources.markSkipped(stack.sources, result.skipped))
                val finalImage = argbToImage(argb, result.width, result.height)
                val doneAt = System.currentTimeMillis()
                stack = stack.copy(running = false, result = result, previewArgb = argb, preview = finalImage, crop = auto, autoCrop = auto, finishedAt = doneAt,
                    live = finalImage, liveCaption = "Finished: ${result.stacked} subs stacked in " + duration((doneAt - stack.startedAt) / 1000.0))
                logLine("Stacked ${result.stacked} subs " + (stack.took ?: "") + ".")
                logLine("Finished.")
            } catch (e: InterruptedException) {
                stack = stack.copy(running = false, error = "Stacking cancelled.")
                logLine("Cancelled.")
            } catch (e: OutOfMemoryError) {
                stack = stack.copy(running = false, error = "Ran out of memory. Try fewer panels or nights at a time.")
                logLine("Ran out of memory.")
            } catch (e: Throwable) {
                stack = stack.copy(running = false, error = e.message ?: e.toString())
                logLine("Failed: " + (e.stackTraceToString().lines().take(8).joinToString(" | ")))
            }
            stack = stack.copy(finishedAt = System.currentTimeMillis())
            val text = stackLogText()
            withContext(Dispatchers.IO) { runCatching { lastStackLogFile.writeText(text) } }
            releaseMemory()
            val st = stack
            // The performance log must never break a stack: anything wrong here only skips its line.
            val entry = runCatching {
                val end = st.finishedAt
                val stages = LinkedHashMap<String, Double>()
                val m = synchronized(marks) { marks.toList() }
                m.forEachIndexed { i, (name, at) -> stages[name] = (stages[name] ?: 0.0) + ((m.getOrNull(i + 1)?.second ?: end) - at) / 1000.0 }
                val wall = (end - st.startedAt).coerceAtLeast(1)
                val cores = Runtime.getRuntime().availableProcessors()
                val cpuEnd = processCpuNanos()
                val cpu = if (cpuStart >= 0 && cpuEnd >= 0) (cpuEnd - cpuStart) / 1e6 / wall / cores * 100 else Double.NaN
                val r = st.result
                app.fitsmate.core.PerfLog.Entry(
                    time = java.time.LocalDateTime.now().withNano(0).toString().replace('T', ' '),
                    build = BuildInfo.BUILD, os = System.getProperty("os.name") ?: "",
                    kind = if (files.isNotEmpty()) "combine" else if (comet) "comet" else "stack",
                    target = title, subsIn = subsIn, stacked = r?.stacked ?: 0,
                    outcome = st.error ?: "ok", cores = cores, threads = r?.threads ?: Stacker.workerThreads(),
                    heapMaxGb = Runtime.getRuntime().maxMemory() / 1e9, heapPeakGb = heapPeak.get() / 1e9, subsToDisk = r?.subsToDisk ?: 0,
                    inputMb = inputBytes / 1e6, source = sharedFolder(sourcePaths), totalSeconds = wall / 1000.0, stageSeconds = stages,
                    cpuPercent = cpu, width = r?.width ?: 0, height = r?.height ?: 0,
                    checkSeconds = checks.takeIf { it.isNotEmpty() }?.sumOf { it.seconds }, checkedSubs = checks.sumOf { it.analysed },
                )
            }.getOrNull()
            val perfDir = perfLogDir
            if (entry != null) withContext(Dispatchers.IO) { runCatching { app.fitsmate.core.PerfLog.append(perfDir, entry) } }.onSuccess { logLine("Performance log: ${it.path}") }
            return stack.result != null && stack.error == null
        }
    }

    fun setCrop(c: app.fitsmate.core.stack.CropRect?) { stack.result?.let { r -> stack = stack.copy(crop = c?.clampTo(r.width, r.height), savedTo = null, savedFiles = emptyList()) } }

    /** The name the save dialog suggests. */
    fun stackFileName(session: Session, title: String = session.title): String {
        val r = stack.result
        val safe = title.replace(Regex("[^A-Za-z0-9 _-]"), "_").trim()
        return "FitsMate_${safe}${if (r?.isMosaic == true) "_mosaic" else ""}${if (r?.comet?.found == true) "_comet" else ""}_${r?.stacked ?: 0}x_${r?.method?.name?.lowercase() ?: ""}${app.fitsmate.core.stack.Stacker.VERSION_TAG}.fits"
    }

    /** Saves the (cropped) stack as [fitsFile] and a JPG with the same name next to it. */
    fun saveStack(fitsFile: File) = task { writeStack(fitsFile) }

    /** Writes the (cropped) stack as FITS, a JPG and the log, side by side. Returns the FITS file. */
    private suspend fun writeStack(fitsFile: File): File? {
        val st = stack
        val full = st.result ?: return null
        val argb = st.previewArgb ?: return null
        val c = (st.crop ?: app.fitsmate.core.stack.CropRect(0, 0, full.width, full.height)).clampTo(full.width, full.height)
        val fits = if (fitsFile.name.contains('.')) fitsFile else File(fitsFile.path + ".fits")
        val jpg = File(fits.parentFile, fits.name.substringBeforeLast('.') + ".jpg")
        val extra = ArrayList<String>()
        val written = io {
            val r = full.crop(c)
            fits.outputStream().buffered().use { r.writeFits(it) }
            val img = java.awt.image.BufferedImage(c.w, c.h, java.awt.image.BufferedImage.TYPE_INT_RGB)
            for (y in 0 until c.h) img.setRGB(0, y, c.w, 1, argb, (c.y + y) * full.width + c.x, full.width)
            javax.imageio.ImageIO.write(img, "jpg", jpg)
            // A comet stack also keeps the comet on its own (stars removed) and the stars on their
            // own (comet removed), for processing each separately.
            r.comet?.takeIf { it.found }?.let { k ->
                for ((suffix, planes) in listOf("_cometonly" to k.cometOnly!!, "_starsonly" to k.starsOnly!!)) {
                    val v = r.variant(planes)
                    val base = fits.name.substringBeforeLast('.') + suffix
                    File(fits.parentFile, "$base.fits").outputStream().buffered().use { v.writeFits(it) }
                    val px = v.preview()
                    val im = java.awt.image.BufferedImage(c.w, c.h, java.awt.image.BufferedImage.TYPE_INT_RGB)
                    im.setRGB(0, 0, c.w, c.h, px, 0, c.w)
                    javax.imageio.ImageIO.write(im, "jpg", File(fits.parentFile, "$base.jpg"))
                    extra += "$base.fits"; extra += "$base.jpg"
                }
            }
            r
        }
        logLine("Saved ${c.w}×${c.h}: ${fits.path}")
        runCatching { sasProSolveStack(fits, written) }.onFailure { logLine("SASpro plate solving failed: ${it.message ?: it}") }
        val log = File(fits.parentFile, fits.name.substringBeforeLast('.') + "_log.txt")
        val logText = stackLogText()
        val logSaved = io { runCatching { log.writeText(logText) }.isSuccess }
        val sourcesFile = app.fitsmate.core.StackSources.fileFor(fits)
        val sourcesSaved = st.sources.isNotEmpty() && io { runCatching { sourcesFile.writeText(app.fitsmate.core.StackSources.format(st.sources)) }.isSuccess }
        prefs.setProperty("stackDest", fits.parentFile.path); savePrefs()
        stack = stack.copy(savedTo = fits.parentFile.path, savedFiles = listOf(fits.name, jpg.name) + extra + (if (logSaved) listOf(log.name) else emptyList()) + (if (sourcesSaved) listOf(sourcesFile.name) else emptyList()))
        notice = "Saved ${c.w}×${c.h} stack:\n${fits.path}\n${jpg.path}" + if (logSaved) "\n${log.path}" else ""
        return fits
    }

    // ---- Batch: every target in the open folder, start to finish with no questions ----

    /** One target in a batch: its sets, and how it went. */
    data class BatchItem(val target: String, val sets: List<Session>, val stacks: List<File> = emptyList(), val status: String = "Waiting", val done: Boolean = false, val ok: Boolean = false, val output: String? = null)

    var batch by mutableStateOf<List<BatchItem>>(emptyList())
    var batchRunning by mutableStateOf(false)

    /** A step of an object's card to scroll to ("subs|M 31", "stacks|M 31", "finals|M 31"), set by the tile's links. */
    var libraryJump by mutableStateOf<String?>(null)
    fun jumpTo(t: app.fitsmate.core.LibraryTree.Target, step: String) {
        libraryOpen = libraryOpen + t.name
        libraryJump = step + "|" + t.name
    }

    /** When the running stack began, for the clock on its progress bar. */
    var batchSince by mutableStateOf(0L)

    /** The object being stacked now, for its progress bar in the Library (on the PC and the phone). */
    val stackingObject: String? get() = if (batchRunning) batch.firstOrNull { !it.done }?.target else null

    /** How far the current stage of the stack is (0..1), or null when it can't say (a stage with no count). */
    val stackStageFraction: Float? get() = stack.progress?.takeIf { stack.running && it.total > 1 }?.let { (it.done.toFloat() / it.total).coerceIn(0f, 1f) }

    /** What the stack is doing now, in words: checking subs, or the stacking stage. */
    val stackDoing: String? get() {
        if (!batchRunning) return null
        val a = analysing
        val p = stack.progress.takeIf { stack.running }
        return when {
            a != null -> "Checking subs" + (analysingSet?.let { ", set ${it.first} of ${it.second}" } ?: "") + ": ${a.first} of ${a.second}"
            p != null -> p.toString()
            else -> "Starting…"
        }
    }

    /** The fraction of the stacking stage or sub check that is done, for one bar that keeps moving. */
    val stackFraction: Float? get() {
        if (!batchRunning) return null
        analysing?.let { (d, t) -> return if (t > 0) (d.toFloat() / t).coerceIn(0f, 1f) else null }
        return stackStageFraction
    }

    /** The file names of every sub in [t]'s stacks, so its nights can say whether they are stacked yet. */
    fun stackedSubNames(t: app.fitsmate.core.LibraryTree.Target): Set<String> = stacksOf(t).flatMap { f ->
        val list = app.fitsmate.core.StackSources.fileFor(f)
        val key = f.path + "|" + list.lastModified()
        usedNamesCache.getOrPut(key) {
            app.fitsmate.core.StackSources.read(f)?.let { src -> app.fitsmate.core.StackSources.usedSubNames(src) { p -> app.fitsmate.core.StackSources.read(File(p)) } }.orEmpty()
        }
    }.toSet()
    private val usedNamesCache = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    /** True when any light sub of night [n] went into one of the stacks whose subs are [used]. */
    fun nightStacked(n: app.fitsmate.core.LibraryTree.Night, used: Set<String>): Boolean =
        used.isNotEmpty() && n.sets.any { s -> s.lightFrames.any { it.name.lowercase() in used } }
    private var batchJob: Job? = null

    /**
     * The stacks the batch would make: light sets of the open folder grouped by target, then split
     * by filter and sub length so each stack is made of like subs. A sub found in more than one
     * folder is used once.
     */
    fun batchTargets(): List<Pair<String, List<Session>>> {
        val groups = app.fitsmate.core.BatchPlan.plan(sessions) { targetKey(it) }.groups
        val splitTargets = groups.groupBy { it.target.lowercase() }.filterValues { it.size > 1 }.keys
        return groups.map { g ->
            val name = if (g.target.lowercase() in splitTargets && g.label.isNotEmpty()) "${g.target} (${g.label})" else g.target
            name to g.sets.sortedBy { it.path }
        }
    }

    /** How many subs the batch skips because the same file is in another folder too. */
    fun batchDuplicates(): Int = app.fitsmate.core.BatchPlan.plan(sessions) { targetKey(it) }.duplicateSubs

    /** Where a target's batch stack is saved: its Target folder in the suggested layout, else beside its first set. */
    private fun batchFolder(sets: List<Session>, title: String = sets.first().title): File? {
        if (batchOutput.isNotBlank()) return File(batchOutput, app.fitsmate.core.FolderScheme.clean(title.substringBefore(" (").ifBlank { title })).apply { mkdirs() }
        return objectFolder(sets)?.let(::intoStacked)
    }

    /** In a clean archive, stacks go in the object's Stacked folder (made if missing); elsewhere in the object's folder. */
    private fun intoStacked(objectDir: File): File {
        val root = (client as? FileScopeClient)?.fileOf("/")
        if (!isCleanArchive(root) || runCatching { objectDir.canonicalFile.parentFile?.path != root!!.canonicalPath }.getOrDefault(true)) return objectDir
        val existing = objectDir.listFiles().orEmpty().firstOrNull { it.isDirectory && it.name.trim().lowercase() in app.fitsmate.core.STACKS_FOLDER_NAMES }
        return (existing ?: File(objectDir, app.fitsmate.core.STACKED_FOLDER)).apply { mkdirs() }
    }

    private fun objectFolder(sets: List<Session>): File? {
        val c = client as? FileScopeClient ?: return null
        val first = c.fileOf(sets.first().path)
        val scheme = app.fitsmate.core.FolderScheme.parse(sets.first().path)
        if (scheme != null) {
            var d: File? = first
            while (d != null && !d.name.equals(scheme.target, ignoreCase = true)) d = d.parentFile
            if (d != null) return d
        }
        return if (first.name.equals("lights", ignoreCase = true)) first.parentFile?.parentFile ?: first.parentFile else first.parentFile ?: first
    }

    /**
     * For each target: checks its subs at the current strictness (saved results reused), stacks all
     * its nights and scopes with the chosen method, auto-crops, and saves FITS + JPG + log in the
     * target's folder. Nothing is asked; a failed target is noted and the next one starts.
     */
    fun startBatch(targets: List<Pair<String, List<Session>>>, stacks: Map<String, List<File>> = emptyMap(), comet: Boolean = false, showBatch: Boolean = true, onFinished: () -> Unit = {}) {
        if (batchRunning || targets.isEmpty()) return
        // A comet moves between nights, so a comet stack is made from the subs alone; averaging
        // earlier stacks in would blur it.
        @Suppress("NAME_SHADOWING") val stacks = if (comet) emptyMap() else stacks
        batch = targets.map { BatchItem(it.first, it.second, stacks[it.first].orEmpty()) }
        batchRunning = true
        batchSince = System.currentTimeMillis()
        cancelFlag = false
        if (showBatch) screen = Screen.Batch
        batchJob = scope.launch {
            try {
                for (i in batch.indices) {
                    if (cancelFlag) break
                    fun update(f: (BatchItem) -> BatchItem) { batch = batch.toMutableList().also { it[i] = f(it[i]) } }
                    val item = batch[i]
                    try {
                        var fits: File? = null
                        var subs = 0
                        var seconds = 0.0
                        val itemStarted = System.currentTimeMillis()
                        if (item.sets.isNotEmpty()) {
                            update { it.copy(status = "Checking subs") }
                            // The details window shows the check as it happens; the stack's own lines follow.
                            if (!stack.running) { stack = StackJob(startedAt = System.currentTimeMillis()); stackLog.clear() }
                            logLine("FitsMate build ${BuildInfo.BUILD}. Target ${item.target}: checking subs.")
                            item.sets.forEachIndexed { k, s -> analysingSet = (k + 1) to item.sets.size; measure(s, toLog = true) }
                            analysing = null; analysingSet = null
                            if (cancelFlag) break
                            val used = item.sets.sumOf { stackFrames(it).size }
                            if (used < 2 && item.stacks.size < 2) { update { it.copy(status = "Skipped: fewer than 2 good subs", done = true) }; continue }
                            if (used >= 2) {
                                update { it.copy(status = (if (comet) "Comet stacking" else "Stacking") + " $used subs from ${item.sets.size} set(s)") }
                                val ok = runStack(item.target, item.sets, emptyList(), showWindow = false, comet = comet, keepLog = true)
                                if (!ok) { update { it.copy(status = "Failed: ${stack.error ?: "no image"}", done = true) }; if (cancelFlag) break else continue }
                                val dir = batchFolder(item.sets, item.target) ?: throw IOException("Batch saving needs a folder on this PC.")
                                fits = writeStack(File(dir, freeName(dir, stackFileName(item.sets.first(), item.target))))
                                subs = stack.result?.stacked ?: used
                                seconds = stack.result?.totalExposure ?: 0.0
                            }
                        }
                        // Earlier stacks from the object's Stacked folder: align them with the new stack and average.
                        val images = listOfNotNull(fits) + item.stacks
                        if (item.stacks.isNotEmpty() && images.size >= 2) {
                            update { it.copy(status = "Combining " + (if (fits != null) "the new stack with " else "") + "${item.stacks.size} earlier stack(s)") }
                            val ok = runStack(item.target, emptyList(), emptyList(), showWindow = false, files = images)
                            if (!ok) {
                                val why = stack.error ?: "no image"
                                update { it.copy(status = if (fits != null) "Done: $subs subs stacked, but combining with earlier stacks failed: $why" else "Failed: $why",
                                    done = true, ok = fits != null, output = fits?.path) }
                                if (cancelFlag) break else continue
                            }
                            val dir = (if (item.sets.isNotEmpty()) batchFolder(item.sets, item.target) else stacksOutputFolder(item.target, item.stacks))
                                ?: throw IOException("Batch saving needs a folder on this PC.")
                            val safe = item.target.replace(Regex("[^A-Za-z0-9 _-]"), "_").trim()
                            fits = writeStack(File(dir, freeName(dir, "FitsMate_${safe}_" + (if (subs > 0) "${subs}x_plus_" else "combined_") + "${item.stacks.size}_stacks${app.fitsmate.core.stack.Stacker.VERSION_TAG}.fits")))
                        } else if (item.stacks.isNotEmpty() && fits == null) {
                            update { it.copy(status = "Skipped: needs subs or at least 2 earlier stacks", done = true) }; continue
                        }
                        if (fits != null && astroWizardFolder.isNotBlank()) io { copyForAstroWizard(fits) }
                        // Then SASpro's workflow, when one is chosen to run on each new stack.
                        var finished: String? = null
                        val auto = SasProWorkflows.byId(sasProAutoWorkflow)
                        val autoPipe = pipeById(sasProAutoWorkflow)
                        if (fits != null && autoPipe != null) {
                            update { it.copy(status = "Running your workflow: ${autoPipe.name}") }
                            finished = try {
                                val r = runPipe(fits, autoPipe) { s -> update { it.copy(status = "${autoPipe.name}: $s") } }
                                "finished with ${autoPipe.name}" + (if (r.skipped.isNotEmpty()) ", skipped ${r.skipped.size} step(s)" else "")
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { "${autoPipe.name} failed: ${e.message ?: e}" }
                        }
                        if (fits != null && auto != null && sasPro != null) {
                            update { it.copy(status = "Finishing in SASpro: ${auto.name}") }
                            finished = try {
                                val r = finishInSasPro(fits, auto) { s -> update { it.copy(status = s) } }
                                "finished in SASpro (${auto.name})" + (if (r.skipped.isNotEmpty()) ", skipped ${r.skipped.size} step(s)" else "")
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { "SASpro failed: ${e.message ?: e}" }
                        }
                        val what = listOfNotNull(
                            if (subs > 0) "$subs subs, %.0f min".format(seconds / 60) else null,
                            if (item.stacks.isNotEmpty()) "${item.stacks.size} earlier stack(s) combined in" else null,
                            finished,
                        ).joinToString(" + ")
                        update { it.copy(status = "Done: $what, in " + duration((System.currentTimeMillis() - itemStarted) / 1000.0), done = true, ok = true, output = fits?.path) }
                        if (fits != null && batch.size == 1 && openInAstroWizard && (sasPro != null || astroWizardProgram != null)) sendToEditor(fits)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        update { it.copy(status = "Failed: ${e.message ?: e}", done = true) }
                    }
                }
            } finally {
                analysing = null; analysingSet = null
                batch = batch.map { if (!it.done) it.copy(status = if (cancelFlag) "Cancelled" else it.status, done = true) else it }
                batchRunning = false
                notice = null
                // Stacked from the Library card: the new stack shows in its Stacks step, and a failure says so there.
                if (!showBatch) {
                    if (libraryTree.isNotEmpty()) runCatching { libraryOutputs = findOutputs(libraryTree) }
                    batch.firstOrNull { it.status.startsWith("Failed") }?.let { notice = "${it.target}: ${it.status}" }
                }
                onFinished()
            }
        }
    }

    /** [name] in [dir], or with the time added when that file already exists. */
    private fun freeName(dir: File, name: String): String =
        if (File(dir, name).exists()) name.substringBeforeLast('.') + "_" + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")) + "." + name.substringAfterLast('.') else name

    /** Where a combination of earlier stacks only is saved: the stacks folder, else the Stacked folder in a clean archive, else the object's folder. */
    private fun stacksOutputFolder(title: String, stacks: List<File>): File? {
        if (batchOutput.isNotBlank()) return File(batchOutput, app.fitsmate.core.FolderScheme.clean(title)).apply { mkdirs() }
        val d = stacks.firstOrNull()?.absoluteFile?.parentFile ?: return null
        return if (isCleanArchive(d.parentFile?.parentFile)) d else d.parentFile ?: d
    }

    fun cancelBatch() { cancelFlag = true; if (analysing != null) batchJob?.cancel() }

    val lastStackFolder: File? get() = (prefs.getProperty("stackDest") ?: prefs.getProperty("dest"))?.let(::File)?.takeIf { it.isDirectory }

    fun back() {
        screen = when (val s = screen) {
            is Screen.Files -> s.back
            is Screen.Review -> { if (s.back == null) stopAnalysing(); s.back ?: Screen.Detail(s.session) }
            is Screen.Stack -> if (stack.running) s else Screen.Detail(s.session)
            is Screen.Planetary -> if (planetary.running) s else Screen.Detail(s.session)
            is Screen.Detail -> Screen.Sessions
            Screen.Sessions -> { val home = if (isLocal) Screen.Stacking else Screen.Telescope; disconnect(); home }
            Screen.Connect, Screen.Telescope, Screen.Stacking, Screen.Pictures, Screen.Workflows, Screen.Gallery, Screen.Profile, Screen.ArchiveTools, Screen.Settings -> s
            Screen.Batch -> if (batchRunning) s else if (libraryTree.isNotEmpty() && client != null) { libraryOutputs = findOutputs(libraryTree); Screen.Library } else Screen.Sessions
            Screen.Library -> Screen.Sessions
            is Screen.Combine -> if (stack.running) s else { stack = StackJob(); Screen.Stacking }
        }
    }

    /** Back to the first screen, to open another folder or telescope. */
    fun startOver() {
        if (stack.running || batchRunning) return
        showStackLog = false
        disconnect()
        screen = Screen.Connect
    }
    // ---- Library: the archive as object → telescope → night, and building a clean archive ----

    /** Ticked nights in the Library, as [libraryId]s. */
    var librarySelected by mutableStateOf<Set<String>>(emptySet())
    /** Objects opened in the Library tree. */
    var libraryOpen by mutableStateOf<Set<String>>(emptySet())
    var libraryTree by mutableStateOf<List<app.fitsmate.core.LibraryTree.Target>>(emptyList())

    fun libraryId(t: app.fitsmate.core.LibraryTree.Target, s: app.fitsmate.core.LibraryTree.Scope, n: app.fitsmate.core.LibraryTree.Night) = "${t.name}|${s.name}|${n.id}"

    /** The archive the Library opens straight into, remembered from last time. */
    var libraryRoot by mutableStateOf(prefs.getProperty("libraryRoot")?.let(::File)?.takeIf { it.isDirectory })
        private set

    /** Opens [dir] as the archive and goes straight to its Library. */
    fun openLibraryAt(dir: File) {
        libraryRoot = dir
        prefs.setProperty("libraryRoot", dir.path); savePrefs()
        scope.launch {
            openLocal(dir).join()
            if (error == null) openLibrary()
        }
    }

    /** Opens the Library for the open folder, working out each set's telescope first (one header each). */
    fun openLibrary() = task {
        val sets = sessions.filter { it.kind == SessionKind.ASTRO && it.lightFrames.isNotEmpty() }
        sets.forEach { identifyScope(it) }
        val tree = withContext(Dispatchers.Default) { app.fitsmate.core.LibraryTree.build(sessions, ::targetKey) { scopes[it.path] } }
        val root = libraryRoot ?: archiveSource
        val (earlier, finals) = io { ensureObjectFolders(root); findStackFolders(root) to findFinals(root) }
        libraryTree = app.fitsmate.core.LibraryTree.withStacks(tree, earlier, ::nameKey, finals)
        reloadSections()
        val valid = libraryTree.flatMap(::libraryIds).toSet()
        librarySelected = librarySelected.filter { it in valid }.toSet()
        libraryOutputs = io { findOutputs(libraryTree) }
        screen = Screen.Library
    }

    fun libraryStackId(t: app.fitsmate.core.LibraryTree.Target, st: app.fitsmate.core.LibraryTree.OldStack) = "${t.name}|${st.id}"

    /**
     * The tick boxes an object's own box ticks: its nights and its earlier stacks, but not stacks
     * FitsMate made (they're in Stacked too, and hold the same subs again). Those can be ticked one by one.
     */
    fun libraryIds(t: app.fitsmate.core.LibraryTree.Target): List<String> =
        t.scopes.flatMap { s -> s.nights.map { libraryId(t, s, it) } } + t.stacks.filter { !isOwnStack(it) }.map { libraryStackId(t, it) }

    fun isOwnStack(st: app.fitsmate.core.LibraryTree.OldStack) = st.file.name.startsWith("FitsMate_")

    /**
     * Looks at the Final folders again and updates each object's versions (and so its picture),
     * so a new edit saved from AstroWizard shows without a Refresh. Cheap: only lists folders.
     */
    suspend fun refreshFinals(always: Boolean = false) {
        if ((!always && screen != Screen.Library && screen != Screen.Pictures) || libraryTree.isEmpty()) return
        val root = libraryRoot ?: archiveSource ?: return
        val finals = io { findFinals(root) }
        val now = libraryTree.associate { nameKey(it.name) to it.finals.map { f -> f.path to f.lastModified() } }
        val fresh = finals.entries.associate { (k, v) -> nameKey(k) to v.sortedByDescending { it.lastModified() }.map { f -> f.path to f.lastModified() } }
        if (libraryTree.all { (fresh[nameKey(it.name)] ?: emptyList()) == now[nameKey(it.name)] } && fresh.keys.all { it in now }) return
        val bare = libraryTree.map { it.copy(finals = emptyList()) }
        libraryTree = app.fitsmate.core.LibraryTree.withStacks(bare, emptyMap(), ::nameKey, finals)
    }

    private fun nameKey(name: String) = name.uppercase().replace(Regex("[^A-Z0-9]"), "")

    /**
     * Earlier stacks kept by hand: FITS files in a folder named Stacked (or Stacks, Old stacks)
     * inside an object's folder, e.g. `Star Archive\M 1\Stacked\`. Keyed by the object folder's name.
     */
    private fun findStackFolders(root: File?): Map<String, List<File>> {
        if (root == null || !root.isDirectory) return emptyMap()
        val out = LinkedHashMap<String, MutableList<File>>()
        for (obj in root.listFiles().orEmpty().filter { it.isDirectory }) {
            for (d in obj.listFiles().orEmpty().filter { it.isDirectory && it.name.trim().lowercase() in app.fitsmate.core.STACKS_FOLDER_NAMES }) {
                val files = stackedFitsIn(d).filter { app.fitsmate.core.isInStacksFolder(it.path) }
                if (files.isNotEmpty()) out.getOrPut(obj.name) { ArrayList() } += files
            }
        }
        return out
    }

    private val FINAL_TYPES = setOf("fit", "fits", "fts", "jpg", "jpeg", "png", "tif", "tiff")

    /** Pictures in each object's Final folder (and folders inside it), keyed by the object folder's name. */
    private fun findFinals(root: File?): Map<String, List<File>> {
        if (root == null || !root.isDirectory) return emptyMap()
        return root.listFiles().orEmpty().filter { it.isDirectory }.associate { obj ->
            obj.name to obj.listFiles().orEmpty().filter { it.isDirectory && it.name.trim().lowercase() in app.fitsmate.core.FINAL_FOLDER_NAMES }
                .flatMap { d -> d.walkTopDown().maxDepth(3).onEnter { it == d || !it.name.equals(SasProWorkflows.PARTS_FOLDER, true) }
                    .filter { it.isFile && it.extension.lowercase() in FINAL_TYPES && !it.name.startsWith(".") }.toList() }
                .let(::onePerPicture)
        }.filterValues { it.isNotEmpty() }
    }

    /**
     * One entry per picture: a FITS or TIFF with a JPG or PNG of the same name beside it (SASpro's
     * result and the JPG FitsMate made of it) shows as the JPG only. The FITS stays on disk for
     * re-runs and adjustments, which find it from the JPG; shown on its own it was stretched a
     * second time and always looked wrong.
     */
    internal fun onePerPicture(files: List<File>): List<File> {
        val shown = files.filter { it.extension.lowercase() in setOf("jpg", "jpeg", "png") }
            .map { File(it.absoluteFile.parentFile, it.nameWithoutExtension).path.lowercase() }.toSet()
        return files.filter { f -> f.extension.lowercase() in setOf("jpg", "jpeg", "png") ||
            File(f.absoluteFile.parentFile, f.nameWithoutExtension).path.lowercase() !in shown }
    }

    /** Is [root] a clean archive FitsMate built (it has the archive plan beside the object folders)? */
    fun isCleanArchive(root: File?): Boolean = root != null && File(root, "fitsmate-archive-plan.csv").isFile

    /**
     * Gives every object folder of a clean archive its standard Stacked and Final folders, beside
     * the scope folders. Other folders (an old archive opened in the Library) are left as they are.
     */
    fun ensureObjectFolders(root: File?) {
        if (!isCleanArchive(root)) return
        for (obj in root!!.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("_") && !it.name.startsWith(".") }) {
            val names = obj.listFiles().orEmpty().filter { it.isDirectory }.map { it.name.trim().lowercase() }
            if (names.none { it in app.fitsmate.core.STACKS_FOLDER_NAMES }) File(obj, app.fitsmate.core.STACKED_FOLDER).mkdir()
            if (names.none { it in app.fitsmate.core.FINAL_FOLDER_NAMES }) File(obj, app.fitsmate.core.FINAL_FOLDER).mkdir()
        }
    }

    // ---- Per object: its stacks (with what made them) and its Final pictures ----

    /** The object whose stacks are listed, and the one whose Final pictures are shown. */
    var showingStacks by mutableStateOf<app.fitsmate.core.LibraryTree.Target?>(null)
    // ---- Library sections: catalogues and your own, collapsible ----

    var librarySections by mutableStateOf(app.fitsmate.core.LibrarySections.read(null))
    /** Open sections; closed until clicked, so the Library starts short. */
    var librarySectionsOpen by mutableStateOf(prefs.getProperty("library.openSections", "").split('\n').filter { it.isNotBlank() }.toSet())
    /** Asking for a new section's name; the object to move into it, or "" for none. */
    var askNewSection by mutableStateOf<String?>(null)
    private val sectionsArchive get() = libraryRoot ?: archiveSource

    fun reloadSections() { librarySections = app.fitsmate.core.LibrarySections.read(sectionsArchive) }

    fun toggleSection(sec: String) {
        librarySectionsOpen = if (sec in librarySectionsOpen) librarySectionsOpen - sec else librarySectionsOpen + sec
        prefs.setProperty("library.openSections", librarySectionsOpen.joinToString("\n")); savePrefs()
    }

    private fun saveSections(s: app.fitsmate.core.LibrarySections) {
        val root = sectionsArchive ?: run { error = "Open your Library first."; return }
        try { s.write(root); librarySections = s } catch (e: Exception) { error = "Could not save the Library sections in ${root.path}: ${e.message}" }
    }

    fun moveToSection(objectName: String, sec: String) {
        reloadSections(); saveSections(librarySections.move(objectName, sec))
        if (sec !in librarySectionsOpen) toggleSection(sec)
    }

    fun newSection(name: String, objectName: String?) {
        reloadSections()
        val s = librarySections.withSection(name)
        saveSections(if (objectName != null) s.move(objectName, name) else s)
        if (name.trim() !in librarySectionsOpen) toggleSection(name.trim())
    }

    fun removeSection(sec: String) { reloadSections(); saveSections(librarySections.remove(sec)) }

    // ---- Renaming an object (its folders), with a name suggested from its subs' FITS headers ----

    var renaming by mutableStateOf<app.fitsmate.core.LibraryTree.Target?>(null)
    var renameGuess by mutableStateOf<app.fitsmate.core.ObjectIdentify.Guess?>(null)
    var renameLooking by mutableStateOf(false)
    /** What the guess is doing now, when it takes a while (plate solving). */
    var renameStep by mutableStateOf<String?>(null)

    fun startRename(t: app.fitsmate.core.LibraryTree.Target) {
        renaming = t; renameGuess = null; renameLooking = true
        scope.launch { renameGuess = identifyObject(t); renameLooking = false }
    }

    /** What the object's subs say they are: the OBJECT card, or the catalogue object where they point. */
    suspend fun identifyObject(t: app.fitsmate.core.LibraryTree.Target): app.fitsmate.core.ObjectIdentify.Guess? {
        val c = client as? FileScopeClient ?: return null
        val subs = t.scopes.flatMap { s -> s.nights.flatMap { n -> n.sets.flatMap { it.lightFrames } } }
        val pick = if (subs.size <= 6) subs else (0 until 6).map { subs[it * (subs.size - 1) / 5] }
        val headers = io { pick.mapNotNull { e -> runCatching { c.fileOf(e.path).inputStream().buffered().use { Fits.readHeader(it) } }.getOrNull() } }
        val fromHeaders = app.fitsmate.core.ObjectIdentify.fromHeaders(headers)
        if (fromHeaders?.name != null) return fromHeaders
        // The headers don't say: plate solve from the stars, on a stack if there is one (more stars), else a sub.
        renameStep = "Plate solving from the stars (up to a minute the first time)…"
        val files = t.stacks.map { it.file }.filter { it.name.endsWith(".fit", true) || it.name.endsWith(".fits", true) } +
            subs.take(3).map { c.fileOf(it.path) }
        for (f in files) {
            val g = withContext(Dispatchers.Default) { runCatching { f.inputStream().buffered(1 shl 16).use { app.fitsmate.core.ObjectIdentify.fromImage(it) } }.getOrNull() }
            if (g != null) { renameStep = null; return g }
        }
        // FitsMate's own solve found nothing: SASpro tries (its Gaia library, ASTAP, Astrometry.net).
        if (sasPro != null) {
            renameStep = "Asking SASpro to plate solve…"
            identifyWithSasPro(files)?.let { renameStep = null; return it }
        }
        renameStep = null
        return fromHeaders ?: app.fitsmate.core.ObjectIdentify.Guess(null, "The headers don't say where the telescope pointed, and plate solving from the stars found no match.")
    }

    /** Plate solves the first of [files] SASpro can, and names the catalogue object in that field. */
    private suspend fun identifyWithSasPro(files: List<File>): app.fitsmate.core.ObjectIdentify.Guess? {
        val sas = sasPro ?: return null
        val notes = ArrayList<String>()
        for (f in files.filter { it.isFile }.take(2)) {
            val solved = sasProLock.withLock {
                sasProWorking = "Plate solving ${f.name} to see what it is"
                try { io { runCatching { sas.solve(f, sasProWork) { notes += it } }.getOrNull() } } finally { sasProWorking = null }
            } ?: continue
            val (ra, dec) = solved.centre
            return app.fitsmate.core.ObjectIdentify.fromSky(ra, dec, solved.radius, "SASpro plate solved ${f.name}")
        }
        return null
    }

    /** The object's top folders in the archive (its own and its mosaic's), from where its subs, stacks and pictures are. */
    private fun objectFolders(t: app.fitsmate.core.LibraryTree.Target, root: File): List<File> {
        val c = client as? FileScopeClient
        val fromSubs = t.scopes.flatMap { s -> s.nights.flatMap { n -> n.sets.map { it.path } } }
            .mapNotNull { p -> c?.fileOf(p) }
        val fromFiles = t.stacks.map { it.file } + t.finals
        val rootPath = root.canonicalFile
        return (fromSubs + fromFiles).mapNotNull { f ->
            var x: File? = f.canonicalFile
            while (x != null && x.parentFile?.canonicalFile != rootPath) x = x.parentFile
            x?.takeIf { it.isDirectory }
        }.distinctBy { it.path.lowercase() }
    }

    private val badName = Regex("""[\\/:*?"<>|]""")

    /** Renames the object: its folders are renamed (or merged into an existing folder of that name), then the Library reloads. */
    fun renameObject(t: app.fitsmate.core.LibraryTree.Target, newName: String) {
        val name = newName.trim()
        val root = libraryRoot ?: archiveSource ?: run { error = "Open your Library first."; return }
        if (name.isEmpty() || badName.containsMatchIn(name) || name.endsWith(".")) { error = "A folder name can't be empty or contain \\ / : * ? \" < > |."; return }
        if (stack.running || batchRunning) { error = "Wait for the stack to finish before renaming."; return }
        renaming = null
        task {
            val folders = objectFolders(t, root)
            if (folders.isEmpty()) throw java.io.IOException("Could not find ${t.name}'s folder in ${root.path}.")
            val mosaic = Regex("""^mosaic[ _-]+|[ _-]+mosaic$""", RegexOption.IGNORE_CASE)
            var skipped = 0
            io {
                for (f in folders) {
                    val target = File(root, if (mosaic.containsMatchIn(f.name)) "Mosaic_$name" else name)
                    if (f.canonicalPath == target.canonicalPath) continue
                    skipped += moveInto(f, target)
                }
            }
            val old = librarySections.moved.entries.firstOrNull { it.key.equals(t.name.trim().uppercase().replace(Regex("\\s+"), " ")) }?.value
            if (old != null) { saveSections(librarySections.move(t.name, app.fitsmate.core.LibrarySections.catalogue(t.name)).move(name, old)) }
            if (skipped > 0) notice = "Renamed ${t.name} to $name. $skipped file(s) were already in $name with the same name and were left where they were."
            openLibraryAt(root)
        }
    }

    /** Moves [src] to [dst], merging into folders that already exist. Returns how many files were left because [dst] already had them. */
    private fun moveInto(src: File, dst: File): Int {
        if (!dst.exists()) {
            dst.parentFile?.mkdirs()
            java.nio.file.Files.move(src.toPath(), dst.toPath())
            return 0
        }
        if (!src.isDirectory || !dst.isDirectory) return 1
        var left = 0
        for (c in src.listFiles().orEmpty()) left += moveInto(c, File(dst, c.name))
        if (src.list().isNullOrEmpty()) src.delete()
        return left
    }

    var showingFinals by mutableStateOf<app.fitsmate.core.LibraryTree.Target?>(null)
    /** The picture the Final pictures window opens on (from the Pictures gallery). */
    var showingFinal by mutableStateOf<File?>(null)

    /** What [f] was made from, and the nights of subs in it (through any stacks it combined). */
    fun stackNights(f: File): List<app.fitsmate.core.StackSources.Night>? =
        app.fitsmate.core.StackSources.read(f)?.let { src -> app.fitsmate.core.StackSources.nights(src) { p -> app.fitsmate.core.StackSources.read(File(p)) } }

    /** Combines the chosen saved stacks of [t] (aligned, noise-weighted average) into a new stack in its Stacked folder. */
    fun combineStacks(t: app.fitsmate.core.LibraryTree.Target, files: List<File>) {
        if (files.size < 2 || batchRunning) return
        showingStacks = null
        startBatch(listOf(t.name to emptyList()), mapOf(t.name to files))
    }

    /** Every stack of [t]: its Stacked folder and FitsMate's saved stacks, newest first. */
    fun stacksOf(t: app.fitsmate.core.LibraryTree.Target): List<File> =
        (t.stacks.map { it.file } + libraryOutputs[t.name].orEmpty().map { it.file }).filter { it.isFile }
            .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }.sortedByDescending { it.lastModified() }

    // ---- Deleting: old stacks and bad subs, to the Recycle Bin ----

    /**
     * Moves [files] to the Recycle Bin. Where there is none, they go to `_trash\<time>\…` in the
     * archive instead (a folder the Library skips), so nothing is lost by mistake. Returns how
     * many went to the Recycle Bin, how many to `_trash`, and the first problem.
     */
    private fun trash(files: List<File>): Triple<Int, Int, String?> {
        val root = (libraryRoot ?: archiveSource)?.absoluteFile
        val desktop = runCatching { java.awt.Desktop.getDesktop().takeIf { it.isSupported(java.awt.Desktop.Action.MOVE_TO_TRASH) } }.getOrNull()
        val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        var bin = 0; var folder = 0; var problem: String? = null
        for (f in files.filter { it.exists() }) {
            if (desktop != null && runCatching { desktop.moveToTrash(f) }.getOrDefault(false)) { bin++; continue }
            val rel = root?.let { r -> runCatching { f.absoluteFile.relativeTo(r).path }.getOrNull()?.takeIf { !it.startsWith("..") } } ?: f.name
            val to = File(File(root ?: f.parentFile, "_trash" + File.separator + stamp), rel)
            try { to.parentFile.mkdirs(); java.nio.file.Files.move(f.toPath(), to.toPath()); folder++ }
            catch (e: Exception) { if (problem == null) problem = "${f.name}: ${e.message ?: e}" }
        }
        return Triple(bin, folder, problem)
    }

    private fun trashedText(bin: Int, folder: Int, what: String) = when {
        folder == 0 -> "Moved $bin $what to the Recycle Bin."
        bin == 0 -> "Moved $folder $what to the _trash folder in the archive."
        else -> "Moved $bin $what to the Recycle Bin and $folder to the _trash folder in the archive."
    }

    /** A stack and the files FitsMate saved with it (JPG, log, sources). */
    fun stackFamily(f: File): List<File> {
        val base = f.name.substringBeforeLast('.')
        return listOf(f, File(f.parentFile, "$base.jpg"), File(f.parentFile, "${base}_log.txt"), app.fitsmate.core.StackSources.fileFor(f)).filter { it.exists() }
    }

    /** Moves a stack (and its JPG, log and sources) to the Recycle Bin, then refreshes the Library. */
    fun deleteStack(f: File) = task {
        val (bin, folder, problem) = io { trash(stackFamily(f)) }
        notice = trashedText(bin, folder, "files of ${f.name}") + (problem?.let { " Not moved: $it" } ?: "")
        thumbnails.clear()
        val shown = showingStacks?.name
        openLibrary().join()
        showingStacks = shown?.let { n -> libraryTree.firstOrNull { it.name == n } }
    }

    /**
     * A Final picture and what was saved with it: the other files of the same name beside it (the
     * FITS and JPG of a SASpro result), its log, and its starless and stars-only images in Parts.
     * Signed and cropped versions have their own names, so they stay.
     */
    fun finalFamily(f: File): List<File> {
        val dir = f.absoluteFile.parentFile ?: return listOf(f)
        val base = f.name.substringBeforeLast('.')
        val same = dir.listFiles().orEmpty().filter { it.isFile && it.name.substringBeforeLast('.') == base }
        val parts = File(dir, SasProWorkflows.PARTS_FOLDER).listFiles().orEmpty()
            .filter { it.isFile && it.name.substringBeforeLast('.') in setOf("${base}_starless", "${base}_stars") }
        return (listOf(f.absoluteFile) + same + File(dir, "${base}_log.txt") + parts + SasProWorkflows.stepsFolder(f)).filter { it.exists() }.distinctBy { it.absolutePath }
    }

    /**
     * The settings a Final picture was made with, from the log FitsMate saved beside it
     * (`<name>_log.txt`): the Settings list and what was done or skipped. Null when there is no log.
     */
    fun finalSettings(f: File): String? {
        val log = File(f.absoluteFile.parentFile, f.name.substringBeforeLast('.') + "_log.txt").takeIf { it.isFile } ?: return null
        val lines = runCatching { log.readLines() }.getOrNull() ?: return null
        val head = lines.takeWhile { it.isNotBlank() }
        val start = lines.indexOf("Settings")
        val settings = if (start < 0) emptyList() else lines.drop(start).takeWhile { it.isNotBlank() }
        val result = lines.filter { it.startsWith("Done:") || it.startsWith("Skipped:") || it.startsWith("RC Astro ") }
        return (head + listOf("") + (if (settings.isEmpty()) listOf("(This picture was made before FitsMate saved its settings. See ${log.name}.)") else settings) +
            listOf("") + result).joinToString("\n")
    }

    /** Moves a Final picture and its family ([finalFamily]) to the Recycle Bin. Returns what happened, for the PC or the phone. */
    suspend fun deleteFinal(f: File): String {
        val files = finalFamily(f)
        val (bin, folder, problem) = io { trash(files) }
        thumbnails.clear()
        refreshFinals(always = true)
        return "Deleted ${f.name}" + (if (files.size > 1) " and its ${files.size - 1} working file(s)" else "") + ". " +
            trashedText(bin, folder, if (files.size == 1) "file" else "files") + (problem?.let { " Not moved: $it" } ?: "")
    }

    data class BadSubsJob(
        val target: String,
        val sets: List<Session>,
        val checking: Boolean = true,
        /** Each set with its subs marked bad (by the check, or by hand). */
        val bad: List<Pair<Session, List<RemoteEntry>>> = emptyList(),
        val deleting: Boolean = false,
        val done: String? = null,
    ) {
        val count: Int get() = bad.sumOf { it.second.size }
    }

    var badSubs by mutableStateOf<BadSubsJob?>(null)

    /** Checks every night of [t] for bad subs (saved results are reused) and lists the ones marked bad. Deletes nothing. */
    fun checkBadSubs(t: app.fitsmate.core.LibraryTree.Target) {
        val sets = t.scopes.flatMap { s -> s.nights.flatMap { it.sets } }
        if (sets.isEmpty()) return
        badSubs = BadSubsJob(t.name, sets)
        scope.launch {
            try {
                sets.forEachIndexed { k, s -> analysingSet = (k + 1) to sets.size; if (s.lightFrames.size >= 2) measure(s) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { error = e.message ?: e.toString() }
            finally { analysing = null; analysingSet = null }
            badSubs = badSubs?.copy(checking = false, bad = sets.map { s -> s to s.lightFrames.filter { it.path in badFrames }.sortedBy { it.name } }.filter { it.second.isNotEmpty() })
        }
    }

    fun closeBadSubs() { if (badSubs?.deleting != true) badSubs = null }

    /** Moves the listed bad subs to the Recycle Bin (or `_trash`), then refreshes the Library. */
    fun deleteBadSubs() {
        val job = badSubs ?: return
        if (job.checking || job.deleting || job.count == 0) return
        val c = client as? FileScopeClient ?: return
        badSubs = job.copy(deleting = true)
        scope.launch {
            val entries = job.bad.flatMap { it.second }
            val (bin, folder, problem) = io { trash(entries.map { c.fileOf(it.path) }) }
            val gone = entries.filter { !c.fileOf(it.path).exists() }.map { it.path }.toSet()
            setBad(badFrames - gone)
            runCatching { rescan() }
            openLibrary().join()
            badSubs = badSubs?.copy(deleting = false, done = trashedText(bin, folder, "bad subs") + (problem?.let { " Not moved: $it" } ?: ""))
        }
    }

    // ---- Archive check: subs in the wrong object or telescope folder ----

    data class ArchiveCheckJob(
        val root: File,
        val checked: Int = 0,
        val total: Int = 0,
        val issues: List<app.fitsmate.core.ArchiveCheck.Issue>? = null,
        /** Issues (by path) ticked to move. */
        val picked: Set<String> = emptySet(),
        val moving: Boolean = false,
        val moved: Int = 0,
        val failed: Int = 0,
        val firstProblem: String? = null,
        val finished: Boolean = false,
    )

    var archiveCheck by mutableStateOf<ArchiveCheckJob?>(null)

    /** Reads every sub's header in the archive and lists the ones in the wrong object or telescope folder. Moves nothing. */
    fun startArchiveCheck() {
        val root = (libraryRoot ?: archiveSource)?.absoluteFile ?: return
        archiveCheck = ArchiveCheckJob(root)
        scope.launch {
            val files = withContext(Dispatchers.IO) {
                root.walkTopDown().maxDepth(5).filter { it.isFile }.map { it to it.relativeTo(root).invariantSeparatorsPath }
                    .filter { app.fitsmate.core.ArchiveCheck.isChecked(it.second) }.toList()
            }
            archiveCheck = archiveCheck?.copy(total = files.size)
            val entries = ArrayList<app.fitsmate.core.ArchiveCheck.Entry>()
            withContext(Dispatchers.IO) {
                for ((n, pair) in files.withIndex()) {
                    if (archiveCheck == null) return@withContext
                    val (f, rel) = pair
                    val h = runCatching { f.inputStream().buffered(8192).use { Fits.readHeader(it) } }.getOrNull()
                    val pointing = h?.let { app.fitsmate.core.sky.PlateSolver.hint(it) }
                    entries += app.fitsmate.core.ArchiveCheck.Entry(rel, f.length(), h?.string("OBJECT")?.trim()?.takeIf { it.isNotEmpty() },
                        (h?.string("INSTRUME") ?: h?.string("TELESCOP"))?.trim()?.takeIf { it.isNotEmpty() }, pointing?.first, pointing?.second)
                    if (n % 50 == 0) { val k = n + 1; withContext(Dispatchers.Main) { archiveCheck = archiveCheck?.copy(checked = k) } }
                }
            }
            val aliases = io { app.fitsmate.core.ArchivePlan.parseAliases(runCatching { targetNamesFile.readText() }.getOrDefault("")) }
            val issues = withContext(Dispatchers.Default) { app.fitsmate.core.ArchiveCheck.check(entries, aliases) }
            archiveCheck = archiveCheck?.copy(checked = files.size, issues = issues, picked = issues.filter { it.suggested != null }.map { it.entry.path }.toSet())
        }
    }

    fun toggleCheckIssue(path: String) { archiveCheck = archiveCheck?.takeIf { !it.moving && !it.finished }?.let { j -> j.copy(picked = if (path in j.picked) j.picked - path else j.picked + path) } ?: archiveCheck }

    fun closeArchiveCheck() { if (archiveCheck?.moving != true) archiveCheck = null }

    /**
     * Moves the ticked subs to their suggested folders inside the archive (a rename, nothing is
     * copied or deleted). A file already at the destination is left where it is and reported.
     * Each move is written to `fitsmate-check-<time>.csv` in the archive.
     */
    fun fixArchiveIssues() {
        val j = archiveCheck ?: return
        if (j.moving || j.finished || j.issues == null) return
        val todo = j.issues.filter { it.entry.path in j.picked && it.suggested != null }
        archiveCheck = j.copy(moving = true)
        scope.launch {
            var cur = archiveCheck!!
            withContext(Dispatchers.IO) {
                val log = File(j.root, "fitsmate-check-" + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".csv")
                runCatching { log.printWriter().use { w ->
                    w.println("from,to,result")
                    for (i in todo) {
                        val from = File(j.root, i.entry.path.replace('/', File.separatorChar))
                        val to = File(j.root, i.suggested!!.replace('/', File.separatorChar))
                        val result = try {
                            if (to.exists()) throw IOException("${to.path} already exists; left where it is")
                            to.parentFile.mkdirs()
                            java.nio.file.Files.move(from.toPath(), to.toPath())
                            cur = cur.copy(moved = cur.moved + 1); "moved"
                        } catch (e: Exception) {
                            cur = cur.copy(failed = cur.failed + 1, firstProblem = cur.firstProblem ?: "${from.name}: ${e.message ?: e}"); "not moved: ${e.message ?: e}"
                        }
                        w.println("\"${i.entry.path}\",\"${i.suggested}\",\"$result\"")
                    }
                } }
                // Folders the moves left empty (a whole "Mosaic_M31" folder) go too, never the archive itself.
                val root = j.root.canonicalFile
                for (i in todo) {
                    var d = File(j.root, i.entry.path.replace('/', File.separatorChar)).parentFile?.canonicalFile
                    while (d != null && d != root && d.path.startsWith(root.path + File.separator) && d.isDirectory && d.list().isNullOrEmpty()) {
                        if (!d.delete()) break
                        d = d.parentFile
                    }
                }
            }
            archiveCheck = cur.copy(moving = false, finished = true)
        }
    }

    // ---- Copying old stacks into the archive's Stacked folders ----

    data class StackImportJob(
        val source: File,
        val dest: File,
        val plan: app.fitsmate.core.StackImport.Plan? = null,
        /** Planned stacks not yet in the archive (same name and size there counts as there). */
        val todo: List<app.fitsmate.core.StackImport.Item> = emptyList(),
        val already: Int = 0,
        val examples: List<Pair<String, String>> = emptyList(),
        val link: Boolean = true,
        val scanning: Boolean = true,
        val running: Boolean = false,
        val done: Int = 0,
        val linked: Int = 0,
        val copied: Int = 0,
        val failed: Int = 0,
        val firstProblem: String? = null,
        val finished: Boolean = false,
    )

    var stackImport by mutableStateOf<StackImportJob?>(null)

    /** Where old stacks were looked for last time; else a "Star Data" folder beside the archive. */
    val stackImportSource: File? get() = prefs.getProperty("stackImportSource")?.let(::File)?.takeIf { it.isDirectory }
        ?: (libraryRoot ?: archiveSource)?.parentFile?.listFiles()?.firstOrNull { it.isDirectory && it.name.replace(" ", "").equals("StarData", true) }

    /**
     * Looks through [source] (the old archive, only read) for stacks and plans copying each into
     * its object's Stacked folder in the open archive. Shows the plan; nothing is copied yet.
     */
    fun planStackImport(source: File) {
        val dest = (libraryRoot ?: archiveSource)?.absoluteFile ?: run { error = "Open the archive in the Library first."; return }
        val src = source.absoluteFile
        prefs.setProperty("stackImportSource", src.path); savePrefs()
        stackImport = StackImportJob(src, dest)
        task {
            val canonDest = io { dest.canonicalFile }
            val plan = io {
                val sessions = SessionScanner(FileScopeClient(src), maxDepth = 6).scan("/")
                val existing = dest.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("_") && !it.name.startsWith(".") }.map { it.name }
                val aliases = app.fitsmate.core.ArchivePlan.parseAliases(runCatching { targetNamesFile.readText() }.getOrDefault(""))
                app.fitsmate.core.StackImport.plan(sessions, existing, aliases)
            }
            val c = FileScopeClient(src)
            // Leave out anything already inside the archive (when the old folder holds it), and stacks already copied.
            val inside = plan.items.filter { io { c.fileOf(it.source.path).canonicalPath.startsWith(canonDest.path + File.separator) } }.toSet()
            val (there, todo) = (plan.items - inside).partition { i -> File(dest, i.relativePath.replace('/', File.separatorChar)).let { it.isFile && it.length() == i.source.size } }
            val sameDrive = io { runCatching { java.nio.file.Files.getFileStore(src.toPath()) == java.nio.file.Files.getFileStore(dest.toPath()) }.getOrDefault(false) }
            val examples = todo.groupBy { it.target }.values.take(8).map { items ->
                c.fileOf(items.first().source.path).path to File(dest, items.first().relativePath.replace('/', File.separatorChar)).path
            }
            stackImport = stackImport?.copy(plan = plan, todo = todo, already = there.size + inside.size, examples = examples, link = sameDrive, scanning = false)
        }.invokeOnCompletion { if (stackImport?.scanning == true) stackImport = null }
    }

    fun setStackImportLink(link: Boolean) { stackImport = stackImport?.takeIf { !it.running && !it.finished }?.copy(link = link) ?: stackImport }

    fun cancelStackImport() { if (stackImport?.running != true) stackImport = null }

    /** Links (same drive) or copies each planned stack into its object's Stacked folder; the old folder is only read. */
    fun runStackImport() {
        val job = stackImport ?: return
        if (job.running || job.scanning || job.finished) return
        val c = FileScopeClient(job.source)
        stackImport = job.copy(running = true)
        scope.launch {
            var j = stackImport!!
            withContext(Dispatchers.IO) {
                for ((n, item) in j.todo.withIndex()) {
                    val src = c.fileOf(item.source.path).toPath()
                    val out = File(j.dest, item.relativePath.replace('/', File.separatorChar)).toPath()
                    try {
                        java.nio.file.Files.createDirectories(out.parent)
                        if (java.nio.file.Files.exists(out)) throw IOException("${out.fileName} is already in ${out.parent} with a different size; left as it is.")
                        val linked = j.link && runCatching { java.nio.file.Files.createLink(out, src) }.isSuccess
                        if (linked) j = j.copy(linked = j.linked + 1)
                        else { java.nio.file.Files.copy(src, out, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES); j = j.copy(copied = j.copied + 1) }
                    } catch (e: Exception) {
                        j = j.copy(failed = j.failed + 1, firstProblem = j.firstProblem ?: "${item.source.name}: ${e.message ?: e}")
                    }
                    j = j.copy(done = n + 1)
                    val snap = j; withContext(Dispatchers.Main) { stackImport = snap }
                }
                ensureObjectFolders(j.dest)
            }
            stackImport = j.copy(running = false, finished = true)
        }
    }

    /** Closes the finished import and shows the archive again, with the new earlier stacks listed. */
    fun finishStackImport() {
        stackImport = null
        openLibrary()
    }

    /** The ticked earlier stacks of [t]. */
    fun librarySelectedStacks(t: app.fitsmate.core.LibraryTree.Target): List<File> = t.stacks.filter { libraryStackId(t, it) in librarySelected }.map { it.file }

    /**
     * The ticked nights as batch targets: one stack per object, from every ticked night and scope.
     * Ticked earlier stacks are combined in after; an object with only earlier stacks needs two.
     */
    fun librarySelection(): List<Pair<String, List<Session>>> = libraryTree.mapNotNull { t ->
        val sets = t.scopes.flatMap { s -> s.nights.filter { libraryId(t, s, it) in librarySelected }.flatMap { it.sets } }
        val use = if (sets.sumOf { it.lightFrames.size } >= 2) sets else emptyList()
        if (use.isEmpty() && librarySelectedStacks(t).size < 2) null else t.name to use
    }

    /** Stacks the ticked nights (and earlier stacks), then clears the ticks once something stacked, so the next stack starts fresh. */
    fun stackLibrarySelection(comet: Boolean = false, showBatch: Boolean = true) {
        val stacks = libraryTree.associate { it.name to librarySelectedStacks(it) }
        startBatch(librarySelection(), stacks, comet, showBatch) { if (batch.any { it.ok }) librarySelected = emptySet() }
    }

    // Where batch and Library stacks go. Empty: in each target's folder, as before.
    var batchOutput by mutableStateOf(prefs.getProperty("batchOutput", ""))
        private set
    /** A folder AstroWizard watches: each finished stack's FITS is also copied there. */
    // A program's path saved here by mistake (…\\astrowizard.exe) is not a folder: ignore it.
    var astroWizardFolder by mutableStateOf(prefs.getProperty("astroWizardFolder", "").takeUnless { it.endsWith(".exe", ignoreCase = true) } ?: "")
        private set

    fun chooseBatchOutput(f: File?) { batchOutput = f?.path ?: ""; prefs.setProperty("batchOutput", batchOutput); savePrefs() }
    fun chooseAstroWizardFolder(f: File?) { astroWizardFolder = f?.takeIf { it.isDirectory && !it.name.endsWith(".exe", true) }?.path ?: ""; prefs.setProperty("astroWizardFolder", astroWizardFolder); savePrefs() }

    /** Target names to correct when building an archive, one "from = to" per line. */
    val targetNamesFile: File get() = File(home, "target-names.txt").also { f ->
        if (!f.exists()) runCatching {
            f.writeText("# Target names to correct when FitsMate builds a clean archive: wrong = right\n" +
                "# The sub files keep their names; only the target folder changes.\nNGC 7032 = NGC 7023\n")
        }
    }

    data class ArchiveJob(
        val source: File,
        val dest: File,
        /** One example per object: the original file and where it will appear in the archive. */
        val examples: List<Pair<String, String>>,
        val plan: app.fitsmate.core.ArchivePlan.Plan,
        val link: Boolean,
        val running: Boolean = false,
        val done: Int = 0,
        val linked: Int = 0,
        val copied: Int = 0,
        val existed: Int = 0,
        val failed: Int = 0,
        val firstProblem: String? = null,
        val finished: Boolean = false,
    )

    var archiveJob by mutableStateOf<ArchiveJob?>(null)

    /** The destination typed in the Build clean archive dialog, before the preview; null when closed. */
    var archiveDest by mutableStateOf<String?>(null)

    /** The folder being read as the old archive. */
    val archiveSource: File? get() = (client as? FileScopeClient)?.fileOf("/")?.absoluteFile

    /** Opens the dialog, suggesting "Star Archive" next to the open folder (D:\Astronomy\Star Archive). */
    fun startArchive() {
        val src = archiveSource ?: return
        archiveDest = prefs.getProperty("archiveDest") ?: File(src.parentFile ?: src, "Star Archive").path
    }

    /** Works out what a clean archive in [dest] would hold. Nothing is written yet. */
    fun planArchive(dest: File) = task {
        val c = client as? FileScopeClient ?: throw IOException("Open the old archive folder on this PC first.")
        val root = c.fileOf("/").canonicalFile
        val d = dest.canonicalFile
        if (d.path.startsWith(root.path + File.separator) || d == root) throw IOException("Choose a folder outside ${root.path}, so the old archive stays as it is.")
        if (root.path.startsWith(d.path + File.separator)) throw IOException("${d.path} holds the old archive. Choose a new folder, for example ${File(d, "Star Archive").path}.")
        val existing = io { d.listFiles().orEmpty().filter { !it.name.startsWith(".") } }
        if (existing.isNotEmpty() && existing.none { it.name == "fitsmate-archive-plan.csv" })
            throw IOException("${d.path} already has other things in it (${existing.take(3).joinToString { it.name }}). Choose an empty or new folder, for example ${File(d, "Star Archive").path}.")
        val sets = sessions.filter { it.kind == SessionKind.ASTRO && it.lightFrames.isNotEmpty() }
        sets.forEach { identifyScope(it) }
        val aliases = io { app.fitsmate.core.ArchivePlan.parseAliases(runCatching { targetNamesFile.readText() }.getOrDefault("")) }
        val plan = withContext(Dispatchers.Default) {
            app.fitsmate.core.ArchivePlan.plan(sessions, aliases) { app.fitsmate.core.ArchivePlan.scopeFolder(scopes[it.path]) }
        }
        val sameDrive = io { runCatching { java.nio.file.Files.getFileStore(root.toPath()) == java.nio.file.Files.getFileStore((d.takeIf { it.exists() } ?: d.parentFile).toPath()) }.getOrDefault(false) }
        val examples = plan.items.filter { it.folders.lastOrNull() == "lights" }.groupBy { it.target.lowercase() }.values.take(6).map { items ->
            val i = items.first()
            c.fileOf(i.source.path).absolutePath to File(d, i.relativePath.replace('/', File.separatorChar)).path
        }
        prefs.setProperty("archiveDest", d.path); savePrefs()
        archiveDest = null
        archiveJob = ArchiveJob(root, d, examples, plan, link = sameDrive)
    }

    fun setArchiveLink(link: Boolean) { archiveJob = archiveJob?.takeIf { !it.running }?.copy(link = link) ?: archiveJob }

    fun cancelArchivePlan() { if (archiveJob?.running != true) { archiveJob = null; archiveDest = null } }

    /**
     * Fills the clean archive: each file is hard-linked (same drive, no extra space) or copied.
     * The old archive is only read. A file already there with the same size is left alone, so a
     * stopped run can be started again. Writes the plan as a CSV beside the new folders.
     */
    fun runArchive() {
        val job = archiveJob ?: return
        if (job.running) return
        val c = client as? FileScopeClient ?: return
        archiveJob = job.copy(running = true)
        scope.launch {
            var j = archiveJob!!
            withContext(Dispatchers.IO) {
                j.dest.mkdirs()
                runCatching {
                    File(j.dest, "fitsmate-archive-plan.csv").printWriter().use { w ->
                        w.println("source,archive,bytes")
                        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
                        for (i in j.plan.items) w.println(q(c.fileOf(i.source.path).path) + "," + q(i.relativePath) + "," + i.source.size)
                    }
                }
                for ((n, item) in j.plan.items.withIndex()) {
                    val src = c.fileOf(item.source.path).toPath()
                    val out = File(j.dest, item.relativePath.replace('/', File.separatorChar)).toPath()
                    try {
                        if (java.nio.file.Files.exists(out)) {
                            if (java.nio.file.Files.size(out) == item.source.size) j = j.copy(existed = j.existed + 1)
                            else throw IOException("${out.fileName} is already in the archive with a different size.")
                        } else {
                            java.nio.file.Files.createDirectories(out.parent)
                            val linked = j.link && runCatching { java.nio.file.Files.createLink(out, src) }.isSuccess
                            if (linked) j = j.copy(linked = j.linked + 1)
                            else {
                                java.nio.file.Files.copy(src, out, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
                                j = j.copy(copied = j.copied + 1)
                            }
                        }
                    } catch (e: Exception) {
                        j = j.copy(failed = j.failed + 1, firstProblem = j.firstProblem ?: "${item.source.name}: ${e.message ?: e}")
                    }
                    j = j.copy(done = n + 1)
                    if (n % 50 == 0 || n == j.plan.items.lastIndex) { val snap = j; withContext(Dispatchers.Main) { archiveJob = snap } }
                }
            }
            withContext(Dispatchers.IO) { runCatching { ensureObjectFolders(j.dest) } }
            archiveJob = j.copy(running = false, finished = true)
        }
    }

    /** Opens the finished archive in FitsMate, straight into the Library. */
    fun openArchive() {
        val d = archiveJob?.dest ?: return
        archiveJob = null
        openLibraryAt(d)
    }

    // ---- Workflow: ingest new subs, outputs, AstroWizard, thumbnails ----

    /** While set, the telescope screens copy ticked sessions straight into this archive. */
    var ingestInto by mutableStateOf<File?>(null)

    /** From the Library: connect a telescope (or open its USB folder) and file new subs into the archive. */
    fun startIngest() {
        val archive = libraryRoot ?: archiveSource ?: return
        if (stack.running || batchRunning) return
        ingestInto = archive
        disconnect()
        screen = Screen.Telescope
    }

    fun cancelIngest() { ingestInto = null }

    /**
     * Copies the ticked sessions into the archive as Object/Scope/Date/lights (darks beside them),
     * joining the archive's existing object folders. Stacks, failed subs and bad subs are skipped.
     */
    fun ingestSelected() {
        val dest = ingestInto ?: return
        val chosen = selectedSessions
        if (chosen.isEmpty()) return
        cancelFlag = false
        copyJob = CopyJob(destination = dest.path)
        scope.launch {
            try {
                val darks = if (includeDarks) chosen.associate { s -> s.path to listOfNotNull(runCatching { matchDark(s) }.getOrNull()?.dark) } else emptyMap()
                val scopeLabel = scopeName.trim().ifEmpty { defaultScopeName() }
                if (!isLocal) { prefs.setProperty("scopeName.$brand", scopeLabel); savePrefs() }
                chosen.forEach { identifyScope(it) }
                val aliases = io { app.fitsmate.core.ArchivePlan.parseAliases(runCatching { targetNamesFile.readText() }.getOrDefault("")) }
                val existing = io { dest.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("_") }.map { it.name } }
                // Scope folders the archive already uses, so "DWARF" from sub names joins "DwarfMini".
                val existingScopes = io { dest.listFiles().orEmpty().filter { it.isDirectory }.flatMap { d -> d.listFiles().orEmpty().filter { it.isDirectory }.map { it.name } }.distinct() }
                fun known(folder: String): String {
                    if (folder != "Dwarf") return folder
                    return existingScopes.filter { it.startsWith("Dwarf", ignoreCase = true) && !it.contains("mosaic", true) }.singleOrNull() ?: folder
                }
                val plan = app.fitsmate.core.ArchivePlan.plan(chosen, aliases, existing, darks) { s ->
                    if (isLocal) app.fitsmate.core.ArchivePlan.scopeFolder(scopes[s.path]).takeIf { it != "UnknownScope" }?.let(::known) ?: scopeLabel else scopeLabel
                }
                val copy = CopyPlan(plan.items.filter { it.source.path !in badFrames }.map { app.fitsmate.core.CopyItem(it.source, it.folders) })
                val result = withContext(Dispatchers.IO) {
                    lock.withLock {
                        val c = client ?: throw IOException("Not connected"); c.ensureAlive()
                        Copier(c).copy(copy, dest, emptySet(), { cancelFlag }) { p -> scope.launch { copyJob = copyJob?.copy(progress = p) } }
                    }
                }
                copyJob = copyJob?.copy(result = result)
            } catch (e: InterruptedException) {
                copyJob = copyJob?.copy(error = "Cancelled. Start again to carry on; files already copied are skipped.")
            } catch (e: Exception) {
                copyJob = copyJob?.copy(error = e.message ?: e.toString())
            }
        }
    }

    /** After an ingest: back to the archive's Library, which now includes the new nights. */
    fun finishIngest() {
        val dest = ingestInto ?: return
        ingestInto = null
        copyJob = null
        openLibraryAt(dest)
    }

    /** A stack FitsMate saved for an object. [subs] is from its name (`…_805x_…`). */
    data class StackOutput(val file: File, val subs: Int?, val savedAt: java.time.LocalDateTime) {
        val jpg: File get() = File(file.parentFile, file.name.substringBeforeLast('.') + ".jpg")
    }

    /** Stacks per object (Library object name), newest first. */
    var libraryOutputs by mutableStateOf<Map<String, List<StackOutput>>>(emptyMap())

    private val STACK_COUNT = Regex("""_(\d+)x_""")

    /** Looks for FitsMate_*.fits of each object in the stacks folder and in the archive's object folder. */
    private fun findOutputs(tree: List<app.fitsmate.core.LibraryTree.Target>): Map<String, List<StackOutput>> {
        val roots = listOfNotNull(batchOutput.takeIf { it.isNotBlank() }?.let(::File), libraryRoot ?: archiveSource)
        return tree.associate { t ->
            val folder = app.fitsmate.core.FolderScheme.clean(t.name)
            val files = roots.flatMap { r ->
                listOf(File(r, folder), File(r, t.name)).distinct().flatMap { o -> listOf(o) + app.fitsmate.core.STACKS_FOLDER_NAMES.map { File(o, it) } + File(o, app.fitsmate.core.STACKED_FOLDER) }
                    .filter { it.isDirectory }.distinctBy { it.canonicalPath }.flatMap { d ->
                    d.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("FitsMate_") && (it.name.endsWith(".fits", true) || it.name.endsWith(".fit", true)) }
                }
            }.distinctBy { it.absolutePath }
            t.name to files.map { f ->
                StackOutput(f, STACK_COUNT.find(f.name)?.groupValues?.get(1)?.toIntOrNull(),
                    java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(f.lastModified()), java.time.ZoneId.systemDefault()))
            }.sortedByDescending { it.savedAt }
        }
    }

    /** Why the newest stack of [t] is out of date, or null when it covers everything. */
    fun staleReason(t: app.fitsmate.core.LibraryTree.Target): String? {
        val latest = libraryOutputs[t.name]?.firstOrNull() ?: return null
        val newestNight = t.scopes.flatMap { it.nights }.mapNotNull { it.night }.maxOrNull()
        return when {
            newestNight != null && !newestNight.isBefore(latest.savedAt.toLocalDate()) -> "Subs from $newestNight are newer than this stack"
            latest.subs != null && t.subs > latest.subs -> "${t.subs - latest.subs} more subs than this stack"
            else -> null
        }
    }

    // AstroWizard: launched with the FITS as its argument (the same as dropping the file on the exe).
    var astroWizardExe by mutableStateOf(prefs.getProperty("astroWizardExe", ""))
        private set
    fun chooseAstroWizardExe(path: String) { astroWizardExe = path.trim(); prefs.setProperty("astroWizardExe", astroWizardExe); savePrefs() }

    /** The AstroWizard program to start: the path set, a folder holding it, or one found on this PC. */
    val astroWizardProgram: File? get() = findAstroWizard(astroWizardExe)

    /** Open a finished stack in AstroWizard straight away, when one object is stacked. */
    var openInAstroWizard by mutableStateOf(prefs.getProperty("openInAstroWizard", "true") == "true")
        private set
    fun chooseOpenInAstroWizard(on: Boolean) { openInAstroWizard = on; prefs.setProperty("openInAstroWizard", on.toString()); savePrefs() }

    /** Copies [fits] to the optional AstroWizard folder, which must be an existing folder (never a program's path). */
    private fun copyForAstroWizard(fits: File) {
        val dir = File(astroWizardFolder.ifBlank { return })
        if (!dir.isDirectory || dir.absoluteFile == fits.parentFile.absoluteFile) return
        runCatching { fits.copyTo(File(dir, fits.name), overwrite = true) }
    }

    /** Opens [fits] in AstroWizard. Also copies it to the AstroWizard folder when one is set. */
    fun sendToAstroWizard(fits: File) = task {
        val exe = io { copyForAstroWizard(fits); astroWizardProgram }
            ?: throw IOException("Couldn't find AstroWizard.exe" + (if (astroWizardExe.isNotBlank()) " at $astroWizardExe" else "") +
                ". In the Library, press Browse… next to AstroWizard and pick AstroWizard.exe (for example D:\\Astronomy\\Astro Wizard\\AstroWizard.exe).")
        val process = io {
            ProcessBuilder(exe.path, fits.absolutePath).directory(exe.parentFile)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        }
        notice = "Opening ${fits.name} in AstroWizard (${exe.name}). It can take a few seconds to appear."
        delay(3000)
        if (!process.isAlive && process.exitValue() != 0) error = "AstroWizard closed straight away (exit code ${process.exitValue()}). Try opening ${fits.path} from AstroWizard's own Load button."
    }

    // ---- Seti Astro Suite Pro (SASpro): run as its own program, for opening, plate solving and its workflows ----

    /** Where SASpro is: its folder (a source copy with .venv, or the release), its program, or blank to find it. */
    var sasProPath by mutableStateOf(prefs.getProperty("sasProPath", ""))
        private set
    /** SASpro as found from [sasProPath], or on this PC; null when it isn't there. */
    var sasPro by mutableStateOf(SasPro.find(sasProPath))
        private set
    fun chooseSasProPath(path: String) {
        sasProPath = path.trim(); prefs.setProperty("sasProPath", sasProPath); savePrefs()
        sasPro = SasPro.find(sasProPath)
    }

    /** Where RC Astro's command-line tools are: rc-astro.exe or its folder, or blank to find it. */
    var rcAstroPath by mutableStateOf(prefs.getProperty("rcAstroPath", ""))
        private set
    /** RC Astro's rc-astro as found from [rcAstroPath], or on this PC; null when it isn't there. */
    var rcAstro by mutableStateOf(RcAstro.find(rcAstroPath))
        private set
    fun chooseRcAstroPath(path: String) {
        rcAstroPath = path.trim(); prefs.setProperty("rcAstroPath", rcAstroPath); savePrefs()
        rcAstro = RcAstro.find(rcAstroPath)
    }

    // ---- Workflows you build (the Workflows page): tools from several programs joined by pipes ----

    private val pipesDir = File(home, "workflows")
    /** Your saved workflows, by name. They appear in the processing dropdowns beside SASpro's. */
    var pipes by mutableStateOf(Pipes.load(pipesDir))
        private set
    /** The workflow open on the Workflows page, with its unsaved changes; kept while you visit other pages. */
    var pipeDraft by mutableStateOf<Pipe?>(null)
    /** The box chosen on the Workflows page (its settings show on the right). */
    var pipeSelected by mutableStateOf<String?>(null)
    /** True when [pipeDraft] differs from what is saved. */
    val pipeDirty: Boolean get() = pipeDraft?.let { d -> pipes.firstOrNull { it.id == d.id } != d } ?: false

    fun savePipe(p: Pipe) {
        try { Pipes.save(pipesDir, p); pipes = Pipes.load(pipesDir); pipeDraft = p; notice = "Saved ${p.name}. It is in the SASpro workflow ▾ and Finish in SASpro ▾ menus, under My workflows." }
        catch (e: Exception) { error = "Could not save ${p.name}: ${e.message}" }
    }
    fun deletePipe(id: String) {
        Pipes.delete(pipesDir, id); pipes = Pipes.load(pipesDir)
        if (pipeDraft?.id == id) pipeDraft = pipes.firstOrNull()
        if (sasProAutoWorkflow == id) chooseSasProAutoWorkflow("")
    }
    fun pipeById(id: String): Pipe? = pipes.firstOrNull { it.id == id }

    /** Where Siril (siril-cli), GraXpert and StarNet2 are: a program or its folder, or blank to find it. */
    var sirilPath by mutableStateOf(prefs.getProperty("sirilPath", "")); private set
    var graxpertPath by mutableStateOf(prefs.getProperty("graxpertPath", "")); private set
    var starnetPath by mutableStateOf(prefs.getProperty("starnetPath", "")); private set
    var siril by mutableStateOf(Pipes.findSiril(sirilPath)); private set
    var graxpert by mutableStateOf(Pipes.findGraXpert(graxpertPath)); private set
    var starnet by mutableStateOf(Pipes.findStarNet(starnetPath)); private set
    fun chooseProgramPath(p: PipeProgram, path: String) {
        val v = path.trim()
        when (p) {
            PipeProgram.SASPRO -> chooseSasProPath(v)
            PipeProgram.RCASTRO -> chooseRcAstroPath(v)
            PipeProgram.SIRIL -> { sirilPath = v; prefs.setProperty("sirilPath", v); siril = Pipes.findSiril(v) }
            PipeProgram.GRAXPERT -> { graxpertPath = v; prefs.setProperty("graxpertPath", v); graxpert = Pipes.findGraXpert(v) }
            PipeProgram.STARNET -> { starnetPath = v; prefs.setProperty("starnetPath", v); starnet = Pipes.findStarNet(v) }
            PipeProgram.FITSMATE -> {}
        }
        savePrefs()
    }
    fun programPath(p: PipeProgram): String = when (p) {
        PipeProgram.SASPRO -> sasProPath; PipeProgram.RCASTRO -> rcAstroPath; PipeProgram.SIRIL -> sirilPath
        PipeProgram.GRAXPERT -> graxpertPath; PipeProgram.STARNET -> starnetPath; PipeProgram.FITSMATE -> ""
    }
    /** Where [p] was found on this PC, or null. */
    fun programFound(p: PipeProgram): File? = when (p) {
        PipeProgram.SASPRO -> sasPro?.home; PipeProgram.RCASTRO -> rcAstro?.exe; PipeProgram.SIRIL -> siril
        PipeProgram.GRAXPERT -> graxpert; PipeProgram.STARNET -> starnet; PipeProgram.FITSMATE -> null
    }
    val pipePrograms: PipePrograms get() = PipePrograms(sasPro, rcAstro, siril, graxpert, starnet)

    /** The program finished stacks open in: SASpro when it's on this PC, else AstroWizard. */
    val editorName: String get() = if (sasPro != null) "SASpro" else "AstroWizard"

    /** When FitsMate can't plate solve a new stack, ask SASpro to (Gaia, ASTAP, Astrometry.net, blind if need be). */
    var sasProSolve by mutableStateOf(prefs.getProperty("sasProSolve", "true") == "true")
        private set
    fun chooseSasProSolve(on: Boolean) { sasProSolve = on; prefs.setProperty("sasProSolve", on.toString()); savePrefs() }

    /** A SASpro workflow ([SasProWorkflows] id) to run on each new stack from the Library; blank: none. */
    var sasProAutoWorkflow by mutableStateOf(prefs.getProperty("sasProAutoWorkflow", ""))
        private set
    fun chooseSasProAutoWorkflow(id: String) { sasProAutoWorkflow = id; prefs.setProperty("sasProAutoWorkflow", id); savePrefs() }

    /** What SASpro is doing now, shown in the Library; null when idle. */
    private var sasProNow by mutableStateOf<String?>(null)
    var sasProWorking: String?
        get() = sasProNow
        set(v) {
            if (v != null && sasProNow == null) { sasProSince = System.currentTimeMillis(); sasProDone = 0; sasProTotal = 0 }
            sasProNow = v
            if (v == null) sasProObject = null
        }
    /** When the SASpro job began, and its steps done out of its steps, for the progress bar and clock. */
    var sasProSince by mutableStateOf(0L)
        private set
    /** The Library object SASpro is working on, for the progress bar on its tile. */
    var sasProObject by mutableStateOf<String?>(null)
    private fun sasProFor(f: File) {
        val path = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
        sasProObject = libraryTree.firstOrNull { t ->
            stacksOf(t).any { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) == path } ||
                t.finals.any { it.absoluteFile.parentFile == f.absoluteFile.parentFile }
        }?.name ?: libraryTree.firstOrNull { t -> f.absolutePath.replace('\\', '/').split('/').any { seg -> seg.equals(t.name, true) } }?.name
    }
    var sasProDone by mutableStateOf(0)
    var sasProTotal by mutableStateOf(0)
    val sasProCount: (Int, Int) -> Unit = { d, t -> sasProDone = d; sasProTotal = t }
    private val sasProLock = Mutex()
    private val sasProWork: File get() = File(System.getProperty("java.io.tmpdir"), "FitsMate-SASpro").apply { mkdirs() }

    /** Opens [fits] in SASpro when it's on this PC, else in AstroWizard. Also copies it to the processing folder when one is set. */
    fun sendToEditor(fits: File) {
        val sas = sasPro
        if (sas == null) { sendToAstroWizard(fits); return }
        task {
            val process = io { copyForAstroWizard(fits); sas.open(fits) }
            notice = "Opening ${fits.name} in SASpro. It can take a little while to start; an open SASpro gets it straight away."
            delay(4000)
            if (!process.isAlive && process.exitValue() != 0) error = "SASpro closed straight away (exit code ${process.exitValue()}). Try opening ${fits.path} from SASpro's File → Open."
        }
    }

    /** The Final folder beside the object folder a stack is in (`M 31/Stacked/x.fits` → `M 31/Final`), else the stack's own folder. */
    fun finalFolderFor(stack: File): File {
        val dir = stack.absoluteFile.parentFile
        if (dir.name.trim().lowercase() in app.fitsmate.core.STACKS_FOLDER_NAMES) return File(dir.parentFile, app.fitsmate.core.FINAL_FOLDER)
        val root = libraryRoot?.absoluteFile
        var d: File? = dir
        while (root != null && d != null && d.parentFile != null) {
            if (d.parentFile == root) return File(d, app.fitsmate.core.FINAL_FOLDER)
            d = d.parentFile
        }
        return dir
    }

    /**
     * Runs SASpro workflow [wf] on [stack] and saves the result in the object's Final folder as
     * `<stack>_SASpro_<workflow>.fits` and `.jpg`, with a log of each step beside them.
     */
    suspend fun finishInSasPro(stack: File, chosen: SasProWorkflows.Workflow, status: (String) -> Unit = {}): SasProWorkflows.Report {
        val (objectName, profile) = io { profileOf(stack) }
        val wf = tuned(chosen, profile.key, objectName)
        val sas = sasPro ?: throw IOException("SASpro isn't on this PC. In the Library, set the SASpro folder (for example D:\\Astronomy\\code\\setiastrosuitepro).")
        return sasProLock.withLock {
            try {
                val dir = finalFolderFor(stack)
                val base = stack.name.substringBeforeLast('.') + "_SASpro_" + wf.name.replace(Regex("[^A-Za-z0-9]+"), "")
                val out = File(dir, freeName(dir, "$base.fits"))
                val log = StringBuilder("SASpro workflow: ${wf.name} (from SASpro's ${wf.basedOn})\nStack: ${stack.path}\nFitsMate build ${BuildInfo.BUILD}\n\n${wf.settings()}\nRun\n")
                sasProFor(stack)
                sasProWorking = "${wf.name}: starting (${stack.name})"   // shows the progress bar and clock at once, even when every step is kept
                val report = io {
                    SasProWorkflows.run(sas, wf, stack, out, sasProWork, log = { synchronized(log) { log.append(it).append('\n') } },
                        count = sasProCount, progress = { step -> sasProWorking = "${wf.name}: $step (${stack.name})"; status("SASpro: $step") }, rc = rcAstro,
                        stepsDir = SasProWorkflows.stepsFolder(out), cacheDir = stepCache(out),
                        about = mapOf("profile" to profile.key, "profileWhy" to profile.why, "object" to (objectName ?: "")))
                }
                io {
                    SasProWorkflows.writeJpg(out, File(dir, out.name.substringBeforeLast('.') + ".jpg"))
                    log.append("\nDone: ${report.done.joinToString(", ")}\n")
                    if (report.skipped.isNotEmpty()) log.append("Skipped: ${report.skipped.joinToString("; ")}\n")
                    runCatching { File(dir, out.name.substringBeforeLast('.') + "_log.txt").writeText(log.toString()) }
                }
                refreshFinals()
                report
            } finally { sasProWorking = null }
        }
    }

    // ---- Training mode: several versions of one stack, the person picks the best ----

    class TrainingVersion(val variant: SasProWorkflows.Variant, val fits: File, val jpg: File, val grade: app.fitsmate.core.ResultGrade.Grade?)
    data class TrainingJob(val stack: File, val workflowId: String, val profile: String, val profileLabel: String, val objectName: String?,
                           val round: Int, val centre: Map<String, Map<String, Double>>, val versions: List<TrainingVersion> = emptyList(),
                           val running: Boolean = true, val error: String? = null, val picked: String? = null,
                           val allBad: String? = null, val spread: Double = 1.0)
    var training by mutableStateOf<TrainingJob?>(null)

    private fun trainingDir(stack: File) = File(File(finalFolderFor(stack), SasProWorkflows.PARTS_FOLDER), "Training_" + stack.name.substringBeforeLast('.').take(60))

    /** Training mode, from a button: round 1 on [stack] with workflow [chosen]. */
    fun startTraining(stack: File, chosen: SasProWorkflows.Workflow) = task {
        runCatching { train(stack, chosen.id, emptyMap(), 1) }.onFailure { e -> training = training?.copy(running = false, error = e.message ?: e.toString()) }
    }

    /**
     * Makes the versions of round [round] (see [SasProWorkflows.trainingVariants]) around [centre], the
     * slider values of the last pick. The steps before the stretch run once and are shared.
     */
    suspend fun train(stack: File, workflowId: String, centre: Map<String, Map<String, Double>>, round: Int, wider: Boolean = false) {
        val base = SasProWorkflows.byId(workflowId) ?: throw IOException("Unknown workflow $workflowId.")
        val sas = sasPro ?: throw IOException("SASpro isn't on this PC.")
        val (objectName, profile) = io { profileOf(stack) }
        val wf = tuned(base, profile.key, objectName).with(centre)
        val spread = if (wider) 2.0 else if (round <= 1) 1.0 else maxOf(0.25, 1.0 / round)
        val variants = SasProWorkflows.trainingVariants(wf, spread)
        training = TrainingJob(stack, workflowId, profile.key, profile.label, objectName, round, centre, spread = spread)
        sasProLock.withLock {
            try {
                val dir = trainingDir(stack).apply { io { deleteRecursively(); mkdirs() } }
                val cache = stepCache(File(dir, "training.fits"))
                val done = ArrayList<TrainingVersion>()
                for ((k, v) in variants.withIndex()) {
                    val out = File(dir, "Version ${v.name}.fits")
                    val run = wf.with(v.overrides)
                    sasProWorking = "Training, version ${v.name} of ${variants.size}: ${v.about}"
                    val rep = io {
                        SasProWorkflows.run(sas, run, stack, out, sasProWork, log = {}, rc = rcAstro, stepsDir = SasProWorkflows.stepsFolder(out), cacheDir = cache,
                            count = { d, t -> sasProDone = k * t + d; sasProTotal = variants.size * t },
                            progress = { step -> sasProWorking = "Training, version ${v.name} of ${variants.size}: $step" },
                            about = mapOf("profile" to profile.key, "profileWhy" to profile.why, "object" to (objectName ?: ""), "training" to v.about))
                    }
                    val jpg = File(dir, "Version ${v.name}.jpg")
                    io { SasProWorkflows.writeJpg(out, jpg) }
                    done += TrainingVersion(v, out, jpg, rep.grade)
                    training = training?.copy(versions = done.toList())
                }
                training = training?.copy(running = false)
            } finally { sasProWorking = null }
        }
    }

    /**
     * The person picked version [name]: it becomes the object's Final result (like a Finish), the pick is
     * kept in the ratings (picked = good, the others = passed over), and its sliders become the starting
     * values for this kind of object. Returns the new Final picture (JPG).
     */
    suspend fun pickTraining(name: String): File {
        val t = training ?: throw IOException("No training run.")
        val v = t.versions.firstOrNull { it.variant.name == name } ?: throw IOException("No version $name.")
        val wfName = SasProWorkflows.byId(t.workflowId)?.name ?: t.workflowId
        val dir = finalFolderFor(t.stack)
        val baseName = t.stack.name.substringBeforeLast('.') + "_SASpro_" + wfName.replace(Regex("[^A-Za-z0-9]+"), "")
        val jpg = io {
            val out = File(dir, freeName(dir, "$baseName.fits"))
            v.fits.copyTo(out, overwrite = true)
            val jpg = File(dir, out.name.substringBeforeLast('.') + ".jpg")
            v.jpg.copyTo(jpg, overwrite = true)
            SasProWorkflows.stepsFolder(v.fits).copyRecursively(SasProWorkflows.stepsFolder(out), overwrite = true)
            File(dir, out.name.substringBeforeLast('.') + "_log.txt").writeText("Training mode, round ${t.round}: picked version ${v.variant.name} (${v.variant.about}) of " +
                t.versions.joinToString { it.variant.name + " " + it.variant.about } + "\nStack: ${t.stack.path}\nFitsMate build ${BuildInfo.BUILD}\n\n" +
                SasProWorkflows.byId(t.workflowId)!!.let { tuned(it, t.profile, t.objectName).with(t.centre).with(v.variant.overrides).settings() } +
                (v.grade?.let { "\n" + it.lines().joinToString("\n") } ?: ""))
            jpg
        }
        refreshFinals(always = true)
        io {
            rateFinal(jpg, "good")
            for (o in t.versions) if (o !== v) runCatching {
                val line = org.json.JSONObject().put("time", java.time.Instant.now().toString()).put("picture", o.fits.path).put("object", t.objectName)
                    .put("profile", t.profile).put("workflow", t.workflowId).put("rating", "passed").put("training", o.variant.about)
                    .put("grade", o.grade?.let { SasProWorkflows.gradeJson(it) } ?: org.json.JSONObject.NULL)
                synchronized(this) { ratingsFile.appendText(line.toString() + "\n") }
            }
        }
        useAsDefaults(jpg)
        training = t.copy(picked = name)
        return jpg
    }

    /** Another round around the pick: its sliders are the new middle, and the versions are closer together. */
    fun trainAgain() = task {
        val t = training ?: return@task
        val v = t.versions.firstOrNull { it.variant.name == t.picked } ?: return@task
        val centre = HashMap<String, HashMap<String, Double>>()
        for (m in listOf(t.centre, v.variant.overrides)) for ((step, vals) in m) centre.getOrPut(step) { HashMap() }.putAll(vals)
        runCatching { train(t.stack, t.workflowId, centre, t.round + 1) }.onFailure { e -> training = training?.copy(running = false, error = e.message ?: e.toString()) }
    }

    /**
     * The person found none of the versions good: each is kept in the ratings as "bad" and no settings
     * are saved. Returns what to tell them: when FitsMate graded every version Poor too, the trouble is
     * most likely the stack itself (a mosaic's colour or seams, gradients), which no finishing fixes.
     */
    fun trainingAllBad(): String {
        val t = training ?: return ""
        val allPoor = t.versions.isNotEmpty() && t.versions.all { it.grade?.level == app.fitsmate.core.ResultGrade.Level.POOR }
        val issues = t.versions.flatMap { it.grade?.issues.orEmpty() }.filter { it.level == app.fitsmate.core.ResultGrade.Level.POOR }
            .groupingBy { it.key }.eachCount().filterValues { it == t.versions.size }.keys
        val note = if (allPoor) "FitsMate graded all ${t.versions.size} Poor too" +
            (if (issues.isNotEmpty()) " (" + issues.joinToString { mapOf("cast" to "colour cast", "colour" to "one colour takes over", "core" to "burnt core", "sky" to "sky too bright").getOrDefault(it, it) } + " in every one)" else "") +
            ", so the stack itself is the likely problem: no finishing setting fixes it. Mosaic (combined) stacks often do this. Try a single stack of ${t.objectName ?: "this object"}, or Try bolder versions."
        else "Nothing was saved. Try bolder versions makes 4 that are twice as far apart, or End training."
        runCatching {
            for (o in t.versions) {
                val line = org.json.JSONObject().put("time", java.time.Instant.now().toString()).put("picture", o.fits.path).put("object", t.objectName)
                    .put("profile", t.profile).put("workflow", t.workflowId).put("rating", "bad").put("training", o.variant.about).put("allBad", true)
                    .put("grade", o.grade?.let { SasProWorkflows.gradeJson(it) } ?: org.json.JSONObject.NULL)
                synchronized(this) { ratingsFile.appendText(line.toString() + "\n") }
            }
        }
        training = t.copy(allBad = note)
        return note
    }

    /** After All bad: 4 new versions around the same middle, twice as far apart as round 1. */
    fun trainWider() = task {
        val t = training ?: return@task
        runCatching { train(t.stack, t.workflowId, t.centre, t.round + 1, wider = true) }.onFailure { e -> training = training?.copy(running = false, error = e.message ?: e.toString()) }
    }

    /** Ends training and removes its versions (the picked one is already in Final). */
    fun endTraining() {
        val t = training ?: return
        training = null
        if (!t.running) runCatching { trainingDir(t.stack).deleteRecursively() }
    }

    // ---- Sliders on the step boxes: saved per workflow, they become its defaults ----

    /** The slider values saved for workflow (or look) [id]: step label → slider key → value. */
    fun knobValues(id: String): Map<String, Map<String, Double>> {
        val prefix = "sasknob.$id."
        val out = HashMap<String, HashMap<String, Double>>()
        for (k in prefs.stringPropertyNames().filter { it.startsWith(prefix) }) {
            val rest = k.removePrefix(prefix)
            val step = rest.substringBeforeLast('.'); val key = rest.substringAfterLast('.')
            prefs.getProperty(k).toDoubleOrNull()?.let { out.getOrPut(step) { HashMap() }[key] = it }
        }
        return out
    }
    fun saveKnobs(id: String, step: String, values: Map<String, Double>) {
        for ((k, v) in values) prefs.setProperty("sasknob.$id.$step.$k", v.toString())
        savePrefs()
    }
    /** Forgets the slider values of [id], back to FitsMate's own. */
    fun resetKnobs(id: String) { prefs.stringPropertyNames().filter { it.startsWith("sasknob.$id.") }.forEach { prefs.remove(it) }; savePrefs() }
    /**
     * Workflow [wf] with its sliders set for [profile] and [objectName]: FitsMate's values for that kind
     * of object, then the ones you saved for the kind, then any you saved for this object only.
     */
    fun tuned(wf: SasProWorkflows.Workflow, profile: String = "other", objectName: String? = null): SasProWorkflows.Workflow {
        val layers = listOf(SasProWorkflows.profileDefaults[profile].orEmpty(), knobValues("${wf.id}.$profile"),
            objectName?.let { knobValues("${wf.id}.obj-${objKey(it)}") }.orEmpty())
        val merged = HashMap<String, HashMap<String, Double>>()
        for (l in layers) for ((step, v) in l) merged.getOrPut(step) { HashMap() }.putAll(v)
        return wf.with(merged)
    }
    private fun objKey(name: String) = name.uppercase().replace(Regex("[^A-Z0-9]"), "")

    /** The object a stack (or picture) is of, by its folder in the archive or its OBJECT card, and the profile that goes with it. */
    fun profileOf(file: File): Pair<String?, SasProWorkflows.Profile> {
        val header = runCatching { file.inputStream().buffered().use { app.fitsmate.core.Fits.readHeader(it) } }.getOrNull()
        val folder = finalFolderFor(file).parentFile?.name
        val name = listOfNotNull(folder, header?.string("OBJECT")?.trim()).firstOrNull { app.fitsmate.core.sky.DeepSky.find(it) != null }
            ?: header?.string("OBJECT")?.trim()?.takeIf { it.isNotEmpty() } ?: folder
        val filter = header?.string("FILTER")?.trim()?.takeIf { it.isNotEmpty() } ?: Regex("_(LP|IRCUT|Duo|Dual)_", RegexOption.IGNORE_CASE).find(file.name)?.groupValues?.get(1)
        return name to SasProWorkflows.profileFor(name, filter)
    }

    /** Where the step outputs of [out]'s run are kept for re-running (the 4 newest runs are kept). */
    fun stepCache(out: File): File {
        val root = File(sasProWork, "steps-cache")
        root.listFiles().orEmpty().filter { it.isDirectory }.sortedByDescending { it.lastModified() }.drop(4).forEach { it.deleteRecursively() }
        return File(root, out.absolutePath.hashCode().toUInt().toString(16) + "_" + out.name.substringBeforeLast('.').take(40)).also { it.mkdirs(); it.setLastModified(System.currentTimeMillis()) }
    }

    /**
     * Saves slider [values] of [step] for the workflow that made Final picture [f], and runs that
     * workflow again on the same start file, writing over [f] (FITS, JPG, log, steps). Steps before
     * the first change reuse their kept output, so only the rest runs.
     */
    suspend fun rerunFinal(f: File, step: String, values: Map<String, Double>, onlyThisObject: Boolean = false): File {
        val out = finalFits(f) ?: throw IOException("${f.name} has no FITS beside it.")
        val meta = SasProWorkflows.readMeta(out) ?: throw IOException("${f.name} was made before FitsMate kept its steps: run Finish in SASpro again first.")
        if (meta.workflowId.startsWith("pipe-")) return rerunPipe(out, meta, step, values)
        val sas = sasPro ?: throw IOException("SASpro isn't on this PC.")
        val base = SasProWorkflows.anyWorkflow(meta.workflowId) ?: throw IOException("Unknown workflow ${meta.workflowId}.")
        if (!meta.input.isFile) throw IOException("The file it started from is gone: ${meta.input.path}")
        val profile = meta.profile ?: "other"
        saveKnobs(if (onlyThisObject && meta.objectName != null) "${base.id}.obj-${objKey(meta.objectName)}" else "${base.id}.$profile", step, values)
        val wf = tuned(base, profile, meta.objectName)
        return sasProLock.withLock {
            try {
                val dir = out.absoluteFile.parentFile
                val isLook = SasProWorkflows.adjustments.any { it.id == base.id }
                val log = StringBuilder("SASpro ${if (isLook) "look" else "workflow"}: ${wf.name} (from ${wf.basedOn})\nFrom: ${meta.input.path}\nFitsMate build ${BuildInfo.BUILD}\n" +
                    "Re-run after changing $step\n\n${wf.settings()}\nRun\n")
                sasProFor(out)
                sasProWorking = "${wf.name}: re-running from $step (${out.name})"   // shows the progress bar and clock at once, even when every step is kept
                val report = io {
                    SasProWorkflows.run(sas, wf, meta.input, out, sasProWork, log = { synchronized(log) { log.append(it).append('\n') } },
                        count = sasProCount, progress = { st -> sasProWorking = "${wf.name}: $st (${out.name})" }, rc = rcAstro, stepsDir = SasProWorkflows.stepsFolder(out),
                        earlier = if (isLook) SasProWorkflows.readSteps(meta.input) else emptyList(), cacheDir = stepCache(out),
                        about = mapOf("profile" to profile, "profileWhy" to (meta.profileWhy ?: ""), "object" to (meta.objectName ?: "")))
                }
                val jpg = File(dir, out.name.substringBeforeLast('.') + ".jpg")
                io {
                    SasProWorkflows.writeJpg(out, jpg)
                    log.append("\nDone: ${report.done.joinToString(", ")}\n")
                    if (report.skipped.isNotEmpty()) log.append("Skipped: ${report.skipped.joinToString("; ")}\n")
                    runCatching { File(dir, out.name.substringBeforeLast('.') + "_log.txt").writeText(log.toString()) }
                }
                thumbnails.clear()
                refreshFinals(always = true)
                jpg
            } finally { sasProWorking = null }
        }
    }

    /** The FITS of a Final picture: itself, or the FITS of the same name beside it (a SASpro result's JPG). Null when there is none. */
    /** FitsMate's grade of Final picture [f] (graded now if it was made before grading), or null when it has no steps file. */
    fun finalGrade(f: File): org.json.JSONObject? = finalFits(f)?.let { SasProWorkflows.gradeNow(it) }
    fun finalRating(f: File): String? = finalFits(f)?.let { SasProWorkflows.readRating(it) }

    /** Every grade the person gave, with FitsMate's grade and the settings used: what FitsMate learns from. */
    val ratingsFile: File get() = File(home, "ratings.jsonl")

    /**
     * Keeps the person's grade of [f] ([rating]: good, ok or poor) in its steps file and adds a line to
     * [ratingsFile] with the object, profile, every slider value and FitsMate's own grade.
     */
    fun rateFinal(f: File, rating: String) {
        require(rating in setOf("good", "ok", "poor")) { "Grade good, ok or poor." }
        val fits = finalFits(f) ?: throw IOException("${f.name} has no FITS beside it, so it can't be graded.")
        if (!File(SasProWorkflows.stepsFolder(fits), SasProWorkflows.STEPS_JSON).isFile) throw IOException("${f.name} wasn't made by Finish in SASpro, so there are no settings to learn from.")
        SasProWorkflows.writeRating(fits, rating)
        val meta = SasProWorkflows.readMeta(fits)
        val settings = org.json.JSONObject()
        for (st in SasProWorkflows.readSteps(fits)) if (st.sliders.isNotEmpty()) settings.put(st.step ?: st.label, org.json.JSONObject(st.sliders.associate { it.key to it.value }))
        val line = org.json.JSONObject().put("time", java.time.Instant.now().toString()).put("picture", fits.path).put("object", meta?.objectName)
            .put("profile", meta?.profile).put("workflow", meta?.workflowId).put("rating", rating)
            .put("grade", SasProWorkflows.gradeNow(fits) ?: org.json.JSONObject.NULL).put("settings", settings)
        synchronized(this) { ratingsFile.appendText(line.toString() + "\n") }
    }

    /** How the person's grades compare with FitsMate's: "12 graded: 7 Good, 3 OK, 2 Poor. FitsMate agreed on 10." */
    fun ratingSummary(): String? {
        val lines = runCatching { ratingsFile.readLines() }.getOrNull()?.mapNotNull { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return null
        // The latest grade of each picture counts.
        val last = lines.associateBy { it.optString("picture") }.values
        if (last.isEmpty()) return null
        val n = last.groupingBy { it.optString("rating") }.eachCount()
        val agree = last.count { j -> val mine = j.optJSONObject("grade")?.optString("level"); val yours = j.optString("rating")
            mine != null && (mine == yours || (mine == "check" && yours == "ok")) }
        return "${last.size} graded by you: ${n["good"] ?: 0} Good, ${n["ok"] ?: 0} OK, ${n["poor"] ?: 0} Poor. FitsMate's grade agreed on $agree."
    }

    /** Makes the slider values [f] was made with the starting values for its kind of object (its profile). Returns the profile's name. */
    fun useAsDefaults(f: File): String {
        val fits = finalFits(f) ?: throw IOException("${f.name} has no FITS beside it.")
        val meta = SasProWorkflows.readMeta(fits) ?: throw IOException("${f.name} has no saved settings.")
        if (meta.workflowId.startsWith("pipe-")) throw IOException("Pictures from your own workflows keep their settings in the workflow.")
        val profile = meta.profile ?: "other"
        for (st in SasProWorkflows.readSteps(fits)) {
            val step = st.step ?: continue
            if (st.sliders.isNotEmpty()) saveKnobs("${meta.workflowId}.$profile", step, st.sliders.associate { it.key to it.value })
        }
        return SasProWorkflows.profileLabels[profile] ?: profile
    }

    fun finalFits(f: File): File? {
        if (f.extension.lowercase() in setOf("fits", "fit", "fts")) return f
        val base = f.name.substringBeforeLast('.')
        return listOf("fits", "fit", "fts").map { File(f.absoluteFile.parentFile, "$base.$it") }.firstOrNull { it.isFile }
    }

    /**
     * Runs the look [adj] (Make it pop, warmer, cooler) on Final picture [f] with SASpro and saves a
     * new picture beside it (`<name>_<look>.fits` and `.jpg`, with a log). Its steps are [f]'s
     * steps followed by the look's. Returns the new picture's JPG.
     */
    suspend fun adjustFinal(f: File, chosen: SasProWorkflows.Workflow): File {
        val parent = finalFits(f)?.let { SasProWorkflows.readMeta(it) }
        val adj = tuned(chosen, parent?.profile ?: "other", parent?.objectName)
        val sas = sasPro ?: throw IOException("SASpro isn't on this PC.")
        val src = finalFits(f) ?: throw IOException("${f.name} has no FITS beside it, so SASpro can't adjust it. Make it with Finish in SASpro first.")
        return sasProLock.withLock {
            try {
                val dir = src.absoluteFile.parentFile
                val out = File(dir, freeName(dir, src.name.substringBeforeLast('.') + "_" + adj.id + ".fits"))
                val log = StringBuilder("SASpro look: ${adj.name} (${adj.basedOn})\nPicture: ${src.path}\nFitsMate build ${BuildInfo.BUILD}\n\n${adj.settings()}\nRun\n")
                sasProFor(f)
                sasProWorking = "${adj.name}: starting (${f.name})"   // shows the progress bar and clock at once, even when every step is kept
                val report = io {
                    SasProWorkflows.run(sas, adj, src, out, sasProWork, log = { synchronized(log) { log.append(it).append('\n') } },
                        count = sasProCount, progress = { step -> sasProWorking = "${adj.name}: $step (${f.name})" }, stepsDir = SasProWorkflows.stepsFolder(out),
                        earlier = SasProWorkflows.readSteps(src), cacheDir = stepCache(out),
                        about = mapOf("profile" to (parent?.profile ?: "other"), "profileWhy" to (parent?.profileWhy ?: ""), "object" to (parent?.objectName ?: "")))
                }
                val jpg = File(dir, out.name.substringBeforeLast('.') + ".jpg")
                io {
                    SasProWorkflows.writeJpg(out, jpg)
                    log.append("\nDone: ${report.done.joinToString(", ")}\n")
                    if (report.skipped.isNotEmpty()) log.append("Skipped: ${report.skipped.joinToString("; ")}\n")
                    runCatching { File(dir, out.name.substringBeforeLast('.') + "_log.txt").writeText(log.toString()) }
                }
                thumbnails.clear()
                refreshFinals(always = true)
                jpg
            } finally { sasProWorking = null }
        }
    }

    /** [finishInSasPro] from a button: the result is reported in a notice. */
    fun finishInSasProNow(stack: File, wf: SasProWorkflows.Workflow) = task {
        notice = "SASpro is running ${wf.name} on ${stack.name}. Each step starts SASpro afresh, so allow a few minutes."
        val r = finishInSasPro(stack, wf)
        notice = "SASpro finished ${wf.name}. Your picture: ${r.output.path} (and .jpg)" +
            (if (r.extra.isNotEmpty()) "\nStarless and stars-only images, for your own editing: ${r.extra.first().parentFile.path}" else "") +
            (if (r.skipped.isNotEmpty()) "\nSkipped: " + r.skipped.joinToString("; ") else "") +
            (r.grade?.let { "\nFitsMate's grade: " + it.summary() + ". Give yours in the Final window." } ?: "")
    }

    // ---- Running a workflow you built ----

    /**
     * Runs your workflow [pipe] on [stack] and saves the result in the object's Final folder as
     * `<stack>_<workflow>.fits` and `.jpg`, with a log and each step's picture, as SASpro's workflows do.
     */
    suspend fun runPipe(stack: File, pipe: Pipe, status: (String) -> Unit = {}): SasProWorkflows.Report = sasProLock.withLock {
        val dir = finalFolderFor(stack)
        val base = stack.name.substringBeforeLast('.') + "_" + pipe.name.replace(Regex("[^A-Za-z0-9]+"), "")
        val out = File(dir, freeName(dir, "$base.fits"))
        pipeRun(pipe, stack, out, "Workflow: ${pipe.name} (built on FitsMate's Workflows page)\nStack: ${stack.path}", status)
    }

    private suspend fun pipeRun(pipe: Pipe, input: File, out: File, head: String, status: (String) -> Unit = {}): SasProWorkflows.Report {
        try {
            val progs = pipePrograms
            val settings = (Pipes.order(pipe) ?: emptyList()).mapNotNull { n -> Pipes.tool(n.tool)?.takeIf { n.tool != Pipes.STACK && n.tool != Pipes.FINAL }?.let { t ->
                val ps = Pipes.params(t, progs.rc)
                "  " + Pipes.describe(t, ps.associate { it.key to (n.values[it.key] ?: it.default) }, ps) + (if (!n.enabled) " (turned off)" else "")
            } }.joinToString("\n")
            val log = StringBuilder("$head\nFitsMate build ${BuildInfo.BUILD}\n\nSettings\n$settings\n\nRun\n")
            sasProFor(input); sasProWorking = "${pipe.name}: starting (${input.name})"
            val report = io {
                Pipes.run(pipe, progs, input, out, sasProWork, log = { synchronized(log) { log.append(it).append('\n') } },
                    progress = { step -> sasProWorking = "${pipe.name}: $step (${input.name})"; status(step) },
                    stepsDir = SasProWorkflows.stepsFolder(out), cacheDir = stepCache(out), count = sasProCount)
            }
            io {
                SasProWorkflows.writeJpg(out, File(out.absoluteFile.parentFile, out.name.substringBeforeLast('.') + ".jpg"))
                log.append("\nDone: ${report.done.joinToString(", ")}\n")
                if (report.skipped.isNotEmpty()) log.append("Skipped: ${report.skipped.joinToString("; ")}\n")
                runCatching { File(out.absoluteFile.parentFile, out.name.substringBeforeLast('.') + "_log.txt").writeText(log.toString()) }
            }
            thumbnails.clear()
            refreshFinals(always = true)
            return report
        } finally { sasProWorking = null }
    }

    /** A slider moved on a step of a picture your workflow made: the box's setting is saved in the workflow, and it runs again from that box. */
    private suspend fun rerunPipe(out: File, meta: SasProWorkflows.StepsMeta, step: String, values: Map<String, Double>): File {
        val pipe = pipeById(meta.workflowId) ?: throw IOException("The workflow ${meta.workflowName} is no longer saved, so it can't run again.")
        val node = pipe.node(step) ?: throw IOException("That box is no longer in ${pipe.name}.")
        if (!meta.input.isFile) throw IOException("The file it started from is gone: ${meta.input.path}")
        val changed = pipe.copy(nodes = pipe.nodes.map { if (it.id == node.id) it.copy(values = it.values + values) else it })
        Pipes.save(pipesDir, changed); pipes = Pipes.load(pipesDir)
        if (pipeDraft?.id == changed.id) pipeDraft = changed
        val label = Pipes.tool(node.tool)?.label ?: step
        sasProLock.withLock { pipeRun(changed, meta.input, out, "Workflow: ${changed.name} (built on FitsMate's Workflows page)\nFrom: ${meta.input.path}\nRe-run after changing $label") }
        return File(out.absoluteFile.parentFile, out.name.substringBeforeLast('.') + ".jpg")
    }

    /** [runPipe] from a button: the result is reported in a notice. */
    fun runPipeNow(stack: File, pipe: Pipe) = task {
        notice = "Running your workflow ${pipe.name} on ${stack.name}. Each box starts its program afresh, so allow a few minutes."
        val r = runPipe(stack, pipe)
        notice = "Finished ${pipe.name}. Your picture: ${r.output.path} (and .jpg)" + (if (r.skipped.isNotEmpty()) "\nSkipped: " + r.skipped.joinToString("; ") else "")
    }

    /** Runs workflow [id] (SASpro's or yours) on [stack] from a button. False when there is no such workflow. */
    fun finishWithNow(stack: File, id: String): Boolean {
        SasProWorkflows.byId(id)?.let { finishInSasProNow(stack, it); return true }
        pipeById(id)?.let { runPipeNow(stack, it); return true }
        return false
    }

    /**
     * When FitsMate's own plate solve of a just-saved stack failed, SASpro tries. On success the
     * stack's FITS is written again with the WCS, so the Library, Guess from FITS and other apps see it.
     */
    private suspend fun sasProSolveStack(fits: File, r: app.fitsmate.core.stack.Stacker.Result): Boolean {
        val sas = sasPro ?: return false
        if (!sasProSolve || r.wcs != null) return false
        logLine("Plate solving with SASpro, as FitsMate couldn't…")
        val solved = sasProLock.withLock {
            sasProWorking = "Plate solving ${fits.name}"
            try { io { sas.solve(fits, sasProWork) { logLine(it) } } } finally { sasProWorking = null }
        } ?: return false
        if (solved.width != r.width || solved.height != r.height) { logLine("SASpro solved a ${solved.width}×${solved.height} image, not this ${r.width}×${r.height} stack: not used."); return false }
        io { fits.outputStream().buffered().use { r.copy(wcs = solved.wcs).writeFits(it) } }
        logLine("Plate solved by SASpro: ${solved.describe()}")
        return true
    }

    // ---- Star Archive server: the phone (or any browser) uploads subs and stacks over the network ----

    /** Serve the archive on the network. Remembered, so the server starts with FitsMate. */
    /** Stack the nights the phone uploads once the server has filed them into the archive. */
    var stackUploads by mutableStateOf(prefs.getProperty("server.stackUploads", "true") == "true")
        private set
    fun chooseStackUploads(on: Boolean) { stackUploads = on; prefs.setProperty("server.stackUploads", on.toString()); savePrefs() }
    /** The photographer's own signature, a PNG uploaded from the phone or put here by hand. */
    val signatureImageFile: File get() = File(home, "signature.png")
    /** An observatory or company logo, shown beside the signature (its colours kept). */
    val logoImageFile: File get() = File(home, "logo.png")

    /** Which details go in the info box, and the observing place, as last chosen. */
    var cardFields: Set<String>
        get() = prefs.getProperty("card.fields")?.split(',')?.filter { it.isNotBlank() }?.toSet() ?: app.fitsmate.core.PictureInfo.DEFAULT_ON
        set(v) { prefs.setProperty("card.fields", v.joinToString(",")); savePrefs() }
    /** What Sign & info starts with: signature on, typed or picture, logo, info box. */
    fun cardFlag(name: String, default: Boolean) = prefs.getProperty("card.$name", default.toString()) == "true"
    fun setCardFlag(name: String, on: Boolean) { prefs.setProperty("card.$name", on.toString()); savePrefs() }
    var cardLocation: String
        get() = prefs.getProperty("card.location", "")
        set(v) { prefs.setProperty("card.location", v); savePrefs() }

    /** The photographer's signature for Final pictures, as last typed. */
    var signature: String
        get() = prefs.getProperty("signature", "")
        set(v) { prefs.setProperty("signature", v); savePrefs() }
    var serverOn by mutableStateOf(prefs.getProperty("server.on", "false") == "true")
        private set
    var serverPort by mutableStateOf(prefs.getProperty("server.port", "${ArchiveServer.DEFAULT_PORT}").toIntOrNull() ?: ArchiveServer.DEFAULT_PORT)
        private set
    /** The address to listen on: empty for every network, else one of this PC's (e.g. its Tailscale 100.x address). */
    var serverBind by mutableStateOf(prefs.getProperty("server.bind", ""))
        private set
    /** The pass code the phone and browsers must give. Made once, changeable. */
    var serverKey by mutableStateOf(prefs.getProperty("server.key")?.takeIf { it.length >= 6 } ?: ArchiveServer.newKey().also { prefs.setProperty("server.key", it); savePrefs() })
        private set
    /** "Running at …" or why it could not start. */
    var serverStatus by mutableStateOf<String?>(null)
    /** Uploads and filing, for the window. */
    var serverActivity by mutableStateOf<String?>(null)
    val server = ArchiveServer(this)

    /** The archive the server files uploads into and stacks from. */
    val serverArchive: File? get() = libraryRoot

    fun setServer(on: Boolean, port: Int = serverPort, bind: String = serverBind) {
        serverOn = on; serverPort = port; serverBind = bind.trim()
        prefs.setProperty("server.on", on.toString()); prefs.setProperty("server.port", port.toString()); prefs.setProperty("server.bind", serverBind); savePrefs()
        restartServer()
    }

    /** What Sign & info starts with for Final picture [f]: the info box lines from the object's newest stack, and which parts are ticked. */
    class CardStart(val lines: List<String>, val signed: Boolean, val sigImage: Boolean, val logo: Boolean, val info: Boolean, val stack: String?)

    fun cardStart(f: File): CardStart {
        val t = libraryTree.firstOrNull { t -> t.finals.any { it.absolutePath == f.absolutePath } }
            ?: app.fitsmate.core.LibraryTree.Target(f.absoluteFile.parentFile?.parentFile?.name ?: f.nameWithoutExtension, emptyList())
        val stackFile = libraryOutputs[t.name]?.firstOrNull()?.file ?: t.stacks.firstOrNull()?.file
        val header = stackFile?.takeIf { it.isFile }?.let { s -> runCatching { s.inputStream().buffered().use { app.fitsmate.core.Fits.readHeader(it) } }.getOrNull() }
        val fields = app.fitsmate.core.PictureInfo.fields(t, header, cardLocation, cardFields)
        return CardStart(app.fitsmate.core.PictureInfo.compose(fields), cardFlag("signed", true), cardFlag("sigImage", false) && signatureImageFile.isFile,
            cardFlag("logo", false) && logoImageFile.isFile, cardFlag("info", true), stackFile?.name)
    }

    /**
     * Makes the signed and/or info version of Final picture [f] (a new file beside it; the picture
     * itself is untouched) and makes it the object's picture. Runs off the main thread.
     */
    fun makeSignedVersion(f: File, signed: Boolean, signatureText: String, useSignatureImage: Boolean, logo: Boolean, info: Boolean, lines: List<String>): File {
        if (f.extension.lowercase() in setOf("fit", "fits", "fts")) throw IOException("Sign a JPG, PNG or TIFF of the picture, not the FITS file.")
        val useImage = signed && useSignatureImage
        val sigImage = if (useImage) runCatching { javax.imageio.ImageIO.read(signatureImageFile) }.getOrNull()
            ?: throw IOException("Upload your signature picture first.") else null
        val logoImg = if (logo) runCatching { javax.imageio.ImageIO.read(logoImageFile) }.getOrNull()
            ?: throw IOException("Upload your logo first.") else null
        val sig = signatureText.trim().takeIf { !useImage && signed && it.isNotEmpty() }
        val infoLines = if (info) lines.map { it.trim() }.filter { it.isNotEmpty() }.take(8) else emptyList()
        if (sig == null && sigImage == null && logoImg == null && infoLines.isEmpty()) throw IOException("Tick the signature, the logo or the info box.")
        val img = runCatching { javax.imageio.ImageIO.read(f) }.getOrNull() ?: throw IOException("Can't read ${f.name} as a picture")
        val out = FinalCard.target(f, sig != null || sigImage != null || logoImg != null, infoLines.isNotEmpty())
        FinalCard.writeJpeg(FinalCard.render(img, infoLines, sig, sigImage, logoImg), out)
        return out
    }

    /** After a signed version is saved: list it, and make it the object's picture (the signed one is the finished one). */
    suspend fun useSignedVersion(out: File) {
        refreshFinals(always = true)
        libraryTree.firstOrNull { t -> t.finals.any { it.absolutePath == out.absolutePath } }?.let { t -> chooseThumbnail(t, t.finals.first { it.absolutePath == out.absolutePath }) }
    }

    /**
     * Opens Picture settings (signature, logo, info box) on the Star Archive page in the browser,
     * starting the server first if it is off. The pass code in the link logs the browser in.
     */
    fun openPictureSettings() = openStarArchivePage("#settings")

    /** The Star Archive web page in the browser (starting the server if it is off), with its viewer's Sign & info. */
    fun openStarArchivePage(hash: String = "") {
        if (!serverOn) setServer(true)
        val host = serverBind.ifEmpty { "localhost" }.let { if (it == "0.0.0.0") "localhost" else it }
        browse("http://$host:$serverPort/?key=" + java.net.URLEncoder.encode(serverKey, "UTF-8") + hash)
    }

    fun newServerKey() { serverKey = ArchiveServer.newKey(); prefs.setProperty("server.key", serverKey); savePrefs() }

    private var serverRetry: Job? = null

    fun restartServer() {
        serverRetry?.cancel(); serverRetry = null
        server.stop()
        serverStatus = null
        if (!serverOn) return
        serverStatus = try { server.start(serverBind, serverPort); "Running on port $serverPort" } catch (e: Exception) {
            if (serverBind.isNotBlank() && e is java.net.BindException && serverAddresses().none { it.first == serverBind }) {
                // Set to one address (e.g. Tailscale's 100.x) that isn't up yet, as after a restart or an update
                // when FitsMate opens before Tailscale: keep trying, so the phone can reach it once it is.
                val bind = serverBind; val port = serverPort
                serverRetry = scope.launch {
                    while (serverOn && serverBind == bind && serverPort == port) {
                        delay(10_000)
                        if (serverOn && serverBind == bind && serverPort == port && runCatching { server.start(bind, port) }.isSuccess) {
                            serverStatus = "Running on $bind, port $port"; break
                        }
                    }
                }
                "Waiting for $bind to come up (is Tailscale on?). Retrying every 10 seconds; or choose All networks."
            } else "Could not start on port $serverPort: ${e.message ?: e}. Another program may be using it; try another port."
        }
    }

    /** This PC's addresses the phone can use, Tailscale (100.x) marked. */
    fun serverAddresses(): List<Pair<String, String>> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { ni ->
            ni.inetAddresses.toList().filterIsInstance<Inet4Address>().map { a ->
                val ip = a.hostAddress
                val tail = ip.startsWith("100.") && (ip.split('.').getOrNull(1)?.toIntOrNull() ?: 0) in 64..127
                ip to (if (tail) "Tailscale" else ni.displayName ?: ni.name)
            }
        }.distinctBy { it.first }
    }.getOrDefault(emptyList())

    /** Reloads the archive's Library (after uploads were filed), unless a stack or copy is running. */
    fun reloadLibraryForServer(): Boolean {
        val root = libraryRoot ?: return false
        if (batchRunning || stack.running || copyJob != null || archiveJob?.running == true) return false
        openLibraryAt(root)
        return true
    }

    /** The Library's nights whose subs are in [folders] ("Object/Scope/Date", relative to the archive). */
    fun libraryIdsUnder(folders: Collection<String>): Set<String> {
        val keys = folders.map { it.trim('/').lowercase() }.filter { it.isNotEmpty() }
        return libraryTree.flatMap { t -> t.scopes.flatMap { s -> s.nights.filter { n ->
            n.sets.any { set -> val p = set.path.trim('/').lowercase(); keys.any { k -> p == k || p.startsWith("$k/") } }
        }.map { n -> libraryId(t, s, n) } } }.toSet()
    }

    /** Stacks [ids] (Library tick ids) as the window's Stack selected does. False when a stack is already running. */
    /** Stacks one object from its card's Stacks step, staying on the Library: its bar shows how far it is. */
    fun stackObject(ids: Set<String>, comet: Boolean = false): Boolean = stackForServer(ids, comet, showBatch = false)

    fun stackForServer(ids: Set<String>, comet: Boolean = false, showBatch: Boolean = true): Boolean {
        if (batchRunning || stack.running) return false
        val valid = libraryTree.flatMap { t -> t.scopes.flatMap { s -> s.nights.map { libraryId(t, s, it) } } + t.stacks.map { libraryStackId(t, it) } }.toSet()
        librarySelected = ids.filter { it in valid }.toSet()
        if (librarySelection().isEmpty()) return false
        stackLibrarySelection(comet, showBatch)
        return true
    }

    init { if (serverOn) restartServer() }

    // ---- Start with Windows ----

    /** Only offered in the Windows app (installed or unzipped), not in a development run. */
    val canStartWithWindows get() = Autostart.available

    /** Open FitsMate (minimized, with the Star Archive server) when you sign in to Windows. On unless turned off. */
    var startWithWindows by mutableStateOf(prefs.getProperty("startWithWindows", "true") == "true")
        private set

    fun chooseStartWithWindows(on: Boolean) {
        startWithWindows = on; prefs.setProperty("startWithWindows", on.toString()); savePrefs()
        applyStartWithWindows(report = true)
    }

    /** Keeps the Run key in step with the setting and with where this FitsMate.exe is now (after an update or a move). */
    private fun applyStartWithWindows(report: Boolean) {
        if (!Autostart.available) return
        val on = startWithWindows
        scope.launch {
            val failed = withContext(Dispatchers.IO) { runCatching { Autostart.set(on) }.exceptionOrNull() }
            if (failed != null && report) error = "Could not ${if (on) "add FitsMate to" else "take FitsMate out of"} Windows startup: ${failed.message ?: failed}"
        }
    }

    init { applyStartWithWindows(report = false) }

    // ---- Profile: the astronomer behind the pictures ----

    private val profileFile = File(home, "profile.json")
    /** Your profile, as last saved. */
    var profile by mutableStateOf(Profile.load(profileFile))
        private set
    /** Your photo for the profile and the gallery, a square JPG kept beside the settings. */
    val profilePhotoFile: File get() = File(home, "profile-photo.jpg")
    /** Changes each time the photo is replaced, so the page shows the new one. */
    var profilePhotoStamp by mutableStateOf(profilePhotoFile.lastModified())
        private set

    fun saveProfile(p: Profile) {
        try { Profile.save(profileFile, p); profile = p }
        catch (e: Exception) { error = "Could not save your profile: ${e.message}" }
    }

    /** Uses picture [f] as your photo: cropped square and kept by FitsMate (the original isn't touched). */
    fun chooseProfilePhoto(f: File?) {
        if (f == null) { profilePhotoFile.delete(); profilePhotoStamp = 0L; return }
        task {
            io {
                val img = javax.imageio.ImageIO.read(f) ?: throw IOException("${f.name} isn't a picture FitsMate can read (use a JPG or PNG).")
                FinalCard.writeJpeg(Profile.squarePhoto(img), profilePhotoFile, 0.92f)
            }
            profilePhotoStamp = profilePhotoFile.lastModified()
        }
    }

    /** The telescopes in your Library, by name, for "Add my telescopes" on the Profile page. */
    fun libraryScopes(): List<app.fitsmate.core.ScopeIdentity.Scope> = libraryTree.flatMap { it.scopes }.filter { it.subs > 0 }
        .groupBy { it.name.trim().lowercase() }.values.map { g -> app.fitsmate.core.ScopeIdentity.Scope(g.first().kind, g.first().name.trim()) }
        .sortedBy { it.label.lowercase() }

    /** The observing site written in your newest stacks (SITELAT / SITELONG), for the map. Runs off the main thread. */
    suspend fun siteFromStacks(): Pair<Double, Double>? = io {
        libraryTree.flatMap { t -> (libraryOutputs[t.name]?.map { it.file } ?: emptyList()) + t.stacks.map { it.file } }
            .filter { it.isFile }.sortedByDescending { it.lastModified() }.take(40).firstNotNullOfOrNull { f ->
                runCatching { f.inputStream().buffered().use { app.fitsmate.core.Fits.readHeader(it) } }.getOrNull()?.let { h ->
                    val lat = h.double("SITELAT"); val lon = h.double("SITELONG")
                    if (lat != null && lon != null && (lat != 0.0 || lon != 0.0) && lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
                }
            }
    }

    // ---- Gallery: a web page of your Final pictures ----

    var galleryOptions by mutableStateOf(GalleryOptions(
        title = prefs.getProperty("gallery.title", ""), subtitle = prefs.getProperty("gallery.subtitle", ""),
        showInfo = prefs.getProperty("gallery.info", "true") == "true", showScopes = prefs.getProperty("gallery.scopes", "true") == "true",
        showProfile = prefs.getProperty("gallery.profile", "true") == "true", showMap = prefs.getProperty("gallery.map", "true") == "true",
        sign = prefs.getProperty("gallery.sign", "false") == "true",
    ))
        private set
    fun chooseGalleryOptions(o: GalleryOptions) {
        galleryOptions = o
        prefs.setProperty("gallery.title", o.title); prefs.setProperty("gallery.subtitle", o.subtitle)
        prefs.setProperty("gallery.info", o.showInfo.toString()); prefs.setProperty("gallery.scopes", o.showScopes.toString())
        prefs.setProperty("gallery.profile", o.showProfile.toString()); prefs.setProperty("gallery.map", o.showMap.toString())
        prefs.setProperty("gallery.sign", o.sign.toString()); savePrefs()
    }

    /** Where the gallery is written: chosen once, else a Gallery folder in the Library. */
    var galleryFolder by mutableStateOf(prefs.getProperty("gallery.folder")?.let(::File))
        private set
    fun chooseGalleryFolder(f: File) { galleryFolder = f; prefs.setProperty("gallery.folder", f.path); savePrefs() }
    val galleryOut: File? get() = galleryFolder ?: (libraryRoot ?: archiveSource)?.let { File(it, "Gallery") }

    /** Pictures left out of the gallery by hand, by path. */
    var galleryLeftOut by mutableStateOf(prefs.getProperty("gallery.leftOut", "").split('\n').filter { it.isNotBlank() }.toSet())
        private set
    fun setInGallery(f: File, on: Boolean) {
        galleryLeftOut = if (on) galleryLeftOut - f.path else galleryLeftOut + f.path
        prefs.setProperty("gallery.leftOut", galleryLeftOut.joinToString("\n")); savePrefs()
    }

    /** "Building…" while the gallery is made, with the picture it is on. */
    var galleryWorking by mutableStateOf<String?>(null)
        private set
    /** The gallery's index.html once it has been built in this run of FitsMate (or found from before). */
    var galleryIndex by mutableStateOf<File?>(null)
        private set

    /**
     * The picture each object shows in the gallery: the one chosen as its picture in the Library,
     * else its newest Final that a browser can show (not FITS).
     */
    fun galleryCandidates(): List<Pair<app.fitsmate.core.LibraryTree.Target, File>> = libraryTree.mapNotNull { t ->
        val ok = t.finals.filter { it.extension.lowercase() in setOf("jpg", "jpeg", "png", "tif", "tiff") }
        val pick = thumbnailChoice(t)?.takeIf { it in ok } ?: ok.firstOrNull()
        pick?.let { t to it }
    }.sortedByDescending { it.second.lastModified() }

    /** What the gallery says about picture [f] of [t]: its title, kind, telescopes and info box. */
    fun galleryPicture(t: app.fitsmate.core.LibraryTree.Target, f: File): GalleryPicture {
        val dsoType = app.fitsmate.core.sky.DeepSky.find(t.name)?.type?.let { app.fitsmate.core.PictureInfo.typeName(it) }
        val info = runCatching { cardStart(f).lines }.getOrDefault(app.fitsmate.core.PictureInfo.lines(t))
        return GalleryPicture(
            file = f, objectName = t.name, title = app.fitsmate.core.PictureInfo.title(t.name), type = dsoType,
            scopes = t.scopes.filter { it.subs > 0 }.map { app.fitsmate.core.ScopeIdentity.Scope(it.kind, it.name) }.distinctBy { it.label.lowercase() },
            info = info, integration = if (t.seconds > 0) app.fitsmate.core.LibraryTree.minutes(t.seconds) else null,
            seconds = t.seconds, nights = t.nights, newest = t.scopes.flatMap { it.nights }.mapNotNull { it.night }.maxOrNull(),
        )
    }

    /** Builds the gallery into [galleryOut] and opens it in the browser. */
    fun buildGallery(open: Boolean = true) {
        val out = galleryOut ?: run { error = "Open your Library first, or choose a folder for the gallery."; return }
        val picks = galleryCandidates().filter { it.second.path !in galleryLeftOut }
        task {
            galleryWorking = "Getting ready…"
            try {
                val sigOn = cardFlag("sigImage", false) && signatureImageFile.isFile
                val sigImg = if (sigOn) io { runCatching { javax.imageio.ImageIO.read(signatureImageFile) }.getOrNull() } else null
                val logoImg = if (logoImageFile.isFile) io { runCatching { javax.imageio.ImageIO.read(logoImageFile) }.getOrNull() } else null
                val pics = io { picks.map { (t, f) -> galleryPicture(t, f) } }
                val o = galleryOptions.copy(signature = signature)
                val r = io {
                    Gallery.build(out, pics, profile, profilePhotoFile.takeIf { it.isFile }, o, sigImg, logoImg.takeIf { o.sign }, cacheDir) { galleryWorking = it }
                }
                galleryIndex = r.index
                if (open) browse(r.index.toURI().toString())
                val mapNote = if (o.showProfile && o.showMap && profile.showMap && profile.hasLocation && !r.map) "\nThe map couldn't be fetched (no internet?): the gallery shows your place with a link to the map instead." else ""
                notice = "Gallery ready: ${r.pictures} pictures in ${out.path}. Open index.html in any browser, or copy the whole folder to a web host." +
                    (if (r.skipped.isNotEmpty()) "\nLeft out: " + r.skipped.joinToString("; ") else "") + mapNote
            } finally { galleryWorking = null }
        }
    }

    /** The gallery from an earlier build, if its page is there. */
    fun galleryBuilt(): File? = galleryIndex ?: galleryOut?.let { File(it, "index.html") }?.takeIf { it.isFile }

    // Thumbnails: the newest stack's JPG, else a stretched preview of a sub from the biggest night.
    val thumbnails = mutableStateMapOf<String, ImageBitmap?>()

    /** Pictures chosen by hand as objects' thumbnails, by object name; saved with the settings. */
    val thumbnailPicks = mutableStateMapOf<String, String>().apply {
        prefs.stringPropertyNames().filter { it.startsWith("thumbnail.") }.forEach { put(it.removePrefix("thumbnail."), prefs.getProperty(it)) }
    }

    /** The object whose Final pictures are shown to choose a thumbnail from. */
    var choosingThumbnail by mutableStateOf<app.fitsmate.core.LibraryTree.Target?>(null)

    /** The chosen picture of [t] while it is still in its Final folder. */
    fun thumbnailChoice(t: app.fitsmate.core.LibraryTree.Target): File? =
        thumbnailPicks[t.name]?.let { p -> t.finals.firstOrNull { it.path == p } }

    /** Uses [file] (one of [t]'s Final pictures) as its thumbnail; null goes back to the newest. */
    fun chooseThumbnail(t: app.fitsmate.core.LibraryTree.Target, file: File?) {
        if (file == null) { thumbnailPicks.remove(t.name); prefs.remove("thumbnail.${t.name}") }
        else { thumbnailPicks[t.name] = file.path; prefs.setProperty("thumbnail.${t.name}", file.path) }
        savePrefs()
        choosingThumbnail = null
    }

    /** Width and height of a picture or FITS file in its own pixels, without decoding it all. */
    suspend fun pictureSize(f: File): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        runCatching {
            if (f.extension.lowercase() in setOf("fit", "fits", "fts")) f.inputStream().buffered().use { Fits.readHeader(it) }.let { it.axis(1) to it.axis(2) }
            else javax.imageio.ImageIO.createImageInputStream(f).use { iis ->
                val r = javax.imageio.ImageIO.getImageReaders(iis).next()
                try { r.input = iis; r.getWidth(0) to r.getHeight(0) } finally { r.dispose() }
            }
        }.getOrNull()
    }

    /**
     * Saves part of a Final picture as a new picture beside it (`name_crop.ext`), from the
     * original pixels at full size; the original is not changed. FITS stays FITS (32-bit float).
     */
    suspend fun saveFinalCrop(src: File, crop: app.fitsmate.core.FinalCrop.Fractions): File = withContext(Dispatchers.IO) {
        val out = File(src.parentFile, app.fitsmate.core.FinalCrop.newName(src.parentFile, src.name))
        val ext = src.extension.lowercase()
        if (ext in setOf("fit", "fits", "fts")) {
            val im = src.inputStream().buffered(1 shl 16).use { Fits.readImage(it) }
            val (x, y, w, h) = app.fitsmate.core.FinalCrop.pixels(crop, im.width, im.height, bottomUp = true).toList()
            val planes = im.planes.map { p -> FloatArray(w * h).also { o -> for (r in 0 until h) System.arraycopy(p, (y + r) * im.width + x, o, r * w, w) } }
            val keep = listOf("OBJECT", "TELESCOP", "INSTRUME", "DATE-OBS", "EXPTIME", "STACKCNT", "BAYERPAT").mapNotNull { k -> im.header.string(k)?.let { v -> k to (if (v.toDoubleOrNull() != null) v else "'" + v.replace("'", "''") + "'") } }
            out.outputStream().buffered().use { app.fitsmate.core.stack.FitsWriter.write(it, w, h, planes, keep) }
        } else {
            val img = javax.imageio.ImageIO.read(src) ?: throw IOException("Can't read ${src.name}")
            val (x, y, w, h) = app.fitsmate.core.FinalCrop.pixels(crop, img.width, img.height).toList()
            val part = img.getSubimage(x, y, w, h)
            val format = when (ext) { "jpg", "jpeg" -> "jpg"; "tif", "tiff" -> "tif"; else -> "png" }
            if (format == "jpg") {
                // Rewrite at high quality; a JPEG can't hold an alpha channel.
                val rgb = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB).apply { createGraphics().apply { drawImage(part, 0, 0, null); dispose() } }
                val writer = javax.imageio.ImageIO.getImageWritersByFormatName("jpg").next()
                javax.imageio.ImageIO.createImageOutputStream(out).use { ios ->
                    writer.output = ios
                    val param = writer.defaultWriteParam.apply { compressionMode = javax.imageio.ImageWriteParam.MODE_EXPLICIT; compressionQuality = 0.95f }
                    writer.write(null, javax.imageio.IIOImage(rgb, null, null), param)
                    writer.dispose()
                }
            } else {
                val copy = java.awt.image.BufferedImage(img.colorModel, img.raster.createCompatibleWritableRaster(w, h), img.isAlphaPremultiplied, null)
                copy.data = part.data.createTranslatedChild(0, 0)
                if (!javax.imageio.ImageIO.write(copy, format, out)) throw IOException("Can't write a $format file here")
            }
        }
        out
    }

    /** [f] as a picture up to [maxSide] pixels, for looking at (not cached). */
    suspend fun fileImage(f: File, maxSide: Int = 1600): ImageBitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val img = if (f.extension.lowercase() !in setOf("fit", "fits", "fts")) javax.imageio.ImageIO.read(f)
            else f.inputStream().buffered(1 shl 16).use { Fits.readPreview(it, maxSide) }.let { p ->
                java.awt.image.BufferedImage(p.width, p.height, java.awt.image.BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, p.width, p.height, p.pixels, 0, p.width) }
            }
            val side = maxSide.toDouble() / maxOf(img.width, img.height)
            if (side >= 1.0) img.toComposeImageBitmap() else {
                val w = maxOf(1, (img.width * side).toInt()); val h = maxOf(1, (img.height * side).toInt())
                java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB).apply {
                    createGraphics().apply { setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR); drawImage(img, 0, 0, w, h, null); dispose() }
                }.toComposeImageBitmap()
            }
        }.getOrNull()
    }

    /** A small picture of any image or FITS file, cached by path and date. */
    suspend fun fileThumbnail(f: File): ImageBitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val key = MessageDigest.getInstance("SHA-1").digest("${f.absolutePath}|${f.lastModified()}".toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
            val cached = File(thumbDir, "$key.jpg")
            if (!cached.isFile) {
                val img = if (f.extension.lowercase() !in setOf("fit", "fits", "fts")) javax.imageio.ImageIO.read(f)
                else f.inputStream().buffered(1 shl 16).use { Fits.readPreview(it, 320) }.let { p ->
                    java.awt.image.BufferedImage(p.width, p.height, java.awt.image.BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, p.width, p.height, p.pixels, 0, p.width) }
                }
                val side = 240.0 / maxOf(img.width, img.height)
                val w = maxOf(1, (img.width * minOf(1.0, side)).toInt()); val h = maxOf(1, (img.height * minOf(1.0, side)).toInt())
                val small = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
                small.createGraphics().apply {
                    setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                    drawImage(img, 0, 0, w, h, null); dispose()
                }
                javax.imageio.ImageIO.write(small, "jpg", cached)
            }
            javax.imageio.ImageIO.read(cached).toComposeImageBitmap()
        }.getOrNull()
    }
    private val thumbDir get() = File(home, "thumbs").apply { mkdirs() }

    suspend fun objectThumbnail(t: app.fitsmate.core.LibraryTree.Target): ImageBitmap? =
        objectThumbnailFile(t)?.let { f -> withContext(Dispatchers.IO) { runCatching { javax.imageio.ImageIO.read(f).toComposeImageBitmap() }.getOrNull() } }

    /** The object's small picture as a cached JPG (made on first use), for the window and the Star Archive server. */
    /**
     * A JPG of any picture (JPG, PNG, TIFF or FITS), at most [maxSide] pixels on its long side,
     * cached beside the thumbnails, so a phone can show a Final it can't open itself.
     */
    fun previewJpeg(f: File, maxSide: Int): File? {
        val key = MessageDigest.getInstance("SHA-1").digest("${f.absolutePath}|${f.lastModified()}|${f.length()}|$maxSide".toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)
        val cached = File(thumbDir, "p_$key.jpg")
        if (cached.isFile) return cached
        return runCatching {
            val img: java.awt.image.BufferedImage = if (f.extension.lowercase() in setOf("fit", "fits", "fts"))
                f.inputStream().buffered(1 shl 16).use { Fits.readPreview(it, maxSide) }.let { p ->
                    java.awt.image.BufferedImage(p.width, p.height, java.awt.image.BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, p.width, p.height, p.pixels, 0, p.width) }
                }
            else javax.imageio.ImageIO.read(f) ?: return null
            val side = minOf(1.0, maxSide.toDouble() / maxOf(img.width, img.height))
            val w = maxOf(1, (img.width * side).toInt()); val h = maxOf(1, (img.height * side).toInt())
            val small = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
            small.createGraphics().apply {
                setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY)
                drawImage(img, 0, 0, w, h, null); dispose()
            }
            val part = File(thumbDir, cached.name + ".part")
            javax.imageio.ImageIO.write(small, "jpg", part)
            part.renameTo(cached)
            cached.takeIf { it.isFile }
        }.getOrNull()
    }

    suspend fun objectThumbnailFile(t: app.fitsmate.core.LibraryTree.Target): File? {
        val out = libraryOutputs[t.name]?.firstOrNull()
        val sub = t.scopes.flatMap { it.nights }.maxByOrNull { it.subs }?.sets?.flatMap { it.lightFrames }?.sortedBy { it.name }?.let { it.getOrNull(it.size / 2) }
        val earlier = t.stacks.firstOrNull()?.file
        // The picture chosen for the object, else the newest in Final, so a new edit becomes the object's picture.
        val final = thumbnailChoice(t) ?: t.finals.firstOrNull()
        val sourceKey = final?.let { "${it.absolutePath}|${it.lastModified()}" } ?: out?.let { "${it.file.absolutePath}|${it.file.lastModified()}" } ?: sub?.let { "$sourceName|${it.path}|${it.size}" }
            ?: earlier?.let { "${it.absolutePath}|${it.lastModified()}" } ?: return null
        val cacheKey = MessageDigest.getInstance("SHA-1").digest(sourceKey.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
        val cached = File(thumbDir, "$cacheKey.jpg")
        return withContext(Dispatchers.IO) {
            runCatching {
                if (!cached.isFile) {
                    val img: java.awt.image.BufferedImage = if (final != null && final.extension.lowercase() !in setOf("fit", "fits", "fts")) javax.imageio.ImageIO.read(final)
                    else if (final != null) final.inputStream().buffered(1 shl 16).use { Fits.readPreview(it, 320) }.let { p ->
                        java.awt.image.BufferedImage(p.width, p.height, java.awt.image.BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, p.width, p.height, p.pixels, 0, p.width) }
                    }
                    else if (out != null && out.jpg.isFile) javax.imageio.ImageIO.read(out.jpg)
                    else {
                        val f = sub?.let { local(it) } ?: earlier!!
                        val p = f.inputStream().buffered(1 shl 16).use { Fits.readPreview(it, 320) }
                        java.awt.image.BufferedImage(p.width, p.height, java.awt.image.BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, p.width, p.height, p.pixels, 0, p.width) }
                    }
                    val side = 240.0 / maxOf(img.width, img.height)
                    val w = maxOf(1, (img.width * minOf(1.0, side)).toInt()); val h = maxOf(1, (img.height * minOf(1.0, side)).toInt())
                    val small = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
                    small.createGraphics().apply {
                        setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                        drawImage(img, 0, 0, w, h, null); dispose()
                    }
                    javax.imageio.ImageIO.write(small, "jpg", cached)
                }
                cached.takeIf { it.isFile }
            }.getOrNull()
        }
    }

}

/**
 * Finds AstroWizard.exe: [setting] itself when it is the program, inside it when it is a folder,
 * else in a folder with "wizard" in its name under X:\\Astronomy, X:\\ or the usual program folders.
 */
fun findAstroWizard(setting: String): File? {
    val windows = System.getProperty("os.name").startsWith("Windows")
    fun isProgram(f: File) = f.isFile && (f.name.endsWith(".exe", true) || (!windows && f.canExecute())) && !f.name.startsWith("StackingWizard", true)
    fun inside(dir: File, depth: Int = 2): File? {
        val files = dir.listFiles().orEmpty()
        files.firstOrNull { it.isFile && it.name.equals("AstroWizard.exe", true) }?.let { return it }
        if (depth > 0) for (d in files.filter { it.isDirectory }) inside(d, depth - 1)?.let { return it }
        return null
    }
    if (setting.isNotBlank()) {
        val f = File(setting.trim().trim('"'))
        if (isProgram(f)) return f
        if (f.isDirectory) inside(f)?.let { return it }
    }
    val roots = File.listRoots().orEmpty().flatMap { listOf(File(it, "Astronomy"), it) } +
        listOfNotNull(System.getenv("LOCALAPPDATA")?.let { File(it, "Programs") }, System.getenv("ProgramFiles")?.let(::File), System.getenv("ProgramFiles(x86)")?.let(::File))
    for (r in roots) for (d in r.listFiles().orEmpty()) {
        if (d.isDirectory && d.name.contains("wizard", true)) inside(d)?.let { return it }
    }
    return null
}

fun argbToImage(argb: IntArray, w: Int, h: Int): ImageBitmap {
    val bytes = ByteArray(w * h * 4)
    for (i in argb.indices) {
        val p = argb[i]
        bytes[i * 4] = (p and 0xFF).toByte()
        bytes[i * 4 + 1] = (p shr 8 and 0xFF).toByte()
        bytes[i * 4 + 2] = (p shr 16 and 0xFF).toByte()
        bytes[i * 4 + 3] = (p ushr 24).toByte()
    }
    val bmp = org.jetbrains.skia.Bitmap()
    bmp.allocPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE))
    bmp.installPixels(bytes)
    return bmp.asComposeImageBitmap()
}
