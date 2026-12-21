package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WaveAudioCacheTest {
    @Test fun formatTagIgnoresSignedUrlNoiseButSeparatesContainersAndLengths() {
        val first = "https://rr1.googlevideo.com/videoplayback?c=VISIONOS&itag=251&mime=audio%2Fwebm&clen=1000000&lmt=123&expire=1&sig=a"
        val sameFile = "https://rr2.googlevideo.com/videoplayback?c=IOS&itag=251&mime=audio%2Fwebm&clen=1000000&lmt=123&expire=2&sig=b"
        val otherLength = "https://rr2.googlevideo.com/videoplayback?c=IOS&itag=251&mime=audio%2Fwebm&clen=999999&lmt=123&expire=2&sig=b"
        val otherItag = "https://rr1.googlevideo.com/videoplayback?c=VISIONOS&itag=140&mime=audio%2Fmp4&clen=1000000&lmt=123"
        assertEquals(WaveAudioCache.formatTagFor(first), WaveAudioCache.formatTagFor(sameFile))
        assertNotEquals(WaveAudioCache.formatTagFor(first), WaveAudioCache.formatTagFor(otherLength))
        assertNotEquals(WaveAudioCache.formatTagFor(first), WaveAudioCache.formatTagFor(otherItag))
        assertNull(WaveAudioCache.formatTagFor("https://provider.example/audio.flac"))
    }
}
