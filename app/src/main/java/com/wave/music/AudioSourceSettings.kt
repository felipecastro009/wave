package com.wave.music

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class PlaybackQualityPreference(val key: String) {
    Automatic("automatic"), High("high"), Lossless("lossless");

    companion object {
        fun fromKey(value: String?): PlaybackQualityPreference =
            entries.firstOrNull { it.key == value } ?: Automatic
    }
}

internal enum class AudioSourceId(val key: String) {
    Downloads("downloads"),
    LocalFiles("local_files"),
    YouTubeMusic("youtube_music"),
    Qobuz("qobuz"),
    MuzoData("muzo_data"),
    Palv("palv");

    companion object {
        fun fromKey(value: String): AudioSourceId? = entries.firstOrNull { it.key == value }
    }
}

internal fun ensureQobuzBeforeYouTube(order: List<AudioSourceId>): List<AudioSourceId> {
    val qIdx = order.indexOf(AudioSourceId.Qobuz)
    val yIdx = order.indexOf(AudioSourceId.YouTubeMusic)
    if (qIdx < 0 || yIdx < 0 || qIdx < yIdx) return order
    val updated = order.toMutableList()
    updated.removeAt(qIdx)
    updated.add(yIdx, AudioSourceId.Qobuz)
    return updated
}

internal data class AudioSourceSettings(
    val order: List<AudioSourceId> = listOf(
        AudioSourceId.Downloads,
        AudioSourceId.LocalFiles,
        AudioSourceId.Qobuz,
        AudioSourceId.YouTubeMusic,
        AudioSourceId.MuzoData
    ),
    val enabled: Set<AudioSourceId> = setOf(
        AudioSourceId.Downloads,
        AudioSourceId.LocalFiles,
        AudioSourceId.YouTubeMusic,
        AudioSourceId.Qobuz
    ),
    val quality: PlaybackQualityPreference = PlaybackQualityPreference.Automatic,
    val losslessOnlyOnWifi: Boolean = true,
    val allowFallback: Boolean = true,
    val prioritizeFastStart: Boolean = true,
    val showQualityInfo: Boolean = true
) {
    /** Stable identity for the resolver cache; it deliberately excludes account secrets. */
    fun cacheIdentity(): String = buildString {
        append(quality.key).append('|')
        append(order.joinToString(",") { it.key }).append('|')
        append(enabled.map { it.key }.sorted().joinToString(",")).append('|')
        append(losslessOnlyOnWifi).append('|').append(allowFallback).append('|').append(prioritizeFastStart)
    }
}

/** Per-device source order and policy, separate from the per-account YouTube Music quality. */
internal class AudioSourceSettingsStore(context: Context, prefsName: String = "audio_sources") {
    private val prefs = context.getSharedPreferences(prefsName, 0)
    private val _settings = MutableStateFlow(load())
    val settings = _settings.asStateFlow()

    fun setOrder(order: List<AudioSourceId>) {
        val existing = _settings.value
        val merged = ensureQobuzBeforeYouTube(order.distinct() + existing.order.filterNot { it in order })
        if (merged == existing.order) return
        update { it.copy(order = merged) }
    }

    fun setEnabled(source: AudioSourceId, enabled: Boolean): Boolean {
        val current = _settings.value
        val next = if (enabled) current.enabled + source else current.enabled - source
        if (next.isEmpty()) return false
        if (next == current.enabled) return true
        update { it.copy(enabled = next) }
        return true
    }

    fun setQuality(quality: PlaybackQualityPreference) = update { it.copy(quality = quality) }
    fun setLosslessOnlyOnWifi(enabled: Boolean) = update { it.copy(losslessOnlyOnWifi = enabled) }
    fun setAllowFallback(enabled: Boolean) = update { it.copy(allowFallback = enabled) }
    fun setPrioritizeFastStart(enabled: Boolean) = update { it.copy(prioritizeFastStart = enabled) }
    fun setShowQualityInfo(enabled: Boolean) = update { it.copy(showQualityInfo = enabled) }

    private inline fun update(transform: (AudioSourceSettings) -> AudioSourceSettings) {
        val next = transform(_settings.value)
        if (next == _settings.value) return
        persist(next)
        _settings.value = next
    }

    private fun load(): AudioSourceSettings {
        val defaults = AudioSourceSettings()
        val storedOrder = prefs.getString("order", null)?.split(',')
            ?.mapNotNull(AudioSourceId::fromKey)
            .orEmpty()
        val rawOrder = (storedOrder + defaults.order).distinct()
            .ifEmpty { defaults.order }
        val order = ensureQobuzBeforeYouTube(rawOrder)
        if (storedOrder.isNotEmpty() && order != rawOrder) {
            prefs.edit().putString("order", order.joinToString(",") { it.key }).apply()
        }
        val storedEnabled = prefs.getStringSet("enabled", null)
            ?.mapNotNull(AudioSourceId::fromKey)
            ?.toSet()
        val qobuzSeeded = prefs.getBoolean("qobuz_seeded_v1", false)
        val migratedEnabled = if (storedEnabled != null && !qobuzSeeded) {
            (storedEnabled + AudioSourceId.Qobuz).also {
                prefs.edit()
                    .putStringSet("enabled", it.mapTo(HashSet()) { id -> id.key })
                    .putBoolean("qobuz_seeded_v1", true)
                    .apply()
            }
        } else {
            storedEnabled
        }
        val enabled = migratedEnabled?.takeIf { it.isNotEmpty() }
            ?: defaults.enabled.intersect(order.toSet())
        val safeEnabled = enabled.intersect(order.toSet())
        return AudioSourceSettings(
            order = order,
            enabled = safeEnabled.ifEmpty { setOf(AudioSourceId.YouTubeMusic) },
            quality = PlaybackQualityPreference.fromKey(prefs.getString("quality", null)),
            losslessOnlyOnWifi = prefs.getBoolean("lossless_wifi", defaults.losslessOnlyOnWifi),
            allowFallback = prefs.getBoolean("allow_fallback", defaults.allowFallback),
            prioritizeFastStart = prefs.getBoolean("fast_start", defaults.prioritizeFastStart),
            showQualityInfo = prefs.getBoolean("show_quality", defaults.showQualityInfo)
        )
    }

    private fun persist(settings: AudioSourceSettings) {
        prefs.edit()
            .putString("order", settings.order.joinToString(",") { it.key })
            .putStringSet("enabled", settings.enabled.mapTo(HashSet()) { it.key })
            .putBoolean("qobuz_seeded_v1", true)
            .putString("quality", settings.quality.key)
            .putBoolean("lossless_wifi", settings.losslessOnlyOnWifi)
            .putBoolean("allow_fallback", settings.allowFallback)
            .putBoolean("fast_start", settings.prioritizeFastStart)
            .putBoolean("show_quality", settings.showQualityInfo)
            .apply()
    }
}


/** Enabled sources that can actually contribute audio in the current context. */
internal fun AudioSourceSettings.usableSourceIds(
    registry: AudioSourceRegistry,
    offlineOnly: Boolean,
    downloadsUsable: Boolean,
    localFilesUsable: Boolean,
    youtubeUsable: Boolean,
    muzoConnected: Boolean,
    qobuzUsable: Boolean = true
): List<AudioSourceId> = order.filter { id ->
    val source = registry.source(id) ?: return@filter false
    if (id !in enabled) return@filter false
    if (offlineOnly && source.requiresNetwork) return@filter false
    when (id) {
        AudioSourceId.Downloads -> downloadsUsable
        AudioSourceId.LocalFiles -> localFilesUsable
        AudioSourceId.YouTubeMusic -> youtubeUsable
        AudioSourceId.Qobuz -> qobuzUsable
        AudioSourceId.MuzoData -> muzoConnected
        else -> true
    }
}

/** Count only visible, persisted source switches; used by the compact settings summary. */
internal fun AudioSourceSettings.enabledSourceCount(registry: AudioSourceRegistry): Int =
    registry.orderedVisible().count { it.id in enabled }

/** True when any of the four relevant sound/transition controls is enabled. */
internal fun hasActiveSoundEffects(
    equalizerIsOff: Boolean,
    normalizeLoudness: Boolean,
    crossfadeSeconds: Int,
    skipSilence: Boolean
): Boolean = !equalizerIsOff || normalizeLoudness || crossfadeSeconds > 0 || skipSilence
