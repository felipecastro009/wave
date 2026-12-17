package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Block4IntegrationsTest {

    @Test
    fun localAudioScannerAllowsLosslessAndRestrictsContentUri() {
        assertTrue(LocalAudioScanner.isSupportedAudioFilename("track.flac"))
        assertTrue(LocalAudioScanner.isSupportedAudioFilename("master.WAV"))
        assertFalse(LocalAudioScanner.isSupportedAudioFilename("notes.pdf"))
        assertTrue(LocalAudioScanner.isAllowedLocalMediaUri("content://media/external/audio/media/42"))
        assertFalse(LocalAudioScanner.isAllowedLocalMediaUri("content://com.android.contacts/contacts/1"))
    }

    @Test
    fun lastFmScrobbleRulesAndMd5Signature() {
        assertFalse(LastFmScrobbler.shouldScrobble(playedMs = 20_000L, durationMs = 25_000L)) // < 30s track
        assertFalse(LastFmScrobbler.shouldScrobble(playedMs = 80_000L, durationMs = 200_000L)) // < 50%
        assertTrue(LastFmScrobbler.shouldScrobble(playedMs = 105_000L, durationMs = 200_000L)) // >= 50%
        assertTrue(LastFmScrobbler.shouldScrobble(playedMs = 240_000L, durationMs = 600_000L)) // >= 4 min cap

        val sig = LastFmScrobbler.signParameters(
            mapOf("api_key" to "key123", "method" to "track.scrobble", "format" to "json"),
            sharedSecret = "sec456"
        )
        assertEquals(32, sig.length)
        assertTrue(sig.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun listenBrainzJspfRadioParser() {
        val sample = """
            {
              "payload": {
                "jspf": {
                  "playlist": {
                    "track": [
                      {"title": "Construção", "creator": "Chico Buarque", "identifier": ["https://musicbrainz.org/recording/123"]},
                      {"title": "Águas de Março", "creator": "Elis Regina & Tom Jobim"}
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val parsed = ListenBrainzClient.parseLbRadioPlaylist(sample)
        assertEquals(2, parsed.size)
        assertEquals("Construção", parsed[0].title)
        assertEquals("Chico Buarque", parsed[0].artist)
        assertEquals("https://musicbrainz.org/recording/123", parsed[0].recordingMbid)
    }
}
