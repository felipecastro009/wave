package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The redaction contract, where it can run on every commit.
 *
 * A shared diagnostic file is the only artifact of this app that leaves the phone carrying what it
 * saw, so the contract has two halves and both are tested here: nothing the contract names gets out
 * — URL, address, cookie, token, raw media id — and nothing else is destroyed on the way, because a
 * trail that cannot name the failure explains nothing.
 */
class WaveDiagnosticsRedactTest {
    @Test
    fun aUrlIsReplaced() {
        assertEquals(
            "response <url>",
            WaveDiagnostics.redact("response https://rr3.googlevideo.com/a?expire=1&sig=abc")
        )
    }

    @Test
    fun aSessionCookieValueDoesNotSurvive() {
        val redacted = WaveDiagnostics.redact("cookie HSID=AXt3rQ8pLm2 ; SAPISID=q1w2e3r4t5y6")
        assertFalse(redacted.contains("AXt3rQ8pLm2"))
        assertFalse(redacted.contains("q1w2e3r4t5y6"))
        assertTrue(redacted.contains("<cookie>"))
    }

    @Test
    fun aPrefixedSessionCookieIsStillACookie() {
        // The names Google actually uses: a rule anchored at the bare name missed every one of them.
        // Each secret is checked against its own line. Checking one value for all four lines was
        // how the other three went unverified: the test was green and covered a quarter of what it
        // said it covered.
        listOf(
            "Cookie: __Secure-3PSID" to "g.a000qwerty1234567890",
            "Cookie: __Secure-1PSIDTS" to "sidts-AbCdEf123456",
            "Cookie: __Secure-3PAPISID" to "Kq7rT2nLm4Xz9Bv1",
            "Cookie: __Host-GAPS" to "CAEScG7abcdefghijkl"
        ).forEach { (name, secret) ->
            val line = "$name=$secret"
            val redacted = WaveDiagnostics.redact(line)
            assertFalse(line, redacted.contains(secret))
            assertTrue(line, redacted.contains("<cookie>"))
        }
    }

    @Test
    fun anAddressWithoutBracketsIsReplaced() {
        // `Inet6Address.toString()` and a socket error print the literal with no brackets at all.
        listOf("fe80::1", "2001:db8::1", "2606:4700:4700::1111").forEach { address ->
            val redacted = WaveDiagnostics.redact("connect to $address port 443 refused")
            assertFalse(address, redacted.contains(address))
            assertTrue(address, redacted.contains("<ip>"))
        }
    }

    @Test
    fun theClockAndACxxScopeAreNotAddresses() {
        // Two colons is not an address: the ring's own timestamp and a C++ scope both have two, and
        // a rule that took them would rewrite every line of the file it is written to protect.
        //
        // The labelled clock is here because it was the case the greedy rule gave away — `time:` and
        // `14:53:04` came out as `tim<ip>`, and this test had quietly stopped checking it. The rule
        // now counts eight groups without compression, which is what a literal has and a clock does
        // not, so the same rule serves both cases instead of trading one for the other.
        listOf(
            "12-26 14:53:04.123 download batch total=120",
            "12-26 14:53:04.123 at MediaCodec.decode",
            "12-26 14:53:04.123 httpStatus=403 java.io.IOException",
            "time:14:53:04",
            "std::move"
        ).forEach { line ->
            assertEquals(line, WaveDiagnostics.redact(line))
        }
        // One scope is still taken, and this pins it rather than pretending otherwise: `bad` is
        // hexadecimal, so `d::bad` reads as a compressed literal, and no rule that keeps `fe80::1`
        // can tell the two apart from the text. The band is narrower than it was — `std::move`
        // above used to be eaten too — and the price is unchanged: a mangled scope name is an
        // inconvenience, a leaked address is a breach.
        assertEquals("st<ip>_alloc", WaveDiagnostics.redact("std::bad_alloc"))
    }

    @Test
    fun anAddressAfterAColonIsStillAnAddress() {
        // A real address preceded by a label and a colon, which is how a socket error prints a peer.
        listOf(
            "host:2001:db8::1",
            "peer:fe80::1",
            "SocketTimeoutException:2606:4700:4700::1111"
        ).forEach { line ->
            val redacted = WaveDiagnostics.redact(line)
            assertTrue(line, redacted.contains("<ip>"))
            assertFalse(line, redacted.contains("2001:db8::1"))
            assertFalse(line, redacted.contains("fe80::1"))
            assertFalse(line, redacted.contains("2606:4700"))
        }
    }

    @Test
    fun anUncompressedAddressIsStillAnAddress() {
        // The leak the greedy rule did not close. Without `::` the old test wanted four groups and
        // rejected every literal that had a label, a punctuation mark, a surface form of eight digits
        // or an IPv4 tail beside it — so the commonest spelling of an address went out whole.
        listOf(
            "host:2001:db8:0:0:0:0:0:1" to "2001:db8",
            "falhou 2001:db8:0:0:0:0:0:1: conexão recusada" to "2001:db8",
            "peer 2001:0db8:0000:0000:0000:0000:0000:0001, ok" to "2001:0db8",
            "dual 2001:db8:1234:abcd:1:2:192.0.2.1 ok" to "2001:db8",
            "mapped ::ffff:192.0.2.1 ok" to "::ffff"
        ).forEach { (line, gone) ->
            val redacted = WaveDiagnostics.redact(line)
            assertFalse(line, redacted.contains(gone))
            assertTrue(line, redacted.contains("<ip>"))
        }
        // And the sentence keeps its punctuation on both sides.
        assertEquals(
            "host:<ip> falhou",
            WaveDiagnostics.redact("host:2001:db8:0:0:0:0:0:1 falhou")
        )
    }

    @Test
    fun aKeyBetweenThirtyTwoAndThirtyNineIsAToken() {
        // The band the old threshold let through: an MD5 digest is 32, a 24-byte base64 key is 32.
        val digest = "3f9a1c4e7b2d8f6a0e5c9b3d1f7a2e48"
        val base64 = "q1w2e3r4t5y6u7i8o9p0a1s2d3f4g5h6"
        assertFalse(WaveDiagnostics.redact("checksum $digest").contains(digest))
        assertFalse(WaveDiagnostics.redact("key $base64").contains(base64))
    }

    @Test
    fun aStackFrameFullOfDotsSurvives() {
        // Three dotted segments of eight or more are what the JWT rule used to eat. A real JWT always
        // starts with `ey`, so requiring that prefix is the whole difference.
        val frame = "  at MediaSessionManager.dispatchOnTaskRemoved.handleOnTaskRemoved(MediaSessionManager.java:1)"
        assertTrue(frame, WaveDiagnostics.redact(frame).contains("handleOnTaskRemoved"))
        assertTrue(frame, WaveDiagnostics.redact(frame).contains("dispatchOnTaskRemoved"))
    }

    @Test
    fun aJwtIsStillReplaced() {
        val jwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0." +
            "dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U"
        assertFalse(WaveDiagnostics.redact("Authorization: $jwt").contains(jwt))
    }

    @Test
    fun anAddressIsReplaced() {
        assertTrue(WaveDiagnostics.redact("connect to /192.168.1.42:443 failed").contains("<ip>"))
        assertFalse(WaveDiagnostics.redact("connect to /192.168.1.42:443 failed").contains("192.168.1.42"))
        assertFalse(WaveDiagnostics.redact("host [2001:db8::1]:443 refused").contains("2001:db8::1"))
    }

    @Test
    fun aLongRandomRunIsAToken() {
        val secret = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789abcd"
        assertFalse(WaveDiagnostics.redact("signature $secret rejected").contains(secret))
    }

    @Test
    fun aMediaIdQuotedByThirdPartyCodeIsReplaced() {
        // Mixed case plus a digit: a media id is the only eleven-character run in this log like that,
        // which is what keeps the rule from taking `MainActivity` with it.
        assertFalse(WaveDiagnostics.redact("Unable to load player response for dQw4w9WgXcQ").contains("dQw4w9WgXcQ"))
    }

    @Test
    fun theFailureReasonSurvives() {
        // At 24 characters the token rule ate these, and the shared file described a download that
        // "failed <token>" — the exact opposite of what the file is for.
        val redacted = WaveDiagnostics.redact(
            "onPlayerError code=ERROR_CODE_IO_BAD_HTTP_STATUS httpStatus=403 " +
                "java.lang.IllegalArgumentException at ensureAccountLibraryLoaded"
        )
        assertTrue(redacted, redacted.contains("ERROR_CODE_IO_BAD_HTTP_STATUS"))
        assertTrue(redacted, redacted.contains("IllegalArgumentException"))
        assertTrue(redacted, redacted.contains("ensureAccountLibraryLoaded"))
        assertTrue(redacted, redacted.contains("httpStatus=403"))
    }

    @Test
    fun aLineThatIsNotASecretIsLeftAlone() {
        val line = "download batch total=120 ok=118 refused=2 skipped=0"
        assertEquals(line, WaveDiagnostics.redact(line))
    }
}
