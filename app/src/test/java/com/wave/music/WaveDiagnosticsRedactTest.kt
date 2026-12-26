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
