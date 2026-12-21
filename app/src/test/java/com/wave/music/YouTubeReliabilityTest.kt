package com.wave.music

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeReliabilityTest {
    private fun ip(s: String) = InetAddress.getByName(s)

    @Test fun playerClientDressesKnownClientsAndWebOrigins() {
        val ios = YouTubePlayerClient.forStreamUrl("https://rr1.googlevideo.com/v?c=IOS&cver=20.10.4")
        assertEquals("IOS", ios.clientName)
        assertEquals(YtClientIdentity.IOS_UA, ios.mediaHeaders()["User-Agent"])
        assertFalse(ios.mediaHeaders().containsKey("Origin"))

        val vr = YouTubePlayerClient.forStreamUrl("https://rr1.googlevideo.com/v?c=ANDROID_VR&cver=1.65.10")
        assertEquals("ANDROID_VR", vr.clientName)
        assertEquals(YtClientIdentity.VR_UA, vr.mediaHeaders()["User-Agent"])

        val web = YouTubePlayerClient.forStreamUrl("https://rr1.googlevideo.com/v?c=WEB_REMIX&cver=1.20260707.12.00")
        assertEquals("WEB_REMIX", web.clientName)
        assertEquals("https://music.youtube.com", web.mediaHeaders()["Origin"])
        assertEquals("https://music.youtube.com/", web.mediaHeaders()["Referer"])
    }

    @Test fun rangeChunkMatchesClientBoundary() {
        assertEquals(512L * 1024, YouTubePlayerClient.rangeBytesFor("https://rr1.googlevideo.com/v?c=ANDROID_VR"))
        assertEquals(512L * 1024, YouTubePlayerClient.rangeBytesFor("https://rr1.googlevideo.com/v?c=TVHTML5_SIMPLY_EMBEDDED_PLAYER"))
        assertEquals(1024L * 1024, YouTubePlayerClient.rangeBytesFor("https://rr1.googlevideo.com/v?c=VISIONOS"))
        assertEquals(1024L * 1024, YouTubePlayerClient.rangeBytesFor("https://rr1.googlevideo.com/v?c=IOS"))
        assertEquals(Long.MAX_VALUE, YouTubePlayerClient.rangeBytesFor("https://np.example/audio"))
    }

    @Test fun newPipeBitrateUnitsAreNormalizedToKbps() {
        assertEquals(128, normalizeAudioBitrateKbps(128))
        assertEquals(256, normalizeAudioBitrateKbps(256))
        assertEquals(128, normalizeAudioBitrateKbps(128_000))
        assertEquals(0, normalizeAudioBitrateKbps(0))
        assertEquals(0, normalizeAudioBitrateKbps(-5))
    }

    @Test fun addressFamilyPinsOnlyYouTubeHostsWhenIpv4TrialIsActive() {
        YouTubeAddressFamily.reset()
        val both = listOf(ip("2001:db8::1"), ip("192.0.2.1"))
        assertTrue(YouTubeAddressFamily.addressesFor("rr1.googlevideo.com", both).size == 2)
        val key = YouTubeAddressFamily.beginTrial()
        assertEquals(YouTubeAddressFamily.UNKNOWN_NETWORK, key)
        assertEquals(listOf("192.0.2.1"), YouTubeAddressFamily.addressesFor("rr1.googlevideo.com", both).map { it.hostAddress })
        assertTrue(YouTubeAddressFamily.addressesFor("example.com", both).size == 2)
        // No IPv4 answer keeps the original family rather than failing DNS outright.
        val v6Only = listOf(ip("2001:db8::1"), ip("2001:db8::2"))
        assertEquals(v6Only, YouTubeAddressFamily.addressesFor("rr1.googlevideo.com", v6Only))
        YouTubeAddressFamily.endTrial(key!!, played = true)
        assertTrue(YouTubeAddressFamily.ipv4Only())
        YouTubeAddressFamily.reset()
    }

    @Test fun refusedTrialIsRolledBack() {
        YouTubeAddressFamily.reset()
        val key = YouTubeAddressFamily.beginTrial()!!
        YouTubeAddressFamily.endTrial(key, played = false)
        assertFalse(YouTubeAddressFamily.ipv4Only())
        assertEquals(null, YouTubeAddressFamily.beginTrial())
        YouTubeAddressFamily.reset()
    }
}
