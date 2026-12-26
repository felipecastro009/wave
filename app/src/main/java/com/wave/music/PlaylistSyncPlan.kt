package com.wave.music

/**
 * What one playlist sync does with the evidence it has: the two snapshots against the shared base,
 * and the choice a person made in the conflict screen, if any.
 *
 * The choice is not a hint. "Please use the account's version" is a request to import it, so it wins
 * over the comparison — including when both sides changed, which is exactly the state that produced
 * the dialog. Reading it as anything else applies the choice backwards: the account loses the tracks
 * that only it had, which is the opposite of what was asked.
 */
internal enum class PlaylistSyncAction {
    /** Nothing differs on either side; only the stored base needs refreshing. */
    NOTHING,

    /** The account wins: its playlist is imported over the local copy. */
    PULL,

    /** The local copy wins: its tracks and name are written to the account. */
    PUSH,

    /** Both sides moved and nobody chose; the screen has to ask. */
    CONFLICT
}

/** The value the conflict screen stores when it asks for the account's version. */
internal const val PLAYLIST_FORCE_REMOTE = "remote"

/** The value the conflict screen stores when it asks for the local version. */
internal const val PLAYLIST_FORCE_LOCAL = "local"

internal fun playlistSyncAction(
    force: String?,
    localChanged: Boolean,
    remoteChanged: Boolean
): PlaylistSyncAction = when {
    force == PLAYLIST_FORCE_REMOTE ->
        if (localChanged || remoteChanged) PlaylistSyncAction.PULL else PlaylistSyncAction.NOTHING
    force == PLAYLIST_FORCE_LOCAL ->
        if (localChanged || remoteChanged) PlaylistSyncAction.PUSH else PlaylistSyncAction.NOTHING
    localChanged && remoteChanged -> PlaylistSyncAction.CONFLICT
    remoteChanged -> PlaylistSyncAction.PULL
    localChanged -> PlaylistSyncAction.PUSH
    else -> PlaylistSyncAction.NOTHING
}

/**
 * Whether the two sides already hold the same playlist.
 *
 * The base is what says which side moved, and a base can be missing: the row that held it is
 * deleted the moment a sync succeeds, and a create that was written but not confirmed leaves both
 * bases empty while both sides already carry the same tracks. Reading that as "both changed" asked
 * the person to resolve a disagreement that does not exist — and the only way out was to pick a side
 * in it. Equal contents are not a conflict, whatever the base remembers.
 */
internal fun playlistContentsMatch(
    localVideoIds: List<String>,
    remoteVideoIds: List<String>,
    localName: String?,
    remoteName: String?
): Boolean {
    if (localVideoIds != remoteVideoIds) return false
    return remoteName == null || localName == null || remoteName == localName
}

/**
 * Why a retry did or did not start.
 *
 * A single boolean made every refusal read as the interrupted create — the one case where "delete
 * or unlink" is the answer — and handed that advice to a disabled sync or a playlist of another
 * account, where it describes nothing.
 */
internal enum class PlaylistRetryResult {
    /** A durable sync row is queued and will run. */
    QUEUED,

    /** There is no link to retry, so the screen has nothing to show. */
    NOTHING_TO_DO,

    /** The app was killed while creating this playlist; the account may already have it. */
    UNCERTAIN_CREATE,

    /** This account, session or preference cannot sync the playlist right now. */
    UNAVAILABLE
}

/**
 * Whether an enqueue must leave the row already in the queue alone.
 *
 * A queued choice — "use the account's version", "use mine" — outranks the automatic pass the worker
 * runs before draining, which is what stops a fresh unforced sync from asking the question again or
 * pushing after the answer was to import. It does not outrank the person: a local edit made after the
 * choice is newer than it, and preserving the choice there would delete exactly what was just added.
 */
internal fun keepsQueuedChoice(automatic: Boolean, force: String?, queuedValue: String?): Boolean =
    automatic && force == null && queuedValue != null

/**
 * What happened to a track the picker added to a playlist the sync engine owns.
 *
 * The write belongs to the engine, not to the screen: it has to happen under the same lock the
 * engine replaces playlists with, or the engine can read the new entry, apply a queued decision and
 * delete it while the sheet still reports "added".
 */
internal enum class PlaylistEntryAddition {
    ADDED,

    /** The playlist is held back after an interrupted write; nothing was queued. */
    HELD,

    /** A saved or read-only copy: the app keeps it in step, so it cannot be edited by hand. */
    READ_ONLY,

    /** No link for this playlist in this account; the caller takes the plain local path. */
    NOT_LINKED,

    /** The write itself failed. Nothing was added. */
    FAILED
}

/**
 * Whether the account changed the playlist between the read the push decision was made on and the
 * read the push is about to act on.
 *
 * Both directions matter, and watching only one is how each of them went wrong. An entry that
 * appeared in between has no local twin, so the removals computed against this read delete it —
 * some other client's addition, erased by a machine that never saw it. An entry that disappeared
 * reads as a local track that is missing from the account, so the additions put it back — undoing a
 * removal someone else made on purpose. Handing the turn back to the merge costs one pass, and the
 * merge is the only place that knows how to ask.
 */
internal fun remoteChangedSince(
    baseline: List<PlaylistMerge.RemoteEntry>,
    current: List<PlaylistMerge.RemoteEntry>
): Boolean = baseline != current
