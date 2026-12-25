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
        listOf(
            link(ownership = PlaylistOwnership.OWNED),
            link(ownership = PlaylistOwnership.SAVED),
            link(ownership = PlaylistOwnership.LOCAL, remoteId = null)
        ).forEach { owned ->
            assertEquals(
                PlaylistRemovalPlan.Remove(queueRemoteDelete = false),
                PlaylistRemovalPolicy.delete(owned, "account", autoSyncEnabled = false, deleteRemote = false)
            )
        }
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
