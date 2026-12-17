package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class MatchSingleFlightTest {
    @Test fun simultaneousEquivalentMatchesShareOneSearch() = runBlocking {
        TrackMatchingEngine.clearCache()
        val track = Track(
            "ytm:single",
            "Canção",
            Record("r", "Álbum", "Artista", "", ArtKey.Night),
            180,
            listOf("Artista")
        )
        val query = TrackMatchingEngine.MatchQuery(track.title, track.artistLabel, track.seconds)
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        var searches = 0
        val first = async {
            TrackMatchingEngine.resolveCached(query) {
                searches++
                started.complete(Unit)
                gate.await()
                listOf(track)
            }
        }
        started.await()
        val second = async {
            TrackMatchingEngine.resolveCached(query) {
                searches++
                listOf(track)
            }
        }
        yield()
        assertEquals(1, searches)
        gate.complete(Unit)
        assertNotNull(first.await())
        assertEquals(first.await(), second.await())
        assertEquals(1, searches)
        TrackMatchingEngine.clearCache()
    }
}
