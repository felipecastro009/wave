package com.wave.music

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackAudioSupportTest {
    @Test fun podcastUsesSpeechContentType() {
        val a = playbackAudioAttributes(isPodcast = true)
        assertEquals(C.AUDIO_CONTENT_TYPE_SPEECH, a.contentType)
        assertEquals(C.USAGE_MEDIA, a.usage)
    }

    @Test fun musicUsesMusicContentType() {
        val a = playbackAudioAttributes(isPodcast = false)
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, a.contentType)
        assertEquals(C.USAGE_MEDIA, a.usage)
    }
}
