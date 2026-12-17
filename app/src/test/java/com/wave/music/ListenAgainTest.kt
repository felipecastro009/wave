package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenAgainTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(
        id: String,
        title: String = "Faixa $id",
        artist: String = "Artista",
        seconds: Int = 200,
        podcast: Boolean = false,
        artwork: ArtKey? = ArtKey.Night,
        available: Boolean = true
    ) = Track(id, title, record.copy(artist = artist), seconds, listOf(artist),
        artwork = artwork, available = available, isPodcast = podcast)

    @Test fun emptyAndPartialSourcesNeverInventRows() {
        assertTrue(buildListenAgain(emptyList(), emptyList()).isEmpty())
        assertTrue(buildListenAgain(listOf(track("a"), track("b")), emptyList(), limit = 0).isEmpty())
        assertEquals(listOf("a", "b", "c", "d"), buildListenAgain(
            listOf(track("a"), track("b"), track("c"), track("d")), emptyList()
        ).map(Track::id))
    }

    @Test fun localPlayedAtOrderIsPreservedAndRemoteFillsOnlyTheRemainingSlots() {
        val local = listOf(track("newest"), track("older"))
        val remote = listOf(track("remote-1"), track("remote-2"), track("remote-3"), track("remote-4"))
        assertEquals(listOf("newest", "older", "remote-1", "remote-2", "remote-3"),
            buildListenAgain(local, remote).map(Track::id))
    }

    @Test fun duplicatesAreRemovedBeforeTheLimitAndDistinctVersionsStay() {
        val studio = track("s1", "Horizonte")
        val studioClone = track("s2", "HORIZONTE (Official Audio)")
        val live = track("l1", "Horizonte (Ao Vivo)")
        val acoustic = track("a1", "Horizonte (Acústico)")
        val local = listOf(studio, studioClone, live, acoustic)
        val remote = listOf(track("r1", "Horizonte"), studio.copy(id = "s3"))
        val result = buildListenAgain(local, remote, limit = 5)
        assertEquals(listOf("s1", "l1", "a1"), result.map(Track::id))
    }

    @Test fun remoteIsDeduplicatedAfterLocalAndItsReceivedOrderFillsLaterSlots() {
        val local = listOf(track("local", "Local"))
        val remote = listOf(
            track("dup", "Local (Official Audio)"),
            track("live", "Local (Ao Vivo)"),
            track("remote-2", "Remote 2"),
            track("remote-3", "Remote 3"),
            track("remote-4", "Remote 4")
        )
        assertEquals(listOf("local", "live", "remote-2", "remote-3", "remote-4"),
            buildListenAgain(local, remote).map(Track::id))
    }

    @Test fun podcastsAreFilteredButMissingArtworkIsNot() {
        val noArtwork = track("no-art", "Sem capa", artwork = null)
        val local = listOf(track("podcast-local", podcast = true), noArtwork)
        val remote = listOf(track("podcast-remote", podcast = true), track("remote"))
        val result = buildListenAgain(local, remote)
        assertEquals(listOf("no-art", "remote"), result.map(Track::id))
        assertEquals(null, result.first().artwork) // the helper must not drop it; the UI supplies fallback art
    }

    @Test fun aLongRemoteSourceIsNotTruncatedToEightBeforeSelection() {
        val local = (0 until 4).map { track("local-$it", "Local $it") }
        val remote = (0 until 12).map { track("dup-$it", "Local 0 (Official Audio)") } +
            track("unique", "Unique")
        val result = buildListenAgain(local, remote, limit = 5)
        assertEquals(listOf("local-0", "local-1", "local-2", "local-3", "unique"), result.map(Track::id))
    }

    @Test fun accountSwitchChangesOnlyTheRemoteHalf() {
        val local = listOf(track("local", "Local"))
        val first = buildListenAgain(local, listOf(track("account-a", "A")))
        val second = buildListenAgain(local, listOf(track("account-b", "B")))
        assertEquals(listOf("local", "account-a"), first.map(Track::id))
        assertEquals(listOf("local", "account-b"), second.map(Track::id))
    }

    @Test fun unavailableTracksAreNeverSuggestedAsRecentlyPlayed() {
        val available = track("available")
        val unavailable = track("unavailable", available = false)
        val result = buildListenAgain(listOf(unavailable, available), emptyList())
        assertEquals(listOf("available"), result.map(Track::id))
    }
}
