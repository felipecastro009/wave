package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogContractTest {
    private val catalog: CatalogRepository = Catalog

    @Test fun searchCursorWalksEveryMatchExactlyOnce() = runBlocking {
        val collected = mutableListOf<Track>()
        var cursor: CatalogCursor? = null
        do {
            val page = catalog.searchTracks("mare", cursor, limit = 1) as CatalogResult.Success<Track>
            collected += page.items
            cursor = page.next
        } while (cursor != null)
        assertEquals(catalog.search("mare"), collected)
    }

    @Test fun resultTypesDistinguishEmptyAndFailure() = runBlocking {
        assertEquals(CatalogResult.Empty, catalog.searchTracks("trompete sideral"))
        assertEquals(CatalogResult.Empty, catalog.releaseEntries("inexistente"))
        assertTrue(catalog.searchTracks("mare", CatalogCursor("x")) is CatalogResult.Failure)
    }

    @Test fun artistAndReleaseQueriesUseTheRepository() = runBlocking {
        val releases = catalog.artistReleases("Lucas Veloso") as CatalogResult.Success<Record>
        assertEquals(listOf("acustico"), releases.items.map { it.id })
        val entries = catalog.releaseEntries("mostarda") as CatalogResult.Success<TrackEntry>
        assertEquals("mostarda:1", entries.items.first().id)
        assertEquals(null, entries.next)
    }

    @Test fun queriesCooperateWithCancellation() = runBlocking {
        var finished = false
        launch {
            coroutineContext.job.cancel()
            catalog.searchTracks("")
            finished = true
        }.join()
        assertFalse(finished)
    }

    @Test fun libraryKeysSeparateIdSpacesAndMigrateLegacyValues() {
        assertNotEquals(libraryKey(LibraryKind.Track, "x"), libraryKey(LibraryKind.Album, "x"))
        assertNotEquals(libraryKey(LibraryKind.Album, "x"), libraryKey(LibraryKind.Artist, "x"))
        assertEquals("album:x", libraryKey(LibraryKind.Album, "x"))
        val records = catalog.records
        // Legacy untyped values.
        assertEquals("album:horizonte", typedLibraryKey("horizonte", records))
        assertEquals("artist:Lucas Veloso", typedLibraryKey("artist-acustico", records))
        assertEquals("track:neon-0", typedLibraryKey("neon-0", records))
        // Previous typed scheme: release: becomes album:, artist keys stop carrying a Record id.
        assertEquals("album:horizonte", typedLibraryKey("release:horizonte", records))
        assertEquals("artist:Lucas Veloso", typedLibraryKey("artist:acustico", records))
        // Current keys and unknown ids are kept, never dropped.
        assertEquals("track:neon-0", typedLibraryKey("track:neon-0", records))
        assertEquals("artist:Lucas Veloso", typedLibraryKey("artist:Lucas Veloso", records))
        assertEquals("artist:desconhecido", typedLibraryKey("artist-desconhecido", records))
        val legacy = setOf("horizonte", "mostarda", "artist-acustico", "neon-0")
        assertEquals(legacy.size, legacy.map { typedLibraryKey(it, records) }.toSet().size)
    }

    @Test fun artKeysResolveToDistinctDrawablesInTheUiLayer() {
        assertEquals(ArtKey.entries.size, ArtKey.entries.map(::artDrawable).toSet().size)
        assertEquals(R.drawable.jade, artDrawable(ArtKey.Jade))
        assertEquals(R.drawable.mustard, artDrawable(catalog.records.first { it.id == "mostarda" }.art))
        assertEquals(R.drawable.destaque_noite, artDrawable(ArtKey.Night))
        assertEquals(R.drawable.destaque_foco, artDrawable(ArtKey.Focus))
    }

    @Test fun remoteAdapterMatchesTextWithoutTheSimulatedProvider() {
        val remote: CatalogRepository = MusicBrainzCatalog(MusicBrainzTransport { _, _ -> error("sem rede") }, null)
        assertTrue(remote.matches("petroleo ceu", "Brisa de Petróleo Céu"))
        assertFalse(remote.matches("trompete", "Brisa de Petróleo"))
        assertEquals(textMatches("mare", "Maré de Neon"), remote.matches("mare", "Maré de Neon"))
    }

    @Test fun engineDoesNotDependOnCatalogSizeOrOrder() {
        val small = object : CatalogRepository by Catalog {
            val a = Record("a", "A", "Artista A", "G", ArtKey.Jade)
            val b = Record("b", "B", "Artista B", "G", ArtKey.Jade)
            override val records = listOf(a, b)
            override val tracks = listOf(Track("a-0", "A0", a, 10), Track("b-0", "B0", b, 10), Track("b-1", "B1", b, 10))
        }
        val engine = SimulatedPlaybackEngine(CoroutineScope(Dispatchers.Unconfined), small, { 0L }, { false })
        assertEquals(listOf("b-0", "b-1", "a-0"), engine.playback.value.queue.map { it.id })
        val entries = small.tracks.reversed().map { TrackEntry(it.id, it) }
        engine.playEntries(entries)
        engine.shuffle()
        engine.shuffle()
        assertEquals(entries.map { it.id }, engine.playback.value.entryIds)
    }
}
