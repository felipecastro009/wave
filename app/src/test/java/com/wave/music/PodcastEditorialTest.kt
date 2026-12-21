package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PodcastEditorialTest {
    private val show = Record("show", "Trilhas faladas", "", "Podcast", ArtKey.Focus)
    private fun progress(id: String, fraction: Float = .4f) =
        PodcastProgress(id, id, show.id, show.name, "", durationSeconds = 3600,
            fraction = fraction, updatedAtMs = 1000L)
    private fun episode(id: String) = Track(id, id, show, 3600, isPodcast = true)

    @Test fun leadDoesNotRepeatCurrentOrCompletedTrack() {
        val queue = listOf(progress("active"), progress("complete", 1f), progress("invalid", Float.NaN),
            progress("next"))
        assertEquals("next", podcastEditorialResume(queue, "active", false, emptySet())?.trackId)
        assertNull(podcastEditorialResume(queue.take(3), "active", false, emptySet()))
    }

    @Test fun offlineLeadRequiresActualDownload() {
        val queue = listOf(progress("remote"), progress("cached"))
        assertEquals("cached", podcastEditorialResume(queue, null, true, setOf("cached"))?.trackId)
        assertNull(podcastEditorialResume(queue, null, true, emptySet()))
    }

    @Test fun cachedEpisodeAppearsWithoutFeedOrResumeHistory() {
        val downloaded = setOf("cached-episode", "music", "another")
        val stored = listOf(episode("cached-episode"), episode("music").copy(isPodcast = false))
        val known = listOf(episode("cached-episode"), episode("remote"), episode("another"))
        assertEquals(listOf("cached-episode", "another"),
            podcastEditorialDownloads(stored, known, downloaded).map(Track::id))
    }
}
