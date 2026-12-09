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
            connectTimeout = 8_000
            readTimeout = timeoutMillis
            setRequestProperty("X-FitsMate-Key", key)
        }

    private fun HttpURLConnection.text(): String =
        (if (responseCode >= 400) errorStream else inputStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""

    private fun HttpURLConnection.fail(): Nothing {
        val msg = runCatching { JSONObject(text()).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
        throw IOException(msg ?: "The PC answered $responseCode")
    }

    /** Checks the address and pass code; returns the PC's FitsMate build. */
    fun hello(): Int {
        val c = open("/api/hello")
        try {
            if (c.responseCode != 200) c.fail()
            val build = JSONObject(c.text()).optInt("build")
            val lib = open("/api/status")
            try { if (lib.responseCode == 401) throw IOException("Wrong pass code. It is shown in FitsMate on the PC, under Star Archive server.") else if (lib.responseCode != 200) lib.fail() } finally { lib.disconnect() }
            return build
        } finally { c.disconnect() }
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
