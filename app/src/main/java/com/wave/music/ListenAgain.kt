package com.wave.music

/**
 * Builds the Home "Voltar a ouvir" selection without inventing remote timestamps.
 *
 * Local rows arrive in descending `playedAt` order; account rows have no trustworthy timestamp and
 * fill only the remaining slots in the order returned by the provider. Both sources are deduplicated
 * by the shared recording identity before the final limit is applied, so a truncated source never
 * makes room for a duplicate and distinct versions stay distinct.
 */
internal fun buildListenAgain(
    localHistory: List<Track>,
    remoteHistory: List<Track>,
    limit: Int = 5
): List<Track> {
    if (limit <= 0) return emptyList()
    val identity = RecordingIdentitySet()
    val result = ArrayList<Track>(limit)
    fun add(source: List<Track>) {
        for (track in source) {
            if (result.size >= limit) return
            if (!track.available || track.isPodcast || track.id.isBlank() || track.title.isBlank()) continue
            if (identity.add(track)) result += track
        }
    }
    add(localHistory)
    add(remoteHistory)
    return result
}
