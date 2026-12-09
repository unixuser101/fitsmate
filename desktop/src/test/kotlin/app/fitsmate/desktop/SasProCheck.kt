package app.fitsmate.desktop

import app.fitsmate.core.FitsCard
import app.fitsmate.core.FitsHeader
import java.io.File
import kotlin.random.Random

/**
 * Runs FitsMate's SASpro driver against a real SASpro: finds it in args[0], writes a synthetic
 * FitsMate stack, runs the "Quick finish" workflow on it and tries a plate solve.
 * `./gradlew :desktop:sasProCheck -PsasPro=D:\Astronomy\code\setiastrosuitepro -PrcAstro=D:\Astronomy\RC-Astro\CLI\rc-astro.exe`
 */
fun main(args: Array<String>) {
    // NoiseXTerminator: Denoise with a finer setting must not send overlapping options.
    run {
        val ps = listOf("dn", "di", "dc", "dhf", "dlf", "dihf", "dilf", "dchf", "dclf").map { RcAstro.Param(it, it, "--$it", false, 0.9, 0.0, 1.0, 2) }
        val only = SasProWorkflows.rcArgs(ps, mapOf("dn" to 1.0))
        check(only == listOf("--dn", "1.00")) { "dn alone: $only" }
        val heavy = SasProWorkflows.rcArgs(ps, ps.associate { it.name to 1.0 })
        check(heavy == listOf("--dihf", "1.00", "--dilf", "1.00", "--dchf", "1.00", "--dclf", "1.00")) { "all set: $heavy" }
        val mix = SasProWorkflows.rcArgs(ps, mapOf("dn" to 0.5, "dc" to 1.0))
        check(mix == listOf("--dihf", "0.50", "--dilf", "0.50", "--dchf", "1.00", "--dclf", "1.00")) { "dn+dc: $mix" }
        println("rcArgs: ok")
        // Edge crop: a flat noisy frame with a much noisier 40 px band on the right and 20 px empty rows at the bottom.
        val w = 400; val h = 300; val rnd = java.util.Random(1)
        val lum = FloatArray(w * h) { i -> val x = i % w; val y = i / w
            if (y < 20) 0f else 0.1f + (rnd.nextGaussian() * (if (x >= 360) 0.02 else 0.005)).toFloat() }
        val c = EdgeCrop.find(listOf(lum), w, h, 1.5, 0.0)
        check(c.x == 0 && c.y == 20 && c.x + c.w == 360 && c.y + c.h == 300) { "edge crop: ${c.describe()}" }
        println("edge crop: ok (${c.describe()})")
        File("/tmp/m1/stack.fits").takeIf { it.isFile }?.let { f -> val o = File.createTempFile("crop", ".fits"); println("M1: " + EdgeCrop.crop(f, o, (System.getenv("TOL") ?: "1.5").toDouble(), 0.01).describe()); SasProWorkflows.writeThumb(f, File("/tmp/m1/crop_before.jpg"), 800, true); SasProWorkflows.writeThumb(o, File("/tmp/m1/crop_after.jpg"), 800, true)
            val hdr = o.inputStream().buffered().use { app.fitsmate.core.Fits.readHeader(it) }; println("FMCROPX=${hdr.int("FMCROPX")} FMCROPY=${hdr.int("FMCROPY")}")
            EdgeCrop.drawBox(f, File("/tmp/m1/crop_box.jpg"), EdgeCrop.crop(f, o, 1.5, 0.01), true) }
        if (args.isEmpty()) return
    }
    val out = File(args.getOrElse(1) { "build/saspro-check" }).apply { mkdirs() }
    fun check(ok: Boolean, what: String) { println((if (ok) "ok   " else "FAIL ") + what); if (!ok) System.exit(1) }

    // The parts that need no SASpro.
    check(SasPro.jsonIn("Loading FITS file: x\n{\n  \"ok\": false,\n  \"error\": \"no index\"\n}\n")?.optString("error") == "no index", "JSON after other output")
    val h = FitsHeader(listOf("IMAGEW" to "800", "IMAGEH" to "600", "CRVAL1" to "10.6847", "CRVAL2" to "41.269", "CRPIX1" to "400.5", "CRPIX2" to "300.5",
        "CD1_1" to "-0.0005", "CD1_2" to "0.0", "CD2_1" to "0.0", "CD2_2" to "0.0005").map { (k, v) -> FitsCard(k, v, null) })
    val solved = SasPro.solvedFrom(h)
    check(solved != null && Math.abs(solved.centre.first - 10.6847) < 1e-6 && Math.abs(solved.centre.second - 41.269) < 1e-6, "WCS from a .wcs sidecar: ${solved?.describe()}")

    val sas = SasPro.find(args.getOrElse(0) { "" })
    check(sas != null, "SASpro found: ${sas?.cli}")
    sas!!

    // A colour stack the way FitsMate writes one: gradient, stars, already colour calibrated.
    val w = 800; val ht = 600; val rnd = Random(1)
    val planes = List(3) { c -> FloatArray(w * ht) { i -> 0.05f + 0.03f * (i % w) / w * (if (c == 0) 1 else 0) + (rnd.nextFloat() - 0.5f) * 0.006f } }
    repeat(300) {
        val x = rnd.nextInt(5, w - 5); val y = rnd.nextInt(5, ht - 5); val a = rnd.nextFloat() * 0.7f + 0.05f
        for (dy in -4..4) for (dx in -4..4) { val v = a * Math.exp(-(dx * dx + dy * dy) / 3.0).toFloat(); for (p in planes) p[(y + dy) * w + x + dx] += v }
    }
    val stack = File(out, "M_31_stack.fits")
    stack.outputStream().buffered().use { app.fitsmate.core.stack.FitsWriter.write(it, w, ht, planes, listOf("OBJECT" to "'M 31'", "PCC" to "T", "STACKCNT" to 10)) }

    val wf = SasProWorkflows.byId("quick")!!
    val result = File(out, "M_31_stack_SASpro_Quick.fits")
    val t0 = System.currentTimeMillis()
    val report = SasProWorkflows.run(sas, wf, stack, result, File(out, "work"), log = {}, progress = { println("   step: $it") })
    println("   took %.1f s; done: %s; skipped: %s".format((System.currentTimeMillis() - t0) / 1000.0, report.done, report.skipped))
    check(result.isFile, "workflow wrote ${result.name}")
    check(report.skipped.any { it.startsWith("White Balance") }, "White Balance skipped on a colour calibrated stack")
    val im = result.inputStream().buffered().use { app.fitsmate.core.Fits.readImage(it) }
    check(im.width == w && im.height == ht && im.planes.size == 3, "same size and colour")
    check(im.header.string("OBJECT") == "M 31", "header kept (OBJECT = ${im.header.string("OBJECT")})")
    SasProWorkflows.writeJpg(result, File(out, "M_31_stack_SASpro_Quick.jpg"))
    check(File(out, "M_31_stack_SASpro_Quick.jpg").length() > 1000, "JPG written")

    // The whole Beginner OSC with RC Astro (args[2]: rc-astro or its folder): StarXTerminator splits the stars off.
    val rc = RcAstro.find(args.getOrElse(2) { "" })
    println("   RC Astro: ${rc?.exe}")
    val full = File(out, "M_31_stack_SASpro_OSCRC.fits")
    val rep2 = SasProWorkflows.run(sas, SasProWorkflows.byId("osc_rc")!!, stack, full, File(out, "work"), log = {}, progress = { println("   step: $it") }, rc = rc)
    println("   done: ${rep2.done}\n   skipped: ${rep2.skipped}\n   also kept: ${rep2.extra.map { it.name }}")
    check(full.isFile, "RC Astro workflow wrote ${full.name}")
    if (rc != null) check(rep2.extra.size == 2 && rep2.done.contains("Stars put back (screen blend)"), "starless and stars made, stretched and put back")
    for (f in listOf(full) + rep2.extra) SasProWorkflows.writeJpg(f, File(out, f.nameWithoutExtension + ".jpg"))

    // A real stack (args[3]), if given: the RC Astro workflow on it, for looking at the result.
    args.getOrNull(3)?.takeIf { it.isNotBlank() }?.let { path ->
        val real = File(path)
        val res = File(out, real.nameWithoutExtension + "_SASpro_OSCRC.fits")
        val cache = File(out, "cache")
        val rep = SasProWorkflows.run(sas, SasProWorkflows.byId("osc_rc")!!, real, res, File(out, "work"), log = {}, progress = { println("   step: $it") }, rc = rc,
            stepsDir = SasProWorkflows.stepsFolder(res), cacheDir = cache)
        // Sliders: a change near the end re-runs only from there; a change at the stretch re-runs from the stretch.
        for ((what, o) in listOf("star amount" to mapOf(SasProWorkflows.PUT_BACK to mapOf("star_amount" to 0.7)),
                                 "stretch" to mapOf("Statistical Stretch" to mapOf("target_median" to 0.12)),
                                 "BlurX sharpen stars" to mapOf("BlurXTerminator" to mapOf("ss" to 0.3)))) {
            val ran = ArrayList<String>()
            val t0 = System.currentTimeMillis()
            SasProWorkflows.run(sas, SasProWorkflows.byId("osc_rc")!!.with(o), real, res, File(out, "work"), log = {}, progress = { ran += it }, rc = rc,
                stepsDir = SasProWorkflows.stepsFolder(res), cacheDir = cache)
            println("ok   re-run after changing $what: ran ${ran.size} step(s) in ${(System.currentTimeMillis() - t0) / 1000} s: $ran")
        }
        val sliders = SasProWorkflows.readSteps(res).filter { it.sliders.isNotEmpty() }
        check(sliders.any { it.step == "BlurXTerminator" && it.sliders.any { s -> s.key == "ss" && kotlin.math.abs(s.value - 0.3) < 1e-9 } }) { "BlurX slider not saved" }
        println("ok   sliders on: " + sliders.joinToString { it.step + " " + it.sliders.joinToString("/") { s -> s.key } })
        println("ok   profile of M 1: " + SasProWorkflows.profileFor("M 1", null).let { it.key + " (" + it.why + ")" } +
            "; M 31 LP: " + SasProWorkflows.profileFor("M 31", "LP").key + "; M 42 LP: " + SasProWorkflows.profileFor("M 42", "LP").key + "; M 45: " + SasProWorkflows.profileFor("M 45", null).key)
        println("   real stack done: ${rep.done}\n   skipped: ${rep.skipped}")
        val shots = SasProWorkflows.readSteps(res)
        check(shots.size == rep.done.size + rep.skipped.size + 2) { "steps list: ${shots.map { it.label }}" }   // + the stack and the stars-only split
        println("   steps kept: " + shots.joinToString(" | ") { "${it.label} [${it.kind}] ${it.picture?.name ?: "-"}" })
        // The looks (Make it pop, warmer, cooler) on the finished picture: a new picture each, with the steps carried on.
        for (a in SasProWorkflows.adjustments) {
            val o = File(out, res.nameWithoutExtension + "_" + a.id + ".fits")
            val ra = SasProWorkflows.run(sas, a, res, o, File(out, "work"), log = {}, stepsDir = SasProWorkflows.stepsFolder(o), earlier = shots)
            val more = SasProWorkflows.readSteps(o)
            check(more.size == shots.size + 1 + ra.done.size) { "${a.name} steps: ${more.map { it.label }}" }
            SasProWorkflows.writeJpg(o, File(out, o.nameWithoutExtension + ".jpg"))
            println("ok   ${a.name}: ${ra.done}; ${more.size} steps")
        }
        SasProWorkflows.writeJpg(res, File(out, res.nameWithoutExtension + ".jpg"))
    }

    // Plate solving: with no Gaia index or ASTAP set up this fails, and the reason comes back.
    val notes = ArrayList<String>()
    val s = sas.solve(stack, File(out, "work")) { notes += it }
    println("   solve: " + (s?.describe() ?: notes.joinToString(" | ").take(300)))
    println("SASpro check done")
}
