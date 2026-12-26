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
    fun aRemovalMadeWhileOurRemovalWasInFlightIsNotOursToUndo() {
        // The review's sequence: the account held [A, B], ours and another client's. The app removes
        // B, and in the same window the other client removes A. The re-read is [], and `additions`
        // read A as a track of ours the account is missing — so the push put it back, undoing a
        // removal nobody asked it to touch. Our own removal is the only change allowed here.
        assertTrue(
            "a remoção alheia precisa parar o push",
            accountMovedBeyondOurWrite(
                expectedSetIds = setOf("set-a"),
                actualSetIds = emptySet(),
                actualTitle = "Mix",
                baselineTitle = "Mix"
            )
        )
    }

    @Test
    fun ourOwnRemovalIsTheOnlyChangeAllowed() {
        assertFalse(
            accountMovedBeyondOurWrite(
                expectedSetIds = setOf("set-a"),
                actualSetIds = setOf("set-a"),
                actualTitle = "Mix",
                baselineTitle = "Mix"
            )
        )
    }

    @Test
    fun aRenameBySomeoneElseStopsThePush() {
        // A push that only meant to add a track used to overwrite the new name with the old one.
        assertTrue(
            accountMovedBeyondOurWrite(setOf("set-a"), setOf("set-a"), actualTitle = "Festa", baselineTitle = "Mix")
        )
        // A page with no header says nothing about the name and cannot read as agreement either.
        assertFalse(
            accountMovedBeyondOurWrite(setOf("set-a"), setOf("set-a"), actualTitle = null, baselineTitle = "Mix")
        )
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

    private val account = ChoiceReference("Mix", listOf("a" to "s1", "b" to "s2"))
    private val accountRows = account.entries

    @Test
    fun aDecisionRemembersTheAccountItWasMadeAbout() {
        assertEquals(PlaylistChoice("local", account), decodeChoice(encodeChoice("local", account)))
        assertEquals(
            PlaylistChoice("remote", ChoiceReference(null, emptyList())),
            decodeChoice(encodeChoice("remote", ChoiceReference(null, emptyList())))
        )
    }

    @Test
    fun aDecisionIsStaleWhenTheAccountMoved() {
        val choice = decodeChoice(encodeChoice("local", account))!!
        assertFalse(choice.isStale("Mix", accountRows))
        // The track someone else added while the app was not looking. Applying "use my version" to
        // this account is what deletes it.
        assertTrue(choice.isStale("Mix", accountRows + ("c" to "s3")))
        assertTrue(choice.isStale("Mix", listOf("a" to "s1")))
        // A rename is a change too, and the push would otherwise write the old name back.
        assertTrue(choice.isStale("Mix 2", accountRows))
        // An account page without a header says nothing about the name, so it is not a change.
        assertFalse(choice.isStale(null, accountRows))
    }

    @Test
    fun aDecisionWithNoRecordedAccountIsStale() {
        // This is the case that deleted tracks: the read that would have recorded the reference
        // failed, the choice was stored bare, and "unknown" was read as "unchanged" forever.
        val choice = decodeChoice(encodeChoice("local", null))!!
        assertNull(choice.reference)
        assertTrue(choice.isStale("Mix", accountRows))
        assertTrue(choice.isStale(null, emptyList()))
    }

    @Test
    fun aMalformedDecisionIsNoDecision() {
        // Never guess: an unreadable row sends the playlist back to the merge, which asks.
        assertNull(decodeChoice("both"))
        assertNull(decodeChoice(""))
        assertNull(decodeChoice("local\u001Fa:"))
        assertNull(decodeChoice("local\u001Fa:s1,garbage"))
        assertNull(decodeChoice("local\u001FMix\u001Fa:s1\u001Fextra"))
        assertNull(decodeChoice("local\u001FMix\u001F: s1"))
    }

    @Test
    fun anOccurrenceIdThatBreaksTheFormatDropsTheReference() {
        // Encoding something that cannot be read back honestly is worse than not encoding it: the
        // decision becomes stale, and stale asks again.
        val odd = ChoiceReference("Mix", listOf("a" to "s1,s2"))
        assertEquals("local", encodeChoice("local", odd))
        assertTrue(decodeChoice(encodeChoice("local", odd))!!.isStale("Mix", listOf("a" to "s1,s2")))
    }

    @Test
    fun aConflictReferenceIsNotADecision() {
        val pending = encodeChoice(CHOICE_PENDING, account)
        assertEquals(account, conflictReference(pending))
        // A decision is not a reference: the worker reads it as an answer, not as a yardstick.
        assertNull(conflictReference(encodeChoice("local", account)))
        assertNull(conflictReference(null))
    }

    @Test
    fun aLocalFilesOnlyPlaylistNeverPushesAndNeverImports() {
        // The action the person was never offered: a push would send the playlist empty, because
        // every entry is a file on this device and the account copy never held ours. That is a limit
        // on what the push may send, and answering it with a pull inverted the "keep my version"
        // that got here — the local copy was replaced by the account's.
        assertEquals(
            PlaylistSyncAction.NOTHING,
            playlistActionFor(
                nothingToPush = true,
                sameContents = false,
                force = PLAYLIST_FORCE_LOCAL,
                localChanged = false,
                remoteChanged = true
            )
        )
        assertEquals(
            PlaylistSyncAction.NOTHING,
            playlistActionFor(
                nothingToPush = true,
                sameContents = false,
                force = PLAYLIST_FORCE_LOCAL,
                localChanged = true,
                remoteChanged = true
            )
        )
    }

    @Test
    fun theRestrictionOnlyEverRefusesAPush() {
        // The account's version is still imported when that is what was chosen: refusing a push says
        // nothing about a pull.
        assertEquals(
            PlaylistSyncAction.PULL,
            playlistActionFor(
                nothingToPush = true,
                sameContents = false,
                force = PLAYLIST_FORCE_REMOTE,
                localChanged = false,
                remoteChanged = true
            )
        )
        // And an attempt that was not pushing is left exactly as the diff decided.
        assertEquals(
            PlaylistSyncAction.CONFLICT,
            playlistActionFor(
                nothingToPush = false,
                sameContents = false,
                force = null,
                localChanged = true,
                remoteChanged = true
            )
        )
        assertEquals(
            PlaylistSyncAction.PUSH,
            playlistActionFor(
                nothingToPush = false,
                sameContents = false,
                force = null,
                localChanged = true,
                remoteChanged = false
            )
        )
    }

    @Test
    fun equalContentsWinOverAnyRestriction() {
        listOf(true, false).forEach { nothingToPush ->
            listOf(null, PLAYLIST_FORCE_LOCAL, PLAYLIST_FORCE_REMOTE).forEach { force ->
                assertEquals(
                    PlaylistSyncAction.NOTHING,
                    playlistActionFor(
                        nothingToPush = nothingToPush,
                        sameContents = true,
                        force = force,
                        localChanged = true,
                        remoteChanged = true
                    )
                )
            }
        }
    }

    @Test
    fun theWorkerAsksThePlanInsteadOfDecidingOnItsOwn() {
        // The matrix above only means something while the worker reads it. The empty push was
        // decided inline, which is how it drifted away from the choice it was supposed to respect.
        val controller = MainSource.read("SyncController.kt")
        assertTrue(
            "o worker precisa consultar playlistActionFor",
            controller.contains("val action = playlistActionFor(")
        )
        assertFalse(
            "a decisão não volta para dentro do worker",
            controller.contains("if (nothingToPush && playlistSyncAction(")
        )
    }

    @Test
    fun everyLocalEditGoesThroughTheEngineLock() {
        // Add, multi-select, undo, remove and reorder were each fixed one at a time, and each time
        // the next one still wrote first and told the engine after. This keeps them on one path.
        val model = MainSource.read("MusicModel.kt")
        listOf(
            "viewModelScope.launch { onDone(localEdit(playlistId) { library.reorderEntries(playlistId, ordered) }) }",
            "viewModelScope.launch { onDone(localEdit(playlistId) { library.removeEntry(playlistId, entryId) }) }",
            "viewModelScope.launch { localEdit(entry.playlistId) { library.restoreEntry(entry) } }",
            "viewModelScope.launch { addToLinkedPlaylist(id, track) }"
        ).forEach { call -> assertTrue("faltando: $call", model.contains(call)) }
        val controller = MainSource.read("SyncController.kt")
        assertTrue(controller.contains("suspend fun mutateLinkedPlaylist("))
        assertTrue(controller.contains("dao.cancelChosenPlaylistSync(localPlaylistId)"))
        // Renaming is a local edit too. Written straight to the DAO it raced the worker: the pull
        // read the old name, the person renamed, and the pull wrote the remote title over it.
        assertTrue(
            "renomear precisa passar pela porta única",
            controller.contains("mutateLinkedPlaylist(localPlaylistId) { dao.renamePlaylist(localPlaylistId, trimmed) }")
        )
    }
}
