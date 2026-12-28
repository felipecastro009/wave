package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderListeningTimeTest {
    private val record = Record("r", "Album", "Artist", "", ArtKey.Night)
    private val track = Track("ytm:a", "Song", record, 200, listOf("Artist"))

    @Test fun fallbackSplitsPlayedTimeWithoutDuplicatingTheSession() {
        val tracker = ListeningSessionTracker().apply {
            begin("entry", track, startedAtMs = 1_000L, privateMode = false, youtubePlayback = true)
            onProgress(.05f, playing = true, nowMs = 1_000L)
            onProgress(.10f, playing = true, nowMs = 11_000L)
            onAudioProvider(track.id, AudioSourceId.Qobuz, nowMs = 21_000L)
            onProgress(.20f, playing = true, nowMs = 31_000L)
            finish(nowMs = 31_000L, lastEndedTrackId = null)!!.let { out ->
                assertEquals(30_000L, out.playedMs)
                assertEquals(20_000L, out.youtubePlayedMs)
                assertEquals(10_000L, out.otherPlayedMs)
            }
        }
    }
}
