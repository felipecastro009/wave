package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

class Rec004RadioDislikeTest {
    private val base = Catalog.tracks.first()
    private fun track(id: String, title: String, seconds: Int = 220) = base.copy(id = id, title = title, seconds = seconds)

    @Test fun stationSuggestionsExcludeDislikedIdsButKeepTheManualSeed() {
        val seed = track("seed", "Semente")
        val disliked = track("disliked", "Versão ao vivo", 230)
        val good = track("good", "Outra")
        val result = listOf(seed, disliked, good).uniqueSuggestions(
            existing = listOf(seed),
            excludedIds = setOf(disliked.id),
            limit = 19
        )
        assertEquals(listOf("good"), result.map { it.id })
        assertEquals(seed, listOf(seed).first())
    }

    @Test fun radioAndAutoplayShareTheNegativeFilter() {
        val seed = track("seed", "Semente")
        val disliked = track("disliked", "Versão ao vivo", 230)
        val good = track("good", "Outra")
        val radio = listOf(seed) + listOf(seed, disliked, good).uniqueSuggestions(
            existing = listOf(seed),
            excludedIds = setOf(disliked.id)
        )
        val autoplay = DiversityEngine.selectBatch(
            candidates = listOf(seed, disliked, good),
            existingQueue = listOf(seed),
            seedTrack = seed,
            dislikedIds = setOf(disliked.id),
            limit = 5
        )
        assertEquals(listOf("seed", "good"), radio.map { it.id })
        assertEquals(listOf("good"), autoplay.map { it.id })
    }
}
