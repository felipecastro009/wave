package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A restored queue kept every cover on the artwork the build ships with.
 *
 * The checkpoint blanked each track's cover URL before saving it, so the art key survived and the
 * URL did not: `PlaybackArtwork` then had an art to draw and no image to load, and drew the
 * packaged picture for every track. Two different songs showed the same bundled image, and it
 * lasted until a new search rebuilt the records — which is exactly what was reported.
 *
 * The URL is now saved with the queue, and a checkpoint written by an older build gets its cover
 * rebuilt from the video id when it is restored. The JSON round trip itself runs on the device, not
 * here: `org.json` is not available to the JVM suite, so the writer is checked where it lives.
 */
class PlaybackCheckpointArtworkTest {
    private val localTrack = Track(
        id = "local:42",
        title = "Arquivo local",
        record = Record("local-album:7", "Álbum", "Artista", "Local", ArtKey.Jade),
        seconds = 200
    )

    private fun youtubeTrack(url: String? = null) = Track(
        id = "ytm:dQw4w9WgXcQ",
        title = "Tune",
        record = Record("ytm-album:abc", "Album", "Artist", "", ArtKey.Night, url),
        seconds = 180
    )

    @Test fun aRestoredTrackWithoutACoverGetsItBackFromTheVideoId() {
        val restored = youtubeTrack().withRestoredArtwork()
        assertEquals(
            "the cover must be rebuilt offline from the video id",
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            restored.record.artworkUrl
        )
    }

    @Test fun aRestoredTrackKeepsTheCoverItAlreadyHad() {
        val original = "https://example.invalid/cover.jpg"
        assertEquals(original, youtubeTrack(original).withRestoredArtwork().record.artworkUrl)
    }

    @Test fun aLocalFileIsNotGivenAnInventedCover() {
        // A local file has no video id. Guessing a cover would be a wrong cover, so it keeps the
        // "no artwork" state the UI already draws for it.
        val restored = localTrack.withRestoredArtwork()
        assertNull(restored.record.artworkUrl)
        assertEquals(localTrack, restored)
    }

    @Test fun theCheckpointDoesNotBlankTheCoverItSaves() {
        // The strip lived in the writer, not in the snapshot format, so it is checked where it
        // was: nothing may rewrite the record with an empty artwork URL on the way to disk.
        val source = MainSource.read("WavePlaybackRuntime.kt")
        assertFalse(
            "saving the queue must not blank the cover URL",
            source.contains("copy(artworkUrl = null)")
        )
        assertTrue(
            "the queue must be saved as it is",
            source.contains("JSONObject(track.librarySnapshot())")
        )
    }

    @Test fun theRestoreHealsTheTracksItRebuilds() {
        val source = MainSource.read("WavePlaybackRuntime.kt")
        assertTrue(
            "a restored track must go through the artwork repair",
            source.contains("libraryTrack(raw).withRestoredArtwork()")
        )
    }
}
