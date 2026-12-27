package com.wave.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A played download belongs in the account's history.
 *
 * Reported by a tester on 2026-12-27, after the release that put plays back into YouTube Music
 * history: "it works, but only with songs I have not downloaded". The app asked whether the audio
 * came from the YouTube Music *provider*, and a download answers no — so every listened download was
 * dropped, including the ones the offline-likes batch downloads by itself, while the same track
 * reached the history whenever it was streamed. The file is that track's copy: the account provided
 * it, and the play is the account's play.
 *
 * What must not change: audio from somewhere else stays out of the account's history, and the local
 * play is still counted and still marked as local audio.
 */
class DownloadHistoryTest {
    private val record = Record("r", "Album", "Artist", "", ArtKey.Night)
    private val track = Track("ytm:v1", "Song", record, 200, listOf("Artist"))

    @Test
    fun theAppsOwnDownloadIsYoutubeAudio() {
        assertTrue(AudioSourceId.YouTubeMusic.isYoutubeMusicAudio)
        assertTrue(AudioSourceId.Downloads.isYoutubeMusicAudio)
        assertFalse(AudioSourceId.LocalFiles.isYoutubeMusicAudio)
        assertFalse(AudioSourceId.MuzoData.isYoutubeMusicAudio)
        assertFalse(AudioSourceId.Palv.isYoutubeMusicAudio)
        assertFalse(AudioSourceId.Qobuz.isYoutubeMusicAudio)
        // A provider nobody resolved is not proof of a YouTube source.
        assertFalse((null as AudioSourceId?).isYoutubeMusicAudio)
    }

    @Test
    fun aListenedDownloadStillCountsForHistory() {
        val outcome = listened(AudioSourceId.Downloads)
        assertTrue("um download é a faixa da conta tocando", outcome.audioFromYoutube)
        assertTrue(SyncHistoryPolicy.eligible(outcome, syncEnabled = true))
    }

    @Test
    fun audioFromAnotherSourceIsNotTheAccountsPlay() {
        val outcome = listened(AudioSourceId.LocalFiles)
        assertFalse(outcome.audioFromYoutube)
        assertFalse(SyncHistoryPolicy.eligible(outcome, syncEnabled = true))
        // The play itself is still counted, and still reads as audio that came from a file.
        assertTrue(outcome.playEvent)
        assertTrue(outcome.otherPlayedMs > 0L)
    }

    @Test
    fun aSwitchToAForeignSourceMidEntryTakesTheEntryOutOfHistory() {
        val tracker = ListeningSessionTracker()
        tracker.begin("entry", track, startedAtMs = 1_000L, privateMode = false)
        tracker.onAudioProvider(track.id, AudioSourceId.Downloads.isYoutubeMusicAudio, nowMs = 1_000L)
        tracker.onProgress(.10f, playing = true, nowMs = 1_000L)
        tracker.onProgress(.15f, playing = true, nowMs = 21_000L)
        tracker.onAudioProvider(track.id, AudioSourceId.Qobuz.isYoutubeMusicAudio, nowMs = 21_000L)
        tracker.onProgress(.20f, playing = true, nowMs = 41_000L)
        val outcome = tracker.finish(nowMs = 41_000L, lastEndedTrackId = null)!!
        // Ends on a YouTube source, but half of the listen came from somewhere else.
        assertFalse(outcome.audioFromYoutube)
        assertFalse(SyncHistoryPolicy.eligible(outcome, syncEnabled = true))
    }

    /** Plays 45 s of a 200 s track through [source], which is over the policy's 30 s threshold. */
    private fun listened(source: AudioSourceId): ListeningSessionOutcome {
        val tracker = ListeningSessionTracker()
        tracker.begin("entry", track, startedAtMs = 1_000L, privateMode = false)
        tracker.onAudioProvider(track.id, source.isYoutubeMusicAudio, nowMs = 1_000L)
        tracker.onProgress(.05f, playing = true, nowMs = 1_000L)
        tracker.onProgress(.25f, playing = true, nowMs = 46_000L)
        return tracker.finish(nowMs = 46_000L, lastEndedTrackId = null)!!
    }
}
