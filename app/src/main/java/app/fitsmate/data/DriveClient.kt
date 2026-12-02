package app.fitsmate.data

import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class DriveAuthException(message: String) : IOException(message)

/** The few Drive v3 REST calls FitsMate needs, over plain HttpURLConnection. */
class DriveClient(private val token: String, private val network: android.net.Network? = null) {
    private fun connect(url: String) =
        (network?.openConnection(URL(url)) ?: URL(url).openConnection()) as HttpURLConnection

    data class Item(val id: String, val name: String, val size: Long?, val isFolder: Boolean)

    fun children(parentId: String): Map<String, Item> {
        val out = HashMap<String, Item>()
        var pageToken: String? = null
        do {
            val q = "'$parentId' in parents and trashed = false"
            val url = "$API/files?q=${enc(q)}&fields=${enc("nextPageToken,files(id,name,size,mimeType)")}&pageSize=1000" +
                (pageToken?.let { "&pageToken=${enc(it)}" } ?: "")
            val json = JSONObject(request("GET", url))
            val files = json.optJSONArray("files")
            if (files != null) for (i in 0 until files.length()) {
                val f = files.getJSONObject(i)
                val item = Item(f.getString("id"), f.getString("name"), f.optString("size").toLongOrNull(), f.optString("mimeType") == FOLDER)
                out[item.name] = item
            }
            pageToken = json.optString("nextPageToken").ifEmpty { null }
        } while (pageToken != null)
        return out
    }

    fun createFolder(name: String, parentId: String): Item {
        val body = JSONObject().put("name", name).put("mimeType", FOLDER).put("parents", org.json.JSONArray().put(parentId))
        val json = JSONObject(request("POST", "$API/files?fields=id,name", body.toString()))
        return Item(json.getString("id"), name, null, true)
    }

    /** Resumable upload in one PUT; large FITS files stream straight from disk. */
    fun delete(id: String) {
        val c = open("DELETE", "$API/files/$id")
        check(c)
        c.disconnect()
    }

    /** Returns the new file's id. */
    fun upload(name: String, parentId: String, size: Long, input: InputStream, onBytes: (Long) -> Unit): String {
        val meta = JSONObject().put("name", name).put("parents", org.json.JSONArray().put(parentId))
        val start = open("POST", "$UPLOAD/files?uploadType=resumable&fields=id")
        start.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        start.setRequestProperty("X-Upload-Content-Length", size.toString())
        start.doOutput = true
        start.outputStream.use { it.write(meta.toString().toByteArray()) }
        check(start)
        val session = start.getHeaderField("Location") ?: throw IOException("Drive gave no upload address")
        start.disconnect()

        val put = connect(session).apply {
            requestMethod = "PUT"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 120_000
            setFixedLengthStreamingMode(size)
            setRequestProperty("Content-Type", "application/octet-stream")
        }
        try {
            put.outputStream.use { out ->
                val buf = ByteArray(256 * 1024)
                var sent = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    sent += n
                    onBytes(sent)
                }
            }
        } catch (e: IOException) {
            // If Google rejected the upload part-way, the socket write fails ("Broken pipe");
            // its HTTP answer says why, so report that instead.
            val code = runCatching { put.responseCode }.getOrNull()
            if (code != null && code !in 200..299) check(put)
            throw IOException("Upload to Google Drive was cut off: ${e.message}", e)
        }
        check(put)
        val id = JSONObject(put.inputStream.bufferedReader().use { it.readText() }).getString("id")
        put.disconnect()
        return id
    }

    private fun request(method: String, url: String, body: String? = null): String {
        val c = open(method, url)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        check(c)
        return c.inputStream.bufferedReader().use { it.readText() }.also { c.disconnect() }
    }

    private fun open(method: String, url: String) = connect(url).apply {
        requestMethod = method
        connectTimeout = 30_000
        readTimeout = 60_000
        setRequestProperty("Authorization", "Bearer $token")
    }

    private fun check(c: HttpURLConnection) {
        val code = c.responseCode
        if (code in 200..299) return
        val err = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull()?.take(300) ?: ""
        if (code == 401 || code == 403 && "insufficient" in err.lowercase()) throw DriveAuthException("Google Drive access expired ($code)")
        throw IOException("Google Drive error $code: $err")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
    }
}
