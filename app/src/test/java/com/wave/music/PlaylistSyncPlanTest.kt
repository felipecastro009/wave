package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private fun entries(vararg ids: String) = ids.map { PlaylistMerge.RemoteEntry(it, "set-$it") }

    @Test
    fun anEntryThatAppearedAfterTheDecisionStopsThePush() {
        // Someone else added D between the decision and the removals; deleting it would erase work
        // this app never saw.
        assertTrue(remoteChangedSince(entries("a", "b"), entries("a", "b", "d")))
    }

    @Test
    fun aRemovalBySomeoneElseAlsoStopsThePush() {
        // The other direction, and the one that was wrong: a removal reads as a local track the
        // account is missing, so the push puts it back and silently undoes the removal. This used
        // to be asserted as safe, with a comment saying the merge would import it — the push does
        // not go through the merge.
        assertTrue(remoteChangedSince(entries("a", "b"), entries("a")))
    }

    @Test
    fun aDifferentOrderAlsoStopsThePush() {
        assertTrue(remoteChangedSince(entries("a", "b"), entries("b", "a")))
    }

    @Test
    fun theSameEntriesDoNotStopThePush() {
        assertFalse(remoteChangedSince(entries("a", "b"), entries("a", "b")))
        assertFalse(remoteChangedSince(emptyList(), emptyList()))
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

    @Test
    fun theSameTracksAndTheSameNameHaveNothingToMerge() {
        // The state that followed an unconfirmed create: the base was never written, so both sides
        // read as changed while carrying the very same track.
        assertTrue(playlistContentsMatch(listOf("a", "b"), listOf("a", "b"), "Mix", "Mix"))
    }

    @Test
    fun anUnknownAccountTitleStillCountsAsTheSamePlaylist() {
        // A page without a header says nothing about the name; it does not disagree with it.
        assertTrue(playlistContentsMatch(listOf("a"), listOf("a"), "Mix", null))
    }

    @Test
    fun aDifferentOrderIsADifference() {
        // Order is part of the playlist, and the push exists to apply it.
        assertFalse(playlistContentsMatch(listOf("a", "b"), listOf("b", "a"), "Mix", "Mix"))
    }

    @Test
    fun aDifferentNameIsADifference() {
        assertFalse(playlistContentsMatch(listOf("a"), listOf("a"), "Mix", "Mix 2"))
        assertFalse(playlistContentsMatch(listOf("a"), listOf("a"), "Mix", "Mix "))
    }

    @Test
    fun aDifferentSetOfTracksIsADifference() {
        assertFalse(playlistContentsMatch(listOf("a", "b"), listOf("a"), "Mix", "Mix"))
        assertFalse(playlistContentsMatch(emptyList(), listOf("a"), "Mix", "Mix"))
    }

    private val account = listOf("a" to "s1", "b" to "s2")

    @Test
    fun aDecisionRemembersTheAccountItWasMadeAbout() {
        assertEquals(PlaylistChoice("local", account), decodeChoice(encodeChoice("local", account)))
        assertEquals(PlaylistChoice("remote", emptyList()), decodeChoice(encodeChoice("remote", emptyList())))
    }

    @Test
    fun aDecisionIsStaleWhenTheAccountMoved() {
        val choice = decodeChoice(encodeChoice("local", account))!!
        assertFalse(choice.isStale(account))
        // The track someone else added while the app was not looking. Applying "use my version" to
        // this account is what deletes it.
        assertTrue(choice.isStale(account + ("c" to "s3")))
        assertTrue(choice.isStale(listOf("a" to "s1")))
    }

    @Test
    fun aDecisionWithNoRecordedAccountApplies() {
        // Rows written by a build that did not record a reference still work on the attempt that
        // follows; they are consumed if that attempt fails.
        val choice = decodeChoice(encodeChoice("local", null))!!
        assertNull(choice.reference)
        assertFalse(choice.isStale(account))
    }

    @Test
    fun aMalformedDecisionIsNoDecision() {
        // Never guess: an unreadable row sends the playlist back to the merge, which asks.
        assertNull(decodeChoice("both"))
        assertNull(decodeChoice(""))
        assertNull(decodeChoice("local\u001Fa:"))
        assertNull(decodeChoice("local\u001Fa:s1,garbage"))
    }

    @Test
    fun theSeparatorKeepsIdsThatLookLikeOurPunctuation() {
        val odd = listOf("a:b" to "s1,s2")
        assertEquals("local\u001Fa:b:s1,s2", encodeChoice("local", odd))
    }

    @Test
    fun everyLocalEditGoesThroughTheEngineLock() {
        // Add, multi-select, undo, remove and reorder were each fixed one at a time, and each time
        // the next one still wrote first and told the engine after. This keeps them on one path.
        val model = MainSource.read("MusicModel.kt")
        listOf(
            "viewModelScope.launch { localEdit(playlistId) { library.reorderEntries(playlistId, ordered) } }",
            "viewModelScope.launch { localEdit(playlistId) { library.removeEntry(playlistId, entryId) } }",
            "viewModelScope.launch { localEdit(entry.playlistId) { library.restoreEntry(entry) } }",
            "viewModelScope.launch { addToLinkedPlaylist(id, track) }"
        ).forEach { call -> assertTrue("faltando: $call", model.contains(call)) }
        val controller = MainSource.read("SyncController.kt")
        assertTrue(controller.contains("suspend fun mutateLinkedPlaylist("))
        assertTrue(controller.contains("dao.cancelChosenPlaylistSync(localPlaylistId)"))
    }
}
