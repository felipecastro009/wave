package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimilarSeedTest {
    private val record = Record("r", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String, podcast: Boolean = false) = Track(id, id, record, 200, isPodcast = podcast)

    @Test fun onlineYoutubeMusicSongsCanSeed() {
        assertTrue(track("ytm:a").canSeedSimilar(realPlayback = true, offlineOnly = false))
    }

    @Test fun simulatedPlaybackOfflineOnlyPodcastsAndForeignIdsCannotSeed() {
        assertFalse(track("ytm:a").canSeedSimilar(realPlayback = false, offlineOnly = false))
        assertFalse(track("ytm:a").canSeedSimilar(realPlayback = true, offlineOnly = true))
        assertFalse(track("ytm:a", podcast = true).canSeedSimilar(realPlayback = true, offlineOnly = false))
        assertFalse(track("mb-1").canSeedSimilar(realPlayback = true, offlineOnly = false))
    }

    @Test fun suggestionsSkipQueuedTracksAndStopAtTheBatchLimit() {
        val recommendations = (1..20).map { track("ytm:$it") }
        val queued = listOf(track("ytm:1"), track("ytm:2"))
        val added = recommendations.uniqueSuggestions(existing = queued, limit = SIMILAR_BATCH)
        assertEquals(SIMILAR_BATCH, added.size)
        assertTrue(added.none { it.id == "ytm:1" || it.id == "ytm:2" })
    }
}
