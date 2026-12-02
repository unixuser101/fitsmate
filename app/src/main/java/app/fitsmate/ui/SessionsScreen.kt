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
    val selecting = state.selected.isNotEmpty()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.copySelected(uri)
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
                    title = { Text("Telescope · ${formatBytes(state.sessions.sumOf { it.totalBytes })}") },
                    navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Disconnect") } },
                    actions = {
                        IconButton(onClick = vm::toggleNight) { Icon(Icons.Filled.DarkMode, "Night mode") }
                        IconButton(onClick = vm::refresh, enabled = !state.busy && !state.copying) { Icon(Icons.Filled.Refresh, "Refresh") }
                    },
                )
            }
        },
        bottomBar = {
            when {
                state.transfer != null -> CopyPanel(state.transfer, vm)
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
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (saved != null) {
                                Button(onClick = { vm.copySelected(saved) }, modifier = Modifier.weight(1f)) {
                                    Text("Copy to ${vm.destinationName(saved)}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(onClick = { pickFolder.launch(null) }) { Text("Other folder…") }
                            } else {
                                Button(onClick = { pickFolder.launch(null) }, modifier = Modifier.fillMaxWidth()) { Text("Copy to folder…") }
                            }
                        }
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FILTERS.forEach { (name, match) ->
                    val n = state.sessions.count(match)
                    FilterChip(selected = state.filter == name, onClick = { vm.setFilter(name) }, label = { Text("$name ($n)") })
                }
            }
            if (shown.isEmpty()) {
                Text("Nothing here.", Modifier.padding(24.dp))
            } else if (!selecting) {
                Text("Long-press a folder to select it.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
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
                    Text("Copying to ${t.destinationName}…", style = MaterialTheme.typography.titleSmall)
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
