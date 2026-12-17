package com.wave.music

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Exercises the normal Wave UI entry, MusicModel resolver, queue engine, service and transport. */
@OptIn(UnstableApi::class)
class ActualWaveLocalQueueTest {
    private fun wav(file: File, pcm: ByteArray, rate: Int = 48_000) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(pcm.size)
        }.array()
        file.outputStream().use { it.write(header); it.write(pcm) }
    }

    private fun signal(frames: Int, offset: Int = 0, silence: Int = 0): ByteArray =
        ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(frames) { index -> putShort(if (index < silence) 0 else (((index + offset) * 137 % 997 - 498) / 8).toShort()) }
        }.array()

    private class ActualPcm(private val cut: Int) : TeeAudioProcessor.AudioBufferSink {
        private val stream = ByteArrayOutputStream()
        private var tailA = -1L
        private var headB = -1L
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) = Unit
        @Synchronized override fun handleBuffer(buffer: ByteBuffer) {
            val now = SystemClock.elapsedRealtimeNanos()
            val bytes = ByteArray(buffer.remaining())
            buffer.duplicate().get(bytes)
            if (stream.size() < cut) tailA = now
            stream.write(bytes)
            if (stream.size() > cut && headB < 0L) headB = now
        }
        @Synchronized fun reset() {
            stream.reset()
            tailA = -1L
            headB = -1L
        }
        @Synchronized fun result() = stream.toByteArray() to ((headB - tailA) / 1_000_000L)
    }

    @Test fun localQueueRetainsPcmAndSourceSilenceButStillPreparesEachItemSeparately() =
        runRealQueue(mode = "ordinary", expectedWindows = listOf(1, 1))

    @Test fun qaTimelineKeepsSameLocalPcmAndAvoidsASecondPrepare() =
        runRealQueue(mode = "timeline", expectedWindows = listOf(2, 2))

    @Test fun qaTimelineRejectsMixedRateAndRetainsTheOrdinaryQueue() =
        runRealQueue(mode = "mixed", expectedWindows = listOf(1, 1))

    @Test fun seekingTheFirstItemDisarmsTheQaTimelineAndStillAdvances() =
        runRealQueue(mode = "seek", expectedWindows = listOf(2, 1))

    @Test fun qaTimelineRejectsAnUnexpectedAllowedWavAndKeepsOrdinaryPlayback() =
        runRealQueue(mode = "different", expectedWindows = listOf(1, 1))

    @Test fun qaTimelineRejectsAnOutsideWavAndKeepsOrdinaryPlayback() =
        runRealQueue(mode = "outside", expectedWindows = listOf(1, 1))

    @Test fun qaTimelineRejectsANonlocalExpectedUriAndKeepsOrdinaryPlayback() =
        runRealQueue(mode = "nonlocal", expectedWindows = listOf(1, 1))

    @Test fun removingUpcomingDisarmsTheTimelineAndCannotPlayTheRemovedItem() =
        runRealQueue(mode = "queue", expectedWindows = listOf(2))

    @Test fun enablingNormalizationDisarmsTheTimelineAndStillAdvances() =
        runRealQueue(mode = "normalize", expectedWindows = listOf(2, 1))

    @Test fun enablingSkipSilenceDisarmsTheTimelineAndStillAdvances() =
        runRealQueue(mode = "skipSilence", expectedWindows = listOf(2, 1))

    private fun runRealQueue(mode: String, expectedWindows: List<Int>) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        assertEquals("com.wave.music.synctest", app.packageName)
        val dir = File(app.filesDir, "audio").apply { if (!isDirectory) check(mkdirs()) }
        val mutateDuringA = mode in setOf("seek", "queue", "normalize", "skipSilence")
        val mutationDone = CountDownLatch(1)
        val mutationError = AtomicReference<Throwable?>()
        val callbackHandler = Handler(Looper.getMainLooper())
        var mutationScheduled = false
        val pcmA = signal(if (mutateDuringA) 120_000 else 12_000)
        val pcmB = signal(12_000, offset = 12_000, silence = 640)
        val probe = ActualPcm(pcmA.size)
        val files = listOf(pcmA, pcmB).mapIndexed { i, pcm ->
            val rate = if (mode == "mixed" && i == 1) 44_100 else 48_000
            File.createTempFile("wave-local-seam-", ".wav", dir).also { wav(it, pcm, rate) }
        }
        val decoy = when (mode) {
            "different" -> File.createTempFile("wave-local-other-", ".wav", dir).also { wav(it, pcmA) }
            "outside" -> File.createTempFile("wave-local-outside-", ".wav", app.cacheDir).also { wav(it, pcmA) }
            else -> null
        }
        val expectedFirstUri = when (mode) {
            "nonlocal" -> "https://example.invalid/not-a-fixture.wav"
            else -> decoy?.toURI()?.toString() ?: files[0].toURI().toString()
        }
        val record = Record("wave-synthetic-record", "Wave local fixture", "Synthetic", "", ArtKey.Night)
        val tracks = files.mapIndexed { ix, file -> Track(file.name, "Wave PCM fixture ${ix + 1}", record, 1, listOf("Synthetic")) }
        val observedTitles = mutableListOf<String>()
        val observedWindowCounts = mutableListOf<Int>()
        val observedPlayerStates = mutableListOf<Int>()
        var scenario: ActivityScenario<MainActivity>? = null
        var listener: Player.Listener? = null
        var player: Player? = null
        var oldOffline: Boolean? = null
        var oldTransition: Int? = null
        var oldRepeat: RepeatMode? = null
        var oldShuffle = false
        var oldNormalize = false
        var oldSkipSilence = false
        var oldEq: EqualizerPreset? = null
        lateinit var model: MusicModel
        try {
            inst.runOnMainSync {
                PlaybackServiceBridge.setQaPcmSink(app, probe)
                if (mode != "ordinary") {
                    QaLocalTimeline.install(app, QaLocalPairSpec(
                        tracks[0].id, expectedFirstUri, tracks[1].id, files[1].toURI().toString()
                    ))
                }
            }
            val activity = ActivityScenario.launch<MainActivity>(
                Intent(app, MainActivity::class.java).putExtra("wave.fixture", "home-empty")
            )
            scenario = activity
            activity.onActivity { context ->
                model = ViewModelProvider(context)[MusicModel::class.java]
                assertTrue(model.realPlayback)
                oldOffline = model.offlineOnlyMode.value
                oldTransition = model.crossfadeSeconds.value
                oldRepeat = model.playback.value.repeat
                oldShuffle = model.playback.value.shuffled
                oldNormalize = model.normalizeLoudness.value
                oldSkipSilence = model.skipSilence.value
                oldEq = model.equalizerPreset.value
                if (oldShuffle) model.shuffle()
                model.setNormalizeLoudness(false)
                model.setSkipSilence(false)
                model.setEqualizerPreset(EqualizerPreset.Off)
                inst.sendStatus(2, Bundle().apply { putString("wave-product-repeat-before", oldRepeat.toString()) })
                model.setPrivateSession(true)
                model.setOfflineOnlyMode(true)
                model.setCrossfadeSeconds(0)
                val active = PlaybackServiceBridge.player(app)
                player = active
                active.skipSilenceEnabled = false
                listener = object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        observedPlayerStates += state
                        // Latch on the first READY of the staged pair, rather than polling the
                        // activity on a second thread and racing the transition to B.
                        if (!mutateDuringA || mutationScheduled || state != Player.STATE_READY ||
                            active.currentMediaItemIndex != 0 || active.mediaItemCount != 2 ||
                            model.playback.value.index != 0) return
                        mutationScheduled = true
                        callbackHandler.post {
                            mutationError.set(runCatching {
                                assertEquals("first player index during $mode", 0, active.currentMediaItemIndex)
                                assertEquals("first queue index during $mode", 0, model.playback.value.index)
                                assertEquals("staged windows before $mode", 2, active.mediaItemCount)
                                when (mode) {
                                    "seek" -> model.seek(.2f)
                                    "queue" -> model.remove(1)
                                    "normalize" -> model.setNormalizeLoudness(true)
                                    "skipSilence" -> model.setSkipSilence(true)
                                }
                                assertEquals("$mode must disarm the preloaded item", 1, active.mediaItemCount)
                                inst.sendStatus(2, Bundle().apply {
                                    putString("wave-timeline-control", "mode=$mode; currentIndex=0; windowsBefore=2")
                                })
                            }.exceptionOrNull())
                            mutationDone.countDown()
                        }
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        val title = mediaItem?.mediaMetadata?.title?.toString() ?: return
                        if (tracks.any { it.title == title }) {
                            observedTitles += title
                            observedWindowCounts += active.mediaItemCount
                        }
                    }
                }.also(active::addListener)
            }
            repeat(if (mode in setOf("ordinary", "timeline")) 3 else 1) { round ->
                activity.onActivity {
                    probe.reset()
                    observedTitles.clear()
                    observedWindowCounts.clear()
                    observedPlayerStates.clear()
                    repeat(3) { if (model.playback.value.repeat != RepeatMode.Off) model.repeat() }
                    assertEquals(RepeatMode.Off, model.playback.value.repeat)
                    // This is the same player entry used by a queue Play action, not setMediaItems on a test player.
                    model.play(tracks)
                }
                if (mutateDuringA) {
                    assertTrue("READY for the first staged item not reached; diagnostics=${QaLocalTimeline.diagnostics}",
                        mutationDone.await(10, TimeUnit.SECONDS))
                    mutationError.get()?.let { throw AssertionError("Mutation failed while the first item was READY", it) }
                }
                val deadline = SystemClock.elapsedRealtime() + 10_000L
                while (model.playback.value.phase !in setOf(PlaybackPhase.Ended, PlaybackPhase.Failed) &&
                    SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20L)
                val (captured, processorBoundaryMs) = probe.result()
                var diagnostic = ""
                activity.onActivity {
                    val active = requireNotNull(player)
                    diagnostic = "qaState=${model.playback.value.phase}; mediaStage=${active.playbackState}; playWhenReady=${active.playWhenReady}; " +
                        "positionMs=${active.currentPosition}; durationMs=${active.duration}; renderedFrames=${captured.size / 2}; " +
                        "modelIndex=${model.playback.value.index}; queueSize=${model.playback.value.queue.size}; repeat=${model.playback.value.repeat}; itemChanges=${observedTitles.size}; windows=$observedWindowCounts; endedStates=${observedPlayerStates.count { it == Player.STATE_ENDED }}"
                }
                inst.sendStatus(2, Bundle().apply { putString("wave-product-state", diagnostic) })
                assertEquals(diagnostic, PlaybackPhase.Ended, model.playback.value.phase)
                when (mode) {
                    "seek", "skipSilence" -> assertTrue(captured.isNotEmpty())
                    "queue" -> assertArrayEquals(pcmA, captured)
                    else -> assertArrayEquals(pcmA + pcmB, captured)
                }
                val expectedDecision = when (mode) {
                    "mixed" -> "mixed_format"
                    "different", "outside", "nonlocal" -> "expected_first_outside_fixture"
                    "timeline", "seek", "queue", "normalize", "skipSilence" -> "staged"
                    else -> null
                }
                if (expectedDecision != null) assertTrue("expected $expectedDecision; diagnostics=${QaLocalTimeline.diagnostics}",
                    expectedDecision in QaLocalTimeline.diagnostics)
                activity.onActivity {
                    assertEquals(if (mode == "queue") listOf(tracks[0].title) else tracks.map(Track::title), observedTitles)
                    assertEquals(if (mode in setOf("queue", "timeline")) 1 else 2,
                        observedPlayerStates.count { it == Player.STATE_ENDED })
                    assertEquals("timeline decision=${QaLocalTimeline.decision}; diagnostics=${QaLocalTimeline.diagnostics}", expectedWindows, observedWindowCounts)
                }
                inst.sendStatus(2, Bundle().apply {
                    val measuredBoundary = if (mode == "queue") "not_applicable" else processorBoundaryMs.toString()
                    putString("wave-product-seam", "mode=$mode; round=${round + 1}; frames=${captured.size / 2}; intendedSilence=${if (mode == "queue") 0 else 640}; mediaWindows=$expectedWindows; processorCallbackBoundaryMs=$measuredBoundary; acousticGap=not_measured")
                })
            }
        } finally {
            scenario?.onActivity {
                listener?.let { player?.removeListener(it) }
                repeat(3) { if (oldRepeat != null && model.playback.value.repeat != oldRepeat) model.repeat() }
                if (model.playback.value.shuffled != oldShuffle) model.shuffle()
                model.setNormalizeLoudness(oldNormalize)
                model.setSkipSilence(oldSkipSilence)
                oldEq?.let(model::setEqualizerPreset)
                oldTransition?.let(model::setCrossfadeSeconds)
                oldOffline?.let(model::setOfflineOnlyMode)
            }
            scenario?.close()
            inst.runOnMainSync {
                app.stopService(Intent(app, WavePlaybackService::class.java))
                PlaybackServiceBridge.releasePlayer()
                PlaybackServiceBridge.setQaPcmSink(app, null)
                QaLocalTimeline.install(app, null)
            }
            files.forEach { it.delete() }
            decoy?.delete()
        }
    }
}
