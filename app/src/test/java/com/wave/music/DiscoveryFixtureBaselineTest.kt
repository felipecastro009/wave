package com.wave.music

import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryFixtureBaselineTest {
    private val seedNumber = 12_012L
    private val nowMs = 1_750_000_000_000L
    private fun item(id: String, title: String, credit: String): Track =
        Track(YTM_PREFIX + id, title, Record("fixture-album-$id", "Fixture", credit, "", ArtKey.Night),
            200, listOf(credit))
    private val seed = item("fixture-seed", "Fixture Seed", "Artist 0")
    private val seed2 = item("fixture-seed-b", "Fixture Seed Two", "Artist 1")
    private val rejected = setOf(YTM_PREFIX + "fixture-disliked", YTM_PREFIX + "fixture-skipped")
    private val pool = (0..39).map { i ->
        item("fixture-$i", "Synthetic song $i", "Artist ${i % 8}")
    }.shuffled(Random(seedNumber)) + listOf(
        item("fixture-duplicate", "Synthetic song 6 (feat. Credit)", "Artist 6"),
        item("fixture-disliked", "Fixture disliked", "Artist A"),
        item("fixture-skipped", "Fixture skipped", "Artist B"),
        item("fixture-karaoke", "Fixture track (Karaoke Version)", "Artist C"),
        item("fixture-podcast", "Fixture podcast", "Artist D").copy(isPodcast = true),
        item("fixture-unavailable", "Fixture unavailable", "Artist E").copy(available = false)
    )

    private fun verify(out: List<Track>, max: Int) {
        assertTrue(out.size <= max)
        assertEquals(out.size, out.map(DiversityEngine::canonicalTrackKey).toSet().size)
        assertFalse(out.any { it.id in rejected || !it.available || it.isPodcast || DiversityEngine.isLowValueVariant(it.title) })
        assertFalse(out.any { it.id == seed.id || it.id == seed2.id })
    }

    private fun metrics(scenario: String, mode: String, picked: List<Track>, fakeCalls: Int, fixtureSeed: Long = seedNumber) {
        val artists = picked.map(DiversityEngine::primaryArtistKey)
        val localRepeats = artists.indices.count { i ->
            artists[i].isNotBlank() && artists[i] in artists.subList((i - 4).coerceAtLeast(0), i)
        }
        val order = MessageDigest.getInstance("SHA-256").digest(picked.joinToString("|") { it.id }.toByteArray())
            .joinToString("") { "%02x".format(it) }
        println("discovery-baseline seed=$fixtureSeed case=$scenario mode=$mode size=${picked.size} artists=${artists.toSet().size} nearRepeats=$localRepeats fakeCatalogCalls=$fakeCalls externalCalls=0 orderHash=$order")
    }

    @Test fun queueBaselineHandlesDiversePoolAndExhaustionWithoutPadding() {
        val picked = DiversityEngine.selectBatch(pool, listOf(seed, seed2), dislikedIds = setOf(YTM_PREFIX + "fixture-disliked"),
            earlySkippedIds = setOf(YTM_PREFIX + "fixture-skipped"), limit = SIMILAR_BATCH)
        verify(picked, SIMILAR_BATCH)
        assertEquals(SIMILAR_BATCH, picked.size)
        metrics("cold_history", "queue", picked, 0)
        val scarce = pool.filter { it.id in rejected }
        val exhausted = DiversityEngine.selectBatch(scarce, listOf(seed, seed2), dislikedIds = rejected, limit = SIMILAR_BATCH)
        assertTrue(exhausted.isEmpty())
        metrics("exhausted", "queue", exhausted, 0)
    }

    @Test fun radioModesReuseTheSamePoolsAndObserveColdOrSyntheticHistoryWithoutExternalCalls() = runBlocking {
        val calls = AtomicInteger()
        val fake = object : CatalogRepository by Catalog {
            override suspend fun recommendations(trackId: String): List<Track> {
                calls.incrementAndGet()
                return if (trackId == seed.id) pool else pool.asReversed()
            }
        }
        val syntheticPlay = PlayEventRow(trackId = pool[0].id, artistKey = DiversityEngine.primaryArtistKey(pool[0]),
            startedAtMs = nowMs - 86_400_000L, playedMs = 180_000L, durationMs = 200_000L, completionRatio = .9f,
            skippedEarly = false, repeated = false, hourBucket = 6, sourceType = "fixture")
        for ((label, history) in listOf("cold_history" to emptyList(), "synthetic_history" to listOf(syntheticPlay))) {
            val insight = UserTasteProfile.compute(history, nowMs = nowMs)
            for (mode in RadioGenerator.RadioMode.entries) {
                calls.set(0)
                val picked = RadioGenerator.generate(listOf(seed, seed2), mode, fake, insight,
                    dislikedIds = setOf(YTM_PREFIX + "fixture-disliked"), earlySkippedIds = setOf(YTM_PREFIX + "fixture-skipped"))
                    .map(SourcedTrack::track)
                verify(picked, 25)
                assertEquals(25, picked.size)
                assertEquals(2, calls.get())
                metrics(label, mode.name, picked, calls.get())
            }
        }
    }

    @Test fun radioResolutionBudgetAndExhaustionStayObservableWithPartialFakeProviders() = runBlocking {
        val extra = (0..4).map { item("fixture-extra-seed-$it", "Extra seed $it", "Seed artist $it") }
        val seeds = listOf(seed, seed, seed2) + extra
        val allowedProviderIds = (listOf(seed, seed2) + extra).take(5).map(Track::id).toSet()
        val excluded = pool.first()
        val candidates = (0..4).map { item("fixture-short-$it", "Short song $it", "Short artist $it") }
        val insights = UserTasteProfile.compute(emptyList(), nowMs = nowMs)
        val dropList = pool.filter { it.id in rejected || !it.available || it.isPodcast }
        val allowedResultIds = candidates.map(Track::id).toSet()
        for ((fixtureSeed, scarce) in listOf(12_013L to false, 12_014L to true)) {
            val available = if (scarce) emptyList() else candidates.shuffled(Random(fixtureSeed))
            val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
            val fake = object : CatalogRepository by Catalog {
                override suspend fun recommendations(trackId: String): List<Track> {
                    calls += trackId
                    return when (trackId) {
                        seed.id -> available.take(3) + listOf(excluded) + dropList
                        seed2.id -> throw IllegalStateException("synthetic unavailable provider")
                        extra[0].id -> available.drop(2) + listOf(excluded)
                        else -> dropList
                    }
                }
            }
            for (mode in RadioGenerator.RadioMode.entries) {
                calls.clear()
                val picked = RadioGenerator.generate(seeds, mode, fake, insights, existingQueue = listOf(excluded),
                    dislikedIds = setOf(YTM_PREFIX + "fixture-disliked"), earlySkippedIds = setOf(YTM_PREFIX + "fixture-skipped"))
                    .map(SourcedTrack::track)
                val case = if (scarce) "provider_failure_exhausted" else "provider_failure_sparse"
                verify(picked, 25)
                assertEquals(allowedProviderIds, calls.toSet())
                assertEquals(5, calls.size)
                assertFalse(picked.any { it.id == excluded.id })
                assertEquals(if (scarce) emptySet() else allowedResultIds, picked.map(Track::id).toSet())
                metrics(case, mode.name, picked, calls.size, fixtureSeed)
            }
        }
    }
}
