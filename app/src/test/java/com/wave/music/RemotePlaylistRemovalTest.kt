package com.wave.music

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A remote playlist can now be edited from Wave, so the guards that keep that edit from fighting
 * the sync engine are pinned here rather than discovered in production.
 */
class RemotePlaylistRemovalTest {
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

    @Test fun ownedSyncPlaylistKeepsTheRemoteWriteToItsOwnOutbox() {
        val links = listOf(link(7, "PLowned", PlaylistOwnership.OWNED))
        assertEquals(7L, syncWriterOfRemotePlaylist(links, "PLowned"))
    }

    @Test fun savedCopyDoesNotBlockAnExplicitRemoteEdit() {
        val links = listOf(link(9, "PLsaved", PlaylistOwnership.SAVED, syncEnabled = false))
        assertNull(syncWriterOfRemotePlaylist(links, "PLsaved"))
    }

    @Test fun unlinkedOrDifferentPlaylistsAllowTheExplicitEdit() {
        val links = listOf(link(7, "PLowned", PlaylistOwnership.OWNED))
        assertNull(syncWriterOfRemotePlaylist(links, "PLother"))
        assertNull(syncWriterOfRemotePlaylist(emptyList(), "PLowned"))
    }

    @Test fun disabledLinkNoLongerClaimsTheRemotePlaylist() {
        val links = listOf(link(7, "PLowned", PlaylistOwnership.OWNED, syncEnabled = false))
        assertNull(syncWriterOfRemotePlaylist(links, "PLowned"))
    }

    @Test fun editableDefaultsToFalseBecauseOnlyTheHeaderProvesOwnership() {
        val record = Record("PLx", "Private", "Artist", "", ArtKey.Night)
        assertFalse(RemotePlaylist(record, emptyList()).editable)
        assertTrue(RemotePlaylist(record, emptyList(), editable = true).editable)
    }

    @Test fun editableComesFromTheEditableHeaderAndNeverFromAnAlbum() {
        val parser = MainSource.read("InnerTube.kt")
        assertTrue(parser.contains("editable = editable != null && !album"))
    }

    @Test fun remoteRemovalAsksForApprovalAndLocalRemovalStaysInstant() {
        val screen = MainSource.read("LocalPlaylistScreen.kt")
        // The remote row opens the approval sheet instead of mutating on tap, and it opens it for the
        // *occurrence*: the same video can be two rows, and the sheet has to know which one it means.
        assertTrue(screen.contains("onRemoveFromPlaylist = if (editable) ({ removal = entry }) else null"))
        assertTrue(screen.contains("pending.setVideoId"))
        assertTrue(screen.contains("private fun RemoveFromPlaylistSheet("))
        assertTrue(screen.contains("R.string.remove_from_playlist_confirm"))
        // The local row keeps its immediate removal plus the undo snackbar.
        assertTrue(screen.contains("onRemoveFromPlaylist = if (readOnly) null else ({"))
        assertTrue(screen.contains("restorePlaylistEntry"))
    }

    @Test fun syncLayerNamesTheOutcomesTheSheetCanExplain() {
        val controller = MainSource.read("SyncController.kt")
        listOf(
            "data object Removed",
            "data object SignedOut",
            "data object NotFound",
            "data object Rejected",
            "data class ManagedLocally(",
            "data object Failed"
        ).forEach { declaration ->
            assertTrue("$declaration missing from RemoteTrackRemoval", controller.contains(declaration))
        }
        assertTrue(controller.contains("suspend fun removeRemoteTrack("))
        // A 200 is never proof: the removal is confirmed by re-reading the playlist — and what is
        // looked for on the way back is the occurrence that was removed, not the video. Asking about
        // the video reported failure for a removal that had worked, whenever a second copy remained.
        assertTrue(controller.contains("revived.setVideoId == setVideoId"))
        assertFalse(
            "a confirmação não pode perguntar pelo vídeo",
            controller.contains("""entries.any { it.videoId == videoId }""")
        )
    }

    @Test fun everyDistributedLocaleExplainsTheApprovalSheet() {
        val keys = listOf(
            "remove_from_playlist_title",
            "remove_from_playlist_message",
            "remove_from_playlist_confirm",
            "remove_from_playlist_failed",
            "remove_from_playlist_not_found",
            "remove_from_playlist_signed_out",
            "remove_from_playlist_managed_locally",
            "remove_from_playlist_open_local"
        )
        val res = File("src/main/res")
        val locales = res.listFiles { file ->
            file.isDirectory && file.name.startsWith("values") &&
                !file.name.startsWith("values-night") &&
                !Regex("""values-v\d+""").matches(file.name) &&
                File(file, "strings.xml").isFile
        }.orEmpty().sortedBy { it.name }
        assertTrue("expected every distributed locale, found ${locales.size}", locales.size >= 32)
        locales.forEach { dir ->
            val xml = File(dir, "strings.xml").readText()
            keys.forEach { key ->
                assertTrue("$key missing in ${dir.name}", "name=\"$key\"" in xml)
            }
            val message = Regex("""<string name="remove_from_playlist_message">([^<]*)</string>""")
                .find(xml)?.groupValues?.get(1).orEmpty()
            assertTrue("${dir.name} lost the playlist placeholder", "%1\$s" in message)
        }
    }
}
