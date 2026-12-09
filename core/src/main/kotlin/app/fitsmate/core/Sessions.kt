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
    "mp4", "mov", "ser", "avi" -> FileKind.VIDEO
    "json" -> FileKind.JSON
    else -> FileKind.OTHER
}

fun isThumbnail(path: String): Boolean {
    val name = path.substringAfterLast('/').substringBeforeLast('.').lowercase()
    return isThumbnailName(name) || path.lowercase().contains("/thumbnail")
}

private fun isThumbnailName(baseName: String) =
    baseName.endsWith("_thumbnail") || baseName.endsWith("_thumb") || baseName.endsWith("_thn")

/** DWARF's stacking outputs: stacked.jpg, stacked.png, stacked.fits, stacked_thumbnail.jpg, … */
fun isStackedResult(path: String): Boolean = path.substringAfterLast('/').lowercase().startsWith("stacked")

private val SUMMARY_NAME = Regex("""_\d+x\d+(\.\d+)?s(ec)?_""", RegexOption.IGNORE_CASE)
private val EDIT_STEP = Regex("""_AW\d+_""")

/** Folder names that hold finished stacks, never raw subs: `M 1/Stacked/…` is a stack of M 1 the Library can combine. */
val STACKS_FOLDER_NAMES = setOf("stacked", "stacks", "old stacks")

/** Folder names that hold finished, edited pictures of an object (AstroWizard versions, `_signed` ones). */
val FINAL_FOLDER_NAMES = setOf("final", "finals")

/** The standard folders in every object folder of the archive, beside the scope folders. */
const val STACKED_FOLDER = "Stacked"
const val FINAL_FOLDER = "Final"

private fun folderNames(path: String) = path.replace('\\', '/').split('/').dropLast(1).map { it.trim().lowercase() }

/**
 * True for a stack kept in an object's stacks folder ([STACKS_FOLDER_NAMES]), e.g. `M 1/Stacked/M1.fits`,
 * whatever its name. A sub's own name (`Light_…`, a DWARF sub) still makes it a sub, since the
 * Seestar keeps subs under its own `Stacked` folder too.
 */
fun isInStacksFolder(path: String): Boolean {
    if (folderNames(path).lastOrNull() !in STACKS_FOLDER_NAMES) return false
    val n = path.substringAfterLast('/').substringAfterLast('\\')
    return nameSaysNotRawSub(n) || (!n.startsWith("Light_", ignoreCase = true) && DwarfNames.parseFrame(n) == null)
}

/** True when a folder above the file in [path] is a Final folder ([FINAL_FOLDER_NAMES]). */
fun isInFinalFolder(path: String): Boolean = folderNames(path).any { it in FINAL_FOLDER_NAMES }

/** Inside the archive's `_trash` folder, where FitsMate puts deleted files when there is no Recycle Bin. */
fun isInTrash(path: String): Boolean = folderNames(path).any { it == "_trash" }

/** An AstroWizard edit step (`*_AW3_*`): an edit, not a stack. */
fun isEditStep(path: String): Boolean = EDIT_STEP.containsMatchIn(path.substringAfterLast('/'))

/**
 * A FITS file that is not a raw sub, though its name may look like one: a stack from any app
 * (Seestar `Stacked_*`, `DSO_Stacked_*`, DWARF `stacked-16_*`, AstroWizard `*wizardstack*`,
 * Siril-style `C_9_1350x20sec_*`, FitsMate's own), an AstroWizard edit step (`*_AW3_*`), or a
 * sub the DWARF marked as failed (`failed_*`).
 */
fun isNotRawSub(path: String): Boolean {
    if (isInStacksFolder(path) || isInFinalFolder(path) || isInTrash(path)) return true
    return nameSaysNotRawSub(path)
}

/** [isNotRawSub] from the file name alone. */
private fun nameSaysNotRawSub(path: String): Boolean {
    val n = path.substringAfterLast('/')
    val l = n.lowercase()
    return isStackedResult(path) || "stacked" in l || "wizardstack" in l || l.startsWith("failed_") ||
        n.startsWith("FitsMate_") || EDIT_STEP.containsMatchIn(n) || SUMMARY_NAME.containsMatchIn(n)
}

/** What a DWARF folder name tells us, e.g. `DWARF_RAW_TELE_M 31_EXP_30_GAIN_70_2025-10-24-22-41-19-941`. */
data class FolderInfo(
    val lens: Lens? = null,
    val target: String? = null,
    val exposureSeconds: Double? = null,
    val gain: Int? = null,
    val takenAt: LocalDateTime? = null,
)

/** What a calibration file name tells us, e.g. `dark_exp_30.000000_gain_70_bin_1_10C_stack_2.fits`. */
data class CalibrationInfo(
    val type: String,
    val exposureSeconds: Double? = null,
    val gain: Int? = null,
    val bin: Int? = null,
    val temperatureC: Int? = null,
    val stack: Int? = null,
    val filter: String? = null,
) {
    fun describe(): String = listOfNotNull(
        type,
        exposureSeconds?.let { if (it == Math.floor(it)) "${it.toInt()}s" else "${it}s" },
        gain?.let { "gain $it" },
        bin?.let { "bin $it" },
        temperatureC?.let { "$it°C" },
        stack?.let { "$it frames" },
        filter?.let { when (it) { "ir_1" -> "astro filter"; "ir_2" -> "duo-band filter"; else -> it } },
    ).joinToString(" · ")
}

/** What a raw light frame's name tells us, e.g. `M45_15s60_Astro_20261201-043710742_17C.fits`. */
data class FrameInfo(
    val target: String,
    val exposureSeconds: Double,
    val gain: Int?,
    val filter: String,
    val takenAt: LocalDateTime?,
    val temperatureC: Int?,
) {
    fun describe(): String = listOfNotNull(
        if (exposureSeconds == Math.floor(exposureSeconds)) "${exposureSeconds.toInt()}s" else "${exposureSeconds}s",
        gain?.let { "gain $it" },
        filter,
        temperatureC?.let { "$it°C" },
        takenAt?.let { "%02d:%02d:%02d".format(it.hour, it.minute, it.second) },
    ).joinToString(" · ")
}

object DwarfNames {
    private val FRAME = Regex("""^(.+?)_([0-9.]+)s(\d+)_([A-Za-z0-9-]+)_(\d{8})-(\d{6})(\d{0,3})(?:_(-?\d+)C)?$""")

    // Seestar: Light_M 45_10.0s_IRCUT_20241230-203015.fit
    private val SEESTAR_FRAME = Regex("""^Light_(.+)_([0-9.]+)s_([A-Za-z0-9]+)_(\d{8})-(\d{6})$""")

    /** Parses a raw light frame name (DWARF or Seestar); returns null for stacked results and anything else. */
    fun parseFrame(fileName: String): FrameInfo? {
        val base = fileName.substringBeforeLast('.')
        SEESTAR_FRAME.find(base)?.let { m ->
            val g = m.groupValues
            return FrameInfo(
                target = g[1], exposureSeconds = g[2].toDoubleOrNull() ?: return null, gain = null, filter = g[3],
                takenAt = runCatching { LocalDateTime.parse(g[4] + g[5], DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) }.getOrNull(),
                temperatureC = null,
            )
        }
        val m = FRAME.find(base) ?: return null
        val g = m.groupValues
        val time = runCatching {
            LocalDateTime.parse(g[5] + g[6], DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                .plusNanos((g[7].ifEmpty { "0" }.padEnd(3, '0').toLong()) * 1_000_000)
        }.getOrNull()
        return FrameInfo(
            target = g[1], exposureSeconds = g[2].toDoubleOrNull() ?: return null, gain = g[3].toInt(),
            filter = g[4], takenAt = time, temperatureC = g[8].toIntOrNull(),
        )
    }

    private val CAL = Regex("""^(dark|bias|flat)_""", RegexOption.IGNORE_CASE)

    /** Parses DWARF calibration file names; returns null for anything else. */
    fun parseCalibration(fileName: String): CalibrationInfo? {
        val base = fileName.substringBeforeLast('.')
        val type = CAL.find(base)?.groupValues?.get(1)?.lowercase() ?: return null
        fun num(key: String) = Regex("""(?:^|_)${key}_(-?[0-9.]+)""", RegexOption.IGNORE_CASE).find(base)?.groupValues?.get(1)
        return CalibrationInfo(
            type = type,
            exposureSeconds = num("exp")?.toDoubleOrNull(),
            gain = num("gain")?.toDoubleOrNull()?.toInt(),
            bin = num("bin")?.toIntOrNull(),
            temperatureC = Regex("""_(-?\d+)C(?:_|$)""").find(base)?.groupValues?.get(1)?.toIntOrNull(),
            stack = num("stack")?.toIntOrNull(),
            filter = Regex("""(?:^|_)(ir_\d)""", RegexOption.IGNORE_CASE).find(base)?.groupValues?.get(1)?.lowercase(),
        )
    }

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
    val title: String get() = info.target ?: name.ifEmpty { "This folder" }
    val totalBytes: Long get() = files.sumOf { it.size }

    /** Best small image for the grid: a `_thumbnail` JPG, else the smallest JPG. */
    val thumbnail: RemoteEntry? get() =
        files.filter { isThumbnailName(it.name.substringBeforeLast('.').lowercase()) && fileKindOf(it.name) == FileKind.JPG }.minByOrNull { it.size }
            ?: files.filter { !isThumbnail(it.path) && fileKindOf(it.name) == FileKind.JPG }.minByOrNull { it.size }
            ?: files.filter { fileKindOf(it.name) == FileKind.JPG }.minByOrNull { it.size }

    /** The stacked result to open first: stacked JPG, then PNG, then FITS; else the largest JPG. */
    val mainImage: RemoteEntry? get() = listOf(FileKind.JPG, FileKind.PNG, FileKind.FITS).firstNotNullOfOrNull { k ->
        files.filter { isStackedResult(it.path) && !isThumbnail(it.path) && fileKindOf(it.name) == k }.maxByOrNull { it.size }
    } ?: files.filter { !isThumbnail(it.path) && fileKindOf(it.name) == FileKind.JPG }.maxByOrNull { it.size }

    /** Raw light frames: FITS files that are not stacking results. */
    val lightFrames: List<RemoteEntry> get() =
        files.filter {
            fileKindOf(it.name) == FileKind.FITS && !isNotRawSub(it.path) && !isThumbnail(it.path) &&
                // Darks FitsMate copied alongside are not lights.
                !it.path.lowercase().contains("/darks/") && DwarfNames.parseCalibration(it.name) == null &&
                // Nor are flats and bias kept in their own folders.
                !FlatMatcher.isFlat(it) && !FlatMatcher.isBias(it)
        }

    fun count(kind: FileKind): Int = files.count { !isThumbnail(it.path) && fileKindOf(it.name) == kind }
}
