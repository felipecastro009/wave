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
        assertFalse(generated.any { it.id == blocked.id })
        assertTrue(generated.any { it.id == allowed.id })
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
        assertFalse(generated.any { it.id == blocked.id })
        assertTrue(generated.any { it.id == allowed.id })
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
        assertFalse(generated.any { it.id == duo.id })
        assertTrue(generated.any { it.id == solo.id })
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
}
