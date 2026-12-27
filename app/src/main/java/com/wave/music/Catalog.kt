package com.wave.music

import kotlinx.coroutines.yield
import java.text.Normalizer
import java.util.Locale

// Neutral artwork key: the domain names the art, the UI layer resolves it to a drawable (artDrawable).
enum class ArtKey { Jade, Mustard, Amber, Neon, Night, Focus }

private val YOUTUBE_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

/**
 * Deterministic cover for a YouTube video: every video id has at least `hqdefault`, so a shelf that
 * arrived without a thumbnail still gets real artwork instead of the generated placeholder.
 */
internal fun youtubeVideoThumbnail(videoId: String?): String? =
    videoId?.trim()?.takeIf { YOUTUBE_VIDEO_ID.matches(it) }
        ?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }

// [artworkUrl] is the official cover (YouTube Music pilot, DEC-RAES-019); null keeps the generated art.
data class Record(val id: String, val name: String, val artist: String, val genre: String, val art: ArtKey, val artworkUrl: String? = null)
data class Track(
    val id: String, val title: String, val record: Record, val seconds: Int,
    val artists: List<String> = listOf(record.artist),
    val artwork: ArtKey? = record.art,
    val available: Boolean = true,
    val isPodcast: Boolean = false
) {
    // Blank when no artist is credited; the UI shows the localized fallback (R.string.unknown_artist).
    val artistLabel get() = artists.joinToString(", ")
    val durationLabel get() = if (seconds > 0) formatTime(seconds) else "—"
}

/**
 * One row of a playlist. [id] names the *occurrence*, not the track: a playlist may hold the same
 * video twice, and now that pages are read whole, both rows are on screen.
 *
 * [setVideoId] is YouTube's own name for that occurrence. It is what a removal has to carry — the
 * video id alone matches every copy of the track, and removing by it deletes all of them at once.
 */
data class TrackEntry(val id: String, val track: Track, val setVideoId: String? = null)

data class EpisodeContext(
    val description: String? = null,
    val chapters: List<String> = emptyList(),
    val transcript: String? = null,
    val transcriptCues: List<TranscriptCue> = emptyList()
)

data class RemoteMoodGenre(
    val title: String,
    val colorArgb: Long,
    val params: String? = null
)

data class AccountProfile(
    val name: String,
    val handle: String? = null,
    val avatarUrl: String? = null,
    val isPremium: Boolean = false
)

data class CatalogPage<T>(val items: List<T>, val nextOffset: Int?)

data class RemotePlaylist(
    val record: Record,
    val entries: List<TrackEntry>,
    val releaseYear: String? = null,
    val description: String? = null,
    /** The signed-in account may edit this playlist's membership, as reported by the playlist header. */
    val editable: Boolean = false
)
data class CatalogSearch(val tracks: List<Track>, val collections: List<Record>, val artists: List<Record>)

// Opaque continuation token: callers only hand it back to the repository that produced it.
@JvmInline value class CatalogCursor internal constructor(internal val token: String)

sealed interface CatalogResult<out T> {
    data class Success<T>(val items: List<T>, val next: CatalogCursor?) : CatalogResult<T>
    object Empty : CatalogResult<Nothing>
    object Offline : CatalogResult<Nothing>
    // Remote provider states: HTTP 503, HTTP 429, unparseable body and missing configuration stay distinguishable.
    object ServiceUnavailable : CatalogResult<Nothing>
    object RateLimited : CatalogResult<Nothing>
    object InvalidResponse : CatalogResult<Nothing>
    object NotConfigured : CatalogResult<Nothing>
    data class Failure(val reason: String) : CatalogResult<Nothing>
}

// Library keys live in separate typed spaces (track:, album:, artist:), so a track, an album and an artist never share a key.
// Artist keys use the artist name, never the id of a Record.
enum class LibraryKind { Track, Album, Artist }
fun libraryKey(kind: LibraryKind, id: String) = "${kind.name.lowercase(Locale.ROOT)}:$id"

const val CATALOG_PAGE_SIZE = 50

// Pages a local list behind the suspend contract; yield() keeps every query cooperatively cancellable.
private suspend fun <T> localPage(cursor: CatalogCursor?, limit: Int, load: () -> List<T>): CatalogResult<T> {
    require(limit > 0)
    val offset = if (cursor == null) 0
        else cursor.token.toIntOrNull()?.takeIf { it >= 0 } ?: return CatalogResult.Failure("Cursor inválido")
    yield()
    val all = load()
    yield()
    if (all.isEmpty()) return CatalogResult.Empty
    val start = offset.coerceAtMost(all.size)
    val end = minOf(all.size, start + limit)
    return CatalogResult.Success(all.subList(start, end), CatalogCursor(end.toString()).takeIf { end < all.size })
}

interface CatalogRepository {
    val records: List<Record>
    val tracks: List<Track>
    fun entriesFor(record: Record): List<TrackEntry>
    fun tracksFor(record: Record): List<Track>
    fun search(query: String): List<Track>
    fun matches(query: String, metadata: String): Boolean

    fun results(query: String): CatalogSearch = CatalogSearch(
        search(query),
        records.filter { matches(query, it.name) },
        records.filter { matches(query, it.artist) }
    )

    fun suggestions(query: String, recent: List<String>, limit: Int): List<String> {
        if (query.isBlank()) return emptyList()
        return sequence {
            yieldAll(recent)
            yieldAll(tracks.map { it.title })
            for (record in records) {
                yield(record.name)
                yield(record.artist)
            }
        }.filter { matches(query, it) && !matches(it, query) }.distinct().take(limit).toList()
    }

    fun searchPage(query: String, offset: Int, limit: Int): CatalogPage<Track> {
        require(offset >= 0 && limit > 0)
        val matching = search(query)
        val start = offset.coerceAtMost(matching.size)
        val end = start + limit.coerceAtMost(matching.size - start)
        return CatalogPage(matching.subList(start, end), end.takeIf { it < matching.size })
    }

    suspend fun searchTracks(query: String, cursor: CatalogCursor? = null, limit: Int = CATALOG_PAGE_SIZE): CatalogResult<Track> =
        localPage(cursor, limit) { search(query) }

    suspend fun artistReleases(artist: String, cursor: CatalogCursor? = null, limit: Int = CATALOG_PAGE_SIZE): CatalogResult<Record> =
        localPage(cursor, limit) { records.filter { it.artist == artist } }

    suspend fun releaseEntries(releaseId: String, cursor: CatalogCursor? = null, limit: Int = CATALOG_PAGE_SIZE): CatalogResult<TrackEntry> =
        localPage(cursor, limit) { records.find { it.id == releaseId }?.let(::entriesFor).orEmpty() }

    suspend fun searchReleases(query: String, cursor: CatalogCursor? = null, limit: Int = CATALOG_PAGE_SIZE): CatalogResult<Record> =
        localPage(cursor, limit) { records.filter { matches(query, it.name) } }

    suspend fun searchArtists(query: String, cursor: CatalogCursor? = null, limit: Int = CATALOG_PAGE_SIZE): CatalogResult<Record> =
        localPage(cursor, limit) { records.filter { matches(query, it.artist) } }

    suspend fun searchPlaylists(query: String): CatalogResult<Record> = CatalogResult.NotConfigured

    suspend fun playlist(id: String, cursor: CatalogCursor? = null): CatalogResult<RemotePlaylist> =
        CatalogResult.NotConfigured

    // Release page with credits and entries; only remote providers carry these metadata.
    suspend fun release(releaseId: String): CatalogResult<RemoteRelease> = CatalogResult.NotConfigured

    fun artistIdFor(trackId: String): String? = null
    fun albumIdFor(trackId: String): String? = null
    suspend fun artistPage(browseId: String): CatalogResult<RemoteArtistPage> = CatalogResult.NotConfigured
    suspend fun resolveArtistPageByName(name: String): CatalogResult<RemoteArtistPage> = CatalogResult.NotConfigured
    suspend fun homeFeed(params: String? = null, forceRefresh: Boolean = false): RemoteHomeFeed = RemoteHomeFeed()
    suspend fun homeContinuation(token: String): RemoteHomeFeed = RemoteHomeFeed()
    suspend fun podcastsFeed(forceRefresh: Boolean = false): RemoteHomeFeed = RemoteHomeFeed()
    suspend fun accountPodcasts(): List<Record> = emptyList()
    suspend fun searchPodcasts(query: String): List<Record> = emptyList()
    suspend fun episodeContext(trackId: String, withTimedCues: Boolean = false): EpisodeContext? = null
    suspend fun moodsAndGenres(): List<RemoteMoodGenre> = emptyList()
    suspend fun genreTracks(title: String, params: String? = null): List<Track> = emptyList()
    suspend fun accountProfile(): AccountProfile? = null
    suspend fun accountHistory(): List<Track> = emptyList()
    suspend fun accountPlaylists(): List<Record> = emptyList()
    suspend fun accountLikedSongs(): List<Track> = emptyList()
    /** One page of the account's liked videos; a non-null cursor is an opaque continuation token. */
    suspend fun accountLikedSongsPage(cursor: CatalogCursor?): CatalogResult<Track> = accountLikedSongsResult()
    suspend fun accountAlbums(): List<Record> = emptyList()
    suspend fun accountArtists(): List<Record> = emptyList()
    suspend fun accountPlaylistsResult(): CatalogResult<Record> =
        accountPlaylists().let { if (it.isEmpty()) CatalogResult.Empty else CatalogResult.Success(it, null) }
    suspend fun accountLikedSongsResult(): CatalogResult<Track> =
        accountLikedSongs().let { if (it.isEmpty()) CatalogResult.Empty else CatalogResult.Success(it, null) }
    suspend fun accountAlbumsResult(): CatalogResult<Record> =
        accountAlbums().let { if (it.isEmpty()) CatalogResult.Empty else CatalogResult.Success(it, null) }
    suspend fun accountArtistsResult(): CatalogResult<Record> =
        accountArtists().let { if (it.isEmpty()) CatalogResult.Empty else CatalogResult.Success(it, null) }
    suspend fun searchSuggestions(input: String): List<String> = emptyList()
    suspend fun ytmLyrics(trackId: String): String? = null
    suspend fun rateSong(trackId: String, liked: Boolean): Boolean = false
    suspend fun setSubscription(channelId: String, subscribe: Boolean): Boolean = false
    suspend fun createRemotePlaylist(title: String, trackIds: List<String>): String? = null
    suspend fun themeFeed(theme: String): RemoteHomeFeed = RemoteHomeFeed()
    suspend fun recommendations(trackId: String): List<Track> = emptyList()
    suspend fun curatedRecommendations(
        seeds: List<Track>,
        excludeIds: Set<String> = emptySet(),
        limit: Int = 12
    ): List<Track> = emptyList()
}

// Deterministic offline provider used by the prototype and its fixtures.
object Catalog : CatalogRepository {
    override val records = listOf(
        Record("horizonte", "Horizonte Submerso", "Céu & Bogarins", "Indie MPB", ArtKey.Jade),
        Record("mostarda", "Mostarda & Vinil", "Rádio Wave", "MPB", ArtKey.Mustard),
        Record("acustico", "Acústico & Brisa", "Lucas Veloso", "Folk", ArtKey.Amber),
        Record("neon", "Maré de Neon", "Silva Norte", "Eletrônica", ArtKey.Neon)
    )
    private val playlistArtists = listOf(
        listOf("Lina Moura"), listOf("Grupo Girassol"), listOf("Tom Valença", "Lina Moura"),
        listOf("Céu & Bogarins"), listOf("Bento Luz"), emptyList()
    )
    private val playlistArtwork = listOf(
        ArtKey.Night, ArtKey.Amber, ArtKey.Focus,
        ArtKey.Jade, ArtKey.Neon, null
    )
    private val artistArtwork = listOf(ArtKey.Amber, ArtKey.Focus, ArtKey.Neon, ArtKey.Jade)
    override val tracks = listOf(
        listOf("Maré de Esmeralda", "Brisa de Petróleo", "Farol do Atlântico", "Espelho D’Água", "Sinal de Neblina", "Corais Noturnos"),
        listOf("Sol de Outono", "Café com Vinil", "Brisa da Guanabara (Sessão Acústica ao Entardecer, Edição Estendida)", "Horas Douradas", "Samba em Dó Menor", "Maré Mansa"),
        listOf("Vento Sul", "Acústico na Estrada", "Rádio Baixo", "Janela Aberta"),
        listOf("Cidade à Meia-Noite", "Frequência Urbana", "Luzes de Mercúrio", "Depois da Chuva")
    ).flatMapIndexed { group, titles ->
        titles.mapIndexed { index, title ->
            val record = records[group]
            val track = Track("${record.id}-$index", title, record, 202 + (index * 37 + group * 11) % 88)
            when (record.id) {
                "mostarda" -> track.copy(
                    artists = playlistArtists[index],
                    artwork = playlistArtwork[index],
                    seconds = if (index == 5) 0 else track.seconds,
                    available = index != 5
                )
                "acustico" -> track.copy(artwork = artistArtwork[index])
                else -> track
            }
        }
    }

    private val playlistEntries = tracks.filter { it.record.id == "mostarda" }
        .mapIndexed { index, track -> TrackEntry("mostarda:${index + 1}", track) }

    override fun entriesFor(record: Record) = if (record.id == "mostarda") playlistEntries
        else tracksFor(record).map { TrackEntry(it.id, it) }

    override fun tracksFor(record: Record) = tracks.filter { it.record == record }
    override fun search(query: String): List<Track> = tracks.filter { track ->
        matches(query, "${track.title} ${track.artistLabel} ${track.record.name} ${track.record.artist} ${track.record.genre}")
    }

    override fun matches(query: String, metadata: String) = textMatches(query, metadata)
}

// Provider-neutral text matching: every query term appears in the metadata, ignoring case and accents.
fun textMatches(query: String, metadata: String): Boolean {
    val terms = normalized(query).split(Regex("\\s+")).filter(String::isNotEmpty)
    val text = normalized(metadata)
    return terms.all { it in text }
}

private fun normalized(value: String) =
    Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

internal fun Iterable<Track>.uniqueSuggestions(
    existing: List<Track> = emptyList(),
    limit: Int = Int.MAX_VALUE,
    excludedIds: Set<String> = emptySet()
): List<Track> {
    val identity = RecordingIdentitySet()
    existing.forEach(identity::add)
    val seedAllowsLowValue = existing.any { DiversityEngine.isLowValueVariant(it.title) }
    return buildList {
        for (track in this@uniqueSuggestions) {
            if (size >= limit) break
            if (track.id in excludedIds) continue
            if (!track.available || track.isPodcast) continue
            if (!seedAllowsLowValue && DiversityEngine.isLowValueVariant(track.title)) continue
            if (!identity.add(track)) continue
            add(track)
        }
    }
}

// A recording match needs title, shared artist credit and compatible playing time.
internal fun matchingRecording(track: Track, candidates: List<Track>): Track? {
    if (track.seconds <= 0 || track.title.isBlank() || track.artists.none(String::isNotBlank)) return null
    val title = normalized(track.title.trim())
    val artists = track.artists.filter(String::isNotBlank).map { normalized(it.trim()) }.toSet()
    val matches = candidates.filter { candidate ->
        candidate.available && candidate.seconds > 0 &&
            kotlin.math.abs(candidate.seconds - track.seconds) <= 3 &&
            normalized(candidate.title.trim()) == title &&
            candidate.artists.any { normalized(it.trim()) in artists }
    }.distinctBy(Track::id)
    val album = normalized(track.record.name.trim())
    val sameAlbum = matches.filter { album.isNotEmpty() && normalized(it.record.name.trim()) == album }
    return (sameAlbum.ifEmpty { matches }).singleOrNull()
}

internal fun sameMusicCredit(first: String, second: String): Boolean =
    first.isNotBlank() && second.isNotBlank() && normalized(first.trim()) == normalized(second.trim())
