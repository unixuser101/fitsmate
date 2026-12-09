package app.fitsmate.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.fitsmate.core.DwarfNames
import app.fitsmate.core.FileKind
import app.fitsmate.core.fileKindOf
import app.fitsmate.core.RemoteEntry
import app.fitsmate.core.Session
import app.fitsmate.core.SessionKind
import app.fitsmate.core.stack.RejectMethod
import java.io.File
import kotlin.math.abs
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import java.time.format.DateTimeFormatter
import javax.swing.JFileChooser

private val dateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")

fun main(args: Array<String>) {
    // Windows Task Scheduler's daily run: back up without opening the window.
    if ("--backup" in args) kotlin.system.exitProcess(BackupManager.runHeadless())
    gui(args)
}

private fun gui(args: Array<String>) = application {
    // Explorer's "Open with FitsMate" (and double-clicking a .fits file) passes the file paths here.
    val state = remember { AppState().apply { openFiles(args.filter { !it.startsWith("-") }.map(::File)) } }
    Window(
        onCloseRequest = ::exitApplication,
        title = "FitsMate",
        state = rememberWindowState(size = DpSize(1280.dp, 860.dp)),
        icon = runCatching { painterResource("icon.png") }.getOrNull(),
    ) {
        MaterialTheme(colorScheme = darkColorScheme()) {
            Surface(Modifier.fillMaxSize()) { CompositionLocalProvider(LocalExit provides ::exitApplication) { App(state) } }
        }
    }
}

/** Closes the app; the update script waits for this before installing. */
val LocalExit = staticCompositionLocalOf<() -> Unit> { { kotlin.system.exitProcess(0) } }

/** Swing folder picker; returns null if cancelled. */
fun pickFolder(title: String, start: File? = null): File? {
    val c = JFileChooser(start ?: File(System.getProperty("user.home")))
    c.dialogTitle = title
    c.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    c.approveButtonText = "Use this folder"
    return if (c.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) c.selectedFile else null
}

/** The system's own Open dialog for a program (.exe on Windows); null if cancelled. */
fun pickProgram(title: String, start: File? = null): File? {
    val d = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.LOAD)
    start?.takeIf { it.isDirectory }?.let { d.directory = it.path }
    if (System.getProperty("os.name").startsWith("Windows")) d.file = "*.exe"
    d.isVisible = true
    return d.file?.let { File(d.directory, it) }?.takeIf { it.isFile }
}

/** Swing picker for one file; null if cancelled. */
fun pickFile(title: String, start: File? = null): File? {
    val c = JFileChooser(start?.takeIf { it.isDirectory } ?: File(System.getProperty("user.home")))
    c.dialogTitle = title
    c.fileSelectionMode = JFileChooser.FILES_ONLY
    return if (c.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) c.selectedFile else null
}

/** Swing picker for one or more FITS files; empty if cancelled. */
fun pickFitsFiles(start: File? = null): List<File> {
    val c = JFileChooser(start ?: File(System.getProperty("user.home")))
    c.dialogTitle = "Open FITS files"
    c.fileSelectionMode = JFileChooser.FILES_ONLY
    c.isMultiSelectionEnabled = true
    c.fileFilter = javax.swing.filechooser.FileNameExtensionFilter("FITS images (*.fits, *.fit, *.fts)", "fits", "fit", "fts")
    return if (c.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) c.selectedFiles.toList() else emptyList()
}

/** The system's own Save dialog (with a Save button), suggesting [name] in [dir]. */
fun pickSaveFile(title: String, name: String, dir: File? = null): File? {
    val d = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.SAVE)
    d.directory = (dir ?: File(System.getProperty("user.home"))).path
    d.file = name
    d.isVisible = true
    val f = d.file ?: return null
    return File(d.directory, f)
}

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toDouble())
    b >= 1L shl 10 -> "%.0f KB".format(b / 1024.0)
    else -> "$b B"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(state: AppState) {
    if (state.showStackLog) StackLogWindow(state)
    Column(Modifier.fillMaxSize()) {
        state.update?.let { n ->
            val exit = LocalExit.current
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val p = state.updating
                if (p != null) {
                    Text(if (p < 1f) "Downloading build $n… ${(p * 100).toInt()}%" else "Installing build $n. FitsMate will restart.", Modifier.weight(1f))
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.width(200.dp))
                } else {
                    Text("FitsMate build $n is available (you have ${BuildInfo.BUILD}).", Modifier.weight(1f))
                    if (state.canSelfUpdate) {
                        Button(onClick = { state.updateNow(exit) }) { Text("Update now") }
                        TextButton(onClick = { state.openDownloadPage() }) { Text("What's new") }
                    } else TextButton(onClick = { state.openDownloadPage() }) { Text("Download") }
                }
            }
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Box(Modifier.weight(1f)) {
            when (val s = state.screen) {
                Screen.Connect -> ConnectScreen(state)
                Screen.Sessions -> SessionsScreen(state)
                is Screen.Detail -> DetailScreen(state, s.session)
                is Screen.Review -> ReviewScreen(state, s.session, s.index)
                is Screen.Stack -> StackScreen(state, s.session)
                is Screen.Planetary -> PlanetaryScreen(state, s.session, s.video)
                Screen.Batch -> BatchScreen(state)
                Screen.Library -> LibraryScreen(state)
                is Screen.Combine -> CombineScreen(state, s)
                is Screen.Files -> FilesScreen(state, s.files, s.index)
            }
        }
    }
    state.error?.let { e ->
        AlertDialog(onDismissRequest = { state.error = null }, confirmButton = { TextButton(onClick = { state.error = null }) { Text("OK") } }, title = { Text("Something went wrong") }, text = { Text(e) })
    }
    state.notice?.let { n ->
        AlertDialog(onDismissRequest = { state.notice = null }, confirmButton = { TextButton(onClick = { state.notice = null }) { Text("OK") } }, text = { Text(n) })
    }
    state.copyJob?.let { CopyDialog(state, it) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, state: AppState, back: Boolean = true, actions: @Composable () -> Unit = {}, content: @Composable (Modifier) -> Unit) {
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { if (back) IconButton(onClick = { state.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                actions()
                // On every screen, as on the phone: signature, logo and info box for Final pictures.
                TextButton(onClick = { state.openPictureSettings() }) { Text("⚙ Picture settings") }
            },
        )
    }) { pad -> content(Modifier.padding(pad)) }
}

@Composable
fun ConnectScreen(state: AppState) {
    Page("FitsMate", state, back = false) { mod ->
        Column(mod.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).width(640.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            state.ingestInto?.let { into ->
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.small) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Adding new subs to ${into.path}", fontWeight = FontWeight.SemiBold)
                        Text("Connect your telescope below (or open its USB folder), tick the nights to add, then press Add to archive. " +
                            "They are filed as Object\\Scope\\Date\\lights with matching darks; stacks and failed subs are skipped.", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { state.cancelIngest(); state.libraryRoot?.let(state::openLibraryAt) }) { Text("Cancel, back to Library") }
                    }
                }
            }
            // At start only the Library and the server; telescopes, folders and FITS files come from the
            // Library's Other tools (or from here before there is an archive).
            val full = state.showTools || state.ingestInto != null
            Text("Library", style = MaterialTheme.typography.titleMedium)
            Text("Your image archive on this PC as object → telescope → night. Tick what to stack, or build a clean archive from it.",
                style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                state.libraryRoot?.let { f -> Button(onClick = { state.openLibraryAt(f) }, enabled = !state.busy) { Text("Open Library: ${f.path}") } }
                if (state.libraryRoot == null) Button(onClick = { pickFolder("Your archive folder (for example D:\\Astronomy\\Star Data)", state.lastFolder)?.let(state::openLibraryAt) }, enabled = !state.busy) { Text("Open Library…") }
                else OutlinedButton(onClick = { pickFolder("Your archive folder", state.libraryRoot)?.let(state::openLibraryAt) }, enabled = !state.busy) { Text("Another archive…") }
            }
            ServerPanel(state)
            BackupPanel(state)
            if (!full && state.libraryRoot == null) {
                HorizontalDivider()
                TextButton(onClick = { state.showTools = true }) { Text("Other tools: connect a telescope, open a folder or FITS files, combine stacks…") }
            }
            if (full) {
                HorizontalDivider()
                Text("Copy, review and stack your DWARF and Seestar images.", style = MaterialTheme.typography.titleMedium)
                Text("Join the telescope's WiFi on this computer (or the network it uses in station mode), then find it or type its address.", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { state.findScopes() }, enabled = state.scanProgress == null && !state.busy) { Text("Find my telescope") }
                    state.scanProgress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.width(200.dp)) }
                }
                state.scanResults?.let { found ->
                    if (found.isEmpty()) Text("No telescope found on this network.", color = MaterialTheme.colorScheme.error)
                    for (f in found) OutlinedButton(onClick = { state.connect(f.host) }) { Text("${f.brand ?: "FTP server"} at ${f.host}") }
                }
                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(state.host, { state.host = it }, label = { Text("Telescope address") }, singleLine = true, modifier = Modifier.width(260.dp))
                    Button(onClick = { state.connect() }, enabled = !state.busy) { Text("Connect") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = state.host == "192.168.88.1", onClick = { state.host = "192.168.88.1" }, label = { Text("DWARF hotspot 192.168.88.1") })
                    FilterChip(selected = state.host == "10.0.0.1", onClick = { state.host = "10.0.0.1" }, label = { Text("Seestar hotspot 10.0.0.1") })
                }
                HorizontalDivider()
                Text("Or work on copies already on this computer or a USB drive:", style = MaterialTheme.typography.bodyMedium)
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Suggested folder layout", style = MaterialTheme.typography.titleSmall)
                        Text("Target\\Scope\\Date\\lights   (darks and flats folders beside lights)", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Text("M31\\S50\\2026-12-02\\lights\nM31\\DwarfMini\\2026-12-03\\lights\nM31\\DwarfMini\\2026-12-03\\darks", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Text("Use the date the night started, year first (2026-12-02) or day first (02-12-2026). Open the top folder (or the target's folder) and FitsMate groups every night and scope of a target, so you can stack them together. Copying from a telescope files subs this way for you.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedButton(onClick = { pickFolder("Open a folder of telescope files", state.lastFolder)?.let { state.openLocal(it) } }, enabled = !state.busy) { Text("Open a folder…") }
                state.lastFolder?.let { f -> TextButton(onClick = { state.openLocal(f) }) { Text("Reopen ${f.path}") } }
                OutlinedButton(onClick = { state.openFiles(pickFitsFiles(state.lastFileFolder)) }) { Text("Open FITS files…") }
                OutlinedButton(onClick = { pickFolder("A folder of stacked images (FITS) to combine", state.lastCombineFolder ?: state.lastStackFolder)?.let { state.openCombine(it) } }, enabled = !state.busy) { Text("Combine stacked images…") }
                Text("Already have stacks from other nights, scopes or apps? Put the FITS files in one folder: FitsMate aligns them and averages them, weighting each by its noise so deeper stacks count for more.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (state.ingestInto == null) TextButton(onClick = { state.showTools = false }) { Text("Hide other tools") }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Build ${BuildInfo.BUILD}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { state.checkForUpdate(manual = true) }) { Text("Check for update") }
            }
        }
    }
}

private val filters = listOf("Lights", "Darks", "Other", "All")

private fun matches(filter: String, s: Session) = when (filter) {
    "Lights" -> s.kind == SessionKind.ASTRO || s.kind == SessionKind.RESTACK
    "Darks" -> s.kind == SessionKind.DARK || s.kind == SessionKind.CALIBRATION
    "Other" -> s.kind != SessionKind.ASTRO && s.kind != SessionKind.RESTACK && s.kind != SessionKind.DARK && s.kind != SessionKind.CALIBRATION
    else -> true
}

@Composable
fun Thumb(state: AppState, entry: RemoteEntry?, modifier: Modifier) {
    val img by produceState<ImageBitmap?>(null, entry?.path) {
        value = entry?.let { e ->
            runCatching {
                if (DwarfNames.parseFrame(e.name) != null || e.name.endsWith(".fit", true) || e.name.endsWith(".fits", true)) state.fits(e, 400).image else state.image(e)
            }.getOrNull()
        }
    }
    Box(modifier.background(Color(0xFF0B1020)), contentAlignment = Alignment.Center) {
        val i = img
        if (i != null) Image(i, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (entry != null) CircularProgressIndicator(Modifier.size(24.dp))
    }
}

@Composable
fun SessionsScreen(state: AppState) {
    val shown = state.sessions.filter { matches(state.filter, it) }
    Page(state.sourceName, state, actions = {
        if (state.isLocal) TextButton(onClick = { state.openLibrary() }, enabled = !state.busy) { Text("Library") }
        TextButton(onClick = { state.refresh() }) { Text("Refresh") }
    }) { mod ->
        Column(mod.fillMaxSize()) {
            if (state.selected.isEmpty() && state.sessions.count { it.kind == SessionKind.ASTRO && it.lightFrames.isNotEmpty() } >= 2)
                Text("To combine nights or folders into one stack, tick them and press Stack together.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                for (f in filters) FilterChip(selected = state.filter == f, onClick = { state.filter = f }, label = { Text("$f (${state.sessions.count { matches(f, it) }})") })
            }
            val targets = if (state.isLocal) state.batchTargets() else emptyList()
            if (targets.isNotEmpty() && state.selected.isEmpty()) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { state.openLibrary() }) { Text("Library") }
                OutlinedButton(onClick = { state.startBatch(targets) }, enabled = !state.batchRunning) { Text("Batch: stack ${if (targets.size == 1) "this target" else "all ${targets.size} targets"}") }
                Text("Checks the subs (${state.strictness.label}), stacks every night and scope of each target, auto-crops and saves FITS, JPG and log in each target's folder. " +
                    "Stacks, failed subs and copies of the same sub are skipped, and broadband and dual-band subs are stacked apart. No questions asked.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyVerticalGrid(GridCells.Adaptive(240.dp), Modifier.weight(1f).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(shown, key = { it.path }) { s ->
                    val sel = s.path in state.selected
                    Card(Modifier.clickable { state.screen = Screen.Detail(s) }.then(if (sel) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium) else Modifier)) {
                        Box {
                            Thumb(state, s.thumbnail, Modifier.fillMaxWidth().aspectRatio(4f / 3f))
                            Checkbox(sel, { state.toggleSelected(s) }, Modifier.align(Alignment.TopEnd))
                            if (s.lightFrames.isNotEmpty()) ScopeBadge(state, s, onImage = true, modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
                        }
                        Column(Modifier.padding(10.dp)) {
                            Text(s.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(s.info.takenAt?.format(dateFormat), s.info.lens?.name, "${s.lightFrames.size} frames".takeIf { s.lightFrames.isNotEmpty() }, formatBytes(s.totalBytes)).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            if (state.selected.isNotEmpty()) {
                HorizontalDivider()
                val chosen = state.selectedSessions
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${chosen.size} selected, ${formatBytes(chosen.sumOf { it.totalBytes })}", Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(state.includeDarks, { state.includeDarks = it }); Text("Matching darks") }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(state.stackedOnly, { state.stackedOnly = it }); Text("Stacked results only") }
                    if (!state.isLocal) {
                        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(state.organise, { state.organise = it }); Text("File as Target\\Scope\\Date") }
                        if (state.organise) {
                            LaunchedEffect(state.brand) { if (state.scopeName.isBlank()) state.scopeName = state.defaultScopeName() }
                            OutlinedTextField(state.scopeName, { state.scopeName = it }, label = { Text("Scope name") }, singleLine = true, modifier = Modifier.width(150.dp))
                        }
                    }
                    val lightSel = chosen.filter { it.lightFrames.isNotEmpty() }
                    if (lightSel.size >= 2) Button(onClick = { state.openStack(lightSel.first(), lightSel.drop(1)) }) { Text("Stack ${lightSel.size} together") }
                    state.ingestInto?.let { into -> Button(onClick = { state.ingestSelected() }) { Text("Add ${chosen.size} to archive ${into.name}") } }
                    Button(onClick = { pickFolder("Copy to…", state.lastDestination)?.let { state.copySelected(it, move = false) } }) { Text("Copy to folder…") }
                    OutlinedButton(onClick = { pickFolder("Move to…", state.lastDestination)?.let { state.copySelected(it, move = true) } }, enabled = !state.isLocal) { Text("Move to folder…") }
                    TextButton(onClick = { state.selected = emptySet() }) { Text("Clear") }
                }
            }
        }
    }
}

@Composable
fun CopyDialog(state: AppState, job: CopyJob) {
    val done = job.result != null || job.error != null
    AlertDialog(
        onDismissRequest = { if (done) state.copyJob = null },
        title = { Text(if (job.move) "Moving to ${job.destination}" else "Copying to ${job.destination}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val p = job.progress
                if (!done && p != null) {
                    LinearProgressIndicator(progress = { if (p.bytesTotal > 0) p.bytesDone.toFloat() / p.bytesTotal else 0f }, modifier = Modifier.fillMaxWidth())
                    Text("File ${p.filesDone + 1} of ${p.filesTotal} · ${formatBytes(p.bytesDone)} of ${formatBytes(p.bytesTotal)}")
                    p.currentFile?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                job.result?.let { r ->
                    Text("Copied ${r.copied} files (${formatBytes(r.bytes)}), skipped ${r.skipped} already there." + if (r.deleted > 0) " Deleted ${r.deleted} from the telescope." else "")
                    r.deleteRefused?.let { Text("Not deleted from the telescope: $it", color = MaterialTheme.colorScheme.error) }
                    if (r.failed.isNotEmpty()) Text("Failed: " + r.failed.take(5).joinToString("\n"), color = MaterialTheme.colorScheme.error)
                }
                job.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (done) Row {
                if (state.ingestInto != null && job.result != null) Button(onClick = { state.finishIngest() }) { Text("Back to Library") }
                TextButton(onClick = { state.openFolder(File(job.destination)) }) { Text("Open folder") }
                TextButton(onClick = { state.copyJob = null }) { Text("Close") }
            } else TextButton(onClick = { state.cancel() }) { Text("Cancel") }
        },
    )
}

/** Half size, full resolution or drizzle, with what each means. */
@Composable
fun ResolutionChooser(state: AppState, enabled: Boolean = true) {
    Text("Resolution", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (r in app.fitsmate.core.stack.Resolution.entries) FilterChip(selected = state.stackResolution == r, onClick = { state.chooseResolution(r) }, enabled = enabled, label = { Text(r.label) })
    }
    val r = state.stackResolution
    Text(when (r) {
                        app.fitsmate.core.stack.Resolution.AUTO -> "Full resolution where there is room, else half size."
                        app.fitsmate.core.stack.Resolution.HALF -> "One pixel per 2×2 colour cell: half the width and height. Fastest, but softer."
                        app.fitsmate.core.stack.Resolution.FULL -> "Every sensor pixel, interpolated as Siril and DeepSkyStacker do. Sharper stars; slower."
                        app.fitsmate.core.stack.Resolution.DRIZZLE -> "Bayer drizzle at twice the sensor's size: the sharpest, for 50+ subs that moved a little between them. Noisier with few subs."
                    }, style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = state.removeGradient, onCheckedChange = { state.chooseRemoveGradient(it) }, enabled = enabled)
        Text("Remove gradients: light pollution, moonlight and vignetting, and make the sky neutral grey", style = MaterialTheme.typography.bodySmall)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = state.colourCalibrate, onCheckedChange = { state.chooseColourCalibrate(it) }, enabled = enabled)
        Text("Calibrate colours on the stars: plate solve, then match the stars' colours to the Gaia catalogue", style = MaterialTheme.typography.bodySmall)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = state.gaiaDownload, onCheckedChange = { state.chooseGaiaDownload(it) }, enabled = enabled)
        Text("Download deeper Gaia stars for each stack (to magnitude 16, needs internet)", style = MaterialTheme.typography.bodySmall)
    }
    Text("The built-in catalogue (to magnitude 12.5) solves fields of about 1° and wider: smart telescopes, and refractors up to about 400 mm with a typical camera. Turn this on for smaller fields (long focal lengths, small sensors or crops), for a field that would not plate solve, or for finer colour calibration on many more stars, each with Gaia's own colour. Each field downloads up to 2 MB once from ESA's Gaia archive (or CDS) and is kept for next time; without internet the built-in catalogue is used.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 48.dp))
}

@Composable
fun DetailScreen(state: AppState, session: Session) {
    val dark by produceState<String?>(null, session.path) { value = runCatching { state.matchDark(session) }.getOrNull()?.let { m -> m.dark.name + (m.scaledFrom?.let { " (%.0f s, scaled to the lights)".format(it) } ?: "") } }
    val flats = remember(session.path) { runCatching { state.matchFlats(session) }.getOrNull()?.describe() }
    LaunchedEffect(session.path) { state.restore(session) }
    Page(session.title, state) { mod ->
        Row(mod.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.weight(1.4f).fillMaxHeight()) { Thumb(state, session.mainImage, Modifier.fillMaxSize()) }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(session.path, style = MaterialTheme.typography.bodySmall)
                Text(listOfNotNull(session.info.takenAt?.format(dateFormat), session.info.lens?.name, session.info.exposureSeconds?.let { "%.0f s".format(it) }, session.info.gain?.let { "gain $it" }).joinToString(" · "))
                Text("${session.files.size} files, ${formatBytes(session.totalBytes)}")
                if (session.kind == SessionKind.ASTRO) Text(dark?.let { "Matching dark: $it" } ?: "Matching dark: none found for these settings.", style = MaterialTheme.typography.bodySmall)
                if (session.kind == SessionKind.ASTRO) Text(flats?.let { "Flats: $it" } ?: "Flats: none with this night's lights.", style = MaterialTheme.typography.bodySmall)
                if (session.lightFrames.isNotEmpty()) {
                    val marked = session.lightFrames.count { it.path in state.badFrames }
                    state.setChecks[session.path]?.let { c ->
                        Text("Analysed before: ${c.measured} of ${c.total} subs measured, ${c.leftOut} left out of the stack. Saved beside the subs in ${app.fitsmate.core.AnalysisCache.FILE_NAME}, so only new or changed subs are measured again.", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = { state.reviewAndAnalyse(session) }) { Text("Find bad subs: analyse ${session.lightFrames.size} light frames") }
                    OutlinedButton(onClick = { state.screen = Screen.Review(session, 0) }) { Text("Review ${session.lightFrames.size} light frames" + if (marked > 0) " ($marked left out of stack)" else "") }
                    OutlinedButton(onClick = { state.openStack(session) }, enabled = state.stackFrames(session).size >= 2) { Text("Stack ${state.stackFrames(session).size} good frames") }
                    val nights = state.otherNights(session)
                    if (nights.isNotEmpty()) Button(onClick = { state.openStack(session, nights) }) {
                        Text("Stack all ${nights.size + 1} nights of ${session.title} together (${state.stackFrames(session).size + nights.sumOf { state.stackFrames(it).size }} frames)")
                    }
                }
                val videos = state.planetaryVideos(session)
                if (videos.isNotEmpty()) {
                    Text("Planetary videos: stack the sharpest frames (lucky imaging)", style = MaterialTheme.typography.titleSmall)
                    for (v in videos.take(20)) OutlinedButton(onClick = { state.openPlanetary(session, v) }) { Text("Planetary stack: ${v.name} (${formatBytes(v.size)})") }
                }
                OutlinedButton(onClick = { state.selected = setOf(session.path); pickFolder("Copy to…", state.lastDestination)?.let { state.copySelected(it, false) } }) { Text("Copy this session to a folder…") }
                HorizontalDivider()
                for (f in session.files.sortedBy { it.name }.take(400)) Text("${f.name}  ${formatBytes(f.size)}" + if (f.path in state.badFrames) "  ✕ left out of stack" else "", style = MaterialTheme.typography.bodySmall,
                    color = if (f.path in state.badFrames) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReviewScreen(state: AppState, session: Session, index: Int) {
    val frames = session.lightFrames.sortedBy { it.name }
    if (frames.isEmpty()) { state.screen = Screen.Detail(session); return }
    val i = index.coerceIn(0, frames.lastIndex)
    val frame = frames[i]
    val bad = frame.path in state.badFrames
    var confirm by remember { mutableStateOf(false) }
    fun go(to: Int) { state.screen = (state.screen as? Screen.Review)?.copy(index = to.coerceIn(0, frames.lastIndex)) ?: Screen.Review(session, to.coerceIn(0, frames.lastIndex)) }
    val view by produceState<Result<FitsView>?>(null, frame.path) { value = runCatching { state.fits(frame) } }
    LaunchedEffect(frame.path) { frames.getOrNull(i + 1)?.let { runCatching { state.local(it) } } }
    LaunchedEffect(session.path) { state.restore(session) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val marked = frames.count { it.path in state.badFrames }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(if (state.isLocal) "Move $marked left-out files to the Recycle Bin?" else "Delete $marked left-out files?") },
        text = { Text(if (state.isLocal) "They go to the Recycle Bin, so you can restore them. Where that isn't possible they move to a \"rejected\" subfolder." else "They are deleted from ${state.brand}. This can't be undone.") },
        confirmButton = { TextButton(onClick = { confirm = false; state.deleteBad(session) }) { Text(if (state.isLocal) "Remove" else "Delete") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
    Page("${session.title}: frame ${i + 1} of ${frames.size}", state, actions = {
        val a = state.analysing
        if (a != null) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text("  Analysed ${a.first} of ${a.second}")
            TextButton(onClick = { state.stopAnalysing() }) { Text("Stop") }
        } else OutlinedButton(onClick = { state.analyse(session) }) { Text("Analyse all ${frames.size} subs") }
        Spacer(Modifier.width(8.dp))
        for (st in app.fitsmate.core.SequenceFlagger.Strictness.entries) {
            androidx.compose.foundation.TooltipArea(tooltip = {
                Surface(tonalElevation = 4.dp, shape = MaterialTheme.shapes.small) { Text(st.describe, Modifier.padding(8.dp).width(320.dp), style = MaterialTheme.typography.bodySmall) }
            }) {
                FilterChip(selected = state.strictness == st, onClick = { state.changeStrictness(session, st) }, enabled = a == null,
                    label = { Text(st.label) }, modifier = Modifier.padding(horizontal = 2.dp))
            }
        }
        Spacer(Modifier.width(8.dp))
        val backTo = (state.screen as? Screen.Review)?.back as? Screen.Stack
        if (backTo != null) Button(onClick = { state.screen = backTo }, enabled = a == null) { Text("Back to stack") }
        else Button(onClick = { state.openStack(session) }, enabled = a == null && frames.size - marked >= 2) { Text("Stack ${frames.size - marked} subs") }
        TextButton(onClick = { pickSaveFile("Save report", "FitsMate frames - ${session.title}.csv")?.let { state.saveCsv(session, it) } }) { Text("Save CSV") }
        var menu by remember { mutableStateOf(false) }
        Box {
            IconButton(onClick = { menu = true }) { Text("⋮", style = MaterialTheme.typography.titleLarge) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Put all $marked back in the stack") }, enabled = marked > 0, onClick = { menu = false; state.putAllBack(session) })
                DropdownMenuItem(text = { Text(if (state.isLocal) "Move the $marked left-out files to the Recycle Bin…" else "Delete the $marked left-out files from ${state.brand}…", color = MaterialTheme.colorScheme.error) },
                    enabled = marked > 0, onClick = { menu = false; confirm = true })
            }
        }
    }) { mod ->
        Row(mod.fillMaxSize().onKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) false else when (e.key) {
                Key.DirectionRight, Key.DirectionDown, Key.Spacebar -> { go(i + 1); true }
                Key.DirectionLeft, Key.DirectionUp -> { go(i - 1); true }
                Key.B, Key.Delete -> { state.toggleBad(frame.path); true }
                else -> false
            }
        }.focusRequester(focus).focusable()) {
            Column(Modifier.weight(1f).fillMaxHeight().padding(12.dp)) {
                if (marked > 0) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("$marked of ${frames.size} subs are left out of the stack. Your files are not touched.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { state.putAllBack(session) }) { Text("Put all back") }
                }
                Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black).then(if (bad) Modifier.border(3.dp, MaterialTheme.colorScheme.error) else Modifier), contentAlignment = Alignment.Center) {
                    when (val v = view) {
                        null -> CircularProgressIndicator()
                        else -> v.fold({ Image(it.image, frame.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }, { Text(it.message ?: "Can't open this frame", color = MaterialTheme.colorScheme.error) })
                    }
                }
                Text(frame.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                state.metrics[frame.path]?.let { m -> Text("FWHM %.2f px · b/a %.2f · %d stars · background %.0f · noise %.1f".format(m.fwhm, m.roundness, m.stars, m.background, m.noise), style = MaterialTheme.typography.bodySmall) }
                state.flagReasons[frame.path]?.let { Text("Flagged: " + it.joinToString("; "), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { go(i - 1) }, enabled = i > 0) { Text("◀ Prev") }
                    Button(onClick = { state.toggleBad(frame.path) }, colors = if (bad) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors()) { Text(if (bad) "Left out of stack: put back (B)" else "Leave out of stack (B)") }
                    OutlinedButton(onClick = { go(i + 1) }, enabled = i < frames.lastIndex) { Text("Next ▶") }
                    Text("Arrow keys step through frames.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.CenterVertically))
                }
            }
            FrameTable(state, frames, i, Modifier.width(660.dp).fillMaxHeight().padding(8.dp)) { go(it) }
        }
    }
}

/** Views FITS files opened on their own, with Prev / Next and the arrow keys for several. */
@Composable
fun FilesScreen(state: AppState, files: List<File>, index: Int) {
    val i = index.coerceIn(0, files.lastIndex)
    val file = files[i]
    var showHeader by remember { mutableStateOf(false) }
    val view by produceState<Result<FitsView>?>(null, file.path) { value = runCatching { state.fits(file) } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val title = if (files.size > 1) "${file.name} (${i + 1} of ${files.size})" else file.name
    Page(title, state, actions = {
        if (files.size >= 2) Button(onClick = { state.analyseFiles(files) }, enabled = !state.busy) { Text("Analyse these ${files.size} subs") }
        else {
            val siblings = remember(file.path) { file.absoluteFile.parentFile?.listFiles { f -> f.isFile && fileKindOf(f.name) == FileKind.FITS }.orEmpty().sortedBy { it.name } }
            if (siblings.size >= 2) Button(onClick = { state.analyseFiles(siblings) }, enabled = !state.busy) { Text("Analyse all ${siblings.size} subs in this folder") }
        }
        TextButton(onClick = { showHeader = !showHeader }) { Text(if (showHeader) "Image" else "FITS header") }
        TextButton(onClick = { state.openFiles(pickFitsFiles(file.parentFile)) }) { Text("Open…") }
    }) { mod ->
        Column(mod.fillMaxSize().padding(12.dp).onKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) false else when (e.key) {
                Key.DirectionRight, Key.DirectionDown, Key.Spacebar -> { state.showFile(i + 1); true }
                Key.DirectionLeft, Key.DirectionUp -> { state.showFile(i - 1); true }
                else -> false
            }
        }.focusRequester(focus).focusable()) {
            Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
                when (val v = view) {
                    null -> CircularProgressIndicator()
                    else -> v.fold(
                        { img ->
                            if (showHeader) Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).verticalScroll(rememberScrollState()).padding(12.dp)) {
                                img.header.cards.forEach { c ->
                                    Text("${c.key.padEnd(8)} ${c.value ?: ""}${c.comment?.let { "  / $it" } ?: ""}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                                }
                            } else Image(img.image, file.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        },
                        { Text("Could not open this FITS file: ${it.message}", color = MaterialTheme.colorScheme.error) },
                    )
                }
            }
            view?.getOrNull()?.let { Text("Auto-stretched preview, ${it.header.axis(1)} × ${it.header.axis(2)} · ${formatBytes(file.length())} · ${file.parent ?: ""}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
            if (files.size > 1) Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { state.showFile(i - 1) }, enabled = i > 0) { Text("◀ Prev") }
                OutlinedButton(onClick = { state.showFile(i + 1) }, enabled = i < files.lastIndex) { Text("Next ▶") }
                Text("Arrow keys step through files.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.CenterVertically))
            }
        }
    }
}

@Composable
fun StackScreen(state: AppState, session: Session) {
    val st = state.stack
    Page("Stack ${session.title}", state, actions = { TextButton(onClick = { state.startOver() }, enabled = !st.running) { Text("Start over") } }) { mod ->
        Row(mod.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.width(440.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val total = state.stackFrameCount(session)
                // The telescopes going into this stack, at a glance.
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val ins = state.stackSessions(session)
                    for (o in ins) LaunchedEffect(o.path) { state.identifyScope(o) }
                    val kinds = ins.mapNotNull { state.scopes[it.path] }.distinct()
                    for (k in kinds) ScopeBadge(state, ins.first { state.scopes[it.path] == k }, 34.dp)
                }
                Text("$total frames (subs you left out in the reviewer are not used).", style = MaterialTheme.typography.titleSmall)
                Text("Subtracts the matching dark, debayers, aligns on the stars (rotation, mosaics, other telescopes), matches brightness and colour, weights by noise and rejects outliers such as satellite trails and hot pixels.", style = MaterialTheme.typography.bodySmall)
                Text("Rejection method", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in RejectMethod.entries) FilterChip(selected = state.stackMethod == m, onClick = { state.stackMethod = m }, enabled = !st.running,
                        label = { Text(when (m) { RejectMethod.AUTO -> "Auto"; RejectMethod.WINSORIZED -> "Winsorized"; RejectMethod.GESDT -> "Gen. ESD" }) })
                }
                ResolutionChooser(state, enabled = !st.running)
                val sameTarget = state.otherNights(session)
                val otherSets = state.lightSets(session) - sameTarget.toSet()
                @Composable
                fun setRow(o: Session) = Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(o.path in state.stackExtra, { state.stackExtra = if (it) state.stackExtra + o.path else state.stackExtra - o.path }, enabled = !st.running)
                    ScopeIcon(state.scopes[o.path]?.kind ?: app.fitsmate.core.ScopeIdentity.Kind.OTHER, 26.dp, Modifier.padding(end = 6.dp))
                    LaunchedEffect(o.path) { state.identifyScope(o) }
                    Column {
                        Text((state.scopes[o.path]?.label?.let { "$it · " } ?: "") + o.title + (o.info.takenAt?.format(dateFormat)?.let { " · $it" } ?: "") + " · ${state.stackFrames(o).size} frames", style = MaterialTheme.typography.bodyMedium)
                        Text(o.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (sameTarget.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Other nights of ${session.title}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { state.stackExtra = state.stackExtra + sameTarget.map { it.path } }, enabled = !st.running) { Text("Tick all") }
                    }
                    for (o in sameTarget) setRow(o)
                }
                if (otherSets.isNotEmpty()) {
                    Text(if (sameTarget.isEmpty()) "Add other nights or light sets from this folder" else "Other light sets in this folder", style = MaterialTheme.typography.titleSmall)
                    Text("Tick any to combine them, whatever their folders are called. Frames that don't share stars with this set are left out.", style = MaterialTheme.typography.bodySmall)
                    for (o in otherSets) setRow(o)
                }
                Text("Other telescopes or folders", style = MaterialTheme.typography.titleSmall)
                for (f in state.stackFolders) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${f.name}: ${f.frames.size} frames from ${f.sessions} session(s)" + (if (f.darks > 0) ", darks matched" else "") + (if (f.flats.isNotEmpty()) ", flats found" else ""), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { state.removeStackFolder(f.id) }, enabled = !st.running) { Text("Remove") }
                }
                OutlinedButton(onClick = { pickFolder("Add frames from a folder", state.lastDestination)?.let { state.addStackFolder(session, it) } }, enabled = !st.running && !state.busy) { Text("Add frames from a folder…") }
                Text("For another telescope, copy its session to this computer first, then add that folder.", style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                SetChecks(state, session, st.running)
                HorizontalDivider()
                if (st.running) {
                    val p = st.progress
                    Text((if (st.nights > 1) "${st.nights} nights/sessions. " else "") + (p?.toString() ?: "Starting…"))
                    if (p != null && p.total > 0) LinearProgressIndicator(progress = { (p.done.toFloat() / p.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { state.cancel() }) { Text("Cancel") }
                        TextButton(onClick = { state.showStackLog = true }) { Text("Show details") }
                    }
                } else {
                    st.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (state.stackLog.isNotEmpty()) TextButton(onClick = { state.showStackLog = true }) { Text("Show stacking log") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { state.startStack(session) }, enabled = total >= 2 && state.analysing == null) { Text(if (st.result == null) "Start stacking" else "Stack again") }
                        OutlinedButton(onClick = { state.startStack(session, comet = true) }, enabled = total >= 3 && state.analysing == null) { Text("☄ Stack comet") }
                    }
                    Text("Stack comet: for a comet that moves against the stars. Finds the comet and follows it through the subs by their capture times, stacks once on the stars and once on the comet with the star trails removed, then puts the sharp comet back on the sharp stars.", style = MaterialTheme.typography.bodySmall)
                }
                StackResultPanel(state, state.stackFileName(session))
            }
            StackPreview(state)
        }
    }
}

private enum class Col(val title: String, val width: Int, val tip: String) {
    NUM("#", 36, "Capture order"),
    NAME("Frame", 150, "File name"),
    FWHM("FWHM px", 62, "Star size (full width at half maximum) in sensor pixels; lower is sharper"),
    FWHM_Z("FWHM z", 54, "How far this FWHM is from the typical frame (modified z-score); over 3 is flagged"),
    ROUND("b/a", 44, "Star roundness, minor/major axis; 1 is round, under 0.75 is flagged as elongated"),
    STARS("Stars", 50, "Stars measured"),
    STARS_Z("Stars z", 52, "How far the star count is from the typical frame; under -3 is flagged"),
    SKY("Sky", 56, "Sky background level"),
    NOISE("Noise", 50, "Sky noise"),
    STATUS("Status", 0, "Left out of the stack, and why it was flagged. Files are never touched by this."),
}

/** The analysis numbers, one row per frame, with headings; click a heading to sort. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FrameTable(state: AppState, frames: List<RemoteEntry>, current: Int, modifier: Modifier, go: (Int) -> Unit) {
    var sortBy by remember { mutableStateOf(Col.NUM) }
    var ascending by remember { mutableStateOf(true) }
    val measured = frames.filter { it.path in state.metrics }
    val z = remember(measured.size, frames) {
        val ms = measured.map { state.metrics[it.path]!! }
        val fz = app.fitsmate.core.SequenceFlagger.modifiedZ(ms.map { it.fwhm })
        val sz = app.fitsmate.core.SequenceFlagger.modifiedZ(ms.map { it.stars.toDouble() })
        measured.indices.associate { measured[it].path to (fz[it] to sz[it]) }
    }
    fun key(k: Int, f: RemoteEntry): Comparable<*>? {
        val m = state.metrics[f.path]
        return when (sortBy) {
            Col.NUM -> k
            Col.NAME -> f.name
            Col.FWHM -> m?.fwhm?.takeIf { it.isFinite() }
            Col.FWHM_Z -> z[f.path]?.first
            Col.ROUND -> m?.roundness?.takeIf { it.isFinite() }
            Col.STARS -> m?.stars
            Col.STARS_Z -> z[f.path]?.second
            Col.SKY -> m?.background
            Col.NOISE -> m?.noise
            Col.STATUS -> if (f.path in state.badFrames) 0 else 1
        }
    }
    val rows = frames.withIndex().map { it.index to it.value }.let { all ->
        val (has, missing) = all.partition { key(it.first, it.second) != null }
        @Suppress("UNCHECKED_CAST")
        val sorted = has.sortedWith(compareBy { key(it.first, it.second) as Comparable<Any> })
        (if (ascending) sorted else sorted.reversed()) + missing // unmeasured frames last
    }
    val listState = rememberLazyListState()
    LaunchedEffect(current, sortBy, ascending) {
        val r = rows.indexOfFirst { it.first == current }
        if (r >= 0) listState.animateScrollToItem((r - 5).coerceAtLeast(0))
    }
    val small = MaterialTheme.typography.bodySmall
    @Composable
    fun RowScope.cell(c: Col, text: String, color: Color = Color.Unspecified, bold: Boolean = false) {
        val m = if (c.width > 0) Modifier.width(c.width.dp) else Modifier.weight(1f)
        Text(text, m.padding(end = 4.dp), style = small, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (bold) FontWeight.SemiBold else null,
            textAlign = if (c == Col.NAME || c == Col.STATUS) null else androidx.compose.ui.text.style.TextAlign.End)
    }
    Column(modifier) {
        Text("${measured.size} of ${frames.size} measured" + if (measured.isEmpty()) ". Click Analyse all to fill in the numbers." else ". Click a heading to sort, a row to view the frame.",
            style = small, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(vertical = 6.dp, horizontal = 4.dp)) {
            for (c in Col.entries) {
                val arrow = if (sortBy == c) (if (ascending) " ▲" else " ▼") else ""
                androidx.compose.foundation.TooltipArea(tooltip = {
                    Surface(tonalElevation = 4.dp, shape = MaterialTheme.shapes.small) { Text(c.tip, Modifier.padding(8.dp), style = small) }
                }, modifier = if (c.width > 0) Modifier.width(c.width.dp) else Modifier.weight(1f)) {
                    Row(Modifier.fillMaxWidth().clickable { if (sortBy == c) ascending = !ascending else { sortBy = c; ascending = c != Col.STARS } }) {
                        cell(Col.STATUS, c.title + arrow, bold = true)
                    }
                }
            }
        }
        LazyColumn(Modifier.weight(1f), state = listState) {
            items(rows, key = { it.second.path }) { (k, f) ->
                val m = state.metrics[f.path]
                val bad = f.path in state.badFrames
                val err = MaterialTheme.colorScheme.error
                val reasons = state.flagReasons[f.path]
                val (fz, sz) = z[f.path] ?: (null to null)
                Row(Modifier.fillMaxWidth().background(if (k == current) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent).clickable { go(k) }.padding(vertical = 5.dp, horizontal = 4.dp)) {
                    cell(Col.NUM, "${k + 1}")
                    cell(Col.NAME, f.name)
                    cell(Col.FWHM, m?.fwhm?.takeIf { it.isFinite() }?.let { "%.2f".format(it) } ?: "–")
                    cell(Col.FWHM_Z, fz?.let { "%+.1f".format(it) } ?: "–", if ((fz ?: 0.0) > 3) err else Color.Unspecified)
                    cell(Col.ROUND, m?.roundness?.takeIf { it.isFinite() }?.let { "%.2f".format(it) } ?: "–", if ((m?.roundness ?: 1.0) < 0.75) err else Color.Unspecified)
                    cell(Col.STARS, m?.stars?.toString() ?: "–")
                    cell(Col.STARS_Z, sz?.let { "%+.1f".format(it) } ?: "–", if ((sz ?: 0.0) < -3) err else Color.Unspecified)
                    cell(Col.SKY, m?.let { "%.0f".format(it.background) } ?: "–")
                    cell(Col.NOISE, m?.let { "%.1f".format(it.noise) } ?: "–")
                    cell(Col.STATUS, when {
                        bad && reasons != null -> "✕ left out: " + reasons.joinToString("; ")
                        bad -> "✕ left out"
                        reasons != null -> "kept, flagged: " + reasons.joinToString("; ")
                        m != null -> "OK"
                        else -> ""
                    }, if (bad) err else if (reasons != null) MaterialTheme.colorScheme.tertiary else Color.Unspecified)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
        }
    }
}

/**
 * The stack with a crop box over it. Drag inside the box to move it, near an edge or corner to
 * resize it, or outside it to draw a new one. Outside the box is dimmed.
 */
@Composable
fun CropView(image: ImageBitmap, w: Int, h: Int, crop: app.fitsmate.core.stack.CropRect?, onCrop: (app.fitsmate.core.stack.CropRect?) -> Unit) {
    var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val current by androidx.compose.runtime.rememberUpdatedState(crop)
    // Where the image sits inside the box (ContentScale.Fit, centred).
    val scale = if (size.width == 0) 1f else minOf(size.width.toFloat() / w, size.height.toFloat() / h)
    val ox = (size.width - w * scale) / 2
    val oy = (size.height - h * scale) / 2
    fun toImage(p: androidx.compose.ui.geometry.Offset) = ((p.x - ox) / scale).coerceIn(0f, w.toFloat()) to ((p.y - oy) / scale).coerceIn(0f, h.toFloat())
    Box(Modifier.fillMaxSize().onSizeChanged { size = it }.pointerInput(w, h, scale) {
        var mode = 0 // bit flags: 1 left, 2 right, 4 top, 8 bottom; 16 move; 32 new box
        var startImg = 0f to 0f
        var start = current
        detectDragGestures(
            onDragStart = { p ->
                val (ix, iy) = toImage(p)
                startImg = ix to iy
                val c = current ?: app.fitsmate.core.stack.CropRect(0, 0, w, h)
                start = c
                val tol = 10f / scale
                val nearL = abs(ix - c.x) < tol; val nearR = abs(ix - (c.x + c.w)) < tol
                val nearT = abs(iy - c.y) < tol; val nearB = abs(iy - (c.y + c.h)) < tol
                val inside = ix > c.x - tol && ix < c.x + c.w + tol && iy > c.y - tol && iy < c.y + c.h + tol
                mode = 0
                if (inside) {
                    if (nearL) mode = mode or 1; if (nearR) mode = mode or 2
                    if (nearT) mode = mode or 4; if (nearB) mode = mode or 8
                    if (mode == 0) mode = 16
                } else mode = 32
            },
            onDrag = { change, _ ->
                change.consume()
                val (ix, iy) = toImage(change.position)
                val dx = ix - startImg.first; val dy = iy - startImg.second
                val c = start ?: return@detectDragGestures
                val n = when {
                    mode == 32 -> {
                        val x0 = minOf(startImg.first, ix); val y0 = minOf(startImg.second, iy)
                        app.fitsmate.core.stack.CropRect(x0.toInt(), y0.toInt(), abs(ix - startImg.first).toInt().coerceAtLeast(8), abs(iy - startImg.second).toInt().coerceAtLeast(8))
                    }
                    mode == 16 -> app.fitsmate.core.stack.CropRect((c.x + dx).toInt().coerceIn(0, w - c.w), (c.y + dy).toInt().coerceIn(0, h - c.h), c.w, c.h)
                    else -> {
                        var l = c.x.toFloat(); var r = (c.x + c.w).toFloat(); var t = c.y.toFloat(); var b = (c.y + c.h).toFloat()
                        if (mode and 1 != 0) l = (l + dx).coerceIn(0f, r - 8)
                        if (mode and 2 != 0) r = (r + dx).coerceIn(l + 8, w.toFloat())
                        if (mode and 4 != 0) t = (t + dy).coerceIn(0f, b - 8)
                        if (mode and 8 != 0) b = (b + dy).coerceIn(t + 8, h.toFloat())
                        app.fitsmate.core.stack.CropRect(l.toInt(), t.toInt(), (r - l).toInt(), (b - t).toInt())
                    }
                }
                onCrop(n)
            },
        )
    }) {
        Image(image, "Stacked image", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        val c = crop
        if (c != null && size.width > 0) androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val l = ox + c.x * scale; val t = oy + c.y * scale; val r = l + c.w * scale; val b = t + c.h * scale
            val dim = Color.Black.copy(alpha = 0.55f)
            val il = ox; val it = oy; val ir = ox + w * scale; val ib = oy + h * scale
            drawRect(dim, androidx.compose.ui.geometry.Offset(il, it), androidx.compose.ui.geometry.Size(ir - il, t - it))
            drawRect(dim, androidx.compose.ui.geometry.Offset(il, b), androidx.compose.ui.geometry.Size(ir - il, ib - b))
            drawRect(dim, androidx.compose.ui.geometry.Offset(il, t), androidx.compose.ui.geometry.Size(l - il, b - t))
            drawRect(dim, androidx.compose.ui.geometry.Offset(r, t), androidx.compose.ui.geometry.Size(ir - r, b - t))
            drawRect(Color(0xFFFFC107), androidx.compose.ui.geometry.Offset(l, t), androidx.compose.ui.geometry.Size(r - l, b - t), style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
            for ((hx, hy) in listOf(l to t, r to t, l to b, r to b)) drawRect(Color(0xFFFFC107), androidx.compose.ui.geometry.Offset(hx - 5, hy - 5), androidx.compose.ui.geometry.Size(10f, 10f))
        }
    }
}

/**
 * Before stacking: analyse every set going in (each night on each scope, judged on its own),
 * leave out the flagged subs, and show what was found per set.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SetChecks(state: AppState, session: Session, stacking: Boolean) {
    val sets = state.stackSessions(session)
    // Every set going into the stack is checked on its own, straight away: saved results are
    // reused, so only sets (or subs) never analysed before are measured.
    LaunchedEffect(sets.map { it.path }, stacking, state.analysing == null) { if (!stacking) state.autoCheck(sets) }
    val small = MaterialTheme.typography.bodySmall
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Bad subs left out", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        for (st in app.fitsmate.core.SequenceFlagger.Strictness.entries) {
            androidx.compose.foundation.TooltipArea(tooltip = {
                Surface(tonalElevation = 4.dp, shape = MaterialTheme.shapes.small) { Text(st.describe, Modifier.padding(8.dp).width(320.dp), style = small) }
            }) {
                FilterChip(selected = state.strictness == st, onClick = { state.changeStrictnessForStack(sets, st) }, enabled = state.analysing == null && !stacking,
                    label = { Text(st.label) }, modifier = Modifier.padding(start = 4.dp))
            }
        }
    }
    val a = state.analysing
    if (a != null) Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text("  Checking subs" + (state.analysingSet?.let { ", set ${it.first} of ${it.second}" } ?: "") + ": ${a.first} of ${a.second}", style = small, modifier = Modifier.weight(1f))
        TextButton(onClick = { state.stopAnalysing() }) { Text("Stop") }
    }
    for (o in sets) {
        val c = state.setChecks[o.path]
        val scheme = app.fitsmate.core.FolderScheme.parse(o.path)
        val name = listOfNotNull(scheme?.scope, scheme?.night?.toString() ?: o.info.takenAt?.format(dateFormat)).joinToString(" · ").ifEmpty { o.title }
        val detail = if (c == null) {
            val byHand = o.lightFrames.count { it.path in state.badFrames }
            if (a != null) "${o.lightFrames.size} subs, waiting to be checked" else "${o.lightFrames.size} subs, not checked" + if (byHand > 0) ", $byHand left out by hand" else ""
        } else {
            val why = c.result?.reasons?.values?.flatten()?.map { it.substringBefore(':') }?.groupingBy { it }?.eachCount()
                ?.entries?.sortedByDescending { it.value }?.joinToString(", ") { "${it.value} ${it.key}" }
            "${c.leftOut} of ${c.total} left out" + (if (!why.isNullOrEmpty()) " ($why)" else "") + (if (c.failed > 0) ", ${c.failed} unreadable" else "")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            ScopeIcon(state.scopes[o.path]?.kind ?: app.fitsmate.core.ScopeIdentity.Kind.OTHER, 22.dp, Modifier.padding(end = 6.dp))
            Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(150.dp))
            Text(detail, style = small, modifier = Modifier.weight(1f),
                color = if (c != null && c.leftOut > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { state.screen = Screen.Review(o, 0, back = state.screen) }, enabled = !stacking) { Text("Review") }
        }
    }
    Text("Each night on each scope is judged on its own. Your files are not touched: Review a set to put any sub back.", style = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** What stacking is doing right now, with the full log to copy or send when something looks wrong. */
@Composable
fun StackLogWindow(state: AppState) {
    val st = state.stack
    Window(onCloseRequest = { state.showStackLog = false }, title = "FitsMate: stacking", state = rememberWindowState(size = DpSize(1180.dp, 640.dp))) {
        MaterialTheme(colorScheme = darkColorScheme()) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Ticks once a second so the times move while a long stage runs.
                    val now by produceState(System.currentTimeMillis(), st.running) { while (st.running) { value = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } ; value = System.currentTimeMillis() }
                    fun mmss(ms: Long) = (ms / 1000).let { "%d:%02d".format(it / 60, it % 60) }
                    val end = if (st.running) now else st.finishedAt.takeIf { it > 0 } ?: now
                    val p = st.progress
                    Text(when {
                        st.running -> p?.toString() ?: "Starting…"
                        st.error != null -> st.error
                        st.result != null -> "Finished: ${st.result.stacked} subs stacked" + (st.took?.let { " $it" } ?: "") + "."
                        else -> "Not stacking."
                    }, style = MaterialTheme.typography.titleMedium)
                    if (st.running) {
                        if (p != null && p.total > 1) LinearProgressIndicator(progress = { (p.done.toFloat() / p.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Text(listOfNotNull(
                        p?.item?.takeIf { st.running }?.let { "File: $it" },
                        st.startedAt.takeIf { it > 0 }?.let { "Elapsed ${mmss(end - it)}" },
                        st.stageStartedAt.takeIf { it > 0 && st.running }?.let { "this stage ${mmss(end - it)}" },
                    ).joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val list = rememberLazyListState()
                    LaunchedEffect(state.stackLog.size) { if (state.stackLog.isNotEmpty()) list.scrollToItem(state.stackLog.lastIndex) }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (st.running || st.live != null) LiveView(st, Modifier.weight(1f).fillMaxHeight())
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF111111)).padding(8.dp)) {
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                                items(state.stackLog) { Text(it, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                    }
                    var copied by remember { mutableStateOf(false) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = {
                            java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(state.stackLogText()), null)
                            copied = true
                        }) { Text(if (copied) "Copied" else "Copy log") }
                        TextButton(onClick = { state.openFolder(state.perfLogDir.also { it.mkdirs() }) }) { Text("Performance log") }
                        if (st.running) OutlinedButton(onClick = { state.cancel() }) { Text("Cancel stacking") }
                        Spacer(Modifier.weight(1f))
                        Text("Also saved next to the stack when you save it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { state.showStackLog = false }) { Text(if (st.running) "Hide" else "Close") }
                    }
                }
            }
        }
    }
}

@Composable
fun BatchScreen(state: AppState) {
    val items = state.batch
    Page("Batch stacking", state, back = !state.batchRunning, actions = { TextButton(onClick = { state.startOver() }, enabled = !state.batchRunning) { Text("Start over") } }) { mod ->
        Column(mod.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val done = items.count { it.done }
            val ok = items.count { it.ok }
            Text(if (state.batchRunning) "Target ${minOf(done + 1, items.size)} of ${items.size}" else "Finished: $ok of ${items.size} target(s) stacked and saved.", style = MaterialTheme.typography.titleMedium)
            LinearProgressIndicator(progress = { if (items.isEmpty()) 0f else done.toFloat() / items.size }, modifier = Modifier.fillMaxWidth())
            if (state.batchRunning) {
                val a = state.analysing
                val p = state.stack.progress.takeIf { state.stack.running }
                Text(when {
                    a != null -> "Checking subs" + (state.analysingSet?.let { ", set ${it.first} of ${it.second}" } ?: "") + ": ${a.first} of ${a.second}"
                    p != null -> p.toString()
                    else -> "Starting…"
                }, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { state.cancelBatch() }) { Text("Cancel batch") }
                    TextButton(onClick = { state.showStackLog = true }) { Text("Show details") }
                }
                if (state.stack.running) LiveView(state.stack, Modifier.fillMaxWidth().height(360.dp))
            }
            HorizontalDivider()
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items) { it ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val first = it.sets.firstOrNull()
                        ScopeIcon(first?.let { f -> state.scopes[f.path]?.kind } ?: app.fitsmate.core.ScopeIdentity.Kind.OTHER, 26.dp, Modifier.padding(end = 8.dp))
                        LaunchedEffect(first?.path) { it.sets.forEach { s -> state.identifyScope(s) } }
                        Column(Modifier.weight(1f)) {
                            val scopes = it.sets.mapNotNull { s -> state.scopes[s.path]?.label }.distinct()
                            Text(it.target + (if (it.sets.isNotEmpty()) " · ${it.sets.size} set(s)" else "") + (if (it.stacks.isNotEmpty()) " · ${it.stacks.size} earlier stack(s)" else "") +
                                (if (scopes.isNotEmpty()) " · " + scopes.joinToString(", ") else ""), fontWeight = FontWeight.SemiBold)
                            Text(it.status, style = MaterialTheme.typography.bodySmall, color = when {
                                it.ok -> MaterialTheme.colorScheme.primary
                                it.done && it.status.startsWith("Failed") -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            })
                            it.output?.let { o -> Text(o, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        it.output?.let { o -> TextButton(onClick = { state.sendToAstroWizard(File(o)) }) { Text("Open in AstroWizard") } }
                        it.output?.let { o -> TextButton(onClick = { state.openFolder(File(o).parentFile) }) { Text("Open folder") } }
                    }
                }
            }
            if (!state.batchRunning) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { state.startOver() }) { Text("Start over: open another folder") }
                OutlinedButton(onClick = { state.back() }) { Text("Back to this folder") }
            }
        }
    }
}

/** The stack's numbers, crop and save buttons, for the Stack and Combine screens. */
@Composable
fun StackResultPanel(state: AppState, saveName: String, combined: Boolean = false, saveDir: File? = null) {
    val st = state.stack
    st.result?.let { r ->
        HorizontalDivider()
        if (combined) Text("Combined ${r.stacked} stacked images, ${r.width}×${r.height}.") else Text("Stacked ${r.stacked} frames" + (if (st.nights > 1) " from ${st.nights} sessions" else "") + (st.took?.let { " $it" } ?: "") + ", %.0f s total exposure, ${r.width}×${r.height}.".format(r.totalExposure))
        if (r.scopes > 1) Text("Combined ${r.scopes} telescopes or setups, at the finest pixel scale.", fontWeight = FontWeight.SemiBold)
        if (r.isMosaic) Text("Mosaic: ${r.panels} panel group(s), %.1f× the area of one frame.".format(r.width.toDouble() * r.height / (r.frameWidth * r.frameHeight)), fontWeight = FontWeight.SemiBold)
        r.comet?.let { k ->
            Text(if (k.found) "☄ Comet stack" else "☄ Comet not found", fontWeight = FontWeight.SemiBold, color = if (k.found) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            if (k.found) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (v in AppState.CometView.entries) FilterChip(selected = st.cometView == v, onClick = { state.showCometView(v) }, label = { Text(v.label) })
                }
                Text("Saving also writes the comet only (stars removed) and the stars only (comet removed), each as FITS and JPG.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!combined) Text("Method: ${r.method.label}", fontWeight = FontWeight.SemiBold)
        Text(r.reason)
        for (t in r.trials) Text("• ${t.method.label}: noise %.2f, rejected %.2f%%".format(t.noise, t.rejectedPercent), style = MaterialTheme.typography.bodySmall)
        if (!combined) Text("Pixels rejected overall: %.2f%%".format(r.rejectedPercent), style = MaterialTheme.typography.bodySmall)
        if (!combined) Text(st.darks?.let { "Darks subtracted: $it" } ?: "No matching dark was found, so none was subtracted.", style = MaterialTheme.typography.bodySmall)
        if (!combined) Text(st.flats?.let { "Flats applied: $it" } ?: "No flats beside the lights, so no flat correction.", style = MaterialTheme.typography.bodySmall)
        Text(r.wcs?.let { w -> "On the sky: " + (r.fieldObjects.take(5).joinToString(", ").ifEmpty { "no catalogued objects" }) + " (plate solved, %.2f″ per pixel, saved in the FITS)".format(w.scaleArcsec) } ?: "Not plate solved (see the log).", style = MaterialTheme.typography.bodySmall)
        if (r.colourStars > 0) Text("Colours calibrated on ${r.colourStars} catalogue stars.", style = MaterialTheme.typography.bodySmall)
        if (r.skipped.isNotEmpty()) Text("Left out: " + r.skipped.joinToString("; "), style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Crop", style = MaterialTheme.typography.titleSmall)
        val c = st.crop
        Text(if (c == null || (c.w == r.width && c.h == r.height)) "Whole image, ${r.width}×${r.height}. Drag on the image to draw a crop box."
            else "Keeping ${c.w}×${c.h} of ${r.width}×${r.height}" + (if (c == st.autoCrop) " (auto: where enough frames overlap)." else ".") + " Drag the box or its edges to adjust.",
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { state.setCrop(st.autoCrop) }, enabled = st.autoCrop != null && c != st.autoCrop) { Text("Auto crop") }
            OutlinedButton(onClick = { state.setCrop(null) }, enabled = c != null) { Text("No crop") }
        }
        HorizontalDivider()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { pickSaveFile("Save the stack (FITS, and a JPG next to it)", saveName, saveDir ?: state.lastStackFolder)?.let { state.saveStack(it) } }) { Text("Save FITS + JPG…") }
            st.savedTo?.let { d -> OutlinedButton(onClick = { state.openFolder(File(d)) }) { Text("Open folder") } }
        }
        st.savedTo?.let {
            Text("✓ Saved " + st.savedFiles.joinToString(" and ") + " in $it", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            Button(onClick = { state.startOver() }) { Text("Start over: open another folder") }
        }
    }
}

/** The stacked image, with the crop box once it is done. */
@Composable
fun RowScope.StackPreview(state: AppState) {
    val st = state.stack
    Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black), contentAlignment = Alignment.Center) {
        val img = st.preview
        val res = st.result
        if (st.running) LiveView(st, Modifier.fillMaxSize())
        else if (img != null && res != null) CropView(img, res.width, res.height, st.crop) { state.setCrop(it) }
        else img?.let { Image(it, "Stacked image", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            ?: Text("The stacked image appears here.", color = Color.Gray)
    }
}

/** The stack as it is being made: each sub as it is prepared, then the stack growing as subs are added. */
@Composable
fun LiveView(st: StackJob, modifier: Modifier = Modifier) {
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val img = st.live
        if (img != null) Image(img, "Live stack", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else Text("The live view appears here as the first subs are read.", color = Color.Gray)
        st.liveCaption?.let { c ->
            Text(c, color = Color.White, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0xAA000000)).padding(horizontal = 8.dp, vertical = 4.dp))
        }
    }
}

@Composable
fun CombineScreen(state: AppState, c: Screen.Combine) {
    val st = state.stack
    Page("Combine stacked images: ${c.dir.name}", state, actions = { TextButton(onClick = { state.startOver() }, enabled = !st.running) { Text("Start over") } }) { mod ->
        Row(mod.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.width(440.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(c.dir.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Tick the stacks to combine. They are aligned on the stars (any scope, rotation or framing), matched in brightness and colour, and averaged with weights from their noise. With only a few images there is nothing to reject, so no pixels are thrown away.",
                    style = MaterialTheme.typography.bodySmall)
                for (f in c.files) Row(verticalAlignment = Alignment.CenterVertically) {
                    val on = f.path in c.chosen
                    Checkbox(on, { state.screen = c.copy(chosen = if (it) c.chosen + f.path else c.chosen - f.path) }, enabled = !st.running)
                    val info by produceState<String?>(null, f.path) {
                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching {
                                val h = f.inputStream().buffered().use { app.fitsmate.core.Fits.readHeader(it) }
                                listOfNotNull(
                                    h.int("NAXIS1")?.let { w -> "${w}×${h.int("NAXIS2")}" + if ((h.int("NAXIS3") ?: 1) == 3) " colour" else "" },
                                    (h.int("STACKCNT") ?: h.int("NCOMBINE"))?.let { "$it subs" },
                                    // FitsMate's own stacks: which stacking engine made them.
                                    (h.int("STACKVER") ?: if (h.string("CREATOR")?.contains("FitsMate") == true) 1 else null)?.let { "engine v$it" },
                                    (h.double("EXPTIME") ?: h.double("EXPOSURE"))?.let { "%.0f s".format(it) },
                                    (h.string("TELESCOP") ?: h.string("INSTRUME"))?.trim()?.takeIf { it.isNotEmpty() },
                                ).joinToString(" · ")
                            }.getOrNull()
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(info, formatBytes(f.length())).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val chosen = c.files.filter { it.path in c.chosen }
                HorizontalDivider()
                if (st.running) {
                    val p = st.progress
                    Text(p?.toString() ?: "Starting…")
                    if (p != null && p.total > 0) LinearProgressIndicator(progress = { (p.done.toFloat() / p.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { state.cancel() }) { Text("Cancel") }
                        TextButton(onClick = { state.showStackLog = true }) { Text("Show details") }
                    }
                } else {
                    st.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = { state.startCombine(chosen) }, enabled = chosen.size >= 2) { Text(if (st.result == null) "Combine ${chosen.size} images" else "Combine again") }
                    if (state.stackLog.isNotEmpty()) TextButton(onClick = { state.showStackLog = true }) { Text("Show log") }
                }
                StackResultPanel(state, state.combineFileName(c.dir), combined = true, saveDir = c.dir)
            }
            StackPreview(state)
        }
    }
}

/** Lucky imaging of a planetary video: how many frames to keep, how much to sharpen, then the result. */
@Composable
fun PlanetaryScreen(state: AppState, session: Session, video: app.fitsmate.core.RemoteEntry) {
    val job = state.planetary
    Page("Planetary stack: ${video.name}", state) { mod ->
        Row(mod.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.width(420.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${video.name}, ${formatBytes(video.size)}", style = MaterialTheme.typography.titleSmall)
                Text("Grades every frame on its sharpness, keeps the sharpest, aligns them on the disc (and on patches across the Moon or Sun, for the seeing's warping), averages them and sharpens the result with wavelets. Reads SER and uncompressed AVI; MP4 is too compressed for this.", style = MaterialTheme.typography.bodySmall)
                Text("Frames to keep", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (k in listOf(5, 10, 25, 50)) FilterChip(selected = state.planetaryKeep == k, onClick = { state.choosePlanetary(keep = k) }, enabled = !job.running, label = { Text("Best $k%") })
                }
                Text("Fewer is sharper in steady air, more is smoother in poor seeing. 25% suits most nights.", style = MaterialTheme.typography.bodySmall)
                Text("Sharpening", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (sh in app.fitsmate.core.planetary.Planetary.Sharpen.entries) FilterChip(selected = state.planetarySharpen == sh, onClick = { state.choosePlanetary(sharpen = sh) }, enabled = !job.running, label = { Text(sh.label) })
                }
                if (job.running) {
                    val p = job.progress
                    Text(p?.toString() ?: "Starting…")
                    if (p != null && p.total > 0) LinearProgressIndicator(progress = { (p.done.toFloat() / p.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { state.cancelPlanetary() }) { Text("Cancel") }
                } else {
                    Button(onClick = { state.startPlanetary(video) }) { Text(if (job.result == null) "Stack" else "Stack again") }
                }
                job.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                job.result?.let { r ->
                    Text(r.reason, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = {
                        val name = "FitsMate_${video.name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9 _-]"), "_")}_${r.stacked}of${r.planetary?.framesTotal ?: 0}${app.fitsmate.core.stack.Stacker.VERSION_TAG}.fits"
                        pickSaveFile("Save planetary stack", name, state.lastStackFolder)?.let { state.savePlanetary(it) }
                    }) { Text("Save FITS and PNG…") }
                    job.savedTo?.let { Text("Saved in $it", style = MaterialTheme.typography.bodySmall) }
                }
                for (line in job.log.takeLast(12)) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                job.preview?.let { Image(it, contentDescription = "Planetary stack", modifier = Modifier.fillMaxSize()) }
            }
        }
    }
}
