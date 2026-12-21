package com.wave.music

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

enum class HomeModule(val key: String) {
    QuickGrid("quick_grid"),
    Stations("stations"),
    EditorialHero("editorial_hero"),
    Releases("releases"),
    Discovery("discovery"),
    MusicVideos("music_videos"),
    DailyDiscover("daily_discover"),
    Community("community");

    companion object {
        val defaultOrder: List<HomeModule> = listOf(
            QuickGrid, EditorialHero, Stations, Releases, Discovery, MusicVideos, DailyDiscover, Community
        )
        fun fromKey(key: String): HomeModule? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Duration shown for the current track. Metadata seconds win when present; a transport duration is
 * only accepted when it differs from the stale value captured at the moment of the track change.
 */
internal fun currentTrackDurationSeconds(
    trackSeconds: Int,
    transportSeconds: Int,
    staleTransportSeconds: Int
): Int = when {
    trackSeconds > 0 -> trackSeconds
    transportSeconds > 0 && transportSeconds != staleTransportSeconds -> transportSeconds
    else -> 0
}

internal enum class PodcastExcerptDecision { Wait, Seek, Abort }

internal fun podcastExcerptDecision(
    targetId: String,
    currentTrackId: String,
    durationMs: Long,
    startMs: Long,
    failed: Boolean
): PodcastExcerptDecision = when {
    failed || currentTrackId != targetId -> PodcastExcerptDecision.Abort
    durationMs <= 0L -> PodcastExcerptDecision.Wait
    startMs !in 0L until durationMs -> PodcastExcerptDecision.Abort
    else -> PodcastExcerptDecision.Seek
}

/** Prevents an old track's duration from appearing beside the new track for one composition frame. */
internal fun durationForTrack(
    trackId: String,
    durationTrackId: String?,
    realSeconds: Int,
    trackSeconds: Int
): Int = if (durationTrackId == trackId && realSeconds > 0) realSeconds else trackSeconds

class MusicModel @JvmOverloads constructor(
    application: Application,
    val catalog: CatalogRepository = Catalog
) : AndroidViewModel(application), PlaybackController {
    // Library and playback stay on the simulated catalog; Buscar, Home releases and real detail pages consult MusicBrainz (debug pilot).
    private val simulatedFixture = catalog === AdversarialCatalog
    val remote: CatalogRepository? = if (simulatedFixture) null else remoteSearchSource()
    // Session memory cache: real records seen (titles for detail pages) and successful detail results; failures are retried.
    val remoteRecords = androidx.compose.runtime.mutableStateMapOf<String, Record>()
    internal val podcastEpisodeCache = java.util.concurrent.ConcurrentHashMap<String, Track>()
    @Volatile private var remoteGeneration = 0L
    internal val detailTracks = mutableMapOf<String, Track>()
    val remoteDetails = mutableMapOf<String, CatalogResult<*>>()
    // Home "Lançamentos em alta": null while loading; any non-Success keeps the simulated shelf with the fallback label.
    private val _trending = MutableStateFlow<CatalogResult<Record>?>(null)
    val trending = _trending.asStateFlow()
    private var trendingJob: Job? = null
    private val regionalReleases = mutableMapOf<String, CatalogResult.Success<Record>>()

    private val homePreferences = application.getSharedPreferences("home_preferences", 0)
    internal val homeFeedCache = HomeFeedDiskCache(application)
    internal val podcastSummaryCache = PodcastSummaryCache(File(application.noBackupFilesDir, "podcast-summaries"))
    private val failedPodcastSummaries = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<String, String>>()
    internal val playStats = MonthlyPlayStats(homePreferences)
    internal val podcastStore = PodcastStore(application.getSharedPreferences("podcasts_store", 0))
    private val _podcastsFeed = MutableStateFlow(RemoteHomeFeed())
    internal val podcastsFeed = _podcastsFeed.asStateFlow()
    private val _accountPodcasts = MutableStateFlow<List<Record>>(emptyList())
    internal val accountPodcasts = _accountPodcasts.asStateFlow()
    internal val personalMixes = mutableMapOf<String, PersonalMixSummary>()
    internal val stationSpecs = mutableMapOf<String, StationSpec>()
    internal val genreSpecs = mutableMapOf<String, GenreSpec>()

    // The account profile lives only in memory and is re-fetched at start (refreshAccountProfile).
    private val _accountProfile = MutableStateFlow<AccountProfile?>(null)
    internal val accountProfile = _accountProfile.asStateFlow()
    private var profileJob: Job? = null
    private val profileFreshness = ProfileFreshness()

    init {
        // Earlier builds kept name, handle and avatar in plaintext SharedPreferences: delete that file.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            getApplication<Application>().deleteSharedPreferences("account_profile")
        }
    }

    internal fun refreshAccountProfile(signedIn: Boolean) {
        if (!signedIn) {
            profileJob?.cancel()
            profileJob = null
            profileFreshness.invalidate()
            _accountProfile.value = null
            accountLibraryJob?.cancel()
            accountLibraryStatus.clear()
            _accountPlaylists.value = emptyList()
            likedManager.resetRemote()
            _accountAlbums.value = emptyList()
            _accountArtists.value = emptyList()
            _accountLibraryLoading.value = false
            return
        }
        val yt = youtube ?: return
        when (profileLoadAction(profileFreshness.isFresh(), profileJob?.isActive == true)) {
            ProfileLoadAction.Reuse, ProfileLoadAction.Join -> return
            ProfileLoadAction.Load -> Unit
        }
        val generation = remoteGeneration
        profileFreshness.invalidate()
        _accountProfile.update { it?.copy(isPremium = false) }
        profileJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val loaded = yt.accountProfile()
            if (generation == remoteGeneration && loaded != null && ytmSession?.signedIn?.value != false) {
                _accountProfile.value = loaded
                profileFreshness.markConfirmed()
            }
        }
    }

    internal suspend fun loadPodcasts(signedIn: Boolean, forceRefresh: Boolean = false) {
        val yt = youtube ?: return
        if (!forceRefresh && _podcastsFeed.value.shelves.isNotEmpty()) return
        val generation = remoteGeneration
        coroutineScope {
            val f = async { yt.podcastsFeed(forceRefresh) }
            val a = async { if (signedIn) yt.accountPodcasts() else emptyList() }
            val freshFeed = f.await()
            val account = a.await()
            if (generation != remoteGeneration) return@coroutineScope
            if (freshFeed.shelves.isNotEmpty() || _podcastsFeed.value.shelves.isEmpty() || (forceRefresh && !freshFeed.loadFailed)) _podcastsFeed.value = freshFeed
            _accountPodcasts.value = account
        }
    }
    private val _market = MutableStateFlow(homePreferences.getString("market", "BR").orEmpty())
    val market = _market.asStateFlow()
    // False until the user (or the welcome flow) stores a region; the welcome flow then suggests one from the system country.
    val marketChosen: Boolean get() = homePreferences.contains("market")
    private val _rhythms = MutableStateFlow(homePreferences.getStringSet("rhythms", emptySet()).orEmpty().toSet())
    val rhythms = _rhythms.asStateFlow()
    private val _themeMode = MutableStateFlow(
        runCatching { ThemeMode.valueOf(homePreferences.getString("theme_mode", ThemeMode.Dark.name).orEmpty()) }
            .getOrDefault(ThemeMode.Dark)
    )
    val themeMode = _themeMode.asStateFlow()

    fun setThemeMode(mode: ThemeMode) {
        if (mode == _themeMode.value) return
        homePreferences.edit().putString("theme_mode", mode.name).apply()
        _themeMode.value = mode
    }

    private val _audioQuality = MutableStateFlow(
        runCatching { AudioQuality.valueOf(homePreferences.getString("audio_quality", AudioQuality.High.name).orEmpty()) }
            .getOrDefault(AudioQuality.High)
    )
    val audioQuality = _audioQuality.asStateFlow()

    fun setAudioQuality(quality: AudioQuality) {
        if (quality == _audioQuality.value) return
        homePreferences.edit().putString("audio_quality", quality.name).apply()
        _audioQuality.value = quality
        prefetchInvalidator?.invoke()
    }

    private val _skipSilence = MutableStateFlow(homePreferences.getBoolean("skip_silence", false))
    val skipSilence = _skipSilence.asStateFlow()

    fun setSkipSilence(enabled: Boolean) {
        if (enabled == _skipSilence.value) return
        homePreferences.edit().putBoolean("skip_silence", enabled).apply()
        _skipSilence.value = enabled
        transport?.setSkipSilence(enabled)
    }

    private val _equalizerPreset = MutableStateFlow(
        runCatching { EqualizerPreset.valueOf(homePreferences.getString("eq_preset", EqualizerPreset.Off.name).orEmpty()) }
            .getOrDefault(EqualizerPreset.Off)
    )
    val equalizerPreset = _equalizerPreset.asStateFlow()

    fun setEqualizerPreset(preset: EqualizerPreset) {
        if (preset == _equalizerPreset.value) return
        homePreferences.edit().putString("eq_preset", preset.name).apply()
        _equalizerPreset.value = preset
        transport?.setAudioEffects(preset, _normalizeLoudness.value)
    }

    private val _normalizeLoudness = MutableStateFlow(homePreferences.getBoolean("normalize_loudness", false))
    val normalizeLoudness = _normalizeLoudness.asStateFlow()

    fun setNormalizeLoudness(enabled: Boolean) {
        if (enabled == _normalizeLoudness.value) return
        homePreferences.edit().putBoolean("normalize_loudness", enabled).apply()
        _normalizeLoudness.value = enabled
        transport?.setAudioEffects(_equalizerPreset.value, enabled)
    }

    private val _crossfadeSeconds = MutableStateFlow(homePreferences.getInt("crossfade_seconds", 0).coerceIn(0, 12))
    val crossfadeSeconds = _crossfadeSeconds.asStateFlow()

    fun setCrossfadeSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(0, 12)
        if (clamped == _crossfadeSeconds.value) return
        homePreferences.edit().putInt("crossfade_seconds", clamped).apply()
        _crossfadeSeconds.value = clamped
        (engine as? TransportPlaybackEngine)?.crossfadeSeconds = clamped
    }

    private val _offlineOnlyMode = MutableStateFlow(homePreferences.getBoolean("offline_only_mode", false))
    val offlineOnlyMode = _offlineOnlyMode.asStateFlow()

    fun setOfflineOnlyMode(enabled: Boolean) {
        if (enabled == _offlineOnlyMode.value) return
        homePreferences.edit().putBoolean("offline_only_mode", enabled).apply()
        WaveOfflineNetwork.enabled = enabled
        _offlineOnlyMode.value = enabled
        prefetchInvalidator?.invoke()
        if (!enabled) syncController.wake()
    }


    private var audioInfoOperation: Long? = null
    private val _currentAudioInfo = MutableStateFlow<AudioStreamInfo?>(null)
    internal val currentAudioInfo = _currentAudioInfo.asStateFlow()

    private val _homeModuleOrder = MutableStateFlow(
        homePreferences.getString("home_module_order", null)
            ?.split(",")
            ?.mapNotNull(HomeModule::fromKey)
            ?.let { saved -> (saved + HomeModule.defaultOrder).distinct() }
            ?: HomeModule.defaultOrder
    )
    val homeModuleOrder = _homeModuleOrder.asStateFlow()

    private val _hiddenHomeModules = MutableStateFlow(
        homePreferences.getStringSet("home_hidden_modules", emptySet())
            .orEmpty()
            .mapNotNull(HomeModule::fromKey)
            .toSet()
    )
    val hiddenHomeModules = _hiddenHomeModules.asStateFlow()

    fun moveHomeModule(module: HomeModule, delta: Int) {
        val list = _homeModuleOrder.value.toMutableList()
        val idx = list.indexOf(module)
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, list.lastIndex)
        if (target == idx) return
        list.removeAt(idx)
        list.add(target, module)
        _homeModuleOrder.value = list
        homePreferences.edit().putString("home_module_order", list.joinToString(",") { it.key }).apply()
    }

    fun toggleHomeModule(module: HomeModule) {
        val current = _hiddenHomeModules.value
        val next = if (module in current) current - module else current + module
        if (next.size >= HomeModule.entries.size) return // Keep at least one module visible
        _hiddenHomeModules.value = next
        homePreferences.edit().putStringSet("home_hidden_modules", next.mapTo(mutableSetOf()) { it.key }).apply()
    }

    fun resetHomeLayout() {
        _homeModuleOrder.value = HomeModule.defaultOrder
        _hiddenHomeModules.value = emptySet()
        homePreferences.edit()
            .remove("home_module_order")
            .remove("home_hidden_modules")
            .apply()
    }

    fun clearCaches() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            homeFeedCache.clear()
            podcastSummaryCache.clear()
            failedPodcastSummaries.clear()
        }
        ytm?.clearCache()
    }

    fun setMarket(value: String) {
        if (value == _market.value) return
        homePreferences.edit().putString("market", value).apply()
        _market.value = value
        lastHomeFeed = RemoteHomeFeed()
        lastAccountHistory = emptyList()
        lastBasedOnTracks = emptyList()
        trendingJob?.cancel()
        trendingJob = null
        refreshTrending()
    }

    fun toggleRhythm(value: String) {
        _rhythms.update { if (value in it) it - value else it + value }
        homePreferences.edit().putStringSet("rhythms", _rhythms.value).apply()
    }

    internal suspend fun artistNews(artists: List<String>): List<Record> {
        if (artists.isEmpty()) return emptyList()
        val records = (remote?.recentReleases("", artists) as? CatalogResult.Success)?.items.orEmpty()
        val withArtwork = records.mapIndexed { index, record ->
            if (index < 2) releaseCover(record) else record
        }.sortedByDescending { it.artworkUrl != null }
        withArtwork.forEach { remoteRecords[it.id] = it }
        return withArtwork
    }

    internal suspend fun rhythmTracks(rhythms: Set<String>): List<Track> {
        val source = youtube ?: return emptyList()
        return rhythms.sorted().take(3).flatMap { rhythm ->
            (source.searchTracks(rhythm) as? CatalogResult.Success)?.items.orEmpty().take(4)
        }.distinctBy(Track::id)
    }

    private suspend fun releaseCover(record: Record): Record {
        if (record.artworkUrl != null || record.artist.isBlank() || record.name.isBlank()) return record
        remoteRecords[record.id]?.artworkUrl?.let { return record.copy(artworkUrl = it) }
        val source = youtube ?: return record
        val album = withTimeoutOrNull(7_000) {
            val result = source.searchReleases("${record.artist} ${record.name}")
            val candidates = (result as? CatalogResult.Success)?.items.orEmpty()
            candidates.filter { sameMusicCredit(it.name, record.name) && sameMusicCredit(it.artist, record.artist) }
                .distinctBy(Record::id).singleOrNull()
        }
        return record.copy(artworkUrl = album?.artworkUrl)
    }

    fun refreshTrending() {
        val source = remote ?: return
        if (trendingJob?.isActive == true) return
        val requestedMarket = _market.value
        val generation = remoteGeneration
        _trending.value = regionalReleases[requestedMarket]
        trendingJob = viewModelScope.launch {
            var result = source.recentReleases(requestedMarket)
            if (result == CatalogResult.ServiceUnavailable || result == CatalogResult.Offline) {
                delay(2_000)
                result = source.recentReleases(requestedMarket)
            }
            if (generation != remoteGeneration) return@launch
            if (result is CatalogResult.Success) {
                var releases = result.copy(items = result.items.map { known ->
                    remoteRecords[known.id]?.artworkUrl?.let { known.copy(artworkUrl = it) } ?: known
                })
                regionalReleases[requestedMarket] = releases
                releases.items.forEach { remoteRecords[it.id] = it }
                _trending.value = releases
                for (record in releases.items.take(4)) {
                    val enriched = releaseCover(record)
                    if (enriched.artworkUrl == null) continue
                    remoteRecords[record.id] = enriched
                    releases = releases.copy(items = releases.items.map { if (it.id == record.id) enriched else it })
                    regionalReleases[requestedMarket] = releases
                    _trending.value = releases
                }
            } else _trending.value = regionalReleases[requestedMarket] ?: result
        }
    }

    private val geminiKeyStore = if (simulatedFixture) null else GeminiKeyStore(application.noBackupFilesDir)
    @Volatile private var cachedGeminiKey: String? = null
    private val _geminiConfigured = MutableStateFlow(false)
    val geminiConfigured = _geminiConfigured.asStateFlow()

    init {
        if (geminiKeyStore != null) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val loaded = geminiKeyStore.read()
                cachedGeminiKey = loaded
                _geminiConfigured.value = loaded != null
            }
        }
    }

    private val scrobbleStore = if (simulatedFixture) null else ScrobbleSecretsStore(application.noBackupFilesDir)
    @Volatile private var scrobbleSecrets: ScrobbleSecrets? = null
    private val _listenBrainzConfigured = MutableStateFlow(false)
    val listenBrainzConfigured = _listenBrainzConfigured.asStateFlow()
    private val _lastFmConfigured = MutableStateFlow(false)
    val lastFmConfigured = _lastFmConfigured.asStateFlow()
    private val _listenBrainzEnabled = MutableStateFlow(homePreferences.getBoolean("listenbrainz_enabled", false))
    val listenBrainzEnabled = _listenBrainzEnabled.asStateFlow()
    private val _lastFmEnabled = MutableStateFlow(homePreferences.getBoolean("lastfm_enabled", false))
    val lastFmEnabled = _lastFmEnabled.asStateFlow()

    init {
        if (scrobbleStore != null) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val loaded = scrobbleStore.read()
                scrobbleSecrets = loaded
                applyScrobbleStatus(loaded)
            }
        }
    }

    private fun applyScrobbleStatus(secrets: ScrobbleSecrets?) {
        _listenBrainzConfigured.value = secrets?.hasListenBrainz == true
        _lastFmConfigured.value = secrets?.hasLastFm == true
    }

    fun setListenBrainzEnabled(enabled: Boolean) {
        if (enabled == _listenBrainzEnabled.value) return
        homePreferences.edit().putBoolean("listenbrainz_enabled", enabled).apply()
        _listenBrainzEnabled.value = enabled
    }

    fun setLastFmEnabled(enabled: Boolean) {
        if (enabled == _lastFmEnabled.value) return
        homePreferences.edit().putBoolean("lastfm_enabled", enabled).apply()
        _lastFmEnabled.value = enabled
    }

    fun saveListenBrainzToken(token: String): Boolean {
        val updated = (scrobbleSecrets ?: ScrobbleSecrets()).copy(listenBrainzToken = token)
        val ok = scrobbleStore?.write(updated) == true
        if (ok) {
            scrobbleSecrets = updated
            applyScrobbleStatus(updated)
        }
        return ok
    }

    fun clearListenBrainzToken() {
        val current = scrobbleSecrets ?: return
        val updated = current.copy(listenBrainzToken = "")
        val ok = scrobbleStore?.write(updated) == true
        if (ok) {
            scrobbleSecrets = updated
            applyScrobbleStatus(updated)
            setListenBrainzEnabled(false)
        }
    }

    fun saveLastFmCredentials(apiKey: String, sharedSecret: String, sessionKey: String): Boolean {
        val updated = (scrobbleSecrets ?: ScrobbleSecrets()).copy(
            lastFmApiKey = apiKey,
            lastFmSharedSecret = sharedSecret,
            lastFmSessionKey = sessionKey
        )
        val ok = scrobbleStore?.write(updated) == true
        if (ok) {
            scrobbleSecrets = updated
            applyScrobbleStatus(updated)
        }
        return ok
    }

    fun clearLastFmCredentials() {
        val current = scrobbleSecrets ?: return
        val updated = current.copy(lastFmApiKey = "", lastFmSharedSecret = "", lastFmSessionKey = "")
        val ok = scrobbleStore?.write(updated) == true
        if (ok) {
            scrobbleSecrets = updated
            applyScrobbleStatus(updated)
            setLastFmEnabled(false)
        }
    }

    private fun scrobbleCompleted(track: Track, startedAtMs: Long) {
        val secrets = scrobbleSecrets ?: return
        val startedAtEpochSec = startedAtMs / 1_000L
        if (_listenBrainzEnabled.value && secrets.hasListenBrainz) {
            val token = secrets.listenBrainzToken
            viewModelScope.launch {
                runCatching { ListenBrainzClient.submitListen(token, track, startedAtEpochSec) }
            }
        }
        if (_lastFmEnabled.value && secrets.hasLastFm) {
            val apiKey = secrets.lastFmApiKey
            val sharedSecret = secrets.lastFmSharedSecret
            val sessionKey = secrets.lastFmSessionKey
            viewModelScope.launch {
                runCatching {
                    LastFmScrobbler.scrobble(
                        apiKey = apiKey,
                        sharedSecret = sharedSecret,
                        sessionKey = sessionKey,
                        track = track,
                        startedAtEpochSec = startedAtEpochSec
                    )
                }
            }
        }
    }

    fun geminiApiKey(): String? = cachedGeminiKey

    fun saveGeminiKey(apiKey: String): Boolean {
        val clean = apiKey.trim()
        val ok = geminiKeyStore?.write(clean) == true
        if (ok) {
            cachedGeminiKey = clean
            _geminiConfigured.value = true
        }
        return ok
    }

    fun clearGeminiKey() {
        cachedGeminiKey = null
        geminiKeyStore?.clear()
        _geminiConfigured.value = false
        _aiDiscoveryTracks.value = emptyList()
    }

    private val _accountPlaylists = MutableStateFlow<List<Record>>(emptyList())
    val accountPlaylists = _accountPlaylists.asStateFlow()
    private val _accountAlbums = MutableStateFlow<List<Record>>(emptyList())
    val accountAlbums = _accountAlbums.asStateFlow()
    private val _accountArtists = MutableStateFlow<List<Record>>(emptyList())
    val accountArtists = _accountArtists.asStateFlow()
    private val _accountLibraryLoading = MutableStateFlow(false)
    val accountLibraryLoading = _accountLibraryLoading.asStateFlow()
    private var accountLibraryJob: Job? = null
    private val accountLibraryStatus = AccountLibraryStatus()
    private val accountLibraryCache = AccountLibraryCache(File(application.filesDir, "account_library_cache.json"))
    private var lastAccountLibraryNetworkAtMs = 0L
    private var lastPlaylistReconcileAtMs = 0L

    internal enum class SearchSection { Tracks, Albums, Artists, Playlists }

    internal data class SearchCacheEntry(
        val tracks: List<Track>,
        val albums: List<Record>,
        val artists: List<Record>,
        val playlists: CatalogResult<Record>?,
        val missing: Set<SearchSection> = emptySet()
    )
    internal val searchCache = LinkedHashMap<String, SearchCacheEntry>(16, 0.75f, true)
    internal var cachedGenres: List<RemoteMoodGenre> = emptyList()
    internal var lastHomeFeed: RemoteHomeFeed = RemoteHomeFeed()
    internal var lastAccountHistory: List<Track> = emptyList()
    internal var lastBasedOnTracks: List<Track> = emptyList()

    private suspend fun restoreAccountLibraryCache(generation: Long): Boolean {
        if (!realPlayback || ytmSession?.signedIn?.value != true) return false
        val entry = accountLibraryCache.read(currentRemoteScope())
        if (entry == null) {
            QaAudit.cache("account_library", "disk", false)
            return false
        }
        if (generation != remoteGeneration) return false
        entry.playlists?.let { rows -> _accountPlaylists.value = rows.map { it.toRecord() } }
        entry.albums?.let { rows -> _accountAlbums.value = rows.map { it.toRecord() } }
        entry.artists?.let { rows -> _accountArtists.value = rows.map { it.toRecord() } }
        lastAccountLibraryNetworkAtMs = maxOf(lastAccountLibraryNetworkAtMs, entry.savedAtMs)
        if (!accountLibraryCache.isFresh(entry)) {
            QaAudit.cache("account_library", "disk", false)
            QaAudit.revalidate("account_library")
            return false
        }
        QaAudit.cache("account_library", "disk", true)
        val sections = buildSet {
            if (entry.playlists != null) add(AccountLibrarySection.Playlists)
            if (entry.albums != null) add(AccountLibrarySection.Albums)
            if (entry.artists != null) add(AccountLibrarySection.Artists)
        }
        accountLibraryStatus.restore(generation, sections)
        return true
    }

    internal fun ensureLikedSongsComplete() {
        if (!realPlayback || ytmSession?.signedIn?.value != true) return
        viewModelScope.launch { likedManager.ensureRemoteComplete() }
    }

    internal fun currentSyncAutoDecision(): Boolean? {
        val scope = ytmSession?.cacheScope ?: return null
        return SyncPreferences.autoDecision(homePreferences, scope)
    }

    internal fun markSyncPreviewSeen() {
        val scope = ytmSession?.cacheScope ?: return
        SyncPreferences.markPreviewSeen(homePreferences, scope)
        _syncPreviewSeen.value = true
    }

    /** Retries failed/pending outbox work and refreshes the account library on demand. */
    internal fun syncNow() {
        viewModelScope.launch {
            syncController.retryFailed()
            syncController.wake()
            ensureAccountLibraryLoaded(forceRefresh = true)
        }
    }

    fun ensureAccountLibraryLoaded(forceRefresh: Boolean = false) {
        if (!realPlayback || ytmSession?.signedIn?.value != true) {
            accountLibraryJob?.cancel()
            accountLibraryStatus.clear()
            _accountPlaylists.value = emptyList()
            likedManager.resetRemote()
            _accountAlbums.value = emptyList()
            _accountArtists.value = emptyList()
            _accountLibraryLoading.value = false
            return
        }
        if (accountLibraryJob?.isActive == true) return
        val sections = accountLibraryStatus.prepare(remoteGeneration, forceRefresh)
        if (sections.isEmpty()) return
        val yt = youtube ?: return
        val generation = remoteGeneration
        accountLibraryJob = viewModelScope.launch {
            _accountLibraryLoading.value = true
            try {
                kotlinx.coroutines.supervisorScope {
                    suspend fun <T> fetchVerified(
                        current: List<T>,
                        fetch: suspend () -> CatalogResult<T>
                    ): CatalogResult<T> {
                        val first = fetch()
                        val suspiciousEmpty = (first is CatalogResult.Empty ||
                            (first is CatalogResult.Success && first.items.isEmpty())) && current.isNotEmpty()
                        if (!suspiciousEmpty) return first
                        // An empty page can be a transient session/region answer. Re-query once before
                        // allowing any destructive replacement of the visible list.
                        delay(1_500L)
                        if (generation != remoteGeneration) return first
                        return fetch()
                    }

                    fun apply(
                        section: AccountLibrarySection,
                        result: CatalogResult<Record>,
                        state: MutableStateFlow<List<Record>>,
                        previous: List<Record>
                    ) {
                        if (generation != remoteGeneration) return
                        when (result) {
                            is CatalogResult.Success -> {
                                val next = result.items
                                if (previous.isNotEmpty() && next.isEmpty()) return
                                val nextIds = next.mapTo(HashSet()) { it.id }
                                val removed = previous.count { it.id !in nextIds }
                                if (previous.isNotEmpty() &&
                                    !SyncAntiWipeGuard.shouldAllowRemoval(previous.size, next.size, removed)) return
                                state.value = next
                                accountLibraryStatus.complete(section)
                            }
                            CatalogResult.Empty -> {
                                if (previous.isNotEmpty()) return
                                state.value = emptyList()
                                accountLibraryStatus.complete(section)
                            }
                            else -> Unit // preserve the previous list and retry only this section next visit
                        }
                    }
                    sections.forEach { section ->
                        launch {
                            when (section) {
                                AccountLibrarySection.Playlists -> {
                                    val previous = _accountPlaylists.value
                                    val result = fetchVerified(previous) { yt.accountPlaylistsResult() }
                                    apply(section, result, _accountPlaylists, previous)
                                }
                                AccountLibrarySection.LikedSongs -> {
                                    val loaded = likedManager.loadFirstPage(forceRefresh)
                                    if (generation == remoteGeneration && loaded) accountLibraryStatus.complete(section)
                                }
                                AccountLibrarySection.Albums -> {
                                    val previous = _accountAlbums.value
                                    val result = fetchVerified(previous) { yt.accountAlbumsResult() }
                                    apply(section, result, _accountAlbums, previous)
                                }
                                AccountLibrarySection.Artists -> {
                                    val previous = _accountArtists.value
                                    val result = fetchVerified(previous) { yt.accountArtistsResult() }
                                    apply(section, result, _accountArtists, previous)
                                }
                            }
                        }
                    }
                }
                if (generation == remoteGeneration &&
                    AccountLibrarySection.Playlists.let(accountLibraryStatus::isComplete) &&
                    AccountLibrarySection.Albums.let(accountLibraryStatus::isComplete) &&
                    AccountLibrarySection.Artists.let(accountLibraryStatus::isComplete)
                ) {
                    lastAccountLibraryNetworkAtMs = System.currentTimeMillis()
                    accountLibraryCache.write(
                        currentRemoteScope(),
                        CachedAccountLibrary(
                            savedAtMs = System.currentTimeMillis(),
                            playlists = _accountPlaylists.value.map { it.toCachedLibraryRecord() },
                            albums = _accountAlbums.value.map { it.toCachedLibraryRecord() },
                            artists = _accountArtists.value.map { it.toCachedLibraryRecord() }
                        )
                    )
                }
            } finally {
                if (generation == remoteGeneration) _accountLibraryLoading.value = false
            }
        }
    }

    private val _aiDiscoveryTracks = MutableStateFlow<List<Track>>(emptyList())
    internal val aiDiscoveryTracks = _aiDiscoveryTracks.asStateFlow()
    private var aiDiscoverySeedKey: String? = null

    internal suspend fun loadAiDiscovery(recentArtists: List<String>, languageTag: String, forceRefresh: Boolean = false) {
        val apiKey = geminiApiKey() ?: return
        val yt = youtube ?: return
        val key = recentArtists.take(5).joinToString("|")
        if (key.isBlank() || (!forceRefresh && key == aiDiscoverySeedKey && _aiDiscoveryTracks.value.isNotEmpty())) return
        val generation = remoteGeneration
        val queries = GeminiClient.discoverOutsideBubble(apiKey, recentArtists, languageTag)
        if (queries.isEmpty()) return
        val tracks = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            resolveAiDiscoveryQueries(queries, concurrency = 2) { query ->
                TrackMatchingEngine.resolveCached(query.matchQuery) { searchStr ->
                    (yt.searchTracks(searchStr, limit = 5) as? CatalogResult.Success)?.items.orEmpty()
                } ?: (yt.searchTracks(query.raw, limit = 1) as? CatalogResult.Success)?.items?.firstOrNull()
            }
        }
        if (tracks.isNotEmpty() && generation == remoteGeneration) {
            aiDiscoverySeedKey = key
            _aiDiscoveryTracks.value = tracks
        }
    }

    // Debug-only Google session (DEC-RAES-017); null when the login flag is off (always in release).
    val ytmSession: YouTubeMusicSession? = if (!simulatedFixture && youTubeMusicLogin) WaveYtmSessions.get(application.noBackupFilesDir) else null
    // YouTube Music provider (debug flag YTM_PILOT, anonymous unless signed in); null keeps the simulated catalog.
    // Screens see only the CatalogRepository contract; the concrete provider stays here for stream resolution.
    private val ytm = if (simulatedFixture) null else youTubeMusicSource(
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
    val remoteSessionScope = combine(
        ytmSession?.cacheScopeFlow ?: MutableStateFlow("anonymous"),
        _market
    ) { scope, market -> "$scope|$market|${java.util.Locale.getDefault().toLanguageTag()}" }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            "${ytmSession?.cacheScope ?: "anonymous"}|${_market.value}|${java.util.Locale.getDefault().toLanguageTag()}"
        )
    val youtube: CatalogRepository? = ytm
    private val offlineDownloads = OfflineDownloadManager(application)
    internal val audioSourceSettings = AudioSourceSettingsStore(application)
    private val localAudioIndex = LocalAudioIndexRepository(application)
    internal val localAudioIndexCount = localAudioIndex.entryCount
    internal val localAudioIndexLastScannedAtMs = localAudioIndex.lastIndexedAtMs
    internal val localAudioIndexLoaded = localAudioIndex.indexLoaded
    internal val muzoData = MuzoDataManager(AndroidMuzoCredentialStore(application.noBackupFilesDir))
    private val qobuzSource = QobuzAddonAudioSource()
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
    @Volatile private var lastLoadedAudioSource: ResolvedAudioSource? = null
    // Real Media3 engine only when the debug flag is on; it plays downloaded local files first,
    // then "ytm:" tracks from the provider, and other tracks from filesDir/audio/<track id>.
    private val transport = if (!simulatedFixture && BuildConfig.REAL_PLAYBACK) Media3Transport(application) else null
    val realPlayback = transport != null
    private fun rememberResolvedAudio(trackId: String, resolved: ResolvedAudioSource) {
        synchronized(resolvedAudioByTrack) { resolvedAudioByTrack[trackId] = resolved }
    }

    private fun resolvedAudioFor(trackId: String, uri: String? = null): ResolvedAudioSource? =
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

    private fun prefetchedAudioExpiry(trackId: String): Long? =
        synchronized(prefetchedAudioByTrack) { prefetchedAudioByTrack[trackId]?.source?.expiresAtMs }

    /** Everything that changes the meaning of a prefetched candidate; network policy is rechecked at use. */
    private fun prefetchContextIdentity(): String =
        "${audioSourceSettings.settings.value.cacheIdentity()}|${localAudioIndex.lastIndexedAtMs.value}|" +
            "${offlineDownloads.downloadedIds.value.hashCode()}|${muzoData.cacheTag()}|${_audioQuality.value.name}|" +
            "${remoteSessionScope.value}|${_market.value}|${_offlineOnlyMode.value}"

    private fun isOnWifi(): Boolean = runCatching {
        val manager = getApplication<Application>().getSystemService(ConnectivityManager::class.java)
        val capabilities = manager?.getNetworkCapabilities(manager.activeNetwork) ?: return false
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }.getOrDefault(false)

    private fun audioResolveContext(
        allowPaidSources: Boolean = false,
        allowPaidNetworkCalls: Boolean = allowPaidSources,
        allowNewPipeFallback: Boolean = false,
        forceNewPipeFallback: Boolean = false
    ): AudioSourceResolveContext = AudioSourceResolveContext(
        settings = audioSourceSettings.settings.value,
        offlineOnly = _offlineOnlyMode.value,
        onWifi = isOnWifi(),
        youtubeQuality = _audioQuality.value,
        cacheScope = "${currentRemoteScope()}|${if (ytmSession?.signedIn?.value == true) "signed" else "anon"}|${muzoData.cacheTag()}",
        allowPaidSources = allowPaidSources,
        allowPaidNetworkCalls = allowPaidNetworkCalls,
        allowPaidCredits = muzoData.isCreditConsentGranted(),
        allowPaidLosslessPromotion = muzoData.isLosslessPromotionConsentGranted(),
        allowNewPipeFallback = allowNewPipeFallback,
        forceNewPipeFallback = forceNewPipeFallback
    )

    private fun publishResolvedAudioInfo(track: Track, resolved: ResolvedAudioSource) {
        _currentAudioInfo.value = AudioStreamInfo(
            codec = resolved.codec ?: resolved.format?.label.orEmpty(),
            bitrateKbps = resolved.bitrateKbps,
            isOffline = resolved.isLocal,
            trackId = track.id,
            provider = resolved.provider.key,
            format = resolved.format?.label ?: resolved.mimeType,
            sampleRateHz = resolved.sampleRateHz,
            bitDepth = resolved.bitDepth,
            matchKind = resolved.matchKind,
            qualityPreference = resolved.qualityPreference,
            fallbackReason = resolved.fallbackReason
        )
    }

    private suspend fun resolvePlaybackSource(
        track: Track,
        allowPaidSources: Boolean = false,
        allowNewPipeFallback: Boolean = false
    ): AudioResolution {
        val seed = if (allowPaidSources) takePrefetchedAudio(track.id) else null
        val resolution = audioSourceResolver.resolveDetailed(
            track,
            audioResolveContext(allowPaidSources, allowPaidSources, allowNewPipeFallback),
            prefetched = seed
        )
        if (resolution.source != null) {
            rememberResolvedAudio(track.id, resolution.source)
        } else {
            synchronized(resolvedAudioByTrack) { resolvedAudioByTrack.remove(track.id) }
        }
        return resolution
    }

    private suspend fun resolvePlaybackUri(track: Track, publishInfo: Boolean, forPrefetch: Boolean = false): String? {
        val resolution = resolvePlaybackSource(
            track,
            allowPaidSources = !forPrefetch,
            allowNewPipeFallback = !forPrefetch
        )
        val resolved = resolution.source
        if (forPrefetch && resolved != null) {
            rememberPrefetchedAudio(track.id, resolved)
            if (resolved.provider == AudioSourceId.YouTubeMusic &&
                resolved.streamOrigin == AudioStreamOrigin.Native &&
                runCatching { isNativeGoogleVideoUri(android.net.Uri.parse(resolved.uri)) }.getOrDefault(false)
            ) {
                val uri = resolved.uri
                val key = WaveAudioCache.keyForTrack(track.id)
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { WaveAudioCache.warmStart(uri, key) }
                }
            }
        }
        if (resolved != null) {
            return resolved.uri
        }
        // Bundled/sample local files outside MediaStore keep the pre-source behavior as a last resort.
        if (!track.id.startsWith(YTM_PREFIX)) {
            val fallback = resolveLocalAudioUri(getApplication<android.app.Application>().filesDir, track.id)
            if (fallback != null) {
                if (publishInfo) {
                    _currentAudioInfo.value = AudioStreamInfo(
                        codec = "LOCAL",
                        bitrateKbps = 0,
                        isOffline = true,
                        trackId = track.id,
                        provider = AudioSourceId.LocalFiles.key
                    )
                }
                return fallback
            }
        }
        if (publishInfo) publishAudioResolutionFailure(track, resolution.issue)
        return null
    }

    private fun publishAudioResolutionFailure(track: Track, issue: AudioResolutionReason?) {
        _currentAudioInfo.value = AudioStreamInfo(
            codec = "",
            bitrateKbps = 0,
            trackId = track.id,
            qualityPreference = audioSourceSettings.settings.value.quality,
            resolutionIssue = issue ?: AudioResolutionReason.NoCompatibleSource
        )
    }

    private fun providerForUri(uri: String): AudioSourceId? = when {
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

    private var ipv4TrialKey: String? = null

    private fun onCurrentAudioUriLoaded(track: Track, uri: String, operation: Long) {
        ipv4TrialKey?.let { key ->
            ipv4TrialKey = null
            YouTubeAddressFamily.endTrial(key, played = true)
        }
        audioInfoOperation = operation
        val recovered = synchronized(pendingRecoveredAudio) { pendingRecoveredAudio.remove(uri) }
        val resolved = recovered ?: resolvedAudioFor(track.id, uri)
        if (recovered != null) rememberResolvedAudio(track.id, recovered)
        if (resolved != null) lastLoadedAudioSource = resolved
        WavePlaybackRefresh.install(track) { failedTrack, failedUri, status ->
            refreshLoadedUri(failedTrack, failedUri, status)
        }
        val provider = resolved?.provider ?: providerForUri(uri)
        // The loudness of a YouTube encoding does not describe a local match or another provider.
        val db = if (resolved?.provider == AudioSourceId.YouTubeMusic && resolved.streamOrigin == AudioStreamOrigin.Native) {
            TrackLoudnessCache.get(track.id.removePrefix(YTM_PREFIX))
        } else null
        transport?.setLoudnessReference(operation, db)
        activeAudioTrackId = track.id
        activeAudioProvider = provider
        if (provider == null || provider != AudioSourceId.YouTubeMusic) {
            listeningSessionUsedNonYoutubeAudio = true
        }
        listeningSession.onAudioProvider(track.id, provider == AudioSourceId.YouTubeMusic, System.currentTimeMillis())
        if (resolved != null) publishResolvedAudioInfo(track, resolved)
        else _currentAudioInfo.value = AudioStreamInfo(
            codec = "", bitrateKbps = 0, trackId = track.id, provider = provider?.key,
            isOffline = provider == AudioSourceId.LocalFiles || provider == AudioSourceId.Downloads,
            qualityPreference = audioSourceSettings.settings.value.quality
        )
    }

    private fun audioResolutionChanged() {
        audioSourceResolver.invalidate()
        qobuzSource.clearCache()
        clearPrefetchedAudio()
        synchronized(pendingRecoveredAudio) { pendingRecoveredAudio.clear() }
        prefetchInvalidator?.invoke()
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
                allowPaidNetworkCalls = false,
                allowNewPipeFallback = true
            ),
            excludeUri = failedUri
        ) ?: return null
        // The player already has the cache entry open for the failed URL. Only a refresh to the
        // same Google Video format may join it; anything else goes through the normal recovery path,
        // which discards the entry before loading the new rendition.
        val oldTag = WaveAudioCache.formatTagFor(failedUri)
        if (oldTag != null && isNativeGoogleVideoUri(android.net.Uri.parse(failedUri))) {
            val newTag = WaveAudioCache.formatTagFor(recovered.uri)
            if (newTag != oldTag || !isNativeGoogleVideoUri(android.net.Uri.parse(recovered.uri))) return null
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

    internal fun onMuzoConnectionChanged() = audioResolutionChanged()

    internal suspend fun setMuzoCreditConsent(granted: Boolean): Boolean {
        val changed = muzoData.setCreditConsent(granted)
        if (changed) onMuzoConnectionChanged()
        return changed
    }

    internal suspend fun setMuzoLosslessPromotionConsent(granted: Boolean): Boolean {
        val changed = muzoData.setLosslessPromotionConsent(granted)
        if (changed) onMuzoConnectionChanged()
        return changed
    }

    private val downloadAudioSource = YouTubeMusicAudioSource(ytm)
    private suspend fun resolveDownloadSource(track: Track): ResolvedAudioSource? =
        if (!track.id.startsWith(YTM_PREFIX)) null else downloadAudioSource.resolve(
            AudioSourceRequest(
                track = track,
                qualityPreference = PlaybackQualityPreference.High,
                youtubeQuality = _audioQuality.value,
                allowNetwork = true,
                onWifi = true,
                allowFallback = true,
                losslessOnlyOnWifi = false
            )
        )

    internal fun setAudioSourceOrder(order: List<AudioSourceId>) {
        audioSourceSettings.setOrder(order)
        audioResolutionChanged()
    }

    internal fun setAudioSourceEnabled(id: AudioSourceId, enabled: Boolean): Boolean {
        val changed = audioSourceSettings.setEnabled(id, enabled)
        if (changed) audioResolutionChanged()
        return changed
    }

    internal fun setPlaybackQualityPreference(quality: PlaybackQualityPreference) {
        audioSourceSettings.setQuality(quality)
        audioResolutionChanged()
    }

    internal fun setLosslessOnlyOnWifi(enabled: Boolean) {
        audioSourceSettings.setLosslessOnlyOnWifi(enabled)
        audioResolutionChanged()
    }

    internal fun setAllowAudioFallback(enabled: Boolean) {
        audioSourceSettings.setAllowFallback(enabled)
        audioResolutionChanged()
    }

    internal fun setPrioritizeFastStart(enabled: Boolean) {
        audioSourceSettings.setPrioritizeFastStart(enabled)
        audioResolutionChanged()
    }

    internal fun setShowAudioQuality(enabled: Boolean) {
        audioSourceSettings.setShowQualityInfo(enabled)
    }

    private var prefetchInvalidator: (() -> Unit)? = null
    private val engine: PlaybackController = SimulatedPlaybackEngine(viewModelScope, catalog, startEmpty = realPlayback).let { queue ->
        transport?.let { t ->
            t.setSkipSilence(_skipSilence.value)
            t.setAudioEffects(_equalizerPreset.value, _normalizeLoudness.value)
            t.onNormalizationChanged = { operation, requested, gain ->
                val previous = _currentAudioInfo.value
                if (operation == audioInfoOperation && previous != null &&
                    (previous.normalizationRequested != requested || previous.normalizationGain != gain)
                ) {
                    _currentAudioInfo.value = previous.copy(normalizationRequested = requested, normalizationGain = gain)
                }
            }
            t.onAudioFormatChanged = { operation, live ->
                val previous = _currentAudioInfo.value
                if (operation == audioInfoOperation && previous != null) {
                    _currentAudioInfo.value = mergeAudioInputFormat(previous, live)
                }
            }
            TransportPlaybackEngine(viewModelScope, queue, t) { track -> resolvePlaybackUri(track, publishInfo = true) }.also { engine ->
                engine.crossfadeSeconds = _crossfadeSeconds.value
                engine.prefetchUriFor = { track -> resolvePlaybackUri(track, publishInfo = false, forPrefetch = true) }
                engine.prefetchIdentity = { prefetchContextIdentity() }
                engine.prefetchExpiryFor = { track -> prefetchedAudioExpiry(track.id) }
                // Always let the active resolver validate the current network/quality/order policy.
                // The prefetched candidate is handed to it as a seed (see resolvePlaybackSource).
                engine.canReusePrefetched = { false }
                engine.onAudioSelectionChanged = {
                    audioInfoOperation = null
                    _currentAudioInfo.value = null
                }
                engine.onCurrentAudioOperation = { track, uri, operation -> onCurrentAudioUriLoaded(track, uri, operation) }
                engine.onUriRejected = { track, uri -> invalidateRejectedUri(track, uri) }
                // 403/410 on a remote stream (e.g. a seek rejected by the client that issued the URL): re-resolve once,
                // skipping that client, so the ladder falls through to the seek-safe anonymous visionOS / ANDROID_VR path.
                // Re-check local/offline first: recovery must not become a remote path in offline mode.
                engine.recoverUri = { track, failedUri, attempt ->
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
                        YouTubeStreamResolver.onPlaybackRefused(failedUri, t.failureHttpStatus)
                        googleVideoClient(failedUri)?.let { client ->
                            RejectedStreamClients.reject(track.id.removePrefix(YTM_PREFIX), client)
                        }
                        if ((mintedRefusal || t.failureHttpStatus == 403 || t.failureHttpStatus == 410) &&
                            ipv4TrialKey == null
                        ) {
                            ipv4TrialKey = YouTubeAddressFamily.beginTrial()
                        }
                    }
                    // Recovery/URL rotation may use a cached Muzo URL, but must never create a new
                    // paid network lookup (seek, timeout, retry or transport URL swap). Attempt 1
                    // is native-only; attempt 2 uses NewPipe as the last resort instead of rotating
                    // once more through a native client whose range behavior already failed.
                    val recovered = audioSourceResolver.resolve(
                        track,
                        audioResolveContext(
                            allowPaidSources = true,
                            allowPaidNetworkCalls = false,
                            allowNewPipeFallback = attempt >= 2,
                            forceNewPipeFallback = forceNewPipeOnFinalAttempt(
                                attempt,
                                t.failureHttpStatus,
                                failedSource?.streamOrigin,
                                t.failureStage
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
                        recovered.uri
                    } else {
                        debugLog {
                            "recover resolution id=${track.id.hashCode()} attempt=$attempt result=none"
                        }
                        null
                    }
                }
                prefetchInvalidator = {
                    clearPrefetchedAudio()
                    engine.invalidatePrefetch()
                }
            }
        } ?: queue
    }

    private val _sleepTimerSeconds = MutableStateFlow<Int?>(null)
    val sleepTimerSeconds = _sleepTimerSeconds.asStateFlow()
    private var sleepTimerJob: Job? = null

    private val _playbackSpeed = MutableStateFlow(1f)
    val playbackSpeed = _playbackSpeed.asStateFlow()
    private val _realDurationSeconds = MutableStateFlow(0)
    val realDurationSeconds = _realDurationSeconds.asStateFlow()
    private val _realDurationTrackId = MutableStateFlow<String?>(null)
    val realDurationTrackId = _realDurationTrackId.asStateFlow()
    private var resumeSeekJob: Job? = null

    init {
        if (transport != null) {
            PlaybackServiceBridge.onSkipNext = { next() }
            PlaybackServiceBridge.onSkipPrevious = { previous() }
            PlaybackServiceBridge.onSetPlaying = { wantPlay ->
                if (playback.value.playing != wantPlay) toggle()
            }
            PlaybackServiceBridge.onToggleLike = {
                val t = playback.value.track
                if (playback.value.hasStarted) save(libraryKey(LibraryKind.Track, t.id), t)
            }
            PlaybackServiceBridge.onSeekBySeconds = { seekBySeconds(it) }
            PlaybackServiceBridge.onPlayTrackById = { trackId ->
                viewModelScope.launch {
                    val pool = (offlineTracks.value + savedTracks.value + listeningHistory.value + catalog.tracks)
                        .distinctBy(Track::id)
                    val target = pool.firstOrNull { it.id == trackId } ?: return@launch
                    play(pool, target)
                }
            }
        }
        if (realPlayback) viewModelScope.launch {
            engine.keepAutoplayFilled(
                offlineOnly = offlineOnlyMode,
                dislikedIds = { dislikedTrackIds.value },
                earlySkippedIds = { sessionEarlySkippedIds.value }
            ) { trackId ->
                ytm?.recommendations(trackId).orEmpty()
            }
        }
        viewModelScope.launch {
            var lastSavedMs = 0L
            var durationTrackId: String? = null
            var durationEntryId: String? = null
            var staleTransportSeconds = 0
            var transportAccepted = false
            var wasPlaying = false
            combine(playback, progress) { state, frac -> state to frac }.collect { (state, frac) ->
                if (!state.hasStarted) {
                    _realDurationSeconds.value = 0
                    _realDurationTrackId.value = null
                    durationTrackId = null
                    durationEntryId = null
                    staleTransportSeconds = 0
                    transportAccepted = false
                    wasPlaying = false
                    return@collect
                }
                val track = state.track
                val transportSeconds = ((transport?.durationMs ?: 0L) / 1_000L).toInt()
                val identityChanged = track.id != durationTrackId || state.entryId != durationEntryId
                if (identityChanged) {
                    // Clear the identity before touching the value so consumers never pair the old value with the new track.
                    _realDurationTrackId.value = null
                    durationTrackId = track.id
                    durationEntryId = state.entryId
                    staleTransportSeconds = transportSeconds
                    transportAccepted = false
                    _realDurationSeconds.value = currentTrackDurationSeconds(track.seconds, transportSeconds, staleTransportSeconds)
                    _realDurationTrackId.value = track.id
                    if (BuildConfig.DEBUG) {
                        android.util.Log.d(
                            "WaveDuration",
                            "id=${state.entryId} track=${track.id} meta=${track.seconds} transport=$transportSeconds shown=${_realDurationSeconds.value}"
                        )
                    }
                } else {
                    val resolved = currentTrackDurationSeconds(track.seconds, transportSeconds, staleTransportSeconds)
                    if (resolved != _realDurationSeconds.value) {
                        _realDurationSeconds.value = resolved
                        if (resolved > 0 && track.seconds <= 0 && !transportAccepted) {
                            transportAccepted = true
                            if (BuildConfig.DEBUG) {
                                android.util.Log.d(
                                    "WaveDuration",
                                    "confirmed id=${state.entryId} track=${track.id} transport=$transportSeconds"
                                )
                            }
                        }
                    }
                }
                val realSec = _realDurationSeconds.value
                if (track.seconds > 0 && _realDurationTrackId.value != track.id) {
                    _realDurationTrackId.value = track.id
                }
                if (!track.isPodcast && _playbackSpeed.value != 1f) {
                    setPlaybackSpeed(1f)
                }
                if (track.isPodcast && frac > 0f) {
                    val now = System.currentTimeMillis()
                    val justPaused = wasPlaying && !state.playing
                    if (justPaused || (state.playing && now - lastSavedMs >= 3_000L) || frac >= 0.95f) {
                        val effectiveTrack = if (realSec > 0 && track.seconds <= 0 && _realDurationTrackId.value == track.id) {
                            track.copy(seconds = realSec)
                        } else track
                        podcastStore.saveProgress(effectiveTrack, frac)
                        lastSavedMs = now
                    }
                }
                wasPlaying = state.playing
            }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 3f)
        _playbackSpeed.value = clamped
        transport?.setSpeed(clamped)
    }

    fun seekBySeconds(deltaSeconds: Int) {
        val transportEngine = engine as? TransportPlaybackEngine
        if (transportEngine != null) {
            transportEngine.relativeSeekFraction(deltaSeconds)?.let(::seek)
            return
        }
        val state = playback.value
        if (!state.hasStarted) return
        val duration = state.track.seconds.coerceAtLeast(1) * 1_000L
        val position = (progress.value * duration).toLong()
        val target = (position + deltaSeconds * 1_000L).coerceIn(0L, duration)
        seek(target.toFloat() / duration.toFloat())
    }

    fun playPodcastEpisode(episodes: List<Track>, episode: Track) {
        val normalized = episodes.map { if (it.isPodcast) it else it.copy(isPodcast = true) }
        val target = normalized.firstOrNull { it.id == episode.id } ?: episode.copy(isPodcast = true)
        val savedFrac = podcastStore.savedFraction(target.id)
        play(normalized, target)
        transport?.setSpeed(_playbackSpeed.value)
        resumeSeekJob?.cancel()
        if (savedFrac != null && savedFrac in 0.02f..0.94f) {
            resumeSeekJob = viewModelScope.launch {
                if (transport != null) {
                    repeat(30) {
                        if (transport.durationMs > 0L) {
                            seek(savedFrac)
                            return@launch
                        }
                        delay(150L)
                    }
                }
                seek(savedFrac)
            }
        }
    }

    fun setSleepTimer(minutes: Int?) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        if (minutes == null || minutes <= 0) {
            _sleepTimerSeconds.value = null
            return
        }
        _sleepTimerSeconds.value = minutes * 60
        sleepTimerJob = viewModelScope.launch {
            while ((_sleepTimerSeconds.value ?: 0) > 0) {
                kotlinx.coroutines.delay(1_000L)
                val next = (_sleepTimerSeconds.value ?: 1) - 1
                _sleepTimerSeconds.value = next.takeIf { it > 0 }
            }
            if (playback.value.playing) toggle()
        }
    }

    private fun invalidateRemoteSession() {
        YouTubeStreamResolver.onSessionChanged()
        WavePlaybackRefresh.clear()
        lastLoadedAudioSource = null
        audioInfoOperation = null
        _currentAudioInfo.value = null
        prefetchInvalidator?.invoke()
        remoteGeneration++
        profileJob?.cancel()
        profileJob = null
        profileFreshness.invalidate()
        accountLibraryJob?.cancel()
        accountLibraryJob = null
        accountLibraryStatus.clear()
        trendingJob?.cancel()
        trendingJob = null
        _accountProfile.value = null
        _accountPlaylists.value = emptyList()
        likedManager.resetRemote()
        _accountAlbums.value = emptyList()
        _accountArtists.value = emptyList()
        _accountLibraryLoading.value = false
        _accountPodcasts.value = emptyList()
        _podcastsFeed.value = RemoteHomeFeed()
        lastHomeFeed = RemoteHomeFeed()
        lastAccountHistory = emptyList()
        lastBasedOnTracks = emptyList()
        searchCache.clear()
        cachedGenres = emptyList()
        remoteRecords.clear()
        remoteDetails.clear()
        detailTracks.clear()
        podcastEpisodeCache.clear()
        regionalReleases.clear()
        personalMixes.clear()
        stationSpecs.clear()
        genreSpecs.clear()
        _trending.value = null
        _aiDiscoveryTracks.value = emptyList()
        aiDiscoverySeedKey = null
        ytm?.clearCache()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            homeFeedCache.clear()
        }
    }

    fun signOut() {
        ytmSession?.signOut()
        invalidateRemoteSession()
    }

    private companion object {
        const val RECONCILE_INTERVAL_MS = 5L * 60L * 1_000L
        const val ACCOUNT_LIBRARY_REFRESH_MS = 15L * 60L * 1_000L
    }

    override fun onCleared() {
        ytmSession?.onScopeChanged = null
        profileJob?.cancel()
        sleepTimerJob?.cancel()
        resumeSeekJob?.cancel()
        PlaybackServiceBridge.onToggleLike = null
        PlaybackServiceBridge.onSeekBySeconds = null
        PlaybackServiceBridge.onPlayTrackById = null
        // The shared player and WavePlaybackService outlive the UI model: detach listeners only,
        // so background/Bluetooth/Android Auto playback is never paused by ViewModel teardown.
        transport?.detach()
    }
    override val playback get() = engine.playback
    override val progress get() = engine.progress
    override fun foreground(active: Boolean) {
        engine.foreground(active)
        if (!active) {
            trendingJob?.cancel()
            trendingJob = null
        } else {
            if (_trending.value == null) refreshTrending()
        }
    }
    // Source of the current playback; calls that do not name one (play, playEntries) leave it unknown.
    private val _playingFrom = MutableStateFlow<PlayingFrom?>(null)
    internal val playingFrom = _playingFrom.asStateFlow()
    internal fun playFrom(source: PlayingFrom?, tracks: List<Track>, track: Track? = null) {
        play(tracks, track)
        _playingFrom.value = source
    }
    internal fun playEntriesFrom(source: PlayingFrom?, entries: List<TrackEntry>, entryId: String? = null) {
        playEntries(entries, entryId)
        _playingFrom.value = source
    }
    override fun play(tracks: List<Track>, track: Track?) {
        _playingFrom.value = null
        engine.play(tracks, track)
    }
    override fun playEntries(entries: List<TrackEntry>, entryId: String?) {
        _playingFrom.value = null
        engine.playEntries(entries, entryId)
    }
    override fun playQueued(entryId: String) = engine.playQueued(entryId)
    override fun toggle() = engine.toggle()
    override fun next() = engine.next()
    override fun previous() = engine.previous()
    internal suspend fun generatePodcastSummary(track: Track, languageTag: String, force: Boolean): AiPodcastSummary? {
        val apiKey = geminiApiKey() ?: return null
        val key = track.id to languageTag
        return viewModelScope.async {
            podcastSummaryCache.getOrGenerate(track.id, languageTag, force) {
                if (!force && key in failedPodcastSummaries) return@getOrGenerate null
                if (BuildConfig.DEBUG) {
                    android.util.Log.d("WaveSummary", "Gemini summary requested")
                }
                val context = withTimeoutOrNull(15_000L) { youtube?.episodeContext(track.id) }
                val showName = track.record.name.ifBlank { track.artistLabel }
                GeminiClient.summarizeEpisode(apiKey, track.title, showName, context, languageTag).also {
                    if (it == null) failedPodcastSummaries.add(key) else failedPodcastSummaries.remove(key)
                }
            }
        }.await()
    }

    /**
     * Prepares the episode on demand and seeks once, only after the target is still active and
     * its duration is known. A later track (C) is never seeked by a pending excerpt request.
     */
    internal suspend fun playPodcastExcerpt(track: Track, startMs: Long): Boolean {
        if (startMs < 0L) return false
        val target = if (track.isPodcast) track else track.copy(isPodcast = true)
        resumeSeekJob?.cancel()
        resumeSeekJob = null
        val initial = playback.value
        val active = initial.hasStarted && initial.track.id == target.id &&
            initial.phase !in setOf(PlaybackPhase.Failed, PlaybackPhase.Ended)
        if (!active) {
            playPodcastEpisode(listOf(target), target)
            // playPodcastEpisode may schedule the saved-position restore; the excerpt time wins.
            resumeSeekJob?.cancel()
            resumeSeekJob = null
        }
        return kotlinx.coroutines.withTimeoutOrNull(15_000L) {
            var applied = false
            while (true) {
                val current = playback.value
                val durationMs = transport?.let { engine ->
                    engine.durationMs.takeIf { it > 0L }
                } ?: if (transport == null) current.track.seconds.coerceAtLeast(0) * 1_000L else 0L
                when (podcastExcerptDecision(target.id, current.track.id, durationMs, startMs, current.phase == PlaybackPhase.Failed)) {
                    PodcastExcerptDecision.Wait -> delay(100L)
                    PodcastExcerptDecision.Abort -> { applied = false; break }
                    PodcastExcerptDecision.Seek -> {
                        seek(startMs.toFloat() / durationMs.toFloat())
                        if (!current.playing) toggle()
                        applied = true
                        break
                    }
                }
            }
            applied
        } ?: false
    }

    override fun seek(fraction: Float) {
        sponsorSkipController.onUserSeek()
        engine.seek(fraction)
        if (playback.value.hasStarted) savePlaybackSnapshot(playback.value, fraction)
    }
    override fun shuffle() = engine.shuffle()
    override fun repeat() = engine.repeat()
    override fun move(from: Int, to: Int) = engine.move(from, to)
    override fun clearUpcoming() = engine.clearUpcoming()
    override fun enqueue(track: Track) = engine.enqueue(track)
    override fun remove(index: Int) = engine.remove(index)

    private val preferences = application.getSharedPreferences("library", 0)
    private val legacyFavorites = preferences
        .getStringSet("saved", if (BuildConfig.YTM_PILOT) emptySet() else setOf("horizonte", "mostarda", "artist-acustico", "neon-0"))
        .orEmpty().map { typedLibraryKey(it, catalog.records) }.toSet()
    private val _syncAutoEnabled = MutableStateFlow(false)
    val syncAutoEnabled = _syncAutoEnabled.asStateFlow()
    private val _syncAutoDecisionMade = MutableStateFlow(false)
    val syncAutoDecisionMade = _syncAutoDecisionMade.asStateFlow()
    private val _syncHistoryEnabled = MutableStateFlow(false)
    val syncHistoryEnabled = _syncHistoryEnabled.asStateFlow()

    fun setSyncHistoryEnabled(enabled: Boolean) {
        val scope = ytmSession?.cacheScope ?: return
        if (enabled == _syncHistoryEnabled.value) return
        SyncPreferences.setHistory(homePreferences, scope, enabled)
        _syncHistoryEnabled.value = enabled
        if (!enabled) viewModelScope.launch { syncController.cancelPendingHistory() }
    }

    /** Persists the user's one-time choice from onboarding or the migration preview. */
    fun setSyncPreferences(autoEnabled: Boolean, historyEnabled: Boolean) {
        val scope = ytmSession?.cacheScope ?: return
        if (ytmSession?.signedIn?.value != true) return
        val changed = _syncAutoEnabled.value != autoEnabled
        SyncPreferences.setAuto(homePreferences, scope, autoEnabled)
        SyncPreferences.setHistory(homePreferences, scope, historyEnabled)
        _syncAutoDecisionMade.value = true
        _syncAutoEnabled.value = autoEnabled
        _syncHistoryEnabled.value = historyEnabled
        if (!autoEnabled || !historyEnabled) viewModelScope.launch { syncController.cancelPendingHistory() }
        if (changed) applyAutoSyncChange(autoEnabled)
    }

    fun setSyncAutoEnabled(enabled: Boolean) {
        setSyncPreferences(enabled, _syncHistoryEnabled.value)
    }

    private fun applyAutoSyncChange(enabled: Boolean) {
        if (!realPlayback) return
        if (enabled) {
            SyncDrainWorker.ensureScheduled(getApplication<Application>())
            viewModelScope.launch {
                syncController.reconcileLocalPlaylists()
                reconcileLocalFavorites()
                syncController.wake()
                ensureAccountLibraryLoaded(forceRefresh = true)
            }
        } else {
            SyncDrainWorker.cancel(getApplication<Application>())
        }
    }

    private suspend fun reconcileLocalFavorites() {
        if (!realPlayback) return
        val auth = ytmSession?.syncAuthorization() ?: return
        val localIds = library.favoriteIds().first()
        val artistIds = _accountArtists.value.associate {
            it.artist.trim().lowercase() to it.id
        }
        for (key in localIds) {
            if (ytmSession.syncAuthorization() !== auth) return
            when {
                key.startsWith("track:") -> {
                    val raw = key.removePrefix("track:").removePrefix(YTM_PREFIX)
                    if (raw.isNotBlank()) syncController.enqueueLikeId(raw, true, auth)
                }
                key.startsWith("album:") -> {
                    val raw = key.removePrefix("album:")
                    if (raw.startsWith("MPRE") || raw.startsWith("OLAK5uy_")) {
                        syncController.enqueueAlbum(raw, true, auth)
                    }
                }
                key.startsWith("artist:") -> {
                    val name = key.removePrefix("artist:").trim().lowercase()
                    artistIds[name]?.let { channel -> syncController.enqueueArtist(channel, true, auth) }
                }
            }
        }
    }

    private val libraryDb = LocalLibrary.get(application, legacyFavorites)
    private val library = libraryDb.dao()
    private val syncDao = libraryDb.syncDao()
    private val syncController = SyncController(
        scope = viewModelScope,
        dao = syncDao,
        accountScope = ytmSession?.cacheScopeFlow ?: MutableStateFlow("anonymous"),
        signedIn = ytmSession?.signedIn ?: MutableStateFlow(false),
        autoSyncEnabled = { account -> SyncPreferences.autoDecision(homePreferences, account) == true },
        networkAllowed = { !_offlineOnlyMode.value },
        session = ytmSession,
        historyEnabled = { account -> SyncPreferences.historyEnabled(homePreferences, account) },
        onRemoteLibraryChanged = { viewModelScope.launch { ensureAccountLibraryLoaded(forceRefresh = true) } },
        onWakeRequested = {
            if (_syncAutoEnabled.value) SyncDrainWorker.requestOneShot(getApplication<Application>())
        }
    )
    internal val syncStatus = syncController.status
    internal val syncPendingCount = syncController.pendingCount
    internal val syncConflicts = syncController.conflicts
    internal val syncLinks = syncController.links
    private val _syncPreviewSeen = MutableStateFlow(false)
    internal val syncPreviewSeen = _syncPreviewSeen.asStateFlow()
    private val favorites = library.favorites()
    internal val localFavoriteIds = library.favoriteIds().map { ids -> ids.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, legacyFavorites)
    private val likedManager = TrackLikesManager(
        scope = viewModelScope,
        localLiked = { localFavoriteIds.value },
        localSet = { key, track, liked ->
            if (liked) library.putFavorite(LibraryFavorite(key, track?.librarySnapshot()))
            else library.removeFavorite(key)
        },
        rateRemote = { track, liked -> syncController.enqueueLike(track, liked) },
        fetchRemotePage = { cursor -> ytm?.accountLikedSongsPage(cursor) ?: CatalogResult.Empty },
        accountActive = { realPlayback && ytmSession?.signedIn?.value == true },
        accountGeneration = { remoteGeneration },
        onWarning = {
            viewModelScope.launch {
                android.widget.Toast.makeText(getApplication(), R.string.ai_error_generic, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    )
    val accountLikedSongs = likedManager.remoteTracks
    val saved = combine(
        localFavoriteIds,
        likedManager.localOverrides,
        likedManager.remoteTracks,
        likedManager.pending
    ) { local, overrides, remote, pending ->
        val result = local.toMutableSet()
        overrides.forEach { (key, liked) -> if (liked) result += key else result -= key }
        remote.forEach { result += libraryKey(LibraryKind.Track, it.id) }
        pending.forEach { (key, liked) -> if (liked) result += key else result -= key }
        result
    }.stateIn(viewModelScope, SharingStarted.Eagerly, legacyFavorites)

    init {
        syncController.start()
        if (realPlayback) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { localAudioIndex.loadEntries() }
                runCatching { muzoData.initialize() }
            }
        }
        viewModelScope.launch {
            ytmSession?.cacheScopeFlow?.collect { scope ->
                _syncPreviewSeen.value = SyncPreferences.previewSeen(homePreferences, scope)
                val signed = ytmSession?.signedIn?.value == true
                val autoDecision = if (signed) SyncPreferences.autoDecision(homePreferences, scope) else null
                _syncAutoDecisionMade.value = autoDecision != null
                _syncAutoEnabled.value = autoDecision == true
                _syncHistoryEnabled.value = if (signed) {
                    SyncPreferences.historyEnabled(homePreferences, scope)
                } else false
                if (signed) {
                    if (autoDecision == true) {
                        SyncDrainWorker.ensureScheduled(application)
                    }
                    val generation = remoteGeneration
                    restoreAccountLibraryCache(generation)
                    ensureAccountLibraryLoaded()
                    if (autoDecision == true) {
                        syncController.reconcileLocalPlaylists()
                        reconcileLocalFavorites()
                        syncController.wake()
                    }
                } else {
                    SyncDrainWorker.cancel(application)
                }
            }
        }
        // Declared after `saved` so the flow is not null while the class initialises.
        if (transport != null) {
            viewModelScope.launch {
                playback.combine(saved) { state, ids -> state.hasStarted && libraryKey(LibraryKind.Track, state.track.id) in ids }
                    .collect { PlaybackServiceBridge.currentLiked.value = it }
            }
        }
    }
    // Snapshot parsing is expensive; only collect it while a screen actually needs the tracks.
    val savedTracks = favorites.map { entries -> entries.mapNotNull { it.snapshot?.let(::libraryTrack) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    internal val playlists = library.playlists().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val listeningHistory = library.history().map { entries -> entries.map { libraryTrack(it.snapshot) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val dislikedTrackIds = library.dislikedTrackIds().map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    private val _sessionEarlySkippedIds = MutableStateFlow<Set<String>>(emptySet())
    val sessionEarlySkippedIds = _sessionEarlySkippedIds.asStateFlow()
    private val _privateSession = MutableStateFlow(false)
    val privateSession = _privateSession.asStateFlow()
    private val listeningSession = ListeningSessionTracker()
    private var listeningAuthorization: SyncSessionGrant? = null
    private var listeningHistoryEnabledAtStart = false
    @Volatile private var activeAudioTrackId: String? = null
    @Volatile private var activeAudioProvider: AudioSourceId? = null
    private var listeningSessionUsedNonYoutubeAudio = false

    fun setPrivateSession(enabled: Boolean) {
        _privateSession.value = enabled
        if (enabled) {
            // Only the entry currently on screen belongs to this interval. A stale pending song
            // left behind by a podcast switch is not retroactively marked.
            val state = playback.value
            if (state.matchesActiveListeningSong(listeningSession.entryId)) {
                listeningSession.onPrivateModeChanged(true)
            }
        }
    }

    private val _localTracks = MutableStateFlow<List<Track>>(emptyList())
    val localTracks = _localTracks.asStateFlow()
    private val _localScanning = MutableStateFlow(false)
    val localScanning = _localScanning.asStateFlow()

    private val sponsorSkipController = SponsorSkipController()
    private val _sponsorBlockEnabled = MutableStateFlow(homePreferences.getBoolean("sponsor_block", false))
    val sponsorBlockEnabled = _sponsorBlockEnabled.asStateFlow()

    fun setSponsorBlockEnabled(enabled: Boolean) {
        if (enabled == _sponsorBlockEnabled.value) return
        homePreferences.edit().putBoolean("sponsor_block", enabled).apply()
        _sponsorBlockEnabled.value = enabled
    }

    /** Scans audio stored on the device. Permission is requested by the Local Files screen. */
    fun scanLocalAudio() {
        if (_localScanning.value) return
        _localScanning.value = true
        viewModelScope.launch {
            val result = runCatching { localAudioIndex.scanIncremental() }.getOrNull()
            _localTracks.value = result?.toTracks().orEmpty()
            _localScanning.value = false
            if (result?.permissionGranted == true) audioResolutionChanged()
        }
    }

    fun toggleDislikeTrack(track: Track) {
        if (simulatedFixture) return
        val currentlyDisliked = track.id in dislikedTrackIds.value
        val artistKey = (track.artists.firstOrNull()?.ifBlank { track.artistLabel } ?: track.artistLabel).trim().lowercase()
        viewModelScope.launch {
            if (currentlyDisliked) {
                library.removeFeedback(track.id)
            } else {
                library.upsertFeedback(TrackFeedbackRow(track.id, artistKey, "DISLIKED", System.currentTimeMillis()))
            }
        }
        if (!currentlyDisliked && playback.value.hasStarted && playback.value.track.id == track.id) {
            next()
        }
    }

    private fun currentHourBucket(nowMs: Long = System.currentTimeMillis()): Int = hourBucketAt(nowMs)

    private fun currentSourceType(): String {
        val route = _playingFrom.value?.route.orEmpty()
        return when {
            route.startsWith("station/") || route.startsWith("genre/") -> "RADIO"
            route.startsWith("search") -> "SEARCH"
            route.startsWith("playlist/") || route.startsWith("ytm-playlist/") || route.startsWith("ytm-album/") -> "LIBRARY"
            route.isBlank() -> "AUTOPLAY"
            else -> "HOME"
        }
    }

    private data class PlaybackSnapshot(
        val scope: String, val queue: List<Track>, val ids: List<String>, val originalOrder: List<String>,
        val selected: String, val positionMs: Long?, val fraction: Float, val repeat: RepeatMode,
        val shuffled: Boolean, val label: String?, val route: String?
    )

    private val playbackStatePrefs = application.getSharedPreferences("playback_state", 0)
    private val playbackSnapshotChannel = kotlinx.coroutines.channels.Channel<PlaybackSnapshot>(
        kotlinx.coroutines.channels.Channel.CONFLATED
    )

    private fun playbackCheckpointKey(scope: String) = "paused-v2:$scope"

    private fun savePlaybackSnapshot(state: Playback, fraction: Float) {
        if (!state.hasStarted || state.queue.isEmpty() || simulatedFixture || _privateSession.value) return
        val source = _playingFrom.value
        val originalOrder = when (val playbackEngine = engine) {
            is TransportPlaybackEngine -> playbackEngine.orderForCheckpoint()
            is SimulatedPlaybackEngine -> playbackEngine.orderForCheckpoint()
            else -> state.entryIds
        }
        val clamped = fraction.coerceIn(0f, 0.99f)
        val duration = transport?.durationMs?.takeIf { activeAudioTrackId == state.track.id && it > 0L }
        val exactTarget = (engine as? TransportPlaybackEngine)?.unresolvedCheckpointPosition(state.entryId)
        playbackSnapshotChannel.trySend(
            PlaybackSnapshot(
                ytmSession?.cacheScope ?: "anonymous", state.queue, state.entryIds, originalOrder, state.entryId,
                exactTarget ?: duration?.let { (it * clamped).toLong() }, clamped, state.repeat, state.shuffled,
                source?.label, source?.route
            )
        )
    }

    private fun writePlaybackSnapshot(snapshot: PlaybackSnapshot) {
        val encoded = encodePlaybackCheckpoint(
            PlaybackSessionCheckpoint(
                snapshot.scope, snapshot.queue.map { track ->
                    // Save identifying metadata, but never retain remote signed URLs in a session checkpoint.
                    org.json.JSONObject(track.copy(record = track.record.copy(artworkUrl = null)).librarySnapshot())
                        .put("isPodcast", track.isPodcast).toString()
                }, snapshot.ids, snapshot.originalOrder, snapshot.selected, snapshot.positionMs,
                snapshot.fraction, snapshot.repeat.name, snapshot.shuffled, snapshot.label, snapshot.route
            )
        )
        playbackStatePrefs.edit().putString(playbackCheckpointKey(snapshot.scope), encoded).commit()
    }

    private suspend fun restoreLastPlayback() {
        if (!realPlayback || simulatedFixture || playback.value.hasStarted) return
        val scope = ytmSession?.cacheScope ?: "anonymous"
        // The old unscoped "last" cannot be safely assigned to this account. Leave it untouched.
        val hydrated = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val saved = decodePlaybackCheckpoint(playbackStatePrefs.getString(playbackCheckpointKey(scope), null), scope)
                ?: return@withContext null
            runCatching {
                saved to saved.tracks.zip(saved.entryIds).map { (raw, id) ->
                    val snapshot = org.json.JSONObject(raw)
                    TrackEntry(id, libraryTrack(raw).copy(isPodcast = snapshot.optBoolean("isPodcast", false)))
                }
            }.getOrNull()
        } ?: return
        if (scope != (ytmSession?.cacheScope ?: "anonymous") || playback.value.hasStarted) return
        val (saved, entries) = hydrated
        _playingFrom.value = saved.fromLabel?.let { PlayingFrom.of(it, saved.fromRoute) }
        val repeat = RepeatMode.valueOf(saved.repeat)
        when (val eng = engine) {
            is TransportPlaybackEngine -> eng.restoreCheckpoint(entries, saved.selectedEntry, saved.fraction,
                saved.positionMs, repeat, saved.shuffled, saved.originalOrder)
            is SimulatedPlaybackEngine -> eng.restoreCheckpoint(entries, saved.selectedEntry, saved.fraction,
                repeat, saved.shuffled, saved.originalOrder)
        }
    }

    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            for (snapshot in playbackSnapshotChannel) writePlaybackSnapshot(snapshot)
        }
        viewModelScope.launch {
            playback.collect { state ->
                val active = state.hasStarted
                WaveAppWidgetProvider.updateAll(
                    application,
                    title = if (active) state.track.title else null,
                    artist = if (active) state.track.artistLabel else null,
                    playing = active && state.playing
                )
            }
        }
        if (realPlayback && !simulatedFixture) viewModelScope.launch {
            var lastState: Playback? = null
            var lastSavedAtMs = 0L
            playback.combine(progress) { state, fraction -> state to fraction }.collect { (state, fraction) ->
                if (!state.hasStarted || state.queue.isEmpty()) return@collect
                val now = android.os.SystemClock.elapsedRealtime()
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
        if (transport != null && !simulatedFixture) viewModelScope.launch {
            var lastEndedTrackId: String? = null
            var eventsSincePrune = 0

            suspend fun flushActiveSession(nowMs: Long) {
                val outcome = listeningSession.finish(nowMs, lastEndedTrackId) ?: return
                // No destination is written for an entry that saw any private interval. History
                // and statistics are committed here, not at the first progress, so a later
                // private toggle cannot leave a partial public record behind.
                if (outcome.earlySkip) {
                    _sessionEarlySkippedIds.value =
                        (_sessionEarlySkippedIds.value + outcome.track.id).toList().takeLast(64).toSet()
                }
                if (outcome.recordHistory) {
                    library.recordPlayback(
                        LibraryHistory(
                            outcome.track.id,
                            outcome.track.librarySnapshot(),
                            outcome.firstPlayedAtMs.takeIf { it > 0L } ?: outcome.startedAtMs
                        )
                    )
                }
                if (outcome.recordStatistics) playStats.recordPlay(outcome.track.id)
                if (outcome.playEvent) {
                    val artistKey = (outcome.track.artists.firstOrNull()?.ifBlank { outcome.track.artistLabel }
                        ?: outcome.track.artistLabel).trim().lowercase()
                    library.insertPlayEvent(
                        PlayEventRow(
                            trackId = outcome.track.id,
                            artistKey = artistKey,
                            startedAtMs = outcome.startedAtMs,
                            playedMs = outcome.playedMs,
                            durationMs = outcome.durationMs,
                            completionRatio = outcome.completionRatio,
                            skippedEarly = outcome.skippedEarly,
                            repeated = outcome.repeated,
                            hourBucket = currentHourBucket(outcome.startedAtMs),
                            sourceType = if (listeningSessionUsedNonYoutubeAudio || outcome.otherPlayedMs > 0L) "local_audio" else currentSourceType()
                        )
                    )
                    lastEndedTrackId = outcome.track.id
                    if (outcome.scrobble) scrobbleCompleted(outcome.track, outcome.startedAtMs)
                    if (++eventsSincePrune >= 25) {
                        eventsSincePrune = 0
                        library.prunePlayEvents()
                    }
                }
                val auth = listeningAuthorization
                if (listeningHistoryEnabledAtStart && !listeningSessionUsedNonYoutubeAudio && auth != null) {
                    syncController.enqueueHistory(outcome, auth)
                }
            }

            playback.combine(progress) { state, fraction -> state to fraction }.collect { (state, fraction) ->
                val now = System.currentTimeMillis()
                if (!state.hasStarted || state.track.isPodcast) {
                    // Close the music entry exactly once when playback stops or enters a podcast;
                    // the podcast itself is not a music listening event.
                    flushActiveSession(now)
                    return@collect
                }
                val key = "${state.queueGeneration}:${state.entryId}"
                if (key != listeningSession.entryId) {
                    flushActiveSession(now)
                    listeningSession.begin(key, state.track, now, _privateSession.value)
                    listeningAuthorization = ytmSession?.syncAuthorization()
                    listeningHistoryEnabledAtStart = _syncHistoryEnabled.value
                    listeningSessionUsedNonYoutubeAudio = activeAudioTrackId == state.track.id &&
                        activeAudioProvider != null && activeAudioProvider != AudioSourceId.YouTubeMusic
                }
                listeningSession.onProgress(fraction, state.playing, now)
                if (listeningSession.reachedThreshold()) flushActiveSession(now)
            }
        }
    }

    init {
        // Rotate the model's remote state before any owner can observe the new session scope.
        ytmSession?.onScopeChanged = {
            listeningSession.onPrivateModeChanged(true)
            when (val eng = engine) {
                is TransportPlaybackEngine -> eng.resetForAccountChange()
                is SimulatedPlaybackEngine -> eng.resetForAccountChange()
            }
            _playingFrom.value = null
            invalidateRemoteSession()
        }
        // Keep the encrypted session read off the construction/UI path. Until it resolves the model
        // is anonymous, so no private request can be made with a stale or wrong cookie.
        viewModelScope.launch {
            ytmSession?.loadDeferred()
            restoreLastPlayback()
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { offlineDownloads.ensureLoaded() }
    }

    private val _recent = MutableStateFlow(preferences.getString("searches",
        if (BuildConfig.YTM_PILOT) "" else "Cidade à Meia-Noite\nLucas Veloso\nMostarda & Vinil").orEmpty().lines().filter(String::isNotBlank))
    private val _downloaded = MutableStateFlow(
        preferences.getStringSet("simulated-downloads", emptySet()).orEmpty().toSet()
    )
    val downloaded = if (realPlayback) offlineDownloads.downloadedIds else _downloaded.asStateFlow()
    val downloadingProgress = offlineDownloads.downloading
    val downloadsPaused = offlineDownloads.paused
    val offlineTracks = offlineDownloads.tracks
    val offlineBytes = offlineDownloads.totalBytes
    val recent = _recent.asStateFlow()
    fun save(id: String, track: Track? = null, remoteId: String? = null) {
        if (simulatedFixture) return
        if (id.startsWith("track:")) {
            val resolved = track
                ?: likedManager.remoteTrackFor(id)
                ?: playback.value.track.takeIf { libraryKey(LibraryKind.Track, it.id) == id }
                ?: savedTracks.value.firstOrNull { libraryKey(LibraryKind.Track, it.id) == id }
            if (resolved != null) {
                likedManager.toggle(id, resolved)
                return
            }
            // A bare track key without metadata can still be a local favorite; never guess a remote video.
            viewModelScope.launch { library.toggleFavorite(LibraryFavorite(id, null)) }
            return
        }
        val willSave = id !in saved.value
        val auth = ytmSession?.syncAuthorization()
        viewModelScope.launch {
            library.toggleFavorite(LibraryFavorite(id, track?.librarySnapshot()))
            if (realPlayback && auth != null) {
                when {
                    id.startsWith("album:") -> {
                        val remote = remoteId ?: id.removePrefix("album:").takeIf {
                            it.startsWith("MPRE") || it.startsWith("OLAK5uy_")
                        }
                        if (remote != null) syncController.enqueueAlbum(remote, willSave, auth)
                    }
                    id.startsWith("artist:") -> {
                        val remote = remoteId ?: id.removePrefix("artist:").takeIf { it.startsWith("UC") }
                        if (remote != null) syncController.enqueueArtist(remote, willSave, auth)
                    }
                }
            }
        }
    }

    internal fun playlistEntries(id: Long) = library.entries(id)
    internal fun playlistLink(id: Long) = syncDao.observeLink(id)
    internal fun unlinkLocalPlaylist(id: Long) {
        viewModelScope.launch { syncController.unlinkPlaylist(id) }
    }

    internal suspend fun exportBackup(uri: android.net.Uri): Boolean =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val bytes = WaveBackup.export(library)
                val out = getApplication<android.app.Application>().contentResolver.openOutputStream(uri) ?: error("output unavailable")
                out.use { it.write(bytes) }
            }.isSuccess
        }

    internal suspend fun previewBackup(uri: android.net.Uri): Result<BackupData> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val input = getApplication<android.app.Application>().contentResolver.openInputStream(uri) ?: error("input unavailable")
                input.use { WaveBackup.preview(WaveBackup.readLimited(it)) }
            }
        }

    internal suspend fun restoreBackup(data: BackupData): Boolean =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { library.restoreBackup(data) }.isSuccess
        }.also { ok ->
            if (ok && _syncAutoEnabled.value) {
                viewModelScope.launch {
                    syncController.reconcileLocalPlaylists()
                    reconcileLocalFavorites()
                    syncController.wake()
                }
            }
        }
    fun addToPlaylist(id: Long, track: Track) {
        viewModelScope.launch {
            library.addEntry(LocalPlaylistEntry(playlistId = id, snapshot = track.librarySnapshot()))
            syncController.localPlaylistChanged(id)
        }
    }

    fun createPlaylist(name: String, track: Track) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val id = library.insertPlaylist(LocalPlaylist(name = name.trim()))
            library.addEntry(LocalPlaylistEntry(playlistId = id, snapshot = track.librarySnapshot()))
            if (_syncAutoEnabled.value && ytmSession?.signedIn?.value == true) {
                syncController.ensureLocalPlaylistLinked(id)
            }
        }
    }

    // SponsorBlock: fetch privacy-preserving segment hashes for the current YouTube track and skip them.
    // The user's own seek starts a 1.5 s cooldown so a deliberate scrub back is not immediately skipped again.
    init {
        if (transport != null && !simulatedFixture) {
            SponsorSkipCoordinator(
                enabled = _sponsorBlockEnabled,
                playback = playback,
                positionMs = { transport.positionMs },
                seekTo = { transport.seekTo(it) },
                controller = sponsorSkipController
            ).start(viewModelScope)
        }
    }

    private val _insightPeriod = MutableStateFlow(InsightPeriod.All)
    internal val insightPeriod = _insightPeriod.asStateFlow()

    internal fun setInsightPeriod(period: InsightPeriod) {
        _insightPeriod.value = period
    }

    internal val listeningInsights: kotlinx.coroutines.flow.StateFlow<ListeningInsightsSnapshot> =
        combine(_insightPeriod, library.observePlayEvents(10_000), dislikedTrackIds) { period, events, disliked ->
            val now = System.currentTimeMillis()
            val cutoff = period.days?.let { now - it * 86_400_000L }
            val filtered = if (cutoff == null) events else events.filter { it.startedAtMs >= cutoff }
            val hourBucket = hourBucketAt(now).coerceIn(0, 7)
            UserTasteProfile.compute(filtered, dislikedTrackIds = disliked, currentHourBucket = hourBucket).copy(
                discoveredArtists = InsightMetrics.discoveredArtists(events, now, period.days),
                listeningStreakDays = InsightMetrics.currentStreakDays(events, now)
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserTasteProfile.compute(emptyList()))

    private val _rcLabStatus = MutableStateFlow("")
    internal val rcLabStatus = _rcLabStatus.asStateFlow()
    private var rcLabJob: Job? = null

    private fun rcLabText(id: Int, vararg args: Any): String =
        AppLanguages.wrap(getApplication<Application>()).getString(id, *args)

    internal fun startRcAudioSample() {
        if (!BuildConfig.RC_PRIVATE) return
        fun eligible(): Boolean = crossfadeSeconds.value == 0 && !normalizeLoudness.value &&
            !skipSilence.value && equalizerPreset.value == EqualizerPreset.Off &&
            !playback.value.shuffled && playback.value.repeat == RepeatMode.Off
        if (!eligible()) {
            _rcLabStatus.value = rcLabText(R.string.rc_lab_dsp)
            return
        }
        rcLabJob?.cancel()
        val selection = rcSelectionIdentity()
        rcLabJob = viewModelScope.launch {
            val app = getApplication<Application>()
            val fixtures = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { rcLocalAudioFixtures(app) }.getOrNull()
            }
            when {
                fixtures == null -> _rcLabStatus.value = rcLabText(R.string.rc_lab_error)
                selection != rcSelectionIdentity() || !eligible() ->
                    _rcLabStatus.value = rcLabText(R.string.rc_lab_changed)
                else -> {
                    QaLocalTimeline.install(app, fixtures.first)
                    playFrom(PlayingFrom(rcLabText(R.string.rc_lab_title)), fixtures.second, fixtures.second.first())
                    _rcLabStatus.value = rcLabText(R.string.rc_lab_wait)
                }
            }
        }
    }

    internal fun startRcDiscoverySample() {
        if (!BuildConfig.RC_PRIVATE) return
        val current = playback.value
        val seed = current.queue.getOrNull(current.index)
        if (seed == null || !seed.id.startsWith(YTM_PREFIX) || seed.isPodcast || !seed.available || offlineOnlyMode.value) {
            _rcLabStatus.value = rcLabText(R.string.rc_lab_seed)
            return
        }
        _rcLabStatus.value = rcLabText(R.string.rc_lab_generating)
        startSmartRadio(listOf(seed), RadioGenerator.RadioMode.Discovery, rcLabText(R.string.rc_lab_discovery),
            recordingNovelty = true, onComplete = { count ->
                _rcLabStatus.value = if (count > 0) rcLabText(R.string.rc_lab_count, count)
                    else rcLabText(R.string.rc_lab_empty)
            })
    }

    private fun rcSelectionIdentity(): Triple<Long, List<String>, Int> = playback.value.let {
        Triple(it.queueGeneration, it.entryIds, it.index)
    }

    internal fun startSmartRadio(
        seeds: List<Track>, mode: RadioGenerator.RadioMode, sourceLabel: String,
        recordingNovelty: Boolean = false, onComplete: ((Int) -> Unit)? = null
    ) {
        val yt = youtube ?: run { onComplete?.invoke(0); return }
        val selected = rcSelectionIdentity()
        viewModelScope.launch {
            val seen = if (recordingNovelty) {
                UserTasteProfile.compute(library.observePlayEvents(10_000).first(),
                    dislikedTrackIds = dislikedTrackIds.value,
                    currentHourBucket = hourBucketAt(System.currentTimeMillis()))
            } else listeningInsights.value
            val generated = RadioGenerator.generate(
                seeds = seeds,
                mode = mode,
                youtube = yt,
                insights = seen,
                existingQueue = playback.value.queue,
                dislikedIds = dislikedTrackIds.value,
                recordingNoveltyOptIn = recordingNovelty
            )
            if (recordingNovelty && selected != rcSelectionIdentity()) {
                onComplete?.invoke(0)
                return@launch
            }
            if (generated.isNotEmpty()) {
                playFrom(PlayingFrom(sourceLabel), generated, generated.first())
            }
            onComplete?.invoke(generated.size)
        }
    }

    /** LGPD-compliant profile & library export (strictly excludes session cookies and API keys). */
    internal fun exportProfileJson(): String {
        val snap = listeningInsights.value
        val root = org.json.JSONObject()
            .put("exportedAtMs", System.currentTimeMillis())
            .put("totalListeningMs", snap.totalListeningMs)
            .put("totalPlays", snap.totalPlays)
            .put("completedPlays", snap.completedPlays)
            .put("uniqueArtists", snap.uniqueArtists)
            .put("peakHourBucket", snap.peakHourBucket)
            .put("favoritesCount", saved.value.size)
            .put("historyCount", listeningHistory.value.size)
            .put("playlistsCount", playlists.value.size)
        val artistsArr = org.json.JSONArray()
        snap.topArtists.forEach { a: ArtistAffinity ->
            artistsArr.put(
                org.json.JSONObject()
                    .put("artist", a.artistKey)
                    .put("plays", a.playCount)
                    .put("affinity", a.combined.toDouble())
            )
        }
        root.put("topArtists", artistsArr)
        return root.toString(2)
    }

    internal fun clearTasteProfile() {
        viewModelScope.launch {
            library.clearPlayEvents()
            library.clearTrackFeedback()
        }
    }

    fun createEmptyPlaylist(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val id = library.insertPlaylist(LocalPlaylist(name = name.trim()))
            if (_syncAutoEnabled.value && ytmSession?.signedIn?.value == true) {
                syncController.ensureLocalPlaylistLinked(id)
            }
        }
    }

    internal suspend fun importSpotifyPlaylist(
        url: String,
        saveToYouTubeMusic: Boolean = false,
        keepSpotifySynced: Boolean = true,
        onProgress: (done: Int, total: Int, playlistName: String) -> Unit = { _, _, _ -> }
    ): SpotifyImportResult {
        val (payload, err) = SpotifyPlaylistImporter.fetchPlaylist(url)
        if (err != null || payload == null) return SpotifyImportResult(error = err ?: SpotifyImportError.FetchFailed)
        val total = payload.tracks.size
        onProgress(0, total, payload.name)
        val matched = matchSpotifyTracks(payload, onProgress)
        if (matched.isEmpty()) {
            return SpotifyImportResult(playlistName = payload.name, matchedCount = 0, totalCount = total, error = SpotifyImportError.NoMatches)
        }
        val snapshots = matched.map { it.librarySnapshot() }
        val localId = library.createPlaylistWithTracks(payload.name, snapshots)
        syncDao.putSpotify(SpotifySyncRow(
            localPlaylistId = localId,
            spotifyId = payload.id,
            accountScope = ytmSession?.cacheScope ?: "anonymous",
            baseEntries = matched.joinToString("\n") { it.id },
            lastSyncedAtMs = System.currentTimeMillis(),
            syncEnabled = keepSpotifySynced
        ))
        if (realPlayback && ytmSession?.signedIn?.value == true && _syncAutoEnabled.value) {
            syncController.ensureLocalPlaylistLinked(localId)
        }
        return SpotifyImportResult(playlistName = payload.name, matchedCount = matched.size, totalCount = total)
    }

    private suspend fun matchSpotifyTracks(
        payload: SpotifyPlaylistPayload,
        onProgress: (done: Int, total: Int, playlistName: String) -> Unit
    ): List<Track> {
        val total = payload.tracks.size
        val matched = mutableListOf<Track>()
        val source = ytm
        payload.tracks.forEachIndexed { index, ref ->
            val found = if (source != null) {
                val matchQuery = TrackMatchingEngine.MatchQuery(title = ref.title, artist = ref.artist)
                TrackMatchingEngine.resolveCached(matchQuery) { searchStr ->
                    (source.searchTracks(searchStr, limit = 6) as? CatalogResult.Success)?.items.orEmpty()
                }
            } else {
                catalog.tracks.firstOrNull {
                    it.title.contains(ref.title, ignoreCase = true) ||
                        (ref.artist.isNotBlank() && it.artistLabel.contains(ref.artist, ignoreCase = true))
                }
            }
            if (found != null) matched += found
            onProgress(index + 1, total, payload.name)
        }
        return matched
    }

    internal fun spotifySync(id: Long) = syncDao.observeSpotify(id)

    internal fun setSpotifySyncEnabled(id: Long, enabled: Boolean) {
        viewModelScope.launch {
            val row = syncDao.spotify(id) ?: return@launch
            syncDao.putSpotify(row.copy(syncEnabled = enabled))
        }
    }

    /** Adds only newly matched Spotify tracks; local edits and unmatched existing rows are untouched. */
    internal suspend fun refreshSpotifyPlaylist(id: Long): Int {
        val row = syncDao.spotify(id) ?: return -1
        val (payload, err) = SpotifyPlaylistImporter.fetchPlaylist("https://open.spotify.com/playlist/${row.spotifyId}")
        if (err != null || payload == null) return -1
        val matched = matchSpotifyTracks(payload) { _, _, _ -> }
        val existing = library.readEntries(id).mapNotNull { runCatching { libraryTrack(it.snapshot).id }.getOrNull() }.toMutableSet()
        var added = 0
        for (track in matched) {
            if (!existing.add(track.id)) continue
            library.addEntry(LocalPlaylistEntry(playlistId = id, snapshot = track.librarySnapshot()))
            added++
        }
        syncDao.putSpotify(row.copy(baseEntries = matched.joinToString("\n") { it.id }, lastSyncedAtMs = System.currentTimeMillis()))
        return added
    }

    internal fun updateSpotifyPlaylist(id: Long) {
        viewModelScope.launch { refreshSpotifyPlaylist(id) }
    }

    /**
     * Saves a third-party YouTube Music playlist as a read-only local copy. It is explicitly
     * detached from remote push, so the original playlist is never modified by local edits.
     */
    internal suspend fun saveRemotePlaylistCopy(
        remoteId: String,
        title: String,
        entries: List<TrackEntry>
    ): Long? {
        if (entries.isEmpty()) return null
        val account = ytmSession?.cacheScope ?: "anonymous"
        syncDao.links(account).firstOrNull {
            it.remotePlaylistId == remoteId &&
                (it.ownership == PlaylistOwnership.SAVED || it.ownership == PlaylistOwnership.READ_ONLY)
        }?.let { existing ->
            if (syncDao.playlist(existing.localPlaylistId) != null) return existing.localPlaylistId
        }
        val localId = library.insertPlaylist(LocalPlaylist(name = title.trim().ifBlank { "YouTube Music" }))
        entries.forEach { entry ->
            library.addEntry(LocalPlaylistEntry(playlistId = localId, snapshot = entry.track.librarySnapshot()))
        }
        val localEntries = library.readEntries(localId)
        val baseLocal = runCatching { SyncSnapshots.encodeLocal(localEntries) }.getOrDefault("[]")
        syncDao.putLink(
            PlaylistSyncRow(
                localPlaylistId = localId,
                remotePlaylistId = remoteId,
                accountScope = account,
                ownership = PlaylistOwnership.SAVED,
                baseName = title.trim().ifBlank { "YouTube Music" },
                baseLocal = baseLocal,
                baseRemote = "[]",
                lastSyncedAtMs = System.currentTimeMillis(),
                syncEnabled = false
            )
        )
        return localId
    }

    internal fun reorderPlaylist(playlistId: Long, ordered: List<LocalPlaylistEntry>) {
        viewModelScope.launch {
            library.reorderEntries(playlistId, ordered)
            syncController.localPlaylistChanged(playlistId)
        }
    }

    fun removePlaylistEntry(playlistId: Long, entryId: Long) {
        viewModelScope.launch {
            library.removeEntry(playlistId, entryId)
            syncController.localPlaylistChanged(playlistId)
        }
    }

    internal fun restorePlaylistEntry(entry: LocalPlaylistEntry) {
        viewModelScope.launch {
            library.restoreEntry(entry)
            syncController.localPlaylistChanged(entry.playlistId)
        }
    }

    internal fun renameLocalPlaylist(playlistId: Long, name: String) {
        viewModelScope.launch { syncController.renameLocalPlaylist(playlistId, name) }
    }

    internal fun deleteLocalPlaylist(playlistId: Long, deleteRemote: Boolean) {
        viewModelScope.launch { syncController.deleteLocalPlaylist(playlistId, deleteRemote) }
    }

    internal fun resolvePlaylistConflict(playlistId: Long, choice: String) {
        viewModelScope.launch { syncController.resolveConflict(playlistId, choice) }
    }

    fun toggleSimulatedDownload(id: String) {
        _downloaded.update { if (id in it) it - id else it + id }
        preferences.edit().putStringSet("simulated-downloads", _downloaded.value).apply()
    }

    fun toggleDownload(track: Track) {
        if (!realPlayback) {
            toggleSimulatedDownload(track.id)
            return
        }
        viewModelScope.launch {
            offlineDownloads.ensureLoaded()
            if (offlineDownloads.isDownloading(track.id)) {
                offlineDownloads.cancel(listOf(track.id))
            } else if (offlineDownloads.isDownloaded(track.id)) {
                offlineDownloads.remove(track.id)
                audioResolutionChanged()
            } else {
                val downloaded = offlineDownloads.downloadResolved(track) { t -> resolveDownloadSource(t) }
                if (downloaded) audioResolutionChanged()
            }
        }
    }

    fun downloadTracks(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        if (!realPlayback) {
            val ids = tracks.filter(Track::available).map(Track::id).toSet()
            _downloaded.update { it + ids }
            preferences.edit().putStringSet("simulated-downloads", _downloaded.value).apply()
            return
        }
        viewModelScope.launch {
            val downloaded = offlineDownloads.downloadAllResolved(tracks) { t -> resolveDownloadSource(t) }
            if (downloaded > 0) audioResolutionChanged()
        }
    }

    /** Cancels the running or queued downloads among [trackIds]; partial files are removed. No-op for simulated downloads. */
    fun cancelDownloads(trackIds: Collection<String>) {
        if (realPlayback) offlineDownloads.cancel(trackIds)
    }

    fun setDownloadsPaused(paused: Boolean) {
        if (realPlayback) offlineDownloads.setPaused(paused)
    }

    fun clearOfflineDownloads() {
        viewModelScope.launch {
            offlineDownloads.ensureLoaded()
            offlineDownloads.clearAll()
        }
    }

    fun rememberSearch(value: String) {
        val query = value.trim()
        if (query.isEmpty()) return
        _recent.update { (listOf(query) + it.filterNot { old -> old.equals(query, true) }).take(6) }
        preferences.edit().putString("searches", _recent.value.joinToString("\n")).apply()
    }

    fun clearSearches() {
        _recent.value = emptyList()
        preferences.edit().putString("searches", "").apply()
    }
}

// Resolves local audio strictly inside filesDir/audio/ to prevent path traversal.
private val SAFE_LOCAL_TRACK_ID = Regex("^[A-Za-z0-9._-]+$")
internal fun resolveLocalAudioUri(filesDir: File, trackId: String): String? {
    if (!SAFE_LOCAL_TRACK_ID.matches(trackId) || ".." in trackId) return null
    val audioDir = File(filesDir, "audio").canonicalFile
    val candidate = File(audioDir, trackId).canonicalFile
    return candidate.takeIf { it.parentFile == audioDir && it.isFile }?.toURI()?.toString()
}

// Migrates persisted favorites to track:/album:/artist: keys without dropping any entry: legacy untyped ids,
// "release:" keys and artist keys that carried a Record id ("artist-<id>" or "artist:<id>") become artist-name keys.
internal fun typedLibraryKey(stored: String, records: List<Record>): String {
    val artistOf = { id: String -> records.find { it.id == id }?.artist }
    return when {
        stored.startsWith("release:") -> libraryKey(LibraryKind.Album, stored.removePrefix("release:"))
        stored.startsWith("artist:") -> libraryKey(LibraryKind.Artist, stored.removePrefix("artist:").let { artistOf(it) ?: it })
        ':' in stored -> stored
        stored.startsWith("artist-") -> libraryKey(LibraryKind.Artist, stored.removePrefix("artist-").let { artistOf(it) ?: it })
        records.any { it.id == stored } -> libraryKey(LibraryKind.Album, stored)
        else -> libraryKey(LibraryKind.Track, stored)
    }
}
