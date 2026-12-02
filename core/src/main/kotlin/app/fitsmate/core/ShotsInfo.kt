package app.fitsmate.core

import org.json.JSONObject

/**
 * The useful bits of a session's `shotsInfo.json`. DWARF does not publish its schema, so keys are
 * matched loosely (case-insensitive, several spellings) and anything missing stays null.
 */
data class ShotsInfo(
    val target: String?,
    val ra: String?,
    val dec: String?,
    val exposure: String?,
    val gain: String?,
    val framesStacked: Int?,
    val framesTotal: Int?,
    val temperature: String?,
    val binning: Int?,
    val raw: Map<String, String>,
) {
    companion object {
        fun parse(json: String): ShotsInfo {
            val flat = LinkedHashMap<String, String>()
            flatten("", JSONObject(json), flat)
            fun find(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
                flat.entries.firstOrNull { it.key.substringAfterLast('.').equals(k, ignoreCase = true) }?.value
            }
            return ShotsInfo(
                target = find("target", "targetName", "object", "objectName"),
                ra = find("ra", "RA", "raStr"),
                dec = find("dec", "DEC", "decStr"),
                exposure = find("exp", "exposure", "expTime"),
                gain = find("gain"),
                framesStacked = find("stackedShotsCount", "stackCount", "stacked", "shotsStacked")?.toDoubleOrNull()?.toInt(),
                framesTotal = find("shotsTaken", "shotsToTake", "totalShots", "shotsCount")?.toDoubleOrNull()?.toInt(),
                temperature = find("temp", "temperature", "sensorTemp"),
                binning = find("binning", "bin", "binMode")?.filter { it.isDigit() }?.take(1)?.toIntOrNull(),
                raw = flat,
            )
        }

        private fun flatten(prefix: String, obj: JSONObject, out: MutableMap<String, String>) {
            for (key in obj.keys()) {
                val path = if (prefix.isEmpty()) key else "$prefix.$key"
                when (val v = obj.get(key)) {
                    is JSONObject -> flatten(path, v, out)
                    JSONObject.NULL -> {}
                    else -> out[path] = v.toString()
                }
            }
        }
    }
}
