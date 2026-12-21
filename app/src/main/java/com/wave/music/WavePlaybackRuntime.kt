// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import android.app.Application
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Resolution and rejection callbacks supplied by the currently active app model. */
internal interface WavePlaybackEnvironment {
    suspend fun resolve(track: Track): String?
    suspend fun resolvePrefetch(track: Track): String?
    fun prefetchIdentity(): String
    fun prefetchExpiry(track: Track): Long?
    fun canReusePrefetched(track: Track): Boolean
    suspend fun recover(track: Track, failedUri: String, attempt: Int): String?
    suspend fun recoverVideo(track: Track, failed: YtmVideoStreams): YtmVideoStreams? = null
    fun onUriRejected(track: Track, uri: String)
    fun onVideoFallback() {}
    fun onAudioSelectionChanged() {}
    fun onCurrentAudioOperation(track: Track, uri: String, operation: Long) {}
    fun offlineOnlyFlow(): StateFlow<Boolean>? = null
    fun dislikedIds(): Set<String> = emptySet()
    fun earlySkippedIds(): Set<String> = emptySet()
    suspend fun recommendations(trackId: String): List<Track> = emptyList()
}

/** UI-side state callbacks of the currently attached model. */
internal interface WavePlaybackUiHooks {
    fun onNormalizationChanged(operation: Long, requested: Boolean, gain: Float)
    fun onAudioFormatChanged(operation: Long, info: AudioStreamInfo)
}

/**
 * Process/service-scoped owner of the real playback engine, queue and transport.
 *
 * The logical queue, prefetch, URL recovery and renderer survive an Activity/ViewModel
 * teardown; a new model attaches new UI hooks to the same engine instead of creating a
 * second player that would fight for the session. The last attached resolution environment
 * stays available while the UI is detached so background recovery can still resolve a URL.
 */
internal class WavePlaybackRuntime private constructor(
    app: Application,
    catalog: CatalogRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val transport = Media3Transport(app)
    private val queue = SimulatedPlaybackEngine(scope, catalog, startEmpty = true)
    @Volatile private var environment: WavePlaybackEnvironment? = null
    @Volatile private var ui: WavePlaybackUiHooks? = null
    @Volatile private var lastTrack: Track? = null
    @Volatile private var lastUri: String? = null
    @Volatile private var lastOperation: Long = 0L
    private data class NormalizationSnapshot(val operation: Long, val requested: Boolean, val gain: Float)
    private data class AudioFormatSnapshot(val operation: Long, val info: AudioStreamInfo)
    @Volatile private var lastNormalization: NormalizationSnapshot? = null
    @Volatile private var lastAudioFormat: AudioFormatSnapshot? = null
    @Volatile private var attachGeneration = 0L
    @Volatile private var disposed = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var autoplayJob: Job? = null
    val engine: TransportPlaybackEngine

    init {
        engine = TransportPlaybackEngine(scope, queue, transport) { track ->
            environment?.resolve(track)
        }.also { e ->
            e.prefetchUriFor = { track -> environment?.resolvePrefetch(track) }
            e.prefetchIdentity = { environment?.prefetchIdentity() ?: "" }
            e.prefetchExpiryFor = { track -> environment?.prefetchExpiry(track) }
            e.canReusePrefetched = { track -> environment?.canReusePrefetched(track) ?: false }
            e.recoverUri = { track, failedUri, attempt -> environment?.recover(track, failedUri, attempt) }
            e.recoverVideo = { track, failed -> environment?.recoverVideo(track, failed) }
            e.onVideoFallback = { environment?.onVideoFallback() }
            e.onAudioSelectionChanged = {
                lastNormalization = null
                lastAudioFormat = null
                environment?.onAudioSelectionChanged()
            }
            e.onCurrentAudioOperation = { track, uri, operation ->
                lastTrack = track
                lastUri = uri
                lastOperation = operation
                environment?.onCurrentAudioOperation(track, uri, operation)
            }
            e.onUriRejected = { track, uri -> environment?.onUriRejected(track, uri) }
        }
        transport.onNormalizationChanged = { operation, requested, gain ->
            lastNormalization = NormalizationSnapshot(operation, requested, gain)
            ui?.onNormalizationChanged(operation, requested, gain)
        }
        transport.onAudioFormatChanged = { operation, live ->
            lastAudioFormat = AudioFormatSnapshot(operation, live)
            ui?.onAudioFormatChanged(operation, live)
        }
    }

    fun attach(ui: WavePlaybackUiHooks, environment: WavePlaybackEnvironment) {
        this.ui = ui
        this.environment = environment
        val generation = ++attachGeneration
        // The model calls attach from its constructor. Deliver replayed state only after
        // construction completes so every model property is initialized.
        mainHandler.post {
            if (disposed || attachGeneration != generation) return@post
            replayCurrent(ui, environment)
            restartAutoplay(environment)
        }
    }

    private fun replayCurrent(ui: WavePlaybackUiHooks, environment: WavePlaybackEnvironment) {
        val track = lastTrack ?: return
        val uri = lastUri
        if (uri.isNullOrBlank()) return
        environment.onCurrentAudioOperation(track, uri, lastOperation)
        if (this.ui === ui) {
            lastNormalization?.takeIf { it.operation == lastOperation }?.let {
                ui.onNormalizationChanged(it.operation, it.requested, it.gain)
            }
            lastAudioFormat?.takeIf { it.operation == lastOperation }?.let {
                ui.onAudioFormatChanged(it.operation, it.info)
            }
        }
    }

    private fun restartAutoplay(environment: WavePlaybackEnvironment) {
        autoplayJob?.cancel()
        val offlineOnly = environment.offlineOnlyFlow() ?: return
        autoplayJob = scope.launch {
            engine.keepAutoplayFilled(
                offlineOnly = offlineOnly,
                dislikedIds = { environment.dislikedIds() },
                earlySkippedIds = { environment.earlySkippedIds() }
            ) { trackId -> environment.recommendations(trackId) }
        }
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
        environment = null
        ui = null
        lastTrack = null
        lastUri = null
        lastOperation = 0L
        lastNormalization = null
        lastAudioFormat = null
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { transport.release() }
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
