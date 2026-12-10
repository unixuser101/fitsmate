package app.fitsmate.desktop

import app.fitsmate.core.ScopeIdentity
import app.fitsmate.core.sky.DeepSky
import org.json.JSONArray
import org.json.JSONObject
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/** One picture in the web gallery, with what its card and info panel say. */
data class GalleryPicture(
    val file: File,
    /** The object's folder name, "M 42". */
    val objectName: String,
    /** "M 42 · Orion Nebula". */
    val title: String,
    /** "Emission nebula", or null. */
    val type: String?,
    /** The telescopes that shot it, for the little pictures. */
    val scopes: List<ScopeIdentity.Scope>,
    /** The info box lines (first is the title), as Sign & info would draw them. */
    val info: List<String>,
    /** Total time on the object: "6.2 h". */
    val integration: String?,
    val seconds: Double,
    val nights: Int,
    val newest: LocalDate?,
)

/** What the gallery shows, from the Gallery page. */
data class GalleryOptions(
    val title: String = "",
    val subtitle: String = "",
    val showInfo: Boolean = true,
    val showScopes: Boolean = true,
    val showProfile: Boolean = true,
    val showMap: Boolean = true,
    /** Put the signature (and logo) on the gallery's copies of pictures that aren't signed yet. */
    val sign: Boolean = false,
    val signature: String = "",
)

/**
 * Builds the web gallery: a folder with `index.html` and the pictures at web sizes, which opens
 * in any browser from the folder or can be put on any web host as it is. Nothing is loaded from
 * the internet when it is viewed: styles, icons and script are inside the page.
 */
object Gallery {
    /** Map tiles for the location map, fetched once when the gallery is built. */
    var tileUrl = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
    private const val MARKER = ".fitsmate-gallery"
    private const val FULL = 2400
    private const val THUMB = 900

    class Report(val index: File, val pictures: Int, val map: Boolean, val skipped: List<String>)

    /** Galaxies, nebulae, clusters or other, for the filter buttons. */
    fun category(objectName: String): String {
        val t = DeepSky.find(objectName)?.type ?: return "other"
        return when {
            t.startsWith("G") && !t.startsWith("GCl") -> "galaxy"
            t in setOf("PN", "Neb", "HII", "EmN", "RfN", "SNR", "DrkN", "Cl+N") -> "nebula"
            t in setOf("OCl", "GCl", "*Ass") -> "cluster"
            else -> "other"
        }
    }

    fun build(
        out: File,
        pictures: List<GalleryPicture>,
        profile: Profile,
        photo: File?,
        options: GalleryOptions,
        signatureImage: BufferedImage?,
        logo: BufferedImage?,
        mapCache: File? = null,
        progress: (String) -> Unit = {},
    ): Report {
        if (pictures.isEmpty()) throw IOException("Tick at least one picture for the gallery.")
        out.mkdirs()
        if (!out.isDirectory) throw IOException("Can't make the folder ${out.path}")
        val marker = File(out, MARKER)
        // Only pictures this builder made last time are removed, never anything else in the folder.
        if (marker.isFile) marker.readLines().filter { it.isNotBlank() && !it.contains("..") }.forEach { File(out, it).delete() }
        val img = File(out, "images").apply { mkdirs() }
        val assets = File(out, "assets").apply { mkdirs() }
        val written = ArrayList<String>()
        val skipped = ArrayList<String>()
        val used = HashSet<String>()

        data class Built(val p: GalleryPicture, val full: String, val thumb: String, val w: Int, val h: Int)
        val built = ArrayList<Built>()
        for ((i, p) in pictures.withIndex()) {
            progress("Picture ${i + 1} of ${pictures.size}: ${p.title}")
            val src = runCatching { ImageIO.read(p.file) }.getOrNull()
            if (src == null) { skipped += "${p.file.name} (can't read it as a picture)"; continue }
            var slug = slug(p.objectName).ifEmpty { "picture" }
            if (!used.add(slug)) { var n = 2; while (!used.add("$slug-$n")) n++; slug = "$slug-$n" }
            var full = scaled(src, FULL)
            if (options.sign && "signed" !in p.file.name.lowercase()) {
                val sig = options.signature.trim().takeIf { signatureImage == null && it.isNotEmpty() }
                if (sig != null || signatureImage != null || logo != null) full = FinalCard.render(full, emptyList(), sig, signatureImage, logo)
            }
            val fullName = "images/$slug.jpg"; val thumbName = "images/$slug-small.jpg"
            FinalCard.writeJpeg(full, File(out, fullName), 0.9f)
            val thumb = scaled(full, THUMB)
            FinalCard.writeJpeg(thumb, File(out, thumbName), 0.85f)
            written += fullName; written += thumbName
            built += Built(p, fullName, thumbName, thumb.width, thumb.height)
        }
        if (built.isEmpty()) throw IOException("None of the pictures could be read.\n" + skipped.joinToString("\n"))

        // The astronomer's photo, signature and logo beside the page.
        val photoName = photo?.takeIf { it.isFile && options.showProfile }?.let { f ->
            runCatching { ImageIO.read(f) }.getOrNull()?.let { FinalCard.writeJpeg(Profile.squarePhoto(it, 600), File(out, "assets/photo.jpg"), 0.9f); "assets/photo.jpg" }
        }
        val sigName = signatureImage?.let { ImageIO.write(it, "png", File(assets, "signature.png")); "assets/signature.png" }
        val logoName = logo?.let { ImageIO.write(it, "png", File(assets, "logo.png")); "assets/logo.png" }
        listOfNotNull(photoName, sigName, logoName).forEach { written += it }

        var map = false
        if (options.showProfile && options.showMap && profile.showMap) profile.shownLatLon()?.let { (lat, lon) ->
            progress("Map of ${profile.place.ifBlank { "your observing site" }}")
            val m = runCatching { staticMap(lat, lon, profile.mapDetail.zoom, mapCache) }.getOrNull()
            if (m != null) { ImageIO.write(m, "png", File(assets, "map.png")); written += "assets/map.png"; map = true }
        }

        val html = page(built.map { b -> Card(b.p, b.full, b.thumb, b.w, b.h) }, profile, options, photoName, sigName, logoName, map)
        val index = File(out, "index.html")
        index.writeText(html)
        written += "index.html"
        marker.writeText(written.joinToString("\n"))
        return Report(index, built.size, map, skipped)
    }

    private class Card(val p: GalleryPicture, val full: String, val thumb: String, val w: Int, val h: Int)

    fun slug(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun scaled(src: BufferedImage, max: Int): BufferedImage {
        val k = minOf(1.0, max.toDouble() / maxOf(src.width, src.height))
        val w = maxOf(1, (src.width * k).toInt()); val h = maxOf(1, (src.height * k).toInt())
        // Halve first for big shrinks, so stars stay round and sharp rather than speckled.
        var cur = src
        while (cur.width / 2 >= w && cur.height / 2 >= h) cur = draw(cur, cur.width / 2, cur.height / 2)
        return if (cur.width == w && cur.height == h && cur.type == BufferedImage.TYPE_INT_RGB) cur else draw(cur, w, h)
    }

    private fun draw(src: BufferedImage, w: Int, h: Int): BufferedImage {
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        out.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            drawImage(src, 0, 0, w, h, null); dispose()
        }
        return out
    }

    // ---- The location map: a few OpenStreetMap tiles joined, fetched once and kept ----

    /** A 960×480 map centred on [lat],[lon]; the marker is drawn by the page. */
    fun staticMap(lat: Double, lon: Double, zoom: Int, cache: File?): BufferedImage {
        val key = "map-%.4f-%.4f-%d.png".format(Locale.ROOT, lat, lon, zoom)
        cache?.let { File(it, key) }?.takeIf { it.isFile }?.let { f -> ImageIO.read(f)?.let { return it } }
        val n = 1 shl zoom
        val fx = (lon + 180) / 360 * n
        val latR = Math.toRadians(lat)
        val fy = (1 - ln(tan(latR) + 1 / cos(latR)) / PI) / 2 * n
        val W = 960; val H = 480
        val out = BufferedImage(W, H, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        val px = fx * 256; val py = fy * 256
        val x0 = px - W / 2; val y0 = py - H / 2
        for (ty in floor(y0 / 256).toInt()..floor((y0 + H) / 256).toInt()) for (tx in floor(x0 / 256).toInt()..floor((x0 + W) / 256).toInt()) {
            if (ty < 0 || ty >= n) continue
            val wx = ((tx % n) + n) % n
            val tile = fetchTile(zoom, wx, ty)
            g.drawImage(tile, (tx * 256 - x0).toInt(), (ty * 256 - y0).toInt(), null)
        }
        g.dispose()
        cache?.let { it.mkdirs(); runCatching { ImageIO.write(out, "png", File(it, key)) } }
        return out
    }

    private fun fetchTile(z: Int, x: Int, y: Int): BufferedImage {
        val url = tileUrl.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 15000
        // OpenStreetMap asks every app to name itself.
        c.setRequestProperty("User-Agent", "FitsMate/${BuildInfo.BUILD} (astrophotography gallery; github.com/${BuildInfo.REPO})")
        try {
            if (c.responseCode != 200) throw IOException("Map tile $z/$x/$y: HTTP ${c.responseCode}")
            return c.inputStream.use { ImageIO.read(it) } ?: throw IOException("Map tile $z/$x/$y is not a picture")
        } finally { c.disconnect() }
    }

    // ---- The page ----

    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun link(url: String): String? {
        val u = url.trim().takeIf { it.isNotEmpty() } ?: return null
        val full = if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(u)) u else "https://$u"
        return full.takeIf { runCatching { URI(it).host }.getOrNull() != null }
    }

    /** The small drawings of the telescopes, as on the PC: a dark DWARF, a white Seestar on its tripod, a plain refractor. */
    fun scopeSvg(kind: ScopeIdentity.Kind, cls: String = "scope"): String = when (kind) {
        ScopeIdentity.Kind.DWARF -> """<svg class="$cls" viewBox="0 0 100 100" aria-hidden="true"><ellipse cx="45" cy="93" rx="23" ry="5" fill="#2A2C30"/><rect x="20" y="12" width="30" height="78" rx="10" fill="#4A4D52"/><rect x="20" y="62" width="52" height="28" rx="8" fill="#4A4D52"/><g transform="rotate(-20 62 38)"><rect x="46" y="24" width="38" height="26" rx="5" fill="#6B6F75"/><circle cx="74" cy="37" r="8" fill="#15171A"/></g><circle cx="30" cy="42" r="7" fill="none" stroke="#3DDC84" stroke-width="3.5"/></svg>"""
        ScopeIdentity.Kind.SEESTAR -> """<svg class="$cls" viewBox="0 0 100 100" aria-hidden="true"><g stroke="#8a8d93" stroke-width="7" stroke-linecap="round"><line x1="50" y1="68" x2="14" y2="98"/><line x1="50" y1="68" x2="50" y2="98"/><line x1="50" y1="68" x2="86" y2="98"/></g><rect x="20" y="44" width="60" height="26" rx="6" fill="#F2F2F2"/><rect x="26" y="4" width="48" height="48" rx="14" fill="#fff" stroke="#BDBDBD" stroke-width="2"/><circle cx="50" cy="17" r="10" fill="#1B1B1B"/></svg>"""
        ScopeIdentity.Kind.OTHER -> """<svg class="$cls" viewBox="0 0 100 100" aria-hidden="true"><g stroke="#B0B4BA" stroke-width="5" stroke-linecap="round"><line x1="50" y1="60" x2="18" y2="98"/><line x1="50" y1="60" x2="50" y2="98"/><line x1="50" y1="60" x2="82" y2="98"/></g><g transform="rotate(-30 50 45)" fill="#B0B4BA"><rect x="12" y="36" width="70" height="18" rx="4"/><rect x="78" y="32" width="10" height="26"/></g><path d="M44 50h12l-6 12z" fill="#B0B4BA"/></svg>"""
    }

    private fun kitSvg(item: KitItem): String {
        val line = """<svg class="kit-ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">"""
        return when (item.kind) {
            KitKind.SMART_SCOPE -> scopeSvg(item.scopeKind, "kit-ic")
            KitKind.TELESCOPE -> scopeSvg(ScopeIdentity.Kind.OTHER, "kit-ic")
            KitKind.CAMERA -> "$line<rect x=\"4\" y=\"7\" width=\"16\" height=\"12\" rx=\"3\"/><circle cx=\"12\" cy=\"13\" r=\"3.5\"/><path d=\"M9 7V4.5h6V7\"/></svg>"
            KitKind.MOUNT -> "$line<circle cx=\"12\" cy=\"6\" r=\"3\"/><path d=\"M12 9v3M12 12l-7 9M12 12l7 9M12 12v9\"/></svg>"
            KitKind.FILTER -> "$line<circle cx=\"12\" cy=\"12\" r=\"8.5\"/><circle cx=\"12\" cy=\"12\" r=\"5.5\" stroke-opacity=\".55\"/><path d=\"M8.5 9.5l3-2\" stroke-opacity=\".55\"/></svg>"
            KitKind.GUIDING -> "$line<circle cx=\"12\" cy=\"12\" r=\"7\"/><path d=\"M12 2v6M12 16v6M2 12h6M16 12h6\"/></svg>"
            KitKind.ACCESSORY -> "$line<path d=\"M9 3v5M15 3v5M7 8h10v3a5 5 0 0 1-10 0zM12 16v5\"/></svg>"
            KitKind.SOFTWARE -> "$line<rect x=\"3\" y=\"4\" width=\"18\" height=\"12\" rx=\"2\"/><path d=\"M8 20h8M12 16v4\"/></svg>"
        }
    }

    private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.UK)

    private fun page(cards: List<Card>, profile: Profile, o: GalleryOptions, photo: String?, sig: String?, logo: String?, map: Boolean): String {
        val who = profile.name.trim()
        val title = o.title.trim().ifEmpty { if (who.isNotEmpty()) "$who · Astrophotography" else "Astrophotography" }
        val subtitle = o.subtitle.trim().ifEmpty { profile.headline.trim() }
        val totalH = cards.sumOf { it.p.seconds } / 3600
        val nights = cards.sumOf { it.p.nights }
        val scopes = cards.flatMap { it.p.scopes }.distinctBy { it.label.lowercase() }
        val cats = cards.map { category(it.p.objectName) }.toSet()
        val showAbout = o.showProfile && !profile.isEmpty
        val sb = StringBuilder()
        fun a(s: String) { sb.append(s).append('\n') }

        a("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        a("<title>${esc(title)}</title>")
        if (subtitle.isNotEmpty()) a("<meta name=\"description\" content=\"${esc(subtitle)}\">")
        a("<meta property=\"og:title\" content=\"${esc(title)}\"><meta property=\"og:image\" content=\"${esc(cards.first().full)}\">")
        a("<meta name=\"generator\" content=\"FitsMate build ${BuildInfo.BUILD}\">")
        a("<style>\n$CSS\n</style>\n</head>\n<body>")

        // The top: the first picture softly behind the title, the astronomer and the totals.
        a("<header class=\"hero\">")
        a("<div class=\"hero-bg\" style=\"background-image:url('${esc(cards.first().thumb)}')\"></div><canvas class=\"stars\" aria-hidden=\"true\"></canvas>")
        a("<nav class=\"top\">" + (logo?.let { "<img class=\"logo\" src=\"${esc(it)}\" alt=\"Logo\">" } ?: "<span></span>") +
            "<div class=\"links\"><a href=\"#gallery\">Gallery</a>" + (if (showAbout) "<a href=\"#about\">About</a>" else "") +
            (if (showAbout && profile.kitGroups().isNotEmpty()) "<a href=\"#kit\">Kit</a>" else "") + "</div></nav>")
        a("<div class=\"hero-in\">")
        if (showAbout && photo != null) a("<img class=\"avatar\" src=\"${esc(photo)}\" alt=\"${esc(who)}\">")
        a("<h1>${esc(title)}</h1>")
        if (subtitle.isNotEmpty()) a("<p class=\"sub\">${esc(subtitle)}</p>")
        a("<ul class=\"stats\"><li><b>${cards.size}</b>${if (cards.size == 1) "object" else "objects"}</li>" +
            (if (totalH > 0) "<li><b>${if (totalH >= 10) "%.0f".format(totalH) else "%.1f".format(totalH)}</b>hours of light</li>" else "") +
            (if (nights > 0) "<li><b>$nights</b>${if (nights == 1) "night" else "nights"}</li>" else "") +
            (if (o.showScopes && scopes.isNotEmpty()) "<li class=\"scopes\">" + scopes.joinToString("") { "<span title=\"${esc(it.label)}\">${scopeSvg(it.kind)}</span>" } +
                "${scopes.size} ${if (scopes.size == 1) "telescope" else "telescopes"}</li>" else "") + "</ul>")
        a("</div></header>")

        // Filters: by kind of object and by telescope.
        a("<main id=\"gallery\">")
        a("<div class=\"filters\" role=\"toolbar\" aria-label=\"Show\"><button class=\"on\" data-f=\"*\">All</button>")
        for ((k, label) in listOf("galaxy" to "Galaxies", "nebula" to "Nebulae", "cluster" to "Clusters", "other" to "Other")) if (k in cats && cats.size > 1) a("<button data-f=\"c:$k\">$label</button>")
        if (o.showScopes && scopes.size > 1) for (s in scopes) a("<button data-f=\"s:${esc(slug(s.label))}\">${scopeSvg(s.kind)}${esc(s.label)}</button>")
        a("</div>")

        a("<div class=\"grid\">")
        val data = JSONArray()
        for ((i, c) in cards.withIndex()) {
            val p = c.p
            val names = p.title.split(" · ", limit = 2)
            val tags = (listOf("c:" + category(p.objectName)) + p.scopes.map { "s:" + slug(it.label) }).joinToString(" ")
            a("<figure class=\"card\" data-i=\"$i\" data-tags=\"${esc(tags)}\" tabindex=\"0\">")
            a("<img src=\"${esc(c.thumb)}\" width=\"${c.w}\" height=\"${c.h}\" loading=\"lazy\" alt=\"${esc(p.title)}\">")
            a("<figcaption><span class=\"t\">${esc(names[0])}</span>" + (names.getOrNull(1)?.let { "<span class=\"n\">${esc(it)}</span>" } ?: "") +
                "<span class=\"meta\">" + (if (o.showScopes) p.scopes.joinToString("") { "<i title=\"${esc(it.label)}\">${scopeSvg(it.kind)}</i>" } else "") +
                listOfNotNull(p.type, p.integration, p.newest?.format(MONTH)).joinToString(" · ") { esc(it) } + "</span></figcaption>")
            a("</figure>")
            data.put(JSONObject().put("full", c.full).put("title", p.title).put("type", p.type ?: "")
                .put("info", JSONArray(if (o.showInfo) p.info.drop(1) else emptyList<String>()))
                .put("scopes", JSONArray(if (o.showScopes) p.scopes.map { JSONObject().put("label", it.label).put("svg", scopeSvg(it.kind)) } else emptyList<JSONObject>())))
        }
        a("</div></main>")

        if (showAbout) {
            a("<section id=\"about\" class=\"about\">")
            a("<div class=\"who\">")
            if (photo != null) a("<img class=\"portrait\" src=\"${esc(photo)}\" alt=\"${esc(who)}\">")
            a("<div><h2>${esc(who.ifEmpty { "About" })}</h2>")
            if (profile.headline.isNotBlank()) a("<p class=\"headline\">${esc(profile.headline.trim())}</p>")
            for (para in profile.bio.trim().split(Regex("\n\\s*\n")).filter { it.isNotBlank() }) a("<p>${esc(para.trim()).replace("\n", "<br>")}</p>")
            val links = listOfNotNull(
                link(profile.website)?.let { "<a href=\"${esc(it)}\" rel=\"noopener\">Website</a>" },
                link(profile.astrobin.let { if (it.isNotBlank() && "/" !in it && "." !in it) "https://app.astrobin.com/u/${it.trim().removePrefix("@")}" else it })?.let { "<a href=\"${esc(it)}\" rel=\"noopener\">AstroBin</a>" },
                link(profile.instagram.let { if (it.isNotBlank() && "/" !in it && "." !in it) "https://instagram.com/${it.trim().removePrefix("@")}" else it })?.let { "<a href=\"${esc(it)}\" rel=\"noopener\">Instagram</a>" },
            )
            if (links.isNotEmpty()) a("<p class=\"social\">${links.joinToString("")}</p>")
            if (sig != null) a("<img class=\"sig\" src=\"${esc(sig)}\" alt=\"Signature\">")
            else if (o.signature.isNotBlank()) a("<p class=\"sig-text\">${esc(o.signature.trim())}</p>")
            a("</div></div>")

            val ll = profile.shownLatLon()
            if (o.showMap && profile.showMap && ll != null) {
                val (lat, lon) = ll
                val osm = "https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=${profile.mapDetail.zoom}/$lat/$lon"
                a("<div class=\"where\"><h3>Where I observe from</h3>")
                if (map) a("<a class=\"map ${if (profile.mapDetail == MapDetail.EXACT) "pin" else "area"}\" href=\"${esc(osm)}\" rel=\"noopener\"><img src=\"assets/map.png\" alt=\"Map\"><span class=\"mark\"></span><small>© OpenStreetMap contributors</small></a>")
                else a("<a class=\"map nomap\" href=\"${esc(osm)}\" rel=\"noopener\"><span class=\"mark\"></span></a>")
                a("<p class=\"place\">${esc(profile.place.trim().ifEmpty { Profile.formatLatLon(lat, lon, profile.mapDetail.decimals) })}" +
                    (if (profile.place.isNotBlank()) " <span>${esc(Profile.formatLatLon(lat, lon, profile.mapDetail.decimals))}</span>" else "") + "</p></div>")
            } else if (profile.place.isNotBlank()) a("<div class=\"where\"><h3>Where I observe from</h3><p class=\"place\">${esc(profile.place.trim())}</p></div>")

            val groups = profile.kitGroups()
            if (groups.isNotEmpty()) {
                a("<div id=\"kit\" class=\"kit\"><h3>My kit</h3><div class=\"kit-grid\">")
                for ((kind, items) in groups) {
                    a("<div class=\"kit-group\"><h4>${esc(if (items.size == 1) kind.label else kind.plural)}</h4><ul>")
                    for (it in items) a("<li>${kitSvg(it)}<div><b>${esc(it.name.trim())}</b>" + (if (it.notes.isNotBlank()) "<span>${esc(it.notes.trim())}</span>" else "") + "</div></li>")
                    a("</ul></div>")
                }
                a("</div></div>")
            }
            a("</section>")
        }

        a("<footer>" + (sig?.let { "<img class=\"sig small\" src=\"${esc(it)}\" alt=\"\">" } ?: "") +
            "<p>© ${LocalDate.now().year} ${esc(who.ifEmpty { title })} · All pictures may not be used without permission</p>" +
            "<p class=\"made\">Made with FitsMate</p></footer>")

        // The large view: the picture, and beside it the info box.
        a("<div class=\"lb\" hidden><button class=\"x\" aria-label=\"Close\">×</button><button class=\"prev\" aria-label=\"Previous\">‹</button><button class=\"next\" aria-label=\"Next\">›</button>")
        a("<div class=\"lb-img\"><img alt=\"\"></div><aside class=\"lb-info\"><h2></h2><p class=\"ty\"></p><ul class=\"lines\"></ul><div class=\"lb-scopes\"></div><a class=\"dl\" target=\"_blank\" rel=\"noopener\">Open full size</a></aside></div>")
        a("<script type=\"application/json\" id=\"data\">" + data.toString().replace("</", "<\\/") + "</script>")
        a("<script>\n$JS\n</script>\n</body>\n</html>")
        return sb.toString()
    }

    private val CSS = """
:root{--bg:#06080d;--panel:#0d1119;--line:#1c2331;--text:#e9ecf2;--dim:#9aa3b5;--gold:#e7c27d;--serif:"Iowan Old Style","Palatino Linotype",Palatino,"Book Antiqua",Georgia,serif;--sans:system-ui,-apple-system,"Segoe UI",Roboto,Helvetica,Arial,sans-serif}
*{box-sizing:border-box}html{scroll-behavior:smooth}
body{margin:0;background:var(--bg);color:var(--text);font:16px/1.6 var(--sans);-webkit-font-smoothing:antialiased}
a{color:var(--gold);text-decoration:none}a:hover{text-decoration:underline}
.hero{position:relative;min-height:62vh;display:flex;flex-direction:column;overflow:hidden;border-bottom:1px solid var(--line)}
.hero-bg{position:absolute;inset:-40px;background-size:cover;background-position:center;filter:blur(28px) saturate(1.2) brightness(.55);transform:scale(1.08)}
.hero::after{content:"";position:absolute;inset:0;background:radial-gradient(ellipse at 50% 30%,transparent 0,rgba(6,8,13,.55) 60%,var(--bg) 100%)}
.stars{position:absolute;inset:0;width:100%;height:100%;z-index:1;opacity:.85}
.top,.hero-in{position:relative;z-index:2}
.top{display:flex;justify-content:space-between;align-items:center;padding:18px 32px}
.logo{max-height:46px;max-width:200px}
.links a{color:var(--text);opacity:.8;margin-left:26px;font-size:14px;letter-spacing:.12em;text-transform:uppercase}.links a:hover{opacity:1;text-decoration:none;color:var(--gold)}
.hero-in{flex:1;display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center;padding:24px 24px 56px}
.avatar{width:112px;height:112px;border-radius:50%;object-fit:cover;border:2px solid rgba(231,194,125,.7);box-shadow:0 0 0 6px rgba(231,194,125,.12),0 10px 40px rgba(0,0,0,.6);margin-bottom:18px}
h1{font:400 clamp(34px,5.2vw,64px)/1.08 var(--serif);margin:0;letter-spacing:.01em;text-shadow:0 2px 30px rgba(0,0,0,.6)}
.sub{color:var(--dim);font-size:clamp(16px,1.8vw,20px);margin:12px 0 0;font-style:italic;font-family:var(--serif)}
.stats{list-style:none;display:flex;flex-wrap:wrap;justify-content:center;gap:12px 34px;padding:0;margin:30px 0 0;color:var(--dim);font-size:13px;letter-spacing:.1em;text-transform:uppercase}
.stats b{display:block;font:400 30px/1.1 var(--serif);color:var(--text);letter-spacing:0;text-transform:none}
.stats .scopes{display:flex;align-items:flex-end;gap:4px}.stats .scopes svg{width:34px;height:34px}
main{max-width:1500px;margin:0 auto;padding:30px 28px 60px}
.filters{display:flex;flex-wrap:wrap;gap:8px;justify-content:center;margin:0 0 28px}
.filters button{font:inherit;font-size:14px;color:var(--dim);background:transparent;border:1px solid var(--line);border-radius:999px;padding:6px 16px;cursor:pointer;display:inline-flex;align-items:center;gap:7px;transition:.2s}
.filters button svg{width:20px;height:20px}
.filters button:hover{color:var(--text);border-color:#334}.filters button.on{color:#14100a;background:var(--gold);border-color:var(--gold)}
.grid{columns:3 380px;column-gap:20px}
.card{break-inside:avoid;margin:0 0 20px;position:relative;border-radius:6px;overflow:hidden;background:var(--panel);cursor:zoom-in;outline:none;box-shadow:0 1px 0 var(--line),0 12px 30px rgba(0,0,0,.35);transition:transform .35s,box-shadow .35s}
.card:hover,.card:focus-visible{transform:translateY(-3px);box-shadow:0 0 0 1px rgba(231,194,125,.45),0 18px 44px rgba(0,0,0,.55)}
.card img{display:block;width:100%;height:auto;transition:transform .8s}
.card:hover img{transform:scale(1.03)}
.card figcaption{position:absolute;left:0;right:0;bottom:0;padding:44px 16px 13px;background:linear-gradient(transparent,rgba(4,6,10,.92));display:flex;flex-direction:column}
.card .t{font:400 22px/1.2 var(--serif)}.card .n{color:var(--gold);font-size:14px;margin-top:1px}
.card .meta{color:var(--dim);font-size:12.5px;display:flex;align-items:center;gap:4px;margin-top:6px;opacity:0;transform:translateY(6px);transition:.3s}
.card:hover .meta,.card:focus-visible .meta{opacity:1;transform:none}
.card .meta i{display:inline-flex}.card .meta svg{width:20px;height:20px}
.card.hide{display:none}
@media (hover:none){.card .meta{opacity:1;transform:none}}
.about{max-width:1100px;margin:0 auto;padding:40px 28px 70px;border-top:1px solid var(--line);display:grid;gap:56px}
.who{display:flex;gap:44px;align-items:flex-start}
.portrait{width:220px;height:220px;border-radius:8px;object-fit:cover;flex:none;box-shadow:0 14px 40px rgba(0,0,0,.5)}
.about h2{font:400 40px/1.1 var(--serif);margin:0 0 4px}
.headline{color:var(--gold);font-family:var(--serif);font-style:italic;font-size:19px;margin:0 0 16px}
.about p{color:#c7ccd7;max-width:68ch}
.social a{display:inline-block;margin-right:12px;border:1px solid var(--line);padding:5px 14px;border-radius:999px;font-size:14px}
.sig{display:block;max-width:260px;max-height:90px;margin-top:22px;opacity:.92}.sig.small{max-width:160px;max-height:54px;margin:0 auto 12px}
.sig-text{font:32px "Segoe Script","Brush Script MT","Lucida Handwriting",cursive;color:var(--text)!important;margin-top:18px}
.about h3{font:400 13px var(--sans);letter-spacing:.18em;text-transform:uppercase;color:var(--dim);margin:0 0 18px}
.map{position:relative;display:block;border-radius:8px;overflow:hidden;border:1px solid var(--line);aspect-ratio:2/1;max-height:420px;background:radial-gradient(circle at 50% 50%,#1b2333,#0b0f17 70%)}
.map img{width:100%;height:100%;object-fit:cover;display:block;filter:invert(.92) hue-rotate(185deg) saturate(.6) brightness(.9) contrast(.95)}
.map small{position:absolute;right:8px;bottom:6px;font-size:11px;color:#aab;background:rgba(0,0,0,.55);padding:1px 6px;border-radius:3px}
.map .mark{position:absolute;left:50%;top:50%;transform:translate(-50%,-50%);border-radius:50%}
.map.pin .mark,.map.nomap .mark{width:18px;height:18px;background:var(--gold);box-shadow:0 0 0 6px rgba(231,194,125,.25),0 0 30px 8px rgba(231,194,125,.5)}
.map.area .mark{width:140px;height:140px;border:2px solid var(--gold);background:rgba(231,194,125,.16);box-shadow:0 0 40px rgba(231,194,125,.35)}
.map.nomap{aspect-ratio:4/1;background-image:radial-gradient(circle at 50% 50%,rgba(231,194,125,.12),transparent 40%),repeating-linear-gradient(0deg,transparent 0 39px,#151b27 39px 40px),repeating-linear-gradient(90deg,transparent 0 39px,#151b27 39px 40px)}
.place{margin:12px 0 0;font-family:var(--serif);font-size:19px;color:var(--text)!important}.place span{color:var(--dim);font:14px var(--sans);margin-left:10px}
.kit-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(240px,1fr));gap:18px}
.kit-group{background:var(--panel);border:1px solid var(--line);border-radius:8px;padding:18px 20px}
.kit-group h4{margin:0 0 12px;font:400 20px var(--serif);color:var(--gold)}
.kit-group ul{list-style:none;margin:0;padding:0;display:grid;gap:12px}
.kit-group li{display:flex;gap:12px;align-items:flex-start}
.kit-ic{width:30px;height:30px;flex:none;color:var(--dim)}
.kit-group b{display:block;font-weight:500}.kit-group span{display:block;color:var(--dim);font-size:13.5px}
footer{text-align:center;padding:40px 20px 50px;border-top:1px solid var(--line);color:var(--dim);font-size:13px}
footer p{margin:4px 0}.made{opacity:.55;font-size:12px}
.lb{position:fixed;inset:0;z-index:20;background:#030407;display:flex}
.lb[hidden]{display:none}
.lb-img{flex:1;display:flex;align-items:center;justify-content:center;padding:24px;min-width:0}
.lb-img img{max-width:100%;max-height:100%;object-fit:contain;box-shadow:0 0 80px rgba(0,0,0,.8)}
.lb-info{width:340px;flex:none;background:var(--panel);border-left:1px solid var(--line);padding:56px 28px 28px;overflow:auto}
.lb-info h2{font:400 30px/1.15 var(--serif);margin:0}
.lb-info .ty{color:var(--gold);margin:6px 0 20px;font-style:italic;font-family:var(--serif)}
.lines{list-style:none;padding:0;margin:0 0 20px;display:grid;gap:10px;color:#c7ccd7;font-size:14.5px}
.lines li{padding-bottom:10px;border-bottom:1px solid var(--line)}
.lb-scopes{display:flex;flex-wrap:wrap;gap:10px 16px;margin-bottom:22px}.lb-scopes span{display:flex;align-items:center;gap:6px;font-size:14px}.lb-scopes svg{width:30px;height:30px}
.dl{font-size:14px}
.lb button{position:absolute;z-index:2;background:rgba(255,255,255,.06);border:0;color:var(--text);font-size:34px;width:52px;height:52px;border-radius:50%;cursor:pointer;line-height:1}
.lb button:hover{background:rgba(231,194,125,.25)}
.lb .x{top:14px;right:14px;font-size:30px}.lb .prev{left:16px;top:50%;transform:translateY(-50%)}.lb .next{right:356px;top:50%;transform:translateY(-50%)}
@media (max-width:860px){.who{flex-direction:column;gap:24px}.portrait{width:160px;height:160px}.lb{flex-direction:column}.lb-info{width:auto;max-height:42vh;border-left:0;border-top:1px solid var(--line);padding:20px}.lb .next{right:16px;top:40%}.lb .prev{top:40%}.grid{columns:1}.top{padding:14px 18px}.links a{margin-left:16px}}
""".trim()

    private val JS = """
(function(){
var D=JSON.parse(document.getElementById('data').textContent);
// A few hundred stars over the top of the page.
var c=document.querySelector('.stars');if(c){var x=c.getContext('2d');function draw(){var w=c.width=c.offsetWidth*devicePixelRatio,h=c.height=c.offsetHeight*devicePixelRatio,s=1;function r(){s=(s*16807)%2147483647;return s/2147483647}for(var i=0;i<w*h/6000;i++){var a=r()*.8+.1,z=r()<.03?1.6:r()*.9+.2;x.fillStyle='rgba(255,'+(235+r()*20|0)+','+(220+r()*35|0)+','+a+')';x.beginPath();x.arc(r()*w,r()*h,z*devicePixelRatio,0,7);x.fill()}}draw();addEventListener('resize',draw)}
// Filters.
var bs=document.querySelectorAll('.filters button'),cards=document.querySelectorAll('.card');
bs.forEach(function(b){b.onclick=function(){bs.forEach(function(o){o.classList.toggle('on',o===b)});var f=b.dataset.f;cards.forEach(function(k){k.classList.toggle('hide',f!=='*'&&k.dataset.tags.split(' ').indexOf(f)<0)})}});
// The large view.
var lb=document.querySelector('.lb'),im=lb.querySelector('.lb-img img'),cur=0;
function vis(){return Array.prototype.filter.call(cards,function(k){return !k.classList.contains('hide')}).map(function(k){return +k.dataset.i})}
function show(i){cur=i;var d=D[i];im.src=d.full;im.alt=d.title;lb.querySelector('h2').textContent=d.title;lb.querySelector('.ty').textContent=d.type;
var ul=lb.querySelector('.lines');ul.innerHTML='';d.info.forEach(function(t){var li=document.createElement('li');li.textContent=t;ul.appendChild(li)});
var sc=lb.querySelector('.lb-scopes');sc.innerHTML='';d.scopes.forEach(function(s){var e=document.createElement('span');e.innerHTML=s.svg;e.appendChild(document.createTextNode(s.label));sc.appendChild(e)});
lb.querySelector('.dl').href=d.full;lb.hidden=false;document.body.style.overflow='hidden';if(location.hash!=='#p'+i)history.replaceState(null,'','#p'+i)}
function close(){lb.hidden=true;document.body.style.overflow='';history.replaceState(null,'',location.pathname)}
function step(n){var v=vis(),k=v.indexOf(cur);if(k<0)k=0;show(v[(k+n+v.length)%v.length])}
cards.forEach(function(k){k.onclick=function(){show(+k.dataset.i)};k.onkeydown=function(e){if(e.key==='Enter')show(+k.dataset.i)}});
lb.querySelector('.x').onclick=close;lb.querySelector('.prev').onclick=function(){step(-1)};lb.querySelector('.next').onclick=function(){step(1)};
lb.querySelector('.lb-img').onclick=function(e){if(e.target!==im)close()};
addEventListener('keydown',function(e){if(lb.hidden)return;if(e.key==='Escape')close();if(e.key==='ArrowRight')step(1);if(e.key==='ArrowLeft')step(-1)});
var sx=null;lb.addEventListener('touchstart',function(e){sx=e.touches[0].clientX},{passive:true});lb.addEventListener('touchend',function(e){if(sx===null)return;var d=e.changedTouches[0].clientX-sx;if(Math.abs(d)>50)step(d<0?1:-1);sx=null});
var m=/^#p(\d+)$/.exec(location.hash);if(m&&D[+m[1]])show(+m[1]);
})();
""".trim()
}
