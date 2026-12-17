package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// V17-08-F01: screens reach providers only through CatalogRepository; MusicModel never exposes a concrete provider.
class ScreenContractTest {
    private val concrete = setOf(MusicBrainzCatalog::class.java, YouTubeMusicProvider::class.java)

    @Test fun musicModelExposesOnlyTheCatalogContract() {
        val exposed = MusicModel::class.java.methods.filter { it.name.startsWith("get") }.map { it.returnType }
        assertTrue(exposed.none { it in concrete })
        assertEquals(CatalogRepository::class.java, MusicModel::class.java.getMethod("getRemote").returnType)
        assertEquals(CatalogRepository::class.java, MusicModel::class.java.getMethod("getYoutube").returnType)
    }

    @Test fun providersImplementCatalogRepository() {
        concrete.forEach { assertTrue(CatalogRepository::class.java.isAssignableFrom(it)) }
    }

    @Test fun searchRemoteAndReleaseWorkThroughTheContract() = runBlocking {
        val catalog: CatalogRepository = Catalog
        val found = catalog.searchRemote("mare") as RemoteSearch.Real
        assertEquals(listOf("neon"), found.releases.map { it.id })
        assertEquals(CatalogResult.NotConfigured, catalog.release("neon"))
    }

    @Test fun youTubeSearchWorksThroughTheContract() = runBlocking {
        val backend = object : YouTubeMusicBackend {
            override suspend fun search(query: String) = listOf(YtmSong("abc123", "Canção", listOf("Artista"), null, 201))
            override suspend fun audioFormats(videoId: String, cookie: String?) = emptyList<YtmFormat>()
        }
        val provider: CatalogRepository = YouTubeMusicProvider(backend)
        assertEquals(listOf("ytm:abc123"), (provider.searchTracks("canção") as CatalogResult.Success).items.map { it.id })
    }
}
