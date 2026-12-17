package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class Rec005VersionConsistencyTest {
    private val seed = Catalog.tracks.first().copy(id = "ytm:seed", title = "Horizonte", artists = listOf("Boogarins"))
    private fun variant(id: String, title: String, artist: String = "Boogarins") =
        seed.copy(id = id, title = title, artists = listOf(artist), record = seed.record.copy(artist = artist))

    @Test fun liveAcousticRemasterAndRemixHaveDistinctCommonKeys() {
        val studioKey = DiversityEngine.canonicalTrackKey(seed)
        listOf(
            variant("ytm:live", "Horizonte (Ao Vivo)"),
            variant("ytm:acoustic", "Horizonte (Acústico)"),
            variant("ytm:remaster", "Horizonte - Remastered 2024"),
            variant("ytm:remix", "Horizonte (Remix)")
        ).forEach { assertNotEquals(studioKey, DiversityEngine.canonicalTrackKey(it)) }
        assertEquals(
            DiversityEngine.canonicalTrackKey(variant("ytm:live", "Horizonte (Ao Vivo)")),
            DiversityEngine.canonicalTrackKey(variant("ytm:live-copy", "Horizonte (Ao Vivo)"))
        )
    }

    @Test fun radioAndAutoplayKeepVersionsAndExcludeTheSameClones() {
        val candidates = listOf(
            variant("ytm:live", "Horizonte (Ao Vivo)"),
            variant("ytm:acoustic", "Horizonte (Acústico)"),
            variant("ytm:remaster", "Horizonte - Remastered 2024"),
            variant("ytm:remix", "Horizonte (Remix)"),
            variant("ytm:clone", "Horizonte (part. Céu)"),
            variant("ytm:karaoke", "Horizonte (Karaoke)"),
            variant("ytm:other", "Horizonte", "Outra Banda")
        )
        val radio = candidates.uniqueSuggestions(existing = listOf(seed), limit = 20)
        val autoplay = DiversityEngine.selectBatch(candidates, existingQueue = listOf(seed), limit = 20)
        val expected = setOf("ytm:live", "ytm:acoustic", "ytm:remaster", "ytm:remix", "ytm:other")
        assertEquals(expected, radio.map { it.id }.toSet())
        assertEquals(expected, autoplay.map { it.id }.toSet())
    }
}
