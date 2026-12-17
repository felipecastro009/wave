package com.wave.music

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountLibraryCacheTest {
    @Test fun recordsRoundTripThroughTheCacheFile() = runBlocking {
        val file = File.createTempFile("wave-account-cache", ".json")
        file.delete()
        try {
            val cache = AccountLibraryCache(file)
            val album = Record("MPREb_1", "Album", "Artist", "Pop", ArtKey.Night, "https://example.invalid/cover")
            val playlist = Record("PL_1", "Playlist", "Felipe", "", ArtKey.Jade)
            cache.write(
                "scope",
                CachedAccountLibrary(
                    savedAtMs = 10_000L,
                    playlists = listOf(playlist.toCachedLibraryRecord()),
                    albums = listOf(album.toCachedLibraryRecord()),
                    artists = emptyList()
                )
            )
            val restored = cache.read("scope")!!
            assertEquals(playlist, restored.playlists!!.single().toRecord())
            assertEquals(album, restored.albums!!.single().toRecord())
            assertTrue(restored.artists!!.isEmpty())
            assertNull(cache.read("another-scope"))
        } finally {
            file.delete()
        }
    }

    @Test fun staleEntriesAreNotFreshAndOldScopesAreTrimmed() = runBlocking {
        val file = File.createTempFile("wave-account-cache", ".json")
        file.delete()
        try {
            val cache = AccountLibraryCache(file)
            val now = System.currentTimeMillis()
            cache.write("old", CachedAccountLibrary(now - AccountLibraryCache.TTL_MS - 1))
            assertFalse(cache.isFresh(cache.read("old")!!, now))
            assertTrue(cache.isFresh(CachedAccountLibrary(now), now))
            for (index in 1..5) {
                cache.write("scope-$index", CachedAccountLibrary(now + index))
            }
            assertNull(cache.read("old"))
            assertNull(cache.read("scope-1"))
            assertEquals(4, listOf(1, 2, 3, 4, 5).count { cache.read("scope-$it") != null })
        } finally {
            file.delete()
        }
    }
}
