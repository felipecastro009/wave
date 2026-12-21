package com.wave.music

import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class DownloadsAudioSource(private val downloads: OfflineDownloadManager) : AudioSource {
    override val id: AudioSourceId = AudioSourceId.Downloads
    override val requiresNetwork: Boolean = false
    override val capabilities: AudioSourceCapabilities = AudioSourceCapabilities(
        streaming = true,
        downloadAllowed = false,
        // A downloaded FLAC/WAV file is playable through the same Media3 local-file
        // transport as the other downloads. Classify the actual record instead of
        // hiding lossless downloads behind a generic capability constant.
        formats = setOf(AudioFileFormat.FLAC, AudioFileFormat.WAV, AudioFileFormat.AAC, AudioFileFormat.MP4),
        supportsLossless = true
    )

    override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
        downloads.ensureLoaded()
        val uri = downloads.localUri(request.track.id) ?: return null
        val record = downloads.record(request.track.id)
        val format = record?.formatName?.let { name -> AudioFileFormat.entries.firstOrNull { it.name == name } }
            ?: AudioFileFormat.fromMimeAndName(record?.mimeType, record?.fileName)
        return ResolvedAudioSource(
            trackId = request.track.id,
            uri = uri,
            provider = AudioSourceId.Downloads,
            format = format.takeIf { it != AudioFileFormat.UNKNOWN } ?: AudioFileFormat.MP4,
            mimeType = record?.mimeType ?: "audio/mp4",
            codec = format.takeIf { it != AudioFileFormat.UNKNOWN }?.label ?: "M4A",
            bitrateKbps = record?.bitrateKbps ?: 0,
            isLocal = true,
            downloadAllowed = false,
            seekable = true,
            matchKind = record?.recordingId?.let { "CATALOG" }
        )
    }
}

internal class LocalFilesAudioSource(private val index: LocalAudioIndexRepository) : AudioSource {
    override val id: AudioSourceId = AudioSourceId.LocalFiles
    override val requiresNetwork: Boolean = false
    override val capabilities: AudioSourceCapabilities = AudioSourceCapabilities(
        streaming = true,
        downloadAllowed = true,
        formats = setOf(
            AudioFileFormat.FLAC,
            AudioFileFormat.WAV,
            AudioFileFormat.ALAC,
            AudioFileFormat.AAC,
            AudioFileFormat.OPUS,
            AudioFileFormat.MP3,
            AudioFileFormat.VORBIS
        ),
        supportsLossless = true,
        supportsHiRes = false,
        supportsIsrc = false,
        supportsId = false,
        supportsMetadata = true
    )

    override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
        if (!index.hasPermission()) return null
        if (request.track.id.startsWith(LocalAudioScanner.LOCAL_PREFIX)) {
            val mediaId = request.track.id.removePrefix(LocalAudioScanner.LOCAL_PREFIX).toLongOrNull()
            val entry = if (mediaId != null) {
                index.loadEntries().firstOrNull { it.mediaId == mediaId }
            } else null
            val uri = entry?.uri ?: LocalAudioScanner.contentUriForTrackId(request.track.id) ?: return null
            return ResolvedAudioSource(
                trackId = request.track.id,
                uri = uri,
                provider = AudioSourceId.LocalFiles,
                format = entry?.format?.takeIf { it != AudioFileFormat.UNKNOWN },
                mimeType = entry?.mimeType,
                codec = entry?.format?.takeIf { it != AudioFileFormat.UNKNOWN }?.label,
                bitrateKbps = entry?.bitrateKbps ?: 0,
                sampleRateHz = entry?.sampleRateHz ?: 0,
                bitDepth = entry?.bitDepth ?: 0,
                isLocal = true,
                downloadAllowed = true,
                seekable = true,
                matchKind = if (entry != null) LocalMatchKind.RecordingIdentity.name else null
            )
        }
        val match = LocalAudioMatcher.findBest(request.track, index.loadEntries(), request.qualityPreference) ?: return null
        val entry = match.entry
        val format = entry.format
        return ResolvedAudioSource(
            trackId = request.track.id,
            uri = entry.uri,
            provider = AudioSourceId.LocalFiles,
            format = format.takeIf { it != AudioFileFormat.UNKNOWN },
            mimeType = entry.mimeType,
            codec = format.takeIf { it != AudioFileFormat.UNKNOWN }?.label,
            bitrateKbps = entry.bitrateKbps,
            sampleRateHz = entry.sampleRateHz,
            bitDepth = entry.bitDepth,
            isLocal = true,
            downloadAllowed = true,
            seekable = true,
            matchKind = match.kind.name,
            recordingId = "${recordingTitleKey(request.track)}|${recordingArtistKey(request.track)}|${recordingVersionKey(request.track)}"
        )
    }
}

internal class YouTubeMusicAudioSource(
    private val provider: YouTubeMusicProvider?,
    private val newPipeFallback: NewPipeAudioFallback? = null
) : AudioSource {
    override val id: AudioSourceId = AudioSourceId.YouTubeMusic
    override val requiresNetwork: Boolean = true
    override val capabilities: AudioSourceCapabilities = AudioSourceCapabilities(
        streaming = true,
        downloadAllowed = true,
        formats = setOf(AudioFileFormat.AAC, AudioFileFormat.OPUS, AudioFileFormat.MP4),
        supportsLossless = false,
        supportsHiRes = false,
        supportsIsrc = false,
        supportsId = true,
        supportsMetadata = true
    )

    override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
        val source = provider ?: return null
        if (!request.track.id.startsWith(YTM_PREFIX)) return null
        val format = if (request.forceNewPipeFallback) null else source.streamFormat(
            request.track,
            request.youtubeQuality,
            excludeUri = request.excludeUri,
        )
        if (format != null) {
            val mime = format.mimeType.lowercase(Locale.ROOT)
            val fileFormat = when {
                "opus" in mime || "webm" in mime -> AudioFileFormat.OPUS
                "mp4" in mime || "m4a" in mime || "aac" in mime -> AudioFileFormat.AAC
                else -> AudioFileFormat.UNKNOWN
            }
            val codec = when (fileFormat) {
                AudioFileFormat.OPUS -> "OPUS"
                AudioFileFormat.AAC -> "AAC"
                else -> "AUDIO"
            }
            val expires = format.url.toHttpUrlOrNull()?.queryParameter("expire")?.toLongOrNull()?.times(1_000L)
            return ResolvedAudioSource(
                trackId = request.track.id,
                uri = format.url,
                provider = AudioSourceId.YouTubeMusic,
                format = fileFormat.takeIf { it != AudioFileFormat.UNKNOWN },
                mimeType = format.mimeType,
                codec = codec,
                bitrateKbps = (format.bitrate / 1_000).coerceAtLeast(0),
                expiresAtMs = expires,
                isLocal = false,
                downloadAllowed = true,
                seekable = true,
                matchKind = "CATALOG"
            )
        }
        if (!request.allowNewPipeFallback) return null
        val candidate = newPipeFallback?.resolve(
            request.track.id.removePrefix(YTM_PREFIX),
            request.youtubeQuality,
            request.excludeUri
        ) ?: return null
        val mime = candidate.mimeType.lowercase(Locale.ROOT)
        val codec = candidate.codec.lowercase(Locale.ROOT)
        val fileFormat = when {
            "opus" in codec || "opus" in mime || "webm" in mime -> AudioFileFormat.OPUS
            "vorbis" in codec || "ogg" in mime -> AudioFileFormat.VORBIS
            "aac" in codec || "mp4" in mime || "m4a" in mime -> AudioFileFormat.AAC
            "mpeg" in mime || "mp3" in codec -> AudioFileFormat.MP3
            else -> AudioFileFormat.UNKNOWN
        }
        return ResolvedAudioSource(
            trackId = request.track.id,
            uri = candidate.url,
            provider = AudioSourceId.YouTubeMusic,
            format = fileFormat.takeIf { it != AudioFileFormat.UNKNOWN },
            mimeType = candidate.mimeType,
            codec = candidate.codec,
            bitrateKbps = candidate.bitrateKbps,
            expiresAtMs = candidate.expiresAtMs,
            isLocal = false,
            downloadAllowed = true,
            seekable = true,
            matchKind = "NEWPIPE",
            streamOrigin = AudioStreamOrigin.NewPipe
        )
    }
}


/** Muzo Data is an opt-in, paid-credit source. The API key stays in its isolated store and CDN header isolation. */
internal class MuzoDataAudioSource(private val manager: MuzoDataManager) : AudioSource {
    override val id: AudioSourceId = AudioSourceId.MuzoData
    override val requiresNetwork: Boolean = true
    override val costsCredits: Boolean = true
    override val capabilities: AudioSourceCapabilities = AudioSourceCapabilities(
        streaming = true,
        downloadAllowed = false,
        formats = setOf(AudioFileFormat.FLAC, AudioFileFormat.AAC),
        supportsLossless = true,
        supportsHiRes = false,
        supportsIsrc = false,
        supportsId = true,
        supportsMetadata = true,
        authRequired = true
    )

    override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
        if (!manager.isConfigured() || !manager.isConnected() || !manager.isCreditConsentGranted() || !request.allowNetwork) return null
        if (request.requiresPaidLosslessPromotion && !manager.isLosslessPromotionConsentGranted()) return null
        if (!request.track.id.startsWith(YTM_PREFIX)) return null
        // Lossless-capable Muzo is a mixed source. Outside Wi-Fi, when lossless is restricted,
        // ask for its compressed representation instead of requesting FLAC and discarding it.
        val allowLosslessStream = !(request.losslessOnlyOnWifi && !request.onWifi)
        val preferLossless = request.qualityPreference != PlaybackQualityPreference.Automatic && allowLosslessStream
        return when (val result = manager.resolveStream(
            trackId = request.track.id,
            preferLossless = preferLossless,
            allowFallback = request.allowFallback,
            excludeUri = request.excludeUri,
            allowNetwork = request.allowNetwork && request.allowPaidNetworkCall,
            requireLosslessPromotionConsent = request.requiresPaidLosslessPromotion
        )) {
            is MuzoResult.Success -> {
                val selected = result.value
                ResolvedAudioSource(
                    trackId = request.track.id,
                    uri = selected.url,
                    provider = AudioSourceId.MuzoData,
                    format = selected.format,
                    mimeType = selected.mimeType,
                    codec = selected.codec,
                    isLocal = false,
                    downloadAllowed = false,
                    seekable = true,
                    matchKind = "CATALOG"
                )
            }
            is MuzoResult.Failure -> {
                // Prefetch and transport recovery must not turn a cache miss into a paid call
                // or a health penalty. They simply have no Muzo candidate.
                if (!request.allowPaidNetworkCall) return null
                if (result.reason == MuzoFailureReason.Unavailable) return null
                throw MuzoApiException(result.reason, result.retryAfterMs)
            }
        }
    }
}
