package app.fitsmate.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.fitsmate.core.CopyPlan
import app.fitsmate.core.FrameStats
import app.fitsmate.core.FrameMetrics
import app.fitsmate.core.SequenceFlagger
import app.fitsmate.core.ScopeFinder
import app.fitsmate.core.DarkMatcher
import app.fitsmate.core.SessionKind
import app.fitsmate.core.FtpScopeClient
import app.fitsmate.core.RemoteEntry
import app.fitsmate.core.Session
import app.fitsmate.core.ShotsInfo
import app.fitsmate.data.CopyProgress
import app.fitsmate.data.Destination
import app.fitsmate.data.DriveAuth
import app.fitsmate.data.DriveDestination
import app.fitsmate.data.DriveQueue
import app.fitsmate.data.PcQueue
import app.fitsmate.data.PhoneDownloads
import app.fitsmate.data.DriveUploadWorker
import androidx.work.WorkInfo
import app.fitsmate.core.stack.Resolution as StackResolution
import androidx.work.WorkManager
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import app.fitsmate.data.FolderDestination
import app.fitsmate.data.ArchiveServerClient
import app.fitsmate.data.ServerDestination
import app.fitsmate.core.isStackedResult
import app.fitsmate.core.isThumbnail
import android.app.PendingIntent
import app.fitsmate.data.CopyResult
import app.fitsmate.data.FitsImage
import app.fitsmate.data.ScopeRepository
import app.fitsmate.data.Updater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.io.File

sealed interface Screen {
    data object Connect : Screen
    data object Sessions : Screen
    data class SessionDetail(val session: Session) : Screen
    data class Preview(val session: Session, val entry: RemoteEntry) : Screen
    data class Review(val session: Session, val index: Int) : Screen
    data class Stack(val session: Session) : Screen
    /** FITS (or image) files opened one by one from the phone, a USB drive or another app. */
    data class Files(val files: List<OpenedFile>, val index: Int, val back: Screen) : Screen
    /** The Star Archive on the PC: its own page, shown in the app. */
    data object Server : Screen
    /** The Stack tab's own page: phone stacking, folders and FITS files on the phone. */
    data object StackHome : Screen
    data object Settings : Screen
}

/** A file opened with the file picker or "Open with" / Share from another app. */
data class OpenedFile(val uri: Uri, val name: String, val size: Long)

data class StackFolderInfo(val id: String, val name: String, val frames: Int, val sessions: Int, val darks: Int)

data class StackState(
    val running: Boolean = false,
    val progress: app.fitsmate.core.stack.Stacker.Progress? = null,
    val frames: Int = 0,
    val darkName: String? = null,
    val flatName: String? = null,
    val nights: Int = 1,
    val result: app.fitsmate.core.stack.Stacker.Result? = null,
    val preview: android.graphics.Bitmap? = null,
    val error: String? = null,
    val savedTo: String? = null,
    /** The live view while stacking: the sub being prepared, then the stack as it grows. */
    val live: android.graphics.Bitmap? = null,
    val liveCaption: String? = null,
    /** Sending the subs and this stack to the PC for its full stack: how it is going, or how it went. */
    val sentToPc: String? = null,
)

data class CopyState(
    val progress: CopyProgress? = null,
    val result: CopyResult? = null,
    val cancelled: Boolean = false,
    val destinationName: String = "",
    val move: Boolean = false,
    val darksFound: Int = 0,
    val darksWanted: Int = 0,
)

/** Reaching the Star Archive page: checking the PC, failed (with what to check), or the page is showing. */
sealed interface ArchiveConn {
    data object Connecting : ArchiveConn
    data class Failed(val message: String) : ArchiveConn
    data object Open : ArchiveConn
}

/** The phone's bottom bar. */
enum class Tab(val label: String) { TELESCOPE("Telescope"), STACK("Stack"), ARCHIVE("Star Archive"), SETTINGS("Settings") }

data class UiState(
    val screen: Screen = Screen.Connect,
    /** Opened on the Star Archive page, e.g. "#settings" for Picture settings. */
    val serverHash: String = "",
    val host: String = FtpScopeClient.DEFAULT_HOST,
    val busy: Boolean = false,
    val error: String? = null,
    val sessions: List<Session> = emptyList(),
    val filter: String = ScopeViewModel.DEFAULT_FILTER,
    val nightMode: Boolean = false,
    val selected: Set<String> = emptySet(),
    val selectionMode: Boolean = false,
    val update: String? = null,
    val scanProgress: Float? = null,
    val scanResults: List<ScopeFinder.Found>? = null,
    val includeThumbnails: Boolean = true,
    val stackedOnly: Boolean = false,
    val includeDarks: Boolean = true,
    val uploadLater: Boolean = false,
    /** Field mode: phone/USB copies also go to FitsMate on the PC when the phone is back on home WiFi. */
    val sendToPcLater: Boolean = false,
    /** Light frames marked bad in the reviewer: deleted on request, and never copied. */
    val badFrames: Set<String> = emptySet(),
    val frameStats: Map<String, FrameStats> = emptyMap(),
    /** Full measurements from Analyse all, and why each flagged frame was flagged. */
    val metrics: Map<String, FrameMetrics> = emptyMap(),
    val flagReasons: Map<String, List<String>> = emptyMap(),
    val analysing: Pair<Int, Int>? = null,
    val notice: String? = null,
    val transfer: CopyState? = null,
    val stack: StackState = StackState(),
    val stackMethod: app.fitsmate.core.stack.RejectMethod = app.fitsmate.core.stack.RejectMethod.AUTO,
    val stackResolution: app.fitsmate.core.stack.Resolution = app.fitsmate.core.stack.Resolution.AUTO,
    /** Take gradients (light pollution, moon, vignetting) out of each new stack. */
    val removeGradient: Boolean = true,
    /** Calibrate each new colour stack's colours on the catalogue's star colours (needs plate solving). */
    val colourCalibrate: Boolean = true,
    /** Download deeper Gaia stars for each new stack's field (plate solving small fields, colour calibration). */
    val gaiaDownload: Boolean = false,
    /** Other sessions (nights) of the same target to stack together with the open one. */
    val stackExtra: Set<String> = emptySet(),
    /** Phone or USB folders added to the stack, e.g. another telescope's frames. */
    val stackFolders: List<StackFolderInfo> = emptyList(),
    /** The PC running FitsMate as the Star Archive server, and its pass code. */
    val serverAddress: String = "",
    val serverKey: String = "",
    /** "Connected to FitsMate build N" or why not. */
    val serverCheck: String? = null,
    /** The Star Archive tab: connecting, failed with Retry and Connection settings, or its page. */
    val archiveConn: ArchiveConn = ArchiveConn.Connecting,
) {
    val serverSet: Boolean get() = serverAddress.isNotBlank() && serverKey.isNotBlank()
    val selectedSessions: List<Session> get() = sessions.filter { it.path in selected }
    val plan: CopyPlan get() = CopyPlan.of(selectedSessions, includeThumbnails = includeThumbnails, skipLightFrames = stackedOnly)
    val darkLibrary get() = DarkMatcher.darkFiles(sessions)
    val copying: Boolean get() = transfer != null && transfer.result == null && !transfer.cancelled
}

class ScopeViewModel(app: Application) : AndroidViewModel(app) {
    val repo = ScopeRepository(app)
    private val prefs = app.getSharedPreferences("fitsmate", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(UiState(host = prefs.getString("host", null) ?: FtpScopeClient.DEFAULT_HOST, includeThumbnails = prefs.getBoolean("thumbs", true), stackedOnly = prefs.getBoolean("stackedOnly", false), includeDarks = prefs.getBoolean("darks", true), uploadLater = prefs.getBoolean("uploadLater", false), sendToPcLater = prefs.getBoolean("sendToPcLater", false),
        badFrames = prefs.getStringSet("badFrames", emptySet())!!.toSet(),
        serverAddress = prefs.getString("serverAddress", "") ?: "", serverKey = prefs.getString("serverKey", "") ?: "",
        // "app" is the Application here, so the package is reached through an import.
        stackResolution = runCatching { StackResolution.valueOf(prefs.getString("resolution", "AUTO") ?: "AUTO") }.getOrDefault(StackResolution.AUTO),
        removeGradient = prefs.getBoolean("removeGradient", true),
        colourCalibrate = prefs.getBoolean("colourCalibrate", true),
        gaiaDownload = prefs.getBoolean("gaiaDownload", false)))
    val state: StateFlow<UiState> = _state.asStateFlow()
    private var copyJob: Job? = null

    fun setHost(host: String) = _state.update { it.copy(host = host.trim()) }
    fun setFilter(filter: String) = _state.update { it.copy(filter = filter) }
    fun toggleNight() = _state.update { it.copy(nightMode = !it.nightMode) }
    fun dismissError() = _state.update { it.copy(error = null) }

    fun toggleSelected(session: Session) = _state.update {
        it.copy(selected = if (session.path in it.selected) it.selected - session.path else it.selected + session.path)
    }
    fun selectAndReturn(session: Session) = _state.update {
        it.copy(selected = it.selected + session.path, screen = Screen.Sessions, selectionMode = true)
    }
    fun startSelecting() = _state.update { it.copy(selectionMode = true) }

    /** Checks GitHub for a newer build and installs it over this one. */
    fun checkForUpdate() {
        viewModelScope.launch {
            _state.update { it.copy(update = "Checking for updates…") }
            try {
                val network = runCatching { repo.internetNetwork() }.getOrNull()
                val release = Updater.latest(network)
                if (release.build <= Updater.currentBuild) {
                    _state.update { it.copy(update = "You have the latest build (${Updater.currentBuild}).") }
                    return@launch
                }
                Updater.install(getApplication(), release, network) { f ->
                    _state.update { it.copy(update = "Downloading build ${release.build}… ${(f * 100).toInt()}%") }
                }
                _state.update { it.copy(update = "Tap Update in the Android prompt. If it asks, allow FitsMate to install apps, then tap Check for update again.") }
            } catch (e: Exception) {
                _state.update { it.copy(update = "Update check failed: ${e.message}") }
            }
        }
    }
    fun selectAll(sessions: List<Session>) = _state.update { it.copy(selected = it.selected + sessions.map { s -> s.path }) }
    fun clearSelection() = _state.update { it.copy(selected = emptySet(), selectionMode = false) }
    fun setIncludeThumbnails(on: Boolean) {
        prefs.edit().putBoolean("thumbs", on).apply()
        _state.update { it.copy(includeThumbnails = on) }
    }

    fun setIncludeDarks(on: Boolean) {
        prefs.edit().putBoolean("darks", on).apply()
        _state.update { it.copy(includeDarks = on) }
    }

    /** The master dark that fits a light session, using its frames and shotsInfo.json. */
    suspend fun matchDark(session: Session): DarkMatcher.Match? {
        if (session.kind != SessionKind.ASTRO) return null
        val target = DarkMatcher.target(session, shotsInfo(session)) ?: return null
        return DarkMatcher.match(target, _state.value.darkLibrary)
    }

    /** The flats (and bias for them) kept with a light session's night, if any. */
    fun matchFlats(session: Session): app.fitsmate.core.FlatMatcher.Match? =
        if (session.kind != SessionKind.ASTRO) null else app.fitsmate.core.FlatMatcher.match(session, _state.value.sessions.flatMap { it.files })

    fun setStackedOnly(on: Boolean) {
        prefs.edit().putBoolean("stackedOnly", on).apply()
        _state.update { it.copy(stackedOnly = on) }
    }

    /** The last folder the user copied to, if FitsMate still has permission for it. */
    fun savedDestination(): Uri? {
        val uri = prefs.getString("dest", null)?.let(Uri::parse) ?: return null
        val ok = getApplication<Application>().contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        return uri.takeIf { ok }
    }

    fun destinationName(uri: Uri): String =
        DocumentFile.fromTreeUri(getApplication(), uri)?.name ?: uri.lastPathSegment ?: uri.toString()

    fun copySelected(destination: Uri, move: Boolean = false) {
        val app = getApplication<Application>()
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                destination, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        prefs.edit().putString("dest", destination.toString()).apply()
        val name = destinationName(destination)
        transfer(name, move, queueTree = destination.takeIf { _state.value.uploadLater }, pcTree = destination.takeIf { _state.value.sendToPcLater && _state.value.serverSet }) { FolderDestination(app, destination, name) }
    }

    /** Google sign-in result the screen must act on: a consent screen to show. */
    private val _driveConsent = MutableStateFlow<PendingIntent?>(null)
    val driveConsent: StateFlow<PendingIntent?> = _driveConsent.asStateFlow()
    private var pendingDriveMove = false
    private var consentForUploadNow = false

    private val _queueCount = MutableStateFlow(DriveQueue.entries(app).size)
    val queueCount: StateFlow<Int> = _queueCount.asStateFlow()
    fun refreshQueue() { _queueCount.value = DriveQueue.entries(getApplication()).size }

    /** Status of the background Drive upload, for the screen. */
    val uploadStatus = WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(DriveQueue.WORK)
        .map { infos ->
            refreshQueue()
            val w = infos.firstOrNull() ?: return@map null
            when (w.state) {
                WorkInfo.State.RUNNING -> w.progress.getString(DriveUploadWorker.KEY_MESSAGE) ?: "Uploading to Google Drive…"
                WorkInfo.State.ENQUEUED -> if (_queueCount.value > 0) "Waiting for an internet connection." else null
                WorkInfo.State.FAILED -> w.outputData.getString(DriveUploadWorker.KEY_MESSAGE) ?: "Upload failed. Tap Upload now to retry."
                WorkInfo.State.SUCCEEDED -> if (_queueCount.value == 0) "All folders are on Google Drive." else "Some folders are waiting for their USB drive to be plugged in."
                else -> null
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // ---- Frame review ----

    fun toggleBad(path: String) = setBad(if (path in _state.value.badFrames) _state.value.badFrames - path else _state.value.badFrames + path)

    private fun setBad(set: Set<String>) {
        prefs.edit().putStringSet("badFrames", set).apply()
        _state.update { it.copy(badFrames = set) }
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    fun frameStatsFor(entry: RemoteEntry, stats: FrameStats) = _state.update { it.copy(frameStats = it.frameStats + (entry.path to stats)) }

    private var analyseJob: Job? = null

    /**
     * Measures every light frame of the session (FWHM, roundness, stars, background) and flags
     * outliers against the rest of the sequence with median/MAD modified z-scores.
     */
    fun analyse(session: Session) {
        analyseJob?.cancel()
        analyseJob = viewModelScope.launch {
            val frames = session.lightFrames.sortedBy { it.name }
            try {
                frames.forEachIndexed { i, f ->
                    _state.update { it.copy(analysing = i to frames.size) }
                    if (f.path !in _state.value.metrics) {
                        val m = runCatching { repo.analyzeFrame(f) }.getOrNull()
                        if (m != null) _state.update { it.copy(metrics = it.metrics + (f.path to m)) }
                    }
                }
                flagSequence(session)
            } finally {
                _state.update { it.copy(analysing = null) }
            }
        }
    }

    fun stopAnalysing() { analyseJob?.cancel() }

    private var stackJob: Job? = null
    @Volatile private var stackCancelled = false

    fun setStackMethod(m: app.fitsmate.core.stack.RejectMethod) = _state.update { it.copy(stackMethod = m) }
    fun setStackResolution(r: app.fitsmate.core.stack.Resolution) {
        prefs.edit().putString("resolution", r.name).apply()
        _state.update { it.copy(stackResolution = r) }
    }
    fun setColourCalibrate(on: Boolean) {
        prefs.edit().putBoolean("colourCalibrate", on).apply()
        _state.update { it.copy(colourCalibrate = on) }
    }
    fun setGaiaDownload(on: Boolean) {
        prefs.edit().putBoolean("gaiaDownload", on).apply()
        _state.update { it.copy(gaiaDownload = on) }
    }
    fun setRemoveGradient(on: Boolean) {
        prefs.edit().putBoolean("removeGradient", on).apply()
        _state.update { it.copy(removeGradient = on) }
    }

    /** Frames that go into a stack: every light frame not marked bad. */
    fun stackFrames(session: Session) = session.lightFrames.filter { it.path !in _state.value.badFrames }.sortedBy { it.name }

    /** One key per object, whatever it is called: "C 4" and "NGC 7023" are the same target. */
    private fun targetKey(s: Session) = (app.fitsmate.core.sky.DeepSky.find(s.title)?.id ?: s.title).uppercase().replace(Regex("[^A-Z0-9]"), "")

    /** Other light sessions of the same target, e.g. other nights, newest first. */
    fun otherNights(session: Session): List<Session> = _state.value.sessions.filter {
        it.kind == SessionKind.ASTRO && it.path != session.path && it.lightFrames.isNotEmpty() &&
            targetKey(it) == targetKey(session) && (it.info.lens == null || session.info.lens == null || it.info.lens == session.info.lens)
    }.sortedByDescending { it.info.takenAt }

    fun toggleStackExtra(s: Session) = _state.update {
        val extra = if (s.path in it.stackExtra) it.stackExtra - s.path else it.stackExtra + s.path
        it.copy(stackExtra = extra, stack = it.stack.copy(frames = 0))
    }

    private fun stackSessions(session: Session): List<Session> =
        listOf(session) + otherNights(session).filter { it.path in _state.value.stackExtra }

    fun stackFrameCount(session: Session) = stackSessions(session).sumOf { stackFrames(it).size } + _state.value.stackFolders.sumOf { it.frames }

    /** Frames (with their dark) from a phone or USB folder, read through its own client. */
    private class FolderSource(
        val client: app.fitsmate.data.DocumentScopeClient, val frames: List<Pair<RemoteEntry, RemoteEntry?>>,
        /** Flats (and bias) for each light frame's path, where its night has them. */
        val flats: Map<String, app.fitsmate.core.FlatMatcher.Match> = emptyMap(),
    )
    private val folderSources = HashMap<String, FolderSource>()

    /**
     * Adds the light frames in a phone or USB folder: another telescope's copied session, or
     * another night. Sessions of the same target are used if there are any, else all of them.
     */
    fun addStackFolder(session: Session, uri: Uri) = task {
        val ctx = getApplication<Application>()
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val (info, source) = withContext(Dispatchers.IO) {
            val client = app.fitsmate.data.DocumentScopeClient(ctx, uri)
            val all = app.fitsmate.core.SessionScanner(client).scan("/")
            val lights = all.filter { it.kind == SessionKind.ASTRO && it.lightFrames.isNotEmpty() }
            val chosen = lights.filter { targetKey(it) == targetKey(session) }.ifEmpty { lights }
            if (chosen.isEmpty()) throw java.io.IOException("No light frames (FITS) found in that folder.")
            val darkLib = DarkMatcher.darkFiles(all) + all.flatMap { it.files }.filter { it.path.contains("/darks/") }
                .mapNotNull { e -> app.fitsmate.core.DwarfNames.parseCalibration(e.name)?.takeIf { it.type == "dark" }?.let { e to it } }
            var darks = 0
            val allFiles = all.flatMap { it.files }
            val flats = HashMap<String, app.fitsmate.core.FlatMatcher.Match>()
            val frames = chosen.flatMap { s ->
                val dark = DarkMatcher.target(s, null)?.let { DarkMatcher.match(it, darkLib.distinctBy { d -> d.first.path }) }?.dark
                if (dark != null) darks++
                app.fitsmate.core.FlatMatcher.match(s, allFiles)?.let { m -> s.lightFrames.forEach { flats[it.path] = m } }
                s.lightFrames.sortedBy { it.name }.map { it to dark }
            }
            StackFolderInfo(uri.toString(), client.brand, frames.size, chosen.size, darks) to FolderSource(client, frames, flats)
        }
        folderSources[info.id] = source
        _state.update { st -> st.copy(stackFolders = st.stackFolders.filter { it.id != info.id } + info) }
    }

    fun removeStackFolder(id: String) {
        folderSources.remove(id)
        _state.update { st -> st.copy(stackFolders = st.stackFolders.filter { it.id != id }) }
    }

    private fun folderInputs(): List<app.fitsmate.core.stack.Stacker.Input> = _state.value.stackFolders.flatMap { f ->
        val src = folderSources[f.id] ?: return@flatMap emptyList()
        val calInputs = HashMap<String, app.fitsmate.core.stack.Stacker.Input>()
        fun cal(e: RemoteEntry) = calInputs.getOrPut(e.path) { app.fitsmate.core.stack.Stacker.Input(e.name) { block -> src.client.read(e.path) { block(it) } } }
        src.frames.map { (e, dark) ->
            val fm = src.flats[e.path]
            app.fitsmate.core.stack.Stacker.Input(e.name, dark?.let(::cal), flats = fm?.flats.orEmpty().map(::cal), bias = fm?.bias?.let(::cal)) { block -> src.client.read(e.path) { block(it) } }
        }
    }

    fun openStack(session: Session) {
        if (_state.value.stack.running) { open(Screen.Stack(session)); return }
        folderSources.clear()
        _state.update { it.copy(screen = Screen.Stack(session), stack = StackState(), stackExtra = emptySet(), stackFolders = emptyList()) }
    }

    /**
     * Aligns and stacks the good frames of the session (plus any other nights picked), each night
     * with its own matching dark. Mosaic panels are found from the stars and joined automatically.
     */
    fun startStack(session: Session, comet: Boolean = false) {
        val sessions = stackSessions(session)
        val method = _state.value.stackMethod
        val resolution = _state.value.stackResolution
        val removeGradient = _state.value.removeGradient
        val colourCalibrate = _state.value.colourCalibrate
        val gaia = if (_state.value.gaiaDownload) app.fitsmate.core.sky.GaiaDownload(File(getApplication<Application>().filesDir, "gaia")) else null
        stackCancelled = false
        stackJob = viewModelScope.launch {
            _state.update { it.copy(stack = StackState(running = true, frames = stackFrameCount(session), nights = sessions.size + it.stackFolders.sumOf { f -> f.sessions })) }
            try {
                val inputs = ArrayList<app.fitsmate.core.stack.Stacker.Input>()
                val darkNames = ArrayList<String>()
                val flatNames = ArrayList<String>()
                val calInputs = HashMap<String, app.fitsmate.core.stack.Stacker.Input>()
                fun cal(e: RemoteEntry) = calInputs.getOrPut(e.path) { repo.stackInput(e) }
                for (s in sessions) {
                    val dark = runCatching { matchDark(s) }.getOrNull()
                    dark?.let { darkNames += it.dark.name }
                    val darkInput = dark?.dark?.let(::cal)
                    val fm = runCatching { matchFlats(s) }.getOrNull()
                    fm?.let { flatNames += it.describe() }
                    val flatInputs = fm?.flats.orEmpty().map(::cal)
                    val biasInput = fm?.bias?.let(::cal)
                    inputs += stackFrames(s).map { repo.stackInput(it, darkInput, flatInputs, biasInput) }
                }
                inputs += folderInputs()
                _state.update { it.copy(stack = it.stack.copy(darkName = darkNames.distinct().joinToString(", ").ifEmpty { null }, flatName = flatNames.distinct().joinToString(", ").ifEmpty { null })) }
                val result = withContext(Dispatchers.Default) {
                    val work = File(getApplication<Application>().cacheDir, "stackwork")
                    app.fitsmate.core.stack.Stacker(work).stack(
                        inputs,
                        app.fitsmate.core.stack.Stacker.Options(method, comet = comet, resolution = resolution, removeGradient = removeGradient, colourCalibrate = colourCalibrate, gaia = gaia),
                        onProgress = { p -> _state.update { it.copy(stack = it.stack.copy(progress = p)) } },
                        isCancelled = { stackCancelled },
                        onPreview = { lp ->
                            val live = android.graphics.Bitmap.createBitmap(lp.argb, lp.width, lp.height, android.graphics.Bitmap.Config.ARGB_8888)
                            _state.update { if (it.stack.running) it.copy(stack = it.stack.copy(live = live, liveCaption = lp.caption)) else it }
                        },
                    )
                }
                val bmp = withContext(Dispatchers.Default) {
                    android.graphics.Bitmap.createBitmap(result.preview(), result.width, result.height, android.graphics.Bitmap.Config.ARGB_8888)
                }
                _state.update { it.copy(stack = it.stack.copy(running = false, result = result, preview = bmp, live = null, liveCaption = null)) }
            } catch (e: InterruptedException) {
                _state.update { it.copy(stack = it.stack.copy(running = false, progress = null, error = "Stacking cancelled.")) }
            } catch (e: CancellationException) {
                stackCancelled = true
                throw e
            } catch (e: OutOfMemoryError) {
                _state.update { it.copy(stack = it.stack.copy(running = false, error = "The phone ran out of memory. Try fewer panels or nights at a time.")) }
            } catch (e: Throwable) {
                _state.update { it.copy(stack = it.stack.copy(running = false, error = e.message ?: e.toString())) }
            }
        }
    }

    fun cancelStack() { stackCancelled = true }

    private fun stackBaseName(session: Session): String {
        val r = _state.value.stack.result
        val safe = session.title.replace(Regex("[^A-Za-z0-9 _-]"), "_").trim()
        val kind = (if (r?.isMosaic == true) "_mosaic" else "") + (if (r?.comet?.found == true) "_comet" else "")
        return "FitsMate_${safe}${kind}_${r?.stacked ?: 0}x_${r?.method?.name?.lowercase() ?: "stack"}${app.fitsmate.core.stack.Stacker.VERSION_TAG}"
    }

    /** Writes the stacked FITS and a JPG preview into [dir]. */
    private suspend fun writeStack(session: Session, write: (name: String, mime: String, body: (java.io.OutputStream) -> Unit) -> Unit) {
        val st = _state.value.stack
        val r = st.result ?: return
        val bmp = st.preview ?: return
        val base = stackBaseName(session)
        withContext(Dispatchers.IO) {
            write("$base.fits", "application/octet-stream") { r.writeFits(it) }
            write("$base.jpg", "image/jpeg") { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
            // A comet stack also keeps the comet alone (stars removed) and the stars alone (comet removed).
            r.comet?.takeIf { it.found }?.let { k ->
                for ((suffix, planes) in listOf("_cometonly" to k.cometOnly!!, "_starsonly" to k.starsOnly!!)) {
                    val v = r.variant(planes)
                    write("$base$suffix.fits", "application/octet-stream") { v.writeFits(it) }
                    val b = android.graphics.Bitmap.createBitmap(v.preview(), v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
                    write("$base$suffix.jpg", "image/jpeg") { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
                    b.recycle()
                }
            }
        }
    }

    fun saveStack(session: Session, folder: Uri) = task {
        val app = getApplication<Application>()
        val tree = DocumentFile.fromTreeUri(app, folder) ?: throw java.io.IOException("Can't open that folder")
        writeStack(session) { name, mime, body ->
            tree.findFile(name)?.delete()
            val doc = tree.createFile(mime, name) ?: throw java.io.IOException("Can't create $name")
            app.contentResolver.openOutputStream(doc.uri)?.use { out -> body(out) } ?: throw java.io.IOException("Can't write $name")
        }
        _state.update { it.copy(stack = it.stack.copy(savedTo = destinationName(folder))) }
    }

    /** Saves the stack (FITS and JPG) to Downloads/FitsMate/<session>, where other apps can open it. */
    fun saveStackToDownloads(session: Session) = task {
        val app = getApplication<Application>()
        val folder = "FitsMate/" + PhoneDownloads.safeName(session.title)
        writeStack(session) { name, mime, body -> PhoneDownloads.write(app, folder, name, mime, body) }
        _state.update { it.copy(stack = it.stack.copy(savedTo = "Downloads/$folder")) }
    }

    /** Writes just the stacked FITS to a share file, for "Open with" another app. */
    fun stackFitsFile(session: Session, onReady: (File) -> Unit) = task {
        val dir = File(getApplication<Application>().cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        var fits: File? = null
        writeStack(session) { name, _, body ->
            if (fits == null && name.endsWith(".fits")) fits = File(dir, name).also { f -> f.outputStream().buffered().use(body) }
        }
        onReady(fits ?: throw java.io.IOException("Stack first, then open the FITS in another app."))
    }

    fun shareStack(session: Session, onReady: (List<File>) -> Unit) = task {
        val dir = File(getApplication<Application>().cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val files = ArrayList<File>()
        writeStack(session) { name, _, body -> File(dir, name).also { f -> f.outputStream().buffered().use(body); files += f } }
        onReady(files)
    }

    private fun sequence(session: Session): List<Pair<String, FrameMetrics>> {
        val m = _state.value.metrics
        return session.lightFrames.sortedBy { it.name }.mapNotNull { f -> m[f.path]?.let { f.path to it } }
    }

    private fun flagSequence(session: Session) {
        val seq = sequence(session)
        if (seq.isEmpty()) return
        val result = SequenceFlagger.flag(seq)
        setBad(_state.value.badFrames + result.reasons.keys)
        _state.update {
            it.copy(
                flagReasons = it.flagReasons + result.reasons,
                notice = "Measured ${seq.size} frames. Typical: FWHM %.2f px, b/a %.2f, %.0f stars. Flagged %d as bad (marked in red); check them before deleting."
                    .format(result.medianFwhm, result.medianRoundness, result.medianStars, result.reasons.size),
            )
        }
    }

    /** The session's measurements as CSV, or null if nothing has been measured. */
    fun reportCsv(session: Session): File? {
        val seq = sequence(session)
        if (seq.isEmpty()) return null
        val csv = SequenceFlagger.csv(seq, SequenceFlagger.flag(seq))
        val dir = File(getApplication<Application>().cacheDir, "share").apply { mkdirs() }
        val safe = session.title.replace(Regex("[^A-Za-z0-9 _-]"), "_")
        return File(dir, "FitsMate frames - $safe.csv").apply { writeText(csv) }
    }

    fun deleteBad(session: Session) = task {
        val targets = session.lightFrames.map { it.path }.filter { it in _state.value.badFrames }
        if (targets.isEmpty()) return@task
        val (n, problem) = repo.deleteFiles(targets)
        val deleted = targets.take(n).toSet()
        setBad(_state.value.badFrames - deleted)
        val sessions = repo.scan()
        val updated = sessions.firstOrNull { it.path == session.path }
        _state.update {
            it.copy(
                sessions = sessions,
                screen = updated?.let { u -> Screen.SessionDetail(u) } ?: Screen.Sessions,
                notice = when {
                    problem == null -> "Deleted $n bad frames."
                    n == 0 -> "$problem The ${targets.size} marked frames stay marked and will be skipped whenever you copy or move this session."
                    else -> "Deleted $n of ${targets.size}. $problem"
                },
            )
        }
    }

    fun openLocal(tree: Uri) = task {
        runCatching {
            getApplication<Application>().contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        repo.openLocal(tree)
        val sessions = repo.scan()
        _state.update { it.copy(sessions = sessions, screen = Screen.Sessions, selected = emptySet(), filter = "All") }
    }

    fun setSendToPcLater(on: Boolean) {
        prefs.edit().putBoolean("sendToPcLater", on).apply()
        _state.update { it.copy(sendToPcLater = on) }
        if (on) PcQueue.schedule(getApplication(), now = true)
    }

    fun setUploadLater(on: Boolean) {
        prefs.edit().putBoolean("uploadLater", on).apply()
        _state.update { it.copy(uploadLater = on) }
    }

    /** Signs in if needed (shows Google's screen), then starts the queued upload right away. */
    fun uploadNow() {
        viewModelScope.launch {
            try {
                when (val o = DriveAuth.authorize(getApplication())) {
                    is DriveAuth.Outcome.Token -> DriveQueue.schedule(getApplication(), expedite = true)
                    is DriveAuth.Outcome.NeedsConsent -> { consentForUploadNow = true; _driveConsent.value = o.intent }
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = "Google sign-in failed: ${e.message}") }
            }
        }
    }

    fun cancelQueue() {
        DriveQueue.cancel(getApplication())
        DriveQueue.clear(getApplication())
        refreshQueue()
    }

    fun copyToDrive(move: Boolean) {
        pendingDriveMove = move
        viewModelScope.launch {
            try {
                when (val o = DriveAuth.authorize(getApplication())) {
                    is DriveAuth.Outcome.Token -> startDrive(o.accessToken)
                    is DriveAuth.Outcome.NeedsConsent -> _driveConsent.value = o.intent
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = "Google sign-in failed: ${e.message}\n\nIf this is the first time, check the Google Cloud setup steps.") }
            }
        }
    }

    fun onDriveConsent(data: Intent?) {
        _driveConsent.value = null
        try {
            val token = DriveAuth.tokenFromConsent(getApplication(), data)
            if (consentForUploadNow) {
                consentForUploadNow = false
                DriveAuth.setLinked(getApplication(), true)
                DriveQueue.schedule(getApplication(), expedite = true)
                return
            }
            startDrive(token)
        } catch (e: Exception) {
            _state.update { it.copy(error = "Google sign-in failed: ${e.message}") }
        }
    }

    private fun startDrive(token: String) {
        DriveAuth.setLinked(getApplication(), true)
        prefs.edit().putString("destKind", "drive").apply()
        transfer("Google Drive › ${DriveDestination.ROOT_NAME}", pendingDriveMove) { DriveDestination(token, repo.internetNetwork()) }
    }

    val lastWasDrive: Boolean get() = prefs.getString("destKind", null) == "drive"

    private fun transfer(label: String, move: Boolean, queueTree: Uri? = null, pcTree: Uri? = null, after: suspend (CopyResult) -> Unit = {}, destination: suspend () -> Destination) {
        if (!label.startsWith("Google Drive") && !label.startsWith("Star Archive")) prefs.edit().putString("destKind", "folder").apply()
        val st = _state.value
        val sessions = st.selectedSessions
        if (sessions.isEmpty()) return
        _state.update { it.copy(transfer = CopyState(destinationName = label, move = move)) }
        copyJob = viewModelScope.launch {
            try {
                // Light sessions get their matching master dark copied alongside (never deleted).
                val lightSessions = sessions.filter { it.kind == SessionKind.ASTRO }
                val darks = if (st.includeDarks) {
                    lightSessions.mapNotNull { s -> matchDark(s)?.let { s.path to listOf(it.dark) } }.toMap()
                } else emptyMap()
                val full = CopyPlan.of(sessions, includeThumbnails = st.includeThumbnails, skipLightFrames = st.stackedOnly, darks = darks)
                // Frames marked bad in the reviewer are never copied.
                val plan = CopyPlan(full.items.filter { it.entry.path !in st.badFrames })
                val darkPaths = darks.values.flatten().map { it.path }.toSet()
                // Move never deletes the dark library: matched darks and anything under DWARF_DARK stay on the scope.
                val deletable = if (move) plan.items.map { it.entry.path }
                    .filter { it !in darkPaths && !it.contains("/DWARF_DARK/", ignoreCase = true) }.toSet() else emptySet()
                _state.update { it.copy(transfer = it.transfer?.copy(darksFound = darks.size, darksWanted = if (st.includeDarks) lightSessions.size else 0)) }
                val result = repo.copy(plan, destination, deletable) { p ->
                    _state.update { s -> s.copy(transfer = s.transfer?.copy(progress = p)) }
                }
                after(result)
                if (queueTree != null && result.copied + result.skipped > 0) {
                    DriveQueue.add(getApplication(), sessions.map { DriveQueue.Entry(queueTree, it.path.trim('/').split('/').filter { p -> p.isNotEmpty() }) })
                    DriveQueue.schedule(getApplication())
                    refreshQueue()
                }
                if (pcTree != null && result.copied + result.skipped > 0) {
                    val source = app.fitsmate.core.FolderScheme.clean(repo.brand)
                    PcQueue.add(getApplication(), sessions.map { PcQueue.Entry(pcTree, it.path.trim('/').split('/').filter { p -> p.isNotEmpty() }, source) })
                    PcQueue.schedule(getApplication())
                }
                if (move && result.deleted > 0) {
                    val sessionsNow = runCatching { repo.scan() }.getOrNull()
                    if (sessionsNow != null) _state.update { it.copy(sessions = sessionsNow) }
                }
                _state.update { it.copy(transfer = it.transfer?.copy(result = result), selected = if (result.failed.isEmpty()) emptySet() else it.selected, selectionMode = result.failed.isNotEmpty()) }
            } catch (e: CancellationException) {
                _state.update { it.copy(transfer = it.transfer?.copy(cancelled = true)) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(transfer = null, error = "Copy stopped: ${e.message}") }
            }
        }
    }

    /** Downloads the stacked results of the selected sessions, for the Share menu (Drive app, etc.). */
    fun shareStacked(onReady: (List<File>) -> Unit) = task {
        val files = _state.value.selectedSessions.flatMap { s ->
            s.files.filter { isStackedResult(it.path) && !isThumbnail(it.path) }
        }.map { repo.cached(it) to it.name }
        if (files.isEmpty()) throw java.io.IOException("The selected folders have no stacked results to share.")
        // Give each file its real name in a share folder so the receiving app sees stacked.jpg etc.
        val dir = File(getApplication<Application>().cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val named = files.mapIndexed { i, (f, name) ->
            File(File(dir, i.toString()).apply { mkdirs() }, name).also { f.copyTo(it, overwrite = true) }
        }
        onReady(named)
    }

    // ---- Star Archive server (FitsMate on the PC) ----

    fun setServer(address: String, key: String) {
        prefs.edit().putString("serverAddress", address.trim()).putString("serverKey", key.trim()).apply()
        _state.update { it.copy(serverAddress = address.trim(), serverKey = key.trim(), serverCheck = null) }
    }

    fun server(): ArchiveServerClient? = _state.value.takeIf { it.serverSet }?.let { ArchiveServerClient(it.serverAddress, it.serverKey) }

    private var serverJob: kotlinx.coroutines.Job? = null

    /**
     * Checks the address and pass code, then shows the archive's page. With [show] the Star Archive
     * screen opens at once with "Connecting…", and a failure stays on it with Retry and Connection
     * settings (never a dead end). Without [show] (Test in Settings) the result goes under the fields.
     */
    fun openServer(show: Boolean = true) {
        val s = server() ?: run {
            _state.update { it.copy(screen = Screen.Settings, serverCheck = "Type the PC's address and pass code below to open the Star Archive.") }
            return
        }
        serverJob?.cancel()
        _state.update { it.copy(serverCheck = "Checking ${s.base}…", screen = if (show) Screen.Server else it.screen, archiveConn = if (show) ArchiveConn.Connecting else it.archiveConn) }
        serverJob = viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { s.hello() } }
            result.onSuccess { build ->
                _state.update { it.copy(serverCheck = "Connected to FitsMate build $build on the PC", archiveConn = if (show) ArchiveConn.Open else it.archiveConn) }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                val why = e.message ?: e.toString()
                _state.update { it.copy(serverCheck = "Could not reach ${s.base}: $why", archiveConn = if (show) ArchiveConn.Failed(why) else it.archiveConn) }
            }
        }
    }

    /** Stops "Connecting…" and shows what to do instead. */
    fun cancelServer() {
        serverJob?.cancel(); serverJob = null
        _state.update { it.copy(archiveConn = ArchiveConn.Failed("Stopped. Retry, or change the PC's address or pass code in Connection settings."), serverCheck = null) }
    }

    /** The page itself failed to load (the PC went away after the check). */
    fun serverPageFailed(why: String) {
        val base = server()?.base ?: ""
        _state.update { it.copy(archiveConn = ArchiveConn.Failed("The Star Archive page at $base didn't load: $why. FitsMate may have closed on the PC, or the connection dropped.")) }
    }

    /** Settings, where the PC's address and pass code are. */
    fun openConnectionSettings() {
        serverJob?.cancel(); serverJob = null
        _state.update { it.copy(screen = Screen.Settings) }
    }

    /** Uploads the selected nights to the PC, which files them into the Star Archive. */
    fun copyToServer(move: Boolean) {
        val s = server() ?: run { _state.update { it.copy(error = "Set up the Star Archive server first: in Settings (bottom bar), under Star Archive on PC.") }; return }
        val source = app.fitsmate.core.FolderScheme.clean(repo.brand)
        prefs.edit().putString("destKind", "server").apply()
        transfer("Star Archive on PC", move, after = { r -> if (r.copied + r.skipped > 0) withContext(Dispatchers.IO) { s.fileUploads() } }) { ServerDestination(s, source) }
    }

    /**
     * Field to home: sends this stack's subs (with their darks) and the phone's own stack to the PC,
     * which files them into the Star Archive and makes the full stack. The phone's stack goes into
     * the object's Stacked folder as `…_phone…`, beside the PC's.
     */
    fun sendStackToServer(session: Session) {
        val s = server() ?: run { _state.update { it.copy(error = "Set up the Star Archive server first: in Settings (bottom bar), under Star Archive on PC.") }; return }
        fun say(msg: String) = _state.update { it.copy(stack = it.stack.copy(sentToPc = msg)) }
        viewModelScope.launch {
            try {
                say("Sending the phone's stack to the PC…")
                val dir = File(getApplication<Application>().cacheDir, "tosend").apply { deleteRecursively(); mkdirs() }
                val files = ArrayList<File>()
                writeStack(session) { name, _, body -> File(dir, name).also { f -> f.outputStream().buffered().use(body); files += f } }
                val target = app.fitsmate.core.FolderScheme.clean(session.title)
                withContext(Dispatchers.IO) {
                    for (f in files) {
                        // FitsMate_M 31_120x_winsorized_v2.fits -> FitsMate_M 31_120x_winsorized_phone_v2.fits
                        val tag = app.fitsmate.core.stack.Stacker.VERSION_TAG
                        val base = f.name.substringBeforeLast('.')
                        val named = (if (base.endsWith(tag)) base.removeSuffix(tag) + "_phone" + tag else base + "_phone") + "." + f.name.substringAfterLast('.')
                        f.inputStream().use { s.upload("${ArchiveServerClient.PHONE_STACKS}/$target/$named", f.length(), it) {} }
                    }
                }
                // The subs (left-out ones stay behind) and their darks.
                val sessions = stackSessions(session)
                val darks = sessions.mapNotNull { x -> matchDark(x)?.let { x.path to listOf(it.dark) } }.toMap()
                val lights = sessions.flatMap { stackFrames(it) }.map { it.path }.toSet()
                val darkPaths = darks.values.flatten().map { it.path }.toSet()
                val plan = CopyPlan(CopyPlan.of(sessions, includeThumbnails = false, darks = darks).items.filter { it.entry.path in lights || it.entry.path in darkPaths })
                val source = app.fitsmate.core.FolderScheme.clean(repo.brand)
                val r = repo.copy(plan, { ServerDestination(s, source) }, emptySet()) { p -> say("Sending subs to the PC: ${p.filesDone} of ${p.filesTotal}…") }
                withContext(Dispatchers.IO) { s.fileUploads(stack = true) }
                say("Sent the stack and ${r.copied + r.skipped} subs" + (if (r.failed.isNotEmpty()) " (${r.failed.size} failed)" else "") +
                    ". The PC is filing and stacking them: follow it under Star Archive on PC.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Sending to the PC stopped: ${e.message}. Send again to carry on; what arrived is skipped.")
            }
        }
    }

    fun cancelCopy() {
        copyJob?.cancel()
        _state.update { it.copy(transfer = it.transfer?.copy(cancelled = true)) }
    }

    fun dismissCopy() = _state.update { it.copy(transfer = null) }

    fun findScopes() {
        viewModelScope.launch {
            _state.update { it.copy(scanProgress = 0f, scanResults = null, error = null) }
            try {
                val found = repo.findScopes { done, total -> _state.update { it.copy(scanProgress = done.toFloat() / total) } }
                _state.update { it.copy(scanResults = found) }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e.toString()) }
            } finally {
                _state.update { it.copy(scanProgress = null) }
            }
        }
    }

    fun connectTo(host: String) {
        setHost(host)
        connect()
    }

    fun connect() = task {
        repo.connect(_state.value.host)
        prefs.edit().putString("host", _state.value.host).apply()
        val sessions = repo.scan()
        _state.update { it.copy(sessions = sessions, screen = Screen.Sessions, selected = emptySet()) }
    }

    fun refresh() = task {
        val sessions = repo.scan()
        _state.update { st -> st.copy(sessions = sessions, selected = st.selected.filter { p -> sessions.any { it.path == p } }.toSet()) }
    }

    fun open(screen: Screen) = _state.update { it.copy(screen = screen) }

    /** The bottom bar tab that a screen belongs to. */
    fun tabOf(s: UiState): Tab = when (s.screen) {
        Screen.Connect, Screen.Sessions, is Screen.SessionDetail, is Screen.Preview, is Screen.Review -> Tab.TELESCOPE
        Screen.StackHome, is Screen.Stack, is Screen.Files -> Tab.STACK
        Screen.Server -> Tab.ARCHIVE
        Screen.Settings -> Tab.SETTINGS
    }

    /** Each tab's last screen, so going back to a tab finds the nights or the running stack where they were. */
    private val tabWork = mutableMapOf<Tab, Screen>()

    fun goTab(tab: Tab) {
        val s = _state.value
        val here = tabOf(s)
        tabWork[here] = s.screen
        if (tab == here && tab == Tab.ARCHIVE && s.archiveConn is ArchiveConn.Failed) { openServer(); return }
        if (tab == here) {
            // A second tap: the tab's first page (not while a stack is running or files are copying).
            val home = when (tab) { Tab.TELESCOPE -> if (s.sessions.isNotEmpty()) Screen.Sessions else Screen.Connect; Tab.STACK -> Screen.StackHome; else -> s.screen }
            if (!(s.screen is Screen.Stack && s.stack.running)) _state.update { it.copy(screen = home) }
            return
        }
        when (tab) {
            Tab.ARCHIVE -> if (s.serverSet) { _state.update { it.copy(serverHash = "") }; openServer() }
                else _state.update { it.copy(screen = Screen.Settings, serverCheck = "Type the PC's address and pass code below to open the Star Archive.") }
            else -> {
                val work = tabWork[tab]?.takeIf { w ->
                    when (w) {
                        Screen.Sessions, is Screen.SessionDetail, is Screen.Preview, is Screen.Review -> s.sessions.isNotEmpty()
                        is Screen.Stack -> s.sessions.isNotEmpty() || s.stack.running
                        else -> true
                    }
                }
                val first = when (tab) { Tab.TELESCOPE -> if (s.sessions.isNotEmpty()) Screen.Sessions else Screen.Connect; Tab.STACK -> Screen.StackHome; else -> Screen.Settings }
                _state.update { it.copy(screen = work ?: first) }
            }
        }
    }

    /** Picture settings: the Star Archive page's settings (signature, logo, info box), on the PC. */
    fun openPictureSettings() {
        if (!_state.value.serverSet) { _state.update { it.copy(serverCheck = "Type the PC's address and pass code first.") }; return }
        _state.update { it.copy(serverHash = "#settings") }
        openServer()
    }

    fun back(): Boolean {
        val s = _state.value
        if (s.screen == Screen.Sessions && (s.selected.isNotEmpty() || s.selectionMode)) { clearSelection(); return true }
        val next = when (val sc = s.screen) {
            is Screen.Files -> sc.back
            is Screen.Preview -> Screen.SessionDetail(sc.session)
            is Screen.Review -> { stopAnalysing(); Screen.SessionDetail(sc.session) }
            is Screen.Stack -> { if (s.stack.running) return true; Screen.SessionDetail(sc.session) }
            is Screen.SessionDetail -> Screen.Sessions
            Screen.Sessions -> {
                if (s.copying) return true
                viewModelScope.launch { repo.disconnect() }; Screen.Connect
            }
            Screen.Connect -> return false
            Screen.Server, Screen.StackHome, Screen.Settings -> Screen.Connect
        }
        _state.update { it.copy(screen = next) }
        return true
    }

    /**
     * Shows single files picked with the file picker or sent by another app ("Open with" or
     * Share), without connecting to a telescope or opening a whole folder.
     */
    fun openFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val resolver = getApplication<Application>().contentResolver
        val files = uris.distinct().map { uri ->
            var name: String? = null
            var size = -1L
            runCatching {
                resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        name = c.getString(0)
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
            }
            OpenedFile(uri, name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file.fits", size)
        }
        _state.update { st ->
            // Opening more files from the viewer replaces them rather than stacking viewers up.
            val back = (st.screen as? Screen.Files)?.back ?: st.screen
            st.copy(screen = Screen.Files(files, 0, back))
        }
    }

    fun showFile(index: Int) = _state.update { st ->
        val sc = st.screen as? Screen.Files ?: return@update st
        st.copy(screen = sc.copy(index = index.coerceIn(0, sc.files.lastIndex)))
    }

    suspend fun fits(file: OpenedFile): FitsImage = repo.fitsPreview(file.uri)

    suspend fun cached(entry: RemoteEntry): File = repo.cached(entry)
    suspend fun fits(entry: RemoteEntry): FitsImage = repo.fitsPreview(entry)
    suspend fun shotsInfo(session: Session): ShotsInfo? = repo.shotsInfo(session)

    private fun task(block: suspend () -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e.toString()) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    override fun onCleared() {
        // viewModelScope is already cancelled here, so close the FTP session on a plain thread.
        Thread { kotlinx.coroutines.runBlocking { repo.disconnect() } }.start()
    }

    companion object {
        const val DEFAULT_FILTER = "Lights"
    }
}
