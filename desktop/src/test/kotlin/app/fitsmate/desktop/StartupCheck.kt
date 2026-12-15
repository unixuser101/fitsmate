package app.fitsmate.desktop

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files

/**
 * Start with Windows: a second launch hands its files to the open FitsMate and quits, and (on Windows)
 * the Run key gets the quoted FitsMate.exe path with --minimized, and is taken out again.
 * Arg (Windows CI): the app folder holding FitsMate.exe.
 */
fun main(args: Array<String>) {
    val home = Files.createTempDirectory("fitsmate-instance").toFile()
    val first = SingleInstance.claim(emptyList(), home) ?: error("The first FitsMate should open")
    val fits = File(home, "M 42.fits").apply { writeText("x") }
    check(SingleInstance.claim(listOf(fits.path), home) == null) { "A second FitsMate should hand over and quit" }
    val got = runBlocking { withTimeout(5000) { first.requests.receive() } }
    check(got == listOf(fits.absoluteFile)) { "The open FitsMate got $got" }
    println("Single instance: second launch handed over $got")

    if (Updater.isWindows) {
        val exe = File(args.firstOrNull() ?: error("Give the app folder"), "FitsMate.exe").absoluteFile
        check(exe.isFile) { "No $exe" }
        val before = Autostart.registered()
        try {
            Autostart.set(true, exe)
            val reg = Autostart.registered()
            println("Run key: $reg")
            check(reg == Autostart.command(exe)) { "Run key holds $reg, wanted ${Autostart.command(exe)}" }
            Autostart.set(false, exe)
            check(Autostart.registered() == null) { "Run key still holds FitsMate" }
            println("Start with Windows: added and removed")
        } finally { if (before != null) runCatching { Autostart.set(true, exe) } }
    }
    kotlin.system.exitProcess(0)
}
