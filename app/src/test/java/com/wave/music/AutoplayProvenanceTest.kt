package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * What the autoplay declares about the entries it appends: which entry, and the position the seed's
 * response offered the track at.
 *
 * The rank cannot be the index in `additions` — that list is already filtered and reordered by the
 * diversity pass, so it says what we kept, not what the catalog proposed. These tests fix the
 * catalog's order against a batch that would come out differently.
 */
class AutoplayProvenanceTest {
    private val record = Record("r", "Álbum", "Artista", "Pop", ArtKey.Night)
    private fun track(id: String, artist: String) = Track(
        id = "$YTM_PREFIX$id",
        title = "Track $id",
        record = record,
        seconds = 200,
        artists = listOf(artist)
    )

    private val seed = track("seed", "Seed Artist")
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val engine = SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }, startEmpty = true)

    @Test fun everyAppendedEntryReportsTheRankItsOwnSeedGaveIt() = runBlocking {
        val first = track("a", "Artist A")
        val second = track("b", "Artist B")
        val third = track("c", "Artist C")
        val appended = Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
        val autoplay = scope.launch {
            engine.keepAutoplayFilled(
                offlineOnly = MutableStateFlow(false),
                onAppended = { entryId, sourceRank -> appended += entryId to sourceRank }
            ) { trackId -> if (trackId == seed.id) listOf(first, second, third) else emptyList() }
        }
        try {
            engine.play(listOf(seed))
            val filled = withTimeout(5_000) { engine.playback.first { it.queue.size == 4 } }
            assertEquals(listOf(seed, first, second, third), filled.queue)
            // The ids reported are the ids in the queue: without them the origin has nothing to
            // attach to, which is why `enqueue` had to start returning the entry.
            assertEquals(filled.entryIds.drop(1), appended.map { it.first })
            assertEquals(
                mapOf(first.id to 0, second.id to 1, third.id to 2),
                appended.withIndex().associate { (index, pair) -> filled.queue[index + 1].id to pair.second }
            )
        } finally {
            autoplay.cancel()
        }
    }

    @Test fun aTrackTheSeedOffersTwiceKeepsTheRankOfTheFirstOffer() = runBlocking {
        val repeated = track("a", "Artist A")
        val other = track("b", "Artist B")
        val appended = Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
        val autoplay = scope.launch {
            engine.keepAutoplayFilled(
                offlineOnly = MutableStateFlow(false),
                onAppended = { entryId, sourceRank -> appended += entryId to sourceRank }
            ) { trackId -> if (trackId == seed.id) listOf(repeated, other, repeated) else emptyList() }
        }
        try {
            engine.play(listOf(seed))
            val filled = withTimeout(5_000) { engine.playback.first { it.queue.size == 3 } }
            assertEquals(listOf(seed, repeated, other), filled.queue)
            assertEquals(listOf(0, 1), appended.map { it.second })
        } finally {
            autoplay.cancel()
        }
    }

    @Test fun theRankIsNotThePositionInWhatWeKept() = runBlocking {
        // The batch refuses the first candidate and keeps the two after it. Their position in
        // `additions` is 0 and 1; what the catalog said is 1 and 2, and that is the number the
        // column is for.
        val refused = track("refused", "Artist R")
        val kept = track("kept", "Artist K")
        val alsoKept = track("also", "Artist L")
        val appended = Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
        val autoplay = scope.launch {
            engine.keepAutoplayFilled(
                offlineOnly = MutableStateFlow(false),
                dislikedIds = { setOf(refused.id) },
                onAppended = { entryId, sourceRank -> appended += entryId to sourceRank }
            ) { trackId -> if (trackId == seed.id) listOf(refused, kept, alsoKept) else emptyList() }
        }
        try {
            engine.play(listOf(seed))
            val filled = withTimeout(5_000) { engine.playback.first { it.queue.size == 3 } }
            assertEquals(listOf(seed, kept, alsoKept), filled.queue)
            assertEquals(listOf(1, 2), appended.map { it.second })
        } finally {
            autoplay.cancel()
        }
    }

    @Test fun anUnavailableTrackIsNotAppendedAndReportsNothing() {
        // `enqueue` refuses it, and the autoplay must not declare an origin for an entry that never
        // entered the queue.
        assertNull(engine.enqueue(track("gone", "Artist G").copy(available = false)))
        assertEquals(0, engine.playback.value.queue.size)
        val id = engine.enqueue(track("kept", "Artist K"))
        assertTrue(id != null)
        assertEquals(listOf(id), engine.playback.value.entryIds)
    }
}
