package com.wave.music

/**
 * What an explicit removal did, told to the screen instead of an empty `return`.
 *
 * Delete and unlink used to refuse in silence: every guard in `SyncController` was a bare `return`,
 * so a playlist whose sync had been interrupted, or whose link belonged to another account, looked
 * like a button that did nothing at all — no message, no change, nothing to act on. The decision now
 * happens once, in [PlaylistRemovalPolicy], and the controller performs exactly what the plan says,
 * so the screen can always say what happened.
 */
internal enum class PlaylistRemoval {
    /** Gone from the device. An account copy owned by this account is queued for deletion. */
    REMOVED,
    /** Gone from the link; the account copy stays in the account. */
    UNLINKED,
    /** Nothing was changed: the playlist is linked to another account's library. */
    OTHER_ACCOUNT,
    /** Nothing was changed: no sync session or no auto-sync to authorize the account change. */
    SYNC_UNAVAILABLE
}

internal sealed interface PlaylistRemovalPlan {
    /** Removes the local playlist; [queueRemoteDelete] also queues its account copy for deletion. */
    data class Remove(val queueRemoteDelete: Boolean) : PlaylistRemovalPlan

    /** Keeps the local playlist and drops the link, leaving the account copy where it is. */
    data object Unlink : PlaylistRemovalPlan

    /** Touches nothing. */
    data class Blocked(val outcome: PlaylistRemoval) : PlaylistRemovalPlan
}

/**
 * The single place that decides whether an explicit removal may proceed.
 *
 * It is pure on purpose: the screen has to be able to say the same thing the engine does, and the
 * matrix below is where the silent refusals lived.
 */
internal object PlaylistRemovalPolicy {
    /**
     * @param link the playlist's sync link, or null when it was never linked to an account.
     * @param syncAccount the account the current sync session belongs to, or null without one.
     * @param autoSyncEnabled whether automatic sync is on for [syncAccount].
     * @param deleteRemote whether the caller also wants the account copy deleted.
     */
    fun delete(
        link: PlaylistSyncRow?,
        syncAccount: String?,
        autoSyncEnabled: Boolean,
        deleteRemote: Boolean
    ): PlaylistRemovalPlan {
        // A playlist that never touched an account has nothing to verify and nothing to lose.
        if (link == null) return PlaylistRemovalPlan.Remove(queueRemoteDelete = false)
        // Ownership cannot be verified without a session, so neither the link nor its backing
        // playlist may be removed on a guess.
        if (syncAccount == null) return PlaylistRemovalPlan.Blocked(PlaylistRemoval.SYNC_UNAVAILABLE)
        if (link.accountScope != syncAccount) return PlaylistRemovalPlan.Blocked(PlaylistRemoval.OTHER_ACCOUNT)
        // `deleteRemote` is decided by the screen from the link it rendered. A create that lands
        // between that render and this decision turns the playlist into an account copy, and acting
        // on the old answer deletes the local rows while leaving the copy in the account — the one
        // outcome nobody can undo from here.
        val publishedSinceTheScreenLooked =
            !deleteRemote && link.ownership == PlaylistOwnership.OWNED && !link.remotePlaylistId.isNullOrBlank()
        if (!deleteRemote && !publishedSinceTheScreenLooked) return PlaylistRemovalPlan.Remove(queueRemoteDelete = false)
        // Removing the local copy alone would leave an account copy nobody can see from here.
        val canQueueRemoteDelete = autoSyncEnabled &&
            link.ownership == PlaylistOwnership.OWNED && !link.remotePlaylistId.isNullOrBlank()
        return if (canQueueRemoteDelete) PlaylistRemovalPlan.Remove(queueRemoteDelete = true)
        else PlaylistRemovalPlan.Blocked(PlaylistRemoval.SYNC_UNAVAILABLE)
    }

    fun unlink(link: PlaylistSyncRow?, syncAccount: String?): PlaylistRemovalPlan {
        if (link == null) return PlaylistRemovalPlan.Unlink
        if (syncAccount == null) return PlaylistRemovalPlan.Blocked(PlaylistRemoval.SYNC_UNAVAILABLE)
        if (link.accountScope != syncAccount) return PlaylistRemovalPlan.Blocked(PlaylistRemoval.OTHER_ACCOUNT)
        return PlaylistRemovalPlan.Unlink
    }

    /** True when the mark on a link is an interrupted write rather than a real merge conflict. */
    fun isHoldMark(mark: String?): Boolean =
        mark == SYNC_RESULT_UNKNOWN || mark == SYNC_AUTHORIZATION_INTERRUPTED
}
