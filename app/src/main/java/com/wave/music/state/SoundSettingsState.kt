package com.wave.music

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class SoundSettingsState(
    private val preferences: SharedPreferences,
    private val onSkipSilenceChanged: (Boolean) -> Unit,
    private val onAudioEffectsChanged: (EqualizerPreset, Boolean) -> Unit,
    private val onCrossfadeChanged: (Int) -> Unit
) {
    private val _skipSilence = MutableStateFlow(preferences.getBoolean(KEY_SKIP_SILENCE, false))
    val skipSilence = _skipSilence.asStateFlow()

    private val _equalizerPreset = MutableStateFlow(
        runCatching { EqualizerPreset.valueOf(preferences.getString(KEY_EQ_PRESET, EqualizerPreset.Off.name).orEmpty()) }
            .getOrDefault(EqualizerPreset.Off)
    )
    val equalizerPreset = _equalizerPreset.asStateFlow()

    private val _normalizeLoudness = MutableStateFlow(preferences.getBoolean(KEY_NORMALIZE_LOUDNESS, false))
    val normalizeLoudness = _normalizeLoudness.asStateFlow()

    private val _crossfadeSeconds = MutableStateFlow(preferences.getInt(KEY_CROSSFADE_SECONDS, 0).coerceIn(0, 12))
    val crossfadeSeconds = _crossfadeSeconds.asStateFlow()

    fun setSkipSilence(enabled: Boolean) {
        if (enabled == _skipSilence.value) return
        preferences.edit().putBoolean(KEY_SKIP_SILENCE, enabled).apply()
        _skipSilence.value = enabled
        onSkipSilenceChanged(enabled)
    }

    fun setEqualizerPreset(preset: EqualizerPreset) {
        if (preset == _equalizerPreset.value) return
        preferences.edit().putString(KEY_EQ_PRESET, preset.name).apply()
        _equalizerPreset.value = preset
        onAudioEffectsChanged(preset, _normalizeLoudness.value)
    }

    fun setNormalizeLoudness(enabled: Boolean) {
        if (enabled == _normalizeLoudness.value) return
        preferences.edit().putBoolean(KEY_NORMALIZE_LOUDNESS, enabled).apply()
        _normalizeLoudness.value = enabled
        onAudioEffectsChanged(_equalizerPreset.value, enabled)
    }

    fun setCrossfadeSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(0, 12)
        if (clamped == _crossfadeSeconds.value) return
        preferences.edit().putInt(KEY_CROSSFADE_SECONDS, clamped).apply()
        _crossfadeSeconds.value = clamped
        onCrossfadeChanged(clamped)
    }

    private companion object {
        const val KEY_SKIP_SILENCE = "skip_silence"
        const val KEY_EQ_PRESET = "eq_preset"
        const val KEY_NORMALIZE_LOUDNESS = "normalize_loudness"
        const val KEY_CROSSFADE_SECONDS = "crossfade_seconds"
    }
}
