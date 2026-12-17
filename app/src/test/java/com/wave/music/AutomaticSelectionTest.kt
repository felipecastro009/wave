package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticSelectionTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String, title: String, artist: String = "Artista", seconds: Int = 200) =
        Track(id, title, record.copy(artist = artist), seconds, listOf(artist))

    @Test fun automaticSelectionExcludesPodcastsUnavailableBlockedDuplicatesAndHistory() {
        val seed = track("seed", "Seed", "A")
        val existing = track("existing", "Existing", "B")
        val history = track("history", "History", "C")
        val candidates = listOf(
            seed.copy(id = "seed-clone"),
            existing.copy(id = "existing-clone"),
            history.copy(id = "history-clone"),
            track("podcast", "Podcast", "D").copy(isPodcast = true),
            track("missing", "Missing", "E").copy(available = false),
            track("disliked", "Disliked", "F"),
            track("skipped", "Skipped", "G"),
            track("fresh", "Fresh", "H")
        )
        val picked = DiversityEngine.selectBatch(
            candidates = candidates,
            existingQueue = listOf(seed, existing),
            seedTrack = seed,
            dislikedIds = setOf("disliked"),
            earlySkippedIds = setOf("skipped"),
            recentHistory = listOf(history),
            limit = 20
        )
        assertEquals(listOf("fresh"), picked.map(Track::id))
    }

    @Test fun uniqueSuggestionsExcludesPodcastsAndUnavailableButKeepsVersions() {
        val existing = track("seed", "Horizonte (Ao Vivo)", "Boogarins")
        val candidates = listOf(
            track("podcast", "Podcast", "Boogarins").copy(isPodcast = true),
            track("unavailable", "Offline", "Boogarins").copy(available = false),
            existing.copy(id = "live-clone"),
            track("acoustic", "Horizonte (Acústico)", "Boogarins"),
            track("other", "Outra", "Outra Banda")
        )
        val picked = candidates.uniqueSuggestions(existing = listOf(existing))
        assertEquals(listOf("acoustic", "other"), picked.map(Track::id))
    }

    @Test fun starvedBatchReevaluatesCooldownInsteadOfDroppingCandidates() {
        val seed = track("seed", "Seed", "A")
        val queue = listOf(seed)
        val candidates = listOf(
            track("a1", "A1", "A"),
            track("b1", "B1", "B"),
            track("a2", "A2", "A"),
            track("b2", "B2", "B"),
            track("a3", "A3", "A")
        )
        val picked = DiversityEngine.selectBatch(
            candidates = candidates,
            existingQueue = queue,
            dislikedIds = emptySet(),
            minArtistGap = 2,
            limit = 4
        )
        assertEquals(listOf("b1", "a1", "b2", "a2"), picked.map(Track::id))
        assertFalse(picked.any { it.id == seed.id })
        assertTrue(picked.size == 4)
    }

    @Test fun historyIsUsedForContinuationButNewRadioUsesOnlyItsExplicitInputs() {
        val seed = track("seed", "Seed", "A")
        val played = track("played", "Played", "B")
        val candidates = listOf(
            played.copy(id = "played-upload"),
            track("fresh", "Fresh", "C")
        )
        val continuation = DiversityEngine.selectBatch(
            candidates = candidates,
            existingQueue = listOf(seed),
            seedTrack = seed,
            recentHistory = listOf(played),
            limit = 10
        )
        assertEquals(listOf("fresh"), continuation.map(Track::id))
        // A new radio is not blocked by an old listening-history entry that is not one of its seeds.
        val newRadio = candidates.uniqueSuggestions(existing = listOf(seed))
        assertEquals(listOf("played-upload", "fresh"), newRadio.map(Track::id))
    }
}
