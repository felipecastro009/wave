package com.wave.music

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Execution proof for the impression written at the install.
 *
 * Unlike the play event, this one does not need a transport: the write happens inside
 * [MusicModel.startSmartRadio]'s install, which runs under the simulated catalog too. The rows go to
 * the app's own database, so every assertion works on the difference this generation added — the
 * table is shared with whatever ran before.
 */
class PlayImpressionWiringTest {
    private val app =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    private fun track(id: String, artist: String) = Track(
        id = "ytm:$id",
        title = "Track $id",
        record = Record("rec-$id", "Album $id", artist, "Pop", ArtKey.Focus),
        seconds = 180,
        artists = listOf(artist)
    )

    private class FixedCatalog(private val pool: List<Track>) : CatalogRepository by AdversarialCatalog {
        override suspend fun recommendations(trackId: String): List<Track> = pool
    }

    private fun modelOnMainThread(catalog: CatalogRepository): MusicModel {
        lateinit var created: MusicModel
        InstrumentationRegistry.getInstrumentation()
            .runOnMainSync { created = MusicModel(app, AdversarialCatalog, catalog) }
        return created
    }

    private fun main(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun stored(model: MusicModel): List<PlayImpressionRow> = runBlocking { model.storedImpressions() }

    /** The table as it is, without the retention the reading path applies. */
    private fun raw(): List<PlayImpressionRow> =
        runBlocking { LocalLibrary.get(app, emptySet()).dao().recentImpressions(limit = 5_000) }

    private fun until(what: String, block: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            if (block()) return
            Thread.sleep(20)
        }
        throw AssertionError("timed out waiting for $what")
    }

    @Test
    fun aGeneratedQueueWritesOneImpressionPerEntryItShowed() {
        val seed = track("seed", "Seed Artist")
        val pool = (1..4).map { track("p$it", "Artist $it") }
        val model = modelOnMainThread(FixedCatalog(pool))
        val before = stored(model).size
        var installed = 0
        main {
            model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.Favorites, "t") { installed = it }
        }
        until("the generation to be recorded") { installed > 0 && stored(model).size > before }

        val written = stored(model).drop(before)
        val state = model.playback.value
        assertEquals("one row per entry the queue showed", state.queue.size, written.size)
        assertEquals(state.entryIds.indices.toList(), written.map { it.queuePosition })
        assertEquals(state.queue.map { it.id }, written.map { it.trackId })
        val strategy = PlayStrategy.radio(RadioGenerator.RadioMode.Favorites)
        assertTrue(written.all { it.strategyId == strategy })
        // One generation, one session, one stopwatch value — the latency belongs to the queue.
        assertEquals(1, written.map { it.sessionId }.distinct().size)
        assertTrue(written.first().sessionId.isNotBlank())
        assertEquals(1, written.map { it.generationLatencyMs }.distinct().size)
        assertTrue(written.first().generationLatencyMs >= 0L)
        assertEquals(1, written.map { it.shownAtMs }.distinct().size)
    }

    @Test
    fun aPrivateSessionWritesNoImpression() {
        val seed = track("seed", "Seed Artist")
        val pool = (1..3).map { track("p$it", "Artist $it") }
        val model = modelOnMainThread(FixedCatalog(pool))
        val before = stored(model).size
        var installed = 0
        main {
            model.setPrivateSession(true)
            model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.TrackSeed, "t") { installed = it }
        }
        until("the radio to install its queue") { installed > 0 }
        // The queue plays; what it put in front of the listener is not recorded.
        Thread.sleep(200L)
        assertEquals(before, stored(model).size)
        assertTrue(model.playback.value.queue.isNotEmpty())
    }

    @Test
    fun aQueueTheListenerChoseWritesNoImpression() {
        // The impression measures what a policy offered. A playlist the listener picked was offered
        // by them, and the column it would fill says `manual` — a denominator over choices would be
        // measuring the listener with the engine's ruler.
        val model = modelOnMainThread(FixedCatalog(emptyList()))
        val before = stored(model).size
        val chosen = (1..3).map { track("m$it", "Artist M$it") }
        main { model.play(chosen, chosen.first()) }
        Thread.sleep(200L)
        assertEquals(before, stored(model).size)
    }

    @Test
    fun theRetentionSweepDropsWhatTheLastGenerationLeftBehind() {
        // Seven days is a promise, and the sweep is the only thing that keeps it. The row is written
        // directly because nothing in the app produces one this old — it would have been swept the
        // day it was written.
        val seed = track("seed", "Seed Artist")
        val pool = (1..2).map { track("p$it", "Artist $it") }
        val model = modelOnMainThread(FixedCatalog(pool))
        val stale = System.currentTimeMillis() - IMPRESSION_RETENTION_MS - 60_000L
        runBlocking {
            model.insertImpressionForTest(
                PlayImpressionRow(
                    sessionId = "s:stale", strategyId = "radio/v1/favorites", queuePosition = 0,
                    trackId = "ytm:stale", shownAtMs = stale, generationLatencyMs = 900L
                )
            )
        }
        // Read from the table, not through `stored`: the reading path sweeps on its own, and what
        // this test is about is the sweep the next generation runs when it writes.
        assertTrue(raw().any { it.trackId == "ytm:stale" })

        var installed = 0
        main {
            model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.Favorites, "t") { installed = it }
        }
        until("the generation to be recorded and the sweep to run") {
            installed > 0 && raw().none { it.trackId == "ytm:stale" }
        }
        // And the sweep did not take the generation that triggered it.
        assertTrue(stored(model).any { it.trackId == pool.first().id })
    }

    @Test
    fun theRetentionAlsoHoldsWhenNobodyGeneratesAnotherQueue() {
        // The sweep used to run only on write, so a listener who stopped asking for queues kept every
        // impression the table had ever seen — and the reading path handed them back as if they were
        // inside the window.
        val model = modelOnMainThread(FixedCatalog((1..2).map { track("p$it", "Artist $it") }))
        val stale = System.currentTimeMillis() - IMPRESSION_RETENTION_MS - 60_000L
        runBlocking {
            model.insertImpressionForTest(
                PlayImpressionRow(
                    sessionId = "s:stale", strategyId = "radio/v1/favorites", queuePosition = 0,
                    trackId = "ytm:stale", shownAtMs = stale, generationLatencyMs = 900L
                )
            )
        }
        assertTrue("a linha existe na tabela", raw().any { it.trackId == "ytm:stale" })
        assertTrue("e a leitura não a devolve", stored(model).none { it.trackId == "ytm:stale" })
    }
}
