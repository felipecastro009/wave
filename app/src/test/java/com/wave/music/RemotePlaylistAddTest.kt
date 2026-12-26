package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The picker offers account playlists now, so the two things that could go wrong there are pinned:
 * a remote target that the sync engine already mirrors (the same destination twice), and an
 * addition reported as done without the account confirming it.
 */
class RemotePlaylistAddTest {
    private fun link(
        localId: Long,
        remoteId: String?,
        ownership: String,
        syncEnabled: Boolean = true,
        account: String = "account"
    ) = PlaylistSyncRow(
        localPlaylistId = localId,
        remotePlaylistId = remoteId,
        accountScope = account,
        ownership = ownership,
        syncEnabled = syncEnabled
    )

    private fun record(id: String, name: String) = Record(id, name, "Artist", "", ArtKey.Night)

    @Test fun pickerDropsTheRemoteIdTheSyncEngineAlreadyWrites() {
        val account = listOf(record("PLowned", "Owned"), record("PLfree", "Third party"))
        val links = listOf(link(7, "PLowned", PlaylistOwnership.OWNED))

        val offered = unmanagedAccountPlaylists(account, links)

        assertEquals(listOf("PLfree"), offered.map(Record::id))
    }

    @Test fun pickerKeepsEveryAccountPlaylistWhenNothingIsLinked() {
        val account = listOf(record("PLa", "A"), record("PLb", "B"))
        assertEquals(account, unmanagedAccountPlaylists(account, emptyList()))
    }

    @Test fun aSavedCopyDoesNotHideTheRemotePlaylist() {
        // A saved copy is local and read-only; the original playlist still exists in the account and
        // stays the only destination that reaches YouTube Music.
        val account = listOf(record("PLsaved", "Saved"))
        val links = listOf(link(9, "PLsaved", PlaylistOwnership.SAVED, syncEnabled = false))
        assertEquals(listOf("PLsaved"), unmanagedAccountPlaylists(account, links).map(Record::id))
    }

    @Test fun aDisabledLinkNoLongerClaimsTheRemotePlaylist() {
        val account = listOf(record("PLowned", "Owned"))
        val links = listOf(link(7, "PLowned", PlaylistOwnership.OWNED, syncEnabled = false))
        assertEquals(listOf("PLowned"), unmanagedAccountPlaylists(account, links).map(Record::id))
    }

    @Test fun syncWriterResolutionIsTheSameRuleThePickerUses() {
        val links = listOf(link(7, "PLowned", PlaylistOwnership.OWNED))
        assertEquals(7L, syncWriterOfRemotePlaylist(links, "PLowned"))
        assertNull(syncWriterOfRemotePlaylist(links, "PLother"))
    }

    @Test fun anAdditionIsOnlyConfirmedByAResultNamingThatVideo() {
        val remote = MainSource.read("SyncRemote.kt")
        assertTrue(remote.contains("suspend fun addVideo(id: String, video: String): String"))
        assertTrue(
            "addVideo must match the video, not take whatever result came back",
            remote.contains("firstOrNull { it.str(\"videoId\") == video }?.str(\"setVideoId\") ?: \"\"")
        )
        assertTrue(remote.contains("put(\"dedupeOption\", \"DEDUPE_OPTION_SKIP\")"))
    }

    @Test fun theControllerReadsThePlaylistBeforeReportingAnAdd() {
        val controller = MainSource.read("SyncController.kt")
        assertTrue(controller.contains("suspend fun addRemoteTrack(remoteId: String, videoId: String): RemoteTrackAddition"))
        // A skipped duplicate carries no added-video result, so the playlist is the only proof.
        assertTrue(
            controller.contains("""setId.isBlank() && remote.read(remoteId).entries.none { it.videoId == videoId }""")
        )
        listOf(
            "data object Added",
            "data object SignedOut",
            "data object Rejected",
            "data class ManagedLocally(",
            "data object Failed"
        ).forEach { declaration ->
            assertTrue("$declaration missing from RemoteTrackAddition", controller.contains(declaration))
        }
    }

    @Test fun aMirroredPlaylistIsWrittenLocallyInsteadOfBehindTheEngine() {
        val model = MainSource.read("MusicModel.kt")
        assertTrue(model.contains("internal suspend fun addRemotePlaylistTrack("))
        // The local twin is written by the controller, inside the engine's own lock. Writing it
        // from here — after the lookup that found the twin had already released the lock — left
        // the window where a queued decision replaced the playlist between the insert and the
        // enqueue and deleted the new entry, with the sheet reporting "added".
        assertTrue(
            model.contains("syncController.addEntryToLinkedPlaylist(outcome.localPlaylistId, track.librarySnapshot())")
        )
        val mirrored = model.substringAfter("is RemoteTrackAddition.ManagedLocally ->").substringBefore("else -> outcome")
        assertTrue("o caminho espelhado não pode escrever por fora do motor", !mirrored.contains("library.addEntry("))
        assertTrue("o caminho espelhado não pode enfileirar por fora do motor", !mirrored.contains("queueLocalPlaylistChange("))
        // The queueing step cannot take the sheet's coroutine down after the entry is written.
        assertTrue(model.contains("private suspend fun queueLocalPlaylistChange("))
        // A local file has no counterpart in the account, so the request is refused before the network.
        assertTrue(model.contains("if (!track.id.startsWith(YTM_PREFIX)) return RemoteTrackAddition.Rejected"))
    }

    @Test fun thePickerListsAccountPlaylistsAndSaysWhatAFailureMeans() {
        val screen = MainSource.read("LocalPlaylistScreen.kt")
        assertTrue(screen.contains("val accountPlaylists by model.accountPlaylists.collectAsStateWithLifecycle()"))
        assertTrue(screen.contains("unmanagedAccountPlaylists(accountPlaylists, links)"))
        assertTrue(screen.contains("model.addRemotePlaylistTrack(record.id, track)"))
        // The old sheet listed nothing when the account held every playlist and looked broken.
        assertTrue(screen.contains("R.string.add_to_playlist_empty"))
        assertTrue(screen.contains("R.string.add_to_playlist_failed"))
    }

    @Test fun oneFieldFiltersTheListAndNamesTheNewPlaylist() {
        val screen = MainSource.read("LocalPlaylistScreen.kt")
        // Both sections are filtered by the same text the create action receives.
        assertTrue(screen.contains("playlists.filter { playlistMatchesQuery(it.name, name) }"))
        assertTrue(screen.contains("remote.filter { playlistMatchesQuery(it.name, name) }"))
        assertTrue(screen.contains("model.createPlaylist(name, track)"))
        assertTrue(screen.contains("R.string.playlist_filter_hint"))
        // A search with no result is not an empty library, and the create button follows the text.
        assertTrue(screen.contains("if (searching) R.string.add_to_playlist_no_match else R.string.add_to_playlist_empty"))
        assertTrue(screen.contains("enabled = searching && pending == null"))
    }

    @Test fun thePickerCapsItsHeightSoTheKeyboardCannotDismissIt() {
        val screen = MainSource.read("LocalPlaylistScreen.kt")
        // Growing past the window by the IME height left the sheet's anchors off screen, and
        // Material dismissed the sheet the moment the field took focus.
        assertTrue(screen.contains("BoxWithConstraints(Modifier.fillMaxWidth())"))
        assertTrue(screen.contains("heightIn(max = cap)"))
        assertTrue(screen.contains(".imePadding()"))
    }
}
