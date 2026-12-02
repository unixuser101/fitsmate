package app.fitsmate.core

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session as SmbSession
import com.hierynomus.smbj.share.DiskShare
import java.io.IOException
import java.io.InputStream
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Reads a ZWO Seestar over its Windows file share (`EMMC Images`, guest access), on the
 * Seestar's own WiFi or in station mode.
 */
class SmbScopeClient(
    private val host: String,
    private val shareName: String = DEFAULT_SHARE,
    private val socketFactory: SocketFactory? = null,
    private val port: Int = 445,
    private val timeoutSeconds: Long = 15,
) : ScopeClient {
    private var client: SMBClient? = null
    private var connection: Connection? = null
    private var session: SmbSession? = null
    private var share: DiskShare? = null

    fun connect() {
        close()
        val config = SmbConfig.builder()
            .withTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .withSoTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .apply { socketFactory?.let { withSocketFactory(it) } }
            .build()
        val c = SMBClient(config)
        client = c
        try {
            val conn = c.connect(host, port)
            connection = conn
            val s = runCatching { conn.authenticate(AuthenticationContext.guest()) }
                .getOrElse { conn.authenticate(AuthenticationContext.anonymous()) }
            session = s
            share = s.connectShare(shareName) as? DiskShare ?: throw IOException("\"$shareName\" is not a file share")
        } catch (e: SMBApiException) {
            close()
            throw IOException("The telescope refused the file share (${e.status})", e)
        }
    }

    val isConnected: Boolean get() = share?.isConnected == true

    override val brand: String get() = "Seestar"

    override fun ensureAlive() {
        if (!isConnected) connect()
    }

    private fun disk(): DiskShare = share?.takeIf { it.isConnected } ?: run { connect(); share!! }

    private fun <T> withRetry(op: () -> T): T = try {
        op()
    } catch (e: Exception) {
        if (e is SMBApiException || e is NotFound) throw e
        connect()
        op()
    }

    private class NotFound(msg: String) : IOException(msg)

    override fun list(path: String): List<RemoteEntry> = withRetry {
        try {
            disk().list(smbPath(path)).filter { it.fileName != "." && it.fileName != ".." }.map {
                val dir = it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
                RemoteEntry(joinPath(path, it.fileName), dir, if (dir) 0 else it.endOfFile, it.lastWriteTime.toEpochMillis())
            }
        } catch (e: SMBApiException) {
            if (e.status == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND || e.status == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND) throw NotFound("No folder $path")
            throw IOException("Could not list $path (${e.status})", e)
        }
    }

    override fun <T> read(path: String, block: (InputStream) -> T): T = withRetry {
        disk().openFile(
            smbPath(path), EnumSet.of(AccessMask.GENERIC_READ), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
        ).use { f ->
            // Read exactly the file's size: some servers answer a read at end-of-file in a way
            // smbj cannot parse, so never ask past the end.
            val size = f.fileInformation.standardInformation.endOfFile
            block(SizedSmbStream(f, size))
        }
    }

    override fun delete(path: String) {
        try {
            withRetry { disk().rm(smbPath(path)) }
        } catch (e: SMBApiException) {
            if (e.status == NtStatus.STATUS_ACCESS_DENIED) {
                throw DeleteRefusedException("The telescope refused to delete $path (${e.status})")
            }
            throw IOException("Could not delete $path (${e.status})", e)
        }
    }

    override fun removeDirectory(path: String): Boolean =
        runCatching { withRetry { disk().rmdir(smbPath(path), false) }; true }.getOrDefault(false)

    override fun close() {
        runCatching { share?.close() }
        runCatching { session?.close() }
        runCatching { connection?.close() }
        runCatching { client?.close() }
        share = null; session = null; connection = null; client = null
    }

    private fun smbPath(path: String) = path.trim('/').replace('/', '\\')

    companion object {
        const val DEFAULT_SHARE = "EMMC Images"
        /** The Seestar's address on its own WiFi. */
        const val DEFAULT_HOST = "10.0.0.1"
    }
}

private class SizedSmbStream(private val file: com.hierynomus.smbj.share.File, private val size: Long) : InputStream() {
    private var pos = 0L
    private val one = ByteArray(1)

    override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (pos >= size) return -1
        val want = minOf(len.toLong(), size - pos, 1L shl 20).toInt()
        val n = file.read(b, pos, off, want)
        if (n <= 0) return -1
        pos += n
        return n
    }

    override fun available(): Int = (size - pos).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
