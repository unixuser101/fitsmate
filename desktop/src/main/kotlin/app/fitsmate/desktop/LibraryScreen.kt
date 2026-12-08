package app.fitsmate.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fitsmate.core.LibraryTree
import app.fitsmate.core.ScopeIdentity
import java.io.File

private fun tri(ids: List<String>, chosen: Set<String>) = when (ids.count { it in chosen }) {
    0 -> ToggleableState.Off
    ids.size -> ToggleableState.On
    else -> ToggleableState.Indeterminate
}

/**
 * The archive as object → telescope → night. Tick an object, a telescope or single nights, then
 * Stack selected: one stack per object from everything ticked under it.
 */
@Composable
fun LibraryScreen(state: AppState) {
    val tree = state.libraryTree
    val picked = state.librarySelection()
    // A new picture saved in an object's Final folder becomes its thumbnail without a Refresh.
    androidx.compose.runtime.LaunchedEffect(state.libraryRoot, state.archiveSource) {
        while (true) { kotlinx.coroutines.delay(10_000); runCatching { state.refreshFinals() } }
    }
    Page("Library", state, actions = {
        if (state.server.running) Text("Server on, port ${state.serverPort}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 8.dp))
        TextButton(onClick = { state.openLibrary() }) { Text("Refresh") }
    }) { mod ->
        Column(mod.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Reading: ${state.archiveSource?.path ?: state.sourceName}", fontWeight = FontWeight.SemiBold)
            Text("${tree.size} objects · ${tree.sumOf { it.nights }} nights · ${tree.sumOf { it.subs }} subs · ${LibraryTree.minutes(tree.sumOf { it.seconds })}. " +
                "Stacks, failed subs and copies of the same sub are left out. Earlier stacks you put in an object's Stacked folder (e.g. M 1\\Stacked) are listed to combine in.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { state.startIngest() }, enabled = !state.batchRunning) { Text("Ingest new subs…") }
                Button(onClick = { state.stackLibrarySelection() }, enabled = picked.isNotEmpty() && !state.batchRunning) {
                    Text(when (picked.size) {
                        0 -> "Stack selected"
                        1 -> picked.first().let { (name, sets) ->
                            val k = tree.firstOrNull { it.name == name }?.let(state::librarySelectedStacks)?.size ?: 0
                            "Stack $name (" + listOfNotNull("${sets.sumOf { it.lightFrames.size }} subs".takeIf { sets.isNotEmpty() }, "$k earlier stack(s)".takeIf { k > 0 }).joinToString(" + ") + ")"
                        }
                        else -> "Stack ${picked.size} objects"
                    })
                }
                OutlinedButton(onClick = { state.stackLibrarySelection(comet = true) }, enabled = picked.any { (_, sets) -> sets.sumOf { it.lightFrames.size } >= 3 } && !state.batchRunning) { Text("☄ Stack comet") }
                if (state.librarySelected.isNotEmpty()) TextButton(onClick = { state.librarySelected = emptySet() }) { Text("Clear") }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = {
                    pickFolder("Folder with your old stacks (only read), e.g. Star Data", state.stackImportSource)?.let(state::planStackImport)
                }, enabled = state.isLocal && !state.batchRunning) { Text("Copy old stacks in…") }
                OutlinedButton(onClick = { state.startArchiveCheck() }, enabled = state.isLocal && state.isCleanArchive(state.libraryRoot ?: state.archiveSource)) { Text("Check archive…") }
                OutlinedButton(onClick = { state.startArchive() }, enabled = state.isLocal) { Text("Build clean archive…") }
            }
            OutputFolders(state)
            HorizontalDivider()
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (t in tree) {
                    val ids = state.libraryIds(t)
                    val open = t.name in state.libraryOpen
                    item(key = "t|" + t.name) {
                        ObjectRow(state, t, ids, open)
                    }
                    if (open) for (s in t.scopes) {
                        val sIds = s.nights.map { state.libraryId(t, s, it) }
                        item(key = "s|${t.name}|${s.name}") {
                            Row(Modifier.padding(start = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                                TriStateCheckbox(tri(sIds, state.librarySelected), onClick = {
                                    state.librarySelected = if (sIds.all { it in state.librarySelected }) state.librarySelected - sIds.toSet() else state.librarySelected + sIds
                                })
                                ScopeIcon(s.kind, 20.dp, Modifier.padding(end = 6.dp))
                                Text(s.name, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                Text("${s.nights.size} night(s) · ${s.subs} subs · ${LibraryTree.minutes(s.seconds)}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        for (n in s.nights) {
                            val id = state.libraryId(t, s, n)
                            item(key = "n|$id") {
                                Row(Modifier.padding(start = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(id in state.librarySelected, onCheckedChange = { on ->
                                        state.librarySelected = if (on) state.librarySelected + id else state.librarySelected - id
                                    })
                                    Text(n.night?.toString() ?: "No date", Modifier.width(110.dp))
                                    Text(n.describe, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    if (n.filters.size > 1 || n.exposures.size > 1) Text("mixed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                    if (open && t.stacks.isNotEmpty()) {
                        val stIds = t.stacks.filter { !state.isOwnStack(it) }.map { state.libraryStackId(t, it) }.ifEmpty { t.stacks.map { state.libraryStackId(t, it) } }
                        item(key = "st|${t.name}") {
                            Row(Modifier.padding(start = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                                TriStateCheckbox(tri(stIds, state.librarySelected), onClick = {
                                    state.librarySelected = if (stIds.all { it in state.librarySelected }) state.librarySelected - stIds.toSet() else state.librarySelected + stIds
                                })
                                Text("Earlier stacks", fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                Text("${t.stacks.size} in ${t.stacks.first().file.parentFile?.path ?: ""}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        for (st in t.stacks) {
                            val id = state.libraryStackId(t, st)
                            item(key = "stf|$id") {
                                Row(Modifier.padding(start = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(id in state.librarySelected, onCheckedChange = { on ->
                                        state.librarySelected = if (on) state.librarySelected + id else state.librarySelected - id
                                    })
                                    Text(st.file.name + if (state.isOwnStack(st)) "  (made by FitsMate: tick only if its subs aren't ticked too)" else "", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    Text("%.0f MB · %s".format(st.file.length() / 1e6,
                                        java.time.Instant.ofEpochMilli(st.file.lastModified()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    ArchiveDialog(state)
    StackImportDialog(state)
    ThumbnailDialog(state)
    StacksDialog(state)
    FinalsWindow(state)
    ArchiveCheckDialog(state)
}

/** An object's stacks: name, when it was made, and what it was made from (its `_sources.csv`). */
@Composable
fun StacksDialog(state: AppState) {
    val t = state.showingStacks ?: return
    val stacks = remember(t) { state.stacksOf(t) }
    var open by remember(t) { mutableStateOf<String?>(null) }
    val fmt = remember { java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm") }
    AlertDialog(
        onDismissRequest = { state.showingStacks = null },
        title = { Text("Stacks of ${t.name}") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (stacks.isEmpty()) Text("No stacks yet. Stacks you make here are saved in ${t.name}\\Stacked.")
                stacks.firstOrNull()?.parentFile?.let { Text("Folder: ${it.path}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                for (f in stacks) {
                    val sources = remember(f.path) { app.fitsmate.core.StackSources.read(f) }
                    val made = java.time.Instant.ofEpochMilli(f.lastModified()).atZone(java.time.ZoneId.systemDefault()).format(fmt)
                    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small).padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(f.name, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodySmall)
                                Text("Made $made · %.0f MB".format(f.length() / 1e6) + (if (f.parentFile.path != stacks.first().parentFile.path) " · in ${f.parentFile.path}" else ""),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { state.sendToAstroWizard(f) }) { Text("AstroWizard") }
                            TextButton(onClick = { state.openFolder(f.parentFile) }) { Text("Folder") }
                        }
                        if (sources == null) Text("Made from: not recorded (made before Build 96, or by another app).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else {
                            val used = sources.filter { it.used }
                            val subs = used.filter { it.role == app.fitsmate.core.StackSources.SUB }
                            val nights = subs.map { it.folder }.distinct()
                            Text("Made from: " + listOfNotNull(
                                "${subs.size} subs in ${nights.size} folder(s)".takeIf { subs.isNotEmpty() },
                                "${used.count { it.role == app.fitsmate.core.StackSources.STACK }} earlier stack(s)".takeIf { used.any { it.role == app.fitsmate.core.StackSources.STACK } },
                                "${used.count { it.role == app.fitsmate.core.StackSources.DARK }} dark(s)".takeIf { used.any { it.role == app.fitsmate.core.StackSources.DARK } },
                                "${sources.count { !it.used }} left out".takeIf { sources.any { !it.used } },
                            ).joinToString(", "), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { open = if (open == f.path) null else f.path }) { Text(if (open == f.path) "Hide files" else "Show files") }
                            if (open == f.path) {
                                for ((folder, list) in sources.groupBy { it.folder }) {
                                    Text("$folder  (${list.size})", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
                                    for (src in list) Text("   " + src.name + (if (src.role != app.fitsmate.core.StackSources.SUB) "  [${src.role}]" else "") + (if (!src.used) "  left out: ${src.note}" else ""),
                                        style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                                        color = if (src.used) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { state.showingStacks = null }) { Text("Close") } },
    )
}

/** A window with all of an object's Final pictures; click one to see it large. */
@Composable
fun FinalsWindow(state: AppState) {
    val t = state.showingFinals ?: return
    var big by remember(t) { mutableStateOf(t.finals.firstOrNull()) }
    androidx.compose.ui.window.Window(onCloseRequest = { state.showingFinals = null }, title = "Final pictures: ${t.name}",
        state = androidx.compose.ui.window.rememberWindowState(size = androidx.compose.ui.unit.DpSize(1200.dp, 800.dp))) {
        MaterialTheme(colorScheme = MaterialTheme.colorScheme) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(150.dp), Modifier.width(340.dp).fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(t.finals.size) { i ->
                            val f = t.finals[i]
                            val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, f.path) { value = state.fileThumbnail(f) }
                            Column(Modifier.clickable { big = f }.background(if (big == f) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, MaterialTheme.shapes.small).padding(4.dp)) {
                                Box(Modifier.fillMaxWidth().heightIn(min = 110.dp, max = 110.dp).background(Color(0xFF0B1020), MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
                                    img?.let { Image(it, f.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                                }
                                Text(f.name + if ("signed" in f.name.lowercase()) " ✍" else "", style = MaterialTheme.typography.bodySmall, maxLines = 2)
                            }
                        }
                    }
                    Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val f = big
                        if (f == null) Text("No pictures in Final yet.")
                        else {
                            val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, f.path, f.lastModified()) { value = null; value = state.fileImage(f, 1800) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(f.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Text(java.time.Instant.ofEpochMilli(f.lastModified()).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString(), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { state.chooseThumbnail(t, f) }) { Text("Use as picture") }
                                TextButton(onClick = { state.openFolder(f.parentFile) }) { Text("Folder") }
                            }
                            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                                img?.let { Image(it, f.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) } ?: Text("Loading…", color = Color.Gray)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The archive check: what's in the wrong object or telescope folder, and where it belongs. */
@Composable
fun ArchiveCheckDialog(state: AppState) {
    val j = state.archiveCheck ?: return
    val issues = j.issues
    AlertDialog(
        onDismissRequest = { state.closeArchiveCheck() },
        title = { Text(if (j.finished) "Archive check: moved" else "Check archive") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Archive: ${j.root.path}", fontWeight = FontWeight.SemiBold)
                if (issues == null) {
                    Text("Reading each sub's header: ${j.checked} of ${j.total}")
                    LinearProgressIndicator(progress = { if (j.total == 0) 0f else j.checked.toFloat() / j.total }, modifier = Modifier.fillMaxWidth())
                    return@Column
                }
                Text(if (issues.isEmpty()) "All ${j.total} subs are in the right object and telescope folders."
                    else "${j.total} subs checked: ${issues.size} look misplaced. Ticked ones move to the folder shown; nothing is copied or deleted.")
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in issues) Row(verticalAlignment = Alignment.Top) {
                        Checkbox(i.entry.path in j.picked, onCheckedChange = { state.toggleCheckIssue(i.entry.path) }, enabled = i.suggested != null && !j.moving && !j.finished)
                        Column(Modifier.weight(1f)) {
                            Text(i.entry.path, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                            Text(i.problems.joinToString("; "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            Text(i.suggested?.let { "→ $it" } ?: "No clear place for it: move it by hand.", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
                if (j.moving || j.finished) Text("Moved ${j.moved}" + (if (j.failed > 0) ", ${j.failed} not moved" else "") + ". Each move is listed in fitsmate-check-….csv in the archive.")
                j.firstProblem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            when {
                j.finished -> Button(onClick = { state.closeArchiveCheck(); state.openLibrary() }) { Text("Refresh the Library") }
                issues != null && issues.isNotEmpty() -> Button(onClick = { state.fixArchiveIssues() }, enabled = j.picked.isNotEmpty() && !j.moving) { Text("Move ${j.picked.size} file(s)") }
            }
        },
        dismissButton = { if (!j.moving) TextButton(onClick = { state.closeArchiveCheck() }) { Text("Close") } },
    )
}

/** Click an object's picture: choose which of its Final pictures is shown, or the newest. */
@Composable
fun ThumbnailDialog(state: AppState) {
    val t = state.choosingThumbnail ?: return
    val chosen = state.thumbnailChoice(t)
    AlertDialog(
        onDismissRequest = { state.choosingThumbnail = null },
        title = { Text("Picture for ${t.name}") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Click one of the pictures in its Final folder. Automatic uses the newest, so each new edit shows straight away.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.RadioButton(chosen == null, onClick = { state.chooseThumbnail(t, null) })
                    Text("Automatic: newest (${t.finals.first().name})", style = MaterialTheme.typography.bodySmall)
                }
                for (f in t.finals) {
                    val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, f.path) { value = state.fileThumbnail(f) }
                    Row(Modifier.fillMaxWidth().clickable { state.chooseThumbnail(t, f) }.padding(4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        androidx.compose.material3.RadioButton(chosen?.path == f.path, onClick = { state.chooseThumbnail(t, f) })
                        Box(Modifier.size(72.dp).background(Color(0xFF0B1020), MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
                            img?.let { Image(it, f.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(f.name + if ("signed" in f.name.lowercase()) "  ✍ signed" else "", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                            Text(java.time.Instant.ofEpochMilli(f.lastModified()).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() + " · %.1f MB".format(f.length() / 1e6),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { state.choosingThumbnail = null }) { Text("Close") } },
    )
}

/** Old stacks found in another folder, and where each goes: the object's Stacked folder in the archive. */
@Composable
fun StackImportDialog(state: AppState) {
    val j = state.stackImport ?: return
    val p = j.plan
    AlertDialog(
        onDismissRequest = { state.cancelStackImport() },
        title = { Text(if (j.finished) "Old stacks copied in" else "Copy old stacks into the archive") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("From: ${j.source.path}  (only read, never changed)")
                Text("To: each object's Stacked folder in ${j.dest.path}", fontWeight = FontWeight.SemiBold)
                if (j.scanning || p == null) { Text("Looking for stacks…"); LinearProgressIndicator(Modifier.fillMaxWidth()); return@Column }
                Text("${j.todo.size} stacks (%.1f GB) for ${j.todo.map { it.target }.distinct().size} objects".format(j.todo.sumOf { it.source.size } / 1e9) +
                    (if (j.already > 0) ", ${j.already} already in the archive" else "") + ".")
                Text("Left out: ${p.duplicates} copies of the same stack, ${p.editSteps} AstroWizard edit steps, ${p.unknown.size} with no object name" +
                    (p.unknown.firstOrNull()?.let { " (e.g. ${it.path})" } ?: "") + ". Raw subs and failed subs are never copied here.",
                    style = MaterialTheme.typography.bodySmall)
                if (j.todo.isNotEmpty()) Text("Objects: " + j.todo.map { it.target }.distinct().sortedWith(LibraryTree.NaturalOrder).joinToString(", "), style = MaterialTheme.typography.bodySmall)
                if (j.examples.isNotEmpty() && !j.finished) {
                    Text("For example:", style = MaterialTheme.typography.bodySmall)
                    Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for ((from, to) in j.examples) {
                            Text(from, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("→ $to", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
                Text("Originals are not changed: nothing in ${j.source.path} is moved, renamed or deleted." + if (j.link) " Hard links use no extra space." else "", fontWeight = FontWeight.SemiBold)
                if (!j.running && !j.finished) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(j.link, onCheckedChange = { state.setStackImportLink(it) })
                    Text("Link instead of copying (same drive only: no extra space, files copied where linking fails)", style = MaterialTheme.typography.bodySmall)
                }
                if (j.running || j.finished) {
                    LinearProgressIndicator(progress = { if (j.todo.isEmpty()) 1f else j.done.toFloat() / j.todo.size }, modifier = Modifier.fillMaxWidth())
                    Text("${j.done} of ${j.todo.size}: ${j.linked} linked, ${j.copied} copied" + if (j.failed > 0) ", ${j.failed} failed" else "")
                    j.firstProblem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = {
            when {
                j.finished -> Button(onClick = { state.finishStackImport() }) { Text("Show them in the Library") }
                !j.running -> Button(onClick = { state.runStackImport() }, enabled = !j.scanning && j.todo.isNotEmpty()) { Text(if (j.link) "Link ${j.todo.size} stacks" else "Copy ${j.todo.size} stacks") }
            }
        },
        dismissButton = { if (!j.running) TextButton(onClick = { state.cancelStackImport() }) { Text(if (j.finished) "Close" else "Cancel") } },
    )
}

/** One object: picture, name, totals, and its newest stack with Open in AstroWizard. */
@Composable
fun ObjectRow(state: AppState, t: LibraryTree.Target, ids: List<String>, open: Boolean) {
    val outputs = state.libraryOutputs[t.name].orEmpty()
    val latest = outputs.firstOrNull()
    val newestFinal = t.finals.firstOrNull()
    val chosen = state.thumbnailPicks[t.name]
    val thumb by produceState(state.thumbnails[t.name], t.name, latest?.file?.path, newestFinal?.path, newestFinal?.lastModified(), chosen) {
        if (value == null || latest != null || newestFinal != null) value = state.objectThumbnail(t).also { state.thumbnails[t.name] = it }
    }
    Card(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Row(Modifier.fillMaxWidth().clickable { state.libraryOpen = if (open) state.libraryOpen - t.name else state.libraryOpen + t.name }.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TriStateCheckbox(tri(ids, state.librarySelected), onClick = {
                state.librarySelected = if (ids.all { it in state.librarySelected }) state.librarySelected - ids.toSet() else state.librarySelected + ids
            })
            Box(Modifier.size(84.dp).background(Color(0xFF0B1020), MaterialTheme.shapes.small)
                .then(if (t.finals.isNotEmpty()) Modifier.clickable { state.choosingThumbnail = t } else Modifier), contentAlignment = Alignment.Center) {
                val img = thumb
                if (img != null) Image(img, t.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Text(t.name.take(6), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text((if (open) "▾ " else "▸ ") + t.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp))
                    for (s in t.scopes.distinctBy { it.kind }) ScopeIcon(s.kind, 20.dp, Modifier.padding(end = 4.dp))
                }
                Text(listOfNotNull(
                    if (t.scopes.isEmpty()) "No subs" else "${t.scopes.joinToString(" + ") { it.name }} · ${t.nights} night(s) · ${t.subs} subs · ${LibraryTree.minutes(t.seconds)}",
                    "${t.stacks.size} earlier stack(s)".takeIf { t.stacks.isNotEmpty() },
                ).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                if (t.finals.isNotEmpty()) Text("Final: ${t.finals.size} version(s)" + (if (t.signed.isNotEmpty()) ", ${t.signed.size} signed" else "") +
                    " · newest ${t.finals.first().name}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                if (latest == null) Text("No stack yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else {
                    Text("Stack: ${latest.file.name} · ${latest.savedAt.toLocalDate()}" + (if (outputs.size > 1) " (+${outputs.size - 1} older)" else ""),
                        style = MaterialTheme.typography.bodySmall)
                    state.staleReason(t)?.let { Text("$it: stack again to include them.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                if (latest != null) Button(onClick = { state.sendToAstroWizard(latest.file) }) { Text("Open in AstroWizard") }
                Row {
                    val nStacks = remember(t, state.libraryOutputs[t.name]) { state.stacksOf(t).size }
                    TextButton(onClick = { state.showingStacks = t }) { Text("Stacked ($nStacks)") }
                    TextButton(onClick = { state.showingFinals = t }, enabled = t.finals.isNotEmpty()) { Text("Final (${t.finals.size})") }
                }
            }
        }
    }
}

/** Where stacks are saved, and the folder AstroWizard picks them up from. */
@Composable
fun OutputFolders(state: AppState) {
    var exe by remember { mutableStateOf(state.astroWizardExe) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val found = remember(exe) { findAstroWizard(exe) }
            Text("AstroWizard program:", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(exe, { exe = it; state.chooseAstroWizardExe(it) }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.width(340.dp),
                placeholder = { Text("found automatically", style = MaterialTheme.typography.bodySmall) }, isError = found == null)
            TextButton(onClick = { pickProgram("Choose AstroWizard.exe", found?.parentFile ?: File(exe).parentFile)?.let { exe = it.path; state.chooseAstroWizardExe(it.path) } }) { Text("Browse…") }
            Text(found?.let { "Found: ${it.path}" } ?: "Not found: Browse to AstroWizard.exe", style = MaterialTheme.typography.bodySmall,
                color = if (found != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Checkbox(state.openInAstroWizard, { state.chooseOpenInAstroWizard(it) })
            Text("Open each new stack in AstroWizard", style = MaterialTheme.typography.bodySmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Stacks go to: " + state.batchOutput.ifBlank { "each object's own folder" }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { pickFolder("Folder for stacks", state.batchOutput.takeIf { it.isNotBlank() }?.let(::File))?.let(state::chooseBatchOutput) }) { Text("Choose…") }
            if (state.batchOutput.isNotBlank()) TextButton(onClick = { state.chooseBatchOutput(null) }) { Text("Reset") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Also copy each stack's FITS to a folder (optional, not needed to open AstroWizard): " + state.astroWizardFolder.ifBlank { "off" }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { pickFolder("Folder to copy stacks into", state.astroWizardFolder.takeIf { it.isNotBlank() }?.let(::File))?.let(state::chooseAstroWizardFolder) }) { Text("Choose…") }
            if (state.astroWizardFolder.isNotBlank()) TextButton(onClick = { state.chooseAstroWizardFolder(null) }) { Text("Off") }
        }
    }
}

/** Where the clean archive goes: from the open folder to a new folder, chosen before the preview. */
@Composable
fun ArchiveSetupDialog(state: AppState) {
    val dest = state.archiveDest ?: return
    val src = state.archiveSource
    AlertDialog(
        onDismissRequest = { state.cancelArchivePlan() },
        title = { Text("Build a clean archive") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("From (only read, never changed):", style = MaterialTheme.typography.bodySmall)
                Text(src?.path ?: "", fontWeight = FontWeight.SemiBold)
                Text("To (a new or empty folder):", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(dest, { state.archiveDest = it }, singleLine = true, modifier = Modifier.width(460.dp))
                    TextButton(onClick = { pickFolder("Folder for the clean archive", File(dest).parentFile)?.let { state.archiveDest = it.path } }) { Text("Browse…") }
                }
                Text("Every raw sub, dark, flat and bias is placed in To as Object\\Scope\\Date\\lights (darks, flats, bias beside lights). " +
                    "On the same drive each file is a hard link to the original, so it uses no extra space. The next step shows examples before anything is written.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { Button(onClick = { state.planArchive(File(dest.trim())) }, enabled = dest.isNotBlank() && !state.busy) { Text("Preview") } },
        dismissButton = { TextButton(onClick = { state.cancelArchivePlan() }) { Text("Cancel") } },
    )
}

/** Preview, progress and result of building a clean archive. */
@Composable
fun ArchiveDialog(state: AppState) {
    ArchiveSetupDialog(state)
    val j = state.archiveJob ?: return
    val p = j.plan
    AlertDialog(
        onDismissRequest = { state.cancelArchivePlan() },
        title = { Text(if (j.finished) "Clean archive ready" else "Build a clean archive") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("From: ${j.source.path}  (only read, never changed)")
                Text("To: ${j.dest.path}", fontWeight = FontWeight.SemiBold)
                Text("${p.items.size} files (%.1f GB): ${p.targets} objects, ${p.nights} nights, as Object\\Scope\\Date\\lights with darks, flats and bias beside them.".format(p.bytes / 1e9))
                Text("Left out: ${p.duplicates} copies of the same sub, ${p.skippedStacks} stacks and failed subs.")
                if (p.renamedTargets.isNotEmpty()) Text("Renamed: " + p.renamedTargets.entries.joinToString(", ") { "${it.key} → ${it.value}" } + " (edit ${state.targetNamesFile.name} in ${state.targetNamesFile.parent}).")
                if (p.conflicts.isNotEmpty()) Text("${p.conflicts.size} files share a name with a different file; the first is kept, e.g. ${p.conflicts.first().second.path}.", color = MaterialTheme.colorScheme.error)
                if (j.examples.isNotEmpty() && !j.finished) {
                    Text("For example:", style = MaterialTheme.typography.bodySmall)
                    Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for ((from, to) in j.examples) {
                            Text(from, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("→ $to", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
                Text("Originals are not changed: nothing in ${j.source.path} is moved, renamed or deleted." +
                    if (j.link) " Hard links use no extra space." else "", fontWeight = FontWeight.SemiBold)
                if (!j.running && !j.finished) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(j.link, onCheckedChange = { state.setArchiveLink(it) })
                    Text("Link instead of copying (same drive only: no extra space, files copied where linking fails)", style = MaterialTheme.typography.bodySmall)
                }
                if (j.running || j.finished) {
                    LinearProgressIndicator(progress = { if (p.items.isEmpty()) 1f else j.done.toFloat() / p.items.size }, modifier = Modifier.fillMaxWidth())
                    Text("${j.done} of ${p.items.size}: ${j.linked} linked, ${j.copied} copied, ${j.existed} already there" + if (j.failed > 0) ", ${j.failed} failed" else "")
                    j.firstProblem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = {
            when {
                j.finished -> Button(onClick = { state.openArchive() }) { Text("Open it in the Library") }
                !j.running -> Button(onClick = { state.runArchive() }, enabled = p.items.isNotEmpty()) { Text(if (j.link) "Link ${p.items.size} files" else "Copy ${p.items.size} files") }
            }
        },
        dismissButton = { if (!j.running) TextButton(onClick = { state.cancelArchivePlan() }) { Text(if (j.finished) "Close" else "Cancel") } },
    )
}
