package com.wave.music

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale

internal data class DiscoveryQuery(
    val raw: String,
    val matchQuery: TrackMatchingEngine.MatchQuery
)

/**
 * Parses, deduplicates and resolves AI discovery queries in a small bounded fan-out.
 * Identical query text is resolved once; output order follows the first occurrence and final
 * tracks are unique by id. The resolver owns its network error handling.
 */
internal suspend fun resolveAiDiscoveryQueries(
    queries: List<String>,
    concurrency: Int = 2,
    resolve: suspend (DiscoveryQuery) -> Track?
): List<Track> = coroutineScope {
    val unique = queries.mapNotNull { raw ->
        val clean = raw.trim()
        if (clean.isBlank()) return@mapNotNull null
        val parts = clean.split(" - ", limit = 2)
        val query = if (parts.size == 2) {
            TrackMatchingEngine.MatchQuery(title = parts[1], artist = parts[0])
        } else {
            TrackMatchingEngine.MatchQuery(title = clean, artist = "")
        }
        DiscoveryQuery(clean, query)
    }.distinctBy { it.raw.lowercase(Locale.ROOT) }.take(8)
    if (unique.isEmpty()) return@coroutineScope emptyList()
    val gate = Semaphore(concurrency.coerceAtLeast(1))
    unique.map { query ->
        async { gate.withPermit { resolve(query) } }
    }.awaitAll().filterNotNull().distinctBy(Track::id)
}
