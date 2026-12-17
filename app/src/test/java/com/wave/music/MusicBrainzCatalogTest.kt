package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class MusicBrainzCatalogTest {
    // Fictitious value; no real contact in code or tests (V13-03 section 4).
    private val agent = "Wave/0.0-test ( contato-ficticio )"

    private class FakeTransport(val respond: (String) -> MusicBrainzResponse) : MusicBrainzTransport {
        val urls = mutableListOf<String>()
        val agents = mutableListOf<String>()
        override suspend fun get(url: String, userAgent: String): MusicBrainzResponse {
            urls += url
            agents += userAgent
            return respond(url)
        }
    }

    private fun ok(body: String) = MusicBrainzResponse(200, body)
    private fun catalog(transport: MusicBrainzTransport, userAgent: String? = agent) =
        MusicBrainzCatalog(transport, userAgent, clock = { 0L }, sleep = {})

    @Test fun pilotFlagFollowsBuildTypeAndReleaseHasNoRemoteSource() {
        assertEquals(BuildConfig.DEBUG, BuildConfig.MB_PILOT)
        if (!BuildConfig.DEBUG) assertEquals("", BuildConfig.MB_USER_AGENT)
        val transport = FakeTransport { ok(SEARCH) }
        assertNull(remoteSearchSource(enabled = false, userAgent = agent, transport = transport))
        assertTrue(transport.urls.isEmpty())
    }

    @Test fun switchingThePilotOffRemovesTheDefaultRemoteSource() {
        val previous = musicBrainzPilot
        try {
            musicBrainzPilot = false
            assertNull(remoteSearchSource(userAgent = agent, transport = FakeTransport { ok(SEARCH) }))
        } finally {
            musicBrainzPilot = previous
        }
    }

    @Test fun missingConfigurationFallsBackWithoutSending() = runBlocking {
        val transport = FakeTransport { ok(RELEASE_SEARCH) }
        val mb = remoteSearchSource(enabled = true, userAgent = "", transport = transport)!!
        assertEquals(RemoteSearch.Fallback(CatalogResult.NotConfigured), mb.searchRemote("mare"))
        assertTrue(transport.urls.isEmpty())
    }

    @Test fun remoteSearchFallsBackOn429503OfflineAndInvalid() = runBlocking {
        val reasons = listOf<FakeTransport>(
            FakeTransport { MusicBrainzResponse(429, "") },
            FakeTransport { MusicBrainzResponse(503, "") },
            FakeTransport { throw IOException("offline") },
            FakeTransport { ok("{") }
        ).map { catalog(it).searchRemote("mare") }
        assertEquals(
            listOf(CatalogResult.RateLimited, CatalogResult.ServiceUnavailable, CatalogResult.Offline, CatalogResult.InvalidResponse)
                .map { RemoteSearch.Fallback(it) },
            reasons
        )
    }

    @Test fun remoteSearchReturnsReleasesAndArtistsWithCursors() = runBlocking {
        val transport = FakeTransport { if (it.contains("/artist?")) ok(ARTIST_SEARCH) else ok(RELEASE_SEARCH) }
        val mb = catalog(transport)
        val first = mb.searchRemote("exemplo", limit = 1) as RemoteSearch.Real
        assertEquals(listOf(Record("rel-1", "Lançamento Exemplo", "Artista Exemplo", "", ArtKey.Jade)), first.releases)
        assertEquals("Artista Exemplo", first.artists.single().artist)
        assertEquals(CatalogCursor("1"), first.releasesNext)
        assertEquals(null, first.artistsNext)
        assertTrue(transport.urls[0].startsWith("https://musicbrainz.org/ws/2/release?query=exemplo"))
        assertTrue(transport.urls[1].startsWith("https://musicbrainz.org/ws/2/artist?query=exemplo"))
        assertTrue(transport.urls.none { "inc=" in it || "coverartarchive" in it })
        mb.searchRemote("exemplo", after = first, limit = 1)
        assertEquals(3, transport.urls.size)
        assertTrue(transport.urls[2].contains("/release?") && transport.urls[2].contains("offset=1"))
    }

    @Test fun remoteSearchKeepsOneRequestPerSecond() = runBlocking {
        var now = 0L
        val sent = mutableListOf<Long>()
        val transport = FakeTransport { sent += now; if (it.contains("/artist?")) ok(ARTIST_SEARCH) else ok(RELEASE_SEARCH) }
        val mb = MusicBrainzCatalog(transport, agent, clock = { now }, sleep = { now += it })
        mb.searchRemote("exemplo")
        mb.searchRemote("outra")
        assertEquals(listOf(0L, 1000L, 2000L, 3000L), sent)
    }

    @Test fun httpsTransportRejectsOtherDestinations() = runBlocking {
        for (url in listOf("http://musicbrainz.org/ws/2/release", "https://coverartarchive.org/release/x", "https://example.org/ws/2/x")) {
            try {
                HttpsTransport.get(url, agent)
                fail("$url deveria ser rejeitado")
            } catch (expected: IllegalArgumentException) {
            }
        }
    }

    @Test fun missingOrMalformedUserAgentSendsNothing() = runBlocking {
        val transport = FakeTransport { ok(SEARCH) }
        for (value in listOf(null, "", "Java/1.6.0_24", "Wave/0.1")) {
            val mb = catalog(transport, value)
            assertEquals(CatalogResult.NotConfigured, mb.searchTracks("mare"))
            assertEquals(CatalogResult.NotConfigured, mb.artistReleases("art-1"))
            assertEquals(CatalogResult.NotConfigured, mb.releaseEntries("rel-1"))
        }
        assertTrue(transport.urls.isEmpty())
    }

    @Test fun userAgentFromConfigurationIsSentOnEveryRequest() = runBlocking {
        val transport = FakeTransport { ok(SEARCH) }
        catalog(transport).searchTracks("mare")
        assertEquals(listOf(agent), transport.agents)
    }

    @Test fun requestsAreSpacedByAtLeastOneSecond() = runBlocking {
        var now = 0L
        val sent = mutableListOf<Long>()
        val sleeps = mutableListOf<Long>()
        val transport = FakeTransport { sent += now; ok(SEARCH) }
        val mb = MusicBrainzCatalog(transport, agent, clock = { now }, sleep = { sleeps += it; now += it })
        repeat(3) { mb.searchTracks("mare") }
        assertEquals(listOf(0L, 1000L, 2000L), sent)
        assertEquals(listOf(1000L, 1000L), sleeps)
        now += 1500
        mb.searchTracks("mare")
        assertEquals(listOf(1000L, 1000L), sleeps)
    }

    @Test fun incAllowListRejectsNonCommercialAndAuthenticatedData() {
        for (blocked in listOf("tags", "genres", "ratings", "annotation", "user-tags", "user-ratings", "user-genres")) {
            try {
                musicBrainzInc("artist-credits", blocked)
                fail("inc=$blocked deveria ser rejeitado")
            } catch (expected: IllegalArgumentException) {
            }
        }
        assertEquals("recordings+artist-credits", musicBrainzInc("recordings", "artist-credits"))
    }

    @Test fun requestsOnlyUseAllowedInc() = runBlocking {
        val transport = FakeTransport { if (it.contains("/release/")) ok(RELEASE) else ok(BROWSE) }
        val mb = catalog(transport)
        mb.artistReleases("art-1")
        mb.releaseEntries("rel-1")
        val incs = transport.urls.flatMap { url -> Regex("inc=([^&]*)").findAll(url).flatMap { it.groupValues[1].split("+") }.toList() }
        assertTrue(incs.isNotEmpty())
        assertTrue(incs.all { it in MB_ALLOWED_INC })
    }

    @Test fun errorsMapToDistinctStates() = runBlocking {
        val states = listOf<FakeTransport>(
            FakeTransport { MusicBrainzResponse(503, "") },
            FakeTransport { MusicBrainzResponse(429, "") },
            FakeTransport { throw IOException("offline") },
            FakeTransport { ok("<html>erro</html>") },
            FakeTransport { ok("""{"count":1,"offset":0,"recordings":[{"title":"sem id"}]}""") }
        ).map { catalog(it).searchTracks("mare") }
        assertEquals(
            listOf(CatalogResult.ServiceUnavailable, CatalogResult.RateLimited, CatalogResult.Offline,
                CatalogResult.InvalidResponse, CatalogResult.InvalidResponse),
            states
        )
        assertEquals(4, states.toSet().size)
    }

    @Test fun searchMapsRecordingsAndWalksOpaqueCursor() = runBlocking {
        val transport = FakeTransport { ok(SEARCH) }
        val mb = catalog(transport)
        val first = mb.searchTracks("maré alta", limit = 1) as CatalogResult.Success<Track>
        val track = first.items.single()
        assertEquals("rec-1", track.id)
        assertEquals("Maré Alta", track.title)
        assertEquals(215, track.seconds)
        assertEquals(listOf("Artista Exemplo"), track.artists)
        assertEquals("rel-1", track.record.id)
        assertEquals("", track.record.genre)
        assertTrue(transport.urls[0].contains("query=mar%C3%A9+alta"))
        assertTrue(transport.urls[0].contains("offset=0"))
        mb.searchTracks("maré alta", first.next, limit = 1)
        assertTrue(transport.urls[1].contains("offset=1"))
        assertTrue(mb.searchTracks("mare", CatalogCursor("x")) is CatalogResult.Failure)
    }

    @Test fun artistReleasesAndReleaseEntriesMapToContract() = runBlocking {
        val transport = FakeTransport { if (it.contains("/release/")) ok(RELEASE) else ok(BROWSE) }
        val mb = catalog(transport)
        val releases = mb.artistReleases("art-1") as CatalogResult.Success<Record>
        assertEquals(listOf(Record("rel-1", "Lançamento Exemplo", "Artista Exemplo", "", ArtKey.Jade)), releases.items)
        assertEquals(null, releases.next)
        val first = mb.releaseEntries("rel-1", limit = 1) as CatalogResult.Success<TrackEntry>
        assertEquals("trk-1", first.items.single().id)
        val second = mb.releaseEntries("rel-1", first.next, limit = 1) as CatalogResult.Success<TrackEntry>
        assertEquals("rec-2", second.items.single().track.id)
        assertEquals(0, second.items.single().track.seconds)
        assertEquals(null, second.next)
    }

    @Test fun missingReleaseIsEmpty() = runBlocking {
        assertEquals(CatalogResult.Empty, catalog(FakeTransport { MusicBrainzResponse(404, "") }).releaseEntries("inexistente"))
    }

    private companion object {
        // Sanitized responses: fictitious ids and names; tags, genres and annotation present to prove they are ignored.
        const val CREDIT = """[{"name":"Artista Exemplo","joinphrase":"","artist":{"id":"art-1","name":"Artista Exemplo"}}]"""
        const val SEARCH = """{"created":"2026-01-01T00:00:00.000Z","count":2,"offset":0,"recordings":[
            {"id":"rec-1","score":100,"title":"Maré Alta","length":215000,"artist-credit":$CREDIT,
             "releases":[{"id":"rel-1","title":"Lançamento Exemplo"}],"tags":[{"count":1,"name":"mpb"}]}]}"""
        const val RELEASE_SEARCH = """{"created":"2026-01-01T00:00:00.000Z","count":2,"offset":0,"releases":[
            {"id":"rel-1","score":100,"title":"Lançamento Exemplo","artist-credit":$CREDIT,"tags":[{"count":1,"name":"mpb"}]}]}"""
        const val ARTIST_SEARCH = """{"created":"2026-01-01T00:00:00.000Z","count":1,"offset":0,"artists":[
            {"id":"art-1","score":100,"name":"Artista Exemplo","sort-name":"Exemplo, Artista","tags":[{"count":1,"name":"mpb"}]}]}"""
        const val BROWSE ="""{"release-count":1,"release-offset":0,"releases":[
            {"id":"rel-1","title":"Lançamento Exemplo","artist-credit":$CREDIT,"genres":[{"name":"mpb"}]}]}"""
        const val RELEASE = """{"id":"rel-1","title":"Lançamento Exemplo","artist-credit":$CREDIT,"annotation":"texto",
            "media":[{"position":1,"tracks":[
              {"id":"trk-1","position":1,"title":"Maré Alta","length":215000,"recording":{"id":"rec-1","title":"Maré Alta","length":215000}},
              {"id":"trk-2","position":2,"title":"Sem Duração","length":null,"recording":{"id":"rec-2","title":"Sem Duração","length":null}}]}]}"""
    }
}
