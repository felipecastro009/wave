package com.wave.music

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class Media3TransportTest {
    // Deterministic 8 kHz mono 16-bit zero PCM, with no external files or networking.
    private fun silentWav(file: File, seconds: Int = 1): File {
        val data = 16_000 * seconds
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8_000); putInt(16_000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(data)
        }
        file.writeBytes(header.array() + ByteArray(data))
        return file
    }

    @Test fun localAudioPlaysToTheEnd() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val dir = File(context.filesDir, "audio")
        check(dir.isDirectory || dir.mkdirs())
        val file = File.createTempFile("wave-qa-", ".wav", dir)
        val ended = CountDownLatch(1)
        var transport: Media3Transport? = null
        try {
            val uri = silentWav(file).toURI().toString()
            instrumentation.runOnMainSync {
                val playerTransport = Media3Transport(context)
                transport = playerTransport
                playerTransport.setSkipSilence(false)
                playerTransport.onEnded = { ended.countDown() }
                playerTransport.load(uri)
                playerTransport.play()
            }
            val deadline = android.os.SystemClock.elapsedRealtime() + 10_000L
            var progressed = false
            while (!progressed && ended.count > 0L && android.os.SystemClock.elapsedRealtime() < deadline) {
                instrumentation.runOnMainSync {
                    val playerTransport = checkNotNull(transport)
                    progressed = playerTransport.durationMs in 980L..1_020L && playerTransport.positionMs > 0L
                }
                if (!progressed) android.os.SystemClock.sleep(20L)
            }
            assertTrue("Media3 did not decode a one-second WAV with a progressing position", progressed)
            val remaining = (deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            assertTrue("Media3 did not reach STATE_ENDED", ended.await(remaining, TimeUnit.MILLISECONDS))
        } finally {
            instrumentation.runOnMainSync { transport?.release() }
            file.delete()
        }
    }

    /**
     * Both transitions that answer "is audio coming out" are wired to the callback.
     *
     * The engine reads that answer at every start (`AudioTransport.audible`) instead of inheriting
     * one, and the listening collector uses it to tell silence from playback. A pause reports through
     * `isPlaying`; a load that replaces the item while the player is paused reports through the state
     * change, where `isPlaying` never moves. The second leg is what writes the state-change call
     * apart from the `isPlaying` one — without it, either line alone would keep the test green.
     */
    @Test fun aStartAPauseAndALoadWhilePausedAllReportWhetherSoundIsComingOut() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val dir = File(context.filesDir, "audio")
        check(dir.isDirectory || dir.mkdirs())
        // Long enough that the file cannot end while the test is still watching it.
        val first = File.createTempFile("wave-qa-audible-", ".wav", dir)
        val second = File.createTempFile("wave-qa-audible2-", ".wav", dir)
        var transport: Media3Transport? = null
        // Written on the main thread and read here: a plain list is not safe to walk concurrently.
        val heard = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        fun await(what: String, expected: Boolean) {
            val deadline = android.os.SystemClock.elapsedRealtime() + 10_000L
            while (heard.lastOrNull() != expected && android.os.SystemClock.elapsedRealtime() < deadline) {
                android.os.SystemClock.sleep(20L)
            }
            assertEquals(what, expected, heard.lastOrNull())
        }
        try {
            val firstUri = silentWav(first, seconds = 30).toURI().toString()
            instrumentation.runOnMainSync {
                val playerTransport = Media3Transport(context)
                transport = playerTransport
                playerTransport.setSkipSilence(false)
                playerTransport.onAudibleChanged = { heard += it }
                playerTransport.load(firstUri)
                playerTransport.play()
            }
            await("o início avisou que há som", true)

            heard.clear()
            instrumentation.runOnMainSync { checkNotNull(transport).pause() }
            await("a pausa avisou que não há mais som", false)

            // Paused, a new load goes BUFFERING → READY with `isPlaying` false throughout: only the
            // state-change callback can answer here.
            heard.clear()
            val secondUri = silentWav(second, seconds = 30).toURI().toString()
            instrumentation.runOnMainSync { checkNotNull(transport).load(secondUri) }
            await("carregar pausado avisou que não há som", false)
        } finally {
            instrumentation.runOnMainSync { transport?.release() }
            first.delete()
            second.delete()
        }
    }

    @Test fun wavOutsideApprovedDirectoryIsRejected() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("wave-qa-negative-", ".wav", context.cacheDir)
        try {
            val uri = silentWav(file).toURI().toString()
            instrumentation.runOnMainSync {
                val transport = Media3Transport(context)
                try {
                    var rejected = false
                    transport.onFailed = { rejected = true }
                    transport.load(uri, null, 27L)
                    assertTrue("A cacheDir file must be rejected before prepare", rejected)
                    assertEquals(27L, transport.failureOperationId)
                } finally {
                    transport.release()
                }
            }
        } finally {
            file.delete()
        }
    }
}
