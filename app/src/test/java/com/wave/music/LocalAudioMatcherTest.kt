package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocalAudioMatcherTest {
    private fun track(title: String, artist: String, seconds: Int = 210): Track = Track(
        id = "ytm:${title.hashCode()}",
        title = title,
        record = Record("rec:${title.hashCode()}", "Album", artist, "MPB", ArtKey.entries.first()),
        seconds = seconds,
        artists = listOf(artist)
    )

    private fun entry(
        mediaId: Long,
        title: String,
        artist: String,
        seconds: Int = 210,
        format: AudioFileFormat = AudioFileFormat.FLAC,
        bitrateKbps: Int = 900
    ) = LocalAudioIndexEntry(
        mediaId = mediaId,
        uri = "content://media/external/audio/media/$mediaId",
        title = title,
        artist = artist,
        album = "Album",
        durationMs = seconds * 1_000L,
        fileName = "track-$mediaId.${format.label.lowercase()}",
        mimeType = "audio/${format.label.lowercase()}",
        formatName = format.name,
        bitrateKbps = bitrateKbps,
        dateModifiedMs = 1_000L,
        sizeBytes = seconds * 10_000L
    )

    @Test
    fun matchesStudioRecordingWithSameIdentity() {
        val match = LocalAudioMatcher.findBest(track("Teu Toque", "Isabelle Araújo"), listOf(
            entry(1, "Teu Toque", "Isabelle Araújo")
        ))
        assertNotNull(match)
        assertEquals(1L, match?.entry?.mediaId)
        assertEquals(LocalMatchKind.RecordingIdentity, match?.kind)
    }

    @Test
    fun rejectsPlaybackAndLiveVersionsOfSameTitle() {
        val catalog = track("Teu Toque", "Isabelle Araújo")
        assertNull(LocalAudioMatcher.findBest(catalog, listOf(
            entry(2, "Teu Toque (Playback)", "Isabelle Araújo")
        )))
        assertNull(LocalAudioMatcher.findBest(catalog, listOf(
            entry(3, "Teu Toque (Ao Vivo)", "Isabelle Araújo")
        )))
    }

    @Test
    fun rejectsDifferentTitleAndDifferentArtist() {
        assertNull(LocalAudioMatcher.findBest(track("I'm Sorry, Lord", "Artist A"), listOf(
            entry(4, "I'm Sorry, Lord - Bring Me Back", "Artist A")
        )))
        assertNull(LocalAudioMatcher.findBest(track("Teu Toque", "Artist A"), listOf(
            entry(5, "Teu Toque", "Artist B")
        )))
    }

    @Test
    fun rejectsDurationContradiction() {
        assertNull(LocalAudioMatcher.findBest(track("Teu Toque", "Artist A", seconds = 210), listOf(
            entry(6, "Teu Toque", "Artist A", seconds = 260)
        )))
    }

    @Test
    fun rejectsAmbiguousDuplicateMatches() {
        val catalog = track("Teu Toque", "Artist A")
        val matches = listOf(
            entry(7, "Teu Toque", "Artist A", format = AudioFileFormat.FLAC, bitrateKbps = 900),
            entry(8, "Teu Toque", "Artist A", format = AudioFileFormat.FLAC, bitrateKbps = 900)
        )
        assertNull(LocalAudioMatcher.findBest(catalog, matches))
    }

    @Test
    fun prefersLosslessAmongSameRecordingAndQualityPreference() {
        val catalog = track("Teu Toque", "Artist A")
        val match = LocalAudioMatcher.findBest(
            catalog,
            listOf(
                entry(9, "Teu Toque", "Artist A", format = AudioFileFormat.MP3, bitrateKbps = 320),
                entry(10, "Teu Toque", "Artist A", format = AudioFileFormat.FLAC, bitrateKbps = 900)
            ),
            PlaybackQualityPreference.Lossless
        )
        assertEquals(10L, match?.entry?.mediaId)
    }

    @Test
    fun acceptsCreditedArtistSubsetWhenRecordingIdentityMatches() {
        val match = LocalAudioMatcher.findBest(track("Teu Toque", "Isabelle Araújo, Bereia Music"), listOf(
            entry(11, "Teu Toque", "Isabelle Araújo")
        ))
        assertNotNull(match)
    }
}
