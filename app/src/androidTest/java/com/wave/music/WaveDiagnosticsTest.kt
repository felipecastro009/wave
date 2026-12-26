package com.wave.music

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The diagnostic trail is the one artifact of this app that leaves the phone carrying whatever it
 * saw. The redaction is therefore part of the contract, not a nicety — and the contract is what the
 * review found broken: exception messages and third-party console lines arrived here verbatim, with
 * signed URLs in them.
 *
 * The other half of the contract is that the trail stays readable. A redaction that eats the error
 * code it was meant to explain is not protecting anything: it replaces one useless file with
 * another, and the person sharing it cannot see what failed.
 */
class WaveDiagnosticsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aUrlNeverReachesTheShareableFile() {
        val line = "download failed java.io.IOException: unexpected response https://rr3.googlevideo.com/a?expire=1&sig=abc"
        assertEquals(
            "download failed java.io.IOException: unexpected response <url>",
            WaveDiagnostics.redact(line)
        )
    }

    @Test
    fun aTokenShapedStringIsReplacedEvenWithoutAUrl() {
        val redacted = WaveDiagnostics.redact("visitor_data=CgtwYXJ0aWNhbGx5bG9uZzEyMzQ1Njc4OQ")
        assertFalse("um valor com cara de token não pode passar", redacted.contains("CgtwYXJ0aWNhbGx5bG9uZzEyMzQ1Njc4OQ"))
        assertTrue(redacted.contains("<cookie>") || redacted.contains("<token>"))
    }

    @Test
    fun aLongRandomRunWithoutAnUrlIsStillAToken() {
        val secret = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789abcd"
        val redacted = WaveDiagnostics.redact("signature $secret rejected")
        assertFalse(redacted.contains(secret))
        assertTrue(redacted.contains("<token>"))
    }

    @Test
    fun anAddressNeverReachesTheShareableFile() {
        assertFalse(WaveDiagnostics.redact("connect to /192.168.1.42:443 failed").contains("192.168.1.42"))
        assertFalse(WaveDiagnostics.redact("host [2001:db8::1]:443 refused").contains("2001:db8::1"))
        assertTrue(WaveDiagnostics.redact("connect to /192.168.1.42:443 failed").contains("<ip>"))
    }

    @Test
    fun aSessionCookieIsNotATokenByAccident() {
        val redacted = WaveDiagnostics.redact("cookie HSID=AXt3rQ8pLm2 ; SAPISID=q1w2e3r4t5y6")
        assertFalse(redacted.contains("AXt3rQ8pLm2"))
        assertFalse(redacted.contains("q1w2e3r4t5y6"))
        assertTrue(redacted.contains("<cookie>"))
    }

    @Test
    fun aMediaIdQuotedByThirdPartyCodeIsRedacted() {
        val redacted = WaveDiagnostics.redact("Unable to load player response for dQw4w9WgXcQ")
        assertFalse("um id de mídia cru não pode passar", redacted.contains("dQw4w9WgXcQ"))
    }

    @Test
    fun theFailureReasonSurvivesTheRedaction() {
        // The point of the trail is the reason it failed. At 24 characters the token rule ate these
        // and the shared file described a download that "failed <token>".
        val line = "onPlayerError code=ERROR_CODE_IO_BAD_HTTP_STATUS httpStatus=403 " +
            "java.lang.IllegalArgumentException at ensureAccountLibraryLoaded"
        val redacted = WaveDiagnostics.redact(line)
        assertTrue(redacted, redacted.contains("ERROR_CODE_IO_BAD_HTTP_STATUS"))
        assertTrue(redacted, redacted.contains("IllegalArgumentException"))
        assertTrue(redacted, redacted.contains("ensureAccountLibraryLoaded"))
        assertTrue(redacted, redacted.contains("httpStatus=403"))
    }

    @Test
    fun whatIsRecordedIsAlreadyRedacted() {
        WaveDiagnostics.record("probe https://example.invalid/secret?token=1")
        val last = WaveDiagnostics.snapshot().last()
        assertTrue(last.contains("<url>"))
        assertFalse(last.contains("example.invalid"))
    }

    @Test
    fun theExportedFileCarriesAHeaderAndTheTrail() {
        WaveDiagnostics.record("exported-probe")
        val file = WaveDiagnostics.writeTo(context)
        assertTrue(file.isFile)
        val text = file.readText()
        assertTrue(text.contains("Wave "))
        assertTrue(text.contains("exported-probe"))
    }

    @Test
    fun theCrashTrailIsASeparateFileFromTheExport() {
        // Restoring the crash file used to re-ingest the export's header, duplicating it on every
        // run. The two files are separate so the restore can stay a plain list of lines.
        WaveDiagnostics.record("crash-probe")
        WaveDiagnostics.writeTo(context)
        val export = java.io.File(context.cacheDir, "diagnostics/diagnostico.txt")
        val crash = java.io.File(context.cacheDir, "diagnostics/crash.txt")
        assertTrue(export.isFile)
        assertTrue("o arquivo de exportação não pode ser o de crash", export.absolutePath != crash.absolutePath)
    }

    @Test
    fun aCrashSurvivesTheLinesWrittenWhileItWasBeingRead() {
        // The restore runs on its own thread from `onCreate` while the start-up already records
        // lines. With an `isEmpty` guard, one of those lines made the guard false and the crash —
        // the only record of why the last run ended — was dropped in silence.
        val crash = java.io.File(context.cacheDir, "diagnostics").apply { mkdirs() }
            .resolve("crash.txt")
        crash.writeText("crashed-in-the-previous-run")
        WaveDiagnostics.restoreFromDisk(context)
        WaveDiagnostics.record("a-line-written-during-start-up")
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline &&
            WaveDiagnostics.snapshot().none { it.contains("crashed-in-the-previous-run") }
        ) {
            Thread.sleep(50L)
        }
        assertTrue(
            "o crash da execução anterior tem de sobreviver à restauração",
            WaveDiagnostics.snapshot().any { it.contains("crashed-in-the-previous-run") }
        )
        // Consumed, not merely copied: a crash file left behind came back on every later run.
        assertFalse("o arquivo de crash tem de ser consumido", crash.isFile)
    }
}
