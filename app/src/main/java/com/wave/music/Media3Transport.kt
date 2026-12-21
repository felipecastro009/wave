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
    private val bindPlatform: Boolean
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
            ?.let { "wave-audio:" + (track?.id?.takeIf(String::isNotBlank) ?: uri.hashCode().toString()) }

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
        onRecoveryRequested = { status -> onRecoveryRequested?.invoke(status) }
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
            if (state == Player.STATE_READY) {
                pendingSeekMs?.let { target ->
                    if (seekTargetReached(player.currentPosition, target)) {
                        pendingSeekMs = null
                        seekOpenGate.clear(nativeSeekMediaKey)
                    }
                }
                applyEffectsNow()
            }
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
            android.util.Log.e("WavePlayer", "PlaybackException: ${error.errorCodeName} (${error.cause?.javaClass?.simpleName})")
            val causes = generateSequence<Throwable>(error) { it.cause }.take(24).toList()
            val invalidResponse = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
            failureHttpStatus = invalidResponse?.responseCode ?: 0
            failureStage = playbackFailureStage(error.errorCode, invalidResponse != null,
                causes.any { it is MediaRangeException || it is java.io.EOFException })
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
        ensureServiceBound()
        player.setAudioAttributes(playbackAudioAttributes(track?.isPodcast == true), true)
        applyEffectiveVolume()
        queuedUpcoming = null
        // A stable key per track lets the on-disk cache serve seeks/replays without reopening
        // the expiring URL. The same key is used by NativeSeekOpenGate for native URLs.
        val cacheKey = cacheKeyFor(uri, track)
        nativeSeekMediaKey = cacheKey?.takeIf { !NewPipeUrlRegistry.contains(uri) }
        val item = audioMediaItem(uri, track, operationId, cacheKey)
        val pair = stagedLocalPair?.takeIf { it.first.operation == operationId && it.first.uri == uri }
        stagedLocalPair = null
        activeLocalPair = pair
        if (pair == null) player.setMediaItem(item) else player.setMediaItems(listOf(
            item, audioMediaItem(pair.second.uri, pair.second.track, pair.second.operation)
        ))
        player.prepare()
    }

    private fun audioMediaItem(uri: String, track: Track?, operation: Long, mediaKey: String? = null): MediaItem =
        MediaItem.Builder().setUri(uri).setTag(operation).setCustomCacheKey(mediaKey)
            .apply { StreamManifestRegistry.mimeTypeFor(uri)?.let(::setMimeType) }
            .setMediaMetadata(buildMetadata(track)).build()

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
            return Media3Transport(context, player, gate, bindPlatform = false)
        }
    }
}

internal fun isNativeGoogleVideoUri(uri: Uri): Boolean {
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase(java.util.Locale.ROOT) ?: return false
    return host == "googlevideo.com" || host.endsWith(".googlevideo.com")
}

/**
 * Media3 [DataSource] that splits requests to `*.googlevideo.com` into 512 KB HTTP Range chunks
 * (returning HTTP 206 cleanly on native visionOS / ANDROID_VR streams without JS signature solving)
 * while delegating local `file://` and other URIs untouched to [DefaultDataSource].
 * Each chunk is fetched with the User-Agent of the client that issued the URL (`c=` query parameter).
 */
@UnstableApi
internal class ChunkedYouTubeDataSource(
    context: Context,
    private val httpFactory: HttpDataSource.Factory = YOUTUBE_HTTP_FACTORY,
    private val seekOpenGate: NativeSeekOpenGate? = null
) : DataSource {
    private val appContext = context.applicationContext
    private val httpSource: HttpDataSource = httpFactory.createDataSource()
    private val fallbackSource: DefaultDataSource = DefaultDataSource(
        appContext,
        httpFactory.createDataSource().also { it.setRequestProperty("User-Agent", YtClientIdentity.visionOsUa(YtClientIdentity.currentGl())) }
    )

    private var chunked = false
    private var baseSpec: DataSpec? = null
    private var currentPos = 0L
    private var requestedEnd = C.LENGTH_UNSET.toLong()
    private var chunkRemaining = 0L
    private var httpOpen = false
    private var fallbackOpen = false
    private var emptyChunks = 0

    class Factory(private val context: Context) : DataSource.Factory {
        override fun createDataSource(): DataSource = ChunkedYouTubeDataSource(context)
    }

    override fun addTransferListener(transferListener: TransferListener) {
        httpSource.addTransferListener(transferListener)
        fallbackSource.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        if (!isNativeGoogleVideoUri(dataSpec.uri)) {
            chunked = false
            fallbackOpen = true
            return fallbackSource.open(dataSpec)
        }
        chunked = true
        baseSpec = dataSpec
        currentPos = dataSpec.position
        emptyChunks = 0
        val unset = C.LENGTH_UNSET.toLong()
        val clen = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()
        requestedEnd = when {
            dataSpec.length != unset && clen != null -> minOf(dataSpec.position + dataSpec.length, clen)
            dataSpec.length != unset -> dataSpec.position + dataSpec.length
            clen != null -> clen
            else -> unset
        }
        val seek = seekOpenGate?.atOpen(dataSpec)
        try {
            if (!openNextChunk()) return 0L
        } catch (error: IOException) {
            if (seek != null) throw NativeSeekOpenFailure(seek, error)
            throw error
        }
        // The first chunk's Content-Range may reveal the document size when `clen` was absent.
        return if (requestedEnd != unset) (requestedEnd - dataSpec.position).coerceAtLeast(0L) else unset
    }

    private fun openNextChunk(): Boolean {
        val spec = baseSpec ?: return false
        val unset = C.LENGTH_UNSET.toLong()
        if (requestedEnd != unset && currentPos >= requestedEnd) return false
        val chunkLimit = YouTubePlayerClient.rangeBytesFor(spec.uri.toString())
        val chunkSize = if (chunkLimit == Long.MAX_VALUE) CHUNK_SIZE else chunkLimit
        val chunkLen = if (requestedEnd != unset) minOf(chunkSize, requestedEnd - currentPos) else chunkSize
        if (chunkLen <= 0L) return false
        val endByte = currentPos + chunkLen - 1L
        // Any `range` already in the URL is replaced, never duplicated.
        val rangedUri = Uri.parse(googleVideoRangeUrl(spec.uri.toString(), currentPos, endByte))
        val chunkSpec = spec.buildUpon()
            .setUri(rangedUri)
            .setPosition(0L)
            .setLength(C.LENGTH_UNSET.toLong())
            .build()
        httpSource.clearAllRequestProperties()
        YouTubePlayerClient.mediaHeadersFor(spec.uri.toString()).forEach { (name, value) ->
            httpSource.setRequestProperty(name, value)
        }
        val opened = try {
            httpSource.open(chunkSpec)
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            httpOpen = false
            // A generic 416 is not proof of end of input. It is EOF only when the response itself
            // confirms the document size and the requested position is at/past that size.
            if (e.responseCode == 416) {
                val range = parseContentRange(
                    e.headerFields.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
                        ?.value?.firstOrNull()
                )
                val total = range?.total
                if (total != null && currentPos >= total) {
                    requestedEnd = total
                    return false
                }
            }
            throw e
        } catch (t: Throwable) {
            httpOpen = false
            runCatching { httpSource.close() }
            throw t
        }
        httpOpen = true
        val headers = httpSource.responseHeaders
        val contentRange = parseContentRange(
            headers.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }?.value?.firstOrNull()
        )
        if (contentRange?.start != null && contentRange.start != currentPos) {
            closeHttpOnly()
            throw MediaRangeException("Range response starts at ${contentRange.start}, expected $currentPos")
        }
        if (contentRange?.start == null && currentPos > 0L) {
            closeHttpOnly()
            throw MediaRangeException("Range request was ignored at position $currentPos")
        }
        val total = contentRange?.total
        if (total != null) {
            requestedEnd = if (requestedEnd == unset) total else minOf(requestedEnd, total)
        } else if (requestedEnd == unset && currentPos == 0L && opened != unset && opened < chunkLen) {
            // A full (non-range) response at position zero is legitimate; its length is the
            // document size. A short body at a non-zero position was rejected above.
            requestedEnd = opened
        }
        chunkRemaining = if (opened != unset) minOf(opened, chunkLen) else chunkLen
        return true
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!chunked) return fallbackSource.read(buffer, offset, length)
        if (length == 0) return 0
        while (true) {
            if (chunkRemaining == 0L || !httpOpen) {
                closeHttpOnly()
                if (!openNextChunk()) return C.RESULT_END_OF_INPUT
            }
            val read = try {
                httpSource.read(buffer, offset, length)
            } catch (t: Throwable) {
                closeHttpOnly()
                throw t
            }
            if (read == C.RESULT_END_OF_INPUT) {
                closeHttpOnly()
                if (requestedEnd != C.LENGTH_UNSET.toLong() && currentPos >= requestedEnd) {
                    return C.RESULT_END_OF_INPUT
                }
                emptyChunks++
                if (emptyChunks > MAX_EMPTY_CHUNKS) {
                    throw MediaRangeException("Empty range response at $currentPos")
                }
                if (!openNextChunk()) return C.RESULT_END_OF_INPUT
                continue
            }
            if (read > 0) emptyChunks = 0
            currentPos += read
            if (chunkRemaining != C.LENGTH_UNSET.toLong()) {
                chunkRemaining = (chunkRemaining - read).coerceAtLeast(0L)
            }
            return read
        }
    }

    override fun getUri(): Uri? = if (chunked) httpSource.uri ?: baseSpec?.uri else fallbackSource.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (chunked) httpSource.responseHeaders else fallbackSource.responseHeaders

    private fun closeHttpOnly() {
        if (httpOpen) {
            httpOpen = false
            runCatching { httpSource.close() }
        }
    }

    override fun close() {
        closeHttpOnly()
        if (fallbackOpen) {
            fallbackOpen = false
            runCatching { fallbackSource.close() }
        }
        baseSpec = null
        chunkRemaining = 0L
        emptyChunks = 0
        requestedEnd = C.LENGTH_UNSET.toLong()
        chunked = false
    }

    internal companion object {
        const val CHUNK_SIZE = 512L * 1024L
        private const val MAX_EMPTY_CHUNKS = 2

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
