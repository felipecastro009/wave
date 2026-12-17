package com.wave.music

/**
 * Merges up to [maxPages] Home continuation pages for one refresh cycle.
 *
 * The cursor is marked seen before it is fetched, so a self-reference (A -> A) cannot issue the
 * same request twice. A terminal or missing page stops the loop; an empty intermediate page with
 * a new cursor is allowed to advance to the next valid page. Each merged page is published
 * through [onMerged] immediately so the visible Home does not wait for two pages at once.
 */
internal suspend fun mergeHomeContinuations(
    initial: RemoteHomeFeed,
    maxPages: Int,
    fetch: suspend (String) -> RemoteHomeFeed?,
    onMerged: suspend (RemoteHomeFeed) -> Unit = {}
): RemoteHomeFeed {
    var merged = initial
    val seen = HashSet<String>()
    var pages = 0
    var cursor = initial.continuation
    while (pages < maxPages && cursor != null && seen.add(cursor)) {
        pages++
        val page = fetch(cursor) ?: break
        if (page.shelves.isEmpty() && page.continuation == null) break
        merged = merged.mergeWith(page)
        onMerged(merged)
        cursor = page.continuation
    }
    return merged
}
