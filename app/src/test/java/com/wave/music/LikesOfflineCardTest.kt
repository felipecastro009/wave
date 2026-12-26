package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the "Curtidas offline" card says. The state that went silent on the OPPO (2026-12-25) is the
 * one asserted here: a collection with tracks missing must never be described as if it were whole,
 * whether a batch is running, finished or never started.
 */
class LikesOfflineCardTest {
    private fun line(
        loading: Boolean = false,
        total: Int = 1629,
        pendingWifi: Boolean = false,
        pendingList: Boolean = false,
        failed: Boolean = false,
        allDone: Boolean = false
    ) = likesOfflineLineRes(loading, total, pendingWifi, pendingList, failed, allDone)

    @Test fun aCollectionWithTracksMissingCountsThem() {
        assertEquals(R.string.likes_offline_progress, line(total = 1629, allDone = false))
        // The batch ended and two tracks never arrived: the card says so instead of describing the
        // collection's size as if nothing had happened.
        assertEquals(R.string.likes_offline_progress, line(total = 1629, allDone = false, failed = false))
    }

    @Test fun theCompleteSentenceBelongsToAWholeCollection() {
        assertEquals(R.string.offline_all_downloaded, line(allDone = true))
        assertEquals(R.string.likes_offline_progress, line(allDone = false))
    }

    @Test fun carryingStatesKeepTheirOwnSentence() {
        assertEquals(R.string.loading, line(loading = true))
        assertEquals(R.string.no_liked_tracks, line(total = 0))
        assertEquals(R.string.likes_offline_waiting_wifi, line(pendingWifi = true))
        // A request that failed to start says that, not the count: the count did not change.
        assertEquals(R.string.ai_error_generic, line(failed = true))
    }

    @Test fun aRequestWaitingForTheLikedListSaysSo() {
        // The state that went silent: asked on Wi-Fi while the liked list was still loading, the card
        // showed neither the count's failure nor any wait — the button looked untouched and the tap
        // opened nothing. The request stands until it is served, and this is the sentence for it.
        assertEquals(R.string.likes_offline_waiting_list, line(pendingList = true))
        assertEquals(R.string.likes_offline_waiting_list, line(pendingList = true, failed = true))
        // And with the list still loading, which is the state it actually happens in: the screen
        // passes `loading = !likesComplete`, so this is the combination the person sees.
        assertEquals(
            R.string.likes_offline_waiting_list,
            line(pendingList = true, loading = true, total = 0)
        )
        // And it does not hijack the Wi-Fi sentence: they are different waits.
        assertEquals(R.string.likes_offline_waiting_wifi, line(pendingWifi = true, pendingList = false))
    }

    @Test fun theWaitingSentenceOutranksAFailureFromThePreviousAttempt() {
        // Waiting for Wi-Fi is a held request, not a broken one: it is the sentence shown even when
        // a failure of an earlier attempt is still remembered.
        assertEquals(R.string.likes_offline_waiting_wifi, line(pendingWifi = true, failed = true))
    }
}
