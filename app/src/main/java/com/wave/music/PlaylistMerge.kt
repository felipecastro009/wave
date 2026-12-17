package com.wave.music

import java.io.IOException

internal object PlaylistMerge {
    enum class Decision { SAME, PUSH, PULL, CONFLICT }

    fun plan(base: List<String>, local: List<String>, remote: List<String>): Decision {
        val lc = local != base
        val rc = remote != base
        return when {
            local == remote -> Decision.SAME
            lc && !rc -> Decision.PUSH
            !lc && rc -> Decision.PULL
            else -> Decision.CONFLICT
        }
    }

    data class RemoteEntry(val videoId: String, val setVideoId: String)
    data class Move(val setVideoId: String, val beforeSetVideoId: String?)

    /**
     * Decides which side changed by comparing both sides with their last synchronized snapshots.
     * The remote and local snapshots are intentionally separate: local rows use local entry ids,
     * while remote rows use YouTube's setVideoId.
     */
    fun planRemote(
        baseLocal: List<String>,
        baseRemote: List<String>,
        local: List<String>,
        remote: List<String>
    ): Decision {
        val localChanged = local != baseLocal
        val remoteChanged = remote != baseRemote
        return when {
            !localChanged && !remoteChanged -> Decision.SAME
            localChanged && !remoteChanged -> Decision.PUSH
            !localChanged && remoteChanged -> Decision.PULL
            else -> Decision.CONFLICT
        }
    }

    /** Remote rows that have no surviving mapped local occurrence; duplicates stay independent. */
    fun removals(
        remote: List<RemoteEntry>,
        local: List<SyncLocalSnapshot>,
        mapping: Map<Long, String>
    ): List<RemoteEntry> {
        val desiredSetIds = local.mapNotNull { mapping[it.entryId] }.toSet()
        return remote.filter { it.setVideoId !in desiredSetIds }
    }

    /** Local occurrences that still need a remote add (new rows or a lost mapping). */
    fun additions(
        remote: List<RemoteEntry>,
        local: List<SyncLocalSnapshot>,
        mapping: Map<Long, String>
    ): List<SyncLocalSnapshot> {
        val liveSetIds = remote.mapTo(HashSet()) { it.setVideoId }
        return local.filter { entry ->
            val setId = mapping[entry.entryId]
            setId == null || setId !in liveSetIds
        }
    }

    /**
     * Computes MOVE_VIDEO_BEFORE actions from the current remote order to the desired order of
     * mapped setVideoIds. Unknown ids are ignored rather than guessed.
     */
    fun moves(current: List<RemoteEntry>, desiredSetVideoIds: List<String>): List<Move> {
        val working = current.toMutableList()
        val out = ArrayList<Move>()
        desiredSetVideoIds.forEachIndexed { index, setId ->
            if (working.getOrNull(index)?.setVideoId == setId) return@forEachIndexed
            val from = working.indexOfFirst { it.setVideoId == setId }
            if (from < 0) return@forEachIndexed
            val item = working.removeAt(from)
            val successor = working.getOrNull(index)?.setVideoId
            working.add(index.coerceAtMost(working.size), item)
            out += Move(setId, successor)
        }
        return out
    }
}
