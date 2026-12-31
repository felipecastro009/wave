package com.wave.music

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.platform.app.InstrumentationRegistry
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Synthetic HTTPS only. Exercises stock Media3/extractor/sink and the actual native chunks.
 * The test must never resolve DNS externally or contact any production provider. The only
 * trusted certificate is a throwaway AndroidTest resource. No test code ships in the app.
 */
@OptIn(UnstableApi::class)
class QaSeekHttpsTest {
    private enum class Mode { Gated206, Ignored, Timeout, RetryAfter, Rapid }
    private data class Snapshot(
        val state: Int, val position: Long, val buffered: Long, val playing: Boolean, val playWhenReady: Boolean
    )
    private data class Access(val route: String, val start: Int, val end: Int, val behavior: String, val at: Long)
    private data class Decoded(val at: Long, val marker: Int)
    private data class Recovery(
        val attempt: Int, val target: Long, val stage: PlaybackFailureStage, val status: Int, val after: Long?,
        val operation: Long, val at: Long
    )

    private class Probe(private val webm: Boolean) : TeeAudioProcessor.AudioBufferSink {
        val startPcmAt = AtomicLong()
        val targetPcmAt = AtomicLong()
        val decoded = ConcurrentLinkedQueue<Decoded>()

        @Volatile private var formatRate: Int = 0
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            formatRate = sampleRateHz.takeIf { channelCount == 1 && encoding == C.ENCODING_PCM_16BIT } ?: 0
        }

        override fun handleBuffer(buffer: ByteBuffer) {
            val samples = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            if (webm) {
                val size = samples.remaining() / 2
                val sampleRate = formatRate
                if (size < 300 || sampleRate == 0) return
                var last = 0
                var edges = 0
                repeat(size) {
                    val value = samples.short.toInt()
                    val sign = if (value > 80) 1 else if (value < -80) -1 else 0
                    if (sign != 0) {
                        if (last != 0 && last != sign) edges++
                        last = sign
                    }
                }
                val decodedHz = (edges * sampleRate) / (size * 2)
                if (kotlin.math.abs(decodedHz - QaSeekOpusFixture.earlyHz) < 90) record(0)
                if (kotlin.math.abs(decodedHz - QaSeekOpusFixture.lateHz) < 110) record(targetMarker)
                return
            }
            val count = IntArray(20)
            while (samples.remaining() >= 2) {
                val delta = kotlin.math.abs(samples.short.toInt()) - startAmplitude
                if (delta >= 0 && delta % 61 == 0 && delta / 61 in count.indices) count[delta / 61]++
            }
            val marker = count.indices.maxBy { count[it] }
            if (count[marker] > 128) record(marker)
        }

        private fun record(marker: Int) {
            val at = SystemClock.elapsedRealtime()
            decoded += Decoded(at, marker)
            if (marker == 0) startPcmAt.compareAndSet(0L, at)
            if (marker == targetMarker) targetPcmAt.compareAndSet(0L, at)
        }
    }

    private class Lab(
        assetContext: Context, private val mode: Mode, originBytes: ByteArray?, private val webm: Boolean,
        private val webmRange: IntRange? = null
    ) : Closeable {
        private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        private val password = charArrayOf()
        private val workers: ExecutorService = Executors.newCachedThreadPool()
        private val opened = ConcurrentLinkedQueue<Socket>()
        private val origin = originBytes ?: wav()
        val distantMinimum = webmRange?.first ?: distantMinimumByte
        private val distantMaximum = webmRange?.last ?: origin.size - 1
        fun distant(start: Int) = start in distantMinimum..distantMaximum
        private val contentType = if (webm) "audio/webm" else "audio/wav"
        private val certificate = assetContext.assets.open("seek-lab/server.pem").use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }
        private val key = assetContext.assets.open("seek-lab/server-test-key.der").use {
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(it.readBytes()))
        }
        private val clientTrust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, password)
                setCertificateEntry("fixture", certificate)
            })
        }.trustManagers.filterIsInstance<X509TrustManager>().single()
        private val serverTls = SSLContext.getInstance("TLS").apply {
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                    load(null, password)
                    setKeyEntry("fixture", key, password, arrayOf(certificate))
                }, password)
            }.keyManagers
            init(managers, null, null)
        }
        private val clientTls = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(clientTrust), null)
        }
        private val server = serverTls.serverSocketFactory
            .createServerSocket(0, 32, loopback) as SSLServerSocket
        private val client = OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    check(hostname == host) { "non-fixture DNS disabled" }
                    return listOf(loopback)
                }
            })
            .proxy(Proxy.NO_PROXY)
            .sslSocketFactory(clientTls.socketFactory, clientTrust)
            .followSslRedirects(false)
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .readTimeout(if (mode == Mode.Timeout) 700 else 4_000, TimeUnit.MILLISECONDS)
            .build()
        val factory = OkHttpDataSource.Factory(client)
        val accesses = ConcurrentLinkedQueue<Access>()
        val armed = AtomicBoolean()
        val distantRequested = CountDownLatch(1)
        val releaseDistant = CountDownLatch(1)
        val latestRequested = CountDownLatch(1)
        val releaseObsolete = CountDownLatch(1)

        init {
            workers.execute {
                while (!server.isClosed) {
                    val socket = try { server.accept() } catch (_: IOException) { break }
                    opened.add(socket)
                    workers.execute {
                        try { socket.use(::handle) } catch (_: IOException) { /* cancelled read */ }
                        catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                        finally { opened.remove(socket) }
                    }
                }
            }
        }

        fun uri(route: String): String =
            "https://$host:${server.localPort}/$route?c=VISIONOS&clen=${origin.size}"

        private fun handle(socket: Socket) {
            socket.soTimeout = 5_000
            val request = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
            val firstLine = request.readLine() ?: return
            val path = firstLine.split(' ').getOrNull(1) ?: return
            var rangeHeader: String? = null
            for (line in 0 until 100) {
                val header = request.readLine()
                if (header.isNullOrEmpty()) {
                    serve(socket, path, rangeHeader)
                    return
                }
                if (header.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = header.substringAfter(':').trim()
                }
            }
        }

        // All ranges use absolute byte offsets in the HTTP Range header (DataSpec position/length).
        private fun serve(socket: Socket, path: String, rangeHeader: String?) {
            val uri = Uri.parse(path)
            val route = uri.path?.removePrefix("/") ?: return
            val span = rangeHeader?.removePrefix("bytes=")?.split('-') ?: return
            val start = span.getOrNull(0)?.toIntOrNull() ?: return
            val requestedEnd = span.getOrNull(1)?.takeIf { it.isNotBlank() }?.toIntOrNull() ?: (origin.size - 1)
            val end = minOf(requestedEnd, origin.size - 1)
            if (route !in setOf("stream-a", "stream-b") || start !in 0..end) return
            val fault = armed.get() && distant(start) && route == "stream-a"
            val obsolete = mode == Mode.Rapid && start < (110_000L * rate * 2 / 1_000L)
            val behavior = when {
                !fault -> "206"
                mode == Mode.Rapid -> if (obsolete) "obsolete" else "latest"
                else -> mode.name
            }
            accesses += Access(route, start, end, behavior, SystemClock.elapsedRealtime())
            if (fault) distantRequested.countDown()
            if (fault && mode == Mode.Rapid) {
                if (obsolete) {
                    if (!releaseObsolete.await(5, TimeUnit.SECONDS)) return
                } else latestRequested.countDown()
            }
            if (fault && mode == Mode.Gated206) {
                if (!releaseDistant.await(3, TimeUnit.SECONDS)) return
            }
            if (fault && mode == Mode.Timeout) {
                // Longer than the explicitly shortened *test* HTTP read timeout. Separate
                // concurrent connections allow Media3 to retry without serializing the fixture.
                releaseDistant.await(3, TimeUnit.SECONDS)
                return
            }
            val out = socket.getOutputStream().buffered()
            val ignored = fault && (mode == Mode.Ignored || mode == Mode.Rapid)
            if (fault && mode == Mode.RetryAfter) {
                out.write(("HTTP/1.1 429 Too Many Requests\r\nRetry-After: 1\r\n" +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
            } else if (ignored) {
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: $contentType\r\n" +
                    "Content-Length: ${origin.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                // The whole body from zero: a server that ignores Range answers 200 with the
                // representation it has. Cutting it short to 512 bytes made the response
                // self-contradictory, and the layer that noticed was the HTTP client — the error
                // reached the listener with no cause, so the check below could never see the
                // MediaRangeException this arm exists to witness.
                out.write(origin)
            } else {
                val len = end - start + 1
                out.write(("HTTP/1.1 206 Partial Content\r\nContent-Type: $contentType\r\n" +
                    "Content-Range: bytes $start-$end/${origin.size}\r\n" +
                    "Content-Length: $len\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                out.write(origin, start, len)
            }
            out.flush()
        }

        override fun close() {
            releaseDistant.countDown()
            releaseObsolete.countDown()
            server.close()
            opened.forEach { runCatching { it.close() } }
            workers.shutdownNow()
            workers.awaitTermination(3, TimeUnit.SECONDS)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    private class Run(
        lab: Lab, probe: Probe, patched: Boolean, private val allowReplacement: Boolean, webm: Boolean = false
    ) : Closeable {
        private val instrumentation = InstrumentationRegistry.getInstrumentation()
        private val context = instrumentation.targetContext
        val player: ExoPlayer
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val gate = NativeSeekOpenGate()
        private val transport: Media3Transport
        private val engine: TransportPlaybackEngine
        val recoveries = ConcurrentLinkedQueue<Recovery>()
        val operations = ConcurrentLinkedQueue<Long>()
        /** URL of each operation, in order, so a retry that rotates the URL can be caught. */
        val operationUris = ConcurrentLinkedQueue<String>()
        val errors = ConcurrentLinkedQueue<String>()
        val timedErrors = ConcurrentLinkedQueue<Pair<Long, String>>()
        val times = ConcurrentLinkedQueue<Pair<Long, Int>>()
        val fatals = ConcurrentLinkedQueue<Int>()

        init {
            player = main {
                val renderers = object : DefaultRenderersFactory(context) {
                    override fun buildAudioSink(
                        context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean
                    ): AudioSink = DefaultAudioSink.Builder(context)
                        .setAudioProcessors(arrayOf(TeeAudioProcessor(probe))).build()
                }
                val dataSources = DataSource.Factory {
                    ChunkedYouTubeDataSource(context, lab.factory, if (patched) gate else null)
                }
                // At 64 kb/s the progressive default can read well past 100 s before checking
                // load control. Restrict only the WebM fixture so the seek is genuinely remote.
                val factory: MediaSource.Factory = if (webm) ProgressiveMediaSource.Factory(dataSources)
                    .setContinueLoadingCheckIntervalBytes(32 * 1024) else DefaultMediaSourceFactory(dataSources)
                if (patched) factory.setLoadErrorHandlingPolicy(NativeSeekOpenErrorPolicy(gate))
                ExoPlayer.Builder(context, renderers).setMediaSourceFactory(factory).build().apply {
                    volume = 0f
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) { fatals += error.errorCode }
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            times += SystemClock.elapsedRealtime() to playbackState
                        }
                    })
                    addAnalyticsListener(object : AnalyticsListener {
                        override fun onLoadError(
                            eventTime: AnalyticsListener.EventTime,
                            loadEventInfo: LoadEventInfo,
                            mediaLoadData: MediaLoadData,
                            error: IOException,
                            wasCanceled: Boolean
                        ) {
                            val chain = generateSequence<Throwable>(error) { it.cause }.take(16).toList()
                            val kind = when {
                                chain.any { it is SocketTimeoutException } -> "socket_timeout"
                                chain.any { it is MediaRangeException } -> "media_range"
                                else -> error.javaClass.simpleName
                            }
                            errors += kind
                            timedErrors += SystemClock.elapsedRealtime() to kind
                        }
                    })
                }
            }
            transport = main { Media3Transport.forHttpsLab(context, player, gate) }
            engine = main {
                TransportPlaybackEngine(
                    scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }, startEmpty = true), transport
                ) { lab.uri("stream-a") }.apply {
                    foreground(true)
                    onCurrentAudioOperation = { _, uri, operation ->
                        operations += operation
                        operationUris += uri
                    }
                    recoverUri = { _, _, attempt ->
                        recoveries += Recovery(
                            attempt, transport.resumePositionMs, transport.failureStage, transport.failureHttpStatus,
                            transport.failureRetryAfterMs, transport.failureOperationId, SystemClock.elapsedRealtime()
                        )
                        if (allowReplacement) lab.uri("stream-b") else null
                    }
                }
            }
        }

        fun start() = main {
            engine.playEntries(listOf(TrackEntry("seek-fixture", Catalog.tracks.first { it.available }.copy(seconds = seconds))))
        }

        fun seek(position: Long) = main { engine.seek(position.toFloat() / player.duration.toFloat()) }
        fun toggle() = main { engine.toggle() }
        fun phase() = main { engine.playback.value.phase }
        fun state() = main {
            Snapshot(player.playbackState, player.currentPosition, player.bufferedPosition, player.isPlaying, player.playWhenReady)
        }

        private fun <T : Any> main(block: () -> T): T {
            val result = AtomicReference<Result<T>>()
            instrumentation.runOnMainSync { result.set(runCatching(block)) }
            return result.get().getOrThrow()
        }

        override fun close() = main {
            scope.cancel()
            transport.release()
            player.release()
        }
    }

    @Test fun stockMedia3ReopensOldPcmAndAnnouncesWrongProgressAfterRangeFailure() =
        exercise(Mode.Ignored, patched = false)
    @Test fun stockMedia3ReopensOldPcmAndAnnouncesWrongProgressAfterSocketTimeout() =
        exercise(Mode.Timeout, patched = false)
    @Test fun healthyDelayed206NeedsNoRecoveryAndDecodesActualTarget() = exercise(Mode.Gated206)
    @Test fun badRangeCallsWaveOnceAndRecoversAtOriginalTarget() = exercise(Mode.Ignored)
    @Test fun socketTimeoutCallsWaveOnceAndRecoversAtOriginalTarget() = exercise(Mode.Timeout)
    @Test fun http429ReachesWaveWithRetryAfterAndKeepsAReplacementPaused() =
        exercise(Mode.RetryAfter, pauseBeforeSeek = true)
    @Test fun exhaustedFallbackDoesNotClaimFalseProgressOrDecodeOldBytes() =
        exercise(Mode.Ignored, allowReplacement = false)
    @Test fun realWebmOpusTimeoutRecoversToTheCorrectDecodedTone() {
        org.junit.Assume.assumeTrue("WebM/OPUS muxing requires Android 10+", Build.VERSION.SDK_INT >= 29)
        exercise(Mode.Timeout, webm = true)
    }

    @Test fun rapidReseekLetsOnlyTheNewestTargetConsumeWaveRecovery() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val probe = Probe(webm = false)
        Lab(instrumentation.context, Mode.Rapid, null, webm = false).use { lab ->
            Run(lab, probe, patched = true, allowReplacement = true).use { run ->
                run.start()
                await("start decoded and buffer reported before the rapid seeks") {
                    probe.startPcmAt.get() > 0L && run.state().let { it.playing && it.buffered > 0L }
                }
                val firstTarget = 104_000L
                assertTrue(run.state().buffered < firstTarget)
                lab.armed.set(true)
                run.seek(firstTarget)
                assertTrue("Obsolete seek was not inside OPEN", lab.distantRequested.await(4, TimeUnit.SECONDS))
                val secondAt = SystemClock.elapsedRealtime()
                run.seek(targetMs)
                assertTrue("Latest seek was not opened", lab.latestRequested.await(4, TimeUnit.SECONDS))
                lab.releaseObsolete.countDown()
                awaitTargetWithSound(run, probe, secondAt)
                assertEquals(listOf(1), run.recoveries.map { it.attempt })
                assertTrue(run.recoveries.all { kotlin.math.abs(it.target - targetMs) <= 1L })
                assertEquals(2, run.operations.size)
                assertEquals(listOf(PlaybackException.ERROR_CODE_IO_UNSPECIFIED), run.fatals.toList())
                assertEquals(1, lab.accesses.count { it.behavior == "obsolete" })
                assertEquals(1, lab.accesses.count { it.behavior == "latest" })
                assertFalse(probe.decoded.any { it.at > secondAt + 250 && it.marker != targetMarker })
                android.util.Log.i("WaveQaSeekHttps",
                    "case=Rapid operations=${run.operations.toList()} recoveries=${run.recoveries.toList()} " +
                    "targetPcmMs=${probe.targetPcmAt.get() - secondAt}")
            }
        }
    }

    private fun exercise(
        mode: Mode, patched: Boolean = true, allowReplacement: Boolean = true, pauseBeforeSeek: Boolean = false,
        webm: Boolean = false
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertEquals("com.wave.music.synctest", instrumentation.targetContext.packageName)
        assertTrue(BuildConfig.DEBUG && BuildConfig.QA_AUDIT && BuildConfig.QA_BLOCK_MUZO && BuildConfig.QA_BLOCK_GEMINI)
        val probe = Probe(webm)
        val origin = if (webm) QaSeekOpusFixture.encode(seconds, targetMs) else null
        Lab(instrumentation.context, mode, origin?.bytes, webm, origin?.targetRange).use { lab ->
            Run(lab, probe, patched, allowReplacement, webm).use { run ->
                run.start()
                await("real start PCM and reported buffer") {
                    probe.startPcmAt.get() > 0L && run.state().let { it.playing && it.buffered > 0L }
                }
                if (pauseBeforeSeek) {
                    run.toggle()
                    await("pause before seek") { run.phase() == PlaybackPhase.Paused && !run.state().playing }
                }
                // A timeout is the one failure the engine retries in place, on the same URL, before
                // it spends the URL rotation (`Playback.NETWORK_RETRY_BACKOFF_MS` = 500/2000/5000 ms).
                // Every count below is a count of loads, so it has to know that.
                val inPlace = if (mode == Mode.Timeout) IN_PLACE_RETRIES else 0
                val before = run.state()
                assertTrue("Seek must be outside the actual media buffer: $before", before.buffered in 1 until targetMs)
                assertFalse(lab.accesses.any { it.behavior != "206" })
                lab.armed.set(true)
                val seekAt = SystemClock.elapsedRealtime()
                run.seek(targetMs)
                val requestedDistant = lab.distantRequested.await(4, TimeUnit.SECONDS)
                assertTrue("Media3 did not open the distant range; cue=${origin?.targetRange}, before=$before, " +
                    "after=${run.state()}, accesses=${lab.accesses.toList()}", requestedDistant)
                val firstDistant = lab.accesses.first { it.route == "stream-a" && it.behavior == mode.name }
                val expectedBytes = 44L + targetMs * rate * 2 / 1000
                if (!webm) {
                    assertTrue("First seek range was not at requested WAV offset",
                        kotlin.math.abs(firstDistant.start - expectedBytes) < 128L)
                }
                try {
                    if (!patched) {
                        val cause = if (mode == Mode.Timeout) "socket_timeout" else "media_range"
                        await("baseline proves old bytes at earlier offsets while UI time advances") {
                            run.errors.contains(cause) &&
                                lab.accesses.any { it.route == "stream-a" && it.at > firstDistant.at && it.start < lab.distantMinimum } &&
                                probe.decoded.any { it.at > firstDistant.at + 250 && it.marker in 0..10 } &&
                                run.state().let { it.playing && it.state == Player.STATE_READY && it.position >= targetMs + 350 }
                        }
                        assertEquals("Old PCM was playing; no target PCM", 0L, probe.targetPcmAt.get())
                        assertTrue("Wave must not be credited for a retry confined to the old loader", run.recoveries.isEmpty())
                        assertEquals(1, run.operations.size)
                        assertTrue(run.fatals.isEmpty())
                    } else if (mode == Mode.Gated206) {
                        await("BUFFERING with position at requested target, but no decoded target PCM yet") {
                            val state = run.state()
                            state.state == Player.STATE_BUFFERING && kotlin.math.abs(state.position-targetMs) <= 750L &&
                                !state.playing && probe.targetPcmAt.get() == 0L
                        }
                        val observationDeadline = SystemClock.elapsedRealtime() + 350L
                        while (SystemClock.elapsedRealtime() < observationDeadline) {
                            assertEquals(Player.STATE_BUFFERING, run.state().state)
                            assertEquals(0L, probe.targetPcmAt.get())
                            SystemClock.sleep(20)
                        }
                        lab.releaseDistant.countDown()
                        awaitTargetWithSound(run, probe, seekAt)
                        assertTrue(run.recoveries.isEmpty())
                        assertEquals(1, run.operations.size)
                        assertTrue(run.fatals.isEmpty())
                    } else if (!allowReplacement) {
                        await("terminal failure after Wave's bounded resolver attempts") { run.phase() == PlaybackPhase.Failed }
                        assertEquals(listOf(1, 2), run.recoveries.map { it.attempt })
                        assertEquals(1, run.operations.size)
                        assertEquals(0L, probe.targetPcmAt.get())
                        assertFalse(run.state().playing)
                    } else {
                        await("one replacement through the real Wave engine") { run.operations.size >= 2 }
                        await("replacement sought the same offset") {
                            lab.accesses.any { it.route == "stream-b" && lab.distant(it.start) }
                        }
                        if (pauseBeforeSeek) {
                            await("replacement is READY and paused at the saved target") {
                                run.phase() == PlaybackPhase.Paused && run.state().let {
                                    it.state == Player.STATE_READY && !it.playing && !it.playWhenReady &&
                                        kotlin.math.abs(it.position-targetMs) <= 750L
                                }
                            }
                            // The PCM probe is before Android's sink playback clock. Decoder
                            // priming is allowed while paused; assert no time/play intent advances.
                            val pausedAt = run.state().position
                            val deadline = SystemClock.elapsedRealtime() + 400L
                            while (SystemClock.elapsedRealtime() < deadline) {
                                val snapshot = run.state()
                                assertEquals(PlaybackPhase.Paused, run.phase())
                                assertFalse(snapshot.playing || snapshot.playWhenReady)
                                assertTrue(kotlin.math.abs(snapshot.position - pausedAt) <= 30L)
                                SystemClock.sleep(20)
                            }
                            run.toggle()
                        }
                        awaitTargetWithSound(run, probe, seekAt)
                        assertEquals(listOf(1), run.recoveries.map { it.attempt })
                        // How many loads happen is the failure's property, not the test's: a
                        // timeout is the transient case the engine retries in place, three times,
                        // on the same URL, before spending the URL rotation
                        // (`Playback.NETWORK_RETRY_BACKOFF_MS` = 500/2000/5000 ms); a failure that
                        // names its status — an ignored range, a 429 — goes straight to the
                        // replacement. Counting a fixed 2 here was wrong for the timeout arms and
                        // right for every other, which is why only they were red.
                        assertEquals(1 + inPlace + 1, run.operations.size)
                        if (inPlace > 0) {
                            val uris = run.operationUris.toList()
                            val retries = uris.drop(1).dropLast(1)
                            assertEquals("retentativas em linha", inPlace, retries.size)
                            assertTrue(
                                "uma retentativa em linha girou a URL, que é o que ela existe para adiar",
                                retries.all { it == uris.first() }
                            )
                            assertTrue("a última abertura tem de ser a URL de substituição", uris.last() != uris.first())
                        }
                    }

                    if (patched && mode != Mode.Gated206) {
                        val expectedStage = when (mode) {
                            Mode.Ignored -> PlaybackFailureStage.MediaTransport
                            Mode.Timeout -> PlaybackFailureStage.Network
                            Mode.RetryAfter -> PlaybackFailureStage.Http
                            Mode.Gated206, Mode.Rapid -> error("control")
                        }
                        // The recovery belongs to the load that failed — the last one that opened
                        // the URL which failed, not the first: with a transient fault the engine
                        // retries the same URL in place before rotating, and the audit trail names
                        // the fourth operation (`Recovery(attempt=1, ..., operation=4)`) on a
                        // five-load arm. Comparing against the first load assumed no retries at all.
                        val failedUrl = run.operationUris.first()
                        val failedLoad = requireNotNull(
                            run.operations.toList().zip(run.operationUris.toList())
                                .lastOrNull { (_, uri) -> uri == failedUrl }?.first
                        )
                        assertTrue(run.recoveries.all {
                            kotlin.math.abs(it.target - targetMs) <= 1L && it.stage == expectedStage &&
                                it.operation == failedLoad &&
                                it.status == (if (mode == Mode.RetryAfter) 429 else 0) &&
                                it.after == (if (mode == Mode.RetryAfter) 1_000L else null)
                        })
                        if (mode == Mode.RetryAfter && allowReplacement) {
                            assertTrue(run.recoveries.first().at >= firstDistant.at + 950L)
                        }
                        // One fatal per rejected load: the original and each in-place retry are a
                        // load, so a timeout legitimately produces 1 + IN_PLACE_RETRIES of them.
                        assertEquals(
                            "One Media3 fatal event per rejected load",
                            1 + inPlace,
                            run.fatals.size
                        )
                        // Every in-place retry re-applies the same seek, so the lab is asked for the
                        // same distant range again: one request per attempt, never a second one per
                        // attempt.
                        assertEquals(
                            "distant requests served, one per attempt",
                            1 + inPlace,
                            lab.accesses.count { it.route == "stream-a" && it.behavior == mode.name }
                        )
                        // The defect is the loader reopening an earlier region *at an offset* and
                        // announcing that body as progress — the stock arm shows it at 2097152. An
                        // in-place retry legitimately restarts the same URL at exactly zero and then
                        // seeks again, so a restart is not the thing being guarded.
                        assertFalse("The original Media3 loader reopened an earlier region", lab.accesses.any {
                            it.route == "stream-a" && it.at > firstDistant.at &&
                                it.start in 1 until lab.distantMinimum
                        })
                        assertFalse("No PCM from earlier regions may be announced by a failed seek", probe.decoded.any {
                            it.at > firstDistant.at + 250L && it.marker in 0..10
                        })
                    }
                } finally {
                    android.util.Log.i("WaveQaSeekHttps",
                        "patched=$patched webm=$webm case=$mode pause=$pauseBeforeSeek replacement=$allowReplacement " +
                        "initialPositionMs=${before.position} initialBufferMs=${before.buffered} target=$targetMs " +
                        "final=${run.state()} finalPhase=${run.phase()} firstTargetPcmMs=${probe.targetPcmAt.get().takeIf { it > 0L }?.minus(seekAt)} " +
                        "errors=${run.timedErrors.map { it.first-seekAt to it.second }} fatalCodes=${run.fatals.toList()} " +
                        "recoveries=${run.recoveries.toList()} operations=${run.operations.toList()} " +
                        "requests=${lab.accesses.map { Triple(it.at-seekAt, it.start, it.behavior) }} " +
                        "markerHistogram=${probe.decoded.filter { it.at > firstDistant.at + 250 }.groupingBy { it.marker }.eachCount()}")
                }
            }
        }
    }

    private fun awaitTargetWithSound(run: Run, probe: Probe, seekAt: Long) =
        await("correct marker PCM, READY and forward motion") {
            val state = run.state()
            probe.targetPcmAt.get() >= seekAt && state.playing &&
                state.state == Player.STATE_READY && state.position in (targetMs + 100)..(targetMs + 2_500)
        }

    private fun await(reason: String, timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val cutoff = SystemClock.elapsedRealtime() + timeoutMs
        do {
            if (predicate()) return
            SystemClock.sleep(12)
        } while (SystemClock.elapsedRealtime() < cutoff)
        throw AssertionError(reason)
    }

    private companion object {
        /** The in-place network retries the engine is allowed before it rotates the URL. */
        const val IN_PLACE_RETRIES = 3
        const val host = "wave-test.googlevideo.com"
        const val rate = 16_000
        const val seconds = 150
        const val targetMs = 116_000L
        const val distantMinimumByte = rate * 2 * 90
        const val startAmplitude = 256
        const val targetMarker = 116 / 8

        fun wav(): ByteArray {
            val pcmBytes = seconds * rate * 2
            return ByteBuffer.allocate(44 + pcmBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(pcmBytes + 36); put("WAVEfmt ".toByteArray())
                putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
                putShort(2); putShort(16); put("data".toByteArray()); putInt(pcmBytes)
                repeat(seconds * rate) { index ->
                    val amplitude = startAmplitude + (index / (rate * 8)) * 61
                    putShort((if ((index / 22) % 2 == 0) amplitude else -amplitude).toShort())
                }
            }.array()
        }
    }
}
