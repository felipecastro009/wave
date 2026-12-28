package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartRadioTest {
    private fun ytmTrack(id: String, artist: String, available: Boolean = true, podcast: Boolean = false): Track {
        val record = Record(id = "rec-$id", name = "Album $id", artist = artist, genre = "Pop", art = ArtKey.Focus)
        return Track(
            id = "$YTM_PREFIX$id",
            title = "Track $id",
            record = record,
            seconds = 180,
            artists = listOf(artist),
            available = available,
            isPodcast = podcast
        )
    }

    @Test fun discoveryRatiosIncreaseFromFavoritesToDiscovery() {
        val fav = RadioGenerator.discoveryRatioFor(RadioGenerator.RadioMode.Favorites)
        val single = RadioGenerator.discoveryRatioFor(RadioGenerator.RadioMode.TrackSeed)
        val multi = RadioGenerator.discoveryRatioFor(RadioGenerator.RadioMode.MultiSeed)
        val discovery = RadioGenerator.discoveryRatioFor(RadioGenerator.RadioMode.Discovery)
        assertTrue(fav < single)
        assertTrue(single < multi)
        assertTrue(multi < discovery)
    }

    @Test fun eligibleSeedsFilterOutUnavailablePodcastsAndNonYtmAndLimitCount() {
        val local = ytmTrack("loc", "Artist A").copy(id = "local:1")
        val podcast = ytmTrack("pod", "Host", podcast = true)
        val unavailable = ytmTrack("unavail", "Artist B", available = false)
        val valid = (1..7).map { ytmTrack("v$it", "Artist $it") }
        val result = RadioGenerator.eligibleSeeds(
            candidates = listOf(local, podcast, unavailable, valid[0]) + valid,
            limit = 5
        )
        assertEquals(5, result.size)
        assertEquals(valid.take(5).map(Track::id), result.map(Track::id))
    }

    @Test fun excludedArtistKeysAreFilteredFromGeneratedRadio() = runBlocking {
        val seed = ytmTrack("seed", "Seed Artist")
        val blocked = ytmTrack("b1", "Blocked Artist")
        val allowed = ytmTrack("a1", "Allowed Artist")
        val repo = object : CatalogRepository by Catalog {
            override suspend fun recommendations(trackId: String): List<Track> = listOf(blocked, allowed)
        }
        val insights = UserTasteProfile.compute(emptyList(), currentHourBucket = 0)
        val generated = RadioGenerator.generate(
            seeds = listOf(seed),
            mode = RadioGenerator.RadioMode.TrackSeed,
            youtube = repo,
            insights = insights,
            excludedArtistKeys = setOf("blocked artist")
        )
        assertFalse(generated.any { it.track.id == blocked.id })
        assertTrue(generated.any { it.track.id == allowed.id })
    }

    @Test fun excludedArtistKeyStillMatchesWhenTheNameHasAccents() = runBlocking {
        // The exclusion set is stored folded ("ze ramalho"); the candidate carries the accent.
        // Before the fix this comparison used the raw lowercase label and never matched.
        val seed = ytmTrack("seed", "Seed Artist")
        val blocked = ytmTrack("b1", "Zé Ramalho")
        val allowed = ytmTrack("a1", "Alceu Valença")
        val repo = object : CatalogRepository by Catalog {
            override suspend fun recommendations(trackId: String): List<Track> = listOf(blocked, allowed)
        }
        val generated = RadioGenerator.generate(
            seeds = listOf(seed),
            mode = RadioGenerator.RadioMode.TrackSeed,
            youtube = repo,
            insights = UserTasteProfile.compute(emptyList(), currentHourBucket = 0),
            excludedArtistKeys = setOf("ze ramalho")
        )
        assertFalse(generated.any { it.track.id == blocked.id })
        assertTrue(generated.any { it.track.id == allowed.id })
    }

    @Test fun blockedDuoIsFilteredButItsSingerAloneIsNot() = runBlocking {
        // The exclusion set holds the whole credit folded. Filtering the candidate by its first
        // name let a blocked duo keep playing; folding the candidate by its whole credit fixes
        // that without also blocking the singer's solo work.
        val seed = ytmTrack("seed", "Seed Artist")
        val duo = ytmTrack("d1", "Zé Neto & Cristiano")
        val solo = ytmTrack("s1", "Zé Neto")
        val repo = object : CatalogRepository by Catalog {
            override suspend fun recommendations(trackId: String): List<Track> = listOf(duo, solo)
        }
        val generated = RadioGenerator.generate(
            seeds = listOf(seed),
            mode = RadioGenerator.RadioMode.TrackSeed,
            youtube = repo,
            insights = UserTasteProfile.compute(emptyList(), currentHourBucket = 0),
            excludedArtistKeys = setOf(DiversityEngine.artistIdentity("Zé Neto & Cristiano"))
        )
        assertFalse(generated.any { it.track.id == duo.id })
        assertTrue(generated.any { it.track.id == solo.id })
    }

    @Test fun selectBatchFiltersTheBlockedDuoAndKeepsTheSolo() {
        // The radio pre-filters in RadioGenerator, so a regression in the batch's own filter — the
        // one the autoplay path relies on — would not show up in the end-to-end test above.
        val duo = ytmTrack("duo", "Zé Neto & Cristiano")
        val solo = ytmTrack("solo", "Zé Neto")
        val kept = DiversityEngine.selectBatch(
            candidates = listOf(duo, solo),
            existingQueue = emptyList(),
            excludedArtistKeys = setOf(DiversityEngine.artistIdentity("Zé Neto & Cristiano"))
        )
        assertFalse(kept.any { it.id == duo.id })
        assertTrue(kept.any { it.id == solo.id })
    }

    private suspend fun generatedFrom(
        seeds: List<Track>, mode: RadioGenerator.RadioMode, responses: Map<String, List<Track>>
    ): List<SourcedTrack> {
        val repo = object : CatalogRepository by Catalog {
            override suspend fun recommendations(trackId: String): List<Track> = responses[trackId].orEmpty()
        }
        return RadioGenerator.generate(
            seeds = seeds,
            mode = mode,
            youtube = repo,
            insights = UserTasteProfile.compute(emptyList(), currentHourBucket = 0)
        )
    }

    @Test fun theRankIsThePositionInTheSeedsOwnResponseNotInTheMerge() = runBlocking {
        // The interleave offers them as a1, b1, a2, b2, a3. Reading the rank from there would say
        // the catalog ranked b1 second, when it ranked it first — our merge would be measured with
        // our own ruler.
        val seedA = ytmTrack("seedA", "Seed A")
        val seedB = ytmTrack("seedB", "Seed B")
        val a1 = ytmTrack("a1", "Artist A1")
        val a2 = ytmTrack("a2", "Artist A2")
        val a3 = ytmTrack("a3", "Artist A3")
        val b1 = ytmTrack("b1", "Artist B1")
        val b2 = ytmTrack("b2", "Artist B2")
        val generated = generatedFrom(
            listOf(seedA, seedB), RadioGenerator.RadioMode.TrackSeed,
            mapOf(seedA.id to listOf(a1, a2, a3), seedB.id to listOf(b1, b2))
        )
        val rankOf = generated.associate { it.track.id to it.sourceRank }
        assertEquals(5, generated.size)
        assertEquals(0, rankOf[a1.id])
        assertEquals(1, rankOf[a2.id])
        assertEquals(2, rankOf[a3.id])
        assertEquals(0, rankOf[b1.id])
        assertEquals(1, rankOf[b2.id])
    }

    @Test fun aTrackOfferedByTwoSeedsKeepsTheBestRank() = runBlocking {
        val seedA = ytmTrack("seedA", "Seed A")
        val seedB = ytmTrack("seedB", "Seed B")
        val first = ytmTrack("shared", "Shared Artist")
        val second = ytmTrack("only-b", "Only B")
        val generated = generatedFrom(
            listOf(seedA, seedB), RadioGenerator.RadioMode.MultiSeed,
            mapOf(seedA.id to listOf(first), seedB.id to listOf(second, first))
        )
        val rankOf = generated.associate { it.track.id to it.sourceRank }
        assertEquals(0, rankOf[first.id])
        assertEquals(0, rankOf[second.id])
    }

    @Test fun everyModeDeclaresItsOwnVersionedStrategy() = runBlocking {
        val seed = ytmTrack("seed", "Seed Artist")
        val pool = (1..4).map { ytmTrack("p$it", "Artist $it") }
        val seen = mutableSetOf<String>()
        for (mode in RadioGenerator.RadioMode.entries) {
            val generated = generatedFrom(listOf(seed), mode, mapOf(seed.id to pool))
            assertTrue(generated.isNotEmpty())
            assertTrue(generated.all { it.strategyId == PlayStrategy.radio(mode) })
            assertTrue(PlayStrategy.radio(mode).startsWith("radio/v1/"))
            seen += PlayStrategy.radio(mode)
        }
        assertEquals(RadioGenerator.RadioMode.entries.size, seen.size)
    }

    @Test fun aGeneratedEntryAlwaysCarriesARankTheCatalogGaveIt() = runBlocking {
        // Invariante 3: `sourceRank = -1` ⇔ a entrada não veio do catálogo. Toda entrada do gerador
        // veio, então nenhuma pode sair com -1.
        val seed = ytmTrack("seed", "Seed Artist")
        val pool = (1..6).map { ytmTrack("p$it", "Artist $it") }
        val generated = generatedFrom(listOf(seed), RadioGenerator.RadioMode.Discovery, mapOf(seed.id to pool))
        assertTrue(generated.isNotEmpty())
        assertTrue(generated.all { it.sourceRank >= 0 })
    }
}
