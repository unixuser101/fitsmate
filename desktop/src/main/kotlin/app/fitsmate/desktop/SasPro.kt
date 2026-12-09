package app.fitsmate.desktop

import app.fitsmate.core.Fits
import app.fitsmate.core.sky.Wcs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Seti Astro Suite Pro (SASpro), run as its own program: FitsMate hands it files on its command
 * line and reads back what it writes. No SASpro code is part of FitsMate (SASpro is GPL v3).
 *
 * [cli] starts SASpro's command line (`… solve`, `… process`, `… cc`); [gui] opens its window.
 * From a source copy (`D:\Astronomy\code\setiastrosuitepro`, set up with `.venv`) both run
 * `.venv\Scripts\python.exe setiastrosuitepro.py`; from the release download, its own .exe.
 */
class SasPro(val home: File, val cli: List<String>, val gui: List<String>, private val src: File? = null) {
    /**
     * A source copy's `src` folder goes on PYTHONPATH, so SASpro's own code is found even when it
     * was never `pip install -e .`-ed into its .venv (its run script only works from an activated
     * shell then). Child processes SASpro starts inherit it.
     */
    private fun environment(pb: ProcessBuilder): ProcessBuilder {
        val env = pb.environment()
        env["PYTHONIOENCODING"] = "utf-8"
        env["PYTHONUTF8"] = "1"
        if (src != null) env["PYTHONPATH"] = (listOf(src.absolutePath) + listOfNotNull(env["PYTHONPATH"]?.takeIf { it.isNotBlank() })).joinToString(File.pathSeparator)
        return pb
    }

    /** What a SASpro command printed and how it ended. [json] is its `--json` answer, when it gave one. */
    class Run(val exit: Int, val output: String, val json: JSONObject?) {
        val ok: Boolean get() = exit == 0 && json?.optBoolean("ok", true) != false
        /** SASpro's own reason when it failed, in a line or two. */
        val error: String get() = json?.optString("error")?.takeIf { it.isNotBlank() }
            ?: output.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() && !it.startsWith("PROGRESS") } ?: "exit code $exit"
    }

    /** Runs SASpro's command line with [args]; each line it prints goes to [log]. */
    fun run(args: List<String>, timeoutMinutes: Long = 60, log: (String) -> Unit = {}): Run {
        val p = environment(ProcessBuilder(cli + args).directory(home).redirectErrorStream(true)).start()
        p.outputStream.close()
        val out = StringBuilder()
        val reader = Thread {
            p.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (l in lines) { synchronized(out) { out.append(l).append('\n') }; log(l) }
            }
        }.apply { isDaemon = true; start() }
        if (!p.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
            p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly()
            throw IOException("SASpro took longer than $timeoutMinutes minutes and was stopped.")
        }
        reader.join(5000)
        val text = synchronized(out) { out.toString() }
        return Run(p.exitValue(), text, jsonIn(text))
    }

    /** Opens [file] in SASpro's window (or in the SASpro that is already open). */
    fun open(file: File): Process = environment(ProcessBuilder(gui + file.absolutePath).directory(home))
        .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()

    /** A plate solution from SASpro: its linear WCS (no distortion terms) for an image [width] × [height]. */
    class Solved(val wcs: Wcs, val width: Int, val height: Int) {
        val centre: Pair<Double, Double> get() = wcs.sky((width - 1) / 2.0, (height - 1) / 2.0)
        /** Half the diagonal of the field, in degrees. */
        val radius: Double get() = wcs.scaleArcsec * kotlin.math.hypot(width.toDouble(), height.toDouble()) / 2 / 3600
        fun describe(): String = "centre RA %s Dec %s, %.2f\"/px, field %.2f° × %.2f°".format(
            app.fitsmate.core.sky.formatRa(centre.first), app.fitsmate.core.sky.formatDec(centre.second),
            wcs.scaleArcsec, wcs.scaleArcsec * width / 3600, wcs.scaleArcsec * height / 3600)
    }

    /**
     * Plate solves [image] with SASpro (Gaia, then ASTAP, then Astrometry.net, as set up in SASpro),
     * blind when the header has no usable RA/Dec. The image is not changed: the solution comes
     * back in a `.wcs` sidecar written in [work]. Null when SASpro can't solve it; why is in [log].
     */
    fun solve(image: File, work: File, log: (String) -> Unit = {}): Solved? {
        work.mkdirs()
        val sidecar = File(work, "fitsmate_solve_${System.nanoTime()}.wcs")
        try {
            val r = run(listOf("solve", "-i", image.absolutePath, "--wcs-only", "--wcs-path", sidecar.absolutePath, "--json"), timeoutMinutes = 10)
            if (!r.ok || !sidecar.isFile) { log("SASpro couldn't plate solve ${image.name}: ${r.error.lines().first()}"); return null }
            val h = sidecar.inputStream().buffered().use { Fits.readHeader(it) }
            return solvedFrom(h) ?: null.also { log("SASpro's plate solution for ${image.name} has no usable WCS.") }
        } finally {
            sidecar.delete()
        }
    }

    companion object {
        /** The last top-level JSON object in what a SASpro command printed (it may print other lines first). */
        fun jsonIn(text: String): JSONObject? {
            var at = text.lastIndexOf("\n{").let { if (it >= 0) it + 1 else if (text.startsWith("{")) 0 else -1 }
            while (at >= 0) {
                runCatching { return JSONObject(text.substring(at)) }
                runCatching { return JSONArray(text.substring(at)).optJSONObject(0) }
                at = text.lastIndexOf("\n{", at - 2).let { if (it >= 0) it + 1 else -1 }
            }
            return null
        }

        /** The linear WCS in a solved header (a `.wcs` sidecar has IMAGEW/IMAGEH for the size). */
        fun solvedFrom(h: app.fitsmate.core.FitsHeader): Solved? {
            val w = h.int("IMAGEW") ?: h.axis(1).takeIf { it > 0 } ?: return null
            val ht = h.int("IMAGEH") ?: h.axis(2).takeIf { it > 0 } ?: return null
            fun d(k: String) = h.double(k)
            val cd11 = d("CD1_1") ?: return null; val cd22 = d("CD2_2") ?: return null
            val wcs = Wcs(d("CRVAL1") ?: return null, d("CRVAL2") ?: return null, (d("CRPIX1") ?: return null) - 1, (d("CRPIX2") ?: return null) - 1,
                cd11, d("CD1_2") ?: 0.0, d("CD2_1") ?: 0.0, cd22)
            return Solved(wcs, w, ht)
        }

        /**
         * Finds SASpro: [setting] (its folder, its program, or `setiastrosuitepro.py`), else
         * `X:\Astronomy\code\setiastrosuitepro`, else a folder named like "setiastro…" or
         * "Seti Astro…" under X:\Astronomy, X:\Astronomy\code, X:\ or the usual program folders.
         */
        fun find(setting: String): SasPro? {
            if (setting.isNotBlank()) {
                val f = File(setting.trim().trim('"'))
                at(f)?.let { return it }
                if (f.isFile) f.parentFile?.let(::at)?.let { return it }
            }
            val roots = File.listRoots().orEmpty().flatMap { listOf(File(it, "Astronomy/code"), File(it, "Astronomy"), it) } +
                listOfNotNull(System.getenv("LOCALAPPDATA")?.let { File(it, "Programs") }, System.getenv("ProgramFiles")?.let(::File),
                    System.getenv("USERPROFILE")?.let(::File))
            for (r in roots) for (d in r.listFiles().orEmpty().sortedBy { it.name }) {
                val n = d.name.lowercase().replace(" ", "")
                if (d.isDirectory && (n.startsWith("setiastro") || n == "saspro")) at(d)?.let { return it }
            }
            return null
        }

        private val windows = System.getProperty("os.name").startsWith("Windows")

        /** SASpro in folder (or at program) [f]: a source copy with its .venv, or the release's program. */
        private fun at(f: File): SasPro? {
            if (f.isFile && f.name.endsWith(".py", true)) {
                val dir = f.absoluteFile.parentFile
                val python = venvPython(dir, gui = false) ?: return null
                return SasPro(dir, listOf(python.path, f.absolutePath), listOf((venvPython(dir, gui = true) ?: python).path, f.absolutePath),
                    File(dir, "src").takeIf { File(it, "setiastro").isDirectory })
            }
            if (f.isFile && isSasProgram(f)) return SasPro(f.absoluteFile.parentFile, listOf(f.absolutePath), listOf(f.absolutePath))
            if (!f.isDirectory) return null
            val script = File(f, "setiastrosuitepro.py")
            if (script.isFile) at(script)?.let { return it }
            f.listFiles().orEmpty().firstOrNull { it.isFile && isSasProgram(it) }?.let { return at(it) }
            // The release zip unpacks into a folder of its own.
            for (d in f.listFiles().orEmpty().filter { it.isDirectory && it.name.lowercase().replace(" ", "").startsWith("setiastro") })
                d.listFiles().orEmpty().firstOrNull { it.isFile && isSasProgram(it) }?.let { return at(it) }
            return null
        }

        private fun isSasProgram(f: File): Boolean {
            val n = f.name.lowercase()
            return (if (windows) n.endsWith(".exe") else !n.contains('.') && f.canExecute()) &&
                n.replace(" ", "").startsWith("setiastrosuite") && !n.contains("solver")
        }

        private fun venvPython(dir: File, gui: Boolean): File? {
            val names = if (windows) listOf(".venv/Scripts/" + (if (gui) "pythonw.exe" else "python.exe"), "venv/Scripts/" + (if (gui) "pythonw.exe" else "python.exe"))
                else listOf(".venv/bin/python", "venv/bin/python")
            return names.map { File(dir, it) }.firstOrNull { it.isFile }
        }
    }
}

/**
 * RC Astro's command-line tools (`rc-astro.exe`): BlurXTerminator (bxt), NoiseXTerminator (nxt)
 * and StarXTerminator (sxt). They read and write FITS directly and keep its header and row order,
 * so FitsMate hands them its files as they are. Each tool needs its own RC Astro licence on this PC.
 */
class RcAstro(val exe: File) {
    class Run(val exit: Int, val output: String) {
        val ok: Boolean get() = exit == 0
        /** RC Astro's own reason when it failed (its last `error` event, else its last line). */
        val error: String get() = when (exit) {
            UNLICENSED -> "not licensed on this PC"
            else -> output.lines().mapNotNull { l -> runCatching { JSONObject(l.trim()) }.getOrNull()?.takeIf { it.optString("event") == "error" }?.optString("message") }.lastOrNull()
                ?: output.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: "exit code $exit"
        }
    }

    /** Runs [product] (bxt, nxt or sxt) on [input], writing [output] (32-bit float, same format as its extension). */
    fun run(product: String, input: File, output: File, args: List<String> = emptyList(), timeoutMinutes: Long = 60): Run {
        val p = ProcessBuilder(listOf(exe.path, "--no-banner", product, input.absolutePath, "-o", output.absolutePath) + args +
            listOf("--depth", "32F", "--overwrite", "--json")).directory(exe.parentFile).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = StringBuilder()
        val reader = Thread { p.inputStream.bufferedReader(Charsets.UTF_8).useLines { ls -> for (l in ls) synchronized(out) { out.append(l).append('\n') } } }
            .apply { isDaemon = true; start() }
        if (!p.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
            p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly()
            throw IOException("RC Astro took longer than $timeoutMinutes minutes and was stopped.")
        }
        reader.join(5000)
        return Run(p.exitValue(), synchronized(out) { out.toString() })
    }

    companion object {
        /** rc-astro's exit code when the product isn't licensed on this PC. */
        const val UNLICENSED = 77
        val PRODUCTS = mapOf("bxt" to "BlurXTerminator", "nxt" to "NoiseXTerminator", "sxt" to "StarXTerminator")

        /**
         * Finds rc-astro: [setting] (the program or its folder), else `X:\Astronomy\RC-Astro\CLI`, or an
         * RC-Astro folder under X:\Astronomy, X:\ or the usual program folders.
         */
        fun find(setting: String): RcAstro? {
            val name = if (System.getProperty("os.name").startsWith("Windows")) "rc-astro.exe" else "rc-astro"
            fun inside(dir: File, depth: Int = 2): File? {
                val files = dir.listFiles().orEmpty()
                files.firstOrNull { it.isFile && it.name.equals(name, true) }?.let { return it }
                if (depth > 0) for (d in files.filter { it.isDirectory }) inside(d, depth - 1)?.let { return it }
                return null
            }
            if (setting.isNotBlank()) {
                val f = File(setting.trim().trim('"'))
                if (f.isFile && f.name.equals(name, true)) return RcAstro(f)
                if (f.isDirectory) inside(f)?.let { return RcAstro(it) }
            }
            val roots = File.listRoots().orEmpty().flatMap { listOf(File(it, "Astronomy"), it) } +
                listOfNotNull(System.getenv("ProgramFiles")?.let(::File), System.getenv("LOCALAPPDATA")?.let { File(it, "Programs") })
            for (r in roots) for (d in r.listFiles().orEmpty()) {
                if (d.isDirectory && d.name.lowercase().replace(" ", "").replace("-", "").startsWith("rcastro")) inside(d)?.let { return RcAstro(it) }
            }
            return null
        }
    }
}

/**
 * SASpro's canned workflows (Workflow Assistant → Canned Workflows), as FitsMate runs them on a
 * stack with no clicking: each step is the SASpro tool the canned workflow names, with the settings
 * its shortcuts use, or an RC Astro tool in place of Cosmic Clarity. With RC Astro,
 * StarXTerminator does the canned workflow's star removal: the starless image and the stars are
 * stretched on their own and put back together. Crop is left out: FitsMate has already cropped the stack.
 */
object SasProWorkflows {
    sealed class Step(val label: String) {
        /** A SASpro `process` tool ([tool] is its command id) with its preset keys. */
        class Tool(label: String, val tool: String, val preset: Map<String, Any> = emptyMap(), val colourOnly: Boolean = false, val skipWhen: String? = null) : Step(label)
        /** A SASpro Cosmic Clarity command (`cc sharpen|denoise …`), which needs SASpro's AI (GPU) set up. */
        class Ai(label: String, val args: List<String>) : Step(label)
        /** An RC Astro tool: bxt, nxt (sxt is the star split, [Workflow.starless]). */
        class Rc(label: String, val product: String, val args: List<String> = emptyList()) : Step(label)
    }

    /**
     * [steps] run on the stack (stretch included). When [starless] is set, StarXTerminator then
     * splits the stretched image: [starless] runs on the starless image, [stars] on the stars alone,
     * and the two are put back together (screen blend), as the canned workflow's Add Stars does.
     * Splitting after the stretch keeps the stars and the nebula at the same brightness: stretching
     * a starless image on its own over-brightens the nebula (seen on M 1).
     */
    class Workflow(
        val id: String, val name: String, val basedOn: String, val description: String, val steps: List<Step>,
        val starless: List<Step>? = null, val stars: List<Step> = emptyList(),
    ) {
        val needsRcAstro: Boolean get() = starless != null || (steps + stars + starless.orEmpty()).any { it is Step.Rc }

        /** Every step in order with the settings it runs with, for the log beside the picture. */
        fun settings(): String = buildString {
            append("Settings\n")
            fun line(st: Step, lane: String = "") { append("  ").append(st.label).append(lane).append(": ").append(describe(st)).append('\n') }
            steps.forEach { line(it) }
            if (starless != null) {
                append("  StarXTerminator: rc-astro sxt, RC Astro's own settings (splits the stretched image into starless and stars)\n")
                starless.forEach { line(it, " (starless)") }
                stars.forEach { line(it, " (stars)") }
                append("  Stars put back: screen blend, 1 - (1 - starless)(1 - stars)\n")
            }
        }
    }

    /** One step's settings in words: the SASpro command and its preset, or the RC Astro tool and its options. */
    fun describe(st: Step): String = when (st) {
        is Step.Tool -> "SASpro ${st.tool}" + (if (st.preset.isEmpty()) ", SASpro's own settings" else " " + st.preset.entries.joinToString(", ") { (k, v) -> "$k ${v}" }) +
            (if (st.colourOnly) " (colour only)" else "") + (st.skipWhen?.let { " (skipped when the stack says $it=T: FitsMate already did it)" } ?: "")
        is Step.Ai -> "SASpro " + st.args.joinToString(" ")
        is Step.Rc -> "rc-astro ${st.product}" + (if (st.args.isEmpty()) ", RC Astro's own settings" else " " + st.args.joinToString(" "))
    }

    // FitsMate's stacker removes the gradient (BKG_SUB=T) and calibrates colour on Gaia stars (PCC=T),
    // which also neutralises the background: doing them again in SASpro only hurts, so they are skipped.
    private val gradient = Step.Tool("Automatic Background Extraction", "abe", skipWhen = "BKG_SUB")
    private val neutral = Step.Tool("Background Neutralization", "background_neutral", colourOnly = true, skipWhen = "PCC")
    // FitsMate's photometric colour calibration (PCC=T) is better than a star white balance: keep it.
    private val balance = Step.Tool("White Balance", "white_balance", colourOnly = true, skipWhen = "PCC")
    private val sharpen = Step.Ai("Cosmic Clarity sharpen", listOf("cc", "sharpen", "--temp-stretch"))
    private val denoise = Step.Ai("Cosmic Clarity denoise", listOf("cc", "denoise", "--temp-stretch"))
    private val blurX = Step.Rc("BlurXTerminator", "bxt")
    private val noiseX = Step.Rc("NoiseXTerminator", "nxt")
    // Tuned on a real M 1 stack (RC Astro output): a colour-keeping stretch to a dark sky (median
    // 0.10, black point 2.5 sigma under it), with the highlights eased so bright cores (M 1, M 42,
    // galaxy cores) keep their structure instead of going white.
    private val stretch = Step.Tool("Statistical Stretch", "stat_stretch", mapOf("target_median" to 0.10, "blackpoint_sigma" to 2.5, "linked" to false,
        "luma_only" to true, "luma_blend" to 0.6, "hdr_compress" to true, "hdr_amount" to 0.35, "hdr_knee" to 0.7))
    // One-shot colour cameras leave a green cast; SCNR takes it out.
    private val green = Step.Tool("Remove Green (SCNR)", "remove_green", mapOf("amount" to 0.6), colourOnly = true)
    private val curves = Step.Tool("Curves", "curves", mapOf("shape" to "s_mild", "amount" to 0.4))
    private val saturation = Step.Tool("Saturation", "satchroma", mapOf("strength" to 1.8), colourOnly = true)
    // Star reduction on the stars-only image before they go back: halos trimmed, then the faint
    // wings dropped and the stars dimmed a little, so they come back smaller.
    private val halos = Step.Tool("Star reduction: halos", "halo_b_gon", mapOf("reduction" to 1))
    private val shrink = Step.Tool("Star reduction: smaller, dimmer", "levels", mapOf("black" to 0.04, "mid" to 0.6, "white" to 1.0, "channel" to "L"))

    val all: List<Workflow> = listOf(
        Workflow("osc_rc", "Beginner OSC with RC Astro", "Beginner OSC Workflow",
            "The whole canned workflow: gradient, background, colour, BlurXTerminator and NoiseXTerminator while linear, then the stretch. " +
                "StarXTerminator then takes the stars off so contrast and colour go on the nebula or galaxy alone, and the stars are reduced and put back.",
            listOf(gradient, neutral, balance, blurX, noiseX, stretch, green),
            starless = listOf(curves, saturation), stars = listOf(halos, shrink)),
        Workflow("rc", "RC Astro Cleanup", "Cosmic Clarity Cleanup, with RC Astro",
            "Gradient removal, BlurXTerminator and NoiseXTerminator, stretch, contrast and colour. Stars stay in.",
            listOf(gradient, blurX, noiseX, stretch, green, curves, saturation)),
        Workflow("osc", "Beginner OSC (Cosmic Clarity)", "Beginner OSC Workflow",
            "Gradient removal, neutral background, colour balance, Cosmic Clarity sharpen and denoise while linear, stretch, contrast and colour. Stars stay in.",
            listOf(gradient, neutral, balance, sharpen, denoise, stretch, green, curves, saturation)),
        Workflow("cc", "Cosmic Clarity Cleanup", "Cosmic Clarity Cleanup",
            "Gradient removal, Cosmic Clarity sharpen and denoise, stretch, contrast and colour.",
            listOf(gradient, sharpen, denoise, stretch, green, curves, saturation)),
        Workflow("quick", "Quick finish (no AI)", "Beginner OSC Workflow, without the AI steps",
            "Gradient, background, colour, stretch, contrast and colour. Quickest; needs no GPU or RC Astro.",
            listOf(gradient, neutral, balance, stretch, green, curves, saturation)),
    )

    /** Folder in Final that holds a workflow's starless and stars-only images; the Library leaves it out of the versions. */
    const val PARTS_FOLDER = "Parts"

    fun byId(id: String): Workflow? = all.firstOrNull { it.id == id }

    /**
     * One-click looks for a finished (stretched) picture, like AstroWizard's: each runs SASpro tools
     * on the picture and saves a new one beside it (`<name>_<id>`), with its own step boxes.
     */
    val adjustments: List<Workflow> = listOf(
        Workflow("pop", "Make it pop", "AstroWizard-style look",
            "More contrast (S-curve), local contrast (clarity) and a little more colour.",
            listOf(Step.Tool("Make it pop: contrast", "curves", mapOf("shape" to "s_med", "amount" to 0.5)),
                Step.Tool("Make it pop: clarity", "texture_clarity", mapOf("c_amt" to 0.25, "c_rad" to 3.0)),
                Step.Tool("Make it pop: colour", "satchroma", mapOf("strength" to 1.25), colourOnly = true))),
        Workflow("warmer", "Make it warmer", "AstroWizard-style look",
            "Shifts the colour toward yellow and red (Lab b and a curves), lightly.",
            listOf(Step.Tool("Make it warmer: yellow", "curves", mapOf("mode" to "lab-b", "points_norm" to listOf(listOf(0.0, 0.0), listOf(0.5, 0.525), listOf(1.0, 1.0))), colourOnly = true),
                Step.Tool("Make it warmer: red", "curves", mapOf("mode" to "lab-a", "points_norm" to listOf(listOf(0.0, 0.0), listOf(0.5, 0.51), listOf(1.0, 1.0))), colourOnly = true))),
        Workflow("cooler", "Make it cooler", "AstroWizard-style look",
            "Shifts the colour toward blue (Lab b curve), lightly.",
            listOf(Step.Tool("Make it cooler: blue", "curves", mapOf("mode" to "lab-b", "points_norm" to listOf(listOf(0.0, 0.0), listOf(0.5, 0.475), listOf(1.0, 1.0))), colourOnly = true))),
    )

    /** What a run did: [done] and [skipped] are step labels, the latter with the reason; [extra] are other files kept (starless, stars). */
    class Report(val output: File, val done: List<String>, val skipped: List<String>, val extra: List<File> = emptyList())

    private class Run(val sas: SasPro, val rc: RcAstro?, val header: app.fitsmate.core.FitsHeader, val colour: Boolean, val work: File,
                      val log: (String) -> Unit, val progress: (String) -> Unit) {
        val done = ArrayList<String>(); val skipped = ArrayList<String>(); val temps = ArrayList<File>()
        fun temp() = File(work, "fitsmate_sas_${System.nanoTime()}.fits").also { temps += it }

        /** Where a small picture of the image after each step goes (null: none are kept). */
        var shotDir: File? = null
        val shots = ArrayList<Shot>()
        /** False until the stretch has run: pictures of the linear image are auto-stretched to be seen. */
        var stretched = false

        /** Notes one step: its settings, and a small picture of [file] (the image after it), or why it was skipped. */
        fun shot(label: String, how: String, kind: String, file: File?, note: String? = null) {
            val dir = shotDir
            val pic = if (dir == null || file == null) null else File(dir, "%02d %s.jpg".format(shots.size, label.replace(Regex("[^A-Za-z0-9 ()+&-]"), "").trim()))
                .takeIf { runCatching { dir.mkdirs(); writeThumb(file, it, 640, autoStretch = !stretched) }.isSuccess }
            shots += Shot(label, how, kind, pic, note)
        }

        /** Runs [list] on [input]; returns the last file written ([input] itself when nothing ran). [lane] names the starless/stars half in labels. */
        fun steps(list: List<Step>, input: File, lane: String = ""): File {
            var current = input
            for (s in list) {
                val why = when {
                    s is Step.Tool && s.colourOnly && !colour -> "mono image"
                    s is Step.Tool && s.skipWhen != null && header.string(s.skipWhen)?.trim()?.uppercase() == "T" -> "FitsMate's stacker already did it (${s.skipWhen}=T in the stack)"
                    else -> null
                }
                if (why != null) { skipped += "${s.label}$lane ($why)"; shot(s.label + lane, describe(s), "skipped", null, why); continue }
                when (s) {
                    // One SASpro run per tool, so each step gets its own picture.
                    is Step.Tool -> {
                        val group = listOf(s)
                        val names = s.label + lane
                        progress(names)
                        val stepsFile = File(work, "fitsmate_steps_${System.nanoTime()}.json").also { temps += it }
                        stepsFile.writeText(JSONObject().put("steps", JSONArray(group.map { t -> JSONObject().put("command_id", t.tool).put("preset", JSONObject(t.preset)) })).toString(2))
                        val out = temp()
                        val r = sas.run(listOf("process", "pipeline", "--steps", stepsFile.absolutePath, "-i", current.absolutePath, "-o", out.absolutePath,
                            "--overwrite", "--bit-depth", "32f", "--json"), log = log)
                        if (!r.ok || !out.isFile) throw IOException("SASpro stopped at $names: " + r.error.lines().first())
                        done += names
                        if (s.tool == "stat_stretch") stretched = true
                        shot(names, describe(s), "sas", out)
                        current = out
                    }
                    is Step.Ai -> {
                        progress(s.label + lane)
                        val out = temp()
                        val r = sas.run(s.args + listOf("-i", current.absolutePath, "-o", out.absolutePath), log = log)
                        if (r.exit == 0 && out.isFile) { done += s.label + lane; current = out; shot(s.label + lane, describe(s), "ai", out) }
                        else { val why = aiProblem(r); skipped += "${s.label}$lane ($why)"; shot(s.label + lane, describe(s), "skipped", null, why) }
                    }
                    is Step.Rc -> {
                        current = rcStep(s.product, s.label + lane, s.args, current) ?: current
                    }
                }
            }
            return current
        }

        /** One RC Astro tool on [input]; null (and noted in skipped) when it can't run. */
        fun rcStep(product: String, label: String, args: List<String>, input: File): File? {
            val rc = rc ?: run { skipped += "$label (RC Astro's rc-astro.exe isn't found)"; shot(label, describe(Step.Rc(label, product, args)), "skipped", null, "RC Astro's rc-astro.exe isn't found"); return null }
            progress(label)
            log("RC Astro $label: ${rc.exe.path} $product" + (if (args.isEmpty()) " (RC Astro's own settings)" else " " + args.joinToString(" ")))
            val out = temp()
            val t0 = System.currentTimeMillis()
            val r = rc.run(product, input, out, args)
            log("  exit ${r.exit} after %.1f s".format((System.currentTimeMillis() - t0) / 1000.0))
            val how = describe(Step.Rc(label, product, args))
            if (!r.ok || !out.isFile) {
                val why = if (r.exit == RcAstro.UNLICENSED) "not licensed on this PC: activate it with rc-astro $product --activate" else r.error.lines().first()
                skipped += "$label ($why)"; shot(label, how, "skipped", null, why)
                return null
            }
            done += label
            shot(label, how, "rc", out, "%.0f s".format((System.currentTimeMillis() - t0) / 1000.0))
            return out
        }
    }

    /**
     * Runs [wf] on [input] (a linear stack) with [sas] (and [rc] for RC Astro steps), writing the
     * finished image to [output] (32-bit FITS). Each SASpro tool runs on its own, and with [stepsDir]
     * a small picture of the image after each step is kept there, listed in [STEPS_JSON]. An AI step that can't run (Cosmic Clarity not set up, RC Astro missing or not
     * licensed) is skipped rather than stopping the run; without StarXTerminator, the starless
     * steps run on the whole image.
     */
    fun run(sas: SasPro, wf: Workflow, input: File, output: File, work: File, log: (String) -> Unit, progress: (String) -> Unit = {}, rc: RcAstro? = null,
            stepsDir: File? = null, earlier: List<Shot> = emptyList()): Report {
        val header = input.inputStream().buffered().use { Fits.readHeader(it) }
        val colour = header.naxis >= 3 && header.axis(3) >= 3
        work.mkdirs()
        val r = Run(sas, rc, header, colour, work, log, progress)
        r.shotDir = stepsDir?.also { d -> d.deleteRecursively() }
        try {
            if (earlier.isEmpty()) r.shot("Stack", "the stack as FitsMate made it (linear, shown auto-stretched)", "input", input)
            else {
                // An adjustment of a finished picture: its own steps come first, then the new ones.
                r.stretched = true
                for (e in earlier) {
                    val pic = e.picture?.takeIf { it.isFile && stepsDir != null }?.let { p -> File(stepsDir, p.name).also { stepsDir!!.mkdirs(); p.copyTo(it, overwrite = true) } }
                    r.shots += Shot(e.label, e.how, e.kind, pic, e.note)
                }
                r.shot("Start: ${input.name}", "the finished picture this look starts from", "input", input)
            }
            var current = r.steps(wf.steps, input)
            val extra = ArrayList<File>()
            if (wf.starless != null) {
                val starless = r.rcStep("sxt", "StarXTerminator", emptyList(), current)
                if (starless == null) {
                    current = r.steps(wf.starless, current)
                } else {
                    progress("Stars only (the image minus its starless version)")
                    val stars = r.temp()
                    // Unscreened, so a screen blend of the untouched starless and these stars gives back the image exactly.
                    combine(current, starless, stars, header) { o, sl ->
                        val oc = o.coerceIn(0f, 1f); val sc = sl.coerceIn(0f, 1f)
                        ((oc - sc) / maxOf(1f - sc, 1e-6f)).coerceIn(0f, 1f)
                    }
                    r.shot("Stars only", "the image minus its starless version (unscreened)", "split", stars)
                    val finishedStarless = r.steps(wf.starless, starless, " (starless)")
                    val finishedStars = r.steps(wf.stars, stars, " (stars)")
                    progress("Putting the stars back")
                    val combined = r.temp()
                    combine(finishedStarless, finishedStars, combined, header) { a, b -> 1f - (1f - a.coerceIn(0f, 1f)) * (1f - b.coerceIn(0f, 1f)) }
                    r.done += "Stars put back (screen blend)"
                    r.shot("Stars put back", "screen blend, 1 - (1 - starless)(1 - stars)", "split", combined)
                    current = combined
                    // The halves go in a Parts folder beside the picture, so the Final folder shows one result.
                    val base = output.name.substringBeforeLast('.')
                    val parts = File(output.absoluteFile.parentFile, PARTS_FOLDER).apply { mkdirs() }
                    for ((f, suffix) in listOf(finishedStarless to "_starless", finishedStars to "_stars")) {
                        val keep = File(parts, base + suffix + ".fits")
                        f.copyTo(keep, overwrite = true); extra += keep
                    }
                }
            }
            if (current == input) throw IOException("Nothing was done: every step was skipped (${r.skipped.joinToString("; ")}).")
            output.parentFile?.mkdirs()
            current.copyTo(output, overwrite = true)
            stepsDir?.let { d -> runCatching { d.mkdirs(); File(d, STEPS_JSON).writeText(JSONObject().put("workflow", wf.name).put("steps", JSONArray(r.shots.map { it.json() })).toString(2)) } }
            return Report(output, r.done, r.skipped, extra)
        } finally {
            r.temps.forEach { it.delete() }
        }
    }

    /** One step of a run, for the steps list beside the picture: [kind] is input, sas, rc, ai, split or skipped. */
    class Shot(val label: String, val how: String, val kind: String, val picture: File?, val note: String? = null) {
        fun json(): JSONObject = JSONObject().put("label", label).put("settings", how).put("kind", kind)
            .put("picture", picture?.name ?: JSONObject.NULL).put("note", note ?: JSONObject.NULL)
    }

    /** The file in a steps folder that lists the steps ([Shot]s) in order. */
    const val STEPS_JSON = "steps.json"

    /** The folder (in Final\Parts) with the step pictures of the Final picture [f]. */
    fun stepsFolder(f: File): File = File(File(f.absoluteFile.parentFile, PARTS_FOLDER), f.name.substringBeforeLast('.') + "_steps")

    /** The steps of [f]'s run, read from its steps folder (empty when it has none). */
    fun readSteps(f: File): List<Shot> {
        val dir = stepsFolder(f)
        val j = runCatching { JSONObject(File(dir, STEPS_JSON).readText()) }.getOrNull() ?: return emptyList()
        val a = j.optJSONArray("steps") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Shot(o.optString("label"), o.optString("settings"), o.optString("kind"), o.optString("picture").takeIf { it.isNotEmpty() && it != "null" }?.let { File(dir, it) },
                o.optString("note").takeIf { it.isNotEmpty() && it != "null" })
        }
    }

    /** A small JPG of [fits] (at most [max] pixels across). A linear image is stretched to be seen ([autoStretch]). */
    fun writeThumb(fits: File, jpg: File, max: Int, autoStretch: Boolean) {
        val im = fits.inputStream().buffered(1 shl 16).use { Fits.readImage(it) }
        val step = maxOf(1, (maxOf(im.width, im.height) + max - 1) / max)
        val w = im.width / step; val h = im.height / step
        val planes = im.planes
        val g = planes.getOrElse(1) { planes[0] }; val b = planes.getOrElse(2) { planes[0] }
        // Linked auto-stretch from the luminance: black point a little under the median, median to 0.25.
        var bp = 0f; var scale = 1f; var m = 0.5f
        if (autoStretch) {
            val sample = FloatArray(w * h) { k -> val i = (k / w) * step * im.width + (k % w) * step; (planes[0][i] + g[i] + b[i]).let { if (it.isNaN()) 0f else it / 3f } }
            val sorted = sample.sortedArray()
            val med = sorted[sorted.size / 2]
            val mad = sample.map { kotlin.math.abs(it - med) }.sorted()[sorted.size / 2] * 1.4826f
            bp = maxOf(sorted.first(), med - 2.8f * mad)
            scale = 1f / maxOf(1e-6f, sorted[(sorted.size * 0.9999).toInt().coerceAtMost(sorted.size - 1)] - bp)
            val x = ((med - bp) * scale).coerceIn(1e-6f, 0.999f); val t = 0.25f
            m = (x * (t - 1f)) / (x * (2f * t - 1f) - t)   // MTF midtone that puts the median at t
        }
        fun v(p: Float): Int {
            var x = if (p.isNaN()) 0f else p
            if (autoStretch) { x = ((x - bp) * scale).coerceIn(0f, 1f); x = if (x <= 0f) 0f else ((m - 1f) * x) / ((2f * m - 1f) * x - m) }
            return (x.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        }
        val img = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * step * im.width + x * step
            img.setRGB(x, y, (v(planes[0][i]) shl 16) or (v(g[i]) shl 8) or v(b[i]))
        }
        if (!javax.imageio.ImageIO.write(img, "jpg", jpg)) throw IOException("Couldn't write ${jpg.name}")
    }

    /** Writes [op] of two same-size images, pixel by pixel, keeping [header]'s description cards. */
    private fun combine(a: File, b: File, out: File, header: app.fitsmate.core.FitsHeader, op: (Float, Float) -> Float) {
        val ia = a.inputStream().buffered(1 shl 16).use { Fits.readImage(it) }
        val ib = b.inputStream().buffered(1 shl 16).use { Fits.readImage(it) }
        if (ia.width != ib.width || ia.height != ib.height) throw IOException("The starless and star images aren't the same size.")
        val planes = ia.planes.mapIndexed { c, pa -> val pb = ib.planes.getOrElse(c) { ib.planes[0] }; FloatArray(pa.size) { i -> op(pa[i], pb[i]) } }
        val keep = KEEP.mapNotNull { k -> header.string(k)?.let { v -> k to (v.toDoubleOrNull() ?: "'" + v.take(60).replace("'", "''") + "'") } }
        out.outputStream().buffered().use { app.fitsmate.core.stack.FitsWriter.write(it, ia.width, ia.height, planes, keep) }
    }

    private val KEEP = listOf("OBJECT", "TELESCOP", "INSTRUME", "DATE-OBS", "EXPTIME", "STACKCNT", "FOCALLEN", "XPIXSZ", "FILTER", "PCC", "BKG_SUB",
        "CTYPE1", "CTYPE2", "CRVAL1", "CRVAL2", "CRPIX1", "CRPIX2", "CD1_1", "CD1_2", "CD2_1", "CD2_2", "RA", "DEC")

    private fun aiProblem(r: SasPro.Run): String =
        if (r.output.contains("GPU Acceleration", true) || r.output.contains("No module named 'torch'"))
            "Cosmic Clarity isn't set up: in SASpro, Settings → Preferences → Install/Repair Hardware Acceleration"
        else r.error.lines().first()

    /** Writes a finished (already stretched, 0..1) FITS as a JPG, the same way up as FitsMate's own. */
    fun writeJpg(fits: File, jpg: File) {
        val im = fits.inputStream().buffered(1 shl 16).use { Fits.readImage(it) }
        val img = java.awt.image.BufferedImage(im.width, im.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val planes = im.planes
        val row = IntArray(im.width)
        fun v(p: FloatArray, i: Int): Int = (p[i].let { if (it.isNaN()) 0f else it }.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        for (y in 0 until im.height) {
            for (x in 0 until im.width) {
                val i = y * im.width + x
                val r = v(planes[0], i); val g = v(planes.getOrElse(1) { planes[0] }, i); val b = v(planes.getOrElse(2) { planes[0] }, i)
                row[x] = (r shl 16) or (g shl 8) or b
            }
            img.setRGB(0, y, im.width, 1, row, 0, im.width)
        }
        if (!javax.imageio.ImageIO.write(img, "jpg", jpg)) throw IOException("Couldn't write ${jpg.name}")
    }
}
