package app.fitsmate.desktop

import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.system.exitProcess

/** What [pipesCheck] made, for the screenshots. */
class PipesDemo(val pipe: Pipe, val fromOsc: Pipe, val split: PipeNode, val bg: PipeNode)

/**
 * Runs a workflow of Siril, GraXpert and StarNet boxes on a synthetic stack (Siril for real when
 * siril-cli is on the PATH; GraXpert and StarNet2 by stand-in scripts that answer their command
 * lines), re-runs it from a changed box, and checks skipping. No window: see DemoWorkflows.
 */
fun pipesCheck(base: File, check: (Boolean, String) -> Unit): PipesDemo {
    // A linear colour stack: a sky with a gradient, a nebula and stars.
    val w = 640; val h = 480
    val rnd = java.util.Random(4)
    val stars = List(120) { Triple(rnd.nextInt(w).toDouble(), rnd.nextInt(h).toDouble(), 0.05 + rnd.nextDouble() * 0.5) }
    val planes = List(3) { c ->
        FloatArray(w * h) { i ->
            val x = (i % w).toDouble(); val y = (i / w).toDouble()
            var v = 0.02 + 0.01 * x / w + 0.008 * c
            v += (if (c == 0) 0.05 else 0.025) * exp(-((x - 320) * (x - 320) + (y - 240) * (y - 240)) / (2 * 90.0 * 90.0))
            for ((sx, sy, b) in stars) { val d = (x - sx) * (x - sx) + (y - sy) * (y - sy); if (d < 40) v += b * exp(-d / 3.0) }
            (v + rnd.nextGaussian() * 0.002).toFloat()
        }
    }
    val obj = File(base, "Star Archive/M 42").apply { mkdirs() }
    val stack = File(obj, "Stacked/FitsMate_M42_demo.fits").apply { parentFile.mkdirs() }
    stack.outputStream().buffered().use { app.fitsmate.core.stack.FitsWriter.write(it, w, h, planes, listOf("OBJECT" to "'M 42'")) }

    // Stand-ins for GraXpert and StarNet2: they answer the same command lines with a copy of the image.
    val bin = File(base, "bin").apply { mkdirs() }
    val gx = File(bin, "GraXpert").apply {
        writeText("#!/bin/sh\nin=\"§1\"; out=\"\"\nwhile [ §# -gt 0 ]; do [ \"§1\" = \"-output\" ] && out=\"§2\"; shift; done\necho \"GraXpert stand-in: §in\"\ncp \"§in\" \"§out.fits\"\n".replace('§', '$'))
        setExecutable(true)
    }
    val sn = File(bin, "starnet2").apply {
        writeText("#!/bin/sh\nwhile [ §# -gt 0 ]; do case \"§1\" in -i) in=\"§2\";; -o) out=\"§2\";; -n) st=\"§2\";; esac; shift; done\necho \"StarNet2 stand-in\"\ncp \"§in\" \"§out\"; cp \"§in\" \"§st\"\n".replace('§', '$'))
        setExecutable(true)
    }
    val siril = Pipes.findSiril("") ?: File(bin, "siril-cli").apply {
        writeText("#!/bin/sh\nwhile [ §# -gt 0 ]; do [ \"§1\" = \"-d\" ] && d=\"§2\"; shift; done\ncp \"§d/in.fits\" \"§d/out.fit\"\n".replace('§', '$')); setExecutable(true)
    }
    println("Siril: ${siril.path}" + if (siril.parentFile == bin) " (stand-in)" else " (real)")
    val progs = PipePrograms(null, null, siril, gx, sn)

    // Stack → crop → GraXpert background → Siril stretch → StarNet → (starless: Siril colour) + stars → Put stars back → Final.
    fun n(tool: String, x: Float, y: Float, v: Map<String, Double> = emptyMap()) = PipeNode(Pipes.newId(), tool, x, y, v)
    val st = n(Pipes.STACK, 40f, 160f); val crop = n("fm.crop", 280f, 160f); val bg = n("gx.bge", 520f, 160f)
    val stretch = n("siril.autostretch", 760f, 160f); val split = n("starnet.split", 1000f, 160f)
    val satu = n("siril.satu", 1240f, 60f, mapOf("amount" to 0.5)); val green = n("siril.rmgreen", 1240f, 300f)
    val back = n("fm.starsback", 1480f, 160f, mapOf("star_amount" to 0.8)); val fin = n(Pipes.FINAL, 1720f, 160f)
    val pipe = Pipe("pipe-demo", "Siril + GraXpert + StarNet", "A demo built from three programs.", listOf(st, crop, bg, stretch, split, satu, green, back, fin), listOf(
        PipeLink(st.id, "image", crop.id, "image"), PipeLink(crop.id, "image", bg.id, "image"), PipeLink(bg.id, "image", stretch.id, "image"),
        PipeLink(stretch.id, "image", split.id, "image"), PipeLink(split.id, "starless", satu.id, "image"), PipeLink(split.id, "stars", green.id, "image"),
        PipeLink(satu.id, "image", back.id, "starless"), PipeLink(green.id, "image", back.id, "stars"), PipeLink(back.id, "image", fin.id, "image")))
    check(pipe.problems().isEmpty(), "the demo workflow can run: ${pipe.problems()}")
    check(Pipe.from(JSONObject(pipe.json().toString())) == pipe, "a workflow saved and read back is the same")
    val loop = pipe.copy(links = pipe.links + PipeLink(back.id, "image", crop.id, "image"))
    check(loop.problems().isNotEmpty(), "a loop or a doubled input is reported: ${loop.problems()}")
    check(Pipes.blank().problems().isEmpty(), "a blank workflow (stack straight to Final) is valid")
    val fromOsc = Pipes.fromWorkflow(SasProWorkflows.byId("osc_rc")!!)
    check(fromOsc.problems().isEmpty() && fromOsc.nodes.any { it.tool == "rc.sxt" } && fromOsc.nodes.any { it.tool == "fm.starsback" },
        "Beginner OSC with RC Astro becomes boxes with the star split and Put stars back: ${fromOsc.problems()}")

    val final = File(obj, "Final/M42_demo.fits").apply { parentFile.mkdirs() }
    val work = File(base, "work"); val cache = File(base, "cache")
    val log = StringBuilder()
    val r1 = Pipes.run(pipe, progs, stack, final, work, log = { log.append(it).append('\n') }, stepsDir = SasProWorkflows.stepsFolder(final), cacheDir = cache)
    println(log)
    check(final.isFile, "the result is saved")
    check(r1.done.size == 7 && r1.skipped.isEmpty(), "all 7 boxes ran: done ${r1.done}, skipped ${r1.skipped}")
    val shotsList = SasProWorkflows.readSteps(final)
    check(shotsList.size == 8 && shotsList.drop(1).all { it.picture?.isFile == true }, "each box has a step picture (${shotsList.size} steps)")
    check(SasProWorkflows.readMeta(final)?.workflowId == "pipe-demo", "the steps say which workflow made them")
    check(shotsList.first { it.label == "Saturation" }.sliders.any { it.key == "amount" && it.help != null }, "the Saturation step has its slider, with its help")
    val img = final.inputStream().buffered().use { app.fitsmate.core.Fits.readImage(it) }
    check(img.width in 500..w && img.planes.size == 3, "the result is a colour image, cropped to ${img.width}x${img.height}")

    // Again with nothing changed: every box is kept. Then a change to Saturation: only it and after run.
    log.clear()
    Pipes.run(pipe, progs, stack, final, work, log = { log.append(it).append('\n') }, cacheDir = cache)
    check(log.contains("Kept from the last run: 7 box(es)"), "run again unchanged: all 7 boxes kept")
    log.clear()
    val changed = pipe.copy(nodes = pipe.nodes.map { if (it.id == satu.id) it.copy(values = mapOf("amount" to 0.9)) else it })
    val ran = ArrayList<String>()
    Pipes.run(changed, progs, stack, final, work, log = { log.append(it).append('\n') }, progress = { ran += it }, cacheDir = cache)
    check(ran == listOf("Saturation", "Put stars back"), "after changing Saturation only it and Put stars back run: $ran")

    // A box whose program isn't on this PC is skipped and the image goes on.
    val r3 = Pipes.run(pipe, PipePrograms(null, null, siril, null, sn), stack, File(obj, "Final/M42_nogx.fits"), work, log = {})
    check(r3.skipped.any { it.startsWith("Background extraction (AI)") }, "without GraXpert its box is skipped: ${r3.skipped}")
    // A box turned off passes its image through.
    val off = pipe.copy(nodes = pipe.nodes.map { if (it.id == split.id) it.copy(enabled = false) else it })
    val r4 = Pipes.run(off, progs, stack, File(obj, "Final/M42_off.fits"), work, log = {})
    check(r4.skipped.any { it.startsWith("Remove stars") } && r4.skipped.any { it.startsWith("Put stars back") }, "StarNet turned off: the starless lane runs on the whole image: ${r4.skipped}")

    // Siril keeps the picture the same way up (FITS row order): a box that changes nothing gives back the same pixels.
    run {
        val a = n(Pipes.STACK, 0f, 0f); val b = n("siril.satu", 0f, 0f, mapOf("amount" to 0.0)); val c = n(Pipes.FINAL, 0f, 0f)
        val same = Pipe("pipe-same", "same", "", listOf(a, b, c), listOf(PipeLink(a.id, "image", b.id, "image"), PipeLink(b.id, "image", c.id, "image")))
        val o = File(obj, "Final/M42_same.fits")
        Pipes.run(same, progs, stack, o, work, log = {})
        val i0 = stack.inputStream().buffered().use { app.fitsmate.core.Fits.readImage(it) }
        val o0 = o.inputStream().buffered().use { app.fitsmate.core.Fits.readImage(it) }
        var d = 0.0; var f = 0.0
        for (y in 0 until i0.height) for (x in 0 until i0.width) {
            val v = i0.planes[0][y * i0.width + x]
            d += abs(v - o0.planes[0][y * i0.width + x]); f += abs(v - o0.planes[0][(i0.height - 1 - y) * i0.width + x])
        }
        check(d < f / 10, "Siril's output is the same way up as its input (difference %.3g, flipped %.3g)".format(d, f))
    }
    // Every Siril box runs as Siril understands it (only with the real Siril).
    if (siril.parentFile != bin) for (t in Pipes.tools.filter { it.program == PipeProgram.SIRIL }) for (v in listOf(emptyMap(), mapOf("method" to 1.0, "linked" to 1.0, "algo" to 1.0, "type" to 2.0))) {
        val a = n(Pipes.STACK, 0f, 0f); val b = n(t.id, 0f, 0f, v); val c = n(Pipes.FINAL, 0f, 0f)
        val one = Pipe("pipe-one", "one", "", listOf(a, b, c), listOf(PipeLink(a.id, "image", b.id, "image"), PipeLink(b.id, "image", c.id, "image")))
        val ok = runCatching { Pipes.run(one, progs, stack, File(obj, "Final/M42_${t.id}.fits"), work, log = {}) }
        check(ok.isSuccess && ok.getOrNull()?.done == listOf(t.label), "Siril ${t.label} $v runs: ${ok.exceptionOrNull()?.message ?: ok.getOrNull()?.skipped}")
    }
    return PipesDemo(pipe, fromOsc, split, bg)
}

fun main(args: Array<String>) {
    val base = File(args.getOrElse(0) { "/tmp/fitsmate-demo" } + "-pipes").apply { deleteRecursively(); mkdirs() }
    val problems = ArrayList<String>()
    pipesCheck(base) { ok, what -> println((if (ok) "OK   " else "FAIL ") + what); if (!ok) problems += what }
    if (problems.isNotEmpty()) { println("PIPES CHECK FAILED: " + problems.joinToString("; ")); exitProcess(1) }
    println("PIPES CHECK OK")
}
