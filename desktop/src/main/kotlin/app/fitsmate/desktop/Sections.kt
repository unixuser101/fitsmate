package app.fitsmate.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.material3.Checkbox
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fitsmate.core.PictureInfo
import java.io.File

private fun Section.icon(): ImageVector = when (this) {
    Section.LIBRARY -> Icons.Filled.Folder
    Section.TELESCOPE -> Icons.Filled.Wifi
    Section.STACKING -> Icons.Filled.Layers
    Section.PICTURES -> Icons.Filled.PhotoLibrary
    Section.GALLERY -> PictureFrameIcon
    Section.WORKFLOWS -> PipeworkIcon
    Section.PROFILE -> ProfileIcon
    Section.ARCHIVE -> Icons.Filled.Build
    Section.SETTINGS -> Icons.Filled.Settings
}

/** The left menu, always on screen: one click to each part of FitsMate. */
@Composable
fun MainMenu(state: AppState) {
    NavigationRail(Modifier.fillMaxHeight().width(104.dp)) {
        Spacer(Modifier.height(8.dp))
        val here = state.section
        for (sec in Section.entries) {
            NavigationRailItem(selected = here == sec, onClick = { state.goTo(sec) },
                icon = { Icon(sec.icon(), sec.label) },
                label = { Text(sec.label, style = MaterialTheme.typography.labelSmall, maxLines = 1) })
        }
        Spacer(Modifier.weight(1f))
        Text("Build ${BuildInfo.BUILD}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp))
    }
}

@Composable
private fun SectionColumn(mod: Modifier, content: @Composable () -> Unit) {
    Column(mod.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).width(720.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) { content() }
}

/** Telescope: find or type its address, connect, then pick the nights to copy (into the archive when adding new subs). */
@Composable
fun TelescopeScreen(state: AppState) {
    Page("Telescope", state, back = false) { mod ->
        SectionColumn(mod) {
            state.ingestInto?.let { into ->
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.small) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Adding new subs to ${into.path}", fontWeight = FontWeight.SemiBold)
                        Text("Connect your telescope below (or open its USB folder under Stacking), tick the nights to add, then press Add to archive. " +
                            "They are filed as Object\\Scope\\Date\\lights with matching darks; stacks and failed subs are skipped.", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { state.cancelIngest(); state.goTo(Section.LIBRARY) }) { Text("Cancel, back to Library") }
                    }
                }
            }
            Text("Copy, review and stack your DWARF and Seestar images.", style = MaterialTheme.typography.titleMedium)
            Text("Join the telescope's WiFi on this computer (or the network it uses in station mode), then find it or type its address. " +
                "Connected, you see its nights: tick tonight's subs to copy or stack them.", style = MaterialTheme.typography.bodyMedium)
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
            if (state.ingestInto == null && (state.libraryRoot != null || state.archiveSource != null)) {
                HorizontalDivider()
                Text("Copy into the archive", style = MaterialTheme.typography.titleSmall)
                Text("Files new nights straight into your Library as Object\\Scope\\Date\\lights, with their darks.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { state.startIngest() }, enabled = !state.batchRunning && !state.stack.running) { Text("Add new subs to my archive…") }
            }
        }
    }
}

/** Stacking: work on folders and FITS files on this PC, combine stacks; Library nights are stacked from the Library. */
@Composable
fun StackingScreen(state: AppState) {
    Page("Stacking", state, back = false) { mod ->
        SectionColumn(mod) {
            if (state.stack.running || state.batchRunning)
                Text("A stack is running. Its progress stays here: press another section and come back to Stacking to see it.", color = MaterialTheme.colorScheme.primary)
            Text("Stack nights from your Library", style = MaterialTheme.typography.titleMedium)
            Text("Tick objects, telescopes or nights in the Library, then Stack selected (or ☄ Stack comet). Earlier stacks in an object's Stacked folder can be ticked to combine in.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { state.goTo(Section.LIBRARY) }) { Text("Go to the Library") }
            HorizontalDivider()
            Text("Work on copies on this computer or a USB drive", style = MaterialTheme.typography.titleMedium)
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Suggested folder layout", style = MaterialTheme.typography.titleSmall)
                    Text("Target\\Scope\\Date\\lights   (darks and flats folders beside lights)", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Text("M31\\S50\\2026-12-02\\lights\nM31\\DwarfMini\\2026-12-03\\lights\nM31\\DwarfMini\\2026-12-03\\darks", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Text("Use the date the night started, year first (2026-12-02) or day first (02-12-2026). Open the top folder (or the target's folder) and FitsMate groups every night and scope of a target, so you can stack them together.", style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { pickFolder("Open a folder of telescope files", state.lastFolder)?.let { state.openLocal(it) } }, enabled = !state.busy) { Text("Open a folder…") }
                OutlinedButton(onClick = { state.openFiles(pickFitsFiles(state.lastFileFolder)) }) { Text("Open FITS files…") }
            }
            state.lastFolder?.let { f -> TextButton(onClick = { state.openLocal(f) }, enabled = !state.busy) { Text("Reopen ${f.path}") } }
            HorizontalDivider()
            Text("Combine stacks", style = MaterialTheme.typography.titleMedium)
            Text("Already have stacks from other nights, scopes or apps? Put the FITS files in one folder: FitsMate aligns them and averages them, weighting each by its noise so deeper stacks count for more.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { pickFolder("A folder of stacked images (FITS) to combine", state.lastCombineFolder ?: state.lastStackFolder)?.let { state.openCombine(it) } }, enabled = !state.busy) { Text("Combine stacked images…") }
        }
    }
}

/** Every Final picture in the Library, newest first; a click opens it with zoom and crop. */
@Composable
fun PicturesScreen(state: AppState) {
    LaunchedEffect(state.libraryRoot, state.archiveSource) {
        while (true) { kotlinx.coroutines.delay(10_000); runCatching { state.refreshFinals() } }
    }
    Page("Pictures", state, back = false, actions = {
        TextButton(onClick = { state.openStarArchivePage() }) { Text("Sign & info in the Star Archive page") }
    }) { mod ->
        Column(mod.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!state.libraryLoaded) {
                Text("Open your Library to see its Final pictures.", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { state.goTo(Section.LIBRARY) }, enabled = !state.busy) { Text("Open the Library") }
                return@Column
            }
            val all = remember(state.libraryTree) {
                state.libraryTree.flatMap { t -> t.finals.map { t to it } }.sortedByDescending { it.second.lastModified() }
            }
            Text("${all.size} Final pictures from ${state.libraryTree.count { it.finals.isNotEmpty() }} objects. Click one to see it large, zoom or crop it. " +
                "Signature, logo and info box: ⚙ Picture settings at the top, and Sign & info on each picture in the Star Archive page.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (all.isEmpty()) Text("No Final pictures yet. Put your finished pictures in each object's Final folder (e.g. M 31\\Final).")
            LazyVerticalGrid(GridCells.Adaptive(220.dp), Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(all, key = { it.second.path }) { (t, f) ->
                    val img by produceState<ImageBitmap?>(null, f.path, f.lastModified()) { value = state.fileThumbnail(f) }
                    Column(Modifier.clickable { state.showingFinal = f; state.showingFinals = t }.padding(4.dp)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(1.4f).background(Color(0xFF0B1020), MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
                            img?.let { Image(it, f.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        }
                        Text(t.name + (PictureInfo.commonName(t.name)?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(f.name + if ("signed" in f.name.lowercase()) " ✍" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Archive tools: build a clean archive, check it, copy old stacks in, and backups. */
@Composable
fun ArchiveToolsScreen(state: AppState) {
    Page("Archive tools", state, back = false) { mod ->
        SectionColumn(mod) {
            val ready = state.libraryLoaded
            if (!ready) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("These work on your open Library.", modifier = Modifier.weight(1f))
                Button(onClick = { state.goTo(Section.LIBRARY) }, enabled = !state.busy) { Text("Open the Library") }
            }
            state.libraryRoot?.let { Text("Library: ${it.path}", fontWeight = FontWeight.SemiBold) }
            Tool("Build clean archive…", "Copies your subs into a new tidy archive: Object\\Scope\\Date\\lights with their darks, one copy of each sub, stacks and failed subs left out. Your old folders are only read.",
                ready && !state.batchRunning) { state.startArchive() }
            Tool("Check archive…", "Compares a clean archive with the folders it was built from, so you can see nothing was missed before you delete the old ones.",
                ready && state.isCleanArchive(state.libraryRoot ?: state.archiveSource)) { state.startArchiveCheck() }
            Tool("Copy old stacks in…", "Finds stacks you made before (FitsMate, Siril, DeepSkyStacker, the telescope's own) and files them in each object's Stacked folder, to combine with new nights.",
                ready && !state.batchRunning) { pickFolder("Folder with your old stacks (only read), e.g. Star Data", state.stackImportSource)?.let(state::planStackImport) }
            HorizontalDivider()
            Text("Backup and restore", style = MaterialTheme.typography.titleMedium)
            BackupPanel(state)
        }
    }
}

@Composable
private fun Tool(label: String, about: String, enabled: Boolean, onClick: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.width(220.dp)) { Text(label) }
        Text(about, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}

/** Settings: Star Archive server and phone link, stacking options, updates. */
@Composable
fun SettingsScreen(state: AppState) {
    Page("Settings", state, back = false) { mod ->
        SectionColumn(mod) {
            Text("Star Archive server and phone link", style = MaterialTheme.typography.titleMedium)
            ServerPanel(state)
            if (state.canStartWithWindows) Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(state.startWithWindows, { state.chooseStartWithWindows(it) })
                Column {
                    Text("Start FitsMate with Windows")
                    Text("Opens FitsMate in the taskbar when you sign in, so the Star Archive server is ready for the phone. " +
                        "Opening FitsMate again just brings this window up.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider()
            Text("Stacking", style = MaterialTheme.typography.titleMedium)
            ResolutionChooser(state)
            OutputFolders(state)
            HorizontalDivider()
            Text("Updates", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("FitsMate build ${BuildInfo.BUILD}")
                TextButton(onClick = { state.checkForUpdate(manual = true) }) { Text("Check for update") }
            }
        }
    }
}
