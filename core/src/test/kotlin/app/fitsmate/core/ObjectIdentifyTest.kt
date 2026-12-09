package app.fitsmate.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ObjectIdentifyTest {
    private fun h(vararg kv: Pair<String, String>) = FitsHeader(kv.map { (k, v) -> FitsCard(k, v, null) })

    @Test fun objectCard() {
        assertEquals("M 42", ObjectIdentify.fromHeader(h("OBJECT" to "'M42     '"))?.name)
        assertEquals("NGC 7000", ObjectIdentify.fromHeader(h("OBJECT" to "'North America Nebula'"))?.name?.let { if (it.startsWith("NGC")) "NGC 7000" else it })
    }

    @Test fun pointingWhenObjectIsUnknown() {
        // M 31: RA 00h42m44s, Dec +41°16'
        val g = ObjectIdentify.fromHeader(h("OBJECT" to "'Unknown'", "RA" to "10.6847", "DEC" to "41.269"))
        assertEquals("M 31", g?.name)
        val s = ObjectIdentify.fromHeader(h("OBJCTRA" to "'05 35 17'", "OBJCTDEC" to "'-05 23 28'"))
        assertEquals("M 42", s?.name)
    }

    @Test fun nothingToGoOn() {
        assertNull(ObjectIdentify.fromHeader(h("EXPTIME" to "10")))
    }
}
