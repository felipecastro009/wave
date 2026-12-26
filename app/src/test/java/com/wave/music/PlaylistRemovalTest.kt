package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Removing a playlist has to be able to say "nothing happened".
 *
 * Every guard here used to be a bare `return` in `SyncController`: a playlist whose sync had been
 * interrupted, or one linked to another account, made "delete" and "unlink" look like buttons that
 * did nothing at all — no change, no message, nothing to act on, and no way out but clearing the
 * app data. The decision lives in the policy, the controller performs exactly what the plan says,
 * and the screen reports it, so the matrix below is the whole contract between the three.
 */
class PlaylistRemovalTest {
    private fun link(
        ownership: String = PlaylistOwnership.OWNED,
        remoteId: String? = "PLowned",
        account: String = "account",
        syncEnabled: Boolean = true,
        lastError: String? = null
    ) = PlaylistSyncRow(
        localPlaylistId = 7,
        remotePlaylistId = remoteId,
        accountScope = account,
        ownership = ownership,
        syncEnabled = syncEnabled,
        lastError = lastError
    )

    @Test fun aPlaylistThatNeverTouchedAnAccountIsAlwaysRemovable() {
        val plan = PlaylistRemovalPolicy.delete(link = null, syncAccount = null, autoSyncEnabled = false, deleteRemote = false)
        assertEquals(PlaylistRemovalPlan.Remove(queueRemoteDelete = false), plan)
        // Signed out, sync off, remote delete asked for: without a link there is no account copy
        // to protect, so the local playlist still goes.
        assertEquals(
            PlaylistRemovalPlan.Remove(queueRemoteDelete = false),
            PlaylistRemovalPolicy.delete(link = null, syncAccount = "account", autoSyncEnabled = true, deleteRemote = true)
        )
    }

    @Test fun owningPlaylistQueuesTheAccountCopyForDeletion() {
        val plan = PlaylistRemovalPolicy.delete(link(), syncAccount = "account", autoSyncEnabled = true, deleteRemote = true)
        assertEquals(PlaylistRemovalPlan.Remove(queueRemoteDelete = true), plan)
    }

    @Test fun withoutASessionNothingIsTouched() {
        // Ownership of the link cannot be verified on a guess, so the local backing playlist stays.
        assertEquals(
            PlaylistRemovalPlan.Blocked(PlaylistRemoval.SYNC_UNAVAILABLE),
            PlaylistRemovalPolicy.delete(link(), syncAccount = null, autoSyncEnabled = false, deleteRemote = true)
        )
        assertEquals(
            PlaylistRemovalPlan.Blocked(PlaylistRemoval.SYNC_UNAVAILABLE),
            PlaylistRemovalPolicy.unlink(link(), syncAccount = null)
        )
    }

    @Test fun anotherAccountsLinkIsRefusedInBothDirections() {
        assertEquals(
            PlaylistRemovalPlan.Blocked(PlaylistRemoval.OTHER_ACCOUNT),
            PlaylistRemovalPolicy.delete(link(account = "other"), "account", true, deleteRemote = true)
        )
        assertEquals(
            PlaylistRemovalPlan.Blocked(PlaylistRemoval.OTHER_ACCOUNT),
            PlaylistRemovalPolicy.unlink(link(account = "other"), "account")
        )
    }

    @Test fun aCreateThatLandedAfterTheScreenLookedStillTakesTheAccountCopy() {
        // The screen answers `deleteRemote` from the link it rendered. A create that finishes
        // between that render and this decision turns the playlist into an account copy, and acting
        // on the old answer deleted the local rows while the copy stayed in the account.
        assertEquals(
            PlaylistRemovalPlan.Remove(queueRemoteDelete = true),
            PlaylistRemovalPolicy.delete(link(), "account", autoSyncEnabled = true, deleteRemote = false)
        )
        // And when the account copy cannot be queued for deletion, the same rule as everywhere else
        // applies: keep the local playlist and say so, rather than leave an orphan out there.
        assertEquals(
            PlaylistRemovalPlan.Blocked(PlaylistRemoval.SYNC_UNAVAILABLE),
            PlaylistRemovalPolicy.delete(link(), "account", autoSyncEnabled = false, deleteRemote = false)
        )
    }

    @Test fun aRemoteDeleteThatCannotBeQueuedKeepsTheLocalCopy() {
        // Deleting only the local copy would leave an account copy nobody can see from here.
        listOf(
            PlaylistRemovalPolicy.delete(link(ownership = PlaylistOwnership.SAVED), "account", true, deleteRemote = true),
            PlaylistRemovalPolicy.delete(link(), "account", autoSyncEnabled = false, deleteRemote = true),
            PlaylistRemovalPolicy.delete(link(remoteId = null), "account", true, deleteRemote = true),
            PlaylistRemovalPolicy.delete(link(remoteId = " "), "account", true, deleteRemote = true)
        ).forEach { assertEquals(PlaylistRemovalPlan.Blocked(PlaylistRemoval.SYNC_UNAVAILABLE), it) }
    }

    @Test fun deletingWithoutTheRemoteIsALocalRemovalInEveryOwnership() {
        // A saved copy is the account's, not one this app mirrors: deleting it here never touches
        // the account. A playlist that was never published has nothing out there at all.
        listOf(
            link(ownership = PlaylistOwnership.SAVED),
            link(ownership = PlaylistOwnership.LOCAL, remoteId = null)
        ).forEach { other ->
            assertEquals(
                PlaylistRemovalPlan.Remove(queueRemoteDelete = false),
                PlaylistRemovalPolicy.delete(other, "account", autoSyncEnabled = false, deleteRemote = false)
            )
        }
        // One this app owns and published is the exception: without the remote it cannot be queued,
        // and deleting only the local rows is what leaves a copy nobody can see from here.
        assertEquals(
            PlaylistRemovalPlan.Blocked(PlaylistRemoval.SYNC_UNAVAILABLE),
            PlaylistRemovalPolicy.delete(link(ownership = PlaylistOwnership.OWNED), "account", autoSyncEnabled = false, deleteRemote = false)
        )
    }

    @Test fun unlinkIsAllowedForThisAccountsLinkOnly() {
        assertEquals(PlaylistRemovalPlan.Unlink, PlaylistRemovalPolicy.unlink(link(), "account"))
        assertEquals(PlaylistRemovalPlan.Unlink, PlaylistRemovalPolicy.unlink(null, "account"))
    }

    @Test fun anInterruptedWriteIsNotAMergeConflict() {
        // The two marks mean different things and offer different actions: a hold is retried, a
        // conflict asks which version wins.
        assertTrue(PlaylistRemovalPolicy.isHoldMark(SYNC_RESULT_UNKNOWN))
        assertTrue(PlaylistRemovalPolicy.isHoldMark(SYNC_AUTHORIZATION_INTERRUPTED))
        assertFalse(PlaylistRemovalPolicy.isHoldMark("CONFLICT"))
        assertFalse(PlaylistRemovalPolicy.isHoldMark(null))
    }
}
