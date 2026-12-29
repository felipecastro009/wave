package com.wave.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamRecoveryTest {
    private val firstFailure = "https://rr1.googlevideo.com/videoplayback?expire=1&c=IOS_MUSIC&clen=1000000&range=0-99&sig=a%3D%3D"
    private val healthyReplacement = "https://b.googlevideo.com/v?c=VISIONOS"

    @Test fun userAgentFollowsTheClientInTheUrl() {
        assertEquals(YtClientIdentity.IOS_MUSIC_UA, YtClientIdentity.userAgentForUrl(firstFailure))
        assertEquals(YtClientIdentity.IOS_UA, YtClientIdentity.userAgentForUrl("https://a.googlevideo.com/v?c=IOS"))
        assertEquals(YtClientIdentity.VR_UA, YtClientIdentity.userAgentForUrl("https://a.googlevideo.com/v?c=ANDROID_VR"))
        assertEquals(YtClientIdentity.visionOsUa("BR"), YtClientIdentity.userAgentForUrl("https://a.googlevideo.com/v?c=VISIONOS", "BR"))
        assertEquals(YtClientIdentity.visionOsUa("BR"), YtClientIdentity.userAgentForUrl("https://a.googlevideo.com/v", "BR"))
    }

    @Test fun rangeParameterIsReplacedNotDuplicated() {
        val url = googleVideoRangeUrl(firstFailure, 524288, 1048575)
        assertEquals(1, Regex("[?&]range=").findAll(url).count())
        assertTrue("range=524288-1048575" in url)
        assertTrue("sig=a%3D%3D" in url)
        assertEquals("IOS_MUSIC", googleVideoClient(url))
    }

    @Test fun rejectedClientsAreTrackedPerVideo() {
        RejectedStreamClients.clear()
        RejectedStreamClients.reject("v1", "IOS_MUSIC")
        RejectedStreamClients.reject("v1", null)
        assertEquals(setOf("IOS_MUSIC", "VISIONOS"), RejectedStreamClients.rejected("v1"))
        assertTrue(RejectedStreamClients.rejected("v2").isEmpty())
        RejectedStreamClients.clear()
    }

    private class FakeTransport : AudioTransport {
        override var onEnded: () -> Unit = {}
        override var onFailed: () -> Unit = {}
        override var positionMs = 0L
        override var durationMs = 200_000L
        override var resumePositionMs = 0L
        override var failureHttpStatus = 0
        override var failureStage = PlaybackFailureStage.MediaTransport
        override var failureWasRangeRequest = false
        override var failureRetryAfterMs: Long? = null
        override var failureOperationId = 0L
        override var onRecoveryRequested: ((Int) -> Unit)? = null
        var playing = false
        val loads = mutableListOf<String>()
        val seeks = mutableListOf<Long>()
        override fun load(uri: String) { loads += uri; positionMs = 0; videoStreams = null }
        override fun load(uri: String, track: Track?, operationId: Long) = load(uri)
        override fun play() { playing = true }
        override fun pause() { playing = false }
        override fun seekTo(ms: Long) { seeks += ms; positionMs = ms }
        override var videoStreams: YtmVideoStreams? = null
        val videoLoads = mutableListOf<Triple<YtmVideoStreams, Long, Boolean>>()
        override fun loadVideo(streams: YtmVideoStreams, track: Track?, positionMs: Long, playWhenReady: Boolean): Boolean {
            videoLoads += Triple(streams, positionMs, playWhenReady); videoStreams = streams; return true
        }
        override fun release() = Unit
        fun fail(status: Int, resume: Long) {
            failureHttpStatus = status
            resumePositionMs = resume
            onFailed()
        }
    }

    private val track = Catalog.tracks.first { it.available }
    private val otherTrack = Catalog.tracks.first { it.available && it.id != track.id }
    private var recoveries = 0
    private var next: String? = healthyReplacement
    private var primaryUri = "https://a.googlevideo.com/v?c=IOS_MUSIC"
    private var recordedAttempts = mutableListOf<Int>()
    private val transport = FakeTransport()
    private val callbacks = mutableListOf<Pair<String, String>>()
    private val engine = CoroutineScope(Dispatchers.Unconfined).let { scope ->
        TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport) {
            primaryUri
        }.also { e ->
            e.recoveryDelayMs = { _, _, _ -> 0L }
            e.onCurrentUriLoaded = { t, uri -> callbacks += t.id to uri }
            e.recoverUri = { _, _, attempt ->
                recoveries++
                recordedAttempts += attempt
                next
            }
        }
    }

    @Test fun http403DuringSeekReloadsAtTheSeekTargetAndKeepsPlaying() {
        engine.playEntries(listOf(TrackEntry("e", track)))
        engine.seek(115_667L / 200_000f)
        transport.fail(403, 115_667L)
        assertEquals(listOf("https://a.googlevideo.com/v?c=IOS_MUSIC", healthyReplacement), transport.loads)
        assertEquals(115_667L, transport.seeks.last())
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
        assertTrue(transport.playing)
        // A second failure before stable playback uses the remaining budget (attempt 2), then fails.
        transport.fail(403, 115_667L)
        assertEquals(2, recoveries)
        assertEquals(
            listOf("https://a.googlevideo.com/v?c=IOS_MUSIC", healthyReplacement, healthyReplacement),
            transport.loads
        )
        transport.fail(403, 115_667L)
        assertEquals(2, recoveries)
        assertEquals(PlaybackPhase.Failed, engine.playback.value.phase)
    }

    @Test fun pausedStaysPausedAfterRecovery() {
        engine.playEntries(listOf(TrackEntry("e", track)))
        engine.toggle()
        transport.fail(410, 5_000L)
        assertEquals(PlaybackPhase.Paused, engine.playback.value.phase)
        assertFalse(transport.playing)
        assertEquals(5_000L, transport.seeks.last())
    }

    @Test fun recoverableStatusesExceptRangeSpecific400ReloadAtTheTarget() {
        for (status in listOf(0, 401, 403, 404, 410, 429, 500, 503)) {
            val t = FakeTransport()
            var calls = 0
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
                "https://a.googlevideo.com/v?c=IOS_MUSIC"
            }.also { engine ->
                engine.recoveryDelayMs = { _, _, _ -> 0L }
                engine.recoverUri = { _, _, _ -> calls++; healthyReplacement }
            }
            e.playEntries(listOf(TrackEntry("e", track)))
            t.fail(status, 7_000L)
            assertEquals("status $status", PlaybackPhase.Playing, e.playback.value.phase)
            assertEquals("status $status", 1, calls)
            assertEquals("status $status", 7_000L, t.seeks.last())
        }
    }

    @Test fun outputErrorsDoNotReResolveRemoteMediaAndDecoderFailuresRetryInPlace() {
        engine.playEntries(listOf(TrackEntry("e", track)))
        transport.failureStage = PlaybackFailureStage.Output
        transport.fail(0, 7_000L)
        assertEquals(0, recoveries)
        assertEquals(PlaybackPhase.Failed, engine.playback.value.phase)

        val t = FakeTransport()
        var decoderRecoveries = 0
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val decoderEngine = TransportPlaybackEngine(
            scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t
        ) { "https://a.googlevideo.com/v?c=IOS_MUSIC" }.also { e ->
            e.decoderRetryDelayMs = { 0L }
            e.recoveryDelayMs = { _, _, _ -> 0L }
            e.recoverUri = { _, _, _ -> decoderRecoveries++; healthyReplacement }
        }
        decoderEngine.playEntries(listOf(TrackEntry("e", track)))
        t.failureStage = PlaybackFailureStage.Decoder
        t.fail(0, 7_000L)
        assertEquals(0, decoderRecoveries)
        assertEquals(PlaybackPhase.Playing, decoderEngine.playback.value.phase)
        assertEquals(listOf("https://a.googlevideo.com/v?c=IOS_MUSIC", "https://a.googlevideo.com/v?c=IOS_MUSIC"), t.loads)
        assertEquals(7_000L, t.seeks.last())
        // Two in-place decoder replays, then the remote URL is not re-resolved.
        t.fail(0, 7_000L)
        assertEquals(PlaybackPhase.Playing, decoderEngine.playback.value.phase)
        t.fail(0, 7_000L)
        assertEquals(0, decoderRecoveries)
        assertEquals(PlaybackPhase.Failed, decoderEngine.playback.value.phase)
    }

    @Test fun missingLocalFileFallsBackToRemoteReplacement() {
        val t = FakeTransport()
        var calls = 0
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "file:///missing/${it.id}.wav"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> calls++; healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("e", track)))
        t.failureStage = PlaybackFailureStage.Unknown
        t.failureHttpStatus = 0
        t.fail(0, 5_000L)
        assertEquals(1, calls)
        assertEquals(healthyReplacement, t.loads.last())
        assertEquals(5_000L, t.seeks.last())
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)
    }

    @Test fun exhaustedFailureAdvancesToNextWhenQueueHasNext() {
        val t = FakeTransport()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://fixtures.invalid/${it.id}"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> null }
        }
        e.playEntries(listOf(TrackEntry("a", track), TrackEntry("b", otherTrack)))
        t.fail(403, 0L)
        assertEquals("b", e.playback.value.entryId)
        assertEquals(otherTrack.id, e.playback.value.track.id)
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)
        assertEquals(2, t.loads.size)
    }

    @Test fun nonRecoverableFailureAdvancesWhenQueueHasNext() {
        val t = FakeTransport()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://fixtures.invalid/${it.id}"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("a", track), TrackEntry("b", otherTrack)))
        t.failureStage = PlaybackFailureStage.Output
        t.failureHttpStatus = 0
        t.fail(0, 0L)
        assertEquals("b", e.playback.value.entryId)
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)
        assertEquals(2, t.loads.size)
    }

    @Test fun transientNetworkFailureRetriesInPlaceBeforeReResolving() {
        val t = FakeTransport()
        var networkRecoveries = 0
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://a.googlevideo.com/v?c=IOS_MUSIC"
        }.also { engine ->
            engine.networkRetryDelayMs = { 0L }
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> networkRecoveries++; healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("e", track)))
        t.failureStage = PlaybackFailureStage.Network
        t.failureHttpStatus = 0
        t.fail(0, 12_000L)
        assertEquals(0, networkRecoveries)
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)
        assertEquals(listOf("https://a.googlevideo.com/v?c=IOS_MUSIC", "https://a.googlevideo.com/v?c=IOS_MUSIC"), t.loads)
        assertEquals(12_000L, t.seeks.last())
        t.fail(0, 12_000L)
        t.fail(0, 12_000L)
        assertEquals(0, networkRecoveries)
        assertEquals(4, t.loads.size)
        // The fourth failure exhausts the in-place retries and only then re-resolves.
        t.fail(0, 12_000L)
        assertEquals(1, networkRecoveries)
        assertEquals(healthyReplacement, t.loads.last())
    }

    @Test fun seekToZeroWhileReplacementIsResolvingWinsOverOldTransportPosition() {
        val gate = CompletableDeferred<Unit>()
        engine.recoverUri = { _, _, _ -> gate.await(); healthyReplacement }
        engine.playEntries(listOf(TrackEntry("e", track)))
        transport.fail(403, 42_000L)
        engine.seek(0f)
        transport.positionMs = 42_000L
        engine.publishPosition()
        gate.complete(Unit)
        assertEquals(healthyReplacement, transport.loads.last())
        assertEquals(0L, transport.positionMs)
        assertTrue(transport.seeks.isEmpty())
    }

    @Test fun invalidResponse503HonorsLongRetryAfterWithoutRetrying() {
        engine.playEntries(listOf(TrackEntry("e", track)))
        transport.failureRetryAfterMs = 3_000L
        transport.fail(503, 500L)
        assertEquals(0, recoveries)
        assertEquals(PlaybackPhase.Failed, engine.playback.value.phase)
    }

    @Test fun persistentResolutionFailureStopsAfterTwoAppRecoveries() {
        next = null
        engine.playEntries(listOf(TrackEntry("e", track)))
        transport.fail(403, 0L)
        assertEquals(2, recoveries)
        assertEquals(listOf(1, 2), recordedAttempts)
        assertEquals(PlaybackPhase.Failed, engine.playback.value.phase)
        assertEquals(1, transport.loads.size)
    }

    @Test fun secondIndependentFailureAfterStablePlaybackGetsANewBudget() {
        engine.playEntries(listOf(TrackEntry("e", track)))
        transport.fail(403, 0L)
        assertEquals(1, recoveries)
        transport.positionMs = 1_500L
        engine.publishPosition()
        transport.fail(403, 5_000L)
        assertEquals(2, recoveries)
        assertEquals(listOf(1, 1), recordedAttempts)
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
    }

    @Test fun secondFailureBeforeStabilityUsesTheRemainingAttemptThenStillAllowsStabilityReneualLater() {
        engine.playEntries(listOf(TrackEntry("e", track)))
        transport.fail(403, 0L)
        transport.fail(403, 0L)
        assertEquals(2, recoveries)
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
        transport.positionMs = 2_000L
        engine.publishPosition()
        transport.fail(403, 0L)
        assertEquals(3, recoveries)
        assertEquals(listOf(1, 2, 1), recordedAttempts)
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
    }

    @Test fun newestSeekWinsWhileRecoveryIsResolving() {
        val gate = CompletableDeferred<Unit>()
        val t = FakeTransport()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://a.googlevideo.com/v?c=IOS_MUSIC"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> gate.await(); healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("e", track)))
        e.seek(15_000L / 200_000f)
        t.fail(403, 15_000L)
        e.seek(155_000L / 200_000f)
        e.seek(42_000L / 200_000f)
        gate.complete(Unit)
        assertEquals(healthyReplacement, t.loads.last())
        assertEquals(42_000L, t.seeks.last())
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)
    }

    @Test fun failureAfterTransportLosesPositionResumesFromLastKnownPosition() {
        val t = FakeTransport()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://a.googlevideo.com/v?c=IOS_MUSIC"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("e", track)))
        t.positionMs = 50_000L
        e.publishPosition()
        t.fail(403, 0L)
        assertEquals(50_000L, t.seeks.last())
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)
    }

    @Test fun explicitRetryUsesLastKnownPositionAfterFailedSeekTargetWasCleared() {
        val t = FakeTransport()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://a.googlevideo.com/v?c=IOS_MUSIC"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> null }
        }
        e.playEntries(listOf(TrackEntry("e", track)))
        t.positionMs = 50_000L
        e.publishPosition()
        t.fail(403, 0L)
        assertEquals(PlaybackPhase.Failed, e.playback.value.phase)
        e.toggle()
        assertEquals(50_000L, t.seeks.last())
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)
    }

    @Test fun pauseDuringRecoveryIsPreserved() {
        val gate = CompletableDeferred<Unit>()
        val t = FakeTransport()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://a.googlevideo.com/v?c=IOS_MUSIC"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> gate.await(); healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("e", track)))
        t.fail(403, 9_000L)
        e.toggle()
        gate.complete(Unit)
        assertEquals(9_000L, t.seeks.last())
        assertEquals(PlaybackPhase.Paused, e.playback.value.phase)
        assertFalse(t.playing)
    }

    @Test fun changingItemDuringAsyncRecoveryCannotLoadOrPublishForTheOldItem() {
        val gate = CompletableDeferred<Unit>()
        val t = FakeTransport()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val loaded = mutableListOf<Pair<String, String>>()
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) { track ->
            "https://a.googlevideo.com/v?c=IOS_MUSIC&track=${track.id}"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.onCurrentUriLoaded = { tr, uri -> loaded += tr.id to uri }
            engine.recoverUri = { _, _, _ -> gate.await(); healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("e0", track), TrackEntry("e1", otherTrack)))
        t.fail(403, 11_000L)
        e.next()
        gate.complete(Unit)
        assertEquals("e1", e.playback.value.entryId)
        assertTrue(t.loads.last().contains(otherTrack.id))
        assertFalse(loaded.any { it.first == track.id && it.second == healthyReplacement })
    }

    @Test fun changingQueueWithRepeatedEntryIdsDiscardsTheOldRecovery() {
        val gate = CompletableDeferred<Unit>()
        val t = FakeTransport()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) { track ->
            "https://a.googlevideo.com/v?c=IOS_MUSIC&track=${track.id}"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> gate.await(); healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("same", track)))
        t.fail(403, 3_000L)
        e.playEntries(listOf(TrackEntry("same", otherTrack)))
        gate.complete(Unit)
        assertEquals(otherTrack.id, e.playback.value.track.id)
        assertTrue(t.loads.last().contains(otherTrack.id))
        assertFalse(t.loads.any { it == healthyReplacement })
    }

    @Test fun newSelectionSeekUsesNewTrackDurationBeforeOldTransportIsReplaced() {
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val old = track.copy(seconds = 60)
        val next = otherTrack.copy(seconds = 240)
        transport.durationMs = 60_000L
        val player = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport) {
            if (it.id == next.id) gate.await()
            "https://fixtures.invalid/${it.id}"
        }
        player.playEntries(listOf(TrackEntry("a", old), TrackEntry("b", next)))
        player.next()
        player.seek(.50f)
        assertTrue(transport.seeks.isEmpty())
        transport.durationMs = 240_000L
        gate.complete(Unit)
        assertEquals(120_000L, transport.seeks.last())
    }

    @Test fun pauseAndResumeWhileNewSelectionResolvesDoesNotPlayOldTrackOrRestartResolution() {
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var newResolutions = 0
        val player = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport) {
            if (it.id == otherTrack.id) {
                newResolutions++
                gate.await()
            }
            "https://fixtures.invalid/${it.id}"
        }
        player.playEntries(listOf(TrackEntry("a", track), TrackEntry("b", otherTrack)))
        assertTrue(transport.playing)
        player.next()
        assertEquals("b", player.playback.value.entryId)
        assertFalse(transport.playing)

        player.toggle()
        assertEquals(PlaybackPhase.Paused, player.playback.value.phase)
        player.toggle()
        assertEquals(PlaybackPhase.Playing, player.playback.value.phase)
        assertFalse("A is still loaded, but B is selected", transport.playing)
        assertEquals(1, newResolutions)

        gate.complete(Unit)
        assertEquals(listOf("https://fixtures.invalid/${track.id}", "https://fixtures.invalid/${otherTrack.id}"), transport.loads)
        assertEquals(1, newResolutions)
        assertTrue(transport.playing)
    }

    @Test fun previousWhileNewSelectionResolvesDoesNotReadOldTrackPosition() {
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val player = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport) {
            if (it.id == otherTrack.id) gate.await()
            "https://fixtures.invalid/${it.id}"
        }
        player.playEntries(listOf(TrackEntry("a", track), TrackEntry("b", otherTrack)))
        transport.positionMs = 10_000L
        player.next()
        assertEquals("b", player.playback.value.entryId)

        player.previous()
        assertEquals("a", player.playback.value.entryId)
        assertEquals(0L, transport.positionMs)
        assertTrue(transport.playing)
        gate.complete(Unit)
        assertEquals(listOf("https://fixtures.invalid/${track.id}"), transport.loads)
    }

    @Test fun relativeSeekDuringSelectionOnlyUsesSelectedTrackCoordinates() {
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val a = track.copy(seconds = 60)
        val b = otherTrack.copy(seconds = 240)
        transport.durationMs = 60_000L
        val player = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport) {
            if (it.id == b.id) gate.await()
            "https://fixtures.invalid/${it.id}"
        }
        player.playEntries(listOf(TrackEntry("a", a), TrackEntry("b", b)))
        transport.positionMs = 30_000L
        player.next()
        val fraction = requireNotNull(player.relativeSeekFraction(12))
        assertEquals(.05f, fraction, .0001f)
        player.seek(fraction)
        transport.durationMs = 240_000L
        gate.complete(Unit)
        assertEquals(12_000L, transport.seeks.last())
    }

    @Test fun previousDecoderFailureDoesNotFailNewSelectionWhileItsResolutionIsPending() {
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val player = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport) {
            if (it.id == otherTrack.id) gate.await()
            "https://fixtures.invalid/${it.id}"
        }
        player.playEntries(listOf(TrackEntry("a", track), TrackEntry("b", otherTrack)))
        player.next()
        transport.failureOperationId = 1L
        transport.failureStage = PlaybackFailureStage.Decoder
        transport.onFailed()
        assertEquals("b", player.playback.value.entryId)
        assertEquals(PlaybackPhase.Playing, player.playback.value.phase)
        gate.complete(Unit)
        assertEquals(2, transport.loads.size)
        assertEquals(PlaybackPhase.Playing, player.playback.value.phase)
    }

    @Test fun staleFailureOperationIsIgnored() {
        engine.playEntries(listOf(TrackEntry("e", track)))
        val before = transport.loads.size
        transport.failureHttpStatus = 403
        transport.failureOperationId = 999L
        transport.onFailed()
        assertEquals(0, recoveries)
        assertEquals(before, transport.loads.size)
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
    }

    @Test fun networkRecoveryRequestUsesTheCentralEngineBudget() {
        engine.playEntries(listOf(TrackEntry("e", track)))
        transport.onRecoveryRequested?.invoke(0)
        assertEquals(1, recoveries)
        assertEquals(healthyReplacement, transport.loads.last())
    }

    @Test fun nonRecoverable400DoesNotEnterRecoveryButRange400Does() {
        engine.playEntries(listOf(TrackEntry("e", track)))
        transport.fail(400, 0L)
        assertEquals(0, recoveries)
        assertEquals(PlaybackPhase.Failed, engine.playback.value.phase)

        val t = FakeTransport()
        var calls = 0
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://a.googlevideo.com/v?c=IOS_MUSIC"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> calls++; healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("e", track)))
        t.failureWasRangeRequest = true
        t.fail(400, 6_000L)
        assertEquals(1, calls)
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)
    }

    @Test fun midTrack416RecoversBut416AtKnownDurationIsEndOfStream() {
        val t = FakeTransport()
        var calls = 0
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://a.googlevideo.com/v?c=IOS_MUSIC"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> calls++; healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("e", track)))
        t.fail(416, 100_000L)
        assertEquals(1, calls)
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)

        val endTransport = FakeTransport()
        val endScope = CoroutineScope(Dispatchers.Unconfined)
        val endEngine = TransportPlaybackEngine(endScope, SimulatedPlaybackEngine(endScope, Catalog, { 0L }, { false }), endTransport) {
            "https://a.googlevideo.com/v?c=IOS_MUSIC"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> error("must not recover EOF") }
        }
        endEngine.playEntries(listOf(TrackEntry("only", track)))
        endTransport.fail(416, 200_000L)
        assertEquals(PlaybackPhase.Ended, endEngine.playback.value.phase)
    }

    @Test fun longRetryAfterStopsImmediateRecovery() {
        val t = FakeTransport()
        var calls = 0
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://a.googlevideo.com/v?c=IOS_MUSIC"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> calls++; healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("e", track)))
        t.failureRetryAfterMs = 30_000L
        t.fail(429, 1_000L)
        assertEquals(0, calls)
        assertEquals(PlaybackPhase.Failed, e.playback.value.phase)
    }

    @Test fun explicitRetryFromFailedKeepsTargetAndRenewsBudget() {
        next = null
        engine.playEntries(listOf(TrackEntry("e", track)))
        engine.seek(77_000L / 200_000f)
        transport.fail(403, 77_000L)
        assertEquals(PlaybackPhase.Failed, engine.playback.value.phase)
        assertEquals(2, recoveries)
        primaryUri = healthyReplacement
        engine.toggle()
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
        assertEquals(2, recoveries)
        assertEquals(77_000L, transport.seeks.last())
    }

    @Test fun onUriRejectedIsReportedBeforeReplacement() {
        val reported = mutableListOf<String>()
        engine.onUriRejected = { _, uri -> reported += uri }
        engine.playEntries(listOf(TrackEntry("e", track)))
        transport.fail(403, 0L)
        assertEquals(listOf("https://a.googlevideo.com/v?c=IOS_MUSIC"), reported)
    }

    @Test fun cancellationDuringResolutionDoesNotSurfaceUnavailable() {
        val t = FakeTransport()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://a.googlevideo.com/v?c=IOS_MUSIC"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> throw kotlinx.coroutines.CancellationException("cancelled") }
        }
        e.playEntries(listOf(TrackEntry("e", track)))
        t.fail(403, 4_000L)
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)
        assertEquals(1, t.loads.size)
    }

    private val v1 = YtmVideoStreams("https://a.googlevideo.com/v?c=VISIONOS", "https://a.googlevideo.com/a?c=VISIONOS")
    private val v2 = YtmVideoStreams("https://b.googlevideo.com/v?c=ANDROID_VR", "https://b.googlevideo.com/a?c=ANDROID_VR")
    private var videoRecoveries = 0
    private var fallbacks = 0

    private fun startVideo(fresh: YtmVideoStreams?) {
        engine.recoverVideo = { _, _ -> videoRecoveries++; fresh }
        engine.onVideoFallback = { fallbacks++ }
        engine.playEntries(listOf(TrackEntry("e", track)))
        transport.videoStreams = v1
    }

    @Test fun videoModeRecoversOnceKeepingPositionAndPlayState() {
        val operations = mutableListOf<Pair<String, Long>>()
        engine.onCurrentAudioOperation = { _, uri, op -> operations += uri to op }
        startVideo(v2)
        transport.fail(403, 42_000L)
        assertEquals(listOf(Triple(v2, 42_000L, true)), transport.videoLoads)
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
        // The retry failing falls back to the audio of the video streams at the same position.
        transport.fail(403, 43_000L)
        assertEquals(1, videoRecoveries)
        assertEquals("https://b.googlevideo.com/a?c=ANDROID_VR", transport.loads.last())
        assertEquals(43_000L, transport.seeks.last())
        assertEquals(1, fallbacks)
        assertEquals(transport.loads.last(), operations.last().first)
        assertTrue(operations.last().second > operations.first().second)
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
    }

    @Test fun videoModePausedStaysPausedAndOtherErrorsAreNotRecovered() {
        startVideo(v2)
        engine.toggle()
        transport.fail(410, 7_000L)
        assertEquals(false, transport.videoLoads.single().third)
        assertEquals(PlaybackPhase.Paused, engine.playback.value.phase)
        transport.videoStreams = v1
        engine.toggle()
        transport.fail(500, 0L)
        assertEquals(1, videoRecoveries)
    }

    @Test fun videoModeFallsBackToUnavailableWithoutAnyAudioUrl() {
        val muxed = YtmVideoStreams("https://a.googlevideo.com/v?c=VISIONOS", null)
        engine.recoverVideo = { _, _ -> null }
        engine.playEntries(listOf(TrackEntry("e", track)))
        transport.videoStreams = muxed
        transport.fail(403, 9_000L)
        assertEquals(9_000L, transport.seeks.last())
        assertEquals(1, transport.loads.count { it == "https://a.googlevideo.com/v?c=IOS_MUSIC" } - 1)
    }

    private fun shelf(title: String, id: String?) = RemoteHomeShelf(title, items = emptyList(), browseId = id)

    @Test fun homeShelfMatchesByBrowseIdBeforeKeywords() {
        val shelves = listOf(shelf("Neue Releases", null), shelf("Neue Alben", "FEmusic_new_releases_albums"), shelf("Clips", "FEmusic_new_releases_videos"))
        assertEquals("Neue Alben", findHomeShelf(shelves, HomeShelfIds.releases, listOf("release"))?.title)
        assertEquals("Clips", findHomeShelf(shelves, HomeShelfIds.videos, listOf("video"))?.title)
        assertEquals(null, findHomeShelf(shelves, emptySet(), listOf("comunidade")))
    }

    /**
     * A source that gives up is a failure whether or not the queue has somewhere to go.
     *
     * With a next entry the engine moves on instead of stopping, and the advance it makes is the one
     * a track heard to the end makes: `advancedAutomatically` is true in both. The event therefore
     * recorded a failure at 90 % as `COMPLETED`, while the same failure on the last entry was
     * recorded as `SOURCE_ERROR`. The advance now says what caused it.
     */
    @Test fun aSourceThatGivesUpAndAdvancesIsNotACompletion() {
        val t = FakeTransport()
        var calls = 0
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), t) {
            "https://a.googlevideo.com/v?c=IOS_MUSIC"
        }.also { engine ->
            engine.recoveryDelayMs = { _, _, _ -> 0L }
            engine.recoverUri = { _, _, _ -> calls++; healthyReplacement }
        }
        e.playEntries(listOf(TrackEntry("e", track), TrackEntry("f", otherTrack)))
        // The bounded recoveries run out with a next entry in the queue.
        repeat(3) { t.fail(403, 10_000L) }
        assertEquals(2, calls)
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)
        assertEquals("f", e.playback.value.entryId)
        assertTrue("o avanço veio de uma falha", e.playback.value.previousEntryFailed)
        assertEquals(
            "uma falha que avança não é conclusão",
            PlayEndReason.SOURCE_ERROR,
            endReasonFor(e.playback.value, .92f, null)
        )
        // A transition the listener asks for says nothing about a failure that came before it.
        e.next()
        assertFalse("o marcador não sobrevive à transição seguinte", e.playback.value.previousEntryFailed)
        assertEquals(PlayEndReason.COMPLETED, endReasonFor(e.playback.value.toPlaying(), .92f, null))
    }

    private fun Playback.toPlaying() = copy(phase = PlaybackPhase.Playing, advancedAutomatically = true)
}
