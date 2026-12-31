package com.wave.music

internal enum class ArtistLibraryScope { All, Listened, Saved }

internal enum class HybridArtistSource { Saved, SavedAndListened, Listened }

internal data class HybridLibraryArtist(
    val key: String,
    val displayName: String,
    val source: HybridArtistSource,
    val playCount: Int,
    val affinityScore: Float,
    val artworkUrl: String?,
    val art: ArtKey,
    val record: Record?,
    val isLocalRecord: Boolean,
    val fallbackAlbumId: String? = null
) {
    val isSaved: Boolean get() = source == HybridArtistSource.Saved || source == HybridArtistSource.SavedAndListened
    val isListened: Boolean get() = playCount > 0
}

/**
 * Merges saved library artists with artists the listener actually plays (`UserTasteProfile.topArtists`).
 *
 * Uses existing `DiversityEngine.artistIdentity` normalization so accented names and duos fold to
 * the same key as `play_events`, avoiding duplicates. No schema migration required.
 */
internal fun buildHybridLibraryArtists(
    topArtists: List<ArtistAffinity>,
    historyTracks: List<Track>,
    savedYtmArtists: List<Record>,
    savedLocalArtists: List<Record>,
    savedYtmAlbums: List<Record>
): List<HybridLibraryArtist> {
    val savedByKey = LinkedHashMap<String, Pair<Record, Boolean>>()
    for (artist in savedYtmArtists) {
        val key = DiversityEngine.artistIdentity(artist.artist.ifBlank { artist.name })
        if (key.isNotBlank() && key !in savedByKey) savedByKey[key] = artist to false
    }
    for (artist in savedLocalArtists) {
        val key = DiversityEngine.artistIdentity(artist.artist.ifBlank { artist.name })
        if (key.isNotBlank() && key !in savedByKey) savedByKey[key] = artist to true
    }

    val historyArtByKey = HashMap<String, String>()
    for (track in historyTracks) {
        val url = track.record.artworkUrl?.takeIf { it.isNotBlank() } ?: continue
        val key = DiversityEngine.artistIdentity(track.record.artist)
        if (key.isNotBlank() && key !in historyArtByKey) historyArtByKey[key] = url
    }

    val albumByKey = HashMap<String, Record>()
    for (album in savedYtmAlbums) {
        val key = DiversityEngine.artistIdentity(album.artist)
        if (key.isNotBlank() && key !in albumByKey) albumByKey[key] = album
    }

    val merged = ArrayList<HybridLibraryArtist>()
    val seenKeys = HashSet<String>()

    // Listened artists first, ordered by dual-decay affinity score.
    val sortedListened = topArtists
        .filter { it.artistKey.isNotBlank() && it.playCount > 0 }
        .sortedWith(compareByDescending<ArtistAffinity> { it.combined }.thenByDescending { it.playCount })
    for (affinity in sortedListened) {
        val key = DiversityEngine.artistIdentity(affinity.displayLabel.ifBlank { affinity.artistKey })
        if (key.isBlank() || !seenKeys.add(key)) continue
        val savedEntry = savedByKey[key]
        val savedRecord = savedEntry?.first
        val isLocal = savedEntry?.second ?: false
        val albumFallback = albumByKey[key]
        val displayName = when {
            savedRecord != null -> savedRecord.artist.ifBlank { savedRecord.name }
            else -> affinity.displayLabel.ifBlank { affinity.artistKey }
        }
        val artworkUrl = savedRecord?.artworkUrl?.takeIf { it.isNotBlank() }
            ?: historyArtByKey[key]
            ?: albumFallback?.artworkUrl?.takeIf { it.isNotBlank() }
        merged += HybridLibraryArtist(
            key = key,
            displayName = displayName,
            source = if (savedRecord != null) HybridArtistSource.SavedAndListened else HybridArtistSource.Listened,
            playCount = affinity.playCount,
            affinityScore = affinity.combined,
            artworkUrl = artworkUrl,
            art = savedRecord?.art ?: albumFallback?.art ?: ArtKey.Night,
            record = savedRecord,
            isLocalRecord = isLocal,
            fallbackAlbumId = if (savedRecord == null) albumFallback?.id else null
        )
    }

    // Remaining saved artists with no recorded plays yet.
    for ((key, entry) in savedByKey) {
        if (!seenKeys.add(key)) continue
        val (record, isLocal) = entry
        merged += HybridLibraryArtist(
            key = key,
            displayName = record.artist.ifBlank { record.name },
            source = HybridArtistSource.Saved,
            playCount = 0,
            affinityScore = 0f,
            artworkUrl = record.artworkUrl?.takeIf { it.isNotBlank() },
            art = record.art,
            record = record,
            isLocalRecord = isLocal
        )
    }

    return merged
}

internal fun filterHybridLibraryArtists(
    artists: List<HybridLibraryArtist>,
    scope: ArtistLibraryScope
): List<HybridLibraryArtist> = when (scope) {
    ArtistLibraryScope.All -> artists
    ArtistLibraryScope.Listened -> artists.filter { it.isListened }
    ArtistLibraryScope.Saved -> artists.filter { it.isSaved }
}

internal data class HybridLibraryAlbum(
    val key: String,
    val title: String,
    val artist: String,
    val source: HybridArtistSource,
    val artworkUrl: String?,
    val art: ArtKey,
    val record: Record,
    val isLocalRecord: Boolean
) {
    val isSaved: Boolean get() = source == HybridArtistSource.Saved || source == HybridArtistSource.SavedAndListened
    val isListened: Boolean get() = source == HybridArtistSource.Listened || source == HybridArtistSource.SavedAndListened
    val isNavigableYtmAlbum: Boolean
        get() = record.id.startsWith("MPRE") || record.id.startsWith("OLAK")
}

private fun albumMergeKey(title: String, artist: String): String =
    "${DiversityEngine.artistIdentity(title)}|${DiversityEngine.artistIdentity(artist)}"

/**
 * Merges albums from recent `listening_history` snapshots with saved albums.
 *
 * History order is newest first, so albums the listener actually played surface ahead of older
 * saved albums without requiring a Room migration.
 */
internal fun buildHybridLibraryAlbums(
    historyTracks: List<Track>,
    savedYtmAlbums: List<Record>,
    savedRecordAlbums: List<Record>
): List<HybridLibraryAlbum> {
    val savedById = LinkedHashMap<String, Pair<Record, Boolean>>()
    val savedByKey = LinkedHashMap<String, Pair<Record, Boolean>>()
    for (album in savedRecordAlbums) {
        if (album.id.isNotBlank()) savedById.putIfAbsent(album.id, album to true)
        val k = albumMergeKey(album.name, album.artist)
        if (k != "|") savedByKey.putIfAbsent(k, album to true)
    }
    for (album in savedYtmAlbums) {
        if (album.id.isNotBlank()) savedById.putIfAbsent(album.id, album to false)
        val k = albumMergeKey(album.name, album.artist)
        if (k != "|") savedByKey.putIfAbsent(k, album to false)
    }

    val merged = ArrayList<HybridLibraryAlbum>()
    val seenIds = HashSet<String>()
    val seenKeys = HashSet<String>()

    for (track in historyTracks) {
        if (track.isPodcast) continue
        val rec = track.record
        val title = rec.name.trim()
        if (title.isBlank()) continue
        val artist = rec.artist.ifBlank { track.artistLabel }.trim()
        val key = albumMergeKey(title, artist)
        val savedEntry = savedById[rec.id] ?: savedByKey[key]
        val resolvedRecord = savedEntry?.first ?: rec
        val isLocal = savedEntry?.second ?: false
        val dedupeKey = albumMergeKey(resolvedRecord.name, resolvedRecord.artist)
        if (resolvedRecord.id.isNotBlank() && !seenIds.add(resolvedRecord.id)) continue
        if (dedupeKey != "|" && !seenKeys.add(dedupeKey)) continue
        merged += HybridLibraryAlbum(
            key = resolvedRecord.id.ifBlank { dedupeKey },
            title = resolvedRecord.name,
            artist = resolvedRecord.artist,
            source = if (savedEntry != null) HybridArtistSource.SavedAndListened else HybridArtistSource.Listened,
            artworkUrl = resolvedRecord.artworkUrl?.takeIf { it.isNotBlank() } ?: rec.artworkUrl?.takeIf { it.isNotBlank() },
            art = resolvedRecord.art,
            record = resolvedRecord,
            isLocalRecord = isLocal
        )
    }

    for (album in savedRecordAlbums) {
        val k = albumMergeKey(album.name, album.artist)
        if (album.id.isNotBlank() && !seenIds.add(album.id)) continue
        if (k != "|" && !seenKeys.add(k)) continue
        merged += HybridLibraryAlbum(
            key = album.id.ifBlank { k },
            title = album.name,
            artist = album.artist,
            source = HybridArtistSource.Saved,
            artworkUrl = album.artworkUrl?.takeIf { it.isNotBlank() },
            art = album.art,
            record = album,
            isLocalRecord = true
        )
    }
    for (album in savedYtmAlbums) {
        val k = albumMergeKey(album.name, album.artist)
        if (album.id.isNotBlank() && !seenIds.add(album.id)) continue
        if (k != "|" && !seenKeys.add(k)) continue
        merged += HybridLibraryAlbum(
            key = album.id.ifBlank { k },
            title = album.name,
            artist = album.artist,
            source = HybridArtistSource.Saved,
            artworkUrl = album.artworkUrl?.takeIf { it.isNotBlank() },
            art = album.art,
            record = album,
            isLocalRecord = false
        )
    }

    return merged
}

internal fun filterHybridLibraryAlbums(
    albums: List<HybridLibraryAlbum>,
    scope: ArtistLibraryScope
): List<HybridLibraryAlbum> = when (scope) {
    ArtistLibraryScope.All -> albums
    ArtistLibraryScope.Listened -> albums.filter { it.isListened }
    ArtistLibraryScope.Saved -> albums.filter { it.isSaved }
}
