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


@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun Home(open: (String) -> Unit, play: (Record) -> Unit,
    sections: List<HomeSection> = listOf(HomeSection.Recent, HomeSection.Releases, HomeSection.Mixes, HomeSection.Artists),
    catalog: CatalogRepository, records: List<Record> = catalog.records, recommendations: List<Track> = emptyList(),
    listenedTracks: List<Track> = emptyList(),
    playTrack: (Track) -> Unit = {}, realPlayback: Boolean = false, signedIn: Boolean? = null,
    pilot: Boolean = false, trending: CatalogResult<Record>? = null, retryTrending: () -> Unit = {},
    marketLabel: String? = null, artistNews: List<Record> = emptyList(), rhythmTracks: List<Track> = emptyList(),
    rhythms: Set<String> = emptySet(), toggleRhythm: (String) -> Unit = {},
    openRemoteRecord: (Record) -> Unit = { open("mb-record/${it.id}") },
    homeFeed: RemoteHomeFeed = RemoteHomeFeed(),
    ambientAccent: Color = LocalScreenAccent.current,
    openYtmAlbum: (Record) -> Unit = { open("ytm-album/${it.id}") },
    openYtmPlaylist: (Record) -> Unit = { open("ytm-playlist/${it.id}") },
    playYtmPlaylist: (Record) -> Unit = openYtmPlaylist,
    openYtmArtist: (Record) -> Unit = { open("ytm-artist/${it.id}") },
    basedOnTracks: List<Track> = emptyList(),
    basedOnArtist: RemoteArtistPage? = null,
    selectedTheme: String = "",
    themeLoading: Boolean = false,
    onSelectTheme: (String) -> Unit = {},
    homeChips: List<RemoteHomeChip> = emptyList(),
    activeTrackId: String? = null,
    isPlaying: Boolean = false,
    onTrackLongPress: ((Track) -> Unit)? = null,
    onQuickRadio: (() -> Unit)? = null,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    favoriteTracks: List<Track> = emptyList(),
    topOfMonth: PersonalMixSummary = PersonalMixSummary(emptyList(), ""),
    retrospective: PersonalMixSummary = PersonalMixSummary(emptyList(), ""),
    playQueue: ((List<Track>) -> Unit)? = null,
    onOpenStation: ((StationSpec) -> Unit)? = null,
    aiDiscoveryTracks: List<Track> = emptyList(),
    accountProfile: AccountProfile? = null,
    homeModuleOrder: List<HomeModule> = HomeModule.defaultOrder,
    hiddenHomeModules: Set<HomeModule> = emptySet(),
    onMoveHomeModule: (HomeModule, Int) -> Unit = { _, _ -> },
    onToggleHomeModule: (HomeModule) -> Unit = {},
    onResetHomeLayout: () -> Unit = {},
    podcastResume: PodcastProgress? = null,
    onResumePodcast: ((Track) -> Unit)? = null,
    onOpenPodcastEpisode: ((Track) -> Unit)? = null
) {
    val realReleases = (trending as? CatalogResult.Success)?.items.orEmpty()
        .distinctBy(Record::id)
        .let { list -> if (realPlayback) list.filter { it.artworkUrl != null } else list }
    val listenAgain = remember(recommendations, homeFeed.quickPicks, realPlayback) {
        if (!realPlayback) recommendations
        else (recommendations + homeFeed.quickPicks).filter { it.record.artworkUrl != null }.distinctBy(Track::id).take(8)
    }
    val quickGridTracks = remember(listenAgain, favoriteTracks, homeFeed.quickPicks, realPlayback) {
        if (!realPlayback) emptyList()
        else (listenAgain + favoriteTracks + homeFeed.quickPicks)
            .filter { !it.isPodcast && it.record.artworkUrl != null }
            .distinctBy { normalizedTrackKey(it) }
            .take(8)
    }
    val quickPlan = remember(listenedTracks) { quickGridPlan(listenedTracks) }
    val featuredHeroTrack = remember(basedOnTracks, homeFeed.quickPicks, listenAgain, quickGridTracks, realPlayback) {
        if (!realPlayback) null
        else {
            val quickIds = quickGridTracks.mapTo(mutableSetOf(), Track::id)
            (basedOnTracks + homeFeed.quickPicks + listenAgain)
                .firstOrNull { !it.isPodcast && it.record.artworkUrl != null && it.id !in quickIds }
                ?: basedOnTracks.firstOrNull { it.record.artworkUrl != null }
                ?: homeFeed.quickPicks.firstOrNull { it.record.artworkUrl != null }
        }
    }
    val visibleModules = remember(homeModuleOrder, hiddenHomeModules) {
        homeModuleOrder.filterNot { it in hiddenHomeModules }
    }
    var showCustomizeHome by remember { mutableStateOf(false) }
    var mood by rememberSaveable { mutableIntStateOf(0) }
    val moods = listOf(stringResource(R.string.filter_all), stringResource(R.string.mood_relax),
        stringResource(R.string.mood_energy), stringResource(R.string.mood_focus))
    val picks = when (mood) {
        1 -> records.take(3)
        2 -> records.reversed()
        3 -> records.drop(1)
        else -> records.sortedBy { listOf("neon", "acustico", "horizonte", "mostarda").indexOf(it.id) }
    }
    val edge = LocalSurfaceContinuity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val columns = gridColumns(windowWidthDp())
    var scrolled by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    LaunchedEffect(list) {
        snapshotFlow { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 12 }
            .collect { scrolled = it }
    }
    val candidateStations = remember(listenAgain, favoriteTracks, basedOnTracks, homeFeed.quickPicks) {
        (favoriteTracks + basedOnTracks + homeFeed.quickPicks + listenAgain)
            .filter { !it.isPodcast && it.artistLabel.isNotBlank() && it.record.artworkUrl != null }
            .distinctBy { (it.artists.firstOrNull()?.ifBlank { it.artistLabel } ?: it.artistLabel).lowercase() }
    }
    var lockedStationOrder by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val stationSeeds = remember(candidateStations, lockedStationOrder) {
        val byArtist = candidateStations.associateBy {
            (it.artists.firstOrNull()?.ifBlank { it.artistLabel } ?: it.artistLabel).lowercase()
        }
        val existing = lockedStationOrder.mapNotNull { byArtist[it] }
        val existingKeys = existing.mapTo(mutableSetOf()) {
            (it.artists.firstOrNull()?.ifBlank { it.artistLabel } ?: it.artistLabel).lowercase()
        }
        val extras = candidateStations.filter {
            (it.artists.firstOrNull()?.ifBlank { it.artistLabel } ?: it.artistLabel).lowercase() !in existingKeys
        }
        (existing + extras).take(6)
    }
    LaunchedEffect(stationSeeds) {
        if (stationSeeds.size > lockedStationOrder.size) {
            lockedStationOrder = stationSeeds.map {
                (it.artists.firstOrNull()?.ifBlank { it.artistLabel } ?: it.artistLabel).lowercase()
            }
        }
    }
    val activeTheme = selectedTheme
    val loadingTheme = themeLoading
    val effectiveAmbient = ambientAccent
    val feedBody: @Composable () -> Unit = {
        LazyColumn(
            Modifier.fillMaxSize().scrollAwareContinuity(list), state = list,
            contentPadding = edge.padding(top = edge.top + SpacingTokens.x8, bottom = edge.bottom + SpacingTokens.x24),
            verticalArrangement = Arrangement.spacedBy(if (realPlayback) SpacingTokens.x16 else SpacingTokens.x10)
        ) {
        if (realPlayback) item("home-header") {
            val hour = remember { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
            val (greetingRes, eyebrowRes) = when (hour) {
                in 5..11 -> R.string.greeting_morning to R.string.wave_eyebrow_morning
                in 12..17 -> R.string.greeting_afternoon to R.string.wave_eyebrow_afternoon
                else -> R.string.greeting_evening to R.string.wave_eyebrow_evening
            }
            val firstName = accountProfile?.name?.trim()?.substringBefore(" ")?.takeIf(String::isNotBlank)
            val baseGreeting = stringResource(greetingRes)
            val headline = if (firstName != null) stringResource(R.string.greeting_named, baseGreeting, firstName) else baseGreeting
            Row(
                Modifier.fillMaxWidth().padding(start = SpacingTokens.x24, end = SpacingTokens.x16, top = SpacingTokens.x16),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)) {
                    Text(
                        stringResource(eyebrowRes).uppercase(),
                        color = ambientAccent,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.4.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        headline,
                        color = Neutral.ink,
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontSize = 30.sp,
                            lineHeight = 34.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.5).sp
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x4)) {
                    val tuneInteraction = remember { MutableInteractionSource() }
                    Box(
                        Modifier.size(SpacingTokens.x48)
                            .tactilePress(tuneInteraction, .94f)
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = tuneInteraction,
                                indication = ripple(bounded = false),
                                role = androidx.compose.ui.semantics.Role.Button,
                                onClickLabel = stringResource(R.string.home_customize)
                            ) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                showCustomizeHome = true
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier.size(SpacingTokens.x40).clip(CircleShape)
                                .background(Neutral.surfaceLow)
                                .border(1.dp, Neutral.borderSubtle, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Tune, null, Modifier.size(SpacingTokens.x20), tint = Neutral.ink)
                        }
                    }
                    val avatarUrl = accountProfile?.avatarUrl?.takeIf { signedIn == true && it.startsWith("https://") }
                    if (avatarUrl != null) {
                        val avatarInteraction = remember { MutableInteractionSource() }
                        Box(Modifier.size(SpacingTokens.x48), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.size(SpacingTokens.x48)
                                    .tactilePress(avatarInteraction, .94f)
                                    .clip(CircleShape)
                                    .clickable(
                                        interactionSource = avatarInteraction,
                                        indication = ripple(bounded = false),
                                        role = androidx.compose.ui.semantics.Role.Button,
                                        onClickLabel = stringResource(R.string.ytm_account)
                                    ) { open("settings") },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    Modifier.size(SpacingTokens.x40)
                                        .clip(CircleShape)
                                        .border(1.dp, Neutral.ink.copy(alpha = .12f), CircleShape)
                                ) {
                                    PlaybackArtwork(ArtKey.Night, Modifier.fillMaxSize(), SpacingTokens.x20, FloatingTokens.missingArtwork, avatarUrl)
                                }
                            }
                            UpdateHeaderBadgeDot(Modifier.align(Alignment.TopEnd).padding(top = 5.dp, end = 5.dp))
                        }
                    } else {
                        // Settings, account, sync and sign-in all live inside Settings. Never turn the
                        // header entry into a login wall when the user chose to stay signed out.
                        Box(contentAlignment = Alignment.Center) {
                            Glyph(
                                if (signedIn == true) Icons.Default.AccountCircle else Icons.Default.Settings,
                                stringResource(if (signedIn == true) R.string.ytm_account else R.string.settings),
                                Neutral.ink
                            ) { open("settings") }
                            UpdateHeaderBadgeDot(Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp))
                        }
                    }
                }
            }
        }
        if (realPlayback) {
            item("home-mood-chips") {
                val realChips = homeChips.map(RemoteHomeChip::label)
                    .filterNot { it.trim().equals("podcasts", ignoreCase = true) || it.trim().equals("podcast", ignoreCase = true) }
                    .distinct()
                    .take(10)
                if (realChips.isNotEmpty()) {
                    val allLabel = stringResource(R.string.filter_all)
                    LazyRow(
                        modifier = Modifier.horizontalEdgeFade(),
                        contentPadding = PaddingValues(horizontal = SpacingTokens.x24),
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                    ) {
                        item("top-mood-all") {
                            val isSelected = activeTheme.isBlank()
                            WaveChip(
                                label = allLabel,
                                selected = isSelected,
                                onClick = { if (!isSelected) onSelectTheme("") }
                            )
                        }
                        items(realChips, key = { "top-mood-$it" }) { label ->
                            val isSelected = label == activeTheme
                            WaveChip(
                                label = label,
                                selected = isSelected,
                                onClick = { onSelectTheme(if (isSelected) "" else label) }
                            )
                        }
                    }
                }
            }
        }
        if (!realPlayback) item {
            val radioInteraction = remember { MutableInteractionSource() }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)) {
                    Text(stringResource(R.string.home_overline), color = ambientAccent,
                        style = MaterialTheme.typography.labelMedium, letterSpacing = 1.sp)
                    Text(stringResource(R.string.greeting), style = MaterialTheme.typography.headlineLarge)
                }
                FilledTonalButton(
                    onClick = { picks.randomOrNull()?.let(play) },
                    modifier = Modifier.heightIn(min = SpacingTokens.x48).tactilePress(radioInteraction, .95f),
                    interactionSource = radioInteraction,
                    enabled = picks.isNotEmpty(),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Neutral.container,
                        contentColor = Neutral.ink
                    ),
                    border = BorderStroke(1.dp, Neutral.ink.copy(alpha = .08f)),
                    contentPadding = PaddingValues(horizontal = SpacingTokens.x24)
                ) {
                    Icon(Icons.Default.AutoAwesome, null, Modifier.size(SpacingTokens.x16), tint = ambientAccent)
                    Spacer(Modifier.width(SpacingTokens.x6))
                    Text(stringResource(R.string.quick_radio), style = MaterialTheme.typography.labelMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (!realPlayback) item {
            Filters(moods, moods[mood], icons = listOf(Icons.Default.Explore, Icons.Default.Spa,
                Icons.Default.Bolt, Icons.Default.Headphones)) { mood = moods.indexOf(it) }
        }
        val emitSingleShelf: (RemoteHomeShelf, Int?, String) -> Unit = { shelf, titleRes, shelfMode ->
            val forceWide = shelfMode == "videos"
            val isCommunity = shelfMode == "community"
            item("shelf-title-${titleRes ?: shelf.title}") {
                Column(Modifier.padding(top = SpacingTokens.x8)) {
                    if (titleRes == null && !shelf.strapline.isNullOrBlank()) {
                        Text(
                            shelf.strapline.uppercase(),
                            Modifier.padding(horizontal = SpacingTokens.x24),
                            color = NeutralMuted,
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = .8.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val resolvedTitle = if (titleRes != null) stringResource(titleRes) else shelf.title
                    MisturaSectionTitle(resolvedTitle, effectiveAmbient)
                }
            }
            if (shelf.isSongRows) {
                val shelfTracks = shelf.items.filterIsInstance<RemoteHomeItem.Song>().map { it.track }.take(4)
                items(shelfTracks, key = { "shelf-song-${shelf.title}-${it.id}" }) { track ->
                    val active = track.id == activeTrackId
                    val rowTones = if (active) activeTrackTones(Neutral, tones(track.record)) else Neutral
                    SearchTrackItem(track, active, isPlaying && active, false, rowTones, { playTrack(track) }) {
                        if (onTrackLongPress != null) {
                            TrackAction(Icons.Default.MoreVert, stringResource(R.string.options_for, track.title), rowTones.ink) {
                                onTrackLongPress(track)
                            }
                        }
                    }
                }
            } else {
                item("shelf-row-${titleRes ?: shelf.title}") {
                    val quickKeys = remember(quickGridTracks) { quickGridTracks.mapTo(mutableSetOf(), ::normalizedTrackKey) }
                    val filteredItems = remember(shelf, quickKeys, activeTheme) {
                        val cleaned = shelf.items.filterNot { item ->
                            when (item) {
                                is RemoteHomeItem.Playlist -> {
                                    val n = item.record.name.trim().lowercase()
                                    n.startsWith("mix de ") || n.startsWith("discover mix") || n.startsWith("new release mix") ||
                                        n.startsWith("my mix") || n.startsWith("meu mix") || n.startsWith("supermix")
                                }
                                is RemoteHomeItem.Song -> activeTheme.isBlank() && normalizedTrackKey(item.track) in quickKeys
                                else -> false
                            }
                        }
                        cleaned.ifEmpty { shelf.items }
                    }
                    val isVideoOnlyShelf = remember(shelf, forceWide) {
                        forceWide || shelf.title.contains("vídeo", ignoreCase = true) ||
                            shelf.title.contains("video", ignoreCase = true)
                    }
                            val (videoItems, squareItems) = remember(filteredItems, isVideoOnlyShelf) {
                                if (isVideoOnlyShelf) {
                                    filteredItems to emptyList()
                                } else {
                                    filteredItems.partition {
                                        it is RemoteHomeItem.Song && it.track.record.artworkUrl?.contains("ytimg.com") == true
                                    }
                                }
                            }
                            val renderShelfRow: @Composable (List<RemoteHomeItem>, Boolean, String) -> Unit = { rowItems, wideRow, rowTag ->
                                if (isCommunity && !wideRow) {
                                    // Bencium Impact: Curated 2-row horizontal community cards (breaks square-carousel monotony)
                                    val pairs = remember(rowItems) { rowItems.take(8).chunked(2) }
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = SpacingTokens.x24),
                                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                                    ) {
                                        itemsIndexed(pairs, key = { idx, col -> "comm-col-$idx-${col.first().id}" }) { _, pair ->
                                            Column(
                                                Modifier.width(244.dp),
                                                verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                                            ) {
                                                pair.forEach { item ->
                                                    val interaction = remember { MutableInteractionSource() }
                                                    val shape = RoundedCornerShape(SpacingTokens.x16)
                                                    val (titleText, subText, artUrl, onItemClick) = when (item) {
                                                        is RemoteHomeItem.Playlist -> listOf(
                                                            item.record.name,
                                                            item.record.artist.ifBlank { stringResource(R.string.home_module_community) },
                                                            item.record.artworkUrl,
                                                            { openYtmPlaylist(item.record) }
                                                        )
                                                        is RemoteHomeItem.Album -> listOf(
                                                            item.record.name,
                                                            item.record.artist,
                                                            item.record.artworkUrl,
                                                            { openYtmAlbum(item.record) }
                                                        )
                                                        is RemoteHomeItem.Song -> listOf(
                                                            item.track.title,
                                                            item.track.artistLabel,
                                                            item.track.record.artworkUrl,
                                                            { playTrack(item.track) }
                                                        )
                                                        is RemoteHomeItem.Artist -> listOf(
                                                            item.record.artist,
                                                            stringResource(R.string.artist),
                                                            item.record.artworkUrl,
                                                            { openYtmArtist(item.record) }
                                                        )
                                                    }
                                                    @Suppress("UNCHECKED_CAST")
                                                    val clickAction = onItemClick as () -> Unit
                                                    Row(
                                                        Modifier.fillMaxWidth()
                                                            .heightIn(min = 74.dp)
                                                            .tactilePress(interaction, .97f)
                                                            .clip(shape)
                                                            .background(Neutral.container)
                                                            .border(0.75.dp, Neutral.ink.copy(alpha = .08f), shape)
                                                            .clickable(interactionSource = interaction, indication = ripple(), onClick = clickAction)
                                                            .padding(horizontal = SpacingTokens.x8, vertical = SpacingTokens.x8),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                                                    ) {
                                                        Box(Modifier.size(58.dp).clip(RoundedCornerShape(11.dp))) {
                                                            PlaybackArtwork(ArtKey.Night, Modifier.fillMaxSize(), 11.dp, FloatingTokens.missingArtwork, artUrl as? String)
                                                        }
                                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                                                            Text(
                                                                titleText as String,
                                                                color = Neutral.ink,
                                                                style = MaterialTheme.typography.titleSmall,
                                                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                                                maxLines = 2,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                            Text(
                                                                subText as String,
                                                                color = NeutralMuted,
                                                                style = MaterialTheme.typography.bodySmall,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } else {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = SpacingTokens.x24),
                                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                                ) {
                                    itemsIndexed(rowItems, key = { _, it -> "shelf-item-${shelf.title}-$rowTag-${it.id}" }) { idx, item ->
                                        when (item) {
                                            is RemoteHomeItem.Song -> {
                                                val interaction = remember { MutableInteractionSource() }
                                                val active = item.track.id == activeTrackId
                                                val cardTones = if (active) tones(item.track.record.takeIf { it.artworkUrl != null }) else Neutral
                                                val cardWidth = if (wideRow) 244.dp else 142.dp
                                                val cardRatio = if (wideRow) 16f / 9f else 1f
                                                val cardRadius = SpacingTokens.x16
                                                Column(
                                                    Modifier.width(cardWidth).tactilePress(interaction, .96f)
                                                        .combinedClickable(
                                                            interactionSource = interaction,
                                                            indication = ripple(),
                                                            onClick = { playTrack(item.track) },
                                                            onLongClick = onTrackLongPress?.let { cb ->
                                                                {
                                                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                                    cb(item.track)
                                                                }
                                                            }
                                                        )
                                                ) {
                                                    Box(
                                                        Modifier.fillMaxWidth().aspectRatio(cardRatio)
                                                            .clip(RoundedCornerShape(cardRadius))
                                                            .border(0.75.dp, Neutral.ink.copy(alpha = .08f), RoundedCornerShape(cardRadius))
                                                    ) {
                                                        PlaybackArtwork(ArtKey.Night, Modifier.fillMaxSize(),
                                                            cardRadius, FloatingTokens.missingArtwork, item.track.record.artworkUrl)
                                                        if (wideRow) {
                                                            Box(
                                                                Modifier.align(Alignment.BottomCenter)
                                                                    .fillMaxWidth()
                                                                    .height(36.dp)
                                                                    .background(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black.copy(alpha = .45f)))
                                                            )
                                                            Box(
                                                                Modifier.align(Alignment.BottomEnd)
                                                                    .padding(SpacingTokens.x8)
                                                                    .clip(CircleShape)
                                                                    .background(Color.Black.copy(alpha = .64f))
                                                                    .padding(horizontal = 7.dp, vertical = SpacingTokens.x4)
                                                            ) {
                                                                Icon(
                                                                    Icons.Default.SmartDisplay,
                                                                    null,
                                                                    Modifier.size(SpacingTokens.x14),
                                                                    tint = Color.White.copy(alpha = .94f)
                                                                )
                                                            }
                                                        }
                                                        if (active) {
                                                            Box(
                                                                Modifier.align(Alignment.TopEnd).padding(SpacingTokens.x6)
                                                                    .clip(CircleShape)
                                                                    .background(Color.Black.copy(alpha = .62f))
                                                                    .padding(horizontal = 7.dp, vertical = 5.dp)
                                                            ) {
                                                                Equalizer(isPlaying, Color.White)
                                                            }
                                                        }
                                                    }
                                                    Text(item.track.title, Modifier.padding(top = SpacingTokens.x6),
                                                        color = if (active) cardTones.accent else Neutral.ink,
                                                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text(item.track.artistLabel.ifBlank { stringResource(R.string.unknown_artist) },
                                                        color = NeutralMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                            }
                                            is RemoteHomeItem.Album -> {
                                                val interaction = remember { MutableInteractionSource() }
                                                Column(Modifier.width(142.dp).tactilePress(interaction, .96f)) {
                                                    Box(
                                                        Modifier.fillMaxWidth().aspectRatio(1f)
                                                            .clip(RoundedCornerShape(SpacingTokens.x16))
                                                            .border(0.75.dp, Neutral.ink.copy(alpha = .08f), RoundedCornerShape(SpacingTokens.x16))
                                                    ) {
                                                        PlaybackArtwork(ArtKey.Night,
                                                            Modifier.fillMaxSize()
                                                                .clickable(interactionSource = interaction, indication = ripple()) { openYtmAlbum(item.record) },
                                                            SpacingTokens.x16, FloatingTokens.missingArtwork, item.record.artworkUrl, sharedKey = "ytm-album-${item.record.id}")
                                                    }
                                                    RecordCaption(item.record, "ytm-album/${item.record.id}", { openYtmAlbum(item.record) })
                                                }
                                            }
                                            is RemoteHomeItem.Playlist -> {
                                                val interaction = remember { MutableInteractionSource() }
                                                Column(Modifier.width(142.dp).tactilePress(interaction, .96f)) {
                                                    Box(
                                                        Modifier.fillMaxWidth().aspectRatio(1f)
                                                            .clip(RoundedCornerShape(SpacingTokens.x16))
                                                            .border(0.75.dp, Neutral.ink.copy(alpha = .08f), RoundedCornerShape(SpacingTokens.x16))
                                                    ) {
                                                        PlaybackArtwork(ArtKey.Night,
                                                            Modifier.fillMaxSize()
                                                                .clickable(interactionSource = interaction, indication = ripple()) { openYtmPlaylist(item.record) },
                                                            SpacingTokens.x16, FloatingTokens.missingArtwork, item.record.artworkUrl, sharedKey = "ytm-playlist-${item.record.id}")
                                                    }
                                                    RecordCaption(item.record, "ytm-playlist/${item.record.id}", { openYtmPlaylist(item.record) })
                                                }
                                            }
                                            is RemoteHomeItem.Artist -> {
                                                val interaction = remember { MutableInteractionSource() }
                                                Column(
                                                    Modifier.width(96.dp).tactilePress(interaction, .95f)
                                                        .clickable(interactionSource = interaction, indication = ripple()) { openYtmArtist(item.record) },
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
                                                ) {
                                                    PlaybackArtwork(ArtKey.Night, Modifier.size(88.dp).clip(CircleShape),
                                                        44.dp, FloatingTokens.missingArtwork, item.record.artworkUrl)
                                                    Text(item.record.artist, color = Neutral.ink, style = MaterialTheme.typography.bodySmall,
                                                        maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                                }
                                            }
                                        }
                                    }
                                }
                                }
                            }
                    if (squareItems.isNotEmpty() && videoItems.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x14)) {
                            renderShelfRow(squareItems, false, "sq")
                            renderShelfRow(videoItems, true, "vid")
                        }
                    } else if (videoItems.isNotEmpty()) {
                        renderShelfRow(videoItems, true, "vid")
                    } else {
                        renderShelfRow(squareItems, false, "sq")
                    }
                }
            }
        }
        val findShelf: (Set<String>, List<String>) -> RemoteHomeShelf? = { ids, keywords ->
            findHomeShelf(homeFeed.shelves, ids, keywords)
        }
        if (realPlayback && loadingTheme) {
            item("theme-loading") {
                // Reserve the final row shape (56dp portrait + two lines) instead of square cards.
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24),
                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                ) {
                    repeat(4) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                        ) {
                            ShimmerBox(Modifier.size(56.dp), shape = RoundedCornerShape(SpacingTokens.x12))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)) {
                                ShimmerBox(Modifier.fillMaxWidth(.58f).height(SpacingTokens.x16), shape = RoundedCornerShape(SpacingTokens.x8))
                                ShimmerBox(Modifier.fillMaxWidth(.36f).height(SpacingTokens.x12), shape = RoundedCornerShape(SpacingTokens.x6))
                            }
                        }
                    }
                }
            }
        } else if (realPlayback && activeTheme.isBlank()) {
            if (podcastResume != null && onResumePodcast != null && onOpenPodcastEpisode != null) {
                item("home-podcast-resume", contentType = "home-podcast-resume") {
                    val resumeTrack = remember(podcastResume) { podcastResume.toTrack() }
                    Column(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(end = SpacingTokens.x12), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                MisturaSectionTitle(stringResource(R.string.podcasts_continue), effectiveAmbient)
                            }
                            TextButton(onClick = { open("podcasts") }) {
                                Text(stringResource(R.string.see_all))
                            }
                        }
                        PodcastEditorialResumeRow(
                            track = resumeTrack,
                            progress = podcastResume,
                            onOpen = { onOpenPodcastEpisode(resumeTrack) },
                            onPlay = { onResumePodcast(resumeTrack) }
                        )
                    }
                }
            }
            visibleModules.forEach { module ->
                when (module) {
                    HomeModule.QuickGrid -> {
                        val hero = quickPlan.hero
                        if (hero != null) {
                            // One LazyColumn item: the global 16dp arrangement applies only before and
                            // after the whole module, never between its title, card and tracks.
                            item("quick-grid-module", contentType = "quick-grid-module") {
                                Column(Modifier.fillMaxWidth()) {
                                    MisturaSectionTitle(
                                        stringResource(R.string.home_quick_grid),
                                        effectiveAmbient
                                    )
                                    Spacer(Modifier.height(QuickGridTitleSpacer))
                                    key(hero.id) {
                                        QuickGridHero(
                                            track = hero,
                                            active = hero.id == activeTrackId,
                                            isPlaying = isPlaying,
                                            onPlay = { playTrack(hero) },
                                            onLongPress = onTrackLongPress?.let { cb -> { cb(hero) } },
                                            ambient = effectiveAmbient
                                        )
                                    }
                                    if (quickPlan.rows.isNotEmpty()) {
                                        Spacer(Modifier.height(QuickGridHeroToRowsGap))
                                        quickPlan.rows.forEach { track ->
                                            key(track.id) {
                                                QuickGridRow(
                                                    track = track,
                                                    active = track.id == activeTrackId,
                                                    isPlaying = isPlaying,
                                                    onPlay = { playTrack(track) },
                                                    onLongPress = onTrackLongPress?.let { cb -> { cb(track) } },
                                                    ambient = effectiveAmbient
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    HomeModule.Stations -> if (stationSeeds.isNotEmpty()) {
                        item("stations-for-you-title") { MisturaSectionTitle(stringResource(R.string.stations_for_you), effectiveAmbient) }
                        item("stations-for-you-carousel") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = SpacingTokens.x24),
                                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                            ) {
                                itemsIndexed(stationSeeds, key = { _, t -> "station-${t.id}" }) { index, seed ->
                                    val primaryArtist = seed.artists.firstOrNull()?.ifBlank { seed.artistLabel } ?: seed.artistLabel
                                    val companions = stationSeeds.filter { it.id != seed.id }
                                    val leftTrack = companions.getOrNull(index % companions.size.coerceAtLeast(1))
                                    val rightTrack = companions.getOrNull((index + 1) % companions.size.coerceAtLeast(1))
                                        ?.takeIf { it.id != leftTrack?.id }
                                    val companionNames = listOfNotNull(leftTrack, rightTrack)
                                        .map { it.artists.firstOrNull()?.ifBlank { it.artistLabel } ?: it.artistLabel }
                                        .distinct()
                                        .joinToString(", ")
                                    val subtitleText = if (companionNames.isNotBlank()) {
                                        stringResource(R.string.station_with, companionNames)
                                    } else {
                                        seed.title
                                    }
                                    val stationInteraction = remember { MutableInteractionSource() }
                                    Column(
                                        Modifier.width(128.dp)
                                            .tactilePress(stationInteraction, .96f)
                                            .clickable(interactionSource = stationInteraction, indication = ripple()) {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                val spec = StationSpec(
                                                    id = "st-$index-${seed.id.hashCode().toUInt()}",
                                                    paletteIndex = index,
                                                    artistName = primaryArtist,
                                                    subtitle = subtitleText,
                                                    seedTrack = seed,
                                                    leftArtworkUrl = leftTrack?.record?.artworkUrl,
                                                    rightArtworkUrl = rightTrack?.record?.artworkUrl
                                                )
                                                if (onOpenStation != null) onOpenStation(spec) else playTrack(seed)
                                            }
                                    ) {
                                        PlaybackArtwork(
                                            seed.artwork,
                                            Modifier.size(128.dp),
                                            SpacingTokens.x20,
                                            FloatingTokens.missingArtwork,
                                            seed.record.artworkUrl
                                        )
                                        Text(
                                            "${stringResource(R.string.radio)} $primaryArtist",
                                            color = if (seed.id == activeTrackId) effectiveAmbient else Neutral.ink,
                                            style = MaterialTheme.typography.titleSmall.copy(
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Medium
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = SpacingTokens.x10)
                                        )
                                        Text(
                                            subtitleText,
                                            color = NeutralMuted,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = SpacingTokens.x2)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    HomeModule.EditorialHero -> {
                        if (featuredHeroTrack != null) {
                            item("featured-hero-card") {
                                BitChordFeaturedHero(
                                    track = featuredHeroTrack,
                                    isActive = featuredHeroTrack.id == activeTrackId,
                                    isPlaying = isPlaying && featuredHeroTrack.id == activeTrackId,
                                    onPlay = { playTrack(featuredHeroTrack) },
                                    onLongPress = onTrackLongPress?.let { cb ->
                                        {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            cb(featuredHeroTrack)
                                        }
                                    }
                                )
                            }
                        }
                    }
                    HomeModule.Discovery -> {
                        val discoveryTracks = if (aiDiscoveryTracks.isNotEmpty()) aiDiscoveryTracks
                        else {
                            val quickKeys = quickGridTracks.mapTo(mutableSetOf()) { normalizedTrackKey(it) }
                            basedOnTracks.filter { it.record.artworkUrl != null && normalizedTrackKey(it) !in quickKeys }
                                .ifEmpty { basedOnTracks.filter { it.record.artworkUrl != null } }
                                .take(10)
                        }
                        if (discoveryTracks.isNotEmpty()) {
                            item("ai-discovery-title") { StudioSectionTitle(stringResource(R.string.ai_discovery_title), effectiveAmbient) }
                            item("ai-discovery-row") {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = SpacingTokens.x24),
                                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                                ) {
                                    items(discoveryTracks, key = { "ai-disc-${it.id}" }) { track ->
                                        val cardInteraction = remember { MutableInteractionSource() }
                                        val active = track.id == activeTrackId
                                        val cardTones = if (active) tones(track.record.takeIf { it.artworkUrl != null }) else Neutral
                                        val frameShape = RoundedCornerShape(SpacingTokens.x18)
                                        Column(
                                            Modifier.width(148.dp)
                                                .tactilePress(cardInteraction, .96f)
                                                .clip(frameShape)
                                                .background(Neutral.container)
                                                .border(0.75.dp, Neutral.ink.copy(alpha = .08f), frameShape)
                                                .combinedClickable(
                                                    interactionSource = cardInteraction,
                                                    indication = ripple(),
                                                    onClick = { playTrack(track) },
                                                    onLongClick = onTrackLongPress?.let { cb ->
                                                        {
                                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            cb(track)
                                                        }
                                                    }
                                                )
                                        ) {
                                            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                                                PlaybackArtwork(
                                                    track.artwork,
                                                    Modifier.fillMaxSize().clearAndSetSemantics {},
                                                    SpacingTokens.x0,
                                                    Neutral,
                                                    track.record.artworkUrl
                                                )
                                                if (active) {
                                                    Box(
                                                        Modifier.align(Alignment.TopEnd).padding(SpacingTokens.x8)
                                                            .clip(CircleShape)
                                                            .background(Color.Black.copy(alpha = .62f))
                                                            .padding(horizontal = 7.dp, vertical = 5.dp)
                                                    ) {
                                                        Equalizer(isPlaying, Color.White)
                                                    }
                                                }
                                            }
                                            Column(
                                                Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x10, vertical = 9.dp),
                                                verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)
                                            ) {
                                                Text(
                                                    track.title,
                                                    color = if (active) cardTones.accent else Neutral.ink,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    track.artistLabel.ifBlank { stringResource(R.string.unknown_artist) },
                                                    color = NeutralMuted,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    HomeModule.Releases -> {
                        val shelf = findShelf(HomeShelfIds.releases, listOf("lançamento", "lancamento", "release", "novedad", "nouveaut", "neuerscheinung", "uscit"))
                            ?: (homeFeed.releases + realReleases)
                                .filter { it.artworkUrl != null }
                                .distinctBy(Record::id)
                                .take(10)
                                .takeIf { it.isNotEmpty() }
                                ?.let { albums -> RemoteHomeShelf("Lançamentos", items = albums.map(RemoteHomeItem::Album)) }
                        if (shelf != null) emitSingleShelf(shelf, R.string.home_module_releases, "releases")
                    }
                    HomeModule.MusicVideos -> {
                        val shelf = findShelf(HomeShelfIds.videos, listOf("vídeo", "video", "clipe", "clip", "mv"))
                            ?: run {
                                val allShelfSongs = homeFeed.shelves.flatMap { it.items }.filterIsInstance<RemoteHomeItem.Song>().map { it.track }
                                val pool = (allShelfSongs + basedOnTracks + homeFeed.quickPicks + listenAgain)
                                    .filter { !it.isPodcast && it.record.artworkUrl != null }
                                    .distinctBy { normalizedTrackKey(it) }
                                val videoPreferred = pool.filter { it.record.artworkUrl?.contains("ytimg.com") == true }
                                val chosen = (videoPreferred.ifEmpty { pool.drop(4).ifEmpty { pool } }).take(8)
                                chosen.takeIf { it.isNotEmpty() }
                                    ?.let { tracks -> RemoteHomeShelf("Vídeos de Música", items = tracks.map(RemoteHomeItem::Song)) }
                            }
                        if (shelf != null) emitSingleShelf(shelf, R.string.home_module_music_videos, "videos")
                    }
                    HomeModule.DailyDiscover -> {
                        val shelf = findShelf(emptySet(), listOf("descoberta", "discover", "descubrimiento", "découverte", "entdeckung", "scopert", "recomendad", "para você", "para ti", "for you"))
                            ?: run {
                                val quickKeys = quickGridTracks.mapTo(mutableSetOf()) { normalizedTrackKey(it) }
                                val pool = (homeFeed.quickPicks + basedOnTracks.reversed() + favoriteTracks)
                                    .filter { !it.isPodcast && it.record.artworkUrl != null }
                                    .distinctBy { normalizedTrackKey(it) }
                                val fresh = pool.filter { normalizedTrackKey(it) !in quickKeys }.ifEmpty { pool }.take(10)
                                val mixItems = homeFeed.mixes.filter { it.artworkUrl != null }.take(4).map { RemoteHomeItem.Playlist(it, isMix = true) }
                                val items = (mixItems + fresh.map(RemoteHomeItem::Song)).distinctBy(RemoteHomeItem::id).take(10)
                                items.takeIf { it.isNotEmpty() }
                                    ?.let { RemoteHomeShelf("Descobertas diárias", items = it) }
                            }
                        if (shelf != null) emitSingleShelf(shelf, R.string.home_module_daily_discover, "default")
                    }
                    HomeModule.Community -> {
                        val shelf = findShelf(emptySet(), listOf("comunidade", "community", "comunidad", "communauté", "comunità"))
                        if (shelf != null) emitSingleShelf(shelf, R.string.home_module_community, "community")
                    }
                }
            }
        } else if (realPlayback && !loadingTheme && activeTheme.isNotBlank()) {
            homeFeed.shelves.take(3).forEach { shelf ->
                emitSingleShelf(shelf, null, "default")
            }
        }
        if (realPlayback && !loadingTheme && activeTheme.isBlank() && homeFeed.shelves.isEmpty() && basedOnArtist != null && basedOnArtist.albums.isNotEmpty()) {
            item("because-artist-title") {
                Column(Modifier.padding(top = SpacingTokens.x4)) {
                    Text(
                        stringResource(R.string.artist).uppercase(),
                        Modifier.padding(horizontal = SpacingTokens.x24),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = .8.sp
                    )
                    SectionTitle(basedOnArtist.name)
                }
            }
            item("because-artist-albums") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = SpacingTokens.x24),
                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                ) {
                    items(basedOnArtist.albums.filter { it.artworkUrl != null }.take(8), key = { "based-album-${it.id}" }) { album ->
                        val interaction = remember { MutableInteractionSource() }
                        Column(Modifier.width(146.dp).tactilePress(interaction, .96f)) {
                            PlaybackArtwork(ArtKey.Night,
                                Modifier.fillMaxWidth().aspectRatio(1f)
                                    .clickable(interactionSource = interaction, indication = ripple()) { openYtmAlbum(album) },
                                SpacingTokens.x16, FloatingTokens.missingArtwork, album.artworkUrl, sharedKey = "ytm-album-${album.id}")
                            RecordCaption(album, "ytm-album/${album.id}", { openYtmAlbum(album) })
                        }
                    }
                }
            }
        }
        val suppressFallbackShelves = realPlayback && (selectedTheme.isNotBlank() || homeFeed.shelves.isNotEmpty())
        sections.forEach { section -> when (section) {
            HomeSection.Recent -> {
        item {
            Row(Modifier.fillMaxWidth().padding(end = SpacingTokens.x12), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle(stringResource(R.string.listen_again)) }
                TextButton(onClick = { open("tab/2") }) { Text(stringResource(R.string.see_all)) }
            }
        }
        items(picks.chunked(columns), key = { row -> row.joinToString { it.id } }) { row ->
            Row(Modifier.padding(horizontal = SpacingTokens.x24), horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)) {
                row.forEach { record ->
                    Column(Modifier.weight(1f)) {
                        Box {
                            Cover(record, Modifier.fillMaxWidth().aspectRatio(1f).clearAndSetSemantics {}
                                .clickable { open("record/${record.id}") }, sharedKey = "record-${record.id}")
                            TonalPlayButton(
                                colors = tones(record),
                                onClick = { play(record) },
                                label = stringResource(R.string.play_item, record.name),
                                modifier = Modifier.align(Alignment.BottomEnd).padding(SpacingTokens.x2)
                            )
                        }
                        RecordCaption(record, "record/${record.id}", open)
                    }
                }
                if (row.size < columns) Spacer(Modifier.weight((columns - row.size).toFloat()))
            }
        }
            }
            HomeSection.Releases -> if (!suppressFallbackShelves) {
        item {
            Row(Modifier.fillMaxWidth().padding(end = SpacingTokens.x12), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    SectionTitle(when {
                        !pilot -> stringResource(R.string.trending_releases)
                        marketLabel == null -> stringResource(R.string.home_new_releases)
                        else -> stringResource(R.string.home_market_releases, marketLabel)
                    })
                }
                TextButton(onClick = { open("tab/1") }) { Text(stringResource(R.string.explore)) }
            }
        }
        val innerTubeReleases = if (realPlayback) homeFeed.releases else emptyList()
        if (pilot && innerTubeReleases.isEmpty() && realReleases.isEmpty()) item {
            when (trending) {
                null -> LazyRow(
                    contentPadding = PaddingValues(horizontal = SpacingTokens.x24),
                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                ) {
                    items(3) {
                        Column(Modifier.width(140.dp), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)) {
                            ShimmerBox(Modifier.fillMaxWidth().aspectRatio(1f))
                            ShimmerBox(Modifier.fillMaxWidth(.78f).height(SpacingTokens.x14), shape = RoundedCornerShape(SpacingTokens.x4))
                            ShimmerBox(Modifier.fillMaxWidth(.52f).height(SpacingTokens.x12), shape = RoundedCornerShape(SpacingTokens.x4))
                        }
                    }
                }
                // Empty here can come from a request that failed without saying so; the error case
                // already offers a retry, so this one must not be a dead end either.
                CatalogResult.Empty -> ContentNotice(
                    stringResource(R.string.no_results),
                    stringResource(R.string.catalog_notice_search_retry),
                    retryTrending
                )
                is CatalogResult.Success -> SourceNote(stringResource(R.string.no_results))
                CatalogResult.NotConfigured -> SourceNote(stringResource(R.string.state_unavailable))
                else -> ContentNotice(
                    stringResource(R.string.state_unavailable),
                    stringResource(if (trending == CatalogResult.Offline) R.string.home_releases_offline else R.string.home_releases_error),
                    retryTrending
                )
            }
        } else {
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = SpacingTokens.x24), horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)) {
                    if (innerTubeReleases.isNotEmpty()) itemsIndexed(innerTubeReleases, key = { _, it -> "ytm-release-${it.id}" }) { idx, record ->
                        val cardInteraction = remember { MutableInteractionSource() }
                        Column(Modifier.width(146.dp).tactilePress(cardInteraction, .96f)) {
                            Box {
                                val artwork = Modifier.fillMaxWidth().aspectRatio(1f)
                                    .clearAndSetSemantics {}
                                    .clickable(interactionSource = cardInteraction, indication = ripple()) { openYtmAlbum(record) }
                                PlaybackArtwork(ArtKey.Night, artwork, SpacingTokens.x16, FloatingTokens.missingArtwork, record.artworkUrl, sharedKey = "ytm-album-${record.id}")
                                if (idx == 0) {
                                    Text(
                                        stringResource(R.string.badge_new),
                                        Modifier.align(Alignment.TopStart).padding(SpacingTokens.x8)
                                            .clip(CircleShape)
                                            .background(LocalScreenAccent.current)
                                            .padding(horizontal = SpacingTokens.x8, vertical = SpacingTokens.x2),
                                        color = readableOn(LocalScreenAccent.current),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                            RecordCaption(record, "ytm-album/${record.id}", { openYtmAlbum(record) })
                        }
                    } else if (pilot) items(realReleases, key = { "mb-release-${it.id}" }) { record ->
                        val route = "mb-record/${record.id}"
                        Column(Modifier.width(136.dp)) {
                            val artwork = Modifier.fillMaxWidth().aspectRatio(1f)
                                .clearAndSetSemantics {}.clickable { openRemoteRecord(record) }
                            if (record.artworkUrl == null) PlaybackArtwork(null, artwork, SpacingTokens.x14, FloatingTokens.missingArtwork)
                            else Cover(record, artwork, sharedKey = "mb-record-${record.id}")
                            RecordCaption(record, route, { openRemoteRecord(record) })
                        }
                    } else items(records.reversed().take(3), key = { "release-${it.id}" }) { record ->
                        Column(Modifier.width(126.dp)) {
                            val artwork = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(SpacingTokens.x14))
                                .clearAndSetSemantics {}.clickable { open("record/${record.id}") }
                            Cover(record, artwork)
                            RecordCaption(record, "record/${record.id}", open)
                        }
                    }
                }
            }
        }
            }
            HomeSection.Mixes -> if (!realPlayback) {
        item { SectionTitle(stringResource(R.string.mixes_for_you)) }
        item {
            Row(
                Modifier.padding(horizontal = SpacingTokens.x24).fillMaxWidth().clip(RoundedCornerShape(SpacingTokens.x18))
                    .background(Neutral.container).clickable { open("record/mostarda") }.padding(SpacingTokens.x10),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
            ) {
                Image(painterResource(R.drawable.destaque_foco), null,
                    Modifier.size(68.dp).clip(RoundedCornerShape(SpacingTokens.x12)), contentScale = ContentScale.Crop)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.mix_mostarda_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.editorial_mix, stringResource(R.string.mix_mpb_soul)), color = NeutralMuted, style = MaterialTheme.typography.bodySmall)
                }
                TonalPlayButton(tones(catalog.records[1]), { play(catalog.records[1]) },
                    stringResource(R.string.play_item, stringResource(R.string.mix_mostarda_title)))
            }
        }
            } else if (!suppressFallbackShelves && homeFeed.mixes.isNotEmpty()) {
        item { SectionTitle(stringResource(R.string.mixes_for_you)) }
        items(homeFeed.mixes.take(4), key = { "ytm-mix-${it.id}" }) { mix ->
            val mixInteraction = remember { MutableInteractionSource() }
            val mixTones = tones(mix.takeIf { it.artworkUrl != null })
            Row(
                Modifier.padding(horizontal = SpacingTokens.x24).fillMaxWidth()
                    .tactilePress(mixInteraction, .975f)
                    .clip(RoundedCornerShape(SpacingTokens.x18))
                    .background(Neutral.container)
                    .clickable(interactionSource = mixInteraction, indication = ripple()) { openYtmPlaylist(mix) }
                    .padding(SpacingTokens.x10),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
            ) {
                PlaybackArtwork(ArtKey.Night, Modifier.size(60.dp), SpacingTokens.x12, mixTones, mix.artworkUrl, sharedKey = "ytm-playlist-${mix.id}")
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                    Text(mix.name, color = Neutral.ink, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (mix.artist.isNotBlank()) {
                        Text(mix.artist, color = NeutralMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                TonalPlayButton(mixTones, { playYtmPlaylist(mix) }, stringResource(R.string.play_item, mix.name))
            }
        }
            }
            HomeSection.Artists -> if (!realPlayback && records.any { it.id == "acustico" }) {
                item { SectionTitle(stringResource(R.string.artists)) }
                item { RecordRow(catalog.records[2], "artist/acustico", open,
                    stringResource(R.string.artist_with, "Folk"), catalog.records[2].artist) }
            } else if (realPlayback && !suppressFallbackShelves && homeFeed.artists.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.artists)) }
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = SpacingTokens.x24),
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
                    ) {
                        items(homeFeed.artists, key = { "home-artist-${it.id}" }) { artist ->
                            val artInteraction = remember { MutableInteractionSource() }
                            Column(
                                Modifier.width(92.dp)
                                    .tactilePress(artInteraction, .95f)
                                    .clickable(interactionSource = artInteraction, indication = ripple()) { openYtmArtist(artist) },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
                            ) {
                                PlaybackArtwork(ArtKey.Night, Modifier.size(84.dp).clip(CircleShape), 42.dp, FloatingTokens.missingArtwork, artist.artworkUrl)
                                Text(
                                    artist.artist,
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }
            HomeSection.Tracks -> if (!realPlayback) {
                item("tracks-title") {
                    SectionTitle(stringResource(R.string.track_recommendations))
                }
                if (listenAgain.isEmpty()) item {
                    ContentNotice(stringResource(R.string.no_recommendations), stringResource(R.string.no_recommendations_hint))
                }
                items(listenAgain, key = { "home-${it.id}" }) { track ->
                    SearchTrackItem(track, false, false, false, Neutral, { playTrack(track) }) {}
                }
            }
            HomeSection.ForYou -> if (artistNews.isNotEmpty() || rhythmTracks.isNotEmpty()) {
                item {
                    Row(Modifier.fillMaxWidth().padding(end = SpacingTokens.x12), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { SectionTitle(stringResource(R.string.home_for_you)) }
                        TextButton(onClick = { open("settings") }) {
                            Text(stringResource(R.string.home_rhythms_setting), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (artistNews.isNotEmpty()) item {
                    LazyRow(contentPadding = PaddingValues(horizontal = SpacingTokens.x24), horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)) {
                        items(artistNews.distinctBy(Record::id), key = Record::id) { record ->
                            Column(Modifier.width(126.dp)) {
                                val route = "mb-record/${record.id}"
                                PlaybackArtwork(record.art.takeIf { record.artworkUrl != null },
                                    Modifier.fillMaxWidth().aspectRatio(1f).clearAndSetSemantics {}.clickable { openRemoteRecord(record) },
                                    SpacingTokens.x14, FloatingTokens.missingArtwork, record.artworkUrl)
                                RecordCaption(record, route, { openRemoteRecord(record) })
                            }
                        }
                    }
                }
                items(rhythmTracks, key = { "home-rhythm-${it.id}" }) { track ->
                    SearchTrackItem(track, false, false, false, Neutral, { playTrack(track) }) {}
                }
            }
            HomeSection.Genres -> item {
                SectionTitle(stringResource(R.string.genres_moods))
                Filters(records.map { it.genre }.distinct(), "", onChange = { genre ->
                    records.firstOrNull { it.genre == genre }?.let { open("record/${it.id}") }
                })
            }
        } }
        if (realPlayback && activeTheme.isBlank() && !loadingTheme) {
            item("home-customize-button") {
                Box(
                    Modifier.fillMaxWidth().padding(top = SpacingTokens.x6, bottom = SpacingTokens.x4),
                    contentAlignment = Alignment.Center
                ) {
                    val customInteraction = remember { MutableInteractionSource() }
                    Row(
                        Modifier.heightIn(min = 42.dp)
                            .tactilePress(customInteraction, .96f)
                            .clip(CircleShape)
                            .background(Neutral.container)
                            .border(0.75.dp, Neutral.ink.copy(alpha = .10f), CircleShape)
                            .clickable(interactionSource = customInteraction, indication = ripple()) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                showCustomizeHome = true
                            }
                            .padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x10),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                    ) {
                        Icon(Icons.Default.Tune, null, Modifier.size(SpacingTokens.x16), tint = NeutralMuted)
                        Text(
                            stringResource(R.string.home_customize),
                            color = Neutral.ink,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
        }
    }
    val statusBarScrimAlpha by animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        animationSpec = if (MotionSystem.reducedMotion()) snap() else tween(MotionSystem.state),
        label = "home-status-scrim"
    )
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxWidth().height(edge.top + 260.dp).background(
                Brush.verticalGradient(
                    0f to effectiveAmbient.copy(alpha = .18f),
                    .52f to effectiveAmbient.copy(alpha = .05f),
                    1f to Color.Transparent
                )
            )
        )
        if (realPlayback && onRefresh != null) {
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onRefresh()
                },
                modifier = Modifier.fillMaxSize()
            ) {
                feedBody()
            }
        } else {
            feedBody()
        }
        if (edge.top > SpacingTokens.x0) {
            Box(
                Modifier.align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(edge.top + 22.dp)
                    .graphicsLayer { alpha = statusBarScrimAlpha }
                    .background(
                        Brush.verticalGradient(
                            0f to Neutral.surface.copy(alpha = .94f),
                            .72f to Neutral.surface.copy(alpha = .70f),
                            1f to Color.Transparent
                        )
                    )
            )
        }
        if (showCustomizeHome) {
            HomeCustomizeSheet(
                order = homeModuleOrder,
                hidden = hiddenHomeModules,
                onMove = onMoveHomeModule,
                onToggle = onToggleHomeModule,
                onReset = onResetHomeLayout,
                onDismiss = { showCustomizeHome = false }
            )
        }
    }
}

@Composable
internal fun StudioSectionTitle(
    title: String,
    accent: Color = LocalScreenAccent.current,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
    ) {
        Text(
            title,
            Modifier.weight(1f).semantics { heading() },
            color = Neutral.ink,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        trailing?.invoke()
    }
}

private fun normalizedTrackKey(track: Track): String = DiversityEngine.canonicalTrackKey(track)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BitChordFeaturedHero(
    track: Track,
    isActive: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onLongPress: (() -> Unit)?
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val heroTones = tones(track.record.takeIf { it.artworkUrl != null }, Neutral)
    val shape = RoundedCornerShape(SpacingTokens.x24)
    Box(
        Modifier.fillMaxWidth()
            .padding(start = SpacingTokens.x16, end = SpacingTokens.x16, top = SpacingTokens.x8)
            .height(204.dp)
            .tactilePress(interaction, .98f)
            .clip(shape)
            .background(Neutral.container)
            .border(0.8.dp, Neutral.ink.copy(alpha = .10f), shape)
            .combinedClickable(
                interactionSource = interaction,
                indication = ripple(),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onPlay()
                },
                onLongClick = onLongPress
            )
    ) {
        PlaybackArtwork(
            track.artwork,
            Modifier.fillMaxSize().clearAndSetSemantics {},
            SpacingTokens.x0,
            FloatingTokens.missingArtwork,
            track.record.artworkUrl
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = .16f),
                    .45f to Color.Black.copy(alpha = .34f),
                    1f to Color.Black.copy(alpha = .86f)
                )
            )
        )
        Box(
            Modifier.align(Alignment.TopStart)
                .padding(SpacingTokens.x14)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = .48f))
                .border(0.75.dp, Color.White.copy(alpha = .16f), CircleShape)
                .padding(horizontal = SpacingTokens.x10, vertical = SpacingTokens.x4)
        ) {
            Text(
                stringResource(R.string.home_featured_eyebrow).uppercase(),
                color = Color.White.copy(alpha = .94f),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                fontSize = 11.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                letterSpacing = 1.1.sp
            )
        }
        Row(
            Modifier.align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(SpacingTokens.x16),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                Text(
                    track.title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    track.artistLabel.ifBlank { stringResource(R.string.unknown_artist) },
                    color = Color.White.copy(alpha = .78f),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                Modifier.size(SpacingTokens.x48)
                    .clip(CircleShape)
                    .background(Color.White)
                    .clickable(onClickLabel = stringResource(R.string.play)) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onPlay()
                    },
                contentAlignment = Alignment.Center
            ) {
                if (isActive && isPlaying) {
                    Equalizer(true, Color.Black)
                } else {
                    Icon(Icons.Default.PlayArrow, stringResource(R.string.play), Modifier.size(26.dp), Color.Black)
                }
            }
        }
    }
}

@Composable
private fun QuickGridHero(
    track: Track,
    active: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onLongPress: (() -> Unit)?,
    ambient: Color
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val tone = tones(track.record, Neutral)
    val fontScale = LocalDensity.current.fontScale
    val compact = isCompactPhoneWidth(windowWidthDp())
    val coverSize = minOf(if (compact) QuickGridCompactHeroArtSize else QuickGridHeroArtSize, SpacingTokens.x48)
    val shape = RoundedCornerShape(SpacingTokens.x20)
    Box(
        Modifier.fillMaxWidth().padding(
            start = QuickGridBackgroundStartInset,
            end = QuickGridBackgroundEndInset
        )
    ) {
        val playInteraction = remember { MutableInteractionSource() }
        val playLabel = stringResource(R.string.play_item, track.title)
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = QuickGridHeroMinHeight)
                .clip(shape)
                .background(tone.accentSoft)
                .border(1.dp, tone.accent.copy(alpha = .20f), shape)
                .tactilePress(interaction, .98f)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = ripple(),
                    onClick = onPlay,
                    onLongClick = onLongPress?.let { cb ->
                        {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            cb()
                        }
                    }
                )
                .padding(
                    start = QuickGridHeroContentStartInset,
                    end = QuickGridHeroContentEndInset + SpacingTokens.x12,
                    top = QuickGridHeroVerticalPadding,
                    bottom = QuickGridHeroVerticalPadding
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
        ) {
            PlaybackArtwork(
                track.artwork,
                Modifier.size(coverSize),
                SpacingTokens.x10,
                tone,
                track.record.artworkUrl,
                decodePx = 144
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                Text(
                    track.title,
                    color = tone.ink,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = 18.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    maxLines = titleLinesForFontScale(fontScale, baseLines = 2),
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    quickArtistSubtitle(track, active, isPlaying),
                    color = tone.inkSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                Modifier.size(SpacingTokens.x48)
                    .tactilePress(playInteraction, .92f)
                    .clip(CircleShape)
                    .background(tone.accent)
                    .clickable(interactionSource = playInteraction, indication = ripple(), role = androidx.compose.ui.semantics.Role.Button) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onPlay()
                    }
                    .semantics { contentDescription = playLabel },
                contentAlignment = Alignment.Center
            ) {
                if (active && isPlaying) Equalizer(true, tone.onAccent)
                else Icon(Icons.Default.PlayArrow, null, Modifier.size(SpacingTokens.x24), tint = tone.onAccent)
            }
        }
    }
}

@Composable
private fun QuickGridRow(
    track: Track,
    active: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onLongPress: (() -> Unit)?,
    ambient: Color
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val fontScale = LocalDensity.current.fontScale
    val activeColor = readableAccentText(ambient, Neutral.surface)
    Row(
        Modifier.fillMaxWidth()
            .padding(start = QuickGridRowStartInset, end = QuickGridRowEndInset)
            .heightIn(min = QuickGridRowMinHeight)
            .tactilePress(interaction, .98f)
            .combinedClickable(
                interactionSource = interaction,
                indication = ripple(),
                onClick = onPlay,
                onLongClick = onLongPress?.let { cb ->
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        cb()
                    }
                }
            )
            .padding(top = QuickGridRowVerticalPadding, bottom = QuickGridRowVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        PlaybackArtwork(track.artwork, Modifier.size(QuickGridRowArtSize), SpacingTokens.x10, FloatingTokens.missingArtwork, track.record.artworkUrl)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
            Text(
                track.title,
                color = if (active) activeColor else Neutral.ink,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 15.5.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = titleLinesForFontScale(fontScale),
                overflow = TextOverflow.Ellipsis
            )
            Text(
                quickArtistSubtitle(track, active, isPlaying),
                color = NeutralMuted,
                style = WaveBodyCompact,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (onLongPress != null) {
            TrackAction(
                Icons.Default.MoreVert,
                stringResource(R.string.options_for, track.title),
                NeutralMuted,
                onLongPress
            )
        }
    }
}

@Composable
private fun quickArtistSubtitle(track: Track, active: Boolean, isPlaying: Boolean): String =
    if (active && isPlaying) {
        "${displayArtist(track)} · ${stringResource(R.string.now_playing).lowercase()}"
    } else {
        displayArtist(track)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeCustomizeSheet(
    order: List<HomeModule>,
    hidden: Set<HomeModule>,
    onMove: (HomeModule, Int) -> Unit,
    onToggle: (HomeModule) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = RadiusTokens.sheet, topEnd = RadiusTokens.sheet),
        containerColor = Neutral.container,
        contentColor = Neutral.ink
    ) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = SpacingTokens.x20)
                .padding(bottom = SpacingTokens.x24),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.home_customize),
                        style = MaterialTheme.typography.titleLarge,
                        color = Neutral.ink
                    )
                    Text(
                        stringResource(R.string.home_customize_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = NeutralMuted
                    )
                }
                TextButton(onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onReset()
                }) {
                    Text(stringResource(R.string.home_customize_reset))
                }
            }
            Spacer(Modifier.height(SpacingTokens.x2))
            order.forEachIndexed { index, module ->
                val visible = module !in hidden
                val labelRes = when (module) {
                    HomeModule.QuickGrid -> R.string.home_module_quick_grid
                    HomeModule.Stations -> R.string.home_module_stations
                    HomeModule.EditorialHero -> R.string.home_module_editorial_hero
                    HomeModule.Releases -> R.string.home_module_releases
                    HomeModule.Discovery -> R.string.home_module_discovery
                    HomeModule.MusicVideos -> R.string.home_module_music_videos
                    HomeModule.DailyDiscover -> R.string.home_module_daily_discover
                    HomeModule.Community -> R.string.home_module_community
                }
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(SpacingTokens.x14))
                        .background(Neutral.container)
                        .padding(start = SpacingTokens.x14, end = SpacingTokens.x10, top = SpacingTokens.x6, bottom = SpacingTokens.x6),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x4)
                ) {
                    Text(
                        stringResource(labelRes),
                        Modifier.weight(1f),
                        color = if (visible) Neutral.ink else NeutralMuted,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    IconButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onMove(module, -1)
                        },
                        enabled = index > 0
                    ) {
                        Icon(
                            Icons.Default.KeyboardArrowUp,
                            stringResource(R.string.move_up),
                            tint = if (index > 0) Neutral.ink else NeutralMuted.copy(alpha = .35f)
                        )
                    }
                    IconButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onMove(module, 1)
                        },
                        enabled = index < order.lastIndex
                    ) {
                        Icon(
                            Icons.Default.KeyboardArrowDown,
                            stringResource(R.string.move_down),
                            tint = if (index < order.lastIndex) Neutral.ink else NeutralMuted.copy(alpha = .35f)
                        )
                    }
                    Switch(
                        checked = visible,
                        onCheckedChange = {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onToggle(module)
                        }
                    )
                }
            }
        }
    }
}

internal data class StationPalette(val bgTop: Color, val bgBottom: Color, val accent: Color)

internal val STATION_PALETTES_DARK = listOf(
    StationPalette(Color(0xFF1F6E5A), Color(0xFF0E2B25), Color(0xFF6CE5B1)),
    StationPalette(Color(0xFF8C3636), Color(0xFF2D1214), Color(0xFFFF9485)),
    StationPalette(Color(0xFF244B8A), Color(0xFF101C36), Color(0xFF8AB8FF)),
    StationPalette(Color(0xFF7D531B), Color(0xFF2B1C0B), Color(0xFFF6C36B)),
    StationPalette(Color(0xFF563487), Color(0xFF1C1130), Color(0xFFC5A3FF)),
    StationPalette(Color(0xFF7C295A), Color(0xFF2B0F22), Color(0xFFFF8EC7))
)

internal val STATION_PALETTES_LIGHT = listOf(
    StationPalette(Color(0xFF1B6B56), Color(0xFF103F33), Color(0xFF7DF0BE)),
    StationPalette(Color(0xFFA64040), Color(0xFF5A1D20), Color(0xFFFFA799)),
    StationPalette(Color(0xFF2C5AA3), Color(0xFF18315C), Color(0xFF9AC2FF)),
    StationPalette(Color(0xFF966422), Color(0xFF52340F), Color(0xFFFFD180)),
    StationPalette(Color(0xFF673FA0), Color(0xFF371F5C), Color(0xFFD2B5FF)),
    StationPalette(Color(0xFF94336C), Color(0xFF52193B), Color(0xFFFFA3D2))
)

@Composable
internal fun StationHeroArtwork(
    palette: StationPalette,
    artistName: String,
    centerArtworkUrl: String?,
    leftArtworkUrl: String?,
    rightArtworkUrl: String?,
    modifier: Modifier,
    cornerRadius: Dp
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier
            .clip(shape)
            .background(Brush.verticalGradient(listOf(palette.bgTop, palette.bgBottom)))
            .border(0.75.dp, Color.White.copy(alpha = .12f), shape)
    ) {
        Row(
            Modifier.align(Alignment.TopStart).padding(start = SpacingTokens.x14, top = SpacingTokens.x12),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(Icons.Default.GraphicEq, null, Modifier.size(SpacingTokens.x14), palette.accent)
            Text(
                stringResource(R.string.station_badge),
                color = Color.White.copy(alpha = .92f),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                fontSize = 11.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                letterSpacing = 1.sp
            )
        }
        Box(Modifier.align(Alignment.Center).offset(y = (-2).dp), contentAlignment = Alignment.Center) {
            if (leftArtworkUrl != null) {
                Box(
                    Modifier.offset(x = (-42).dp).size(58.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, palette.bgBottom.copy(alpha = .7f), CircleShape)
                ) {
                    PlaybackArtwork(ArtKey.Night, Modifier.fillMaxSize(), 29.dp, FloatingTokens.missingArtwork, leftArtworkUrl)
                }
            }
            if (rightArtworkUrl != null) {
                Box(
                    Modifier.offset(x = 42.dp).size(58.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, palette.bgBottom.copy(alpha = .7f), CircleShape)
                ) {
                    PlaybackArtwork(ArtKey.Night, Modifier.fillMaxSize(), 29.dp, FloatingTokens.missingArtwork, rightArtworkUrl)
                }
            }
            Box(
                Modifier.size(88.dp)
                    .clip(CircleShape)
                    .border(2.5.dp, palette.bgTop, CircleShape)
            ) {
                PlaybackArtwork(ArtKey.Night, Modifier.fillMaxSize(), 44.dp, FloatingTokens.missingArtwork, centerArtworkUrl)
            }
        }
        Text(
            artistName,
            Modifier.align(Alignment.BottomStart).padding(start = SpacingTokens.x14, end = SpacingTokens.x14, bottom = SpacingTokens.x14),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Box(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(5.dp)
                .background(palette.accent)
        )
    }
}
