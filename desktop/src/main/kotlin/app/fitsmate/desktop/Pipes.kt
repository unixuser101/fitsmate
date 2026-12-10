package app.fitsmate.desktop

import app.fitsmate.core.Fits
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/*
 * Workflows you build yourself (the Workflows page): boxes for tools from SASpro, RC Astro, Siril,
 * GraXpert, StarNet and FitsMate, joined by pipes. Each box has its settings; a pipe carries the
 * image from one box's output to the next box's input. Saved workflows show up beside SASpro's in
 * the processing dropdowns, and run like them: each step's picture and sliders appear beside the
 * Final picture, and ▶ Re-run from here reuses the steps before the change.
 *
 * Every program is run as its own program on its command line, as SASpro and RC Astro already are:
 * no code from any of them is part of FitsMate.
 */

/** The programs a box can come from, with the colour of its title bar. */
enum class PipeProgram(val label: String, val colour: Long, val kind: String) {
    FITSMATE("FitsMate", 0xFF546E7A, "split"),
    SASPRO("SASpro", 0xFF2F6DB5, "sas"),
    RCASTRO("RC Astro", 0xFF7A4FB0, "rc"),
    SIRIL("Siril", 0xFF2E8B57, "siril"),
    GRAXPERT("GraXpert", 0xFFB5603A, "graxpert"),
    STARNET("StarNet", 0xFFB08A1E, "starnet"),
}

/**
 * One setting on a box. A number between [min] and [max] (whole when [whole]), or with [choices]
 * one of them, kept as its index. [help] says what it does; [advanced] ones sit under "More settings".
 */
class PipeParam(val key: String, val label: String, val min: Double, val max: Double, val default: Double, val whole: Boolean = false,
                val choices: List<String>? = null, val help: String? = null, val advanced: Boolean = false) {
    fun format(v: Double): String = choices?.getOrNull(Math.round(v).toInt()) ?: if (whole) Math.round(v).toString()
        else "%.3f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.')
    fun clamp(v: Double): Double = v.coerceIn(min, max).let { if (whole || choices != null) Math.round(it).toDouble() else it }
}

/**
 * A kind of box: a tool of one [program]. [inputs] and [outputs] name its ports (most have one
 * "image" of each). [stretches] marks a tool that turns a linear image into a stretched one.
 */
class PipeTool(
    val id: String, val program: PipeProgram, val label: String, val about: String,
    val inputs: List<String> = listOf("image"), val outputs: List<String> = listOf("image"),
    val params: List<PipeParam> = emptyList(), val stretches: Boolean = false,
    /** A SASpro tool: the workflow step it runs. */
    val sas: SasProWorkflows.Step? = null,
    /** An RC Astro tool: bxt, nxt or sxt. */
    val rc: String? = null,
)

/** One box on the page: a [tool] at ([x], [y]) (in dp) with its settings. A box turned off passes its image straight through. */
data class PipeNode(val id: String, val tool: String, val x: Float, val y: Float, val values: Map<String, Double> = emptyMap(), val enabled: Boolean = true)

/** A pipe: output [out] of box [from] into input [inp] of box [to]. */
data class PipeLink(val from: String, val out: String, val to: String, val inp: String)

/** A workflow you built. Its [id] starts with `pipe-`, so it never clashes with SASpro's own. */
data class Pipe(val id: String, val name: String, val description: String, val nodes: List<PipeNode>, val links: List<PipeLink>) {
    fun node(id: String) = nodes.firstOrNull { it.id == id }

    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("description", description).put("version", 1)
        .put("nodes", JSONArray(nodes.map { n ->
            JSONObject().put("id", n.id).put("tool", n.tool).put("x", n.x.toDouble()).put("y", n.y.toDouble()).put("enabled", n.enabled)
                .put("values", JSONObject(n.values as Map<*, *>))
        }))
        .put("links", JSONArray(links.map { JSONObject().put("from", it.from).put("out", it.out).put("to", it.to).put("in", it.inp) }))

    /** What stops it running, in words (empty when it can run). */
    fun problems(): List<String> {
        val out = ArrayList<String>()
        val starts = nodes.filter { it.tool == Pipes.STACK }; val ends = nodes.filter { it.tool == Pipes.FINAL }
        if (starts.size != 1) out += if (starts.isEmpty()) "It needs a Stack box (where the image comes in)." else "It has more than one Stack box."
        if (ends.size != 1) out += if (ends.isEmpty()) "It needs a Final picture box (where the result goes)." else "It has more than one Final picture box."
        for (n in nodes) {
            val t = Pipes.tool(n.tool) ?: run { out += "Box ${n.id} is a tool FitsMate doesn't know (${n.tool})."; null } ?: continue
            for (p in t.inputs) if (links.none { it.to == n.id && it.inp == p })
                out += "${t.label}: nothing goes into its ${p} input."
        }
        if (out.isEmpty() && Pipes.order(this) == null) out += "The pipes go round in a loop."
        return out
    }

    companion object {
        fun from(j: JSONObject): Pipe {
            val ns = j.optJSONArray("nodes") ?: JSONArray()
            val ls = j.optJSONArray("links") ?: JSONArray()
            return Pipe(j.getString("id"), j.optString("name", "My workflow"), j.optString("description"),
                (0 until ns.length()).map { ns.getJSONObject(it) }.map { o ->
                    val v = o.optJSONObject("values") ?: JSONObject()
                    PipeNode(o.getString("id"), o.getString("tool"), o.optDouble("x", 0.0).toFloat(), o.optDouble("y", 0.0).toFloat(),
                        v.keySet().associateWith { v.getDouble(it) }, o.optBoolean("enabled", true))
                },
                (0 until ls.length()).map { ls.getJSONObject(it) }.map { PipeLink(it.getString("from"), it.getString("out"), it.getString("to"), it.getString("in")) })
        }
    }
}

/** The programs a run can use, as found on this PC (null: not there; their boxes are skipped). */
class PipePrograms(val sas: SasPro?, val rc: RcAstro?, val siril: File?, val graxpert: File?, val starnet: File?) {
    fun has(p: PipeProgram): Boolean = when (p) {
        PipeProgram.FITSMATE -> true; PipeProgram.SASPRO -> sas != null; PipeProgram.RCASTRO -> rc != null
        PipeProgram.SIRIL -> siril != null; PipeProgram.GRAXPERT -> graxpert != null; PipeProgram.STARNET -> starnet != null
    }
}

object Pipes {
    const val STACK = "fm.stack"
    const val FINAL = "fm.final"

    private val yesNo = listOf("No", "Yes")

    // ---- The tools ----

    private val fitsmate = listOf(
        PipeTool(STACK, PipeProgram.FITSMATE, "Stack", "Where the image comes in: the stack you run the workflow on (linear, as FitsMate made it).", inputs = emptyList()),
        PipeTool(FINAL, PipeProgram.FITSMATE, "Final picture", "Where the result goes: saved in the object's Final folder as FITS and JPG.", outputs = emptyList()),
        PipeTool("fm.crop", PipeProgram.FITSMATE, "Crop edges", "Trims the ragged, thinly stacked edges of a stack. Best first, before anything measures the background.",
            params = SasProWorkflows.cropKnobs.map { k -> PipeParam(k.key, k.label, k.min, k.max, k.default, k.whole, help = SasProWorkflows.sliderHelp("Crop edges", k.key)) }),
        PipeTool("fm.neutral", PipeProgram.FITSMATE, SasProWorkflows.NEUTRAL_STEP, "Evens out the sky's colour while the image is linear, so the sky comes out grey. Put it just before the stretch.",
            params = SasProWorkflows.neutralKnobs.map { k -> PipeParam(k.key, k.label, k.min, k.max, k.default, k.whole, help = SasProWorkflows.sliderHelp(SasProWorkflows.NEUTRAL_STEP, k.key)) }),
        PipeTool("fm.starsback", PipeProgram.FITSMATE, "Put stars back", "Screen-blends a stars-only image back onto a starless one, as SASpro's Add Stars does.",
            inputs = listOf("starless", "stars"),
            params = listOf(PipeParam("star_amount", "Star amount", 0.0, 1.5, 1.0, help = SasProWorkflows.sliderHelp(SasProWorkflows.PUT_BACK, "star_amount")))),
        PipeTool("fm.blend", PipeProgram.FITSMATE, "Blend two", "Mixes two versions of the same image, for example two denoisers, or a sharpened and an unsharpened one.",
            inputs = listOf("A", "B"),
            params = listOf(PipeParam("mix", "How much of B", 0.0, 1.0, 0.5, help = "0 is all of A, 1 is all of B, 0.5 half of each."))),
    )

    /** SASpro's tools, as FitsMate's own SASpro workflows use them (with the same sliders). */
    private val saspro: List<PipeTool> by lazy {
        val seen = LinkedHashMap<String, PipeTool>()
        for (wf in SasProWorkflows.all + SasProWorkflows.adjustments) for (st in wf.steps + wf.starless.orEmpty() + wf.stars) {
            val id = "sas." + slug(st.label)
            if (id in seen) continue
            seen[id] = when (st) {
                is SasProWorkflows.Step.Tool -> PipeTool(id, PipeProgram.SASPRO, st.label, SasProWorkflows.describe(st), sas = st, stretches = st.tool == "stat_stretch",
                    params = st.knobs.map { k -> PipeParam(k.key, k.label, k.min, k.max, st.value(k), k.whole, help = SasProWorkflows.sliderHelp(st.label, k.key)) })
                is SasProWorkflows.Step.Ai -> PipeTool(id, PipeProgram.SASPRO, st.label, "SASpro's Cosmic Clarity (needs SASpro's AI set up, a GPU helps): " + st.args.drop(1).joinToString(" "), sas = st)
                else -> continue
            }
        }
        seen.values.toList()
    }

    private val rcastro = listOf(
        PipeTool("rc.bxt", PipeProgram.RCASTRO, "BlurXTerminator", "RC Astro's deconvolution: tighter stars and sharper detail. Use it on the linear image, before the stretch.", rc = "bxt"),
        PipeTool("rc.nxt", PipeProgram.RCASTRO, "NoiseXTerminator", "RC Astro's noise reduction. Works on linear or stretched images.", rc = "nxt"),
        PipeTool("rc.sxt", PipeProgram.RCASTRO, "StarXTerminator", "RC Astro's star removal: gives the starless image and the stars on their own, to work on apart and put back.",
            outputs = listOf("starless", "stars"), rc = "sxt"),
    )

    private val siril = listOf(
        PipeTool("siril.subsky", PipeProgram.SIRIL, "Background extraction", "Siril's subsky: removes gradients (light pollution, moon glow). Use it on the linear image.",
            params = listOf(
                PipeParam("method", "Method", 0.0, 1.0, 0.0, choices = listOf("RBF (smooth, follows complex gradients)", "Polynomial"), help = "RBF follows uneven gradients; a polynomial is steadier on large nebulae that fill the frame."),
                PipeParam("degree", "Polynomial degree", 1.0, 4.0, 1.0, whole = true, help = "For Polynomial only: 1 is a simple tilt, 4 bends the most."),
                PipeParam("samples", "Samples per line", 5.0, 64.0, 20.0, whole = true, help = "How many background samples across the picture. More follow the gradient closer.", advanced = true),
                PipeParam("tolerance", "Sample tolerance", 0.5, 5.0, 1.0, help = "How bright a sample may be before it counts as nebula and is dropped. Lower keeps samples off faint nebula.", advanced = true),
                PipeParam("smooth", "Smoothing (RBF)", 0.0, 1.0, 0.5, help = "For RBF only: how smooth the background model is."),
            )),
        PipeTool("siril.autostretch", PipeProgram.SIRIL, "Auto stretch", "Siril's autostretch: a midtones stretch to a set background brightness.", stretches = true,
            params = listOf(
                PipeParam("shadows", "Shadows clipping (sigma)", -5.0, 0.0, -2.8, help = "Where black starts, in noise steps under the sky. Nearer 0 is darker."),
                PipeParam("target", "Background brightness", 0.05, 0.5, 0.25, help = "How bright the sky ends up. Higher shows more faint stuff, and more noise."),
                PipeParam("linked", "Linked colour", 0.0, 1.0, 0.0, choices = yesNo, help = "Yes stretches all colours the same (keeps colour balance); No balances the sky colour too."),
            )),
        PipeTool("siril.asinh", PipeProgram.SIRIL, "Arcsinh stretch", "Siril's asinh: a stretch that keeps star colour. Often followed by Auto stretch or curves.", stretches = true,
            params = listOf(
                PipeParam("stretch", "Stretch", 1.0, 1000.0, 50.0, whole = true, help = "How strong the stretch is. 10 to 200 is usual."),
                PipeParam("offset", "Black point", 0.0, 0.1, 0.0, help = "Raises the black point before stretching.", advanced = true),
            )),
        PipeTool("siril.rmgreen", PipeProgram.SIRIL, "Remove green (SCNR)", "Siril's rmgreen: takes the green cast out of colour camera pictures.",
            params = listOf(
                PipeParam("type", "Protection", 0.0, 3.0, 0.0, choices = listOf("Average neutral", "Maximum neutral", "Maximum mask", "Additive mask"), help = "Average neutral is the gentle usual one."),
                PipeParam("amount", "Amount (mask types)", 0.0, 1.0, 1.0, help = "For the mask types only: how much green goes."),
            )),
        PipeTool("siril.satu", PipeProgram.SIRIL, "Saturation", "Siril's satu: more colour, without colouring the background.",
            params = listOf(
                PipeParam("amount", "Colour", 0.0, 1.5, 0.4, help = "How much more colour. 0.2 to 0.6 is usual."),
                PipeParam("background", "Background protection", 0.0, 5.0, 1.0, help = "Pixels darker than the sky plus this many noise steps are left alone. 0 turns it off.", advanced = true),
            )),
        PipeTool("siril.denoise", PipeProgram.SIRIL, "Denoise", "Siril's denoise (non-local Bayes). Slower than the AI tools but needs nothing else.",
            params = listOf(
                PipeParam("mod", "Strength", 0.0, 1.0, 1.0, help = "1 is full strength; lower mixes some of the original back."),
                PipeParam("algo", "Method", 0.0, 2.0, 0.0, choices = listOf("Standard", "VST (very noisy, faint images)", "DA3D (keeps more detail)"), help = "VST suits short, noisy stacks; DA3D keeps fine detail."),
            )),
        PipeTool("siril.deconv", PipeProgram.SIRIL, "Deconvolution", "Siril's Richardson-Lucy deconvolution, with a PSF made from the stars in the image. Use it on the linear image.",
            params = listOf(
                PipeParam("iters", "Iterations", 1.0, 100.0, 10.0, whole = true, help = "More sharpen more, and can ring round stars."),
                PipeParam("alpha", "Regularisation", 100.0, 100000.0, 3000.0, whole = true, help = "Higher is gentler and keeps noise down.", advanced = true),
            )),
    )

    private val graxpert = listOf(
        PipeTool("gx.bge", PipeProgram.GRAXPERT, "Background extraction (AI)", "GraXpert's AI background extraction: removes gradients. Use it on the linear image.",
            params = listOf(
                PipeParam("correction", "Correction", 0.0, 1.0, 0.0, choices = listOf("Subtraction", "Division"), help = "Subtraction for light pollution; Division for vignetting left by missing flats."),
                PipeParam("smoothing", "Smoothing", 0.0, 1.0, 0.1, help = "How smooth the background model is. Higher is gentler."),
            )),
        PipeTool("gx.denoise", PipeProgram.GRAXPERT, "Denoise (AI)", "GraXpert's AI noise reduction.",
            params = listOf(
                PipeParam("strength", "Strength", 0.0, 1.0, 0.5, help = "Higher is smoother; too high looks plastic."),
                PipeParam("batch", "Batch size", 1.0, 32.0, 4.0, whole = true, help = "Tiles done at once. Lower it if GraXpert runs out of memory.", advanced = true),
            )),
        PipeTool("gx.deconv-obj", PipeProgram.GRAXPERT, "Sharpen detail (AI)", "GraXpert's AI deconvolution of the nebula or galaxy. Use it on the linear image.",
            params = listOf(
                PipeParam("strength", "Strength", 0.0, 1.0, 0.5, help = "How much it sharpens."),
                PipeParam("psfsize", "Blur size (0 = GraXpert's own)", 0.0, 14.0, 0.0, help = "The blur it corrects, in pixels. 0 leaves it to GraXpert.", advanced = true),
                PipeParam("batch", "Batch size", 1.0, 32.0, 4.0, whole = true, help = "Tiles done at once. Lower it if GraXpert runs out of memory.", advanced = true),
            )),
        PipeTool("gx.deconv-stellar", PipeProgram.GRAXPERT, "Sharpen stars (AI)", "GraXpert's AI deconvolution of the stars: smaller, rounder stars. Use it on the linear image.",
            params = listOf(
                PipeParam("strength", "Strength", 0.0, 1.0, 0.5, help = "How much it tightens stars."),
                PipeParam("psfsize", "Blur size (0 = GraXpert's own)", 0.0, 14.0, 0.0, help = "The blur it corrects, in pixels. 0 leaves it to GraXpert.", advanced = true),
                PipeParam("batch", "Batch size", 1.0, 32.0, 4.0, whole = true, help = "Tiles done at once. Lower it if GraXpert runs out of memory.", advanced = true),
            )),
    )

    private val starnet = listOf(
        PipeTool("starnet.split", PipeProgram.STARNET, "Remove stars", "StarNet2's star removal: gives the starless image and the stars on their own (unscreened, so Put stars back gives the image back).",
            outputs = listOf("starless", "stars"),
            params = listOf(
                PipeParam("linear", "Image is", 0.0, 2.0, 0.0, choices = listOf("Found by FitsMate", "Linear (not stretched yet)", "Stretched"),
                    help = "StarNet works on stretched images; on a linear one it stretches it for itself and back. FitsMate knows whether a stretch came before."),
                PipeParam("upsample", "Upsample 2x", 0.0, 1.0, 0.0, choices = yesNo, help = "Better on small, tight stars (wide fields); slower and uses more memory."),
                PipeParam("stride", "Tile stride", 64.0, 512.0, 256.0, whole = true, help = "Smaller overlaps the tiles more: slower, sometimes cleaner.", advanced = true),
            )),
    )

    val tools: List<PipeTool> by lazy { fitsmate + saspro + rcastro + siril + graxpert + starnet }
    fun tool(id: String): PipeTool? = tools.firstOrNull { it.id == id }
    fun byProgram(): Map<PipeProgram, List<PipeTool>> = tools.filter { it.id != STACK && it.id != FINAL }.groupBy { it.program }

    /** A box's settings, with RC Astro's read from rc-astro itself (its own names, ranges and defaults). */
    fun params(t: PipeTool, rc: RcAstro?): List<PipeParam> =
        if (t.rc != null && t.rc != "sxt") rc?.params(t.rc).orEmpty().map { p ->
            PipeParam(p.name, p.label, p.min, p.max, p.default, p.whole, help = SasProWorkflows.sliderHelp(t.label, p.name), advanced = SasProWorkflows.sliderAdvanced(t.label, p.name))
        } else t.params

    private fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    // ---- Saving ----

    fun newId(prefix: String = "n"): String = prefix + "-" + java.util.UUID.randomUUID().toString().take(8)

    fun load(dir: File): List<Pipe> = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
        .mapNotNull { f -> runCatching { Pipe.from(JSONObject(f.readText())) }.getOrNull() }.sortedBy { it.name.lowercase() }

    fun save(dir: File, p: Pipe) { dir.mkdirs(); File(dir, p.id + ".json").writeText(p.json().toString(2)) }

    fun delete(dir: File, id: String) { File(dir, "$id.json").delete() }

    /** An empty workflow: the stack straight into the Final picture. */
    fun blank(name: String = "My workflow"): Pipe {
        val a = PipeNode(newId(), STACK, 40f, 140f); val b = PipeNode(newId(), FINAL, 520f, 140f)
        return Pipe(newId("pipe"), name, "", listOf(a, b), listOf(PipeLink(a.id, "image", b.id, "image")))
    }

    /** One of FitsMate's SASpro workflows as boxes, to start from: its steps in a row, the starless and stars lanes below. */
    fun fromWorkflow(wf: SasProWorkflows.Workflow): Pipe {
        val nodes = ArrayList<PipeNode>(); val links = ArrayList<PipeLink>()
        val dx = 230f
        fun box(tool: String, x: Float, y: Float, values: Map<String, Double> = emptyMap()) = PipeNode(newId(), tool, x, y, values).also { nodes += it }
        fun join(a: PipeNode, ao: String, b: PipeNode, bi: String) { links += PipeLink(a.id, ao, b.id, bi) }
        fun toolFor(st: SasProWorkflows.Step): Pair<String, Map<String, Double>> = when (st) {
            is SasProWorkflows.Step.Neutral -> "fm.neutral" to SasProWorkflows.neutralKnobs.associate { it.key to st.value(it) }
            is SasProWorkflows.Step.Crop -> "fm.crop" to SasProWorkflows.cropKnobs.associate { it.key to st.value(it) }
            is SasProWorkflows.Step.Rc -> "rc.${st.product}" to wf.rcValues[st.label].orEmpty()
            is SasProWorkflows.Step.Tool -> "sas." + slug(st.label) to st.knobs.associate { it.key to st.value(it) }
            is SasProWorkflows.Step.Ai -> "sas." + slug(st.label) to emptyMap()
        }
        fun lane(steps: List<SasProWorkflows.Step>, from: PipeNode, port: String, x0: Float, y: Float): Pair<PipeNode, String> {
            var last = from; var lastPort = port; var x = x0
            for (st in steps) { val (t, v) = toolFor(st); val n = box(t, x, y, v); join(last, lastPort, n, "image"); last = n; lastPort = "image"; x += dx }
            return last to lastPort
        }
        val start = box(STACK, 40f, 60f)
        var (last, port) = lane(wf.steps, start, "image", 40f + dx, 60f)
        var x = 40f + dx * (wf.steps.size + 1)
        if (wf.starless != null) {
            val sxt = box("rc.sxt", x, 60f, wf.rcValues["StarXTerminator"].orEmpty()); join(last, port, sxt, "image")
            val (sl, slp) = lane(wf.starless, sxt, "starless", x + dx, 220f)
            val (st, stp) = lane(wf.stars, sxt, "stars", x + dx, 400f)
            val back = box("fm.starsback", x + dx * (maxOf(wf.starless.size, wf.stars.size) + 1), 300f, mapOf("star_amount" to wf.starAmount))
            join(sl, slp, back, "starless"); join(st, stp, back, "stars")
            last = back; port = "image"; x = back.x + dx
        }
        val end = box(FINAL, x, if (wf.starless != null) 300f else 60f); join(last, port, end, "image")
        return Pipe(newId("pipe"), "My " + wf.name, "Started from FitsMate's ${wf.name}.", nodes, links)
    }

    /** The boxes that lead to the Final picture, each after the boxes it takes from; null when the pipes loop. */
    fun order(p: Pipe): List<PipeNode>? {
        val end = p.nodes.firstOrNull { it.tool == FINAL } ?: return emptyList()
        val need = HashSet<String>(); val todo = ArrayDeque(listOf(end.id))
        while (todo.isNotEmpty()) { val id = todo.removeFirst(); if (need.add(id)) p.links.filter { it.to == id }.forEach { todo += it.from } }
        val ins = need.associateWith { id -> p.links.filter { it.to == id && it.from in need }.map { it.from }.toMutableSet() }
        val out = ArrayList<PipeNode>(); val left = ins.mapValues { it.value.toMutableSet() }.toMutableMap()
        while (left.isNotEmpty()) {
            val ready = left.filter { it.value.isEmpty() }.keys.sortedBy { id -> p.node(id)?.x ?: 0f }
            if (ready.isEmpty()) return null
            for (id in ready) { left.remove(id); left.values.forEach { it.remove(id) }; p.node(id)?.let { out += it } }
        }
        return out
    }

    // ---- Finding the programs ----

    private val windows = System.getProperty("os.name").startsWith("Windows")

    /**
     * Finds a program: [setting] (the program or its folder), else in a folder whose name starts
     * with one of [folders] under X:\Astronomy, X:\ or the usual program folders, else on the PATH.
     */
    fun findProgram(setting: String, names: List<String>, folders: List<String>): File? {
        val exe = names.map { if (windows) "$it.exe" else it }
        fun inside(dir: File, depth: Int): File? {
            val files = dir.listFiles().orEmpty()
            for (n in exe) files.firstOrNull { it.isFile && it.name.equals(n, true) }?.let { return it }
            if (depth > 0) for (d in files.filter { it.isDirectory }.sortedBy { it.name }) inside(d, depth - 1)?.let { return it }
            return null
        }
        if (setting.isNotBlank()) {
            val f = File(setting.trim().trim('"'))
            if (f.isFile) return f
            if (f.isDirectory) return inside(f, 2)
            return null
        }
        val roots = File.listRoots().orEmpty().flatMap { listOf(File(it, "Astronomy"), it) } +
            listOfNotNull(System.getenv("ProgramFiles")?.let(::File), System.getenv("LOCALAPPDATA")?.let { File(it, "Programs") })
        for (r in roots) for (d in r.listFiles().orEmpty().sortedBy { it.name }) {
            val n = d.name.lowercase().replace(" ", "").replace("-", "").replace("_", "")
            if (d.isDirectory && folders.any { n.startsWith(it) }) inside(d, 2)?.let { return it }
        }
        for (p in System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)) for (n in exe) File(p, n).takeIf { it.isFile }?.let { return it }
        return null
    }
    fun findSiril(setting: String) = findProgram(setting, listOf("siril-cli"), listOf("siril"))
    fun findGraXpert(setting: String) = findProgram(setting, listOf("GraXpert", "GraXpert-win64", "GraXpert-linux"), listOf("graxpert"))
    fun findStarNet(setting: String) = findProgram(setting, listOf("starnet2", "starnet++"), listOf("starnet"))

    // ---- Running ----

    /** Runs [cmd] in [dir], each line to [log]; returns its exit code and what it printed. */
    private fun exec(cmd: List<String>, dir: File, log: (String) -> Unit, timeoutMinutes: Long = 60): Pair<Int, String> {
        val p = ProcessBuilder(cmd).directory(dir).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = StringBuilder()
        val reader = Thread { p.inputStream.bufferedReader(Charsets.UTF_8).useLines { ls -> for (l in ls) { synchronized(out) { out.append(l).append('\n') }; log("  $l") } } }
            .apply { isDaemon = true; start() }
        if (!p.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
            p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly()
            throw IOException("${File(cmd.first()).name} took longer than $timeoutMinutes minutes and was stopped.")
        }
        reader.join(5000)
        return p.exitValue() to synchronized(out) { out.toString() }
    }
    private fun lastLine(s: String) = s.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: "no message"

    /** A box's output on one port: the file, what made it (for re-using it), and whether it is stretched yet. Null file: nothing (a star split that didn't run). */
    private class Out(val file: File?, val sig: String, val stretched: Boolean)

    /**
     * Runs workflow [pipe] on [input] (a linear stack), writing the result to [output] (32-bit
     * FITS). Each box's output is kept in [cacheDir] under a name made from its settings and
     * everything before it, so a run after a change redoes only the boxes from the change on. A
     * box whose program isn't on this PC (or that can't run) is skipped: its image passes through.
     */
    fun run(pipe: Pipe, progs: PipePrograms, input: File, output: File, work: File, log: (String) -> Unit, progress: (String) -> Unit = {},
            stepsDir: File? = null, cacheDir: File? = null, count: (Int, Int) -> Unit = { _, _ -> }): SasProWorkflows.Report {
        pipe.problems().takeIf { it.isNotEmpty() }?.let { throw IOException("${pipe.name} can't run: " + it.joinToString(" ")) }
        val order = order(pipe) ?: throw IOException("${pipe.name}: the pipes go round in a loop.")
        val header = input.inputStream().buffered().use { Fits.readHeader(it) }
        val colour = header.naxis >= 3 && header.axis(3) >= 3
        work.mkdirs(); cacheDir?.mkdirs()
        val temps = ArrayList<File>()
        fun temp(tag: String = "") = File(work, "fitsmate_pipe_${System.nanoTime()}$tag.fits").also { temps += it }
        val done = ArrayList<String>(); val skipped = ArrayList<String>()
        val shots = ArrayList<SasProWorkflows.Shot>()
        val used = HashSet<String>()
        var reused = 0
        val total = order.count { it.tool != STACK && it.tool != FINAL }
        var steps = 0
        count(0, total)
        stepsDir?.deleteRecursively()

        fun shot(label: String, how: String, kind: String, file: File?, stretched: Boolean, note: String? = null, node: PipeNode? = null, params: List<PipeParam> = emptyList()) {
            val pic = if (stepsDir == null || file == null) null else File(stepsDir, "%02d %s.jpg".format(shots.size, label.replace(Regex("[^A-Za-z0-9 ()+&-]"), "").trim()))
                .takeIf { runCatching { stepsDir.mkdirs(); SasProWorkflows.writeThumb(file, it, 640, autoStretch = !stretched) }.isSuccess }
            val knobs = if (node == null || params.isEmpty()) null else JSONArray(params.filter { it.choices == null }.map { p ->
                JSONObject().put("key", p.key).put("label", p.label).put("min", p.min).put("max", p.max).put("value", node.values[p.key] ?: p.default)
                    .put("whole", p.whole).put("default", p.default).put("help", p.help ?: "").put("advanced", p.advanced)
            })
            shots += SasProWorkflows.Shot(label, how, kind, pic, note, node?.id, knobs)
        }

        val outs = HashMap<Pair<String, String>, Out>()
        try {
            for (n in order) {
                val t = tool(n.tool)!!
                val ins = t.inputs.map { port -> pipe.links.first { it.to == n.id && it.inp == port }.let { l -> outs[l.from to l.out] ?: Out(null, "none", false) } }
                if (n.tool == STACK) {
                    outs[n.id to "image"] = Out(input, "input|${input.absolutePath}|${input.length()}|${input.lastModified()}", false)
                    shot("Stack", "the stack as FitsMate made it (linear, shown auto-stretched)", "input", input, false)
                    continue
                }
                if (n.tool == FINAL) {
                    val f = ins[0].file ?: throw IOException("Nothing reaches the Final picture.")
                    if (f == input) throw IOException("Nothing was done: every box was skipped (${skipped.joinToString("; ")}).")
                    output.parentFile?.mkdirs(); f.copyTo(output, overwrite = true)
                    continue
                }
                val params = params(t, progs.rc)
                val values = params.associate { it.key to (n.values[it.key]?.let(it::clamp) ?: it.default) }
                val stretched = ins.any { it.stretched } || t.stretches
                val how = describe(t, values, params)
                val label = t.label
                fun pass(why: String) {
                    skipped += "$label ($why)"
                    val first = ins.firstOrNull() ?: Out(null, "none", false)
                    t.outputs.forEachIndexed { i, o -> outs[n.id to o] = if (i == 0) Out(first.file, first.sig, first.stretched) else Out(null, "none", first.stretched) }
                    shot(label, how, "skipped", null, false, why, n, params)
                    steps++; count(minOf(steps, total), total)
                }
                val why = when {
                    !n.enabled -> "turned off in the workflow"
                    ins.isNotEmpty() && ins[0].file == null -> "nothing came in"
                    !progs.has(t.program) -> "${t.program.label} isn't found on this PC"
                    t.sas is SasProWorkflows.Step.Tool && t.sas.colourOnly && !colour -> "mono image"
                    t.sas is SasProWorkflows.Step.Tool && t.sas.skipWhen != null && header.string(t.sas.skipWhen)?.trim()?.uppercase() == "T" ->
                        "FitsMate's stacker already did it (${t.sas.skipWhen}=T in the stack)"
                    else -> null
                }
                if (why != null) { pass(why); continue }
                // The second input of Put stars back / Blend may be nothing (a star split was skipped): the first goes on as it is.
                if (ins.size > 1 && ins[1].file == null) { pass("nothing came into its ${t.inputs[1]} input"); continue }

                val sig = sha1(n.tool + "|" + values.toSortedMap() + "|" + ins.joinToString("|") { it.sig })
                val kept = cacheDir?.let { d -> t.outputs.associateWith { File(d, "${sig}_$it.fits") } }
                var note: String? = null
                val files: Map<String, File?> = if (kept != null && kept.values.first().isFile) {
                    reused++; note = "kept from the last run"
                    kept.mapValues { (_, f) -> f.takeIf { it.isFile } }
                } else {
                    progress(label)
                    log("$label: $how")
                    val t0 = System.currentTimeMillis()
                    val made = try { runBox(t, values, params, ins.map { it.file!! }, ::temp, work, progs, ins.any { it.stretched }, header, log) }
                        catch (e: Skip) { pass(e.message ?: "couldn't run"); continue }
                    log("  done in %.1f s".format((System.currentTimeMillis() - t0) / 1000.0))
                    if (kept != null) made.mapValues { (o, f) -> f?.let { runCatching { it.copyTo(kept[o]!!, overwrite = true) }; kept[o]!!.takeIf { k -> k.isFile } ?: it } } else made
                }
                kept?.values?.forEach { used += it.name }
                t.outputs.forEach { o -> outs[n.id to o] = Out(files[o], "$sig:$o", stretched) }
                done += label
                shot(label, how, t.program.kind, files[t.outputs.first()], stretched, note, n, params)
                steps++; count(minOf(steps, total), total)
            }
            // Old kept outputs of this picture that this run didn't use go.
            cacheDir?.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".fits") && it.name !in used }.forEach { it.delete() }
            if (reused > 0) log("Kept from the last run: $reused box(es) before the first change.")
            stepsDir?.let { d -> runCatching { d.mkdirs(); File(d, SasProWorkflows.STEPS_JSON).writeText(JSONObject().put("workflow", pipe.name).put("workflowId", pipe.id)
                .put("input", input.absolutePath).put("steps", JSONArray(shots.map { it.json() })).toString(2)) } }
            return SasProWorkflows.Report(output, done, skipped)
        } finally {
            temps.forEach { it.delete() }
        }
    }

    /** A box that couldn't run but needn't stop the workflow (not licensed, AI not set up): it is skipped. */
    private class Skip(why: String) : Exception(why)

    /** One box's settings in words. */
    fun describe(t: PipeTool, values: Map<String, Double>, params: List<PipeParam>): String =
        t.program.label + " " + t.label + if (params.isEmpty()) ", its own settings" else ": " + params.joinToString(", ") { p -> "${p.label.substringBefore(" (")} ${p.format(values[p.key] ?: p.default)}" }

    /** Runs one box on [ins]; returns a file for each of its outputs (null: none). */
    private fun runBox(t: PipeTool, v: Map<String, Double>, params: List<PipeParam>, ins: List<File>, temp: (String) -> File, work: File, progs: PipePrograms,
                       stretchedIn: Boolean, header: app.fitsmate.core.FitsHeader, log: (String) -> Unit): Map<String, File?> {
        val input = ins[0]
        fun one(f: File) = mapOf(t.outputs.first() to f)
        fun i(k: String) = Math.round(v[k] ?: 0.0).toInt()
        fun d(k: String) = v[k] ?: 0.0
        fun num(x: Double) = String.format(java.util.Locale.ROOT, "%.4f", x).trimEnd('0').trimEnd('.')
        return when (t.program) {
            PipeProgram.FITSMATE -> when (t.id) {
                "fm.neutral" -> { val o = temp(""); log("  Neutral sky: " + SkyNeutral.apply(input, o, d("amount"))); one(o) }
                "fm.crop" -> { val o = temp(""); val c = EdgeCrop.crop(input, o, d("tolerance"), d("extra") / 100.0); log("  Edge crop: ${c.describe()}"); one(o) }
                "fm.starsback" -> { val a = d("star_amount").toFloat(); val o = temp("")
                    SasProWorkflows.combine(ins[0], ins[1], o, header) { s, st -> 1f - (1f - s.coerceIn(0f, 1f)) * (1f - (st * a).coerceIn(0f, 1f)) }; one(o) }
                "fm.blend" -> { val m = d("mix").toFloat(); val o = temp("")
                    SasProWorkflows.combine(ins[0], ins[1], o, header) { a, b -> a * (1f - m) + b * m }; one(o) }
                else -> throw IOException("Unknown FitsMate box ${t.id}")
            }
            PipeProgram.SASPRO -> {
                val sas = progs.sas!!
                val o = temp("")
                when (val st = t.sas) {
                    is SasProWorkflows.Step.Tool -> {
                        val s = st.with(v)
                        val stepsFile = temp("_steps").let { File(it.path.removeSuffix(".fits") + ".json") }.also { it.deleteOnExit() }
                        stepsFile.writeText(JSONObject().put("steps", JSONArray(listOf(JSONObject().put("command_id", s.tool).put("preset", JSONObject(s.effective))))).toString(2))
                        try {
                            val r = sas.run(listOf("process", "pipeline", "--steps", stepsFile.absolutePath, "-i", input.absolutePath, "-o", o.absolutePath, "--overwrite", "--bit-depth", "32f", "--json"), log = log)
                            if (!r.ok || !o.isFile) throw IOException("SASpro stopped at ${t.label}: " + r.error.lines().first())
                        } finally { stepsFile.delete() }
                    }
                    is SasProWorkflows.Step.Ai -> {
                        val r = sas.run(st.args + listOf("-i", input.absolutePath, "-o", o.absolutePath), log = log)
                        if (r.exit != 0 || !o.isFile) throw Skip(if (r.output.contains("GPU Acceleration", true) || r.output.contains("No module named 'torch'"))
                            "Cosmic Clarity isn't set up: in SASpro, Settings → Preferences → Install/Repair Hardware Acceleration" else r.error.lines().first())
                    }
                    else -> throw IOException("Unknown SASpro box ${t.id}")
                }
                one(o)
            }
            PipeProgram.RCASTRO -> {
                val rc = progs.rc!!
                val o = temp("")
                val rcParams = rc.params(t.rc!!)
                val args = SasProWorkflows.rcArgs(rcParams, v)
                log("  rc-astro ${t.rc}" + (if (args.isEmpty()) " (its own settings)" else " " + args.joinToString(" ")))
                val r = rc.run(t.rc, input, o, args)
                if (!r.ok || !o.isFile) throw Skip(if (r.exit == RcAstro.UNLICENSED) "not licensed on this PC: activate it with rc-astro ${t.rc} --activate" else r.error.lines().first())
                if (t.rc == "sxt") {
                    // The stars: the image minus its starless version, unscreened, so Put stars back gives the image back exactly.
                    val stars = temp("_stars")
                    SasProWorkflows.combine(input, o, stars, header) { a, sl ->
                        val oc = a.coerceIn(0f, 1f); val sc = sl.coerceIn(0f, 1f); ((oc - sc) / maxOf(1f - sc, 1e-6f)).coerceIn(0f, 1f)
                    }
                    mapOf("starless" to o, "stars" to stars)
                } else one(o)
            }
            PipeProgram.SIRIL -> {
                val exe = progs.siril!!
                // Siril works in a folder of its own: the image goes in by its name there, and comes out as out.fit.
                val dir = File(work, "siril_${System.nanoTime()}").apply { mkdirs() }
                try {
                    input.copyTo(File(dir, "in.fits"), overwrite = true)
                    val cmd = when (t.id) {
                        "siril.subsky" -> if (i("method") == 0) "subsky -rbf -samples=${i("samples")} -tolerance=${num(d("tolerance"))} -smooth=${num(d("smooth"))}"
                            else "subsky ${i("degree")} -samples=${i("samples")} -tolerance=${num(d("tolerance"))}"
                        "siril.autostretch" -> "autostretch " + (if (i("linked") == 1) "-linked " else "") + "${num(d("shadows"))} ${num(d("target"))}"
                        "siril.asinh" -> "asinh ${i("stretch")} ${num(d("offset"))}"
                        "siril.rmgreen" -> "rmgreen ${i("type")} ${num(d("amount"))}"
                        "siril.satu" -> "satu ${num(d("amount"))} ${num(d("background"))}"
                        "siril.denoise" -> "denoise -mod=${num(d("mod"))}" + when (i("algo")) { 1 -> " -vst"; 2 -> " -da3d"; else -> "" }
                        "siril.deconv" -> "makepsf stars\nrl -iters=${i("iters")} -alpha=${i("alpha")}"
                        else -> throw IOException("Unknown Siril box ${t.id}")
                    }
                    val script = File(dir, "fitsmate.ssf")
                    script.writeText("requires 1.2.0\nset32bits\nload in.fits\n$cmd\nsave out\nclose\n")
                    log("  siril: " + cmd.replace("\n", "; "))
                    val (exit, text) = exec(listOf(exe.path, "-d", dir.absolutePath, "-s", script.absolutePath), dir, log)
                    val made = listOf("out.fit", "out.fits", "out.fts").map { File(dir, it) }.firstOrNull { it.isFile }
                    if (made == null) throw IOException("Siril stopped at ${t.label} (exit $exit): " +
                        (text.lines().lastOrNull { it.contains("error", true) || it.contains("unknown", true) }?.trim() ?: lastLine(text)))
                    val o = temp(""); made.copyTo(o, overwrite = true); one(o)
                } finally { dir.deleteRecursively() }
            }
            PipeProgram.GRAXPERT -> {
                val exe = progs.graxpert!!
                val dir = File(work, "graxpert_${System.nanoTime()}").apply { mkdirs() }
                try {
                    val base = File(dir, "out")
                    val args = ArrayList(listOf(exe.path, input.absolutePath, "-cli", "-output", base.absolutePath))
                    when (t.id) {
                        "gx.bge" -> args += listOf("-cmd", "background-extraction", "-correction", if (i("correction") == 1) "Division" else "Subtraction", "-smoothing", num(d("smoothing")))
                        "gx.denoise" -> args += listOf("-cmd", "denoising", "-strength", num(d("strength")), "-batch_size", i("batch").toString())
                        "gx.deconv-obj", "gx.deconv-stellar" -> {
                            args += listOf("-cmd", t.id.removePrefix("gx."), "-strength", num(d("strength")), "-batch_size", i("batch").toString())
                            if (d("psfsize") > 0) args += listOf("-psfsize", num(d("psfsize")))
                        }
                        else -> throw IOException("Unknown GraXpert box ${t.id}")
                    }
                    log("  " + args.drop(1).joinToString(" "))
                    val (exit, text) = exec(args, exe.parentFile, log)
                    val made = dir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("out") && it.extension.lowercase() in setOf("fits", "fit", "fts") }.maxByOrNull { it.lastModified() }
                    if (made == null) throw IOException("GraXpert stopped at ${t.label} (exit $exit): " + lastLine(text))
                    val o = temp(""); made.copyTo(o, overwrite = true); one(o)
                } finally { dir.deleteRecursively() }
            }
            PipeProgram.STARNET -> {
                val exe = progs.starnet!!
                if (!exe.name.lowercase().startsWith("starnet2")) throw Skip("this StarNet (${exe.name}) only reads TIFF: FitsMate needs StarNet2's starnet2.exe, which reads FITS")
                val starless = temp("_starless"); val stars = temp("_stars")
                val linear = when (i("linear")) { 1 -> true; 2 -> false; else -> !stretchedIn }
                val args = ArrayList(listOf(exe.path, "-i", input.absolutePath, "-o", starless.absolutePath, "-n", stars.absolutePath, "-s", (i("stride") / 2 * 2).coerceIn(2, 512).toString()))
                if (i("upsample") == 1) args += "-u"
                if (linear) args += "--linear"
                log("  " + args.drop(1).joinToString(" "))
                val (exit, text) = exec(args, exe.parentFile, log)
                if (exit != 0 || !starless.isFile) throw IOException("StarNet stopped (exit $exit): " + lastLine(text))
                mapOf("starless" to starless, "stars" to stars.takeIf { it.isFile })
            }
        }
    }

    private fun sha1(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
}
