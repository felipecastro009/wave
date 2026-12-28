package com.wave.music

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One generated track together with where it came from.
 *
 * [sourceRank] is the position the track had in the response of its own seed, read before the merge,
 * the score and the diversity pass. The seed is not kept; a track offered by two seeds keeps the
 * best rank, which is the claim the catalog is strongest on. See [EntryOrigin].
 */
internal data class SourcedTrack(val track: Track, val sourceRank: Int, val strategyId: String)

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
    ): List<SourcedTrack> = coroutineScope {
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
                    val artistKey = DiversityEngine.artistIdentity(candidate)
                    if (excludedArtistKeys.isEmpty() || artistKey !in excludedArtistKeys) {
                        interleaved.add(candidate)
                    }
                }
            }
        }

        val discoveryRatio = discoveryRatioFor(mode)

        // Read here, off the provider's own order: after the interleave a track's index is our
        // merge's, and after the score it is ours again. Measuring the catalog by our own ruler is
        // the mistake the benchmark record already warned about once.
        val sourceRanks = HashMap<String, Int>()
        perSeedCandidates.forEach { pool ->
            pool.forEachIndexed { index, candidate ->
                val known = sourceRanks[candidate.id]
                if (known == null || index < known) sourceRanks[candidate.id] = index
            }
        }

        val strategyId = PlayStrategy.radio(mode)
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
        ).map { track -> SourcedTrack(track, sourceRanks[track.id] ?: -1, strategyId) }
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
