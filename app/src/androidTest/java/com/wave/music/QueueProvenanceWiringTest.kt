package com.wave.music

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Execution proof for the link between installing a queue and knowing who produced it.
 *
 * The collector that writes `strategyId` needs a real transport, so under the simulated catalog the
 * row is never written and the whole path would stay `NOT_RUN`. What can run here is the wiring on
 * the model's side: the generated queue installs with its own entry ids and the index answers with
 * the radio's versioned strategy and the rank the catalog gave each track.
 */
class QueueProvenanceWiringTest {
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

    private fun until(what: String, block: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            if (block()) return
            Thread.sleep(20)
        }
        throw AssertionError("timed out waiting for $what")
    }

    @Test
    fun aGeneratedQueueKeepsTheIdPrefixAndTheRankEachTrackCameWith() {
        val seed = track("seed", "Seed Artist")
        val pool = (1..3).map { track("p$it", "Artist $it") }
        val model = modelOnMainThread(FixedCatalog(pool))
        var installed = 0
        main {
            model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.Favorites, "t") { installed = it }
        }
        until("the radio to install its queue") { installed > 0 }

        val state = model.playback.value
        assertTrue("the generated queue must install with its own entry ids", state.entryIds.all { it.startsWith("radio:") })
        assertEquals(pool.size, state.queue.size)
        val strategy = PlayStrategy.radio(RadioGenerator.RadioMode.Favorites)
        state.queue.forEachIndexed { index, track ->
            val origin = model.entryOriginOf(state.entryIds[index])
            assertEquals("track ${track.id} strategy", strategy, origin.strategyId)
            // The rank belongs to the track, not to the position it ended up in: a shuffle or a move
            // must not relabel it.
            assertEquals("track ${track.id} rank", pool.indexOfFirst { it.id == track.id }, origin.sourceRank)
        }
    }

    @Test
    fun aQueueTheListenerChoseIsManualAndHasNoCatalogRank() {
        val model = modelOnMainThread(FixedCatalog(emptyList()))
        val chosen = listOf(track("m1", "Artist M1"), track("m2", "Artist M2"))
        main { model.play(chosen, chosen.first()) }
        val state = model.playback.value
        assertEquals(2, state.queue.size)
        state.entryIds.forEach { id ->
            assertEquals(EntryOrigin(PlayStrategy.MANUAL, -1), model.entryOriginOf(id))
        }
    }

    @Test
    fun playingAnEntryOfTheRadioQueueKeepsTheRadioAsItsProducer() {
        val seed = track("seed", "Seed Artist")
        val pool = (1..3).map { track("p$it", "Artist $it") }
        val model = modelOnMainThread(FixedCatalog(pool))
        var installed = 0
        main {
            model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.TrackSeed, "t") { installed = it }
        }
        until("the radio to install its queue") { installed > 0 }
        val second = model.playback.value.entryIds[1]
        val expected = model.entryOriginOf(second)

        // Tapping an entry of the queue already playing moves the generation without replacing the
        // queue; the policy that produced the entry is still the one that produced it.
        main { model.playQueued(second) }

        assertEquals(PlayStrategy.radio(RadioGenerator.RadioMode.TrackSeed), model.entryOriginOf(second).strategyId)
        assertEquals(expected, model.entryOriginOf(second))
    }

    @Test
    fun aTrackTheListenerAppendsIsManualEvenInsideAGeneratedQueue() {
        val seed = track("seed", "Seed Artist")
        val pool = (1..3).map { track("p$it", "Artist $it") }
        val model = modelOnMainThread(FixedCatalog(pool))
        var installed = 0
        main {
            model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.Favorites, "t") { installed = it }
        }
        until("the radio to install its queue") { installed > 0 }

        // Appended to a radio queue, but not produced by the radio: inheriting the queue's strategy
        // would credit the generator with a track the listener chose.
        val extra = track("extra", "Artist Extra")
        val id = model.enqueue(extra)

        assertEquals(EntryOrigin(PlayStrategy.MANUAL, -1), model.entryOriginOf(id!!))
        assertTrue(model.playback.value.queue.any { it.id == extra.id })
    }

    @Test
    fun theAutoplayAppendIsRecordedWithTheRankTheSeedGaveIt() {
        val seed = track("seed", "Seed Artist")
        val model = modelOnMainThread(FixedCatalog(emptyList()))
        val chosen = listOf(track("m1", "Artist M1"))
        main { model.play(chosen, chosen.first()) }
        assertEquals(EntryOrigin(PlayStrategy.MANUAL, -1), model.entryOriginOf(model.playback.value.entryIds[0]))

        // The runtime hook that fires this needs a real transport; the mapping it performs is what
        // the collector will read.
        val appended = track("appended", "Artist Appended")
        val id = model.enqueue(appended)!!
        model.onAutoplayAppended(id, sourceRank = 6)

        assertEquals(EntryOrigin(PlayStrategy.AUTOPLAY, 6), model.entryOriginOf(id))
        // And the entry that was already in the queue keeps its own producer.
        assertEquals(EntryOrigin(PlayStrategy.MANUAL, -1), model.entryOriginOf(model.playback.value.entryIds[0]))
    }
}
