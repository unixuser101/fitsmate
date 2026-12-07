package app.fitsmate.desktop

import java.io.File

/**
 * Windows CI check of the no-install update: applies the current "latest" release's ZIP over a
 * copy of this build's app folder. The script waits for this process to exit, so CI checks the
 * folder in the next step. Args: app folder, file to write the expected build number to.
 */
fun main(args: Array<String>) {
    val dir = File(args[0])
    val r = Updater.latest() ?: error("No latest release")
    println("Latest release: build ${r.build}, zip=${r.zipUrl != null}, msi=${r.msiUrl != null}")
    val script = Updater.downloadAndApply(r, dir, msi = false) { }
    println("Update script started: ${script.path}")
    println(script.readText())
    File(args[1]).writeText(r.build.toString())
}
