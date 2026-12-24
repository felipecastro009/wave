package com.wave.music

import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AI search chip used to run its five catalogue searches one after another. The bounded fan-out
 * that replaced them must not change what the chip shows: same order, same deduplication, never
 * more requests than the ceiling.
 */
class AiDiscoveryFanOutTest {
    private fun track(title: String) = Track(
        id = "ytm:$title",
        title = title,
        record = Record("r", "Album", "Artist", "Pop", ArtKey.entries.first()),
        seconds = 200,
        artists = listOf("Artist")
    )

    @Test fun keepsTheOrderOfTheQueriesAndDropsDuplicates() = runBlocking {
        val calls = Collections.synchronizedList(mutableListOf<String>())

        val tracks = resolveAiDiscoveryQueries(
            listOf("Vienna", "Corcovado", "vienna", "Blue in Green"),
            concurrency = 2
        ) { query ->
            calls += query.raw
            track(query.raw)
        }

        // "Vienna" and "vienna" are the same query; the first occurrence keeps the slot.
        assertEquals(listOf("Vienna", "Corcovado", "Blue in Green"), tracks.map(Track::title))
        assertEquals(listOf("Vienna", "Corcovado", "Blue in Green"), calls)
    }

    @Test fun blankQueriesAreNotSearched() = runBlocking {
        val calls = Collections.synchronizedList(mutableListOf<String>())

        resolveAiDiscoveryQueries(listOf("Vienna", "   ", "", "Corcovado"), concurrency = 2) { query ->
            calls += query.raw
            track(query.raw)
        }

        assertEquals(listOf("Vienna", "Corcovado"), calls)
    }

    @Test fun twoQueriesThatResolveToTheSameTrackAreShownOnce() = runBlocking {
        val shared = track("Vienna — Billy Joel")

        val tracks = resolveAiDiscoveryQueries(listOf("Vienna", "Vienna Billy Joel"), concurrency = 2) { shared }

        assertEquals(1, tracks.size)
        assertEquals(shared.id, tracks.first().id)
    }

    @Test fun neverRunsMoreSearchesAtOnceThanTheCeiling() = runBlocking {
        val inFlight = AtomicInteger()
        val peak = AtomicInteger()

        resolveAiDiscoveryQueries(
            listOf("a", "b", "c", "d", "e", "f"),
            concurrency = 2
        ) { query ->
            val now = inFlight.incrementAndGet()
            peak.updateAndGet { current -> maxOf(current, now) }
            delay(20)
            inFlight.decrementAndGet()
            track(query.raw)
        }

        assertTrue("the chip never overlapped a single search", peak.get() >= 2)
        assertTrue("fan-out exceeded the ceiling: ${peak.get()}", peak.get() <= 2)
    }
}
