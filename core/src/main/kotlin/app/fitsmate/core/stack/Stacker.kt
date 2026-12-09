package app.fitsmate.core.stack

import app.fitsmate.core.Fits
import app.fitsmate.core.FitsHeader
import app.fitsmate.core.FrameAnalyzer
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Stacks light frames: dark subtraction, flat-field division, debayering (full resolution, half
 * size, or Bayer drizzle), star alignment, additive-with-scaling normalisation, noise weighting and
 * pixel rejection. Frames are spilled to [workDir]
 * so memory stays at a few frames regardless of how many are stacked.
 */
class Stacker(private val workDir: File) {

    /**
     * A frame to stack, with the calibration frames that suit it (frames from different nights can
     * differ): a dark, the flats of its night and filter, and a bias for those flats.
     */
    class Input(
        val name: String,
        val dark: Input? = null,
        /** True when [read] opens a file on this computer, so several can be read at once. */
        val local: Boolean = false,
        /** Flats (or one master flat) for this frame; several are median-combined into a master. */
        val flats: List<Input> = emptyList(),
        /** Bias taken off the flats (and off the frame itself when it has no dark). */
        val bias: Input? = null,
        val read: ((InputStream) -> Unit) -> Unit,
    )

    data class Options(
        val method: RejectMethod = RejectMethod.AUTO,
        /** Dark for frames that don't name their own. */
        val dark: Input? = null,
        /** Flats and bias for frames that don't name their own. */
        val flats: List<Input> = emptyList(),
        val bias: Input? = null,
        /** Largest output canvas, in pixels, so a runaway mosaic can't exhaust memory. */
        val maxCanvasPixels: Long = 40_000_000,
        /**
         * For combining images that are already stacks: a plain average weighted by each image's
         * noise (so longer integrations count for more), with no pixel rejection, which needs
         * many frames to mean anything.
         */
        val average: Boolean = false,
        /**
         * Comet mode: besides the usual star-aligned stack, find the comet, stack on its nucleus
         * with the stars removed, and put the sharp comet back on the sharp stars.
         */
        val comet: Boolean = false,
        /** Subs worked on at once; 0 picks from the cores and memory. */
        val threads: Int = 0,
        /** Bytes of subs kept in memory between passes (the rest go to [workDir]); null: [SpillStore.defaultBudget]. */
        val memoryBudget: Long? = null,
        /** How finely colour subs are debayered and stacked. */
        val resolution: Resolution = Resolution.AUTO,
        /** Find where the stack is on the sky (needs RA/DEC in the subs' headers) and write it into the FITS. */
        val plateSolve: Boolean = true,
        /** Take light pollution, moonlight and leftover vignetting out of the finished stack, and make its sky neutral grey. */
        val removeGradient: Boolean = true,
        /** Give a plate-solved colour stack its stars' true colours, from the catalogue's B-V (photometric colour calibration). */
        val colourCalibrate: Boolean = true,
        /** Correct lens distortion between subs (wide fields, field rotation), where enough stars are matched. */
        val distortion: Boolean = true,
        /** Scale each dark's dark current to the lights (for a dark of another exposure or temperature). */
        val darkScaling: Boolean = true,
        /** Fix lone hot and cold pixels in each sub (cosmetic correction), which a dark would otherwise have to take out. */
        val cosmetic: Boolean = true,
        /**
         * Download deeper Gaia stars (to G 16) for the finished stack's field, for plate solving
         * small fields and for colour calibration; null keeps to the bundled catalogue (to 12.5).
         */
        val gaia: app.fitsmate.core.sky.GaiaDownload? = null,
        /** Most disk space the aligned subs may take in [workDir] at full resolution before AUTO drops to half; null: half the free space, up to 50 GB. */
        val diskBudget: Long? = null,
    )

    /**
     * What the stack looks like so far, for a live view: the sub being prepared while subs are
     * calibrated, then the running average as each aligned sub is added. [argb] is [width]×[height],
     * scaled down for display.
     */
    class LivePreview(val width: Int, val height: Int, val argb: IntArray, val caption: String, val added: Int, val total: Int) {
        companion object {
            /** Longest side of a live preview, so drawing it never slows the stack. */
            const val MAX_SIDE = 1200

            fun of(planes: List<FloatArray>, w: Int, h: Int, caption: String, added: Int, total: Int): LivePreview {
                val step = maxOf(1, (maxOf(w, h) + MAX_SIDE - 1) / MAX_SIDE)
                val ow = w / step; val oh = h / step
                val small = planes.map { p -> FloatArray(ow * oh) { i -> p[(i / ow) * step * w + (i % ow) * step] } }
                val s = small.map { Fits.autoStretch(it) }
                val argb = IntArray(ow * oh) { i ->
                    val r = s[0][i]; val g = s.getOrElse(1) { s[0] }[i]; val b = s.getOrElse(2) { s[0] }[i]
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                return LivePreview(ow, oh, argb, caption, added, total)
            }
        }
    }

    /** [done] of [total] steps of [stage]; [percent] when the steps are not frames (show 43%, not 3297 of 7668). */
    data class Progress(val stage: String, val done: Int, val total: Int, val percent: Boolean = false, val item: String? = null) {
        override fun toString() = when {
            total <= 1 -> stage
            percent -> "$stage: ${done * 100 / total}%"
            else -> "$stage ${done + 1} of $total"
        }
    }

    data class MethodTrial(val method: RejectMethod, val noise: Double, val rejectedPercent: Double)

    data class Result(
        val width: Int,
        val height: Int,
        /** Pixels no frame covered are NaN (written to FITS as 0). */
        val channels: List<FloatArray>,
        val header: FitsHeader?,
        val method: RejectMethod,
        val reason: String,
        val trials: List<MethodTrial>,
        val stacked: Int,
        val skipped: List<String>,
        val rejectedPercent: Double,
        val totalExposure: Double,
        val reference: String,
        /** Single-frame size, to tell a mosaic from a single field. */
        val frameWidth: Int = width,
        val frameHeight: Int = height,
        /** Groups of frames that matched each other directly (mosaic panels or separate pointings). */
        val panels: Int = 1,
        /** Where the output's top-left pixel sits in the reference frame's pixel coordinates. */
        val originX: Int = 0,
        val originY: Int = 0,
        /** Frames that contributed to each output pixel. */
        val coverage: IntArray = IntArray(0),
        /** Output pixels per reference-frame pixel (above 1 when a finer-scale telescope is included). */
        val scale: Double = 1.0,
        /** Groups that came at a different pixel scale or orientation: other telescopes. */
        val scopes: Int = 1,
        /** Comet mode's extra images and what it found; [channels] is then stars plus comet. */
        val comet: CometOutput? = null,
        /** Subs worked on at once, and how many had to go to the work folder for lack of memory. */
        val threads: Int = 1,
        val subsToDisk: Int = 0,
        /** Where the stack is on the sky, when plate solving worked. */
        val wcs: app.fitsmate.core.sky.Wcs? = null,
        /** The deep-sky objects in the field, by their usual names ("M 31", "NGC 7023"). */
        val fieldObjects: List<String> = emptyList(),
        /** When gradient removal ran: how much the sky varied across the frame before, as a percentage of its level. */
        val gradientRemoved: Double? = null,
        /** Catalogue stars the colours were calibrated on (0: not colour calibrated). */
        val colourStars: Int = 0,
        /** A planetary (lucky imaging) stack: [channels] are sharpened; this holds the plain average and the frame counts. */
        val planetary: PlanetaryInfo? = null,
    ) {
        /** The same stack with other pixels: the comet-only or stars-only image of a comet stack. */
        fun variant(planes: List<FloatArray>): Result = copy(channels = planes, comet = null)

        val isMosaic: Boolean get() = width.toLong() * height > 1.3 * frameWidth * frameHeight

        /**
         * Display preview as ARGB, stretched per channel so the sky comes out neutral; a
         * colour-calibrated stack is stretched as one, so its true colours show.
         */
        fun preview(): IntArray {
            if (planetary != null) return planetaryPreview()
            val s = if (colourStars > 0 && channels.size == 3) Fits.autoStretchLinked(channels) else channels.map { Fits.autoStretch(it) }
            return IntArray(width * height) { i ->
                val r = s[0][i]; val g = s.getOrElse(1) { s[0] }[i]; val b = s.getOrElse(2) { s[0] }[i]
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        /** A planet or the Moon: no sky to stretch, so linear from black to the brightest detail, the colours linked. */
        private fun planetaryPreview(): IntArray {
            val sample = channels.flatMap { p -> val step = maxOf(1, p.size / 100_000); (p.indices step step).map { p[it] } }.filter { it.isFinite() }.sorted()
            if (sample.isEmpty()) return IntArray(width * height)
            val lo = sample[(sample.size * 0.01).toInt()]; val hi = sample[(sample.size * 0.9995).toInt().coerceAtMost(sample.size - 1)]
            val range = (hi - lo).coerceAtLeast(1e-6f)
            fun v(p: FloatArray, i: Int): Int { val x = p[i]; return if (!x.isFinite()) 0 else (Math.pow(((x - lo) / range).toDouble().coerceIn(0.0, 1.0), 1 / 1.6) * 255).toInt() }
            return IntArray(width * height) { i ->
                val r = v(channels[0], i); val g = v(channels.getOrElse(1) { channels[0] }, i); val b = v(channels.getOrElse(2) { channels[0] }, i)
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        /** The part of the stack inside [r] (output pixels), e.g. to trim ragged mosaic edges. */
        fun crop(r: CropRect): Result {
            val c = r.clampTo(width, height)
            if (c.x == 0 && c.y == 0 && c.w == width && c.h == height) return this
            fun cut(a: FloatArray) = FloatArray(c.w * c.h) { i -> a[(c.y + i / c.w) * width + c.x + i % c.w] }
            return copy(
                width = c.w, height = c.h, channels = channels.map(::cut),
                comet = comet?.let { k -> k.copy(cometOnly = k.cometOnly?.map(::cut), starsOnly = k.starsOnly?.map(::cut), nucleusX = k.nucleusX - c.x, nucleusY = k.nucleusY - c.y) },
                coverage = if (coverage.size == width * height) IntArray(c.w * c.h) { i -> coverage[(c.y + i / c.w) * width + c.x + i % c.w] } else coverage,
                originX = originX + c.x, originY = originY + c.y,
                wcs = wcs?.shifted(c.x, c.y),
                planetary = planetary?.let { k -> k.copy(linear = k.linear.map(::cut)) },
            )
        }

        /**
         * The largest rectangle where at least [fraction] of the typical number of frames overlap,
         * which drops the thin, noisy edges of a mosaic or a drifting sequence.
         */
        fun autoCrop(fraction: Double = 0.5): CropRect {
            val full = CropRect(0, 0, width, height)
            if (coverage.size != width * height) return nanCrop() ?: full
            val covered = coverage.filter { it > 0 }
            if (covered.isEmpty()) return full
            val sorted = covered.sorted()
            val typical = sorted[sorted.size / 2]
            val min = maxOf(1, kotlin.math.ceil(typical * fraction).toInt())
            return largestRect(width, height) { i -> coverage[i] >= min && channels[0][i].isFinite() } ?: full
        }

        private fun nanCrop(): CropRect? = largestRect(width, height) { i -> channels[0][i].isFinite() }

        fun writeFits(out: OutputStream) = FitsWriter.write(out, width, height, channels, buildList {
            add("STACKCNT" to stacked)
            add("STACKVER" to ENGINE_VERSION)
            add("EXPTIME" to totalExposure)
            add("REJECT" to "'${method.name}'")
            add("STACKREF" to "'${reference.take(60).replace("'", "")}'")
            if (isMosaic) add("MOSAIC" to "T")
            if (gradientRemoved != null) add("BKG_SUB" to "T")
            if (colourStars > 0) { add("PCC" to "T"); add("PCCSTARS" to colourStars) }
            planetary?.let { k -> add("PLANETRY" to "T"); add("FRAMES" to k.framesTotal); add("SHARPEN" to "'${k.sharpening}'") }
            comet?.takeIf { it.found }?.let { add("COMETSTK" to "T"); add("COMETX" to it.nucleusX + 1); add("COMETY" to it.nucleusY + 1) }
            if (stacked > 0 && totalExposure > 0) add("SUBEXP" to Math.round(totalExposure / stacked * 1000) / 1000.0)
            for (k in listOf("OBJECT", "TELESCOP", "INSTRUME", "DATE-OBS", "GAIN", "FOCALLEN", "XPIXSZ", "FILTER", "SITELAT", "SITELONG", "SITENAME", "RA", "DEC")) {
                if (wcs != null && (k == "RA" || k == "DEC")) continue
                header?.string(k)?.let { v -> add(k to (v.toDoubleOrNull() ?: "'${v.take(60).replace("'", "")}'")) }
            }
            // Plate solved: the exact centre, and a WCS that Siril, PixInsight and ASTAP read.
            wcs?.let { w ->
                val (ra, dec) = w.sky((width - 1) / 2.0, (height - 1) / 2.0)
                add("RA" to app.fitsmate.core.sky.Wcs.num(ra)); add("DEC" to app.fitsmate.core.sky.Wcs.num(dec))
                addAll(w.cards())
                add("PLTSOLVD" to "T")
            }
        })
    }

    /**
     * A calibrated sub between passes. [w]×[h] is its half-size (superpixel) frame, where its
     * [stars] were found and aligned; [spill] holds the calibrated data itself, [dw]×[dh] (the raw
     * Bayer mosaic for a colour camera, so it can be debayered any way in pass 2).
     */
    private class Prepared(
        val index: Int, val name: String, val spill: Spill, val w: Int, val h: Int, val stars: List<FrameAnalyzer.Star>, val header: FitsHeader, val noise: Double,
        val dw: Int = w, val dh: Int = h, val bayer: String? = null,
    )

    /**
     * An aligned frame's footprint on the canvas; its file holds only that box. A drizzled frame
     * holds no aligned copy: [drizzle] samples its raw data straight onto the canvas.
     */
    private class Placed(val spill: Spill, val x0: Int, val y0: Int, val w: Int, val h: Int, val drizzle: Drizzle? = null)

    /** A raw sub for Bayer drizzle: [toRaw] maps canvas pixels to raw pixels; [cfa] gives each raw pixel's colour. */
    /**
     * Plate solves a finished stack near the pointing in [header]. [sensorPixelsPerPixel] turns the
     * sensor's pixel scale (FOCALLEN, XPIXSZ) into the stack's; null when unknown (combined stacks),
     * which tries the usual scales. Never fails the stack: problems are only logged.
     */
    private fun plateSolve(plane: FloatArray, w: Int, h: Int, header: FitsHeader, sensorPixelsPerPixel: Double?, gaia: app.fitsmate.core.sky.GaiaDownload?, log: (String) -> Unit): app.fitsmate.core.sky.PlateSolver.Solution? = try {
        val hint = app.fitsmate.core.sky.PlateSolver.hint(header)
        if (hint == null) { log("Plate solving: skipped, the subs don't say where the telescope pointed (no RA/DEC)."); null }
        else {
            val scale = sensorPixelsPerPixel?.let { k -> app.fitsmate.core.sky.PlateSolver.sensorScale(header)?.times(k) }
            var s = app.fitsmate.core.sky.PlateSolver.solve(plane, w, h, hint.first, hint.second, scale, log = log)
                ?: if (scale != null) app.fitsmate.core.sky.PlateSolver.solve(plane, w, h, hint.first, hint.second, null, log = log) else null
            if (s == null && gaia != null) {
                // Too few bundled stars in the field: try again on deeper Gaia stars around the pointing.
                val radius = scale?.let { it * kotlin.math.hypot(w.toDouble(), h.toDouble()) / 2 / 3600 * 1.5 + 0.1 } ?: 2.0
                gaia.cone(hint.first, hint.second, radius, log)?.let { deep ->
                    val near = { ra: Double, dec: Double, r: Double -> deep.filter { app.fitsmate.core.sky.separation(ra, dec, it.ra, it.dec) <= r } }
                    s = app.fitsmate.core.sky.PlateSolver.solve(plane, w, h, hint.first, hint.second, scale, near, log)
                        ?: if (scale != null) app.fitsmate.core.sky.PlateSolver.solve(plane, w, h, hint.first, hint.second, null, near, log) else null
                }
            }
            if (s == null) log("Plate solving: no match with the catalogue near RA ${app.fitsmate.core.sky.formatRa(hint.first)} Dec ${app.fitsmate.core.sky.formatDec(hint.second)}.")
            else log("Plate solved: ${s.describe()}")
            s
        }
    } catch (e: Exception) {
        log("Plate solving failed: ${e.message ?: e.javaClass.simpleName}"); null
    }

    /** From a sub's half-size (star) coordinates to its stored data: the raw mosaic is twice as fine, its 2×2 cell centred on the half-size pixel. */
    private fun toRaw(p: Prepared): Transform =
        if (p.dw == p.w && p.dh == p.h) Transform.IDENTITY else Transform(p.dw.toDouble() / p.w, 0.0, 0.0, p.dh.toDouble() / p.h, 0.5, 0.5)

    /**
     * From canvas pixels to a sub's pixels: [pre] to the sub's half-size star coordinates, its lens
     * [distortion] correction there (if any), then [post] to the stored data (the raw mosaic).
     * In a mosaic straightened for its [lens], [pre] ends in the panel reference's undistorted
     * frame instead: the lens puts that back where the panel saw it, then [inner] takes it on to
     * the sub.
     */
    class Mapping(
        val pre: Transform, val distortion: Distortion? = null, val post: Transform = Transform.IDENTITY,
        val lens: Lens? = null, val inner: Transform = Transform.IDENTITY,
    ) {
        val isIdentity: Boolean get() = distortion == null && lens == null && pre == Transform.IDENTITY && inner == Transform.IDENTITY && post == Transform.IDENTITY
        /** How far the distortions can move a point, in [post]'s pixels. */
        val slack: Double get() = ((lens?.largest ?: 0.0) * inner.scale + (distortion?.largest ?: 0.0)) * post.scale + 1
        fun map(x: Double, y: Double, out: DoubleArray) {
            var px = pre.x(x, y); var py = pre.y(x, y)
            if (lens != null) {
                lens.distort(px, py, out)
                val u = out[0]; val v = out[1]
                px = inner.x(u, v); py = inner.y(u, v)
            }
            if (distortion != null) distortion.apply(px, py, out) else { out[0] = px; out[1] = py }
            val u = out[0]; val v = out[1]
            out[0] = post.x(u, v); out[1] = post.y(u, v)
        }
        /** Where the map sends [x], [y] without the distortions. */
        fun affineY(x: Double, y: Double): Double = pre.then(inner).then(post).y(x, y)
    }

    private class Drizzle(val raw: Spill, val w: Int, val h: Int, val toRaw: Mapping, val cfa: IntArray?)

    private class Group(val ref: Prepared) {
        val members = ArrayList<Pair<Prepared, Transform>>()
    }

    fun stack(
        frames: List<Input>,
        options: Options = Options(),
        onProgress: (Progress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
        /** A line for the stacking log: what was done to which file, and why any were left out. */
        log: (String) -> Unit = {},
        /** The stack so far, about once a second, for a live view. Called from worker threads. */
        onPreview: ((LivePreview) -> Unit)? = null,
    ): Result {
        require(frames.size >= 2) { "Need at least 2 frames to stack" }
        val rt = Runtime.getRuntime()
        log("FitsMate stacking engine v$ENGINE_VERSION.")
        log((if (options.average) "Combining ${frames.size} stacked images, weighted average." else "Stacking ${frames.size} subs. Rejection: ${options.method.label}.") + " ${rt.availableProcessors()} cores, %.1f GB memory.".format(rt.maxMemory() / 1e9))
        workDir.mkdirs()
        workDir.listFiles()?.forEach { it.delete() }
        val skipped = ArrayList<String>()
        fun checkCancel() { if (isCancelled()) { workDir.listFiles()?.forEach { it.delete() }; throw InterruptedException("Stacking cancelled") } }

        val readLock = Any()
        val darks = HashMap<Input, Fits.Image?>()
        val darkModels = java.util.IdentityHashMap<Fits.Image, DarkModel>()
        fun load(d: Input): Fits.Image? = darks.getOrPut(d) {
            runCatching {
                var img: Fits.Image? = null
                if (d.local) d.read { img = Fits.readImage(it) } else synchronized(readLock) { d.read { img = Fits.readImage(it) } }
                img
            }.getOrNull()
        }
        fun darkFor(f: Input): Fits.Image? = (f.dark ?: options.dark)?.let(::load)
        fun biasFor(f: Input): Fits.Image? = (f.bias ?: options.bias)?.let(::load)
        // One master flat per set of flats (and bias), built the first time a sub needs it.
        val masters = HashMap<List<String>, Calibration.MasterFlat?>()
        fun flatFor(f: Input): Calibration.MasterFlat? {
            val flats = f.flats.ifEmpty { options.flats }
            if (flats.isEmpty()) return null
            val bias = f.bias ?: options.bias
            val key = flats.map { it.name } + listOfNotNull(bias?.name?.let { "bias:$it" })
            return masters.getOrPut(key) {
                val images = flats.mapNotNull { fl -> load(fl).also { if (it == null) log("Flat ${fl.name}: could not be read, left out") } }
                val b = bias?.let(::load)
                // Without a bias, the dark's level stands in for the camera's offset.
                val offset = if (b == null) darkFor(f)?.planes?.get(0)?.let { d -> val s = d.copyOf(); s.sort(); s[s.size / 2] } ?: 0f else 0f
                val (m, how) = Calibration.masterFlat(images, b, offset)
                if (m == null) log("Flats ${flats.joinToString(", ") { it.name }}: not used, $how.")
                else log("Master flat from ${flats.joinToString(", ") { it.name }}${bias?.let { " and bias ${it.name}" } ?: ""}: $how, corrects %.1f%% vignetting.".format(m.vignettingPercent))
                m
            }
        }

        // Pass 1: calibrate, debayer, find stars, keep in memory (or spill to disk). Several subs
        // at once: each one is independent, and one at a time leaves most cores idle while the
        // next file is read. Frames can differ in size when they come from different telescopes.
        val threads = workerThreads(options)
        val store = SpillStore(workDir, options.memoryBudget ?: SpillStore.defaultBudget())
        log("Working on $threads subs at a time; up to %.1f GB of subs kept in memory.".format((options.memoryBudget ?: SpillStore.defaultBudget()) / 1e9))
        val started = java.util.concurrent.atomic.AtomicInteger()
        val lastShown = AtomicLong()
        class Calibrated(val prepared: Prepared?, val planes: Int, val skip: String?, val line: String)
        val calibrated = parallelMap(frames, threads, isCancelled) { idx, f ->
            onProgress(Progress("Calibrating", started.getAndIncrement(), frames.size, item = f.name))
            try {
                var img: Fits.Image? = null
                // Files on this computer are read side by side; a telescope or network share one at a time.
                if (f.local) f.read { img = Fits.readImage(it) } else synchronized(readLock) { f.read { img = Fits.readImage(it) } }
                val im = img ?: throw IOException("unreadable")
                val d = synchronized(darks) { darkFor(f) }
                val darkOk = d != null && d.width == im.width && d.height == im.height && d.planes.size == im.planes.size
                val notes = ArrayList<String>()
                if (d != null && !darkOk) notes += "${f.name}: dark ${f.dark?.name ?: options.dark?.name} is ${d.width}×${d.height}, sub is ${im.width}×${im.height}: not subtracted"
                var darkScale = 1.0
                if (d != null && darkOk) {
                    if (options.darkScaling) {
                        val model = synchronized(darkModels) { darkModels.getOrPut(d) { DarkModel.of(d.planes, d.width, d.height, cfa = im.bayer != null && d.planes.size == 1) } }
                        darkScale = model.scaleFor(im.planes, im.width, im.height)
                        model.subtract(im.planes, d.planes, im.width, darkScale)
                    } else {
                        for (c in im.planes.indices) { val p = im.planes[c]; val q = d.planes[c]; for (i in p.indices) p[i] -= q[i] }
                    }
                }
                // No dark: take off the bias, so the flat divides light and not the camera's offset.
                val b = if (darkOk) null else synchronized(darks) { biasFor(f) }?.takeIf { it.width == im.width && it.height == im.height && it.planes.size == im.planes.size }
                if (b != null) for (c in im.planes.indices) { val p = im.planes[c]; val q = b.planes[c]; for (i in p.indices) p[i] -= q[i] }
                val flat = synchronized(darks) { flatFor(f) }
                val flatOk = flat != null && Calibration.applyFlat(im.planes, im.width, im.height, flat)
                if (flat != null && !flatOk) notes += "${f.name}: flat is ${flat.width}×${flat.height}, sub is ${im.width}×${im.height}: not used"
                val fixed = if (options.cosmetic) im.planes.map { Cosmetic.correct(it, im.width, im.height, cfa = im.bayer != null && im.planes.size == 1) } else emptyList()
                val hotFixed = fixed.sumOf { it.hot }; val coldFixed = fixed.sumOf { it.cold }
                val (fw, fh, planes) = debayer(im)
                val lum = planes[if (planes.size == 3) 1 else 0]
                val stars = FrameAnalyzer().findStars(lum, fw, fh, im.saturation, max = 150)
                if (stars.size < 4) return@parallelMap Calibrated(null, planes.size, "${f.name} (too few stars)", "${f.name}: left out, only ${stars.size} stars found")
                if (onPreview != null) {
                    val now = System.currentTimeMillis()
                    val last = lastShown.get()
                    if (now - last >= PREVIEW_INTERVAL_MS && lastShown.compareAndSet(last, now)) {
                        runCatching { onPreview(LivePreview.of(planes, fw, fh, "Sub ${idx + 1} of ${frames.size}: ${f.name}", 0, frames.size)) }
                    }
                }
                // Keep the calibrated data as it is (the Bayer mosaic, for colour), to debayer once the resolution is chosen.
                val spill = Spill.create(store, "raw_$idx", im.planes)
                val p = Prepared(idx, f.name, spill, fw, fh, stars, im.header, diffNoise(lum, fw, fh), im.width, im.height, im.bayer)
                notes += "${f.name}: ${im.width}×${im.height}${if (im.bayer != null) " ${im.bayer}" else ""}, " + (if (d != null && darkOk) (if (abs(darkScale - 1) > 0.05) "dark subtracted (scaled ×%.2f), ".format(darkScale) else "dark subtracted, ") else "") + (if (b != null) "bias subtracted, " else "") + (if (flatOk) "flat applied, " else "") + (if (hotFixed + coldFixed > 0) "$hotFixed hot and $coldFixed cold pixels fixed, " else "") + "${stars.size} stars, noise %.1f".format(p.noise)
                Calibrated(p, planes.size, null, notes.joinToString("\n"))
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                Calibrated(null, 0, "${f.name} (${e.message ?: e.javaClass.simpleName})", "${f.name}: left out, could not read: ${e.message ?: e.javaClass.simpleName}")
            }
        }
        checkCancel()
        val channels = calibrated.firstOrNull { it.prepared != null }?.planes ?: 0
        val prepared = ArrayList<Prepared>()
        for ((i, c) in calibrated.withIndex()) {
            val p = c.prepared
            if (p != null && c.planes != channels) {
                p.spill.release()
                skipped += "${frames[i].name} (${if (c.planes == 1) "mono" else "colour"}, the rest are not)"
                log("${frames[i].name}: left out, ${if (c.planes == 1) "mono" else "colour"} and the rest are not")
                continue
            }
            c.line.split("\n").forEach(log)
            if (p != null) prepared += p else c.skip?.let { skipped += it }
        }
        log("Calibrated ${prepared.size} of ${frames.size} subs (${if (channels == 3) "colour" else "mono"}).")
        if (prepared.size < 2) throw IOException("Not enough usable frames to stack (${prepared.size}). " + skipped.joinToString("; "))

        // Group frames that match each other directly. Best frames first, so each group's
        // reference is a good one. A mosaic panel, another night's framing or another telescope
        // makes a new group.
        val groups = ArrayList<Group>()
        val distortions = java.util.IdentityHashMap<Prepared, Distortion>()
        prepared.sortedWith(compareBy<Prepared> { -it.stars.size }.thenBy { it.noise }).forEachIndexed { i, p ->
            checkCancel()
            onProgress(Progress("Matching stars", i, prepared.size, item = p.name))
            var joined = false
            for (g in groups.sortedByDescending { it.members.size }) {
                if (g.ref.w != p.w || g.ref.h != p.h) continue
                val t = if (g.ref === p) Transform.IDENTITY to p.stars.size else Registration.align(g.ref.stars, p.stars)
                if (t != null && t.second >= 6) {
                    g.members += p to t.first; joined = true
                    if (options.distortion && g.ref !== p) Distortion.fit(g.ref.stars, p.stars, t.first, p.w, p.h)?.let { synchronized(distortions) { distortions[p] = it } }
                    break
                }
            }
            if (!joined) groups += Group(p).also { it.members += p to Transform.IDENTITY }
        }
        // Link groups through their overlaps (more stars, since only part of the field may be
        // shared), keeping the strongest links: a maximum spanning tree on matched stars. Any
        // pixel scale and a flipped sensor are allowed, so other telescopes join too.
        if (distortions.isNotEmpty()) {
            val d = distortions.values
            log("Lens distortion corrected in ${d.size} of ${prepared.size} subs: star misfit %.2f → %.2f px (half-size pixels), up to %.1f px at the edges.".format(
                d.map { it.rmsBefore }.average(), d.map { it.rmsAfter }.average(), d.maxOf { it.largest }))
        }
        log("Matched stars: ${groups.size} group(s) of subs that share a field" + (if (groups.size > 1) ", sizes " + groups.map { it.members.size }.sortedDescending().take(20).joinToString(", ") else "") + ".")
        val main = groups.maxBy { it.members.size }
        val linkable = groups.filter { it === main || it.members.size >= 2 || groups.size <= 20 }
        val links = HashMap<Pair<Group, Group>, Pair<Transform, Int>>()
        for (i in linkable.indices) for (j in i + 1 until linkable.size) {
            checkCancel()
            onProgress(Progress("Joining groups", i, linkable.size))
            val a = linkable[i]; val b = linkable[j]
            val l = Registration.align(a.ref.stars, b.ref.stars, maxStars = 60, scales = 0.2..5.0, allowMirror = true)?.takeIf { it.second >= 6 } ?: continue
            links[a to b] = l
            links[b to a] = l.first.inverse() to l.second
        }
        val toGroup = HashMap<Group, Transform>() // main-reference coords -> group-reference coords
        fun spanningTree() {
            toGroup.clear()
            toGroup[main] = Transform.IDENTITY
            while (true) {
                val best = links.entries.filter { (k, _) -> k.first in toGroup && k.second !in toGroup }.maxByOrNull { it.value.second } ?: break
                toGroup[best.key.second] = toGroup[best.key.first]!!.then(best.value.first)
            }
        }
        spanningTree()
        // A mosaic through one lens: straighten the panels with a shared radial distortion fitted
        // on their overlaps, so the seams line up all along. Panels of one camera and lens only.
        var lens: Lens? = null
        val sameLens = toGroup.keys.all { it.ref.w == main.ref.w && it.ref.h == main.ref.h } &&
            links.values.all { abs(it.first.scale - 1) < 0.03 && !it.first.mirrored }
        if (options.distortion && toGroup.size >= 2 && sameLens) {
            val pairs = links.keys.filter { (a, b) -> a in toGroup && b in toGroup && linkable.indexOf(a) < linkable.indexOf(b) }
            onProgress(Progress("Joining groups", linkable.size, linkable.size))
            Lens.fit(pairs.map { (a, b) -> Lens.Link(a.ref.stars, b.ref.stars, links[a to b]!!.first) }, main.ref.w, main.ref.h)?.let { fit ->
                lens = fit.lens
                for ((i, k) in pairs.withIndex()) {
                    val n = links[k]!!.second
                    links[k] = fit.links[i] to n
                    links[k.second to k.first] = fit.links[i].inverse() to n
                }
                spanningTree()
                log("Mosaic lens distortion corrected: star misfit where panels overlap %.2f → %.2f px (half-size pixels, %d stars), up to %.1f px in the corners.".format(
                    fit.lens.rmsBefore, fit.lens.rmsAfter, fit.lens.stars, fit.lens.largest))
            }
        }
        // Each sub's transform from its panel reference, for the lens to go between.
        val memberOf = java.util.IdentityHashMap<Prepared, Transform>()
        if (lens != null) for (g in groups) for ((p, t) in g.members) memberOf[p] = t
        /** The map from canvas to sub [p], whose linear part is [t]; [post] on to its stored data. */
        fun mappingOf(p: Prepared, t: Transform, post: Transform = Transform.IDENTITY): Mapping {
            val l = lens; val m = memberOf[p]
            return if (l != null && m != null) Mapping(t.then(m.inverse()), distortions[p], post, l, m) else Mapping(t, distortions[p], post)
        }
        // Canvas at the finest pixel scale among the groups.
        val baseScale = toGroup.values.maxOf { it.scale }.coerceAtLeast(1.0)
        val scopes = toGroup.values.map { (if (it.mirrored) "m" else "") + "%.2f".format(it.scale) }.distinct().size
        // Transforms from the half-size canvas to each frame's half-size (star) coordinates.
        val baseFrames = ArrayList<Pair<Prepared, Transform>>()
        for (g in groups) {
            val base = toGroup[g]
            if (base == null) {
                for ((p, _) in g.members) { skipped += "${p.name} (could not align)"; p.spill.release() }
                continue
            }
            for ((p, t) in g.members) baseFrames += p to Transform.scaling(1 / baseScale).then(base).then(t)
        }
        log("Linked ${toGroup.size} of ${groups.size} group(s), $scopes pixel scale(s). ${baseFrames.size} subs placed" + (if (baseFrames.size < prepared.size) ", ${prepared.size - baseFrames.size} could not be aligned" else "") + ".")
        if (baseFrames.size < 2) throw IOException("Not enough frames could be aligned (${baseFrames.size}). " + skipped.joinToString("; "))
        // Reference first, so the others can be matched to its star brightness.
        val ref = main.ref
        baseFrames.sortWith(compareBy<Pair<Prepared, Transform>> { it.first !== ref }.thenBy { it.first.index })
        val linkedGroups = groups.count { it in toGroup }

        // Canvas: the union of every frame's footprint.
        fun footprint(p: Prepared, t: Transform): DoubleArray {
            // Corners and edge middles, which a lens bows out.
            val xs = listOf(0.0, p.w - 1.0, 0.0, p.w - 1.0, (p.w - 1) / 2.0, (p.w - 1) / 2.0, 0.0, p.w - 1.0)
            val ys = listOf(0.0, 0.0, p.h - 1.0, p.h - 1.0, 0.0, p.h - 1.0, (p.h - 1) / 2.0, (p.h - 1) / 2.0)
            val l = lens; val m = memberOf[p]
            val px = DoubleArray(xs.size); val py = DoubleArray(xs.size)
            if (l != null && m != null) {
                val mi = m.inverse(); val inv = t.then(mi).inverse(); val o = DoubleArray(2)
                for (i in xs.indices) {
                    l.undistort(mi.x(xs[i], ys[i]), mi.y(xs[i], ys[i]), o)
                    px[i] = inv.x(o[0], o[1]); py[i] = inv.y(o[0], o[1])
                }
            } else {
                val inv = t.inverse()
                for (i in xs.indices) { px[i] = inv.x(xs[i], ys[i]); py[i] = inv.y(xs[i], ys[i]) }
            }
            return doubleArrayOf(px.min(), py.min(), px.max(), py.max())
        }
        val baseFps = baseFrames.map { footprint(it.first, it.second) }
        val bw0 = kotlin.math.ceil(baseFps.maxOf { it[2] }).toInt() - floor(baseFps.minOf { it[0] }).toInt() + 1
        val bh0 = kotlin.math.ceil(baseFps.maxOf { it[3] }).toInt() - floor(baseFps.minOf { it[1] }).toInt() + 1
        if (bw0.toLong() * bh0 > options.maxCanvasPixels) throw IOException("The frames spread over ${bw0}×${bh0} pixels, which is too big to stack on the phone. Stack fewer panels or telescopes at a time.")

        // Resolution: output pixels per half-size pixel. A colour camera's raw mosaic has twice the
        // half-size resolution; drizzle doubles that again.
        val colour = ref.bayer != null
        val wanted = when {
            options.average -> Resolution.HALF
            // Comet tracking is tuned for half-size pixels.
            options.comet -> Resolution.HALF.also { if (options.resolution != Resolution.HALF && colour) log("Comet mode stacks at half size.") }
            else -> options.resolution
        }
        fun resOf(r: Resolution) = when (r) { Resolution.HALF -> 1; Resolution.FULL, Resolution.AUTO -> if (colour) 2 else 1; Resolution.DRIZZLE -> if (colour) 4 else 2 }
        val diskBudget = options.diskBudget ?: minOf(workDir.usableSpace / 2, 50_000_000_000L)
        val memBudget = options.memoryBudget ?: SpillStore.defaultBudget()
        var resolution = if (wanted == Resolution.AUTO) Resolution.FULL else wanted
        while (resolution != Resolution.HALF) {
            val r = resOf(resolution)
            val pixels = bw0.toLong() * bh0 * r * r
            // Drizzle keeps no aligned copies; the others keep one per sub.
            val aligned = if (resolution == Resolution.DRIZZLE) 0L else baseFps.sumOf { ((it[2] - it[0] + 2) * (it[3] - it[1] + 2)).toLong() } * r * r * channels * 4
            val why = when {
                pixels > options.maxCanvasPixels -> "the canvas would be ${bw0 * r}×${bh0 * r} pixels"
                aligned > memBudget + diskBudget -> "the aligned subs would need %.1f GB".format(aligned / 1e9)
                else -> null
            } ?: break
            val lower = if (resolution == Resolution.DRIZZLE) Resolution.FULL else Resolution.HALF
            log("${resolution.label} left out: $why. Using ${lower.label} instead.")
            resolution = lower
        }
        val res = resOf(resolution)
        val canvasScale = baseScale * res
        val placedFrames = baseFrames.map { (p, t) -> p to Transform.scaling(1.0 / res).then(t) }
        val fps = placedFrames.map { footprint(it.first, it.second) }
        val ox = floor(fps.minOf { it[0] }).toInt(); val oy = floor(fps.minOf { it[1] }).toInt()
        val cw = kotlin.math.ceil(fps.maxOf { it[2] }).toInt() - ox + 1
        val chh = kotlin.math.ceil(fps.maxOf { it[3] }).toInt() - oy + 1
        log("Resolution: ${resolution.label}. Canvas ${cw}×${chh} pixels, scale %.2f.".format(canvasScale))
        val drizzle = resolution == Resolution.DRIZZLE
        // Drizzle matches brightness on a half-size copy of each sub ([lf] canvas pixels to one of its pixels).
        val lf = if (drizzle) res else 1

        // Reference stars on the canvas (the half-size grid for drizzle), for matching each frame's brightness to the reference.
        val refStars = ref.stars.take(40).map { s ->
            val o = doubleArrayOf(s.x, s.y)
            lens?.undistort(s.x, s.y, o)
            ((o[0] * canvasScale - ox) / lf) to ((o[1] * canvasScale - oy) / lf)
        }
        val aperture = 5.0 * canvasScale / lf
        val lw = (cw + lf - 1) / lf; val lh = (chh + lf - 1) / lf

        // Pass 2: debayer, warp onto the canvas, normalise, weight. The reference goes first, as every
        // other sub is matched to its brightness; the rest are done several at a time.
        class Aligned(val placed: Placed, val norm: Array<DoubleArray>)
        var refLoc: List<Pair<Double, Double>> = emptyList()
        var refFlux: List<DoubleArray> = emptyList()
        val live = if (onPreview != null) LiveStack(lw, lh, channels) else null
        val alignedCount = java.util.concurrent.atomic.AtomicInteger()
        fun align(idx: Int, p: Prepared, t: Transform): Aligned {
            onProgress(Progress("Aligning and matching brightness", alignedCount.getAndIncrement(), placedFrames.size, item = p.name))
            val fp = fps[idx]
            val bx0 = (floor(fp[0]).toInt() - ox).coerceAtLeast(0); val by0 = (floor(fp[1]).toInt() - oy).coerceAtLeast(0)
            val bx1 = (kotlin.math.ceil(fp[2]).toInt() - ox).coerceAtMost(cw - 1); val by1 = (kotlin.math.ceil(fp[3]).toInt() - oy).coerceAtMost(chh - 1)
            val bw = bx1 - bx0 + 1; val bh = by1 - by0 + 1
            val raw = p.spill.read()
            val half = if (p.bayer != null) debayerRaw(raw[0], p.dw, p.dh, p.bayer) else raw
            // The planes brightness is matched on, and on what grid: the canvas, or half-size for drizzle.
            val mx0 = bx0 / lf; val my0 = by0 / lf; val mw = minOf(lw - mx0, (bw + lf - 1) / lf + 1); val mh = minOf(lh - my0, (bh + lf - 1) / lf + 1)
            val warped: List<FloatArray> = when {
                drizzle -> { val tl = mappingOf(p, Transform.scaling(lf.toDouble()).then(t)); half.map { warp(it, p.w, p.h, tl, mx0 + ox / lf, my0 + oy / lf, mw, mh) } }
                resolution == Resolution.HALF || p.bayer == null && p.dw == p.w -> half.map { warp(it, p.w, p.h, mappingOf(p, t), bx0 + ox, by0 + oy, bw, bh) }
                else -> {
                    val full = if (p.bayer != null) debayerFull(raw[0], p.dw, p.dh, p.bayer) else raw
                    val td = mappingOf(p, t, toRaw(p))
                    full.map { warp(it, p.dw, p.dh, td, bx0 + ox, by0 + oy, bw, bh) }
                }
            }
            val ww = if (drizzle) mw else bw; val wh = if (drizzle) mh else bh
            val wx0 = if (drizzle) mx0 else bx0; val wy0 = if (drizzle) my0 else by0
            val loc = warped.map { locScale(it) }
            val flux = warped.map { pl -> DoubleArray(refStars.size) { i -> starFlux(pl, ww, wh, refStars[i].first - wx0, refStars[i].second - wy0, aperture) } }
            val k = DoubleArray(channels) { 1.0 }
            if (idx == 0) {
                refLoc = loc; refFlux = flux
            } else {
                for (c in 0 until channels) {
                    // Brightness ratio from the stars both frames see (photometric normalisation,
                    // which also matches colour between different sensors); else from the spread.
                    val ratios = refFlux[c].indices.mapNotNull { i ->
                        val a = refFlux[c][i]; val b = flux[c][i]
                        if (a.isFinite() && b.isFinite() && a > 0 && b > 0) a / b else null
                    }.sorted()
                    k[c] = if (ratios.size >= 5) ratios[ratios.size / 2]
                    else if (loc[c].second > 0) refLoc[c].second / loc[c].second else 1.0
                }
            }
            val nm = Array(channels) { c -> doubleArrayOf(k[c], refLoc[c].first - loc[c].first * k[c]) }
            if (live != null && onPreview != null) {
                val wn = p.noise * k[if (channels == 3) 1 else 0]
                live.add(warped, nm, wx0, wy0, ww, wh, if (wn > 0) 1.0 / (wn * wn) else 1.0)
                live.maybeShow(placedFrames.size, false, onPreview)
            }
            if (drizzle) {
                // The raw sub stays where it is; the combine samples it.
                val cfa = p.bayer?.let { b -> IntArray(4) { k -> when (b[k]) { 'R' -> 0; 'G' -> 1; else -> 2 } } }
                val fromCanvas = mappingOf(p, Transform(1.0, 0.0, 0.0, 1.0, ox.toDouble(), oy.toDouble()).then(t), toRaw(p))
                return Aligned(Placed(p.spill, bx0, by0, bw, bh, Drizzle(p.spill, p.dw, p.dh, fromCanvas, cfa)), nm)
            }
            p.spill.release()
            return Aligned(Placed(Spill.create(store, "al_$idx", warped), bx0, by0, bw, bh), nm)
        }
        checkCancel()
        val first = align(0, placedFrames[0].first, placedFrames[0].second)
        val rest = parallelMap(placedFrames.drop(1), threads, isCancelled) { i, (p, t) -> align(i + 1, p, t) }
        checkCancel()
        if (live != null && onPreview != null) live.maybeShow(placedFrames.size, true, onPreview)
        val aligned = listOf(first) + rest
        val placed = aligned.map { it.placed }
        val norm = aligned.map { it.norm }
        val noiseOf = placedFrames.map { it.first.noise }
        val totalExposure = placedFrames.sumOf { exposureOf(it.first.header) }
        val frameTimes = placedFrames.map { (p, _) -> Comet.timeOf(p.header, p.name) }
        if (store.toDisk > 0) log("${store.toDisk} sub(s) did not fit in memory and went to the work folder.")

        val frameWeights = DoubleArray(placed.size) { i ->
            val n = noiseOf[i] * norm[i][if (channels == 3) 1 else 0][0]
            if (n > 0) 1.0 / (n * n) else 1.0
        }

        val n = placed.size
        try {
            val gesd = GesdTable()
            var method = options.method
            var reason: String
            val trials = ArrayList<MethodTrial>()
            if (options.average) {
                reason = "Weighted average of $n stacked images, each weighted by 1/noise², so deeper stacks count for more. No pixel rejection, as that needs many frames."
            } else if (method == RejectMethod.AUTO) {
                onProgress(Progress("Comparing methods", 0, 1))
                if (n < 15) {
                    method = RejectMethod.WINSORIZED
                    reason = "$n frames is too few for Generalized ESD to be reliable, so Winsorized sigma clipping was used."
                } else {
                    val c = if (channels == 3) 1 else 0
                    for (m in listOf(RejectMethod.WINSORIZED, RejectMethod.GESDT)) trials += trial(placed, norm, frameWeights, cw, chh, c, m, gesd)
                    val ws = trials[0]; val gs = trials[1]
                    val gain = (ws.noise - gs.noise) / ws.noise
                    when {
                        gs.noise < ws.noise && !(gs.rejectedPercent > 2 * ws.rejectedPercent + 0.5 && gain < 0.01) -> {
                            method = RejectMethod.GESDT
                            reason = "Generalized ESD gave %.1f%% lower noise (rejecting %.1f%% vs %.1f%% of pixels).".format(gain * 100, gs.rejectedPercent, ws.rejectedPercent)
                        }
                        gs.noise < ws.noise -> {
                            method = RejectMethod.WINSORIZED
                            reason = "Both gave similar noise, but Generalized ESD rejected far more data (%.1f%% vs %.1f%%), so Winsorized was kept.".format(gs.rejectedPercent, ws.rejectedPercent)
                        }
                        else -> {
                            method = RejectMethod.WINSORIZED
                            reason = "Winsorized sigma clipping gave %.1f%% lower noise (rejecting %.1f%% vs %.1f%% of pixels).".format(-gain * 100, ws.rejectedPercent, gs.rejectedPercent)
                        }
                    }
                }
            } else {
                reason = "${method.label} was chosen manually."
            }

            log("Method: ${method.label}. $reason")
            val rejected = AtomicLong(); val total = AtomicLong()

            // Full combine, strip by strip. [set] is the aligned subs, or copies of them shifted
            // onto the comet; [countRejects] adds to the rejection count reported for the stack.
            fun combineAll(set: List<Placed>, stage: String, countRejects: Boolean, median: Boolean = false): Pair<List<FloatArray>, IntArray> {
                run {
                    val plane = cw * chh
                    val result = List(channels) { FloatArray(plane) }
                    val coverage = IntArray(plane)
                    val rj = if (countRejects) rejected else AtomicLong(); val tt = if (countRejects) total else AtomicLong()
                    // As many rows at a time as memory allows: each strip reads a little of every sub, and
                    // its rows are combined in parallel, so one-row strips (many subs, small heap) are slow.
                    val stripRows = (stripBudgetFloats() / (n.toLong() * cw)).toInt().coerceIn(1, 512)
                    val strips = (chh + stripRows - 1) / stripRows
                    log("$stage: $n subs, $stripRows row(s) at a time, $strips strip(s) per colour.")
                    val label = stage + if (channels == 3) " (red, green, blue)" else ""
                    for (c in 0 until channels) for (s in 0 until strips) {
                        checkCancel()
                        onProgress(Progress(label, c * strips + s, channels * strips, percent = true))
                        val y0 = s * stripRows; val y1 = minOf(chh, y0 + stripRows)
                        val buf = readStrip(set, norm, c, cw, y0, y1)
                        combineRows(buf, n, cw, y0, y1, frameWeights, method, gesd, result[c], rj, tt, coverage, reject = !options.average, median = median)
                    }
                    return result to coverage
                }
            }

            val (stars, coverage) = combineAll(placed, "Combining $n subs", true)
            if (drizzle) fillHoles(stars, cw, chh).let { if (it > 0) log("Drizzle: $it pixel(s) that no sub covered in some colour were filled from their neighbours.") }
            val comet = if (options.comet && !options.average) {
                cometStack(CometJob(placed, norm, frameTimes, placedFrames.map { it.first.index }, channels, cw, chh, ::checkCancel, onProgress, log, store, threads), stars) { set, stage, median -> combineAll(set, stage, false, median).first }
            } else null
            val result = if (comet?.model != null) comet.starsOnly!!.mapIndexed { c, p -> FloatArray(p.size) { i -> p[i] + comet.model[c][i] } } else stars

            // Trim the thin, noisy wedges that only a few frames reach (rotation, dithering).
            val covered = coverage.filter { it > 0 }.sorted()
            val minCover = maxOf(1, (0.25 * (covered.getOrNull(covered.size / 2) ?: 1)).toInt())
            var x0 = cw; var x1 = -1; var y0 = chh; var y1 = -1
            for (y in 0 until chh) for (x in 0 until cw) {
                val i = y * cw + x
                if (coverage[i] < minCover) { for (p in result) p[i] = Float.NaN; continue }
                if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
            }
            if (x1 < x0) throw IOException("Nothing left after stacking")
            val ow = x1 - x0 + 1; val oh = y1 - y0 + 1
            fun cut(p: FloatArray) = FloatArray(ow * oh) { i -> val j = (y0 + i / ow) * cw + x0 + i % ow; if (coverage[j] < minCover) Float.NaN else p[j] }
            val cropped = result.map(::cut)
            val cov = IntArray(ow * oh) { i -> coverage[(y0 + i / ow) * cw + x0 + i % ow] }
            val cometOut = comet?.let { c ->
                CometOutput(c.found, c.message, c.cometOnly?.map(::cut), c.starsOnly?.map(::cut), c.nucleusX - x0, c.nucleusY - y0, c.pixelsPerHour, c.tracked, c.angleDegrees)
            }
            log("Stacked $n subs into ${ow}×${oh}, %.0f s total exposure, %.2f%% of pixels rejected.".format(totalExposure, if (total.get() > 0) 100.0 * rejected.get() / total.get() else 0.0))
            val gradient = when {
                !options.removeGradient -> null
                cometOut != null -> null.also { log("Gradient removal: skipped in comet mode, where the comet's coma would be mistaken for sky.") }
                else -> {
                    checkCancel()
                    onProgress(Progress("Removing gradients", 0, 1))
                    Background.remove(cropped, ow, oh).also { log(it?.describe() ?: "Gradient removal: not enough clear sky to fit, left as it was.") }
                }
            }
            val solution = if (options.plateSolve) {
                checkCancel()
                onProgress(Progress("Plate solving", 0, 1))
                plateSolve(cropped[if (channels == 3) 1 else 0], ow, oh, ref.header, if (options.average) null else (if (ref.bayer != null) 2.0 else 1.0) / canvasScale, options.gaia, log)
            } else null
            val colourCal = if (options.colourCalibrate && channels == 3 && solution != null && cometOut == null) {
                checkCancel()
                onProgress(Progress("Calibrating colour", 0, 1))
                // Deeper Gaia stars when asked for (the brightest 2000, which measure well); else the bundled ones.
                val deep = options.gaia?.let { g -> runCatching { g.cone(solution.centre.first, solution.centre.second, solution.radius, log) }.getOrNull()?.take(2000) }
                runCatching { app.fitsmate.core.sky.ColourCalibration.calibrate(cropped, ow, oh, solution.wcs, deep, log) }
                    .onFailure { log("Colour calibration failed: ${it.message ?: it.javaClass.simpleName}") }.getOrNull()
                    ?.also { log(it.describe()) }
            } else null
            onProgress(Progress("Done", 1, 1))
            return Result(ow, oh, cropped, ref.header, method, if (cometOut != null) "$reason ${cometOut.message}" else reason, trials, n, skipped,
                if (total.get() > 0) 100.0 * rejected.get() / total.get() else 0.0, totalExposure, ref.name,
                frameWidth = (ref.w * canvasScale).toInt(), frameHeight = (ref.h * canvasScale).toInt(), panels = linkedGroups,
                originX = ox + x0, originY = oy + y0, coverage = cov, scale = canvasScale, scopes = scopes, comet = cometOut,
                threads = threads, subsToDisk = store.toDisk,
                wcs = solution?.wcs, fieldObjects = solution?.objects.orEmpty().map { it.name },
                gradientRemoved = gradient?.gradientPercent?.max(), colourStars = colourCal?.stars ?: 0)
        } finally {
            placed.forEach { it.spill.release() }
            workDir.listFiles()?.forEach { it.delete() }
        }
    }

    /** What a planetary stack adds: the unsharpened average, and how many frames the video had. */
    data class PlanetaryInfo(val linear: List<FloatArray>, val framesTotal: Int, val sharpening: String)

    private class CometJob(
        val placed: List<Placed>, val norm: List<Array<DoubleArray>>, val times: List<Double?>, val inputIndex: List<Int>, val channels: Int, val cw: Int, val ch: Int,
        val checkCancel: () -> Unit, val onProgress: (Progress) -> Unit, val log: (String) -> Unit,
        val store: SpillStore, val threads: Int,
    )

    private class CometRun(
        val found: Boolean, val message: String,
        val cometOnly: List<FloatArray>? = null, val starsOnly: List<FloatArray>? = null, val model: List<FloatArray>? = null,
        val nucleusX: Double = 0.0, val nucleusY: Double = 0.0, val pixelsPerHour: Double = 0.0, val tracked: Int = 0, val angleDegrees: Double = 0.0,
    )

    /**
     * Comet mode, after the star-aligned stack [stars] is made: find the comet's motion, follow its
     * nucleus through the subs, stack on the nucleus with the stars taken out, then stack the stars
     * again with the comet taken out. [combine] stacks a set of aligned subs with rejection.
     */
    private fun cometStack(job: CometJob, stars: List<FloatArray>, combine: (List<Placed>, String, Boolean) -> List<FloatArray>): CometRun {
        val placed = job.placed; val n = placed.size; val cw = job.cw; val ch = job.ch; val log = job.log
        val lumC = if (job.channels == 3) 1 else 0
        if (n < 3) return CometRun(false, "Comet mode needs at least 3 subs, so this is a normal star-aligned stack.").also { log(it.message) }

        // Time of each sub: capture time when every sub has one, else the order they were taken in.
        val known = job.times.filterNotNull()
        val timed = known.size == n && known.distinct().size > 1
        val t0 = known.minOrNull() ?: 0.0
        val t = DoubleArray(n) { if (timed) job.times[it]!! - t0 else job.inputIndex[it].toDouble() }
        log(if (timed) "Comet: subs span %.1f minutes (capture times from the FITS headers or file names).".format((t.max() - t.min()) / 60)
            else "Comet: the subs carry no capture times, so their order (by file name) is used as time.")
        val order = (0 until n).sortedBy { t[it] }

        fun lumOf(i: Int): FloatArray {
            val pl = placed[i]
            val out = FloatArray(pl.w * pl.h)
            pl.spill.range(lumC, 0, pl.w * pl.h).get(out)
            val k = job.norm[i][lumC][0]; val add = job.norm[i][lumC][1]
            for (j in out.indices) out[j] = (out[j] * k + add).toFloat()
            return out
        }
        /** Median of the luminance of subs [idx], on the canvas. */
        fun medianOf(idx: List<Int>): FloatArray {
            val planes = idx.map { i ->
                job.checkCancel()
                val pl = placed[i]; val l = lumOf(i)
                FloatArray(cw * ch) { Float.NaN }.also { a -> for (y in 0 until pl.h) System.arraycopy(l, y * pl.w, a, (pl.y0 + y) * cw + pl.x0, pl.w) }
            }
            val vals = FloatArray(planes.size)
            return FloatArray(cw * ch) { j ->
                var m = 0
                for (p in planes) { val v = p[j]; if (v.isFinite()) vals[m++] = v }
                if (m == 0) Float.NaN else { java.util.Arrays.sort(vals, 0, m); vals[m / 2] }
            }
        }

        // 1. The comet's motion: compare the first few subs with the last few. Stars cancel, the
        //    comet shows where it was at each end. Fewer subs per end catch a fast comet before it
        //    smears; more beat the noise of a faint one.
        job.onProgress(Progress("Finding the comet", 0, 1))
        var model: DoubleArray? = null // x = a + b t, y = c + d t
        var how = ""
        val ends = listOf((n / 10).coerceIn(1, 5), 1).distinct()
        for (k in ends) {
            val e = order.take(k); val l = order.takeLast(k)
            if (e.intersect(l.toSet()).isNotEmpty()) continue
            val m = Comet.findMotion(medianOf(e), medianOf(l), cw, ch) ?: continue
            val te = e.map { t[it] }.average(); val tl = l.map { t[it] }.average()
            if (tl == te) continue
            val bx = (m.second.x - m.first.x) / (tl - te); val by = (m.second.y - m.first.y) / (tl - te)
            model = doubleArrayOf(m.first.x - bx * te, bx, m.first.y - by * te, by)
            how = "found by comparing the first and last ${if (k == 1) "sub" else "$k subs"} (%.0f sigma)".format(m.third)
            break
        }
        // 2. Fallback: the brightest fuzzy objects in the first subs, followed sub to sub; the comet
        //    is the one that moves against the stars in a straight line.
        if (model == null) {
            val first = medianOf(order.take((n / 10).coerceIn(1, 5)))
            val wide = Comet.smooth(first, cw, ch, 4.0)
            val (bg, sigma) = Comet.stats(wide)
            for (cand in Comet.peaks(wide, cw, ch, bg + 5 * sigma, 6, sep = 15.0)) {
                job.checkCancel()
                var px = cand.x; var py = cand.y
                val tx = DoubleArray(n); val ty = DoubleArray(n); val ok = BooleanArray(n)
                for (i in order) {
                    val pl = placed[i]
                    val p = Comet.nucleusNear(lumOf(i), pl.w, pl.h, px - pl.x0, py - pl.y0, 8, 2.5) ?: continue
                    px = p.x + pl.x0; py = p.y + pl.y0
                    tx[i] = px; ty[i] = py; ok[i] = true
                }
                if (ok.count { it } < maxOf(3, n / 2)) continue
                val fx = Comet.fitLine(t, tx, ok); val fy = Comet.fitLine(t, ty, ok)
                val moved = kotlin.math.hypot(fx.second, fy.second) * (t.max() - t.min())
                if (moved < 2) continue
                model = doubleArrayOf(fx.first, fx.second, fy.first, fy.second)
                how = "found as the brightest fuzzy object that moves against the stars"
                break
            }
        }
        if (model == null) {
            return CometRun(false, "No moving comet was found: it is either too faint to follow or moved less than about 2 pixels during the session, and then the star-aligned stack already shows it sharp.").also { log("Comet: " + it.message) }
        }

        // 3. Follow the nucleus sub by sub near where the motion puts it, then fit a straight line
        //    to time (a comet moves steadily over a night), which smooths out seeing and noise.
        val xs = DoubleArray(n); val ys = DoubleArray(n); val ok = BooleanArray(n)
        for ((k, i) in order.withIndex()) {
            job.checkCancel()
            job.onProgress(Progress("Following the comet", k, n))
            val pl = placed[i]
            val ex = model[0] + model[1] * t[i]; val ey = model[2] + model[3] * t[i]
            val p = Comet.nucleusNear(lumOf(i), pl.w, pl.h, ex - pl.x0, ey - pl.y0, 6) ?: continue
            xs[i] = p.x + pl.x0; ys[i] = p.y + pl.y0; ok[i] = true
        }
        val fx = Comet.fitLine(t, xs, ok); val fy = Comet.fitLine(t, ys, ok)
        val tracked = (0 until n).count { fx.third[it] && fy.third[it] }
        if (tracked >= maxOf(3, (0.4 * n).toInt())) {
            model = doubleArrayOf(fx.first, fx.second, fy.first, fy.second)
        } else {
            log("Comet: the nucleus could be measured in only $tracked of $n subs, so the motion from step 1 is used.")
        }
        val m = model
        val posX = DoubleArray(n) { m[0] + m[1] * t[it] }; val posY = DoubleArray(n) { m[2] + m[3] * t[it] }
        val moved = kotlin.math.hypot(m[1], m[3]) * (t.max() - t.min())
        val perHour = if (timed) kotlin.math.hypot(m[1], m[3]) * 3600 else Double.NaN
        val angle = Math.toDegrees(kotlin.math.atan2(m[3], m[1]))
        log("Comet: $how. Nucleus followed in $tracked of $n subs; it moved %.1f pixels over the session".format(moved) +
            (if (timed) " (%.1f pixels per hour)".format(perHour) else "") + ", direction %.0f°.".format(angle))
        if (moved < 1.0) {
            return CometRun(false, "The comet moved only %.1f pixels during the session, so the star-aligned stack already shows it sharp.".format(moved)).also { log("Comet: " + it.message) }
        }
        // Offsets from the reference sub (index 0): the comet stack puts the nucleus where it was then.
        val offX = DoubleArray(n) { posX[it] - posX[0] }; val offY = DoubleArray(n) { posY[it] - posY[0] }

        /**
         * Copies of the aligned subs, minus [sub] (canvas images, normalised units) sampled
         * [subShift] away, then moved by [shift] so that output (x, y) shows sub (x + dx, y + dy).
         */
        fun derive(tag: String, stage: String, sub: List<FloatArray>?, subShift: Boolean, shift: Boolean): List<Placed> = parallelMap(placed, job.threads) { i, pl ->
            job.checkCancel()
            job.onProgress(Progress(stage, i, n))
            val src = pl.spill.copy()
            if (sub != null) for (c in 0 until job.channels) {
                val k = job.norm[i][c][0]; val p = src[c]; val model = sub[c]
                for (y in 0 until pl.h) for (x in 0 until pl.w) {
                    val X = pl.x0 + x; val Y = pl.y0 + y
                    val v = if (subShift) Comet.sample(model, cw, ch, X - offX[i], Y - offY[i]) else model[Y * cw + X]
                    if (v.isFinite() && v != 0f) p[y * pl.w + x] = (p[y * pl.w + x] - v / k).toFloat()
                }
            }
            val out = "${tag}_$i"
            if (!shift || (offX[i] == 0.0 && offY[i] == 0.0)) {
                Placed(Spill.create(job.store, out, src), pl.x0, pl.y0, pl.w, pl.h)
            } else {
                val sx = offX[i]; val sy = offY[i]
                val nx0 = floor(pl.x0 - sx).toInt().coerceIn(0, cw - 1); val ny0 = floor(pl.y0 - sy).toInt().coerceIn(0, ch - 1)
                val nx1 = kotlin.math.ceil(pl.x0 + pl.w - 1 - sx).toInt().coerceIn(0, cw - 1); val ny1 = kotlin.math.ceil(pl.y0 + pl.h - 1 - sy).toInt().coerceIn(0, ch - 1)
                val bw = nx1 - nx0 + 1; val bh = ny1 - ny0 + 1
                val moved2 = src.map { p -> FloatArray(bw * bh) { j -> Comet.sample(p, pl.w, pl.h, nx0 + j % bw + sx - pl.x0, ny0 + j / bw + sy - pl.y0) } }
                Placed(Spill.create(job.store, out, moved2), nx0, ny0, bw, bh)
            }
        }
        fun dropFiles(set: List<Placed>) = set.forEach { it.spill.release() }

        val nx = posX[0]; val ny = posY[0]
        val maxR = 0.45 * minOf(cw, ch)
        /** The comet alone in a comet-aligned stack: its outline above the sky, zero elsewhere. */
        fun cometModel(k: List<FloatArray>): Pair<List<FloatArray>, Int> {
            val region = Comet.region(k[lumC], cw, ch, nx, ny, maxR)
            return k.map { p ->
                val bg = Comet.stats(p).first
                FloatArray(p.size) { j -> val v = p[j]; if (region[j] && v.isFinite()) (v - bg).toFloat() else 0f }
            } to region.count { it }
        }

        // 4. A first comet-aligned stack, as a median so star trails can't survive in it. It is
        //    only used to take the comet out of the subs for modelling the stars.
        val first = derive("cm", "Shifting subs onto the comet", null, subShift = false, shift = true)
        val roughComet = cometModel(combine(first, "Comet-aligned median", true)).first
        dropFiles(first)
        // 5. Stars without the comet, then the stars alone: the compact light in that stack.
        val roughSet = derive("rs", "Removing the comet from each sub", roughComet, subShift = true, shift = false)
        val roughStars = combine(roughSet, "Star stack without the comet (first pass)", false)
        dropFiles(roughSet)
        job.onProgress(Progress("Modelling the stars", 0, 1))
        val starModel = Comet.compactLight(roughStars, lumC, cw, ch)
        // 6. Comet only: subs minus the stars, shifted onto the nucleus and stacked with rejection,
        //    which takes out what is left of the stars and any satellite trails.
        val noStars = derive("cs", "Removing stars, shifting onto the comet", starModel, subShift = false, shift = true)
        val cometOnly = combine(noStars, "Comet stack without stars", false)
        dropFiles(noStars)
        val (cometM, area) = cometModel(cometOnly)
        // 7. Stars only: subs minus this cleaner comet where it was in each, stacked on the stars.
        val noComet = derive("ss", "Removing the comet from each sub", cometM, subShift = true, shift = false)
        val starsOnly = combine(noComet, "Star stack without the comet", false)
        dropFiles(noComet)
        log("Comet: outlined over $area pixels; stars removed from the comet stack and the comet from the star stack, then the two were added.")
        val msg = "Comet stacked on its nucleus ($how; moved %.1f px%s), stars and comet both sharp.".format(moved, if (timed) ", %.1f px/hour".format(perHour) else "")
        return CometRun(true, msg, cometOnly, starsOnly, cometM, nx, ny, perHour, tracked, angle)
    }

    private fun trial(placed: List<Placed>, norm: List<Array<DoubleArray>>, weights: DoubleArray, w: Int, h: Int, c: Int, method: RejectMethod, gesd: GesdTable): MethodTrial {
        // Eight 16-row strips spread down the canvas, away from the edges.
        val n = placed.size
        val rows = minOf(16, h / 10).coerceAtLeast(1)
        val noises = ArrayList<Double>()
        val rejected = AtomicLong(); val total = AtomicLong()
        for (k in 1..8) {
            val y0 = (h * k / 9 - rows / 2).coerceIn(0, h - rows)
            val out = FloatArray(w * h)
            val buf = readStrip(placed, norm, c, w, y0, y0 + rows)
            combineRows(buf, n, w, y0, y0 + rows, weights, method, gesd, out, rejected, total, null)
            val d = ArrayList<Double>()
            for (y in y0 until y0 + rows) for (x in 0 until w - 1) {
                val a = out[y * w + x]; val b = out[y * w + x + 1]
                if (a.isFinite() && b.isFinite()) d += (a - b).toDouble()
            }
            if (d.size > 10) noises += mad(d) / sqrt(2.0)
        }
        val noise = if (noises.isEmpty()) Double.MAX_VALUE else noises.sorted()[noises.size / 2]
        return MethodTrial(method, noise, if (total.get() > 0) 100.0 * rejected.get() / total.get() else 0.0)
    }

    /** Rows [y0, y1) of channel [c] across the canvas from every frame, normalised; layout [row][x][frame]. */
    private fun readStrip(placed: List<Placed>, norm: List<Array<DoubleArray>>, c: Int, cw: Int, y0: Int, y1: Int): FloatArray {
        val n = placed.size
        val rows = y1 - y0
        val buf = FloatArray(rows * cw * n) { Float.NaN }
        // Each sub fills its own slots, so they can be read side by side.
        IntStream.range(0, n).parallel().forEach { i ->
            val pl = placed[i]
            val a = maxOf(y0, pl.y0); val b = minOf(y1, pl.y0 + pl.h)
            if (a >= b) return@forEach
            val dz = pl.drizzle
            if (dz != null) { drizzleRows(dz, pl, c, norm[i][c], cw, y0, a, b, n, i, buf); return@forEach }
            val fb = pl.spill.range(c, (a - pl.y0) * pl.w, (b - a) * pl.w)
            val k = norm[i][c][0]; val add = norm[i][c][1]
            for (y in a until b) {
                val rowOff = (y - a) * pl.w
                val dst = (y - y0) * cw + pl.x0
                for (x in 0 until pl.w) {
                    val v = fb.get(rowOff + x)
                    if (v.isFinite()) buf[(dst + x) * n + i] = (v * k + add).toFloat()
                }
            }
        }
        return buf
    }

    /**
     * Bayer drizzle, rows [a, b) of channel [c] for one sub: each canvas pixel takes the raw pixel
     * it falls on, if that pixel is of colour [c] (with a mono sub, any pixel). No interpolation, so
     * nothing is blurred; other subs, dithered a little, fill the colours this one lacks.
     */
    private fun drizzleRows(dz: Drizzle, pl: Placed, c: Int, nm: DoubleArray, cw: Int, y0: Int, a: Int, b: Int, n: Int, i: Int, buf: FloatArray) {
        val t = dz.toRaw
        // The raw rows these canvas rows can reach (an affine map: its extremes are at the corners;
        // a distortion correction can move them a little further).
        val ys = listOf(pl.x0 to a, pl.x0 + pl.w to a, pl.x0 to b, pl.x0 + pl.w to b).map { (x, y) -> t.affineY(x.toDouble(), y.toDouble()) }
        val slack = t.slack
        val r0 = (floor(ys.min() - slack).toInt() - 1).coerceIn(0, dz.h - 1); val r1 = (kotlin.math.ceil(ys.max() + slack).toInt() + 1).coerceIn(0, dz.h - 1)
        val q = DoubleArray(2)
        if (r1 < r0) return
        val rows = dz.raw.range(0, r0 * dz.w, (r1 - r0 + 1) * dz.w)
        val k = nm[0]; val add = nm[1]
        val cfa = dz.cfa
        for (y in a until b) {
            val dst = (y - y0) * cw
            for (x in pl.x0 until pl.x0 + pl.w) {
                t.map(x.toDouble(), y.toDouble(), q)
                val ix = kotlin.math.round(q[0]).toInt(); val iy = kotlin.math.round(q[1]).toInt()
                if (ix < 0 || iy < r0 || ix >= dz.w || iy > r1) continue
                if (cfa != null && cfa[(iy and 1) * 2 + (ix and 1)] != c) continue
                val v = rows.get((iy - r0) * dz.w + ix)
                if (v.isFinite()) buf[(dst + x) * n + i] = (v * k + add).toFloat()
            }
        }
    }

    private fun combineRows(buf: FloatArray, n: Int, w: Int, y0: Int, y1: Int, weights: DoubleArray, method: RejectMethod, gesd: GesdTable, out: FloatArray, rejected: AtomicLong, total: AtomicLong, coverage: IntArray?, reject: Boolean = true, median: Boolean = false) {
        IntStream.range(0, y1 - y0).parallel().forEach { r ->
            val comb = Combiner(n, gesd)
            val vals = FloatArray(n)
            var rej = 0L; var tot = 0L
            for (x in 0 until w) {
                System.arraycopy(buf, (r * w + x) * n, vals, 0, n)
                val i = (y0 + r) * w + x
                out[i] = comb.combine(vals, weights, n, method, reject, median)
                rej += comb.lastRejected
                tot += comb.lastCount
                // The most subs any colour had here (drizzle fills each colour from different subs).
                if (coverage != null && comb.lastCount > coverage[i]) coverage[i] = comb.lastCount
            }
            rejected.addAndGet(rej); total.addAndGet(tot)
        }
    }

    companion object {
        /**
         * The stacking engine's version, raised whenever a change alters what a stack looks like,
         * so stacks made before and after can be told apart: in the file name ([VERSION_TAG]) and
         * the FITS header (STACKVER). Stacks without it are version 1.
         *
         * 2: cosmetic correction, gradient removal, photometric colour calibration, lens distortion
         * (subs and mosaic panels), dark scaling, Tycho-2 plate solving, planetary mode.
         */
        const val ENGINE_VERSION = 2
        const val VERSION_TAG = "_v$ENGINE_VERSION"

        /** Floats for one strip of every sub: a sixth of the heap, between 16 MB and 1.6 GB. */
        fun stripBudgetFloats(): Long = (Runtime.getRuntime().maxMemory() / 6 / 4).coerceIn(4_000_000L, 400_000_000L)

        /** Half-size (superpixel) planes from a raw Bayer mosaic. */
        fun debayerRaw(raw: FloatArray, w: Int, h: Int, bayer: String): List<FloatArray> {
            val ow = w / 2; val oh = h / 2
            val r = FloatArray(ow * oh); val g = FloatArray(ow * oh); val b = FloatArray(ow * oh)
            for (y in 0 until oh) for (x in 0 until ow) {
                var gs = 0f
                for (k in 0 until 4) {
                    val v = raw[(2 * y + k / 2) * w + 2 * x + k % 2]
                    when (bayer[k]) { 'R' -> r[y * ow + x] = v; 'B' -> b[y * ow + x] = v; else -> gs += v }
                }
                g[y * ow + x] = gs / 2
            }
            return listOf(r, g, b)
        }

        /**
         * Full-resolution debayer (Malvar, He and Cutler's gradient-corrected interpolation): each
         * missing colour is interpolated from its neighbours and corrected by the local change in the
         * colour that is there, which keeps detail and avoids colour fringes on stars.
         */
        fun debayerFull(raw: FloatArray, w: Int, h: Int, bayer: String): List<FloatArray> {
            val r = FloatArray(w * h); val g = FloatArray(w * h); val b = FloatArray(w * h)
            // Mirror at the edges, two pixels at a time so the Bayer colours stay in step.
            fun px(x: Int, y: Int): Float {
                var xx = x; var yy = y
                if (xx < 0) xx = -xx else if (xx >= w) xx = 2 * (w - 1) - xx
                if (yy < 0) yy = -yy else if (yy >= h) yy = 2 * (h - 1) - yy
                xx = xx.coerceIn(0, w - 1); yy = yy.coerceIn(0, h - 1)
                return raw[yy * w + xx]
            }
            val colourAt = IntArray(4) { k -> when (bayer[k]) { 'R' -> 0; 'G' -> 1; else -> 2 } }
            IntStream.range(0, h).parallel().forEach { y ->
                for (x in 0 until w) {
                    val i = y * w + x
                    val c = colourAt[(y and 1) * 2 + (x and 1)]
                    val v = raw[i]
                    val inner = x >= 2 && y >= 2 && x < w - 2 && y < h - 2
                    fun p(dx: Int, dy: Int) = if (inner) raw[i + dy * w + dx] else px(x + dx, y + dy)
                    val cross = p(-1, 0) + p(1, 0) + p(0, -1) + p(0, 1)
                    val far = p(-2, 0) + p(2, 0) + p(0, -2) + p(0, 2)
                    if (c == 1) {
                        g[i] = v
                        // Green pixel: red and blue sit left/right in one direction and above/below in the other.
                        val rowIsRed = colourAt[(y and 1) * 2 + ((x + 1) and 1)] == 0
                        val diag = p(-1, -1) + p(1, -1) + p(-1, 1) + p(1, 1)
                        val horiz = (5 * v + 4 * (p(-1, 0) + p(1, 0)) - (p(-2, 0) + p(2, 0)) - diag + 0.5f * (p(0, -2) + p(0, 2))) / 8
                        val vert = (5 * v + 4 * (p(0, -1) + p(0, 1)) - (p(0, -2) + p(0, 2)) - diag + 0.5f * (p(-2, 0) + p(2, 0))) / 8
                        if (rowIsRed) { r[i] = horiz; b[i] = vert } else { b[i] = horiz; r[i] = vert }
                    } else {
                        val green = (4 * v + 2 * cross - far) / 8
                        val diag = p(-1, -1) + p(1, -1) + p(-1, 1) + p(1, 1)
                        val other = (6 * v + 2 * diag - 1.5f * far) / 8
                        g[i] = green
                        if (c == 0) { r[i] = v; b[i] = other } else { b[i] = v; r[i] = other }
                    }
                }
            }
            return listOf(r, g, b)
        }

        /**
         * Fills pixels no sub covered in one colour (with drizzle and few subs) from the mean of
         * that colour around them, where the pixel has data in another colour. Returns how many.
         */
        fun fillHoles(planes: List<FloatArray>, w: Int, h: Int): Int {
            var filled = 0
            val inside = BooleanArray(w * h) { i -> planes.any { it[i].isFinite() } }
            for (p in planes) for (pass in 0 until 3) {
                val src = p.copyOf()
                val rad = pass + 1
                for (y in 0 until h) for (x in 0 until w) {
                    val i = y * w + x
                    if (src[i].isFinite() || !inside[i]) continue
                    var sum = 0.0; var m = 0
                    for (dy in -rad..rad) for (dx in -rad..rad) {
                        val xx = x + dx; val yy = y + dy
                        if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue
                        val v = src[yy * w + xx]; if (v.isFinite()) { sum += v; m++ }
                    }
                    if (m >= 2) { p[i] = (sum / m).toFloat(); filled++ }
                }
            }
            return filled
        }

        /** Superpixel debayer: one RGB pixel per 2x2 Bayer cell (greens averaged). */
        fun debayer(im: Fits.Image): Triple<Int, Int, List<FloatArray>> {
            val bayer = im.bayer ?: return Triple(im.width, im.height, im.planes)
            return Triple(im.width / 2, im.height / 2, debayerRaw(im.planes[0], im.width, im.height, bayer))
        }

        /** Bilinear resample of [src] onto the reference grid; outside pixels become NaN. */
        fun warp(src: FloatArray, w: Int, h: Int, t: Transform, ox: Int = 0, oy: Int = 0, ow: Int = w, oh: Int = h): FloatArray =
            warp(src, w, h, Mapping(t), ox, oy, ow, oh)

        fun warp(src: FloatArray, w: Int, h: Int, t: Mapping, ox: Int = 0, oy: Int = 0, ow: Int = w, oh: Int = h): FloatArray {
            if (t.isIdentity && ox == 0 && oy == 0 && ow == w && oh == h) return src.copyOf()
            val out = FloatArray(ow * oh)
            val q = DoubleArray(2)
            for (y in 0 until oh) for (x in 0 until ow) {
                val rx = (x + ox).toDouble(); val ry = (y + oy).toDouble()
                t.map(rx, ry, q)
                val sx = q[0]; val sy = q[1]
                val x0 = floor(sx).toInt(); val y0 = floor(sy).toInt()
                if (x0 < 0 || y0 < 0 || x0 >= w - 1 || y0 >= h - 1) { out[y * ow + x] = Float.NaN; continue }
                val fx = (sx - x0).toFloat(); val fy = (sy - y0).toFloat()
                val i = y0 * w + x0
                val top = src[i] + (src[i + 1] - src[i]) * fx
                val bot = src[i + w] + (src[i + w + 1] - src[i + w]) * fx
                out[y * ow + x] = top + (bot - top) * fy
            }
            return out
        }

        /** Background-subtracted flux in a circular aperture, or NaN if it runs off the data. */
        fun starFlux(p: FloatArray, w: Int, h: Int, cx: Double, cy: Double, r: Double): Double {
            val ro = r + 4
            if (cx - ro < 0 || cy - ro < 0 || cx + ro >= w - 1 || cy + ro >= h - 1) return Double.NaN
            var sum = 0.0; var n = 0
            val bg = ArrayList<Double>()
            for (y in floor(cy - ro).toInt()..kotlin.math.ceil(cy + ro).toInt()) for (x in floor(cx - ro).toInt()..kotlin.math.ceil(cx + ro).toInt()) {
                val d = kotlin.math.hypot(x - cx, y - cy)
                val v = p[y * w + x]
                if (d <= r) { if (!v.isFinite()) return Double.NaN; sum += v; n++ }
                else if (d in r + 1.5..ro && v.isFinite()) bg += v.toDouble()
            }
            if (bg.size < 8) return Double.NaN
            bg.sort()
            return sum - n * bg[bg.size / 2]
        }

        /** Robust location (median) and scale (MAD) from a sample of the finite pixels. */
        fun locScale(p: FloatArray): Pair<Double, Double> {
            val step = maxOf(1, p.size / 200_000)
            val s = DoubleArray(p.size / step + 1)
            var m = 0
            var i = 0
            while (i < p.size) { val v = p[i]; if (v.isFinite()) s[m++] = v.toDouble(); i += step }
            if (m == 0) return 0.0 to 1.0
            java.util.Arrays.sort(s, 0, m)
            val med = s[m / 2]
            return med to 1.4826 * mad(s, m, med)
        }

        /** Sky noise from neighbouring-pixel differences, which ignores gradients and nebulosity. */
        fun diffNoise(p: FloatArray, w: Int, h: Int): Double {
            val step = maxOf(1, (w * h) / 100_000)
            val d = DoubleArray((w * h) / step + 1)
            var m = 0
            var i = 0
            while (i < w * h - 1) { if ((i + 1) % w != 0) { val a = p[i]; val b = p[i + 1]; if (a.isFinite() && b.isFinite()) d[m++] = (a - b).toDouble() }; i += step }
            if (m == 0) return 0.0
            java.util.Arrays.sort(d, 0, m)
            return 1.4826 * mad(d, m, d[m / 2]) / sqrt(2.0)
        }

        private fun mad(d: List<Double>, center: Double? = null): Double {
            val s = d.toDoubleArray()
            java.util.Arrays.sort(s)
            return mad(s, s.size, center ?: s[s.size / 2])
        }

        /** Median absolute deviation of the first [m] values of [s] from [center]. */
        private fun mad(s: DoubleArray, m: Int, center: Double): Double {
            val dev = DoubleArray(m) { abs(s[it] - center) }
            java.util.Arrays.sort(dev)
            return dev[m / 2]
        }

        fun exposureOf(h: FitsHeader): Double = h.double("EXPTIME") ?: h.double("EXPOSURE") ?: 0.0

        /** How often a live preview is drawn, at most. */
        const val PREVIEW_INTERVAL_MS = 1000L

        /** Subs worked on at once: one per core, up to 8, fewer when memory is short (each needs ~80 MB). */
        fun workerThreads(options: Options = Options()): Int {
            if (options.threads > 0) return options.threads
            val rt = Runtime.getRuntime()
            val byMemory = (rt.maxMemory() / 4 / (80L shl 20)).toInt()
            return minOf(rt.availableProcessors(), 8, byMemory).coerceAtLeast(1)
        }

    }
}

/** Minimal FITS writer: 32-bit float, 2D for mono or a 3-plane cube for RGB. */
object FitsWriter {
    fun write(out: OutputStream, w: Int, h: Int, planes: List<FloatArray>, extra: List<Pair<String, Any>>) {
        val cards = ArrayList<String>()
        fun card(k: String, v: Any) {
            val value = when (v) { is String -> v; is Double -> "%.6G".format(java.util.Locale.ROOT, v); else -> v.toString() }
            cards += "%-8s= %20s".format(k, value).padEnd(80).take(80)
        }
        card("SIMPLE", "T"); card("BITPIX", -32); card("NAXIS", if (planes.size > 1) 3 else 2)
        card("NAXIS1", w); card("NAXIS2", h)
        if (planes.size > 1) card("NAXIS3", planes.size)
        card("BZERO", 0); card("BSCALE", 1)
        if (planes.size == 3) card("CTYPE3", "'RGB'")
        card("CREATOR", "'FitsMate'")
        for ((k, v) in extra) card(k, v)
        cards += "END".padEnd(80)
        val header = cards.joinToString("").let { it.padEnd((it.length + 2879) / 2880 * 2880) }
        out.write(header.toByteArray(Charsets.US_ASCII))
        val data = DataOutputStream(out.buffered(1 shl 16))
        for (p in planes) for (v in p) data.writeFloat(if (v.isFinite()) v else 0f)
        val written = planes.size.toLong() * w * h * 4
        val pad = ((2880 - written % 2880) % 2880).toInt()
        data.write(ByteArray(pad))
        data.flush()
    }
}

/** A rectangle in output pixels: left, top, width, height. */
data class CropRect(val x: Int, val y: Int, val w: Int, val h: Int) {
    fun clampTo(width: Int, height: Int): CropRect {
        val x0 = x.coerceIn(0, width - 1); val y0 = y.coerceIn(0, height - 1)
        return CropRect(x0, y0, w.coerceIn(1, width - x0), h.coerceIn(1, height - y0))
    }
}

/** Largest axis-aligned rectangle of pixels where [ok] holds (histogram method, O(w*h)). */
fun largestRect(w: Int, h: Int, ok: (Int) -> Boolean): CropRect? {
    val heights = IntArray(w)
    var best: CropRect? = null
    var bestArea = 0L
    val stack = IntArray(w + 1)
    for (y in 0 until h) {
        for (x in 0 until w) heights[x] = if (ok(y * w + x)) heights[x] + 1 else 0
        var sp = 0
        for (x in 0..w) {
            val cur = if (x == w) 0 else heights[x]
            while (sp > 0 && heights[stack[sp - 1]] >= cur) {
                val top = stack[--sp]
                val ht = heights[top]
                val left = if (sp == 0) 0 else stack[sp - 1] + 1
                val area = ht.toLong() * (x - left)
                if (ht > 0 && area > bestArea) { bestArea = area; best = CropRect(left, y - ht + 1, x - left, ht) }
            }
            stack[sp++] = x
        }
    }
    return best
}

/**
 * The running weighted average of the aligned subs, on a coarse grid of the canvas, for the live
 * view: cheap to add to and to draw however big the stack gets.
 */
internal class LiveStack(private val cw: Int, private val ch: Int, private val channels: Int) {
    private val step = maxOf(1, (maxOf(cw, ch) + Stacker.LivePreview.MAX_SIDE - 1) / Stacker.LivePreview.MAX_SIDE)
    private val w = (cw + step - 1) / step
    private val h = (ch + step - 1) / step
    private val sum = List(channels) { FloatArray(w * h) }
    private val weight = FloatArray(w * h)
    private var added = 0
    private var lastShown = 0L

    /** Adds one aligned sub ([planes] cover the box at [x0], [y0]) with its brightness match [norm]. */
    @Synchronized
    fun add(planes: List<FloatArray>, norm: Array<DoubleArray>, x0: Int, y0: Int, bw: Int, bh: Int, wt: Double) {
        val fw = wt.toFloat()
        // Grid cells whose sample point falls inside the box.
        val gx0 = (x0 + step - 1) / step; val gy0 = (y0 + step - 1) / step
        val gx1 = minOf(w - 1, (x0 + bw - 1) / step); val gy1 = minOf(h - 1, (y0 + bh - 1) / step)
        for (gy in gy0..gy1) for (gx in gx0..gx1) {
            val src = (gy * step - y0) * bw + (gx * step - x0)
            if (!planes[0][src].isFinite()) continue
            val g = gy * w + gx
            for (c in 0 until channels) sum[c][g] += ((planes[c][src] * norm[c][0] + norm[c][1]) * fw).toFloat()
            weight[g] += fw
        }
        added++
    }

    /** Sends the average so far, if a second has passed (or [force]). */
    fun maybeShow(total: Int, force: Boolean, show: (Stacker.LivePreview) -> Unit) {
        val avg: List<FloatArray>; val n: Int
        synchronized(this) {
            val now = System.currentTimeMillis()
            if (!force && now - lastShown < Stacker.PREVIEW_INTERVAL_MS) return
            lastShown = now
            n = added
            avg = sum.map { s -> FloatArray(w * h) { i -> if (weight[i] > 0) s[i] / weight[i] else Float.NaN } }
        }
        runCatching { show(Stacker.LivePreview.of(avg, w, h, "Live stack: $n of $total subs added", n, total)) }
    }
}

/** How finely colour subs are debayered and stacked. */
enum class Resolution(val label: String) {
    /** Full where there is room, else half size. */
    AUTO("Auto"),
    /** One pixel per 2×2 Bayer cell: half the width and height, fastest. */
    HALF("Half size"),
    /** Every sensor pixel, interpolated (Malvar-He-Cutler), as Siril and DeepSkyStacker do. */
    FULL("Full resolution"),
    /** Bayer drizzle at twice the sensor's resolution: needs many subs that moved a little between them. */
    DRIZZLE("Drizzle ×2"),
}
