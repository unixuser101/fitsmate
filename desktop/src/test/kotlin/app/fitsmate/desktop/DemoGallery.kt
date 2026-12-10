package app.fitsmate.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.system.exitProcess

/**
 * The Gallery and Profile pages: a Library of six objects shot with a Seestar and a DWARF, each
 * with a Final picture, a filled-in profile, and the web gallery built from them (its map from a
 * stand-in tile server). Checks the page and its pictures, and screenshots both sections (run
 * under Xvfb). A third argument may name a folder of real pictures (`M 42.jpg` …) to use instead
 * of drawn ones.
 */
fun main(args: Array<String>) {
    val base = File(args.getOrElse(0) { "/tmp/fitsmate-demo" } + "-gallery").apply { deleteRecursively(); mkdirs() }
    val shots = File(args.getOrElse(1) { "/tmp/fitsmate-shots" }).apply { mkdirs() }
    val real = args.getOrNull(2)?.let(::File)?.takeIf { it.isDirectory }
    System.setProperty("user.home", File(base, "home").apply { mkdirs() }.path)
    val problems = ArrayList<String>()
    fun check(ok: Boolean, what: String) { println((if (ok) "OK   " else "FAIL ") + what); if (!ok) problems += what }

    // The Library: Object\Scope\Date\lights with a few subs, and a Final picture each.
    val subs = demoData(File(base, "src")).walkTopDown().filter { it.name.startsWith("M45_") }.sortedBy { it.name }.toList()
    val lib = File(base, "Star Archive")
    val objects = listOf(
        Triple("M 45", listOf("S50" to "2025-11-18", "DwarfMini" to "2026-12-01"), 0),
        Triple("M 31", listOf("DwarfMini" to "2026-11-30", "S50" to "2026-10-21"), 1),
        Triple("M 42", listOf("S50" to "2026-01-14"), 2),
        Triple("M 1", listOf("S50" to "2026-11-28", "S50" to "2026-12-02"), 3),
        Triple("M 16", listOf("S50" to "2026-07-12"), 4),
        Triple("M 17", listOf("S50" to "2026-07-13", "DwarfMini" to "2026-07-20"), 5),
    )
    for ((obj, nights, k) in objects) {
        for ((i, n) in nights.withIndex()) {
            val (scope, date) = n
            val count = 6 + (k * 3 + i * 5) % 9
            for (j in 0 until count) subs[(k + j) % subs.size].copyTo(File(lib, "$obj/$scope/$date/lights/${obj.replace(" ", "")}_15s60_Astro_${date.replace("-", "")}-2200${"%02d".format(j)}000_17C.fits"))
        }
        val final = File(lib, "$obj/Final/${obj}_final.jpg")
        final.parentFile.mkdirs()
        val pic = real?.let { File(it, "$obj.jpg") }?.takeIf { it.isFile }
        if (pic != null) pic.copyTo(final) else ImageIO.write(drawnPicture(k), "jpg", final)
        final.setLastModified(System.currentTimeMillis() - k * 3_600_000L)
    }

    // A stand-in for the map tiles: plain land with a grid of roads.
    val tiles = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    var tileHits = 0
    tiles.createContext("/") { ex ->
        tileHits++
        val img = BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB)
        img.createGraphics().apply { color = Color(0xF2EFE9); fillRect(0, 0, 256, 256); color = Color.WHITE; fillRect(0, 120, 256, 10); fillRect(90, 0, 8, 256); dispose() }
        val b = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
        ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
    }
    tiles.start()
    Gallery.tileUrl = "http://127.0.0.1:${tiles.address.port}/{z}/{x}/{y}.png"

    val state = AppState()
    // Who the gallery is by.
    state.saveProfile(Profile(
        name = "David", headline = "Smart-telescope astrophotographer",
        bio = "I started with a Seestar S50 on the patio and caught the bug the first night M 42 appeared on the phone.\n\n" +
            "These days a DWARF mini joins it, and FitsMate copies, stacks and finishes the nights so I can spend more time under the stars.",
        place = "Royal Observatory, Greenwich (sample)", lat = 51.4769, lon = -0.0005, showMap = true, mapDetail = MapDetail.KM,
        website = "example.com", astrobin = "", instagram = "",
        kit = listOf(
            KitItem(KitKind.SMART_SCOPE, "Seestar S50", "50 mm f/5 apochromat, IMX462"),
            KitItem(KitKind.SMART_SCOPE, "DWARF mini", "Tele lens, IMX662"),
            KitItem(KitKind.FILTER, "Seestar LP filter", "Built-in dual-band for nebulae"),
            KitItem(KitKind.MOUNT, "Carbon fibre tripod"),
            KitItem(KitKind.SOFTWARE, "FitsMate", "Copying, stacking and this gallery"),
            KitItem(KitKind.SOFTWARE, "Seti Astro Suite Pro", "Finishing, with RC Astro"),
        ),
    ))
    state.signature = "David"
    check(Profile.load(File(base, "home/.fitsmate/profile.json")) == state.profile, "the profile is saved and read back")
    check(Profile.parseLatLon("51°28'37\"N 0°0'1\"W")?.let { (a, b) -> Math.abs(a - 51.4769) < 1e-3 && b < 0 } == true, "degrees, minutes and seconds are read")
    check(Profile.parseLatLon("https://www.google.com/maps/@51.4769,-0.0005,15z") == (51.4769 to -0.0005), "a map link is read")
    check(Profile.parseLatLon("somewhere") == null, "a place name is not taken for numbers")
    check(state.profile.shownLatLon() == (51.48 to 0.0), "the map is rounded to about 1 km")

    application {
        Window(onCloseRequest = ::exitApplication, title = "FitsMate", state = rememberWindowState(size = DpSize(1400.dp, 900.dp))) {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { App(state) } }
            val win = window
            state.scope.launch {
                suspend fun snap(name: String) {
                    delay(1800)
                    withContext(Dispatchers.IO) { ImageIO.write(java.awt.Robot().createScreenCapture(win.bounds), "png", File(shots, "$name.png")) }
                }
                suspend fun idle() { delay(300); while (state.busy) delay(100) }
                try {
                    state.openLibraryAt(lib)
                    delay(500); idle(); while (state.screen != Screen.Library) delay(200)
                    idle()
                    check(state.galleryCandidates().size == objects.size, "one gallery picture per object (${state.galleryCandidates().size})")
                    state.goTo(Section.PROFILE)
                    snap("gallery-1-profile")
                    state.goTo(Section.GALLERY)
                    snap("gallery-2-page")
                    state.setInGallery(state.galleryCandidates().last().second, false)
                    state.buildGallery(open = false)
                    delay(300); while (state.galleryWorking != null || state.busy) delay(100)
                    state.notice = null
                    val out = File(lib, "Gallery")
                    val html = File(out, "index.html").takeIf { it.isFile }?.readText() ?: ""
                    check(html.contains("<h1>David · Astrophotography</h1>"), "the page has the title")
                    check(Regex("""<figure class="card"""").findAll(html).count() == objects.size - 1, "every ticked picture, and not the one left out")
                    check(html.contains("Orion Nebula") && html.contains("Andromeda"), "titles from the catalogue")
                    check(html.contains("data-f=\"s:s50\"") && html.contains("data-f=\"s:dwarfmini\""), "a filter for each telescope")
                    check(html.contains("#3DDC84") && html.contains("#F2F2F2"), "the DWARF and Seestar drawings")
                    check(html.contains("Seestar S50") && html.contains("Carbon fibre tripod") && html.contains("Smart telescopes"), "the kit list, grouped")
                    check(File(out, "assets/map.png").isFile && tileHits > 0 && html.contains("assets/map.png"), "the map, from the tiles")
                    check(Regex(""""info":\["[^"]+""").containsMatchIn(html), "info box lines for the large view")
                    check(File(out, "images").listFiles().orEmpty().count { it.name.endsWith(".jpg") } == (objects.size - 1) * 2, "a large and a small picture each")
                    check(!html.contains("<script src") && !html.contains("<link rel=\"stylesheet\""), "nothing loaded from elsewhere")
                    // Building again keeps only what it made: a file of the person's own is left alone.
                    File(out, "images/mine.txt").writeText("mine")
                    state.setInGallery(state.galleryCandidates().last().second, true)
                    state.buildGallery(open = false)
                    delay(300); while (state.galleryWorking != null || state.busy) delay(100)
                    state.notice = null
                    check(File(out, "images/mine.txt").isFile, "a file of your own in the gallery folder stays")
                    check(Regex("""<figure class="card"""").findAll(File(out, "index.html").readText()).count() == objects.size, "ticked again, it is back")
                    snap("gallery-3-built")
                } catch (x: Throwable) { x.printStackTrace(); problems += x.toString() }
                tiles.stop(0)
                if (problems.isNotEmpty()) { println("GALLERY DEMO FAILED: " + problems.joinToString("; ")); exitProcess(1) }
                println("GALLERY DEMO OK")
                exitProcess(0)
            }
        }
    }
}

/** A made-up deep-sky picture: a coloured glow and a field of stars. */
private fun drawnPicture(k: Int): BufferedImage {
    val w = if (k % 2 == 0) 1600 else 1100; val h = if (k % 2 == 0) 1067 else 1500
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.color = Color(6, 8, 14); g.fillRect(0, 0, w, h)
    val hues = listOf(0.62f, 0.95f, 0.02f, 0.08f, 0.55f, 0.85f)
    val r = Random(k)
    for (i in 0 until 40) {
        val rad = (minOf(w, h) * (0.45 - i * 0.01)).toFloat()
        g.color = Color(Color.HSBtoRGB(hues[k % hues.size] + i * 0.004f, 0.75f, 0.06f + i * 0.012f))
        g.fillOval((w / 2 - rad + r.nextInt(-20, 20)).toInt(), (h / 2 - rad * 0.7f).toInt(), (rad * 2).toInt(), (rad * 1.4f).toInt())
    }
    repeat(900) { val s = r.nextDouble(); val d = if (s > 0.985) 5 else if (s > 0.9) 3 else 2; g.color = Color(255, 240 + r.nextInt(15), 225 + r.nextInt(30), 120 + r.nextInt(135)); g.fillOval(r.nextInt(w), r.nextInt(h), d, d) }
    g.dispose()
    return img
}
