package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistFoldersTest {
    @Test fun normalizesYtmPrefixAndLocalIds() {
        assertEquals("ytm:PL123", ytmPlaylistFolderKey("PL123"))
        assertEquals("ytm:PL123", ytmPlaylistFolderKey("VLPL123"))
        assertEquals("ytm:PL123", normalizeFolderPlaylistKey("VLPL123"))
        assertEquals("ytm:PL123", normalizeFolderPlaylistKey("ytm:VLPL123"))
        assertEquals("ytm:PL123", normalizeFolderPlaylistKey("ytm:PL123"))
        assertEquals("local:42", localPlaylistFolderKey(42L))
        assertEquals("local:42", normalizeFolderPlaylistKey("42"))
        assertEquals(42L, extractLocalPlaylistId("local:42"))
        assertEquals("PL123", extractYtmPlaylistId("ytm:VLPL123"))
    }

    @Test fun resolvesLocalRemoteAndMissingEvenWithLegacyVlPrefix() {
        val local = LocalPlaylist(id = 7L, name = "Indie Noturno")
        val remote = Record(id = "VLPL999", name = "Estrada BR-101", artist = "YouTube Music", genre = "", art = ArtKey.Night)
        val resolved = resolveFolderMembers(
            memberKeys = listOf("local:7", "ytm:PL999", "ytm:PL_GONE"),
            localPlaylists = listOf(local),
            ytmPlaylists = listOf(remote)
        )
        assertEquals(3, resolved.size)
        assertTrue(resolved[0] is FolderMember.Local)
        assertTrue(resolved[1] is FolderMember.Remote)
        assertTrue(resolved[2] is FolderMember.Missing)
    }

    @Test fun reorderAndMoveHandleVlPrefixesAndBounds() {
        val keys = listOf("local:1", "ytm:VLPL2", "ytm:PL3")
        assertEquals(
            listOf("ytm:PL3", "local:1", "ytm:PL2"),
            reorderFolderKeys(keys, "ytm:VLPL3", "local:1")
        )
        assertEquals(
            listOf("ytm:PL2", "local:1", "ytm:PL3"),
            moveFolderKeyByOffset(keys, "ytm:PL2", -1)
        )
        assertEquals(
            listOf("local:1", "ytm:PL2", "ytm:PL3"),
            moveFolderKeyByOffset(keys, "local:1", -5)
        )
        assertEquals(
            listOf("local:1", "ytm:PL2", "ytm:PL3"),
            moveFolderKeyByOffset(keys, "ytm:PL3", 5)
        )
    }
}
