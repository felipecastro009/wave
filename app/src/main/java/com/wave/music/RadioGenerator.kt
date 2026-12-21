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
        excludedArtistKeys: Set<String> = emptySet(),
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
                pool.getOrNull(i)?.let { candidate ->
                    val artistKey = candidate.artistLabel.trim().lowercase(java.util.Locale.ROOT)
                    if (excludedArtistKeys.isEmpty() || artistKey !in excludedArtistKeys) {
                        interleaved.add(candidate)
                    }
                }
            }
        }

        val discoveryRatio = discoveryRatioFor(mode)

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

    internal fun discoveryRatioFor(mode: RadioMode): Float = when (mode) {
        RadioMode.Favorites -> 0.20f
        RadioMode.TrackSeed -> 0.45f
        RadioMode.MultiSeed -> 0.55f
        RadioMode.Discovery -> 0.85f
    }

    internal fun eligibleSeeds(candidates: List<Track>, limit: Int = 5): List<Track> =
        candidates.filter { it.available && !it.isPodcast && it.id.startsWith(YTM_PREFIX) }
            .distinctBy(Track::id)
            .take(limit)
}
