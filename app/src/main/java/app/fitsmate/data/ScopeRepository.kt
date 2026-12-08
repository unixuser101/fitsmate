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
import app.fitsmate.core.ScopeClient
import app.fitsmate.core.SmbScopeClient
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

class FitsImage(val bitmap: Bitmap, val header: FitsHeader, val stats: app.fitsmate.core.FrameStats)

/**
 * Talks to the telescope. FTP has one control connection, so every call goes through [lock];
 * downloads land in the app cache so the UI and Coil only ever read local files.
 */
class ScopeRepository(private val context: Context) {
    companion object {
        /** Hotspot interface names used by Android and phone makers (ap0, swlan0, wlan1, softap0, …). */
        private val HOTSPOT_IF = Regex("^(ap|swlan|softap|wlan|wifi|wigig)\\d*$")
    }

    private val lock = Mutex()
    private var client: ScopeClient? = null
    val brand: String get() = client?.brand ?: "Telescope"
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

    private data class Subnet(val address: java.net.Inet4Address, val prefix: Int, val network: Network?)

    /**
     * Networks a telescope in station mode can be on: the WiFi the phone has joined, and the phone's
     * own hotspot. Android hides the hotspot from ConnectivityManager, so it is found by interface.
     */
    private fun localSubnets(): List<Subnet> {
        val out = ArrayList<Subnet>()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        wifiNetwork()?.let { n ->
            cm.getLinkProperties(n)?.linkAddresses?.firstOrNull { it.address is java.net.Inet4Address }?.let {
                out += Subnet(it.address as java.net.Inet4Address, it.prefixLength, n)
            }
        }
        val known = out.map { it.address }.toSet()
        runCatching {
            java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback && HOTSPOT_IF.matches(it.name) }
                .forEach { nif ->
                    nif.interfaceAddresses.firstOrNull { it.address is java.net.Inet4Address }?.let { a ->
                        val addr = a.address as java.net.Inet4Address
                        if (addr !in known) out += Subnet(addr, a.networkPrefixLength.toInt(), null)
                    }
                }
        }
        return out
    }

    /** WiFi traffic goes over the joined WiFi network; hotspot traffic uses the normal sockets. */
    private fun socketFactoryFor(host: String): javax.net.SocketFactory? {
        val target = runCatching { java.net.InetAddress.getByName(host) as? java.net.Inet4Address }.getOrNull()
        val subnets = localSubnets()
        val match = target?.let { t -> subnets.firstOrNull { sameSubnet(it.address, t, it.prefix) } }
        return when {
            match != null -> match.network?.socketFactory
            else -> wifiNetwork()?.socketFactory // e.g. the scope's own WiFi at 192.168.88.1
        }
    }

    private fun sameSubnet(a: java.net.Inet4Address, b: java.net.Inet4Address, prefix: Int): Boolean {
        fun v(x: java.net.Inet4Address) = x.address.fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xFF) }
        val mask = (0xFFFFFFFFL shl (32 - prefix.coerceIn(0, 32))) and 0xFFFFFFFFL
        return v(a) and mask == v(b) and mask
    }

    /** Scans the phone's WiFi and hotspot networks for telescopes (station mode). */
    suspend fun findScopes(onProgress: (Int, Int) -> Unit): List<app.fitsmate.core.ScopeFinder.Found> = withContext(Dispatchers.IO) {
        val subnets = localSubnets()
        if (subnets.isEmpty()) {
            throw IOException("This phone is not on WiFi and its hotspot is off. Join the telescope's WiFi network, or turn on your hotspot.")
        }
        val jobs = subnets.map { it to app.fitsmate.core.ScopeFinder.candidates(it.address, it.prefix) }
        val total = jobs.sumOf { it.second.size }
        var offset = 0
        jobs.flatMap { (subnet, hosts) ->
            val base = offset
            offset += hosts.size
            app.fitsmate.core.ScopeFinder(socketFactory = subnet.network?.socketFactory ?: javax.net.SocketFactory.getDefault())
                .scan(hosts) { done, _ -> onProgress(base + done, total) }
        }.sortedByDescending { it.looksLikeDwarf }
    }

    /** Connects to a DWARF (FTP) or, if there is no FTP server, a Seestar (SMB share). */
    suspend fun connect(host: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            client?.close()
            client = null
            val factory = socketFactoryFor(host)
            if (factory == null && localSubnets().isEmpty()) {
                throw IOException("This phone is not on WiFi. Join the telescope's WiFi network, or turn on your hotspot if the telescope uses it.")
            }
            val ftp = FtpScopeClient(host = host, socketFactory = factory, timeoutMillis = 5000)
            val ftpError = try {
                ftp.connect(); client = ftp; null
            } catch (e: IOException) {
                ftp.close(); e
            }
            if (client == null) {
                val smb = SmbScopeClient(host, socketFactory = factory, timeoutSeconds = 8)
                try {
                    smb.connect(); client = smb
                } catch (e: Exception) {
                    smb.close()
                    throw IOException(
                        "Could not reach a telescope at $host. Check you are on the telescope's WiFi (or the same network in station mode). " +
                            "(DWARF: ${ftpError?.message}; Seestar: ${e.message})", e,
                    )
                }
            }
        }
    }

    /** Opens a phone or USB folder (copies made earlier) in place of a telescope. */
    suspend fun openLocal(tree: android.net.Uri) = withContext(Dispatchers.IO) {
        lock.withLock {
            client?.close()
            client = DocumentScopeClient(context, tree)
        }
    }

    val isLocal: Boolean get() = client is DocumentScopeClient

    /** Only the quality numbers of a frame, decoded small for speed. */
    suspend fun frameStats(entry: RemoteEntry): app.fitsmate.core.FrameStats {
        val file = cached(entry)
        return withContext(Dispatchers.Default) { file.inputStream().buffered().use { Fits.readPreview(it, 800).stats } }
    }

    /** Full star metrics (FWHM, roundness, stars, background) for one frame. */
    suspend fun analyzeFrame(entry: RemoteEntry): app.fitsmate.core.FrameMetrics {
        val file = cached(entry)
        return withContext(Dispatchers.Default) {
            val lum = file.inputStream().buffered().use { Fits.readLuminance(it) }
            app.fitsmate.core.FrameAnalyzer().analyze(lum)
        }
    }

    /** Deletes files on the telescope (or open folder). Returns how many went, and why the rest didn't. */
    suspend fun deleteFiles(paths: Collection<String>): Pair<Int, String?> = withContext(Dispatchers.IO) {
        lock.withLock {
            val c = requireClient()
            c.ensureAlive()
            var n = 0
            for (p in paths) {
                try {
                    c.delete(p); n++
                } catch (e: app.fitsmate.core.DeleteRefusedException) {
                    return@withLock n to "The telescope doesn't allow deleting over WiFi."
                } catch (e: IOException) {
                    return@withLock n to (e.message ?: "Delete failed")
                }
            }
            n to null
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        lock.withLock { client?.close(); client = null }
    }

    private fun requireClient(): ScopeClient =
        client ?: throw IOException("Not connected to the telescope. Go back and tap Connect.")

    suspend fun scan(): List<Session> = withContext(Dispatchers.IO) {
        lock.withLock { SessionScanner(requireClient().also { it.ensureAlive() }).scan("/") }
    }

    /** Local copy of a remote file, downloaded once per path and size. */
    private fun cacheFile(entry: RemoteEntry) = File(cacheRoot, key(entry) + "." + entry.name.substringAfterLast('.', "bin"))

    /**
     * A frame for the stacker: read from the cache when Review already fetched it, otherwise
     * streamed straight from the telescope so a long session doesn't fill the phone's cache.
     */
    fun stackInput(
        entry: RemoteEntry,
        dark: app.fitsmate.core.stack.Stacker.Input? = null,
        flats: List<app.fitsmate.core.stack.Stacker.Input> = emptyList(),
        bias: app.fitsmate.core.stack.Stacker.Input? = null,
    ) = app.fitsmate.core.stack.Stacker.Input(entry.name, dark, flats = flats, bias = bias) { block ->
        val f = cacheFile(entry)
        if (f.exists() && f.length() == entry.size) f.inputStream().buffered(1 shl 16).use(block)
        else kotlinx.coroutines.runBlocking {
            lock.withLock { requireClient().also { it.ensureAlive() }.read(entry.path) { block(it) } }
        }
    }

    suspend fun cached(entry: RemoteEntry): File = withContext(Dispatchers.IO) {
        val target = cacheFile(entry)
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
            FitsImage(bmp, preview.header, preview.stats)
        }
    }

    /**
     * Opens a single FITS file the user picked or shared from another app (Files, a USB drive,
     * Drive...). Streams it straight from Android, so no telescope connection is needed.
     */
    suspend fun fitsPreview(uri: android.net.Uri, maxSide: Int = 2000): FitsImage = withContext(Dispatchers.IO) {
        val preview = (context.contentResolver.openInputStream(uri) ?: throw IOException("Android could not open that file"))
            .buffered(1 shl 16).use { Fits.readPreview(it, maxSide) }
        val bmp = Bitmap.createBitmap(preview.pixels, preview.width, preview.height, Bitmap.Config.ARGB_8888)
        FitsImage(bmp, preview.header, preview.stats)
    }

    private fun key(entry: RemoteEntry): String {
        val digest = MessageDigest.getInstance("SHA-1").digest("${entry.path}|${entry.size}".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }
}
