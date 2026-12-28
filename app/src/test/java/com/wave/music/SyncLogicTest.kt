package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

class SyncLogicTest {
    @Test fun antiWipeBlocksEmptyAndMassiveRemovalButAllowsSmallRemoval() {
        assertFalse(SyncAntiWipeGuard.shouldAllowRemoval(localCount = 20, remoteCount = 0, removedCount = 20))
        assertFalse(SyncAntiWipeGuard.shouldAllowRemoval(localCount = 20, remoteCount = 2, removedCount = 18))
        assertFalse(SyncAntiWipeGuard.shouldAllowRemoval(localCount = 6, remoteCount = 1, removedCount = 5))
        assertTrue(SyncAntiWipeGuard.shouldAllowRemoval(localCount = 20, remoteCount = 18, removedCount = 2))
        assertTrue(SyncAntiWipeGuard.shouldAllowRemoval(localCount = 20, remoteCount = 0, removedCount = 20, authoritative = true))
    }

    @Test fun playlistReplacementRejectsTruncatedRemote() {
        assertFalse(SyncAntiWipeGuard.shouldAllowPlaylistReplacement(localCount = 100, remoteCount = 2))
        assertTrue(SyncAntiWipeGuard.shouldAllowPlaylistReplacement(localCount = 100, remoteCount = 80))
        assertTrue(SyncAntiWipeGuard.shouldAllowPlaylistReplacement(localCount = 0, remoteCount = 0))
    }

    @Test fun historyRequiresOptInPublicEligibleAndHeardTime() {
        val track = Track("ytm:v1", "Song", Record("r", "Album", "Artist", "", ArtKey.Night), 180, listOf("Artist"))
        val base = ListeningSessionOutcome(
            "entry", track, 1L, 1L, 45_000L, 180_000L, .25f, false, false,
            recordHistory = true, recordStatistics = true, playEvent = true, earlySkip = false,
            scrobble = false, repeated = false, audioFromYoutube = true, audioFromLocalFile = false
        )
        assertTrue(SyncHistoryPolicy.eligible(base, syncEnabled = true))
        assertFalse(SyncHistoryPolicy.eligible(base, syncEnabled = false))
        assertFalse(SyncHistoryPolicy.eligible(base.copy(privateSession = true), true))
        assertFalse(SyncHistoryPolicy.eligible(base.copy(playedMs = 5_000L), true))
        // Only audio from a file imported into the device keeps a play out of the account.
        assertFalse(SyncHistoryPolicy.eligible(base.copy(audioFromLocalFile = true), true))
        assertTrue(SyncHistoryPolicy.eligible(base.copy(audioFromYoutube = false), true))
        assertFalse(SyncHistoryPolicy.eligible(base.copy(track = track.copy(isPodcast = true)), true))
        assertFalse(SyncHistoryPolicy.eligible(base.copy(track = track.copy(id = "local:1")), true))
        val shortTrack = track.copy(seconds = 20)
        assertFalse(SyncHistoryPolicy.eligible(base.copy(track = shortTrack, durationMs = 20_000L, playedMs = 20_000L), true))
        // A card with no duration reports it as zero, not as a one-second track.
        val unknownDuration = track.copy(seconds = 0)
        assertFalse(SyncHistoryPolicy.eligible(base.copy(track = unknownDuration, durationMs = 0L, playedMs = 1_000L), true))
        assertTrue(SyncHistoryPolicy.eligible(base.copy(track = unknownDuration, durationMs = 0L, playedMs = 30_000L), true))
    }

    @Test fun historyCountsMonotonicPlayedTimeNotSeekPosition() {
        val track = Track("ytm:v1", "Song", Record("r", "Album", "Artist", "", ArtKey.Night), 180, listOf("Artist"))
        val tracker = ListeningSessionTracker()
        tracker.begin("entry", track, 1_000L, privateMode = false)
        tracker.onProgress(0.01f, playing = true, nowMs = 1_000L)
        tracker.onProgress(0.95f, playing = true, nowMs = 6_000L) // manual seek does not add time
        tracker.onProgress(0.95f, playing = false, nowMs = 7_000L)
        val outcome = tracker.finish(8_000L, null)!!
        assertEquals(6_000L, outcome.playedMs)
        assertFalse(SyncHistoryPolicy.eligible(outcome, true))
    }

    @Test fun remotePlanDetectsBothSidesChanged() {
        assertEquals(PlaylistMerge.Decision.SAME, PlaylistMerge.planRemote(listOf("a"), listOf("a"), listOf("a"), listOf("a")))
        assertEquals(PlaylistMerge.Decision.PUSH, PlaylistMerge.planRemote(listOf("a"), listOf("a"), listOf("a", "b"), listOf("a")))
        assertEquals(PlaylistMerge.Decision.PULL, PlaylistMerge.planRemote(listOf("a"), listOf("a"), listOf("a"), listOf("a", "b")))
        assertEquals(PlaylistMerge.Decision.CONFLICT, PlaylistMerge.planRemote(listOf("a"), listOf("a"), listOf("a", "b"), listOf("b", "a")))
    }

    @Test fun duplicateOccurrencesStayIndependentThroughMapping() {
        val remote = listOf(
            PlaylistMerge.RemoteEntry("v1", "s1"),
            PlaylistMerge.RemoteEntry("v2", "s2"),
            PlaylistMerge.RemoteEntry("v1", "s3")
        )
        val local = listOf(
            SyncLocalSnapshot(10, "v1"),
            SyncLocalSnapshot(11, "v2"),
            SyncLocalSnapshot(12, "v1")
        )
        assertEquals(emptyList<PlaylistMerge.RemoteEntry>(), PlaylistMerge.removals(remote, local, mapOf(10L to "s1", 11L to "s2", 12L to "s3")))
        assertEquals(listOf(12L), PlaylistMerge.additions(remote, local, mapOf(10L to "s1", 11L to "s2")).map { it.entryId })
        assertEquals(listOf(PlaylistMerge.RemoteEntry("v1", "s1")), PlaylistMerge.removals(remote, local.drop(1), mapOf(11L to "s2", 12L to "s3")))
    }

    @Test fun movesKeepDuplicateSetIdsAndChooseSuccessor() {
        val current = listOf(
            PlaylistMerge.RemoteEntry("v1", "s1"),
            PlaylistMerge.RemoteEntry("v2", "s2"),
            PlaylistMerge.RemoteEntry("v1", "s3")
        )
        val moves = PlaylistMerge.moves(current, listOf("s3", "s1", "s2"))
        assertTrue(moves.isNotEmpty())
        assertEquals("s3", moves.first().setVideoId)
    }

    @Test fun retryBackoffIsBoundedAndHonorsRetryAfter() {
        assertEquals(5_000L, SyncBackoff.delayMs(0))
        assertEquals(20_000L, SyncBackoff.delayMs(2))
        assertEquals(120_000L, SyncBackoff.delayMs(1, 120_000L))
        assertEquals(SyncBackoff.CAP_MS, SyncBackoff.delayMs(20))
    }

    @Test fun remoteSnapshotRoundTripsSetIdsAndDuplicates() {
        val remote = listOf(
            PlaylistMerge.RemoteEntry("v1", "s1"),
            PlaylistMerge.RemoteEntry("v2", "s2"),
            PlaylistMerge.RemoteEntry("v1", "s3")
        )
        assertEquals(remote, SyncSnapshots.decodeRemote(SyncSnapshots.encodeRemote(remote)))
    }

    @Test fun http200ErrorObjectIsRejectedAndExpiredSessionIsClassified() {
        val root = buildJsonObject { putJsonObject("error") { put("code", 403); put("status", "PERMISSION_DENIED") } }
        val failure = runCatching { checkSyncResponse(root) }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        val expired = buildJsonObject { putJsonObject("error") { put("code", 401); put("status", "UNAUTHENTICATED") } }
        assertTrue(runCatching { checkSyncResponse(expired) }.exceptionOrNull() is SyncExpired)
        assertTrue(runCatching { checkSyncResponse(buildJsonObject { put("loggedOut", true) }) }.exceptionOrNull() is SyncExpired)
        checkSyncResponse(buildJsonObject { put("status", "STATUS_SUCCEEDED") })
    }

    @Test fun backupPreviewRequiresVersionAndPreservesFavorites() {
        val valid = """{"v":1,"favorites":[{"id":"album:MPREb_1","snapshot":null}],"playlists":[]}"""
        val data = WaveBackup.preview(valid.toByteArray())
        assertEquals(1, data.favorites.size)
        assertEquals("album:MPREb_1", data.favorites.single().id)
        assertEquals(null, data.favorites.single().snapshot)
        assertTrue(runCatching { WaveBackup.preview("""{"v":2,"favorites":[],"playlists":[]}""".toByteArray()) }.isFailure)
        assertTrue(runCatching { WaveBackup.preview("""{"favorites":[],"playlists":[]}""".toByteArray()) }.isFailure)
    }

    @Test fun backupReadEnforcesByteLimit() {
        val oversized = ByteArray(WaveBackup.MAX_BYTES + 1)
        assertTrue(runCatching { WaveBackup.readLimited(oversized.inputStream()) }.isFailure)
        val small = "abc".toByteArray()
        assertEquals("abc", String(WaveBackup.readLimited(small.inputStream())))
    }
}
