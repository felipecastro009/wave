package com.wave.music

import androidx.annotation.StringRes
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.async
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


@Composable
internal fun Search(model: MusicModel, playback: Playback, saved: Set<String>, open: (String) -> Unit) {
    val disconnected = catalogDisconnected()
    val offlineMode by model.offlineOnlyMode.collectAsStateWithLifecycle()
    val offlineTitle = if (offlineMode) R.string.catalog_notice_offline_mode else R.string.catalog_notice_offline
    val offline = offlineMode || disconnected
    val accent = LocalScreenAccent.current
    val historyArrow = if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl)
        Icons.Default.NorthEast else Icons.Default.NorthWest
    var input by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    val latestQuery by rememberUpdatedState(query)
    var filter by rememberSaveable { mutableStateOf(SearchScope.All) }
    var focus by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    BackHandler(enabled = focus || input.isNotBlank()) {
        focusManager.clearFocus()
        if (input.isNotBlank()) input = ""
    }
    val recent by model.recent.collectAsStateWithLifecycle()
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    var remoteGenres by remember { mutableStateOf(model.cachedGenres) }
    LaunchedEffect(model.realPlayback, offline) {
        if (!offline && model.realPlayback && remoteGenres.isEmpty()) {
            val loaded = model.youtube?.moodsAndGenres().orEmpty()
            if (loaded.isNotEmpty()) {
                model.cachedGenres = loaded
                remoteGenres = loaded
            }
        }
    }
    val suggestions = remember(input, recent, focus, model.realPlayback) {
        val term = input.trim()
        if (!focus || model.realPlayback) emptyList() else model.catalog.suggestions(term, recent, limit = 2)
    }
    var liveSuggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(input, focus, model.realPlayback, offline) {
        val term = input.trim()
        if (offline || !model.realPlayback || !focus || term.length < 2) {
            liveSuggestions = emptyList()
            return@LaunchedEffect
        }
        delay(180)
        liveSuggestions = model.youtube?.searchSuggestions(term).orEmpty()
    }
    LaunchedEffect(input) {
        if (input.isNotBlank()) delay(280L)
        else filter = SearchScope.All
        query = input.trim()
    }
    // Debug pilot: MusicBrainz answers Buscar; null while loading, Fallback when offline, 429/503 or not configured.
    var remote by remember { mutableStateOf<RemoteSearch?>(null) }
    var remoteLoading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Debug pilot: YouTube Music InnerTube answers songs, albums, artists, and playlists with official artwork.
    val searchSource = PlayingFrom.of(query)?.let {
        PlayingFrom(stringResource(R.string.playing_from_search, it.label), route = "search")
    }
    // Results persist across query changes while a new request is pending; each group publishes on
    // its own completion and a failed group is the only one retried on the next visit.
    var ytmTracks by remember { mutableStateOf(emptyList<Track>()) }
    var ytmAlbums by remember { mutableStateOf(emptyList<Record>()) }
    var ytmArtists by remember { mutableStateOf(emptyList<Record>()) }
    var retryRemote by remember { mutableIntStateOf(0) }
    var failedSections by remember(query) { mutableStateOf(emptySet<MusicModel.SearchSection>()) }
    var remotePlaylists by remember { mutableStateOf<CatalogResult<Record>?>(null) }
    var ytmLoading by remember {
        mutableStateOf(query.isNotBlank() && model.youtube != null && model.searchCache[query] == null)
    }
    var ytmTracksLoading by remember { mutableStateOf(false) }
    LaunchedEffect(query, retryRemote, offline) {
        val youtube = model.youtube
        if (youtube == null) {
            ytmLoading = false
            ytmTracksLoading = false
            return@LaunchedEffect
        }
        if (query.isBlank()) {
            ytmTracks = emptyList()
            ytmAlbums = emptyList()
            ytmArtists = emptyList()
            remotePlaylists = null
            ytmLoading = false
            ytmTracksLoading = false
            return@LaunchedEffect
        }
        val cached = model.searchCache[query]
        QaAudit.cache("search", "memory", cached != null)
        val missing = cached?.missing ?: MusicModel.SearchSection.entries.toSet()
        if (missing.isNotEmpty()) QaAudit.logical("search")
        if (cached != null) {
            ytmTracks = if (MusicModel.SearchSection.Tracks in missing) emptyList() else cached.tracks
            ytmAlbums = if (MusicModel.SearchSection.Albums in missing) emptyList() else cached.albums
            ytmArtists = if (MusicModel.SearchSection.Artists in missing) emptyList() else cached.artists
            remotePlaylists = if (MusicModel.SearchSection.Playlists in missing) null else cached.playlists
            if (missing.isEmpty()) {
                ytmLoading = false
                ytmTracksLoading = false
                return@LaunchedEffect
            }
        }
        if (offline) {
            if (cached == null) { ytmTracks = emptyList(); ytmAlbums = emptyList(); ytmArtists = emptyList(); remotePlaylists = null }
            ytmLoading = false; ytmTracksLoading = false
            return@LaunchedEffect
        }
        failedSections = emptySet()
        ytmLoading = true
        ytmTracksLoading = MusicModel.SearchSection.Tracks in missing
        var local = cached ?: MusicModel.SearchCacheEntry(
            emptyList(), emptyList(), emptyList(), null, MusicModel.SearchSection.entries.toSet()
        )
        fun cacheQuery() {
            model.searchCache[query] = local
            if (model.searchCache.size > 12) {
                model.searchCache.keys.firstOrNull()?.let(model.searchCache::remove)
            }
        }
        suspend fun loadTracks() {
            val result = youtube.searchTracks(query)
            if (latestQuery != query) return
            when (result) {
                is CatalogResult.Success -> {
                    ytmTracks = result.items
                    local = local.copy(tracks = result.items, missing = local.missing - MusicModel.SearchSection.Tracks)
                    cacheQuery()
                }
                CatalogResult.Empty -> {
                    ytmTracks = emptyList()
                    local = local.copy(tracks = emptyList(), missing = local.missing - MusicModel.SearchSection.Tracks)
                    cacheQuery()
                }
                else -> {
                    failedSections = failedSections + MusicModel.SearchSection.Tracks
                    ytmTracks = emptyList()
                    local = local.copy(tracks = emptyList())
                }
            }
            ytmTracksLoading = false
        }
        suspend fun loadAlbums() {
            val result = youtube.searchReleases(query)
            if (latestQuery != query) return
            when (result) {
                is CatalogResult.Success -> {
                    ytmAlbums = result.items
                    local = local.copy(albums = result.items, missing = local.missing - MusicModel.SearchSection.Albums)
                    cacheQuery()
                }
                CatalogResult.Empty -> {
                    ytmAlbums = emptyList()
                    local = local.copy(albums = emptyList(), missing = local.missing - MusicModel.SearchSection.Albums)
                    cacheQuery()
                }
                else -> { failedSections = failedSections + MusicModel.SearchSection.Albums; ytmAlbums = emptyList() }
            }
        }
        suspend fun loadArtists() {
            val result = youtube.searchArtists(query)
            if (latestQuery != query) return
            when (result) {
                is CatalogResult.Success -> {
                    ytmArtists = result.items
                    local = local.copy(artists = result.items, missing = local.missing - MusicModel.SearchSection.Artists)
                    cacheQuery()
                }
                CatalogResult.Empty -> {
                    ytmArtists = emptyList()
                    local = local.copy(artists = emptyList(), missing = local.missing - MusicModel.SearchSection.Artists)
                    cacheQuery()
                }
                else -> { failedSections = failedSections + MusicModel.SearchSection.Artists; ytmArtists = emptyList() }
            }
        }
        suspend fun loadPlaylists() {
            val result = youtube.searchPlaylists(query)
            if (latestQuery != query) return
            when (result) {
                is CatalogResult.Success -> {
                    remotePlaylists = result
                    local = local.copy(playlists = result, missing = local.missing - MusicModel.SearchSection.Playlists)
                    cacheQuery()
                }
                CatalogResult.Empty -> {
                    remotePlaylists = CatalogResult.Empty
                    local = local.copy(playlists = CatalogResult.Empty, missing = local.missing - MusicModel.SearchSection.Playlists)
                    cacheQuery()
                }
                else -> { failedSections = failedSections + MusicModel.SearchSection.Playlists; remotePlaylists = result }
            }
        }
        try {
            kotlinx.coroutines.supervisorScope {
                if (MusicModel.SearchSection.Tracks in missing) launch { loadTracks() }
                if (MusicModel.SearchSection.Albums in missing) launch { loadAlbums() }
                if (MusicModel.SearchSection.Artists in missing) launch { loadArtists() }
                if (MusicModel.SearchSection.Playlists in missing) launch { loadPlaylists() }
            }
        } finally {
            if (latestQuery == query) {
                ytmLoading = false
                ytmTracksLoading = false
            }
        }
    }
    // Podcast shows come from searchPodcasts, queried only while the Podcasts or Episodes chip is active; null while loading.
    var podcastSearch by remember { mutableStateOf<List<Record>?>(null) }
    var podcastLoading by remember { mutableStateOf(false) }
    var podcastQuery by remember { mutableStateOf("") }
    LaunchedEffect(query, filter.usesPodcastSearch, offline) {
        val youtube = model.youtube
        if (offline || query.isBlank() || !filter.usesPodcastSearch || youtube == null) {
            podcastLoading = false
            return@LaunchedEffect
        }
        if (podcastSearch != null && podcastQuery == query) {
            podcastLoading = false
            return@LaunchedEffect
        }
        podcastLoading = true
        try {
            podcastSearch = youtube.searchPodcasts(query)
            podcastQuery = query
        } finally {
            if (latestQuery == query) podcastLoading = false
        }
    }
    val geminiConfigured by model.geminiConfigured.collectAsStateWithLifecycle()
    val aiSearchScope = rememberCoroutineScope()
    val aiLangTag = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].toLanguageTag()
    var aiSearchTracks by remember(query) { mutableStateOf<List<Track>>(emptyList()) }
    var aiSearchLoading by remember(query) { mutableStateOf(false) }
    val artistFilter = filter == SearchScope.Artists
    LaunchedEffect(query, artistFilter, retryRemote, offline) {
        val source = model.remote
        if (offline || source == null || query.isBlank()) {
            if (offline) remote = null
            remoteLoading = false
            return@LaunchedEffect
        }
        remoteLoading = true
        try {
            remote = if (artistFilter) {
                when (val result = source.searchArtists(query)) {
                    is CatalogResult.Success -> RemoteSearch.Real(emptyList(), result.items, null, result.next)
                    CatalogResult.Empty -> RemoteSearch.Real(emptyList(), emptyList(), null, null)
                    else -> RemoteSearch.Fallback(result)
                }
            } else source.searchRemote(query)
        } finally {
            if (latestQuery == query) remoteLoading = false
        }
    }
    val edge = LocalSurfaceContinuity.current
    val density = LocalDensity.current
    val searching = ytmLoading || remoteLoading || podcastLoading
    var headerHeight by remember { mutableIntStateOf(0) }
    val header = with(density) { headerHeight.toDp() }
    Box(Modifier.fillMaxSize()) {
        AnimatedContent(query.isNotBlank(), modifier = Modifier.fillMaxSize(), transitionSpec = {
            if (MotionSystem.reducedMotion()) fadeIn(snap()) togetherWith fadeOut(snap())
            else (fadeIn(tween(if (targetState) MotionSystem.feedback else MotionSystem.state, easing = MotionSystem.easeOut)) togetherWith fadeOut(tween(MotionSystem.feedback)))
                .using(SizeTransform(clip = false))
        }, label = "resultados") { results ->
            if (results) {
                val real = remote as? RemoteSearch.Real
                val simulated = !model.realPlayback && (model.remote == null || remote is RemoteSearch.Fallback)
                val found = remember(query, model.catalog, real, simulated, ytmTracks, ytmAlbums, ytmArtists) {
                    when {
                        real != null -> CatalogSearch(emptyList(), real.releases, real.artists)
                        simulated -> model.catalog.results(query)
                        else -> CatalogSearch(emptyList(), emptyList(), emptyList())
                    }.let { base ->
                        base.copy(
                            tracks = if (ytmTracks.isNotEmpty()) ytmTracks else base.tracks,
                            collections = if (ytmAlbums.isNotEmpty()) ytmAlbums else base.collections,
                            artists = if (ytmArtists.isNotEmpty()) ytmArtists else base.artists
                        )
                    }
                }
                val tracksShown = tracksForScope(found.tracks, filter)
                val podcastsShown = podcastShowsForScope(filter, podcastShowsFrom(found.tracks), podcastSearch.orEmpty(), tracksShown.isNotEmpty())
                val albumsShown = if (filter.includes(SearchScope.Albums)) found.collections.filter { it.id != "mostarda" } else emptyList()
                val playlistsShown = if (filter.includes(SearchScope.Playlists)) found.collections.filter { it.id == "mostarda" } else emptyList()
                val artistsShown = if (filter.includes(SearchScope.Artists)) found.artists else emptyList()
                val sectionTracks = tracksShown.isNotEmpty()
                val scopedFailure = when (filter) {
                    SearchScope.Tracks -> MusicModel.SearchSection.Tracks in failedSections
                    SearchScope.Albums -> MusicModel.SearchSection.Albums in failedSections
                    SearchScope.Artists -> MusicModel.SearchSection.Artists in failedSections
                    SearchScope.Playlists -> MusicModel.SearchSection.Playlists in failedSections
                    SearchScope.All -> failedSections.isNotEmpty()
                    else -> false
                }
                val providerNotice = !searching && (scopedFailure || (remote is RemoteSearch.Fallback &&
                    (artistFilter || !sectionTracks) && ytmTracks.isEmpty() && ytmArtists.isEmpty()))
                val onOpen: (String) -> Unit = { route ->
                    model.rememberSearch(query)
                    focusManager.clearFocus()
                    open(route)
                }
                val list = rememberLazyListState()
                LazyColumn(Modifier.fillMaxSize().scrollAwareContinuity(list, elevatedHeader = header),
                    state = list, contentPadding = edge.padding(top = edge.top + header + SpacingTokens.x4, bottom = edge.bottom + SpacingTokens.x28)) {
                    item("filtros de busca") {
                        val labels = SearchScope.entries.map { stringResource(it.label) }
                        Filters(labels, labels[filter.ordinal]) { label ->
                            filter = SearchScope.entries[labels.indexOf(label)]
                        }
                    }
                    if (focus && liveSuggestions.isNotEmpty()) {
                        items(liveSuggestions, key = { "live-sug-$it" }) { suggestion ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        input = suggestion
                                        query = suggestion
                                        model.rememberSearch(suggestion)
                                        focusManager.clearFocus()
                                    }
                                    .padding(horizontal = SpacingTokens.x18, vertical = SpacingTokens.x10),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                            ) {
                                Icon(Icons.Default.Search, null, Modifier.size(SpacingTokens.x18), NeutralMuted)
                                Text(
                                    suggestion,
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                    if (geminiConfigured && model.realPlayback && query.trim().length >= 5) {
                        item("ai-search-cta") {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x4),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                            ) {
                                FilterChip(
                                    selected = aiSearchTracks.isNotEmpty(),
                                    onClick = {
                                        if (aiSearchLoading) return@FilterChip
                                        val apiKey = model.geminiApiKey() ?: return@FilterChip
                                        val yt = model.youtube ?: return@FilterChip
                                        focusManager.clearFocus()
                                        aiSearchLoading = true
                                        aiSearchScope.launch {
                                            val queries = GeminiClient.interpretSearch(apiKey, query.trim(), aiLangTag)
                                            // Five independent searches used to run one after another, on
                                            // top of the Gemini call that produced them. Same order, same
                                            // results, bounded fan-out so the catalogue does not rate-limit.
                                            aiSearchTracks = resolveAiDiscoveryQueries(queries.take(5), concurrency = 2) { candidate ->
                                                (yt.searchTracks(candidate.raw, limit = 1) as? CatalogResult.Success)
                                                    ?.items?.firstOrNull()
                                            }
                                            aiSearchLoading = false
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Default.AutoAwesome, null, Modifier.size(SpacingTokens.x16)) },
                                    label = {
                                        Text(
                                            stringResource(if (aiSearchLoading) R.string.ai_lyrics_loading else R.string.ai_search_cta),
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    },
                                    shape = RoundedCornerShape(RadiusTokens.pill),
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = Neutral.container,
                                        labelColor = Neutral.ink,
                                        iconColor = accent,
                                        selectedContainerColor = Neutral.selected,
                                        selectedLabelColor = accentText(accent, Neutral.selected, Neutral.ink),
                                        selectedLeadingIconColor = accent
                                    )
                                )
                            }
                        }
                        if (aiSearchTracks.isNotEmpty()) {
                            item("ai-search-header") {
                                SectionTitle(stringResource(R.string.ai_search_hint))
                            }
                            items(aiSearchTracks, key = { "ai-search-${it.id}" }) { track ->
                                val active = playback.hasStarted && playback.track.id == track.id
                                val isDownloaded = track.id in downloaded
                                val rowTones = if (active) activeTrackTones(Neutral, tones(track.record)) else Neutral
                                SearchTrackItem(track, active, playback.playing, isDownloaded, rowTones, onClick = {
                                    model.rememberSearch(query)
                                    if (active) model.toggle() else model.playFrom(searchSource, aiSearchTracks, track)
                                }) {
                                    TrackMenu(track, model, saved, Neutral, onOpen, isDownloaded)
                                }
                            }
                        }
                    }
                    if (model.remote != null && simulated) item("fallback") { SourceNote(stringResource(R.string.mb_fallback)) }
                    if (searching && !offline) item("carregando") { SourceNote(stringResource(R.string.searching)) }
                    if (offline || providerNotice) item("falha na busca") {
                        val reason = (remote as? RemoteSearch.Fallback)?.reason
                        val offlineNotice = offline || reason == CatalogResult.Offline
                        ContentNotice(
                            stringResource(if (offlineNotice) offlineTitle else R.string.catalog_notice_search_error),
                            stringResource(if (offlineNotice) R.string.catalog_notice_search_offline else R.string.catalog_notice_search_retry),
                            actionLabel = stringResource(if (offlineNotice) R.string.nav_library else R.string.retry),
                            action = if (offlineNotice) ({
                                focusManager.clearFocus()
                                // Tab navigation saves the Search back stack, including its rememberSaveable query.
                                open("tab/2")
                            }) else ({ retryRemote++ })
                        )
                    }
                    if (suggestions.isNotEmpty()) {
                        item { SectionTitle(stringResource(R.string.suggestions)) }
                        items(suggestions, key = { "sugestão-$it" }) { suggestion ->
                            ListItem(
                                leadingContent = { Icon(Icons.Default.Search, null) },
                                trailingContent = { Icon(historyArrow, null) },
                                modifier = Modifier.clickable {
                                    input = suggestion
                                    query = suggestion
                                    model.rememberSearch(suggestion)
                                    focusManager.clearFocus()
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                            ) { Text(suggestion, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                    if (!offline && !providerNotice && !searching && (real != null || simulated || model.youtube != null) && !sectionTracks && albumsShown.isEmpty() && playlistsShown.isEmpty() && artistsShown.isEmpty() && podcastsShown.isEmpty()) {
                        if (filter != SearchScope.Playlists || model.youtube == null ||
                            remotePlaylists == CatalogResult.Empty) item {
                            ContentNotice(stringResource(R.string.no_results), stringResource(R.string.search_hint))
                        }
                    }
                    val best = if (model.realPlayback && filter == SearchScope.All && !ytmTracksLoading) bestResult(query, ytmArtists, ytmTracks) else null
                    val exactArtist = (best as? BestResult.OfArtist)?.artist
                    if (model.realPlayback && filter == SearchScope.All && !ytmTracksLoading) {
                        val topSong = (best as? BestResult.OfTrack)?.track
                        if (exactArtist != null) item("top-result-artist") {
                            val topTones = tones(exactArtist.takeIf { it.artworkUrl != null })
                            val interaction = remember { MutableInteractionSource() }
                            Row(
                                Modifier.padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x6).fillMaxWidth()
                                    .tactilePress(interaction, .975f)
                                    .clip(RoundedCornerShape(SpacingTokens.x20))
                                    .background(lerp(Neutral.container, topTones.container, .55f))
                                    .border(0.75.dp, Neutral.ink.copy(alpha = .08f), RoundedCornerShape(SpacingTokens.x20))
                                    .clickable(interactionSource = interaction, indication = ripple()) {
                                        model.rememberSearch(query)
                                        model.remoteRecords[exactArtist.id] = exactArtist
                                        onOpen("ytm-artist/${exactArtist.id}")
                                    }
                                    .padding(SpacingTokens.x14),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
                            ) {
                                PlaybackArtwork(ArtKey.Night, Modifier.size(64.dp).clip(CircleShape), SpacingTokens.x32, topTones, exactArtist.artworkUrl)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                                    Text(stringResource(R.string.artist).uppercase(), color = topTones.accent, style = MaterialTheme.typography.labelSmall, letterSpacing = .8.sp)
                                    Text(exactArtist.artist, color = Neutral.ink, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (exactArtist.genre.isNotBlank()) {
                                        Text(exactArtist.genre, color = NeutralMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                SettingsChevron(NeutralMuted)
                            }
                        } else if (topSong != null) item("top-result-song") {
                            val topTones = tones(topSong.record.takeIf { it.artworkUrl != null })
                            val interaction = remember { MutableInteractionSource() }
                            Row(
                                Modifier.padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x6).fillMaxWidth()
                                    .tactilePress(interaction, .975f)
                                    .clip(RoundedCornerShape(SpacingTokens.x20))
                                    .background(lerp(Neutral.container, topTones.container, .55f))
                                    .border(0.75.dp, Neutral.ink.copy(alpha = .08f), RoundedCornerShape(SpacingTokens.x20))
                                    .clickable(interactionSource = interaction, indication = ripple()) {
                                        model.rememberSearch(query)
                                        model.playFrom(searchSource, ytmTracks, topSong)
                                        focusManager.clearFocus()
                                    }
                                    .padding(SpacingTokens.x14),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
                            ) {
                                PlaybackArtwork(ArtKey.Night, Modifier.size(64.dp), SpacingTokens.x12, topTones, topSong.record.artworkUrl)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                                    Text(stringResource(R.string.songs).uppercase(), color = topTones.accent, style = MaterialTheme.typography.labelSmall, letterSpacing = .8.sp)
                                    Text(topSong.title, color = Neutral.ink, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(topSong.artistLabel.ifBlank { stringResource(R.string.unknown_artist) },
                                        color = NeutralMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                TonalPlayButton(topTones, {
                                    model.rememberSearch(query)
                                    model.playFrom(searchSource, ytmTracks, topSong)
                                    focusManager.clearFocus()
                                }, stringResource(R.string.play_item, topSong.title))
                            }
                        }
                    }
                    val featuredTopSongId = (best as? BestResult.OfTrack)?.track?.id
                    val listedTracks = if (featuredTopSongId != null) tracksShown.filterNot { it.id == featuredTopSongId } else tracksShown
                    if (listedTracks.isNotEmpty()) item { SectionTitle(stringResource(if (filter == SearchScope.Episodes) R.string.podcasts_episodes else R.string.songs)) }
                    items(listedTracks, key = { "faixa-${it.id}" }) { track ->
                        val active = playback.hasStarted && playback.track.id == track.id
                        val isDownloaded = track.id in downloaded
                        val rowTones = if (active) activeTrackTones(Neutral, tones(track.record)) else Neutral
                        Box(Modifier.animateItem()) {
                            SearchTrackItem(track, active, playback.playing, isDownloaded, rowTones, onClick = {
                                model.rememberSearch(query)
                                if (active) model.toggle()
                                else if (track.isPodcast) model.playPodcastEpisode(listedTracks.filter { it.isPodcast }, track)
                                else model.playFrom(searchSource, if (track.id.startsWith(YTM_PREFIX)) ytmTracks else model.catalog.tracksFor(track.record), track)
                                focusManager.clearFocus()
                            }) { TrackMenu(track, model, saved, Neutral, open, isDownloaded) }
                        }
                    }
                    if (albumsShown.isNotEmpty()) item { SectionTitle(stringResource(R.string.albums)) }
                    items(albumsShown, key = { "álbum-${it.id}" }) { record ->
                        when {
                            ytmAlbums.isNotEmpty() -> RecordRow(record, "ytm-album/${record.id}", { model.remoteRecords[record.id] = record; onOpen(it) },
                                record.artist.ifBlank { stringResource(R.string.unknown_artist) })
                            real != null -> RecordRow(record, "mb-record/${record.id}", { model.remoteRecords[record.id] = record; onOpen(it) },
                                record.artist.ifBlank { stringResource(R.string.unknown_artist) })
                            else -> RecordRow(record, "record/${record.id}", onOpen, stringResource(R.string.album_with, record.artist))
                        }
                    }
                    if (artistsShown.isNotEmpty()) item { SectionTitle(stringResource(R.string.artists)) }
                    items(artistsShown, key = { "artista-${it.id}" }) { record ->
                        when {
                            ytmArtists.isNotEmpty() -> RecordRow(record, "ytm-artist/${record.id}", { model.remoteRecords[record.id] = record; onOpen(it) },
                                record.genre.ifBlank { stringResource(R.string.artist) }, record.artist)
                            real != null -> RecordRow(record, "mb-artist/${record.id}", { model.remoteRecords[record.id] = record; onOpen(it) },
                                stringResource(R.string.artist), record.artist)
                            else -> RecordRow(record, "artist/${record.id}", onOpen, stringResource(R.string.artist_with, record.genre), record.artist)
                        }
                    }
                    // Podcast results keep their previous content while the next query is pending; the
                    // static searching note above is the only progress indicator.
                    if (podcastsShown.isNotEmpty()) item { SectionTitle(stringResource(R.string.nav_podcasts)) }
                    items(podcastsShown, key = { "podcast-${it.id}" }) { record ->
                        RecordRow(record, "ytm-podcast/${record.id}", { model.remoteRecords[record.id] = record; onOpen(it) },
                            record.artist.ifBlank { stringResource(R.string.nav_podcasts) })
                    }
                    if (real != null && (real.releasesNext != null || real.artistsNext != null)) item("carregar mais") {
                        LaunchedEffect(real.releasesNext, real.artistsNext, loadingMore) {
                            val source = model.remote ?: return@LaunchedEffect
                            if (loadingMore) return@LaunchedEffect
                            val asked = query
                            loadingMore = true
                            try {
                                val next = source.searchRemote(asked, real)
                                val current = remote as? RemoteSearch.Real
                                if (asked == query && current != null && next is RemoteSearch.Real) remote = RemoteSearch.Real(
                                    (current.releases + next.releases).distinctBy { it.id },
                                    (current.artists + next.artists).distinctBy { it.id },
                                    next.releasesNext, next.artistsNext
                                )
                            } finally {
                                loadingMore = false
                            }
                        }
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = SpacingTokens.x18),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                color = accent,
                                strokeWidth = 2.2.dp
                            )
                        }
                    }
                    if ((filter == SearchScope.Playlists || filter == SearchScope.All) && model.youtube != null) {
                        val remoteItems = (remotePlaylists as? CatalogResult.Success)?.items.orEmpty()
                        when {
                            remoteItems.isNotEmpty() -> {
                                item { SectionTitle(stringResource(R.string.playlists)) }
                                items(remoteItems, key = { "ytm-playlist-${it.id}" }) { record ->
                                    RecordRow(record, "ytm-playlist/${record.id}", {
                                        model.remoteRecords[record.id] = record
                                        onOpen(it)
                                    }, record.artist)
                                }
                            }
                            else -> Unit // Empty, offline and failed states are rendered once for the current scope.
                        }
                    }
                    if (playlistsShown.isNotEmpty()) item { SectionTitle(stringResource(R.string.playlists)) }
                    items(playlistsShown, key = { "playlist-${it.id}" }) { record ->
                        val count = model.catalog.tracksFor(record).size
                        RecordRow(record, "record/${record.id}", onOpen,
                            stringResource(R.string.playlist_with, pluralStringResource(R.plurals.track_count, count, count)))
                    }
                }
            } else {
                val list = rememberLazyListState()
                val realExploreCategories = remember(remoteGenres) {
                    remoteGenres.distinctBy { it.title }.take(18)
                }
                val searchHaptics = LocalHapticFeedback.current
                LazyColumn(
                    Modifier.fillMaxSize().scrollAwareContinuity(list, elevatedHeader = header),
                    state = list,
                    contentPadding = edge.padding(top = edge.top + header + SpacingTokens.x6, bottom = edge.bottom + SpacingTokens.x28)
                ) {
                    if (model.realPlayback) {
                        item("search-quick-hub") {
                            val radioAccent = lerp(Neutral.surfaceLow, Neutral.accent, .18f)
                            val podcastAccent = lerp(Neutral.surfaceLow, Neutral.accent, .10f)
                            val lyricAccent = lerp(Neutral.surfaceLow, Neutral.ink, .06f)
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x8),
                                verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                                ) {
                                    SearchMoodCard(
                                        label = stringResource(R.string.smart_radio_title),
                                        icon = StrokeIcons.Radio,
                                        background = radioAccent,
                                        contentColor = Neutral.ink,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            focusManager.clearFocus()
                                            open("smart-radio")
                                        }
                                    )
                                    SearchMoodCard(
                                        label = stringResource(R.string.nav_podcasts),
                                        icon = Icons.Default.Podcasts,
                                        background = podcastAccent,
                                        contentColor = Neutral.ink,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            focusManager.clearFocus()
                                            open("podcasts")
                                        }
                                    )
                                }
                                SearchMoodCard(
                                    label = stringResource(R.string.lyric_phrase_title),
                                    icon = Icons.Default.Lyrics,
                                    background = lyricAccent,
                                    contentColor = Neutral.ink,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        focusManager.clearFocus()
                                        open("lyric-phrase-search")
                                    }
                                )
                            }
                        }
                    }
                    if (recent.isNotEmpty()) {
                        item("search-recent-card") {
                            val cardShape = RoundedCornerShape(22.dp)
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x20, vertical = SpacingTokens.x8)
                                    .clip(cardShape).background(Neutral.surfaceLow)
                                    .border(1.dp, Neutral.borderSubtle, cardShape)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(start = SpacingTokens.x16, end = SpacingTokens.x8, top = SpacingTokens.x6, bottom = SpacingTokens.x2),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        stringResource(R.string.recent_searches),
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = model::clearSearches,
                                        colors = ButtonDefaults.textButtonColors(contentColor = Neutral.accentText),
                                        modifier = Modifier.heightIn(min = SpacingTokens.x48)
                                    ) {
                                        Text(stringResource(R.string.clear), style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                                recent.take(6).forEach { value ->
                                    val track = if (model.realPlayback) null else model.catalog.search(value).firstOrNull()
                                    val rowInteraction = remember { MutableInteractionSource() }
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                            .tactilePress(rowInteraction, .98f)
                                            .clickable(interactionSource = rowInteraction, indication = ripple()) { input = value }
                                            .padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x8),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                                    ) {
                                        if (track != null) {
                                            TrackArtwork(track, Neutral, 44.dp)
                                        } else {
                                            Box(
                                                Modifier.size(44.dp).clip(RoundedCornerShape(SpacingTokens.x12)).background(Neutral.surfaceMid),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Default.History, null, Modifier.size(SpacingTokens.x20), NeutralMuted)
                                            }
                                        }
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                                            Text(
                                                value,
                                                color = Neutral.ink,
                                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (track != null) {
                                                Text(
                                                    displayArtist(track),
                                                    color = NeutralMuted,
                                                    style = WaveBodyCompact,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Icon(historyArrow, null, Modifier.size(SpacingTokens.x18), NeutralMuted)
                                    }
                                }
                            }
                        }
                    }
                    if (model.realPlayback && realExploreCategories.isNotEmpty()) {
                        val exploreMoods = realExploreCategories.take(4)
                        val exploreIcons = listOf(Icons.Default.Spa, Icons.Default.Bolt, Icons.Default.Headphones, Icons.Default.Explore)
                        val openGenre: (RemoteMoodGenre) -> Unit = { genre ->
                            focusManager.clearFocus()
                            val key = "g-${genre.title.hashCode().toUInt()}"
                            model.genreSpecs[key] = GenreSpec(key, genre.title, genre.colorArgb, genre.params)
                            open("genre/$key")
                        }
                        item("search-explore-header") {
                            Column(Modifier.padding(start = SpacingTokens.x24, end = SpacingTokens.x24, top = 22.dp, bottom = SpacingTokens.x12)) {
                                Text(
                                    stringResource(R.string.search_moods_title),
                                    color = Neutral.ink,
                                    style = WaveTitleSection,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        item("search-explore-moods") {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24),
                                verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                            ) {
                                exploreMoods.chunked(2).forEach { row ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)) {
                                        row.forEach { genre ->
                                            val pair = genreTileColors(genre.colorArgb, isAppLightTheme, Neutral.surface)
                                            SearchMoodCard(
                                                label = genre.title,
                                                icon = exploreIcons[exploreMoods.indexOf(genre).coerceAtLeast(0) % exploreIcons.size],
                                                background = pair.first,
                                                contentColor = pair.second,
                                                modifier = Modifier.weight(1f),
                                                onClick = { openGenre(genre) }
                                            )
                                        }
                                        repeat(2 - row.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                                val exploreGenres = realExploreCategories.drop(4)
                                if (exploreGenres.isNotEmpty()) {
                                    Spacer(Modifier.height(SpacingTokens.x4))
                                    Text(
                                        stringResource(R.string.search_genres_title),
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    androidx.compose.foundation.layout.FlowRow(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8),
                                        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                                    ) {
                                        exploreGenres.forEach { genre ->
                                            WaveChip(
                                                label = genre.title,
                                                selected = false,
                                                onClick = { openGenre(genre) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else if (!model.realPlayback) {
                        val catalogGenres = model.catalog.records.map { it.genre }.distinct()
                        if (catalogGenres.isNotEmpty()) {
                            item("search-explore-local-header") {
                                Text(
                                    stringResource(R.string.search_moods_title),
                                    color = Neutral.ink,
                                    style = WaveTitleSection,
                                    modifier = Modifier.padding(start = SpacingTokens.x24, end = SpacingTokens.x24, top = 22.dp, bottom = SpacingTokens.x12)
                                )
                            }
                            item("search-explore-local-moods") {
                                Column(
                                    Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24),
                                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                                ) {
                                    val moodIcons = listOf(Icons.Default.Spa, Icons.Default.Bolt, Icons.Default.Headphones, Icons.Default.MusicNote)
                                    catalogGenres.take(4).chunked(2).forEach { row ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)) {
                                            row.forEach { genre ->
                                                val index = catalogGenres.indexOf(genre)
                                                val bg = lerp(Neutral.surfaceLow, Neutral.accent, .08f + (index % 2) * .04f)
                                                SearchMoodCard(
                                                    label = genre,
                                                    icon = moodIcons[index % moodIcons.size],
                                                    background = bg,
                                                    contentColor = Neutral.ink,
                                                    modifier = Modifier.weight(1f),
                                                    onClick = { input = genre }
                                                )
                                            }
                                            repeat(2 - row.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                    Spacer(Modifier.height(SpacingTokens.x4))
                                    Text(
                                        stringResource(R.string.search_genres_title),
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    androidx.compose.foundation.layout.FlowRow(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8),
                                        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                                    ) {
                                        catalogGenres.forEach { genre ->
                                            WaveChip(
                                                label = genre,
                                                selected = false,
                                                onClick = { input = genre }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Column(
            Modifier.fillMaxWidth()
                .padding(top = edge.top)
                .onSizeChanged { headerHeight = it.height }
                .background(Brush.verticalGradient(listOf(edge.upper.copy(alpha = .96f), edge.upper.copy(alpha = .88f), Color.Transparent)))
        ) {
            Text(
                stringResource(R.string.nav_search),
                color = Neutral.ink,
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontSize = 34.sp,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.6).sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = SpacingTokens.x24, end = SpacingTokens.x24, top = SpacingTokens.x16)
            )
            Spacer(Modifier.height(SpacingTokens.x14))
            Box(Modifier.padding(horizontal = SpacingTokens.x24)) {
                StudioSearchField(
                    value = input,
                    onValueChange = { input = it },
                    hint = stringResource(R.string.search_hint),
                    onSearch = {
                        query = input.trim()
                        model.rememberSearch(query)
                        focusManager.clearFocus()
                    },
                    modifier = Modifier.testTag("campo-busca"),
                    useOuterInsets = false,
                    onFocusChange = { focus = it }
                )
            }
        }

    }
}
