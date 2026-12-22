package com.wave.music

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class PodcastProgress(
    val trackId: String,
    val title: String,
    val showId: String,
    val showName: String,
    val creator: String,
    val artworkUrl: String? = null,
    val durationSeconds: Int,
    val fraction: Float,
    val updatedAtMs: Long
) {
    fun toTrack(): Track {
        val record = Record(showId, showName, creator, "Podcast", ArtKey.Focus, artworkUrl)
        return Track(
            id = trackId,
            title = title,
            record = record,
            seconds = durationSeconds,
            artists = listOfNotNull(creator.takeIf(String::isNotBlank) ?: showName.takeIf(String::isNotBlank)),
            artwork = ArtKey.Focus,
            available = true,
            isPodcast = true
        )
    }
}

@Serializable
private data class SavedShowDto(
    val id: String,
    val name: String,
    val artist: String,
    val artworkUrl: String? = null
) {
    fun toRecord() = Record(id, name, artist, "Podcast", ArtKey.Focus, artworkUrl)
}

internal class PodcastStore(private val prefs: SharedPreferences) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _inProgress = MutableStateFlow(loadProgress())
    val inProgress: StateFlow<List<PodcastProgress>> = _inProgress.asStateFlow()

    private val _followedShows = MutableStateFlow(loadShows())
    val followedShows: StateFlow<List<Record>> = _followedShows.asStateFlow()

    fun savedFraction(trackId: String): Float? =
        _inProgress.value.firstOrNull { it.trackId == trackId }?.fraction

    fun saveProgress(track: Track, fraction: Float) {
        if (!track.isPodcast) return
        val clamped = fraction.coerceIn(0f, 1f)
        val current = _inProgress.value.toMutableList()
        current.removeAll { it.trackId == track.id }
        val elapsedSec = if (track.seconds > 0) (clamped * track.seconds).toInt() else 0
        if (clamped < 0.95f && (elapsedSec >= 5 || clamped >= 0.02f)) {
            current.add(
                0,
                PodcastProgress(
                    trackId = track.id,
                    title = track.title,
                    showId = track.record.id,
                    showName = track.record.name.ifBlank { track.artistLabel },
                    creator = track.artistLabel.ifBlank { track.record.artist },
                    artworkUrl = track.record.artworkUrl,
                    durationSeconds = track.seconds,
                    fraction = clamped,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
        val trimmed = current.take(24)
        _inProgress.value = trimmed
        runCatching { prefs.edit().putString(KEY_PROGRESS, json.encodeToString(trimmed)).apply() }
    }

    fun toggleFollow(show: Record) {
        val current = _followedShows.value.toMutableList()
        if (current.any { it.id == show.id }) {
            current.removeAll { it.id == show.id }
        } else {
            current.add(0, show)
        }
        _followedShows.value = current
        val dtos = current.map { SavedShowDto(it.id, it.name, it.artist, it.artworkUrl) }
        runCatching { prefs.edit().putString(KEY_SHOWS, json.encodeToString(dtos)).apply() }
    }

    private fun loadProgress(): List<PodcastProgress> = runCatching {
        val raw = prefs.getString(KEY_PROGRESS, null) ?: return emptyList()
        json.decodeFromString<List<PodcastProgress>>(raw).sortedByDescending { it.updatedAtMs }
    }.getOrDefault(emptyList())

    private fun loadShows(): List<Record> = runCatching {
        val raw = prefs.getString(KEY_SHOWS, null) ?: return emptyList()
        json.decodeFromString<List<SavedShowDto>>(raw).map { it.toRecord() }
    }.getOrDefault(emptyList())

    private companion object {
        const val KEY_PROGRESS = "podcast_progress_v1"
        const val KEY_SHOWS = "podcast_shows_v1"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PodcastsScreen(model: MusicModel, playback: Playback, open: (String) -> Unit, back: (() -> Unit)? = null) {
    val edge = LocalSurfaceContinuity.current
    val disconnected = catalogDisconnected()
    val offlineMode by model.offlineOnlyMode.collectAsStateWithLifecycle()
    val offline = offlineMode || disconnected
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val accent = LocalScreenAccent.current
    val inProgress by model.podcastStore.inProgress.collectAsStateWithLifecycle()
    val followedShows by model.podcastStore.followedShows.collectAsStateWithLifecycle()
    val signedIn = model.ytmSession?.signedIn?.collectAsStateWithLifecycle()?.value == true

    var query by rememberSaveable { mutableStateOf("") }
    val feed by model.podcastsFeed.collectAsStateWithLifecycle()
    val accountShows by model.accountPodcasts.collectAsStateWithLifecycle()
    var searchResults by remember { mutableStateOf<List<Record>>(emptyList()) }
    var loading by remember { mutableStateOf(feed.shelves.isEmpty()) }
    var searchLoading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }

    LaunchedEffect(model.realPlayback, signedIn, offline) {
        if (model.youtube == null || offline) {
            loading = false
            return@LaunchedEffect
        }
        if (feed.shelves.isEmpty()) loading = true
        model.loadPodcasts(signedIn)
        loading = false
    }

    val myShows = remember(followedShows, accountShows) {
        (followedShows + accountShows).distinctBy(Record::id)
    }
    val myShowIds = remember(myShows) { myShows.mapTo(mutableSetOf(), Record::id) }
    LaunchedEffect(query, offline, myShows) {
        val clean = query.trim()
        if (clean.length < 2) {
            searchResults = emptyList()
            searchLoading = false
            return@LaunchedEffect
        }
        if (offline) {
            searchResults = myShows.filter { it.name.contains(clean, ignoreCase = true) ||
                it.artist.contains(clean, ignoreCase = true) }
            searchLoading = false
            return@LaunchedEffect
        }
        val yt = model.youtube
        if (yt == null) {
            searchResults = emptyList()
            searchLoading = false
            return@LaunchedEffect
        }
        searchLoading = true
        try {
            delay(280)
            searchResults = yt.searchPodcasts(clean)
        } finally {
            searchLoading = false
        }
    }

    val activeTrackId = if (playback.hasStarted) playback.track.id else null

    val feedItems = remember(feed) { feed.shelves.flatMap { it.items } }
    val discoveredShows = remember(feedItems, feed.mixes, myShowIds) {
        val fromShelves = feedItems.mapNotNull {
            when (it) {
                is RemoteHomeItem.Playlist -> it.record
                is RemoteHomeItem.Album -> it.record
                else -> null
            }
        }
        (fromShelves + feed.mixes)
            .distinctBy(Record::id)
            .filterNot { it.id in myShowIds }
    }
    val featuredShows = remember(discoveredShows) { discoveredShows.take(6) }
    val featuredShowIds = remember(featuredShows) { featuredShows.mapTo(mutableSetOf(), Record::id) }
    val downloadedIds by model.downloaded.collectAsStateWithLifecycle()
    val offlineTracks by model.offlineTracks.collectAsStateWithLifecycle()
    val inProgressIds = remember(inProgress) { inProgress.mapTo(mutableSetOf(), PodcastProgress::trackId) }
    val inProgressTracks = remember(inProgress) { inProgress.map { it.toTrack() } }
    val newEpisodes = remember(feedItems, feed.quickPicks, inProgressIds) {
        val fromShelves = feedItems.filterIsInstance<RemoteHomeItem.Song>().map { it.track.copy(isPodcast = true) }
        val fromQuickPicks = feed.quickPicks.map { it.copy(isPodcast = true) }
        (fromShelves + fromQuickPicks)
            .distinctBy(Track::id)
            .filterNot { it.id in inProgressIds }
            .take(NEW_EPISODES_LIMIT)
    }
    val downloadedPodcastEpisodes = remember(offlineTracks, newEpisodes, inProgressTracks, downloadedIds) {
        podcastEditorialDownloads(offlineTracks, inProgressTracks + newEpisodes, downloadedIds)
    }
    val leadResume = remember(inProgress, activeTrackId, offline, downloadedIds) {
        podcastEditorialResume(inProgress, activeTrackId, offline, downloadedIds)
    }
    val leadEpisode = if (offline) null
        else newEpisodes.firstOrNull { it.available && it.id != activeTrackId && it.id != leadResume?.trackId }
    val visibleProgress = remember(inProgressTracks, downloadedIds, offline) {
        if (offline) inProgressTracks.filter { it.id in downloadedIds } else inProgressTracks
    }
    val progressByTrack = remember(inProgress) { inProgress.associateBy(PodcastProgress::trackId) }
    val feedEpisodes = if (offline) downloadedPodcastEpisodes else newEpisodes
    val followedEpisodes = remember(feedEpisodes, myShowIds) {
        // Only trustworthy catalog identifiers; never infer a follow from matching display names.
        feedEpisodes.filter { it.record.id in myShowIds }
    }
    var episodeFilter by rememberSaveable { mutableStateOf(0) }
    fun openShow(show: Record) {
        model.remoteRecords[show.id] = show
        open("ytm-podcast/${show.id}")
    }
    fun openEpisode(episode: Track) {
        model.podcastEpisodeCache[episode.id] = episode
        open("podcast-episode/${android.net.Uri.encode(episode.id)}")
    }
    fun playEpisode(ep: Track) {
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        if (activeTrackId == ep.id) model.toggle()
        else model.playPodcastEpisode(listOf(ep), ep)
    }
    val extraShowShelves = remember(feed.shelves, myShowIds, featuredShowIds) {
        feed.shelves.mapNotNull { shelf ->
            if (shelf.title.isBlank()) return@mapNotNull null
            val shows = shelf.items.mapNotNull {
                when (it) {
                    is RemoteHomeItem.Playlist -> it.record
                    is RemoteHomeItem.Album -> it.record
                    else -> null
                }
            }.distinctBy(Record::id).filterNot { it.id in myShowIds || it.id in featuredShowIds }
            if (shows.size >= 3) shelf.title to shows.take(9) else null
        }.take(2)
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            if (refreshing) return@PullToRefreshBox
            if (model.youtube == null || offline) return@PullToRefreshBox
            refreshing = true
            scope.launch {
                model.loadPodcasts(signedIn, forceRefresh = true)
                refreshing = false
            }
        },
        modifier = Modifier.fillMaxSize().background(Neutral.surface)
    ) {
        LazyColumn(
            Modifier.fillMaxSize().scrollAwareContinuity(list),
            state = list,
            contentPadding = edge.padding(bottom = edge.bottom + SpacingTokens.x24)
        ) {
            item("podcasts-header") {
                Column(
                    Modifier.fillMaxWidth().padding(bottom = SpacingTokens.x20),
                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = SpacingTokens.x24, end = SpacingTokens.x24, top = SpacingTokens.x12),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                    ) {
                        if (back != null) {
                            IconButton(
                                onClick = back,
                                modifier = Modifier.size(SpacingTokens.x48).clip(CircleShape)
                                    .background(Neutral.surfaceLow)
                                    .border(1.dp, Neutral.borderSubtle, CircleShape)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    stringResource(R.string.back),
                                    Modifier.size(22.dp),
                                    tint = Neutral.ink
                                )
                            }
                        }
                        Text(
                            stringResource(R.string.nav_podcasts),
                            color = Neutral.ink,
                            style = MaterialTheme.typography.headlineLarge.copy(
                                fontSize = 32.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold,
                                letterSpacing = (-.6).sp
                            ),
                            modifier = Modifier.weight(1f).semantics { heading() },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        IconButton(
                            onClick = { open("queue") },
                            modifier = Modifier.size(SpacingTokens.x48).clip(CircleShape)
                                .background(Neutral.surfaceLow)
                                .border(1.dp, Neutral.borderSubtle, CircleShape)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.QueueMusic,
                                stringResource(R.string.queue),
                                Modifier.size(22.dp),
                                tint = Neutral.ink
                            )
                        }
                    }
                    Box(Modifier.padding(horizontal = SpacingTokens.x24)) {
                        StudioSearchField(
                            value = query,
                            onValueChange = { query = it },
                            hint = stringResource(R.string.podcasts_search_hint),
                            onSearch = { focusManager.clearFocus() },
                            useOuterInsets = false,
                            backgroundColor = Neutral.surfaceLow
                        )
                    }
                }
            }

            if (query.trim().length >= 2) {
                item("podcasts-search-title") {
                    PodcastEditorialHeading(stringResource(R.string.podcasts_results))
                }
                if (searchLoading && searchResults.isEmpty()) {
                    item("podcasts-search-shimmer") { MisturaPodcastGridShimmer() }
                } else if (searchResults.isEmpty()) {
                    item("podcasts-search-empty") {
                        ContentNotice(
                            stringResource(if (offlineMode) R.string.catalog_notice_offline_mode
                                else if (disconnected) R.string.catalog_notice_offline else R.string.no_results),
                            stringResource(if (offline) R.string.catalog_notice_podcast_offline else R.string.podcasts_empty_search)
                        )
                    }
                } else {
                    items(searchResults.chunked(2), key = { row -> "pod-search-row-${row.joinToString { it.id }}" }) { row ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x6),
                            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                        ) {
                            row.forEach { show ->
                                Box(Modifier.weight(1f)) {
                                    MisturaPodcastShowTile(show) {
                                        model.remoteRecords[show.id] = show
                                        open("ytm-podcast/${show.id}")
                                    }
                                }
                            }
                            repeat(2 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            } else {
                if (offline) {
                    item("podcasts-offline-status") {
                        ContentNotice(
                            stringResource(if (offlineMode) R.string.catalog_notice_offline_mode else R.string.catalog_notice_offline),
                            stringResource(R.string.catalog_notice_podcast_offline)
                        )
                    }
                }
                val leadResumeTrack = leadResume?.toTrack()
                val editorialTrack = leadEpisode ?: leadResumeTrack
                val editorialShow = if (editorialTrack == null && !offline) featuredShows.firstOrNull() else null
                val moreInProgress = visibleProgress.count { it.id != leadResume?.trackId }
                val showSpotlightIsResume = leadEpisode == null && leadResumeTrack != null

                // Continuar ouvindo — ALWAYS first on Podcasts when an episode is in progress.
                if (leadResumeTrack != null && leadResume != null && !showSpotlightIsResume) {
                    item("podcasts-continue-title") {
                        PodcastEditorialHeading(
                            stringResource(R.string.podcasts_continue),
                            top = 4,
                            trailing = moreInProgress.takeIf { it > 0 }?.let {
                                stringResource(R.string.podcasts_more_in_progress, it)
                            }
                        )
                    }
                    item("podcasts-continue-row") {
                        PodcastEditorialResumeRow(
                            track = leadResumeTrack,
                            progress = leadResume,
                            onOpen = { openEpisode(leadResumeTrack) },
                            onPlay = { playEpisode(leadResumeTrack) }
                        )
                    }
                }

                // Destaque — spotlight card below Continuar ouvindo (or first if it is the resume item).
                if (editorialTrack != null) {
                    item("podcasts-editorial-lead") {
                        Column(Modifier.padding(top = SpacingTokens.x8)) {
                            PodcastEditorialLead(
                                editorialTrack,
                                progress = if (showSpotlightIsResume) leadResume else null,
                                onQueue = {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    model.enqueue(editorialTrack)
                                },
                                onPlay = { playEpisode(editorialTrack) },
                                onDetails = { openEpisode(editorialTrack) }
                            )
                        }
                    }
                }

                // Descobrir — 2-column frameless horizontal grid right below Destaque.
                val showFeaturedPlaceholder = loading && feed.shelves.isEmpty() && !offline
                val discoveryGrid = featuredShows.filterNot { it.id == editorialShow?.id }
                val discoveryTop = discoveryGrid.take(2)
                val discoveryRest = discoveryGrid.drop(2)
                if (!offline && (showFeaturedPlaceholder || discoveryTop.isNotEmpty() || editorialShow != null)) {
                    item("podcasts-featured-title") {
                        PodcastEditorialHeading(stringResource(R.string.podcasts_discover))
                    }
                    if (editorialShow != null) {
                        item("podcasts-editorial-show") {
                            PodcastEditorialShowLead(editorialShow) { openShow(editorialShow) }
                        }
                    }
                    if (showFeaturedPlaceholder) {
                        item("podcasts-featured-shimmer") { MisturaPodcastGridShimmer() }
                    } else if (discoveryTop.isNotEmpty()) {
                        items(discoveryTop.chunked(2), key = { row -> "pod-featured-row-${row.joinToString { it.id }}" }) { row ->
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x2),
                                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                            ) {
                                row.forEach { show ->
                                    Box(Modifier.weight(1f)) {
                                        MisturaPodcastShowTile(show) {
                                            model.remoteRecords[show.id] = show
                                            open("ytm-podcast/${show.id}")
                                        }
                                    }
                                }
                                repeat(2 - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }

                // Seus programas
                if (myShows.isNotEmpty()) {
                    item("podcasts-my-shows-title") {
                        PodcastEditorialHeading(stringResource(R.string.podcasts_my_shows))
                    }
                    item("podcasts-my-shows-row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = SpacingTokens.x24),
                            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                        ) {
                            items(myShows, key = { "pod-my-${it.id}" }) { show ->
                                Box(Modifier.width(104.dp)) {
                                    MisturaPodcastShowTile(show) { openShow(show) }
                                }
                            }
                        }
                    }
                }

                // Remaining Discovery shows and extra shelves below Continuar ouvindo.
                if (!offline && !showFeaturedPlaceholder) {
                    if (discoveryRest.isNotEmpty()) {
                        items(discoveryRest.chunked(2), key = { row -> "pod-featured-rest-${row.joinToString { it.id }}" }) { row ->
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x6),
                                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                            ) {
                                row.forEach { show ->
                                    Box(Modifier.weight(1f)) {
                                        MisturaPodcastShowTile(show) {
                                            model.remoteRecords[show.id] = show
                                            open("ytm-podcast/${show.id}")
                                        }
                                    }
                                }
                                repeat(2 - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                    extraShowShelves.forEachIndexed { shelfIndex, (shelfTitle, shelfShows) ->
                        item("podcasts-extra-title-$shelfIndex") {
                            PodcastEditorialHeading(shelfTitle)
                        }
                        item("podcasts-extra-row-$shelfIndex") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = SpacingTokens.x24),
                                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                            ) {
                                items(shelfShows, key = { "pod-extra-$shelfIndex-${it.id}" }) { show ->
                                    Box(Modifier.width(116.dp)) {
                                        MisturaPodcastShowTile(show) {
                                            model.remoteRecords[show.id] = show
                                            open("ytm-podcast/${show.id}")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Novos episódios — filters and episode feed last.
                val filters = buildList {
                    add(0 to R.string.filter_all)
                    if (visibleProgress.isNotEmpty()) add(1 to R.string.podcasts_filter_in_progress)
                    if (downloadedPodcastEpisodes.isNotEmpty() && !offline) add(2 to R.string.downloads)
                    if (followedEpisodes.isNotEmpty() && !offline) add(3 to R.string.following)
                }
                val selectedFilter = if (filters.any { it.first == episodeFilter }) episodeFilter else 0
                val shown = when (selectedFilter) {
                    1 -> visibleProgress
                    2 -> downloadedPodcastEpisodes
                    3 -> followedEpisodes
                    else -> feedEpisodes
                }
                // Preserve access to the lead's details via the appropriate list filter; don't spend the
                // first visible row repeating the hero when there is another episode to show.
                val listed = shown.filterNot { it.id == editorialTrack?.id } +
                    shown.filter { it.id == editorialTrack?.id }
                if (listed.isNotEmpty() || filters.size > 1) {
                    item("podcasts-episode-title") {
                        PodcastEditorialHeading(
                            stringResource(when {
                                selectedFilter == 1 -> R.string.podcasts_filter_in_progress
                                selectedFilter == 2 || offline -> R.string.downloads
                                selectedFilter == 3 -> R.string.following
                                else -> R.string.podcasts_new_episodes
                            })
                        )
                    }
                    if (filters.size > 1) {
                        item("podcasts-episode-filters") {
                            LazyRow(
                                modifier = Modifier.horizontalEdgeFade(),
                                contentPadding = PaddingValues(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x2),
                                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                            ) {
                                items(filters, key = { "pod-filter-${it.first}" }) { (id, label) ->
                                    WaveChip(
                                        label = stringResource(label),
                                        selected = selectedFilter == id,
                                        modifier = Modifier.heightIn(min = SpacingTokens.x48),
                                        onClick = { episodeFilter = id }
                                    )
                                }
                            }
                        }
                    }
                    items(listed, key = { "pod-ep-${it.id}" }) { ep ->
                        val isActive = activeTrackId == ep.id
                        MisturaPodcastEpisodeRow(
                            episode = ep,
                            active = isActive,
                            playing = isActive && playback.playing,
                            accent = accent,
                            progress = progressByTrack[ep.id]?.fraction,
                            onClick = { openEpisode(ep) },
                            onPlay = { playEpisode(ep) },
                            onQueue = {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                model.enqueue(ep)
                            }
                        )
                    }
                }

                if (!offline && !showFeaturedPlaceholder && feed.shelves.isEmpty() &&
                    featuredShows.isEmpty() && feedEpisodes.isEmpty() && myShows.isEmpty() && leadResume == null) {
                    item("podcasts-feed-empty") {
                        ContentNotice(
                            stringResource(when {
                                offlineMode -> R.string.catalog_notice_offline_mode
                                disconnected -> R.string.catalog_notice_offline
                                feed.loadFailed -> R.string.catalog_notice_podcast_error
                                else -> R.string.catalog_notice_podcast_empty
                            }),
                            stringResource(when {
                                offlineMode || disconnected -> R.string.catalog_notice_podcast_offline
                                feed.loadFailed -> R.string.catalog_notice_podcast_retry
                                else -> R.string.podcasts_empty_feed
                            }),
                            retry = if (offlineMode || disconnected) null else ({
                                scope.launch {
                                    model.loadPodcasts(signedIn, forceRefresh = true)
                                }; Unit
                            })
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun MisturaSectionTitle(title: String, accent: Color = LocalScreenAccent.current) {
    Row(
        Modifier.fillMaxWidth().padding(start = SpacingTokens.x24, end = SpacingTokens.x24, top = SpacingTokens.x24, bottom = SpacingTokens.x8),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
    ) {
        Text(
            title,
            color = Neutral.ink,
            style = WaveTitleSection,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MisturaPodcastShowTile(show: Record, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val artShape = RoundedCornerShape(SpacingTokens.x16)
    Column(
        Modifier.fillMaxWidth()
            .tactilePress(interaction, .96f)
            .clip(artShape)
            .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button, onClick = onClick)
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.52f).clip(artShape)
                .border(0.75.dp, Neutral.ink.copy(alpha = .08f), artShape)
        ) {
            PlaybackArtwork(
                ArtKey.Focus,
                Modifier.fillMaxSize(),
                SpacingTokens.x16,
                FloatingTokens.missingArtwork,
                show.artworkUrl
            )
        }
        Text(
            show.name,
            color = Neutral.ink,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 15.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = SpacingTokens.x6)
        )
        val showMeta = show.artist.takeIf { it.isNotBlank() && it != show.name }
            ?: show.genre.takeIf { it.isNotBlank() && it != show.name }
        if (showMeta != null) {
            Text(
                showMeta,
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = SpacingTokens.x2, bottom = SpacingTokens.x4)
            )
        }
    }
}

@Composable
private fun MisturaPodcastEpisodeRow(
    episode: Track,
    active: Boolean,
    playing: Boolean,
    accent: Color,
    progress: Float?,
    onClick: () -> Unit,
    onPlay: (() -> Unit)? = null,
    onQueue: (() -> Unit)? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val showLabel = episode.record.name.ifBlank { episode.artistLabel }
    val duration = episode.durationLabel.takeIf { episode.seconds > 0 }
    val progressLabel = progress?.takeIf { it > 0.01f && it < 0.995f }?.let {
        stringResource(R.string.podcasts_percent_listened, (it * 100).toInt())
    }
    val subtitle = listOfNotNull(duration, progressLabel, showLabel.takeIf(String::isNotBlank)).joinToString(" · ")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = SpacingTokens.x24, end = SpacingTokens.x12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x2)
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 54.dp)
                .tactilePress(interaction, .98f)
                .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button, onClick = onClick)
                .padding(vertical = SpacingTokens.x6),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            PlaybackArtwork(episode.artwork, Modifier.size(46.dp), SpacingTokens.x12, FloatingTokens.missingArtwork, episode.record.artworkUrl)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                val titleLines = titleLinesForFontScale(androidx.compose.ui.platform.LocalDensity.current.fontScale, baseLines = 2)
                Text(
                    episode.title,
                    color = if (active) accent else Neutral.ink,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                    maxLines = titleLines,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        color = NeutralMuted,
                        style = WaveBodyCompact.copy(fontFeatureSettings = "tnum"),
                        maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f) 2 else 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (onQueue != null) {
            IconButton(onClick = onQueue, modifier = Modifier.size(SpacingTokens.x48)) {
                Icon(
                    Icons.Default.Add,
                    stringResource(R.string.add_to_queue),
                    Modifier.size(SpacingTokens.x20),
                    tint = Neutral.accentText
                )
            }
        }
        if (onPlay != null) {
            IconButton(onClick = onPlay, modifier = Modifier.size(SpacingTokens.x48)) {
                Box(
                    Modifier.size(SpacingTokens.x40).clip(CircleShape).background(Neutral.accentSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (active && playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        if (active && playing) stringResource(R.string.pause) else stringResource(R.string.play_item, episode.title),
                        Modifier.size(SpacingTokens.x20),
                        tint = if (active) accent else Neutral.accentText
                    )
                }
            }
        } else if (active) {
            Icon(
                if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                null,
                Modifier.size(SpacingTokens.x20),
                tint = accent
            )
        }
    }
}

internal fun sanitizeEpisodeDescription(text: String): String = text
    .replace(Regex("""https?://\S+"""), "")
    .replace(Regex("""\s{2,}"""), " ")
    .trim()

/** Splits a chapter line into an optional leading timestamp and its remaining title. */
internal fun splitChapterTimestamp(chapter: String): Pair<String?, String> {
    val match = Regex("""^\s*(\d{1,2}:\d{2}(?::\d{2})?)\s*[-–—:]?\s*(.*)$""").find(chapter)
    return if (match != null) match.groupValues[1] to match.groupValues[2].trim() else null to chapter.trim()
}

@Composable
internal fun PodcastEpisodeDetailScreen(
    episodeId: String,
    model: MusicModel,
    playback: Playback,
    saved: Set<String>,
    back: () -> Unit,
    open: (String) -> Unit
) {
    val episode = remember(episodeId) {
        model.podcastEpisodeCache[episodeId]
            ?: model.podcastStore.inProgress.value.firstOrNull { it.trackId == episodeId }?.toTrack()
            ?: playback.track.takeIf { it.id == episodeId }
    }
    if (episode == null) {
        LaunchedEffect(Unit) { back() }
        return
    }
    val colors = tones(episode.record.takeIf { it.artworkUrl != null }, Neutral)
    val publishTones = LocalEditorialTones.current
    LaunchedEffect(colors) { publishTones(colors) }
    val haptics = LocalHapticFeedback.current
    val edge = LocalSurfaceContinuity.current
    val downloadedIds by model.downloaded.collectAsStateWithLifecycle()
    val inProgressList by model.podcastStore.inProgress.collectAsStateWithLifecycle()
    val progressItem = remember(inProgressList, episode.id) { inProgressList.firstOrNull { it.trackId == episode.id } }
    val isActive = playback.hasStarted && playback.track.id == episode.id
    val isPlaying = isActive && playback.playing
    val isDownloaded = episode.id in downloadedIds
    val showId = remember(episode) { episode.podcastShowId() }
    val showName = episode.record.name.ifBlank { episode.artistLabel }
    var context by remember(episode.id) { mutableStateOf<EpisodeContext?>(null) }
    var loadingContext by remember(episode.id) { mutableStateOf(true) }
    var showSummary by remember { mutableStateOf(false) }
    var showExcerpts by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var aboutExpanded by rememberSaveable(episode.id) { mutableStateOf(false) }

    LaunchedEffect(episode.id) {
        loadingContext = true
        context = kotlinx.coroutines.withTimeoutOrNull(12_000L) {
            model.youtube?.episodeContext(episode.id)
        }
        loadingContext = false
    }

    val remainingSec = progressItem?.let { ((1f - it.fraction) * it.durationSeconds).toInt().coerceAtLeast(0) }
        ?: episode.seconds.coerceAtLeast(0)
    val timeLabel = when {
        remainingSec >= 3600 -> "${remainingSec / 3600} h ${(remainingSec % 3600) / 60} min"
        remainingSec >= 60 -> "${remainingSec / 60} min"
        remainingSec > 0 -> "${remainingSec}s"
        else -> ""
    }
    val primaryLabel = when {
        isPlaying -> stringResource(R.string.pause)
        progressItem != null && timeLabel.isNotBlank() -> "${stringResource(R.string.podcasts_resume)} · $timeLabel"
        progressItem != null -> stringResource(R.string.podcasts_resume)
        timeLabel.isNotBlank() -> "${stringResource(R.string.play)} · $timeLabel"
        else -> stringResource(R.string.play)
    }

    Box(Modifier.fillMaxSize().background(colors.surface)) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = edge.bottom + 36.dp)
        ) {
            item("ep-hero") {
                Column(
                    Modifier.fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                0f to lerp(colors.container, colors.accent, .22f),
                                0.72f to colors.surface,
                                1f to colors.surface
                            )
                        )
                        .statusBarsPadding()
                ) {
                    ContentTopBar(
                        title = "",
                        colors = colors,
                        back = back,
                        actions = {
                            IconButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    model.toggleDownload(episode)
                                },
                                modifier = Modifier.size(SpacingTokens.x48)
                            ) {
                                Icon(
                                    if (isDownloaded) StrokeIcons.DownloadDone else StrokeIcons.Download,
                                    stringResource(R.string.downloads),
                                    tint = if (isDownloaded) colors.accent else colors.ink
                                )
                            }
                            IconButton(
                                onClick = { showMenu = true },
                                modifier = Modifier.size(SpacingTokens.x48)
                            ) {
                                Icon(Icons.Default.MoreVert, stringResource(R.string.more_options), tint = colors.ink)
                            }
                        }
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(start = SpacingTokens.x20, end = SpacingTokens.x20, top = SpacingTokens.x4, bottom = SpacingTokens.x14),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
                    ) {
                        PlaybackArtwork(
                            episode.artwork,
                            Modifier.size(84.dp),
                            SpacingTokens.x18,
                            colors,
                            episode.record.artworkUrl
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)) {
                            if (episode.seconds > 0) {
                                Text(
                                    episode.durationLabel.uppercase(),
                                    color = colors.accentText,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFeatureSettings = "tnum",
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp
                                    ),
                                    maxLines = 1
                                )
                            }
                            Text(
                                episode.title,
                                color = colors.ink,
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontSize = 22.sp,
                                    lineHeight = 26.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (showName.isNotBlank()) {
                                Text(
                                    showName,
                                    color = colors.accentText,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.heightIn(min = 36.dp).then(
                                        if (showId != null) Modifier.clickable(role = Role.Button) {
                                            openPodcastShow(episode, showId, model, open)
                                        } else Modifier
                                    )
                                )
                            }
                        }
                    }
                }
            }

            item("ep-header") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x8),
                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                ) {
                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            if (isActive) model.toggle() else model.playPodcastEpisode(listOf(episode), episode)
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                        contentPadding = PaddingValues(horizontal = SpacingTokens.x18)
                    ) {
                        Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, null, Modifier.size(SpacingTokens.x20))
                        Spacer(Modifier.width(SpacingTokens.x8))
                        Text(
                            primaryLabel,
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val meta = listOfNotNull(
                        episode.durationLabel.takeIf { episode.seconds > 0 },
                        progressItem?.let { "${(it.fraction * 100).toInt()}%" }
                    ).joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(
                            meta,
                            color = colors.inkSecondary,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                        )
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val stack = maxWidth < 360.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f
                        val summaryButton: @Composable (Modifier) -> Unit = { modifier ->
                            Row(
                                modifier.heightIn(min = SpacingTokens.x48)
                                    .clip(CircleShape)
                                    .background(colors.accentSoft)
                                    .clickable(role = Role.Button) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        showSummary = true
                                    }
                                    .padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x12),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
                            ) {
                                Icon(Icons.Default.AutoAwesome, null, Modifier.size(SpacingTokens.x16), tint = colors.accentText)
                                Text(
                                    stringResource(R.string.ai_podcast_summary),
                                    color = colors.accentText,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        val excerptButton: @Composable (Modifier) -> Unit = { modifier ->
                            Row(
                                modifier.heightIn(min = SpacingTokens.x48)
                                    .clip(CircleShape)
                                    .background(colors.surfaceLow)
                                    .border(1.dp, colors.borderSubtle, CircleShape)
                                    .clickable(role = Role.Button) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        showExcerpts = true
                                    }
                                    .padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x12),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
                            ) {
                                Icon(Icons.Default.Search, null, Modifier.size(SpacingTokens.x16), tint = colors.ink)
                                Text(
                                    stringResource(R.string.podcast_excerpt_search),
                                    color = colors.ink,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (stack) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)) {
                                summaryButton(Modifier.fillMaxWidth())
                                excerptButton(Modifier.fillMaxWidth())
                            }
                        } else {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)) {
                                summaryButton(Modifier.weight(1f))
                                excerptButton(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            item("ep-description") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x12),
                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                ) {
                    Text(
                        stringResource(R.string.podcasts_about_episode),
                        color = colors.ink,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    when {
                        loadingContext -> {
                            ShimmerBox(Modifier.fillMaxWidth().height(SpacingTokens.x16), colors, RoundedCornerShape(SpacingTokens.x8))
                            ShimmerBox(Modifier.fillMaxWidth(.85f).height(SpacingTokens.x16), colors, RoundedCornerShape(SpacingTokens.x8))
                            ShimmerBox(Modifier.fillMaxWidth(.6f).height(SpacingTokens.x16), colors, RoundedCornerShape(SpacingTokens.x8))
                        }
                        !context?.description.isNullOrBlank() -> {
                            val raw = context?.description.orEmpty().trim()
                            val canExpand = raw.length > 240 || raw.contains("http", ignoreCase = true)
                            val displayText = if (aboutExpanded) raw else sanitizeEpisodeDescription(raw)
                            Text(
                                displayText,
                                color = colors.ink,
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                                maxLines = if (aboutExpanded) Int.MAX_VALUE else 4,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (canExpand) {
                                TextButton(
                                    onClick = { aboutExpanded = !aboutExpanded },
                                    modifier = Modifier.heightIn(min = SpacingTokens.x48),
                                    contentPadding = PaddingValues(SpacingTokens.x0)
                                ) {
                                    Text(
                                        stringResource(if (aboutExpanded) R.string.show_less else R.string.read_more),
                                        color = colors.accentText,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        else -> {
                            Text(
                                stringResource(R.string.podcasts_no_description),
                                color = colors.inkSecondary,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }

            val chapters = context?.chapters.orEmpty()
            if (chapters.isNotEmpty()) {
                item("ep-chapters") {
                    val cardShape = RoundedCornerShape(22.dp)
                    Column(Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x20, vertical = SpacingTokens.x4)) {
                        Text(
                            stringResource(R.string.podcasts_chapters),
                            color = colors.ink,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = SpacingTokens.x4, bottom = SpacingTokens.x8)
                        )
                        Column(
                            Modifier.fillMaxWidth().clip(cardShape)
                                .background(colors.surfaceLow)
                                .border(1.dp, colors.borderSubtle, cardShape)
                                .padding(SpacingTokens.x16),
                            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                        ) {
                            chapters.forEach { chapter ->
                                val (timestamp, title) = splitChapterTimestamp(chapter)
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                                ) {
                                    if (timestamp != null) {
                                        Text(
                                            timestamp,
                                            color = colors.accentText,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontFeatureSettings = "tnum",
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            modifier = Modifier.width(SpacingTokens.x48)
                                        )
                                    }
                                    Text(
                                        title,
                                        color = colors.ink,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSummary) {
        EpisodeAiSummarySheet(
            track = episode,
            model = model,
            colors = colors,
            onDismiss = { showSummary = false },
            openSettings = {
                showSummary = false
                open("settings")
            }
        )
    }
    if (showExcerpts) {
        PodcastExcerptSearchSheet(
            track = episode,
            model = model,
            colors = colors,
            onDismiss = { showExcerpts = false }
        )
    }
    if (showMenu) {
        TrackActionsSheet(
            track = episode,
            model = model,
            saved = saved,
            colors = colors,
            open = open,
            onDismiss = { showMenu = false }
        )
    }
}

@Composable
private fun MisturaPodcastGridShimmer() {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x6),
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
    ) {
        repeat(2) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)) {
                ShimmerBox(Modifier.fillMaxWidth().aspectRatio(1f), shape = RoundedCornerShape(SpacingTokens.x16))
                ShimmerBox(Modifier.fillMaxWidth(.75f).height(SpacingTokens.x12), shape = RoundedCornerShape(SpacingTokens.x6))
            }
        }
    }
}

private const val NEW_EPISODES_LIMIT = 10

private val episodeNumberPattern = Regex("""(?i)(?:^|[\s\-–—|])(?:ep(?:isode|isodio|isódio|\.)?\s*|#\s*)(\d{1,4})\b""")

/** Best-effort episode number from a start/separator marker; rejects year-like values. */
internal fun episodeNumber(title: String): Int? {
    val value = episodeNumberPattern.find(title)?.groupValues?.get(1)?.toIntOrNull() ?: return null
    return value.takeUnless { it in 1900..2099 }
}

@Composable
internal fun PodcastShowScreen(
    showId: String,
    model: MusicModel,
    playback: Playback,
    saved: Set<String>,
    back: () -> Unit,
    open: (String) -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val followedShows by model.podcastStore.followedShows.collectAsStateWithLifecycle()
    val inProgress by model.podcastStore.inProgress.collectAsStateWithLifecycle()
    val progressByTrack = remember(inProgress) { inProgress.associateBy(PodcastProgress::trackId) }

    var show by remember(showId) { mutableStateOf(model.remoteRecords[showId]) }
    var episodes by remember(showId) { mutableStateOf<List<Track>>(emptyList()) }
    var cursor by remember(showId) { mutableStateOf<CatalogCursor?>(null) }
    var loading by remember(showId) { mutableStateOf(true) }
    var pageTrigger by remember(showId) { mutableStateOf(0) }

    LaunchedEffect(showId, pageTrigger) {
        if (!loading) return@LaunchedEffect
        val yt = model.youtube
        if (yt == null) {
            loading = false
            return@LaunchedEffect
        }
        val res = yt.playlist(showId, cursor)
        if (res is CatalogResult.Success) {
            val remote = res.items.firstOrNull()
            if (remote != null) {
                val mergedShow = remote.record.copy(
                    name = remote.record.name.ifBlank { show?.name.orEmpty() },
                    artist = remote.record.artist.ifBlank { show?.artist.orEmpty() },
                    artworkUrl = remote.record.artworkUrl ?: show?.artworkUrl
                )
                show = mergedShow
                model.remoteRecords[showId] = mergedShow
                val incoming = remote.entries.map { entry ->
                    entry.track.copy(
                        isPodcast = true,
                        record = entry.track.record.copy(
                            id = showId,
                            name = mergedShow.name.ifBlank { entry.track.record.name },
                            artworkUrl = entry.track.record.artworkUrl ?: mergedShow.artworkUrl
                        )
                    )
                }
                episodes = (episodes + incoming).distinctBy(Track::id)
                cursor = res.next
            }
        } else if (res == CatalogResult.Empty) {
            cursor = null
        }
        loading = false
    }

    val displayShow = show ?: Record(showId, stringResource(R.string.nav_podcasts), "", "Podcast", ArtKey.Focus, null)
    val followed = followedShows.any { it.id == showId }
    val colors = tones(displayShow.takeIf { it.artworkUrl != null }, FloatingTokens.missingArtwork)
    val activeTrackId = if (playback.hasStarted) playback.track.id else null
    val rawTitle = displayShow.name.ifBlank { stringResource(R.string.nav_podcasts) }
    val title = rawTitle.displayCase()
    val metadata = if (episodes.isNotEmpty()) {
        pluralStringResource(R.plurals.episode_count, episodes.size, episodes.size)
    } else ""

    var menuEpisode by remember { mutableStateOf<Track?>(null) }
    val resumeItem = remember(inProgress, episodes, rawTitle) {
        val epIds = episodes.mapTo(HashSet()) { it.id }
        inProgress.firstOrNull { it.trackId in epIds || (rawTitle.isNotBlank() && it.showName.equals(rawTitle, ignoreCase = true)) }
    }

    menuEpisode?.let { ep ->
        TrackActionsSheet(
            track = ep,
            model = model,
            saved = saved,
            colors = colors,
            open = open,
            onDismiss = { menuEpisode = null }
        )
    }

    EditorialDetail(
        title = title,
        kind = DetailKind.Playlist,
        colors = colors,
        back = back,
        // Same style in the hero slot and the flying title, so the shared title never grows over the eyebrow.
        heroTitleStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
        heroTitleAlign = TextAlign.Start,
        compactHero = true,
        hero = { anchor ->
            val topInset = LocalSurfaceContinuity.current.top
            val artShape = RoundedCornerShape(SpacingTokens.x20)
            Row(
                Modifier.fillMaxWidth()
                    .padding(top = topInset + 68.dp, start = SpacingTokens.x20, end = SpacingTokens.x20, bottom = SpacingTokens.x6),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x16)
            ) {
                Box(
                    Modifier.size(112.dp)
                        .clip(artShape)
                        .border(0.75.dp, colors.ink.copy(alpha = .12f), artShape)
                ) {
                    PlaybackArtwork(
                        ArtKey.Focus.takeIf { displayShow.artworkUrl != null },
                        Modifier.fillMaxSize(),
                        SpacingTokens.x20,
                        colors,
                        displayShow.artworkUrl
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        stringResource(R.string.podcast_singular).uppercase(),
                        color = colors.accent,
                        style = MaterialTheme.typography.labelSmall.copy(
                            letterSpacing = 1.1.sp
                        ),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    Text(
                        title,
                        anchor.fillMaxWidth(),
                        color = colors.ink,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val authorMeta = listOf(displayShow.artist, metadata).filter(String::isNotBlank).joinToString(" · ")
                    if (authorMeta.isNotBlank()) {
                        Text(
                            authorMeta,
                            color = colors.ink.copy(alpha = .74f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    ) {
        // Shared action dock (no shuffle or like at show level) plus the Continue Listening card for returning users.
        item("podcast-show-cta") {
            val showActive = playback.hasStarted && episodes.any { it.id == activeTrackId }
            val showPlaying = showActive && playback.playing
            val followInteraction = remember { MutableInteractionSource() }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)) {
                MusicActionGroup(
                    colors = colors,
                    saved = false,
                    play = {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        when {
                            showActive -> model.toggle()
                            resumeItem != null -> {
                                val track = episodes.firstOrNull { it.id == resumeItem.trackId } ?: resumeItem.toTrack()
                                model.playPodcastEpisode(episodes.ifEmpty { listOf(track) }, track)
                            }
                            else -> episodes.firstOrNull()?.let { model.playPodcastEpisode(episodes, it) }
                        }
                    },
                    save = null,
                    shuffle = null,
                    primaryLabel = stringResource(
                        when {
                            showPlaying -> R.string.pause
                            showActive || resumeItem != null -> R.string.podcasts_resume
                            else -> R.string.podcasts_latest_episode
                        }
                    ),
                    primaryIcon = if (showPlaying) StrokeIcons.Pause else StrokeIcons.Play,
                    leading = {
                        Row(
                            Modifier.height(52.dp)
                                .tactilePress(followInteraction, .95f)
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = followInteraction,
                                    indication = ripple(),
                                    role = Role.Button
                                ) {
                                    haptics.performHapticFeedback(
                                        if (followed) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn
                                    )
                                    model.podcastStore.toggleFollow(displayShow)
                                }
                                .padding(horizontal = SpacingTokens.x12),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                        ) {
                            val tint = if (followed) colors.accent else colors.strokeInk
                            Icon(if (followed) StrokeIcons.Check else StrokeIcons.PersonAdd, null, Modifier.size(SpacingTokens.x24), tint)
                            Text(
                                stringResource(if (followed) R.string.following else R.string.follow),
                                color = tint,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                )

                if (resumeItem != null) {
                    val resumeTrack = remember(resumeItem, episodes) {
                        episodes.firstOrNull { it.id == resumeItem.trackId } ?: resumeItem.toTrack()
                    }
                    val isResumeActive = activeTrackId == resumeItem.trackId
                    val isResumePlaying = isResumeActive && playback.playing
                    val remainingSec = (resumeItem.durationSeconds - (resumeItem.durationSeconds * resumeItem.fraction).toInt()).coerceAtLeast(0)
                    val remainingLabel = if (remainingSec >= 60) {
                        stringResource(R.string.minutes, (remainingSec + 59) / 60)
                    } else if (remainingSec > 0) {
                        stringResource(R.string.minutes, 1)
                    } else ""
                    val cardShape = RoundedCornerShape(SpacingTokens.x18)
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x16)
                            .clip(cardShape)
                            .background(colors.accent.copy(alpha = .13f))
                            .border(0.75.dp, colors.accent.copy(alpha = .28f), cardShape)
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                if (isResumeActive) model.toggle()
                                else model.playPodcastEpisode(episodes.ifEmpty { listOf(resumeTrack) }, resumeTrack)
                            }
                            .padding(SpacingTokens.x14),
                        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                                Text(
                                    stringResource(R.string.podcasts_continue).uppercase(),
                                    color = accentText(colors.accent, lerp(colors.container, colors.accent, .2f), colors.ink),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        letterSpacing = 0.9.sp
                                    ),
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    resumeItem.title,
                                    color = colors.ink,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Box(
                                Modifier.size(SpacingTokens.x40).clip(CircleShape).background(colors.accent),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    if (isResumePlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    stringResource(if (isResumePlaying) R.string.pause else R.string.play),
                                    Modifier.size(SpacingTokens.x20),
                                    colors.onAccent
                                )
                            }
                        }
                        Box(
                            Modifier.fillMaxWidth().height(SpacingTokens.x4).clip(CircleShape)
                                .background(colors.ink.copy(alpha = .14f))
                        ) {
                            Box(
                                Modifier.fillMaxHeight()
                                    .fillMaxWidth(resumeItem.fraction.coerceIn(0.04f, 1f))
                                    .clip(CircleShape)
                                    .background(colors.accent)
                            )
                        }
                        if (remainingLabel.isNotBlank()) {
                            Text(
                                remainingLabel,
                                color = colors.ink.copy(alpha = .72f),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum"
                                )
                            )
                        }
                    }
                }
            }
        }
        item("episodes-title") { SectionTitle(stringResource(R.string.podcasts_episodes), colors) }
        if (loading && episodes.isEmpty()) {
            item("episodes-shimmer") { PodcastListShimmer(colors) }
        } else if (episodes.isEmpty()) {
            item("episodes-empty") {
                ContentNotice(
                    stringResource(R.string.nav_podcasts),
                    stringResource(R.string.podcasts_no_episodes),
                    colors = colors
                )
            }
        } else {
            items(episodes, key = { "show-ep-${it.id}" }) { ep ->
                val isActive = activeTrackId == ep.id
                ShowEpisodeRow(
                    episode = ep,
                    showName = rawTitle,
                    showArtworkUrl = displayShow.artworkUrl,
                    colors = colors,
                    isActive = isActive,
                    isPlaying = isActive && playback.playing,
                    progress = progressByTrack[ep.id]?.fraction,
                    onPlay = {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        if (isActive) model.toggle() else model.playPodcastEpisode(episodes, ep)
                    },
                    onMenu = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuEpisode = ep
                    }
                )
            }
            if (cursor != null) {
                item("episodes-more") {
                    LaunchedEffect(cursor, loading) {
                        if (!loading) {
                            loading = true
                            pageTrigger++
                        }
                    }
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = SpacingTokens.x20),
                        contentAlignment = Alignment.Center
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = colors.accent,
                            strokeWidth = 2.2.dp
                        )
                    }
                }
            }
        }
    }
}

private val episodeTitleSeparator = Regex("""\s+[-–—|]\s+|\s*\|\s*""")

/**
 * Removes the trailing show-name and number suffix that podcast feeds append to episode titles,
 * such as " - Podpah #1117", "| Podpah #1117" or "– Podpah Podcast #12". Returns the title unchanged
 * when no such suffix exists or when stripping would leave it empty.
 */
internal fun cleanEpisodeTitle(title: String, showName: String): String {
    val last = episodeTitleSeparator.findAll(title).lastOrNull() ?: return title
    val head = title.substring(0, last.range.first).trimEnd()
    val tail = title.substring(last.range.last + 1).trim().lowercase()
    if (head.isBlank() || tail.isBlank()) return title
    val names = listOf(showName.trim(), showName.trim().substringBefore(' '))
        .filter { it.length >= 3 }.distinct().joinToString("|") { Regex.escape(it.lowercase()) }
    val number = """(?:(?:#|ep\.?|epis[oó]dio)\s*)?\d{1,5}"""
    val suffix = if (names.isEmpty()) Regex("^$number$")
    else Regex("^(?:(?:$names)(?:\\s+(?:podcast|tv|show))?(?:\\s*$number)?|$number)$")
    return if (suffix.matches(tail)) head else title
}

@Composable
private fun ShowEpisodeRow(
    episode: Track,
    showName: String,
    showArtworkUrl: String?,
    colors: Tones,
    isActive: Boolean,
    isPlaying: Boolean,
    progress: Float?,
    onPlay: () -> Unit,
    onMenu: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(SpacingTokens.x16)
    val number = remember(episode.title) { episodeNumber(episode.title) }
    val cleanTitle = remember(episode.title, showName) { cleanEpisodeTitle(episode.title, showName).displayCase() }
    val ownArtwork = episode.record.artworkUrl?.takeIf { it != showArtworkUrl }
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = SpacingTokens.x8)
            .tactilePress(interaction, .985f)
            .clip(shape)
            .background(if (isActive) colors.highlight else Color.Transparent)
            .combinedClickable(
                interactionSource = interaction,
                indication = ripple(),
                role = Role.Button,
                onClickLabel = stringResource(if (isActive && isPlaying) R.string.pause else R.string.play),
                onLongClickLabel = stringResource(R.string.options_for, cleanTitle),
                onLongClick = onMenu,
                onClick = onPlay
            )
            .padding(start = SpacingTokens.x8, top = SpacingTokens.x4, bottom = SpacingTokens.x4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
    ) {
        // Fixed slot keeps titles aligned whether the row has a number, its own artwork or neither.
        Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
            if (number != null) {
                Text(
                    "#$number",
                    Modifier.clip(RoundedCornerShape(SpacingTokens.x8))
                        .background(colors.ink.copy(alpha = .08f))
                        .padding(horizontal = SpacingTokens.x6, vertical = 3.dp),
                    color = if (isActive) colors.accent else colors.ink.copy(alpha = .78f),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFeatureSettings = "tnum"
                    ),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            } else if (ownArtwork != null) {
                Box(Modifier.size(SpacingTokens.x40).clip(RoundedCornerShape(RadiusTokens.thumb))) {
                    PlaybackArtwork(
                        ArtKey.Focus,
                        Modifier.fillMaxSize().clearAndSetSemantics {},
                        RadiusTokens.thumb,
                        colors,
                        ownArtwork
                    )
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                cleanTitle,
                color = if (isActive) colors.accent else colors.ink,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (episode.seconds > 0) {
                Text(
                    episode.durationLabel,
                    color = colors.ink.copy(alpha = .68f),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1
                )
            }
            if (progress != null && progress > 0.01f) {
                Box(
                    Modifier.fillMaxWidth().height(3.dp).clip(CircleShape)
                        .background(colors.ink.copy(alpha = .14f))
                ) {
                    Box(
                        Modifier.fillMaxHeight()
                            .fillMaxWidth(progress.coerceIn(0.03f, 1f))
                            .clip(CircleShape)
                            .background(colors.accent)
                    )
                }
            }
        }
        Glyph(StrokeIcons.MoreVertical, stringResource(R.string.options_for, cleanTitle), colors.strokeInk, onMenu)
        IconButton(onClick = onPlay, modifier = Modifier.size(SpacingTokens.x48)) {
            Box(
                Modifier.size(SpacingTokens.x40).clip(CircleShape).background(colors.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (isActive && isPlaying) StrokeIcons.Pause else StrokeIcons.Play,
                    stringResource(if (isActive && isPlaying) R.string.pause else R.string.play),
                    Modifier.size(22.dp),
                    colors.accentText
                )
            }
        }
    }
}

@Composable
private fun PodcastListShimmer(colors: Tones = Neutral) {
    Column(Modifier.padding(horizontal = SpacingTokens.x16), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x12)) {
        repeat(4) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
            ) {
                ShimmerBox(Modifier.size(52.dp), colors, RoundedCornerShape(RadiusTokens.thumb))
                Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)) {
                    ShimmerBox(Modifier.fillMaxWidth(.65f).height(SpacingTokens.x14), colors, RoundedCornerShape(7.dp))
                    ShimmerBox(Modifier.fillMaxWidth(.40f).height(SpacingTokens.x12), colors, RoundedCornerShape(SpacingTokens.x6))
                }
            }
        }
    }
}
