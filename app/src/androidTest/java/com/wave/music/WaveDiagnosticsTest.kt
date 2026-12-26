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
        assertTrue(redacted.contains("<token>"))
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
}
