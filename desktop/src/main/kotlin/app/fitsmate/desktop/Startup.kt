package app.fitsmate.desktop

import kotlinx.coroutines.channels.Channel
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption

/**
 * "Start FitsMate with Windows": a FitsMate value under the user's Run key
 * (HKCU\Software\Microsoft\Windows\CurrentVersion\Run), which opens `FitsMate.exe --minimized` at sign-in,
 * so the Star Archive server is up for the phone without opening FitsMate by hand. No admin rights needed,
 * and it shows in Task Manager's Startup apps, where it can also be turned off.
 */
object Autostart {
    const val VALUE = "FitsMate"
    const val MINIMIZED = "--minimized"
    private const val KEY = "HKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"

    private val exe: File? get() = Updater.appDir?.let { File(it, "FitsMate.exe") }?.takeIf { it.isFile }

    /** Only from the installed or unzipped Windows app; a development run has no FitsMate.exe. */
    val available: Boolean get() = Updater.isWindows && exe != null

    fun command(exe: File) = "\"${exe.absolutePath}\" $MINIMIZED"

    /** What the Run key starts now, or null when FitsMate isn't in it. */
    fun registered(): String? {
        if (!Updater.isWindows) return null
        val p = ProcessBuilder("reg", "query", KEY, "/v", VALUE).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (p.waitFor() != 0) return null
        return Regex("""\s${VALUE}\s+REG_(?:EXPAND_)?SZ\s+(.*)""", RegexOption.IGNORE_CASE).find(out)?.groupValues?.get(1)?.trim()
    }

    /**
     * Adds FitsMate to the Run key (pointing at this copy's FitsMate.exe, so a moved or reinstalled copy
     * is picked up) or takes it out. Goes through a .reg file so the quotes around the path survive.
     */
    fun set(on: Boolean, exe: File? = this.exe) {
        if (!Updater.isWindows) return
        val line = if (on) {
            val e = exe ?: throw IOException("FitsMate.exe not found.")
            if (registered() == command(e)) return
            "\"$VALUE\"=\"" + command(e).replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        } else {
            if (registered() == null) return
            "\"$VALUE\"=-"
        }
        val text = "Windows Registry Editor Version 5.00\r\n\r\n[$KEY]\r\n$line\r\n"
        val f = File.createTempFile("fitsmate-startup", ".reg")
        try {
            f.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE))
            val p = ProcessBuilder("reg", "import", f.path).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            if (p.waitFor() != 0) throw IOException(out.trim().ifEmpty { "reg import failed" })
        } finally { f.delete() }
    }
}

/**
 * One FitsMate at a time. With FitsMate starting at sign-in, opening it again from the Start menu (or
 * double-clicking a FITS file) would start a second copy whose Star Archive server can't get the port.
 * Instead the second copy hands its files to the first, which comes to the front, and quits.
 */
class SingleInstance private constructor(private val lock: FileLock?, private val server: ServerSocket?) {
    /** Files (possibly none) from each later launch; the window shows itself for each. */
    val requests = Channel<List<File>>(Channel.UNLIMITED)

    init {
        val server = server
        if (server != null) Thread({
            while (!server.isClosed) {
                runCatching {
                    server.accept().use { s ->
                        s.soTimeout = 5000
                        val lines = s.getInputStream().bufferedReader(Charsets.UTF_8).readLines()
                        if (lines.firstOrNull() == HELLO) requests.trySend(lines.drop(1).filter { it.isNotBlank() }.map(::File))
                    }
                }
            }
        }, "FitsMate single instance").apply { isDaemon = true }.start()
    }

    companion object {
        private const val HELLO = "FitsMate open"
        private val dir = File(System.getProperty("user.home"), ".fitsmate").apply { mkdirs() }

        /**
         * Becomes the one FitsMate, or passes [files] to the one already open and returns null (then quit).
         * If the lock can't be used or the open FitsMate doesn't answer, this copy opens on its own as before.
         */
        fun claim(files: List<String>, home: File = dir): SingleInstance? {
            val portFile = File(home, "instance.port")
            val channel = runCatching {
                FileChannel.open(File(home, "instance.lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            }.getOrNull() ?: return SingleInstance(null, null)
            val lock = runCatching { channel.tryLock() }.getOrNull()
            if (lock == null) {
                channel.close()
                // Another FitsMate holds the lock: show it. If it doesn't answer (still starting, or hung), open anyway.
                repeat(20) {
                    val port = portFile.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
                    if (port != null && runCatching {
                            Socket(InetAddress.getLoopbackAddress(), port).use { s ->
                                s.getOutputStream().bufferedWriter(Charsets.UTF_8).apply {
                                    write(HELLO + "\n"); files.forEach { write(File(it).absolutePath + "\n") }; flush()
                                }
                            }
                        }.isSuccess) return null
                    Thread.sleep(250)
                }
                return SingleInstance(null, null)
            }
            val server = runCatching { ServerSocket(0, 10, InetAddress.getLoopbackAddress()) }.getOrNull()
            server?.let { runCatching { portFile.writeText(it.localPort.toString()) } }
            return SingleInstance(lock, server)
        }
    }
}
