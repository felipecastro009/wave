// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** UI-side state callbacks of the currently attached model. */
internal interface WavePlaybackUiHooks : ListeningHooks {
    fun onAudioSelectionChanged()
    fun onCurrentAudioOperation(track: Track, uri: String, operation: Long, resolved: ResolvedAudioSource?)
    fun onAudioResolutionFailed(track: Track, issue: AudioResolutionReason?)
    fun onNormalizationChanged(operation: Long, requested: Boolean, gain: Float)
    fun onAudioFormatChanged(operation: Long, info: AudioStreamInfo)
    fun onPlayingFromChanged(label: String?, route: String?)
    /** The runtime rebuilt the queue from the checkpoint: its entries have ids, not origins. */
    fun onQueueRestored() = Unit
    /** The autoplay appended an entry, with the position the seed's response offered it at. */
    fun onAutoplayAppended(entryId: String, sourceRank: Int) = Unit
    fun dislikedTrackIds(): Set<String> = emptySet()
    fun excludedArtistKeys(): Set<String> = emptySet()
    fun onToggleCurrentLike(): Boolean = false
    fun onPlayTrackById(trackId: String): Boolean = false
    /**
     * A skip that came from outside the app: the notification, a headset button, Android Auto.
     *
     * Returns true when the model handled it. The engine's own `next()` moves the queue without the
     * stamp, and the entry closes with nothing observed — the listener's skip recorded as `UNKNOWN`.
     * The button inside the app already goes through the model; this is the other door.
     */
    fun onSkipNext(): Boolean = false
    fun onSkipPrevious(): Boolean = false
}

/** Resolution hooks used by the runtime; implemented by the process-scoped [WavePlaybackResolver]. */
internal interface WavePlaybackEnvironment {
    suspend fun resolve(track: Track): String?
    suspend fun resolvePrefetch(track: Track): String?
    fun prefetchIdentity(): String
    fun prefetchExpiry(track: Track): Long?
    fun canReusePrefetched(track: Track): Boolean
    suspend fun recover(track: Track, failedUri: String, attempt: Int): String?
    suspend fun recoverWithoutLossless(track: Track, stuckUri: String?): String?
    fun onUriRejected(track: Track, uri: String)
    fun offlineOnlyFlow(): StateFlow<Boolean>? = null
    suspend fun recommendations(trackId: String): List<Track> = emptyList()
}

/**
 * Process/service-scoped owner of the real playback engine, queue, transport, checkpointing and
 * background service commands. The resolver environment is process-scoped too, so destroying the
 * Activity/ViewModel neither stops playback nor retains the old model.
 */
internal class WavePlaybackRuntime private constructor(
    app: Application,
    private val catalog: CatalogRepository,
) {
    private val appContext = app.applicationContext as Application
    private val resolver = WavePlaybackResolver.getOrCreate(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val transport = Media3Transport(appContext)
    private val queue = SimulatedPlaybackEngine(scope, catalog, startEmpty = true)
    @Volatile private var ui: WavePlaybackUiHooks? = null
    @Volatile private var lastTrack: Track? = null
    @Volatile private var lastUri: String? = null
    @Volatile private var lastOperation: Long = 0L
    @Volatile private var lastResolved: ResolvedAudioSource? = null
    @Volatile private var lastResolutionTrack: Track? = null
    @Volatile private var lastResolutionIssue: AudioResolutionReason? = null
    private data class NormalizationSnapshot(val operation: Long, val requested: Boolean, val gain: Float)
    private data class AudioFormatSnapshot(val operation: Long, val info: AudioStreamInfo)
    @Volatile private var lastNormalization: NormalizationSnapshot? = null
    @Volatile private var lastAudioFormat: AudioFormatSnapshot? = null
    @Volatile private var attachGeneration = 0L
    @Volatile private var disposed = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var autoplayJob: Job? = null

    @Volatile private var dislikedIds: Set<String> = emptySet()
    @Volatile private var excludedArtistKeys: Set<String> = emptySet()
    @Volatile private var privateSession = false
    @Volatile private var playingFromLabel: String? = null
    @Volatile private var playingFromRoute: String? = null

    /**
     * Who produced each entry of the queue the engine installed.
     *
     * It belongs here, with the queue, and not with the model: playback outlives the interface, and
     * an entry that starts with no model attached used to read its origin from a map that had died
     * with the UI. Every such entry came out as `sourceRank = -1`, which the contract defines as "the
     * catalog did not offer it" — the exact opposite of what a radio entry is.
     */
    val provenance = QueueProvenance()

    /**
     * The account the listening session belongs to, remembered while no model is attached.
     *
     * Only the scope, and only for the entries that start with no model: with one attached the
     * answer is the model's, including when that answer is "nobody is signed in". The authorization
     * itself still comes from the model, and without one there is no cloud history to enqueue; but
     * the session id has to keep matching the impressions the queue wrote, which were stamped with
     * this account.
     */
    @Volatile var listeningAccountScope: String = ""

    private val legacyFavorites: Set<String> by lazy {
        appContext.getSharedPreferences("library", 0)
            .getStringSet("saved", if (BuildConfig.YTM_PILOT) emptySet() else setOf("horizonte", "mostarda", "artist-acustico", "neon-0"))
            .orEmpty().map { typedLibraryKey(it, catalog.records) }.toSet()
    }

    private data class CheckpointSnapshot(
        val scope: String, val queue: List<Track>, val ids: List<String>, val originalOrder: List<String>,
        val selected: String, val positionMs: Long?, val fraction: Float, val repeat: RepeatMode,
        val shuffled: Boolean, val label: String?, val route: String?
    )
    private val checkpointPrefs = appContext.getSharedPreferences("playback_state", 0)
    private val checkpointChannel = Channel<CheckpointSnapshot>(Channel.CONFLATED)

    val engine: TransportPlaybackEngine

    /**
     * The listening collector. It lives here, with the engine and the queue, because a listen that
     * continues after the activity is gone must still be recorded — the ViewModel's owner died with
     * the UI, and that is exactly when background playback keeps going. Everything it needs from the
     * interface arrives through [ui] and is simply absent when nothing is attached.
     */
    val recorder: ListeningRecorder

    /**
     * The sleep timer lives here, not in the UI model: playback survives the Activity and the
     * ViewModel, so a countdown on `viewModelScope` was silently cancelled in exactly the case the
     * timer exists for. The remaining time is persisted, so a process restart re-arms it.
     */
    internal val sleepTimer = SleepTimerController(
        scope = scope,
        store = PrefsSleepTimerStore(appContext.getSharedPreferences("sleep_timer", 0)),
        onExpired = { if (engine.playback.value.playing) engine.toggle() }
    )

    init {
        resolver.failureState = { transport.failureHttpStatus to transport.failureStage }
        resolver.onResolutionChanged = { engine.invalidatePrefetch() }
        engine = TransportPlaybackEngine(scope, queue, transport) { track ->
            val uri = resolver.resolve(track)
            if (uri == null) {
                val issue = resolver.resolutionIssueFor(track.id)
                lastResolutionTrack = track
                lastResolutionIssue = issue
                ui?.onAudioResolutionFailed(track, issue)
            }
            uri
        }.also { e ->
            e.prefetchUriFor = { track -> resolver.resolvePrefetch(track) }
            e.prefetchIdentity = { resolver.prefetchIdentity() }
            e.prefetchExpiryFor = { track -> resolver.prefetchExpiry(track) }
            e.canReusePrefetched = { track -> resolver.canReusePrefetched(track) }
            e.recoverUri = { track, failedUri, attempt -> resolver.recover(track, failedUri, attempt) }
            e.bypassLosslessUri = { track, stuckUri -> resolver.recoverWithoutLossless(track, stuckUri) }
            e.onAudioSelectionChanged = {
                lastTrack = null
                lastUri = null
                lastOperation = 0L
                lastResolved = null
                lastResolutionTrack = null
                lastResolutionIssue = null
                lastNormalization = null
                lastAudioFormat = null
                ui?.onAudioSelectionChanged()
            }
            e.onCurrentAudioOperation = { track, uri, operation ->
                lastTrack = track
                lastUri = uri
                lastOperation = operation
                lastResolutionTrack = null
                lastResolutionIssue = null
                val resolved = resolver.onCurrentAudioOperation(track, uri, operation)
                lastResolved = resolved
                val db = if (resolved?.provider == AudioSourceId.YouTubeMusic &&
                    resolved.streamOrigin == AudioStreamOrigin.Native
                ) {
                    TrackLoudnessCache.get(track.id.removePrefix(YTM_PREFIX))
                } else null
                transport.setLoudnessReference(operation, db)
                ui?.onCurrentAudioOperation(track, uri, operation, resolved)
            }
            e.onUriRejected = { track, uri -> resolver.onUriRejected(track, uri) }
            e.onExplicitRetry = {
                // The track that failed, not the last one that played. `lastTrack` is written by
                // `onCurrentAudioOperation`, so a first play that never started leaves it null —
                // "try again" forgot every verdict there was — and a failure right after a track
                // change leaves it pointing at the previous track, so "try again" forgot the
                // lookups of a track nobody was looking at.
                resolver.retryFailedResolution(lastResolutionTrack ?: engine.playback.value.track)
            }
        }
        transport.onNormalizationChanged = { operation, requested, gain ->
            lastNormalization = NormalizationSnapshot(operation, requested, gain)
            ui?.onNormalizationChanged(operation, requested, gain)
        }
        transport.onAudioFormatChanged = { operation, live ->
            lastAudioFormat = AudioFormatSnapshot(operation, live)
            ui?.onAudioFormatChanged(operation, live)
        }
        recorder = ListeningRecorder(
            scope = scope,
            engine = engine,
            library = LocalLibrary.get(appContext, legacyFavorites).dao(),
            stats = MonthlyPlayStats(appContext.getSharedPreferences("home_preferences", 0)),
            privateSession = { privateSession },
            playingFromRoute = { playingFromRoute },
            entryOrigin = { generation, entryId -> provenance.originOf(generation, entryId) },
            clock = SystemClock::elapsedRealtime,
            accountScope = {
                // A `null` grant is two different facts, and they answer differently: no model is
                // attached, or a model is attached with nobody signed in. Only the first may fall
                // back to the last scope a session was filed under — with the fallback also covering
                // the second, the entries of an anonymous listen were stamped with the account that
                // had just left.
                val attached = ui
                if (attached == null) {
                    listeningAccountScope
                } else {
                    val live = attached.listeningAuthorization()?.accountScope.orEmpty()
                    // Written here, where the answer is live, so the remembered value cannot be
                    // older than the session the impressions were stamped with.
                    listeningAccountScope = live
                    live
                }
            },
            hooks = { ui }
        )
        recorder.start()
        installServiceBridge()
        sleepTimer.restore()
        startCheckpointing()
        followAccountScope()
    }

    /**
     * Keeps the remembered account in step with the session that was published.
     *
     * It reads the session through the resolver, in this runtime's own scope, and not through the
     * model: playback outlives the interface, and the entry that starts with no model is exactly the
     * one this value answers for. Collected in the model, a session restored while the Activity was
     * closing never arrived — the collector died with it — and the listen was filed as anonymous
     * under an account that was connected.
     */
    private fun followAccountScope() {
        val session = resolver.ytmSession ?: return
        scope.launch {
            session.cacheScopeFlow.collect {
                // Published together by the session, and the grant goes first: read here, the two
                // cannot disagree.
                listeningAccountScope = session.syncAuthorization()?.accountScope.orEmpty()
            }
        }
    }

    private fun installServiceBridge() {
        PlaybackServiceBridge.onSkipNext = {
            if (ui?.onSkipNext() != true) {
                // No model attached: the notification still moves the queue, and the recorder still
                // knows the entry left because the listener asked it to.
                recorder.stamp(PlayEndReason.USER_SKIP)
                engine.next()
                // At the end of a one-item queue `next()` only restarts the entry: the stamp belongs
                // to no end, and left behind it labelled the natural end of that track as a skip the
                // listener never made. The model's own `next()` already did this; the door without a
                // model did not.
                recorder.dropStampIfTheEntrySurvived()
            }
        }
        PlaybackServiceBridge.onSkipPrevious = {
            if (ui?.onSkipPrevious() != true) {
                recorder.stamp(PlayEndReason.USER_SKIP)
                engine.previous()
                // Past the third second `previous()` only rewinds: the entry is still the same one,
                // and the stamp it was given belongs to no end. Left behind, it labelled the natural
                // end of that track as a skip the listener never made. The model's own `previous()`
                // already did this; the door without a model did not.
                recorder.dropStampIfTheEntrySurvived()
            }
        }
        PlaybackServiceBridge.onSetPlaying = { wantPlay ->
            if (engine.playback.value.playing != wantPlay) engine.toggle()
        }
        PlaybackServiceBridge.onSeekBySeconds = { delta ->
            val fraction = engine.relativeSeekFraction(delta)
            if (fraction != null) {
                engine.seek(fraction)
                saveCheckpointNow()
            }
        }
        PlaybackServiceBridge.onToggleLike = {
            val hook = ui
            if (hook == null || !hook.onToggleCurrentLike()) scope.launch { toggleLikeFallback() }
        }
        PlaybackServiceBridge.onPlayTrackById = { trackId ->
            val hook = ui
            if (hook == null || !hook.onPlayTrackById(trackId)) scope.launch { playTrackByIdFallback(trackId) }
        }
    }

    private suspend fun toggleLikeFallback() {
        val state = engine.playback.value
        if (!state.hasStarted) return
        val track = state.track
        val id = libraryKey(LibraryKind.Track, track.id)
        val wasLiked = PlaybackServiceBridge.currentLiked.value
        withContext(Dispatchers.IO) {
            val dao = LocalLibrary.get(appContext, legacyFavorites).dao()
            if (wasLiked) dao.removeFavorite(id)
            else dao.putFavorite(LibraryFavorite(id, track.librarySnapshot()))
        }
        PlaybackServiceBridge.currentLiked.value = !wasLiked
    }

    private suspend fun playTrackByIdFallback(trackId: String) {
        val current = engine.playback.value
        current.queue.firstOrNull { it.id == trackId }?.let { active ->
            withContext(Dispatchers.Main.immediate) {
                engine.play(current.queue, active)
            }
            return
        }
        val pool = withContext(Dispatchers.IO) {
            val dao = LocalLibrary.get(appContext, legacyFavorites).dao()
            val favorites = libraryFavorites(dao)
            val history = dao.history().first().mapNotNull { entry ->
                runCatching { libraryTrack(entry.snapshot) }.getOrNull()
            }
            val downloads = runCatching { OfflineDownloadManager.readOnlyTracks(appContext.filesDir) }
                .getOrDefault(emptyList())
            (downloads + favorites + history + catalog.tracks).distinctBy(Track::id)
        }
        val target = pool.firstOrNull { it.id == trackId } ?: return
        withContext(Dispatchers.Main.immediate) {
            engine.play(pool, target)
        }
    }

    private suspend fun libraryFavorites(dao: LibraryDao): List<Track> =
        dao.favorites().first().mapNotNull { favorite ->
            favorite.snapshot?.let { runCatching { libraryTrack(it) }.getOrNull() }
        }

    private fun startCheckpointing() {
        scope.launch(Dispatchers.IO) {
            for (snapshot in checkpointChannel) {
                val encoded = encodePlaybackCheckpoint(
                    PlaybackSessionCheckpoint(
                        snapshot.scope, snapshot.queue.map { track ->
                            // The cover URL travels with the queue. It used to be blanked here to
                            // keep the saved JSON small, and that is what left a restored session
                            // with every cover on the bundled placeholder: the art key survived,
                            // the URL did not, so each track drew the packaged image until a new
                            // search rebuilt its record.
                            JSONObject(track.librarySnapshot())
                                .put("isPodcast", track.isPodcast).toString()
                        }, snapshot.ids, snapshot.originalOrder, snapshot.selected, snapshot.positionMs,
                        snapshot.fraction, snapshot.repeat.name, snapshot.shuffled, snapshot.label, snapshot.route
                    )
                )
                checkpointPrefs.edit().putString(checkpointKey(snapshot.scope), encoded).commit()
            }
        }
        scope.launch {
            var lastState: Playback? = null
            var lastSavedAtMs = 0L
            combine(engine.playback, engine.progress) { state, fraction -> state to fraction }.collect { (state, fraction) ->
                if (!state.hasStarted || state.queue.isEmpty()) return@collect
                val now = SystemClock.elapsedRealtime()
                val previous = lastState
                val changed = previous == null || previous.queue !== state.queue ||
                    previous.index != state.index || previous.repeat != state.repeat ||
                    previous.shuffled != state.shuffled || previous.playing != state.playing
                if (changed || now - lastSavedAtMs >= 5_000L) {
                    lastState = state
                    lastSavedAtMs = now
                    savePlaybackSnapshot(state, fraction)
                }
            }
        }
        scope.launch {
            runCatching { resolver.loadSessionDeferred() }
            restoreCheckpointIfIdle()
        }
    }

    private fun checkpointKey(scope: String) = "paused-v2:$scope"

    private fun savePlaybackSnapshot(state: Playback, fraction: Float) {
        if (!state.hasStarted || state.queue.isEmpty() || privateSession) return
        val originalOrder = engine.orderForCheckpoint()
        val clamped = fraction.coerceIn(0f, 0.99f)
        val duration = transport.durationMs.takeIf { lastTrack?.id == state.track.id && it > 0L }
        val exactTarget = engine.unresolvedCheckpointPosition(state.entryId)
        checkpointChannel.trySend(
            CheckpointSnapshot(
                resolver.cacheScope(), state.queue, state.entryIds, originalOrder, state.entryId,
                exactTarget ?: duration?.let { (it * clamped).toLong() }, clamped, state.repeat, state.shuffled,
                playingFromLabel, playingFromRoute
            )
        )
    }

    private fun saveCheckpointNow() {
        savePlaybackSnapshot(engine.playback.value, engine.progress.value)
    }

    private suspend fun restoreCheckpointIfIdle() {
        if (engine.playback.value.hasStarted) return
        val accountScope = resolver.cacheScope()
        val hydrated = withContext(Dispatchers.IO) {
            val saved = decodePlaybackCheckpoint(checkpointPrefs.getString(checkpointKey(accountScope), null), accountScope)
                ?: return@withContext null
            runCatching {
                saved to saved.tracks.zip(saved.entryIds).map { (raw, id) ->
                    val snapshot = JSONObject(raw)
                    TrackEntry(
                        id,
                        libraryTrack(raw).withRestoredArtwork()
                            .copy(isPodcast = snapshot.optBoolean("isPodcast", false))
                    )
                }
            }.getOrNull()
        } ?: return
        if (accountScope != resolver.cacheScope() || engine.playback.value.hasStarted) return
        val (saved, entries) = hydrated
        val repeat = RepeatMode.valueOf(saved.repeat)
        playingFromLabel = saved.fromLabel
        playingFromRoute = saved.fromRoute
        ui?.onPlayingFromChanged(playingFromLabel, playingFromRoute)
        engine.restoreCheckpoint(
            entries, saved.selectedEntry, saved.fraction, saved.positionMs,
            repeat, saved.shuffled, saved.originalOrder
        )
        ui?.onQueueRestored()
    }

    fun updatePlayingFrom(label: String?, route: String?) {
        playingFromLabel = label
        playingFromRoute = route
    }

    fun updatePrivateSession(enabled: Boolean) {
        privateSession = enabled
    }

    /**
     * The filters the autoplay consults, minus the skipped entries: those belong to the recorder's
     * ledger — the close writes them, and they must keep being written while no model is attached.
     */
    fun updateAutoplayFilters(disliked: Set<String>, excludedArtists: Set<String> = excludedArtistKeys) {
        dislikedIds = disliked
        excludedArtistKeys = excludedArtists
    }

    fun saveCheckpointNowFromUi() = saveCheckpointNow()

    fun attach(ui: WavePlaybackUiHooks) {
        this.ui = ui
        val generation = ++attachGeneration
        // The model calls attach from its constructor. Deliver replayed state only after
        // construction completes so every model property is initialized.
        mainHandler.post {
            if (disposed || attachGeneration != generation) return@post
            updateAutoplayFilters(ui.dislikedTrackIds(), ui.excludedArtistKeys())
            replayCurrent(ui)
            restartAutoplay()
        }
    }

    private fun replayCurrent(ui: WavePlaybackUiHooks) {
        ui.onPlayingFromChanged(playingFromLabel, playingFromRoute)
        val track = lastTrack
        val uri = lastUri
        if (track != null && !uri.isNullOrBlank()) {
            ui.onCurrentAudioOperation(track, uri, lastOperation, lastResolved)
            if (this.ui === ui) {
                lastNormalization?.takeIf { it.operation == lastOperation }?.let {
                    ui.onNormalizationChanged(it.operation, it.requested, it.gain)
                }
                lastAudioFormat?.takeIf { it.operation == lastOperation }?.let {
                    ui.onAudioFormatChanged(it.operation, it.info)
                }
            }
        } else {
            lastResolutionTrack?.let { failed -> ui.onAudioResolutionFailed(failed, lastResolutionIssue) }
        }
    }

    private fun restartAutoplay() {
        autoplayJob?.cancel()
        val offlineOnly = resolver.offlineOnlyFlow() ?: return
        autoplayJob = scope.launch {
            engine.keepAutoplayFilled(
                offlineOnly = offlineOnly,
                dislikedIds = { dislikedIds },
                earlySkippedIds = { recorder.earlySkippedIds.value },
                excludedArtistKeys = { excludedArtistKeys },
                onAppended = { entryId, sourceRank ->
                    onAutoplayAppended(entryId, sourceRank)
                    ui?.onAutoplayAppended(entryId, sourceRank)
                }
            ) { trackId -> resolver.recommendations(trackId) }
        }
    }

    /**
     * The autoplay appended an entry, with the position the seed's response offered it at.
     *
     * Written here, by the runtime, because the runtime is the one that appends: it keeps the queue
     * filled with the interface detached, and the entry it added used to reach the event with no
     * producer — the catalogue's advice filed as a choice nobody made. The model writes the same
     * value through its own door when it is attached; the two agree because they describe the same
     * append. Internal so the instrumented test can be the append the network is needed for.
     */
    internal fun onAutoplayAppended(entryId: String, sourceRank: Int) {
        provenance.record(
            engine.playback.value.queueGeneration, entryId,
            EntryOrigin(PlayStrategy.AUTOPLAY, sourceRank)
        )
    }

    fun detachUi(ui: WavePlaybackUiHooks) {
        if (this.ui === ui) this.ui = null
    }

    fun applySettings(
        skipSilence: Boolean,
        equalizerPreset: EqualizerPreset,
        normalizeLoudness: Boolean,
        crossfadeSeconds: Int,
    ) {
        transport.setSkipSilence(skipSilence)
        transport.setAudioEffects(equalizerPreset, normalizeLoudness)
        engine.crossfadeSeconds = crossfadeSeconds
    }

    fun dispose() {
        disposed = true
        attachGeneration++
        autoplayJob?.cancel()
        autoplayJob = null
        scope.cancel()
        ui = null
        lastTrack = null
        lastUri = null
        lastOperation = 0L
        lastResolved = null
        lastResolutionTrack = null
        lastResolutionIssue = null
        lastNormalization = null
        lastAudioFormat = null
        mainHandler.removeCallbacksAndMessages(null)
        PlaybackServiceBridge.onSkipNext = null
        PlaybackServiceBridge.onSkipPrevious = null
        PlaybackServiceBridge.onSetPlaying = null
        PlaybackServiceBridge.onSeekBySeconds = null
        PlaybackServiceBridge.onToggleLike = null
        PlaybackServiceBridge.onPlayTrackById = null
        checkpointChannel.close()
        runCatching { transport.release() }
        WavePlaybackResolver.dispose()
    }

    companion object {
        @Volatile private var instance: WavePlaybackRuntime? = null

        fun getOrCreate(app: Application, catalog: CatalogRepository): WavePlaybackRuntime {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: WavePlaybackRuntime(app.applicationContext as Application, catalog).also { instance = it }
            }
        }

        /** Releases the process runtime when the shared player/service is explicitly torn down. */
        fun dispose() {
            synchronized(this) {
                instance?.dispose()
                instance = null
            }
        }
    }
}
