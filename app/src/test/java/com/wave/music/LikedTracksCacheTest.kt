package com.wave.music

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The liked collection on disk. Everything here is about a cold start: the list has to be there
 * before any request, and a file that cannot be read must cost nothing but a page load.
 */
class LikedTracksCacheTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String) = Track(YTM_PREFIX + id, "Faixa $id", record, 200)

    private fun cacheFile(): File =
        File(Files.createTempDirectory("liked-cache").toFile(), "liked_tracks_cache.json")

    // The production pair uses org.json, which a plain JVM test cannot run; the cache's own rules
    // do not depend on the format, so the test supplies a trivial one.
    private fun cache(): LikedTracksCache = LikedTracksCache(
        cacheFile(),
        encode = Track::id,
        decode = { id -> track(id.removePrefix(YTM_PREFIX)) }
    )

    @Test fun theCollectionComesBackWithTheSameRowsInTheSameOrder() {
        val cache = cache()
        cache.write("account-a", listOf(track("b"), track("a"), track("c")))
        assertEquals(listOf("ytm:b", "ytm:a", "ytm:c"), cache.read("account-a")?.map(Track::id))
    }

    @Test fun oneAccountNeverSeesAnothersCollection() {
        val cache = cache()
        cache.write("account-a", listOf(track("a")))
        cache.write("account-b", listOf(track("b")))
        assertEquals(listOf("ytm:a"), cache.read("account-a")?.map(Track::id))
        assertEquals(listOf("ytm:b"), cache.read("account-b")?.map(Track::id))
    }

    @Test fun anEmptyWriteDoesNotEraseWhatIsThere() {
        val cache = cache()
        cache.write("account-a", listOf(track("a")))
        assertFalse(cache.write("account-a", emptyList()))
        assertEquals(1, cache.read("account-a")?.size)
    }

    @Test fun aCorruptFileReadsAsNothingInsteadOfThrowing() {
        val file = cacheFile()
        file.parentFile?.mkdirs()
        file.writeText("{ not json at all")
        assertNull(LikedTracksCache(file).read("account-a"))
    }

    @Test fun anEntryIsFreshForADayAndStaleAfterIt() {
        val cache = cache()
        cache.write("account-a", listOf(track("a")))
        val now = System.currentTimeMillis()
        assertTrue(cache.isFresh("account-a", now))
        assertTrue(cache.isFresh("account-a", now + LikedTracksCache.TTL_MS - 1_000L))
        assertFalse(cache.isFresh("account-a", now + LikedTracksCache.TTL_MS + 1_000L))
        assertFalse(cache.isFresh("account-b", now))
    }
}
