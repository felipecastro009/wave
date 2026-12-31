// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Wave
// YouTube Music provider: pure native Kotlin InnerTube + visionOS / ANDROID_VR direct player clients.
// Anonymous by default; stream resolution uses the signed-in session only when one exists.
package com.wave.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

const val YTM_PREFIX = "ytm:"

data class YtmSong(
    val videoId: String, val title: String, val artists: List<String>, val album: String?, val seconds: Int,
    val thumbnail: String? = null, val artistId: String? = null, val albumId: String? = null,
    /** YouTube's id for this *occurrence* in a playlist; null outside one. */
    val setVideoId: String? = null
)

// Widest thumbnail offered (url to width; unknown width is negative). The URL is used as is, never resized up.
internal fun bestThumbnail(thumbnails: List<Pair<String, Int>>): String? =
    thumbnails.filter { it.first.isNotBlank() }.maxByOrNull { it.second }?.first

/** One audio format offered for a video; [drm] marks formats with DRM families, which are never played. */
data class YtmFormat(
    val url: String,
    val mimeType: String,
    val bitrate: Int,
    val drm: Boolean,
    val headers: Map<String, String> = emptyMap(),
    val profileId: String? = null
)

/** Network side of the provider; the app uses native InnerTube/visionOS, JVM tests use a fake (no real network). */
interface YouTubeMusicBackend {
    suspend fun search(query: String): List<YtmSong>
    suspend fun searchPlaylists(query: String): List<Record> = emptyList()
    suspend fun searchPodcasts(query: String): List<Record> = emptyList()
    suspend fun searchAlbums(query: String): List<Record> = emptyList()
    suspend fun searchArtists(query: String): List<Record> = emptyList()
    suspend fun artistArtwork(channelId: String): String? = null
    suspend fun artistChannelMeta(channelId: String): Pair<String?, String?> = artistArtwork(channelId) to null
    suspend fun artistPage(browseId: String): RemoteArtistPage? = null
    suspend fun artistPage(browseId: String, cookie: String?): RemoteArtistPage? = artistPage(browseId)
    suspend fun homeFeed(params: String? = null, cookie: String? = null): RemoteHomeFeed = RemoteHomeFeed()
    suspend fun homeContinuation(token: String, cookie: String? = null): RemoteHomeFeed = RemoteHomeFeed()
    suspend fun podcastsFeed(cookie: String? = null): RemoteHomeFeed = RemoteHomeFeed()
    suspend fun accountPodcasts(cookie: String? = null): List<Record> = emptyList()
    suspend fun episodeContext(videoId: String, withTimedCues: Boolean = false): EpisodeContext? = null
    suspend fun moodsAndGenres(): List<RemoteMoodGenre> = emptyList()
    suspend fun genreTracks(title: String, params: String? = null): List<Track> = emptyList()
    suspend fun accountProfile(cookie: String? = null): AccountProfile? = null
    suspend fun accountHistory(cookie: String? = null): List<YtmSong> = emptyList()
    suspend fun accountPlaylists(cookie: String? = null): List<Record> = emptyList()
    suspend fun accountLikedSongs(cookie: String? = null): List<YtmSong> = emptyList()
    suspend fun accountLikedSongsPage(cursor: CatalogCursor?, cookie: String?): CatalogResult<YtmSong> =
        accountLikedSongs(cookie).let { if (it.isEmpty()) CatalogResult.Empty else CatalogResult.Success(it, null) }
    suspend fun accountAlbums(cookie: String? = null): List<Record> = emptyList()
    suspend fun accountArtists(cookie: String? = null): List<Record> = emptyList()
    suspend fun searchSuggestions(input: String, cookie: String? = null): List<String> = emptyList()
    suspend fun ytmLyrics(videoId: String, cookie: String? = null): String? = null
    suspend fun rateSong(videoId: String, liked: Boolean, cookie: String): Boolean = false
    suspend fun setSubscription(channelId: String, subscribe: Boolean, cookie: String): Boolean = false
    suspend fun createRemotePlaylist(title: String, videoIds: List<String>, cookie: String): String? = null
    suspend fun relatedTracks(videoId: String, cookie: String? = null): List<YtmSong> = emptyList()
    suspend fun relatedArtists(videoId: String, cookie: String? = null): List<Record> = emptyList()
    suspend fun playlist(id: String, cursor: CatalogCursor?): CatalogResult<RemotePlaylist> = CatalogResult.NotConfigured
    suspend fun playlist(id: String, cursor: CatalogCursor?, cookie: String?): CatalogResult<RemotePlaylist> = playlist(id, cursor)
    // [cookie] is the signed-in session (V16-11) or null for the anonymous path.
    suspend fun audioFormats(videoId: String, cookie: String? = null): List<YtmFormat>
    /** Native backends resolve under the caller's quality ceiling and exclusion; fakes reuse audioFormats. */
    suspend fun resolveAudioFormats(
        videoId: String,
        cookie: String?,
        quality: AudioQuality,
        excludeUri: String?,
    ): List<YtmFormat> = audioFormats(videoId, cookie)
}

data class YtmVideoStreams(val videoUrl: String, val audioUrl: String? = null)

// Mandatory filter (DEC-RAES-016): DRM formats are discarded, never decrypted.
internal fun YtmFormat.isProtected() = drm

internal suspend fun artistFallbackSongs(
    pageName: String,
    searchFn: suspend (String) -> List<YtmSong>
): List<YtmSong> {
    val hits = searchFn(pageName)
    return hits.filter { s -> s.artists.any { sameMusicCredit(it, pageName) } }
        .ifEmpty { hits.take(10) }
        .take(15)
}

class YouTubeMusicProvider(
    private val backend: YouTubeMusicBackend,
    private val scope: () -> String = { "anonymous" },
    private val session: () -> String? = { null }
) : CatalogRepository {
    private val requestScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // No synchronous cache: synchronous members stay empty, searchTracks hits the backend.
    override val records = emptyList<Record>()
    override val tracks = emptyList<Track>()
    override fun entriesFor(record: Record) = emptyList<TrackEntry>()
    override fun tracksFor(record: Record) = emptyList<Track>()
    override fun search(query: String) = emptyList<Track>()
    override fun matches(query: String, metadata: String) = textMatches(query, metadata)

    // Songs become Tracks with a "ytm:" id so the playback engine knows to resolve them here.
    // The backend returns one page only: cursor and limit are ignored and next is always null.
    override suspend fun searchTracks(query: String, cursor: CatalogCursor?, limit: Int): CatalogResult<Track> = try {
        val songs = backend.search(query).distinctBy(YtmSong::videoId).take(limit.coerceAtLeast(0))
        if (songs.isEmpty()) CatalogResult.Empty else CatalogResult.Success(songs.map(::toTrack), null)
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        CatalogResult.Offline
    } catch (e: Exception) {
        CatalogResult.Failure(e.javaClass.simpleName)
    }

    override suspend fun searchReleases(query: String, cursor: CatalogCursor?, limit: Int): CatalogResult<Record> = catalogCall {
        if (cursor != null) return@catalogCall CatalogResult.Empty
        val records = backend.searchAlbums(query).distinctBy(Record::id).take(limit)
        if (records.isEmpty()) CatalogResult.Empty else CatalogResult.Success(records, null)
    }

    override suspend fun searchArtists(query: String, cursor: CatalogCursor?, limit: Int): CatalogResult<Record> = catalogCall {
        if (cursor != null) return@catalogCall CatalogResult.Empty
        val records = backend.searchArtists(query).distinctBy(Record::id).take(limit)
        if (records.isEmpty()) CatalogResult.Empty else CatalogResult.Success(records, null)
    }

    private val artistPageCache = ConcurrentHashMap<String, RemoteArtistPage>()
    private val songArtistIds = ConcurrentHashMap<String, String>()
    private val songAlbumIds = ConcurrentHashMap<String, String>()

    override fun artistIdFor(trackId: String): String? = songArtistIds[trackId]
    override fun albumIdFor(trackId: String): String? = songAlbumIds[trackId]

    override suspend fun artistPage(browseId: String): CatalogResult<RemoteArtistPage> = catalogCall {
        val cleanId = if (browseId.startsWith("MPLAUC")) browseId.removePrefix("MPLA") else browseId
        artistPageCache[cleanId]?.let {
            QaAudit.cache("artist_page", "memory", true)
            return@catalogCall CatalogResult.Success(listOf(it), null)
        }
        QaAudit.cache("artist_page", "memory", false)
        QaAudit.logical("artist_page")
        val cookie = session()?.takeIf(::hasYtmSession)
        val raw = backend.artistPage(cleanId, cookie) ?: return@catalogCall CatalogResult.Empty
        val needsChannelMeta = raw.artworkUrl == null || raw.description.isBlank()
        val channelMeta = if (needsChannelMeta) runCatching { backend.artistChannelMeta(cleanId) }.getOrNull() else null
        val resolvedArt = raw.artworkUrl
            ?: channelMeta?.first
            ?: raw.albums.firstOrNull { it.artworkUrl != null }?.artworkUrl
        val resolvedDesc = raw.description.ifBlank { channelMeta?.second.orEmpty() }
        val page = if (resolvedArt != raw.artworkUrl || resolvedDesc != raw.description) {
            raw.copy(artworkUrl = resolvedArt, description = resolvedDesc)
        } else raw
        if (page.songs.isNotEmpty()) {
            if (artistPageCache.size >= 64) artistPageCache.clear()
            artistPageCache[cleanId] = page
        }
        CatalogResult.Success(listOf(page), null)
    }

    override suspend fun resolveArtistPageByName(name: String): CatalogResult<RemoteArtistPage> = catalogCall {
        val candidates = backend.searchArtists(name)
        val match = candidates.firstOrNull { sameMusicCredit(it.artist, name) }
            ?: candidates.firstOrNull()
            ?: return@catalogCall CatalogResult.Empty
        when (val result = artistPage(match.id)) {
            is CatalogResult.Success -> {
                val page = result.items.single()
                val art = page.artworkUrl ?: match.artworkUrl
                if (art != page.artworkUrl) {
                    val upgraded = page.copy(artworkUrl = art)
                    artistPageCache[match.id] = upgraded
                    CatalogResult.Success(listOf(upgraded), null)
                } else result
            }
            else -> result
        }
    }

    private data class CachedHomeFeed(val feed: RemoteHomeFeed, val fetchedAtMs: Long)
    private val cachedHomeFeeds = ConcurrentHashMap<String, CachedHomeFeed>()
    private val cachedOtherFeeds = ConcurrentHashMap<String, RemoteHomeFeed>()
    internal var nowMs: () -> Long = { System.currentTimeMillis() }

    private companion object {
        const val HOME_CACHE_TTL_MS = 5L * 60L * 1_000L
    }
    private val inFlightHomeFeeds = ConcurrentHashMap<String, CompletableDeferred<RemoteHomeFeed>>()
    private val cacheEpoch = java.util.concurrent.atomic.AtomicLong(0L)
    // Reading the epoch and writing the entry have to be one step. Apart, a forced refresh could
    // land between them: the older request passed the comparison, was descheduled, and wrote its
    // stale feed afterwards with a fresh timestamp — five more minutes of the wrong home.
    private val cacheWriteLock = Any()

    private fun currentScope(): String = scope().ifBlank { "anonymous" }

    fun clearCache() {
        synchronized(cacheWriteLock) { cacheEpoch.incrementAndGet() }
        inFlightHomeFeeds.clear()
        cachedHomeFeeds.clear()
        cachedOtherFeeds.clear()
        artistPageCache.clear()
        songArtistIds.clear()
        songAlbumIds.clear()
        cachedMoodsAndGenres = null
        cachedMoodsScope = null
    }

    override suspend fun homeContinuation(token: String): RemoteHomeFeed {
        if (token.isBlank()) return RemoteHomeFeed()
        val cookie = session()?.takeIf(::hasYtmSession)
        return try {
            backend.homeContinuation(token, cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            RemoteHomeFeed()
        }
    }

    override suspend fun homeFeed(params: String?, forceRefresh: Boolean): RemoteHomeFeed {
        val cookie = session()?.takeIf(::hasYtmSession)
        val cacheKey = "${currentScope()}:${params.orEmpty()}"
        if (!forceRefresh) {
            val cached = cachedHomeFeeds[cacheKey]
                ?.takeIf { nowMs() - it.fetchedAtMs < HOME_CACHE_TTL_MS }
            if (cached != null) {
                QaAudit.cache("home_feed", "memory", true)
                return cached.feed
            }
            QaAudit.cache("home_feed", "memory", false)
            val existing = inFlightHomeFeeds[cacheKey]
            if (existing != null) {
                QaAudit.shared("home_feed")
                return existing.await()
            }
        } else {
            QaAudit.revalidate("home_feed")
            // Explicit refresh is independent of an in-flight non-force request and supersedes
            // any older completion writing the same key.
            synchronized(cacheWriteLock) { cacheEpoch.incrementAndGet() }
        }
        val requestEpoch = cacheEpoch.get()
        val result = CompletableDeferred<RemoteHomeFeed>()
        if (!forceRefresh) {
            val existing = inFlightHomeFeeds.putIfAbsent(cacheKey, result)
            if (existing != null) {
                QaAudit.shared("home_feed")
                return existing.await()
            }
        }
        requestScope.launch {
            QaAudit.logical("home_feed")
            var fetched: RemoteHomeFeed? = null
            var cancelled: CancellationException? = null
            try {
                val feed = backend.homeFeed(params, cookie)
                val keep = feed.shelves.isNotEmpty() || feed.releases.isNotEmpty() ||
                    feed.mixes.isNotEmpty() || feed.quickPicks.isNotEmpty()
                synchronized(cacheWriteLock) {
                    if (keep && requestEpoch == cacheEpoch.get()) {
                        if (cachedHomeFeeds.size >= 16) cachedHomeFeeds.clear()
                        cachedHomeFeeds[cacheKey] = CachedHomeFeed(feed, nowMs())
                    }
                }
                fetched = feed
            } catch (e: CancellationException) {
                cancelled = e
            } catch (_: Exception) {
                fetched = RemoteHomeFeed()
            } finally {
                // Out of the shared map before anyone can be woken by this completion: a caller
                // arriving after the memory entry expired must fetch again, not reuse this feed.
                if (!forceRefresh) inFlightHomeFeeds.remove(cacheKey, result)
            }
            val cancel = cancelled
            if (cancel != null) result.cancel(cancel) else result.complete(fetched ?: RemoteHomeFeed())
        }
        return result.await()
    }

    override suspend fun podcastsFeed(forceRefresh: Boolean): RemoteHomeFeed {
        val cookie = session()?.takeIf(::hasYtmSession)
        val cacheKey = "podcasts:${currentScope()}"
        if (!forceRefresh) cachedOtherFeeds[cacheKey]?.let { return it }
        return try {
            val raw = backend.podcastsFeed(cookie)
            val marked = raw.copy(
                shelves = raw.shelves.map { shelf ->
                    shelf.copy(items = shelf.items.map { item ->
                        if (item is RemoteHomeItem.Song) RemoteHomeItem.Song(item.track.copy(isPodcast = true)) else item
                    })
                },
                quickPicks = raw.quickPicks.map { it.copy(isPodcast = true) }
            )
            val feed = if (marked.shelves.isNotEmpty() || marked.mixes.isNotEmpty() || marked.quickPicks.isNotEmpty()) {
                marked
            } else {
                val country = java.util.Locale.getDefault().country.takeIf { it.length == 2 }
                val shows = filteredPodcastSearch(if (country != null) "podcast $country" else "podcast").take(12)
                if (shows.isEmpty()) RemoteHomeFeed(loadFailed = raw.loadFailed)
                else RemoteHomeFeed(
                    shelves = listOf(RemoteHomeShelf("", null, shows.map { RemoteHomeItem.Playlist(it) })),
                    mixes = shows
                )
            }
            if (feed.shelves.isNotEmpty() || feed.mixes.isNotEmpty()) {
                if (cachedOtherFeeds.size >= 16) cachedOtherFeeds.clear()
                cachedOtherFeeds[cacheKey] = feed
            }
            feed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            RemoteHomeFeed(loadFailed = true)
        }
    }

    override suspend fun accountPodcasts(): List<Record> {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return emptyList()
        return try {
            backend.accountPodcasts(cookie).distinctBy(Record::id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun filteredPodcastSearch(query: String) = backend.searchPodcasts(query)
        .filter { it.name.isNotBlank() && it.artworkUrl != null }.distinctBy(Record::id).take(16)

    override suspend fun searchPodcasts(query: String): List<Record> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        return try {
            filteredPodcastSearch(clean)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun episodeContext(trackId: String, withTimedCues: Boolean): EpisodeContext? {
        if (!trackId.startsWith(YTM_PREFIX)) return null
        return try {
            backend.episodeContext(trackId.removePrefix(YTM_PREFIX), withTimedCues)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    @Volatile private var cachedMoodsAndGenres: List<RemoteMoodGenre>? = null
    @Volatile private var cachedMoodsScope: String? = null

    override suspend fun moodsAndGenres(): List<RemoteMoodGenre> {
        val requestScope = currentScope()
        cachedMoodsAndGenres?.takeIf { it.isNotEmpty() && cachedMoodsScope == requestScope }?.let { return it }
        val loaded = try {
            backend.moodsAndGenres()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (loaded.isNotEmpty() && currentScope() == requestScope) {
            cachedMoodsAndGenres = loaded
            cachedMoodsScope = requestScope
        }
        return loaded
    }

    override suspend fun genreTracks(title: String, params: String?): List<Track> {
        val fromBackend = try {
            backend.genreTracks(title, params)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (fromBackend.size >= 8) return fromBackend
        val searched = when (val res = searchTracks(title, limit = 16)) {
            is CatalogResult.Success -> res.items
            else -> emptyList()
        }
        return (fromBackend + searched).distinctBy(Track::id).take(20)
    }

    override suspend fun accountProfile(): AccountProfile? {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return null
        return try {
            backend.accountProfile(cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun accountHistory(): List<Track> {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return emptyList()
        return try {
            backend.accountHistory(cookie)
                .filter { it.thumbnail != null }
                .distinctBy(YtmSong::videoId)
                .map(::toTrack)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun accountPlaylists(): List<Record> {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return emptyList()
        return try {
            backend.accountPlaylists(cookie).distinctBy(Record::id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun accountAlbums(): List<Record> {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return emptyList()
        return try {
            backend.accountAlbums(cookie).distinctBy(Record::id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun accountArtists(): List<Record> {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return emptyList()
        return try {
            backend.accountArtists(cookie).distinctBy(Record::id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun accountLikedSongs(): List<Track> {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return emptyList()
        return try {
            backend.accountLikedSongs(cookie).distinctBy(YtmSong::videoId).map(::toTrack)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun accountPlaylistsResult(): CatalogResult<Record> = catalogCall {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return@catalogCall CatalogResult.Empty
        val records = backend.accountPlaylists(cookie).distinctBy(Record::id)
        if (records.isEmpty()) CatalogResult.Empty else CatalogResult.Success(records, null)
    }

    override suspend fun accountLikedSongsResult(): CatalogResult<Track> = accountLikedSongsPage(null)

    override suspend fun accountLikedSongsPage(cursor: CatalogCursor?): CatalogResult<Track> {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return CatalogResult.Empty
        return when (val page = backend.accountLikedSongsPage(cursor, cookie)) {
            is CatalogResult.Success -> {
                val tracks = page.items.distinctBy(YtmSong::videoId).map(::toTrack)
                if (tracks.isEmpty() && page.next == null) CatalogResult.Empty
                else CatalogResult.Success(tracks, page.next)
            }
            CatalogResult.Empty -> CatalogResult.Empty
            CatalogResult.Offline -> CatalogResult.Offline
            CatalogResult.ServiceUnavailable -> CatalogResult.ServiceUnavailable
            CatalogResult.RateLimited -> CatalogResult.RateLimited
            CatalogResult.InvalidResponse -> CatalogResult.InvalidResponse
            CatalogResult.NotConfigured -> CatalogResult.NotConfigured
            is CatalogResult.Failure -> page
        }
    }

    override suspend fun accountAlbumsResult(): CatalogResult<Record> = catalogCall {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return@catalogCall CatalogResult.Empty
        val records = backend.accountAlbums(cookie).distinctBy(Record::id)
        if (records.isEmpty()) CatalogResult.Empty else CatalogResult.Success(records, null)
    }

    override suspend fun accountArtistsResult(): CatalogResult<Record> = catalogCall {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return@catalogCall CatalogResult.Empty
        val records = backend.accountArtists(cookie).distinctBy(Record::id)
        if (records.isEmpty()) CatalogResult.Empty else CatalogResult.Success(records, null)
    }

    override suspend fun searchSuggestions(input: String): List<String> {
        val trimmed = input.trim()
        if (trimmed.length < 2) return emptyList()
        val cookie = session()?.takeIf(::hasYtmSession)
        return try {
            backend.searchSuggestions(trimmed, cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun ytmLyrics(trackId: String): String? {
        if (!trackId.startsWith(YTM_PREFIX)) return null
        val cookie = session()?.takeIf(::hasYtmSession)
        return try {
            backend.ytmLyrics(trackId.removePrefix(YTM_PREFIX), cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun rateSong(trackId: String, liked: Boolean): Boolean {
        if (!trackId.startsWith(YTM_PREFIX)) return false
        val cookie = session()?.takeIf(::hasYtmSession) ?: return false
        return try {
            backend.rateSong(trackId.removePrefix(YTM_PREFIX), liked, cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun setSubscription(channelId: String, subscribe: Boolean): Boolean {
        val clean = channelId.trim()
        if (clean.isBlank()) return false
        val cookie = session()?.takeIf(::hasYtmSession) ?: return false
        return try {
            backend.setSubscription(clean, subscribe, cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun createRemotePlaylist(title: String, trackIds: List<String>): String? {
        val cookie = session()?.takeIf(::hasYtmSession) ?: return null
        val videoIds = trackIds.filter { it.startsWith(YTM_PREFIX) }.map { it.removePrefix(YTM_PREFIX) }
        return try {
            backend.createRemotePlaylist(title, videoIds, cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun themeFeed(theme: String): RemoteHomeFeed {
        val key = "theme:${currentScope()}:${theme.trim().lowercase()}"
        cachedOtherFeeds[key]?.let { return it }
        val query = when (theme.lowercase()) {
            "relaxar" -> "relaxar chill acústico"
            "energia" -> "energia treino hits"
            "foco" -> "foco instrumental lo-fi"
            "mpb" -> "MPB clássicos"
            "samba" -> "Samba pagode"
            "jazz" -> "Jazz instrumental"
            "rock" -> "Rock clássico"
            else -> theme
        }
        return try {
            val (playlists, allSongs, albums) = coroutineScope {
                val pDef = async { backend.searchPlaylists(query).filter { it.artworkUrl != null }.distinctBy(Record::id).take(8) }
                val sDef = async { backend.search(query).filter { it.thumbnail != null }.distinctBy(YtmSong::videoId) }
                val aDef = async { backend.searchAlbums(query).filter { it.artworkUrl != null }.distinctBy(Record::id).take(8) }
                Triple(pDef.await(), sDef.await(), aDef.await())
            }
            val songs = allSongs.filter { it.seconds in 1..900 }.ifEmpty { allSongs }.take(6).map(::toTrack)
            val shelves = buildList {
                if (playlists.isNotEmpty()) add(RemoteHomeShelf("Mixes e playlists · $theme", null, playlists.map { RemoteHomeItem.Playlist(it) }))
                if (songs.isNotEmpty()) add(RemoteHomeShelf("Faixas em destaque · $theme", null, songs.map { RemoteHomeItem.Song(it) }, isSongRows = true))
                if (albums.isNotEmpty()) add(RemoteHomeShelf("Álbuns · $theme", null, albums.map { RemoteHomeItem.Album(it) }))
            }
            RemoteHomeFeed(shelves = shelves, releases = albums, mixes = playlists, quickPicks = songs).also { feed ->
                if (shelves.isNotEmpty()) {
                    if (cachedOtherFeeds.size >= 16) cachedOtherFeeds.clear()
                    cachedOtherFeeds[key] = feed
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            RemoteHomeFeed()
        }
    }

    override suspend fun recommendations(trackId: String): List<Track> {
        if (!trackId.startsWith(YTM_PREFIX)) return emptyList()
        val cookie = session()?.takeIf(::hasYtmSession)
        return try {
            backend.relatedTracks(trackId.removePrefix(YTM_PREFIX), cookie)
                .filter { YTM_PREFIX + it.videoId != trackId }
                .distinctBy(YtmSong::videoId)
                .map(::toTrack)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun relatedArtistsForTrack(trackId: String): List<Record> {
        if (!trackId.startsWith(YTM_PREFIX)) return emptyList()
        val cookie = session()?.takeIf(::hasYtmSession)
        return try {
            backend.relatedArtists(trackId.removePrefix(YTM_PREFIX), cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun curatedRecommendations(
        seeds: List<Track>,
        excludeIds: Set<String>,
        limit: Int
    ): List<Track> {
        val chosen = seeds.filter { it.id.startsWith(YTM_PREFIX) }
            .distinctBy { it.artistLabel.trim().lowercase().ifBlank { it.id } }
            .take(3)
        if (chosen.isEmpty()) return emptyList()
        val buckets = coroutineScope {
            val nextBuckets = chosen.map { seed ->
                async { recommendations(seed.id).filter { it.record.artworkUrl != null } }
            }
            val relatedArtistBucket = async {
                val leadArtist = chosen.firstOrNull()?.artists?.firstOrNull(String::isNotBlank) ?: return@async emptyList()
                val cachedArtistId = chosen.firstOrNull()?.id?.let(::artistIdFor)
                val page = (if (cachedArtistId != null) artistPage(cachedArtistId) else resolveArtistPageByName(leadArtist))
                    .let { (it as? CatalogResult.Success)?.items?.singleOrNull() }
                    ?: return@async emptyList()
                val seedArtistKeys = chosen.mapTo(mutableSetOf()) { it.artistLabel.trim().lowercase() }
                val similar = page.relatedArtists
                    .filter { it.artist.trim().lowercase() !in seedArtistKeys }
                    .take(2)
                coroutineScope {
                    similar.map { rel ->
                        async {
                            ((artistPage(rel.id) as? CatalogResult.Success)?.items?.singleOrNull()?.songs.orEmpty())
                                .filter { it.record.artworkUrl != null }
                                .take(2)
                        }
                    }.flatMap { it.await() }
                }
            }
            nextBuckets.map { it.await() } + listOf(relatedArtistBucket.await())
        }
        val seedIds = chosen.mapTo(mutableSetOf(), Track::id)
        val blocked = excludeIds + seedIds
        val interleaved = mutableListOf<Track>()
        val maxLen = buckets.maxOfOrNull(List<Track>::size) ?: 0
        for (i in 0 until maxLen) {
            for (b in buckets) {
                if (i < b.size) interleaved += b[i]
            }
        }
        val seenIds = mutableSetOf<String>()
        val seenArtists = mutableSetOf<String>()
        val primary = mutableListOf<Track>()
        val fallback = mutableListOf<Track>()
        for (t in interleaved) {
            if (!seenIds.add(t.id)) continue
            if (t.id in blocked) continue
            val artistKey = t.artistLabel.trim().lowercase()
            if (artistKey.isBlank() || seenArtists.add(artistKey)) primary += t
            else fallback += t
            if (primary.size >= limit) break
        }
        return (primary + fallback).take(limit)
    }

    override suspend fun searchPlaylists(query: String): CatalogResult<Record> = catalogCall {
        val records = backend.searchPlaylists(query).distinctBy(Record::id)
        if (records.isEmpty()) CatalogResult.Empty else CatalogResult.Success(records, null)
    }

    override suspend fun playlist(id: String, cursor: CatalogCursor?): CatalogResult<RemotePlaylist> =
        catalogCall { backend.playlist(id, cursor, session()?.takeIf(::hasYtmSession)) }

    private suspend fun <T> catalogCall(load: suspend () -> CatalogResult<T>): CatalogResult<T> = try {
        load()
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        CatalogResult.Offline
    } catch (e: Exception) {
        CatalogResult.Failure(e.javaClass.simpleName)
    }

    // Audio URL chosen according to the user's [AudioQuality] preference, or null on failure.
    suspend fun streamUrl(track: Track, quality: AudioQuality = AudioQuality.High): String? =
        streamFormat(track, quality)?.url

    suspend fun streamFormat(
        track: Track,
        quality: AudioQuality = AudioQuality.High,
        excludeUri: String? = null,
    ): YtmFormat? {
        if (!track.id.startsWith(YTM_PREFIX)) return null
        val formats = try {
            backend.resolveAudioFormats(
                track.id.removePrefix(YTM_PREFIX),
                session()?.takeIf(::hasYtmSession),
                quality,
                excludeUri,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val valid = formats
            .filterNot { it.isProtected() }
            .filter { isSafeHttpsUrl(it.url) }
        if (valid.isEmpty()) return null
        return when (quality) {
            AudioQuality.High -> valid.maxByOrNull { it.bitrate }
            AudioQuality.Normal -> valid.filter { it.bitrate <= 135_000 }.maxByOrNull { it.bitrate }
                ?: valid.minByOrNull { it.bitrate }
            AudioQuality.DataSaver -> valid.filter { it.bitrate >= 40_000 }.minByOrNull { it.bitrate }
                ?: valid.minByOrNull { it.bitrate }
        }
    }

    private fun isSafeHttpsUrl(raw: String): Boolean {
        val uri = runCatching { java.net.URI(raw) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
    }

    private fun toTrack(song: YtmSong): Track {
        val trackId = YTM_PREFIX + song.videoId
        if (songArtistIds.size >= 512) songArtistIds.clear()
        if (songAlbumIds.size >= 512) songAlbumIds.clear()
        song.artistId?.let { songArtistIds[trackId] = it }
        song.albumId?.let { songAlbumIds[trackId] = it }
        val artist = song.artists.joinToString(", ")
        val record = Record(song.albumId ?: "ytm-album:${song.videoId}", song.album.orEmpty(), artist, "", ArtKey.Night, song.thumbnail)
        return Track(trackId, song.title, record, song.seconds, song.artists,
            artwork = record.art.takeIf { record.artworkUrl != null })
    }
}

// Pilot switch read when MusicModel is created; instrumented tests can turn it off so gates never reach the network.
internal var youTubeMusicPilot = BuildConfig.YTM_PILOT

// Null when BuildConfig.YTM_PILOT is off (the release build currently enables it; pending decision): Buscar and playback keep the simulated catalog.
fun youTubeMusicSource(
    enabled: Boolean = youTubeMusicPilot,
    session: () -> String? = { null },
    scope: () -> String = { "anonymous" },
    region: () -> String = { "" },
    backend: () -> YouTubeMusicBackend = { NativeInnerTubeBackend }
): YouTubeMusicProvider? = if (enabled) {
    YtClientIdentity.catalogRegion = region
    YouTubeMusicProvider(backend(), scope = scope, session = session)
} else null

// Pure native Kotlin backend: InnerTube (WEB_REMIX) for catalog/search/account + visionOS / ANDROID_VR for direct media.
internal object NativeInnerTubeBackend : YouTubeMusicBackend {
    private val innerTube = InnerTubeClient(AUTH_HTTP, region = { YtClientIdentity.catalogRegion() })

    override suspend fun search(query: String): List<YtmSong> {
        val response = innerTube.search(query, InnerTubeClient.FILTER_SONGS)
        return response.findAll("musicResponsiveListItemRenderer")
            .mapNotNull { InnerTubeParser.parseSong(it) }
    }

    override suspend fun searchPlaylists(query: String): List<Record> =
        innerTube.search(query, InnerTubeClient.FILTER_PLAYLISTS)
            .findAll("musicResponsiveListItemRenderer")
            .mapNotNull { InnerTubeParser.parseCollectionRow(it, albumsOnly = false) }

    override suspend fun searchAlbums(query: String): List<Record> =
        innerTube.search(query, InnerTubeClient.FILTER_ALBUMS)
            .findAll("musicResponsiveListItemRenderer")
            .mapNotNull { InnerTubeParser.parseCollectionRow(it, albumsOnly = true) }

    override suspend fun searchArtists(query: String): List<Record> =
        innerTube.search(query, InnerTubeClient.FILTER_ARTISTS)
            .findAll("musicResponsiveListItemRenderer")
            .mapNotNull { InnerTubeParser.parseArtistRow(it) }

    override suspend fun artistPage(browseId: String): RemoteArtistPage? = artistPage(browseId, cookie = null)

    override suspend fun artistPage(browseId: String, cookie: String?): RemoteArtistPage? = try {
        val cleanId = if (browseId.startsWith("MPLAUC")) browseId.removePrefix("MPLA") else browseId
        val res = innerTube.browse(cleanId, cookie = cookie)
        var page = InnerTubeParser.parseArtistPage(cleanId, res)
        if (page.songs.isEmpty() && cookie != null) {
            val anon = runCatching { innerTube.browse(cleanId, cookie = null) }.getOrNull()
            if (anon != null) {
                val anonPage = InnerTubeParser.parseArtistPage(cleanId, anon)
                if (anonPage.songs.isNotEmpty() || (page.name.isBlank() && anonPage.name.isNotBlank())) {
                    page = anonPage.copy(
                        name = anonPage.name.ifBlank { page.name },
                        artworkUrl = anonPage.artworkUrl ?: page.artworkUrl,
                        description = anonPage.description.ifBlank { page.description },
                        albums = anonPage.albums.ifEmpty { page.albums },
                        relatedArtists = anonPage.relatedArtists.ifEmpty { page.relatedArtists }
                    )
                }
            }
        }
        // If the artist overview shelf didn't inline songs, follow the "Songs" shelf browseId or fall back to search.
        if (page.songs.isEmpty()) {
            val songsShelfId = res.findAll("musicShelfRenderer")
                .firstNotNullOfOrNull { it.str("bottomEndpoint", "browseEndpoint", "browseId") }
            val shelfSongs = if (!songsShelfId.isNullOrBlank()) {
                runCatching {
                    val shelfRes = innerTube.browse(songsShelfId, cookie = cookie)
                    InnerTubeParser.parseCollectionPage(songsShelfId, shelfRes).entries.map(TrackEntry::track)
                }.getOrDefault(emptyList())
            } else emptyList()
            val fallbackSongs = if (shelfSongs.isNotEmpty()) shelfSongs else if (page.name.isNotBlank()) {
                artistFallbackSongs(page.name) { search(it) }
                    .map { s ->
                        val rec = Record(s.albumId ?: "ytm-album:${s.videoId}", s.album.orEmpty(),
                            s.artists.joinToString(", ").ifBlank { page.name }, "", ArtKey.Night, s.thumbnail)
                        Track(YTM_PREFIX + s.videoId, s.title, rec, s.seconds,
                            s.artists.ifEmpty { listOf(page.name) }, artwork = ArtKey.Night.takeIf { s.thumbnail != null })
                    }
            } else emptyList()
            if (fallbackSongs.isNotEmpty()) page = page.copy(songs = fallbackSongs)
        }
        if (page.name.isNotBlank() || page.songs.isNotEmpty() || page.albums.isNotEmpty()) page else null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    override suspend fun homeFeed(params: String?, cookie: String?): RemoteHomeFeed {
        val feed = fetchHomeFeed(params, cookie)
        return if (feed.shelves.isEmpty() && cookie != null) fetchHomeFeed(params, cookie = null) else feed
    }

    override suspend fun podcastsFeed(cookie: String?): RemoteHomeFeed {
        val feed = fetchBrowseFeed("FEmusic_podcasts", cookie)
        return if (feed.shelves.isEmpty() && cookie != null) fetchBrowseFeed("FEmusic_podcasts", cookie = null) else feed
    }

    private suspend fun fetchBrowseFeed(browseId: String, cookie: String?): RemoteHomeFeed {
        val pages = mutableListOf<kotlinx.serialization.json.JsonObject>()
        val first = try {
            innerTube.browse(browseId, cookie = cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return RemoteHomeFeed(loadFailed = true)
        }
        pages += first
        val nextToken = InnerTubeParser.continuationToken(first)
        if (nextToken != null) {
            try {
                pages += innerTube.browseContinuation(nextToken, cookie = cookie)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        return InnerTubeParser.parseHomeFeed(pages)
    }

    override suspend fun searchPodcasts(query: String): List<Record> {
        val res = innerTube.search(query, InnerTubeClient.FILTER_PODCASTS)
        val rows = res.findAll("musicResponsiveListItemRenderer").mapNotNull { InnerTubeParser.parsePodcastRow(it) }
        val cards = res.findAll("musicTwoRowItemRenderer").mapNotNull { InnerTubeParser.parseTwoRow(it) }
            .filter { it.second.id.startsWith("MPSPP") || it.second.genre.equals("Podcast", true) }
            .map { it.second }
        return (rows + cards).distinctBy(Record::id)
    }

    override suspend fun episodeContext(videoId: String, withTimedCues: Boolean): EpisodeContext? = withContext(Dispatchers.IO) {
        if (!SAFE_VIDEO_ID.matches(videoId)) return@withContext null
        runCatching {
            val res = visionOs.player(videoId)
            val rawDescription = res.str("videoDetails", "shortDescription").orEmpty()
            val chapters = extractChaptersFromDescription(rawDescription)
            val description = rawDescription
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(6_000)
                .takeIf(String::isNotBlank)

            val preferredLang = java.util.Locale.getDefault().language.lowercase(java.util.Locale.ROOT)
            val captionTracks = res.arr("captions", "playerCaptionsTracklistRenderer", "captionTracks")
                .orEmpty()
                .mapNotNull { it as? JsonObject }
                .filter { it.str("baseUrl")?.startsWith("https://") == true }
                .sortedWith(
                    compareBy<JsonObject> { it.str("kind").equals("asr", ignoreCase = true) }
                        .thenByDescending { it.str("languageCode").orEmpty().lowercase(java.util.Locale.ROOT).startsWith(preferredLang) }
                )
            val rawTranscript = captionTracks.firstOrNull()?.str("baseUrl")?.let { subUrl ->
                runCatching {
                    val parsedUrl = subUrl.toHttpUrlOrNull() ?: return@runCatching null
                    val host = parsedUrl.host.lowercase(java.util.Locale.ROOT)
                    val allowedHost = parsedUrl.scheme == "https" && (
                        host == "youtube.com" || host.endsWith(".youtube.com") ||
                            host == "googlevideo.com" || host.endsWith(".googlevideo.com")
                        )
                    if (!allowedHost) return@runCatching null
                    fun readCaptions(url: okhttp3.HttpUrl): String? {
                        val request = okhttp3.Request.Builder().url(url).build()
                        val call = AUTH_HTTP.newCall(request)
                        call.timeout().timeout(6, java.util.concurrent.TimeUnit.SECONDS)
                        return call.execute().use { response ->
                            if (!response.isSuccessful) return@use null
                            val source = response.body.source()
                            val maxBytes = 2L * 1024L * 1024L
                            source.request(maxBytes)
                            val bytes = source.buffer.readByteArray(minOf(source.buffer.size, maxBytes))
                            bytes.toString(Charsets.UTF_8).takeIf(String::isNotBlank)
                        }
                    }

                    val vttUrl = parsedUrl.newBuilder().setQueryParameter("fmt", "vtt").build()
                    if (withTimedCues && vttUrl != parsedUrl) {
                        runCatching { readCaptions(vttUrl) }.getOrNull() ?: readCaptions(parsedUrl)
                    } else readCaptions(parsedUrl)
                }.getOrNull()
            }

            val transcript = rawTranscript?.let(::cleanSubtitleText)
            val cues = if (withTimedCues) rawTranscript?.let(::parseWebVtt).orEmpty() else emptyList()
            if (description == null && chapters.isEmpty() && transcript == null && cues.isEmpty()) null
            else EpisodeContext(description = description, chapters = chapters, transcript = transcript, transcriptCues = cues)
        }.getOrNull()
    }

    private fun extractChaptersFromDescription(rawDescription: String): List<String> {
        if (rawDescription.isBlank()) return emptyList()
        val lineRegex = Regex("""^\s*[\[(]?((?:\d{1,2}:)?\d{1,2}:\d{2})[\])]?\s*[-–—:|]?\s*(.+)$""")
        return rawDescription.lineSequence()
            .mapNotNull { line ->
                val match = lineRegex.matchEntire(line) ?: return@mapNotNull null
                val time = match.groupValues[1].trim()
                val title = match.groupValues[2].trim().trimStart('-', '–', '—', ':', '|').trim()
                if (title.length < 2) null else "$time $title"
            }
            .take(50)
            .toList()
    }

    private fun cleanSubtitleText(raw: String): String? {
        val cleaned = raw
            .replace(Regex("(?m)^WEBVTT.*$"), " ")
            .replace(Regex("(?m)^\\d{2}:\\d{2}:\\d{2}\\.\\d{3}\\s*-->.*$"), " ")
            .replace(Regex("(?m)^\\d{2}:\\d{2}\\.\\d{3}\\s*-->.*$"), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(90_000)
        return cleaned.takeIf { it.length >= 40 }
    }

    override suspend fun accountProfile(cookie: String?): AccountProfile? = runCatching {
        if (cookie == null || !hasYtmSession(cookie)) return@runCatching null
        val res = innerTube.accountMenu(cookie)
        val profile = InnerTubeParser.parseAccountProfile(res) ?: return@runCatching null
        profile.copy(isPremium = confirmYouTubePremium(cookie))
    }.getOrNull()

    private suspend fun confirmYouTubePremium(cookie: String): Boolean = withContext(Dispatchers.IO) {
        val request = okhttp3.Request.Builder()
            .url("https://www.youtube.com/paid_memberships?hl=en")
            .header("Cookie", cookie)
            .header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
            .build()
        // AUTH_HTTP disallows redirects, so the account cookie stays on YouTube.
        val call = AUTH_HTTP.newCall(request)
        call.timeout().timeout(6, java.util.concurrent.TimeUnit.SECONDS)
        runCatching {
            call.execute().use { response ->
                if (!response.isSuccessful) return@use false
                val data = Regex("""var ytInitialData = (\{[^\n]*?\});</script>""")
                    .find(response.body.string())?.groupValues?.get(1) ?: return@use false
                InnerTubeParser.hasConfirmedYouTubePremium(Json.parseToJsonElement(data).jsonObject)
            }
        }.getOrDefault(false)
    }

    override suspend fun moodsAndGenres(): List<RemoteMoodGenre> = runCatching {
        val res = innerTube.browse("FEmusic_moods_and_genres")
        InnerTubeParser.parseMoodsAndGenres(res)
    }.getOrDefault(emptyList())

    override suspend fun genreTracks(title: String, params: String?): List<Track> = runCatching {
        if (params.isNullOrBlank()) return@runCatching emptyList()
        val res = innerTube.browse("FEmusic_moods_and_genres_category", params = params)
        val parsed = InnerTubeParser.parseHomeFeed(listOf(res))
        val directSongs = parsed.shelves.flatMap { shelf ->
            shelf.items.filterIsInstance<RemoteHomeItem.Song>().map { it.track }
        }
        val firstPlaylistId = parsed.shelves.flatMap { it.items }
            .filterIsInstance<RemoteHomeItem.Playlist>()
            .firstOrNull()?.record?.id
            ?: parsed.mixes.firstOrNull()?.id
        val fromPlaylist = if (directSongs.size < 10 && firstPlaylistId != null) {
            when (val pl = playlist(firstPlaylistId, null)) {
                is CatalogResult.Success -> pl.items.firstOrNull()?.entries?.map { it.track }.orEmpty()
                else -> emptyList()
            }
        } else emptyList()
        (directSongs + fromPlaylist).distinctBy(Track::id).take(20)
    }.getOrDefault(emptyList())

    override suspend fun accountPodcasts(cookie: String?): List<Record> = runCatching {
        if (cookie == null || !hasYtmSession(cookie)) return@runCatching emptyList()
        innerTube.browse("FEmusic_library_podcasts", cookie = cookie)
            .findAll("musicTwoRowItemRenderer")
            .mapNotNull { InnerTubeParser.parseTwoRow(it) }
            .filter { (it.first == "playlist" || it.first == "album") && it.second.id != "LM" && it.second.id != "SE" }
            .map { it.second }
            .distinctBy(Record::id)
    }.getOrDefault(emptyList())

    override suspend fun homeContinuation(token: String, cookie: String?): RemoteHomeFeed {
        val page = try {
            innerTube.browseContinuation(token, cookie = cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return RemoteHomeFeed()
        }
        return InnerTubeParser.parseHomeFeed(listOf(page))
    }

    private suspend fun fetchHomeFeed(params: String?, cookie: String?): RemoteHomeFeed {
        val first = try {
            innerTube.browse("FEmusic_home", params = params, cookie = cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return RemoteHomeFeed()
        }
        return InnerTubeParser.parseHomeFeed(listOf(first))
    }

    override suspend fun accountHistory(cookie: String?): List<YtmSong> = runCatching {
        if (cookie == null || !hasYtmSession(cookie)) return@runCatching emptyList()
        kotlinx.serialization.json.JsonArray(innerTube.accountPages("FEmusic_history", cookie))
            .findAll("musicResponsiveListItemRenderer")
            .mapNotNull { InnerTubeParser.parseSong(it) }
    }.getOrDefault(emptyList())

    override suspend fun accountPlaylists(cookie: String?): List<Record> {
        if (cookie == null || !hasYtmSession(cookie)) return emptyList()
        return kotlinx.serialization.json.JsonArray(innerTube.accountPages("FEmusic_liked_playlists", cookie))
            .findAll("musicTwoRowItemRenderer")
            .mapNotNull { InnerTubeParser.parseTwoRow(it) }
            .filter { it.first == "playlist" && it.second.id != "LM" && it.second.id != "SE" }
            .map { it.second }
    }

    override suspend fun accountAlbums(cookie: String?): List<Record> {
        if (cookie == null || !hasYtmSession(cookie)) return emptyList()
        return kotlinx.serialization.json.JsonArray(innerTube.accountPages("FEmusic_liked_albums", cookie))
            .findAll("musicTwoRowItemRenderer")
            .mapNotNull { InnerTubeParser.parseTwoRow(it) }
            .filter { it.first == "album" }
            .map { it.second }
    }

    override suspend fun accountArtists(cookie: String?): List<Record> {
        if (cookie == null || !hasYtmSession(cookie)) return emptyList()
        fun parseArtists(res: kotlinx.serialization.json.JsonObject): List<Record> {
            val rows = res.findAll("musicResponsiveListItemRenderer").mapNotNull { InnerTubeParser.parseArtistRow(it) }
            val cards = res.findAll("musicTwoRowItemRenderer").mapNotNull { InnerTubeParser.parseTwoRow(it) }
                .filter { it.first == "artist" }.map { it.second }
            return (rows + cards).distinctBy(Record::id)
        }
        val corpus = innerTube.accountPages("FEmusic_library_corpus_artists", cookie).flatMap(::parseArtists)
        val subscriptions = innerTube.accountPages("FEmusic_library_subscriptions", cookie).flatMap(::parseArtists)
        return (corpus + subscriptions).distinctBy(Record::id)
    }

    override suspend fun accountLikedSongs(cookie: String?): List<YtmSong> {
        if (cookie == null || !hasYtmSession(cookie)) return emptyList()
        return innerTube.browse("FEmusic_liked_videos", cookie = cookie)
            .findAll("musicResponsiveListItemRenderer")
            .mapNotNull { InnerTubeParser.parseSong(it) }
    }

    override suspend fun accountLikedSongsPage(cursor: CatalogCursor?, cookie: String?): CatalogResult<YtmSong> {
        if (cookie == null || !hasYtmSession(cookie)) return CatalogResult.Empty
        return try {
            val response = if (cursor == null) innerTube.browse("FEmusic_liked_videos", cookie = cookie)
            else innerTube.browseContinuation(cursor.token, cookie = cookie)
            val songs = response.findAll("musicResponsiveListItemRenderer")
                .mapNotNull { InnerTubeParser.parseSong(it) }
                .distinctBy(YtmSong::videoId)
            val next = InnerTubeParser.continuationToken(response)?.let(::CatalogCursor)
            when {
                songs.isNotEmpty() -> CatalogResult.Success(songs, next)
                next != null -> CatalogResult.Success(emptyList(), next)
                else -> CatalogResult.Empty
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            CatalogResult.Offline
        } catch (e: Exception) {
            CatalogResult.Failure(e.javaClass.simpleName)
        }
    }

    override suspend fun searchSuggestions(input: String, cookie: String?): List<String> = try {
        innerTube.searchSuggestions(input, cookie)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    override suspend fun ytmLyrics(videoId: String, cookie: String?): String? = try {
        if (!SAFE_VIDEO_ID.matches(videoId)) null
        else {
            val watch = InnerTubeParser.parseWatchPlaylist(innerTube.next(videoId = videoId, cookie = cookie))
            val browseId = watch.lyricsBrowseId ?: return null
            InnerTubeParser.parseYtmLyrics(innerTube.browse(browseId, cookie = cookie))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    override suspend fun rateSong(videoId: String, liked: Boolean, cookie: String): Boolean =
        if (!SAFE_VIDEO_ID.matches(videoId)) false
        else innerTube.rateSong(videoId, liked, cookie)

    override suspend fun setSubscription(channelId: String, subscribe: Boolean, cookie: String): Boolean =
        innerTube.setSubscription(channelId, subscribe, cookie)

    override suspend fun createRemotePlaylist(title: String, videoIds: List<String>, cookie: String): String? =
        innerTube.createRemotePlaylist(title, videoIds.filter { SAFE_VIDEO_ID.matches(it) }, cookie)

    private val relatedTabCache = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, RelatedTabResult>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RelatedTabResult>?): Boolean = size > 32
        }
    )

    private suspend fun fetchRelatedTab(videoId: String, relatedBrowseId: String?, cookie: String?): RelatedTabResult? {
        relatedTabCache[videoId]?.let { return it }
        val bid = relatedBrowseId?.takeIf { it.startsWith("MPTRt") } ?: return null
        val parsed = kotlinx.coroutines.withTimeoutOrNull(4_000L) {
            try {
                InnerTubeParser.parseRelatedTab(innerTube.browse(bid, cookie))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } ?: return null
        relatedTabCache[videoId] = parsed
        return parsed
    }

    override suspend fun relatedTracks(videoId: String, cookie: String?): List<YtmSong> = try {
        val nextRes = innerTube.next(videoId = videoId, cookie = cookie)
        val watchSongs = nextRes.findAll("playlistPanelVideoRenderer")
            .mapNotNull { InnerTubeParser.parsePanelVideo(it) }
        val relatedBrowseId = nextRes.findAll("tabRenderer")
            .mapNotNull { it.str("endpoint", "browseEndpoint", "browseId") }
            .firstOrNull { it.startsWith("MPTRt") }
        val tabSongs = fetchRelatedTab(videoId, relatedBrowseId, cookie)?.songs.orEmpty()
        if (tabSongs.isEmpty()) {
            watchSongs
        } else {
            // Interleave Up Next continuity with MPTRt* Related similar songs for richer variety.
            val merged = LinkedHashMap<String, YtmSong>()
            val max = maxOf(watchSongs.size, tabSongs.size)
            for (i in 0 until max) {
                watchSongs.getOrNull(i)?.let { merged.putIfAbsent(it.videoId, it) }
                tabSongs.getOrNull(i)?.let { merged.putIfAbsent(it.videoId, it) }
            }
            merged.values.toList()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    override suspend fun relatedArtists(videoId: String, cookie: String?): List<Record> = try {
        relatedTabCache[videoId]?.artists ?: run {
            val nextRes = innerTube.next(videoId = videoId, cookie = cookie)
            val relatedBrowseId = nextRes.findAll("tabRenderer")
                .mapNotNull { it.str("endpoint", "browseEndpoint", "browseId") }
                .firstOrNull { it.startsWith("MPTRt") }
            fetchRelatedTab(videoId, relatedBrowseId, cookie)?.artists.orEmpty()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    override suspend fun artistChannelMeta(channelId: String): Pair<String?, String?> = try {
        val cleanId = if (channelId.startsWith("MPLAUC")) channelId.removePrefix("MPLA") else channelId
        val page = InnerTubeParser.parseArtistPage(cleanId, innerTube.browse(cleanId))
        page.artworkUrl to page.description.takeIf(String::isNotBlank)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null to null
    }

    override suspend fun artistArtwork(channelId: String): String? = artistChannelMeta(channelId).first

    private val SAFE_COLLECTION_ID = Regex("^[A-Za-z0-9_.-]{2,128}$")

    override suspend fun playlist(id: String, cursor: CatalogCursor?): CatalogResult<RemotePlaylist> =
        playlist(id, cursor, cookie = null)

    override suspend fun playlist(id: String, cursor: CatalogCursor?, cookie: String?): CatalogResult<RemotePlaylist> {
        if (!SAFE_COLLECTION_ID.matches(id)) return CatalogResult.Empty
        // A playlist's own rows live in its playlist shelf. The suggestions YouTube Music offers
        // underneath are not members, and the playlist's continuation returns that shelf alone, so
        // both the first page and every continuation are read for membership only. Albums and the
        // podcast page (direct browse) keep their own shelf reading.
        val membershipOnly = !(id.startsWith("MPREb_") || id.startsWith("MPSPP") || id.startsWith("FEmusic_"))
        // Dynamic YouTube Music mixes/radios (RDAMVM*, RDEM*, RDTMAK*, etc.) use `next`, not `browse("VLRD...")`.
        if (cursor == null && id.startsWith("RD") && !id.startsWith("RDCLAK")) {
            val watch = try {
                InnerTubeParser.parseWatchPlaylist(innerTube.next(playlistId = id, cookie = cookie))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (watch != null && watch.tracks.isNotEmpty()) {
                val firstTrack = watch.tracks.first()
                val rec = Record(id, firstTrack.title, firstTrack.artistLabel, "", ArtKey.Night, firstTrack.record.artworkUrl)
                val entries = watch.tracks.uniqueSuggestions().mapIndexed { idx, t -> TrackEntry("$id:$idx", t) }
                return CatalogResult.Success(listOf(RemotePlaylist(rec, entries)), null)
            }
        }
        if (cursor == null) {
            val isDirectBrowse = id.startsWith("MPREb_") || id.startsWith("MPSPP") || id.startsWith("FEmusic_")
            val browseId = if (isDirectBrowse || id.startsWith("VL")) id else "VL$id"
            suspend fun fetchViaInnerTube(authCookie: String?): CatalogResult<RemotePlaylist>? = try {
                val res = innerTube.browse(browseId, cookie = authCookie)
                val first = InnerTubeParser.parseCollectionPage(id, res, offset = 0, membershipOnly = membershipOnly)
                if (first.entries.isNotEmpty()) {
                    // Return the first page immediately. The cursor is an explicit on-demand contract;
                    // preloading up to four serial pages used to delay the first actionable track.
                    val entries = first.entries.distinctBy(TrackEntry::id)
                    val token = InnerTubeParser.continuationToken(res)
                        ?.let { CatalogCursor("it:${entries.size}:$it") }
                    CatalogResult.Success(listOf(first.copy(entries = entries)), token)
                } else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (isDirectBrowse && authCookie == null) throw e else null
            } catch (_: Exception) {
                null
            }
            val fromInnerTube = fetchViaInnerTube(cookie)
                ?: if (cookie != null) fetchViaInnerTube(null) else null
            if (fromInnerTube != null) return fromInnerTube
            if (isDirectBrowse) return CatalogResult.Empty
        }
        if (cursor != null && cursor.token.startsWith("it:")) {
            val rest = cursor.token.removePrefix("it:")
            val startOffset = rest.substringBefore(':').toIntOrNull() ?: 0
            var curToken: String? = rest.substringAfter(':', rest)
            return try {
                if (curToken == null) return CatalogResult.Empty
                val res = innerTube.browseContinuation(curToken, cookie = cookie)
                val parsed = InnerTubeParser.parseCollectionPage(
                    id, res, offset = startOffset, membershipOnly = membershipOnly
                )
                val entries = parsed.entries.distinctBy(TrackEntry::id)
                if (entries.isEmpty()) {
                    CatalogResult.Empty
                } else {
                    val next = InnerTubeParser.continuationToken(res)
                        ?.let { CatalogCursor("it:${startOffset + entries.size}:$it") }
                    CatalogResult.Success(listOf(parsed.copy(entries = entries)), next)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                CatalogResult.Offline
            } catch (_: Exception) {
                CatalogResult.Empty
            }
        }
        return CatalogResult.Empty
    }

    private val visionOs = VisionOsClient(AUTH_HTTP)

    // InnerTubeX with live client catalog/cipher, hedged attempts and post-1 MiB probe; the
    // anonymous visionOS ladder remains the fallback inside YouTubeStreamResolver when InnerTubeX
    // is unavailable or exhausted. NewPipe stays under the caller's explicit policy.
    override suspend fun audioFormats(videoId: String, cookie: String?): List<YtmFormat> =
        resolveAudioFormats(videoId, cookie, AudioQuality.High, excludeUri = null)

    override suspend fun resolveAudioFormats(
        videoId: String,
        cookie: String?,
        quality: AudioQuality,
        excludeUri: String?,
    ): List<YtmFormat> = withContext(Dispatchers.IO) {
        if (!SAFE_VIDEO_ID.matches(videoId)) return@withContext emptyList()
        if (QaFaults.failNativeYoutube()) {
            if (BuildConfig.QA_FAULTS) runCatching { android.util.Log.i("WaveQa", "native_youtube_failure") }
            return@withContext emptyList()
        }
        try {
            val stream = YouTubeStreamResolver.resolve(
                videoId = videoId,
                cookie = cookie,
                maxKbps = maxKbpsForQuality(quality),
                excludeUri = excludeUri,
            ) ?: return@withContext emptyList()
            listOf(
                YtmFormat(
                    url = stream.url,
                    mimeType = stream.mimeType.ifBlank { "audio/webm" },
                    bitrate = stream.kbps * 1_000,
                    drm = false,
                    headers = stream.headers,
                    profileId = stream.profileId,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: YouTubeStreamResolver.PermanentlyUnplayableException) {
            emptyList()
        } catch (e: Exception) {
            debugLog { "native audio resolution failed video=${videoId.hashCode()} ${e.javaClass.simpleName}" }
            emptyList()
        }
    }

    private fun maxKbpsForQuality(quality: AudioQuality): Int = when (quality) {
        AudioQuality.High -> 256
        AudioQuality.Normal -> 135
        AudioQuality.DataSaver -> 64
    }

}

private val SAFE_VIDEO_ID = Regex("^[A-Za-z0-9_-]{6,32}$")

private val HTTP: okhttp3.OkHttpClient by lazy { YOUTUBE_HTTP }

// Dedicated client for authenticated YouTube/InnerTube calls: blocks redirects so Cookie headers never leak cross-host.
internal val AUTH_HTTP: okhttp3.OkHttpClient by lazy {
    YOUTUBE_HTTP.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .debugConnectionListener()
        .build()
}
