package app.fitsmate.data

import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * FitsMate on the PC acting as the Star Archive server, at [address] (e.g. `192.168.1.20:8642`,
 * or the PC's Tailscale name or 100.x address). Every call but [hello] gives the pass code.
 */
class ArchiveServerClient(address: String, private val key: String) {
    val base: String = normalise(address)

    private fun open(path: String, method: String = "GET", timeoutMillis: Int = 15_000): HttpURLConnection =
        (URL(base + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = timeoutMillis
            setRequestProperty("X-FitsMate-Key", key)
        }

    private fun HttpURLConnection.text(): String =
        (if (responseCode >= 400) errorStream else inputStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""

    private fun HttpURLConnection.fail(): Nothing {
        val msg = runCatching { JSONObject(text()).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
        throw IOException(msg ?: "The PC answered $responseCode")
    }

    /** Why the Star Archive couldn't be reached, with what to check. */
    class Unreachable(val reason: Reason, message: String, cause: Throwable? = null) : IOException(message, cause) {
        enum class Reason { NO_HOST, NO_ANSWER, REFUSED, SLOW, WRONG_KEY, OTHER }
    }

    /**
     * Checks the address and pass code; returns the PC's FitsMate build. Fails with [Unreachable]
     * saying which step failed: the name, the connection, the reply or the pass code.
     */
    fun hello(): Int {
        val c = open("/api/hello", timeoutMillis = HELLO_TIMEOUT)
        try {
            reach { c.connect() }
            val code = answer { c.responseCode }
            if (code != 200) answer { c.fail() }
            val build = answer { JSONObject(c.text()).optInt("build") }
            // The pass code: /api/auth answers without waiting for the PC's window; older FitsMate on the PC only has /api/status.
            for (path in listOf("/api/auth", "/api/status")) {
                val lib = open(path, timeoutMillis = HELLO_TIMEOUT)
                try {
                    when (answer { lib.responseCode }) {
                        200 -> return build
                        401 -> throw Unreachable(Unreachable.Reason.WRONG_KEY, "Wrong pass code. It is shown in FitsMate on the PC, under Star Archive server.")
                        404 -> continue
                        else -> answer { lib.fail() }
                    }
                } finally { lib.disconnect() }
            }
            return build
        } finally { c.disconnect() }
    }

    private val where get() = base.substringAfter("://")

    /** Opening the connection: the name, the route and something listening on the port. */
    private fun <T> reach(block: () -> T): T = try { block() } catch (e: Unreachable) { throw e } catch (e: java.net.UnknownHostException) {
        throw Unreachable(Unreachable.Reason.NO_HOST, "The phone can't find ${where.substringBefore(':')}. Check the address; a Tailscale name only works with Tailscale on.", e)
    } catch (e: java.net.ConnectException) {
        throw Unreachable(Unreachable.Reason.REFUSED, "The PC at $where turned the phone away: nothing is listening on port ${where.substringAfterLast(':')}. " +
            "In FitsMate on the PC, check Star Archive server is on, and that the port matches.", e)
    } catch (e: java.net.SocketTimeoutException) {
        throw Unreachable(Unreachable.Reason.NO_ANSWER, "No answer from $where in ${CONNECT_TIMEOUT / 1000} seconds. FitsMate may be closed on the PC or the PC asleep, " +
            "Windows Firewall may be blocking FitsMate, or Star Archive server may be set to listen on one network only (choose All networks in FitsMate on the PC).", e)
    } catch (e: IOException) {
        throw Unreachable(Unreachable.Reason.OTHER, "Could not connect to $where: ${e.message ?: e}", e)
    }

    /** Waiting for the reply once connected. */
    private fun <T> answer(block: () -> T): T = try { block() } catch (e: Unreachable) { throw e } catch (e: java.net.SocketTimeoutException) {
        throw Unreachable(Unreachable.Reason.SLOW, "FitsMate on the PC took the connection but didn't reply in ${HELLO_TIMEOUT / 1000} seconds. " +
            "It may be stuck or very busy: look at FitsMate on the PC, and close and reopen it if its window doesn't respond.", e)
    } catch (e: IOException) {
        if (e.cause is java.net.ConnectException || e is java.net.ConnectException) reach { throw e }
        throw Unreachable(Unreachable.Reason.OTHER, e.message ?: e.toString(), e)
    }

    fun uploadedSize(path: String): Long? {
        val c = open("/api/upload?path=" + q(path))
        try {
            return when (c.responseCode) { 200 -> JSONObject(c.text()).optLong("size"); 404 -> null; else -> c.fail() }
        } finally { c.disconnect() }
    }

    fun upload(path: String, size: Long, input: InputStream, onBytes: (Long) -> Unit): Long {
        val c = open("/api/upload?path=" + q(path), "PUT", timeoutMillis = 120_000)
        c.doOutput = true
        c.setFixedLengthStreamingMode(size)
        c.setRequestProperty("Content-Type", "application/octet-stream")
        try {
            var sent = 0L
            c.outputStream.use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n); sent += n
                    onBytes(sent)
                }
            }
            if (c.responseCode != 200) c.fail()
            return JSONObject(c.text()).optLong("size", -1)
        } finally { c.disconnect() }
    }

    fun delete(path: String) { open("/api/upload?path=" + q(path), "DELETE").apply { responseCode; disconnect() } }

    /**
     * Asks the PC to file the uploads into the archive (it runs on the PC in the background), and
     * with [stack] to stack the nights that came in; null leaves that to the PC's setting.
     */
    fun fileUploads(stack: Boolean? = null) {
        val c = open("/api/ingest" + (stack?.let { "?stack=" + (if (it) "1" else "0") } ?: ""), "POST")
        try { if (c.responseCode !in setOf(202, 409)) c.fail() } finally { c.disconnect() }
    }

    private fun q(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        const val DEFAULT_PORT = 8642
        /** Short enough that a PC that isn't there is reported quickly, long enough for Tailscale's first packet. */
        const val CONNECT_TIMEOUT = 6_000
        const val HELLO_TIMEOUT = 10_000
        /** Inbox folder for the phone's own stacks (Phone stacks/Object/file), which the PC files into each object's Stacked folder. */
        const val PHONE_STACKS = "Phone stacks"

        /** `192.168.1.20` → `http://192.168.1.20:8642`; keeps a scheme and port the user typed. */
        fun normalise(address: String): String {
            var a = address.trim().trimEnd('/')
            if (!a.startsWith("http://") && !a.startsWith("https://")) a = "http://$a"
            val hostPart = a.substringAfter("://").substringBefore('/')
            if (':' !in hostPart) a = a.substringBefore("://") + "://" + hostPart + ":" + DEFAULT_PORT + a.substringAfter("://").removePrefix(hostPart)
            return a
        }
    }
}

/** Uploads into the PC's inbox under the telescope's name; the PC files them into the archive afterwards. */
class ServerDestination(private val server: ArchiveServerClient, private val source: String) : Destination {
    override val label = "Star Archive on PC"
    private fun path(folders: List<String>, name: String) = (listOf(source) + folders + name).joinToString("/")

    override fun existingSize(folders: List<String>, name: String): Long? = server.uploadedSize(path(folders, name))

    override fun put(folders: List<String>, name: String, size: Long, input: InputStream, onBytes: (Long) -> Unit): Long =
        server.upload(path(folders, name), size, input, onBytes)

    override fun remove(folders: List<String>, name: String) = server.delete(path(folders, name))
}
