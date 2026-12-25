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
