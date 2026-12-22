package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Muzo CDN host comes from the API response that already received the account's key, so the
 * allowlist is the last thing standing between a bad response and a request carrying that key to a
 * loopback, metadata or carrier-grade-NAT address.
 */
class MuzoHostPolicyTest {
    @After fun clearAuth() = MuzoStreamAuth.clear()

    @Test fun rejectsEveryNonPublicIpv4Range() {
        val rejected = listOf(
            "0.0.0.0", "0.1.2.3",              // this network
            "127.0.0.1", "127.255.255.254",    // loopback
            "10.0.0.1", "10.255.255.255",      // RFC1918
            "172.16.0.1", "172.31.255.255",    // RFC1918
            "192.168.0.1", "192.168.255.255",  // RFC1918
            "169.254.0.1", "169.254.169.254",  // link-local and the cloud metadata endpoint
            "100.64.0.1", "100.127.255.254",   // CGNAT
            "192.0.0.1",                       // IETF protocol assignments
            "198.18.0.1", "198.19.255.255",    // benchmarking
            "198.51.100.7", "203.0.113.7",     // documentation
            "224.0.0.1", "239.255.255.250",    // multicast
            "240.0.0.1", "255.255.255.255"     // reserved and broadcast
        )
        rejected.forEach { host ->
            assertFalse("$host must not receive the API key", MuzoHostPolicy.isPublicHost(host))
        }
    }

    @Test fun rejectsEveryNonPublicIpv6Range() {
        val rejected = listOf(
            "::", "::1",                        // unspecified and loopback
            "fc00::1", "fd12:3456:789a::1",     // unique local fc00::/7
            "fe80::1", "febf::1",               // link-local fe80::/10
            "fec0::1",                          // deprecated site-local
            "ff02::1",                          // multicast
            "::ffff:127.0.0.1",                 // IPv4-mapped loopback
            "::ffff:169.254.169.254",           // IPv4-mapped metadata
            "::ffff:10.0.0.1",                  // IPv4-mapped RFC1918
            "::127.0.0.1",                      // IPv4-compatible loopback
            "[::1]"                             // bracketed form as a Uri may hand it over
        )
        rejected.forEach { host ->
            assertFalse("$host must not receive the API key", MuzoHostPolicy.isPublicHost(host))
        }
    }

    @Test fun rejectsLocalNamesAndSingleLabelHosts() {
        listOf("localhost", "cdn.localhost", "printer.local", "muzo.internal", "nas.lan", "cdn", "", "  ")
            .forEach { host ->
                assertFalse("$host must not receive the API key", MuzoHostPolicy.isPublicHost(host))
            }
    }

    @Test fun acceptsPublicAddressesAndRealCdnNames() {
        listOf(
            "93.184.216.34",
            "100.63.255.255",                  // just below CGNAT
            "100.128.0.1",                     // just above CGNAT
            "172.15.0.1", "172.32.0.1",        // just outside RFC1918
            "169.253.0.1",                     // just outside link-local
            "192.0.1.1",                       // outside the protocol-assignment block
            "2606:4700:4700::1111",
            "::ffff:93.184.216.34",            // IPv4-mapped public address
            "cdn-a.example.test",
            "data.kouzu.in",
            "CDN-A.Example.Test"
        ).forEach { host ->
            assertTrue("$host is a legitimate public host", MuzoHostPolicy.isPublicHost(host))
        }
    }

    @Test fun theAllowlistStopsGrowingAndEvictsTheOldestHost() {
        repeat(40) { index -> MuzoStreamAuth.rememberHosts(setOf("cdn-$index.example.test")) }
        assertFalse(
            "the oldest host should have been evicted rather than kept for the process lifetime",
            MuzoStreamAuth.isAllowedHost("cdn-0.example.test", "https")
        )
        assertTrue(MuzoStreamAuth.isAllowedHost("cdn-39.example.test", "https"))
        assertTrue(MuzoStreamAuth.isAllowedHost("cdn-8.example.test", "https"))
    }

    @Test fun onlyHttpsHostsThatWereRememberedAreAllowed() {
        MuzoStreamAuth.rememberHosts(setOf("cdn-a.example.test", "169.254.169.254", "localhost"))
        assertTrue(MuzoStreamAuth.isAllowedHost("cdn-a.example.test", "https"))
        assertFalse(MuzoStreamAuth.isAllowedHost("cdn-a.example.test", "http"))
        assertFalse(MuzoStreamAuth.isAllowedHost("169.254.169.254", "https"))
        assertFalse(MuzoStreamAuth.isAllowedHost("localhost", "https"))
        assertFalse(MuzoStreamAuth.isAllowedHost("cdn-unknown.example.test", "https"))
        assertFalse(MuzoStreamAuth.isAllowedHost(null, "https"))
    }

    private class NullTransport : MuzoTransport {
        override suspend fun get(url: String, headers: Map<String, String>): MuzoHttpResponse =
            MuzoHttpResponse(0, "", error = java.io.IOException("no network in this test"))
    }

    private class MemoryStore(var value: String?) : MuzoCredentialStore {
        override suspend fun read(): String? = value
        override suspend fun readCreditConsent(key: String): Boolean = value == key
        override suspend fun write(
            key: String,
            creditConsent: Boolean,
            losslessPromotionConsent: Boolean
        ): Boolean {
            value = key; return true
        }
        override suspend fun clear() { value = null }
    }

    @Test fun theManagerNeverHandsOutTheRawKeyAsItsDisplayValue() = runBlocking {
        val store = MemoryStore("test-api-key-123456")
        val manager = MuzoDataManager(store, MuzoClient(transport = NullTransport()))
        manager.initialize()

        val display = manager.currentKeyForDisplay()
        assertEquals("tes…3456", display)
        assertNotEquals(store.value, display)
        assertFalse("the display form must not contain the middle of the key", "api-key-123" in display!!)
        // The reveal path still works for the settings toggle.
        assertEquals("test-api-key-123456", manager.currentKeyForReveal())
    }

    @Test fun anUnconfiguredManagerHasNothingToDisplay() = runBlocking {
        val manager = MuzoDataManager(MemoryStore(null), MuzoClient(transport = NullTransport()))
        manager.initialize()
        assertNull(manager.currentKeyForDisplay())
        assertNull(manager.currentKeyForReveal())
    }

    @Test fun shortValuesAreMaskedEntirely() {
        assertEquals("•".repeat(8), maskKey("short"))
        assertEquals("•".repeat(8), maskKey("exactly12chr"))
        assertEquals("abc…jklm", maskKey("abcdefghijklm"))
        assertNotEquals("abcdefghijklm", maskKey("abcdefghijklm"))
    }
}
