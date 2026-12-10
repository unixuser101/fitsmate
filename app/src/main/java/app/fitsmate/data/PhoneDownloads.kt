package app.fitsmate.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Saves files into the phone's public Downloads folder (Downloads/FitsMate/...), where any other
 * app (a file manager, a FITS viewer or processing app) can find and open them.
 */
object PhoneDownloads {
    /** Android 9 and older need the storage permission to write to Downloads; 10 and newer do not. */
    val needsPermission: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    /** A folder name that is safe on every file system. */
    fun safeName(s: String): String = s.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifBlank { "FitsMate" }

    /**
     * Writes one file to Downloads/[folder]/[name], replacing a copy FitsMate saved there before.
     * FITS files go in as application/octet-stream so Android keeps the .fits name as it is.
     */
    fun write(ctx: Context, folder: String, name: String, mime: String, body: (OutputStream) -> Unit): Uri {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) writeMediaStore(ctx, folder, name, mime, body)
        else writeLegacy(ctx, folder, name, mime, body)
    }

    private fun writeMediaStore(ctx: Context, folder: String, name: String, mime: String, body: (OutputStream) -> Unit): Uri {
        val resolver = ctx.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val relative = Environment.DIRECTORY_DOWNLOADS + "/" + folder.trim('/') + "/"
        // Only FitsMate's own earlier copies are visible here, so only those are replaced.
        runCatching {
            resolver.query(
                collection, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(name, relative), null,
            )?.use { c -> while (c.moveToNext()) resolver.delete(ContentUris.withAppendedId(collection, c.getLong(0)), null, null) }
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Can't create $name in Downloads")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("Can't write $name")).buffered(1 shl 18).use(body)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return uri
    }

    @Suppress("DEPRECATION")
    private fun writeLegacy(ctx: Context, folder: String, name: String, mime: String, body: (OutputStream) -> Unit): Uri {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), folder)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Can't make Downloads/$folder. Allow FitsMate to use storage, or use Save to folder.")
        val out = File(dir, name)
        out.outputStream().buffered(1 shl 18).use(body)
        MediaScannerConnection.scanFile(ctx, arrayOf(out.path), arrayOf(mime), null)
        return Uri.fromFile(out)
    }

    /**
     * "Open with" for a FITS file: Android has no fixed FITS type, so the file goes out as any type
     * and every app that opens files is offered. FitsMate itself is left off the list.
     */
    fun openWith(ctx: Context, file: File, title: String = "Open ${file.name} with") {
        val uri = FileProvider.getUriForFile(ctx, "app.fitsmate.files", file)
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(view, title).apply {
            putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(android.content.ComponentName(ctx, "app.fitsmate.MainActivity")))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(chooser)
    }

    /** The MIME type to hand other apps for a file name, with FITS as any type (see [openWith]). */
    fun shareType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "tif", "tiff" -> "image/tiff"
        else -> "*/*"
    }
}
