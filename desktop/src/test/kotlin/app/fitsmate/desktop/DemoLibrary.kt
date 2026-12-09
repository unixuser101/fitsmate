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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.system.exitProcess

/**
 * A messy archive like one that grew by hand (Seestar `_sub` folders, a DWARF night in its own
 * folder, a copy of some subs, stacks among them, mixed filters): opens the Library, builds a
 * clean archive from it and opens that. Saves screenshots (run under Xvfb).
 */
fun main(args: Array<String>) {
    val base = args.getOrElse(0) { "/tmp/fitsmate-demo" }
    val subs = demoData(File("$base-src")).walkTopDown().filter { it.name.startsWith("M45_") }.sortedBy { it.name }.toList()
    val old = File("$base-messy").apply { deleteRecursively() }
    val clean = File("$base-clean").apply { deleteRecursively() }
    fun put(dir: String, names: List<String>, from: Int = 0) = names.forEachIndexed { i, n -> subs[(from + i) % subs.size].copyTo(File(old, "$dir/$n")) }
    put("Seestar S50/Raw Data/M 45_sub", (0 until 8).map { "Light_M 45_10.0s_IRCUT_20251118-2200%02d.fit".format(it * 10) })
    put("Seestar S50/Raw Data/SH2-142_sub", (0 until 5).map { "Light_SH2-142_20.0s_IRCUT_20251207-2300%02d.fit".format(it * 20) } +
        (0 until 4).map { "Light_SH2-142_10.0s_LP_20261012-2200%02d.fit".format(it * 10) } + "SH2-142_LP_10s_wizardstack_323f.fits", 3)
    put("Seestar S50/Raw Data/NGC 7032_sub", (0 until 6).map { "Light_NGC 7032_10.0s_IRCUT_20261014-0100%02d.fit".format(it * 10) }, 5)
    put("Seestar S50/Stacked/M 45_sub", (0 until 4).map { "Light_M 45_10.0s_IRCUT_20251118-2200%02d.fit".format(it * 10) })
    put("Seestar S50/Stacked/M 45", listOf("Stacked_8_M 45_10.0s_IRCUT_20251118-220100.fit", "DSO_Stacked_8_M 45.fit", "FitsMate_M 45_mosaic_684x_gesdt_AW3_stretch.fits"))
    put("M45/DwarfMini-2026-12-01", subs.take(12).map { it.name } + "failed_" + subs[12].name + "stacked-16_M45_15s60_Astro_20261201-043700000.fits")
    File("$base-src").walkTopDown().filter { it.isFile && it.name.startsWith("dark_") }.forEach { it.copyTo(File(old, "M45/DwarfMini-2026-12-01/Darks/${it.name}")) }

    val oldCount = old.walkTopDown().count { it.isFile }
    val shots = File(args.getOrElse(1) { "/tmp/fitsmate-shots" }).apply { mkdirs() }
    val state = AppState()
    application {
        Window(onCloseRequest = ::exitApplication, title = "FitsMate", state = rememberWindowState(size = DpSize(1280.dp, 820.dp))) {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { App(state) } }
            val win = window
            state.scope.launch {
                suspend fun shot(name: String) {
                    delay(1500)
                    withContext(Dispatchers.IO) { javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(win.bounds), "png", File(shots, "$name.png")) }
                }
                suspend fun idle() { delay(300); while (state.busy) delay(100) }
                state.chooseBatchOutput(null); state.chooseAstroWizardFolder(null)
                shot("library-0-start")
                state.openLibraryAt(old)
                delay(500); idle(); while (state.screen != Screen.Library) delay(200)
                state.libraryOpen = state.libraryTree.map { it.name }.toSet()
                val m45 = state.libraryTree.first { it.name.startsWith("M 45") || it.name.startsWith("M45") }
                state.librarySelected = m45.scopes.flatMap { s -> s.nights.map { state.libraryId(m45, s, it) } }.toSet()
                shot("library-1-messy")
                println("MESSY " + state.libraryTree.joinToString { t -> t.name + ":" + t.scopes.joinToString("/") { s -> s.name + "=" + s.nights.joinToString("+") { it.id + "x" + it.subs } } })
                println("BATCH " + state.batchTargets().joinToString { it.first + "=" + it.second.sumOf { s -> s.lightFrames.size } })
                val m45Stacks = state.batchTargets().count { it.first.replace(" ", "").startsWith("M45") }
                state.startArchive()
                shot("library-2a-setup")
                state.planArchive(clean).join(); idle()
                if (state.archiveJob?.examples.isNullOrEmpty()) { println("LIBRARY DEMO FAILED: no example paths"); exitProcess(1) }
                println("EXAMPLES " + state.archiveJob?.examples)
                shot("library-2-plan")
                state.runArchive()
                while (state.archiveJob?.finished != true) delay(200)
                shot("library-3-built")
                val standardFolders = listOf("M 45", "SH2-142", "NGC 7023").all { File(clean, "$it/Stacked").isDirectory && File(clean, "$it/Final").isDirectory }
                println("CLEAN " + clean.walkTopDown().filter { it.isFile }.map { it.relativeTo(clean).path }.sorted().joinToString("\n"))
                state.openArchive()
                delay(1000); idle(); while (state.screen != Screen.Library) delay(200)
                state.libraryOpen = state.libraryTree.map { it.name }.toSet()
                shot("library-4-clean")
                println("TREE " + state.libraryTree.joinToString { t -> t.name + ":" + t.scopes.joinToString("/") { s -> s.name + "=" + s.nights.joinToString("+") { it.id + "x" + it.subs } } })
                // Workflow: ingest a new night from a telescope's USB folder into the clean archive.
                val usb = File("$base-usb").apply { deleteRecursively() }
                val night = "Astronomy/DWARF_RAW_TELE_M 45_EXP_15_GAIN_60_2026-12-08-20-00-00-000"
                subs.take(6).forEachIndexed { i, f -> f.copyTo(File(usb, "$night/M 45_15s60_Astro_20261208-2001%02d000_9C.fits".format(i * 15))) }
                subs.first().copyTo(File(usb, "$night/stacked.fits"))
                state.startIngest()
                delay(500)
                shot("library-5-ingest")
                state.openLocal(usb).join(); idle()
                state.selected = state.sessions.filter { it.lightFrames.isNotEmpty() }.map { it.path }.toSet()
                state.screen = Screen.Sessions
                shot("library-6-ingest-pick")
                state.ingestSelected()
                while (state.copyJob?.result == null && state.copyJob?.error == null) delay(200)
                println("INGEST " + (state.copyJob?.result ?: state.copyJob?.error))
                state.finishIngest()
                delay(1000); idle(); while (state.screen != Screen.Library) delay(200)
                val ingested = File(clean, "M 45/DwarfMini/2026-12-08/lights").list()?.size ?: 0

                // Stack M 45 from the Library and send it to "AstroWizard" (a script that records its argument).
                val out = File("$base-stacks").apply { deleteRecursively(); mkdirs() }
                val sent = File("$base-astrowizard.txt").apply { delete() }
                val fake = File("$base-astrowizard.sh").apply { writeText("#!/bin/sh\necho \"$1\" > '${sent.path}'\n"); setExecutable(true) }
                state.chooseBatchOutput(out); state.chooseAstroWizardExe(fake.path); state.chooseOpenInAstroWizard(true)
                val m45clean = state.libraryTree.first { it.name == "M 45" }
                state.librarySelected = m45clean.scopes.flatMap { sc -> sc.nights.map { state.libraryId(m45clean, sc, it) } }.toSet()
                state.stackLibrarySelection()
                delay(500); while (state.batchRunning) delay(300)
                println("BATCH " + state.batch.map { it.target + ": " + it.status + " -> " + it.output })
                shot("library-7-stacked")
                delay(1500)
                state.back(); delay(500); idle()
                state.libraryOpen = emptySet()
                delay(3000)
                shot("library-8-outputs")
                val stackOut = state.libraryOutputs["M 45"]?.firstOrNull()
                println("OUTPUT " + stackOut?.file + " stale=" + state.libraryTree.firstOrNull { it.name == "M 45" }?.let(state::staleReason) + " sent=" + sent.takeIf { it.isFile }?.readText()?.trim())
                state.chooseBatchOutput(null); state.chooseAstroWizardExe("")

                // Earlier stacks put by hand in Stacked folders: one beside M 45's subs, two for M1 whose subs were lost.
                stackOut?.file?.copyTo(File(clean, "M 45/Stacked/M45_2024_old.fits"))
                stackOut?.file?.copyTo(File(clean, "M1/Stacked/M1_2023.fits")); stackOut?.file?.copyTo(File(clean, "M1/Stacked/M1_2024.fits"))
                state.openLibrary(); delay(500); idle(); while (state.screen != Screen.Library) delay(200)
                val withStacks = state.libraryTree.first { it.name == "M 45" }
                val m1 = state.libraryTree.firstOrNull { it.name == "M1" }
                println("EARLIER " + state.libraryTree.joinToString { t -> t.name + ":" + t.subs + "subs+" + t.stacks.size + "stacks" })
                state.libraryOpen = setOf("M 45", "M1")
                state.librarySelected = state.libraryIds(withStacks).toSet()
                shot("library-9-earlier-stacks")
                state.stackLibrarySelection()
                delay(500); while (state.batchRunning) delay(300)
                val plusStatus = state.batch.firstOrNull()?.let { it.status + " -> " + it.output }
                println("PLUS " + plusStatus)
                var m1Status: String? = null
                if (m1 != null) {
                    state.back(); delay(500); idle()
                    state.librarySelected = state.libraryIds(m1).toSet()
                    state.stackLibrarySelection()
                    delay(500); while (state.batchRunning) delay(300)
                    m1Status = state.batch.firstOrNull()?.let { it.status + " -> " + it.output }
                    println("M1 " + m1Status)
                    shot("library-10-m1-combined")
                }

                // Copy the old archive's stacks into each object's Stacked folder, and a signed final picture into M 45/Final.
                val signed = File(clean, "M 45/Final/M45_v2_signed.jpg").apply {
                    javax.imageio.ImageIO.write(java.awt.image.BufferedImage(64, 48, java.awt.image.BufferedImage.TYPE_INT_RGB).apply {
                        createGraphics().apply { color = java.awt.Color(40, 90, 200); fillRect(0, 0, 64, 48); color = java.awt.Color.WHITE; fillOval(20, 14, 20, 20); dispose() }
                    }, "jpg", this)
                }
                state.back(); delay(500); idle()
                state.planStackImport(old)
                delay(500); while (state.stackImport?.scanning == true) delay(200)
                val imp = state.stackImport
                println("IMPORT plan " + imp?.todo?.map { it.relativePath } + " already=" + imp?.already + " edits=" + imp?.plan?.editSteps + " unknown=" + imp?.plan?.unknown?.map { it.path })
                shot("library-11-import-plan")
                state.runStackImport()
                while (state.stackImport?.finished != true) delay(200)
                println("IMPORT done linked=" + state.stackImport?.linked + " copied=" + state.stackImport?.copied + " failed=" + state.stackImport?.failed + " " + state.stackImport?.firstProblem)
                state.finishStackImport()
                delay(500); idle(); while (state.screen != Screen.Library) delay(200)
                val m45final = state.libraryTree.first { it.name == "M 45" }
                println("FINAL " + m45final.finals.map { it.name } + " signed=" + m45final.signed.size + " stacks=" + m45final.stacks.map { it.file.name })
                val outputsInStacked = state.libraryOutputs["M 45"].orEmpty().any { it.file.parentFile.name == "Stacked" }
                val ownNotAutoTicked = m45final.stacks.none { it.file.name.startsWith("FitsMate_") } || state.libraryIds(m45final).none { "FitsMate_" in it }
                // A newer edit saved in Final becomes the newest version (and the picture) without a Refresh.
                delay(1100)
                File(clean, "M 45/Final/M45_v3.png").also { f -> javax.imageio.ImageIO.write(java.awt.image.BufferedImage(64, 48, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", f) }
                state.refreshFinals()
                val newestFinal = state.libraryTree.first { it.name == "M 45" }.finals.firstOrNull()?.name
                println("FINAL after new edit: " + state.libraryTree.first { it.name == "M 45" }.finals.map { it.name } + " outputsInStacked=" + outputsInStacked)
                state.libraryOpen = setOf("M 45")
                delay(2000)
                shot("library-12-final")
                // Click the picture: choose the signed version instead of the newest.
                val m45now = state.libraryTree.first { it.name == "M 45" }
                state.choosingThumbnail = m45now
                delay(1500)
                shot("library-13-choose-picture")
                state.chooseThumbnail(m45now, m45now.finals.first { "signed" in it.name })
                val pickedName = state.thumbnailChoice(m45now)?.name
                delay(1500)
                shot("library-14-signed-picture")
                state.chooseThumbnail(m45now, null)

                // What made each stack, the Stacked list and the Final window.
                val sourcesCsv = File(clean, "M 45/Stacked").listFiles().orEmpty().filter { it.name.endsWith("_sources.csv") }
                val plusSources = app.fitsmate.core.StackSources.read(File(clean, "M 45/Stacked/FitsMate_M 45_26x_plus_1_stacks_v2.fits"))
                val rawSources = sourcesCsv.mapNotNull { f -> app.fitsmate.core.StackSources.parse(f.readText()).takeIf { l -> l.any { it.role == "sub" } } }.firstOrNull()
                println("SOURCES " + sourcesCsv.map { it.name } + " plus=" + plusSources?.map { it.role + ":" + it.name } + " rawSubs=" + rawSources?.count { it.role == "sub" } + " rawNights=" + rawSources?.map { it.folder }?.distinct())
                state.showingStacks = m45now
                delay(1500)
                shot("library-15-stacks")
                state.showingStacks = null
                state.showingFinals = m45now
                delay(2500)
                withContext(Dispatchers.IO) { javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(java.awt.Rectangle(java.awt.Toolkit.getDefaultToolkit().screenSize)), "png", File(shots, "library-16-finals-window.png")) }
                state.showingFinals = null

                // Crop Final pictures into new ones: a JPG (64x48) and a FITS (the stack), originals unchanged.
                val jpgCrop = state.saveFinalCrop(signed, app.fitsmate.core.FinalCrop.Fractions(0.25, 0.25, 0.75, 0.75))
                val fitsFinal = File(clean, "M 45/Stacked/FitsMate_M 45_26x_plus_1_stacks_v2.fits").copyTo(File(clean, "M 45/Final/M45_final.fits"))
                val fitsCrop = state.saveFinalCrop(fitsFinal, app.fitsmate.core.FinalCrop.Fractions(0.0, 0.0, 0.5, 0.5))
                val jpgSize = state.pictureSize(jpgCrop); val fitsSize = state.pictureSize(fitsCrop); val fitsFull = state.pictureSize(fitsFinal)
                val cropPreview = runCatching { fitsCrop.inputStream().buffered().use { app.fitsmate.core.Fits.readPreview(it, 400) } }.getOrNull()
                println("CROP " + jpgCrop.name + " " + jpgSize + " " + fitsCrop.name + " " + fitsSize + " of " + fitsFull + " previewOk=" + (cropPreview != null) + " signedStill=" + state.pictureSize(signed))
                state.refreshFinals()
                state.showingFinals = state.libraryTree.first { it.name == "M 45" }
                delay(2500)
                withContext(Dispatchers.IO) { javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(java.awt.Rectangle(java.awt.Toolkit.getDefaultToolkit().screenSize)), "png", File(shots, "library-16b-finals-with-crops.png")) }
                state.showingFinals = null
                val cropsOk = jpgCrop.name == "M45_v2_signed_crop.jpg" && jpgSize == (32 to 24) && fitsSize != null && fitsFull != null &&
                    kotlin.math.abs(fitsSize.first - fitsFull.first / 2) <= 1 && kotlin.math.abs(fitsSize.second - fitsFull.second / 2) <= 1 && cropPreview != null &&
                    state.pictureSize(signed) == (64 to 48) && state.libraryTree.first { it.name == "M 45" }.finals.any { it.name == "M45_final_crop.fits" }

                // Archive check: a DWARF sub put in the S50 folder, and an M 45 sub in SH2-142's folder.
                val lightsS50 = File(clean, "M 45/S50/2025-11-18/lights")
                val dwarfSub = File(clean, "M 45/DwarfMini").walkTopDown().first { it.isFile && it.name.startsWith("M45_") }
                dwarfSub.copyTo(File(lightsS50, dwarfSub.name))
                val seestarSub = lightsS50.listFiles()!!.first { it.name.startsWith("Light_") }
                val strayPath = "SH2-142/S50/2025-12-07/lights/${seestarSub.name}"
                seestarSub.copyTo(File(clean, strayPath))
                state.startArchiveCheck()
                while (state.archiveCheck?.issues == null) delay(200)
                val found = state.archiveCheck!!.issues!!
                println("CHECK " + found.map { it.entry.path + " | " + it.problems + " -> " + it.suggested })
                shot("library-17-check")
                val planted = setOf("M 45/S50/2025-11-18/lights/${dwarfSub.name}", strayPath)
                state.archiveCheck = state.archiveCheck!!.copy(picked = state.archiveCheck!!.picked.filter { it in planted }.toSet())
                state.fixArchiveIssues()
                while (state.archiveCheck?.finished != true) delay(200)
                val movedOk = File(clean, "M 45/DwarfMini/2025-11-18/lights/${dwarfSub.name}").isFile && File(clean, "M 45/S50/2025-12-07/lights/${seestarSub.name}").isFile &&
                    !File(clean, strayPath).exists() && !File(lightsS50, dwarfSub.name).exists()
                println("CHECK moved=" + state.archiveCheck?.moved + " ok=" + movedOk)
                state.closeArchiveCheck()

                val files = clean.walkTopDown().filter { it.isFile }.map { it.relativeTo(clean).invariantSeparatorsPath }.filter { !app.fitsmate.core.isInStacksFolder(it) && !app.fitsmate.core.isInFinalFolder(it) && !it.startsWith("M1/") }
                    // Stacks saved in an object's own folder (M 45/FitsMate_…) are outputs, not archived subs.
                    .filter { !(it.count { c -> c == '/' } == 1 && it.substringAfter('/').startsWith("FitsMate_")) }.toList()

                // Nights per stack, and combining two saved stacks ticked in the Stacked list.
                val m45t = state.libraryTree.first { it.name == "M 45" }
                val m45own = state.stacksOf(m45t).filter { it.name.startsWith("FitsMate_M 45_") && it.extension == "fits" }
                val plusStack = m45own.firstOrNull { "plus" in it.name }
                val plusNights = plusStack?.let(state::stackNights).orEmpty()
                println("NIGHTS " + m45own.map { it.name + " = " + state.stackNights(it)?.map { n -> n.label + "(" + n.subs + ")" } })
                val toCombine = m45own.filter { "combined" !in it.name }.take(2)
                state.showingStacks = m45t; delay(800); shot("library-17b-stack-nights")
                state.combineStacks(m45t, toCombine)
                delay(500); while (state.batchRunning) delay(300)
                val combinedOut = File(clean, "M 45/Stacked").listFiles()!!.firstOrNull { "_combined_2_stacks" in it.name && it.extension == "fits" }
                println("COMBINED " + state.batch.firstOrNull()?.let { it.status + " -> " + it.output } + " file=" + combinedOut?.name)
                val combinedNights = combinedOut?.let(state::stackNights).orEmpty()
                val nightsOk = plusNights.size >= 2 && plusNights.all { it.date != null && it.scope != null } && toCombine.size == 2 && combinedOut != null && combinedNights.isNotEmpty()
                state.back(); delay(500); idle()

                // M1 has no subs, only earlier stacks: Open in AstroWizard sends its newest one.
                val sent2 = File("$base-astrowizard2.txt").apply { delete() }
                val fake2 = File("$base-astrowizard2.sh").apply { writeText("#!/bin/sh\necho \"$1\" > '${sent2.path}'\n"); setExecutable(true) }
                state.chooseAstroWizardExe(fake2.path)
                val m1Newest = state.libraryTree.firstOrNull { it.name == "M1" }?.let(state::stacksOf)?.firstOrNull()
                if (m1Newest != null) { state.sendToAstroWizard(m1Newest).join(); delay(1500) }
                val m1Sent = sent2.takeIf { it.isFile }?.readText()?.trim()
                println("M1 ASTROWIZARD " + m1Newest?.name + " -> " + m1Sent)
                state.chooseAstroWizardExe("")
                val m1AwOk = m1Newest != null && m1Sent != null && File(m1Sent).name == m1Newest.name

                // Trashcan: delete an old stack (and its JPG, log, sources). No Recycle Bin here, so it goes to _trash.
                val oldStack = File(clean, "M 45/Stacked").listFiles()!!.first { it.name.startsWith("FitsMate_M 45_26x_") && it.name.endsWith(".fits") && "plus" !in it.name }
                val family = state.stackFamily(oldStack).map { it.name }
                state.showingStacks = state.libraryTree.first { it.name == "M 45" }
                delay(1000)
                shot("library-18-stacks-before-delete")
                state.deleteStack(oldStack).join(); delay(500); idle()
                val trashed = File(clean, "_trash").walkTopDown().filter { it.isFile }.map { it.name }.toList()
                println("TRASH stack " + family + " -> " + trashed + " shown=" + state.showingStacks?.let(state::stacksOf)?.map { it.name })
                val stackDeleted = family.size >= 3 && family.none { File(oldStack.parentFile, it).exists() } && family.all { it in trashed } &&
                    state.showingStacks?.let(state::stacksOf)?.none { it.name == oldStack.name } == true
                state.showingStacks = null

                // Bad subs: check M 45's nights, then move the bad ones to the trash.
                val subsBefore = state.libraryTree.first { it.name == "M 45" }.subs
                state.checkBadSubs(state.libraryTree.first { it.name == "M 45" })
                while (state.badSubs?.checking == true) delay(300)
                val badCount = state.badSubs?.count ?: -1
                val badNames = state.badSubs?.bad?.flatMap { it.second }?.map { it.name }.orEmpty()
                val badPaths = state.badSubs?.bad?.flatMap { it.second }?.map { it.path }.orEmpty().toSet()
                println("BAD SUBS " + badCount + " " + badNames)
                shot("library-19-bad-subs")
                var badDeleted = true
                if (badCount > 0) {
                    state.deleteBadSubs()
                    while (state.badSubs?.done == null) delay(300)
                    val subsAfter = state.libraryTree.first { it.name == "M 45" }.subs
                    val nowTrashed = File(clean, "_trash").walkTopDown().filter { it.isFile }.map { it.name }.toSet()
                    println("BAD SUBS done: " + state.badSubs?.done + " subs " + subsBefore + " -> " + subsAfter)
                    // The same sub can be filed twice (counted once), so check the bad copies are gone rather than the count.
                    val stillListed = state.libraryTree.flatMap { t -> t.scopes.flatMap { sc -> sc.nights.flatMap { n -> n.sets.flatMap { it.lightFrames.map { e -> e.path } } } } }.toSet()
                    badDeleted = subsAfter <= subsBefore && badNames.all { it in nowTrashed } && badPaths.none { it in stillListed }
                }
                state.closeBadSubs()
                val problems = listOfNotNull(
                    "old archive changed".takeIf { old.walkTopDown().count { it.isFile } != oldCount },
                    "a stack or failed sub was archived".takeIf { files.any { f -> app.fitsmate.core.isNotRawSub(f) } },
                    "NGC 7032 not renamed".takeIf { files.none { it.startsWith("NGC 7023/S50/2026-10-13/lights/") } },
                    "duplicates archived".takeIf { files.count { it.startsWith("M 45/S50/2025-11-18/lights/") && it.endsWith(".fit") } != 8 },
                    "DWARF darks not beside lights".takeIf { files.none { it.startsWith("M 45/DwarfMini/2026-11-30/darks/") } },
                    "M 45 scopes not stacked together".takeIf { m45Stacks != 1 },
                    "ingest did not file the new night".takeIf { ingested != 6 },
                    "ingest copied a stack".takeIf { File(clean, "M 45/DwarfMini/2026-12-08").walkTopDown().any { it.name == "stacked.fits" } },
                    "selection not cleared after the stack".takeIf { state.librarySelected.isNotEmpty() },
                    "object folders lack Stacked and Final".takeIf { !standardFolders },
                    "old stacks not copied in".takeIf {
                        listOf("M 45/Stacked/Stacked_8_M 45_10.0s_IRCUT_20251118-220100.fit", "M 45/Stacked/DSO_Stacked_8_M 45.fit",
                            "M 45/Stacked/stacked-16_M45_15s60_Astro_20261201-043700000.fits", "SH2-142/Stacked/SH2-142_LP_10s_wizardstack_323f.fits")
                            .any { !File(clean, it).isFile } || imp?.plan?.editSteps != 1 || File(clean, "M 45/Stacked").list()!!.any { "_AW3_" in it }
                    },
                    "Library stacks not saved in Stacked".takeIf { !outputsInStacked || !ownNotAutoTicked },
                    "new Final edit not picked up".takeIf { newestFinal != "M45_v3.png" },
                    "stack sources not recorded".takeIf { plusSources == null || plusSources.none { it.role == "stack" } || rawSources == null || rawSources.count { it.role == "sub" } < 20 },
                    "archive check missed a misplaced sub".takeIf { planted.any { p -> found.none { it.entry.path == p && it.suggested != null } } },
                    "archive check didn't move the subs".takeIf { !movedOk },
                    "Final crops not saved right".takeIf { !cropsOk },
                    "old stack not moved to the trash".takeIf { !stackDeleted },
                    "stack nights not shown or stacks not combined".takeIf { !nightsOk },
                    "earlier stack without subs not opened in AstroWizard".takeIf { !m1AwOk },
                    "bad subs not checked or not deleted".takeIf { badCount < 0 || !badDeleted },
                    "picture choice not kept".takeIf { pickedName != "M45_v2_signed.jpg" },
                    "Final not listed".takeIf { m45final.finals.size != 1 || m45final.signed.size != 1 || !signed.isFile },
                    "earlier stacks not listed".takeIf { withStacks.stacks.size != 1 || m1 == null || m1.stacks.size != 2 || m1.subs != 0 },
                    "new subs not combined with the earlier stack".takeIf { plusStatus == null || !plusStatus.startsWith("Done") || "_plus_1_stacks" !in plusStatus || !plusStatus.endsWith(File(clean, "M 45/Stacked/FitsMate_M 45_26x_plus_1_stacks_v2.fits").path) },
                    "earlier stacks alone not combined".takeIf { m1Status == null || !m1Status.startsWith("Done") || !m1Status.endsWith(File(clean, "M1/Stacked/FitsMate_M1_combined_2_stacks_v2.fits").path) },
                    "no stack in the output folder".takeIf { stackOut == null || !stackOut.file.path.startsWith(out.path) },
                    "AstroWizard not launched with the stack".takeIf { !sent.isFile || sent.readText().trim() != stackOut?.file?.absolutePath },
                    "AstroWizard.exe not found in its folder".takeIf {
                        val dir = File("$base-Astro Wizard").apply { deleteRecursively(); mkdirs() }
                        File(dir, "StackingWizard.exe").writeText("x"); File(dir, "AstroWizard.exe").writeText("x")
                        findAstroWizard(dir.path)?.name != "AstroWizard.exe" || findAstroWizard(File(dir, "AstroWizard.exe").path)?.name != "AstroWizard.exe"
                    },
                    "SH2-142 nights".takeIf { files.count { it.startsWith("SH2-142/S50/") && "/lights/" in it && it.endsWith(".fit") } != 9 },
                )
                println(if (problems.isEmpty()) "LIBRARY DEMO OK" else "LIBRARY DEMO FAILED: " + problems.joinToString("; "))
                exitProcess(if (problems.isEmpty()) 0 else 1)
            }
        }
    }
}
