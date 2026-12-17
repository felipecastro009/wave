package com.wave.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class Cache003MatchFailureTest {
    private val track = Catalog.tracks.first().copy(id = "ytm:matched", title = "Canção")
    private val query = TrackMatchingEngine.MatchQuery(title = "Canção", artist = track.artistLabel, durationSec = track.seconds)

    @After fun clear() = TrackMatchingEngine.clearCache()

    @Test fun failureDoesNotBecomeACachedAbsence() = runBlocking {
        TrackMatchingEngine.clearCache()
        var calls = 0
        var failure: IOException? = null
        try {
            TrackMatchingEngine.resolveCached(query) {
                calls++
                throw IOException("offline")
            }
        } catch (e: IOException) {
            failure = e
        }
        assertTrue(failure != null)
        val resolved = TrackMatchingEngine.resolveCached(query) {
            calls++
            listOf(track)
        }
        assertEquals(track.id, resolved?.id)
        assertEquals(2, calls)
        TrackMatchingEngine.resolveCached(query) { calls++; listOf(track) }
        assertEquals(2, calls)
    }

    @Test fun cancellationIsPropagatedAndNotCached() = runBlocking {
        TrackMatchingEngine.clearCache()
        var calls = 0
        var cancelled = false
        try {
            TrackMatchingEngine.resolveCached(query) {
                calls++
                throw CancellationException("left the screen")
            }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        val resolved = TrackMatchingEngine.resolveCached(query) {
            calls++
            listOf(track)
        }
        assertEquals(track.id, resolved?.id)
        assertEquals(2, calls)
    }

    @Test fun verifiedNoMatchIsNotCached() = runBlocking {
        TrackMatchingEngine.clearCache()
        var calls = 0
        assertNull(TrackMatchingEngine.resolveCached(query) { calls++; emptyList() })
        val resolved = TrackMatchingEngine.resolveCached(query) { calls++; listOf(track) }
        assertEquals(track.id, resolved?.id)
        assertEquals(2, calls)
    }
}
