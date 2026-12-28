package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the event stores as `recordingKey`: the identity, not the upload.
 *
 * The column exists so "this recording was heard" can be counted across the several uploads of it.
 * If it stored the track id instead, it would be a second copy of `trackId` — the column would be
 * decorative and every metric over it would answer a question nobody asked.
 */
class EventRecordingKeyTest {
    private fun track(id: String, title: String, artist: String = "Boogarins", album: String = "Álbum") =
        Track(
            id = id,
            title = title,
            record = Record("rec-$id", album, artist, "Rock", ArtKey.Night),
            seconds = 220,
            artists = if (artist.isEmpty()) emptyList() else listOf(artist)
        )

    @Test fun twoUploadsOfTheSameRecordingShareTheEventKey() {
        val studio = track("ytm:studio", "Horizonte")
        val alternateUpload = track("ytm:upload", "Horizonte (Official Audio)")
        assertEquals(eventRecordingKey(studio), eventRecordingKey(alternateUpload))
    }

    @Test fun aLiveVersionKeepsItsOwnEventKey() {
        // A version is a different recording. Folding it would report the song as heard twice as
        // often as it was, which is the opposite of what the column is for.
        val studio = track("ytm:studio", "Horizonte")
        val live = track("ytm:live", "Horizonte (Ao Vivo)")
        assertNotEquals(eventRecordingKey(studio), eventRecordingKey(live))
    }

    @Test fun anUncreditedTrackDoesNotShareOneEmptyKeyWithEveryOther() {
        // The column defaults to `''`; a reader grouping by it would put every uncredited file in
        // one bucket. The fallback makes each of those rows its own recording instead.
        val first = track("local:1", "Gravação sem crédito", artist = "")
        val second = track("local:2", "Outra sem crédito", artist = "")
        assertTrue(eventRecordingKey(first).isNotBlank())
        assertEquals(first.id, eventRecordingKey(first))
        assertNotEquals(eventRecordingKey(first), eventRecordingKey(second))
    }
}
