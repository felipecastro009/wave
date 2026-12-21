package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

// Fake transport only: no test reaches the network.
class YouTubeMusicProviderTest {
    private class FakeBackend(
        val songs: List<YtmSong> = emptyList(),
        val formats: List<YtmFormat> = emptyList(),
        val artists: List<Record> = emptyList(),
        val artistPages: Map<String, RemoteArtistPage> = emptyMap(),
        val related: List<YtmSong> = emptyList(),
        val error: Exception? = null
    ) : YouTubeMusicBackend {
        val asked = mutableListOf<String>()
        val sessions = mutableListOf<String?>()
        override suspend fun search(query: String): List<YtmSong> { error?.let { throw it }; return songs }
        override suspend fun searchPodcasts(query: String): List<Record> { error?.let { throw it }; return emptyList() }
        override suspend fun searchArtists(query: String): List<Record> { error?.let { throw it }; return artists }
        override suspend fun artistPage(browseId: String): RemoteArtistPage? { error?.let { throw it }; return artistPages[browseId] }
        override suspend fun relatedTracks(videoId: String, cookie: String?): List<YtmSong> { error?.let { throw it }; return related }
        override suspend fun audioFormats(videoId: String, cookie: String?): List<YtmFormat> {
            asked += videoId; sessions += cookie; error?.let { throw it }; return formats
        }
    }

    @Test fun emptyPodcastFeedAndFailedFallbackStayDistinct() = runBlocking {
        val empty = YouTubeMusicProvider(FakeBackend()).podcastsFeed()
        val unavailable = YouTubeMusicProvider(FakeBackend(error = IOException())).podcastsFeed()
        assertFalse(empty.loadFailed)
        assertTrue(unavailable.loadFailed)
        assertTrue(empty.mixes.isEmpty() && unavailable.mixes.isEmpty())
    }

    // Synthetic placeholder, not a real cookie value.
    private val fakeSession = "SAPISID=placeholder"

    @Test fun premiumBadgeRequiresTheMembershipCardAndPremiumAccountLogo() {
        val page = """{
          "responseContext":{"mainAppWebResponseContext":{"loggedOut":false}},
          "topbar":{"desktopTopbarRenderer":{"logo":{"topbarLogoRenderer":{
            "tooltipText":{"runs":[{"text":"YouTube Premium"}]}
          }}}},
          "contents":{"cardItemRenderer":{"headingRenderer":{"cardItemTextWithImageRenderer":{
            "imageRenderer":{"themedImageRenderer":{"imageLight":{
              "accessibility":{"accessibilityData":{"label":"YouTube Premium"}}
            }}}
          }}}}
        }"""
        fun confirmed(source: String) =
            InnerTubeParser.hasConfirmedYouTubePremium(Json.parseToJsonElement(source).jsonObject)

        assertTrue(confirmed(page))
        assertTrue(confirmed(page.replaceFirst("YouTube Premium", "Página inicial do YouTube Premium")))
        assertFalse(confirmed(page.replace("false", "true")))
        assertFalse(confirmed(page.replaceFirst("YouTube Premium", "YouTube")))
        assertFalse(confirmed(page.replace("\"label\":\"YouTube Premium\"", "\"label\":\"Music Premium\"")))
        assertFalse(confirmed("{}"))
    }

    @Test fun streamUrlIsAnonymousWithoutSessionAndSignedInWithOne() = runBlocking {
        val track = Track("ytm:abc123", "Canção", Catalog.tracks.first().record, 201)
        val backend = FakeBackend(formats = listOf(YtmFormat("https://a/ok", "audio/mp4", 1, drm = false)))
        YouTubeMusicProvider(backend).streamUrl(track)
        YouTubeMusicProvider(backend) { "PREF=x" }.streamUrl(track)
        YouTubeMusicProvider(backend) { fakeSession }.streamUrl(track)
        assertEquals(listOf(null, null, fakeSession), backend.sessions)
    }

    private val song = YtmSong("abc123", "Canção", listOf("Artista"), "Álbum", 201)

    @Test fun searchMapsSongsToYtmTracks() = runBlocking {
        val result = YouTubeMusicProvider(FakeBackend(songs = listOf(song))).searchTracks("canção") as CatalogResult.Success
        val track = result.items.single()
        assertEquals("ytm:abc123", track.id)
        assertEquals("Canção", track.title)
        assertEquals("Artista", track.artistLabel)
        assertEquals(201, track.seconds)
    }

    // DEC-RAES-019: the official cover travels on the record; the generated art (ArtKey) stays as fallback and palette.
    @Test fun searchCarriesOfficialCoverAndKeepsGeneratedArt() = runBlocking {
        val withCover = song.copy(thumbnail = "https://img.invalid/cover")
        val withoutCover = song.copy(videoId = "def456")
        val tracks = (YouTubeMusicProvider(FakeBackend(songs = listOf(withCover, withoutCover))).searchTracks("x") as CatalogResult.Success).items
        assertEquals("https://img.invalid/cover", tracks[0].record.artworkUrl)
        assertNull(tracks[1].record.artworkUrl)
        assertEquals(ArtKey.Night, tracks[0].artwork)
    }

    @Test fun bestThumbnailPicksWidestWithoutResizing() {
        val thumbs = listOf("https://img.invalid/s" to 60, "https://img.invalid/l" to 544, "https://img.invalid/m" to 226)
        assertEquals("https://img.invalid/l", bestThumbnail(thumbs))
        assertEquals("https://img.invalid/u", bestThumbnail(listOf("https://img.invalid/u" to -1)))
        assertNull(bestThumbnail(emptyList()))
        assertNull(bestThumbnail(listOf("" to 544)))
    }

    @Test fun simulatedCatalogHasNoOfficialCover() {
        assertTrue(Catalog.records.all { it.artworkUrl == null })
        assertTrue(Catalog.tracks.all { it.record.artworkUrl == null })
        assertNull(youTubeMusicSource(enabled = false))
    }

    @Test fun searchFailuresBecomeFallbackStates() = runBlocking {
        assertEquals(CatalogResult.Empty, YouTubeMusicProvider(FakeBackend()).searchTracks("x"))
        assertEquals(CatalogResult.Offline, YouTubeMusicProvider(FakeBackend(error = IOException())).searchTracks("x"))
        assertTrue(YouTubeMusicProvider(FakeBackend(error = IllegalStateException())).searchTracks("x") is CatalogResult.Failure)
    }

    @Test fun streamUrlDiscardsProtectedFormatsAndPicksHighestBitrate() = runBlocking {
        val backend = FakeBackend(formats = listOf(
            YtmFormat("https://a/low", "audio/mp4", 48_000, drm = false),
            YtmFormat("https://a/drm", "audio/mp4", 256_000, drm = true),
            YtmFormat("https://a/high", "audio/webm", 160_000, drm = false)
        ))
        val provider = YouTubeMusicProvider(backend)
        val track = Track("ytm:abc123", "Canção", Catalog.tracks.first().record, 201)
        assertEquals("https://a/high", provider.streamUrl(track))
        assertEquals(listOf("abc123"), backend.asked)
    }

    @Test fun nativeStreamResolutionReceivesQualityAndExcludedUri() = runBlocking {
        var seenQuality: AudioQuality? = null
        var excluded: String? = null
        val backend = object : YouTubeMusicBackend {
            override suspend fun search(query: String): List<YtmSong> = emptyList()
            override suspend fun audioFormats(videoId: String, cookie: String?): List<YtmFormat> = emptyList()
            override suspend fun resolveAudioFormats(
                videoId: String,
                cookie: String?,
                quality: AudioQuality,
                excludeUri: String?,
            ): List<YtmFormat> {
                seenQuality = quality
                excluded = excludeUri
                return listOf(YtmFormat("https://a/new", "audio/webm", 128_000, drm = false))
            }
        }
        val track = Track("ytm:abc123", "Canção", Catalog.tracks.first().record, 201)
        val format = YouTubeMusicProvider(backend).streamFormat(
            track,
            AudioQuality.Normal,
            excludeUri = "https://a/old",
        )
        assertEquals("https://a/new", format?.url)
        assertEquals(AudioQuality.Normal, seenQuality)
        assertEquals("https://a/old", excluded)
    }

    @Test fun streamUrlIsNullWhenOnlyProtectedFailingOrNotYtm() = runBlocking {
        val track = Track("ytm:abc123", "Canção", Catalog.tracks.first().record, 201)
        assertNull(YouTubeMusicProvider(FakeBackend(formats = listOf(YtmFormat("https://a/drm", "audio/mp4", 1, drm = true)))).streamUrl(track))
        assertNull(YouTubeMusicProvider(FakeBackend(error = IOException())).streamUrl(track))
        val backend = FakeBackend(formats = listOf(YtmFormat("https://a/ok", "audio/mp4", 1, drm = false)))
        assertNull(YouTubeMusicProvider(backend).streamUrl(Catalog.tracks.first()))
        assertTrue(backend.asked.isEmpty())
    }

    @Test fun flagOffKeepsSimulatedCatalog() {
        assertNull(youTubeMusicSource(enabled = false) { error("backend must not be created") })
        assertEquals(BuildConfig.YTM_PILOT, youTubeMusicPilot)
    }

    @Test fun searchedTrackFeedsTheRealEngine() = runBlocking {
        val provider = YouTubeMusicProvider(FakeBackend(songs = listOf(song), formats = listOf(YtmFormat("https://a/ok", "audio/mp4", 1, drm = false))))
        val tracks = (provider.searchTracks("x") as CatalogResult.Success).items
        val loads = mutableListOf<String>()
        val transport = object : AudioTransport {
            override var onEnded: () -> Unit = {}
            override var onFailed: () -> Unit = {}
            override val positionMs = 0L
            override val durationMs = 0L
            override fun load(uri: String) { loads += uri }
            override fun play() {}
            override fun pause() {}
            override fun seekTo(ms: Long) {}
            override fun release() {}
        }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val engine = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport, provider::streamUrl)
        engine.play(tracks, tracks.first())
        assertEquals(listOf("https://a/ok"), loads)
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
    }

    @Test fun innerTubeSearchCachesArtistAndAlbumIdsAndResolvesArtistPage() = runBlocking {
        val linkedSong = song.copy(artistId = "UC_artist_1", albumId = "MPREb_album_1")
        val page = RemoteArtistPage(
            id = "UC_artist_1",
            name = "Songs Five Music",
            artworkUrl = "https://lh3.googleusercontent.com/artist-banner=w1200-h600",
            subtitle = "120K monthly listeners",
            description = "",
            songs = emptyList(),
            albums = listOf(Record("MPREb_album_1", "Álbum", "Songs Five Music", "", ArtKey.Night, "https://lh3.googleusercontent.com/cover=w544-h544")),
            relatedArtists = emptyList()
        )
        val provider = YouTubeMusicProvider(FakeBackend(
            songs = listOf(linkedSong),
            artists = listOf(Record("UC_artist_1", "", "Songs Five Music", "Artist", ArtKey.Night, page.artworkUrl)),
            artistPages = mapOf("UC_artist_1" to page),
            related = listOf(song.copy(videoId = "rel1", title = "Relacionada"))
        ))
        val tracks = (provider.searchTracks("songs five") as CatalogResult.Success).items
        assertEquals("UC_artist_1", provider.artistIdFor(tracks.first().id))
        assertEquals("MPREb_album_1", provider.albumIdFor(tracks.first().id))
        val artistResult = provider.artistPage("UC_artist_1") as CatalogResult.Success
        assertEquals("https://lh3.googleusercontent.com/artist-banner=w1200-h600", artistResult.items.single().artworkUrl)
        val recs = provider.recommendations(tracks.first().id)
        assertEquals(listOf("ytm:rel1"), recs.map(Track::id))
    }

    @Test fun innerTubeDurationParserHandlesMinutesAndHours() {
        assertEquals(222, parseDurationSeconds("3:42"))
        assertEquals(3665, parseDurationSeconds("1:01:05"))
        assertEquals(0, parseDurationSeconds("invalid"))
        assertEquals(0, parseDurationSeconds(null))
    }

    @Test fun curatedRecommendationsInterleavesSeedsExcludesRecentAndDiversifiesArtists() = runBlocking {
        val backend = object : YouTubeMusicBackend {
            override suspend fun search(query: String) = emptyList<YtmSong>()
            override suspend fun audioFormats(videoId: String, cookie: String?) = emptyList<YtmFormat>()
            override suspend fun relatedTracks(videoId: String, cookie: String?): List<YtmSong> = when (videoId) {
                "seedA" -> listOf(
                    YtmSong("a1", "A1", listOf("Artista 1"), null, 180, "https://img.invalid/a1"),
                    YtmSong("a2", "A2", listOf("Artista 1"), null, 180, "https://img.invalid/a2"),
                    YtmSong("recent1", "Recent", listOf("Artista R"), null, 180, "https://img.invalid/r1")
                )
                "seedB" -> listOf(
                    YtmSong("b1", "B1", listOf("Artista 2"), null, 180, "https://img.invalid/b1"),
                    YtmSong("b2", "B2", listOf("Artista 3"), null, 180, "https://img.invalid/b2")
                )
                else -> emptyList()
            }
        }
        val provider = YouTubeMusicProvider(backend)
        val recA = Record("alA", "Album A", "Seed Artist A", "", ArtKey.Night, "https://img.invalid/sa")
        val recB = Record("alB", "Album B", "Seed Artist B", "", ArtKey.Night, "https://img.invalid/sb")
        val seeds = listOf(
            Track("ytm:seedA", "Seed A", recA, 200, listOf("Seed Artist A")),
            Track("ytm:seedB", "Seed B", recB, 200, listOf("Seed Artist B"))
        )
        val result = provider.curatedRecommendations(seeds, excludeIds = setOf("ytm:recent1"), limit = 3)
        assertEquals(listOf("ytm:a1", "ytm:b1", "ytm:b2"), result.map(Track::id))
    }
}
