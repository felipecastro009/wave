package com.wave.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.math.min

/**
 * Pure circuit breaker for destructive remote-to-local library updates. The local library is the
 * user's data; an empty, truncated, or partially paginated remote answer must not erase it.
 */
internal object SyncAntiWipeGuard {
    fun shouldAllowRemoval(
        localCount: Int,
        remoteCount: Int,
        removedCount: Int,
        authoritative: Boolean = false,
        sessionVerified: Boolean = true
    ): Boolean {
        if (removedCount <= 0) return true
        if (authoritative && sessionVerified) return true
        if (remoteCount <= 0) return false
        if (localCount >= 8 && removedCount >= 5 && removedCount * 10 >= localCount * 6) return false
        if (localCount >= 4 && removedCount >= 3 && removedCount * 10 >= localCount * 7) return false
        return true
    }

    fun shouldAllowPlaylistReplacement(
        localCount: Int,
        remoteCount: Int,
        authoritative: Boolean = false,
        sessionVerified: Boolean = true
    ): Boolean {
        if (localCount <= 0) return true
        if (authoritative && sessionVerified) return true
        if (remoteCount <= 0) return false
        return !(localCount >= 10 && remoteCount * 10 <= localCount * 3)
    }
}

/**
 * Eligibility for the optional YouTube Music history write. Time is monotonic playing time.
 *
 * A track whose metadata carries no duration — the ordinary shape of a home or search card — used
 * to be refused outright, so those plays never reached the account no matter how long they played.
 * What decides now is what was heard: half a minute is a play, the same threshold a known long
 * track gets, and a known duration still closes the verdict earlier for short ones.
 */
internal object SyncHistoryPolicy {
    private const val UNKNOWN_DURATION_THRESHOLD_MS = 30_000L

    fun eligible(outcome: ListeningSessionOutcome, syncEnabled: Boolean): Boolean {
        if (!syncEnabled) return false
        if (outcome.privateSession || !outcome.recordHistory) return false
        // The account's history is about what this account played, and the track decides that, not
        // the source that happened to deliver the audio. A download, a paid source that served the
        // same track and an https stream nobody attributed are all that track playing; only a file
        // the person imported is a different recording. The rule lives here, on a fact the tracker
        // accumulated second by second, instead of on the player's provider at the moment of a load.
        if (outcome.audioFromLocalFile) return false
        val track = outcome.track
        if (track.isPodcast || !track.id.startsWith(YTM_PREFIX)) return false
        // A known duration under half a minute is a clip, and a clip is never worth a history write.
        if (track.seconds in 1..29) return false
        val knownDurationMs = outcome.durationMs.takeIf { it > 0L }
            ?: (track.seconds * 1_000L).takeIf { it > 0L }
        val threshold = knownDurationMs
            ?.let { min(30_000L, it / 2L).coerceAtLeast(1_000L) }
            ?: UNKNOWN_DURATION_THRESHOLD_MS
        return outcome.playedMs >= threshold
    }
}

internal object SyncBackoff {
    const val BASE_MS = 5_000L
    const val CAP_MS = 60 * 60 * 1_000L

    fun delayMs(attempt: Int, retryAfterMs: Long? = null): Long {
        val exponent = attempt.coerceIn(0, 10)
        val exponential = BASE_MS shl exponent
        return maxOf(retryAfterMs ?: 0L, exponential).coerceAtMost(CAP_MS)
    }
}

internal object SyncSnapshots {
    fun encodeLocal(entries: List<LocalPlaylistEntry>): String = encodeLocalPairs(
        entries.map { entry ->
            val track = libraryTrack(entry.snapshot)
            SyncLocalSnapshot(entry.id, track.id.removePrefix(YTM_PREFIX), entry.position)
        }
    )

    fun decodeLocal(raw: String): List<SyncLocalSnapshot> = runCatching {
        val arr = Json.parseToJsonElement(raw).jsonArray
        arr.mapIndexed { index, el ->
            val o = el.jsonObject
            SyncLocalSnapshot(
                o.getValue("entryId").jsonPrimitive.long,
                o.getValue("videoId").jsonPrimitive.content,
                o["position"]?.jsonPrimitive?.int ?: index
            )
        }
    }.getOrDefault(emptyList())

    fun encodeLocalPairs(entries: List<SyncLocalSnapshot>): String = buildJsonArray {
        entries.forEachIndexed { index, entry ->
            add(buildJsonObject {
                put("entryId", entry.entryId)
                put("videoId", entry.videoId)
                put("position", entry.position ?: index)
            })
        }
    }.toString()

    fun encodeRemote(entries: List<PlaylistMerge.RemoteEntry>): String = buildJsonArray {
        entries.forEachIndexed { index, entry ->
            add(buildJsonObject {
                put("videoId", entry.videoId)
                put("setVideoId", entry.setVideoId)
                put("position", index)
            })
        }
    }.toString()

    fun decodeRemote(raw: String): List<PlaylistMerge.RemoteEntry> = runCatching {
        Json.parseToJsonElement(raw).jsonArray.map { el ->
            val o = el.jsonObject
            PlaylistMerge.RemoteEntry(
                o.getValue("videoId").jsonPrimitive.content,
                o.getValue("setVideoId").jsonPrimitive.content
            )
        }
    }.getOrDefault(emptyList())
}

internal data class SyncLocalSnapshot(val entryId: Long, val videoId: String, val position: Int? = null)
