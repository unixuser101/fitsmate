package app.fitsmate.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fitsmate.core.DarkMatcher
import app.fitsmate.core.DwarfNames
import app.fitsmate.core.SessionKind
import app.fitsmate.core.FileKind
import app.fitsmate.core.Session
import app.fitsmate.core.ShotsInfo
import app.fitsmate.core.fileKindOf
import app.fitsmate.core.isStackedResult
import app.fitsmate.core.isThumbnail

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionDetailScreen(session: Session, state: UiState, vm: ScopeViewModel) {
    val info by produceState<ShotsInfo?>(null, session.path) { value = runCatching { vm.shotsInfo(session) }.getOrNull() }
    val dark by produceState<DarkMatcher.Match?>(null, session.path) { value = runCatching { vm.matchDark(session) }.getOrNull() }
    // Main results first, per-frame thumbnails last.
    // Stacked results first, then other files, then light frames in capture order, thumbnails last.
    val files = session.files.sortedWith(compareBy(
        { isThumbnail(it.path) }, { !isStackedResult(it.path) }, { DwarfNames.parseFrame(it.name) != null }, { it.name },
    ))
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(session.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                // Select this folder and go back to the grid, where the copy/move panel is.
                TextButton(onClick = { vm.selectAndReturn(session) }) { Text("Copy / move…") }
            },
        )
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                RemoteImage(
                    session.mainImage?.takeIf { fileKindOf(it.name) != FileKind.FITS } ?: session.thumbnail,
                    vm,
                    Modifier.fillMaxWidth().aspectRatio(4f / 3f).clickable { session.mainImage?.let { vm.open(Screen.Preview(session, it)) } },
                    contentScale = ContentScale.Fit,
                )
            }
            item { Summary(session, info) }
            if (session.lightFrames.isNotEmpty()) item {
                val marked = session.lightFrames.count { it.path in state.badFrames }
                androidx.compose.material3.Button(
                    onClick = { vm.open(Screen.Review(session, 0)) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                ) { Text("Review ${session.lightFrames.size} light frames" + if (marked > 0) " ($marked marked bad)" else "") }
            }
            if (session.lightFrames.size >= 2) item {
                val good = vm.stackFrames(session).size
                androidx.compose.material3.OutlinedButton(
                    onClick = { vm.openStack(session) },
                    enabled = good >= 2,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                ) { Text("Stack $good good frames") }
            }
            if (session.kind == SessionKind.ASTRO) item {
                val d = dark
                Text(
                    if (d == null) "Matching dark: none found in DWARF_DARK for these settings."
                    else "Matching dark: ${d.dark.name}" + (d.temperatureDelta?.let { " (${"%+.0f".format(it)}°C)" } ?: "") + (d.scaledFrom?.let { " (${"%.0f".format(it)} s, scaled to the lights)" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            item { HorizontalDivider() }
            items(files, key = { it.path }) { f ->
                val kind = fileKindOf(f.name)
                ListItem(
                    headlineContent = { Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column {
                            Text(listOfNotNull(if (f.path in state.badFrames) "✕ BAD" else null, kind.name, formatBytes(f.size), if (isThumbnail(f.path)) "thumbnail" else null,
                                f.path.removePrefix(session.path + "/").substringBeforeLast('/', "").ifEmpty { null }).joinToString(" · "))
                            (DwarfNames.parseFrame(f.name)?.describe() ?: DwarfNames.parseCalibration(f.name)?.describe())?.let { Text(it) }
                        }
                    },
                    leadingContent = {
                        Icon(
                            when (kind) {
                                FileKind.FITS -> Icons.Outlined.Science
                                FileKind.JPG, FileKind.PNG, FileKind.TIFF -> Icons.Outlined.Image
                                FileKind.VIDEO -> Icons.Outlined.Movie
                                FileKind.JSON -> Icons.Outlined.Code
                                FileKind.OTHER -> Icons.Outlined.InsertDriveFile
                            },
                            contentDescription = null,
                        )
                    },
                    modifier = Modifier.clickable { vm.open(Screen.Preview(session, f)) },
                )
            }
        }
    }
}

@Composable
private fun Summary(session: Session, info: ShotsInfo?) {
    val s = session
    Column(Modifier.padding(16.dp)) {
        val lines = listOfNotNull(
            s.info.takenAt?.let { "Taken ${dateFormat.format(it)}" },
            s.info.lens?.let { "Lens: ${if (it.name == "TELE") "telephoto" else "wide angle"}" },
            (s.info.exposureSeconds?.let(::formatExposure) ?: info?.exposure)?.let { "Exposure: $it" },
            (s.info.gain?.toString() ?: info?.gain)?.let { "Gain: $it" },
            session.lightFrames.takeIf { it.isNotEmpty() }?.let { lf ->
                val parsed = lf.mapNotNull { DwarfNames.parseFrame(it.name) }
                val temps = parsed.mapNotNull { it.temperatureC }
                val times = parsed.mapNotNull { it.takenAt }
                "Light frames on scope: ${lf.size} (${formatBytes(lf.sumOf { it.size })})" +
                    (if (temps.isNotEmpty()) ", sensor ${temps.min()}–${temps.max()}°C" else "") +
                    (if (times.size > 1) ", ${timeFormat.format(times.min())}–${timeFormat.format(times.max())}" else "")
            },
            info?.framesStacked?.let { n -> "Frames stacked: $n" + (info.framesTotal?.let { " of $it" } ?: "") },
            info?.temperature?.let { "Sensor temperature: $it" },
            listOfNotNull(info?.ra?.let { "RA $it" }, info?.dec?.let { "Dec $it" }).joinToString(", ").ifEmpty { null },
            "${s.files.size} files, ${formatBytes(s.totalBytes)}: " +
                listOf(FileKind.FITS, FileKind.JPG, FileKind.PNG, FileKind.TIFF, FileKind.VIDEO)
                    .mapNotNull { k -> s.count(k).takeIf { it > 0 }?.let { "$it ${k.name}" } }.joinToString(", "),
        )
        lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Text(s.path, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
    }
}
