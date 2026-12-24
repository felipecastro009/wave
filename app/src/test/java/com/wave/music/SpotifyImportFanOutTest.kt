package com.wave.music

import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The import used to match one track at a time: a 50-track playlist took 20-30s. These tests hold
 * the three things that made the fan-out safe to introduce — playlist order, one progress report
 * per track, and a ceiling on how many searches are in the air at once.
 */
class SpotifyImportFanOutTest {
    private fun refs(count: Int) = (1..count).map { SpotifyTrackRef(title = "Track $it", artist = "Artist $it") }

    private fun trackFor(ref: SpotifyTrackRef) = Track(
        id = "ytm:${ref.title.hashCode()}",
        title = ref.title,
        record = Record("r", "Album", ref.artist, "Pop", ArtKey.entries.first()),
        seconds = 200,
        artists = listOf(ref.artist)
    )

    @Test fun keepsThePlaylistOrderEvenWhenLaterTracksFinishFirst() = runBlocking {
        // Each track resolves faster than the one before it, so the completion order is the reverse
        // of the playlist. The result must still be in playlist order.
        val matched = matchSpotifyTracksInFanOut(refs(6), "Mix", concurrency = 3, onProgress = { _, _, _ -> }) { ref ->
            delay((10 - ref.title.takeLast(1).toInt()).coerceAtLeast(1).toLong())
            trackFor(ref)
        }

        assertEquals(listOf("Track 1", "Track 2", "Track 3", "Track 4", "Track 5", "Track 6"), matched.map(Track::title))
    }

    @Test fun reportsProgressOncePerTrackWithAMonotonicCount() = runBlocking {
        val reported = Collections.synchronizedList(mutableListOf<Int>())
        val matched = matchSpotifyTracksInFanOut(refs(7), "Mix", onProgress = { done, total, _ ->
            assertEquals(7, total)
            reported += done
        }) { ref -> trackFor(ref) }

        assertEquals(7, matched.size)
        assertEquals(7, reported.size)
        assertEquals((1..7).toList(), reported.sorted())
    }

    @Test fun neverRunsMoreSearchesAtOnceThanTheCeiling() = runBlocking {
        val inFlight = AtomicInteger()
        val peak = AtomicInteger()

        matchSpotifyTracksInFanOut(refs(12), "Mix", concurrency = 3, onProgress = { _, _, _ -> }) { ref ->
            val now = inFlight.incrementAndGet()
            peak.updateAndGet { current -> maxOf(current, now) }
            delay(20)
            inFlight.decrementAndGet()
            trackFor(ref)
        }

        // Overlapping at all is the whole point of the change; staying under the ceiling is the
        // condition that keeps the catalogue from rate-limiting the import.
        assertTrue("the import never overlapped a single search", peak.get() >= 2)
        assertTrue("fan-out exceeded the ceiling: ${peak.get()}", peak.get() <= 3)
    }

    @Test fun aTrackThatDoesNotMatchIsDroppedWithoutFailingTheImport() = runBlocking {
        val matched = matchSpotifyTracksInFanOut(refs(4), "Mix", onProgress = { _, _, _ -> }) { ref ->
            if (ref.title == "Track 2") null else trackFor(ref)
        }

        assertEquals(listOf("Track 1", "Track 3", "Track 4"), matched.map(Track::title))
    }
}
