package app.fitsmate.core

import java.io.ByteArrayOutputStream

/** Builds a minimal FITS file in memory for tests. */
fun fitsBytes(width: Int, height: Int, planes: Int = 1, extraCards: List<String> = emptyList(), pixel: (p: Int, x: Int, y: Int) -> Int): ByteArray {
    val cards = mutableListOf(
        "SIMPLE  =                    T",
        "BITPIX  =                   16",
        "NAXIS   =                    ${if (planes > 1) 3 else 2}",
        "NAXIS1  = ${width.toString().padStart(20)}",
        "NAXIS2  = ${height.toString().padStart(20)}",
    )
    if (planes > 1) cards += "NAXIS3  = ${planes.toString().padStart(20)}"
    cards += "BZERO   =                32768"
    cards += "BSCALE  =                    1"
    cards += extraCards
    cards += "END"
    val out = ByteArrayOutputStream()
    val header = StringBuilder()
    cards.forEach { header.append(it.padEnd(80)) }
    while (header.length % 2880 != 0) header.append(' ')
    out.write(header.toString().toByteArray(Charsets.US_ASCII))
    for (p in 0 until planes) for (y in 0 until height) for (x in 0 until width) {
        val stored = pixel(p, x, y) - 32768
        out.write((stored shr 8) and 0xFF)
        out.write(stored and 0xFF)
    }
    while (out.size() % 2880 != 0) out.write(0)
    return out.toByteArray()
}
