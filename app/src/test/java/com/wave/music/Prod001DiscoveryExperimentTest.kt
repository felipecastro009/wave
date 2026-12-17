package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PROD-001 local experiment: 100 synthetic seeds, empty and filled profiles, no network and no
 * visual activation. It compares the existing familiar/discovery blend with the same candidate
 * pool and reports unique artists, repetition and simulated rejection exposure.
 */
class Prod001DiscoveryExperimentTest {
    private val now = 1_700_000_000_000L
    private val seeds = 100
    private val limit = 10

    private fun track(seed: Int, artist: String, index: Int): Track = Track(
        id = "ytm:p001-$seed-$artist-$index",
        title = "Candidate $index",
        record = Record("rec-$seed-$artist", "Album", artist, "", ArtKey.Night),
        seconds = 180,
        artists = listOf(artist)
    )

    private fun seedTrack(seed: Int) = track(seed, "Seed$seed", 0)

    private fun candidates(seed: Int): List<Track> {
        val favorites = (0 until 4).flatMap { fav -> (0 until 4).map { i -> track(seed, "Fav$seed-$fav", i) } }
        val discoveries = (0 until 8).flatMap { new -> (0 until 3).map { i -> track(seed, "New$seed-$new", i) } }
        return favorites + discoveries
    }

    private fun filledEvents(seed: Int, pool: List<Track>): List<PlayEventRow> =
        pool.filter { it.artists.first().startsWith("Fav$seed-") }.flatMap { candidate ->
            (0 until 4).map { age ->
                PlayEventRow(
                    trackId = candidate.id,
                    artistKey = DiversityEngine.primaryArtistKey(candidate),
                    startedAtMs = now - age * 86_400_000L,
                    playedMs = 180_000L,
                    durationMs = 180_000L,
                    completionRatio = 1f,
                    skippedEarly = false,
                    repeated = true,
                    hourBucket = 0,
                    sourceType = "radio"
                )
            }
        }

    private data class Metrics(
        val selected: Int,
        val uniqueArtists: Int,
        val repeatedArtists: Int,
        val rejectionExposure: Int
    )

    private data class Result(
        val empty: List<Track>,
        val filledFamiliar: List<Track>,
        val filledDiscovery: List<Track>,
        val emptyFamiliar: Metrics,
        val filledFamiliarMetrics: Metrics,
        val filledDiscoveryMetrics: Metrics
    )

    private fun metrics(selected: List<Track>, skipExposure: Set<String>): Metrics {
        val unique = selected.map { DiversityEngine.primaryArtistKey(it) }.distinct().size
        return Metrics(
            selected = selected.size,
            uniqueArtists = unique,
            repeatedArtists = selected.size - unique,
            rejectionExposure = selected.count { it.id in skipExposure }
        )
    }

    @Test fun familiarAndDiscoveryVariantsOnSyntheticSeeds() {
        val emptyProfile = UserTasteProfile.compute(emptyList(), nowMs = now)
        val results = (0 until seeds).map { seed ->
            val pool = candidates(seed)
            val disliked = setOf(pool[0].id, pool[16].id)
            val earlySkipped = setOf(pool[1].id, pool[17].id)
            // A deterministic simulated skip set, intentionally not passed to the ranker. It
            // measures exposure only; production filtering still receives dislikedIds/earlySkipped.
            val skipExposure = pool.filter { it.artists.first().startsWith("New") && it.id.endsWith("-0") }
                .mapTo(HashSet()) { it.id }
            val filledProfile = UserTasteProfile.compute(filledEvents(seed, pool), nowMs = now)
            val seedTrack = seedTrack(seed)
            val familiar = UserTasteProfile.rankCandidates(
                candidates = pool,
                insights = filledProfile,
                existingQueue = listOf(seedTrack),
                dislikedIds = disliked,
                earlySkippedIds = earlySkipped,
                discoveryRatio = 0.20f,
                limit = limit
            )
            val discovery = UserTasteProfile.rankCandidates(
                candidates = pool,
                insights = filledProfile,
                existingQueue = listOf(seedTrack),
                dislikedIds = disliked,
                earlySkippedIds = earlySkipped,
                discoveryRatio = 0.85f,
                limit = limit
            )
            val emptyFamiliar = UserTasteProfile.rankCandidates(
                candidates = pool,
                insights = emptyProfile,
                existingQueue = listOf(seedTrack),
                dislikedIds = disliked,
                earlySkippedIds = earlySkipped,
                discoveryRatio = 0.20f,
                limit = limit
            )
            val emptyDiscovery = UserTasteProfile.rankCandidates(
                candidates = pool,
                insights = emptyProfile,
                existingQueue = listOf(seedTrack),
                dislikedIds = disliked,
                earlySkippedIds = earlySkipped,
                discoveryRatio = 0.85f,
                limit = limit
            )
            // Empty profiles have no affinity signal; both blends must degrade to the same
            // deterministic candidate order rather than inventing personalization.
            assertEquals(emptyFamiliar.map(Track::id), emptyDiscovery.map(Track::id))
            Result(
                empty = emptyFamiliar,
                filledFamiliar = familiar,
                filledDiscovery = discovery,
                emptyFamiliar = metrics(emptyFamiliar, skipExposure),
                filledFamiliarMetrics = metrics(familiar, skipExposure),
                filledDiscoveryMetrics = metrics(discovery, skipExposure)
            )
        }

        fun average(values: List<Int>) = values.average()
        fun report(label: String, metrics: List<Metrics>) {
            System.out.println(
                "PROD001 $label seeds=$seeds selected=${metrics.sumOf { it.selected }} " +
                    "uniqueArtists=${"%.2f".format(average(metrics.map { it.uniqueArtists }))} " +
                    "repeatedArtists=${"%.2f".format(average(metrics.map { it.repeatedArtists }))} " +
                    "rejectionExposure=${"%.2f".format(average(metrics.map { it.rejectionExposure }))}"
            )
        }
        report("empty-familiar", results.map { it.emptyFamiliar })
        report("filled-familiar", results.map { it.filledFamiliarMetrics })
        report("filled-discovery", results.map { it.filledDiscoveryMetrics })
        assertTrue(results.all { it.filledFamiliar.isNotEmpty() && it.filledDiscovery.isNotEmpty() })
        val familiarKnown = results.sumOf { r -> r.filledFamiliar.count { it.artists.first().startsWith("Fav") } }.toDouble()
        val discoveryKnown = results.sumOf { r -> r.filledDiscovery.count { it.artists.first().startsWith("Fav") } }.toDouble()
        assertTrue("the familiar blend should favor known artists: $familiarKnown vs $discoveryKnown", familiarKnown > discoveryKnown)
    }
}
