package app.fitsmate.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fitsmate.core.DwarfNames
import app.fitsmate.core.Session
import app.fitsmate.data.FitsImage

/** Step through a session's light frames, see their quality numbers, mark bad ones, delete them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(session: Session, index: Int, state: UiState, vm: ScopeViewModel) {
    val frames = session.lightFrames.sortedBy { it.name }
    if (frames.isEmpty()) { Text("No light frames in this folder."); return }
    val i = index.coerceIn(0, frames.lastIndex)
    val frame = frames[i]
    val bad = frame.path in state.badFrames
    val markedHere = frames.count { it.path in state.badFrames }
    var confirmDelete by remember { mutableStateOf(false) }
    fun go(to: Int) = vm.open(Screen.Review(session, to.coerceIn(0, frames.lastIndex)))

    val image by produceState<Result<FitsImage>?>(null, frame.path) {
        value = runCatching { vm.fits(frame) }.onSuccess { vm.frameStatsFor(frame, it.stats) }
    }
    // Fetch the next frame in the background so stepping through is quick.
    LaunchedEffect(frame.path) { frames.getOrNull(i + 1)?.let { runCatching { vm.cached(it) } } }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete $markedHere bad frames?") },
            text = { Text("They are deleted from ${vm.repo.brand}. This can't be undone. If deleting isn't allowed there, they stay marked and are skipped whenever you copy.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteBad(session) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Frame ${i + 1} of ${frames.size}") },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    if (state.analysing == null && frames.any { it.path in state.metrics }) TextButton(onClick = {
                        vm.reportCsv(session)?.let { f ->
                            val uri = androidx.core.content.FileProvider.getUriForFile(context, "app.fitsmate.files", f)
                            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "text/csv"
                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(android.content.Intent.createChooser(send, "Export frame report"))
                        }
                    }) { Text("CSV") }
                    if (state.analysing == null) TextButton(onClick = { vm.analyse(session) }) { Text("Analyse all") }
                    else TextButton(onClick = vm::stopAnalysing) { Text("Stop") }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { go(i - 1) }, enabled = i > 0, modifier = Modifier.weight(1f)) { Text("‹ Prev") }
                        Button(
                            onClick = { vm.toggleBad(frame.path) },
                            colors = if (bad) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(),
                            modifier = Modifier.weight(1.4f),
                        ) { Text(if (bad) "Bad ✕ (tap to keep)" else "Mark bad") }
                        OutlinedButton(onClick = { go(i + 1) }, enabled = i < frames.lastIndex, modifier = Modifier.weight(1f)) { Text("Next ›") }
                    }
                    if (markedHere > 0) {
                        TextButton(onClick = { confirmDelete = true }, enabled = !state.busy) {
                            Text("Delete $markedHere marked frame${if (markedHere == 1) "" else "s"}…", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            state.analysing?.let { (done, total) ->
                LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                Text("Measuring frame ${done + 1} of $total…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp))
            }
            FrameStrip(frames.map { it.path }, i, state, onPick = ::go)
            Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                Text(frame.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val parsed = DwarfNames.parseFrame(frame.name)?.describe()
                val st = state.frameStats[frame.path]
                val m = state.metrics[frame.path]
                parsed?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(
                    when {
                        m != null -> "FWHM %.2f px · b/a %.2f · %d stars · sky %.0f · noise %.0f".format(m.fwhm, m.roundness, m.stars, m.background, m.noise)
                        st != null -> "${st.stars} stars · sky ${st.background.toInt()} · noise ${"%.0f".format(st.noise)}  (tap Analyse all for FWHM and roundness)"
                        else -> "Measuring…"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                state.flagReasons[frame.path]?.takeIf { bad }?.let { reasons ->
                    Text("Flagged: " + reasons.joinToString("; "), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
            Box(
                Modifier.weight(1f).fillMaxWidth().padding(8.dp)
                    .then(if (bad) Modifier.border(BorderStroke(3.dp, MaterialTheme.colorScheme.error)) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                val r = image
                when {
                    r == null -> CircularProgressIndicator()
                    r.isFailure -> Text("Could not open this frame: ${r.exceptionOrNull()?.message}", Modifier.padding(16.dp))
                    else -> ZoomableBox { Image(r.getOrThrow().bitmap.asImageBitmap(), frame.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                }
            }
        }
    }
}

/** One chip per frame: number and star count, red when marked bad. Tap to jump. */
@Composable
private fun FrameStrip(paths: List<String>, current: Int, state: UiState, onPick: (Int) -> Unit) {
    val listState = rememberLazyListState()
    LaunchedEffect(current) { listState.animateScrollToItem((current - 3).coerceAtLeast(0)) }
    LazyRow(state = listState, contentPadding = PaddingValues(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        itemsIndexed(paths) { idx, p ->
            val bad = p in state.badFrames
            val color = when {
                bad -> MaterialTheme.colorScheme.error
                idx == current -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
            Surface(color = color, shape = MaterialTheme.shapes.small, modifier = Modifier.clickable { onPick(idx) }) {
                Column(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${idx + 1}", style = MaterialTheme.typography.labelSmall)
                    Text(
                        state.metrics[p]?.fwhm?.takeIf { it.isFinite() }?.let { "%.1f".format(it) } ?: state.frameStats[p]?.stars?.toString() ?: "·",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}
