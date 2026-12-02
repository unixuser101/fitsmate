package app.fitsmate.core

import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Finds DWARF telescopes on the current WiFi. In station mode the scope joins your home WiFi or
 * phone hotspot and gets an address from the router, so FitsMate probes every address on the
 * subnet for an FTP server and keeps the ones that look like a DWARF (an `Astronomy` folder).
 */
class ScopeFinder(
    private val socketFactory: SocketFactory = SocketFactory.getDefault(),
    private val port: Int = 21,
    private val smbPort: Int = 445,
    private val probeTimeoutMillis: Int = 500,
    private val threads: Int = 48,
) {
    /** [brand] is "DWARF", "Seestar", or null when the server didn't look like either. */
    data class Found(val host: String, val brand: String?, val folders: List<String>) {
        val looksLikeDwarf: Boolean get() = brand != null
    }

    /** Probes [hosts] in parallel; calls [onProgress] with (done, total). Results come back DWARFs first. */
    fun scan(hosts: List<String>, onProgress: (Int, Int) -> Unit = { _, _ -> }): List<Found> {
        val pool = Executors.newFixedThreadPool(threads.coerceAtMost(hosts.size.coerceAtLeast(1)))
        try {
            val done = java.util.concurrent.atomic.AtomicInteger()
            val open = pool.invokeAll(hosts.map { h ->
                Callable {
                    val ports = listOf(port, smbPort).filter { portOpen(h, it) }
                    onProgress(done.incrementAndGet(), hosts.size)
                    if (ports.isEmpty()) null else h to ports
                }
            }).mapNotNull { it.get() }
            return open.map { (h, ports) -> identify(h, ports) }.sortedWith(compareByDescending<Found> { it.looksLikeDwarf }.thenBy { ipSortKey(it.host) })
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    private fun portOpen(host: String, port: Int): Boolean = try {
        socketFactory.createSocket().use { s: Socket ->
            s.connect(InetSocketAddress(host, port), probeTimeoutMillis)
            true
        }
    } catch (e: Exception) {
        false
    }

    private fun identify(host: String, ports: List<Int>): Found {
        if (port in ports) runCatching {
            FtpScopeClient(host = host, port = port, socketFactory = socketFactory, timeoutMillis = 4000).use { c ->
                c.connect()
                val folders = c.list("/").filter { it.isDirectory }.map { it.name }
                val dwarf = folders.any { it.equals("Astronomy", ignoreCase = true) || it.startsWith("DWARF", ignoreCase = true) }
                if (dwarf) return Found(host, "DWARF", folders)
            }
        }
        if (smbPort in ports) runCatching {
            SmbScopeClient(host, port = smbPort, socketFactory = socketFactory, timeoutSeconds = 5).use { c ->
                c.connect()
                val folders = c.list("/").filter { it.isDirectory }.map { it.name }
                return Found(host, "Seestar", folders)
            }
        }
        return Found(host, null, emptyList())
    }

    companion object {
        /**
         * Addresses to probe for a phone at [own] with network [prefixLength]. Large networks are
         * narrowed to the phone's own /24, which is how home routers and hotspots hand out addresses.
         */
        fun candidates(own: Inet4Address, prefixLength: Int): List<String> {
            val prefix = prefixLength.coerceIn(24, 30)
            val ip = own.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
            val mask = (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
            val network = ip and mask
            val count = 1L shl (32 - prefix)
            return (1 until count - 1).map { network + it }.filter { it != ip }.map { v ->
                InetAddress.getByAddress(byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())).hostAddress
            }
        }

        private fun ipSortKey(host: String) = host.split('.').mapNotNull { it.toIntOrNull() }.fold(0L) { a, b -> a * 256 + b }
    }
}
