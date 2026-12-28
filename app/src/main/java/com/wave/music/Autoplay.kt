package com.wave.music

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withTimeoutOrNull

/** Tracks added per autoplay refill or "play similar" request. */
internal const val SIMILAR_BATCH = 8

/** Whether YouTube Music recommendations can extend the queue after this track: online playback of a YTM song, not a podcast. */
internal fun Track.canSeedSimilar(realPlayback: Boolean, offlineOnly: Boolean): Boolean =
    realPlayback && !offlineOnly && !isPodcast && id.startsWith(YTM_PREFIX)

private fun Playback.autoplaySeed(offlineOnly: Boolean): Triple<Long, String, String>? {
    if (!hasStarted || !playing || repeat != RepeatMode.Off || index != queue.lastIndex) return null
    if (!track.canSeedSimilar(realPlayback = true, offlineOnly = offlineOnly)) return null
    return Triple(queueGeneration, entryId, track.id)
}

internal suspend fun PlaybackController.keepAutoplayFilled(
    offlineOnly: StateFlow<Boolean>,
    dislikedIds: () -> Set<String> = { emptySet() },
    earlySkippedIds: () -> Set<String> = { emptySet() },
    excludedArtistKeys: () -> Set<String> = { emptySet() },
    /**
     * Called for every entry the autoplay appends, with the position the seed's response offered the
     * track at. The batch's own filter and its ordering come after that number, so `additions`' index
     * is not the rank — it is what we kept, not what the catalog proposed.
     */
    onAppended: (entryId: String, sourceRank: Int) -> Unit = { _, _ -> },
    recommendations: suspend (String) -> List<Track>
) {
    combine(playback, offlineOnly) { state, offline -> state.autoplaySeed(offline) }
        .distinctUntilChanged()
        .collectLatest { seed ->
            if (seed == null) return@collectLatest
            // Retry promptly so even a short final track has time to hand off to the next one.
            for (attempt in 1..2) {
                val recommendationsForSeed = withTimeoutOrNull(8_000) { recommendations(seed.third) }.orEmpty()
                val current = playback.value
                if (current.autoplaySeed(offlineOnly.value) != seed) return@collectLatest
                val additions = DiversityEngine.selectBatch(
                    candidates = recommendationsForSeed,
                    existingQueue = current.queue,
                    seedTrack = current.track,
                    dislikedIds = dislikedIds(),
                    earlySkippedIds = earlySkippedIds(),
                    excludedArtistKeys = excludedArtistKeys(),
                    recentHistory = current.history.asReversed(),
                    limit = SIMILAR_BATCH
                )
                if (additions.isNotEmpty()) {
                    // Revalidate immediately before appending: another response or origin change
                    // must not extend a queue that no longer ends at this seed.
                    if (playback.value.autoplaySeed(offlineOnly.value) != seed) return@collectLatest
                    // The first offer wins: a track the seed's response repeats keeps the position
                    // it was first offered at, not the position of a repeat nobody sees.
                    val sourceRanks = HashMap<String, Int>()
                    recommendationsForSeed.forEachIndexed { index, track ->
                        if (track.id !in sourceRanks) sourceRanks[track.id] = index
                    }
                    additions.forEach { track ->
                        enqueue(track)?.let { id -> onAppended(id, sourceRanks[track.id] ?: -1) }
                    }
                    return@collectLatest
                }
                if (attempt == 1) delay(1_500)
            }
        }
}
