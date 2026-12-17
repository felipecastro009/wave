package com.wave.music

import androidx.annotation.StringRes
import java.text.Normalizer
import java.util.Locale

/** Search scope chips. Playlists stays because the catalog already returns remote playlists. */
internal enum class SearchScope(@param:StringRes val label: Int) {
    All(R.string.filter_all), Tracks(R.string.songs), Albums(R.string.albums), Artists(R.string.artists),
    Playlists(R.string.playlists), Podcasts(R.string.nav_podcasts), Episodes(R.string.podcasts_episodes);

    fun includes(category: SearchScope) = this == All || this == category
}

/** True only for the chips that route to the podcast-show search; every other scope keeps its current network behaviour. */
internal val SearchScope.usesPodcastSearch get() = this == SearchScope.Podcasts || this == SearchScope.Episodes

/**
 * Podcast shows listed for [scope]: Podcasts merges the searched shows with those derived from episodes; Episodes lists
 * the searched shows only when no episode matched, so a show can still be opened. Other scopes list none.
 */
internal fun podcastShowsForScope(scope: SearchScope, fromTracks: List<Record>, searched: List<Record>, hasEpisodes: Boolean): List<Record> = when (scope) {
    SearchScope.Podcasts -> (searched + fromTracks).distinctBy { it.id }
    SearchScope.Episodes -> if (hasEpisodes) emptyList() else searched.distinctBy { it.id }
    else -> emptyList()
}

/** Tracks visible in [scope]: Músicas hides podcast episodes, Episódios keeps only them, Tudo keeps everything. */
internal fun tracksForScope(tracks: List<Track>, scope: SearchScope): List<Track> = when (scope) {
    SearchScope.All -> tracks
    SearchScope.Tracks -> tracks.filterNot { it.isPodcast }
    SearchScope.Episodes -> tracks.filter { it.isPodcast }
    else -> emptyList()
}

/** Distinct podcast shows already present in the results (derived from episodes; no extra request). */
internal fun podcastShowsFrom(tracks: List<Track>): List<Record> =
    tracks.filter { it.isPodcast && it.podcastShowId() != null }.distinctBy { it.podcastShowId() }.map { it.record }

private fun fold(value: String) =
    Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").trim()

internal sealed interface BestResult {
    data class OfArtist(val artist: Record) : BestResult
    data class OfTrack(val track: Track) : BestResult
}

/**
 * Picks the "Melhor resultado": an artist whose name equals or starts with the query wins; otherwise the first track,
 * but only when its title or credit contains the whole query. Returns null when no hit is clear.
 */
internal fun bestResult(query: String, artists: List<Record>, tracks: List<Track>): BestResult? {
    val term = fold(query)
    if (term.isEmpty()) return null
    artists.firstOrNull { fold(it.artist).startsWith(term) }?.let { return BestResult.OfArtist(it) }
    val top = tracks.firstOrNull { !it.isPodcast } ?: return null
    val matches = fold(top.title).contains(term) || top.artists.any { fold(it).contains(term) }
    return if (matches) BestResult.OfTrack(top) else null
}
