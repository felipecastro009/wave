package com.wave.music

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Net008AiDiscoveryTest {
    private val base = Catalog.tracks.first()
    private fun track(id: String) = base.copy(id = id, title = id)

    @Test fun identicalTermsAreResolvedOnlyOnce() = runBlocking {
        var calls = 0
        val result = resolveAiDiscoveryQueries(List(8) { "Artista - Título" }) {
            calls++
            track("only")
        }
        assertEquals(1, calls)
        assertEquals(listOf("only"), result.map { it.id })
    }

    @Test fun distinctTermsKeepOrderAndConcurrencyIsBounded() = runBlocking {
        val queries = (0 until 8).map { "Artista - Título $it" }
        var active = 0
        var maxActive = 0
        val result = resolveAiDiscoveryQueries(queries, concurrency = 2) { query ->
            active++
            maxActive = maxOf(maxActive, active)
            delay(20)
            active--
            track("id-" + query.raw.substringAfterLast(' '))
        }
        assertEquals(8, result.size)
        assertTrue("max concurrency was $maxActive", maxActive <= 2)
        assertEquals(queries.map { "id-" + it.substringAfterLast(' ') }, result.map { it.id })
    }

    @Test fun blankAndEmptyResolutionsAreDropped() = runBlocking {
        var calls = 0
        val result = resolveAiDiscoveryQueries(listOf("", "  ", "Artista - Título")) {
            calls++
            null
        }
        assertEquals(1, calls)
        assertTrue(result.isEmpty())
    }
}
