package com.wave.music

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSessionCheckpointTest {
    private val state = PlaybackSessionCheckpoint(
        "account-a", listOf("same-track", "same-track"), listOf("occurrence-1", "occurrence-2"),
        listOf("occurrence-2", "occurrence-1"), "occurrence-2", 0L, 0f, "One", true, null, null
    )

    @Test fun repeatOccurrencesAndExplicitZeroSurviveCheckpointExactly() {
        assertEquals(state, decodePlaybackCheckpoint(encodePlaybackCheckpoint(state), "account-a"))
    }

    @Test fun otherAccountUnknownLegacyAndCorruptSnapshotsAreNotRestored() {
        assertNull(decodePlaybackCheckpoint(encodePlaybackCheckpoint(state), "account-b"))
        assertNull(decodePlaybackCheckpoint("""{"queue":[],"index":0,"fraction":0.0}""", "anonymous"))
        assertNull(decodePlaybackCheckpoint("{", "account-a"))
        assertNull(decodePlaybackCheckpoint(encodePlaybackCheckpoint(state.copy(entryIds = listOf("x", "x"))), "account-a"))
    }

    @Test fun restoringNeverLoadsOrPlaysUntilAnExplicitTapAndAccountResetClearsTheTransport() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val track = Catalog.tracks.first { it.available }
        var loads = 0
        var clears = 0
        var plays = 0
        val transport = object : AudioTransport {
            override var onEnded: () -> Unit = {}
            override var onFailed: () -> Unit = {}
            override val positionMs = 0L
            override val durationMs = 120_000L
            override fun load(uri: String) { loads++ }
            override fun play() { plays++ }
            override fun pause() = Unit
            override fun clearSession() { clears++ }
            override fun seekTo(ms: Long) = Unit
            override fun release() = Unit
        }
        val engine = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport) {
            "file://fixture.wav"
        }
        engine.restoreCheckpoint(
            listOf(TrackEntry("a", track), TrackEntry("b", track)), "b", .22f, 22_000L,
            RepeatMode.One, true, listOf("a", "b")
        )
        assertEquals(PlaybackPhase.Paused, engine.playback.value.phase)
        assertEquals("b", engine.playback.value.entryId)
        assertEquals(listOf("a", "b"), engine.playback.value.entryIds)
        assertEquals(RepeatMode.One, engine.playback.value.repeat)
        assertTrue(engine.playback.value.shuffled)
        assertEquals(0, loads)
        assertEquals(0, plays)
        assertEquals(22_000L, engine.unresolvedCheckpointPosition("b"))
        assertNull(engine.unresolvedCheckpointPosition("a"))
        engine.toggle()
        assertEquals(1, loads)
        assertEquals(1, plays)
        engine.resetForAccountChange()
        assertEquals(2, clears)
        assertTrue(engine.playback.value.queue.isEmpty())
    }

    @Test fun offlineModeBlocksMetadataAndCoverRequestsBeforeDns() {
        val old = WaveOfflineNetwork.enabled
        WaveOfflineNetwork.enabled = true
        try {
            for (category in listOf("metadata", "images", "audio", "lyrics")) {
                var attemptedDns = false
                val client = OkHttpClient.Builder().addInterceptor(WaveOfflineNetwork.interceptor(category))
                    .dns(Dns { attemptedDns = true; throw AssertionError("DNS must not run") }).build()
                val error = runCatching {
                    client.newCall(Request.Builder().url("https://example.invalid/fixture").build()).execute().close()
                }.exceptionOrNull()
                assertTrue(error is OfflineNetworkBlocked)
                assertEquals(false, attemptedDns)
            }
        } finally {
            WaveOfflineNetwork.enabled = old
        }
    }
}
