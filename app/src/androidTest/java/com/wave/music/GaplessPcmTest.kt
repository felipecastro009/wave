package com.wave.music

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Synthetic source only. The probe sees PCM at a Media3 processor, never the microphone or physical route. */
@OptIn(UnstableApi::class)
class GaplessPcmTest {
    private data class Segment(val pcm: ShortArray, val hz: Int = 16_000)
    private data class Capture(
        val pcm: ByteArray, val rates: Set<Int>, val mediaTransitions: List<Int>,
        val firstPcmMs: Long, val joinPcmMs: Long,
        val bytesConsumedBySinkApi: Int, val completeSinkInputBuffers: Int,
        val localBytes: Int, val nextItemBytes: Int, val nextBytesBeforeTransition: Int, val networkBytes: Int
    )

    private fun reference(): ShortArray = ShortArray(8_000) { i ->
        (64 * sin(2 * PI * 197 * i / 16_000)).roundToInt().toShort()
    }

    private fun bytes(samples: ShortArray): ByteArray = ByteBuffer.allocate(samples.size * 2)
        .order(ByteOrder.LITTLE_ENDIAN).apply { samples.forEach { putShort(it) } }.array()

    private fun wav(file: File, segment: Segment) {
        val samples = bytes(segment.pcm)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples.size); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(segment.hz); putInt(segment.hz * 2)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(samples.size)
        }.array()
        file.outputStream().use { it.write(header); it.write(samples) }
    }

    private fun capture(segments: List<Segment>, playlist: Boolean = true): Capture {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val files = segments.map { segment ->
            File.createTempFile("wave-pcm-", ".wav", context.cacheDir).also { wav(it, segment) }
        }
        return captureFiles(files, segments.first().pcm.size * 2, playlist)
    }

    /** Measures the same PCM tap for generated files and codec fixtures; all [files] are disposable app-cache copies. */
    private fun captureFiles(files: List<File>, joinAtBytes: Int, playlist: Boolean = true): Capture {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val stream = ByteArrayOutputStream()
        val rates = linkedSetOf<Int>()
        val transitions = mutableListOf<Int>()
        val ended = CountDownLatch(1)
        val sinkBytes = AtomicInteger()
        val completeSinkBuffers = AtomicInteger()
        val localBytes = AtomicInteger()
        val nextBytes = AtomicInteger()
        val nextBeforeTransition = AtomicInteger()
        val networkBytes = AtomicInteger()
        val nextWasSelected = AtomicBoolean()
        val nextPath = files.getOrNull(1)?.absolutePath
        val meter = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                if (isNetwork) {
                    networkBytes.addAndGet(bytesTransferred)
                    return
                }
                localBytes.addAndGet(bytesTransferred)
                if (nextPath != null && dataSpec.uri.path == nextPath) {
                    nextBytes.addAndGet(bytesTransferred)
                    if (!nextWasSelected.get()) nextBeforeTransition.addAndGet(bytesTransferred)
                }
            }
        }
        var failure: Throwable? = null
        var player: ExoPlayer? = null
        var firstPcmMs = -1L
        var joinPcmMs = -1L
        var startedAt = 0L
        val tee = TeeAudioProcessor(object : TeeAudioProcessor.AudioBufferSink {
            override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
                if (channelCount == 1 && encoding == C.ENCODING_PCM_16BIT) synchronized(stream) { rates += sampleRateHz }
            }

            override fun handleBuffer(buffer: ByteBuffer) {
                synchronized(stream) {
                    if (firstPcmMs < 0) firstPcmMs = SystemClock.elapsedRealtime() - startedAt
                    val bytes = ByteArray(buffer.remaining())
                    buffer.duplicate().get(bytes)
                    stream.write(bytes)
                    if (joinPcmMs < 0L && stream.size() > joinAtBytes) {
                        joinPcmMs = SystemClock.elapsedRealtime() - startedAt
                    }
                }
            }
        })
        try {
            inst.runOnMainSync {
                val factory = object : DefaultRenderersFactory(context) {
                    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
                        val sink = DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(tee)).build()
                        return object : ForwardingAudioSink(sink) {
                            override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                                val before = buffer.remaining()
                                val complete = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
                                // Count only bytes consumed at this API boundary, not retried bytes
                                // or an assertion about what Android rendered acoustically.
                                sinkBytes.addAndGet((before - buffer.remaining()).coerceAtLeast(0))
                                if (complete && before > 0) completeSinkBuffers.incrementAndGet()
                                return complete
                            }
                        }
                    }
                }
                val mediaFactory = DefaultMediaSourceFactory(DefaultDataSource.Factory(context).setTransferListener(meter))
                val current = ExoPlayer.Builder(context, factory).setMediaSourceFactory(mediaFactory).build()
                player = current
                current.volume = 0f
                current.skipSilenceEnabled = false
                val mediaItems = files.mapIndexed { index, file ->
                    MediaItem.Builder().setUri(file.toURI().toString()).setMediaId(index.toString()).build()
                }
                var sequentialIndex = 0
                current.addListener(object : Player.Listener {
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        failure = error
                        ended.countDown()
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        mediaItem?.mediaId?.toIntOrNull()?.let {
                            if (it == 1) nextWasSelected.set(true)
                            transitions.add(it)
                        }
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        if (state != Player.STATE_ENDED) return
                        if (!playlist && sequentialIndex + 1 < mediaItems.size) {
                            current.setMediaItem(mediaItems[++sequentialIndex])
                            current.prepare()
                            current.play()
                        } else ended.countDown()
                    }
                })
                startedAt = SystemClock.elapsedRealtime()
                if (playlist) current.setMediaItems(mediaItems) else current.setMediaItem(mediaItems.first())
                current.prepare()
                current.play()
            }
            assertTrue("Synthetic playback did not end", ended.await(10L, TimeUnit.SECONDS))
            failure?.let { throw AssertionError("Synthetic playback failed", it) }
            return synchronized(stream) {
                Capture(stream.toByteArray(), rates.toSet(), transitions.toList(), firstPcmMs, joinPcmMs,
                    sinkBytes.get(), completeSinkBuffers.get(), localBytes.get(), nextBytes.get(),
                    nextBeforeTransition.get(), networkBytes.get())
            }
        } finally {
            inst.runOnMainSync { player?.release() }
            files.forEach { it.delete() }
        }
    }

    private fun codecFixture(name: String): File {
        val inst = InstrumentationRegistry.getInstrumentation()
        val assets = inst.context.assets
        val manifest = org.json.JSONObject(assets.open("wave-lab/MANIFEST.json").bufferedReader().use { it.readText() })
        val data = assets.open("wave-lab/$name").use { it.readBytes() }
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { "%02x".format(it) }
        assertEquals(manifest.getJSONObject("files").getString(name), hash)
        return File.createTempFile("wave-codec-", "." + name.substringAfterLast('.'), inst.targetContext.cacheDir)
            .also { it.writeBytes(data) }
    }

    @Test fun losslessCodecTransitionWavToFlacMatchesBothSourceFramesExactly() {
        val wav = codecFixture("seam-control-mono-48000.wav")
        val flac = codecFixture("seam-control.flac")
        val sourcePcm = wav.readBytes().copyOfRange(44, wav.length().toInt())
        assertEquals(48_000, sourcePcm.size)
        val captured = captureFiles(listOf(wav, flac), sourcePcm.size)
        assertEquals(setOf(48_000), captured.rates)
        assertEquals(listOf(0, 1), captured.mediaTransitions)
        assertArrayEquals(sourcePcm + sourcePcm, captured.pcm)
    }

    @Test fun lossyCodecTimingIsBoundedAndOpusSilenceRemainsPresent() {
        val expectedFrames = 24_000
        val aac = captureFiles(listOf(codecFixture("seam-control.m4a")), expectedFrames * 2)
        assertEquals(setOf(48_000), aac.rates)
        assertEquals(listOf(0), aac.mediaTransitions)
        val aacFrames = aac.pcm.size / 2
        // AAC access units are 1024 samples; bound priming/padding without requiring waveform equality.
        assertTrue("AAC PCM frames=$aacFrames", kotlin.math.abs(aacFrames - expectedFrames) <= 3 * 1024)
        val opus = captureFiles(listOf(codecFixture("opus-silence-48000.opus")), expectedFrames * 2)
        assertEquals(setOf(48_000), opus.rates)
        assertEquals(listOf(0), opus.mediaTransitions)
        val opusFrames = opus.pcm.size / 2
        assertTrue("Opus PCM frames=$opusFrames", kotlin.math.abs(opusFrames - expectedFrames) <= 960)
        val buffer = ByteBuffer.wrap(opus.pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var peak = 0
        while (buffer.hasRemaining()) peak = maxOf(peak, kotlin.math.abs(buffer.get().toInt()))
        assertTrue("intentional Opus silence peak=$peak", peak <= 16)
        InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
            putString("codec-pcm", "aacFrames=$aacFrames; opusFrames=$opusFrames; opusPeak=$peak; sampledBeforePhysicalOutput=true")
        })
    }

    @Test fun contiguousFixturePreservesEverySampleAndOneTransition() {
        val signal = reference()
        val split = 3_997
        val segments = listOf(Segment(signal.copyOfRange(0, split)), Segment(signal.copyOfRange(split, signal.size)))
        val result = capture(segments)
        assertArrayEquals(bytes(signal), result.pcm)
        assertEquals(listOf(0, 1), result.mediaTransitions)
        assertEquals(setOf(16_000), result.rates)
    }

    @Test fun contiguousPcmIsAlsoAcceptedExactlyOnceAtTheSinkInputBoundary() {
        val signal = reference()
        val split = 4_000
        val result = capture(listOf(Segment(signal.copyOfRange(0, split)), Segment(signal.copyOfRange(split, signal.size))))
        assertEquals(listOf(0, 1), result.mediaTransitions)
        assertArrayEquals(bytes(signal), result.pcm)
        assertEquals("PCM observed at the processor", signal.size * 2, result.pcm.size)
        assertEquals("PCM consumed by the sink API", signal.size * 2, result.bytesConsumedBySinkApi)
        assertTrue(result.completeSinkInputBuffers > 0)
        InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
            putString("sink-pcm", "teeBytes=${result.pcm.size}; sinkInputBytes=${result.bytesConsumedBySinkApi}; completeBuffers=${result.completeSinkInputBuffers}; hardwareOutput=not_measured")
        })
    }

    @Test fun negativeControlDetectsInsertedSamplesAndDoesNotRemoveSourceSilence() {
        val signal = reference()
        val cut = 4_000
        val artificialSilence = ShortArray(640)
        val first = signal.copyOfRange(0, cut)
        val last = signal.copyOfRange(cut, signal.size)
        val result = capture(listOf(Segment(first + artificialSilence), Segment(last)))
        assertEquals(640, result.pcm.size / 2 - signal.size)
        assertArrayEquals(bytes(first + artificialSilence + last), result.pcm)
    }

    @Test fun mixedSampleRatesRemainOutsideContiguousEligibility() {
        val result = capture(listOf(Segment(reference().copyOf(4_000), 16_000), Segment(reference().copyOf(4_000), 8_000)))
        assertEquals(listOf(0, 1), result.mediaTransitions)
        assertTrue("Probe must detect different native formats", result.rates.containsAll(setOf(16_000, 8_000)))
    }

    /**
     * A/B only: two PCM WAVs, one player, one 8 KiB next-payload cap, no network.
     * Arrival at the processor is not audio output; compare only this probe barrier.
     */
    @Test fun compareSequentialAndPreparedLocalPcmArrival() {
        val signal = reference()
        val segments = listOf(Segment(signal.copyOf(4_000)), Segment(signal.copyOfRange(4_000, signal.size)))
        assertTrue(segments.last().pcm.size * 2 + 44 <= 8_192)
        capture(segments, playlist = false)
        capture(segments, playlist = true)
        val inst = InstrumentationRegistry.getInstrumentation()
        repeat(5) { pass ->
            for (playlist in if (pass % 2 == 0) listOf(false, true) else listOf(true, false)) {
                val result = capture(segments, playlist = playlist)
                assertTrue(result.firstPcmMs >= 0L && result.joinPcmMs >= result.firstPcmMs)
                val mode = if (playlist) "timeline" else "sequential"
                assertEquals("fixtures must not read the network", 0, result.networkBytes)
                assertTrue("next item IO must fit the 8 KiB fixture cap: ${result.nextItemBytes}",
                    result.nextItemBytes in 1..8192)
                assertTrue(result.localBytes >= result.nextItemBytes)
                val memory = android.os.Debug.MemoryInfo()
                android.os.Debug.getMemoryInfo(memory)
                inst.sendStatus(0, android.os.Bundle().apply {
                    putString("start-probe", "$mode,${pass + 1},${result.firstPcmMs},${result.joinPcmMs}")
                    // This is process PSS after the synthetic run, not song-specific memory.
                    putString("start-io-probe", "$mode,${pass + 1},${result.localBytes},${result.nextItemBytes},${result.nextBytesBeforeTransition},${result.networkBytes},${memory.totalPss}")
                })
            }
        }
    }

    @Test fun conventionalQueueCanPlayBothFixturesWithoutAddingASecondPlayer() {
        val signal = reference()
        val result = capture(listOf(Segment(signal.copyOf(4_000)), Segment(signal.copyOfRange(4_000, signal.size))), playlist = false)
        assertEquals(listOf(0, 1), result.mediaTransitions)
        assertTrue(result.firstPcmMs >= 0L && result.pcm.isNotEmpty())
    }
}
