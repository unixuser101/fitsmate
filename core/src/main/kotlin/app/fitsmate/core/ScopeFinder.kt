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
    private val probeTimeoutMillis: Int = 500,
    private val threads: Int = 48,
) {
    data class Found(val host: String, val looksLikeDwarf: Boolean, val folders: List<String>)

    /** Probes [hosts] in parallel; calls [onProgress] with (done, total). Results come back DWARFs first. */
    fun scan(hosts: List<String>, onProgress: (Int, Int) -> Unit = { _, _ -> }): List<Found> {
        val pool = Executors.newFixedThreadPool(threads.coerceAtMost(hosts.size.coerceAtLeast(1)))
        try {
            val done = java.util.concurrent.atomic.AtomicInteger()
            val open = pool.invokeAll(hosts.map { h ->
                Callable { (if (portOpen(h)) h else null).also { onProgress(done.incrementAndGet(), hosts.size) } }
            }).mapNotNull { it.get() }
            return open.map { identify(it) }.sortedWith(compareByDescending<Found> { it.looksLikeDwarf }.thenBy { ipSortKey(it.host) })
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    private fun portOpen(host: String): Boolean = try {
        socketFactory.createSocket().use { s: Socket ->
            s.connect(InetSocketAddress(host, port), probeTimeoutMillis)
            true
        }
    } catch (e: Exception) {
        false
    }

    private fun identify(host: String): Found = try {
        FtpScopeClient(host = host, port = port, socketFactory = socketFactory, timeoutMillis = 4000).use { c ->
            c.connect()
            val folders = c.list("/").filter { it.isDirectory }.map { it.name }
            Found(host, folders.any { it.equals("Astronomy", ignoreCase = true) || it.startsWith("DWARF", ignoreCase = true) }, folders)
        }
    } catch (e: Exception) {
        Found(host, false, emptyList())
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
