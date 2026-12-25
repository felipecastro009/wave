package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The conflict screen asks one question and gets one answer: which version wins.
 *
 * Answering "the account's" used to fall through the comparison and land in the push, so the local
 * copy was written over the account — the exact opposite of the choice, and it cost the account the
 * tracks only it had. This is the matrix that keeps that from happening again: an explicit choice is
 * never re-decided by the diff.
 */
class PlaylistSyncPlanTest {
    @Test
    fun choosingTheAccountImportsItEvenWhenBothSidesChanged() {
        // The state that produced the dialog in the first place.
        assertEquals(
            PlaylistSyncAction.PULL,
            playlistSyncAction(PLAYLIST_FORCE_REMOTE, localChanged = true, remoteChanged = true)
        )
    }

    @Test
    fun choosingTheAccountImportsItWhenOnlyTheLocalCopyChanged() {
        assertEquals(
            PlaylistSyncAction.PULL,
            playlistSyncAction(PLAYLIST_FORCE_REMOTE, localChanged = true, remoteChanged = false)
        )
    }

    @Test
    fun choosingTheAccountImportsItWhenOnlyTheAccountChanged() {
        assertEquals(
            PlaylistSyncAction.PULL,
            playlistSyncAction(PLAYLIST_FORCE_REMOTE, localChanged = false, remoteChanged = true)
        )
    }

    @Test
    fun choosingTheAccountWithNothingChangedOnlyRefreshesTheBase() {
        assertEquals(
            PlaylistSyncAction.NOTHING,
            playlistSyncAction(PLAYLIST_FORCE_REMOTE, localChanged = false, remoteChanged = false)
        )
    }

    @Test
    fun choosingTheLocalCopyPushesWhenOnlyTheLocalCopyChanged() {
        assertEquals(
            PlaylistSyncAction.PUSH,
            playlistSyncAction(PLAYLIST_FORCE_LOCAL, localChanged = true, remoteChanged = false)
        )
    }

    @Test
    fun choosingTheLocalCopyPushesWhenOnlyTheAccountChanged() {
        assertEquals(
            PlaylistSyncAction.PUSH,
            playlistSyncAction(PLAYLIST_FORCE_LOCAL, localChanged = false, remoteChanged = true)
        )
    }

    @Test
    fun choosingTheLocalCopyWithNothingChangedOnlyRefreshesTheBase() {
        assertEquals(
            PlaylistSyncAction.NOTHING,
            playlistSyncAction(PLAYLIST_FORCE_LOCAL, localChanged = false, remoteChanged = false)
        )
    }

    @Test
    fun choosingTheLocalCopyPushesEvenWhenBothSidesChanged() {
        assertEquals(
            PlaylistSyncAction.PUSH,
            playlistSyncAction(PLAYLIST_FORCE_LOCAL, localChanged = true, remoteChanged = true)
        )
    }

    @Test
    fun theAutomaticPassLeavesAQueuedChoiceAlone() {
        assertTrue(keepsQueuedChoice(automatic = true, force = null, queuedValue = "remote"))
    }

    @Test
    fun aLocalEditReplacesTheChoiceMadeBeforeIt() {
        // The regression: an old "use the account's version" must not delete the track added after it.
        assertFalse(keepsQueuedChoice(automatic = false, force = null, queuedValue = "remote"))
    }

    @Test
    fun anExplicitlyForcedSyncIsNeverBlockedByTheQueue() {
        assertFalse(keepsQueuedChoice(automatic = true, force = "local", queuedValue = "remote"))
        assertFalse(keepsQueuedChoice(automatic = true, force = null, queuedValue = null))
    }

    @Test
    fun withoutAChoiceBothSidesChangingAsksThePerson() {
        assertEquals(
            PlaylistSyncAction.CONFLICT,
            playlistSyncAction(null, localChanged = true, remoteChanged = true)
        )
    }

    @Test
    fun anEntryThatAppearedAfterTheDecisionStopsThePush() {
        // Someone else added D between the decision and the removals; deleting it would erase work
        // this app never saw.
        assertTrue(accountGainedEntries(listOf("a", "b"), listOf("a", "b", "d")))
    }

    @Test
    fun aRemovalBySomeoneElseDoesNotStopThePush() {
        // The other direction is already handled by the merge: fewer remote entries reads as a
        // change and is imported, not deleted.
        assertFalse(accountGainedEntries(listOf("a", "b"), listOf("a")))
        assertFalse(accountGainedEntries(listOf("a", "b"), listOf("b", "a")))
    }

    @Test
    fun withoutAChoiceOnlyTheAccountChangingIsImported() {
        assertEquals(
            PlaylistSyncAction.PULL,
            playlistSyncAction(null, localChanged = false, remoteChanged = true)
        )
    }

    @Test
    fun withoutAChoiceOnlyTheLocalCopyChangingIsPushed() {
        assertEquals(
            PlaylistSyncAction.PUSH,
            playlistSyncAction(null, localChanged = true, remoteChanged = false)
        )
    }

    @Test
    fun withoutAChoiceAndNothingChangedOnlyTheBaseIsRefreshed() {
        assertEquals(
            PlaylistSyncAction.NOTHING,
            playlistSyncAction(null, localChanged = false, remoteChanged = false)
        )
    }
}
