package com.wave.music

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class PlaybackSessionCheckpoint(
    val scope: String,
    val tracks: List<String>,
    val entryIds: List<String>,
    val originalOrder: List<String>,
    val selectedEntry: String,
    val positionMs: Long?,
    val fraction: Float,
    val repeat: String,
    val shuffled: Boolean,
    val fromLabel: String?,
    val fromRoute: String?
)

internal fun encodePlaybackCheckpoint(value: PlaybackSessionCheckpoint): String = Json.encodeToString(value)

internal fun decodePlaybackCheckpoint(raw: String?, scope: String): PlaybackSessionCheckpoint? {
    val state = raw?.let { runCatching { Json.decodeFromString<PlaybackSessionCheckpoint>(it) }.getOrNull() } ?: return null
    return state.takeIf {
        it.scope == scope && it.tracks.isNotEmpty() && it.tracks.size == it.entryIds.size &&
            it.entryIds.toSet().size == it.entryIds.size && it.entryIds.none(String::isBlank) &&
            it.selectedEntry in it.entryIds && it.fraction.isFinite() && it.fraction in 0f..1f &&
            (it.positionMs == null || it.positionMs >= 0L) && RepeatMode.entries.any { mode -> mode.name == it.repeat }
    }
}
