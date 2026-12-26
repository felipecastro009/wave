// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The transports a connection can report; only the first three answer the "may I use lossless" question. */
internal enum class ConnectionTransport { Wifi, Ethernet, Cellular, Vpn }

/**
 * "Lossless only on Wi-Fi" asks this question.
 *
 * A VPN replaces the active network: its capabilities carry [ConnectionTransport.Vpn] alone and
 * never Wi-Fi, so reading only the active network told a user who is on Wi-Fi behind a VPN that
 * lossless was network-restricted — the exact opposite of what they configured. Under a VPN the
 * network that carries the tunnel is still connected, so [connected] is consulted for a local
 * transport; a tunnel over mobile data finds no Wi-Fi there and still answers false.
 *
 * `NetworkCapabilities.getUnderlyingNetworks()` is API 31+ and `getLinkProperties` does not expose
 * the underlying network at all, so the connected-network list is the API-26-safe route. It can be
 * optimistic only in the narrow case of a Wi-Fi network that is connected but not carrying the
 * tunnel, which is why a VPN never counts as "not Wi-Fi" on its own.
 */
internal fun isWifiOrEthernet(
    active: Set<ConnectionTransport>,
    connected: List<Set<ConnectionTransport>>
): Boolean {
    fun Set<ConnectionTransport>.isLocal() =
        ConnectionTransport.Wifi in this || ConnectionTransport.Ethernet in this
    if (active.isLocal()) return true
    if (ConnectionTransport.Vpn !in active) return false
    return connected.any { it.isLocal() && ConnectionTransport.Vpn !in it }
}

/**
 * Process-scoped resolution and recovery environment for the playback runtime.
 *
 * It owns the app-level source graph (YouTube Music, NewPipe, Qobuz, Muzo, downloads, local files),
 * the resolved-url maps and the transparent refresh bridge. Keeping this independent from a
 * [MusicModel] means background recovery, prefetch and autoplay never retain a destroyed UI model.
 */
internal class WavePlaybackResolver(
    application: Application,
    ytmEnabled: Boolean,
) : WavePlaybackEnvironment {
    private val app: Application = application.applicationContext as Application
    private val sharesProcessRegistry = ytmEnabled
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val homePreferences = app.getSharedPreferences("home_preferences", 0)

    private val _market = MutableStateFlow(homePreferences.getString("market", "BR").orEmpty())
    val market: StateFlow<String> = _market.asStateFlow()
    internal val marketFlow: MutableStateFlow<String> get() = _market

    private val _audioQuality = MutableStateFlow(
        runCatching { AudioQuality.valueOf(homePreferences.getString("audio_quality", AudioQuality.High.name).orEmpty()) }
            .getOrDefault(AudioQuality.High)
    )
    val audioQuality: StateFlow<AudioQuality> = _audioQuality.asStateFlow()

    private val _offlineOnlyMode = MutableStateFlow(homePreferences.getBoolean("offline_only_mode", false))
    val offlineOnlyMode: StateFlow<Boolean> = _offlineOnlyMode.asStateFlow()

    // Debug-only Google session (DEC-RAES-017); null when the login flag is off (always in release).
    val ytmSession: YouTubeMusicSession? =
        if (ytmEnabled && youTubeMusicLogin) WaveYtmSessions.get(app.noBackupFilesDir) else null
    // YouTube Music provider (debug flag YTM_PILOT, anonymous unless signed in); null keeps the simulated catalog.
    val ytm: YouTubeMusicProvider? = if (!ytmEnabled) null else youTubeMusicSource(
        session = { ytmSession?.cookie() },
        scope = { currentRemoteScope() },
        region = { _market.value }
    )
    private fun currentRemoteScope(): String =
        "${ytmSession?.cacheScope ?: "anonymous"}|${_market.value}|${java.util.Locale.getDefault().toLanguageTag()}"

    private val streamProbe by lazy { StreamProbe() }
    private val newPipeAudioFallback by lazy {
        if (ytm == null) null else NewPipeAudioFallback(
            NewPipeExtractorProvider(),
            probe = { url -> streamProbe.probe(url) }
        )
    }

    val remoteSessionScope: StateFlow<String> = combine(
        ytmSession?.cacheScopeFlow ?: MutableStateFlow("anonymous"),
        _market
    ) { scope, market -> "$scope|$market|${java.util.Locale.getDefault().toLanguageTag()}" }
        .stateIn(
            scope,
            SharingStarted.Eagerly,
            "${ytmSession?.cacheScope ?: "anonymous"}|${_market.value}|${java.util.Locale.getDefault().toLanguageTag()}"
        )

    internal val offlineDownloads = OfflineDownloadManager(app)
    internal val audioSourceSettings = AudioSourceSettingsStore(app)
    internal val localAudioIndex = LocalAudioIndexRepository(app)
    internal val muzoData = MuzoDataManager(AndroidMuzoCredentialStore(app.noBackupFilesDir))
    private val qobuzSource = QobuzAddonAudioSource(
        // B.3: the address is read per request, so a saved custom addon applies immediately. The
        // settings change path calls audioResolutionChanged(), which clears this client's caches.
        baseUrl = { audioSourceSettings.settings.value.effectiveQobuzAddonUrl }
    )
    private val qobuzProbe = QobuzAddonProbe()
    internal val audioSourceRegistry = AudioSourceRegistry(
        listOf(
            DownloadsAudioSource(offlineDownloads),
            LocalFilesAudioSource(localAudioIndex),
            YouTubeMusicAudioSource(ytm, newPipeAudioFallback),
            qobuzSource,
            MuzoDataAudioSource(muzoData)
        )
    )
    internal val audioSourceResolver = AudioSourceResolver(audioSourceRegistry)
    internal val downloadAudioSource = YouTubeMusicAudioSource(ytm)

    private val resolvedAudioByTrack = object : LinkedHashMap<String, ResolvedAudioSource>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolvedAudioSource>?): Boolean = size > 32
    }
    private data class PrefetchSeed(val source: ResolvedAudioSource, val identity: String)
    private val prefetchedAudioByTrack = object : LinkedHashMap<String, PrefetchSeed>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PrefetchSeed>?): Boolean = size > 8
    }
    private val pendingRecoveredAudio = object : LinkedHashMap<String, ResolvedAudioSource>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolvedAudioSource>?): Boolean = size > 8
    }
    private val resolutionIssues = object : LinkedHashMap<String, AudioResolutionReason?>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AudioResolutionReason?>?): Boolean = size > 8
    }
    @Volatile private var lastLoadedAudioSource: ResolvedAudioSource? = null
    private var ipv4TrialKey: String? = null
    @Volatile var failureState: (() -> Pair<Int, PlaybackFailureStage>)? = null
    @Volatile var onResolutionChanged: (() -> Unit)? = null

    fun cacheScope(): String = ytmSession?.cacheScope ?: "anonymous"

    fun updateMarket(value: String): Boolean {
        if (value == _market.value) return false
        homePreferences.edit().putString("market", value).apply()
        _market.value = value
        return true
    }

    fun updateAudioQuality(quality: AudioQuality): Boolean {
        if (quality == _audioQuality.value) return false
        homePreferences.edit().putString("audio_quality", quality.name).apply()
        _audioQuality.value = quality
        return true
    }

    fun updateOfflineOnlyMode(enabled: Boolean): Boolean {
        if (enabled == _offlineOnlyMode.value) return false
        homePreferences.edit().putBoolean("offline_only_mode", enabled).apply()
        WaveOfflineNetwork.enabled = enabled
        _offlineOnlyMode.value = enabled
        return true
    }

    suspend fun loadSessionDeferred() {
        ytmSession?.loadDeferred()
    }

    override fun offlineOnlyFlow(): StateFlow<Boolean> = offlineOnlyMode

    override suspend fun recommendations(trackId: String): List<Track> =
        ytm?.recommendations(trackId).orEmpty()

    fun rememberResolvedAudio(trackId: String, resolved: ResolvedAudioSource) {
        synchronized(resolvedAudioByTrack) { resolvedAudioByTrack[trackId] = resolved }
        WaveStreamUriRegistry.remember(trackId, resolved.uri)
    }

    fun resolvedAudioFor(trackId: String, uri: String? = null): ResolvedAudioSource? =
        synchronized(resolvedAudioByTrack) {
            resolvedAudioByTrack[trackId]?.takeIf { uri == null || it.uri == uri }
        }

    private fun clearPrefetchedAudio() {
        synchronized(prefetchedAudioByTrack) { prefetchedAudioByTrack.clear() }
    }

    private fun rememberPrefetchedAudio(trackId: String, resolved: ResolvedAudioSource) {
        synchronized(prefetchedAudioByTrack) {
            prefetchedAudioByTrack[trackId] = PrefetchSeed(resolved, prefetchContextIdentity())
        }
    }

    private fun takePrefetchedAudio(trackId: String): ResolvedAudioSource? {
        val currentIdentity = prefetchContextIdentity()
        val seed = synchronized(prefetchedAudioByTrack) { prefetchedAudioByTrack.remove(trackId) } ?: return null
        return seed.source.takeIf { seed.identity == currentIdentity }
    }

    fun prefetchedAudioExpiry(trackId: String): Long? =
        synchronized(prefetchedAudioByTrack) { prefetchedAudioByTrack[trackId]?.source?.expiresAtMs }

    /** Everything that changes the meaning of a prefetched candidate; network policy is rechecked at use. */
    private fun prefetchContextIdentity(): String =
        "${audioSourceSettings.settings.value.cacheIdentity()}|${localAudioIndex.lastIndexedAtMs.value}|" +
            "${offlineDownloads.downloadedIds.value.hashCode()}|${muzoData.cacheTag()}|${_audioQuality.value.name}|" +
            "${remoteSessionScope.value}|${_market.value}|${_offlineOnlyMode.value}"

    private fun isOnWifi(): Boolean = runCatching {
        val manager = app.getSystemService(ConnectivityManager::class.java) ?: return false
        val active = manager.activeNetwork
        val activeTransports = transportsOf(active?.let(manager::getNetworkCapabilities))
        // Only a VPN hides the connection that actually carries it, so only then is the list of
        // connected networks worth reading.
        val connected = if (ConnectionTransport.Vpn in activeTransports) {
            manager.allNetworks.map { transportsOf(manager.getNetworkCapabilities(it)) }
        } else {
            emptyList()
        }
        isWifiOrEthernet(activeTransports, connected)
    }.getOrDefault(false)

    private fun transportsOf(capabilities: NetworkCapabilities?): Set<ConnectionTransport> {
        if (capabilities == null) return emptySet()
        return buildSet {
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(ConnectionTransport.Wifi)
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add(ConnectionTransport.Ethernet)
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(ConnectionTransport.Cellular)
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add(ConnectionTransport.Vpn)
        }
    }

    private fun audioResolveContext(
        allowPaidSources: Boolean = false,
        allowPaidNetworkCalls: Boolean = allowPaidSources,
        allowNewPipeFallback: Boolean = false,
        forceNewPipeFallback: Boolean = false,
        allowSlowLossless: Boolean = false,
        trackId: String? = null
    ): AudioSourceResolveContext = AudioSourceResolveContext(
        settings = audioSourceSettings.settings.value,
        offlineOnly = _offlineOnlyMode.value,
        // A file on the device outranks every source: see AudioSourceResolveContext.isDownloaded.
        isDownloaded = trackId != null && offlineDownloads.isDownloaded(trackId),
        // No connection means no network source is worth asking. Measured in airplane mode on the
        // OPPO: without this, a track switch spent 1.4-3.0 s failing at sources that could not
        // answer before using the bytes already on the device.
        networkAvailable = hasActiveNetwork(app),
        onWifi = isOnWifi(),
        youtubeQuality = _audioQuality.value,
        cacheScope = "${currentRemoteScope()}|${if (ytmSession?.signedIn?.value == true) "signed" else "anon"}|${muzoData.cacheTag()}",
        allowPaidSources = allowPaidSources,
        allowPaidNetworkCalls = allowPaidNetworkCalls,
        allowPaidCredits = muzoData.isCreditConsentGranted(),
        // One spending permission covers both ordinary and lossless paid lookups.
        allowPaidLosslessPromotion = muzoData.isCreditConsentGranted(),
        allowNewPipeFallback = allowNewPipeFallback,
        forceNewPipeFallback = forceNewPipeFallback,
        allowSlowLossless = allowSlowLossless
    )

    private suspend fun resolvePlaybackSource(
        track: Track,
        allowPaidSources: Boolean = false,
        allowNewPipeFallback: Boolean = false,
        forPrefetch: Boolean = false
    ): AudioResolution {
        val seed = if (allowPaidSources) takePrefetchedAudio(track.id) else null
        val resolution = audioSourceResolver.resolveDetailed(
            track,
            audioResolveContext(
                allowPaidSources,
                allowPaidSources,
                allowNewPipeFallback,
                // Background warming is not holding the playhead, so it may wait out a slow provider.
                allowSlowLossless = forPrefetch,
                trackId = track.id
            ),
            prefetched = seed
        )
        if (resolution.source != null) {
            rememberResolvedAudio(track.id, resolution.source)
            synchronized(resolutionIssues) { resolutionIssues.remove(track.id) }
        } else {
            synchronized(resolvedAudioByTrack) { resolvedAudioByTrack.remove(track.id) }
        }
        return resolution
    }

    private suspend fun resolvePlaybackUri(track: Track, forPrefetch: Boolean = false): String? {
        val resolution = resolvePlaybackSource(
            track,
            allowPaidSources = !forPrefetch,
            allowNewPipeFallback = !forPrefetch,
            forPrefetch = forPrefetch
        )
        val resolved = resolution.source
        if (forPrefetch && resolved != null) {
            rememberPrefetchedAudio(track.id, resolved)
            if (resolved.provider == AudioSourceId.YouTubeMusic &&
                resolved.streamOrigin == AudioStreamOrigin.Native &&
                runCatching { isNativeGoogleVideoUri(Uri.parse(resolved.uri)) }.getOrDefault(false)
            ) {
                val uri = resolved.uri
                val key = WaveAudioCache.keyForTrack(track.id)
                scope.launch(Dispatchers.IO) {
                    runCatching { WaveAudioCache.warmStart(uri, key) }
                }
            }
        }
        if (resolved != null) return resolved.uri
        // Bundled/sample local files outside MediaStore keep the pre-source behavior as a last resort.
        if (!track.id.startsWith(YTM_PREFIX)) {
            val fallback = resolveLocalAudioUri(app.filesDir, track.id)
            if (fallback != null) return fallback
        }
        synchronized(resolutionIssues) {
            resolutionIssues[track.id] = resolution.issue ?: AudioResolutionReason.NoCompatibleSource
        }
        return null
    }

    override suspend fun resolve(track: Track): String? = resolvePlaybackUri(track, forPrefetch = false)

    override suspend fun resolvePrefetch(track: Track): String? = resolvePlaybackUri(track, forPrefetch = true)

    override fun prefetchIdentity(): String = prefetchContextIdentity()

    override fun prefetchExpiry(track: Track): Long? = prefetchedAudioExpiry(track.id)

    override fun canReusePrefetched(track: Track): Boolean = false

    fun resolutionIssueFor(trackId: String): AudioResolutionReason? =
        synchronized(resolutionIssues) { resolutionIssues[trackId] }

    fun providerForUri(uri: String): AudioSourceId? = when {
        uri.startsWith("content://", ignoreCase = true) -> AudioSourceId.LocalFiles
        uri.startsWith("file://", ignoreCase = true) -> if (uri.contains("/audio/dl_")) {
            AudioSourceId.Downloads
        } else {
            AudioSourceId.LocalFiles
        }
        // An HTTPS URL alone does not identify the provider: Muzo, YouTube and future
        // sources all use HTTPS. The resolved source map is the authority.
        else -> null
    }

    /**
     * Marks the loaded rendition as active: ends an IPv4 trial, promotes a pending recovery
     * source, installs the DataSource refresh bridge and returns the source for loudness/UI info.
     */
    fun onCurrentAudioOperation(track: Track, uri: String, operation: Long): ResolvedAudioSource? {
        ipv4TrialKey?.let { key ->
            ipv4TrialKey = null
            YouTubeAddressFamily.endTrial(key, played = true)
        }
        val recovered = synchronized(pendingRecoveredAudio) { pendingRecoveredAudio.remove(uri) }
        val resolved = recovered ?: resolvedAudioFor(track.id, uri)
        if (recovered != null) rememberResolvedAudio(track.id, recovered)
        if (resolved != null) lastLoadedAudioSource = resolved
        WavePlaybackRefresh.install(track) { failedTrack, failedUri, status ->
            refreshLoadedUri(failedTrack, failedUri, status)
        }
        return resolved
    }

    /**
     * An explicit retry is the person asking again, now — and it must actually ask. Everything that
     * answered for the failed attempt is dropped: the cached miss, the reason remembered for it, the
     * per-source cooldowns and the network's refusal verdicts. Positive answers are kept; they are
     * not what failed.
     */
    fun retryFailedResolution(track: Track? = null) {
        audioSourceResolver.forgetFailures()
        // Scoped to the track the person asked about: the lookups of other tracks in flight belong
        // to downloads and prefetches that never failed.
        YouTubeStreamResolver.forgetVerdicts(track?.id?.removePrefix(YTM_PREFIX))
    }

    fun audioResolutionChanged() {
        audioSourceResolver.invalidate()
        qobuzSource.clearCache()
        clearPrefetchedAudio()
        synchronized(pendingRecoveredAudio) { pendingRecoveredAudio.clear() }
        onResolutionChanged?.invoke()
    }

    fun onMuzoConnectionChanged() = audioResolutionChanged()

    /**
     * B.3 "test connection": one manifest read against a candidate address. It never resolves audio,
     * never writes the source caches, and never touches the health window, so trying a wrong address
     * cannot degrade the addon that is currently working.
     */
    suspend fun testQobuzAddon(rawUrl: String): QobuzAddonProbeResult = qobuzProbe.probe(rawUrl)

    suspend fun setMuzoCreditConsent(granted: Boolean): Boolean {
        val changed = muzoData.setCreditConsent(granted)
        if (changed) onMuzoConnectionChanged()
        return changed
    }

    suspend fun resolveDownloadSource(track: Track, onWifi: Boolean = true): ResolvedAudioSource? {
        if (!track.id.startsWith(YTM_PREFIX)) {
            debugLog { "download source rejected id=${track.id.hashCode()} reason=not_ytm" }
            return null
        }
        val source = downloadAudioSource.resolve(
            AudioSourceRequest(
                track = track,
                qualityPreference = PlaybackQualityPreference.High,
                youtubeQuality = _audioQuality.value,
                allowNetwork = true,
                // The connection the batch is actually on, not the one it started on: a download
                // resolved on mobile data must not be told it is on Wi-Fi.
                onWifi = onWifi,
                allowFallback = true,
                losslessOnlyOnWifi = false
            )
        )
        // Only the YouTube stream is downloadable (Opus/AAC), so a miss here ends the download
        // before it starts — the one place the batch's refusal can be explained.
        debugLog {
            "download source id=${track.id.hashCode()} ok=${source != null} " +
                "format=${source?.format?.name ?: "none"} kbps=${source?.bitrateKbps ?: 0}"
        }
        return source
    }

    /**
     * Recovery resolver used by the runtime engine after the player's own retries and in-place
     * network/decoder retries are spent.
     */
    override suspend fun recover(track: Track, failedUri: String, attempt: Int): String? {
        val failure = failureState?.invoke()
        val status = failure?.first ?: 0
        val stage = failure?.second ?: PlaybackFailureStage.Unknown
        val failedSource = resolvedAudioFor(track.id, failedUri)
            ?: lastLoadedAudioSource?.takeIf { it.trackId == track.id && it.uri == failedUri }
        if (failedSource?.provider == AudioSourceId.YouTubeMusic ||
            (failedSource == null && track.id.startsWith(YTM_PREFIX))
        ) {
            // Match Barr-Music's recovery: give the released source a moment, then
            // drop the failed rendition's bytes before re-resolving so a partial/poisoned
            // entry cannot be served to the next prepare.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                kotlinx.coroutines.delay(350L)
                WaveAudioCache.discard(WaveAudioCache.keyForTrack(track.id))
            }
        }
        debugLog {
            "recover request id=${track.id.hashCode()} attempt=$attempt " +
                "provider=${failedSource?.provider?.key} origin=${failedSource?.streamOrigin} " +
                "codec=${failedSource?.codec} cache=bypass"
        }
        val newPipeFailed = failedSource?.streamOrigin == AudioStreamOrigin.NewPipe ||
            NewPipeUrlRegistry.contains(failedUri)
        if (failedSource?.provider == AudioSourceId.Qobuz) {
            qobuzSource.rejectUri(failedUri)
        } else if (!newPipeFailed && failedSource?.provider == AudioSourceId.YouTubeMusic &&
            failedUri.startsWith("https://", ignoreCase = true)
        ) {
            val mintedRefusal = InnerTubeXResolver.onRefused(failedUri) != null
            YouTubeStreamResolver.onPlaybackRefused(failedUri, status)
            googleVideoClient(failedUri)?.let { client ->
                RejectedStreamClients.reject(track.id.removePrefix(YTM_PREFIX), client)
            }
            if ((mintedRefusal || status == 403 || status == 410) && ipv4TrialKey == null) {
                ipv4TrialKey = YouTubeAddressFamily.beginTrial()
            }
        }
        // The player retried this stream in place before it asked for a recovery, so the first
        // recovery still asks the same source once — that is how an expired URL from a healthy
        // provider comes back to life. The final attempt is not allowed to: repeating the source
        // that just failed spends the last of the budget on it and ends in Failed, which is the
        // "playback stops" users saw with the community addon. Demoting it here makes the last
        // attempt land on whatever source can still answer.
        demoteOnFinalAttempt(attempt, failedSource?.provider)?.let(audioSourceResolver::recordPlaybackFailure)
        val recovered = audioSourceResolver.resolve(
            track,
            audioResolveContext(
                allowPaidSources = true,
                // Repairing a track the user already started is worth one paid lookup; repeating it
                // across the whole recovery ladder is not. Speculative prefetch stays free.
                allowPaidNetworkCalls = attempt == 1,
                allowNewPipeFallback = attempt >= 2,
                trackId = track.id,
                forceNewPipeFallback = forceNewPipeOnFinalAttempt(
                    attempt,
                    status,
                    failedSource?.streamOrigin,
                    stage
                )
            ),
            excludeUri = failedUri
        )
        if (recovered != null) {
            debugLog {
                "recover resolution id=${track.id.hashCode()} attempt=$attempt " +
                    "provider=${recovered.provider.key} origin=${recovered.streamOrigin} " +
                    "codec=${recovered.codec} format=${recovered.format?.label} result=ok"
            }
            synchronized(pendingRecoveredAudio) { pendingRecoveredAudio[recovered.uri] = recovered }
            WaveStreamUriRegistry.remember(track.id, recovered.uri)
            return recovered.uri
        } else {
            debugLog {
                "recover resolution id=${track.id.hashCode()} attempt=$attempt result=none"
            }
            return null
        }
    }

    /**
     * A start that loaded but never advanced: re-resolve the same track without hunting for
     * lossless, excluding the URL that never produced audio. This is a recovery of the *start*,
     * not a failure verdict, so it never marks the source unhealthy and never spends a paid lookup.
     */
    override suspend fun recoverWithoutLossless(track: Track, stuckUri: String?): String? {
        if (_offlineOnlyMode.value) return null
        val excluded = stuckUri?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("file://", ignoreCase = true) }
        val recovered = audioSourceResolver.resolve(
            track,
            audioResolveContext(allowPaidSources = true, allowPaidNetworkCalls = false, trackId = track.id)
                .copy(skipLossless = true),
            excludeUri = excluded
        )
        if (recovered == null) return null
        debugLog {
            "stall bypass id=${track.id.hashCode()} provider=${recovered.provider.key} " +
                "codec=${recovered.codec} format=${recovered.format?.label}"
        }
        synchronized(pendingRecoveredAudio) { pendingRecoveredAudio[recovered.uri] = recovered }
        rememberResolvedAudio(track.id, recovered)
        WaveStreamUriRegistry.remember(track.id, recovered.uri)
        return recovered.uri
    }

    /**
     * Transparent in-place URL refresh used by the DataSource when the player reopens or continues
     * a stream and googlevideo refuses the expiring URL. It shares the same resolver, cache
     * exclusion and refusal feedback as the recovery path, without restarting the playhead.
     */
    private suspend fun refreshLoadedUri(track: Track, failedUri: String, status: Int): String? {
        if (_offlineOnlyMode.value) return null
        val failedSource = resolvedAudioFor(track.id, failedUri)
            ?: lastLoadedAudioSource?.takeIf { it.trackId == track.id && it.uri == failedUri }
        invalidateRejectedUri(track, failedUri)
        val newPipeFailed = failedSource?.streamOrigin == AudioStreamOrigin.NewPipe ||
            NewPipeUrlRegistry.contains(failedUri)
        if (!newPipeFailed && failedSource?.provider == AudioSourceId.YouTubeMusic &&
            failedUri.startsWith("https://", ignoreCase = true)
        ) {
            val mintedRefusal = InnerTubeXResolver.onRefused(failedUri) != null
            YouTubeStreamResolver.onPlaybackRefused(failedUri, status)
            googleVideoClient(failedUri)?.let { client ->
                RejectedStreamClients.reject(track.id.removePrefix(YTM_PREFIX), client)
            }
            if ((mintedRefusal || status == 403 || status == 410) && ipv4TrialKey == null) {
                ipv4TrialKey = YouTubeAddressFamily.beginTrial()
            }
        }
        val recovered = audioSourceResolver.resolve(
            track,
            audioResolveContext(
                allowPaidSources = true,
                // The user already paid for this stream and it only needs a fresh URL. The paid
                // manager serves this from its cached variants, so it is usually not a new charge.
                allowPaidNetworkCalls = true,
                allowNewPipeFallback = true,
                trackId = track.id
            ),
            excludeUri = failedUri
        ) ?: return null
        // The player already has the cache entry open for the failed URL. Only a refresh to the
        // same Google Video format may join it; anything else goes through the normal recovery path,
        // which discards the entry before loading the new rendition.
        val oldTag = WaveAudioCache.formatTagFor(failedUri)
        if (oldTag != null && isNativeGoogleVideoUri(Uri.parse(failedUri))) {
            val newTag = WaveAudioCache.formatTagFor(recovered.uri)
            if (newTag != oldTag || !isNativeGoogleVideoUri(Uri.parse(recovered.uri))) return null
        }
        synchronized(pendingRecoveredAudio) { pendingRecoveredAudio[recovered.uri] = recovered }
        rememberResolvedAudio(track.id, recovered)
        lastLoadedAudioSource = recovered
        debugLog {
            "refresh resolution id=${track.id.hashCode()} provider=${recovered.provider.key} " +
                "origin=${recovered.streamOrigin} result=ok"
        }
        return recovered.uri
    }

    override fun onUriRejected(track: Track, uri: String) = invalidateRejectedUri(track, uri)

    private fun invalidateRejectedUri(track: Track, uri: String) {
        audioSourceResolver.rejectUri(uri)
        qobuzSource.rejectUri(uri)
        synchronized(prefetchedAudioByTrack) {
            val iterator = prefetchedAudioByTrack.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key == track.id || entry.value.source.uri == uri) iterator.remove()
            }
        }
        synchronized(resolvedAudioByTrack) {
            if (resolvedAudioByTrack[track.id]?.uri == uri) resolvedAudioByTrack.remove(track.id)
        }
        synchronized(pendingRecoveredAudio) {
            pendingRecoveredAudio.entries.removeAll { it.value.uri == uri }
        }
    }

    fun invalidateRemoteSession() {
        YouTubeStreamResolver.onSessionChanged()
        WavePlaybackRefresh.clear()
        if (sharesProcessRegistry) WaveStreamUriRegistry.clear()
        lastLoadedAudioSource = null
        audioSourceResolver.invalidate()
        qobuzSource.clearCache()
        clearPrefetchedAudio()
        synchronized(pendingRecoveredAudio) { pendingRecoveredAudio.clear() }
        ytm?.clearCache()
        onResolutionChanged?.invoke()
    }

    fun dispose() {
        scope.cancel()
        WavePlaybackRefresh.clear()
        if (sharesProcessRegistry) WaveStreamUriRegistry.clear()
        failureState = null
        onResolutionChanged = null
    }

    companion object {
        @Volatile private var instance: WavePlaybackResolver? = null

        fun getOrCreate(app: Application): WavePlaybackResolver {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: WavePlaybackResolver(app.applicationContext as Application, ytmEnabled = true)
                    .also { instance = it }
            }
        }

        fun dispose() {
            synchronized(this) {
                instance?.dispose()
                instance = null
            }
        }
    }
}
