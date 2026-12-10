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

    /** A plate solution from SASpro: its linear WCS (no distortion terms) for an image [width] x [height]. */
    class Solved(val wcs: Wcs, val width: Int, val height: Int) {
        val centre: Pair<Double, Double> get() = wcs.sky((width - 1) / 2.0, (height - 1) / 2.0)
        /** Half the diagonal of the field, in degrees. */
        val radius: Double get() = wcs.scaleArcsec * kotlin.math.hypot(width.toDouble(), height.toDouble()) / 2 / 3600
        fun describe(): String = "centre RA %s Dec %s, %.2f\"/px, field %.2f° x %.2f°".format(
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

    /** One of a product's numeric settings, from its own parameter document (`rc-astro <product> --json`). */
    class Param(val name: String, val label: String, val flag: String, val whole: Boolean, val default: Double, val min: Double, val max: Double, val precision: Int) {
        fun format(v: Double): String = if (whole) Math.round(v).toString() else String.format(java.util.Locale.ROOT, "%.${precision.coerceIn(0, 6)}f", v)
    }
    private val schemas = HashMap<String, List<Param>>()

    /** [product]'s numeric settings with their defaults and ranges, as RC Astro describes them (empty if it can't say). */
    fun params(product: String): List<Param> = synchronized(schemas) {
        schemas.getOrPut(product) {
            runCatching {
                val p = ProcessBuilder(listOf(exe.path, "--no-banner", product, "--json")).directory(exe.parentFile).redirectErrorStream(true).start()
                p.outputStream.close()
                val text = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
                p.waitFor(60, TimeUnit.SECONDS)
                val doc = JSONObject(text.substring(text.indexOf('{')))
                val a = doc.optJSONArray("parameters") ?: JSONArray()
                (0 until a.length()).map { a.getJSONObject(it) }.filter { o ->
                    o.has("flag") && !o.optBoolean("guiOnly") && o.optString("type") in setOf("float", "int") && o.has("min") && o.has("max")
                }.map { o -> Param(o.getString("name"), o.optString("label", o.getString("name")), o.getString("flag"), o.optString("type") == "int",
                    o.optDouble("default", 0.0), o.getDouble("min"), o.getDouble("max"), o.optInt("precision", 2)) }
            }.getOrDefault(emptyList())
        }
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
    /**
     * A slider on a step's box: [key] is the preset key it sets (or, with [toPreset], a name of its
     * own that [toPreset] turns into preset entries). [whole] rounds it to a whole number.
     */
    class Knob(val key: String, val label: String, val min: Double, val max: Double, val default: Double, val whole: Boolean = false,
               val toPreset: ((Double) -> Map<String, Any>)? = null) {
        fun json(value: Double): JSONObject = JSONObject().put("key", key).put("label", label).put("min", min).put("max", max).put("value", value).put("whole", whole).put("default", default)
    }

    sealed class Step(val label: String) {
        /** A SASpro `process` tool ([tool] is its command id) with its preset keys, and the sliders ([knobs]) its box shows, at [values]. */
        class Tool(label: String, val tool: String, val preset: Map<String, Any> = emptyMap(), val colourOnly: Boolean = false, val skipWhen: String? = null,
                   val knobs: List<Knob> = emptyList(), val values: Map<String, Double> = emptyMap()) : Step(label) {
            fun value(k: Knob): Double = values[k.key] ?: (if (k.toPreset == null) (preset[k.key] as? Number)?.toDouble() else null) ?: k.default
            /** The preset SASpro gets: [preset] with each slider's value put in. */
            val effective: Map<String, Any> get() = preset + knobs.flatMap { k ->
                val v = value(k)
                (k.toPreset?.invoke(v) ?: mapOf(k.key to (if (k.whole) Math.round(v).toInt() else v))).entries.map { it.key to it.value }
            }
            /** This step with slider values [v] (missing ones keep theirs). */
            fun with(v: Map<String, Double>?): Tool = if (v.isNullOrEmpty()) this else Tool(label, tool, preset, colourOnly, skipWhen, knobs, values + v.filterKeys { k -> knobs.any { it.key == k } })
        }
        /** A SASpro Cosmic Clarity command (`cc sharpen|denoise …`), which needs SASpro's AI (GPU) set up. */
        class Ai(label: String, val args: List<String>) : Step(label)
        /** An RC Astro tool: bxt, nxt (sxt is the star split, [Workflow.starless]). */
        class Rc(label: String, val product: String, val args: List<String> = emptyList()) : Step(label)
        /** FitsMate's own edge crop: trims the noisy, thinly stacked edges (see [EdgeCrop]), then [extra] % more each side. */
        class Crop(label: String, val values: Map<String, Double> = emptyMap()) : Step(label) {
            val knobs get() = cropKnobs
            fun value(k: Knob) = values[k.key] ?: k.default
            fun with(v: Map<String, Double>?): Crop = if (v.isNullOrEmpty()) this else Crop(label, values + v.filterKeys { k -> cropKnobs.any { it.key == k } })
        }
        /** FitsMate's own sky colour fix while linear: lifts the lower colours of the sky to the highest, so the background comes out grey (see [SkyNeutral]). */
        class Neutral(label: String, val values: Map<String, Double> = emptyMap()) : Step(label) {
            fun value(k: Knob) = values[k.key] ?: k.default
            fun with(v: Map<String, Double>?): Neutral = if (v.isNullOrEmpty()) this else Neutral(label, values + v.filterKeys { k -> neutralKnobs.any { it.key == k } })
        }
    }
    val neutralKnobs = listOf(Knob("amount", "Neutral sky (0 = off)", 0.0, 1.0, 1.0))
    const val NEUTRAL_STEP = "Neutral sky"
    val cropKnobs = listOf(Knob("tolerance", "Edge noise allowed (lower crops more)", 1.1, 3.0, 1.5), Knob("extra", "Extra trim each side (%)", 0.0, 10.0, 1.0))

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
        /** How much of the stars go back (1 = all of them), the "Stars put back" box's slider. */
        val starAmount: Double = 1.0,
        /** Slider values for RC Astro steps, by step label (BlurXTerminator, NoiseXTerminator, StarXTerminator): parameter name → value. */
        val rcValues: Map<String, Map<String, Double>> = emptyMap(),
    ) {
        /** This workflow with the sliders set from [o] (step label → slider key → value). */
        fun with(o: Map<String, Map<String, Double>>): Workflow {
            fun List<Step>.set() = map { st -> when (st) { is Step.Tool -> st.with(o[st.label]); is Step.Crop -> st.with(o[st.label]); is Step.Neutral -> st.with(o[st.label]); else -> st } }
            val rcLabels = (steps + starless.orEmpty() + stars).filterIsInstance<Step.Rc>().map { it.label } + "StarXTerminator"
            return Workflow(id, name, basedOn, description, steps.set(), starless?.set(), stars.set(), o[PUT_BACK]?.get("star_amount") ?: starAmount,
                rcValues + o.filterKeys { it in rcLabels })
        }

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
                append("  Stars put back: screen blend, 1 - (1 - starless)(1 - stars x ${"%.2f".format(starAmount)})\n")
            }
        }
    }

    /** One step's settings in words: the SASpro command and its preset, or the RC Astro tool and its options. */
    fun describe(st: Step): String = when (st) {
        is Step.Tool -> "SASpro ${st.tool}" + (if (st.effective.isEmpty()) ", SASpro's own settings" else " " + st.effective.entries.joinToString(", ") { (k, v) -> "$k ${if (v is Double) "%.3g".format(v) else v}" }) +
            (if (st.colourOnly) " (colour only)" else "") + (st.skipWhen?.let { " (skipped when the stack says $it=T: FitsMate already did it)" } ?: "")
        is Step.Ai -> "SASpro " + st.args.joinToString(" ")
        is Step.Rc -> "rc-astro ${st.product}" + (if (st.args.isEmpty()) ", RC Astro's own settings" else " " + st.args.joinToString(" "))
        is Step.Neutral -> "FitsMate neutral sky: the sky's colours evened out before the stretch, amount %.2f".format(st.value(neutralKnobs[0]))
        is Step.Crop -> "FitsMate edge crop: trims edges noisier than %.2fx the middle, then %.1f%% more each side".format(st.value(cropKnobs[0]), st.value(cropKnobs[1]))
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
        "luma_only" to true, "luma_blend" to 0.6, "hdr_compress" to true, "hdr_amount" to 0.35, "hdr_knee" to 0.7),
        knobs = listOf(Knob("target_median", "Brightness (sky median)", 0.04, 0.30, 0.10), Knob("hdr_amount", "Highlight protection", 0.0, 1.0, 0.35),
            Knob("blackpoint_sigma", "Sky darkness (black point, lower = darker)", 1.0, 5.0, 2.5)))
    // One-shot colour cameras leave a green cast; SCNR takes it out.
    private val green = Step.Tool("Remove Green (SCNR)", "remove_green", mapOf("amount" to 0.6), colourOnly = true,
        knobs = listOf(Knob("amount", "Green removed", 0.0, 1.0, 0.6)))
    private val cropEdges = Step.Crop("Crop edges")
    // A colour cast in the sky (teal or navy with a dual-band LP filter, where the sky is mostly OIII)
    // comes from the sky sitting at different levels in R, G and B before the stretch: the stretch then
    // crushes the lowest one to black. Found on David's M 16: red was 0 in the whole sky. Evening the
    // sky out first gives a grey sky and keeps the faint red nebula; David picked it blind over the old one.
    private val skyNeutral = Step.Neutral(NEUTRAL_STEP)
    // Core protection for bright nebulae (M 42, M 8, M 17...): SASpro's WaveScale HDR squeezes the
    // bright large-scale structure so the core keeps its detail instead of going white. Off (0) for
    // other objects; the bright-nebula profile turns it on. Tried on David's M 42 stack: the area
    // above 92% brightness went from 0.32% of the picture to 0.02%.
    const val HDR_STEP = "Core protection (HDR)"
    private val coreHdr = Step.Tool(HDR_STEP, "wavescale_hdr", mapOf("n_scales" to 6, "compression_factor" to 2.0, "mask_gamma" to 3.0, "amount" to 0.0),
        knobs = listOf(Knob("amount", "Core protection (0 = off)", 0.0, 1.0, 0.0), Knob("compression_factor", "How hard the core is squeezed", 0.5, 4.0, 2.0)))
    private val curves = Step.Tool("Curves", "curves", mapOf("shape" to "s_mild", "amount" to 0.4), knobs = listOf(Knob("amount", "Contrast", 0.0, 1.0, 0.4)))
    private val saturation = Step.Tool("Saturation", "satchroma", mapOf("strength" to 1.8), colourOnly = true, knobs = listOf(Knob("strength", "Colour", 0.5, 3.0, 1.8)))
    // Star reduction on the stars-only image before they go back: halos trimmed, then the faint
    // wings dropped and the stars dimmed a little, so they come back smaller.
    private val halos = Step.Tool("Star reduction: halos", "halo_b_gon", mapOf("reduction" to 1), knobs = listOf(Knob("reduction", "Halo reduction (0 to 3)", 0.0, 3.0, 1.0, whole = true)))
    private val shrink = Step.Tool("Star reduction: smaller, dimmer", "levels", mapOf("black" to 0.04, "mid" to 0.6, "white" to 1.0, "channel" to "L"),
        knobs = listOf(Knob("black", "Star size (higher = smaller)", 0.0, 0.2, 0.04), Knob("mid", "Star brightness (higher = dimmer)", 0.3, 0.85, 0.6)))

    /** The label of the step that puts the stars back, as the sliders' settings name it. */
    const val PUT_BACK = "Stars put back"
    val starAmountKnob = Knob("star_amount", "Star amount", 0.0, 1.5, 1.0)

    val all: List<Workflow> = listOf(
        Workflow("osc_rc", "Beginner OSC with RC Astro", "Beginner OSC Workflow",
            "The whole canned workflow: gradient, background, colour, BlurXTerminator and NoiseXTerminator while linear, then the stretch. " +
                "StarXTerminator then takes the stars off so contrast and colour go on the nebula or galaxy alone, and the stars are reduced and put back.",
            listOf(cropEdges, gradient, neutral, balance, blurX, noiseX, skyNeutral, stretch, green),
            starless = listOf(coreHdr, curves, saturation), stars = listOf(halos, shrink)),
        Workflow("rc", "RC Astro Cleanup", "Cosmic Clarity Cleanup, with RC Astro",
            "Gradient removal, BlurXTerminator and NoiseXTerminator, stretch, contrast and colour. Stars stay in.",
            listOf(cropEdges, gradient, blurX, noiseX, skyNeutral, stretch, green, coreHdr, curves, saturation)),
        Workflow("osc", "Beginner OSC (Cosmic Clarity)", "Beginner OSC Workflow",
            "Gradient removal, neutral background, colour balance, Cosmic Clarity sharpen and denoise while linear, stretch, contrast and colour. Stars stay in.",
            listOf(cropEdges, gradient, neutral, balance, sharpen, denoise, skyNeutral, stretch, green, coreHdr, curves, saturation)),
        Workflow("cc", "Cosmic Clarity Cleanup", "Cosmic Clarity Cleanup",
            "Gradient removal, Cosmic Clarity sharpen and denoise, stretch, contrast and colour.",
            listOf(cropEdges, gradient, sharpen, denoise, skyNeutral, stretch, green, coreHdr, curves, saturation)),
        Workflow("quick", "Quick finish (no AI)", "Beginner OSC Workflow, without the AI steps",
            "Gradient, background, colour, stretch, contrast and colour. Quickest; needs no GPU or RC Astro.",
            listOf(cropEdges, gradient, neutral, balance, skyNeutral, stretch, green, coreHdr, curves, saturation)),
    )

    /** Folder in Final that holds a workflow's starless and stars-only images; the Library leaves it out of the versions. */
    const val PARTS_FOLDER = "Parts"

    fun byId(id: String): Workflow? = all.firstOrNull { it.id == id }

    /**
     * One-click looks for a finished (stretched) picture, like AstroWizard's: each runs SASpro tools
     * on the picture and saves a new one beside it (`<name>_<id>`), with its own step boxes.
     */
    /**
     * The kind of object a picture is of, which picks its starting slider values: galaxies are alike
     * (broadband, UV/IR cut), emission nebulae through a dual-band filter are alike, and so on.
     */
    class Profile(val key: String, val label: String, val why: String)

    /** Slider values that differ from the workflow's own, per [Profile.key]: step label → slider → value. */
    val profileDefaults: Map<String, Map<String, Map<String, Double>>> = mapOf(
        // Bright cores: protect highlights more, a little less colour push.
        "galaxy" to mapOf("Statistical Stretch" to mapOf("hdr_amount" to 0.5, "target_median" to 0.10), "Saturation" to mapOf("strength" to 1.5)),
        "nebula" to emptyMap(),
        // Bright-cored nebulae (M 42, M 8, M 17, M 20...): core protection on, highlights eased in the
        // stretch, and gentler contrast and colour, which otherwise push the core to white.
        "nebula-bright" to mapOf(HDR_STEP to mapOf("amount" to 1.0), "Statistical Stretch" to mapOf("hdr_amount" to 0.55), "Remove Green (SCNR)" to mapOf("amount" to 0.4),
            "Curves" to mapOf("amount" to 0.3), "Saturation" to mapOf("strength" to 1.5)),
        // Dual-band (Ha + OIII): strong colour, more green to take out.
        "nebula-dualband" to mapOf("Remove Green (SCNR)" to mapOf("amount" to 0.8), "Saturation" to mapOf("strength" to 2.0)),
        "reflection" to mapOf("Saturation" to mapOf("strength" to 1.8), "Statistical Stretch" to mapOf("target_median" to 0.12)),
        // The stars are the subject: no star reduction, all of them back.
        "cluster" to mapOf("Star reduction: halos" to mapOf("reduction" to 0.0), "Star reduction: smaller, dimmer" to mapOf("black" to 0.0, "mid" to 0.5),
            "Saturation" to mapOf("strength" to 1.5)),
        "other" to emptyMap(),
    )
    val profileLabels = mapOf("galaxy" to "Galaxy", "nebula" to "Nebula (broadband)", "nebula-dualband" to "Nebula (dual-band filter)", "nebula-bright" to "Bright nebula (core protected)",
        "reflection" to "Reflection nebula", "cluster" to "Star cluster", "other" to "Other")

    /**
     * Nebulae whose core is far brighter than the rest, which a normal stretch burns to white: the
     * Orion Nebula and its neighbour, the Lagoon, Omega, Trifid, Eagle, Carina, Tarantula and the
     * Running Man. Matched on the catalogue entry's names, so "M 42" and "NGC 1976" both count.
     */
    private val brightNebulae = setOf("M42", "M43", "M8", "M17", "M20", "M16", "NGC1976", "NGC1982", "NGC6523", "NGC6618", "NGC6514", "NGC6611",
        "NGC3372", "NGC2070", "NGC1977", "NGC6357", "NGC6334", "NGC2024")
    fun isBrightNebula(o: app.fitsmate.core.sky.DeepSky.Obj): Boolean =
        (listOfNotNull(o.id, o.messier?.let { "M$it" })).any { it.replace(" ", "").uppercase() in brightNebulae }

    /** The profile for [objectName] (from the catalogue's type) shot through [filter] (the FITS FILTER card, or the file name). */
    fun profileFor(objectName: String?, filter: String?): Profile {
        val o = objectName?.let { app.fitsmate.core.sky.DeepSky.find(it) }
        val dual = filter != null && Regex("(?i)(^|[^a-z])(lp|duo|dual|enhance|l-?ext|ha|oiii|nbz|alp)([^a-z]|$)").containsMatchIn(filter)
        val (key, what) = when (o?.type) {
            "G", "GPair", "GTrpl", "GGroup" -> "galaxy" to "a galaxy"
            "RfN" -> "reflection" to "a reflection nebula"
            "OCl", "GCl", "*Ass" -> "cluster" to "a star cluster"
            "Neb", "HII", "EmN", "SNR", "PN", "Cl+N", "DrkN" -> when {
                isBrightNebula(o) -> "nebula-bright" to "a bright-cored nebula"
                dual -> "nebula-dualband" to "a nebula"
                else -> "nebula" to "a nebula"
            }
            else -> "other" to null
        }
        val why = if (o == null) "${objectName ?: "This object"} isn't in FitsMate's catalogue" else "${o.describe()} is $what" +
            (if (key == "nebula-bright") ", so its core is protected from burning out" else if (key.startsWith("nebula")) (if (dual) ", through a dual-band filter ($filter)" else ", broadband") else "")
        return Profile(key, profileLabels[key] ?: key, why)
    }

    /** A colour shift slider: moves a Lab curve's middle by the value (x [sign]). */
    private fun shift(label: String, default: Double, sign: Double = 1.0) = Knob("shift", label, 0.0, 0.1, default) { v ->
        mapOf("points_norm" to listOf(listOf(0.0, 0.0), listOf(0.5, 0.5 + sign * v), listOf(1.0, 1.0)))
    }

    val adjustments: List<Workflow> = listOf(
        Workflow("pop", "Make it pop", "AstroWizard-style look",
            "More contrast (S-curve), local contrast (clarity) and a little more colour.",
            listOf(Step.Tool("Make it pop: contrast", "curves", mapOf("shape" to "s_med", "amount" to 0.5), knobs = listOf(Knob("amount", "Contrast", 0.0, 1.0, 0.5))),
                Step.Tool("Make it pop: clarity", "texture_clarity", mapOf("c_amt" to 0.25, "c_rad" to 3.0), knobs = listOf(Knob("c_amt", "Clarity (local contrast)", 0.0, 0.8, 0.25))),
                Step.Tool("Make it pop: colour", "satchroma", mapOf("strength" to 1.25), colourOnly = true, knobs = listOf(Knob("strength", "Colour", 0.5, 2.5, 1.25))))),
        Workflow("warmer", "Make it warmer", "AstroWizard-style look",
            "Shifts the colour toward yellow and red (Lab b and a curves), lightly.",
            listOf(Step.Tool("Make it warmer: yellow", "curves", mapOf("mode" to "lab-b"), colourOnly = true, knobs = listOf(shift("Warmth (yellow)", 0.025))),
                Step.Tool("Make it warmer: red", "curves", mapOf("mode" to "lab-a"), colourOnly = true, knobs = listOf(shift("Red", 0.01))))),
        Workflow("cooler", "Make it cooler", "AstroWizard-style look",
            "Shifts the colour toward blue (Lab b curve), lightly.",
            listOf(Step.Tool("Make it cooler: blue", "curves", mapOf("mode" to "lab-b"), colourOnly = true, knobs = listOf(shift("Coolness (blue)", 0.025, sign = -1.0))))),
    )

    /** What a run did: [done] and [skipped] are step labels, the latter with the reason; [extra] are other files kept (starless, stars). */
    class Report(val output: File, val done: List<String>, val skipped: List<String>, val extra: List<File> = emptyList(), val grade: app.fitsmate.core.ResultGrade.Grade? = null)

    private class Run(val sas: SasPro, val rc: RcAstro?, val header: app.fitsmate.core.FitsHeader, val colour: Boolean, val work: File,
                      val log: (String) -> Unit, val progress: (String) -> Unit, val rcValues: Map<String, Map<String, Double>> = emptyMap()) {
        val done = ArrayList<String>(); val skipped = ArrayList<String>(); val temps = ArrayList<File>()
        fun temp() = File(work, "fitsmate_sas_${System.nanoTime()}.fits").also { temps += it }

        /** Where a small picture of the image after each step goes (null: none are kept). */
        var shotDir: File? = null
        val shots = ArrayList<Shot>()
        /** For a progress bar: how many steps this run has ([total]) and the shots before its first one ([base]). */
        var total = 0
        var base = 0
        var onCount: (Int, Int) -> Unit = { _, _ -> }
        /** False until the stretch has run: pictures of the linear image are auto-stretched to be seen. */
        var stretched = false

        /** Notes one step: its settings, and a small picture of [file] (the image after it), or why it was skipped. */
        fun shot(label: String, how: String, kind: String, file: File?, note: String? = null, step: Step? = null, knobs: JSONArray? = null) {
            val dir = shotDir
            val pic = if (dir == null || file == null) null else File(dir, "%02d %s.jpg".format(shots.size, label.replace(Regex("[^A-Za-z0-9 ()+&-]"), "").trim()))
                .takeIf { runCatching { dir.mkdirs(); writeThumb(file, it, 640, autoStretch = !stretched) }.isSuccess }
            val k = knobs ?: (step as? Step.Tool)?.takeIf { it.knobs.isNotEmpty() }?.let { t -> JSONArray(t.knobs.map { it.json(t.value(it)) }) }
            shots += Shot(label, how, kind, pic, note, if (k != null) step?.label ?: label else null, k)
            if (shots.size > base) onCount(minOf(shots.size - base, total), total)
        }

        // ---- Re-running from a changed slider: each step's output is kept in [cacheDir], with
        // what made it. On a re-run, steps before the first change reuse their output.
        var cacheDir: File? = null
        private var old: Map<String, String> = emptyMap()
        val index = LinkedHashMap<String, String>()
        /** True once a step has made new output: every step after it runs again. */
        var changed = false
        private var count = 0
        var reused = 0

        fun openCache(dir: File?, input: File) {
            cacheDir = dir ?: return
            old = runCatching { JSONObject(File(dir, "index.json").readText()).let { j -> j.keySet().associateWith { j.getString(it) } } }.getOrDefault(emptyMap())
            // Another start file (or the same one changed) means nothing kept can be used.
            val from = "${input.absolutePath}|${input.length()}|${input.lastModified()}"
            if (old["input"] != from) changed = true
            index["input"] = from
        }
        fun closeCache() { cacheDir?.let { d -> runCatching { File(d, "index.json").writeText(JSONObject(index as Map<*, *>).toString(1)) } } }

        /**
         * The output of the step named [label] with settings [sig]: the kept one when nothing before
         * it changed and its settings are the same, else [make]'s (kept for next time). Null when [make] gives none (skipped).
         */
        fun cached(label: String, sig: String, make: () -> File?): Pair<File?, Boolean> {
            val key = "%02d".format(count++)
            val dir = cacheDir
            val kept = dir?.let { File(it, "$key.fits") }
            if (!changed && kept != null && kept.isFile && old[key] == "$label|$sig") { index[key] = "$label|$sig"; reused++; return kept to true }
            val out = make() ?: return null to false
            changed = true
            if (kept == null) return out to false
            runCatching { kept.parentFile.mkdirs(); out.copyTo(kept, overwrite = true); index[key] = "$label|$sig" }
            return out to false
        }

        /** Runs [list] on [input]; returns the last file written ([input] itself when nothing ran). [lane] names the starless/stars half in labels. */
        fun steps(list: List<Step>, input: File, lane: String = ""): File {
            var current = input
            for (s in list) {
                val why = when {
                    s is Step.Tool && s.colourOnly && !colour -> "mono image"
                    s is Step.Tool && s.skipWhen != null && header.string(s.skipWhen)?.trim()?.uppercase() == "T" -> "FitsMate's stacker already did it (${s.skipWhen}=T in the stack)"
                    s is Step.Tool && s.tool == "wavescale_hdr" && s.knobs.any { it.key == "amount" && s.value(it) <= 0.0 } -> "off for this object; raise Core protection to use it"
                    else -> null
                }
                if (why != null) {
                    skipped += "${s.label}$lane ($why)"
                    // A step that is only switched off keeps its sliders, so it can be switched on from its box.
                    shot(s.label + lane, describe(s), "skipped", null, why, if (s is Step.Tool && s.tool == "wavescale_hdr") s else null); continue
                }
                when (s) {
                    // One SASpro run per tool, so each step gets its own picture.
                    is Step.Tool -> {
                        val names = s.label + lane
                        val from = current
                        val (out, kept) = cached(names, describe(s)) {
                            progress(names)
                            val stepsFile = File(work, "fitsmate_steps_${System.nanoTime()}.json").also { temps += it }
                            stepsFile.writeText(JSONObject().put("steps", JSONArray(listOf(JSONObject().put("command_id", s.tool).put("preset", JSONObject(s.effective))))).toString(2))
                            val o = temp()
                            val r = sas.run(listOf("process", "pipeline", "--steps", stepsFile.absolutePath, "-i", from.absolutePath, "-o", o.absolutePath,
                                "--overwrite", "--bit-depth", "32f", "--json"), log = log)
                            if (!r.ok || !o.isFile) throw IOException("SASpro stopped at $names: " + r.error.lines().first())
                            o
                        }
                        done += names
                        if (s.tool == "stat_stretch") stretched = true
                        shot(names, describe(s), "sas", out, if (kept) "kept from the last run" else null, s)
                        current = out!!
                    }
                    is Step.Ai -> {
                        var why: String? = null
                        val from = current
                        val (out, kept) = cached(s.label + lane, describe(s)) {
                            progress(s.label + lane)
                            val o = temp()
                            val r = sas.run(s.args + listOf("-i", from.absolutePath, "-o", o.absolutePath), log = log)
                            if (r.exit == 0 && o.isFile) o else { why = aiProblem(r); null }
                        }
                        if (out != null) { done += s.label + lane; current = out; shot(s.label + lane, describe(s), "ai", out, if (kept) "kept from the last run" else null) }
                        else { skipped += "${s.label}$lane ($why)"; shot(s.label + lane, describe(s), "skipped", null, why) }
                    }
                    is Step.Rc -> {
                        current = rcStep(s.product, s.label + lane, s.args, current, s.label) ?: current
                    }
                    is Step.Neutral -> {
                        val from = current
                        val amount = s.value(neutralKnobs[0])
                        val knobs = JSONArray(neutralKnobs.map { it.json(amount) })
                        if (amount <= 0.0) { shot(s.label + lane, describe(s), "skipped", null, "off", knobs = knobs); continue }
                        var what = ""
                        val (out, kept) = cached(s.label + lane, describe(s)) {
                            progress(s.label)
                            val o = temp()
                            what = SkyNeutral.apply(from, o, amount); log("Neutral sky: $what"); o
                        }
                        done += s.label
                        shot(s.label + lane, describe(s), "split", out, if (kept) "kept from the last run" else what, knobs = knobs)
                        current = out!!
                    }
                    is Step.Crop -> {
                        val from = current
                        var what = ""
                        var box: EdgeCrop.Result? = null
                        val (out, kept) = cached(s.label + lane, describe(s)) {
                            progress(s.label)
                            val o = temp()
                            val c = EdgeCrop.crop(from, o, s.value(cropKnobs[0]), s.value(cropKnobs[1]) / 100.0)
                            box = c; what = c.describe(); log("Edge crop: $what"); o
                        }
                        done += s.label
                        val knobs = JSONArray(cropKnobs.map { it.json(s.value(it)) })
                        shot(s.label + lane, describe(s), "split", out, if (kept) "kept from the last run" else what, knobs = knobs)
                        // Its picture: the whole stack with the kept part outlined in yellow, so the cut can be seen.
                        val c = box ?: runCatching { out!!.inputStream().buffered().use { Fits.readHeader(it) } }.getOrNull()?.let { hdr ->
                            val full = from.inputStream().buffered().use { Fits.readHeader(it) }
                            EdgeCrop.Result(hdr.int("FMCROPX") ?: 0, hdr.int("FMCROPY") ?: 0, hdr.axis(1), hdr.axis(2), full.axis(1), full.axis(2))
                        }
                        val pic = shots.last().picture
                        if (c != null && pic != null) runCatching { EdgeCrop.drawBox(from, pic, c, !stretched) }
                        current = out!!
                    }
                }
            }
            return current
        }

        /** One RC Astro tool on [input]; null (and noted in skipped) when it can't run. */
        fun rcStep(product: String, label: String, baseArgs: List<String>, input: File, step: String = label): File? {
            // RC Astro's own settings as sliders: its parameter list, at the values set (else its defaults).
            val params = rc?.params(product).orEmpty()
            val set = rcValues[step].orEmpty()
            val args = baseArgs + rcArgs(params, set)
            val knobs = params.takeIf { it.isNotEmpty() }?.let { ps -> JSONArray(ps.map { p -> Knob(p.name, p.label, p.min, p.max, p.default, p.whole).json(set[p.name] ?: p.default) }) }
            // A step RC Astro refused keeps its sliders, so the setting that broke it can be put right and re-run.
            fun shot(label: String, how: String, kind: String, file: File?, note: String? = null) = this.shot(label, how, kind, file, note, knobs = knobs)
            val rc = rc ?: run { skipped += "$label (RC Astro's rc-astro.exe isn't found)"; shot(label, describe(Step.Rc(label, product, args)), "skipped", null, "RC Astro's rc-astro.exe isn't found"); return null }
            // RC Astro is the slow part: reuse its last output when nothing before it changed.
            if (!changed && cacheDir != null) {
                val (keptOut, kept) = cached(label, describe(Step.Rc(label, product, args))) { null }
                if (kept && keptOut != null) { done += label; shot(label, describe(Step.Rc(label, product, args)), "rc", keptOut, "kept from the last run"); return keptOut }
                count--   // not kept: the real run below takes this step's place
            }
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
            if (cacheDir != null) cached(label, how) { out }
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
            stepsDir: File? = null, earlier: List<Shot> = emptyList(), cacheDir: File? = null, about: Map<String, String> = emptyMap(),
            /** Steps done and the number of steps, after each step (for a progress bar). */
            count: (Int, Int) -> Unit = { _, _ -> }): Report {
        val header = input.inputStream().buffered().use { Fits.readHeader(it) }
        val colour = header.naxis >= 3 && header.axis(3) >= 3
        work.mkdirs()
        val r = Run(sas, rc, header, colour, work, log, progress, wf.rcValues)
        r.shotDir = stepsDir?.also { d -> d.deleteRecursively() }
        r.openCache(cacheDir, input)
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
            r.total = wf.steps.size + (wf.starless?.let { it.size + wf.stars.size + 3 } ?: 0)
            r.base = r.shots.size
            r.onCount = count
            count(0, r.total)
            var current = r.steps(wf.steps, input)
            val extra = ArrayList<File>()
            if (wf.starless != null) {
                val starless = r.rcStep("sxt", "StarXTerminator", emptyList(), current)
                if (starless == null) {
                    current = r.steps(wf.starless, current)
                } else {
                    val whole = current
                    val stars = r.cached("Stars only", "unscreened") {
                        progress("Stars only (the image minus its starless version)")
                        // Unscreened, so a screen blend of the untouched starless and these stars gives back the image exactly.
                        r.temp().also { o -> combine(whole, starless, o, header) { a, sl ->
                            val oc = a.coerceIn(0f, 1f); val sc = sl.coerceIn(0f, 1f)
                            ((oc - sc) / maxOf(1f - sc, 1e-6f)).coerceIn(0f, 1f)
                        } }
                    }.first!!
                    r.shot("Stars only", "the image minus its starless version (unscreened)", "split", stars)
                    val finishedStarless = r.steps(wf.starless, starless, " (starless)")
                    val finishedStars = r.steps(wf.stars, stars, " (stars)")
                    val amount = wf.starAmount.toFloat()
                    val how = "screen blend, 1 - (1 - starless)(1 - stars x ${"%.2f".format(amount)})"
                    val combined = r.cached(PUT_BACK, how) {
                        progress("Putting the stars back")
                        r.temp().also { o -> combine(finishedStarless, finishedStars, o, header) { a, b -> 1f - (1f - a.coerceIn(0f, 1f)) * (1f - (b * amount).coerceIn(0f, 1f)) } }
                    }.first!!
                    r.done += "Stars put back (screen blend)"
                    r.shot(PUT_BACK, how, "split", combined, knobs = JSONArray(listOf(starAmountKnob.json(wf.starAmount))))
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
            r.closeCache()
            if (r.reused > 0) log("Kept from the last run: ${r.reused} step(s) before the first change.")
            // FitsMate's own look at the result: colour cast, burnt core, sky, grain.
            val grade = runCatching { gradeOf(output) }.getOrNull()
            grade?.let { g -> log(""); g.lines().forEach(log) }
            stepsDir?.let { d -> runCatching { d.mkdirs(); File(d, STEPS_JSON).writeText(JSONObject(about).put("workflow", wf.name).put("workflowId", wf.id).put("input", input.absolutePath)
                .put("steps", JSONArray(r.shots.map { it.json() })).put("grade", grade?.let(::gradeJson) ?: JSONObject.NULL).toString(2)) } }
            return Report(output, r.done, r.skipped, extra, grade)
        } finally {
            r.temps.forEach { it.delete() }
        }
    }

    /** One step of a run, for the steps list beside the picture: [kind] is input, sas, rc, ai, split or skipped. */
    class Shot(val label: String, val how: String, val kind: String, val picture: File?, val note: String? = null,
               /** The step whose sliders these are (its label, without the starless/stars note), and the sliders at their values. */
               val step: String? = null, val knobs: JSONArray? = null) {
        fun json(): JSONObject = JSONObject().put("label", label).put("settings", how).put("kind", kind)
            .put("picture", picture?.name ?: JSONObject.NULL).put("note", note ?: JSONObject.NULL)
            .put("step", step ?: JSONObject.NULL).put("knobs", knobs ?: JSONArray())
        /** The sliders as (key, label, min, max, value, whole). */
        val sliders: List<Slider> get() = (0 until (knobs?.length() ?: 0)).map { knobs!!.getJSONObject(it) }.map {
            val k = it.optString("key")
            // A workflow you built carries each slider's help with it; FitsMate's own look it up by step.
            Slider(k, it.optString("label"), it.optDouble("min"), it.optDouble("max"), it.optDouble("value"), it.optBoolean("whole"), it.optDouble("default", it.optDouble("value")),
                it.optString("help").takeIf { h -> h.isNotEmpty() } ?: sliderHelp(step ?: label, k), if (it.has("advanced")) it.optBoolean("advanced") else sliderAdvanced(step ?: label, k))
        }
    }
    class Slider(val key: String, val label: String, val min: Double, val max: Double, val value: Double, val whole: Boolean, val default: Double,
                 /** What the slider does, in plain words, and whether it is a fine-tuning one kept under "More settings". */
                 val help: String? = null, val advanced: Boolean = false) {
        /** AstroWizard-style Light / Standard / Heavy for RC Astro: the tool's own default x [factor] (0.6, 1, 1.4); settings that default to 0 (automatic) stay. */
        fun level(factor: Double): Double = if (whole || default == 0.0) default else (default * factor).coerceIn(min, max)
    }
    /** What a slider does and which way to move it, for the step [step] (its label) and slider [key]. */
    fun sliderHelp(step: String, key: String): String? {
        val s = step.lowercase()
        return when {
            s.startsWith("neutral sky") -> "Evens out the colour of the sky before the stretch, so it comes out grey instead of teal, navy or brown, and faint red nebula isn't lost. 1 is fully grey, 0 switches it off."
            s.startsWith("core protection") && key == "amount" -> "Keeps a bright core (M 42, M 8) from burning out to white by squeezing its brightest large shapes, so the detail inside shows. 0 switches it off; 1 is full strength. On by itself for bright nebulae."
            key == "compression_factor" -> "How hard the bright core is squeezed. Higher shows more inside the core but can look flat or grey; lower keeps more punch."
            key == "tolerance" -> "How much noisier than the middle an edge may be before it is cut off. Lower trims more of the ragged stacking edges; higher keeps more of the picture."
            key == "extra" -> "A little more cut off every side after the automatic trim, in percent of the picture."
            key == "target_median" -> "How bright the sky background ends up. Higher shows more faint nebula but also more noise; lower keeps the sky dark."
            key == "hdr_amount" -> "Holds back the brightest parts (a galaxy core, the middle of a nebula) so they don't burn out to white. Higher protects more but looks flatter."
            key == "blackpoint_sigma" -> "Where black starts. Lower makes the sky darker and punchier but can lose faint wisps; higher keeps them but looks greyer."
            key == "amount" && "green" in s -> "Takes out the green cast colour cameras give. 1 removes it all; too high can tint the picture magenta."
            key == "amount" -> "S-curve contrast: darker darks and brighter brights. Higher is punchier but can hide faint detail."
            key == "strength" -> "Colour saturation. 1 is unchanged; higher is more colourful, and too high looks garish and shows colour noise."
            key == "c_amt" -> "Local contrast that brings out structure. Too high gives dark rims and grain."
            key == "shift" -> "How far the colour moves. Small values (0.01 to 0.03) are usually enough."
            key == "reduction" -> "Shrinks the glow round bright stars. 0 is off, 3 is strongest."
            key == "black" -> "Makes stars smaller by trimming their faint edges. Higher means smaller stars; too high leaves hard-edged dots."
            key == "mid" -> "Dims the stars. Higher means dimmer stars, so the nebula or galaxy stands out more."
            key == "star_amount" -> "How much of the stars go back in. 1 is all of them, 0.5 is half as bright, 0 leaves the picture starless."
            key == "ss" -> "Tightens the stars: higher makes them smaller and rounder."
            key == "ash" -> "Star halos: below 0 shrinks the glow round stars, above 0 keeps more of it."
            key == "nsd" -> "The blur size BlurX corrects, in pixels. 0 lets BlurX measure it itself, which is best almost always."
            key == "sn" -> "Sharpens the nebula or galaxy detail. Higher is crisper; too high looks crunchy."
            key == "dn" -> "Main noise reduction. Higher is smoother; too high looks plastic and loses fine detail."
            key == "dc" -> "Colour noise (the coloured speckles in the sky). Usually safe to keep high."
            key == "di" -> "Noise reduction on brightness grain only."
            key == "it" -> "How many passes NoiseX makes. More is smoother and slower."
            key == "overlap" -> "How much the tiles the tool works on overlap. Leave it as it is."
            key in setOf("dhf", "dlf", "dihf", "dilf", "dchf", "dclf") -> "Fine control of fine-grain (HF) or blotchy (LF) noise. Leave it unless the main Denoise isn't enough."
            key == "fs" -> "Where fine grain ends and blotchy noise starts, for the HF/LF settings. Leave it as it is."
            else -> null
        }
    }
    /**
     * The rc-astro flags for the sliders set away from their defaults. NoiseXTerminator refuses two
     * options that cover the same noise (Denoise and Denoise Color both cover colour noise), so when
     * any of its finer ones is set, each of the four bands (fine/blotchy x brightness/colour) gets its
     * own value (the finest setting that covers it wins) and only the four single-band options go.
     */
    fun rcArgs(params: List<RcAstro.Param>, set: Map<String, Double>): List<String> {
        val byName = params.associateBy { it.name }
        fun changed(n: String) = byName[n]?.let { p -> set[n]?.let { kotlin.math.abs(it - p.default) > 1e-9 } } == true
        val bands = mapOf("dihf" to listOf("dn", "di", "dhf"), "dilf" to listOf("dn", "di", "dlf"), "dchf" to listOf("dn", "dc", "dhf"), "dclf" to listOf("dn", "dc", "dlf"))
        val finer = listOf("di", "dc", "dhf", "dlf", "dihf", "dilf", "dchf", "dclf")
        val split = bands.keys.all { it in byName } && finer.any { changed(it) }
        return params.flatMap { p ->
            when {
                split && p.name == "dn" || split && p.name in finer && p.name !in bands -> emptyList()
                split && p.name in bands -> {
                    val v = (listOf(p.name) + bands.getValue(p.name).reversed()).firstOrNull { changed(it) }?.let { set.getValue(it) } ?: p.default
                    if (kotlin.math.abs(v - p.default) > 1e-9) listOf(p.flag, p.format(v)) else emptyList()
                }
                changed(p.name) -> listOf(p.flag, p.format(set.getValue(p.name)))
                else -> emptyList()
            }
        }
    }
    /** RC Astro's fine-tuning sliders, kept under "More settings" so the main ones stand out. */
    fun sliderAdvanced(step: String, key: String) = key in setOf("overlap", "di", "dc", "dhf", "dlf", "dihf", "dilf", "dchf", "dclf", "fs", "it", "nsd")
    /** Light, Standard and Heavy for an RC Astro box, as multiples of its own defaults. */
    val LEVELS = listOf("Light" to 0.6, "Standard" to 1.0, "Heavy" to 1.4)

    /** What a steps folder says about its run: the workflow (or look) id and the file it started from. */
    class StepsMeta(val workflowId: String, val workflowName: String, val input: File, val profile: String?, val profileWhy: String?, val objectName: String?)
    fun readMeta(f: File): StepsMeta? {
        val j = runCatching { JSONObject(File(stepsFolder(f), STEPS_JSON).readText()) }.getOrNull() ?: return null
        val id = j.optString("workflowId").takeIf { it.isNotEmpty() } ?: return null
        val input = j.optString("input").takeIf { it.isNotEmpty() }?.let(::File) ?: return null
        fun opt(k: String) = j.optString(k).takeIf { it.isNotEmpty() }
        return StepsMeta(id, j.optString("workflow"), input, opt("profile"), opt("profileWhy"), opt("object"))
    }
    /** FitsMate's grade of a finished picture ([fits], stretched, 0..1). */
    fun gradeOf(fits: File): app.fitsmate.core.ResultGrade.Grade {
        val im = fits.inputStream().buffered(1 shl 16).use { Fits.readImage(it) }
        return app.fitsmate.core.ResultGrade.grade(im.planes, im.width, im.height)
    }
    fun gradeJson(g: app.fitsmate.core.ResultGrade.Grade): JSONObject = JSONObject().put("level", g.level.name.lowercase()).put("label", g.level.label)
        .put("issues", JSONArray(g.issues.map { JSONObject().put("key", it.key).put("level", it.level.name.lowercase()).put("text", it.text) }))
        .put("measures", JSONObject(g.measures))

    /** What the steps file of [f]'s result says: FitsMate's grade, and the grade the person gave it (good, ok, poor). */
    fun readGrade(f: File): JSONObject? = runCatching { JSONObject(File(stepsFolder(f), STEPS_JSON).readText()).optJSONObject("grade") }.getOrNull()
    fun readRating(f: File): String? = runCatching { JSONObject(File(stepsFolder(f), STEPS_JSON).readText()).optString("rating").takeIf { it.isNotEmpty() } }.getOrNull()
    /** Grades [f]'s result now (an older result, made before FitsMate graded) and keeps it in its steps file. */
    fun gradeNow(f: File): JSONObject? {
        val file = File(stepsFolder(f), STEPS_JSON)
        val j = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return null
        j.optJSONObject("grade")?.let { return it }
        val g = runCatching { gradeJson(gradeOf(f)) }.getOrNull() ?: return null
        runCatching { file.writeText(j.put("grade", g).toString(2)) }
        return g
    }
    fun writeRating(f: File, rating: String) {
        val file = File(stepsFolder(f), STEPS_JSON)
        val j = JSONObject(file.readText())
        file.writeText(j.put("rating", rating).put("ratedAt", java.time.Instant.now().toString()).toString(2))
    }

    /** One version in Training mode: what it changes, as slider overrides (step label → slider → value). */
    class Variant(val name: String, val about: String, val overrides: Map<String, Map<String, Double>>)

    /**
     * Training mode's versions of [wf] (its sliders as they stand: profile, saved values and the last
     * pick): as it is, softer with the core held back, punchier, and darker with fewer stars. [spread]
     * is how far apart they are: 1 for a first round, smaller each round after, so the picks close in.
     */
    fun trainingVariants(wf: Workflow, spread: Double): List<Variant> {
        val all = wf.steps + wf.starless.orEmpty() + wf.stars
        fun change(vararg d: Triple<String, String, Double>): Map<String, Map<String, Double>> {
            val out = LinkedHashMap<String, LinkedHashMap<String, Double>>()
            for ((step, key, delta) in d) {
                if (step == PUT_BACK) {
                    if (wf.starless == null) continue
                    out.getOrPut(step) { LinkedHashMap() }[key] = Math.round((wf.starAmount + delta * spread).coerceIn(starAmountKnob.min, starAmountKnob.max) * 1000) / 1000.0; continue
                }
                val t = all.filterIsInstance<Step.Tool>().firstOrNull { it.label == step } ?: continue
                val k = t.knobs.firstOrNull { it.key == key } ?: continue
                out.getOrPut(step) { LinkedHashMap() }[key] = Math.round((t.value(k) + delta * spread).coerceIn(k.min, k.max) * 1000) / 1000.0
            }
            return out
        }
        val st = "Statistical Stretch"
        return listOf(
            Variant("A", "As now", emptyMap()),
            Variant("B", "Softer, core held back", change(Triple(st, "target_median", -0.02), Triple(st, "hdr_amount", 0.15), Triple(HDR_STEP, "amount", 0.5),
                Triple("Curves", "amount", -0.12), Triple("Saturation", "strength", -0.3))),
            Variant("C", "Punchier: more contrast and colour", change(Triple(st, "target_median", 0.02), Triple(st, "hdr_amount", -0.1),
                Triple("Curves", "amount", 0.15), Triple("Saturation", "strength", 0.35))),
            Variant("D", "Darker sky, fewer stars", change(Triple(st, "target_median", -0.015), Triple(st, "blackpoint_sigma", -0.5),
                Triple(PUT_BACK, "star_amount", -0.3), Triple("Remove Green (SCNR)", "amount", 0.15))),
        )
    }

    fun anyWorkflow(id: String): Workflow? = (all + adjustments).firstOrNull { it.id == id }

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
                o.optString("note").takeIf { it.isNotEmpty() && it != "null" }, o.optString("step").takeIf { it.isNotEmpty() && it != "null" }, o.optJSONArray("knobs"))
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
    internal fun combine(a: File, b: File, out: File, header: app.fitsmate.core.FitsHeader, op: (Float, Float) -> Float) {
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


/**
 * Finds and trims the edges of a stack that are noisier than its middle (where fewer frames
 * overlapped as the mount drifted or rotated), or empty, before any other processing.
 */
/**
 * Evens out the sky's colour while the image is linear: the sky level of each colour is measured on
 * the darkest 30% of the picture (in blocks, so stars and nebula stay out of it), and the lower
 * colours are lifted to the highest one. Nothing is clipped, and the object keeps its colour.
 */
object SkyNeutral {
    /** The sky level of each colour plane: the median of the pixels in the darkest 30% of blocks. */
    fun skyLevels(planes: List<FloatArray>, w: Int, h: Int): DoubleArray {
        val bs = maxOf(4, minOf(w, h) / 60)
        val bw = w / bs; val bh = h / bs
        if (bw < 2 || bh < 2) return DoubleArray(planes.size) { 0.0 }
        val blk = DoubleArray(bw * bh)
        for (by in 0 until bh) for (bx in 0 until bw) {
            var sum = 0.0
            for (y in by * bs until (by + 1) * bs) for (x in bx * bs until (bx + 1) * bs) { var l = 0.0; for (p in planes) l += p[y * w + x]; sum += l }
            blk[by * bw + bx] = sum
        }
        val thr = blk.sorted()[(blk.size * 0.3).toInt().coerceAtMost(blk.size - 1)]
        return DoubleArray(planes.size) { c ->
            val vals = ArrayList<Float>()
            for (by in 0 until bh) for (bx in 0 until bw) if (blk[by * bw + bx] <= thr)
                for (y in by * bs until (by + 1) * bs) for (x in bx * bs until (bx + 1) * bs) planes[c][y * w + x].takeIf { it.isFinite() }?.let { vals += it }
            if (vals.isEmpty()) 0.0 else vals.sorted()[vals.size / 2].toDouble()
        }
    }

    /** [input] with its sky made grey ([amount] 1 = fully, 0.5 = half way) into [out]; says what it did. */
    fun apply(input: File, out: File, amount: Double): String {
        val im = input.inputStream().buffered(1 shl 16).use { Fits.readImage(it) }
        if (im.planes.size < 3) { input.copyTo(out, overwrite = true); return "not a colour image: left as it is" }
        val sky = skyLevels(im.planes, im.width, im.height)
        val top = sky.max()
        val planes = im.planes.mapIndexed { c, p -> val add = ((top - sky[c]) * amount).toFloat(); FloatArray(p.size) { i -> p[i] + add } }
        out.outputStream().buffered().use { app.fitsmate.core.stack.FitsWriter.write(it, im.width, im.height, planes, EdgeCrop.cards(im.header)) }
        return "sky R %.5f G %.5f B %.5f, lifted to %.5f".format(sky[0], sky[1], sky[2], top)
    }
}

object EdgeCrop {
    /** The header cards worth keeping when FitsMate writes a new FITS from [h]. */
    fun cards(h: app.fitsmate.core.FitsHeader, dx: Int = 0, dy: Int = 0): ArrayList<Pair<String, Any>> {
        val keep = ArrayList<Pair<String, Any>>()
        for (k in h.cards.map { it.key }.distinct()) {
            if (k in setOf("SIMPLE", "BITPIX", "NAXIS", "NAXIS1", "NAXIS2", "NAXIS3", "EXTEND", "BZERO", "BSCALE", "END", "COMMENT", "HISTORY", "")) continue
            val v = h.string(k) ?: continue
            val d = v.toDoubleOrNull()
            keep += k to when {
                k == "CRPIX1" && d != null -> d - dx
                k == "CRPIX2" && d != null -> d - dy
                d != null -> d
                v == "T" || v == "F" -> v
                else -> "'" + v.take(60).replace("'", "''") + "'"
            }
        }
        return keep
    }

    class Result(val x: Int, val y: Int, val w: Int, val h: Int, val fullW: Int, val fullH: Int) {
        fun describe() = if (w == fullW && h == fullH) "nothing to trim (${fullW}x${fullH})"
            else "${fullW}x${fullH} → ${w}x${h} (left ${x}, right ${fullW - x - w}, bottom ${y}, top ${fullH - y - h} px)"
    }

    /** Where to cut, for an image of [w]×[h] with colour [planes] (a line's noise is its noisiest colour, so colour speckle counts). */
    fun find(planes: List<FloatArray>, w: Int, h: Int, tolerance: Double, extra: Double): Result {
        // Each line's noise: the median step between neighbouring pixels along it (empty lines count as endlessly noisy).
        fun noise1(k: Int, from: Int, to: Int, at: (Int, Int) -> Float): Double {
            val d = ArrayList<Double>(to - from); var bad = 0
            var prev = Float.NaN
            for (t in from until to) {
                val v = at(k, t)
                if (!v.isFinite() || v == 0f) { bad++; prev = Float.NaN; continue }
                if (prev.isFinite()) d += kotlin.math.abs((v - prev).toDouble())
                prev = v
            }
            return if (bad > (to - from) / 50 || d.size < 8) Double.POSITIVE_INFINITY else d.sorted()[d.size / 2]
        }
        fun noiseOf(n: Int, from: Int, to: Int, at: (FloatArray, Int, Int) -> Float): DoubleArray =
            DoubleArray(n) { k -> planes.maxOf { p -> noise1(k, from, to) { a, b -> at(p, a, b) } } }
        fun cut(n: DoubleArray, more: Double): Pair<Int, Int> {
            val size = n.size
            val mid = n.slice(size / 4 until size * 3 / 4).filter { it.isFinite() }.sorted()
            val ref = mid.getOrNull(mid.size / 2) ?: return 0 to size
            val limit = ref * tolerance
            val reach = (size * 0.15).toInt()
            // The last noisy line within the outer 15%, from each side (a quiet line in between doesn't stop it).
            var lo = 0; for (i in 0 until reach) if (!(n[i] <= limit)) lo = i + 1
            var hi = size; for (i in size - 1 downTo size - reach) if (!(n[i] <= limit)) hi = i
            val m = (size * more).toInt()
            lo += m; hi -= m
            return if (hi - lo < size / 2) 0 to size else lo to hi
        }
        // Rows over the middle half of the columns, then columns over the rows kept, then rows again over the columns kept.
        var (y0, y1) = cut(noiseOf(h, w / 4, w * 3 / 4) { p, y, x -> p[y * w + x] }, 0.0)
        val (x0, x1) = cut(noiseOf(w, y0, y1) { p, x, y -> p[y * w + x] }, extra)
        cut(noiseOf(h, x0, x1) { p, y, x -> p[y * w + x] }, 0.0).let { (a, b) -> y0 = maxOf(y0, a); y1 = minOf(y1, b) }
        val m = (h * extra).toInt(); y0 += m; y1 -= m
        return Result(x0, y0, x1 - x0, y1 - y0, w, h)
    }

    /** Writes [jpg] as the picture of [input] with the part [c] keeps outlined in yellow and the rest dimmed. */
    fun drawBox(input: File, jpg: File, c: Result, autoStretch: Boolean) {
        SasProWorkflows.writeThumb(input, jpg, 640, autoStretch)
        val img = javax.imageio.ImageIO.read(jpg) ?: return
        val k = img.width.toDouble() / c.fullW
        val x = (c.x * k).toInt(); val y = (c.y * k).toInt(); val w = (c.w * k).toInt(); val h = (c.h * k).toInt()
        val g = img.createGraphics()
        g.color = java.awt.Color(0, 0, 0, 150)
        g.fillRect(0, 0, img.width, y); g.fillRect(0, y + h, img.width, img.height - y - h)
        g.fillRect(0, y, x, h); g.fillRect(x + w, y, img.width - x - w, h)
        g.color = java.awt.Color(255, 213, 79); g.stroke = java.awt.BasicStroke(maxOf(2f, img.width / 200f))
        g.drawRect(x, y, w - 1, h - 1); g.dispose()
        javax.imageio.ImageIO.write(img, "jpg", jpg)
    }

    /** Crops [input] (a FITS) into [out], keeping its header cards and moving the WCS reference pixel. */
    fun crop(input: File, out: File, tolerance: Double, extra: Double): Result {
        val im = input.inputStream().buffered(1 shl 16).use { Fits.readImage(it) }
        val w = im.width; val h = im.height
        val r = find(im.planes, w, h, tolerance, extra)
        val planes = im.planes.map { p -> FloatArray(r.w * r.h) { i -> p[(r.y + i / r.w) * w + r.x + i % r.w] } }
        val keep = cards(im.header, r.x, r.y)
        keep.removeAll { it.first in setOf("FMCROPX", "FMCROPY") }
        keep += "FMCROPX" to r.x; keep += "FMCROPY" to r.y   // where the crop sits in the stack, for its step picture
        out.outputStream().buffered().use { app.fitsmate.core.stack.FitsWriter.write(it, r.w, r.h, planes, keep) }
        return r
    }
}
