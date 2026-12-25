package com.wave.music

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class LikedTracksEntry(
    val savedAtMs: Long,
    val snapshots: List<String>
)

@Serializable
private data class LikedTracksEnvelope(
    val version: Int = 1,
    val entries: Map<String, LikedTracksEntry> = emptyMap()
)

/**
 * The account's liked collection, on disk, per account.
 *
 * Nothing used to survive a cold start: `TrackLikes` held the liked pages in memory only, so every
 * app open paid a page request and the liked screen paid the whole pagination — 1627 rows is about
 * 33 requests. This file is what makes the list appear filled before any request is made.
 *
 * **Why a day and not the library cache's half hour:** the other sections are edited from other
 * devices often enough to be worth re-reading every half hour. A like is a much rarer event than a
 * playlist edit, and the cost of being wrong is a stale row, not a wrong action. A day-old list is
 * cheap; thirty-three requests on every open is not. When the entry is older than that it still
 * seeds the screen — it is only not allowed to claim the collection is complete.
 */
internal class LikedTracksCache(
    private val file: File,
    /**
     * How a row becomes a line and back. The production pair is `librarySnapshot`/`libraryTrack`,
     * which use `org.json` — available on the device and not in a plain JVM test — so the pair is a
     * parameter and the cache's own rules stay testable without a Robolectric runner.
     */
    private val encode: (Track) -> String = { it.librarySnapshot() },
    private val decode: (String) -> Track = { libraryTrack(it) }
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun read(scope: String): List<Track>? = snapshots(scope)
        ?.mapNotNull { snapshot -> runCatching { decode(snapshot) }.getOrNull() }
        ?.takeIf { it.isNotEmpty() }

    fun snapshots(scope: String): List<String>? = synchronized(this) {
        entry(scope)?.snapshots?.takeIf { it.isNotEmpty() }
    }

    fun isFresh(scope: String, nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(this) {
        val entry = entry(scope) ?: return false
        nowMs - entry.savedAtMs in 0..TTL_MS
    }

    fun write(scope: String, tracks: List<Track>): Boolean = synchronized(this) {
        if (scope.isBlank() || tracks.isEmpty()) return false
        val entries = load().entries.toMutableMap()
        entries[scope] = LikedTracksEntry(
            savedAtMs = System.currentTimeMillis(),
            snapshots = tracks.map(encode)
        )
        // Newest scopes only: switching accounts should not accumulate collections forever.
        val trimmed = entries.entries
            .sortedByDescending { it.value.savedAtMs }
            .take(MAX_ENTRIES)
            .associate { it.key to it.value }
        persist(LikedTracksEnvelope(entries = trimmed))
    }

    fun clear(scope: String): Boolean = synchronized(this) {
        val entries = load().entries.toMutableMap()
        if (entries.remove(scope) == null) return false
        persist(LikedTracksEnvelope(entries = entries))
    }

    private fun entry(scope: String): LikedTracksEntry? = load().entries[scope]

    private fun load(): LikedTracksEnvelope {
        if (!file.isFile) return LikedTracksEnvelope()
        return runCatching {
            json.decodeFromString<LikedTracksEnvelope>(file.readText())
        }.getOrElse { LikedTracksEnvelope() }
    }

    private fun persist(envelope: LikedTracksEnvelope): Boolean = runCatching {
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(json.encodeToString(LikedTracksEnvelope.serializer(), envelope))
        if (file.exists()) file.delete()
        temp.renameTo(file)
    }.getOrDefault(false)

    internal companion object {
        /** A day: see the class comment for why this is not the library cache's half hour. */
        const val TTL_MS: Long = 24L * 60L * 60L * 1_000L
        private const val MAX_ENTRIES = 2
    }
}
