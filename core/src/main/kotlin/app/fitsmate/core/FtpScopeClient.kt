package app.fitsmate.core

import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import javax.net.SocketFactory

/**
 * Reads the DWARF mini over its WiFi FTP server (guest login, read only).
 *
 * On Android pass the scope WiFi network's [SocketFactory] so traffic goes to the
 * telescope even when the phone also has mobile data.
 */
class FtpScopeClient(
    private val host: String = DEFAULT_HOST,
    private val port: Int = 21,
    private val socketFactory: SocketFactory? = null,
    private val user: String = "anonymous",
    private val password: String = "fitsmate@",
    private val timeoutMillis: Int = 10_000,
) : ScopeClient {

    private val ftp = FTPClient()

    fun connect() {
        ftp.controlEncoding = StandardCharsets.UTF_8.name()
        ftp.connectTimeout = timeoutMillis
        ftp.setDefaultTimeout(timeoutMillis)
        socketFactory?.let { ftp.setSocketFactory(it) }
        ftp.connect(host, port)
        if (!FTPReply.isPositiveCompletion(ftp.replyCode)) {
            ftp.disconnect()
            throw IOException("Telescope refused the FTP connection (${ftp.replyString.trim()})")
        }
        if (!ftp.login(user, password)) {
            throw IOException("Telescope refused the guest login (${ftp.replyString.trim()})")
        }
        // UTF-8 file names: DWARF folder names can contain spaces and non-ASCII targets.
        ftp.sendCommand("OPTS UTF8 ON")
        ftp.enterLocalPassiveMode()
        ftp.setFileType(FTP.BINARY_FILE_TYPE)
        ftp.soTimeout = timeoutMillis
    }

    val isConnected: Boolean get() = ftp.isConnected

    override fun list(path: String): List<RemoteEntry> {
        val files = ftp.listFiles(path) ?: throw IOException("Could not list $path")
        return files.filter { it.name != "." && it.name != ".." }.map {
            RemoteEntry(
                path = joinPath(path, it.name),
                isDirectory = it.isDirectory,
                size = it.size,
                modifiedMillis = it.timestamp?.timeInMillis,
            )
        }
    }

    override fun <T> read(path: String, block: (InputStream) -> T): T {
        val stream = ftp.retrieveFileStream(path)
            ?: throw IOException("Could not open $path (${ftp.replyString.trim()})")
        try {
            return stream.use(block)
        } finally {
            if (!ftp.completePendingCommand()) {
                // An aborted transfer (we stopped reading early) is fine; the connection stays usable.
                if (!FTPReply.isPositiveCompletion(ftp.replyCode) && ftp.replyCode != 426 && ftp.replyCode != 451) {
                    throw IOException("Transfer of $path failed (${ftp.replyString.trim()})")
                }
            }
        }
    }

    override fun delete(path: String) {
        if (!ftp.deleteFile(path)) {
            val code = ftp.replyCode
            val msg = "The telescope refused to delete $path (${ftp.replyString.trim()})"
            // 5xx = permanent refusal, typically a read-only server; anything else is a one-off failure.
            if (code in 500..599) throw DeleteRefusedException(msg) else throw IOException(msg)
        }
    }

    override fun removeDirectory(path: String): Boolean = ftp.removeDirectory(path)

    override fun close() {
        if (ftp.isConnected) {
            runCatching { ftp.logout() }
            runCatching { ftp.disconnect() }
        }
    }

    companion object {
        const val DEFAULT_HOST = "192.168.88.1"
    }
}
