package app.fitsmate.desktop

import app.fitsmate.core.ScopeIdentity
import java.io.File
import java.time.LocalDate
import javax.imageio.ImageIO

/**
 * The web gallery without the window: built from a folder of pictures named after their objects
 * (`M 42.jpg` …) with a sample profile, for a quick look in a browser. Needs no screen.
 *
 *     java -cp … app.fitsmate.desktop.GalleryCheckKt <pictures folder> <out folder> [signature.png]
 */
fun main(args: Array<String>) {
    val pics = File(args[0]); val out = File(args[1])
    val seestar = ScopeIdentity.Scope(ScopeIdentity.Kind.SEESTAR, "S50")
    val dwarf = ScopeIdentity.Scope(ScopeIdentity.Kind.DWARF, "DwarfMini")
    val about = mapOf(
        "M 45" to Triple(listOf(seestar, dwarf), listOf("Open cluster", "2 nights, 18 Nov 2025 – 1 Dec 2026 · Sample place", "Seestar S50 · DWARF mini", "684 × 10 s · 1.9 h"), 6840.0),
        "M 31" to Triple(listOf(dwarf, seestar), listOf("Galaxy", "3 nights, 21 Oct – 30 Nov 2026 · Sample place", "DWARF mini · Seestar S50 · mosaic", "1234 × 15 s · 5.1 h"), 18510.0),
        "M 42" to Triple(listOf(seestar), listOf("Emission nebula", "14 Jan 2026 · Sample place", "Seestar S50 · LP filter", "1139 × 10 s · 3.2 h"), 11390.0),
        "M 1" to Triple(listOf(seestar), listOf("Supernova remnant", "5 nights, 28 Nov – 6 Dec 2026", "Seestar S50 · LP filter", "5 stacks combined · 4.4 h", "Finished in SASpro with RC Astro"), 15800.0),
        "M 16" to Triple(listOf(seestar), listOf("Emission nebula", "12 Jul 2026", "Seestar S50 · LP filter", "166 × 20 s · 55 min", "Finished in SASpro with RC Astro"), 3320.0),
        "M 17" to Triple(listOf(seestar, dwarf), listOf("Emission nebula", "3 nights, 13 – 20 Jul 2026", "Seestar S50 · DWARF mini", "3 stacks combined · 2.6 h", "Finished in SASpro with RC Astro"), 9400.0),
    )
    val list = pics.listFiles { f -> f.extension.lowercase() in setOf("jpg", "jpeg", "png") }.orEmpty().sortedBy { it.name }.map { f ->
        val name = f.nameWithoutExtension
        val (scopes, lines, sec) = about[name] ?: Triple(listOf(seestar), listOf("Deep sky"), 3600.0)
        val title = app.fitsmate.core.PictureInfo.title(name)
        GalleryPicture(f, name, title, lines.first(), scopes, listOf(title) + lines.drop(1), app.fitsmate.core.LibraryTree.minutes(sec), sec,
            scopes.size + 1, LocalDate.of(2026, 12, 1).minusDays(name.length.toLong()))
    }.sortedByDescending { it.seconds }
    val profile = Profile(
        name = "David", headline = "Smart-telescope astrophotographer",
        bio = "I started with a Seestar S50 on the patio and caught the bug the first night M 42 appeared on the phone.\n\n" +
            "These days a DWARF mini joins it, and FitsMate copies, stacks and finishes the nights so I can spend more time under the stars.",
        place = "Sample place", lat = 51.4769, lon = -0.0005, showMap = true, mapDetail = MapDetail.KM, website = "example.com",
        kit = listOf(
            KitItem(KitKind.SMART_SCOPE, "Seestar S50", "50 mm f/5 apochromat"),
            KitItem(KitKind.SMART_SCOPE, "DWARF mini", "Tele lens"),
            KitItem(KitKind.FILTER, "Seestar LP filter", "Built-in dual-band for nebulae"),
            KitItem(KitKind.MOUNT, "Carbon fibre tripod"),
            KitItem(KitKind.SOFTWARE, "FitsMate", "Copying, stacking and this gallery"),
            KitItem(KitKind.SOFTWARE, "Seti Astro Suite Pro", "Finishing, with RC Astro"),
        ),
    )
    val sig = args.getOrNull(2)?.let { File(it) }?.takeIf { it.isFile }?.let { ImageIO.read(it) }?.let { FinalCard.trim(it) }
    val r = Gallery.build(out, list, profile, args.getOrNull(3)?.let(::File), GalleryOptions(signature = "David", sign = sig != null), sig, null, null) { println(it) }
    println("Built ${r.pictures} pictures: ${r.index}  map=${r.map}  skipped=${r.skipped}")
}
