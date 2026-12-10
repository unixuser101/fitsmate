package app.fitsmate.desktop

import kotlin.math.abs
import kotlin.system.exitProcess

/** Checks [SkyNeutral.skyLevels] reads the sky from the dark part, not the nebula. Run: skyNeutralCheck. */
fun main() {
    val w = 240; val h = 240
    // Sky: R 0.0002, G 0.0005, B 0.0005; a bright red blob in the middle.
    val planes = listOf(0.0002f, 0.0005f, 0.0005f).mapIndexed { c, sky ->
        FloatArray(w * h) { i -> val x = i % w; val y = i / w
            val inBlob = (x - 120) * (x - 120) + (y - 120) * (y - 120) < 50 * 50
            sky + if (inBlob) (if (c == 0) 0.02f else 0.005f) else 0f }
    }
    val sky = SkyNeutral.skyLevels(planes, w, h)
    val ok = abs(sky[0] - 0.0002) < 1e-6 && abs(sky[1] - 0.0005) < 1e-6 && abs(sky[2] - 0.0005) < 1e-6
    println((if (ok) "ok " else "FAIL ") + sky.joinToString())
    if (!ok) exitProcess(1)
}
