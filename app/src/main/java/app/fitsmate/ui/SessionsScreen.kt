package app.fitsmate.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import android.net.Uri
import android.content.Intent
import androidx.activity.result.IntentSenderRequest
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fitsmate.core.Session
import app.fitsmate.core.SessionKind

val FILTERS = linkedMapOf<String, (Session) -> Boolean>(
    "Lights" to { s -> s.kind == SessionKind.ASTRO },
    "Darks" to { s -> s.kind == SessionKind.DARK || s.kind == SessionKind.CALIBRATION },
    "Stacks & trails" to { s -> s.kind == SessionKind.RESTACK || s.kind == SessionKind.STAR_TRAILS },
    "Photos & video" to { s -> s.kind in setOf(SessionKind.PHOTO, SessionKind.BURST, SessionKind.VIDEO) },
    "Other" to { s -> s.kind == SessionKind.SOLVING_FAILED || s.kind == SessionKind.OTHER },
    "All" to { _ -> true },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionsScreen(state: UiState, vm: ScopeViewModel) {
    val shown = state.sessions.filter(FILTERS[state.filter] ?: { true })
    val selecting = state.selected.isNotEmpty() || state.selectionMode
    var moveMode by remember { mutableStateOf(false) }
    var confirmMove by remember { mutableStateOf<Uri?>(null) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { if (moveMode) confirmMove = uri else vm.copySelected(uri) }
    }
    val context = LocalContext.current
    var confirmDriveMove by remember { mutableStateOf(false) }
    var confirmServerMove by remember { mutableStateOf(false) }
    if (confirmServerMove) {
        AlertDialog(
            onDismissRequest = { confirmServerMove = false },
            title = { Text("Move ${state.selected.size} folders to the Star Archive on your PC?") },
            text = { Text("Each file is sent to FitsMate on the PC, checked, then deleted from the telescope. Darks are never deleted. The PC files the subs into the archive as Object, Scope, Date.") },
            confirmButton = { TextButton(onClick = { vm.copyToServer(move = true); confirmServerMove = false }) { Text("Move") } },
            dismissButton = { TextButton(onClick = { confirmServerMove = false }) { Text("Cancel") } },
        )
    }
    if (confirmDriveMove) {
        AlertDialog(
            onDismissRequest = { confirmDriveMove = false },
            title = { Text("Move ${state.selected.size} folders to Google Drive?") },
            text = { Text("Each file is uploaded, checked, then deleted from the telescope. Darks are never deleted. This uses mobile data.") },
            confirmButton = { TextButton(onClick = { vm.copyToDrive(move = true); confirmDriveMove = false }) { Text("Move") } },
            dismissButton = { TextButton(onClick = { confirmDriveMove = false }) { Text("Cancel") } },
        )
    }
    confirmMove?.let { dest ->
        AlertDialog(
            onDismissRequest = { confirmMove = null },
            title = { Text("Move ${state.selected.size} folders?") },
            text = {
                Text(
                    "FitsMate copies each file to ${vm.destinationName(dest)}, checks its size, then deletes it from the telescope. " +
                        "Darks (matched ones and anything in DWARF_DARK) are copied but never deleted. If the telescope does not allow deleting over WiFi, " +
                        "the files are only copied and nothing is deleted.",
                )
            },
            confirmButton = { TextButton(onClick = { vm.copySelected(dest, move = true); confirmMove = null }) { Text("Move") } },
            dismissButton = { TextButton(onClick = { confirmMove = null }) { Text("Cancel") } },
        )
    }
    val saved = vm.savedDestination()

    // Keep the screen on while copying: this version copies in the foreground.
    val view = LocalView.current
    DisposableEffect(state.copying) {
        view.keepScreenOn = state.copying
        onDispose { view.keepScreenOn = false }
    }

    Scaffold(
        topBar = {
            if (selecting) {
                TopAppBar(
                    title = { Text("${state.selected.size} selected · ${formatBytes(state.plan.totalBytes)}") },
                    navigationIcon = { IconButton(onClick = vm::clearSelection) { Icon(Icons.Filled.Close, "Clear selection") } },
                    actions = { IconButton(onClick = { vm.selectAll(shown) }) { Icon(Icons.Filled.SelectAll, "Select all shown") } },
                )
            } else {
                TopAppBar(
                    title = { Text("${vm.repo.brand} · ${formatBytes(state.sessions.sumOf { it.totalBytes })}") },
                    navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Disconnect") } },
                    actions = {
                        TextButton(onClick = vm::startSelecting) { Text("Select") }
                        IconButton(onClick = vm::toggleNight) { Icon(Icons.Filled.DarkMode, "Night mode") }
                        IconButton(onClick = vm::refresh, enabled = !state.busy && !state.copying) { Icon(Icons.Filled.Refresh, "Refresh") }
                    },
                )
            }
        },
        bottomBar = {
            when {
                state.transfer != null -> CopyPanel(state.transfer, vm)
                selecting && state.selected.isEmpty() -> Surface(tonalElevation = 3.dp) {
                    Text("Tap folders to select them.", Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp))
                }
                selecting -> Surface(tonalElevation = 3.dp) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val frames = state.selectedSessions.sumOf { it.lightFrames.size }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = state.stackedOnly, onCheckedChange = vm::setStackedOnly)
                            Text("Stacked results only (skip $frames light frames)", style = MaterialTheme.typography.bodyMedium)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = state.includeThumbnails, onCheckedChange = vm::setIncludeThumbnails)
                            Text("Include thumbnails", style = MaterialTheme.typography.bodyMedium)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = state.includeDarks, onCheckedChange = vm::setIncludeDarks)
                            Text("Add matching darks from DWARF_DARK (DWARF only)", style = MaterialTheme.typography.bodyMedium)
                        }
                        val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = state.uploadLater, onCheckedChange = { on ->
                                vm.setUploadLater(on)
                                if (on && android.os.Build.VERSION.SDK_INT >= 33) notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            })
                            Text("Phone/USB copies: also upload to Google Drive when online", style = MaterialTheme.typography.bodyMedium)
                        }
                        if (state.serverSet) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = state.sendToPcLater, onCheckedChange = { on ->
                                vm.setSendToPcLater(on)
                                if (on && android.os.Build.VERSION.SDK_INT >= 33) notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            })
                            Text("Phone/USB copies: also send to the PC when back on home WiFi (it files and stacks them)", style = MaterialTheme.typography.bodyMedium)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(selected = !moveMode, onClick = { moveMode = false }, label = { Text("Copy") })
                            FilterChip(selected = moveMode, onClick = { moveMode = true }, label = { Text("Move") })
                        }
                        val verb = if (moveMode) "Move" else "Copy"
                        Text("$verb to:", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (saved != null) {
                                Button(onClick = { if (moveMode) confirmMove = saved else vm.copySelected(saved) }, modifier = Modifier.weight(1f)) {
                                    Text(vm.destinationName(saved), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            OutlinedButton(onClick = { pickFolder.launch(null) }, modifier = Modifier.weight(1f)) {
                                Text(if (saved != null) "Other folder…" else "Phone or USB folder…", maxLines = 1)
                            }
                        }
                        if (state.serverSet) {
                            Button(onClick = { if (moveMode) confirmServerMove = true else vm.copyToServer(move = false) }, modifier = Modifier.fillMaxWidth()) {
                                Text("Star Archive on PC")
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { if (moveMode) confirmDriveMove = true else vm.copyToDrive(move = false) }, modifier = Modifier.weight(1f)) {
                                Text("Google Drive")
                            }
                            OutlinedButton(onClick = {
                                vm.shareStacked { files ->
                                    val uris = ArrayList(files.map { FileProvider.getUriForFile(context, "app.fitsmate.files", it) })
                                    val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                        type = "*/*"
                                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(send, "Share stacked results"))
                                }
                            }, modifier = Modifier.weight(1f)) {
                                Text("Share stacked…", maxLines = 1)
                            }
                        }
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            DriveQueueCard(vm, Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FILTERS.forEach { (name, match) ->
                    val n = state.sessions.count(match)
                    FilterChip(selected = state.filter == name, onClick = { vm.setFilter(name) }, label = { Text("$name ($n)") })
                }
            }
            if (shown.isEmpty()) {
                Text("Nothing here.", Modifier.padding(24.dp))
            } else if (!selecting) {
                Text("Tap Select (or long-press a folder) to copy or move folders.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(160.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(shown, key = { it.path }) { s ->
                    SessionCard(s, s.path in state.selected, selecting, vm)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionCard(s: Session, selected: Boolean, selecting: Boolean, vm: ScopeViewModel) {
    Card(
        modifier = Modifier.combinedClickable(
            onClick = { if (selecting) vm.toggleSelected(s) else vm.open(Screen.SessionDetail(s)) },
            onLongClick = { vm.toggleSelected(s) },
        ),
        border = if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null,
        colors = if (selected) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant) else CardDefaults.cardColors(),
    ) {
        Box {
            RemoteImage(s.thumbnail, vm, Modifier.fillMaxWidth().aspectRatio(1f))
            if (selecting) {
                Icon(
                    if (selected) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                    contentDescription = if (selected) "Selected" else "Not selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                )
            }
        }
        Column(Modifier.padding(8.dp)) {
            Text(s.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            s.info.takenAt?.let { Text(dateFormat.format(it), style = MaterialTheme.typography.bodySmall) }
            val bits = listOfNotNull(
                s.info.lens?.name?.lowercase(),
                s.info.exposureSeconds?.let(::formatExposure),
                s.info.gain?.let { "gain $it" },
            )
            if (bits.isNotEmpty()) Text(bits.joinToString(" · "), style = MaterialTheme.typography.bodySmall, maxLines = 1)
            val frames = s.lightFrames.size
            Text((if (frames > 0) "$frames frames · " else "${s.files.size} files · ") + formatBytes(s.totalBytes), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CopyPanel(t: CopyState, vm: ScopeViewModel) {
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val p = t.progress
            val r = t.result
            when {
                r != null -> {
                    Text("Copied ${r.copied} files to ${t.destinationName}" + (if (r.skipped > 0) ", ${r.skipped} already there" else "") + ".")
                    if (t.darksWanted > 0) Text("Matching darks added for ${t.darksFound} of ${t.darksWanted} light sessions.", style = MaterialTheme.typography.bodySmall)
                    if (t.move) {
                        if (r.deleteRefused != null) {
                            Text("The telescope doesn't allow deleting over WiFi, so nothing was removed from it. To move, connect the USB cable or delete in the DWARFLAB app.", color = MaterialTheme.colorScheme.error)
                        } else {
                            Text("Removed ${r.deleted} files from the telescope.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (r.failed.isNotEmpty()) {
                        Text("${r.failed.size} failed. Run the copy again to retry them:", color = MaterialTheme.colorScheme.error)
                        r.failed.take(3).forEach { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                    Button(onClick = vm::dismissCopy) { Text("Done") }
                }
                t.cancelled -> {
                    Text("Copy stopped. Start it again and finished files will be skipped.")
                    Button(onClick = vm::dismissCopy) { Text("OK") }
                }
                else -> {
                    Text((if (t.move) "Moving" else "Copying") + " to ${t.destinationName}…", style = MaterialTheme.typography.titleSmall)
                    if (p != null) {
                        LinearProgressIndicator(
                            progress = { if (p.bytesTotal > 0) p.bytesDone.toFloat() / p.bytesTotal else 0f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("${formatBytes(p.bytesDone)} of ${formatBytes(p.bytesTotal)} · file ${minOf(p.filesDone + 1, p.filesTotal)} of ${p.filesTotal}", style = MaterialTheme.typography.bodySmall)
                        p.currentFile?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Text("Keep the app open until it finishes.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = vm::cancelCopy) { Text("Stop") }
                }
            }
        }
    }
}
