package com.wave.music

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Spotify import fan-out: enough to overlap the round trips, low enough not to trip the catalogue. */
internal const val SPOTIFY_MATCH_CONCURRENCY = 3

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
            EditorialHero, QuickGrid, Stations, Releases, Discovery, MusicVideos, DailyDiscover, Community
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
    val catalog: CatalogRepository = Catalog,
    /**
     * Replaces the YouTube Music provider. The app never passes it; the instrumented test needs a
     * provider whose timing it controls to reach [startSmartRadio]'s request guard, which returns
     * early when the provider is null.
     */
    private val ytmOverride: CatalogRepository? = null
) : AndroidViewModel(application), PlaybackController {
    // Library and playback stay on the simulated catalog; Buscar, Home releases and real detail pages consult MusicBrainz (debug pilot).
    private val simulatedFixture = catalog === AdversarialCatalog
    internal val playbackResolver: WavePlaybackResolver =
        if (!simulatedFixture && BuildConfig.REAL_PLAYBACK) WavePlaybackResolver.getOrCreate(application)
        else WavePlaybackResolver(application, ytmEnabled = !simulatedFixture)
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
    private val _market get() = playbackResolver.marketFlow
    val market get() = playbackResolver.market
    // False until the user (or the welcome flow) stores a region; the welcome flow then suggests one from the system country.
    val marketChosen: Boolean get() = homePreferences.contains("market")
    private val _rhythms = MutableStateFlow(homePreferences.getStringSet("rhythms", emptySet()).orEmpty().toSet())
    val rhythms = _rhythms.asStateFlow()
    private val appearanceState = AppearanceSettingsState(homePreferences)
    val themeMode = appearanceState.themeMode
    fun setThemeMode(mode: ThemeMode) = appearanceState.setThemeMode(mode)

    val dynamicColorsEnabled = appearanceState.dynamicColorsEnabled
    fun setDynamicColorsEnabled(enabled: Boolean) = appearanceState.setDynamicColorsEnabled(enabled)

    private val _audioQuality get() = playbackResolver.audioQuality
    val audioQuality get() = playbackResolver.audioQuality

    fun setAudioQuality(quality: AudioQuality) {
        if (!playbackResolver.updateAudioQuality(quality)) return
        audioResolutionChanged()
    }

    private val soundState = SoundSettingsState(
        preferences = homePreferences,
        onSkipSilenceChanged = { enabled -> transport?.setSkipSilence(enabled) },
        onAudioEffectsChanged = { preset, normalize -> transport?.setAudioEffects(preset, normalize) },
        onCrossfadeChanged = { clamped -> (engine as? TransportPlaybackEngine)?.crossfadeSeconds = clamped }
    )
    val skipSilence = soundState.skipSilence
    fun setSkipSilence(enabled: Boolean) = soundState.setSkipSilence(enabled)

    val equalizerPreset = soundState.equalizerPreset
    fun setEqualizerPreset(preset: EqualizerPreset) = soundState.setEqualizerPreset(preset)

    val normalizeLoudness = soundState.normalizeLoudness
    fun setNormalizeLoudness(enabled: Boolean) = soundState.setNormalizeLoudness(enabled)

    val crossfadeSeconds = soundState.crossfadeSeconds
    fun setCrossfadeSeconds(seconds: Int) = soundState.setCrossfadeSeconds(seconds)

    private val _offlineOnlyMode get() = playbackResolver.offlineOnlyMode
    val offlineOnlyMode get() = playbackResolver.offlineOnlyMode

    fun setOfflineOnlyMode(enabled: Boolean) {
        if (!playbackResolver.updateOfflineOnlyMode(enabled)) return
        audioResolutionChanged()
        if (!enabled) syncController.wake()
    }


    private var audioInfoOperation: Long? = null
    private val _currentAudioInfo = MutableStateFlow<AudioStreamInfo?>(null)
    internal val currentAudioInfo = _currentAudioInfo.asStateFlow()

    private val homeLayoutState = HomeLayoutState(homePreferences)
    val homeModuleOrder = homeLayoutState.order
    val hiddenHomeModules = homeLayoutState.hidden
    fun moveHomeModule(module: HomeModule, delta: Int) = homeLayoutState.move(module, delta)
    fun toggleHomeModule(module: HomeModule) = homeLayoutState.toggle(module)
    fun resetHomeLayout() = homeLayoutState.reset()

    fun clearCaches() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            homeFeedCache.clear()
            podcastSummaryCache.clear()
            failedPodcastSummaries.clear()
        }
        playbackResolver.ytm?.clearCache()
    }

    fun setMarket(value: String) {
        if (!playbackResolver.updateMarket(value)) return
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

    private val scrobbleState = ScrobbleState(
        preferences = homePreferences,
        store = if (simulatedFixture) null else ScrobbleSecretsStore(application.noBackupFilesDir)
    )
    val listenBrainzConfigured = scrobbleState.listenBrainzConfigured
    val lastFmConfigured = scrobbleState.lastFmConfigured
    val listenBrainzEnabled = scrobbleState.listenBrainzEnabled
    val lastFmEnabled = scrobbleState.lastFmEnabled

    init {
        if (!simulatedFixture) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                scrobbleState.loadSecrets()
            }
        }
    }

    fun setListenBrainzEnabled(enabled: Boolean) = scrobbleState.setListenBrainzEnabled(enabled)
    fun setLastFmEnabled(enabled: Boolean) = scrobbleState.setLastFmEnabled(enabled)
    fun saveListenBrainzToken(token: String): Boolean = scrobbleState.saveListenBrainzToken(token)
    fun clearListenBrainzToken() = scrobbleState.clearListenBrainzToken()
    fun saveLastFmCredentials(apiKey: String, sharedSecret: String, sessionKey: String): Boolean =
        scrobbleState.saveLastFmCredentials(apiKey, sharedSecret, sessionKey)
    fun clearLastFmCredentials() = scrobbleState.clearLastFmCredentials()

    private fun scrobbleCompleted(track: Track, startedAtMs: Long) {
        val secrets = scrobbleState.currentSecrets() ?: return
        val startedAtEpochSec = startedAtMs / 1_000L
        if (listenBrainzEnabled.value && secrets.hasListenBrainz) {
            val token = secrets.listenBrainzToken
            viewModelScope.launch {
                runCatching { ListenBrainzClient.submitListen(token, track, startedAtEpochSec) }
            }
        }
        if (lastFmEnabled.value && secrets.hasLastFm) {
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

    /**
     * The liked collection on disk. Without it every cold start paid a page request and the liked
     * screen paid the whole pagination — about thirty-three requests for 1627 rows.
     */
    private val likedTracksCache = LikedTracksCache(File(application.filesDir, "liked_tracks_cache.json"))

    /** Seeds the liked pages from disk before any request; true when the entry was fresh enough. */
    private fun seedLikedTracksFromCache(): Boolean {
        val scope = currentRemoteScope()
        val cached = likedTracksCache.read(scope) ?: return false
        val fresh = likedTracksCache.isFresh(scope)
        if (!likedManager.seedFromCache(cached, complete = fresh)) return false
        if (fresh) accountLibraryStatus.complete(AccountLibrarySection.LikedSongs)
        QaAudit.cache("liked_tracks", "disk", fresh)
        return fresh
    }

    private fun persistLikedTracksCache() {
        val tracks = likedManager.remoteTracks.value
        if (tracks.isEmpty()) return
        likedTracksCache.write(currentRemoteScope(), tracks)
    }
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
        // Before the sections: the liked list is the longest collection in the app and the one
        // whose screen must never open empty.
        seedLikedTracksFromCache()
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

    /**
     * Whether the last attempt to read the whole collection failed. The card reads this: a page that
     * failed to arrive left `complete` false and the card on "Carregando" for good, with nothing on
     * screen able to ask again — restoring the connection changed nothing because the screen's
     * effect had no reason to re-run.
     */
    private val _likesLoadFailed = MutableStateFlow(false)
    val likesLoadFailed = _likesLoadFailed.asStateFlow()

    internal fun ensureLikedSongsComplete() {
        if (!realPlayback || ytmSession?.signedIn?.value != true) return
        // Asking again is the retry: the flag has to drop while the attempt runs, or the screen keeps
        // offering "try again" over a request that is already in flight.
        _likesLoadFailed.value = false
        val generation = remoteGeneration
        viewModelScope.launch {
            val before = likedManager.pagesReadFromNetwork
            val complete = likedManager.ensureRemoteComplete()
            // The answer belongs to the account that asked. Written after a switch, a page read
            // that lost its account put "could not load" over a collection that was loading fine —
            // and the screen offered a retry for a failure that never happened.
            if (generation != remoteGeneration) return@launch
            _likesLoadFailed.value = !complete
            // Writing the cache stamps it as fresh. Doing that after a seed that came from the cache
            // itself renewed the 24 h TTL without ever asking the account, so a like made in another
            // client could never appear.
            if (complete && likedManager.pagesReadFromNetwork > before) persistLikedTracksCache()
            // A collection asked for while the list was incomplete is delivered now, without the
            // person pressing the button again: the request stands until it is served or cancelled.
            // The phase was the wrong test: with a like draining at that exact moment it is
            // DRAINING, and the request was not delivered even though the list had just arrived.
            if (complete && likesRequest.needsAsking()) {
                requestLikesOfflineBatch()
            }
        }
    }

    private val _likesOfflineEnabled = MutableStateFlow(LikesOfflinePreferences.enabled(homePreferences))

    /** Whether the liked songs are kept downloaded ("Curtidas offline"). Persisted; see [LikesOfflinePolicy]. */
    val likesOfflineEnabled = _likesOfflineEnabled.asStateFlow()

    /**
     * Records the switch. Enabling does not start anything by itself — the caller asks for the batch,
     * because only the screen knows whether the liked list is complete enough to promise a size.
     */
    internal fun setLikesOfflineEnabled(enabled: Boolean) {
        LikesOfflinePreferences.setEnabled(homePreferences, enabled)
        _likesOfflineEnabled.value = enabled
        if (enabled) startLikesOfflineNetworkWatch()
    }

    /**
     * The connection class the "only on Wi-Fi" rule reads. Observed, not read once: the screen
     * recomposes and the queue retries when the phone changes networks, which is what a request
     * made on mobile data needs in order to start by itself when Wi-Fi arrives.
     */
    private val _likesOfflineNetwork = MutableStateFlow(LikesOfflineNetwork.Offline)
    internal val likesOfflineNetwork = _likesOfflineNetwork.asStateFlow()

    /**
     * What the batch is doing. One value, because the three flags this replaces could disagree:
     * `running` mirrored a job that the cancel path never stopped, and the request flags were
     * cleared and re-armed in four different places.
     */
    private val _likesOfflinePhase = MutableStateFlow(LikesOfflinePhase.IDLE)
    internal val likesOfflinePhase = _likesOfflinePhase.asStateFlow()

    /**
     * A collection asked for with the button that has not been delivered yet. Consent, not state:
     * the phase says what is happening, this says on whose behalf. Without it, the drain re-armed the
     * request for every deferred queue and a person who only turned on "download new likes" got the
     * whole collection on the next Wi-Fi.
     */
    private val likesRequest = LikesRequest()
    /**
     * The tracks the running drain handed to the manager.
     *
     * What a stop has to abort is this: the queue's ids are what has not started, and the batch in
     * flight has already left the queue. Provenance is the download record's `origin`, which also
     * covers a like queued but never downloaded; using a set of ids the batch had produced as a
     * cancel list aborted a manual download of a track the batch had made minutes before.
     */
    @Volatile private var drainBatchIds: Set<String> = emptySet()

    /**
     * A "download everything now" still waiting for Wi-Fi. Not the switch: pressing the button is
     * consent for this collection, and the switch is consent for future likes.
     *
     * Written only by [setPhase], as a mirror of the phase.
     */
    private val _likesOfflineRequested = MutableStateFlow(false)
    internal val likesOfflineRequested = _likesOfflineRequested.asStateFlow()

    private var likesOfflineNetworkJob: Job? = null

    /** Starts the observation once; repeated calls are free while the observation is still alive. */
    internal fun startLikesOfflineNetworkWatch() {
        // "Not null" was the wrong question: a job that has finished is not a job that watches.
        // The collector below does network work, so the first exception ended the observation for
        // the rest of the process and every later call returned here without starting anything.
        if (likesOfflineNetworkJob?.isActive == true) return
        likesOfflineNetworkJob = viewModelScope.launch {
            // The catch-up that starts this runs from an init block, and viewModelScope dispatches
            // on Main.immediate, so a collect starting here would run its first emission inside
            // the constructor — where `likesOfflineQueue`, declared far below, is still null. It
            // crashed the app on every launch with the switch on. Yielding hands the work to the
            // next main-loop turn, after the class has finished initialising; the same reason the
            // playback collector below is declared after the flow it reads.
            yield()
            LikesOfflineNetworks.flow(getApplication())
                .onCompletion { cause -> debugLog { "likes network watch ended ${cause?.javaClass?.simpleName}" } }
                .collect { network ->
                val was = _likesOfflineNetwork.value
                _likesOfflineNetwork.value = network
                if (was != network) debugLog { "likes network=$network was=$was" }
                if (network == LikesOfflineNetwork.Local && was != network) {
                    // The resume reaches the account and the catalogue. An exception here used to
                    // end the collection, and with it the only observer that could ever bring a
                    // request that waits for Wi-Fi back to life.
                    try {
                        resumeLikesOfflineOnWifi()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        debugLog { "likes network resume failed ${e.javaClass.simpleName}" }
                    }
                }
            }
        }
    }

    private fun stopLikesOfflineNetworkWatch() {
        likesOfflineNetworkJob?.cancel()
        likesOfflineNetworkJob = null
    }

    /**
     * What waited for Wi-Fi starts when it arrives: the queued likes of the automatic mode and, if
     * it is still pending, the request the button made. Nothing here asks for anything new.
     */
    private suspend fun resumeLikesOfflineOnWifi() {
        debugLog {
            "likes network resume phase=${_likesOfflinePhase.value} " +
                "queued=${likesOfflineQueue.size()} requested=${likesRequest.requested} " +
                "enabled=${_likesOfflineEnabled.value}"
        }
        // A collection that is still asked for and has nothing queued has to be read again: it may
        // have been asked for while the list was incomplete, or while there was no connection at all.
        // Everything else is the queue's decision — and the queue does not consult the switch.
        // Asked-and-not-yet-queued, not "the queue happens to be empty": a single like in the queue
        // made this false, and the collection was never read again.
        if (likesRequest.needsAsking()) {
            requestLikesOfflineBatch()
            return
        }
        pump()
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
                                    // Only a network page may renew the cache's freshness. With
                                    // `remoteLoadedOnce` already set by the disk seed,
                                    // `loadFirstPage` answers true without a single request, and
                                    // writing the file then stamped it as read just now — the 24 h
                                    // TTL renewed itself and a like made in another client could
                                    // never appear.
                                    val before = likedManager.pagesReadFromNetwork
                                    val loaded = likedManager.loadFirstPage(forceRefresh)
                                    if (generation == remoteGeneration && loaded) {
                                        accountLibraryStatus.complete(section)
                                        // The read that finishes here is a whole read for an account
                                        // whose likes fit in one page, and the liked screen will
                                        // later find nothing new to read and write nothing. Without
                                        // this the file was only ever written by the screen, so the
                                        // account library was read from the network on every launch.
                                        if (likedManager.complete.value &&
                                            likedManager.pagesReadFromNetwork > before
                                        ) persistLikedTracksCache()
                                    }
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

    private fun currentRemoteScope(): String =
        "${ytmSession?.cacheScope ?: "anonymous"}|${_market.value}|${java.util.Locale.getDefault().toLanguageTag()}"
    val ytmSession: YouTubeMusicSession? get() = playbackResolver.ytmSession
    val remoteSessionScope get() = playbackResolver.remoteSessionScope
    val youtube: CatalogRepository? get() = ytmOverride ?: playbackResolver.ytm

    /**
     * Which radio request is still current. Bumped by a new request and by the listener choosing
     * something to play — a queue, a playlist or a queued entry — and by nothing else: autoplay
     * appending tracks and the current track ending on its own must not cancel a request the
     * listener is waiting for.
     */
    private val radioRequestId = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * What the caller knows about the entry that is about to end, consumed once by the close.
     *
     * The state cannot tell a manual advance at 99 % from a track heard to the end; the code that
     * asked for the change can. It is an atomic because the close runs in the collector while the
     * request may come from anywhere the UI can call from.
     *
     * The entry it belongs to travels with it. A stamp with no owner outlives the call that made it —
     * the entry it was written for can already be closed, and the tracker keeps its id — and the next
     * entry then inherits a reason nobody wrote for it: a queue installed over an entry that was
     * already closed stamped `QUEUE_REPLACED` on a track the listener heard to the end.
     */
    private val pendingEnd = java.util.concurrent.atomic.AtomicReference<Pair<String, String>?>(null)

    private val offlineDownloads get() = playbackResolver.offlineDownloads
    private val localAudioIndex get() = playbackResolver.localAudioIndex
    internal val audioSourceSettings get() = playbackResolver.audioSourceSettings
    internal val localAudioIndexCount get() = playbackResolver.localAudioIndex.entryCount
    internal val localAudioIndexLastScannedAtMs get() = playbackResolver.localAudioIndex.lastIndexedAtMs
    internal val localAudioIndexLoaded get() = playbackResolver.localAudioIndex.indexLoaded
    internal val muzoData get() = playbackResolver.muzoData
    internal val audioSourceRegistry get() = playbackResolver.audioSourceRegistry
    internal val audioSourceResolver get() = playbackResolver.audioSourceResolver
    // Real playback is owned by the process/service-scoped runtime so it survives the UI model.
    private val runtime: WavePlaybackRuntime? =
        if (!simulatedFixture && BuildConfig.REAL_PLAYBACK) WavePlaybackRuntime.getOrCreate(application, catalog) else null
    private val transport: Media3Transport? get() = runtime?.transport
    val realPlayback: Boolean = runtime != null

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

    private fun onCurrentAudioUriLoaded(
        track: Track,
        uri: String,
        operation: Long,
        resolved: ResolvedAudioSource?
    ) {
        audioInfoOperation = operation
        val provider = resolved?.provider ?: playbackResolver.providerForUri(uri)
        // The tracker answers for the destinations: it accumulates which source delivered each
        // second, and the account's rule reads that fact. The play itself is counted locally
        // whatever the source, so the app's own statistics keep the "played from a file" fact.
        listeningSession.onAudioProvider(track.id, provider, System.currentTimeMillis())
        if (resolved != null) publishResolvedAudioInfo(track, resolved)
        else _currentAudioInfo.value = AudioStreamInfo(
            codec = "", bitrateKbps = 0, trackId = track.id, provider = provider?.key,
            isOffline = provider == AudioSourceId.LocalFiles || provider == AudioSourceId.Downloads,
            qualityPreference = audioSourceSettings.settings.value.quality
        )
    }

    private fun audioResolutionChanged() = playbackResolver.audioResolutionChanged()

    internal fun onMuzoConnectionChanged() = playbackResolver.onMuzoConnectionChanged()

    internal suspend fun setMuzoCreditConsent(granted: Boolean): Boolean =
        playbackResolver.setMuzoCreditConsent(granted)

    private suspend fun resolveDownloadSource(track: Track): ResolvedAudioSource? =
        playbackResolver.resolveDownloadSource(track, onWifi = onLocalNetwork())

    /** The one network this batch may spend: the same local-only rule the decision used. */
    private fun onLocalNetwork(): Boolean =
        LikesOfflinePolicy.permitsDownload(true, LikesOfflineNetworks.classify(getApplication()))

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

    internal fun setDiscoverLosslessOnDownloads(enabled: Boolean) {
        audioSourceSettings.setDiscoverLosslessOnDownloads(enabled)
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

    /**
     * B.3: points the lossless source at the user's own addon. An address that cannot work is refused
     * rather than stored, and null (or the community default) restores the shared instance.
     *
     * @return true when the stored source changed and playback was re-planned.
     */
    internal fun setQobuzAddonUrl(raw: String?): Boolean {
        val changed = audioSourceSettings.setQobuzAddonUrl(raw)
        if (changed) audioResolutionChanged()
        return changed
    }

    /** Read-only manifest check used by the Settings "test connection" button. */
    internal suspend fun testQobuzAddon(rawUrl: String): QobuzAddonProbeResult =
        playbackResolver.testQobuzAddon(rawUrl)

    private val runtimeUiHooks = object : WavePlaybackUiHooks {
        override fun onAudioSelectionChanged() {
            audioInfoOperation = null
            _currentAudioInfo.value = null
        }

        override fun onCurrentAudioOperation(
            track: Track,
            uri: String,
            operation: Long,
            resolved: ResolvedAudioSource?
        ) = onCurrentAudioUriLoaded(track, uri, operation, resolved)

        override fun onAudioResolutionFailed(track: Track, issue: AudioResolutionReason?) {
            _currentAudioInfo.value = AudioStreamInfo(
                codec = "",
                bitrateKbps = 0,
                trackId = track.id,
                qualityPreference = audioSourceSettings.settings.value.quality,
                resolutionIssue = issue ?: AudioResolutionReason.NoCompatibleSource
            )
        }

        override fun onNormalizationChanged(operation: Long, requested: Boolean, gain: Float) {
            val previous = _currentAudioInfo.value
            if (operation == audioInfoOperation && previous != null &&
                (previous.normalizationRequested != requested || previous.normalizationGain != gain)
            ) {
                _currentAudioInfo.value = previous.copy(
                    normalizationRequested = requested,
                    normalizationGain = gain
                )
            }
        }

        override fun onAudioFormatChanged(operation: Long, info: AudioStreamInfo) {
            val previous = _currentAudioInfo.value
            if (operation == audioInfoOperation && previous != null) {
                _currentAudioInfo.value = mergeAudioInputFormat(previous, info)
            }
        }

        override fun onPlayingFromChanged(label: String?, route: String?) {
            _playingFrom.value = PlayingFrom.of(label, route)
        }

        override fun onQueueRestored() {
            // The checkpoint brings the entries back without the map that carried their origin, so
            // the queue is restored as what it is — not as the choice that put those ids there in
            // the previous process.
            if (!playback.value.hasStarted) return
            queueProvenance.installed(playback.value.queueGeneration, PlayStrategy.RESTORED)
        }

        override fun onAutoplayAppended(entryId: String, sourceRank: Int) {
            this@MusicModel.onAutoplayAppended(entryId, sourceRank)
        }

        override fun autoplayFilters(): Pair<Set<String>, Set<String>> =
            dislikedTrackIds.value to sessionEarlySkippedIds.value

        override fun excludedArtistKeys(): Set<String> = excludedArtistKeys.value

        override fun onToggleCurrentLike(): Boolean {
            val state = playback.value
            if (!state.hasStarted) return false
            save(libraryKey(LibraryKind.Track, state.track.id), state.track)
            return true
        }

        override fun onSkipNext(): Boolean {
            next()
            return true
        }

        override fun onSkipPrevious(): Boolean {
            previous()
            return true
        }

        override fun onPlayTrackById(trackId: String): Boolean {
            viewModelScope.launch {
                val pool = (offlineTracks.value + savedTracks.value + listeningHistory.value + catalog.tracks)
                    .distinctBy(Track::id)
                val target = pool.firstOrNull { it.id == trackId } ?: return@launch
                play(pool, target)
            }
            return true
        }
    }

    private val engine: PlaybackController =
        runtime?.engine ?: SimulatedPlaybackEngine(viewModelScope, catalog, startEmpty = false)

    /**
     * The countdown is owned by the process runtime when real playback is on, so it keeps ticking
     * after this model is cleared. The simulated engine has no runtime (and its playback stops with
     * the UI anyway), so it gets a controller bound to the model scope.
     */
    private val sleepTimer: SleepTimerController =
        runtime?.sleepTimer ?: SleepTimerController(
            scope = viewModelScope,
            onExpired = { if (playback.value.playing) toggle() }
        )
    val sleepTimerSeconds: StateFlow<Int?> get() = sleepTimer.remainingSeconds

    private val _playbackSpeed = MutableStateFlow(1f)
    val playbackSpeed = _playbackSpeed.asStateFlow()
    private val _realDurationSeconds = MutableStateFlow(0)
    val realDurationSeconds = _realDurationSeconds.asStateFlow()
    private val _realDurationTrackId = MutableStateFlow<String?>(null)
    val realDurationTrackId = _realDurationTrackId.asStateFlow()
    private var resumeSeekJob: Job? = null

    init {
        if (runtime != null) {
            runtime.attach(runtimeUiHooks)
            runtime.applySettings(
                skipSilence = skipSilence.value,
                equalizerPreset = equalizerPreset.value,
                normalizeLoudness = normalizeLoudness.value,
                crossfadeSeconds = crossfadeSeconds.value,
            )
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
        val activeTransport = transport
        activeTransport?.setSpeed(_playbackSpeed.value)
        resumeSeekJob?.cancel()
        if (savedFrac != null && savedFrac in 0.02f..0.94f) {
            resumeSeekJob = viewModelScope.launch {
                if (activeTransport != null) {
                    repeat(30) {
                        if (activeTransport.durationMs > 0L) {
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

    fun setSleepTimer(minutes: Int?) = sleepTimer.set(minutes)

    private fun invalidateRemoteSession() {
        playbackResolver.invalidateRemoteSession()
        audioInfoOperation = null
        _currentAudioInfo.value = null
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
        playbackResolver.ytm?.clearCache()
        // A request about one account's liked collection is not consent for another's. The resume
        // reads whoever is signed in now, and it used to start downloading that collection — gigabytes
        // of somebody's data and storage — without anyone having asked for it in this account.
        // The drain belongs to the account it started for. Stopping it through the one door is what
        // keeps the old account's batch from being written after the account is gone.
        stopDrain()
        _likesLoadFailed.value = false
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

        /**
         * How long a radio start waits for the taste profile to come back from the database. The
         * read is one indexed pass over at most 10k rows, so it lands in milliseconds; the cap only
         * exists so a wedged database cannot hold playback itself.
         */
        const val PROFILE_SEED_WAIT_MS = 3_000L

        private const val EXCLUDED_ARTISTS = "excluded_artists"

        /**
         * Marks the stored exclusions as already folded. Without it every start folds the keys a
         * second time, and a folded key is not always a fixed point: `R.E.M.` folds to `r e m`,
         * which folds again to `r m`.
         */
        private const val EXCLUDED_ARTISTS_VERSION = "excluded_artists_version"
        private const val EXCLUDED_ARTISTS_FOLDED = 1

        /**
         * How long a new drain waits for the previous one to finish unwinding.
         *
         * Longer than any handover that is going to happen — the transfers of a cancelled drain are
         * aborted, so it ends in milliseconds — and short enough that a wedge cannot hold the queue
         * for good. Past it, ownership is what keeps the old drain harmless.
         */
        const val DRAIN_HANDOVER_MS = 5_000L
    }

    override fun onCleared() {
        // The drain outlives this model through the download manager, which belongs to the process
        // runtime. Cancelling the scope stops the coroutine; only this stops the transfer.
        stopDrain()
        ytmSession?.onScopeChanged = null
        profileJob?.cancel()
        // The countdown is deliberately not cancelled here: with real playback it belongs to the
        // process runtime and must outlive this model (the timer's whole point is the phone being
        // locked with the UI gone). Without a runtime, viewModelScope cancels it with the model.
        resumeSeekJob?.cancel()
        if (runtime != null) {
            // Keep the runtime engine, queue, recovery and service callbacks alive in the
            // background; only stop forwarding state updates to this UI instance.
            runtime.detachUi(runtimeUiHooks)
        } else {
            playbackResolver.dispose()
        }
        stopLikesOfflineNetworkWatch()
    }
    override val playback get() = engine.playback
    override val progress get() = engine.progress
    override val durationMs get() = engine.durationMs
    override fun foreground(active: Boolean) {
        // The process runtime keeps the playback clock alive in the background (checkpoint,
        // recovery position and auto-advance); only the simulated engine follows UI lifecycle.
        engine.foreground(runtime != null || active)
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
    private fun setPlayingFrom(source: PlayingFrom?) {
        _playingFrom.value = source
        runtime?.updatePlayingFrom(source?.label, source?.route)
    }
    internal fun playFrom(source: PlayingFrom?, tracks: List<Track>, track: Track? = null) =
        installSelection(source) { engine.play(tracks, track) }
    internal fun playEntriesFrom(source: PlayingFrom?, entries: List<TrackEntry>, entryId: String? = null) =
        installSelection(source) { engine.playEntries(entries, entryId) }
    override fun play(tracks: List<Track>, track: Track?) =
        installSelection(null) { engine.play(tracks, track) }
    override fun playEntries(entries: List<TrackEntry>, entryId: String?) =
        installSelection(null) { engine.playEntries(entries, entryId) }

    /**
     * Declares where the selection came from, then installs it.
     *
     * The order is the whole point, and it used to be the other way round: the playback state is a
     * `StateFlow` collected on `Dispatchers.Main.immediate`, so a value written while the main thread
     * is busy resumes the listening collector **inside** the install, on the same thread. Reading the
     * route after installing therefore read the previous one, and every queue that declared a source
     * — the radio, the search, the library — recorded `surface = unknown` on its first entry. Writing
     * the declaration first is what makes the entry the same call installs be born with its context.
     */
    private inline fun installSelection(
        source: PlayingFrom?,
        strategyId: String = PlayStrategy.MANUAL,
        ranks: Map<String, Int> = emptyMap(),
        install: () -> Unit
    ) {
        radioRequestId.incrementAndGet()
        stampEndReason(PlayEndReason.QUEUE_REPLACED)
        setPlayingFrom(source)
        queueProvenance.declaring(strategyId, ranks)
        val before = playback.value.queueGeneration
        install()
        val after = playback.value.queueGeneration
        // An install with nothing playable keeps the current queue, and with it its provenance.
        queueProvenance.settle(if (after != before) after else null)
    }
    override fun playQueued(entryId: String): Unit {
        radioRequestId.incrementAndGet()
        stampEndReason(PlayEndReason.QUEUE_REPLACED)
        engine.playQueued(entryId)
        // The same queue selected again. Choosing an entry does not make the radio that produced it
        // — or the autoplay that appended it — any less its producer.
        queueProvenance.selectionMoved(playback.value.queueGeneration)
    }

    /**
     * Installs a generated queue with its own entry ids, so every entry keeps the rank that produced
     * it.
     *
     * The ids are why this does not go through `play(tracks)`: that path numbers the entries by
     * position (`play:0`), and provenance read by position breaks the moment the listener shuffles
     * or moves a track. `radio:7` still says which entry the rank belongs to after both.
     */
    private fun playGenerated(source: PlayingFrom?, sourced: List<SourcedTrack>, requestedAtMs: Long) {
        val strategyId = sourced.firstOrNull()?.strategyId ?: return
        val entries = sourced.mapIndexed { index, value -> TrackEntry("radio:$index", value.track) }
        val byId = sourced.mapIndexed { index, value -> "radio:$index" to value }.toMap()
        // The ranks travel with the declaration, before the install, for the same reason the source
        // does: the first entry of the queue is read while the install is still running.
        val ranks = byId.mapValues { (_, value) -> value.sourceRank }
        installSelection(source, strategyId, ranks) { engine.playEntries(entries, entries.first().id) }
        val state = playback.value
        recordImpressions(state, state.entryIds.filter { it in byId }, byId, strategyId, requestedAtMs)
    }

    /**
     * Writes what this generation put in front of the listener: one row per installed entry.
     *
     * Here, at the install, and not when each entry begins: the queue is what was offered, and the
     * entry it starts with is one of it. Counting only what was played would leave the denominator
     * equal to the numerator again — the exact defect the table exists to fix.
     *
     * A private session writes none, for the same reason it writes no event: the listener asked not
     * to be recorded, and an impression is a record of what was put in front of them.
     */
    private fun recordImpressions(
        state: Playback,
        installed: List<String>,
        byId: Map<String, SourcedTrack>,
        strategyId: String,
        requestedAtMs: Long
    ) {
        if (_privateSession.value || installed.isEmpty()) return
        val shownAtMs = System.currentTimeMillis()
        val sessionId = listeningSessions.idAt(shownAtMs, listeningScope())
        val rows = installed.map { id ->
            PlayImpressionRow(
                sessionId = sessionId,
                strategyId = strategyId,
                // The position the listener sees, after the shuffle — the order the queue was
                // presented in, not the order it was ranked.
                queuePosition = state.entryIds.indexOf(id),
                trackId = byId.getValue(id).track.id,
                shownAtMs = shownAtMs,
                generationLatencyMs = (shownAtMs - requestedAtMs).coerceAtLeast(0L)
            )
        }
        viewModelScope.launch {
            library.insertImpressions(rows)
            library.pruneImpressions(shownAtMs - IMPRESSION_RETENTION_MS)
        }
    }

    /** The account whose scope the session belongs to. Empty means "no account", never "private". */
    private fun listeningScope(): String = ytmSession?.syncAuthorization()?.accountScope.orEmpty()
    override fun toggle() = engine.toggle()
    override fun next() {
        stampEndReason(PlayEndReason.USER_SKIP)
        engine.next()
        dropStampIfTheEntrySurvived()
    }
    override fun previous() {
        stampEndReason(PlayEndReason.USER_SKIP)
        engine.previous()
        dropStampIfTheEntrySurvived()
    }

    /** Stamps the reason only when there is an entry to end, and binds it to that entry. */
    private fun stampEndReason(reason: String) {
        val entry = listeningSession.entryId ?: return
        pendingEnd.set(entry to reason)
    }

    /**
     * `previous()` before the third second seeks to the start, and `next()` at the end of a one-item
     * queue does nothing: the entry is still the same and the stamp belongs to no end. Keeping it
     * would label the *next* end with a skip the listener never made.
     */
    private fun dropStampIfTheEntrySurvived() {
        val active = listeningSession.entryId ?: return
        val now = playback.value
        val key = if (now.queue.isEmpty()) null else "${now.queueGeneration}:${now.entryId}"
        if (key == active) pendingEnd.set(null)
    }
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
        runtime?.saveCheckpointNowFromUi()
    }
    override fun shuffle() = engine.shuffle()
    override fun repeat() = engine.repeat()
    override fun move(from: Int, to: Int) = engine.move(from, to)
    override fun clearUpcoming() = engine.clearUpcoming()
    override fun enqueue(track: Track): String? {
        val id = engine.enqueue(track) ?: return null
        // Appending is a choice made in the interface, whatever queue it lands in — an entry the
        // listener added to a radio queue is not a track the radio produced.
        queueProvenance.record(
            playback.value.queueGeneration, id, EntryOrigin(PlayStrategy.MANUAL, -1)
        )
        return id
    }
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
        val session = ytmSession ?: return
        val auth = session.syncAuthorization() ?: return
        val localIds = library.favoriteIds().first()
        val artistIds = _accountArtists.value.associate {
            it.artist.trim().lowercase() to it.id
        }
        for (key in localIds) {
            if (session.syncAuthorization() !== auth) return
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
    private val folderDao = libraryDb.folderDao()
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
        onLikeRejected = { videoId ->
            // The account refused the like, so it is not a like here either. Everything the app did
            // on the strength of it is undone — the local favourite, the queued download, the one in
            // flight, and the file the batch itself produced. A file the person downloaded by hand is
            // theirs and stays: only what "curtidas offline" produced is removed.
            viewModelScope.launch {
                val id = "$YTM_PREFIX$videoId"
                likesOfflineQueue.remove(id)
                // The queue is what decides the phase. Removing the last queued track used to leave
                // the card on "waiting for Wi-Fi" with nothing left to wait for, and the request it
                // was waiting on could never be considered served.
                pump()
                offlineDownloads.cancel(listOf(id))
                // Read from the record, not from the in-memory set: the decision outlives the run
                // that made it, and a like queued but never downloaded has no record at all — which
                // is exactly why a manual download used to be deleted in its place.
                //
                // The manifest is read from disk first. The worker drains before the asynchronous
                // start-up load finishes, and an empty map answered "not from the batch" for a file
                // the batch had just written.
                offlineDownloads.ensureLoaded()
                val fromLikesOffline = offlineDownloads.record(id)?.origin ==
                    OfflineDownloadManager.ORIGIN_LIKES_OFFLINE
                if (fromLikesOffline) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    offlineDownloads.remove(id)
                }
                // The heart the tap lit, the entry in the liked list and any tap still queued come
                // from the same place the favourite does. Dropping only the Room row left the
                // screen showing a like the account had refused, and the next batch downloaded it.
                likedManager.forgetRemoteLike(id)
                runCatching { library.removeFavorite(libraryKey(LibraryKind.Track, id)) }
            }
        },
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
    // The type is written out because the two managers call each other: `rateRemote` reaches the
    // sync controller and `onLikeRejected` reaches back here. Inference alone cannot order that.
    private val likedManager: TrackLikesManager = TrackLikesManager(
        scope = viewModelScope,
        localLiked = { localFavoriteIds.value },
        localSet = { key, track, liked ->
            if (liked) library.putFavorite(LibraryFavorite(key, track?.librarySnapshot()))
            else library.removeFavorite(key)
        },
        rateRemote = { track, liked -> syncController.enqueueLike(track, liked) },
        fetchRemotePage = { cursor -> playbackResolver.ytm?.accountLikedSongsPage(cursor) ?: CatalogResult.Empty },
        accountActive = { realPlayback && ytmSession?.signedIn?.value == true },
        accountGeneration = { remoteGeneration },
        onWarning = {
            viewModelScope.launch {
                android.widget.Toast.makeText(getApplication(), R.string.ai_error_generic, android.widget.Toast.LENGTH_SHORT).show()
            }
        },
        // A like that reached both the local favorite and the account: with "Curtidas offline" on,
        // it joins the download queue. An unlike leaves the file alone and only drops it from the queue.
        onLikeChanged = { track, liked ->
            if (liked) {
                enqueueLikesOffline(listOf(track))
            } else {
                // The queue alone was not enough: the batch had already been handed over as a copy,
                // so unliking a track that was still waiting its turn downloaded it anyway.
                likesOfflineQueue.remove(track.id)
                pump()
                offlineDownloads.cancel(listOf(track.id))
            }
        }
    )
    val accountLikedSongs = likedManager.remoteTracks
    /** False while the account's liked pages are still being read; the offline batch waits for true. */
    val likesComplete = likedManager.complete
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
        // Catch-up at app open: with "Curtidas offline" on, the likes added while the app was closed
        // join the queue. Launched from here so the flows it reads are already built — with the
        // yield because Main.immediate would otherwise start it inside this init block, where the
        // queue and the request flag declared further down are still null.
        viewModelScope.launch {
            yield()
            likesOfflineCatchUp()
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
    private val folderScopeFlow: StateFlow<String> = ytmSession?.cacheScopeFlow ?: MutableStateFlow("anonymous")
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal val playlistFolders: StateFlow<List<PlaylistFolderView>> = folderScopeFlow
        .flatMapLatest { scope ->
            combine(folderDao.observeFolders(scope), folderDao.observeFolderItems(scope)) { folders, items ->
                val byFolder = items.groupBy { it.folderId }
                folders.map { row ->
                    PlaylistFolderView(
                        id = row.id,
                        name = row.name,
                        position = row.position,
                        memberKeys = byFolder[row.id].orEmpty().map { normalizeFolderPlaylistKey(it.playlistKey) }
                    )
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val listeningHistory = library.history().map { entries -> entries.map { libraryTrack(it.snapshot) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val dislikedTrackIds = library.dislikedTrackIds().map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    /**
     * The stored exclusions, folded **once**.
     *
     * Sets written before this fix hold raw names, or the first name of the credit, and have to be
     * folded on load. Sets written since hold folded keys, and folding those again is not a no-op:
     * `"R.E.M."` folds to `r e m`, whose standalone `e` reads as a credit separator on the second
     * pass and turns the key into `r m` — the block then matches no candidate and the artist comes
     * back. The version marker is what tells the two kinds apart.
     */
    private val _excludedArtistKeys = MutableStateFlow(loadExcludedArtistKeys())

    private fun loadExcludedArtistKeys(): Set<String> {
        val stored = homePreferences.getStringSet(EXCLUDED_ARTISTS, emptySet()).orEmpty()
        if (stored.isEmpty()) return emptySet()
        val folded = DiversityEngine.foldStoredExclusions(
            stored,
            alreadyFolded = homePreferences.getInt(EXCLUDED_ARTISTS_VERSION, 0) >= EXCLUDED_ARTISTS_FOLDED
        )
        if (folded == stored) return folded
        homePreferences.edit()
            .putStringSet(EXCLUDED_ARTISTS, folded)
            .putInt(EXCLUDED_ARTISTS_VERSION, EXCLUDED_ARTISTS_FOLDED)
            .apply()
        return folded
    }
    val excludedArtistKeys = _excludedArtistKeys.asStateFlow()

    /**
     * The key the exclusion set and the candidate filter share: the whole credit, folded. A duo
     * blocked as "Zé Neto & Cristiano" gets `ze neto cristiano`, which is what a candidate billed
     * the same way folds to, and what does not match a solo "Zé Neto".
     */
    internal fun artistExclusionKey(name: String): String = DiversityEngine.artistIdentity(name)

    /**
     * What the history stores: the artist's own spelling, not the folded key. `UserTasteProfile`
     * folds it on read, which is where matching happens — so the accent survives for the display
     * while the ranker still compares apples to apples. The whole credit is stored, not just the
     * first name: the catalog can list a duo as one string or as two artists, and only the full
     * credit folds to the same key in both shapes.
     */
    private fun historyArtistLabel(track: Track): String = DiversityEngine.artistCreditText(track)

    fun isArtistExcluded(name: String): Boolean =
        artistExclusionKey(name).let { it.isNotBlank() && it in _excludedArtistKeys.value }

    fun toggleExcludedArtist(name: String): Boolean {
        val key = artistExclusionKey(name)
        if (key.isBlank()) return false
        val nowExcluded = key !in _excludedArtistKeys.value
        _excludedArtistKeys.update { if (nowExcluded) it + key else it - key }
        homePreferences.edit()
            .putStringSet(EXCLUDED_ARTISTS, _excludedArtistKeys.value)
            .putInt(EXCLUDED_ARTISTS_VERSION, EXCLUDED_ARTISTS_FOLDED)
            .apply()
        runtime?.updateAutoplayFilters(dislikedTrackIds.value, sessionEarlySkippedIds.value, _excludedArtistKeys.value)
        return nowExcluded
    }

    private val _liveLyricsNotification = MutableStateFlow(
        homePreferences.getBoolean("live_lyrics_notification", false)
    )
    val liveLyricsNotification = _liveLyricsNotification.asStateFlow()

    fun setLiveLyricsNotification(enabled: Boolean) {
        if (enabled == _liveLyricsNotification.value) return
        homePreferences.edit().putBoolean("live_lyrics_notification", enabled).apply()
        _liveLyricsNotification.value = enabled
        PlaybackServiceBridge.liveLyricsEnabled.value = enabled
        if (!enabled) PlaybackServiceBridge.liveLyricLine.value = null
    }

    internal suspend fun auditOfflineDownloads(): DownloadHealthReport =
        offlineDownloads.auditHealth()

    internal suspend fun cleanOrphanDownloadParts(): Int =
        offlineDownloads.cleanOrphanParts()

    internal fun removeOfflineDownload(trackId: String) {
        offlineDownloads.remove(trackId)
        audioResolutionChanged()
    }
    private val _sessionEarlySkippedIds = MutableStateFlow<Set<String>>(emptySet())
    val sessionEarlySkippedIds = _sessionEarlySkippedIds.asStateFlow()
    private val _privateSession = MutableStateFlow(false)
    val privateSession = _privateSession.asStateFlow()
    private val listeningSession = ListeningSessionTracker()
    /** The session the event and the impression share; see `ListeningSessions`. */
    private val listeningSessions = ListeningSessions()
    /** Who produced each entry of the installed queue, read when the entry opens. */
    private val queueProvenance = QueueProvenance()
    private var listeningAuthorization: SyncSessionGrant? = null
    private var listeningHistoryEnabledAtStart = false

    fun setPrivateSession(enabled: Boolean) {
        _privateSession.value = enabled
        runtime?.updatePrivateSession(enabled)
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
        val artistKey = historyArtistLabel(track)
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

    init {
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
        if (transport != null && !simulatedFixture) viewModelScope.launch {
            var lastEndedTrackId: String? = null
            var eventsSincePrune = 0
            /**
             * The row the milestone wrote, and the entry that wrote it.
             *
             * The id alone was not enough. An entry that published at its close — a skip — leaves its
             * id behind, and the next entry that reaches the milestone without writing anything, a
             * private one, took that id for its own: its close rewrote the skipped entry's reason
             * with the reason of an entry whose row does not exist. Bound to the entry, a row can
             * only receive the reason of the entry that opened it.
             */
            var openEventRow: Pair<String, Long>? = null
            /**
             * Where the open entry started. Captured at `begin`, never at the close: by then the
             * route may be another one, the account may have changed and the session may be a
             * different one.
             */
            var openEntry: EntryProvenance? = null

            suspend fun publish(outcome: ListeningSessionOutcome, reason: String) {
                // A source that failed is not a rejection of the track — see `countsAsRejection`.
                val rejection = countsAsRejection(outcome, reason)
                // No destination is written for an entry that saw any private interval. History
                // and statistics are committed here, not at the first progress, so a later
                // private toggle cannot leave a partial public record behind.
                if (rejection) {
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
                    // Stored as the artist's own spelling; the profile folds it when it reads.
                    val artistKey = historyArtistLabel(outcome.track)
                    val entry = openEntry
                    val rowId = library.insertPlayEvent(
                        PlayEventRow(
                            trackId = outcome.track.id,
                            artistKey = artistKey,
                            startedAtMs = outcome.startedAtMs,
                            playedMs = outcome.playedMs,
                            durationMs = outcome.durationMs,
                            completionRatio = outcome.completionRatio,
                            skippedEarly = rejection,
                            repeated = outcome.repeated,
                            hourBucket = currentHourBucket(outcome.startedAtMs),
                            sourceType = if (!outcome.audioFromYoutube) "local_audio" else currentSourceType(),
                            endReason = reason,
                            playOrigin = entry?.playOrigin.orEmpty(),
                            surface = entry?.surface ?: PlaySurface.UNKNOWN,
                            sessionId = entry?.sessionId.orEmpty(),
                            accountScope = entry?.accountScope.orEmpty(),
                            // Computed from the entry's own track, so it needs no capture at
                            // `begin`: unlike the route and the queue, the track an entry plays does
                            // not change while it plays.
                            recordingKey = eventRecordingKey(outcome.track),
                            queuePosition = entry?.queuePosition ?: -1,
                            sourceRank = entry?.sourceRank ?: -1,
                            strategyId = entry?.strategyId?.takeIf { it.isNotBlank() }
                                ?: PlayStrategy.UNKNOWN
                        )
                    )
                    // Open for the entry that just wrote it, and for no other.
                    openEventRow = listeningSession.entryId?.let { it to rowId }
                    lastEndedTrackId = outcome.track.id
                    if (outcome.scrobble) scrobbleCompleted(outcome.track, outcome.startedAtMs)
                    if (++eventsSincePrune >= 25) {
                        eventsSincePrune = 0
                        library.prunePlayEvents()
                    }
                }
                val auth = listeningAuthorization
                if (listeningHistoryEnabledAtStart && auth != null) {
                    syncController.enqueueHistory(outcome, auth)
                }
            }

            /**
             * The milestone: the entry has been heard through, so the destinations are written now,
             * exactly where they were written before the split. It cannot know why the entry ends —
             * that is the close's job, and it is why the two facts were separated.
             */
            suspend fun publishMilestone(nowMs: Long) {
                val outcome = listeningSession.takeMilestone(nowMs, lastEndedTrackId) ?: return
                publish(outcome, PlayEndReason.UNKNOWN)
            }

            suspend fun flushActiveSession(nowMs: Long) {
                // Read before the close: it is the entry this close belongs to, and the only one
                // whose row it may edit.
                val closingEntry = listeningSession.entryId
                val outcome = listeningSession.finish(nowMs, lastEndedTrackId) ?: return
                // The state that replaced the entry is what says how it ended, and the stamp is what
                // the caller knew before it ended. Both are read here, once.
                // The stamp is honoured only by the entry it was written for: one left behind by an
                // entry that had already closed is not this entry's reason.
                val stamped = pendingEnd.getAndSet(null)?.takeIf { (entry, _) -> entry == closingEntry }?.second
                val reason = endReasonFor(
                    playback = playback.value,
                    completionRatio = outcome.completionRatio,
                    stamped = stamped
                )
                val row = openEventRow?.takeIf { (entry, _) -> entry == closingEntry }?.second
                openEventRow = null
                listeningSessions.entryClosed(nowMs)
                if (listeningSession.milestoneTaken) {
                    // The row exists, published at the milestone. Only the reason is written: the
                    // numbers stay as they were so the completion rate keeps being comparable with
                    // the history that predates this version.
                    row?.let { library.setPlayEventEndReason(it, reason) }
                    return
                }
                publish(outcome, reason)
            }

            /**
             * The entry's own context, read once when it opens.
             *
             * The route comes from the model's own `playingFrom`: the collector runs after the call
             * that installed the queue and declared the source, so what it reads here is that call's
             * declaration, not a later one. The origin and the queue position come from the same
             * moment for the same reason — by the close the queue has moved, and sometimes the
             * tracks in it have too.
             */
            fun provenanceAt(nowMs: Long, state: Playback): EntryProvenance {
                val scope = listeningAuthorization?.accountScope.orEmpty()
                val route = _playingFrom.value?.route
                val origin = queueProvenance.originOf(state.queueGeneration, state.entryId)
                return EntryProvenance(
                    surface = surfaceOf(route),
                    playOrigin = playOriginOf(route),
                    sessionId = listeningSessions.idAt(nowMs, scope),
                    accountScope = scope,
                    strategyId = origin.strategyId,
                    sourceRank = origin.sourceRank,
                    queuePosition = state.index
                )
            }

            combine(playback, progress, engine.durationMs) { state, fraction, durationMs ->
                Triple(state, fraction, durationMs)
            }.collect { (state, fraction, mediaDurationMs) ->
                val now = System.currentTimeMillis()
                if (!state.hasStarted || state.track.isPodcast) {
                    // Close the music entry exactly once when playback stops or enters a podcast;
                    // the podcast itself is not a music listening event.
                    flushActiveSession(now)
                    return@collect
                }
                if (state.phase == PlaybackPhase.Failed) {
                    // The engine gave up on this entry: the audio never arrived, or stopped arriving.
                    // Closing here is what lets a failure be told apart from the listener leaving —
                    // and, through `countsAsRejection`, what keeps it from teaching the ranker that
                    // the track was refused.
                    flushActiveSession(now)
                    return@collect
                }
                val key = "${state.queueGeneration}:${state.entryId}"
                // The same entry can open twice. A source that failed is closed at the failure, and the
                // retry keeps the generation and the id — without the closed check, the listen after a
                // retry was never tracked, and the row of the failure was the only one left.
                if (key != listeningSession.entryId || listeningSession.isClosed) {
                    flushActiveSession(now)
                    listeningSession.begin(key, state.track, now, _privateSession.value)
                    listeningAuthorization = ytmSession?.syncAuthorization()
                    listeningHistoryEnabledAtStart = _syncHistoryEnabled.value
                    openEntry = provenanceAt(now, state)
                }
                listeningSession.onProgress(fraction, state.playing, now, mediaDurationMs)
                if (listeningSession.reachedThreshold()) publishMilestone(now)
            }
        }
    }

    /**
     * Everything that has to be dropped when the account behind the session changes. Internal so
     * the instrumented test can call it: under the simulated catalog there is no YouTube Music
     * session, so the callback itself never exists to be fired.
     */
    internal fun onAccountScopeChanged() {
        listeningSession.onPrivateModeChanged(true)
        // The entry that was playing ends here, and the reason is the account, not the listener.
        stampEndReason(PlayEndReason.ACCOUNT_CHANGED)
        when (val eng = engine) {
            is TransportPlaybackEngine -> eng.resetForAccountChange()
            is SimulatedPlaybackEngine -> eng.resetForAccountChange()
        }
        // A radio generated for the account that just left must not install itself into the one
        // that arrived. The guard this replaced read the queue generation and caught this reset by
        // accident; a request counter has to be told.
        radioRequestId.incrementAndGet()
        setPlayingFrom(null)
        // The queue that leaves with the account takes its provenance with it.
        queueProvenance.installed(playback.value.queueGeneration, PlayStrategy.UNKNOWN)
        // And its session: the next moment belongs to whichever account is current then.
        listeningSessions.reset()
        invalidateRemoteSession()
    }

    init {
        // Rotate the model's remote state before any owner can observe the new session scope.
        ytmSession?.onScopeChanged = { onAccountScopeChanged() }
        // Keep the encrypted session read off the construction/UI path. Until it resolves the model
        // is anonymous, so no private request can be made with a stale or wrong cookie.
        viewModelScope.launch {
            ytmSession?.loadDeferred()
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
    /**
     * Whether the liked-collection batch is the thing running. The card used to answer that by
     * looking for a liked track among the active downloads, so unliking the track being downloaded
     * made the batch disappear and took Retomar and Cancelar with it.
     */
    private val _likesOfflineRunning = MutableStateFlow(false)
    val likesOfflineRunning = _likesOfflineRunning.asStateFlow()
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

    internal fun createPlaylistFolder(name: String, onCreated: (Long) -> Unit = {}) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val scope = folderScopeFlow.value
        viewModelScope.launch {
            val id = folderDao.createFolder(scope, clean, System.currentTimeMillis())
            onCreated(id)
        }
    }

    internal fun renamePlaylistFolder(folderId: Long, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch { folderDao.renameFolder(folderId, clean) }
    }

    internal fun deletePlaylistFolder(folderId: Long) {
        viewModelScope.launch { folderDao.deleteFolder(folderId) }
    }

    internal fun setPlaylistFolderMembers(folderId: Long, playlistKeys: List<String>) {
        viewModelScope.launch { folderDao.replaceFolderMembers(folderId, playlistKeys) }
    }

    internal fun movePlaylistInFolder(folderId: Long, fromKey: String, toKey: String) {
        viewModelScope.launch { folderDao.reorderMembers(folderId, fromKey, toKey) }
    }

    internal fun movePlaylistInFolderByOffset(folderId: Long, key: String, delta: Int) {
        viewModelScope.launch { folderDao.moveMember(folderId, key, delta) }
    }

    internal fun removePlaylistFromFolder(folderId: Long, playlistKey: String) {
        viewModelScope.launch { folderDao.deleteFolderItem(folderId, normalizeFolderPlaylistKey(playlistKey)) }
    }

    /** Loads all playable tracks from the folder before replacing the queue; leaves queue intact on failure. */
    internal suspend fun playPlaylistFolder(folder: PlaylistFolderView, shuffle: Boolean): Boolean {
        val offlineOnly = offlineOnlyMode.value
        val downloadedIds = downloaded.value
        val collected = mutableListOf<Track>()
        val members = resolveFolderMembers(folder.memberKeys, playlists.value, _accountPlaylists.value)
        for (member in members) {
            when (member) {
                is FolderMember.Local -> {
                    val entries = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        library.readEntries(member.playlist.id)
                    }
                    val tracks = entries.map { libraryTrack(it.snapshot) }
                    collected += if (offlineOnly) tracks.filter { it.id in downloadedIds } else tracks
                }
                is FolderMember.Remote -> {
                    if (offlineOnly) continue
                    val yt = youtube ?: continue
                    val ytmId = extractYtmPlaylistId(member.key) ?: continue
                    var cursor: CatalogCursor? = null
                    var pages = 0
                    while (pages < 10) {
                        when (val result = yt.playlist(ytmId, cursor)) {
                            is CatalogResult.Success -> {
                                result.items.firstOrNull()?.entries?.forEach { collected += it.track }
                                cursor = result.next
                                if (cursor == null) break
                            }
                            else -> break
                        }
                        pages++
                    }
                }
                is FolderMember.Missing -> Unit
            }
        }
        val playable = collected.filter { it.available }
        if (playable.isEmpty()) return false
        val ordered = if (shuffle) playable.shuffled() else playable
        play(ordered)
        return true
    }
    internal fun playlistLink(id: Long) = syncDao.observeLink(id)
    internal fun unlinkLocalPlaylist(id: Long, onResult: (PlaylistRemoval) -> Unit = {}) {
        viewModelScope.launch { onResult(syncController.unlinkPlaylist(id)) }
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
    /**
     * Multi-select and every other caller that adds to a playlist by id come through here.
     *
     * It used to insert and then notify the engine, which is the same gap the picker had: a queued
     * "use the account's version" could read the new entry between the two steps, replace the
     * playlist and delete it, and the caller still believed the track was added. Delegating keeps
     * one implementation of "add to a playlist": the engine's lock for a playlist it mirrors, the
     * plain local path otherwise.
     */
    fun addToPlaylist(id: Long, track: Track) {
        viewModelScope.launch { addToLinkedPlaylist(id, track) }
    }

    /**
     * The picker's local row, answered instead of fired: a synced playlist is only listed as a local
     * playlist, so this is the path almost everyone takes — and a held one queues nothing. Adding
     * anyway left an occurrence that the next tap added again.
     *
     * Returns null when the playlist is held (nothing was written), true when the entry is stored.
     */
    internal suspend fun addToLinkedPlaylist(playlistId: Long, track: Track): PlaylistEntryAddition {
        // A playlist the engine owns is written inside the engine's lock — see the controller: the
        // insert outside it could be read, replaced and deleted by a sync already in flight, with
        // the sheet confirming it anyway. The plain local path stays here, for playlists with no
        // link in this account.
        val snapshot = track.librarySnapshot()
        val linked = try {
            syncController.addEntryToLinkedPlaylist(playlistId, snapshot)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The insert and the enqueue after it are not one transaction, so this can fail having
            // already written the entry. Falling through to the plain local insert — which is what
            // "no link" means here — added the same track a second time from a single tap.
            return PlaylistEntryAddition.FAILED
        }
        if (linked != PlaylistEntryAddition.NOT_LINKED) return linked
        val inserted = try {
            library.addEntry(LocalPlaylistEntry(playlistId = playlistId, snapshot = snapshot))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!inserted) return PlaylistEntryAddition.FAILED
        queueLocalPlaylistChange(playlistId)
        return PlaylistEntryAddition.ADDED
    }

    fun createPlaylist(name: String, track: Track) = createPlaylist(name, listOf(track))

    fun createPlaylist(name: String, tracks: List<Track>) {
        if (name.isBlank() || tracks.isEmpty()) return
        viewModelScope.launch {
            val id = library.createPlaylistWithTracks(name.trim(), tracks.map { it.librarySnapshot() })
            if (_syncAutoEnabled.value && ytmSession?.signedIn?.value == true) {
                syncController.ensureLocalPlaylistLinked(id)
            }
        }
    }

    // SponsorBlock: fetch privacy-preserving segment hashes for the current YouTube track and skip them.
    // The user's own seek starts a 1.5 s cooldown so a deliberate scrub back is not immediately skipped again.
    init {
        val sponsorTransport = transport
        if (sponsorTransport != null && !simulatedFixture) {
            SponsorSkipCoordinator(
                enabled = _sponsorBlockEnabled,
                playback = playback,
                positionMs = { sponsorTransport.positionMs },
                seekTo = { sponsorTransport.seekTo(it) },
                controller = sponsorSkipController
            ).start(viewModelScope)
        }
    }

    private val _insightPeriod = MutableStateFlow(InsightPeriod.All)
    internal val insightPeriod = _insightPeriod.asStateFlow()

    internal fun setInsightPeriod(period: InsightPeriod) {
        _insightPeriod.value = period
    }

    /**
     * Engine profile: independent of the period picked on the statistics screen and of any active
     * collector. `WhileSubscribed` published an empty snapshot until that screen was opened, so a
     * cold-started radio ranked against `topArtists = []`; the flow is now collected from init and
     * seeded from the database. [profileSeeded] marks the moment `.value` stops being the empty
     * placeholder, and a radio start waits for it.
     */
    private val playEventHistory = library.observePlayEvents(10_000)

    private val _listeningInsights = MutableStateFlow(UserTasteProfile.compute(emptyList()))
    internal val listeningInsights: kotlinx.coroutines.flow.StateFlow<ListeningInsightsSnapshot> =
        _listeningInsights.asStateFlow()

    /** Completed once the database read has been folded into [listeningInsights]. */
    private val profileSeeded = CompletableDeferred<Unit>()

    /**
     * One place that turns events into a snapshot: the engine profile, the period-scoped display
     * profile and the startup seed all differ only in the window and the now-clock. Computing in
     * three copies is how the seed and the live flow drifted apart before.
     */
    private fun profileOf(
        events: List<PlayEventRow>,
        days: Long?,
        nowMs: Long,
        // The live screens read the flow; the export passes the set it just read from the database,
        // because on a cold start the flow is still the empty placeholder and every rejected track
        // would come back in the file.
        disliked: Set<String> = dislikedTrackIds.value
    ): ListeningInsightsSnapshot {
        val cutoff = days?.let { nowMs - it * 86_400_000L }
        val filtered = if (cutoff == null) events else events.filter { it.startedAtMs >= cutoff }
        return UserTasteProfile.compute(
            filtered,
            dislikedTrackIds = disliked,
            currentHourBucket = hourBucketAt(nowMs).coerceIn(0, 7)
        ).copy(
            discoveredArtists = InsightMetrics.discoveredArtists(events, nowMs, days),
            listeningStreakDays = InsightMetrics.currentStreakDays(events, nowMs)
        )
    }

    /** Display-only profile: honours the period chosen on the statistics screen. */
    internal val displayInsights: kotlinx.coroutines.flow.Flow<ListeningInsightsSnapshot> =
        combine(_insightPeriod, playEventHistory, dislikedTrackIds) { period, events, _ ->
            // Folding up to 10k events is not main-thread work, and this flow is collected by the
            // statistics screen, which lives there.
            profileOf(events, period.days, System.currentTimeMillis())
        }.flowOn(Dispatchers.Default)

    init {
        viewModelScope.launch {
            // The database read and the fold both belong off the main thread: at 10k events this is
            // the heaviest thing the view model does at startup.
            val seed = withContext(Dispatchers.Default) {
                try {
                    profileOf(library.recentPlayEvents(10_000), null, System.currentTimeMillis())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A read that fails must not leave the radio waiting on a signal that never
                    // comes: publish the empty profile and let the live flow fill it in once the
                    // database answers again.
                    UserTasteProfile.compute(emptyList())
                }
            }
            _listeningInsights.value = seed
            profileSeeded.complete(Unit)
            combine(playEventHistory, dislikedTrackIds) { events, _ ->
                profileOf(events, null, System.currentTimeMillis())
            }.flowOn(Dispatchers.Default).collect { _listeningInsights.value = it }
        }
    }

    private val _rcLabStatus = MutableStateFlow("")
    internal val rcLabStatus = _rcLabStatus.asStateFlow()

    init {
        if (runtime != null) {
            runtime.updatePrivateSession(_privateSession.value)
            viewModelScope.launch {
                combine(dislikedTrackIds, sessionEarlySkippedIds) { disliked, skipped -> disliked to skipped }
                    .collect { (disliked, skipped) -> runtime.updateAutoplayFilters(disliked, skipped) }
            }
        }
    }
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

    /**
     * The origin stored for one entry of the queue that is playing. Internal so the instrumented
     * test can read what the collector would have written: under the simulated catalog the collector
     * does not run, and the wiring between the install and the index is what needs the proof.
     */
    internal fun entryOriginOf(entryId: String): EntryOrigin =
        queueProvenance.originOf(playback.value.queueGeneration, entryId)

    /**
     * The impressions stored so far. Internal for the instrumented test: unlike the play event, the
     * impression is written by the install itself, which runs under the simulated catalog too.
     */
    internal suspend fun storedImpressions(): List<PlayImpressionRow> {
        // Retention belongs to the data, not to the writing: the sweep used to run only when a new
        // generation was installed, so a listener who stopped generating queues kept every impression
        // the table had ever seen — and the report read them as if they were inside the window.
        library.pruneImpressions(System.currentTimeMillis() - IMPRESSION_RETENTION_MS)
        return library.recentImpressions()
    }

    /**
     * Writes one impression row directly. Internal, and only the instrumented test uses it: proving
     * the retention sweep needs a row old enough to be swept, and nothing in the app produces one.
     */
    internal suspend fun insertImpressionForTest(row: PlayImpressionRow) {
        library.insertImpressions(listOf(row))
    }

    /**
     * The autoplay appended an entry, and this is the position the seed's response offered it at.
     *
     * It is the queue's producer only for the entries it appended: the queue itself keeps whatever
     * installed it, which is why this writes one entry instead of relabelling the queue.
     */
    internal fun onAutoplayAppended(entryId: String, sourceRank: Int) {
        queueProvenance.record(
            playback.value.queueGeneration, entryId,
            EntryOrigin(PlayStrategy.AUTOPLAY, sourceRank)
        )
    }

    internal fun startSmartRadio(
        seeds: List<Track>, mode: RadioGenerator.RadioMode, sourceLabel: String,
        recordingNovelty: Boolean = false, onComplete: ((Int) -> Unit)? = null
    ) {
        val yt = youtube ?: run { onComplete?.invoke(0); return }
        // A request has its own identity. Comparing the playback state instead missed the case the
        // listener can actually hit — ask for A, go back, ask for B without playing anything — and
        // fired the other way round: autoplay appending entries and the track ending both move the
        // state, so a radio asked for while music plays was discarded when the track finished.
        val request = radioRequestId.incrementAndGet()
        // M5 is the wait the listener actually had: from the tap to the queue being installable,
        // including the profile wait. Timing only the provider call would report a latency nobody
        // experienced.
        val requestedAtMs = System.currentTimeMillis()
        viewModelScope.launch {
            val seen = if (recordingNovelty) {
                UserTasteProfile.compute(library.observePlayEvents(10_000).first(),
                    dislikedTrackIds = dislikedTrackIds.value,
                    currentHourBucket = hourBucketAt(System.currentTimeMillis()))
            } else {
                // `.value` is the empty placeholder until the database read lands. Ranking against
                // it was the original defect, so a radio started first waits for the seed instead of
                // trusting that it got there in time.
                withTimeoutOrNull(PROFILE_SEED_WAIT_MS) { profileSeeded.await() }
                listeningInsights.value
            }
            // Checked before the request, not only after it. The wait above can last up to
            // [PROFILE_SEED_WAIT_MS], and the provider resolves the session lazily, so a request
            // that was overtaken while waiting would still be sent — with the seeds of one account
            // and the credentials of whichever account is current now. The guard below cannot undo a
            // call that already left.
            if (radioRequestId.get() != request) {
                onComplete?.invoke(0)
                return@launch
            }
            val generated = RadioGenerator.generate(
                seeds = seeds,
                mode = mode,
                youtube = yt,
                insights = seen,
                existingQueue = playback.value.queue,
                dislikedIds = dislikedTrackIds.value,
                earlySkippedIds = sessionEarlySkippedIds.value,
                excludedArtistKeys = excludedArtistKeys.value,
                recordingNoveltyOptIn = recordingNovelty
            )
            if (radioRequestId.get() != request) {
                // A newer request, or the listener choosing something to play, while this one was
                // waiting for the profile or the catalog. Installing this queue would replace what
                // they chose, and its `onComplete` would pop the screen they are looking at.
                onComplete?.invoke(0)
                return@launch
            }
            if (generated.isNotEmpty()) {
                playGenerated(PlayingFrom(sourceLabel, route = "smart-radio"), generated, requestedAtMs)
            }
            onComplete?.invoke(generated.size)
        }
    }

    /**
     * LGPD-compliant profile & library export (strictly excludes session cookies and API keys).
     *
     * Scope is the **entire** listening history the app stores, not the period picked on the
     * statistics screen — "export my data" means everything the app holds about the listener. The
     * JSON declares that in `scope` and the retention caps in `limits`, so the reader is not left to
     * guess how much "everything" is.
     *
     * Every number here is read from the database at this moment, none from the engine's
     * `StateFlow`s: a flow can still hold its empty placeholder on a cold start, or carry the
     * profile and the rejections a wipe just removed, and the export would have claimed
     * `entireStoredHistory` while shipping neither. The reads are separate queries, not one
     * transaction: a play recorded between them can land in the events but not yet in the history
     * count.
     */
    internal suspend fun exportProfileJson(): String {
        val nowMs = System.currentTimeMillis()
        val snapshot = withContext(Dispatchers.Default) {
            try {
                ExportSnapshot(
                    profile = profileOf(
                        events = library.recentPlayEvents(10_000),
                        days = null,
                        nowMs = nowMs,
                        disliked = library.dislikedTrackIds().first().toSet()
                    ),
                    // The one count that does not come from the database on purpose: a like made a
                    // moment ago lives in the in-memory managers until it syncs, and reading only
                    // stored favorites would drop the listener's most recent likes from their own
                    // export. `saved` is the app's live count, the same one the screen shows.
                    favoritesCount = saved.value.size,
                    historyCount = library.historyCount(),
                    playlistsCount = library.playlists().first().size,
                    // Derived from the same events this export already ships, not stored anywhere.
                    // It is what makes the v2 columns have a reader — and the flag's switch.
                    audit = auditEvents(
                        events = library.recentPlayEvents(10_000),
                        impressions = if (BuildConfig.EVENT_V2) storedImpressions() else emptyList(),
                        v2 = BuildConfig.EVENT_V2
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        return buildExportJson(snapshot, nowMs)
    }

    private class ExportSnapshot(
        val profile: ListeningInsightsSnapshot,
        val favoritesCount: Int,
        val historyCount: Int,
        val playlistsCount: Int,
        val audit: EventAuditReport
    )

    private fun buildExportJson(
        snapshot: ExportSnapshot?,
        nowMs: Long
    ): String {
        val root = org.json.JSONObject()
            .put("scope", "entireStoredHistory")
            // Only what this file itself caps. The 50-entry history list on screen is a query
            // limit, not a retention limit, and it caps nothing here.
            .put(
                "limits",
                org.json.JSONObject()
                    .put("playEvents", 10_000)
                    .put("topArtists", 25)
            )
            .put("exportedAtMs", nowMs)
        if (snapshot == null) {
            // A read that failed is reported as a failed read. Exporting zeros with a scope of
            // "entire history" would be worse than exporting nothing.
            return root.put("error", "historyUnreadable").toString(2)
        }
        val snap = snapshot.profile
        root
            .put("totalListeningMs", snap.totalListeningMs)
            .put("totalPlays", snap.totalPlays)
            .put("completedPlays", snap.completedPlays)
            .put("uniqueArtists", snap.uniqueArtists)
            .put("peakHourBucket", snap.peakHourBucket)
            .put("favoritesCount", snapshot.favoritesCount)
            .put("historyCount", snapshot.historyCount)
            .put("playlistsCount", snapshot.playlistsCount)
        val artistsArr = org.json.JSONArray()
        snap.topArtists.forEach { a: ArtistAffinity ->
            artistsArr.put(
                org.json.JSONObject()
                    // The listener's own data comes back the way the artist is spelled, not as the
                    // folded key the engine matches on.
                    .put("artist", a.displayLabel)
                    .put("plays", a.playCount)
                    .put("affinity", a.combined.toDouble())
            )
        }
        root.put("topArtists", artistsArr)
        root.put("engineAudit", snapshot.audit.toJson())
        return root.toString(2)
    }

    internal fun clearTasteProfile() {
        viewModelScope.launch {
            library.clearPlayEvents()
            library.clearTrackFeedback()
            // What the queues showed is taste data too: leaving it behind would keep a record of
            // what was recommended after the listener asked for the profile to be gone.
            library.clearImpressions()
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
        // One search per track used to run after the previous one finished; the fan-out lives in
        // matchSpotifyTracksInFanOut so it can be tested away from the Android graph. `resolveCached`
        // already deduplicates identical searches that are in flight.
        val source = playbackResolver.ytm
        return matchSpotifyTracksInFanOut(payload.tracks, payload.name, onProgress = onProgress) { ref ->
            if (source != null) {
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
        }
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

    /**
     * Every local edit of a playlist goes through here: the engine's lock when the playlist is one
     * it mirrors, the plain local path when it is not.
     *
     * Remove and reorder used to write first and tell the engine after, which is the window where a
     * queued "use the account's version" read the edit, replaced the playlist and deleted it, with
     * the screen still showing the edit. A failed engine call is treated as "the edit did not run
     * there": it is applied locally and queued, never applied twice.
     */
    private suspend fun localEdit(playlistId: Long, edit: suspend () -> Unit): PlaylistMutation {
        val outcome = try {
            syncController.mutateLinkedPlaylist(playlistId, edit)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Not NOT_LINKED: the engine may have run the edit and failed after it. Falling back to
            // the local write would apply it a second time.
            PlaylistMutation.RAN
        }
        if (outcome == PlaylistMutation.RAN) return PlaylistMutation.RAN
        // These two are refusals, not "no link": a held playlist accepts nothing and a saved copy is
        // the app's, not the person's. Applying the edit here anyway was the old behaviour and it
        // contradicted both screens: the button worked while the playlist said it was not writing.
        // The caller has to hear about it, and has to hear which one it was: a screen that reports
        // "sync unavailable" for a playlist that belongs to another account sends the person to the
        // wrong place.
        if (outcome == PlaylistMutation.HELD || outcome == PlaylistMutation.READ_ONLY) return outcome
        return try {
            edit()
            queueLocalPlaylistChange(playlistId)
            PlaylistMutation.RAN
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            PlaylistMutation.FAILED
        }
    }

    internal fun reorderPlaylist(
        playlistId: Long,
        ordered: List<LocalPlaylistEntry>,
        onDone: (PlaylistMutation) -> Unit = {}
    ) {
        viewModelScope.launch { onDone(localEdit(playlistId) { library.reorderEntries(playlistId, ordered) }) }
    }

    internal fun removePlaylistEntry(playlistId: Long, entryId: Long, onDone: (PlaylistMutation) -> Unit = {}) {
        viewModelScope.launch { onDone(localEdit(playlistId) { library.removeEntry(playlistId, entryId) }) }
    }

    /**
     * Explicit, user-approved removal of one track from a remote playlist the app does not manage
     * locally. The caller shows the approval sheet first; this performs the confirmed mutation.
     */
    internal suspend fun removeRemotePlaylistTrack(
        remotePlaylistId: String,
        videoId: String,
        setVideoId: String? = null
    ): RemoteTrackRemoval =
        if (!realPlayback || ytmSession?.signedIn?.value != true) RemoteTrackRemoval.SignedOut
        else syncController.removeRemoteTrack(remotePlaylistId, videoId, setVideoId)

    /**
     * Explicit, user-chosen addition of one track to a playlist that lives in the YouTube Music
     * account. A playlist the sync engine already mirrors is written locally instead, so the local
     * copy stays the source of truth and the normal push carries the track to the account.
     */
    internal suspend fun addRemotePlaylistTrack(remotePlaylistId: String, track: Track): RemoteTrackAddition {
        if (!realPlayback || ytmSession?.signedIn?.value != true) return RemoteTrackAddition.SignedOut
        if (!track.id.startsWith(YTM_PREFIX)) return RemoteTrackAddition.Rejected
        return when (val outcome = syncController.addRemoteTrack(remotePlaylistId, track.id.removePrefix(YTM_PREFIX))) {
            is RemoteTrackAddition.ManagedLocally -> {
                // This write belongs in the local playlist, and inside the engine's own lock. Doing
                // it out here — after the lookup that found the twin had released the lock — left
                // the window the other row had already been fixed for: a queued decision could
                // read the new entry, replace the playlist and delete it, while the sheet reported
                // "added". The controller decides: a held playlist refuses before writing, a
                // read-only copy refuses, and a missing link is a failure, not a local insert.
                // Two separate acquisitions of the engine's lock: this lookup took one, and the
                // insert takes another. A deletion in between keeps the link as the ownership
                // proof and removes the playlist row, so the insert fails its foreign key. That
                // exception used to escape the sheet and take the app down; a failed write is a
                // failed write, and the sheet already knows how to say so.
                val added = try {
                    syncController.addEntryToLinkedPlaylist(outcome.localPlaylistId, track.librarySnapshot())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    PlaylistEntryAddition.FAILED
                }
                when (added) {
                    PlaylistEntryAddition.ADDED -> RemoteTrackAddition.Added
                    PlaylistEntryAddition.HELD,
                    PlaylistEntryAddition.READ_ONLY,
                    PlaylistEntryAddition.FAILED,
                    PlaylistEntryAddition.NOT_LINKED -> RemoteTrackAddition.Failed
                }
            }
            else -> outcome
        }
    }

    /**
     * Queueing is a second step, not part of the local write: by the time it runs the entry is
     * already stored, so a failure here changes nothing the person can undo — and it stays inside
     * the coroutine instead of taking the screen down.
     */
    private suspend fun queueLocalPlaylistChange(playlistId: Long) {
        try {
            syncController.localPlaylistChanged(playlistId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Unit
        }
    }

    internal fun restorePlaylistEntry(entry: LocalPlaylistEntry) {
        // Undo is an edit like any other: it restores the entry and then warns the engine, which is
        // the same window the picker and multi-select had.
        viewModelScope.launch { localEdit(entry.playlistId) { library.restoreEntry(entry) } }
    }

    internal fun renameLocalPlaylist(playlistId: Long, name: String, onDone: (PlaylistMutation) -> Unit = {}) {
        // The refusal has to reach the screen: a rename on a held playlist used to close the dialog
        // as if it had been made, with the old name still there.
        viewModelScope.launch { onDone(syncController.renameLocalPlaylist(playlistId, name)) }
    }

    /**
     * Removes a playlist and hands the outcome back, because "nothing happened" is an outcome the
     * screen has to be able to say out loud.
     */
    internal fun deleteLocalPlaylist(
        playlistId: Long,
        deleteRemote: Boolean,
        onResult: (PlaylistRemoval) -> Unit = {}
    ) {
        viewModelScope.launch { onResult(syncController.deleteLocalPlaylist(playlistId, deleteRemote)) }
    }

    /**
     * Releases the interrupted-write hold on one playlist and asks for a fresh sync. The answer is
     * reported because "retry" has states it cannot resolve by itself — an interrupted create among
     * them — and a button that silently does nothing is the defect this whole path came from.
     */
    internal fun retryPlaylistSync(playlistId: Long, onResult: (PlaylistRetryResult) -> Unit = {}) {
        viewModelScope.launch { onResult(syncController.retryPlaylist(playlistId)) }
    }

    internal fun resolvePlaylistConflict(playlistId: Long, choice: String, askedReference: String? = null) {
        viewModelScope.launch { syncController.resolveConflict(playlistId, choice, askedReference) }
    }

    /** The account state the open question carries, so the answer can be bound to that question. */
    internal suspend fun pendingConflictReference(playlistId: Long): String? =
        syncController.pendingConflictReference(playlistId)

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

    fun downloadTracks(tracks: List<Track>, origin: String? = null) {
        if (tracks.isEmpty()) return
        if (!realPlayback) {
            val ids = tracks.filter(Track::available).map(Track::id).toSet()
            _downloaded.update { it + ids }
            preferences.edit().putStringSet("simulated-downloads", _downloaded.value).apply()
            return
        }
        viewModelScope.launch {
            val downloaded = offlineDownloads.downloadAllResolved(tracks, origin = origin) { t -> resolveDownloadSource(t) }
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

    // ---- Curtidas offline: the collection batch, the new-like trigger and the catch-up ----

    private val likesOfflineQueue = LikesOfflineQueue()
    private var likesOfflineJob: Job? = null
    /**
     * Who may write the drain's state. See [DrainOwnership] — the queue belongs to a token, not to
     * whatever `Job.isActive` happens to say.
     */
    private val drainOwnership = DrainOwnership()
    /** Every drain that has not finished yet. See [DrainRoster] — it is what the handover waits for. */
    private val drainRoster = DrainRoster()

    /**
     * The whole liked collection — the local favorites plus the account's liked pages — or null
     * while those pages are still loading or failed. Only a complete list may promise a size.
     */
    internal suspend fun completeLikedTracks(): List<Track>? {
        val before = likedManager.pagesReadFromNetwork
        val generation = remoteGeneration
        if (realPlayback && ytmSession?.signedIn?.value == true && !likedManager.ensureRemoteComplete()) {
            // The card reads one state for "the collection could not be read whole"; this path was
            // failing without ever setting it. Only for the account that asked: after a switch the
            // failure says nothing about the collection now on screen.
            if (generation == remoteGeneration) _likesLoadFailed.value = true
            return null
        }
        if (realPlayback && ytmSession?.signedIn?.value == true && generation == remoteGeneration) {
            _likesLoadFailed.value = false
        }
        // The pages read above belong to the account that asked. Returned after a switch, they were
        // the new account's collection read under the old account's consent.
        if (generation != remoteGeneration) return null
        if (likedManager.pagesReadFromNetwork > before) persistLikedTracksCache()
        return (savedTracks.value + likedManager.remoteTracks.value).distinctBy(Track::id)
    }

    /** Asks for the batch of the whole liked collection and says why, when it did not start. */
    internal suspend fun startLikesOfflineBatch(): LikesOfflineStart = runLikesOfflineBatch(automatic = true)

    /**
     * The explicit "download everything now". The switch decides nothing here: pressing the button
     * is the consent the switch would stand for, so the collection downloads even with it off. On a
     * metered connection the request stays pending and starts by itself when Wi-Fi arrives.
     */
    internal suspend fun requestLikesOfflineBatch(): LikesOfflineStart {
        startLikesOfflineNetworkWatch()
        likesRequest.ask()
        val epoch = likesRequest.ticket()
        val start = runLikesOfflineBatch(automatic = false)
        // The read inside suspends on the network. If the request was cancelled while it ran, this
        // answer belongs to a question nobody is asking any more — and it is not an error to show
        // either, so it comes back as nothing to do instead of as an incomplete list.
        if (!likesRequest.isLive(epoch)) return LikesOfflineStart.NothingToDo
        // The request stands in the two states where it can still be delivered: no local connection
        // yet, or a list that is not complete yet. Both used to be dead ends — the first burned the
        // request on a promise to re-arm it later, the second simply refused.
        when (start) {
            // Never a phase written straight: with a drain running, the phase belongs to it, and a
            // `WAITING_LIST` here hid the progress bar of a batch that went on downloading.
            LikesOfflineStart.NotOnWifi, LikesOfflineStart.IncompleteList -> pump()
            // "Already in the queue" is not "served". Settling here dropped the request while the
            // batch that had just been queued was still downloading: the card lost its Cancelar, and
            // a Wi-Fi drop resumed the queue with nobody asking for it any more.
            LikesOfflineStart.NothingToDo -> { likesRequest.settleIfNotQueued(); pump() }
            // Started already queued and pumped; Disabled cannot happen for the manual path.
            else -> Unit
        }
        return start
    }

    /**
     * Cancelling the batch from the card. Cancelling the downloads alone left the queue behind, and
     * the drain loop picked it straight up again on its next turn.
     */
    internal fun cancelLikesOfflineBatch() {
        stopDrain()
    }

    /** Drops a request that is still waiting for Wi-Fi, together with what it had queued. */
    internal fun cancelLikesOfflineRequest() {
        stopDrain()
    }

    /**
     * Stops the drain and leaves nothing of it behind. One door, because three of them drifted.
     *
     * The order is the rule. **Ownership goes first and synchronously** — from that line the drain
     * that is still unwinding cannot write the phase, the queue or the request, including the batch
     * it is holding in its own stack. **The job is cancelled next**, which with the download
     * rethrowing cancellation is what actually stops it. **Then the transfers**, because a blocking
     * read stops on its own flag and on nothing else. **The state is cleared last, in this same
     * synchronous call**: clearing it after an awaited shutdown would leave the card saying
     * "downloading" through the whole unwind, and would let a track that had already left the queue
     * come back into it.
     *
     * The awaiting that the design called for lives on the other side: a new drain joins whatever is
     * still running before it starts (`handOver`), so cancel never blocks the caller and a handover
     * still cannot run two drains at once.
     */
    private fun stopDrain() {
        likesRequest.cancel()
        drainOwnership.revoke()
        // Every drain, not only the last: one that is waiting for an older one is a drain too, and
        // cancelling just it leaves the older one running with the ownership already revoked.
        drainRoster.cancelAll()
        likesOfflineJob?.cancel()
        likesOfflineJob = null
        offlineDownloads.cancel(likesOfflineQueue.ids() + drainBatchIds)
        drainBatchIds = emptySet()
        likesOfflineQueue.clear()
        setPhase(LikesOfflinePhase.IDLE)
    }

    private suspend fun runLikesOfflineBatch(automatic: Boolean): LikesOfflineStart {
        // Classified at decision time, not only from the last emission: the screen may ask before
        // the observation has produced its first value.
        val network = LikesOfflineNetworks.classify(getApplication()).also { _likesOfflineNetwork.value = it }
        val blocker = if (automatic) {
            LikesOfflinePolicy.batchBlocker(_likesOfflineEnabled.value, network, listComplete = true)
        } else {
            LikesOfflinePolicy.manualBatchBlocker(network, listComplete = true)
        }
        blocker?.let { return it }
        val epoch = likesRequest.ticket()
        val generation = remoteGeneration
        val liked = completeLikedTracks()
        val missing = liked
            ?.let { LikesOfflinePolicy.missingLikes(it, downloaded.value) }
            .orEmpty()
        // Reading the collection is a suspension on the network, and everything decided above it can
        // have moved while it ran: the person cancelled, the account changed, the switch went off.
        // The order of the checks is the whole of that finding, so it lives in a function with a
        // test. And the epoch does not expire with the request: the automatic catch-up takes a
        // ticket without asking, and exempting it from the epoch — which is what the previous guard
        // did — let a cancelled read queue the whole collection on its return.
        val decision = LikesOfflinePolicy.batchDecision(
            automatic = automatic,
            answerCurrent = likesRequest.isCurrent(epoch),
            generationChanged = generation != remoteGeneration,
            modeOn = _likesOfflineEnabled.value,
            listComplete = liked != null,
            collectionEnqueued = likesRequest.enqueued,
            missing = missing.size
        )
        if (decision != LikesOfflineStart.Started) return decision
        // Before the queue, not after: enqueueing pumps, the pump runs on Main.immediate, and a
        // drain that reaches the empty queue inside that call would read the flag as still false.
        likesRequest.markEnqueued()
        enqueueLikesOffline(missing, requireMode = false)
        return LikesOfflineStart.Started
    }

    /**
     * Queues likes for download. The batch, a new like and the catch-up all come through here, so
     * there is one batch at a time and no duplicates.
     */
    internal fun enqueueLikesOffline(tracks: List<Track>, requireMode: Boolean = true) {
        if (tracks.isEmpty()) return
        if (requireMode && !_likesOfflineEnabled.value) return
        if (!realPlayback) { downloadTracks(tracks); return }
        val missing = LikesOfflinePolicy.missingLikes(tracks, downloaded.value)
        // Whether anything was new decides nothing here: the pump looks at the queue, and a queue
        // that already holds these tracks still needs draining. Making the return value the trigger
        // is what left a resumed batch with work, no drain, and a button that did nothing.
        likesOfflineQueue.offer(missing)
        pump()
    }

    /**
     * An empty queue means the request was served, or that it never got that far.
     *
     * It was served when the whole collection was enqueued and the queue drained; then the request
     * is spent and the card goes quiet. If it was not — the person asked while the liked list was
     * still incomplete, or a single like drained alone — the request stands, and the card says it is
     * waiting for the list instead of showing nothing at all.
     */
    private fun settleEmptyQueue(token: DrainToken? = null) {
        if (token != null && !drainOwnership.isOwner(token)) return
        val phase = phaseForEmptyQueue(likesRequest.requested, likesRequest.enqueued)
        if (phase == LikesOfflinePhase.IDLE) likesRequest.settle()
        writePhase(token, phase)
    }

    /** A caller that is not a drain: the pump, the cancel path, a session change. */
    private fun setPhase(phase: LikesOfflinePhase) = writePhase(null, phase)

    private fun setPhase(token: DrainToken, phase: LikesOfflinePhase) = writePhase(token, phase)

    /**
     * The only writer of the phase and of the two flags the card reads.
     *
     * They are mirrors of one value on purpose: `running` used to mirror a field the cancel path did
     * not touch, and `requested` was set and cleared by four callers, each with its own idea of when
     * the person was still waiting.
     *
     * [token] is the drain's ownership. A drain that lost it says nothing about the phase — that is
     * how a cancelled drain stopped overwriting a newer one's `DRAINING` with `IDLE`. Null is the
     * callers that are not drains, each of which settled who owns the state before getting here.
     */
    private fun writePhase(token: DrainToken?, phase: LikesOfflinePhase) {
        if (token != null && !drainOwnership.isOwner(token)) return
        // A caller with no token is not a drain. While one holds the state, the phase is its to
        // write — a `WAITING_LIST` from a request path hid the progress bar of a batch that went on
        // downloading, and broke the `DRAINING` check in the drain's own `finally`.
        if (token == null && drainOwnership.hasOwner()) return
        _likesOfflinePhase.value = phase
        _likesOfflineRunning.value = phase == LikesOfflinePhase.DRAINING
        _likesOfflineRequested.value = likesRequest.requested &&
            (phase == LikesOfflinePhase.WAITING_NETWORK || phase == LikesOfflinePhase.WAITING_LIST)
    }

    /** Arms the watcher and records that the queue is waiting for a local connection. */
    private fun armWaitingForNetwork(token: DrainToken? = null) {
        if (token != null && !drainOwnership.isOwner(token)) return
        startLikesOfflineNetworkWatch()
        _likesOfflineNetwork.value = LikesOfflineNetworks.classify(getApplication())
        writePhase(token, LikesOfflinePhase.WAITING_NETWORK)
    }

    /**
     * Does what is left: drains if the queue has work and the connection allows, or arms the wait.
     *
     * Idempotent and always safe to call. Every return of the network, every enqueue and every
     * resume comes through here, so "the queue has work and nobody is draining it" stops being a
     * reachable state — which is what a manual batch that lost Wi-Fi halfway used to become.
     *
     * It does not consult the switch: the mode decides what enters the queue, never whether it is
     * drained.
     */
    private fun pump() {
        if (likesOfflineJob?.isActive == true) return
        if (likesOfflineQueue.size() == 0) {
            settleEmptyQueue()
            return
        }
        if (!onLocalNetwork()) {
            armWaitingForNetwork()
            return
        }
        // Ownership changes here, synchronously, before anything else: from this line the drain that
        // is still unwinding cannot write the phase, the queue or the request.
        val earlier = drainRoster.earlier()
        val token = drainOwnership.start()
        setPhase(token, LikesOfflinePhase.QUEUED)
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            handOver(earlier, DRAIN_HANDOVER_MS) {
                if (drainOwnership.isOwner(token)) drainOfflineLikes(token)
            }
        }
        drainRoster.add(job)
        likesOfflineJob = job
        job.start()
    }

    /**
     * Drains the queue in sequence. A like added while a batch runs lands in the queue and is picked
     * up by the loop after it, instead of starting a second batch on top of the running one.
     */
    private suspend fun drainOfflineLikes(token: DrainToken) {
        // The drain belongs to the account it started for. A session change bumps the generation and
        // cancels this coroutine; anything that still tries to come back is from the account that
        // left, and putting it in the queue would download one account's liked collection for
        // another.
        val generation = remoteGeneration
        setPhase(token, LikesOfflinePhase.DRAINING)
        try {
            while (true) {
                // The queue belongs to the token. A cancelled drain keeps running until its next
                // suspension point, and `LikesOfflineQueue.drain()` has none: without this line the
                // old drain takes the new account's queue in the middle of the handover.
                if (!drainOwnership.isOwner(token)) return
                if (!onLocalNetwork()) {
                    armWaitingForNetwork(token)
                    return
                }
                val batch = likesOfflineQueue.drain()
                if (batch.isEmpty()) break
                // Recorded before the transfer starts: a stop that arrives during it has to know
                // which tracks to abort, and by then they are no longer in the queue.
                drainBatchIds = batch.map(Track::id).toSet()
                var deferred: List<Track> = emptyList()
                val count = offlineDownloads.downloadAllResolved(
                    batch,
                    // Ownership, not only the network: a drain that lost the token must stop at the
                    // next track instead of finishing the batch it had already taken from the queue.
                    canContinue = { drainOwnership.isOwner(token) && onLocalNetwork() },
                    onDeferred = { deferred = it },
                    origin = OfflineDownloadManager.ORIGIN_LIKES_OFFLINE
                ) { track -> resolveDownloadSource(track) }
                // Guarded: a drain that lost the token and finished after the handover's bound used
                // to wipe the ids of the drain that replaced it, which then aborted nothing.
                if (drainOwnership.isOwner(token)) drainBatchIds = emptySet()
                if (deferred.isNotEmpty()) {
                    // A cancelled drain is not a deferred one. The batch was taken back — the card,
                    // a refused like, or a session change — and putting its tracks back is how a
                    // cancelled batch came back on its own at the next Wi-Fi.
                    if (!drainOwnership.isOwner(token)) return
                    if (generation != remoteGeneration) {
                        debugLog { "likes batch dropped after account change queued=${deferred.size}" }
                        return
                    }
                    likesOfflineQueue.offer(deferred)
                    if (count > 0) audioResolutionChanged()
                    armWaitingForNetwork(token)
                    return
                }
                if (count > 0) audioResolutionChanged()
            }
            // The queue drained to the end with the connection still local. Saying so stops a later
            // Wi-Fi return from asking for the collection again — but only when the collection was
            // what drained; a single like must not spend a request nobody served.
            settleEmptyQueue(token)
        } finally {
            // A drain that lost the token leaves the phase to whoever took it — that is the point:
            // an old drain finishing used to overwrite the new one's DRAINING with IDLE.
            if (drainOwnership.isOwner(token)) {
                drainBatchIds = emptySet()
                if (_likesOfflinePhase.value == LikesOfflinePhase.DRAINING) {
                    setPhase(token, LikesOfflinePhase.IDLE)
                }
                drainOwnership.release(token)
            }
        }
    }

    private var likesOfflineCatchUpDone = false


    /**
     * The catch-up at app open: with the mode on, every like without a file goes to the queue.
     *
     * Once per app run, with two retries: on a cold start the account session may not be restored
     * yet, and without it the liked pages cannot be read at all. With the mode off it makes no
     * request and reads no page — the whole feature stays dormant.
     */
    internal suspend fun likesOfflineCatchUp() {
        if (likesOfflineCatchUpDone || !realPlayback || !_likesOfflineEnabled.value) return
        likesOfflineCatchUpDone = true
        startLikesOfflineNetworkWatch()
        // On a cold start the session is restored after the model is built, and without it the
        // account's liked pages cannot be read at all. Wait briefly for it, then carry on: someone
        // who is signed out simply catches up on the local favorites.
        withTimeoutOrNull(8_000L) { ytmSession?.signedIn?.first { it } }
        // One catch-up, one ticket. A fresh ticket per attempt let a cancel in the four-second
        // interval be adopted by the next attempt, and the collection downloaded anyway.
        val epoch = likesRequest.ticket()
        val generation = remoteGeneration
        repeat(3) { attempt ->
            if (attempt > 0) delay(4_000L)
            if (!likesRequest.isCurrent(epoch) || generation != remoteGeneration) return
            if (startLikesOfflineBatch() != LikesOfflineStart.IncompleteList) return
        }
    }

    fun clearOfflineDownloads() {
        // A drain in flight would promote the file it is holding and carry on downloading the rest
        // of the collection over the removal that was just asked for.
        stopDrain()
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

/**
 * The context one entry started in, captured when it opened and written when it publishes.
 *
 * It cannot be read at close time: by then the route may be another one, the account may have
 * changed, and the session may be a different one.
 */
private data class EntryProvenance(
    /** Where the listener was: `PlaySurface`. */
    val surface: String,
    /** What they asked for, without ids or search terms: `playOriginOf`. */
    val playOrigin: String,
    /** The listening session, measured by silence. */
    val sessionId: String,
    /** The same account identity the sync store uses; empty means "no account". */
    val accountScope: String,
    /** Who produced the entry, versioned: `PlayStrategy`. */
    val strategyId: String = PlayStrategy.UNKNOWN,
    /** The position the catalog offered the track at, `-1` when it did not offer it. */
    val sourceRank: Int = -1,
    /** Where the entry sat in the queue when it opened. */
    val queuePosition: Int = -1
)
