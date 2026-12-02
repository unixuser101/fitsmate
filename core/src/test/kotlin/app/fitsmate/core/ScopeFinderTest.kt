package app.fitsmate.core

import java.net.InetAddress
import java.net.Inet4Address
import kotlin.test.Test
import kotlin.test.assertEquals

class ScopeFinderTest {
    @Test
    fun candidatesCoverTheSubnetExceptMe() {
        val c = ScopeFinder.candidates(InetAddress.getByName("192.168.1.37") as Inet4Address, 24)
        assertEquals(253, c.size)
        assertEquals("192.168.1.1", c.first()); assertEquals("192.168.1.254", c.last())
        assert("192.168.1.37" !in c)
    }

    @Test
    fun bigNetworksAreNarrowedToSlash24() {
        val c = ScopeFinder.candidates(InetAddress.getByName("10.20.30.40") as Inet4Address, 16)
        assertEquals("10.20.30.1", c.first()); assertEquals(253, c.size)
    }
}
