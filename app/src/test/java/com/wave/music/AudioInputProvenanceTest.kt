package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioInputProvenanceTest {
    @Test fun inputDoesNotInventBitDepthAndDoesNotEraseSourceOrLocalState() {
        val selected = AudioStreamInfo("FLAC", 900, true, provider = "local", sampleRateHz = 96_000, bitDepth = 24)
        val measured = AudioStreamInfo("PCM", 0, false, sampleRateHz = 48_000)
        val merged = mergeAudioInputFormat(selected, measured)
        assertEquals("local", merged.provider)
        assertEquals("PCM", merged.codec)
        assertEquals(0, merged.bitrateKbps)
        assertEquals(0, merged.bitDepth)
        assertEquals(48_000, merged.sampleRateHz)
        assertTrue(merged.isOffline && merged.inputDetected)
    }
}
