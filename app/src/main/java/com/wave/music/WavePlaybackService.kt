package com.wave.music

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared bridge between [Media3Transport] / [MusicModel] and [WavePlaybackService].
 * Keeps a single ExoPlayer instance so notification, lock screen, Bluetooth, Widget, Android Auto, and UI stay in lockstep.
 */
internal object PlaybackServiceBridge {
    @Volatile var onSkipNext: (() -> Unit)? = null
    @Volatile var onSkipPrevious: (() -> Unit)? = null
    @Volatile var onSetPlaying: ((Boolean) -> Unit)? = null
    @Volatile var onPlayTrackById: ((String) -> Unit)? = null
    @Volatile var onToggleLike: (() -> Unit)? = null
    @Volatile var onSeekBySeconds: ((Int) -> Unit)? = null
    /** Whether the current track is in favourites; drives the heart custom action. */
    val currentLiked = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Live synced lyric line mirrored through MediaSession metadata (for notifications / compatible islands). */
    val liveLyricsEnabled = kotlinx.coroutines.flow.MutableStateFlow(false)
    val liveLyricLine = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    @Volatile private var sharedPlayer: ExoPlayer? = null
    internal val nativeSeekOpenGate = NativeSeekOpenGate()

    // In-process instrumentation seam; not an intent, preference, or selectable runtime feature.
    @OptIn(UnstableApi::class)
    private object QaProbeSlot {
        @Volatile var sink: TeeAudioProcessor.AudioBufferSink? = null
    }

    @OptIn(UnstableApi::class)
    fun setQaPcmSink(context: Context, sink: TeeAudioProcessor.AudioBufferSink?) = synchronized(this) {
        check(BuildConfig.DEBUG && BuildConfig.QA_AUDIT && context.packageName == "com.wave.music.synctest")
        check(sharedPlayer == null)
        QaProbeSlot.sink = sink
    }

    @OptIn(UnstableApi::class)
    fun player(context: Context): ExoPlayer {
        sharedPlayer?.let { return it }
        return synchronized(this) {
            val appCtx = context.applicationContext
            WaveAudioCache.init(appCtx)
            val renderersFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(appCtx) {
                init {
                    setMediaCodecSelector(UnsafePlatformDecoders.selector)
                    setEnableDecoderFallback(true)
                }
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean
                ): androidx.media3.exoplayer.audio.AudioSink {
                    val probe = if (BuildConfig.DEBUG && BuildConfig.QA_AUDIT) QaProbeSlot.sink else null
                    val processors: Array<AudioProcessor> = if (probe == null) {
                        arrayOf(ParametricEqProcessor.shared)
                    } else {
                        arrayOf(ParametricEqProcessor.shared, TeeAudioProcessor(probe))
                    }
                    return androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                        .setAudioProcessors(processors)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .build()
                }
            }
            sharedPlayer ?: ExoPlayer.Builder(appCtx, renderersFactory)
                .setMediaSourceFactory(
                    DefaultMediaSourceFactory(WaveAudioCache.dataSourceFactory(appCtx, nativeSeekOpenGate))
                        .setLoadErrorHandlingPolicy(NativeSeekOpenErrorPolicy(nativeSeekOpenGate))
                )
                .setLoadControl(
                    DefaultLoadControl.Builder()
                        .setBufferDurationsMs(
                            DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                            15 * 60 * 1000,
                            500,
                            2_000
                        )
                        .setTargetBufferBytes(8 * 1024 * 1024)
                        .setBackBuffer(30_000, true)
                        .build()
                )
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    true
                )
                .setHandleAudioBecomingNoisy(true)
                .build()
                .also { sharedPlayer = it }
        }
    }

    fun releasePlayer() {
        WavePlaybackRuntime.dispose()
        synchronized(this) {
            sharedPlayer?.release()
            sharedPlayer = null
        }
    }
}

@OptIn(UnstableApi::class)
class WavePlaybackService : MediaLibraryService() {
    private var mediaLibrarySession: MediaLibrarySession? = null
    private var sessionFacade: StableSessionPlayer? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val likeCommand = SessionCommand(ACTION_LIKE, Bundle.EMPTY)
    private val backCommand = SessionCommand(ACTION_BACK_15, Bundle.EMPTY)
    private val forwardCommand = SessionCommand(ACTION_FORWARD_30, Bundle.EMPTY)

    private val metadataListener = object : Player.Listener {
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = refreshButtons()
    }
    private var activeLyricLine: String? = null
    private var delegatePlayer: ForwardingPlayer? = null
    private val delegateListeners = java.util.concurrent.CopyOnWriteArraySet<Player.Listener>()

    /**
     * Minimal background safety net when no MusicModel is attached (Activity destroyed while the
     * service keeps playing). A transient/cache failure gets two bounded in-place replays with the
     * same item, discarding a poisoned cache entry on parser/EOF faults; a full URL re-resolution
     * still belongs to the attached playback model.
     */
    private var fallbackPlayer: ExoPlayer? = null
    private var fallbackJob: Job? = null
    private var fallbackKey: String? = null
    private var fallbackAttempts = 0
    private val serviceFallbackListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            fallbackJob?.cancel()
            fallbackJob = null
            fallbackKey = null
            fallbackAttempts = 0
        }

        override fun onPlayerError(error: PlaybackException) {
            if (PlaybackServiceBridge.onSetPlaying != null) return
            val player = fallbackPlayer ?: return
            val item = player.currentMediaItem ?: return
            val key = item.localConfiguration?.customCacheKey ?: item.mediaId.ifBlank { "" }
            if (key != fallbackKey) {
                fallbackKey = key
                fallbackAttempts = 0
            }
            if (fallbackAttempts >= 2) return
            val attempt = ++fallbackAttempts
            val position = player.currentPosition.coerceAtLeast(0L)
            val wasPlaying = player.playWhenReady
            val itemUri = item.localConfiguration?.uri?.toString()
            val concreteUri = itemUri?.let { WaveStreamUriRegistry.resolve(it) } ?: itemUri
            val httpCode = generateSequence(error as Throwable) { it.cause }.take(24)
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
            val cacheFault = generateSequence(error as Throwable) { it.cause }.take(24).any {
                it is ParserException || it is java.io.EOFException ||
                    it.javaClass.simpleName.contains("UnexpectedLoaderException")
            }
            fallbackJob?.cancel()
            fallbackJob = uiScope.launch {
                delay(if (attempt == 1) 500L else 2_000L)
                if (PlaybackServiceBridge.onSetPlaying != null) return@launch
                if (player.currentMediaItem?.localConfiguration?.uri?.toString() != itemUri) return@launch
                if (cacheFault && key.isNotBlank()) {
                    withContext(Dispatchers.IO) { WaveAudioCache.discard(key) }
                }
                val shouldRefresh = !concreteUri.isNullOrBlank() && (httpCode == 403 || httpCode == 410 || attempt == 2)
                if (shouldRefresh) {
                    val refreshed = withContext(Dispatchers.IO) {
                        runCatching {
                            runBlocking { WavePlaybackRefresh.refreshUrl(concreteUri!!, httpCode ?: 0) }
                        }.getOrNull()
                    }
                    if (PlaybackServiceBridge.onSetPlaying != null) return@launch
                    val virtual = itemUri?.let(WaveStreamUriRegistry::isVirtual) == true
                    if (!virtual && !refreshed.isNullOrBlank() && refreshed != concreteUri &&
                        player.currentMediaItem?.localConfiguration?.uri?.toString() == itemUri
                    ) {
                        val currentIndex = player.currentMediaItemIndex
                        player.replaceMediaItem(currentIndex, item.buildUpon().setUri(Uri.parse(refreshed)).build())
                    }
                }
                player.seekTo(position)
                player.prepare()
                if (wasPlaying) player.play()
            }
        }
    }

    private fun refreshButtons() {
        val session = mediaLibrarySession ?: return
        val liked = PlaybackServiceBridge.currentLiked.value
        val buttons = mutableListOf<CommandButton>()
        if (session.player.mediaMetadata.mediaType == MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE) {
            buttons += CommandButton.Builder(CommandButton.ICON_SKIP_BACK_15)
                .setSessionCommand(backCommand).setDisplayName(getString(R.string.skip_back_15)).build()
            buttons += CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30)
                .setSessionCommand(forwardCommand).setDisplayName(getString(R.string.skip_forward_30)).build()
        }
        buttons += CommandButton.Builder(if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
            .setSessionCommand(likeCommand)
            .setDisplayName(getString(if (liked) R.string.remove_favorite else R.string.add_favorite)).build()
        session.setMediaButtonPreferences(buttons)
    }

    companion object {
        private const val ACTION_LIKE = "com.wave.music.action.LIKE"
        private const val ACTION_BACK_15 = "com.wave.music.action.BACK_15"
        private const val ACTION_FORWARD_30 = "com.wave.music.action.FORWARD_30"
        private const val ROOT_ID = "wave_root"
        private const val FAVORITES_ID = "wave_favorites"
        private const val RECENT_ID = "wave_recent"
        private const val DOWNLOADS_ID = "wave_downloads"
    }

    override fun onCreate() {
        super.onCreate()
        val provider = DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_wave_notification)
        }
        setMediaNotificationProvider(provider)

        val basePlayer = PlaybackServiceBridge.player(this)
        fallbackPlayer = basePlayer
        basePlayer.addListener(serviceFallbackListener)
        // The service bridge keeps the UI queue model in sync while a model is attached; when the
        // model detaches, the native ExoPlayer queue window (current + pre-resolved next) takes
        // over so background/Bluetooth/Android Auto controls keep working.
        val delegate = object : ForwardingPlayer(basePlayer) {
            override fun play() {
                val cb = PlaybackServiceBridge.onSetPlaying
                if (cb != null) cb(true) else super.play()
            }

            override fun pause() {
                val cb = PlaybackServiceBridge.onSetPlaying
                if (cb != null) cb(false) else super.pause()
            }

            override fun seekToNext() {
                val cb = PlaybackServiceBridge.onSkipNext
                if (cb != null) cb() else super.seekToNextMediaItem()
            }

            override fun seekToNextMediaItem() {
                val cb = PlaybackServiceBridge.onSkipNext
                if (cb != null) cb() else super.seekToNextMediaItem()
            }

            override fun seekToPrevious() {
                val cb = PlaybackServiceBridge.onSkipPrevious
                if (cb != null) cb() else super.seekToPreviousMediaItem()
            }

            override fun seekToPreviousMediaItem() {
                val cb = PlaybackServiceBridge.onSkipPrevious
                if (cb != null) cb() else super.seekToPreviousMediaItem()
            }

            // The shared ExoPlayer belongs to PlaybackServiceBridge, never to the session facade.
            override fun release() = Unit

            override fun addListener(listener: Player.Listener) {
                delegateListeners.add(listener)
                super.addListener(listener)
            }

            override fun removeListener(listener: Player.Listener) {
                delegateListeners.remove(listener)
                super.removeListener(listener)
            }

            override fun getMediaMetadata(): MediaMetadata {
                val base = super.getMediaMetadata()
                val line = activeLyricLine
                if (line.isNullOrBlank()) return base
                if (base.mediaType == MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE) return base
                return base.buildUpon()
                    .setArtist("♪ $line")
                    .setSubtitle(line)
                    .setDisplayTitle(base.title)
                    .build()
            }
        }
        delegatePlayer = delegate
        val facade = StableSessionPlayer(delegate).also { sessionFacade = it }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val callback = object : MediaLibrarySession.Callback {
            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo
            ): MediaSession.ConnectionResult {
                val isSelf = controller.packageName == packageName
                val isSystem = session.isMediaNotificationController(controller) ||
                    session.isAutoCompanionController(controller) ||
                    session.isAutomotiveController(controller)
                if (!isSelf && !isSystem) {
                    return MediaSession.ConnectionResult.reject()
                }
                val baseCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                val restricted = if (isSelf) baseCommands else baseCommands.buildUpon()
                    .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                    .remove(Player.COMMAND_SET_PLAYLIST_METADATA)
                    .build()
                val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                    .add(likeCommand).add(backCommand).add(forwardCommand).build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(sessionCommands)
                    .setAvailablePlayerCommands(restricted)
                    .build()
            }

            override fun onCustomCommand(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand,
                args: Bundle
            ): ListenableFuture<SessionResult> {
                when (customCommand.customAction) {
                    ACTION_LIKE -> PlaybackServiceBridge.onToggleLike?.invoke()
                    ACTION_BACK_15 -> PlaybackServiceBridge.onSeekBySeconds?.invoke(-15)
                    ACTION_FORWARD_30 -> PlaybackServiceBridge.onSeekBySeconds?.invoke(30)
                    else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }

            override fun onGetLibraryRoot(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                params: LibraryParams?
            ): ListenableFuture<LibraryResult<MediaItem>> {
                val root = MediaItem.Builder()
                    .setMediaId(ROOT_ID)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle("Wave")
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                            .build()
                    )
                    .build()
                return Futures.immediateFuture(LibraryResult.ofItem(root, params))
            }

            override fun onGetChildren(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                parentId: String,
                page: Int,
                pageSize: Int,
                params: LibraryParams?
            ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                if (parentId == ROOT_ID) {
                    val folders = ImmutableList.of(
                        browsableFolder(FAVORITES_ID, getString(R.string.favorites), MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                        browsableFolder(RECENT_ID, getString(R.string.home_quick_grid), MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
                        browsableFolder(DOWNLOADS_ID, getString(R.string.downloads), MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
                    )
                    return Futures.immediateFuture(LibraryResult.ofItemList(folders, params))
                }
                val future = com.google.common.util.concurrent.SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
                serviceScope.launch {
                    val items = runCatching {
                        val dao = LocalLibrary.get(applicationContext, emptySet()).dao()
                        val tracks: List<Track> = when (parentId) {
                            FAVORITES_ID -> dao.favorites().first().mapNotNull { it.snapshot?.let(::libraryTrack) }
                            RECENT_ID -> dao.history().first().map { libraryTrack(it.snapshot) }
                            DOWNLOADS_ID -> OfflineDownloadManager.readOnlyTracks(applicationContext.filesDir)
                            else -> emptyList()
                        }
                        tracks.take(40).map { toAutoMediaItem(it) }
                    }.getOrDefault(emptyList())
                    future.set(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
                }
                return future
            }

            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>
            ): ListenableFuture<MutableList<MediaItem>> {
                val firstId = mediaItems.firstOrNull()?.mediaId
                if (!firstId.isNullOrBlank()) {
                    PlaybackServiceBridge.onPlayTrackById?.invoke(firstId)
                }
                return Futures.immediateFuture(mutableListOf())
            }
        }

        mediaLibrarySession = MediaLibrarySession.Builder(this, facade, callback)
            .setSessionActivity(contentIntent)
            .build()
        basePlayer.addListener(metadataListener)
        uiScope.launch { PlaybackServiceBridge.currentLiked.collect { refreshButtons() } }
        uiScope.launch {
            kotlinx.coroutines.flow.combine(
                PlaybackServiceBridge.liveLyricsEnabled,
                PlaybackServiceBridge.liveLyricLine
            ) { enabled, line -> if (enabled) line else null }
                .collect { line -> applyLiveLyricMetadata(basePlayer, line) }
        }
    }

    private fun applyLiveLyricMetadata(player: ExoPlayer, lyricLine: String?) {
        val cleaned = lyricLine?.trim()?.takeIf(String::isNotBlank)
        if (cleaned == activeLyricLine) return
        activeLyricLine = cleaned
        val current = player.playlistMetadata
        val next = if (cleaned != null) {
            current.buildUpon().setSubtitle(cleaned).build()
        } else {
            current.buildUpon().setSubtitle(null).build()
        }
        if (next != current) {
            player.playlistMetadata = next
        }
        val merged = delegatePlayer?.mediaMetadata ?: player.mediaMetadata
        delegateListeners.forEach { listener ->
            runCatching { listener.onMediaMetadataChanged(merged) }
        }
    }

    private fun browsableFolder(id: String, title: String, type: Int): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(type)
                    .build()
            )
            .build()

    private fun toAutoMediaItem(track: Track): MediaItem =
        MediaItem.Builder()
            .setMediaId(track.id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artistLabel)
                    .setAlbumTitle(track.record.name)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .apply {
                        track.record.artworkUrl?.takeIf { it.startsWith("https://") }?.let {
                            setArtworkUri(Uri.parse(preferredArtworkUrl(it, 544)))
                        }
                    }
                    .build()
            )
            .build()

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaLibrarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaLibrarySession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        fallbackJob?.cancel()
        fallbackJob = null
        fallbackPlayer?.removeListener(serviceFallbackListener)
        fallbackPlayer = null
        WavePlaybackRefresh.clear()
        serviceScope.cancel()
        uiScope.cancel()
        mediaLibrarySession?.player?.removeListener(metadataListener)
        mediaLibrarySession?.release()
        mediaLibrarySession = null
        sessionFacade?.release()
        sessionFacade = null
        super.onDestroy()
    }
}
