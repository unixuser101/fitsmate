package app.fitsmate.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.IOException
import java.io.InputStream

/** Where copied files go: a folder on the phone or a USB drive, or Google Drive. */
interface Destination {
    val label: String

    /** Size of a file already there, or null if it isn't. */
    fun existingSize(folders: List<String>, name: String): Long?

    /** Writes [size] bytes from [input]; returns bytes written. Replaces any file of that name. */
    fun put(folders: List<String>, name: String, size: Long, input: InputStream, onBytes: (Long) -> Unit): Long

    fun remove(folders: List<String>, name: String)
}

/** A folder picked with Android's folder picker: phone storage, SD card or USB/NVMe drive. */
class FolderDestination(private val context: Context, tree: Uri, override val label: String) : Destination {
    private val resolver = context.contentResolver
    private val root = DocumentFile.fromTreeUri(context, tree) ?: throw IOException("Can't open the chosen folder")
    /** Children of each folder, listed once: DocumentFile.findFile is slow. */
    private val listings = HashMap<Uri, MutableMap<String, DocumentFile>>()

    init {
        if (!root.canWrite()) throw IOException("FitsMate can't write to the chosen folder. Pick it again.")
    }

    override fun existingSize(folders: List<String>, name: String): Long? =
        children(dir(folders))[name]?.takeIf { it.isFile }?.length()

    override fun put(folders: List<String>, name: String, size: Long, input: InputStream, onBytes: (Long) -> Unit): Long {
        val d = dir(folders)
        children(d)[name]?.delete()
        val target = d.createFile("application/octet-stream", name) ?: throw IOException("Could not create $name")
        // Some providers append an extension to the name; put the real name back.
        if (target.name != name) target.renameTo(name)
        children(d)[name] = target
        var written = 0L
        (resolver.openOutputStream(target.uri, "w") ?: throw IOException("Could not write $name")).use { out ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                written += n
                onBytes(written)
            }
        }
        return written
    }

    override fun remove(folders: List<String>, name: String) {
        val d = dir(folders)
        children(d).remove(name)?.delete()
    }

    private fun dir(folders: List<String>): DocumentFile = folders.fold(root) { parent, name ->
        val kids = children(parent)
        kids[name]?.takeIf { it.isDirectory } ?: (parent.createDirectory(name) ?: throw IOException("Could not create folder $name"))
            .also { kids[name] = it }
    }

    private fun children(dir: DocumentFile): MutableMap<String, DocumentFile> =
        listings.getOrPut(dir.uri) { dir.listFiles().filter { it.name != null }.associateBy { it.name!! }.toMutableMap() }
}

/** "My Drive/FitsMate/…" in Google Drive, mirroring the scope's folders. */
class DriveDestination(token: String, network: android.net.Network?) : Destination {
    override val label = "Google Drive"
    private val drive = DriveClient(token, network)
    private val listings = HashMap<String, MutableMap<String, DriveClient.Item>>()
    private val rootId: String by lazy { folderIn("root", ROOT_NAME) }
    private val dirs = HashMap<List<String>, String>()

    override fun existingSize(folders: List<String>, name: String): Long? =
        children(dirId(folders))[name]?.takeIf { !it.isFolder }?.size

    override fun put(folders: List<String>, name: String, size: Long, input: InputStream, onBytes: (Long) -> Unit): Long {
        val parent = dirId(folders)
        // Drive allows duplicate names: drop an older partial upload first.
        children(parent)[name]?.takeIf { !it.isFolder }?.let { drive.delete(it.id) }
        var sent = 0L
        val id = drive.upload(name, parent, size, input) { sent = it; onBytes(it) }
        children(parent)[name] = DriveClient.Item(id, name, size, false)
        return sent
    }

    override fun remove(folders: List<String>, name: String) {
        val parent = dirId(folders)
        children(parent).remove(name)?.let { drive.delete(it.id) }
    }

    private fun dirId(folders: List<String>): String = dirs.getOrPut(folders) {
        folders.fold(rootId) { parent, name -> folderIn(parent, name) }
    }

    private fun folderIn(parentId: String, name: String): String {
        val kids = children(parentId)
        kids[name]?.takeIf { it.isFolder }?.let { return it.id }
        return drive.createFolder(name, parentId).also { kids[name] = it }.id
    }

    private fun children(parentId: String) = listings.getOrPut(parentId) { drive.children(parentId).toMutableMap() }

    companion object {
        const val ROOT_NAME = "FitsMate"
    }
}
