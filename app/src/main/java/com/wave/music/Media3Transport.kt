package com.wave.music

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException

internal fun retryAfterMs(headerFields: Map<String, List<String>>?): Long? {
    val raw = headerFields?.entries?.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
        ?.value?.firstOrNull()?.trim() ?: return null
    raw.toLongOrNull()?.let { seconds -> return seconds.coerceIn(0L, Long.MAX_VALUE / 1_000L) * 1_000L }
    return runCatching {
        val target = java.time.ZonedDateTime.parse(raw, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant().toEpochMilli()
        (target - System.currentTimeMillis()).coerceAtLeast(0L)
    }.getOrNull()
}

internal class MediaRangeException(message: String) : IOException(message)

internal fun playbackFailureStage(errorCode: Int, http: Boolean, rangeOrEof: Boolean): PlaybackFailureStage = when {
    http -> PlaybackFailureStage.Http
    rangeOrEof -> PlaybackFailureStage.MediaTransport
    errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> PlaybackFailureStage.Network
    errorCode in 3000..3999 -> PlaybackFailureStage.MediaTransport
    errorCode in 4000..4999 -> PlaybackFailureStage.Decoder
    errorCode in 5000..5999 -> PlaybackFailureStage.Output
    else -> PlaybackFailureStage.Unknown
}

internal data class ParsedContentRange(val start: Long?, val end: Long?, val total: Long?)

internal fun parseContentRange(value: String?): ParsedContentRange? {
    val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val body = raw.removePrefix("bytes").trim()
    val slash = body.lastIndexOf('/')
    if (slash <= 0) return null
    val total = body.substring(slash + 1).trim().toLongOrNull()
    val range = body.substring(0, slash).trim()
    if (range == "*") return ParsedContentRange(null, null, total)
    val dash = range.indexOf('-')
    if (dash <= 0) return ParsedContentRange(null, null, total)
    val start = range.substring(0, dash).trim().toLongOrNull()
    val end = range.substring(dash + 1).trim().toLongOrNull()
    return ParsedContentRange(start, end, total)
}

/** Media3 output for [TransportPlaybackEngine] (DEC-RAES-015, debug only). Must be created on the main thread. */
@OptIn(UnstableApi::class)
internal class Media3Transport private constructor(
    context: Context,
    private val player: ExoPlayer,
    private val seekOpenGate: NativeSeekOpenGate,
    private val bindPlatform: Boolean,
    /**
     * Whether a network URL becomes a [WaveStreamUriRegistry] virtual identity on the player.
     *
     * True for the app's player, whose data source factory is [ProviderAudioDataSource] and resolves
     * the identity on every open. It has to be false when the player was built without that layer:
     * a virtual URI reaching a plain HTTP source is an unsupported scheme, and the only answer it
     * gets is `Malformed URL` from OkHttp — which is what kept the HTTPS lab nine tests red.
     */
    private val virtualizeStreamUris: Boolean = true
) : AudioTransport, QaLocalTimelineTransport {
    constructor(context: Context) : this(
        context, PlaybackServiceBridge.player(context), PlaybackServiceBridge.nativeSeekOpenGate, true
    )

    private val appContext = context.applicationContext
    private var nativeSeekMediaKey: String? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    override var onEnded: () -> Unit = {}
    override var onFailed: () -> Unit = {}
    override var onPlayingChanged: (Boolean) -> Unit = {}
    /**
     * The player's own `isPlaying`, which is false while the stream stalls or seeks outside the
     * buffer even though the listener's intent is still "playing". Reported from both transitions
     * that can change it, so a new load always re-states the truth instead of inheriting the answer
     * of the one it replaced.
     */
    override var onAudibleChanged: (Boolean) -> Unit = {}
    override val audible get() = player.isPlaying
    override val positionMs get() = player.currentPosition
    // Seek target the user asked for until the player reaches READY at it; a failed seek keeps that position, not the stale one.
    @Volatile private var pendingSeekMs: Long? = null
    override val resumePositionMs get() = pendingSeekMs ?: player.currentPosition.coerceAtLeast(0L)
    override var failureHttpStatus: Int = 0
        private set
    override var failureStage = PlaybackFailureStage.Unknown
        private set
    override var failureWasRangeRequest: Boolean = false
        private set
    override var failureRetryAfterMs: Long? = null
        private set
    override var failureOperationId: Long = 0L
        private set
    override var onRecoveryRequested: ((Int) -> Unit)? = null
    override var onStallBypassLossless: (() -> Unit)? = null
    override var onEndedOperation: ((Long) -> Unit)? = null
    @Volatile private var currentOperationId: Long = 0L
    @Volatile private var currentLoadedUri: String? = null
    override val durationMs get() = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L

    private data class LocalQaPair(val first: QaTimelineItem, val second: QaTimelineItem, val adoptSecond: () -> Boolean)
    private var stagedLocalPair: LocalQaPair? = null
    private var activeLocalPair: LocalQaPair? = null
    private data class QueuedUpcoming(val operation: Long, val uri: String, val track: Track?)
    private var queuedUpcoming: QueuedUpcoming? = null
    override var onUpcomingTrackStarted: ((Long) -> Unit)? = null

    private fun cacheKeyFor(uri: String, track: Track?): String? =
        uri.takeIf { isNativeGoogleVideoUri(Uri.parse(it)) }
            ?.let { WaveAudioCache.keyForTrack(track?.id?.takeIf(String::isNotBlank) ?: uri.hashCode().toString()) }

    override fun setUpcoming(uri: String, track: Track?, operationId: Long) {
        if (player.currentMediaItemIndex < 0 || activeLocalPair != null) return
        if (queuedUpcoming?.operation == operationId) return
        // Keep the physical ExoPlayer window bounded to [current, upcoming]; earlier items are
        // already history in the queue model and no longer need a prepared MediaSource.
        val past = player.currentMediaItemIndex
        if (past > 0) player.removeMediaItems(0, past)
        val currentIndex = player.currentMediaItemIndex
        if (currentIndex < 0) return
        if (player.mediaItemCount > currentIndex + 1) {
            player.removeMediaItems(currentIndex + 1, player.mediaItemCount)
        }
        queuedUpcoming = QueuedUpcoming(operationId, uri, track)
        player.addMediaItems(listOf(audioMediaItem(uri, track, operationId, cacheKeyFor(uri, track))))
    }

    override fun clearUpcoming() {
        queuedUpcoming = null
        val currentIndex = player.currentMediaItemIndex
        if (activeLocalPair == null && currentIndex >= 0 && player.mediaItemCount > currentIndex + 1) {
            player.removeMediaItems(currentIndex + 1, player.mediaItemCount)
        }
    }

    override fun stageLocalQaPair(first: QaTimelineItem, second: QaTimelineItem, adoptSecond: () -> Boolean): Boolean {
        fun deny(reason: String): Boolean { QaLocalTimeline.mark(reason); return false }
        val spec = QaLocalTimeline.forFirst(first.track.id, second.track.id)
            ?: return deny("transport_identity_mismatch")
        // Raw file URI aliases differ across Android profiles. Ask the ordinary local resolver
        // to identify the trusted file independently, then verify every observed/expected input.
        val firstFile = trustedLocalQaFile(first.track.id, first.uri)
            ?: return deny("observed_first_outside_fixture")
        val expectedFirst = trustedLocalQaFile(first.track.id, spec.firstUri)
            ?: return deny("expected_first_outside_fixture")
        val secondFile = trustedLocalQaFile(second.track.id, second.uri)
            ?: return deny("observed_second_outside_fixture")
        val expectedSecond = trustedLocalQaFile(second.track.id, spec.secondUri)
            ?: return deny("expected_second_outside_fixture")
        if (firstFile != expectedFirst || secondFile != expectedSecond || firstFile == secondFile) {
            return deny("different_local_fixture")
        }
        if (currentNormalize || currentEqPreset != EqualizerPreset.Off || player.skipSilenceEnabled) return deny("dsp_active")
        val a = qaWaveShape(firstFile) ?: return deny("first_format_ineligible")
        val b = qaWaveShape(secondFile) ?: return deny("second_format_ineligible")
        if (a != b) return deny("mixed_format")
        stagedLocalPair = LocalQaPair(first, second, adoptSecond)
        QaLocalTimeline.mark("staged")
        return true
    }

    private fun trustedLocalQaFile(trackId: String, raw: String): java.io.File? = runCatching {
        val observed = Uri.parse(raw)
        if (observed.scheme != "file" || !observed.authority.isNullOrEmpty() || observed.query != null ||
            observed.fragment != null || !isAllowedPlaybackUri(raw)) return null
        val trusted = resolveLocalAudioUri(appContext.filesDir, trackId) ?: return null
        val path = observed.path ?: return null
        val canonical = java.io.File(path).canonicalFile
        val trustedPath = Uri.parse(trusted).path ?: return null
        canonical.takeIf { it == java.io.File(trustedPath).canonicalFile }
    }.getOrNull()

    override fun discardLocalQaPair() {
        stagedLocalPair = null
        if (activeLocalPair == null) return
        activeLocalPair = null
        // While the first local file is still playing, dropping the second does not seek or reload it.
        if (player.currentMediaItemIndex == 0 && player.mediaItemCount > 1) {
            player.removeMediaItems(1, player.mediaItemCount)
        }
    }

    private val effects = AudioEffectsController()
    var onAudioFormatChanged: ((Long, AudioStreamInfo) -> Unit)? = null
    private var currentEqPreset: EqualizerPreset = EqualizerPreset.Off
    private var currentNormalize: Boolean = false
    private var currentLoudnessDb: Float? = null
    private var nextLoudnessReference: Pair<Long, Float?>? = null
    var onNormalizationChanged: ((Long, Boolean, Float) -> Unit)? = null
    private var baseVolume: Float = 1f
    private var lastLoadedOffline: Boolean = false
    private var expectedPlayWhenReady: Boolean = false
    private val stallReviver = NetworkStallReviver(
        context = appContext,
        player = player,
        evictMediaConnectionPools = { ChunkedYouTubeDataSource.evictConnectionPool() },
        isOfflineUri = { lastLoadedOffline },
        onRecoveryRequested = { status -> onRecoveryRequested?.invoke(status) },
        onStallBypassLossless = { onStallBypassLossless?.invoke() },
        // A start that survived the bypass is not playing: say so, and let the UI offer a retry.
        onStallExhausted = { onFailed() }
    )

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) return
            val tag = mediaItem?.localConfiguration?.tag as? Long
            val pair = activeLocalPair
            if (pair != null && tag == pair.second.operation) {
                activeLocalPair = null
                if (pair.adoptSecond()) {
                    currentOperationId = pair.second.operation
                    currentLoadedUri = pair.second.uri
                    pendingSeekMs = null
                    currentLoudnessDb = null
                    nextLoudnessReference = null
                } else {
                    // Declined ownership must not let an unowned staged item continue.
                    expectedPlayWhenReady = false
                    player.pause()
                    onEndedOperation?.invoke(pair.first.operation)
                }
                return
            }
            val upcoming = queuedUpcoming
            if (upcoming != null && tag == upcoming.operation && tag != currentOperationId) {
                queuedUpcoming = null
                currentOperationId = tag
                currentLoadedUri = upcoming.uri
                lastLoadedOffline = Uri.parse(upcoming.uri).scheme?.lowercase() in setOf("file", "content")
                pendingSeekMs = null
                currentLoudnessDb = nextLoudnessReference?.takeIf { it.first == tag }?.second
                nextLoudnessReference = null
                nativeSeekMediaKey = cacheKeyFor(upcoming.uri, upcoming.track)
                    ?.takeIf { !NewPipeUrlRegistry.contains(upcoming.uri) }
                failureHttpStatus = 0
                failureStage = PlaybackFailureStage.Unknown
                failureWasRangeRequest = false
                failureRetryAfterMs = null
                failureOperationId = 0L
                stallReviver.onMediaLoaded()
                player.setAudioAttributes(playbackAudioAttributes(upcoming.track?.isPodcast == true), true)
                applyEffectiveVolume()
                onUpcomingTrackStarted?.invoke(tag)
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            // A load that never becomes ready must not leave the timer armed: the next decoder
            // format would report its "since load" time against a load that failed.
            if ((state == Player.STATE_ENDED || state == Player.STATE_IDLE) && loadStartedAtMs > 0L) {
                loadStartedAtMs = 0L
            }
            if (state == Player.STATE_READY && loadStartedAtMs > 0L) {
                debugLog {
                    "transport ready afterMs=${android.os.SystemClock.elapsedRealtime() - loadStartedAtMs} " +
                        "wasPlaying=$loadWasPlaying atMs=$loadStartPositionMs " +
                        "playingNow=${player.isPlaying}"
                }
                loadStartedAtMs = 0L
            }
            if (state == Player.STATE_READY) {
                pendingSeekMs?.let { target ->
                    if (seekTargetReached(player.currentPosition, target)) {
                        pendingSeekMs = null
                        seekOpenGate.clear(nativeSeekMediaKey)
                    }
                }
                applyEffectsNow()
            }
            // Every state change is also an answer to "is audio coming out": a stall goes to
            // BUFFERING with `isPlaying` false, and the READY that follows says whether the load is
            // actually producing sound.
            onAudibleChanged(player.isPlaying)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            onAudibleChanged(isPlaying)
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            applyEffectsNow()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady == expectedPlayWhenReady) return
            expectedPlayWhenReady = playWhenReady
            val state = player.playbackState
            if (state == Player.STATE_IDLE || state == Player.STATE_ENDED) return
            onPlayingChanged(playWhenReady)
        }

    }

    private fun handlePlayerError(operation: Long, error: PlaybackException) {
            val causes = generateSequence<Throwable>(error) { it.cause }.take(24).toList()
            android.util.Log.e(
                "WavePlayer",
                "PlaybackException: ${error.errorCodeName} (${causes.joinToString("<-") { it.javaClass.simpleName }})"
            )
            val invalidResponse = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
            failureHttpStatus = invalidResponse?.responseCode ?: 0
            failureStage = if (causes.any { it is YouTubeStreamResolver.PermanentlyUnplayableException }) {
                PlaybackFailureStage.LocalPolicy
            } else {
                playbackFailureStage(error.errorCode, invalidResponse != null,
                    causes.any { it is MediaRangeException || it is java.io.EOFException })
            }
            failureRetryAfterMs = invalidResponse?.let { retryAfterMs(it.headerFields) }
            failureWasRangeRequest = failureHttpStatus == 400 && currentLoadedUri?.let { raw ->
                val host = runCatching { Uri.parse(raw).host }.getOrNull()?.lowercase(java.util.Locale.ROOT)
                host == "googlevideo.com" || host?.endsWith(".googlevideo.com") == true
            } == true
            failureOperationId = operation
            debugLog { "onPlayerError code=${error.errorCodeName} httpStatus=$failureHttpStatus" }
            if ((failureStage == PlaybackFailureStage.Network || failureStage == PlaybackFailureStage.MediaTransport) &&
                bindPlatform && stallReviver.onPlaybackError(failureHttpStatus)
            ) return
            onFailed()
    }

    /** The analytics event carries the window of the actual decoder input, not the latest UI selection. */
    private var loadStartedAtMs = 0L
    private var loadWasPlaying = false
    private var loadStartPositionMs = 0L

    private val inputListener = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
        private fun operationFor(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime): Long? {
            if (eventTime.windowIndex !in 0 until eventTime.timeline.windowCount) return null
            val window = eventTime.timeline.getWindow(eventTime.windowIndex, androidx.media3.common.Timeline.Window())
            return (window.mediaItem.localConfiguration?.tag as? Long)?.takeIf { it == currentOperationId }
        }

        override fun onPlayerError(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            error: PlaybackException
        ) {
            val operation = operationFor(eventTime) ?: return
            handlePlayerError(operation, error)
        }

        override fun onPlaybackStateChanged(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            state: Int
        ) {
            if (state != Player.STATE_ENDED) return
            val operation = operationFor(eventTime) ?: return
            onEndedOperation?.invoke(operation) ?: onEnded()
        }

        override fun onAudioInputFormatChanged(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            format: androidx.media3.common.Format,
            decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
        ) {
            // A sample-rate change is what makes a source swap audible on Bluetooth: the sink has
            // to renegotiate, not just re-buffer. No URLs here, only the decoder's own view.
            debugLog {
                "audio input codec=${format.sampleMimeType} sr=${format.sampleRate} ch=${format.channelCount} " +
                    "sinceLoadMs=${if (loadStartedAtMs > 0L) android.os.SystemClock.elapsedRealtime() - loadStartedAtMs else -1L}"
            }
            val operation = operationFor(eventTime) ?: return
            publishAudioFormat(operation, format)
        }
    }

    @OptIn(UnstableApi::class)
    private fun applyEffectsNow() {
        effects.apply(player.audioSessionId, currentEqPreset)
        applyEffectiveVolume()
    }

    private fun applyEffectiveVolume() {
        val norm = normalizationGain(currentNormalize, currentLoudnessDb)
        player.volume = (baseVolume * norm).coerceIn(0f, 1f)
        onNormalizationChanged?.invoke(currentOperationId, currentNormalize, norm)
    }

    @OptIn(UnstableApi::class)
    private fun publishAudioFormat(operation: Long, fmt: androidx.media3.common.Format) {
        val mime = fmt.sampleMimeType.orEmpty().lowercase()
        val codec = when {
            "opus" in mime -> "OPUS"
            "mp4a" in mime || "aac" in mime -> "AAC"
            "vorbis" in mime -> "OGG"
            "flac" in mime -> "FLAC"
            "alac" in mime -> "ALAC"
            mime == "audio/raw" -> "PCM"
            "mpeg" in mime -> "MP3"
            else -> mime.substringAfter('/').uppercase().ifBlank { "AUDIO" }
        }
        val rawBitrate = when {
            fmt.averageBitrate > 0 -> fmt.averageBitrate
            fmt.bitrate > 0 -> fmt.bitrate
            else -> 0
        }
        val kbps = (rawBitrate / 1000).coerceAtLeast(0)
        val bitDepth = when (if (mime == "audio/raw") fmt.pcmEncoding else C.ENCODING_INVALID) {
            C.ENCODING_PCM_8BIT -> 8
            C.ENCODING_PCM_16BIT -> 16
            C.ENCODING_PCM_24BIT -> 24
            C.ENCODING_PCM_32BIT -> 32
            C.ENCODING_PCM_FLOAT -> 32
            else -> 0
        }
        onAudioFormatChanged?.invoke(
            operation,
            AudioStreamInfo(
                codec = codec,
                bitrateKbps = kbps,
                isOffline = lastLoadedOffline,
                sampleRateHz = fmt.sampleRate.coerceAtLeast(0),
                bitDepth = bitDepth,
                inputDetected = true
            )
        )
    }

    @OptIn(UnstableApi::class)
    fun setSkipSilence(enabled: Boolean) {
        if (enabled) discardLocalQaPair()
        player.skipSilenceEnabled = enabled
    }

    fun setLoudnessReference(operation: Long, db: Float?) {
        nextLoudnessReference = operation to db
    }

    fun setAudioEffects(preset: EqualizerPreset, normalizeLoudness: Boolean) {
        if (preset != EqualizerPreset.Off || normalizeLoudness) discardLocalQaPair()
        currentEqPreset = preset
        currentNormalize = normalizeLoudness
        applyEffectsNow()
    }

    init {
        player.addListener(listener)
        player.addAnalyticsListener(inputListener)
        if (bindPlatform) stallReviver.start()
        ensureServiceBound()
    }

    private fun ensureServiceBound() {
        if (!bindPlatform || controllerFuture != null) return
        runCatching {
            val token = SessionToken(appContext, ComponentName(appContext, WavePlaybackService::class.java))
            controllerFuture = MediaController.Builder(appContext, token).buildAsync()
        }
    }

    override fun load(uri: String) = load(uri, null, 0L)

    private fun isAllowedPlaybackUri(raw: String): Boolean {
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme == "https") return !uri.host.isNullOrBlank()
        if (scheme == "content") return LocalAudioScanner.isAllowedLocalMediaUri(raw)
        if (scheme == "file") {
            val path = uri.path ?: return false
            val audioDir = java.io.File(appContext.filesDir, "audio").canonicalFile
            val candidate = java.io.File(path).canonicalFile
            return candidate.parentFile == audioDir && candidate.isFile
        }
        return false
    }

    private fun buildMetadata(track: Track?): MediaMetadata = MediaMetadata.Builder().apply {
        if (track != null) {
            setTitle(track.title)
            setArtist(track.artistLabel.ifBlank { track.record.artist })
            setAlbumTitle(track.record.name)
            if (track.isPodcast) setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
            track.record.artworkUrl?.takeIf(String::isNotBlank)?.let { raw ->
                val upgraded = preferredArtworkUrl(raw, 544)
                val parsed = runCatching { Uri.parse(upgraded) }.getOrNull()
                if (parsed?.scheme.equals("https", ignoreCase = true) && !parsed?.host.isNullOrBlank()) {
                    setArtworkUri(parsed)
                }
            }
        }
    }.build()

    override fun load(uri: String, track: Track?) = load(uri, track, 0L)

    override fun load(uri: String, track: Track?, operationId: Long) {
        seekOpenGate.clear(nativeSeekMediaKey)
        nativeSeekMediaKey = null
        if (!isAllowedPlaybackUri(uri)) {
            failureOperationId = operationId
            failureStage = PlaybackFailureStage.LocalPolicy
            onFailed()
            return
        }
        pendingSeekMs = null
        failureHttpStatus = 0
        failureStage = PlaybackFailureStage.Unknown
        failureWasRangeRequest = false
        failureRetryAfterMs = null
        failureOperationId = 0L
        currentOperationId = operationId
        currentLoadedUri = uri
        lastLoadedOffline = Uri.parse(uri).scheme?.lowercase() in setOf("file", "content")
        currentLoudnessDb = nextLoudnessReference?.takeIf { it.first == operationId }?.second
        nextLoudnessReference = null
        stallReviver.onMediaLoaded()
        // Every start is watched, not only the ones that follow a network transition: a stuck
        // start on stable Wi-Fi used to have no observer at all. The operation id keeps a late load
        // for a superseded track from disarming the watchdog of the one now playing.
        stallReviver.onTrackStart(operationId)
        ensureServiceBound()
        player.setAudioAttributes(playbackAudioAttributes(track?.isPodcast == true), true)
        applyEffectiveVolume()
        queuedUpcoming = null
        // A stable key per track lets the on-disk cache serve seeks/replays without reopening
        // the expiring URL. The same key is used by NativeSeekOpenGate for native URLs.
        val cacheKey = cacheKeyFor(uri, track)
        nativeSeekMediaKey = cacheKey?.takeIf { !NewPipeUrlRegistry.contains(uri) }
        val item = audioMediaItem(uri, track, operationId, cacheKey)
        // Open for the swap measurement: replacing the playing item is the same mechanism a
        // mid-song upgrade would use, so the time to READY and the decoder format it lands on are
        // what that upgrade would cost. Off unless DIAG_LOG is compiled in.
        loadStartedAtMs = android.os.SystemClock.elapsedRealtime()
        loadWasPlaying = player.isPlaying
        loadStartPositionMs = player.currentPosition
        debugLog {
            "transport load scheme=${Uri.parse(uri).scheme} wasPlaying=$loadWasPlaying " +
                "atMs=$loadStartPositionMs"
        }
        val pair = stagedLocalPair?.takeIf { it.first.operation == operationId && it.first.uri == uri }
        stagedLocalPair = null
        activeLocalPair = pair
        if (pair == null) player.setMediaItem(item) else player.setMediaItems(listOf(
            item, audioMediaItem(pair.second.uri, pair.second.track, pair.second.operation)
        ))
        player.prepare()
    }

    private fun audioMediaItem(uri: String, track: Track?, operation: Long, mediaKey: String? = null): MediaItem {
        val itemUri = if (virtualizeStreamUris && track != null && uri.startsWith("https://", ignoreCase = true)) {
            WaveStreamUriRegistry.rememberIfAbsent(track.id, uri)
            WaveStreamUriRegistry.virtualForTrack(track.id)
        } else uri
        return MediaItem.Builder().setUri(itemUri).setTag(operation).setCustomCacheKey(mediaKey)
            .apply { StreamManifestRegistry.mimeTypeFor(uri)?.let(::setMimeType) }
            .setMediaMetadata(buildMetadata(track)).build()
    }

    override fun play() {
        expectedPlayWhenReady = true
        ensureServiceBound()
        player.play()
    }

    override fun pause() {
        expectedPlayWhenReady = false
        player.pause()
    }
    override fun clearSession() {
        queuedUpcoming = null
        seekOpenGate.clear(nativeSeekMediaKey)
        nativeSeekMediaKey = null
        discardLocalQaPair()
        pause()
        currentOperationId = 0L
        currentLoadedUri = null
        pendingSeekMs = null
        nextLoudnessReference = null
        currentLoudnessDb = null
        player.clearMediaItems()
    }

    override fun seekTo(ms: Long) {
        pendingSeekMs = ms.coerceAtLeast(0L)
        nativeSeekMediaKey?.let { seekOpenGate.arm(it, ms) }
        player.seekTo(ms)
    }
    override fun setSpeed(speed: Float) { player.setPlaybackSpeed(speed.coerceIn(0.5f, 3f)) }
    override fun setVolume(volume: Float) {
        baseVolume = volume.coerceIn(0f, 1f)
        applyEffectiveVolume()
    }

    /** Detaches the UI/model from the shared player without pausing or clearing playback. */
    fun detach() {
        queuedUpcoming = null
        seekOpenGate.clear(nativeSeekMediaKey)
        nativeSeekMediaKey = null
        discardLocalQaPair()
        stallReviver.release()
        player.removeListener(listener)
        player.removeAnalyticsListener(inputListener)
        if (bindPlatform) {
            PlaybackServiceBridge.onSkipNext = null
            PlaybackServiceBridge.onSkipPrevious = null
            PlaybackServiceBridge.onSetPlaying = null
        }
        effects.release()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }

    override fun release() {
        detach()
        player.pause()
    }

    companion object {
        /** In-process QA only: allow local HTTPS with external network disabled and no device session. */
        internal fun forHttpsLab(context: Context, player: ExoPlayer, gate: NativeSeekOpenGate): Media3Transport {
            check(BuildConfig.DEBUG && BuildConfig.QA_AUDIT && BuildConfig.QA_BLOCK_MUZO &&
                BuildConfig.QA_BLOCK_GEMINI && context.packageName == "com.wave.music.synctest")
            return Media3Transport(context, player, gate, bindPlatform = false, virtualizeStreamUris = false)
        }
    }
}

internal fun isNativeGoogleVideoUri(uri: Uri): Boolean {
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase(java.util.Locale.ROOT) ?: return false
    return host == "googlevideo.com" || host.endsWith(".googlevideo.com")
}

/**
 * Compatibility name for Wave's YouTube media source. The actual behavior is Barr-Music's
 * [ChunkedDataSource]: DataSpec positions become HTTP Range requests, `clen` is the public total,
 * and the headers of the issuing client are applied to every ranged open.
 */
@OptIn(UnstableApi::class)
internal class ChunkedYouTubeDataSource(
    context: Context,
    httpFactory: HttpDataSource.Factory = YOUTUBE_HTTP_FACTORY,
    seekOpenGate: NativeSeekOpenGate? = null,
) : DataSource {
    private val source: DataSource = NativeSeekOpenGuardedDataSource(
        ChunkedDataSource(
            upstream = YouTubeHeaderDataSource(httpFactory.createDataSource()),
            chunkBytes = STREAM_CHUNK_BYTES,
            onRefused = { url, code -> YouTubeStreamResolver.onPlaybackRefused(url, code) },
        ),
        seekOpenGate,
    )

    override fun addTransferListener(transferListener: TransferListener) = source.addTransferListener(transferListener)

    /**
     * Resolves the virtual stream identity before anything network-facing sees it.
     *
     * [Media3Transport] stores `wave-stream://track?id=…` on the player whenever the URL is https
     * (`audioMediaItem`), and in the app the resolver sits one layer out, in
     * [ProviderAudioDataSource]. A player built without that layer — the HTTPS lab in
     * `QaSeekHttpsTest` — handed the virtual URI straight to OkHttp, which answered
     * `Malformed URL` because the scheme is not http(s); the nine tests of that class had been
     * failing on exactly that. Resolving here is idempotent: a concrete URL passes through
     * unchanged, so the app's path keeps its single owner, and a virtual identity that was never
     * resolved fails by name instead of as a scheme complaint from a third-party library.
     */
    override fun open(dataSpec: DataSpec): Long {
        val raw = dataSpec.uri.toString()
        val resolved = WaveStreamUriRegistry.resolve(raw) ?: throw IOException("unresolved virtual stream")
        val spec = if (resolved == raw) dataSpec else dataSpec.buildUpon().setUri(Uri.parse(resolved)).build()
        return source.open(spec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = source.read(buffer, offset, length)
    override fun getUri(): Uri? = source.uri
    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
    override fun close() = source.close()

    internal companion object {
        const val STREAM_CHUNK_BYTES = 1L * 1024 * 1024

        // No factory-level User-Agent: it would override the per-request one chosen from the URL's client.
        // Same Dns as the InnerTube client so the connection family matches the `ip=` the URL was issued for.
        private val YOUTUBE_HTTP_CLIENT: okhttp3.OkHttpClient =
            YOUTUBE_HTTP.newBuilder()
                .followSslRedirects(false)
                .debugConnectionListener()
                .build()

        val YOUTUBE_HTTP_FACTORY: HttpDataSource.Factory = OkHttpDataSource.Factory(YOUTUBE_HTTP_CLIENT)

        fun evictConnectionPool() {
            runCatching { YOUTUBE_HTTP_CLIENT.connectionPool.evictAll() }
            runCatching { YOUTUBE_HTTP.connectionPool.evictAll() }
        }
    }
}
