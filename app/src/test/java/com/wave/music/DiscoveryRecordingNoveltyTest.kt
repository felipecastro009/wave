package com.wave.music

import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryRecordingNoveltyTest {
    private val nowMs = 1_750_000_000_000L
    private fun track(id: String, title: String, artist: String = "Synthetic Ensemble", seconds: Int = 200) =
        Track("ytm:fixture-$id", title, Record("fixture-album-$id", "Fixture", artist, "", ArtKey.Night), seconds, listOf(artist))

    private val seed = track("seed", "Starting point", "Synthetic Seed")
    private val studio = track("studio", "On the horizon")
    private val clone = track("studio-other-upload", "On the horizon (Official Audio)", seconds = 201)
    private val live = track("live", "On the horizon (Ao Vivo)")
    private val acoustic = track("acoustic", "On the horizon (Acústico)")
    private val remaster = track("remaster", "On the horizon (Remastered 2024)")
    private val remix = track("remix", "On the horizon (Remix)")
    private val variants = listOf(live, acoustic, remaster, remix)
    private val disliked = track("disliked", "Excluded by user", "Disliked Artist")
    private val thirdArtist = track("third-artist", "New track 3", "Synthetic Artist 3")
    private val novel = (0..9).map { track("other-$it", "Fresh track $it", "Synthetic Artist $it") }

    private fun statsFor(history: Boolean) = UserTasteProfile.compute(
        if (!history) emptyList() else listOf(PlayEventRow(
            trackId = studio.id, artistKey = DiversityEngine.primaryArtistKey(studio),
            startedAtMs = nowMs - 60_000L, playedMs = 195_000L, durationMs = 200_000L,
            completionRatio = .975f, skippedEarly = false, repeated = false, hourBucket = 6, sourceType = "fixture"
        )), nowMs = nowMs
    )

    private fun offered(fixtureSeed: Long): List<Track> =
        listOf(clone, disliked) + (listOf(studio, thirdArtist) + variants + novel).shuffled(Random(fixtureSeed))

    private suspend fun rank(
        pool: List<Track>, heard: Boolean, limit: Int = 10, optIn: Boolean = false,
        mode: RadioGenerator.RadioMode = RadioGenerator.RadioMode.Discovery
    ): List<Track> {
        val calls = AtomicInteger()
        val fake = object : CatalogRepository by Catalog {
            override suspend fun recommendations(trackId: String): List<Track> {
                assertEquals(seed.id, trackId)
                calls.incrementAndGet()
                return pool
            }
        }
        return RadioGenerator.generate(listOf(seed), mode, fake, statsFor(heard), dislikedIds = setOf(disliked.id),
            limit = limit, recordingNoveltyOptIn = optIn).map(SourcedTrack::track)
            .also { assertEquals(1, calls.get()) }
    }

    private fun observe(label: String, fixtureSeed: Long, rows: List<Track>) {
        val artistKeys = rows.map(DiversityEngine::primaryArtistKey)
        val repeats = artistKeys.indices.count { i -> artistKeys[i] in artistKeys.subList((i - 4).coerceAtLeast(0), i) }
        val duplicated = rows.size - rows.map(DiversityEngine::canonicalTrackKey).distinct().size
        val replayRank = (rows.indexOfFirst { sameRecording(studio, it) } + 1)
        val variantsInTop = variants.count { it in rows }
        println("discovery-novelty label=$label seed=$fixtureSeed size=${rows.size} artists=${artistKeys.distinct().size} " +
            "nearRepeats=$repeats duplicates=$duplicated sameRecordingRank=$replayRank variantsPresent=$variantsInTop fakeCalls=1 externalCalls=0")
        assertEquals(0, duplicated)
        assertFalse(disliked in rows)
    }

    @Test fun baselineTreatsTheSamePreviouslyHeardRecordingAsNewWhenItsUploadIdChanges() = runBlocking {
        assertTrue(sameRecording(studio, clone))
        assertTrue(variants.none { sameRecording(studio, it) })
        for (fixtureSeed in listOf(12_021L, 12_022L, 12_023L)) {
            val pool = offered(fixtureSeed)
            val cold = rank(pool, false)
            val warm = rank(pool, true)
            assertEquals(clone, warm.first())
            observe("baseline_cold", fixtureSeed, cold)
            observe("baseline_warm", fixtureSeed, warm)
        }
    }

    @Test fun optInOnlyMovesConfirmedSameRecordingBelowTheTopThreeInWarmDiscovery() = runBlocking {
        for (fixtureSeed in listOf(12_021L, 12_022L, 12_023L)) {
            val pool = offered(fixtureSeed)
            val cold = rank(pool, false)
            val warm = rank(pool, true, optIn = true)
            assertEquals(cold, rank(pool, false, optIn = true))
            assertEquals(10, warm.size)
            assertFalse(warm.take(3).any { sameRecording(studio, it) })
            assertTrue(warm.first() in variants)
            val extended = rank(pool, true, limit = 25, optIn = true)
            assertTrue(extended.containsAll(variants))
            assertEquals(1, extended.count { sameRecording(studio, it) })
            observe("optin_cold", fixtureSeed, cold)
            observe("optin_warm", fixtureSeed, warm)
            observe("optin_catalog_versions", fixtureSeed, extended)
            for (mode in RadioGenerator.RadioMode.entries - RadioGenerator.RadioMode.Discovery) {
                assertEquals(rank(pool, true, mode = mode), rank(pool, true, optIn = true, mode = mode))
            }
        }
    }

    @Test fun missingUncertainAndConflictingAnchorsLeaveDefaultNoveltyUntouched() = runBlocking {
        val pool = offered(12_021L)
        val conflicting = studio.copy(title = live.title)
        val noDuration = studio.copy(seconds = 0)
        val lengthMismatch = clone.copy(seconds = studio.seconds + 30)
        for (uncertain in listOf(pool - studio, pool - studio + noDuration, pool + conflicting, pool.map { if (it == clone) lengthMismatch else it })) {
            assertEquals(rank(uncertain, true), rank(uncertain, true, optIn = true))
        }
    }
}
