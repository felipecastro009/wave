package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Bat001SponsorCoordinatorTest {
    private val base = Catalog.tracks.first()
    private val a = base.copy(id = YTM_PREFIX + "a", title = "A")
    private val b = base.copy(id = YTM_PREFIX + "b", title = "B")

    private fun playingA() = Playback(listOf(a, b), index = 0, phase = PlaybackPhase.Playing)

    @Test fun disabledOrPausedPlaybackDoesNotPoll() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val enabled = MutableStateFlow(false)
        val playback = MutableStateFlow(playingA())
        var positionCalls = 0
        val job = SponsorSkipCoordinator(
            enabled = enabled,
            playback = playback,
            positionMs = { positionCalls++; 0L },
            seekTo = {},
            fetch = { emptyList() },
            tickMs = 10
        ).start(scope)
        try {
            delay(80)
            assertEquals(0, positionCalls)
            enabled.value = true
            withTimeout(1_000) { while (positionCalls == 0) delay(10) }
            playback.value = playingA().copy(phase = PlaybackPhase.Paused)
            delay(40)
            val pausedCalls = positionCalls
            delay(80)
            assertEquals("paused playback must not keep ticking", pausedCalls, positionCalls)
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    @Test fun aSlowFetchForTrackACannotSeekTrackB() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val enabled = MutableStateFlow(true)
        val playback = MutableStateFlow(playingA())
        val gateA = CompletableDeferred<Unit>()
        val startedA = CompletableDeferred<Unit>()
        val startedB = CompletableDeferred<Unit>()
        val seeks = mutableListOf<Long>()
        val job = SponsorSkipCoordinator(
            enabled = enabled,
            playback = playback,
            positionMs = { 5_000L },
            seekTo = { seeks += it },
            fetch = { id ->
                if (id == "a") {
                    startedA.complete(Unit)
                    gateA.await()
                    listOf(SponsorSegment("sponsor", 0L, 10_000L))
                } else {
                    startedB.complete(Unit)
                    emptyList()
                }
            },
            tickMs = 5
        ).start(scope)
        try {
            startedA.await()
            playback.value = playback.value.copy(index = 1)
            withTimeout(1_000) { startedB.await() }
            gateA.complete(Unit)
            delay(80)
            assertTrue("stale A segments must not seek B: $seeks", seeks.isEmpty())
        } finally {
            job.cancel()
            scope.cancel()
        }
    }
}
