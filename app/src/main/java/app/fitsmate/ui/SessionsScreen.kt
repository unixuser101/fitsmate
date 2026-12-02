package app.fitsmate.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fitsmate.core.Session
import app.fitsmate.core.SessionKind

private val FILTERS = linkedMapOf<String, (Session) -> Boolean>(
    "All" to { _ -> true },
    "Deep sky" to { s -> s.kind == SessionKind.ASTRO || s.kind == SessionKind.RESTACK },
    "Star trails" to { s -> s.kind == SessionKind.STAR_TRAILS },
    "Photos" to { s -> s.kind == SessionKind.PHOTO || s.kind == SessionKind.BURST },
    "Videos" to { s -> s.kind == SessionKind.VIDEO },
    "Calibration" to { s -> s.kind in setOf(SessionKind.CALIBRATION, SessionKind.DARK, SessionKind.SOLVING_FAILED, SessionKind.OTHER) },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionsScreen(state: UiState, vm: ScopeViewModel) {
    val shown = state.sessions.filter(FILTERS[state.filter] ?: { true })
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Telescope (${state.sessions.size} folders, ${formatBytes(state.sessions.sumOf { it.totalBytes })})") },
            navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Disconnect") } },
            actions = {
                IconButton(onClick = vm::toggleNight) { Icon(Icons.Filled.DarkMode, "Night mode") }
                IconButton(onClick = vm::refresh, enabled = !state.busy) { Icon(Icons.Filled.Refresh, "Refresh") }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FILTERS.keys.forEach { name ->
                    FilterChip(selected = state.filter == name, onClick = { vm.setFilter(name) }, label = { Text(name) })
                }
            }
            if (shown.isEmpty()) {
                Text("Nothing here yet.", Modifier.padding(24.dp))
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(160.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(shown, key = { it.path }) { s -> SessionCard(s, vm) }
            }
        }
    }
}

@Composable
private fun SessionCard(s: Session, vm: ScopeViewModel) {
    Card(Modifier.clickable { vm.open(Screen.SessionDetail(s)) }) {
        RemoteImage(s.thumbnail, vm, Modifier.fillMaxWidth().aspectRatio(1f))
        Column(Modifier.padding(8.dp)) {
            Text(s.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            s.info.takenAt?.let { Text(dateFormat.format(it), style = MaterialTheme.typography.bodySmall) }
            val bits = listOfNotNull(
                s.info.lens?.name?.lowercase(),
                s.info.exposureSeconds?.let(::formatExposure),
                s.info.gain?.let { "gain $it" },
                formatBytes(s.totalBytes),
            )
            Text(bits.joinToString(" · "), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
