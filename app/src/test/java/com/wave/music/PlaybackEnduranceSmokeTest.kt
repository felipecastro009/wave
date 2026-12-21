package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Portable, deterministic stress of the real queue engine with a synthetic local transport. */
class PlaybackEnduranceSmokeTest {
    private class LocalTransport : AudioTransport {
        override var onEnded: () -> Unit = {}
        override var onFailed: () -> Unit = {}
        override var positionMs = 0L
        override val durationMs = 60_000L
        var uri: String? = null
        var playing = false
        var plays = 0
        var loads = 0
        override fun load(uri: String) {
            check(uri.startsWith("file:/audio/wave-fixture-"))
            this.uri = uri
            positionMs = 0L
            loads++
        }
        override fun play() { playing = true; plays++ }
        override fun pause() { playing = false }
        override fun seekTo(ms: Long) { positionMs = ms }
        override fun clearSession() { uri = null; positionMs = 0L; pause() }
        override fun release() = clearSession()
        fun finish() { positionMs = durationMs; playing = false; onEnded() }
    }

    @Test fun mixedLocalEventsPreserveSelectionPositionAndPausedRestore() {
        val seed = 121000
        val planned = mapOf("seek" to 1000, "switch" to 500, "transition" to 500, "restore" to 100, "queue" to 100)
        val rng = Random(seed)
        val events = planned.flatMap { (op, count) -> List(count) { op to rng.nextInt(1 shl 20) } }.shuffled(rng)
        val job = Job()
        val scope = CoroutineScope(job + Dispatchers.Unconfined)
        val transport = LocalTransport()
        val record = Record("wave-fixture-record", "Synthetic", "Synthetic", "", ArtKey.Night)
        val entries = List(8) { i ->
            TrackEntry("fixture-$i", Track("wave-fixture-$i.wav", "Track $i", record, 60, listOf("Synthetic")))
        }
        val expectedUri: (Track) -> String = { "file:/audio/${it.id}" }
        val engine = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport) {
            expectedUri(it)
        }
        val start = System.nanoTime()
        var endOfQueue = 0
        val counts = mutableMapOf<String, Int>()
        try {
            engine.playEntries(entries)
            for ((step, event) in events.withIndex()) {
                val (op, value) = event
                val before = engine.playback.value
                val message = "seed=$seed step=$step event=$op value=$value"
                when (op) {
                    "seek" -> {
                        val target = (value % 59_999 + 1) / 60_000f
                        engine.seek(target)
                        assertEquals(message, (60_000L * target).toLong(), transport.positionMs)
                        assertEquals(message, before.entryId, engine.playback.value.entryId)
                    }
                    "switch" -> {
                        val entryId = before.entryIds[value % before.entryIds.size]
                        engine.playQueued(entryId)
                        assertEquals(message, entryId, engine.playback.value.entryId)
                        assertEquals(message, 0L, transport.positionMs)
                    }
                    "transition" -> {
                        transport.finish()
                        val current = engine.playback.value
                        when {
                            before.index < before.queue.lastIndex ->
                                assertEquals(message, before.entryIds[before.index + 1], current.entryId)
                            else -> {
                                endOfQueue++
                                assertEquals(message, PlaybackPhase.Ended, current.phase)
                                assertFalse(message, transport.playing)
                                assertEquals(message, 1f, engine.progress.value, 0f)
                                engine.playEntries(entries)
                            }
                        }
                    }
                    "restore" -> {
                        val entryId = entries[value % entries.size].id
                        val target = (value % 59_999 + 1).toLong()
                        val oldPlays = transport.plays
                        val oldLoads = transport.loads
                        engine.restoreCheckpoint(entries, entryId, target / 60_000f, target, RepeatMode.Off, false, entries.map(TrackEntry::id))
                        assertEquals(message, PlaybackPhase.Paused, engine.playback.value.phase)
                        assertFalse(message, transport.playing)
                        assertEquals(message, oldPlays, transport.plays)
                        assertEquals(message, oldLoads, transport.loads)
                        assertEquals(message, target, engine.unresolvedCheckpointPosition(entryId))
                        engine.toggle()
                        assertEquals(message, target, transport.positionMs)
                    }
                    "queue" -> {
                        val upcoming = (before.index + 1)..before.queue.lastIndex
                        if (upcoming.count() >= 2) {
                            engine.move(upcoming.first, upcoming.last)
                            assertEquals(message, before.entryIds[upcoming.first], engine.playback.value.entryIds[upcoming.last])
                        } else if (!upcoming.isEmpty()) {
                            engine.clearUpcoming()
                            assertEquals(message, before.index + 1, engine.playback.value.queue.size)
                        } else {
                            engine.remove(before.index)
                            assertEquals(message, before.entryIds, engine.playback.value.entryIds)
                        }
                        assertEquals(message, before.entryId, engine.playback.value.entryId)
                    }
                }
                val current = engine.playback.value
                assertEquals(message, current.queue.size, current.entryIds.distinct().size)
                assertTrue(message, current.index in current.queue.indices)
                assertEquals(message, expectedUri(current.track), transport.uri)
                assertEquals(message, PlaybackPhase.Playing, current.phase)
                assertTrue(message, transport.playing)
                counts[op] = counts.getOrDefault(op, 0) + 1
            }
            assertEquals(planned, counts)
            assertTrue("exercise end-of-queue branch", endOfQueue > 0)
            println("wave-endurance seed=$seed completed=${events.size} counts=$counts endOfQueue=$endOfQueue " +
                "scope=JVM-fake-local networkCalls=0 failures=0 elapsedMs=${(System.nanoTime() - start) / 1_000_000}")
        } finally {
            job.cancel()
        }
    }
}
