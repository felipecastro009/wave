package com.wave.music

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkDnsTest {
    private fun ip(s: String) = InetAddress.getByName(s)

    @Test fun ipv4ComesFirstAndKeepsResolverOrder() {
        val out = Ipv4FirstDns.order(listOf(ip("2001:db8::1"), ip("192.0.2.1"), ip("2001:db8::2"), ip("192.0.2.2")))
        assertEquals(listOf("192.0.2.1", "192.0.2.2", "2001:db8:0:0:0:0:0:1", "2001:db8:0:0:0:0:0:2"), out.map { it.hostAddress })
    }

    @Test fun ipv6IsKeptWhenNoIpv4Exists() {
        val out = Ipv4FirstDns.order(listOf(ip("2001:db8::1"), ip("2001:db8::2")))
        assertEquals(listOf(ip("2001:db8::1"), ip("2001:db8::2")), out)
    }

    @Test fun emptyListStaysEmpty() {
        assertTrue(Ipv4FirstDns.order(emptyList()).isEmpty())
    }

    @Test fun textualIpFamily() {
        assertEquals("v4", ipFamily("203.0.113.7"))
        assertEquals("v6", ipFamily("2001:db8::7"))
        assertEquals("none", ipFamily(""))
        assertEquals("none", ipFamily(null))
        assertEquals("none", ipFamily("not-an-ip"))
    }

    @Test fun streamUrlFamilyReadsIpParameter() {
        assertEquals("v6", streamUrlIpFamily("https://rr1.googlevideo.com/videoplayback?ip=2001%3Adb8%3A%3A7&c=ANDROID_VR"))
        assertEquals("v4", streamUrlIpFamily("https://rr1.googlevideo.com/videoplayback?ip=203.0.113.7"))
        assertEquals("none", streamUrlIpFamily("https://rr1.googlevideo.com/videoplayback?c=IOS"))
    }
}
