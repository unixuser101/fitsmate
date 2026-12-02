package app.fitsmate.core

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

enum class SessionKind { ASTRO, RESTACK, STAR_TRAILS, CALIBRATION, DARK, SOLVING_FAILED, BURST, PHOTO, VIDEO, OTHER }
enum class Lens { TELE, WIDE }
enum class FileKind { FITS, JPG, PNG, TIFF, VIDEO, JSON, OTHER }

fun fileKindOf(name: String): FileKind = when (name.substringAfterLast('.', "").lowercase()) {
    "fits", "fit", "fts" -> FileKind.FITS
    "jpg", "jpeg" -> FileKind.JPG
    "png" -> FileKind.PNG
    "tif", "tiff" -> FileKind.TIFF
    "mp4", "mov" -> FileKind.VIDEO
    "json" -> FileKind.JSON
    else -> FileKind.OTHER
}

fun isThumbnail(path: String): Boolean {
    val name = path.substringAfterLast('/').substringBeforeLast('.').lowercase()
    return name.endsWith("_thumbnail") || path.lowercase().contains("/thumbnail")
}

/** What a DWARF folder name tells us, e.g. `DWARF_RAW_TELE_M 31_EXP_30_GAIN_70_2025-10-24-22-41-19-941`. */
data class FolderInfo(
    val lens: Lens? = null,
    val target: String? = null,
    val exposureSeconds: Double? = null,
    val gain: Int? = null,
    val takenAt: LocalDateTime? = null,
)

object DwarfNames {
    private val TIME = Regex("""(\d{4}-\d{2}-\d{2}-\d{2}-\d{2}-\d{2})(?:-(\d{1,3}))?$""")
    private val RAW = Regex("""^DWARF_RAW_(TELE|WIDE)_(.+?)_EXP_([0-9.]+)_GAIN_(\d+)_""")
    private val LENS = Regex("""^DWARF_(TELE|WIDE)_""")
    private val TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss")

    fun parse(folderName: String): FolderInfo {
        val time = TIME.find(folderName)?.let { m ->
            runCatching {
                val base = LocalDateTime.parse(m.groupValues[1], TIME_FORMAT)
                val ms = m.groupValues[2].takeIf { it.isNotEmpty() }?.padEnd(3, '0')?.toLong() ?: 0
                base.plusNanos(ms * 1_000_000)
            }.getOrNull()
        }
        RAW.find(folderName)?.let { m ->
            return FolderInfo(
                lens = Lens.valueOf(m.groupValues[1]),
                target = m.groupValues[2].trim(),
                exposureSeconds = m.groupValues[3].toDoubleOrNull(),
                gain = m.groupValues[4].toIntOrNull(),
                takenAt = time,
            )
        }
        val lens = LENS.find(folderName)?.let { Lens.valueOf(it.groupValues[1]) }
        return FolderInfo(lens = lens, takenAt = time)
    }
}

/** A folder on the scope that holds one capture's files. */
data class Session(
    val path: String,
    val kind: SessionKind,
    val info: FolderInfo,
    val files: List<RemoteEntry>,
) {
    val name: String get() = path.substringAfterLast('/')
    val title: String get() = info.target ?: name
    val totalBytes: Long get() = files.sumOf { it.size }

    /** Best small image for the grid: a `_thumbnail` JPG, else the smallest JPG. */
    val thumbnail: RemoteEntry? get() =
        files.filter { it.name.substringBeforeLast('.').endsWith("_thumbnail", true) && fileKindOf(it.name) == FileKind.JPG }.minByOrNull { it.size }
            ?: files.filter { isThumbnail(it.path) && fileKindOf(it.name) == FileKind.JPG }.minByOrNull { it.size }
            ?: files.filter { fileKindOf(it.name) == FileKind.JPG }.minByOrNull { it.size }

    /** The stacked result to open first: a non-thumbnail JPG, then PNG, then FITS. */
    val mainImage: RemoteEntry? get() = listOf(FileKind.JPG, FileKind.PNG, FileKind.FITS).firstNotNullOfOrNull { k ->
        files.filter { !isThumbnail(it.path) && fileKindOf(it.name) == k }.maxByOrNull { it.size }
    }

    fun count(kind: FileKind): Int = files.count { !isThumbnail(it.path) && fileKindOf(it.name) == kind }
}
