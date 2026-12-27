package com.wave.music

import com.wave.music.LikesOfflineStart.IncompleteList
import com.wave.music.LikesOfflineStart.NothingToDo
import com.wave.music.LikesOfflineStart.Started
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The decision taken on a collection read that has just returned — the table, not the caller.
 *
 * Both of the high findings of the thirteenth review lived in the ordering of this decision, and
 * neither had a test: the guards were three `if` lines inside a private method of the `ViewModel`,
 * where the only way to reach them was a device with an account, a network and the right timing.
 * Here the whole table is one sentence per row.
 *
 * The rows that matter are the ones a wrong implementation still satisfies the rest of the suite
 * with: an answer that outlived its ticket on the *automatic* path, and a list that is not complete
 * on an answer that no longer counts.
 */
class LikesBatchDecisionTest {
    /** The ordinary case: a current answer, on the automatic path, with work to do. */
    private fun decision(
        automatic: Boolean = true,
        answerCurrent: Boolean = true,
        generationChanged: Boolean = false,
        modeOn: Boolean = true,
        listComplete: Boolean = true,
        collectionEnqueued: Boolean = false,
        missing: Int = 10
    ) = LikesOfflinePolicy.batchDecision(
        automatic = automatic,
        answerCurrent = answerCurrent,
        generationChanged = generationChanged,
        modeOn = modeOn,
        listComplete = listComplete,
        collectionEnqueued = collectionEnqueued,
        missing = missing
    )

    @Test
    fun anOrdinaryReadStartsTheBatch() {
        assertEquals(Started, decision())
        assertEquals(Started, decision(automatic = false))
    }

    @Test
    fun aCancelledReadDoesNotQueueTheCollectionOnTheAutomaticPath() {
        // The finding. The catch-up never asks, so the epoch used to be read through `isLive`, and
        // `isLive` is false without a request — which is why the automatic path was exempted from
        // the guard altogether. Clearing the offline downloads during the read then re-downloaded
        // the whole collection: the ticket was dead and nobody looked.
        assertEquals(NothingToDo, decision(automatic = true, answerCurrent = false))
        assertEquals(NothingToDo, decision(automatic = false, answerCurrent = false))
    }

    @Test
    fun theWithdrawalComesBeforeEverythingElse() {
        // A dead ticket also excuses a list that came back null — `completeLikedTracks` answers null
        // *because* the account changed, and testing the list first made the guard unreachable
        // exactly in the case it exists for.
        assertEquals(
            NothingToDo,
            decision(answerCurrent = false, listComplete = false, missing = 0)
        )
        assertEquals(
            NothingToDo,
            decision(answerCurrent = false, generationChanged = true, listComplete = false)
        )
        // But with the ticket alive, an incomplete list is its own answer.
        assertEquals(IncompleteList, decision(listComplete = false, missing = 0))
    }

    @Test
    fun anAccountSwitchIsNotAnIncompleteList() {
        assertEquals(NothingToDo, decision(generationChanged = true))
        assertEquals(NothingToDo, decision(generationChanged = true, listComplete = false))
    }

    @Test
    fun theSwitchOnlyDecidesForTheAutomaticPath() {
        // Pressing the button is the consent the switch would stand for.
        assertEquals(NothingToDo, decision(automatic = true, modeOn = false))
        assertEquals(Started, decision(automatic = false, modeOn = false))
    }

    @Test
    fun aCollectionAlreadyQueuedIsNotQueuedTwice() {
        assertEquals(NothingToDo, decision(automatic = false, collectionEnqueued = true))
        // The automatic path never asks, so it has no request of its own to avoid repeating.
        assertEquals(Started, decision(automatic = true, collectionEnqueued = true))
    }

    @Test
    fun nothingMissingIsNothingToDo() {
        assertEquals(NothingToDo, decision(missing = 0))
    }
}
