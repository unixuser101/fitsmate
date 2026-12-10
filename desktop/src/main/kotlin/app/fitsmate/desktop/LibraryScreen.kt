package app.fitsmate.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Card
import androidx.compose.material3.Surface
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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.detectDragGestures

private fun tri(ids: List<String>, chosen: Set<String>) = when (ids.count { it in chosen }) {
    0 -> ToggleableState.Off
    ids.size -> ToggleableState.On
    else -> ToggleableState.Indeterminate
}

/**
 * The archive as object → telescope → night. Tick an object, a telescope or single nights, then
 * Stack selected: one stack per object from everything ticked under it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(state: AppState) {
    val tree = state.libraryTree
    val picked = state.librarySelection()
    // A new picture saved in an object's Final folder becomes its thumbnail without a Refresh.
    androidx.compose.runtime.LaunchedEffect(state.libraryRoot, state.archiveSource) {
        while (true) { kotlinx.coroutines.delay(10_000); runCatching { state.refreshFinals() } }
    }
    Page("Library", state, back = false, actions = {
        if (state.server.running) Text("Server on, port ${state.serverPort}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 8.dp))
        TextButton(onClick = { state.openLibrary() }) { Text("Refresh") }
    }) { mod ->
        Column(mod.fillMaxSize().padding(horizontal = 16.dp)) {
            // One scrolling list: the summary scrolls away, the Stack buttons and what the PC is doing stay at the top.
            val listState = androidx.compose.foundation.lazy.rememberLazyListState()
            // A tile's Nights, Stacks or Finals link opens the card and scrolls to that step.
            androidx.compose.runtime.LaunchedEffect(state.libraryJump) {
                val key = state.libraryJump ?: return@LaunchedEffect
                kotlinx.coroutines.delay(50)
                val idx = libraryKeys.indexOf(key)
                if (idx >= 0) listState.animateScrollToItem(idx, -60)
                state.libraryJump = null
            }
            LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                libraryKeys.clear()
                libraryKeys += "summary"
                item(key = "summary") {
                    Column(Modifier.padding(top = 8.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Reading: ${state.archiveSource?.path ?: state.sourceName}", fontWeight = FontWeight.SemiBold)
                        Text("${tree.size} objects · ${tree.sumOf { it.nights }} nights · ${tree.sumOf { it.subs }} subs · ${LibraryTree.minutes(tree.sumOf { it.seconds })}. " +
                            "Stacks, failed subs and copies of the same sub are left out. Earlier stacks you put in an object's Stacked folder (e.g. M 1\\Stacked) are listed to combine in.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Stacks go to: " + state.batchOutput.ifBlank { "each object's own folder" } + ". Change it, the stacking options and SASpro / RC Astro, in Settings. Clean archive, check and old stacks are in Archive tools.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                libraryKeys += "actions"
                stickyHeader(key = "actions") {
                    androidx.compose.material3.Surface(Modifier.fillMaxWidth()) {
                      Column(Modifier.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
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
                        }
                        // Stacking and SASpro progress, always in view while the Library scrolls.
                        StackProgressBar(state)
                        SasProProgress(state)
                      }
                    }
                }
                val secs = state.librarySections
                val bySection = tree.groupBy { secs.sectionOf(it.name) }
                for (sec in secs.order(tree.map { it.name }) + secs.sections.filter { it !in bySection }) {
                  val members = bySection[sec].orEmpty()
                  val secOpen = sec in state.librarySectionsOpen
                  libraryKeys += "sec|$sec"
                  item(key = "sec|$sec") { SectionHeader(state, sec, members, secOpen) }
                  if (secOpen) for (t in members) {
                    val ids = state.libraryIds(t)
                    val open = t.name in state.libraryOpen
                    libraryKeys += "t|" + t.name
                    item(key = "t|" + t.name) {
                        ObjectRow(state, t, ids, open)
                    }
                    if (!open) continue
                    // Step 1: the subs, night by night; nights not in any stack yet are marked New.
                    libraryKeys += "subs|" + t.name
                    item(key = "subs|" + t.name) { StepHeader(1, "Subs by night") {
                        val used = remember(t, state.libraryOutputs[t.name]) { state.stackedSubNames(t) }
                        val fresh = t.scopes.sumOf { s -> s.nights.count { !state.nightStacked(it, used) } }
                        Text(if (t.subs == 0) "No subs in the archive for this object." else (if (fresh > 0) "$fresh night(s) not in a stack yet. " else "Every night is in a stack. ") + "Tick nights to choose what the next stack uses.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        TextButton(onClick = { state.checkBadSubs(t) }, enabled = t.subs > 0 && state.isLocal && state.badSubs == null && !state.batchRunning) { Text("Bad subs…") }
                    } }
                    for (s in t.scopes) {
                        val sIds = s.nights.map { state.libraryId(t, s, it) }
                        libraryKeys += "s|${t.name}|${s.name}"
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
                            libraryKeys += "n|$id"
                            item(key = "n|$id") {
                                val used = remember(t, state.libraryOutputs[t.name]) { state.stackedSubNames(t) }
                                Row(Modifier.padding(start = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(id in state.librarySelected, onCheckedChange = { on ->
                                        state.librarySelected = if (on) state.librarySelected + id else state.librarySelected - id
                                    })
                                    Text(n.night?.toString() ?: "No date", Modifier.width(110.dp))
                                    Text(n.describe, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    if (n.filters.size > 1 || n.exposures.size > 1) Text("mixed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    NightTag(state.nightStacked(n, used))
                                }
                            }
                        }
                    }
                    // Step 2: stack them. The Stack button lives here, with the stacks made so far.
                    libraryKeys += "stacks|" + t.name
                    item(key = "stacks|" + t.name) { StepHeader(2, "Stacks") {
                        val plan = stackPlan(state, t)
                        Button(onClick = { state.stackObject(plan.ids, false) }, enabled = plan.ok && !state.batchRunning) { Text(plan.label) }
                        OutlinedButton(onClick = { state.stackObject(plan.ids, true) }, enabled = plan.subs >= 3 && !state.batchRunning) { Text("☄ Comet") }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { state.showingStacks = t }) { Text("All stacks, combine, delete…") }
                    } }
                    val allStacks = state.stacksOf(t)
                    if (allStacks.isEmpty()) libraryKeys += "nostack|" + t.name
                    if (allStacks.isEmpty()) item(key = "nostack|" + t.name) { Text("No stacks yet.", Modifier.padding(start = 40.dp, bottom = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    for (f in allStacks) {
                        val old = t.stacks.firstOrNull { it.file.path == f.path }
                        val id = old?.let { state.libraryStackId(t, it) }
                        libraryKeys += "stf|${t.name}|${f.path}"
                        item(key = "stf|${t.name}|${f.path}") {
                            Row(Modifier.padding(start = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                                // Earlier stacks can be ticked to combine into the next stack.
                                if (id != null) Checkbox(id in state.librarySelected, onCheckedChange = { on ->
                                    state.librarySelected = if (on) state.librarySelected + id else state.librarySelected - id
                                }) else Spacer(Modifier.width(48.dp))
                                val stNights = remember(f.path, f.lastModified()) { state.stackNights(f) }
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    Text(listOfNotNull(
                                        java.time.Instant.ofEpochMilli(f.lastModified()).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString(),
                                        "%.0f MB".format(f.length() / 1e6),
                                        stNights?.takeIf { it.isNotEmpty() }?.let { n -> "from " + n.joinToString(", ") { "${it.label} (${it.subs})" } },
                                    ).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = { state.sendToEditor(f) }) { Text("Open in ${state.editorName}") }
                                SasProMenu(state, f, "✨ Process")
                            }
                        }
                    }
                    // Step 3: process a stack into a Final picture. The Process button lives here, with the Finals.
                    libraryKeys += "finals|" + t.name
                    item(key = "finals|" + t.name) { StepHeader(3, "Final pictures") {
                        val from = allStacks.firstOrNull()
                        if (from != null && (state.sasPro != null || state.pipes.isNotEmpty())) {
                            SasProMenu(state, from, "✨ Process the newest stack")
                            Text("from ${from.name}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        } else Text(if (from == null) "Stack first: processing starts from a stack." else "Set the SASpro folder in Settings to process here.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        TextButton(onClick = { state.showingFinals = t }, enabled = t.finals.isNotEmpty()) { Text("Open Finals (${t.finals.size})") }
                    } }
                    libraryKeys += "fin|" + t.name
                    item(key = "fin|" + t.name) {
                        if (t.finals.isEmpty()) Text("No final pictures yet.", Modifier.padding(start = 40.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else Row(Modifier.padding(start = 40.dp, bottom = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (f in t.finals.take(12)) Column(Modifier.width(140.dp).clickable { state.showingFinal = f; state.showingFinals = t }) {
                                val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, f.path, f.lastModified()) { value = state.fileThumbnail(f) }
                                Box(Modifier.fillMaxWidth().height(96.dp).background(Color(0xFF0B1020), MaterialTheme.shapes.small).clip(MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
                                    img?.let { Image(it, f.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                                }
                                // Two lines at most, cut with … so a long name never runs under the next picture.
                                Text(f.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                }
            }
        }
    }
}

/** The Library's item keys in order, so a tile's links can scroll to a step of its card. */
private val libraryKeys = ArrayList<String>()

/** The heading of a step in an object's card (1 Subs, 2 Stacks, 3 Final pictures), with that step's buttons beside it. */
@Composable
private fun StepHeader(n: Int, title: String, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, top = 10.dp, bottom = 2.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(24.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Text("$n", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        actions()
    }
}

/** "new" for a night that no stack has used yet, "stacked" for one that is in a stack. */
@Composable
private fun NightTag(stacked: Boolean) {
    val c = if (stacked) Color(0xFF81C995) else Color(0xFFFDD663)
    Box(Modifier.padding(start = 6.dp, end = 8.dp).then(if (stacked) Modifier.border(1.dp, c, RoundedCornerShape(9.dp)) else Modifier.background(c, RoundedCornerShape(9.dp))).padding(horizontal = 7.dp, vertical = 1.dp)) {
        Text(if (stacked) "stacked" else "new", style = MaterialTheme.typography.labelSmall, color = if (stacked) c else Color.Black)
    }
}

/** What an object's Stack button stacks: the ticked nights and stacks; else its new nights; else every night again. */
internal class StackPlan(val ids: Set<String>, val label: String, val subs: Int, val ok: Boolean)
internal fun stackPlan(state: AppState, t: LibraryTree.Target): StackPlan {
    val nights = t.scopes.flatMap { s -> s.nights.map { n -> Triple(s, n, state.libraryId(t, s, n)) } }
    val tickedN = nights.filter { it.third in state.librarySelected }
    val tickedS = t.stacks.map { state.libraryStackId(t, it) }.filter { it in state.librarySelected }
    if (tickedN.isNotEmpty() || tickedS.isNotEmpty()) {
        val subs = tickedN.sumOf { it.second.subs }
        return StackPlan((tickedN.map { it.third } + tickedS).toSet(),
            "Stack ticked: " + listOfNotNull("${tickedN.size} night(s), $subs subs".takeIf { tickedN.isNotEmpty() }, "${tickedS.size} stack(s)".takeIf { tickedS.isNotEmpty() }).joinToString(" + "),
            subs, subs >= 2 || tickedS.size >= 2)
    }
    val used = state.stackedSubNames(t)
    val fresh = nights.filter { !state.nightStacked(it.second, used) }
    val use = fresh.ifEmpty { nights }
    val subs = use.sumOf { it.second.subs }
    val label = when {
        nights.isEmpty() -> "Nothing to stack"
        fresh.isEmpty() -> "Stack all ${nights.size} night(s) again · $subs subs"
        fresh.size == nights.size -> "Stack all ${fresh.size} night(s) · $subs subs"
        else -> "Stack the new ${fresh.size} night(s) · $subs subs"
    }
    return StackPlan(use.map { it.third }.toSet(), label, subs, subs >= 2)
}

/** While a stack runs: a green bar for the stage it is on (checking subs, aligning, stacking…), with the object and how far. Nothing when idle. */
@Composable
fun StackProgressBar(state: AppState, modifier: Modifier = Modifier) {
    if (!state.batchRunning) return
    val frac = state.stackFraction
    val fill by androidx.compose.animation.core.animateFloatAsState(frac ?: 0f, androidx.compose.animation.core.tween(500), label = "stackFill")
    val green = Color(0xFF2E9E4F)
    val total = state.batch.size
    val done = state.batch.count { it.done }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    val secs = ((now - state.batchSince) / 1000).coerceAtLeast(0)
    // The same thick bar as SASpro's: it fills green, with what's running, how far and a clock written on it.
    Box(modifier.fillMaxWidth().height(30.dp).background(Color(0xFF1B2430), RoundedCornerShape(8.dp))
        .border(1.dp, green.copy(alpha = 0.7f), RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp))) {
        if (frac != null) Box(Modifier.fillMaxHeight().fillMaxWidth(fill).background(green))
        else LinearProgressIndicator(Modifier.fillMaxSize(), color = green.copy(alpha = 0.55f), trackColor = Color.Transparent)
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Stacking ${state.stackingObject ?: ""}" + (if (total > 1) " · object ${minOf(done + 1, total)} of $total" else "") + " · ${state.stackDoing ?: "starting…"}",
                color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (frac != null) Text("${(frac * 100).toInt()}%", color = Color.White, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
            Text("⏱ %d:%02d".format(secs / 60, secs % 60), color = Color.White, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            if (state.screen != Screen.Batch) TextButton(onClick = { state.screen = Screen.Batch }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp)) { Text("Watch", color = Color.White, style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = { state.cancelBatch() }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp)) { Text("Stop", color = Color.White, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** A Library section (a catalogue or one of your own): click to open or close it; right-click for its menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SectionHeader(state: AppState, sec: String, members: List<LibraryTree.Target>, open: Boolean) {
    val own = sec in state.librarySections.sections
    androidx.compose.foundation.ContextMenuArea(items = {
        listOfNotNull(
            androidx.compose.foundation.ContextMenuItem("New section…") { state.askNewSection = "" },
            if (own) androidx.compose.foundation.ContextMenuItem("Remove section $sec (its objects go back to their catalogues)") { state.removeSection(sec) } else null,
        )
    }) {
        Row(Modifier.fillMaxWidth().clickable { state.toggleSection(sec) }.background(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.small).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text((if (open) "▾ " else "▸ ") + sec, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            val picked = members.count { t -> state.libraryIds(t).any { it in state.librarySelected } }
            Text("${members.size} object${if (members.size == 1) "" else "s"} · ${members.sumOf { it.subs }} subs" + (if (picked > 0) " · $picked ticked" else ""), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private val VAGUE_NAME = Regex("""^(unknown|object|target|untitled|new target|lights?|no name|\?+|\d+)$""", RegexOption.IGNORE_CASE)
fun looksUnnamed(name: String) = VAGUE_NAME.matches(name.trim())

/** Renaming an object's folders, with a guess at what it is from its subs' FITS headers. */
@Composable
fun RenameDialog(state: AppState) {
    val t = state.renaming ?: return
    var name by remember(t.name) { mutableStateOf(if (looksUnnamed(t.name)) "" else t.name) }
    val guess = state.renameGuess
    androidx.compose.runtime.LaunchedEffect(guess) { if (guess?.name != null && name.isBlank()) name = guess.name!! }
    AlertDialog(onDismissRequest = { state.renaming = null },
        title = { Text("Rename ${t.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.width(480.dp)) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                    Column(Modifier.padding(10.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Guess from the FITS files", style = MaterialTheme.typography.titleSmall)
                        when {
                            state.renameLooking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp)); Text(state.renameStep ?: "Reading the subs' headers…", style = MaterialTheme.typography.bodySmall)
                            }
                            guess == null -> Text("Could not tell what the subs show.", style = MaterialTheme.typography.bodySmall)
                            else -> {
                                Text(guess.why, style = MaterialTheme.typography.bodySmall)
                                guess.name?.let { g ->
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("Best guess: " + g + (app.fitsmate.core.PictureInfo.commonName(g)?.let { " · $it" } ?: ""), fontWeight = FontWeight.SemiBold)
                                        TextButton(onClick = { name = g }) { Text("Use it") }
                                    }
                                }
                            }
                        }
                        if (!state.renameLooking) TextButton(onClick = { state.startRename(t) }) { Text("Guess again") }
                    }
                }
                OutlinedTextField(name, { name = it }, label = { Text("New name, e.g. M 31") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Renames the object's folder in the archive (and its mosaic folder). If a folder with that name exists, its subs are merged into it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { Button(onClick = { state.renameObject(t, name) }, enabled = name.isNotBlank() && name.trim() != t.name) { Text("Rename") } },
        dismissButton = { TextButton(onClick = { state.renaming = null }) { Text("Cancel") } })
}

/** Typing a name for a new section, then moving the object (if one was right-clicked) into it. */
@Composable
fun NewSectionDialog(state: AppState) {
    val forObject = state.askNewSection ?: return
    var name by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = { state.askNewSection = null },
        title = { Text("New Library section") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (forObject.isNotEmpty()) Text("$forObject goes into it.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it }, label = { Text("Name, e.g. Winter favourites") }, singleLine = true)
            }
        },
        confirmButton = { Button(onClick = { state.newSection(name, forObject.ifEmpty { null }); state.askNewSection = null }, enabled = name.isNotBlank()) { Text("Make section") } },
        dismissButton = { TextButton(onClick = { state.askNewSection = null }) { Text("Cancel") } })
}

/** An object's bad subs (from the sub check), and moving them to the Recycle Bin. */
@Composable
fun BadSubsDialog(state: AppState) {
    val j = state.badSubs ?: return
    var sure by remember(j.target) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { state.closeBadSubs() },
        title = { Text("Bad subs of ${j.target}") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    j.checking -> {
                        val a = state.analysing; val set = state.analysingSet
                        Text("Checking subs" + (set?.let { " in set ${it.first} of ${it.second}" } ?: "") + (a?.let { ": ${it.first} of ${it.second}" } ?: "") + " (saved results are reused)…")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    j.done != null -> Text(j.done)
                    j.count == 0 -> Text("No bad subs: every sub of ${j.target} passed the check at the current strictness.")
                    else -> {
                        Text("${j.count} subs are marked bad (trailing satellites, cloud, poor stars or trails, or marked by hand). They are already left out of stacks.",
                            style = MaterialTheme.typography.bodySmall)
                        for ((s, list) in j.bad) {
                            Text("${s.path}  (${list.size} of ${s.lightFrames.size})", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
                            for (e in list) Text("   " + e.name, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                        if (sure) Text("Move ${j.count} subs to the Recycle Bin? You can restore them from there. Originals elsewhere (e.g. in your old Star Data) are not touched.",
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            if (!j.checking && j.done == null && j.count > 0) {
                if (!sure) Button(onClick = { sure = true }, enabled = !j.deleting) { Text("Delete ${j.count} bad subs…") }
                else Button(onClick = { state.deleteBadSubs() }, enabled = !j.deleting,
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text(if (j.deleting) "Moving…" else "Move to Recycle Bin") }
            }
        },
        dismissButton = { if (!j.deleting) TextButton(onClick = { state.closeBadSubs() }) { Text(if (j.checking) "Stop waiting" else "Close") } },
    )
}

/** An object's stacks: name, when it was made, and what it was made from (its `_sources.csv`). */
@Composable
fun StacksDialog(state: AppState) {
    val t = state.showingStacks ?: return
    val stacks = remember(t, state.libraryOutputs) { state.stacksOf(t) }
    var open by remember(t) { mutableStateOf<String?>(null) }
    var confirmDelete by remember(t) { mutableStateOf<String?>(null) }
    var ticked by remember(t) { mutableStateOf<Set<String>>(emptySet()) }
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
                            Checkbox(f.path in ticked, onCheckedChange = { on -> ticked = if (on) ticked + f.path else ticked - f.path })
                            Column(Modifier.weight(1f)) {
                                Text(f.name, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodySmall)
                                Text("Made $made · %.0f MB".format(f.length() / 1e6) + (if (f.parentFile.path != stacks.first().parentFile.path) " · in ${f.parentFile.path}" else ""),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { state.sendToEditor(f) }) { Text(state.editorName) }
                            SasProMenu(state, f)
                            TextButton(onClick = { state.openFolder(f.parentFile) }) { Text("Folder") }
                            if (confirmDelete != f.path) TextButton(onClick = { confirmDelete = f.path }) { Text("🗑", color = MaterialTheme.colorScheme.error) }
                        }
                        if (confirmDelete == f.path) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Move this stack and its ${state.stackFamily(f).size - 1} saved file(s) (JPG, log, sources) to the Recycle Bin?",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                            Button(onClick = { confirmDelete = null; state.deleteStack(f) }, colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Delete") }
                            TextButton(onClick = { confirmDelete = null }) { Text("Keep") }
                        }
                        val nights = remember(f.path, f.lastModified()) { state.stackNights(f) }
                        if (!nights.isNullOrEmpty()) Text("Nights: " + nights.joinToString(", ") { "${it.label} (${it.subs})" },
                            style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
                        if (sources == null) Text("Made from: not recorded (made before Build 97, or by another app).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        confirmButton = {
            val picked = stacks.filter { it.path in ticked }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (picked.size >= 2) {
                    val shared = remember(ticked) {
                        val lists = picked.mapNotNull { p -> app.fitsmate.core.StackSources.read(p)?.let { src -> app.fitsmate.core.StackSources.subsOf(src) { q -> app.fitsmate.core.StackSources.read(File(q)) } } }
                        if (lists.size >= 2) app.fitsmate.core.StackSources.shared(lists).size else 0
                    }
                    if (shared > 0) Text("$shared subs are in more than one ticked stack, so they'd count twice.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error, modifier = Modifier.widthIn(max = 320.dp))
                }
                Button(onClick = { state.combineStacks(t, picked) }, enabled = picked.size >= 2 && !state.batchRunning) {
                    Text(if (picked.size < 2) "Tick 2 or more to combine" else "Combine ${picked.size} stacks")
                }
                TextButton(onClick = { state.showingStacks = null }) { Text("Close") }
            }
        },
    )
}

/** A window with all of an object's Final pictures: click one to see it large, zoom, and crop it into a new Final picture. */
/**
 * What Delete removes, in plain words: one picture, and the files that belong to it alone (its
 * full-quality FITS, its log, its starless and stars-only parts). Other pictures are not touched.
 */
internal fun deleteText(f: File, family: List<File>): String {
    val others = family.filter { it.absolutePath != f.absolutePath }
    fun kind(x: File): String {
        val n = x.name.lowercase()
        return when {
            x.parentFile?.name.equals(SasProWorkflows.PARTS_FOLDER, true) && n.contains("_starless.") -> "its starless part"
            x.parentFile?.name.equals(SasProWorkflows.PARTS_FOLDER, true) && n.contains("_stars.") -> "its stars-only part"
            x.extension.lowercase() in setOf("fit", "fits", "fts") -> "its full-quality FITS"
            x.extension.lowercase() in setOf("tif", "tiff") -> "its TIFF"
            x.extension.lowercase() == "txt" -> "its processing log"
            else -> "its " + x.extension.uppercase()
        }
    }
    return "Delete this one picture (${f.name})?" +
        (if (others.isEmpty()) "" else " Its own working files go with it: " + others.map(::kind).distinct().joinToString(", ") + ".") +
        " Nothing else in Final is touched, and signed or cropped versions stay. Everything goes to the Recycle Bin, so you can restore it."
}

@Composable
fun FinalsWindow(state: AppState) {
    val shown = state.showingFinals ?: return
    // Follow the Library, so a crop just saved appears in the list.
    val t = state.libraryTree.firstOrNull { it.name == shown.name } ?: shown
    var big by remember(shown.name, state.showingFinal) { mutableStateOf(state.showingFinal?.let { w -> t.finals.firstOrNull { it.path == w.path } } ?: t.finals.firstOrNull()) }
    androidx.compose.ui.window.Window(onCloseRequest = { state.showingFinals = null; state.showingFinal = null }, title = "Final pictures: ${t.name}",
        onKeyEvent = { e -> if (e.key == androidx.compose.ui.input.key.Key.Escape && e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) { state.showingFinals = null; state.showingFinal = null; true } else false },
        state = androidx.compose.ui.window.rememberWindowState(size = androidx.compose.ui.unit.DpSize(1280.dp, 860.dp))) {
        MaterialTheme(colorScheme = MaterialTheme.colorScheme) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
              Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { state.showingFinals = null; state.showingFinal = null }) { Text("← Back to the Library") }
                    Text("Final pictures: ${t.name}", fontWeight = FontWeight.SemiBold)
                    Text("(Esc also goes back)", style = MaterialTheme.typography.bodySmall)
                }
                Row(Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(150.dp), Modifier.width(340.dp).fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(t.finals.size, key = { t.finals[it].path }) { i ->
                            val f = t.finals[i]
                            val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, f.path, f.lastModified()) { value = state.fileThumbnail(f) }
                            Column(Modifier.clickable { big = f }.background(if ((big?.takeIf { b -> t.finals.any { it.path == b.path } } ?: t.finals.firstOrNull())?.path == f.path) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, MaterialTheme.shapes.small).padding(4.dp)) {
                                Box(Modifier.fillMaxWidth().heightIn(min = 110.dp, max = 110.dp).background(Color(0xFF0B1020), MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
                                    img?.let { Image(it, f.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                                }
                                Text(f.name + if ("signed" in f.name.lowercase()) " ✍" else "", style = MaterialTheme.typography.bodySmall, maxLines = 2)
                            }
                        }
                    }
                    Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        // After a delete the chosen picture is gone: show the newest one left.
                        val f = big?.takeIf { b -> t.finals.any { it.path == b.path } } ?: t.finals.firstOrNull()
                        if (f == null) Text("No pictures in Final yet.")
                        else FinalViewer(state, t, f) { saved -> big = saved }
                    }
                }
              }
            }
        }
    }
}

/**
 * FitsMate's grade of a Finish result (Good / Check / Poor, with what to try), and the person's own
 * grade beside it. Each grade the person gives is kept with the settings, so FitsMate learns which
 * settings work; a Good one can become the starting values for that kind of object.
 */
@Composable
private fun GradeRow(state: AppState, f: File) {
    var tick by remember(f.path) { mutableStateOf(0) }
    val grade by produceState<org.json.JSONObject?>(null, f.path, f.lastModified()) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { state.finalGrade(f) }.getOrNull() } }
    val rating by produceState<String?>(null, f.path, tick) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { state.finalRating(f) } }
    val summary by produceState<String?>(null, tick) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { state.ratingSummary() } }
    var said by remember(f.path) { mutableStateOf<String?>(null) }
    val g = grade ?: return
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val colour = when (g.optString("level")) { "good" -> Color(0xFF2E9E4F); "check" -> Color(0xFFE0A020); else -> Color(0xFFD04040) }
    Column(Modifier.fillMaxWidth().border(1.dp, colour, RoundedCornerShape(6.dp)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("FitsMate's grade: " + g.optString("label"), color = colour, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text("Your grade:", style = MaterialTheme.typography.bodySmall)
            for ((key, label) in listOf("good" to "👍 Good", "ok" to "👌 OK", "poor" to "👎 Poor")) {
                val on = rating == key
                if (on) Button(onClick = {}) { Text(label) }
                else OutlinedButton(onClick = {
                    scope.launch {
                        val r = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { state.rateFinal(f, key) } }
                        said = r.exceptionOrNull()?.let { it.message ?: it.toString() } ?: "Thanks: kept with this picture's settings."
                        tick++
                    }
                }) { Text(label) }
            }
        }
        val issues = g.optJSONArray("issues")
        if (issues != null) for (k in 0 until issues.length()) issues.optJSONObject(k)?.let { i ->
            Text((if (i.optString("level") == "poor") "✗ " else "! ") + i.optString("text"), style = MaterialTheme.typography.bodySmall)
        }
        if (rating == "good") TextButton(onClick = {
            scope.launch { said = runCatching { "Saved: new pictures of this kind start from these settings (" + state.useAsDefaults(f) + ")." }.getOrElse { it.message ?: it.toString() } }
        }) { Text("Use these settings as the starting point for this kind of object") }
        (said ?: summary)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
    }
}

/** Training mode: the versions side by side, each with FitsMate's grade; the person picks the best. */
@Composable
fun TrainingWindow(state: AppState) {
    val t = state.training ?: return
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var message by remember(t.round) { mutableStateOf<String?>(null) }
    var big by remember(t.round) { mutableStateOf<Int?>(null) }
    fun pick(name: String) = scope.launch { message = runCatching { "Saved ${state.pickTraining(name).name} in Final; its settings are now the starting point." }.getOrElse { it.message ?: it.toString() } }
    androidx.compose.ui.window.Window(onCloseRequest = { state.endTraining() }, title = "Training: ${t.objectName ?: t.stack.name}",
        state = androidx.compose.ui.window.rememberWindowState(size = androidx.compose.ui.unit.DpSize(1300.dp, 900.dp))) {
        MaterialTheme(colorScheme = MaterialTheme.colorScheme) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { state.endTraining() }) { Text("← Done") }
                        Column(Modifier.weight(1f)) {
                            Text("Training round ${t.round}: ${t.objectName ?: t.stack.name} (${t.profileLabel})", fontWeight = FontWeight.SemiBold)
                            Text(if (t.allBad != null) "You marked all ${t.versions.size} as bad. " + t.allBad
                                else if (t.picked == null) (if (t.spread > 1.5) "Bolder versions, twice as far apart. " else "") + "Pick the version you like best. It becomes the picture in Final, and its settings the starting point for every ${t.profileLabel.lowercase()}."
                                else "Picked version ${t.picked}. Another round makes 4 new versions closer to it.", style = MaterialTheme.typography.bodySmall)
                        }
                        if (t.picked != null && !t.running) Button(onClick = { state.trainAgain() }) { Text("Another round around my pick") }
                        if (t.picked == null && t.allBad == null && !t.running && t.versions.isNotEmpty())
                            OutlinedButton(onClick = { state.trainingAllBad() }) { Text("✗ All bad") }
                        if (t.allBad != null && !t.running) Button(onClick = { state.trainWider() }) { Text("Try bolder versions") }
                    }
                    if (t.running) SasProProgress(state)
                    t.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    message?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
                    // One version full size: click a picture in the grid; Previous/Next go through them, and All 4 (or a click on it) goes back.
                    val bi = big?.takeIf { it in t.versions.indices }
                    if (bi != null) {
                        val v = t.versions[bi]
                        val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, v.jpg.path, v.jpg.lastModified()) { value = state.fileImage(v.jpg, 3000) }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { big = null }) { Text("▦ All ${t.versions.size}") }
                            Button(onClick = { big = bi - 1 }, enabled = bi > 0) { Text("◀ Previous") }
                            Column(Modifier.weight(1f)) {
                                Text("${v.variant.name}: ${v.variant.about}", fontWeight = FontWeight.SemiBold)
                                v.grade?.let { Text("FitsMate's grade: " + it.summary(), style = MaterialTheme.typography.bodySmall) }
                            }
                            if (t.picked == null && t.allBad == null) Button(enabled = !t.running, onClick = { pick(v.variant.name) }) { Text("Pick this one") }
                            else if (t.picked == v.variant.name) Text("✓ Your pick", color = Color(0xFF2E9E4F), fontWeight = FontWeight.SemiBold)
                            Button(onClick = { big = bi + 1 }, enabled = bi < t.versions.size - 1) { Text("Next ▶") }
                        }
                        Box(Modifier.fillMaxSize().background(Color.Black).clickable { big = null }, contentAlignment = Alignment.Center) {
                            img?.let { Image(it, v.variant.about, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) } ?: Text("Loading…", color = Color.Gray)
                        }
                    } else androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Fixed(2), Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(t.versions.size, key = { t.versions[it].jpg.path + t.round }) { i ->
                            val v = t.versions[i]
                            val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, v.jpg.path, v.jpg.lastModified()) { value = state.fileImage(v.jpg, 1400) }
                            val picked = t.picked == v.variant.name
                            Column(Modifier.border(if (picked) 3.dp else 1.dp, if (picked) Color(0xFF2E9E4F) else Color.Gray, RoundedCornerShape(8.dp)).padding(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(Modifier.fillMaxWidth().height(330.dp).background(Color.Black).clickable { big = i }, contentAlignment = Alignment.TopEnd) {
                                    img?.let { Image(it, v.variant.about, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) } ?: Text("Loading…", color = Color.Gray)
                                    Text("🔍 Click to see it full size", color = Color.White, style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(6.dp).background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${v.variant.name}: ${v.variant.about}", fontWeight = FontWeight.SemiBold)
                                        v.grade?.let { Text("FitsMate's grade: " + it.summary(), style = MaterialTheme.typography.bodySmall) }
                                    }
                                    if (t.picked == null && t.allBad == null) Button(enabled = !t.running, onClick = { pick(v.variant.name) }) { Text("Pick this one") }
                                    else if (picked) Text("✓ Your pick", color = Color(0xFF2E9E4F), fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Sign & info on the PC: the same signature, logo and info box as the phone, saved as a new picture beside [f]. */
@Composable
private fun SignPanel(state: AppState, f: File, onClose: () -> Unit, onSaved: (File) -> Unit) {
    val start by produceState<AppState.CardStart?>(null, f.path) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { state.cardStart(f) }.getOrNull() } }
    val s0 = start
    var signed by remember(s0) { mutableStateOf(s0?.signed ?: true) }
    var sigText by remember(s0) { mutableStateOf(state.signature) }
    var sigImage by remember(s0) { mutableStateOf(s0?.sigImage ?: false) }
    var logo by remember(s0) { mutableStateOf(s0?.logo ?: false) }
    var info by remember(s0) { mutableStateOf(s0?.info ?: true) }
    var lines by remember(s0) { mutableStateOf(s0?.lines?.joinToString("\n").orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember(f.path) { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small).padding(10.dp)
        .verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("✍ Sign & info: makes a new picture beside this one; this one stays as it is.", fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Checkbox(signed, { signed = it }); Text("Signature")
            if (state.signatureImageFile.isFile) { Spacer(Modifier.width(12.dp)); androidx.compose.material3.Checkbox(sigImage, { sigImage = it }, enabled = signed); Text("use my signature picture") }
            if (state.logoImageFile.isFile) { Spacer(Modifier.width(12.dp)); androidx.compose.material3.Checkbox(logo, { logo = it }); Text("Logo") }
            Spacer(Modifier.width(12.dp)); androidx.compose.material3.Checkbox(info, { info = it }); Text("Info box")
        }
        if (signed && !sigImage) OutlinedTextField(sigText, { sigText = it }, label = { Text("Signature text") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (info) OutlinedTextField(lines, { lines = it }, label = { Text("Info box (one line each, up to 8)" + (s0?.stack?.let { " · details from $it" } ?: "")) },
            minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy && s0 != null, onClick = {
                busy = true; problem = null
                if (signed && !sigImage && sigText.isNotBlank()) state.signature = sigText.trim()
                scope.launch {
                    val r = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        state.makeSignedVersion(f, signed, sigText, sigImage, logo, info, lines.split('\n')) } }
                    busy = false
                    r.onSuccess { out -> state.useSignedVersion(out); onSaved(out) }.onFailure { problem = it.message ?: it.toString() }
                }
            }) { Text(if (busy) "Making it…" else "Make signed version") }
            TextButton(onClick = onClose) { Text("Cancel") }
            TextButton(onClick = { state.openPictureSettings() }) { Text("Signature picture & logo settings…") }
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

/** One Final picture: zoom (wheel, buttons), pan (drag), and crop (drag a box, then save it as a new Final picture). */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun FinalViewer(state: AppState, t: LibraryTree.Target, f: File, onSaved: (File) -> Unit) {
    val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, f.path, f.lastModified()) { value = null; value = state.fileImage(f, 3000) }
    val dims by produceState<Pair<Int, Int>?>(null, f.path, f.lastModified()) { value = state.pictureSize(f) }
    var zoom by remember(f.path) { mutableStateOf(1f) }
    var pan by remember(f.path) { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var cropping by remember(f.path) { mutableStateOf(false) }
    // The crop box, as fractions of the picture: always inside it (see CropBox).
    var cropBox by remember(f.path) { mutableStateOf<app.fitsmate.core.FinalCrop.Fractions?>(null) }
    var box by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var saving by remember { mutableStateOf(false) }
    var message by remember(f.path) { mutableStateOf<String?>(null) }
    var confirmDelete by remember(f.path) { mutableStateOf(false) }
    var signing by remember(f.path) { mutableStateOf(false) }
    val settings by produceState<String?>(null, f.path, f.lastModified()) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { state.finalSettings(f) } }
    val steps by produceState<List<SasProWorkflows.Shot>>(emptyList(), f.path, f.lastModified()) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SasProWorkflows.readSteps(f) } }
    var showSettings by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // Where the picture sits in the box at zoom 1 (fitted, centred), and screen point -> picture fraction.
    fun fitted(): androidx.compose.ui.geometry.Rect? {
        val im = img ?: return null
        if (box.width == 0 || box.height == 0) return null
        val s = minOf(box.width.toFloat() / im.width, box.height.toFloat() / im.height)
        val w = im.width * s; val h = im.height * s
        return androidx.compose.ui.geometry.Rect((box.width - w) / 2, (box.height - h) / 2, (box.width + w) / 2, (box.height + h) / 2)
    }
    // Not clamped: a point past the picture's edge is below 0 or above 1, and CropBox pins the box to the edge.
    fun toFraction(p: androidx.compose.ui.geometry.Offset): androidx.compose.ui.geometry.Offset? {
        val r = fitted() ?: return null
        val c = androidx.compose.ui.geometry.Offset(box.width / 2f, box.height / 2f)
        val q = c + (p - pan - c) / zoom
        return androidx.compose.ui.geometry.Offset((q.x - r.left) / r.width, (q.y - r.top) / r.height)
    }
    fun toScreen(x: Double, y: Double): androidx.compose.ui.geometry.Offset? {
        val r = fitted() ?: return null
        val c = androidx.compose.ui.geometry.Offset(box.width / 2f, box.height / 2f)
        return c + (androidx.compose.ui.geometry.Offset(r.left + x.toFloat() * r.width, r.top + y.toFloat() * r.height) - c) * zoom + pan
    }
    val cropFractions = cropBox?.normalised()
    val cropPixels = dims?.let { (w, h) -> cropFractions?.let { app.fitsmate.core.FinalCrop.pixels(it, w, h) } }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.weight(1f)) {
            Text(f.name, fontWeight = FontWeight.SemiBold)
            Text(listOfNotNull(java.time.Instant.ofEpochMilli(f.lastModified()).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString(),
                dims?.let { "${it.first}×${it.second}" }, "zoom %.0f%%".format(zoom * 100)).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { zoom = (zoom / 1.25f).coerceAtLeast(1f); if (zoom == 1f) pan = androidx.compose.ui.geometry.Offset.Zero }) { Text("−") }
        TextButton(onClick = { zoom = 1f; pan = androidx.compose.ui.geometry.Offset.Zero }) { Text("Fit") }
        TextButton(onClick = { zoom = (zoom * 1.25f).coerceAtMost(16f) }) { Text("+") }
    }
    // The actions on their own line, so none is pushed off the window's edge.
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!cropping) OutlinedButton(onClick = { cropping = true; cropBox = app.fitsmate.core.FinalCrop.Fractions(0.05, 0.05, 0.95, 0.95); message = null }) { Text("Crop…") }
        else TextButton(onClick = { cropping = false; cropBox = null }) { Text("Cancel crop") }
        if (f.extension.lowercase() !in setOf("fit", "fits", "fts")) OutlinedButton(onClick = { signing = !signing; message = null }) { Text(if (signing) "Close Sign & info" else "✍ Sign & info…") }
        TextButton(onClick = { state.chooseThumbnail(t, f) }) { Text("Use as picture") }
        TextButton(onClick = { state.openFolder(f.parentFile) }) { Text("Folder") }
        if (state.sasPro != null && state.finalFits(f) != null) {
            var open by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { open = true }, enabled = state.sasProWorking == null) { Text(if (state.sasProWorking != null) "Working…" else "Adjust ▾") }
                DropdownMenu(open, onDismissRequest = { open = false }) {
                    for (a in SasProWorkflows.adjustments) DropdownMenuItem(text = { Column { Text(a.name); Text(a.description, style = MaterialTheme.typography.bodySmall) } }, onClick = {
                        open = false
                        message = "${a.name}: SASpro is working on it…"
                        scope.launch {
                            runCatching { state.adjustFinal(f, a) }
                                .onSuccess { jpg -> message = "Saved ${jpg.name}"; onSaved(jpg) }
                                .onFailure { message = "${a.name} didn't work: ${it.message ?: it}" }
                        }
                    })
                }
            }
        }
        if (settings != null || steps.isNotEmpty()) Button(onClick = { showSettings = !showSettings }) { Text(if (showSettings) "Back to the picture" else "Steps & sliders (${steps.size})") }
        if (!confirmDelete) TextButton(onClick = { confirmDelete = true }) { Text("🗑 Delete…", color = MaterialTheme.colorScheme.error) }
    }
    if (!cropping) GradeRow(state, f)
    if (showSettings) SasProProgress(state)
    if (signing) SignPanel(state, f, onClose = { signing = false }) { out -> message = "Saved ${out.name}. It's now the object's picture."; signing = false; onSaved(out) }
    if (showSettings && steps.isNotEmpty()) StepsStrip(state, f, steps, onSaved)
    else settings?.takeIf { showSettings }?.let { text ->
        Box(Modifier.fillMaxWidth().heightIn(max = 220.dp).background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small).padding(8.dp)) {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(text, Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), style = MaterialTheme.typography.bodySmall,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
        }
    }
    if (confirmDelete) {
        val family = remember(f.path) { state.finalFamily(f) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(deleteText(f, family),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
            Button(onClick = { confirmDelete = false; scope.launch { state.notice = state.deleteFinal(f) } },
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Delete") }
            TextButton(onClick = { confirmDelete = false }) { Text("Keep") }
        }
    }
    if (cropping) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(cropPixels?.let { "Crop ${it[2]}×${it[3]} at ${it[0]},${it[1]}. Drag a corner or side handle to resize, inside the box to move it. Saved as a new picture in Final, the original stays as it is." }
            ?: "Drag a box over the part to keep. Zoom first for a close crop.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Button(onClick = {
            val c = cropFractions ?: return@Button
            saving = true
            scope.launch {
                val r = runCatching { state.saveFinalCrop(f, c) }
                saving = false
                r.onSuccess { out -> message = "Saved ${out.name}"; cropping = false; cropBox = null; state.refreshFinals(); onSaved(out) }
                    .onFailure { message = "Couldn't save the crop: ${it.message ?: it}" }
            }
        }, enabled = cropPixels != null && !saving) { Text(if (saving) "Saving…" else "Save crop") }
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
    Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds()
        .onSizeChanged { box = it }
        .onPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Scroll) { e ->
            val dy = e.changes.firstOrNull()?.scrollDelta?.y ?: 0f
            if (dy != 0f) {
                val old = zoom
                val nz = (if (dy < 0) zoom * 1.2f else zoom / 1.2f).coerceIn(1f, 16f)
                // Keep the point under the mouse where it is.
                val p = e.changes.first().position
                val c = androidx.compose.ui.geometry.Offset(box.width / 2f, box.height / 2f)
                pan = if (nz == 1f) androidx.compose.ui.geometry.Offset.Zero else p - c - (p - pan - c) * (nz / old)
                zoom = nz
            }
        }
        .pointerInput(f.path, cropping) {
            // Crop: drag a handle (corners and the middle of each side) to resize, inside the box to move it,
            // outside it to draw a new one. The box never goes past the picture's edges.
            var grab = app.fitsmate.core.CropBox.Grab.New
            var startBox = app.fitsmate.core.FinalCrop.Fractions(0.0, 0.0, 1.0, 1.0)
            var from = androidx.compose.ui.geometry.Offset.Zero
            fun px(): Pair<Double, Double> { val r = fitted(); return if (r == null) 0.01 to 0.01 else 1.0 / (r.width * zoom) to 1.0 / (r.height * zoom) }
            detectDragGestures(
                onDragStart = { o ->
                    val p = toFraction(o)
                    if (cropping && p != null) {
                        val (kx, ky) = px()
                        startBox = cropBox ?: app.fitsmate.core.FinalCrop.Fractions(0.0, 0.0, 1.0, 1.0); from = p
                        grab = app.fitsmate.core.CropBox.grab(startBox, p.x.toDouble(), p.y.toDouble(), 14 * kx, 14 * ky)
                    }
                },
                onDrag = { change, d ->
                    change.consume()
                    val p = toFraction(change.position)
                    if (cropping) { if (p != null) { val (kx, ky) = px()
                        cropBox = app.fitsmate.core.CropBox.drag(startBox, grab, from.x.toDouble(), from.y.toDouble(), p.x.toDouble(), p.y.toDouble(), 16 * kx, 16 * ky) } }
                    else if (zoom > 1f) pan += d
                },
            )
        }, contentAlignment = Alignment.Center) {
        val im = img
        if (im == null) Text("Loading…", color = Color.Gray)
        else Image(im, f.name, Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }, contentScale = ContentScale.Fit)
        val cb = cropFractions
        val a = cb?.let { toScreen(it.left, it.top) }; val b = cb?.let { toScreen(it.right, it.bottom) }
        if (cropping && cb != null && a != null && b != null) androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val tl = androidx.compose.ui.geometry.Offset(minOf(a.x, b.x), minOf(a.y, b.y))
            val sz = androidx.compose.ui.geometry.Size(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y))
            val dim = Color.Black.copy(alpha = 0.5f)
            drawRect(dim, androidx.compose.ui.geometry.Offset.Zero, androidx.compose.ui.geometry.Size(size.width, tl.y))
            drawRect(dim, androidx.compose.ui.geometry.Offset(0f, tl.y + sz.height), androidx.compose.ui.geometry.Size(size.width, size.height - tl.y - sz.height))
            drawRect(dim, androidx.compose.ui.geometry.Offset(0f, tl.y), androidx.compose.ui.geometry.Size(tl.x, sz.height))
            drawRect(dim, androidx.compose.ui.geometry.Offset(tl.x + sz.width, tl.y), androidx.compose.ui.geometry.Size(size.width - tl.x - sz.width, sz.height))
            drawRect(Color(0xFFFFC107), tl, sz, style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
            cropHandles(app.fitsmate.core.CropBox.handles(cb).mapNotNull { (_, h) -> toScreen(h.first, h.second) })
        }
        // While SASpro works, the progress sits on the picture itself, along its bottom edge.
        if (!showSettings) SasProProgress(state, Modifier.align(Alignment.BottomCenter).padding(10.dp))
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

/** One object: picture, name, totals, and its newest stack with Open in SASpro (or AstroWizard). */
@Composable
fun ObjectRow(state: AppState, t: LibraryTree.Target, ids: List<String>, open: Boolean) {
    val outputs = state.libraryOutputs[t.name].orEmpty()
    val latest = outputs.firstOrNull()
    val newestFinal = t.finals.firstOrNull()
    val chosen = state.thumbnailPicks[t.name]
    val thumb by produceState(state.thumbnails[t.name], t.name, latest?.file?.path, newestFinal?.path, newestFinal?.lastModified(), chosen) {
        if (value == null || latest != null || newestFinal != null) value = state.objectThumbnail(t).also { state.thumbnails[t.name] = it }
    }
    androidx.compose.foundation.ContextMenuArea(items = {
        val here = state.librarySections.sectionOf(t.name)
        val home = app.fitsmate.core.LibrarySections.catalogue(t.name)
        // Every section, the catalogues' and your own, as one list to pick from.
        (listOf(home) + app.fitsmate.core.LibrarySections.CATALOGUES + state.librarySections.sections).distinct().filter { it != here }.map { sec ->
            androidx.compose.foundation.ContextMenuItem(if (sec == home) "Move back to $sec" else "Move to $sec") { state.moveToSection(t.name, sec) }
        } + androidx.compose.foundation.ContextMenuItem("Move to a new section…") { state.askNewSection = t.name } +
            androidx.compose.foundation.ContextMenuItem("Rename… (with a guess from its FITS files)") { state.startRename(t) }
    }) {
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
                    Text((if (open) "▾ " else "▸ ") + t.name + (app.fitsmate.core.PictureInfo.commonName(t.name)?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp))
                    for (s in t.scopes.distinctBy { it.kind }) ScopeIcon(s.kind, 20.dp, Modifier.padding(end = 4.dp))
                }
                Text(if (t.scopes.isEmpty()) "No subs" else "${t.scopes.joinToString(" + ") { it.name }} · ${t.subs} subs · ${LibraryTree.minutes(t.seconds)}", style = MaterialTheme.typography.bodySmall)
                // The three steps as links: nights, stacks, finals. Each opens the card at that step.
                val used = remember(t, state.libraryOutputs[t.name]) { state.stackedSubNames(t) }
                val fresh = t.scopes.sumOf { s -> s.nights.count { !state.nightStacked(it, used) } }
                val nStacks = remember(t, state.libraryOutputs[t.name]) { state.stacksOf(t).size }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    StepChip("🌙 ${t.nights} night" + (if (t.nights == 1) "" else "s") + (if (fresh > 0) " · $fresh new" else ""), warn = fresh > 0, dim = false) { state.jumpTo(t, "subs") }
                    StepChip("▦ $nStacks stack" + (if (nStacks == 1) "" else "s"), warn = false, dim = nStacks == 0) { state.jumpTo(t, "stacks") }
                    StepChip("★ ${t.finals.size} final" + (if (t.finals.size == 1) "" else "s") + (if (t.signed.isNotEmpty()) " · ${t.signed.size} signed" else ""), warn = false, dim = t.finals.isEmpty()) { state.jumpTo(t, "finals") }
                }
                if (latest != null) state.staleReason(t)?.let { Text("$it: stack again to include them.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = { state.startRename(t) }, enabled = state.isLocal && !state.batchRunning) {
                    Text(if (looksUnnamed(t.name)) "What is this? Guess from FITS…" else "Rename…")
                }
            }
        }
    }
    }
}

/** A link on a Library tile to one step of the object's card. */
@Composable
private fun StepChip(text: String, warn: Boolean, dim: Boolean, onClick: () -> Unit) {
    val c = when { warn -> Color(0xFFFDD663); dim -> MaterialTheme.colorScheme.onSurfaceVariant; else -> MaterialTheme.colorScheme.primary }
    Box(Modifier.clip(RoundedCornerShape(14.dp)).border(1.dp, if (warn) c else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
        .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = c)
    }
}

/** Where stacks are saved, SASpro (or AstroWizard), and the folder a processing app picks them up from. */
@Composable
fun OutputFolders(state: AppState) {
    var exe by remember { mutableStateOf(state.astroWizardExe) }
    var sasPath by remember { mutableStateOf(state.sasProPath) }
    var rcPath by remember { mutableStateOf(state.rcAstroPath) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val found = state.sasPro
            Text("SASpro folder:", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(sasPath, { sasPath = it; state.chooseSasProPath(it) }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.width(340.dp),
                placeholder = { Text("found automatically", style = MaterialTheme.typography.bodySmall) }, isError = found == null)
            TextButton(onClick = { pickFolder("Choose the Seti Astro Suite Pro folder", found?.home ?: File(sasPath).takeIf { it.isDirectory })?.let { sasPath = it.path; state.chooseSasProPath(it.path) } }) { Text("Browse…") }
            Text(found?.let { "Found: ${it.home.path}" } ?: "Not found: Browse to the Seti Astro Suite Pro folder (for example D:\\Astronomy\\code\\setiastrosuitepro)", style = MaterialTheme.typography.bodySmall,
                color = if (found != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        }
        if (state.sasPro != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Checkbox(state.sasProSolve, { state.chooseSasProSolve(it) })
                Text("When FitsMate can't plate solve a new stack, ask SASpro (it can solve blind, with no RA/Dec)", style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("After each new stack, run SASpro's:", style = MaterialTheme.typography.bodySmall)
                FilterChip(selected = state.sasProAutoWorkflow.isBlank(), onClick = { state.chooseSasProAutoWorkflow("") }, label = { Text("Nothing", style = MaterialTheme.typography.bodySmall) })
                for (wf in SasProWorkflows.all) FilterChip(selected = state.sasProAutoWorkflow == wf.id, onClick = { state.chooseSasProAutoWorkflow(wf.id) },
                    label = { Text(wf.name, style = MaterialTheme.typography.bodySmall) })
                for (p in state.pipes) FilterChip(selected = state.sasProAutoWorkflow == p.id, onClick = { state.chooseSasProAutoWorkflow(p.id) },
                    label = { Text(p.name + " (mine)", style = MaterialTheme.typography.bodySmall) })
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val rc = state.rcAstro
                Text("RC Astro (rc-astro.exe):", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(rcPath, { rcPath = it; state.chooseRcAstroPath(it) }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.width(340.dp),
                    placeholder = { Text("found automatically", style = MaterialTheme.typography.bodySmall) })
                TextButton(onClick = { pickProgram("Choose rc-astro.exe", rc?.exe?.parentFile ?: File(rcPath).parentFile)?.let { rcPath = it.path; state.chooseRcAstroPath(it.path) } }) { Text("Browse…") }
                Text(rc?.let { "Found: ${it.exe.path}. BlurXTerminator, NoiseXTerminator and StarXTerminator steps use it." }
                    ?: "Not found: the RC Astro workflows skip their BlurX, NoiseX and StarX steps", style = MaterialTheme.typography.bodySmall,
                    color = if (rc != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            }
            SasProProgress(state)
        }
        if (state.sasPro == null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val found = remember(exe) { findAstroWizard(exe) }
            Text("AstroWizard program:", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(exe, { exe = it; state.chooseAstroWizardExe(it) }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.width(340.dp),
                placeholder = { Text("found automatically", style = MaterialTheme.typography.bodySmall) }, isError = found == null)
            TextButton(onClick = { pickProgram("Choose AstroWizard.exe", found?.parentFile ?: File(exe).parentFile)?.let { exe = it.path; state.chooseAstroWizardExe(it.path) } }) { Text("Browse…") }
            Text(found?.let { "Found: ${it.path}" } ?: "Not found: Browse to AstroWizard.exe", style = MaterialTheme.typography.bodySmall,
                color = if (found != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Stack at:", style = MaterialTheme.typography.bodySmall)
            for (r in app.fitsmate.core.stack.Resolution.entries) FilterChip(selected = state.stackResolution == r, onClick = { state.chooseResolution(r) }, label = { Text(r.label, style = MaterialTheme.typography.bodySmall) })
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Checkbox(state.openInAstroWizard, { state.chooseOpenInAstroWizard(it) })
            Text("Open each new stack in ${state.editorName}", style = MaterialTheme.typography.bodySmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Stacks go to: " + state.batchOutput.ifBlank { "each object's own folder" }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { pickFolder("Folder for stacks", state.batchOutput.takeIf { it.isNotBlank() }?.let(::File))?.let(state::chooseBatchOutput) }) { Text("Choose…") }
            if (state.batchOutput.isNotBlank()) TextButton(onClick = { state.chooseBatchOutput(null) }) { Text("Reset") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Also copy each stack's FITS to a processing folder (for example PixInsight with RC Astro; optional): " + state.astroWizardFolder.ifBlank { "off" }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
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

/**
 * A button that runs one of SASpro's canned workflows on [stack] ([SasProWorkflows]); the result
 * goes to the object's Final folder. Nothing shows when SASpro isn't on this PC.
 */
@Composable
fun SasProMenu(state: AppState, stack: File, label: String = "SASpro workflow") {
    if (state.sasPro == null && state.pipes.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, enabled = state.sasProWorking == null) { Text(if (state.sasProWorking != null) "SASpro busy…" else "$label ▾") }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            // Your own workflows (Workflows page) first: they are the ones you made for this.
            if (state.pipes.isNotEmpty()) {
                Text("My workflows", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                for (p in state.pipes) DropdownMenuItem(
                    text = {
                        Column {
                            val problems = p.problems()
                            Text(p.name, fontWeight = FontWeight.Medium)
                            Text(problems.firstOrNull() ?: p.description.ifBlank { pipeSummary(p) }, style = MaterialTheme.typography.bodySmall,
                                color = if (problems.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, modifier = Modifier.widthIn(max = 420.dp))
                        }
                    },
                    onClick = { open = false; state.runPipeNow(stack, p) }, enabled = p.problems().isEmpty(),
                )
                if (state.sasPro != null) {
                    androidx.compose.material3.HorizontalDivider()
                    Text("FitsMate's SASpro workflows", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                }
            }
            if (state.sasPro != null) for (wf in SasProWorkflows.all) DropdownMenuItem(
                text = {
                    Column {
                        Text(wf.name + (if (wf.needsRcAstro && state.rcAstro == null) " (RC Astro not found: its steps are skipped)" else ""), fontWeight = FontWeight.Medium)
                        Text(wf.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(max = 420.dp))
                    }
                },
                onClick = { open = false; state.finishInSasProNow(stack, wf) },
            )
            if (state.sasPro != null) {
                androidx.compose.material3.HorizontalDivider()
                val trainWf = SasProWorkflows.byId(if (state.rcAstro != null) "osc_rc" else "quick")!!
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("🎓 Training mode: 4 versions, you pick the best", fontWeight = FontWeight.Medium)
                            Text("${trainWf.name}, made 4 ways (as now, softer, punchier, darker). Your pick becomes the picture and the starting point for this kind of object; " +
                                "another round then closes in on it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(max = 420.dp))
                        }
                    },
                    onClick = { open = false; state.startTraining(stack, trainWf) }, enabled = state.sasProWorking == null,
                )
            }
        }
    }
}


/**
 * A run's steps in order, each in a box coloured by what did it (SASpro, RC Astro, Cosmic Clarity,
 * skipped), with its settings, a picture of the image after it (click to see it larger) and its
 * sliders. Changing a slider offers to run again from that step; the values are kept as the
 * defaults for that kind of object (or for this object only).
 */
@Composable
fun StepsStrip(state: AppState, f: File, steps: List<SasProWorkflows.Shot>, onSaved: (File) -> Unit = {}) {
    val meta = remember(f.path, steps) { state.finalFits(f)?.let { SasProWorkflows.readMeta(it) } }
    var status by remember(f.path) { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    if (meta?.profile != null) Text("Settings for: ${SasProWorkflows.profileLabels[meta.profile] ?: meta.profile}" + (meta.profileWhy?.let { " ($it)" } ?: "") +
        ". Slider changes become the defaults for every ${(SasProWorkflows.profileLabels[meta.profile] ?: meta.profile).lowercase()} picture, unless you tick \"only ${meta.objectName ?: "this object"}\".",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (meta != null && meta.workflowId.startsWith("pipe-"))
        Text("Made by your workflow ${meta.workflowName}. A slider changed here is saved in the workflow too (see the Workflows page).",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    else if (meta == null || steps.none { it.sliders.isNotEmpty() })
        Text("This picture was made before FitsMate had sliders (Build 219), so it has none. Run Finish in SASpro on the object again: the new picture's steps get sliders and ▶ Re-run from here.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
    // Kept when a re-run swaps in the new picture, so the card stays on the step being tuned.
    var open by remember { mutableStateOf<Int?>(null) }
    val card = open?.takeIf { it in steps.indices }
    if (card != null) { StepCard(state, f, steps, card, meta, scope, { status = it }, onSaved, { open = it }); return }
    // All the steps as boxes, in rows the mouse wheel scrolls; click one to work on it step by step.
    Text("Click a step to open it large, with its sliders. ◀ Previous and Next ▶ walk through the steps one by one.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(240.dp), Modifier.weight(1f).fillMaxHeight(), state = gridState,
            verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(steps.size) { i ->
                val st = steps[i]
                val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, st.picture?.path, st.picture?.lastModified()) { value = st.picture?.let { state.fileThumbnail(it) } }
                Column(Modifier.fillMaxWidth().background(stepColour(st.kind), MaterialTheme.shapes.small).clickable { open = i }.padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("${i}. ${st.label}", color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                    Text(stepWho(st.kind) + (st.note?.let { " · $it" } ?: ""), color = Color(0xFFCCD3DD), style = MaterialTheme.typography.labelSmall, maxLines = 2)
                    Box(Modifier.fillMaxWidth().height(150.dp).background(Color.Black), contentAlignment = Alignment.Center) {
                        img?.let { Image(it, st.label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                            ?: Text(if (st.picture == null) "—" else "…", color = Color.Gray)
                    }
                    if (st.sliders.isNotEmpty()) Text(st.sliders.filter { !it.advanced }.joinToString(" · ") { "${it.label.substringBefore(" (")} ${fmtSlider(it, it.value)}" },
                        color = Color(0xFFFFD54F), style = MaterialTheme.typography.labelSmall, maxLines = 3)
                    Button(onClick = { open = i }, modifier = Modifier.fillMaxWidth()) { Text(if (st.sliders.isNotEmpty()) "🔍 Open large and adjust" else "🔍 Open large") }
                }
            }
        }
        androidx.compose.foundation.VerticalScrollbar(androidx.compose.foundation.rememberScrollbarAdapter(gridState), Modifier.fillMaxHeight())
    }
}

private fun stepColour(kind: String) = when (kind) {
    "rc" -> Color(0xFF3B2A5C); "ai" -> Color(0xFF1F4A3A); "sas" -> Color(0xFF1E3A5F); "split" -> Color(0xFF5A4A1E)
    "siril" -> Color(0xFF1E4A33); "graxpert" -> Color(0xFF5A3420); "starnet" -> Color(0xFF574614)
    "skipped" -> Color(0xFF5C2626); else -> Color(0xFF333A44)
}
private fun stepWho(kind: String) = when (kind) {
    "rc" -> "RC Astro"; "ai" -> "Cosmic Clarity"; "sas" -> "SASpro"; "split" -> "FitsMate"; "siril" -> "Siril"; "graxpert" -> "GraXpert"; "starnet" -> "StarNet"
    "skipped" -> "Skipped"; else -> "Start"
}

/** A workflow you built, in a few words: its boxes in order. */
fun pipeSummary(p: Pipe): String = (Pipes.order(p) ?: p.nodes).filter { it.tool != Pipes.STACK && it.tool != Pipes.FINAL }
    .joinToString(" → ") { Pipes.tool(it.tool)?.label ?: it.tool }.ifEmpty { "No boxes yet" }
private fun fmtSlider(sl: SasProWorkflows.Slider, v: Double) = if (sl.whole) Math.round(v).toString() else "%.3f".format(v).trimEnd('0').trimEnd('.')

/**
 * One step, large, AstroWizard style: its picture fills the space (or side by side with the step
 * before it), its sliders underneath, ◀ Previous / Next ▶ to walk the steps, and Re-run from here.
 */
@Composable
private fun StepCard(state: AppState, f: File, steps: List<SasProWorkflows.Shot>, i: Int, meta: SasProWorkflows.StepsMeta?, scope: kotlinx.coroutines.CoroutineScope,
                     setStatus: (String) -> Unit, onSaved: (File) -> Unit, go: (Int?) -> Unit) {
    val st = steps[i]
    val before = steps.take(i).lastOrNull { it.picture != null }
    var showBefore by remember(st) { mutableStateOf(false) }
    var more by remember(st) { mutableStateOf(false) }
    val sliders = st.sliders
    val values = remember(st) { androidx.compose.runtime.mutableStateMapOf<String, Double>().apply { sliders.forEach { put(it.key, it.value) } } }
    var onlyThis by remember(st) { mutableStateOf(false) }
    val changed = sliders.any { kotlin.math.abs((values[it.key] ?: it.value) - it.value) > 1e-9 }
    Column(Modifier.fillMaxSize().background(stepColour(st.kind), MaterialTheme.shapes.small).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { go(null) }) { Text("▦ All steps", color = Color.White) }
            Button(onClick = { go(i - 1) }, enabled = i > 0) { Text("◀ Previous") }
            Column(Modifier.weight(1f)) {
                Text("Step $i of ${steps.size - 1}: ${st.label}", color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(stepWho(st.kind) + (st.note?.let { " · $it" } ?: ""), color = Color(0xFFCCD3DD), style = MaterialTheme.typography.bodySmall)
            }
            // One picture, the result; Before flips to the step before so the two can be compared in place.
            if (before != null && st.picture != null) androidx.compose.material3.FilledTonalButton(onClick = { showBefore = !showBefore }) {
                Text(if (showBefore) "◉ Before: showing ${before.label}" else "◎ Before")
            }
            Button(onClick = { go(i + 1) }, enabled = i < steps.size - 1) { Text("Next ▶") }
        }
        // The picture: as big as the window allows.
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((shot, caption) in listOf((if (showBefore && before != null) before to "Before (${before.label})" else st to "After")) ) {
                val p = shot.picture
                val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, p?.path, p?.lastModified()) { value = p?.let { state.fileImage(it, 2000) } }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    caption?.let { Text(it, color = Color.White, style = MaterialTheme.typography.labelMedium) }
                    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                        img?.let { Image(it, shot.label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                            ?: Text(if (p == null) "No picture for this step" else "Loading…", color = Color.Gray)
                    }
                }
            }
        }
        // The sliders underneath, full width.
        if (st.kind == "rc" && sliders.isNotEmpty() && meta != null) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((name, factor) in SasProWorkflows.LEVELS) androidx.compose.material3.FilledTonalButton(onClick = { sliders.forEach { values[it.key] = if (it.advanced) it.default else it.level(factor) } }) { Text(name) }
        }
        val main = sliders.filter { !it.advanced }; val extra = sliders.filter { it.advanced }
        val shown = main + (if (more) extra else emptyList())
        val cols = if (shown.size > 2) 2 else 1
        for (row in shown.chunked(cols)) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (sl in row) Column(Modifier.weight(1f)) {
                val v = values[sl.key] ?: sl.value
                Text("${sl.label}: ${fmtSlider(sl, v)}" + (if (kotlin.math.abs(v - sl.default) > 1e-9) "   (default ${fmtSlider(sl, sl.default)})" else ""),
                    color = Color.White, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                sl.help?.let { Text(it, color = Color(0xFFCCD3DD), style = MaterialTheme.typography.bodySmall) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(fmtSlider(sl, sl.min), color = Color(0xFF9AA3AF), style = MaterialTheme.typography.labelSmall)
                    androidx.compose.material3.Slider(value = v.toFloat(), onValueChange = { values[sl.key] = it.toDouble() },
                        valueRange = sl.min.toFloat()..sl.max.toFloat(), steps = if (sl.whole) (sl.max - sl.min).toInt() - 1 else 0,
                        enabled = state.sasProWorking == null && meta != null, modifier = Modifier.weight(1f).height(28.dp))
                    Text(fmtSlider(sl, sl.max), color = Color(0xFF9AA3AF), style = MaterialTheme.typography.labelSmall)
                }
            }
            if (row.size < cols) Spacer(Modifier.weight(1f))
        }
        if (extra.isNotEmpty()) TextButton(onClick = { more = !more }) {
            Text(if (more) "Hide the fine-tuning settings" else "More settings (${extra.size} fine-tuning ones, usually left alone)", color = Color(0xFFFFD54F))
        }
        if (sliders.isNotEmpty() && meta != null) Text("Move a slider, then press ▶ Re-run from here: FitsMate redoes this step and the ones after it, and the new result shows here. Press Before to flip to the step before and compare.",
            color = Color(0xFFCCD3DD), style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.foundation.text.selection.SelectionContainer(Modifier.weight(1f)) {
                Text(st.how, color = Color(0xFFE6E8EE), style = MaterialTheme.typography.labelSmall, maxLines = 3)
            }
            if (sliders.isEmpty()) Text("This step has no settings to change.", color = Color(0xFFCCD3DD), style = MaterialTheme.typography.bodySmall)
            else if (meta == null) Text("Made before sliders: run Finish in SASpro again.", color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall)
            else {
                Checkbox(onlyThis, { onlyThis = it }); Text("only ${meta.objectName ?: "this object"}", color = Color.White, style = MaterialTheme.typography.bodySmall)
                Button(onClick = {
                    val step = st.step ?: return@Button; val v = values.toMap()
                    setStatus("Running again from step $i (${st.label})… earlier steps are reused.")
                    scope.launch {
                        runCatching { state.rerunFinal(f, step, v, onlyThis) }
                            .onSuccess { jpg -> setStatus("Done: ${jpg.name} updated. These values are now the defaults" +
                                (if (onlyThis) " for ${meta.objectName}." else " for ${(SasProWorkflows.profileLabels[meta.profile ?: "other"] ?: "these").lowercase()} pictures.")); onSaved(jpg) }
                            .onFailure { setStatus("Couldn't run again: ${it.message ?: it}") }
                    }
                }, enabled = changed && state.sasProWorking == null, colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color(0xFFFFB300), contentColor = Color.Black)) {
                    Text(if (state.sasProWorking != null) "Working…" else "▶ Re-run from here", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}


/** While SASpro works: what it is doing, a bar of the steps done, and a running clock. Nothing when idle. */
@Composable
fun SasProProgress(state: AppState, modifier: Modifier = Modifier) {
    val what = state.sasProWorking ?: return
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    val secs = ((now - state.sasProSince) / 1000).coerceAtLeast(0)
    val clock = "%d:%02d".format(secs / 60, secs % 60)
    val total = state.sasProTotal
    val target = if (total > 0) (state.sasProDone.toFloat() / total).coerceIn(0f, 1f) else 0f
    val fill by androidx.compose.animation.core.animateFloatAsState(target, androidx.compose.animation.core.tween(600), label = "sasProFill")
    val green = Color(0xFF2E9E4F)
    // A thick bar that fills green step by step, with what's running, the step and the clock written on it.
    Box(modifier.fillMaxWidth().height(30.dp).background(Color(0xFF1B2430), RoundedCornerShape(8.dp))
        .border(1.dp, green.copy(alpha = 0.7f), RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp))) {
        if (total > 0) Box(Modifier.fillMaxHeight().fillMaxWidth(fill).background(green))
        else androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxSize(), color = green.copy(alpha = 0.55f), trackColor = Color.Transparent)
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("SASpro: $what", color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (total > 0) Text("Step ${minOf(state.sasProDone + 1, total)} of $total · ${(target * 100).toInt()}%", color = Color.White,
                style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
            Text("⏱ $clock", color = Color.White, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** The crop box's eight handles (corners and the middle of each side): yellow squares with a dark rim, so they show on any picture. */
fun androidx.compose.ui.graphics.drawscope.DrawScope.cropHandles(at: List<androidx.compose.ui.geometry.Offset>, half: Float = 6f) {
    for (h in at) {
        drawRect(Color.Black.copy(alpha = 0.7f), androidx.compose.ui.geometry.Offset(h.x - half - 1.5f, h.y - half - 1.5f), androidx.compose.ui.geometry.Size(2 * half + 3, 2 * half + 3))
        drawRect(Color(0xFFFFC107), androidx.compose.ui.geometry.Offset(h.x - half, h.y - half), androidx.compose.ui.geometry.Size(2 * half, 2 * half))
    }
}
