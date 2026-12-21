package com.wave.music

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi

enum class AudioQuality { High, Normal, DataSaver }

enum class EqualizerPreset { Off, Studio, BassBoost, Vocal, Acoustic }

internal data class AudioStreamInfo(
    val codec: String,
    val bitrateKbps: Int,
    val isOffline: Boolean = false,
    val trackId: String? = null,
    val provider: String? = null,
    val format: String? = null,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val matchKind: String? = null,
    val qualityPreference: PlaybackQualityPreference = PlaybackQualityPreference.Automatic,
    /** Set when Lossless had to use a compressed alternative. */
    val fallbackReason: AudioResolutionReason? = null,
    /** Set when no playable source was selected, so the UI can explain why. */
    val resolutionIssue: AudioResolutionReason? = null,
    /** True after Media3 observed the input format of this same playback operation. */
    val inputDetected: Boolean = false,
    val normalizationRequested: Boolean = false,
    val normalizationGain: Float? = null
) {
    val label: String
        get() = buildList {
            if (isOffline) add("OFFLINE")
            if (codec.isNotBlank()) add(codec.uppercase())
            if (bitrateKbps > 0) add("$bitrateKbps KBPS")
        }.joinToString(" · ")
}

/** Apply only the measured input fields; provenance and preferences belong to the selected operation. */
internal fun mergeAudioInputFormat(selected: AudioStreamInfo, detected: AudioStreamInfo): AudioStreamInfo =
    selected.copy(
        codec = detected.codec,
        bitrateKbps = detected.bitrateKbps,
        sampleRateHz = detected.sampleRateHz,
        bitDepth = detected.bitDepth,
        isOffline = selected.isOffline || detected.isOffline,
        resolutionIssue = null,
        inputDetected = true
    )

/**
 * Attenuation only. Provider values are relative offsets, not a calibrated LUFS meter.
 * Unknown, quiet or invalid metadata stays at unity; no positive makeup gain is applied.
 */
internal fun normalizationGain(enabled: Boolean, sourceLoudnessDb: Float?): Float {
    if (!enabled || sourceLoudnessDb == null || !sourceLoudnessDb.isFinite() || sourceLoudnessDb <= 0f) return 1f
    return Math.pow(10.0, (-sourceLoudnessDb / 20.0)).toFloat().coerceIn(0.25f, 1f)
}

/** Drives the existing PCM equalizer without stacking a platform equalizer or gain effect. */
@OptIn(UnstableApi::class)
internal class AudioEffectsController {
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var selectedPreset: EqualizerPreset? = null

    fun apply(audioSessionId: Int, preset: EqualizerPreset) {
        attachedSessionId = audioSessionId
        if (selectedPreset == preset) return
        selectedPreset = preset
        // The PCM processor is session-independent; applying it must not wait for a valid
        // AudioTrack session id (which can arrive after READY through onAudioSessionIdChanged).
        ParametricEqProcessor.shared.setPreset(preset)
    }

    fun release() {
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
        selectedPreset = null
    }
}
