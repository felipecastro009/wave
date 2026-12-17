// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiversityEngineTest {
    private fun fakeTrack(id: String, title: String, artist: String): Track = Track(
        id = YTM_PREFIX + id,
        title = title,
        record = Record("r-$id", "Album", artist, "", ArtKey.Night, null),
        seconds = 200,
        artists = listOf(artist),
        artwork = ArtKey.Night
    )

    @Test
    fun keepsExplicitVersionsAndRemovesOnlyFeatClones() {
        val seed = fakeTrack("1", "Horizonte Submerso", "Boogarins")
        val candidates = listOf(
            fakeTrack("2", "Horizonte Submerso (Ao Vivo)", "Boogarins"),
            fakeTrack("3", "Horizonte Submerso - Remastered 2024", "Boogarins"),
            fakeTrack("4", "Horizonte Submerso (Acústico)", "Boogarins"),
            fakeTrack("5", "Horizonte Submerso (part. Céu)", "Boogarins"),
            fakeTrack("6", "Brisa de Petróleo", "Céu")
        )

        val picked = DiversityEngine.selectBatch(candidates, existingQueue = listOf(seed), limit = 8)
        assertEquals(
            setOf(YTM_PREFIX + "2", YTM_PREFIX + "3", YTM_PREFIX + "4", YTM_PREFIX + "6"),
            picked.map(Track::id).toSet()
        )
    }

    @Test
    fun filtersKaraokeAndSlowedUnlessSeedIsVariant() {
        val seed = fakeTrack("1", "Garota de Ipanema", "Tom Jobim")
        val candidates = listOf(
            fakeTrack("2", "Corcovado (Karaoke Version)", "Tom Jobim"),
            fakeTrack("3", "Águas de Março (Slowed + Reverb)", "Elis Regina"),
            fakeTrack("4", "Chega de Saudade", "João Gilberto")
        )

        val picked = DiversityEngine.selectBatch(candidates, existingQueue = listOf(seed), limit = 8)
        assertEquals(listOf(YTM_PREFIX + "4"), picked.map(Track::id))
        assertTrue(DiversityEngine.isLowValueVariant("Musica (Slowed)"))
        assertFalse(DiversityEngine.isLowValueVariant("Musica (Ao Vivo)"))
    }

    @Test
    fun enforcesArtistCooldownAndExcludesDislikedAndEarlySkipped() {
        val queue = listOf(
            fakeTrack("q1", "Song 1", "Artista A"),
            fakeTrack("q2", "Song 2", "Artista B")
        )
        val candidates = listOf(
            fakeTrack("c1", "Another A", "Artista A"),
            fakeTrack("c2", "Disliked Track", "Artista C"),
            fakeTrack("c3", "Early Skipped", "Artista D"),
            fakeTrack("c4", "Fresh E", "Artista E"),
            fakeTrack("c5", "Fresh F", "Artista F")
        )

        val picked = DiversityEngine.selectBatch(
            candidates = candidates,
            existingQueue = queue,
            dislikedIds = setOf(YTM_PREFIX + "c2"),
            earlySkippedIds = setOf(YTM_PREFIX + "c3"),
            minArtistGap = 4,
            limit = 2
        )
        assertEquals(listOf(YTM_PREFIX + "c4", YTM_PREFIX + "c5"), picked.map(Track::id))
    }

    @Test
    fun frozenHorizonProtectsNextTwoTracks() {
        assertEquals(3, DiversityEngine.frozenHorizonTailStart(currentIndex = 0, queueSize = 10))
        assertEquals(5, DiversityEngine.frozenHorizonTailStart(currentIndex = 2, queueSize = 10))
        assertEquals(4, DiversityEngine.frozenHorizonTailStart(currentIndex = 2, queueSize = 4))
    }
}
