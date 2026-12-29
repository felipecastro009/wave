package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EngineContractsTest {
    /**
     * Waiting for the stream is not listening.
     *
     * The phase keeps the listener's intent while the resolver works, and the listening session read
     * that as being heard: every second of a slow resolution was added to `playedMs`, and an entry
     * could cross the milestone of a track that produced no audio at all.
     */
    @Test fun waitingForTheStreamIsNotSound() {
        val playing = Playback(queue = listOf(Catalog.tracks.first()), phase = PlaybackPhase.Playing)
        assertTrue("tocando com áudio é ouvir", playing.isAudible)
        assertFalse("resolver o stream não é ouvir", playing.copy(preparing = true).isAudible)
        assertFalse("pausado não é ouvir", playing.copy(phase = PlaybackPhase.Paused).isAudible)
        assertFalse(
            "pausado durante a resolução também não",
            playing.copy(phase = PlaybackPhase.Paused, preparing = true).isAudible
        )
    }

    @Test fun deterministicSearchPagesCoverExactlyTheMatchingTracks() {
        val catalog: CatalogRepository = Catalog
        val result = catalog.search("mare")
        val first = catalog.searchPage("maré", 0, 1)
        val rest = catalog.searchPage("maré", requireNotNull(first.nextOffset), 50)
        assertEquals(result, first.items + rest.items)
        assertEquals(null, rest.nextOffset)
        assertTrue(catalog.searchPage("none-of-these", 0, 10).items.isEmpty())
    }

    @Test fun pausedMediaRemainsLoadedAndDuplicateQueueEntriesCanBeRemovedIndependently() {
        val engine: PlaybackController = SimulatedPlaybackEngine(CoroutineScope(Dispatchers.Unconfined), Catalog, { 0L })
        val track = Catalog.tracks.first()
        engine.playEntries(listOf(TrackEntry("one", track), TrackEntry("two", track), TrackEntry("three", track)))
        engine.seek(.5f)
        engine.toggle()
        assertEquals(PlaybackPhase.Paused, engine.playback.value.phase)
        assertTrue(engine.playback.value.hasStarted)
        assertFalse(engine.playback.value.playing)
        assertEquals(.5f, engine.progress.value, .001f)
        engine.remove(1)
        assertEquals(listOf("one", "three"), engine.playback.value.entryIds)
        engine.toggle()
        engine.next()
        assertEquals("three", engine.playback.value.entryId)
        assertEquals(0f, engine.progress.value, .001f)
    }

    @Test fun nextAfterEndedResumesSimulatedPlayback() = runBlocking {
        var now = 0L
        val engine = SimulatedPlaybackEngine(this, Catalog, { now }, { true })
        engine.playEntries(listOf(TrackEntry("only", Catalog.tracks.first { it.available })))
        engine.foreground(true)
        now = 10_000_000L
        delay(300)
        engine.foreground(false)
        assertEquals(PlaybackPhase.Ended, engine.playback.value.phase)
        engine.next()
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
        assertEquals(0f, engine.progress.value, .001f)
    }

    @Test fun simulatedPlaybackLabelUsesTranslatedResource() {
        val source = MainSource.read("NowPlaying.kt")
        assertTrue(source.contains("stringResource(R.string.simulation)"))
        assertFalse(source.contains("\"Reprodução simulada · sem áudio\""))
        val locales = File("src/main/res").listFiles { file -> file.name.startsWith("values") }.orEmpty()
            .map { File(it, "strings.xml") }.filter { it.exists() }
        assertTrue(locales.size > 1)
        locales.forEach { assertTrue(it.path, it.readText().contains("name=\"simulation\"")) }
    }
}
