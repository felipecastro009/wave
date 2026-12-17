package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

// V15-11: Home releases and real detail pages; sanitized JSON, fake transport, no real calls.
class MusicBrainzPilotTest {
    private val agent = "Wave/0.0-test ( contato-ficticio )"

    private class FakeTransport(val respond: (String) -> MusicBrainzResponse) : MusicBrainzTransport {
        val urls = mutableListOf<String>()
        override suspend fun get(url: String, userAgent: String): MusicBrainzResponse {
            urls += url
            return respond(url)
        }
    }

    private fun ok(body: String) = MusicBrainzResponse(200, body)
    private fun catalog(transport: MusicBrainzTransport) = MusicBrainzCatalog(transport, agent, clock = { 0L }, sleep = {})

    @Test fun homeReleasesQueryCurrentYearOfficialReleases() = runBlocking {
        val transport = FakeTransport { ok(RELEASES) }
        val result = catalog(transport).latestReleases(2026) as CatalogResult.Success<Record>
        assertEquals(listOf("rel-1"), result.items.map(Record::id))
        assertEquals("Lançamento Exemplo", result.items.single().name)
        val url = transport.urls.single()
        assertTrue(url.startsWith("https://musicbrainz.org/ws/2/release?query="))
        assertTrue(url.contains("2026-01-01") && url.contains("status%3Aofficial"))
        assertTrue("inc=" !in url && "coverartarchive" !in url)
    }

    @Test fun regionalNewsUsesRecentDatesAndTheSelectedMarket() = runBlocking {
        val transport = FakeTransport { ok(RELEASES) }
        catalog(transport).recentReleases("BR", today = java.time.LocalDate.parse("2026-04-01"))
        val url = java.net.URLDecoder.decode(transport.urls.single(), "UTF-8")
        assertTrue(url.contains("date:[2026-01-01 TO 2026-04-01]"))
        assertTrue(url.contains("country:BR"))
    }

    @Test fun artistNewsCanSearchDifferentMarketsWithoutChangingTheRegionalShelf() = runBlocking {
        val transport = FakeTransport { ok(RELEASES) }
        catalog(transport).recentReleases("", listOf("Luedji Luna", "Liniker"),
            today = java.time.LocalDate.parse("2026-04-01"))
        val url = java.net.URLDecoder.decode(transport.urls.single(), "UTF-8")
        assertTrue(url.contains("artist:"))
        assertTrue(url.contains("Luedji Luna") && url.contains("Liniker"))
        assertTrue(!url.contains("country:"))
    }

    @Test fun homeAndDetailFailuresAreNotSuccessSoTheSimulatedCatalogStays() = runBlocking {
        val failures = listOf<MusicBrainzTransport>(
            FakeTransport { MusicBrainzResponse(429, "") },
            FakeTransport { MusicBrainzResponse(503, "") },
            FakeTransport { throw IOException("offline") }
        )
        assertEquals(
            listOf(CatalogResult.RateLimited, CatalogResult.ServiceUnavailable, CatalogResult.Offline),
            failures.map { catalog(it).latestReleases(2026) }
        )
        assertEquals(
            listOf(CatalogResult.RateLimited, CatalogResult.ServiceUnavailable, CatalogResult.Offline),
            failures.map { catalog(it).release("rel-1") }
        )
        val unconfigured = FakeTransport { ok(RELEASES) }
        val mb = remoteSearchSource(enabled = true, userAgent = "", transport = unconfigured)!!
        assertEquals(CatalogResult.NotConfigured, mb.latestReleases(2026))
        assertEquals(CatalogResult.NotConfigured, mb.release("rel-1"))
        assertTrue(unconfigured.urls.isEmpty())
    }

    @Test fun releaseDetailReadsTitleArtistDateTypeAndDurations() = runBlocking {
        val transport = FakeTransport { ok(RELEASE) }
        val detail = (catalog(transport).release("rel-1") as CatalogResult.Success<RemoteRelease>).items.single()
        assertEquals("Lançamento Exemplo", detail.record.name)
        assertEquals("Artista Exemplo", detail.record.artist)
        assertEquals("2026-03-14", detail.date)
        assertEquals("Album", detail.type)
        assertEquals(Record("art-1", "", "Artista Exemplo", "", ArtKey.Jade), detail.artist)
        assertEquals(listOf("Faixa Um" to 215, "Faixa Dois" to 0), detail.entries.map { it.track.title to it.track.seconds })
        assertTrue(detail.entries.all { it.track.artwork == null })
        val url = transport.urls.single()
        assertTrue(url.startsWith("https://musicbrainz.org/ws/2/release/rel-1?"))
        val incs = Regex("inc=([^&]*)").find(url)!!.groupValues[1].split("+")
        assertTrue(incs.all { it in MB_ALLOWED_INC })
    }

    @Test fun homeSearchAndDetailShareTheOneRequestPerSecondLimiter() = runBlocking {
        var now = 0L
        val sent = mutableListOf<Long>()
        val transport = FakeTransport {
            sent += now
            when {
                it.contains("/release/") -> ok(RELEASE)
                it.contains("/artist?") -> ok(ARTISTS)
                else -> ok(RELEASES)
            }
        }
        val mb = MusicBrainzCatalog(transport, agent, clock = { now }, sleep = { now += it })
        mb.latestReleases(2026)
        mb.searchRemote("exemplo")
        mb.release("rel-1")
        mb.artistReleases("art-1")
        assertEquals(listOf(0L, 1000L, 2000L, 3000L, 4000L), sent)
    }

    private companion object {
        const val RELEASES = """{"count":1,"offset":0,"releases":[{"id":"rel-1","title":"Lançamento Exemplo","date":"2026-03-14",
            "artist-credit":[{"name":"Artista Exemplo","artist":{"id":"art-1","name":"Artista Exemplo"}}]}]}"""
        const val ARTISTS = """{"count":1,"offset":0,"artists":[{"id":"art-1","name":"Artista Exemplo"}]}"""
        const val RELEASE = """{"id":"rel-1","title":"Lançamento Exemplo","date":"2026-03-14","tags":[{"name":"ignorada"}],
            "release-group":{"id":"rg-1","primary-type":"Album"},
            "artist-credit":[{"name":"Artista Exemplo","artist":{"id":"art-1","name":"Artista Exemplo"}}],
            "media":[{"tracks":[
                {"id":"trk-1","title":"Faixa Um","length":215000,"recording":{"id":"rec-1","title":"Faixa Um"}},
                {"id":"trk-2","title":"Faixa Dois","recording":{"id":"rec-2","title":"Faixa Dois"}}
            ]}]}"""
    }
}
