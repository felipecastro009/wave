// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/** Platform audio decoders known to misbehave mid-track; they are filtered out per MIME type. */
@OptIn(UnstableApi::class)
internal object UnsafePlatformDecoders {
    fun isUnsafe(name: String): Boolean {
        val normalized = name.lowercase()
        return normalized == "c2.sec.flac.decoder" ||
            (normalized.startsWith("omx.sec.") && normalized.contains("flac")) ||
            normalized == "c2.qti.alac.sw.decoder"
    }

    fun prefersSoftwareFor(mimeType: String): Boolean =
        mimeType == MimeTypes.AUDIO_FLAC || mimeType == MimeTypes.AUDIO_OPUS

    val selector: MediaCodecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
        val base = if (prefersSoftwareFor(mimeType)) MediaCodecSelector.PREFER_SOFTWARE else MediaCodecSelector.DEFAULT
        val infos: List<MediaCodecInfo> = base.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        if (mimeType == MimeTypes.AUDIO_FLAC || mimeType == MimeTypes.AUDIO_ALAC) {
            infos.filterNot { isUnsafe(it.name) }
        } else {
            infos
        }
    }
}
