package com.wave.music

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Multi-seed, adaptive radio generator built on top of YouTube Music's watch/related graph,
 * [UserTasteProfile] affinity scoring, and [DiversityEngine] cooldown/deduplication.
 */
internal object RadioGenerator {

    enum class RadioMode {
        TrackSeed,
        MultiSeed,
        Favorites,
        Discovery
    }

    suspend fun generate(
        seeds: List<Track>,
        mode: RadioMode,
        youtube: CatalogRepository,
        insights: ListeningInsightsSnapshot,
        existingQueue: List<Track> = emptyList(),
        dislikedIds: Set<String> = emptySet(),
        earlySkippedIds: Set<String> = emptySet(),
        limit: Int = 25,
        recordingNoveltyOptIn: Boolean = false
    ): List<Track> = coroutineScope {
        val validSeeds = seeds.filter { it.available && !it.isPodcast && it.id.startsWith(YTM_PREFIX) }
            .distinctBy(Track::id).take(5)
        if (validSeeds.isEmpty()) return@coroutineScope emptyList()

        val perSeedCandidates: List<List<Track>> = validSeeds.map { seed ->
            async {
                withTimeoutOrNull(6_500L) {
                    runCatching { youtube.recommendations(seed.id) }.getOrDefault(emptyList())
                }.orEmpty()
            }
        }.awaitAll()

        // Interleave pools across seeds so no single seed dominates the candidate list.
        val interleaved = ArrayList<Track>()
        val maxLen = perSeedCandidates.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (pool in perSeedCandidates) {
                pool.getOrNull(i)?.let(interleaved::add)
            }
        }

        val discoveryRatio = when (mode) {
            RadioMode.Favorites -> 0.20f
            RadioMode.TrackSeed -> 0.45f
            RadioMode.MultiSeed -> 0.55f
            RadioMode.Discovery -> 0.85f
        }

        UserTasteProfile.rankCandidates(
            candidates = interleaved,
            insights = insights,
            existingQueue = existingQueue + validSeeds,
            dislikedIds = dislikedIds,
            earlySkippedIds = earlySkippedIds,
            discoveryRatio = discoveryRatio,
            limit = limit,
            confirmedRecordingNovelty = recordingNoveltyOptIn && (BuildConfig.RC_PRIVATE || (BuildConfig.DEBUG && BuildConfig.QA_AUDIT)) &&
                mode == RadioMode.Discovery
        )
    }
}
