package com.wave.music

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C

/** USAGE_MEDIA with music content type, or speech content type for podcast episodes. */
internal fun playbackAudioAttributes(isPodcast: Boolean): AudioAttributes = AudioAttributes.Builder()
    .setUsage(C.USAGE_MEDIA)
    .setContentType(if (isPodcast) C.AUDIO_CONTENT_TYPE_SPEECH else C.AUDIO_CONTENT_TYPE_MUSIC)
    .build()
