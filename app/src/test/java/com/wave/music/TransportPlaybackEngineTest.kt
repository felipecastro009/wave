package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportPlaybackEngineTest {
    private class FakeTransport : AudioTransport {
        override var onEnded: () -> Unit = {}
        override var onFailed: () -> Unit = {}
        override var onPlayingChanged: (Boolean) -> Unit = {}
        override var onAudibleChanged: (Boolean) -> Unit = {}
        var audibleNow = true
        override val audible get() = audibleNow
        override var positionMs = 0L
        override var durationMs = 10_000L
        var playing = false
        var gain = 1f
        val loads = mutableListOf<String>()
        override var onUpcomingTrackStarted: ((Long) -> Unit)? = null
        val upcoming = mutableListOf<Triple<String, Track?, Long>>()
        var clearUpcomingCalls = 0
        override fun setUpcoming(uri: String, track: Track?, operationId: Long) {
            upcoming.removeAll { it.third != operationId }
            upcoming += Triple(uri, track, operationId)
        }
        override fun clearUpcoming() { clearUpcomingCalls++; upcoming.clear() }
        fun startUpcoming() {
            val item = upcoming.removeAt(0)
            onUpcomingTrackStarted?.invoke(item.third)
        }
        override fun load(uri: String) { loads += uri; positionMs = 0 }
        override fun play() { playing = true }
        override fun pause() { playing = false }
        override fun seekTo(ms: Long) { positionMs = ms }
        override fun setVolume(volume: Float) { gain = volume }
        override fun release() = Unit
        fun finish() { positionMs = durationMs; playing = false; onEnded() }
    }

    private val transport = FakeTransport()
    private val queue = SimulatedPlaybackEngine(CoroutineScope(Dispatchers.Unconfined), Catalog, { 0L }, { false })
    private val tracks = Catalog.tracks.filter { it.available }.take(2)
    private val engine = CoroutineScope(Dispatchers.Unconfined).let { scope ->
        TransportPlaybackEngine(scope, queue, transport) { "file:/audio/${it.id}" }
    }

    @Test fun playPauseSeekAndNextDriveTheTransport() {
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("e$index", track) })
        assertEquals(listOf("file:/audio/${tracks[0].id}"), transport.loads)
        assertTrue(transport.playing)
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)

        engine.toggle()
        assertEquals(PlaybackPhase.Paused, engine.playback.value.phase)
        assertEquals(false, transport.playing)

        engine.seek(.5f)
        assertEquals(5_000L, transport.positionMs)
        assertEquals(.5f, engine.progress.value, .001f)

        engine.toggle()
        engine.next()
        assertEquals("e1", engine.playback.value.entryId)
        assertEquals("file:/audio/${tracks[1].id}", transport.loads.last())
        assertTrue(transport.playing)
        assertEquals(0f, engine.progress.value, .001f)
    }

    @Test fun aStartAsksTheTransportWhetherSoundIsComingOut() {
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("e$index", track) })
        // The output went silent without the engine being told: a reset rebuilt the state, or a
        // watchdog takeover cleared the "preparing" flag. A new load must ask the player rather than
        // inherit an answer about a load that no longer exists.
        transport.audibleNow = false
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("f$index", track) })
        assertTrue("a intenção continua", engine.playback.value.playing)
        assertEquals("o motor perguntou ao transporte", false, engine.playback.value.audible)

        transport.audibleNow = true
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("g$index", track) })
        assertTrue("o áudio voltou", engine.playback.value.audible)
    }

    @Test fun aQueueCommandThatSelectedNothingDoesNotRestartTheTrack() {
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("e$index", track) })
        engine.seek(.5f)
        val position = transport.positionMs
        val loads = transport.loads.size

        // The id is not in the queue: the engine refuses it. Restarting anyway rewound the track that
        // was playing to the beginning, and a source that no longer resolves would fail it inside the
        // call, closing the entry with the reason the caller had just stamped.
        engine.playQueued("nao-existe")

        assertEquals("nada foi recarregado", loads, transport.loads.size)
        assertEquals("a posição não voltou ao começo", position, transport.positionMs)
        assertEquals("o progresso não foi zerado", .5f, engine.progress.value, .001f)
        assertEquals("a mesma entrada continua tocando", "e0", engine.playback.value.entryId)
    }

    @Test fun aNewSelectionIsNeverSeenWithTheFractionOfTheTrackBeforeIt() = runBlocking {
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("e$index", track) })
        engine.seek(.5f)
        assertEquals(.5f, engine.progress.value, .001f)

        // Everything downstream reads the two states together: the podcast progress, the resume
        // checkpoint and the listening recorder. Installing a new selection while the fraction still
        // belongs to the track before it pairs the new entry with half a track it never played — and
        // the collector resumes inside the install, on the caller's thread, because the queue write
        // is what wakes it.
        val seen = mutableListOf<Pair<String?, Float>>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            combine(engine.playback, engine.progress) { state, fraction -> state.entryId to fraction }
                .collect { seen += it }
        }
        try {
            engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("f$index", track) })
        } finally {
            collector.cancel()
        }

        assertTrue("a nova fila chegou a ser observada", seen.any { it.first == "f0" })
        assertEquals(
            "nenhuma leitura pareou a entrada nova com a fração da anterior",
            emptyList<Pair<String?, Float>>(),
            seen.filter { (entry, fraction) -> entry?.startsWith("f") == true && fraction > 0f }
        )
    }

    @Test fun aRefusedCommandDoesNotTouchTheFractionAtAll() = runBlocking {
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("e$index", track) })
        engine.seek(.5f)
        val seen = mutableListOf<Float>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            engine.progress.collect { seen += it }
        }
        try {
            engine.playQueued("nao-existe")
            engine.play(emptyList())
            engine.playEntries(emptyList())
        } finally {
            collector.cancel()
        }
        // Not even zero: the checkpoint collector saves on the five-second tick, and a fraction that
        // is written and then put back is still a save made at the wrong position.
        assertEquals("a fração não foi escrita nenhuma vez", listOf(.5f), seen)
        assertEquals(.5f, engine.progress.value, .001f)
    }

    @Test fun aSelectionIsPublishedWithNothingLeftOwingToTheTrackBeforeIt() = runBlocking {
        engine.play(listOf(tracks[0]))
        // A seek leaves a target owed to the entry, and the next queue reuses the same id.
        engine.seek(.7f)
        assertEquals("play:0", engine.playback.value.entryId)
        assertEquals(7_000L, engine.unresolvedCheckpointPosition("play:0"))

        val observed = mutableListOf<Pair<String, Long?>>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            engine.playback.collect { state -> observed += state.track.id to engine.unresolvedCheckpointPosition(state.entryId) }
        }
        try {
            engine.play(listOf(tracks[1]))
        } finally {
            collector.cancel()
        }
        // Read while the new queue is being published — which is where the checkpoint collector
        // resumes — nothing may still belong to the track that was replaced.
        assertEquals(
            "nada ficou devendo à faixa anterior",
            null,
            observed.first { it.first == tracks[1].id }.second
        )
    }

    @Test fun anAutomaticAdvanceIsNeverSeenWithTheFractionOfTheTrackBeforeIt() = runBlocking {
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("e$index", track) })
        // Heard almost to the end: that is the fraction the track leaves behind.
        engine.seek(.95f)
        val seen = mutableListOf<Pair<String?, Float>>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            combine(engine.playback, engine.progress) { state, fraction -> state.entryId to fraction }
                .collect { seen += it }
        }
        try {
            transport.finish()
        } finally {
            collector.cancel()
        }
        // The same pairing as the manual selection, on the door nobody asks for: the track that
        // ended was at 100 %, and the entry that replaces it was published carrying that fraction.
        assertEquals(
            "a entrada nova não é lida com a fração da que terminou",
            emptyList<Pair<String?, Float>>(),
            seen.filter { (entry, fraction) -> entry == "e1" && fraction > 0f }
        )
    }

    @Test fun aStalledStreamKeepsTheIntentAndStopsBeingHeard() {
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("e$index", track) })
        assertTrue(engine.playback.value.isAudible)

        // The stream stalls with the buffer empty. The phase follows the listener's intent and stays
        // at playing — that is what the controls need — and the transport is the only one that knows
        // the seconds passing are silence.
        transport.onAudibleChanged(false)
        assertTrue("a intenção continua", engine.playback.value.playing)
        assertEquals(false, engine.playback.value.isAudible)

        transport.onAudibleChanged(true)
        assertTrue("o áudio voltou", engine.playback.value.isAudible)
    }

    @Test fun externalPauseAndResumeSyncPlaybackPhase() {
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("e$index", track) })
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)

        transport.playing = false
        transport.onPlayingChanged(false)
        assertEquals(PlaybackPhase.Paused, engine.playback.value.phase)

        transport.playing = true
        transport.onPlayingChanged(true)
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
    }

    @Test fun routeInterruptionCallbackKeepsLocalSelectionAndPositionUntilExplicitResume() {
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("e$index", track) })
        engine.seek(.35f)
        transport.playing = false
        // This is the player's notification boundary, not an Android route or device change.
        transport.onPlayingChanged(false)
        assertEquals(PlaybackPhase.Paused, engine.playback.value.phase)
        assertEquals("e0", engine.playback.value.entryId)
        assertEquals(3_500L, transport.positionMs)
        assertEquals(1, transport.loads.size)
        engine.seek(.60f)
        assertEquals(false, transport.playing)
        assertEquals(6_000L, transport.positionMs)
        engine.toggle()
        assertTrue(transport.playing)
        assertEquals("e0", engine.playback.value.entryId)
        assertEquals(6_000L, transport.positionMs)
        assertEquals(1, transport.loads.size)
    }

    @Test fun endOfLastTrackEndsAndToggleRestarts() {
        engine.playEntries(listOf(TrackEntry("only", tracks[0])))
        transport.finish()
        assertEquals(PlaybackPhase.Ended, engine.playback.value.phase)
        assertEquals(1f, engine.progress.value, .001f)

        engine.toggle()
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
        assertEquals(0L, transport.positionMs)
        assertTrue(transport.playing)
        assertEquals(1, transport.loads.size)
    }

    @Test fun endOfTrackAdvancesToTheNextEntry() {
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("e$index", track) })
        transport.finish()
        assertEquals("e1", engine.playback.value.entryId)
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
        assertEquals(2, transport.loads.size)
    }

    @Test fun autoplayRetriesAnEmptyQueueAndPlaysTheRecommendationOnCompletion() = runBlocking {
        val seed = tracks[0].copy(id = YTM_PREFIX + "seed")
        val suggestion = tracks[1].copy(id = YTM_PREFIX + "suggestion")
        val duplicateSeed = seed.copy(id = YTM_PREFIX + "other-upload")
        var seedRequests = 0
        val autoplay = launch {
            engine.keepAutoplayFilled(MutableStateFlow(false)) { trackId ->
                if (trackId != seed.id) emptyList()
                else if (++seedRequests == 1) listOf(duplicateSeed)
                else listOf(suggestion, suggestion)
            }
        }
        try {
            engine.play(listOf(seed))
            val filled = withTimeout(5_000) { engine.playback.first { it.queue.size > 1 } }
            assertEquals(2, seedRequests)
            assertEquals(listOf(seed, suggestion), filled.queue)
            assertEquals(seed, filled.track)

            transport.finish()
            assertEquals(suggestion, engine.playback.value.track)
            assertEquals("file:/audio/${suggestion.id}", transport.loads.last())
            assertTrue(transport.playing)
        } finally {
            autoplay.cancel()
        }
    }

    @Test fun radioSuggestionsKeepDifferentVersionsAndExistingManualEntries() {
        val studio = tracks[0].copy(title = "Canção", seconds = 240)
        val duplicate = studio.copy(id = "duplicate", title = "Cancao (From Somewhere)", seconds = 280)
        val live = studio.copy(id = "live", title = "Canção - Ao Vivo", record = studio.record.copy(name = "Ao Vivo"), artists = listOf("FHOP Music", "Caio Freitas"))
        val duplicateLive = live.copy(id = "live-upload", title = "Canção (Ao Vivo)", seconds = 400, artists = listOf("Caio Freitas e FHOP Music"))
        val acoustic = studio.copy(id = "acoustic", title = "Canção (Acústico)")
        val manual = listOf(studio, duplicate)
        engine.play(manual)
        val additions = listOf(studio, duplicate, live, duplicateLive, acoustic)
            .uniqueSuggestions(existing = engine.playback.value.queue)
        additions.forEach(engine::enqueue)
        assertEquals(listOf(live, acoustic), additions)
        assertEquals(manual + listOf(live, acoustic), engine.playback.value.queue)
    }

    @Test fun radioSuggestionsIgnoreARepeatedArtistCreditInAnUploadTitle() {
        val studio = tracks[0].copy(title = "Maravilhado", artists = listOf("Nívea Soares"))
        val live = studio.copy(id = "live", title = "Maravilhado (Ao Vivo)", seconds = 455)
        val alternateUpload = live.copy(id = "upload", title = "MARAVILHADO - NÍVEA SOARES | AO VIVO", seconds = 458)
        assertEquals(listOf(studio, live), listOf(studio, live, alternateUpload).uniqueSuggestions())
    }

    @Test fun newQueueWithRepeatedEntryIdLoadsTheNewTrack() {
        engine.play(listOf(tracks[0]))
        engine.play(listOf(tracks[1]))
        assertEquals("file:/audio/${tracks[1].id}", transport.loads.last())
        assertEquals(2, transport.loads.size)
    }

    @Test fun anExplicitRetryOnAFailedTrackAsksForFreshVerdicts() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var retries = 0
        val silent = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport) { null }
        silent.onExplicitRetry = { retries++ }
        silent.playEntries(listOf(TrackEntry("only", tracks[0])))
        assertEquals(PlaybackPhase.Failed, silent.playback.value.phase)
        silent.toggle()
        assertEquals(1, retries)
    }

    @Test fun missingAudioFailsWithoutPlaying() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val silent = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }), transport) { null }
        silent.playEntries(listOf(TrackEntry("only", tracks[0])))
        assertEquals(PlaybackPhase.Failed, silent.playback.value.phase)
        assertEquals(false, transport.playing)
    }

    @Test fun fadeInCompletesWithoutTheForegroundClock() = runBlocking {
        var fakeNow = 0L
        engine.fadeClock = { fakeNow += 100; fakeNow }
        engine.crossfadeSeconds = 1
        engine.playEntries(tracks.mapIndexed { index, track -> TrackEntry("e$index", track) })
        transport.finish()
        engine.foreground(false)
        withTimeout(2_000) {
            while (transport.gain < 0.999f) delay(16)
        }
        assertEquals(1f, transport.gain, .001f)
    }

    @Test fun fadeInDurationAndGainRespectTheCrossfadeWindow() {
        assertEquals(500L, fadeInDurationMs(1))
        assertEquals(1_800L, fadeInDurationMs(6))
        assertEquals(1f, fadeInGain(900, 500), .001f)
        assertTrue(fadeInGain(900, 1_800) in 0.15f..0.999f)
        assertEquals(1f, fadeInGain(1_800, 1_800), .001f)
    }

    @Test fun restoredFractionOnlyAppliesToTheRestoredEntry() {
        engine.restorePaused(listOf(tracks[0], tracks[1]), index = 1, fraction = 0.5f)
        engine.toggle()
        assertEquals((tracks[1].seconds.coerceAtLeast(1) * 500L), transport.positionMs)
    }

    @Test fun choosingAnotherTrackDoesNotInheritARestoredFraction() {
        engine.restorePaused(listOf(tracks[0], tracks[1]), index = 1, fraction = 0.5f)
        engine.playEntries(listOf(TrackEntry("next", tracks[1])))
        assertEquals(0L, transport.positionMs)
        assertEquals(0f, engine.progress.value, .001f)
    }

    @Test fun secondOccurrenceOfRestoredTrackStartsAtZero() {
        engine.restorePaused(listOf(tracks[0], tracks[0]), index = 0, fraction = 0.5f)
        engine.playQueued("restore:1")
        assertEquals(0L, transport.positionMs)
        assertEquals(0f, engine.progress.value, .001f)
    }

    @Test fun prefetchedNextTrackIsQueuedNativelyAndAdoptedWithoutReload() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val t = FakeTransport()
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }, startEmpty = true), t) {
            "file:/audio/${it.id}"
        }.also { engine ->
            engine.prefetchUriFor = { "file:/audio/prefetched-${it.id}" }
        }
        e.playEntries(listOf(TrackEntry("e0", tracks[0]), TrackEntry("e1", tracks[1])))
        assertEquals(1, t.loads.size)
        withTimeout(2_500) {
            while (t.upcoming.isEmpty()) delay(20)
        }
        val queued = t.upcoming.single()
        assertEquals("file:/audio/prefetched-${tracks[1].id}", queued.first)
        assertEquals(tracks[1].id, queued.second?.id)
        t.startUpcoming()
        assertEquals("e1", e.playback.value.entryId)
        assertEquals(PlaybackPhase.Playing, e.playback.value.phase)
        assertEquals(0f, e.progress.value, .001f)
        // Gapless: the transport already had the next MediaItem, so no extra load() happened.
        assertEquals(1, t.loads.size)
    }

    @Test fun queueMutationClearsTheNativeUpcomingItem() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val t = FakeTransport()
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }, startEmpty = true), t) {
            "file:/audio/${it.id}"
        }.also { engine -> engine.prefetchUriFor = { "file:/audio/prefetched-${it.id}" } }
        e.playEntries(listOf(TrackEntry("e0", tracks[0]), TrackEntry("e1", tracks[1])))
        withTimeout(2_500) {
            while (t.upcoming.isEmpty()) delay(20)
        }
        e.clearUpcoming()
        assertTrue(t.upcoming.isEmpty())
        assertTrue(t.clearUpcomingCalls >= 1)
    }

    @Test fun restorePausedRestoresStateAndLoadsOnToggle() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val engine = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }, startEmpty = true), transport) {
            "file:/audio/${it.id}"
        }
        engine.restorePaused(listOf(tracks[0], tracks[1]), index = 1, fraction = 0.5f)
        assertEquals(PlaybackPhase.Paused, engine.playback.value.phase)
        assertEquals(tracks[1].id, engine.playback.value.track.id)
        assertEquals(0.5f, engine.progress.value, 0.01f)
        assertEquals(0, transport.loads.size)

        engine.toggle()
        assertEquals(PlaybackPhase.Playing, engine.playback.value.phase)
        assertEquals(1, transport.loads.size)
        assertEquals("file:/audio/${tracks[1].id}", transport.loads.single())
    }

    @Test fun aRecoveryNoticeDoesNotSurviveTheSelectionThatReplacedIt() {
        engine.playEntries(listOf(TrackEntry("e0", tracks[0])))
        // The stream of the track that is playing has been recovering long enough to say so.
        queue.setReconnecting(true)
        engine.playEntries(listOf(TrackEntry("e1", tracks[1])))
        // The preparation clears the notice. Publishing the selection from a snapshot taken before
        // it put the flag back, and the track played its whole length under "Reconectando…".
        assertFalse("o aviso da recuperação não volta na seleção nova", engine.playback.value.reconnecting)
    }

    @Test fun aSelectionIsPreparedWhileTheQueueItReplacesIsStillTheVisibleOne() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val simulated = SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }, startEmpty = true)
        val ordersDuringPreparation = mutableListOf<List<String>>()
        simulated.onSelectionAccepted = { ordersDuringPreparation += simulated.orderForCheckpoint() }
        simulated.playEntries(listOf(TrackEntry("a", tracks[0]), TrackEntry("b", tracks[1])))
        simulated.playEntries(listOf(TrackEntry("c", tracks[1])))
        // What the preparation reads is still what the listener is looking at: the order written
        // before it paired the ids of the new queue with the entry still visible.
        assertEquals(listOf("a", "b"), ordersDuringPreparation.last())
    }

    /**
     * What a command publishes, as the checkpoint collector reads it.
     *
     * The three fields are the ones `savePlaybackSnapshot` writes: the entry, the fraction and the
     * exact position the entry still owes. The last one is not keyed by entry —
     * `unresolvedCheckpointPosition` answers with whatever the engine is seeking — so a publication
     * made before the seek target is cleared saves the position of the track that is leaving under
     * the entry that is arriving.
     */
    private class Observed {
        val seen = mutableListOf<Triple<String?, Float, Long?>>()
        private var collector: kotlinx.coroutines.Job? = null

        fun watch(engine: TransportPlaybackEngine) {
            collector = CoroutineScope(Dispatchers.Unconfined).launch {
                combine(engine.playback, engine.progress) { state, fraction ->
                    Triple(state.entryId, fraction, engine.unresolvedCheckpointPosition(state.entryId))
                }.collect { seen += it }
            }
            // Reading on subscribing is the state that already is; only what the command publishes
            // can carry what the track that is leaving still owed.
            seen.clear()
        }

        fun stop() = collector?.cancel()

        fun owedBy(entry: String?) = seen.filter { (id, fraction, owed) ->
            id == entry && (fraction > 0f || owed != null)
        }
    }

    @Test fun theTrackThatIsLeavingIsNotSeenAtItsOldPositionWhenAnotherIsSelected() = runBlocking {
        engine.playEntries(listOf(TrackEntry("e0", tracks[0])))
        engine.seek(.5f)
        // The recovery notice is what publishes while the selection is being prepared. Without it
        // the preparation writes nothing before the new entry, and the order would not be visible.
        queue.setReconnecting(true)
        val observed = Observed().also { it.watch(engine) }
        try {
            engine.playEntries(listOf(TrackEntry("e1", tracks[1])))
        } finally {
            observed.stop()
        }
        assertEquals(
            "a faixa que sai não é vista na posição antiga",
            emptyList<Triple<String?, Float, Long?>>(), observed.owedBy("e0")
        )
    }

    @Test fun theTrackThatIsLeavingIsNotSeenAtItsOldPositionWhenTheNextIsAsked() = runBlocking {
        engine.playEntries(listOf(TrackEntry("e0", tracks[0]), TrackEntry("e1", tracks[1])))
        engine.seek(.7f)
        queue.setReconnecting(true)
        val observed = Observed().also { it.watch(engine) }
        try {
            engine.next()
        } finally {
            observed.stop()
        }
        assertEquals(
            "a faixa que sai não é vista na posição antiga",
            emptyList<Triple<String?, Float, Long?>>(), observed.owedBy("e0")
        )
    }

    @Test fun theTrackThatIsLeavingIsNotSeenAtItsOldPositionWhenThePreviousIsAsked() = runBlocking {
        engine.playEntries(listOf(TrackEntry("e0", tracks[0]), TrackEntry("e1", tracks[1])))
        engine.next()
        engine.seek(.7f)
        queue.setReconnecting(true)
        val observed = Observed().also { it.watch(engine) }
        try {
            engine.previous()
        } finally {
            observed.stop()
        }
        assertEquals(
            "a faixa que sai não é vista na posição antiga",
            emptyList<Triple<String?, Float, Long?>>(), observed.owedBy("e1")
        )
    }

    @Test fun theLastTrackOfAQueueThatStopsIsNotSeenAtTheStart() = runBlocking {
        engine.playEntries(listOf(TrackEntry("e0", tracks[0])))
        engine.seek(.95f)
        val seen = mutableListOf<Pair<String?, Float>>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            combine(engine.playback, engine.progress) { state, fraction -> state.entryId to fraction }
                .collect { seen += it }
        }
        try {
            transport.finish()
        } finally {
            collector.cancel()
        }
        // Nothing replaces the last entry: clearing the fraction there published a position the
        // listener never reached, on the way to the ended state right after.
        assertEquals(
            "a última faixa não volta ao começo para terminar",
            emptyList<Pair<String?, Float>>(),
            seen.filter { (entry, fraction) -> entry == "e0" && fraction == 0f }
        )
        assertEquals(1f, engine.progress.value, .001f)
    }

    @Test fun aRestoredPauseIsNotPublishedWithTheFractionOfTheEntryBeforeIt() = runBlocking {
        engine.playEntries(listOf(TrackEntry("e0", tracks[0])))
        engine.seek(.7f)
        val observed = Observed().also { it.watch(engine) }
        try {
            engine.restorePaused(listOf(tracks[0], tracks[1]), 1, .5f)
        } finally {
            observed.stop()
        }
        // The fraction is written for the entry that is arriving; published after the queue installs
        // it, the restored entry was read carrying the fraction of the one that was there.
        assertEquals(
            "a retomada não nasce com a fração da entrada anterior",
            emptyList<Triple<String?, Float, Long?>>(),
            observed.seen.filter { (entry, fraction, _) -> entry == "restore:1" && fraction > .6f }
        )
    }

    @Test fun aSeekWithoutATargetDoesNotLeaveTheTargetOfThePreviousOneOwed() {
        val unknownDuration = tracks[0].copy(seconds = 0)
        engine.playEntries(listOf(TrackEntry("e0", unknownDuration), TrackEntry("e1", tracks[1])))
        engine.seek(.5f)
        assertEquals("a primeira busca tem alvo", 5_000L, engine.unresolvedCheckpointPosition("e0"))
        // The transport is still short of the target, so nothing has cleared it, and the duration
        // is gone: the second seek cannot compute a target. Without it the previous one stayed.
        transport.positionMs = 100L
        transport.durationMs = 0L
        engine.seek(.2f)
        assertNull(
            "a busca sem alvo não deixa o alvo anterior pendente",
            engine.unresolvedCheckpointPosition("e0")
        )
    }

    @Test fun theEndOfStreamHookIsNotToldAboutTheSeekOfTheTrackThatEnded() = runBlocking {
        engine.playEntries(listOf(TrackEntry("e0", tracks[0]), TrackEntry("e1", tracks[1])))
        engine.seek(.5f)
        val owedWhenAnnounced = mutableListOf<Long?>()
        engine.onAudioSelectionChanged = {
            owedWhenAnnounced += engine.unresolvedCheckpointPosition(engine.playback.value.entryId)
        }
        transport.finish()
        assertTrue("o gancho foi chamado", owedWhenAnnounced.isNotEmpty())
        // Called at the top, the hook announced the end of a track that was still seeking it.
        assertEquals("nenhum anúncio carrega busca pendente", emptyList<Long?>(), owedWhenAnnounced.filterNotNull())
    }

    @Test fun theHookIsNotToldAboutARestoreThatBelongsToTheEntryItReplaces() {
        // A session restored paused at 22:00 owes that position; the selection that replaces it
        // must not be announced carrying it.
        engine.restoreCheckpoint(
            listOf(TrackEntry("e0", tracks[0]), TrackEntry("e1", tracks[1])), "e0", .5f, 22_000L,
            RepeatMode.Off, false, listOf("e0", "e1")
        )
        val owedWhenAnnounced = mutableListOf<Long?>()
        engine.onAudioSelectionChanged = {
            owedWhenAnnounced += engine.unresolvedCheckpointPosition(engine.playback.value.entryId)
        }
        engine.playEntries(listOf(TrackEntry("e1", tracks[1])))
        assertEquals("o gancho não anuncia a dívida da entrada que sai", listOf<Long?>(null), owedWhenAnnounced)
    }

    @Test fun aSecondSeekDoesNotPublishTheFractionWithThePositionOfTheFirst() = runBlocking {
        engine.playEntries(listOf(TrackEntry("e0", tracks[0])))
        engine.seek(.2f)
        val observed = Observed().also { it.watch(engine) }
        try {
            engine.seek(.5f)
        } finally {
            observed.stop()
        }
        // The fraction and the target are published together; written in the other order, the file
        // kept half the track with the position of the first seek, and the resume went there.
        assertEquals(
            "a fração publicada carrega o alvo dela",
            emptyList<Triple<String?, Float, Long?>>(),
            observed.seen.filter { (_, fraction, owed) -> fraction == .5f && owed != null && owed != 5_000L }
        )
    }

    @Test fun theHookThatAnnouncesASelectionRunsAfterTheStateItAnnouncesIsClean() {
        engine.playEntries(listOf(TrackEntry("e0", tracks[0])))
        engine.seek(.7f)
        val owedWhenAnnounced = mutableListOf<Long?>()
        engine.onAudioSelectionChanged = {
            owedWhenAnnounced += engine.unresolvedCheckpointPosition(engine.playback.value.entryId)
        }
        engine.playEntries(listOf(TrackEntry("e1", tracks[1])))
        // Called before the seek target was cleared, the hook announced a selection whose own
        // checkpoint still pointed at where the previous track was going.
        assertEquals("o gancho anuncia uma seleção sem dívida", listOf<Long?>(null), owedWhenAnnounced)
    }

    @Test fun theGaplessAdvanceLeavesNothingOwedToTheEntryThatEnded() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val t = FakeTransport()
        val e = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }, startEmpty = true), t) {
            "file:/audio/${it.id}"
        }.also { engine -> engine.prefetchUriFor = { "file:/audio/prefetched-${it.id}" } }
        e.playEntries(listOf(TrackEntry("e0", tracks[0]), TrackEntry("e1", tracks[1])))
        withTimeout(2_500) {
            while (t.upcoming.isEmpty()) delay(20)
        }
        e.seek(.95f)
        val observed = Observed().also { it.watch(e) }
        try {
            t.startUpcoming()
        } finally {
            observed.stop()
        }
        // The transport already had the next item: the entry that arrives comes from the player,
        // not from a command, and it used to arrive carrying the seek of the entry that ended.
        assertEquals(
            "a entrada nova não herda a busca da que terminou",
            emptyList<Triple<String?, Float, Long?>>(),
            observed.seen.filter { (_, _, owed) -> owed != null }
        )
    }

    @Test fun theEndOfTheTrackIsNotSavedWithThePositionItWasSeeking() = runBlocking {
        engine.playEntries(listOf(TrackEntry("e0", tracks[0]), TrackEntry("e1", tracks[1])))
        engine.seek(.5f)
        // A recovery that gave up ends the entry through the same door as a track that finished,
        // and the notice publishes on its way out.
        queue.setReconnecting(true)
        val observed = Observed().also { it.watch(engine) }
        try {
            transport.finish()
        } finally {
            observed.stop()
        }
        assertEquals(
            "o fim da faixa não salva a posição que ela buscava",
            emptyList<Triple<String?, Float, Long?>>(),
            observed.seen.filter { (_, _, owed) -> owed != null }
        )
    }

    @Test fun aPausedRestoreWithNothingPlayableRefusesInsteadOfReadingTheQueue() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val empty = TransportPlaybackEngine(scope, SimulatedPlaybackEngine(scope, Catalog, { 0L }, { false }, startEmpty = true), FakeTransport()) {
            "file:/audio/${it.id}"
        }
        // The queue refuses a list with nothing available. The restore used to tear the session
        // down first and then read the entry the refused queue never installed.
        empty.restorePaused(listOf(tracks[0].copy(available = false)), 0, 0.5f)
        assertTrue(empty.playback.value.queue.isEmpty())
    }
}
