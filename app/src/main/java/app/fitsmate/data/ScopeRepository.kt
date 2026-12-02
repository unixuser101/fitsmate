package app.fitsmate.data

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.fitsmate.core.CopyPlan
import app.fitsmate.core.Fits
import app.fitsmate.core.FitsHeader
import app.fitsmate.core.FtpScopeClient
import app.fitsmate.core.RemoteEntry
import app.fitsmate.core.Session
import app.fitsmate.core.SessionScanner
import app.fitsmate.core.ShotsInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class FitsImage(val bitmap: Bitmap, val header: FitsHeader)

/**
 * Talks to the telescope. FTP has one control connection, so every call goes through [lock];
 * downloads land in the app cache so the UI and Coil only ever read local files.
 */
class ScopeRepository(private val context: Context) {
    private val lock = Mutex()
    private var client: FtpScopeClient? = null
    private val cacheRoot = File(context.cacheDir, "scope").apply { mkdirs() }

    /** The phone's WiFi network, used so FTP reaches the scope even when mobile data is on. */
    private fun wifiNetwork(): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    /**
     * A network that reaches the internet while the phone sits on the scope's WiFi (which has none):
     * normally mobile data. Asks Android to bring mobile data up if it is idle.
     */
    suspend fun internetNetwork(): Network = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        fun usable(n: Network?) = n != null && cm.getNetworkCapabilities(n)?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } == true
        cm.activeNetwork?.takeIf(::usable)?.let { return@withContext it }
        @Suppress("DEPRECATION")
        cm.allNetworks.firstOrNull(::usable)?.let { return@withContext it }
        val request = android.net.NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        kotlinx.coroutines.withTimeoutOrNull(15_000) {
            kotlinx.coroutines.suspendCancellableCoroutine<Network> { cont ->
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (cont.isActive) cont.resumeWith(Result.success(network))
                    }
                }
                cm.requestNetwork(request, cb)
                cont.invokeOnCancellation { runCatching { cm.unregisterNetworkCallback(cb) } }
            }
        } ?: throw IOException("No internet connection. Turn on mobile data, or copy to a phone folder and upload later.")
    }

    /** Scans the phone's WiFi subnet for telescopes (station mode). */
    suspend fun findScopes(onProgress: (Int, Int) -> Unit): List<app.fitsmate.core.ScopeFinder.Found> = withContext(Dispatchers.IO) {
        val network = wifiNetwork() ?: throw IOException("This phone is not on WiFi. Join the WiFi network the telescope uses first.")
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val link = cm.getLinkProperties(network)?.linkAddresses?.firstOrNull { it.address is java.net.Inet4Address }
            ?: throw IOException("Could not read this phone's WiFi address.")
        val hosts = app.fitsmate.core.ScopeFinder.candidates(link.address as java.net.Inet4Address, link.prefixLength)
        app.fitsmate.core.ScopeFinder(socketFactory = network.socketFactory).scan(hosts, onProgress)
    }

    suspend fun connect(host: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            client?.close()
            client = null
            val network = wifiNetwork()
                ?: throw IOException("This phone is not on WiFi. Join the DWARF WiFi network first.")
            val c = FtpScopeClient(host = host, socketFactory = network.socketFactory)
            try {
                c.connect()
            } catch (e: IOException) {
                c.close()
                throw IOException("Could not reach the telescope at $host. Check you are on the DWARF WiFi. (${e.message})", e)
            }
            client = c
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        lock.withLock { client?.close(); client = null }
    }

    private fun requireClient(): FtpScopeClient =
        client ?: throw IOException("Not connected to the telescope. Go back and tap Connect.")

    suspend fun scan(): List<Session> = withContext(Dispatchers.IO) {
        lock.withLock { SessionScanner(requireClient().also { it.ensureAlive() }).scan("/") }
    }

    /** Local copy of a remote file, downloaded once per path and size. */
    suspend fun cached(entry: RemoteEntry): File = withContext(Dispatchers.IO) {
        val target = File(cacheRoot, key(entry) + "." + entry.name.substringAfterLast('.', "bin"))
        if (target.exists() && target.length() == entry.size) return@withContext target
        lock.withLock {
            val tmp = File(target.path + ".part")
            requireClient().read(entry.path) { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!tmp.renameTo(target)) throw IOException("Could not save ${entry.name} to the cache")
        }
        target
    }

    suspend fun copy(plan: CopyPlan, destination: suspend () -> Destination, deleteAfterCopy: Set<String>, onProgress: (CopyProgress) -> Unit): CopyResult =
        withContext(Dispatchers.IO) {
            val dest = destination()
            lock.withLock {
                val c = requireClient()
                c.ensureAlive()
                Copier(c).copy(plan, dest, deleteAfterCopy, onProgress)
            }
        }

    suspend fun shotsInfo(session: Session): ShotsInfo? {
        val entry = session.files.firstOrNull { it.name.equals("shotsInfo.json", ignoreCase = true) } ?: return null
        return runCatching { ShotsInfo.parse(cached(entry).readText()) }.getOrNull()
    }

    suspend fun fitsPreview(entry: RemoteEntry, maxSide: Int = 2000): FitsImage {
        val file = cached(entry)
        return withContext(Dispatchers.Default) {
            val preview = file.inputStream().buffered().use { Fits.readPreview(it, maxSide) }
            val bmp = Bitmap.createBitmap(preview.pixels, preview.width, preview.height, Bitmap.Config.ARGB_8888)
            FitsImage(bmp, preview.header)
        }
    }

    private fun key(entry: RemoteEntry): String {
        val digest = MessageDigest.getInstance("SHA-1").digest("${entry.path}|${entry.size}".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }
}
