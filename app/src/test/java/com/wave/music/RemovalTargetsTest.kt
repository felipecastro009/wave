package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which rows a removal means — the question that decides whether a destructive edit is safe.
 *
 * Reading the pages whole made a playlist with the same video twice show both copies as two rows.
 * The removal then matched by video id and deleted both, from the account, with no undo, from a
 * confirmation that said "this track will be removed" — singular. The answer is the occurrence id;
 * this is the unit that decides it, without a session, a network or a fake remote.
 */
class RemovalTargetsTest {
    private val song = YtmSong("vid00000001", "Faixa", listOf("Artista"), "Álbum", 200)

    private fun entry(setVideoId: String, videoId: String = "vid00000001") =
        ManagedPlaylistEntry(videoId, setVideoId, song)

    /** The same video twice, which is what a playlist allows and what pagination made visible. */
    private val duplicated = listOf(entry("occ-2"), entry("occ-101"))

    @Test
    fun theOccurrencePicksOneOfTwoCopies() {
        assertEquals(listOf(entry("occ-2")), removalTargets(duplicated, "vid00000001", "occ-2"))
        assertEquals(listOf(entry("occ-101")), removalTargets(duplicated, "vid00000001", "occ-101"))
    }

    @Test
    fun withoutTheOccurrenceBothCopiesMatchAndMustBeRefused() {
        // Two is not "both of them" — it is "which one?", and the caller returns before sending.
        assertEquals(2, removalTargets(duplicated, "vid00000001", setVideoId = null).size)
    }

    @Test
    fun anOccurrenceThePlaylistNoLongerHasMatchesNothing() {
        assertEquals(
            emptyList<ManagedPlaylistEntry>(),
            removalTargets(duplicated, "vid00000001", "occ-gone")
        )
    }

    @Test
    fun aTrackThatAppearsOnceIsStillRemovedWithoutAnOccurrence() {
        val single = listOf(entry("occ-1"))
        assertEquals(single, removalTargets(single, "vid00000001", setVideoId = null))
    }
}
