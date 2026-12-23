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

/**
 * A restored track whose cover URL did not survive the save gets it back from its video id.
 *
 * The URL is what makes a cover appear at all: without it the player keeps the track's art key and
 * draws the artwork the build ships with, so every track of a restored queue looks the same — the
 * screenshots that reported this showed two different songs under the same bundled image. YouTube
 * publishes a stable cover per video id, so the URL can be rebuilt offline, without a search and
 * without the catalogue coming back. Checkpoints written by older builds carry no URL at all, and
 * this is what repairs them instead of leaving the fix to the next new search.
 *
 * A local file has no video id and is left alone: guessing a cover for it would be a wrong cover.
 */
internal fun Track.withRestoredArtwork(): Track {
    if (record.artworkUrl != null) return this
    val cover = youtubeVideoThumbnail(id.removePrefix(YTM_PREFIX)) ?: return this
    return copy(record = record.copy(artworkUrl = cover))
}

internal fun decodePlaybackCheckpoint(raw: String?, scope: String): PlaybackSessionCheckpoint? {
    val state = raw?.let { runCatching { Json.decodeFromString<PlaybackSessionCheckpoint>(it) }.getOrNull() } ?: return null
    return state.takeIf {
        it.scope == scope && it.tracks.isNotEmpty() && it.tracks.size == it.entryIds.size &&
            it.entryIds.toSet().size == it.entryIds.size && it.entryIds.none(String::isBlank) &&
            it.selectedEntry in it.entryIds && it.fraction.isFinite() && it.fraction in 0f..1f &&
            (it.positionMs == null || it.positionMs >= 0L) && RepeatMode.entries.any { mode -> mode.name == it.repeat }
    }
}
