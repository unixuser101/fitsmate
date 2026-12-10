package app.fitsmate.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** The left menu's icon for the Workflows page: a pipe with an elbow and flanged joints. */
val PipeworkIcon: ImageVector by lazy {
    ImageVector.Builder("Pipework", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black), pathFillType = PathFillType.NonZero) {
            // The pipe: in from the left, round an elbow, down to the bottom.
            moveTo(2f, 5f); lineTo(13f, 5f)
            arcTo(7f, 7f, 0f, false, true, 20f, 12f)
            lineTo(20f, 22f); lineTo(15f, 22f); lineTo(15f, 12f)
            arcTo(2f, 2f, 0f, false, false, 13f, 10f)
            lineTo(2f, 10f); close()
            // Flanges at the joints.
            moveTo(1f, 3.5f); lineTo(3.5f, 3.5f); lineTo(3.5f, 11.5f); lineTo(1f, 11.5f); close()
            moveTo(7.5f, 3.5f); lineTo(10f, 3.5f); lineTo(10f, 11.5f); lineTo(7.5f, 11.5f); close()
            moveTo(13.5f, 14.5f); lineTo(21.5f, 14.5f); lineTo(21.5f, 17f); lineTo(13.5f, 17f); close()
            moveTo(13.5f, 20.5f); lineTo(21.5f, 20.5f); lineTo(21.5f, 23f); lineTo(13.5f, 23f); close()
        }
    }.build()
}

// Box geometry on the page, in dp: every box is the same width; its height follows its ports.
private const val NODE_W = 210f
private const val HEAD_H = 30f
private const val ROW_H = 24f
private const val FOOT_H = 42f

private fun rows(t: PipeTool) = max(1, max(t.inputs.size, t.outputs.size))
private fun nodeH(t: PipeTool) = HEAD_H + rows(t) * ROW_H + FOOT_H
private fun inPort(n: PipeNode, i: Int) = Offset(n.x, n.y + HEAD_H + i * ROW_H + ROW_H / 2)
private fun outPort(n: PipeNode, j: Int) = Offset(n.x + NODE_W, n.y + HEAD_H + j * ROW_H + ROW_H / 2)

/** The curve of a pipe from an output at [a] to an input at [b] (dp), as four points of a cubic. */
private fun curve(a: Offset, b: Offset): List<Offset> {
    val dx = max(60f, abs(b.x - a.x) / 2)
    return listOf(a, Offset(a.x + dx, a.y), Offset(b.x - dx, b.y), b)
}
private fun bezier(c: List<Offset>, t: Float): Offset {
    val u = 1 - t
    return c[0] * (u * u * u) + c[1] * (3 * u * u * t) + c[2] * (3 * u * t * t) + c[3] * (t * t * t)
}

/** A pipe being drawn: from output [port] of box [from], its loose end at [end] (dp). */
private data class Drawing(val from: String, val port: String, val start: Offset, val end: Offset)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun WorkflowsScreen(state: AppState) {
    LaunchedEffect(Unit) { if (state.pipeDraft == null) state.pipeDraft = state.pipes.firstOrNull() ?: Pipes.blank() }
    val draft = state.pipeDraft ?: return
    fun edit(f: (Pipe) -> Pipe) { state.pipeDraft = f(state.pipeDraft ?: return) }
    val density = LocalDensity.current.density
    val progs = state.pipePrograms

    var selectedLink by remember { mutableStateOf<PipeLink?>(null) }
    var drawing by remember { mutableStateOf<Drawing?>(null) }
    var pan by remember { mutableStateOf(Offset(40f, 40f)) }
    var zoom by remember { mutableStateOf(1f) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var canvasRoot by remember { mutableStateOf(Rect.Zero) }
    var pageRoot by remember { mutableStateOf(Rect.Zero) }
    var dragTool by remember { mutableStateOf<PipeTool?>(null) }
    var dragAt by remember { mutableStateOf(Offset.Zero) }
    var confirmDelete by remember { mutableStateOf(false) }
    var leaveTo by remember { mutableStateOf<Pipe?>(null) }
    val focus = remember { FocusRequester() }

    /** Screen pixels in the canvas to page dp. */
    fun toPage(p: Offset) = (p - pan) / zoom / density
    fun fit() {
        if (canvasSize.width == 0 || draft.nodes.isEmpty()) return
        val minX = draft.nodes.minOf { it.x }; val minY = draft.nodes.minOf { it.y }
        val maxX = draft.nodes.maxOf { it.x + NODE_W }; val maxY = draft.nodes.maxOf { n -> n.y + (Pipes.tool(n.tool)?.let(::nodeH) ?: 100f) }
        val z = minOf(1.2f, (canvasSize.width - 60f) / ((maxX - minX) * density), (canvasSize.height - 60f) / ((maxY - minY) * density)).coerceAtLeast(0.3f)
        zoom = z
        pan = Offset((canvasSize.width - (maxX - minX) * density * z) / 2 - minX * density * z, (canvasSize.height - (maxY - minY) * density * z) / 2 - minY * density * z)
    }
    LaunchedEffect(draft.id, canvasSize) { fit() }

    fun addNode(t: PipeTool, at: Offset) {
        val n = PipeNode(Pipes.newId(), t.id, at.x - NODE_W / 2, at.y - HEAD_H / 2)
        edit { it.copy(nodes = it.nodes + n) }
        state.pipeSelected = n.id; selectedLink = null
    }
    fun removeNode(id: String) {
        edit { p -> p.copy(nodes = p.nodes.filter { it.id != id }, links = p.links.filter { it.from != id && it.to != id }) }
        if (state.pipeSelected == id) state.pipeSelected = null
    }
    fun open(p: Pipe) { state.pipeDraft = p; state.pipeSelected = null; selectedLink = null }
    /** Opens [p], first asking when the workflow open now has unsaved changes. */
    fun switchTo(p: Pipe) { if (state.pipeDirty) leaveTo = p else open(p) }

    Page("Workflows", state, back = false) { mod ->
        Box(mod.fillMaxSize().onGloballyPositioned { pageRoot = it.boundsInRoot() }) {
            Column(Modifier.fillMaxSize()) {
                // ---- The bar: which workflow, new, save, run ----
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    var openMenu by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { openMenu = true }) { Text((draft.name.ifBlank { "Untitled" }) + (if (state.pipeDirty) " •" else "") + "  ▾", maxLines = 1) }
                        DropdownMenu(openMenu, { openMenu = false }) {
                            if (state.pipes.isEmpty()) DropdownMenuItem(text = { Text("No saved workflows yet", color = MaterialTheme.colorScheme.onSurfaceVariant) }, onClick = {}, enabled = false)
                            for (p in state.pipes) DropdownMenuItem(text = { Column { Text(p.name, fontWeight = FontWeight.Medium); Text(pipeSummary(p), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 380.dp)) } },
                                onClick = { openMenu = false; switchTo(p) })
                        }
                    }
                    var newMenu by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { newMenu = true }) { Text("New ▾") }
                        DropdownMenu(newMenu, { newMenu = false }) {
                            DropdownMenuItem(text = { Column { Text("Blank", fontWeight = FontWeight.Medium); Text("Just the stack and the Final picture, to build from.", style = MaterialTheme.typography.bodySmall) } },
                                onClick = { newMenu = false; switchTo(Pipes.blank()) })
                            HorizontalDivider()
                            Text("Start from one of FitsMate's SASpro workflows", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                            for (wf in SasProWorkflows.all) DropdownMenuItem(text = { Column { Text(wf.name, fontWeight = FontWeight.Medium); Text(wf.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, modifier = Modifier.widthIn(max = 420.dp)) } },
                                onClick = { newMenu = false; switchTo(Pipes.fromWorkflow(wf)) })
                        }
                    }
                    Button(onClick = { state.savePipe(draft) }, enabled = state.pipeDirty || state.pipeById(draft.id) == null) { Text("Save") }
                    OutlinedButton(onClick = { open(draft.copy(id = Pipes.newId("pipe"), name = draft.name + " (copy)")) }) { Text("Duplicate") }
                    TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
                    OutlinedButton(onClick = { fit() }) { Text("Fit to window") }
                    Spacer(Modifier.weight(1f))
                    state.sasProWorking?.let { w ->
                        Column(Modifier.widthIn(max = 320.dp)) {
                            Text(w, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            LinearProgressIndicator(progress = { if (state.sasProTotal == 0) 0f else state.sasProDone.toFloat() / state.sasProTotal }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    Button(onClick = {
                        val f = pickFitsFiles(state.libraryRoot).firstOrNull() ?: return@Button
                        if (state.pipeDirty || state.pipeById(draft.id) == null) state.savePipe(draft)
                        state.runPipeNow(f, state.pipeById(draft.id) ?: draft)
                    }, enabled = draft.problems().isEmpty() && state.sasProWorking == null) { Text("▶ Run on a stack…") }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxSize()) {
                    // ---- The tools, by program ----
                    Palette(state, progs, Modifier.width(236.dp).fillMaxHeight(),
                        onAdd = { t -> addNode(t, toPage(Offset(canvasSize.width / 2f, canvasSize.height / 2f))) },
                        onDragStart = { t, at -> dragTool = t; dragAt = at },
                        onDrag = { d -> dragAt += d },
                        onDragEnd = {
                            val t = dragTool
                            if (t != null && canvasRoot.contains(dragAt)) addNode(t, toPage(dragAt - canvasRoot.topLeft))
                            dragTool = null
                        })
                    // ---- The page with the boxes and pipes ----
                    Box(Modifier.weight(1f).fillMaxHeight().clipToBounds().background(Color(0xFF14171C))
                        .onSizeChanged { canvasSize = it }
                        .onGloballyPositioned { canvasRoot = it.boundsInRoot() }
                        .focusRequester(focus).focusable()
                        .onKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && (e.key == Key.Delete || e.key == Key.Backspace)) {
                                selectedLink?.let { l -> edit { p -> p.copy(links = p.links - l) }; selectedLink = null; return@onKeyEvent true }
                                state.pipeSelected?.let { id -> if (draft.node(id)?.tool !in setOf(Pipes.STACK, Pipes.FINAL)) { removeNode(id); return@onKeyEvent true } }
                            }
                            false
                        }
                        .pointerInput(Unit) { detectDragGestures { ch, d -> ch.consume(); pan += d } }
                        .pointerInput(draft) {
                            detectTapGestures { p ->
                                focus.requestFocus()
                                val at = toPage(p)
                                // A click near a pipe picks it; anywhere else clears the choice.
                                val hit = draft.links.minByOrNull { l -> pipeDistance(draft, l, at) }?.takeIf { pipeDistance(draft, it, at) < 8f / zoom }
                                selectedLink = hit; state.pipeSelected = null
                            }
                        }
                        .onPointerEvent(PointerEventType.Scroll) { e ->
                            val c = e.changes.first()
                            val f = if (c.scrollDelta.y > 0) 0.9f else 1.1f
                            val z = (zoom * f).coerceIn(0.25f, 2.5f)
                            // Zoom about the mouse: the point under it stays put.
                            pan = c.position - (c.position - pan) * (z / zoom)
                            zoom = z
                        }
                    ) {
                        // Dots every 20 dp, moving with the page.
                        Spacer(Modifier.fillMaxSize().drawBehind {
                            val step = 20f * density * zoom
                            if (step >= 6f) {
                                var x = pan.x % step; while (x < size.width) { var y = pan.y % step; while (y < size.height) { drawCircle(Color(0xFF2A2F38), 1.2f, Offset(x, y)); y += step }; x += step }
                            }
                        })
                        Box(Modifier.graphicsLayer { translationX = pan.x; translationY = pan.y; scaleX = zoom; scaleY = zoom; transformOrigin = TransformOrigin(0f, 0f) }) {
                            // The pipes, under the boxes.
                            Spacer(Modifier.size(1.dp).drawBehind {
                                for (l in draft.links) {
                                    val a = draft.node(l.from) ?: continue; val b = draft.node(l.to) ?: continue
                                    val ta = Pipes.tool(a.tool) ?: continue; val tb = Pipes.tool(b.tool) ?: continue
                                    val p0 = outPort(a, ta.outputs.indexOf(l.out).coerceAtLeast(0)); val p1 = inPort(b, tb.inputs.indexOf(l.inp).coerceAtLeast(0))
                                    val on = l == selectedLink
                                    drawPipe(curve(p0, p1), density, if (on) Color(0xFFFFD54F) else Color(ta.program.colour).copy(alpha = 0.95f), if (on) 6f else 4f)
                                }
                                drawing?.let { d -> drawPipe(curve(d.start, d.end), density, Color(0xFFFFFFFF), 3f) }
                            })
                            for (n in draft.nodes) {
                                val t = Pipes.tool(n.tool) ?: continue
                                NodeBox(n, t, progs.has(t.program), state.pipeSelected == n.id, draft, progs,
                                    onSelect = { state.pipeSelected = n.id; selectedLink = null; focus.requestFocus() },
                                    onMove = { d -> edit { p -> p.copy(nodes = p.nodes.map { if (it.id == n.id) it.copy(x = it.x + d.x / density, y = it.y + d.y / density) else it }) } },
                                    onToggle = { on -> edit { p -> p.copy(nodes = p.nodes.map { if (it.id == n.id) it.copy(enabled = on) else it }) } },
                                    onPipeStart = { port -> val s = outPort(n, t.outputs.indexOf(port)); drawing = Drawing(n.id, port, s, s) },
                                    onPipeFromInput = { port ->
                                        // Picking up the end of a pipe already in this input, to move it elsewhere.
                                        val l = draft.links.firstOrNull { it.to == n.id && it.inp == port }
                                        val src = l?.let { draft.node(it.from) }; val st = src?.let { Pipes.tool(it.tool) }
                                        if (l != null && src != null && st != null) {
                                            edit { p -> p.copy(links = p.links - l) }
                                            drawing = Drawing(src.id, l.out, outPort(src, st.outputs.indexOf(l.out)), inPort(n, t.inputs.indexOf(port)))
                                        }
                                    },
                                    onPipeDrag = { d -> drawing = drawing?.let { it.copy(end = it.end + d / density) } },
                                    onPipeEnd = {
                                        val d = drawing
                                        drawing = null
                                        if (d != null) {
                                            // Joined to the input nearest the loose end, if one is close.
                                            val target = draft.nodes.filter { it.id != d.from }.flatMap { m -> Pipes.tool(m.tool)?.inputs.orEmpty().mapIndexed { i, port -> Triple(m, port, inPort(m, i)) } }
                                                .minByOrNull { (it.third - d.end).getDistance() }?.takeIf { (it.third - d.end).getDistance() < 22f }
                                            if (target != null) {
                                                val link = PipeLink(d.from, d.port, target.first.id, target.second)
                                                edit { p -> p.copy(links = p.links.filter { !(it.to == link.to && it.inp == link.inp) } + link) }
                                            }
                                        }
                                    })
                            }
                        }
                        if (draft.nodes.size <= 2) Text("Drag tools from the left onto the page, then drag from a box's right-hand dot to the next box's left-hand dot to join them with a pipe.",
                            style = MaterialTheme.typography.bodyMedium, color = Color(0xFF9AA4B2), modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp))
                        Text("Wheel: zoom · drag the background: move · Delete: remove the chosen box or pipe", style = MaterialTheme.typography.labelSmall, color = Color(0xFF6B7380),
                            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp))
                    }
                    // ---- The chosen box's settings, or the workflow's ----
                    Column(Modifier.width(320.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val n = state.pipeSelected?.let { draft.node(it) }
                        val l = selectedLink
                        when {
                            n != null -> NodeSettings(state, n, progs, onChange = { v -> edit { p -> p.copy(nodes = p.nodes.map { if (it.id == n.id) v else it }) } },
                                onRemove = { removeNode(n.id) })
                            l != null -> {
                                val a = draft.node(l.from)?.let { Pipes.tool(it.tool) }; val b = draft.node(l.to)?.let { Pipes.tool(it.tool) }
                                Text("Pipe", style = MaterialTheme.typography.titleMedium)
                                Text("From ${a?.label} (${l.out}) into ${b?.label} (${l.inp}).", style = MaterialTheme.typography.bodyMedium)
                                OutlinedButton(onClick = { edit { p -> p.copy(links = p.links - l) }; selectedLink = null }) { Text("Remove this pipe") }
                            }
                            else -> WorkflowSettings(state, draft) { v -> state.pipeDraft = v }
                        }
                    }
                }
            }
            // The tool being dragged from the list, under the mouse.
            dragTool?.let { t ->
                val at = (dragAt - pageRoot.topLeft) / density
                Surface(color = Color(t.program.colour), shape = RoundedCornerShape(6.dp), shadowElevation = 6.dp,
                    modifier = Modifier.offset(at.x.dp - 80.dp, at.y.dp - 14.dp).width(160.dp).alpha(0.9f)) {
                    Text(t.label, color = Color.White, modifier = Modifier.padding(6.dp), maxLines = 1)
                }
            }
        }
    }

    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${draft.name}?") },
        text = { Text("The workflow goes from the menus. Pictures it already made stay in their Final folders.") },
        confirmButton = { Button(onClick = { confirmDelete = false; state.deletePipe(draft.id); state.pipeDraft = state.pipes.firstOrNull() ?: Pipes.blank() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep it") } })
    leaveTo?.let { to ->
        AlertDialog(onDismissRequest = { leaveTo = null },
            title = { Text("Save ${draft.name} first?") },
            text = { Text("It has changes that aren't saved.") },
            confirmButton = { Button(onClick = { state.savePipe(draft); leaveTo = null; open(to) }) { Text("Save") } },
            dismissButton = { Row { TextButton(onClick = { leaveTo = null; open(to) }) { Text("Don't save") }; TextButton(onClick = { leaveTo = null }) { Text("Cancel") } } })
    }
}

private fun DrawScope.drawPipe(c: List<Offset>, density: Float, colour: Color, width: Float) {
    val p = Path().apply {
        moveTo(c[0].x * density, c[0].y * density)
        cubicTo(c[1].x * density, c[1].y * density, c[2].x * density, c[2].y * density, c[3].x * density, c[3].y * density)
    }
    drawPath(p, Color.Black.copy(alpha = 0.5f), style = Stroke(width * density + 3f))
    drawPath(p, colour, style = Stroke(width * density))
    // An arrow head halfway, showing which way the image flows.
    val m = bezier(c, 0.5f) * density; val m2 = bezier(c, 0.53f) * density
    val dir = (m2 - m).let { it / max(1e-3f, it.getDistance()) }; val side = Offset(-dir.y, dir.x)
    val tip = m + dir * (6f * density)
    drawPath(Path().apply { moveTo(tip.x, tip.y); (m - dir * (4f * density) + side * (5f * density)).let { lineTo(it.x, it.y) }; (m - dir * (4f * density) - side * (5f * density)).let { lineTo(it.x, it.y) }; close() }, colour)
}

/** How far [at] (dp) is from pipe [l], in dp. */
private fun pipeDistance(p: Pipe, l: PipeLink, at: Offset): Float {
    val a = p.node(l.from) ?: return Float.MAX_VALUE; val b = p.node(l.to) ?: return Float.MAX_VALUE
    val ta = Pipes.tool(a.tool) ?: return Float.MAX_VALUE; val tb = Pipes.tool(b.tool) ?: return Float.MAX_VALUE
    val c = curve(outPort(a, ta.outputs.indexOf(l.out).coerceAtLeast(0)), inPort(b, tb.inputs.indexOf(l.inp).coerceAtLeast(0)))
    return (0..40).minOf { i -> (bezier(c, i / 40f) - at).getDistance() }
}

/** One box: its title bar (drag it to move), its inputs on the left and outputs on the right, and its settings in short. */
@Composable
private fun NodeBox(n: PipeNode, t: PipeTool, found: Boolean, chosen: Boolean, pipe: Pipe, progs: PipePrograms,
                    onSelect: () -> Unit, onMove: (Offset) -> Unit, onToggle: (Boolean) -> Unit,
                    onPipeStart: (String) -> Unit, onPipeFromInput: (String) -> Unit, onPipeDrag: (Offset) -> Unit, onPipeEnd: () -> Unit) {
    val colour = Color(t.program.colour)
    val h = nodeH(t)
    // The gestures below outlive this composition: they call the newest callbacks, which see the newest workflow.
    val select by rememberUpdatedState(onSelect); val move by rememberUpdatedState(onMove)
    val pipeStart by rememberUpdatedState(onPipeStart); val pipeFromInput by rememberUpdatedState(onPipeFromInput)
    val pipeDrag by rememberUpdatedState(onPipeDrag); val pipeEnd by rememberUpdatedState(onPipeEnd)
    Box(Modifier.offset(n.x.dp, n.y.dp).size(NODE_W.dp, h.dp)) {
        Column(Modifier.fillMaxSize().alpha(if (n.enabled) 1f else 0.5f).background(Color(0xFF232830), RoundedCornerShape(8.dp))
            .border(if (chosen) 2.dp else 1.dp, if (chosen) Color(0xFFFFD54F) else Color(0xFF3A414C), RoundedCornerShape(8.dp))
            .pointerInput(n.id) { detectTapGestures { select() } }
            .pointerInput(n.id) { detectDragGestures(onDragStart = { select() }) { ch, d -> ch.consume(); move(d) } }) {
            Row(Modifier.fillMaxWidth().height(HEAD_H.dp).background(colour, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t.label, color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (t.id != Pipes.STACK && t.id != Pipes.FINAL)
                    Text(if (n.enabled) "ON" else "OFF", color = Color.White, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.background(Color.Black.copy(alpha = 0.25f), RoundedCornerShape(4.dp)).clickable { onToggle(!n.enabled) }.padding(horizontal = 5.dp, vertical = 1.dp))
            }
            for (r in 0 until rows(t)) Row(Modifier.fillMaxWidth().height(ROW_H.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t.inputs.getOrNull(r) ?: "", style = MaterialTheme.typography.labelSmall, color = Color(0xFFB8C0CC), modifier = Modifier.weight(1f))
                Text(t.outputs.getOrNull(r) ?: "", style = MaterialTheme.typography.labelSmall, color = Color(0xFFB8C0CC))
            }
            val params = Pipes.params(t, progs.rc)
            val summary = when {
                !found -> "⚠ ${t.program.label} isn't found on this PC: skipped when it runs"
                !n.enabled -> "Turned off: the image passes straight through"
                params.isEmpty() -> t.program.label + if (t.id == Pipes.STACK || t.id == Pipes.FINAL) "" else ", its own settings"
                else -> params.filter { !it.advanced }.joinToString(" · ") { p -> "${p.label.substringBefore(" (")} ${p.format(n.values[p.key] ?: p.default)}" }
            }
            Text(summary, style = MaterialTheme.typography.labelSmall, color = if (!found) Color(0xFFFF8A80) else Color(0xFFFFD54F), maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().height(FOOT_H.dp).padding(horizontal = 8.dp, vertical = 4.dp))
        }
        // The ports: dots on the edges. Drag from an output to an input to lay a pipe.
        for ((i, port) in t.inputs.withIndex()) {
            val joined = pipe.links.any { it.to == n.id && it.inp == port }
            Box(Modifier.offset((-7).dp, (HEAD_H + i * ROW_H + ROW_H / 2 - 7).dp).size(14.dp).background(if (joined) colour else Color(0xFF14171C), CircleShape)
                .border(2.dp, colour, CircleShape)
                .pointerInput(n.id, port) { detectDragGestures(onDragStart = { pipeFromInput(port) }, onDragEnd = { pipeEnd() }, onDragCancel = { pipeEnd() }) { ch, d -> ch.consume(); pipeDrag(d) } })
        }
        for ((j, port) in t.outputs.withIndex()) {
            Box(Modifier.offset((NODE_W - 7).dp, (HEAD_H + j * ROW_H + ROW_H / 2 - 7).dp).size(14.dp).background(colour, CircleShape).border(2.dp, Color.White, CircleShape)
                .pointerInput(n.id, port) { detectDragGestures(onDragStart = { pipeStart(port) }, onDragEnd = { pipeEnd() }, onDragCancel = { pipeEnd() }) { ch, d -> ch.consume(); pipeDrag(d) } })
        }
    }
}

/** The tools to drag onto the page, by program, each program with where it was found (or Locate…). */
@Composable
private fun Palette(state: AppState, progs: PipePrograms, modifier: Modifier, onAdd: (PipeTool) -> Unit,
                    onDragStart: (PipeTool, Offset) -> Unit, onDrag: (Offset) -> Unit, onDragEnd: () -> Unit) {
    Column(modifier.background(Color(0xFF1A1E24)).verticalScroll(rememberScrollState()).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Tools", style = MaterialTheme.typography.titleSmall)
        Text("Drag one onto the page, or click it to add it in the middle.", style = MaterialTheme.typography.labelSmall, color = Color(0xFF9AA4B2))
        for ((prog, tools) in Pipes.byProgram()) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(10.dp).background(Color(prog.colour), CircleShape))
                Text(prog.label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                if (prog != PipeProgram.FITSMATE) {
                    val found = state.programFound(prog)
                    Text(if (found != null) "✓" else "not found", style = MaterialTheme.typography.labelSmall, color = if (found != null) Color(0xFF81C784) else Color(0xFFFF8A80))
                    Text("Locate…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable {
                        val start = found?.let { if (it.isDirectory) it else it.parentFile }
                        val pick = if (prog == PipeProgram.SASPRO) pickFolder("The Seti Astro Suite Pro folder", start) else pickProgram("Choose ${prog.label}'s program" + when (prog) {
                            PipeProgram.SIRIL -> " (siril-cli.exe, in Siril's bin folder)"; PipeProgram.STARNET -> " (starnet2.exe)"; PipeProgram.RCASTRO -> " (rc-astro.exe)"; else -> "" }, start)
                        pick?.let { state.chooseProgramPath(prog, it.path) }
                    })
                }
            }
            state.programFound(prog)?.let { Text(it.path, style = MaterialTheme.typography.labelSmall, color = Color(0xFF6B7380), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            for (t in tools) {
                var at by remember { mutableStateOf(Offset.Zero) }
                val start by rememberUpdatedState(onDragStart); val drag by rememberUpdatedState(onDrag); val end by rememberUpdatedState(onDragEnd)
                Surface(color = Color(0xFF242A32), shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()
                    .onGloballyPositioned { at = it.boundsInRoot().topLeft }
                    .pointerInput(t.id) { detectDragGestures(onDragStart = { o -> start(t, at + o) }, onDragEnd = { end() }, onDragCancel = { end() }) { ch, d -> ch.consume(); drag(d) } }
                    .clickable { onAdd(t) }) {
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(3.dp).height(16.dp).background(Color(prog.colour)))
                        Spacer(Modifier.width(6.dp))
                        Text(t.label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (progs.has(prog)) Color.Unspecified else Color(0xFF8A929E))
                    }
                }
            }
        }
    }
}

/** The chosen box's settings: sliders (and choices), on or off, and remove. */
@Composable
private fun NodeSettings(state: AppState, n: PipeNode, progs: PipePrograms, onChange: (PipeNode) -> Unit, onRemove: () -> Unit) {
    val t = Pipes.tool(n.tool) ?: return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(12.dp).background(Color(t.program.colour), CircleShape))
        Text(t.program.label, style = MaterialTheme.typography.labelLarge, color = Color(t.program.colour).copy(alpha = 1f))
    }
    Text(t.label, style = MaterialTheme.typography.titleMedium)
    Text(t.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!progs.has(t.program)) Text("${t.program.label} isn't found on this PC: use Locate… beside it on the left. Until then this box is skipped and the image passes through.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    if (t.id == Pipes.STACK || t.id == Pipes.FINAL) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Switch(n.enabled, { onChange(n.copy(enabled = it)) })
        Text(if (n.enabled) "On" else "Off: the image passes straight through", style = MaterialTheme.typography.bodySmall)
    }
    HorizontalDivider()
    val params = Pipes.params(t, progs.rc)
    if (params.isEmpty()) Text(if (t.rc != null && t.rc != "sxt" && progs.rc == null) "Its settings show here once RC Astro is found." else "This tool runs with its own settings.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    var more by remember(n.id) { mutableStateOf(false) }
    for (p in params.filter { !it.advanced || more }) ParamControl(p, n.values[p.key] ?: p.default) { v -> onChange(n.copy(values = n.values + (p.key to v))) }
    if (params.any { it.advanced }) TextButton(onClick = { more = !more }) { Text(if (more) "Fewer settings" else "More settings") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (params.isNotEmpty()) OutlinedButton(onClick = { onChange(n.copy(values = emptyMap())) }, enabled = n.values.isNotEmpty()) { Text("Defaults") }
        TextButton(onClick = onRemove) { Text("Remove box", color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun ParamControl(p: PipeParam, value: Double, onChange: (Double) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (p.choices == null) Text(p.format(value), style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFFD54F))
        }
        val choices = p.choices
        if (choices != null) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            choices.forEachIndexed { i, c -> FilterChip(selected = Math.round(value).toInt() == i, onClick = { onChange(i.toDouble()) }, label = { Text(c, style = MaterialTheme.typography.bodySmall) }) }
        } else Slider(value.toFloat(), { onChange(p.clamp(it.toDouble())) }, valueRange = p.min.toFloat()..p.max.toFloat(),
            steps = if (p.whole && p.max - p.min <= 40) (p.max - p.min).toInt() - 1 else 0)
        p.help?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** With no box chosen: the workflow's name and note, whether it can run, and how to build one. */
@Composable
private fun WorkflowSettings(state: AppState, p: Pipe, onChange: (Pipe) -> Unit) {
    Text("Workflow", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(p.name, { onChange(p.copy(name = it)) }, label = { Text("Name (as the menus show it)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.description, { onChange(p.copy(description = it)) }, label = { Text("What it is for (optional)") }, minLines = 2, modifier = Modifier.fillMaxWidth())
    val problems = p.problems()
    if (problems.isEmpty()) Text("Ready to run. Once saved it is in the SASpro workflow ▾ and Finish in SASpro ▾ menus under My workflows, and on the phone.",
        style = MaterialTheme.typography.bodySmall, color = Color(0xFF81C784))
    else for (pr in problems) Text("• $pr", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    val missing = p.nodes.mapNotNull { Pipes.tool(it.tool)?.program }.distinct().filter { !state.pipePrograms.has(it) }
    if (missing.isNotEmpty()) Text("Not found on this PC: ${missing.joinToString { it.label }}. Those boxes are skipped when it runs.", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error)
    HorizontalDivider()
    Text("How it works", style = MaterialTheme.typography.titleSmall)
    Text("Each box is one tool. A pipe carries the image from a box's output (right-hand dot) into the next box's input (left-hand dot). " +
        "Click a box for its settings. Tools that split the stars off (StarXTerminator, StarNet) have two outputs: work on each, then join them with Put stars back. " +
        "Gradient removal and deconvolution belong before the stretch; colour, contrast and star reduction after it.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("Each run keeps every box's result, so changing a setting and running again redoes only the boxes from that one on.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
