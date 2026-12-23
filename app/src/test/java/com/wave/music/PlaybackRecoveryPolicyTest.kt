package com.wave.music

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryPolicyTest {
    @Test fun httpClassificationIsNarrowFor400And416() {
        assertEquals(RecoveryDisposition.Fail, recoveryDisposition(400, false, 1_000L, 200_000L))
        assertEquals(RecoveryDisposition.Recover, recoveryDisposition(400, true, 1_000L, 200_000L))
        assertEquals(RecoveryDisposition.Recover, recoveryDisposition(416, false, 100_000L, 200_000L))
        assertEquals(RecoveryDisposition.EndOfStream, recoveryDisposition(416, false, 200_000L, 200_000L))
        assertEquals(RecoveryDisposition.EndOfStream, recoveryDisposition(416, false, 199_500L, 200_000L))
        assertEquals(RecoveryDisposition.Recover, recoveryDisposition(416, false, 1_000L, 0L))
        assertEquals(RecoveryDisposition.Recover, recoveryDisposition(416, false, 0L, 0L))
        for (status in listOf(0, 401, 403, 404, 410, 429, 500, 503, 504)) {
            assertEquals("status $status", RecoveryDisposition.Recover, recoveryDisposition(status, false, 5_000L, 200_000L))
        }
        for (status in listOf(402, 405, 409, 418, 451)) {
            assertEquals("status $status", RecoveryDisposition.Fail, recoveryDisposition(status, false, 5_000L, 200_000L))
        }
    }

    @Test fun budgetStopsAtTwoAndRenewsOnlyStableOrNewSelection() {
        val budget = RecoveryBudget()
        assertEquals(1, budget.nextAttempt("session-a"))
        assertEquals(2, budget.nextAttempt("session-a"))
        assertNull(budget.nextAttempt("session-a"))
        // New selection resets the incident.
        budget.reset()
        assertEquals(1, budget.nextAttempt("session-a"))
        budget.markStable("session-a")
        assertEquals(1, budget.nextAttempt("session-a"))
        // New session key starts its own incident.
        assertEquals(1, budget.nextAttempt("session-b"))
        assertEquals(2, budget.nextAttempt("session-b"))
        assertNull(budget.nextAttempt("session-b"))
    }

    @Test fun seekTargetReachedUsesBoundedTolerance() {
        assertTrue(seekTargetReached(115_000L, 115_667L))
        assertFalse(seekTargetReached(0L, 115_667L))
        assertFalse(seekTargetReached(200_000L, 42_000L))
    }

    @Test fun newPipeIsForcedOnlyOnTheFinalNonHttpRecoveryAttempt() {
        assertTrue(forceNewPipeOnFinalAttempt(2, 0, AudioStreamOrigin.Native))
        assertFalse(forceNewPipeOnFinalAttempt(1, 0, AudioStreamOrigin.Native))
        assertFalse(forceNewPipeOnFinalAttempt(2, 403, AudioStreamOrigin.Native))
        assertFalse(forceNewPipeOnFinalAttempt(2, 0, AudioStreamOrigin.NewPipe))
    }

    @Test fun theSourceThatLostItsStreamKeepsTheFirstRecoveryAndLosesTheLast() {
        // First recovery: an expired URL from a healthy provider is the common case, so the source
        // keeps its place and re-resolving mints a fresh one.
        assertNull(demoteOnFinalAttempt(1, AudioSourceId.Qobuz))
        // Final recovery: repeating that source is how the whole budget got spent on it.
        assertEquals(AudioSourceId.Qobuz, demoteOnFinalAttempt(2, AudioSourceId.Qobuz))
        assertEquals(AudioSourceId.Qobuz, demoteOnFinalAttempt(3, AudioSourceId.Qobuz))
        assertEquals(AudioSourceId.MuzoData, demoteOnFinalAttempt(2, AudioSourceId.MuzoData))
        // YouTube Music owns the last resort (NewPipe lives inside it): demoting it would leave
        // nothing to answer with.
        assertNull(demoteOnFinalAttempt(2, AudioSourceId.YouTubeMusic))
        // No identified source is not evidence about any source.
        assertNull(demoteOnFinalAttempt(2, null))
    }

    @Test fun contentRangeAndRetryAfterParsingAreDefensive() {
        assertEquals(ParsedContentRange(0L, 511_999L, 1_000_000L), parseContentRange("bytes 0-511999/1000000"))
        assertEquals(ParsedContentRange(null, null, 1_000_000L), parseContentRange("bytes */1000000"))
        assertEquals(ParsedContentRange(null, null, null), parseContentRange("bytes */"))
        assertEquals(null, parseContentRange("garbage"))
        assertEquals(3_000L, retryAfterMs(mapOf("Retry-After" to listOf("3"))))
        assertEquals(null, retryAfterMs(mapOf("X-Other" to listOf("3"))))
    }

    private fun candidate(url: String, bitrate: Int, codec: String = "opus") =
        NewPipeAudioStream(url, "audio/webm", codec, bitrate)

    @Test fun newPipeSelectorRespectsQualityExcludeExpiryAndAudioOnly() {
        val now = 1_000_000L
        val streams = listOf(
            candidate("https://a.example/48", 48),
            candidate("https://a.example/128", 128),
            candidate("https://a.example/256", 256),
            NewPipeAudioStream("https://a.example/video", "video/mp4", "avc1", 900),
            NewPipeAudioStream("https://a.example/not-audio", "application/octet-stream", "x", 900),
            NewPipeAudioStream("https://a.example/expired", "audio/webm", "opus", 300, now - 1),
            candidate("https://a.example/empty-codec", 300_000, "")
        )
        assertEquals(256, selectNewPipeAudioStream(streams, AudioQuality.High, null, now)?.bitrateKbps)
        assertEquals(128, selectNewPipeAudioStream(streams, AudioQuality.Normal, null, now)?.bitrateKbps)
        assertEquals(48, selectNewPipeAudioStream(streams, AudioQuality.DataSaver, null, now)?.bitrateKbps)
        assertEquals(128, selectNewPipeAudioStream(streams, AudioQuality.High, "https://a.example/256", now)?.bitrateKbps)
        // The 300 kbps candidate is already expired and the empty-codec candidate is rejected.
        assertEquals(256, selectNewPipeAudioStream(streams, AudioQuality.High, null, now)?.bitrateKbps)
        assertNull(selectNewPipeAudioStream(
            listOf(NewPipeAudioStream("https://a.example/expired-only", "audio/webm", "opus", 300, now - 1)),
            AudioQuality.High,
            null,
            now
        ))
    }

    private class FakeProvider(
        private val gate: CompletableDeferred<Unit>? = null,
        private val streams: List<NewPipeAudioStream> = emptyList()
    ) : NewPipeAudioProvider {
        val calls = AtomicInteger()
        override suspend fun fetchAudioStreams(videoId: String): List<NewPipeAudioStream> {
            calls.incrementAndGet()
            gate?.await()
            return streams
        }
    }

    @Test fun newPipeAdapterDeduplicatesConcurrentRequestsAndReturnsProgressiveAudio() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val provider = FakeProvider(gate, listOf(candidate("https://np.example/audio", 128_000)))
        val fallback = NewPipeAudioFallback(provider, timeoutMs = 2_000L) { 1_000L }
        val a = async(Dispatchers.Unconfined) { fallback.resolve("ytm123", AudioQuality.High, null) }
        val b = async(Dispatchers.Unconfined) { fallback.resolve("ytm123", AudioQuality.High, null) }
        gate.complete(Unit)
        val first = a.await()
        val second = b.await()
        assertEquals(1, provider.calls.get())
        assertEquals("https://np.example/audio", first?.url)
        assertEquals(first?.url, second?.url)
        assertTrue(NewPipeUrlRegistry.contains("https://np.example/audio"))
    }

    @Test fun newPipeAdapterSurvivesProviderFailureAndCanRetryLater() = runBlocking {
        var fail = true
        val provider = object : NewPipeAudioProvider {
            override suspend fun fetchAudioStreams(videoId: String): List<NewPipeAudioStream> {
                if (fail) error("synthetic extractor failure")
                return listOf(candidate("https://np.example/retry", 96_000))
            }
        }
        val fallback = NewPipeAudioFallback(provider, timeoutMs = 1_000L) { 1_000L }
        assertNull(fallback.resolve("ytm123", AudioQuality.High, null))
        fail = false
        assertNotNull(fallback.resolve("ytm123", AudioQuality.High, null))
    }
}
