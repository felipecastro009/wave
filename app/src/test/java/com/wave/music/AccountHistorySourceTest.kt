package com.wave.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which sources a play may come from, and which of them the account is told about.
 *
 * Reported by a tester on 2026-12-27, after the release that put plays back into YouTube Music
 * history: "it works, but only with songs I have not downloaded". The app asked whether the audio
 * came from the YouTube Music *provider*, and a download answers no — so every listened download was
 * dropped, including the ones the offline-likes batch downloads by itself, while the same track
 * reached the history whenever it was streamed.
 *
 * The owner settled the rule on 2026-12-27, and it is about the track, not the bytes: when the
 * origin is YouTube Music — the search, the account, a playlist — the play counts whichever source
 * delivered the audio. The stream, the app's own download and a paid source that served that very
 * track are all that track playing; only a file the person imported into the device, matched by
 * title and artist, is a different recording. An https URL the resolver could not attribute counts
 * as well: it is never an imported file.
 *
 * What must not change: the local play is still counted, and the local event still records that the
 * YouTube Music provider was not the one that delivered the audio.
 */
class AccountHistorySourceTest {
    private val record = Record("r", "Album", "Artist", "", ArtKey.Night)
    private val track = Track("ytm:v1", "Song", record, 200, listOf("Artist"))

    @Test
    fun onlyAnImportedFileIsNotTheAccountsPlay() {
        assertTrue(AudioSourceId.YouTubeMusic.belongsToAccountPlayback)
        assertTrue(AudioSourceId.Downloads.belongsToAccountPlayback)
        assertTrue(AudioSourceId.Qobuz.belongsToAccountPlayback)
        assertTrue(AudioSourceId.MuzoData.belongsToAccountPlayback)
        // Palv has no source in the app — its contract keeps it unavailable — but if one ever ships
        // it is a third-party stream, not a file imported from the device.
        assertTrue(AudioSourceId.Palv.belongsToAccountPlayback)
        // https the resolver could not attribute: never a local file, so it counts.
        assertTrue((null as AudioSourceId?).belongsToAccountPlayback)
        assertFalse(AudioSourceId.LocalFiles.belongsToAccountPlayback)
    }

    @Test
    fun theAccountsOwnSourcesStillReadAsYoutubeAudio() {
        assertTrue(AudioSourceId.YouTubeMusic.isYoutubeMusicAudio)
        assertTrue(AudioSourceId.Downloads.isYoutubeMusicAudio)
        assertFalse(AudioSourceId.Qobuz.isYoutubeMusicAudio)
        assertFalse(AudioSourceId.MuzoData.isYoutubeMusicAudio)
        assertFalse(AudioSourceId.LocalFiles.isYoutubeMusicAudio)
    }

    @Test
    fun everySourceButTheImportedFileReachesTheAccount() {
        for (source in listOf(
            AudioSourceId.YouTubeMusic,
            AudioSourceId.Downloads,
            AudioSourceId.Qobuz,
            AudioSourceId.MuzoData,
            null
        )) {
            val outcome = listened(source)
            assertFalse("audio de $source não é arquivo importado", outcome.audioFromLocalFile)
            assertTrue("$source é a faixa da conta tocando", SyncHistoryPolicy.eligible(outcome, syncEnabled = true))
        }
    }

    @Test
    fun aPaidSourceKeepsTheLocalEventHonest() {
        val outcome = listened(AudioSourceId.Qobuz)
        assertTrue(SyncHistoryPolicy.eligible(outcome, syncEnabled = true))
        // The account hears about it, and the app's own record still says the YouTube Music provider
        // did not deliver this audio.
        assertFalse(outcome.audioFromYoutube)
        assertTrue(outcome.otherPlayedMs > 0L)
        assertTrue(outcome.playEvent)
    }

    @Test
    fun anImportedFileIsNotTheAccountsPlay() {
        val outcome = listened(AudioSourceId.LocalFiles)
        assertTrue(outcome.audioFromLocalFile)
        assertFalse(SyncHistoryPolicy.eligible(outcome, syncEnabled = true))
        // The play itself is still counted, and still reads as audio that came from a file.
        assertFalse(outcome.audioFromYoutube)
        assertTrue(outcome.playEvent)
        assertTrue(outcome.otherPlayedMs > 0L)
    }

    @Test
    fun aSwitchToAnImportedFileMidEntryTakesTheEntryOutOfHistory() {
        val tracker = ListeningSessionTracker()
        tracker.begin("entry", track, startedAtMs = 1_000L, privateMode = false)
        tracker.onAudioProvider(track.id, AudioSourceId.Qobuz, nowMs = 1_000L)
        tracker.onProgress(.10f, playing = true, nowMs = 1_000L)
        tracker.onProgress(.15f, playing = true, nowMs = 21_000L)
        tracker.onAudioProvider(track.id, AudioSourceId.LocalFiles, nowMs = 21_000L)
        tracker.onProgress(.20f, playing = true, nowMs = 41_000L)
        val outcome = tracker.finish(nowMs = 41_000L, lastEndedTrackId = null)!!
        assertTrue(outcome.audioFromLocalFile)
        assertFalse(SyncHistoryPolicy.eligible(outcome, syncEnabled = true))
    }

    @Test
    fun aSwitchBackToTheStreamDoesNotRestoreTheEntry() {
        val tracker = ListeningSessionTracker()
        tracker.begin("entry", track, startedAtMs = 1_000L, privateMode = false)
        tracker.onAudioProvider(track.id, AudioSourceId.LocalFiles, nowMs = 1_000L)
        tracker.onProgress(.10f, playing = true, nowMs = 1_000L)
        tracker.onProgress(.15f, playing = true, nowMs = 21_000L)
        tracker.onAudioProvider(track.id, AudioSourceId.YouTubeMusic, nowMs = 21_000L)
        tracker.onProgress(.20f, playing = true, nowMs = 46_000L)
        val outcome = tracker.finish(nowMs = 46_000L, lastEndedTrackId = null)!!
        // Ends on the stream, and the account is still not told: half of it was imported audio.
        assertTrue(outcome.audioFromLocalFile)
        assertFalse(SyncHistoryPolicy.eligible(outcome, syncEnabled = true))
    }

    @Test
    fun aReportThatArrivesBeforeItsEntryStillCounts() {
        // The transport reports the new track's source in the same turn the queue changes, and the
        // collector that opens the entry runs on the next dispatcher hop. The entry must not depend
        // on that order.
        val tracker = ListeningSessionTracker()
        tracker.onAudioProvider(track.id, AudioSourceId.LocalFiles, nowMs = 1_000L)
        tracker.begin("entry", track, startedAtMs = 1_010L, privateMode = false)
        tracker.onProgress(.05f, playing = true, nowMs = 1_010L)
        tracker.onProgress(.20f, playing = true, nowMs = 41_010L)
        val outcome = tracker.finish(nowMs = 41_010L, lastEndedTrackId = null)!!
        assertTrue(outcome.audioFromLocalFile)
        assertFalse(SyncHistoryPolicy.eligible(outcome, syncEnabled = true))
    }

    @Test
    fun anOldReportForTheSameTrackIsNotAdopted() {
        // A different play of the same track, a minute earlier. It says nothing about the audio that
        // is starting now, so the entry falls back to its seed instead of inheriting it.
        val tracker = ListeningSessionTracker()
        tracker.onAudioProvider(track.id, AudioSourceId.LocalFiles, nowMs = 1_000L)
        tracker.begin("entry", track, startedAtMs = 61_000L, privateMode = false)
        tracker.onProgress(.05f, playing = true, nowMs = 61_000L)
        tracker.onProgress(.30f, playing = true, nowMs = 106_000L)
        val outcome = tracker.finish(nowMs = 106_000L, lastEndedTrackId = null)!!
        assertFalse(outcome.audioFromLocalFile)
        assertTrue(SyncHistoryPolicy.eligible(outcome, syncEnabled = true))
    }

    /** Plays 45 s of a 200 s track through [source], which is over the policy's 30 s threshold. */
    private fun listened(source: AudioSourceId?): ListeningSessionOutcome {
        val tracker = ListeningSessionTracker()
        tracker.begin("entry", track, startedAtMs = 1_000L, privateMode = false)
        tracker.onAudioProvider(track.id, source, nowMs = 1_000L)
        tracker.onProgress(.05f, playing = true, nowMs = 1_000L)
        tracker.onProgress(.25f, playing = true, nowMs = 46_000L)
        return tracker.finish(nowMs = 46_000L, lastEndedTrackId = null)!!
    }
}
