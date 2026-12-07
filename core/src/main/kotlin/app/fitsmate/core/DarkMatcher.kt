package app.fitsmate.core

import kotlin.math.abs

/**
 * Finds the master dark in DWARF_DARK that fits a light session: same exposure, gain and binning,
 * the same camera (cam_0 telephoto, cam_1 wide) when the library is split by camera, and the
 * closest sensor temperature.
 */
object DarkMatcher {
    data class Target(val exposureSeconds: Double, val gain: Int, val bin: Int?, val temperatureC: Double?, val lens: Lens?)

    data class Match(val dark: RemoteEntry, val info: CalibrationInfo, val temperatureDelta: Double?)

    fun target(session: Session, shots: ShotsInfo?): Target? {
        val frames = session.lightFrames.mapNotNull { DwarfNames.parseFrame(it.name) }
        val exp = session.info.exposureSeconds ?: frames.firstOrNull()?.exposureSeconds ?: shots?.exposure?.toDoubleOrNull() ?: return null
        val gain = session.info.gain ?: frames.firstNotNullOfOrNull { it.gain } ?: shots?.gain?.toDoubleOrNull()?.toInt() ?: return null
        val temps = frames.mapNotNull { it.temperatureC }.sorted()
        val temp = if (temps.isNotEmpty()) temps[temps.size / 2].toDouble() else shots?.temperature?.toDoubleOrNull()
        return Target(exp, gain, shots?.binning, temp, session.info.lens)
    }

    /**
     * Every master dark in [sessions]: the DWARF_DARK library, and `dark_*` files kept beside the
     * lights (a `Darks` folder next to them, or inside a copied capture folder).
     */
    fun darkFiles(sessions: List<Session>): List<Pair<RemoteEntry, CalibrationInfo>> =
        sessions.flatMap { it.files }
            .filter { fileKindOf(it.name) == FileKind.FITS }
            .mapNotNull { e -> DwarfNames.parseCalibration(e.name)?.takeIf { it.type == "dark" }?.let { e to it } }
            .distinctBy { it.first.path }

    fun match(target: Target, darks: List<Pair<RemoteEntry, CalibrationInfo>>): Match? {
        var candidates = darks.filter { (_, d) ->
            d.exposureSeconds != null && abs(d.exposureSeconds - target.exposureSeconds) < 0.01 &&
                d.gain == target.gain && (target.bin == null || d.bin == null || d.bin == target.bin)
        }
        val cam = when (target.lens) { Lens.TELE -> "/cam_0"; Lens.WIDE -> "/cam_1"; null -> null }
        if (cam != null && candidates.any { it.first.path.contains(cam) }) {
            candidates = candidates.filter { it.first.path.contains(cam) }
        } else if (cam != null && candidates.any { it.first.path.contains("/cam_") }) {
            candidates = candidates.filter { !it.first.path.contains("/cam_") }
        }
        // Prefer an unbinned master unless the lights say otherwise.
        if (target.bin == null && candidates.any { it.second.bin == 1 }) candidates = candidates.filter { it.second.bin == 1 }
        val best = candidates.minWithOrNull(
            compareBy<Pair<RemoteEntry, CalibrationInfo>> { (_, d) ->
                if (target.temperatureC == null || d.temperatureC == null) Double.MAX_VALUE else abs(d.temperatureC - target.temperatureC)
            }.thenByDescending { it.second.stack ?: 0 },
        ) ?: return null
        val delta = if (target.temperatureC != null && best.second.temperatureC != null) best.second.temperatureC!! - target.temperatureC else null
        return Match(best.first, best.second, delta)
    }
}
