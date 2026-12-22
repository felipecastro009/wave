package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A manual skip while the previous resolution is still in flight.
 *
 * The transport-level stall watchdog only exists once a URL is loaded, so a start whose resolution
 * itself hangs had no observer: on the device that looked like a "preparing" spinner with no
 * duration, past fourteen seconds, after tapping next during an in-flight resolution.
 */
class StartWatchdogTest {
    private class FakeTransport : AudioTransport {
        override var onEnded: () -> Unit = {}
        override var onFailed: () -> Unit = {}
        override var positionMs = 0L
        override var durationMs = 0L
        override var failureOperationId = 0L
        override var onRecoveryRequested: ((Int) -> Unit)? = null
        var playing = false
        val loads = mutableListOf<String>()
        override fun load(uri: String) {
            loads += uri
            positionMs = 0
        }

        override fun load(uri: String, track: Track?, operationId: Long) = load(uri)
        override fun play() {
            playing = true
        }

        override fun pause() {
            playing = false
        }

        override fun seekTo(ms: Long) {
            positionMs = ms
        }

        override fun release() = Unit
    }

    private val firstTrack = Catalog.tracks.first { it.available }
    private val secondTrack = Catalog.tracks.first { it.available && it.id != firstTrack.id }

    private class Harness(
        private val uriFor: suspend (Track) -> String?,
        private val bypass: suspend (Track, String?) -> String?
    ) {
        val transport = FakeTransport()
        val engine: TransportPlaybackEngine
        var bypassCalls = 0
            private set

        init {
            val scope = CoroutineScope(Dispatchers.Unconfined)
            engine = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport) {
                uriFor(it)
            }.also { engine ->
                engine.startBypassDelayMs = 120L
                engine.startReportDelayMs = 120L
                engine.bypassLosslessUri = { track, stuckUri ->
                    bypassCalls++
                    bypass(track, stuckUri)
                }
            }
        }

        fun await(timeoutMs: Long = 4_000L, condition: () -> Boolean): Boolean {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
            while (System.nanoTime() < deadline) {
                if (condition()) return true
                Thread.sleep(20L)
            }
            return condition()
        }
    }

    @Test
    fun aStartThatNeverResolvesIsBypassedInsideTheWatchdogWindow() {
        val bypassUri = "https://cdn.test/bypass/${secondTrack.id}"
        val harness = Harness(
            uriFor = { awaitCancellation() },
            bypass = { _, _ -> bypassUri }
        )

        harness.engine.playEntries(listOf(TrackEntry("a", firstTrack), TrackEntry("b", secondTrack)))
        harness.engine.next()

        assertTrue(
            "the watchdog must re-resolve without lossless, loads=${harness.transport.loads}",
            harness.await { harness.transport.loads.contains(bypassUri) }
        )
        assertEquals(1, harness.bypassCalls)
        assertTrue(harness.await { harness.transport.playing })
        assertEquals(PlaybackPhase.Playing, harness.engine.playback.value.phase)
    }

    @Test
    fun aStartThatSurvivesTheBypassIsReportedInsteadOfClaimedAsPlaying() {
        val harness = Harness(
            uriFor = { awaitCancellation() },
            bypass = { _, _ -> null }
        )

        harness.engine.playEntries(listOf(TrackEntry("a", firstTrack), TrackEntry("b", secondTrack)))
        harness.engine.next()

        assertTrue(
            "the failure must reach the UI, phase=${harness.engine.playback.value.phase}",
            harness.await { harness.engine.playback.value.phase == PlaybackPhase.Failed }
        )
        assertEquals(1, harness.bypassCalls)
        assertFalse(harness.transport.playing)
        assertFalse("a failed start is not preparing", harness.engine.playback.value.preparing)
    }

    @Test
    fun aLateAnswerFromTheSkippedResolutionNeverLoadsOrResetsTheCurrentStart() {
        val staleGate = CompletableDeferred<Unit>()
        val bypassUri = "https://cdn.test/bypass/${secondTrack.id}"
        val harness = Harness(
            uriFor = { track ->
                if (track.id == firstTrack.id) {
                    // Deaf to cancellation on purpose: this is the abandoned previous resolution
                    // answering after the user already skipped away from it.
                    withContext(NonCancellable) { staleGate.await() }
                    "https://cdn.test/stale/${track.id}"
                } else {
                    awaitCancellation()
                }
            },
            bypass = { _, _ -> bypassUri }
        )

        harness.engine.playEntries(listOf(TrackEntry("a", firstTrack), TrackEntry("b", secondTrack)))
        harness.engine.next()
        assertTrue("the current start must still be preparing", harness.engine.playback.value.preparing)

        // The abandoned resolution for the skipped track finishes now: it must change nothing.
        staleGate.complete(Unit)
        Thread.sleep(50L)

        assertFalse(
            "a stale resolution must never load its track: ${harness.transport.loads}",
            harness.transport.loads.any { it.contains(firstTrack.id) }
        )
        assertTrue("a stale resolution must not clear the current preparing state", harness.engine.playback.value.preparing)
        assertTrue(
            "the watchdog must still rescue the current start",
            harness.await { harness.transport.loads.contains(bypassUri) }
        )
    }
}
