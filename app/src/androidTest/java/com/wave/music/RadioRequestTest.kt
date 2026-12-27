package com.wave.music

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Execution proof for [MusicModel.startSmartRadio]'s request guard — the one piece of this branch
 * that was rejected twice and never ran. Under the simulated catalog the YouTube Music provider is
 * null and the guard is unreachable, so the model takes a provider the test controls.
 *
 * Two failures this pins down: a request overtaken by a newer one must not install its queue, and a
 * request must survive the queue changing underneath it — the version this replaced compared the
 * playback state, so a track ending discarded the radio.
 */
class RadioRequestTest {
    private val app =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    private fun track(id: String, artist: String) = Track(
        id = "ytm:$id",
        title = "Track $id",
        record = Record("rec-$id", "Album $id", artist, "Pop", ArtKey.Focus),
        seconds = 180,
        artists = listOf(artist)
    )

    private val seed = track("seed", "Seed Artist")

    private class Step(
        val started: CompletableDeferred<Unit> = CompletableDeferred(),
        val gate: CompletableDeferred<Unit> = CompletableDeferred(),
        var result: List<Track> = emptyList()
    )

    /** Hands out one [Step] per call, in order, so the test decides when each request resumes. */
    private class ScriptedCatalog(private val steps: List<Step>) : CatalogRepository by AdversarialCatalog {
        private val calls = AtomicInteger(0)
        override suspend fun recommendations(trackId: String): List<Track> {
            val step = steps[calls.getAndIncrement().coerceAtMost(steps.lastIndex)]
            step.started.complete(Unit)
            step.gate.await()
            return step.result
        }
    }

    private fun modelOnMainThread(catalog: CatalogRepository): MusicModel {
        lateinit var created: MusicModel
        InstrumentationRegistry.getInstrumentation()
            .runOnMainSync { created = MusicModel(app, AdversarialCatalog, catalog) }
        return created
    }

    private fun main(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    /** The model works on viewModelScope, so the assertions poll instead of assuming a tick. */
    private fun until(what: String, block: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            if (block()) return
            Thread.sleep(20)
        }
        throw AssertionError("timed out waiting for $what")
    }

    @Test
    fun anOvertakenRequestGivesUpEvenWhenItAnswersFirst() {
        val first = Step().apply { result = listOf(track("first", "First Artist")) }
        val second = Step().apply { result = listOf(track("second", "Second Artist")) }
        val model = modelOnMainThread(ScriptedCatalog(listOf(first, second)))
        val firstResult = AtomicReference<Int?>(null)
        val secondResult = AtomicReference<Int?>(null)

        main { model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.Favorites, "t") { firstResult.set(it) } }
        until("the first request to reach the catalog") { first.started.isCompleted }
        main { model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.Favorites, "t") { secondResult.set(it) } }
        until("the second request to reach the catalog") { second.started.isCompleted }

        // A answers before B here: it is already superseded and must step aside.
        first.gate.complete(Unit)
        until("the overtaken request to give up") { firstResult.get() != null }
        assertEquals(0, firstResult.get())
        assertFalse(model.playback.value.queue.any { it.id == "ytm:first" })

        second.gate.complete(Unit)
        until("the current request to install its queue") { secondResult.get() != null }
        assertTrue((secondResult.get() ?: 0) > 0)
        assertTrue(model.playback.value.queue.any { it.id == "ytm:second" })
    }

    @Test
    fun anOvertakenRequestCannotReplaceTheQueueThatAlreadyInstalled() {
        val first = Step().apply { result = listOf(track("first", "First Artist")) }
        val second = Step().apply { result = listOf(track("second", "Second Artist")) }
        val model = modelOnMainThread(ScriptedCatalog(listOf(first, second)))
        val firstResult = AtomicReference<Int?>(null)
        val secondResult = AtomicReference<Int?>(null)

        main { model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.Favorites, "t") { firstResult.set(it) } }
        until("the first request to reach the catalog") { first.started.isCompleted }
        main { model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.Favorites, "t") { secondResult.set(it) } }
        until("the second request to reach the catalog") { second.started.isCompleted }

        // The order the listener actually hits: the new request finishes first and installs, and
        // the old one answers afterwards. That is when installing would silently undo the choice.
        second.gate.complete(Unit)
        until("the current request to install its queue") { secondResult.get() != null }
        assertTrue(model.playback.value.queue.any { it.id == "ytm:second" })

        first.gate.complete(Unit)
        until("the overtaken request to give up") { firstResult.get() != null }
        assertEquals(0, firstResult.get())
        assertFalse(model.playback.value.queue.any { it.id == "ytm:first" })
        assertTrue(model.playback.value.queue.any { it.id == "ytm:second" })
    }

    @Test
    fun aRequestDoesNotSurviveTheAccountChanging() {
        val only = Step().apply { result = listOf(track("other-account", "Other Account")) }
        val model = modelOnMainThread(ScriptedCatalog(listOf(only)))
        val result = AtomicReference<Int?>(null)

        main { model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.Favorites, "t") { result.set(it) } }
        until("the request to reach the catalog") { only.started.isCompleted }

        // The listener signs out of one account and into another while the radio is generating.
        main { model.onAccountScopeChanged() }
        only.gate.complete(Unit)

        until("the request to finish") { result.get() != null }
        assertEquals("a radio from the previous account must not start playing", 0, result.get())
        assertFalse(model.playback.value.queue.any { it.id == "ytm:other-account" })
    }

    @Test
    fun anOvertakenRequestIsNeverSentToTheCatalog() {
        val only = Step().apply { result = listOf(track("never", "Never Artist")) }
        val model = modelOnMainThread(ScriptedCatalog(listOf(only)))
        val result = AtomicReference<Int?>(null)

        // The account changes while the request is still preparing its seeds, before it reaches the
        // catalog. The provider resolves the session lazily, so sending it would carry one account's
        // seeds under another account's credentials — and a guard after the call cannot undo it.
        main {
            model.startSmartRadio(
                seeds = listOf(seed),
                mode = RadioGenerator.RadioMode.Favorites,
                sourceLabel = "t",
                recordingNovelty = true
            ) { result.set(it) }
            model.onAccountScopeChanged()
        }
        only.gate.complete(Unit)

        until("the request to give up") { result.get() != null }
        assertEquals(0, result.get())
        assertFalse("the request must not reach the catalog", only.started.isCompleted)
    }

    @Test
    fun aRequestSurvivesTheQueueChangingWhileItGenerates() {
        val only = Step().apply { result = listOf(track("kept", "Kept Artist")) }
        val model = modelOnMainThread(ScriptedCatalog(listOf(only)))
        val result = AtomicReference<Int?>(null)

        main { model.startSmartRadio(listOf(seed), RadioGenerator.RadioMode.Favorites, "t") { result.set(it) } }
        until("the request to reach the catalog") { only.started.isCompleted }

        // What autoplay does while the radio is being generated: it appends and advances. The guard
        // this replaced compared exactly that state, so the radio was dropped when a track ended.
        main {
            model.enqueue(track("appended", "Appended Artist"))
            model.next()
        }
        only.gate.complete(Unit)

        until("the request to finish") { result.get() != null }
        assertTrue(
            "the radio must not be cancelled by autoplay or the track ending (count=${result.get()})",
            (result.get() ?: 0) > 0
        )
        assertTrue(model.playback.value.queue.any { it.id == "ytm:kept" })
    }
}
