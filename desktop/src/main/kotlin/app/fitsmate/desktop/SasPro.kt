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
class SasPro(val home: File, val cli: List<String>, val gui: List<String>) {
    /** What a SASpro command printed and how it ended. [json] is its `--json` answer, when it gave one. */
    class Run(val exit: Int, val output: String, val json: JSONObject?) {
        val ok: Boolean get() = exit == 0 && json?.optBoolean("ok", true) != false
        /** SASpro's own reason when it failed, in a line or two. */
        val error: String get() = json?.optString("error")?.takeIf { it.isNotBlank() }
            ?: output.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() && !it.startsWith("PROGRESS") } ?: "exit code $exit"
    }

    /** Runs SASpro's command line with [args]; each line it prints goes to [log]. */
    fun run(args: List<String>, timeoutMinutes: Long = 60, log: (String) -> Unit = {}): Run {
        val pb = ProcessBuilder(cli + args).directory(home).redirectErrorStream(true)
        pb.environment()["PYTHONIOENCODING"] = "utf-8"
        pb.environment()["PYTHONUTF8"] = "1"
        val p = pb.start()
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
    fun open(file: File): Process = ProcessBuilder(gui + file.absolutePath).directory(home)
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
                return SasPro(dir, listOf(python.path, f.absolutePath), listOf((venvPython(dir, gui = true) ?: python).path, f.absolutePath))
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
 * SASpro's canned workflows (Workflow Assistant → Canned Workflows), as FitsMate runs them on a
 * stack with no clicking: each step is the SASpro tool the canned workflow names, with the settings
 * its shortcuts use. Steps SASpro can only do in its window (crop, star removal and recombining,
 * Selective Color) are left out: FitsMate has already cropped the stack.
 */
object SasProWorkflows {
    sealed class Step(val label: String) {
        /** A `process` tool ([tool] is its command id) with its preset keys. */
        class Tool(label: String, val tool: String, val preset: Map<String, Any> = emptyMap(), val colourOnly: Boolean = false, val skipWhen: String? = null) : Step(label)
        /** A Cosmic Clarity command (`cc sharpen|denoise|both …`), which needs SASpro's AI (GPU) set up. */
        class Ai(label: String, val args: List<String>) : Step(label)
    }

    class Workflow(val id: String, val name: String, val basedOn: String, val description: String, val steps: List<Step>)

    private val gradient = Step.Tool("Automatic Background Extraction", "abe")
    private val neutral = Step.Tool("Background Neutralization", "background_neutral", colourOnly = true)
    // FitsMate's photometric colour calibration (PCC=T) is better than a star white balance: keep it.
    private val balance = Step.Tool("White Balance", "white_balance", colourOnly = true, skipWhen = "PCC")
    private val sharpen = Step.Ai("Cosmic Clarity sharpen", listOf("cc", "sharpen", "--temp-stretch"))
    private val denoise = Step.Ai("Cosmic Clarity denoise", listOf("cc", "denoise", "--temp-stretch"))
    private val stretch = Step.Tool("Statistical Stretch", "stat_stretch", mapOf("target_median" to 0.2, "linked" to false))
    private val curves = Step.Tool("Curves", "curves", mapOf("shape" to "s_mild", "amount" to 0.5))
    private val texture = Step.Tool("Texture & Clarity", "texture_clarity", mapOf("t_amt" to 0.15, "c_amt" to 0.15))

    val all: List<Workflow> = listOf(
        Workflow("osc", "Beginner OSC", "Beginner OSC Workflow",
            "Gradient removal, neutral background, colour balance, AI sharpen and denoise while linear, stretch, contrast and texture.",
            listOf(gradient, neutral, balance, sharpen, denoise, stretch, curves, texture)),
        Workflow("cc", "Cosmic Clarity Cleanup", "Cosmic Clarity Cleanup",
            "Gradient removal, AI sharpen and denoise, stretch and contrast.",
            listOf(gradient, sharpen, denoise, stretch, curves)),
        Workflow("quick", "Quick finish (no AI)", "Beginner OSC Workflow, without Cosmic Clarity",
            "The Beginner OSC steps that need no GPU: gradient, background, colour, stretch, contrast and texture. Quickest.",
            listOf(gradient, neutral, balance, stretch, curves, texture)),
    )

    fun byId(id: String): Workflow? = all.firstOrNull { it.id == id }

    /** What a run did: [done] and [skipped] are step labels, the latter with the reason. */
    class Report(val output: File, val done: List<String>, val skipped: List<String>)

    /**
     * Runs [wf] on [input] (a linear stack) with [sas], writing the finished image to [output]
     * (32-bit FITS). Tool steps next to each other go to SASpro as one pipeline. An AI step that
     * fails (Cosmic Clarity not set up) is skipped rather than stopping the run.
     */
    fun run(sas: SasPro, wf: Workflow, input: File, output: File, work: File, log: (String) -> Unit, progress: (String) -> Unit = {}): Report {
        val header = input.inputStream().buffered().use { Fits.readHeader(it) }
        val colour = header.naxis >= 3 && header.axis(3) >= 3
        val done = ArrayList<String>(); val skipped = ArrayList<String>()
        val steps = wf.steps.filter { s ->
            when {
                s is Step.Tool && s.colourOnly && !colour -> { skipped += "${s.label} (mono image)"; false }
                s is Step.Tool && s.skipWhen != null && header.string(s.skipWhen)?.trim()?.uppercase() == "T" -> { skipped += "${s.label} (FitsMate already colour calibrated it)"; false }
                else -> true
            }
        }
        work.mkdirs()
        val temps = ArrayList<File>()
        fun temp() = File(work, "fitsmate_sas_${System.nanoTime()}.fits").also { temps += it }
        var current = input
        try {
            var i = 0
            while (i < steps.size) {
                val s = steps[i]
                if (s is Step.Tool) {
                    val group = steps.drop(i).takeWhile { it is Step.Tool }.map { it as Step.Tool }
                    i += group.size
                    progress(group.joinToString(", ") { it.label })
                    val stepsFile = File(work, "fitsmate_steps_${System.nanoTime()}.json").also { temps += it }
                    stepsFile.writeText(JSONObject().put("steps", JSONArray(group.map { t -> JSONObject().put("command_id", t.tool).put("preset", JSONObject(t.preset)) })).toString(2))
                    val out = temp()
                    val r = sas.run(listOf("process", "pipeline", "--steps", stepsFile.absolutePath, "-i", current.absolutePath, "-o", out.absolutePath,
                        "--overwrite", "--bit-depth", "32f", "--json"), log = log)
                    if (!r.ok || !out.isFile) throw IOException("SASpro stopped at " + group.joinToString(", ") { it.label } + ": " + r.error.lines().first())
                    done += group.map { it.label }
                    current = out
                } else if (s is Step.Ai) {
                    i++
                    progress(s.label)
                    val out = temp()
                    val r = sas.run(s.args + listOf("-i", current.absolutePath, "-o", out.absolutePath), log = log)
                    if (r.exit == 0 && out.isFile) { done += s.label; current = out }
                    else skipped += "${s.label} (${aiProblem(r)})"
                }
            }
            if (current == input) throw IOException("SASpro had nothing to do.")
            output.parentFile?.mkdirs()
            current.copyTo(output, overwrite = true)
            return Report(output, done, skipped)
        } finally {
            temps.forEach { it.delete() }
        }
    }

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
