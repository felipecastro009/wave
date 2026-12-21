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
            contentPadding = edge.padding(top = edge.top + 8.dp, bottom = edge.bottom + 24.dp),
            verticalArrangement = Arrangement.spacedBy(if (realPlayback) 16.dp else 10.dp)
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
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val tuneInteraction = remember { MutableInteractionSource() }
                    Box(
                        Modifier.size(48.dp)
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
                            Modifier.size(40.dp).clip(CircleShape)
                                .background(Neutral.surfaceLow)
                                .border(1.dp, Neutral.borderSubtle, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Tune, null, Modifier.size(20.dp), tint = Neutral.ink)
                        }
                    }
                    val avatarUrl = accountProfile?.avatarUrl?.takeIf { signedIn == true && it.startsWith("https://") }
                    if (avatarUrl != null) {
                        val avatarInteraction = remember { MutableInteractionSource() }
                        Box(
                            Modifier.size(48.dp)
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
                                Modifier.size(40.dp)
                                    .clip(CircleShape)
                                    .border(1.dp, Neutral.ink.copy(alpha = .12f), CircleShape)
                            ) {
                                PlaybackArtwork(ArtKey.Night, Modifier.fillMaxSize(), 20.dp, FloatingTokens.missingArtwork, avatarUrl)
                            }
                        }
                    } else {
                        // Settings, account, sync and sign-in all live inside Settings. Never turn the
                        // header entry into a login wall when the user chose to stay signed out.
                        Glyph(
                            if (signedIn == true) Icons.Default.AccountCircle else Icons.Default.Settings,
                            stringResource(if (signedIn == true) R.string.ytm_account else R.string.settings),
                            Neutral.ink
                        ) { open("settings") }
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
                        contentPadding = PaddingValues(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.home_overline), color = ambientAccent,
                        style = MaterialTheme.typography.labelMedium, letterSpacing = 1.sp)
                    Text(stringResource(R.string.greeting), style = MaterialTheme.typography.headlineLarge)
                }
                FilledTonalButton(
                    onClick = { picks.randomOrNull()?.let(play) },
                    modifier = Modifier.heightIn(min = 48.dp).tactilePress(radioInteraction, .95f),
                    interactionSource = radioInteraction,
                    enabled = picks.isNotEmpty(),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Neutral.container,
                        contentColor = Neutral.ink
                    ),
                    border = BorderStroke(1.dp, Neutral.ink.copy(alpha = .08f)),
                    contentPadding = PaddingValues(horizontal = 24.dp)
                ) {
                    Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp), tint = ambientAccent)
                    Spacer(Modifier.width(6.dp))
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
                Column(Modifier.padding(top = 8.dp)) {
                    if (titleRes == null && !shelf.strapline.isNullOrBlank()) {
                        Text(
                            shelf.strapline.uppercase(),
                            Modifier.padding(horizontal = 24.dp),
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
                                        contentPadding = PaddingValues(horizontal = 24.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        itemsIndexed(pairs, key = { idx, col -> "comm-col-$idx-${col.first().id}" }) { _, pair ->
                                            Column(
                                                Modifier.width(244.dp),
                                                verticalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                pair.forEach { item ->
                                                    val interaction = remember { MutableInteractionSource() }
                                                    val shape = RoundedCornerShape(16.dp)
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
                                                            .padding(horizontal = 8.dp, vertical = 8.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                    ) {
                                                        Box(Modifier.size(58.dp).clip(RoundedCornerShape(11.dp))) {
                                                            PlaybackArtwork(ArtKey.Night, Modifier.fillMaxSize(), 11.dp, FloatingTokens.missingArtwork, artUrl as? String)
                                                        }
                                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                                    contentPadding = PaddingValues(horizontal = 24.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    itemsIndexed(rowItems, key = { _, it -> "shelf-item-${shelf.title}-$rowTag-${it.id}" }) { idx, item ->
                                        when (item) {
                                            is RemoteHomeItem.Song -> {
                                                val interaction = remember { MutableInteractionSource() }
                                                val active = item.track.id == activeTrackId
                                                val cardTones = if (active) tones(item.track.record.takeIf { it.artworkUrl != null }) else Neutral
                                                val cardWidth = if (wideRow) 244.dp else 142.dp
                                                val cardRatio = if (wideRow) 16f / 9f else 1f
                                                val cardRadius = 16.dp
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
                                                                    .padding(8.dp)
                                                                    .clip(CircleShape)
                                                                    .background(Color.Black.copy(alpha = .64f))
                                                                    .padding(horizontal = 7.dp, vertical = 4.dp)
                                                            ) {
                                                                Icon(
                                                                    Icons.Default.SmartDisplay,
                                                                    null,
                                                                    Modifier.size(14.dp),
                                                                    tint = Color.White.copy(alpha = .94f)
                                                                )
                                                            }
                                                        }
                                                        if (active) {
                                                            Box(
                                                                Modifier.align(Alignment.TopEnd).padding(6.dp)
                                                                    .clip(CircleShape)
                                                                    .background(Color.Black.copy(alpha = .62f))
                                                                    .padding(horizontal = 7.dp, vertical = 5.dp)
                                                            ) {
                                                                Equalizer(isPlaying, Color.White)
                                                            }
                                                        }
                                                    }
                                                    Text(item.track.title, Modifier.padding(top = 6.dp),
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
                                                            .clip(RoundedCornerShape(16.dp))
                                                            .border(0.75.dp, Neutral.ink.copy(alpha = .08f), RoundedCornerShape(16.dp))
                                                    ) {
                                                        PlaybackArtwork(ArtKey.Night,
                                                            Modifier.fillMaxSize()
                                                                .clickable(interactionSource = interaction, indication = ripple()) { openYtmAlbum(item.record) },
                                                            16.dp, FloatingTokens.missingArtwork, item.record.artworkUrl, sharedKey = "ytm-album-${item.record.id}")
                                                    }
                                                    RecordCaption(item.record, "ytm-album/${item.record.id}", { openYtmAlbum(item.record) })
                                                }
                                            }
                                            is RemoteHomeItem.Playlist -> {
                                                val interaction = remember { MutableInteractionSource() }
                                                Column(Modifier.width(142.dp).tactilePress(interaction, .96f)) {
                                                    Box(
                                                        Modifier.fillMaxWidth().aspectRatio(1f)
                                                            .clip(RoundedCornerShape(16.dp))
                                                            .border(0.75.dp, Neutral.ink.copy(alpha = .08f), RoundedCornerShape(16.dp))
                                                    ) {
                                                        PlaybackArtwork(ArtKey.Night,
                                                            Modifier.fillMaxSize()
                                                                .clickable(interactionSource = interaction, indication = ripple()) { openYtmPlaylist(item.record) },
                                                            16.dp, FloatingTokens.missingArtwork, item.record.artworkUrl, sharedKey = "ytm-playlist-${item.record.id}")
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
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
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
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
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
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    repeat(4) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            ShimmerBox(Modifier.size(56.dp), shape = RoundedCornerShape(12.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                ShimmerBox(Modifier.fillMaxWidth(.58f).height(16.dp), shape = RoundedCornerShape(8.dp))
                                ShimmerBox(Modifier.fillMaxWidth(.36f).height(12.dp), shape = RoundedCornerShape(6.dp))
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
                        Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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
                                contentPadding = PaddingValues(horizontal = 24.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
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
                                            20.dp,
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
                                            modifier = Modifier.padding(top = 10.dp)
                                        )
                                        Text(
                                            subtitleText,
                                            color = NeutralMuted,
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 2.dp)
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
                                    contentPadding = PaddingValues(horizontal = 24.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    items(discoveryTracks, key = { "ai-disc-${it.id}" }) { track ->
                                        val cardInteraction = remember { MutableInteractionSource() }
                                        val active = track.id == activeTrackId
                                        val cardTones = if (active) tones(track.record.takeIf { it.artworkUrl != null }) else Neutral
                                        val frameShape = RoundedCornerShape(18.dp)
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
                                                    0.dp,
                                                    Neutral,
                                                    track.record.artworkUrl
                                                )
                                                if (active) {
                                                    Box(
                                                        Modifier.align(Alignment.TopEnd).padding(8.dp)
                                                            .clip(CircleShape)
                                                            .background(Color.Black.copy(alpha = .62f))
                                                            .padding(horizontal = 7.dp, vertical = 5.dp)
                                                    ) {
                                                        Equalizer(isPlaying, Color.White)
                                                    }
                                                }
                                            }
                                            Column(
                                                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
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
                Column(Modifier.padding(top = 4.dp)) {
                    Text(
                        stringResource(R.string.artist).uppercase(),
                        Modifier.padding(horizontal = 24.dp),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = .8.sp
                    )
                    SectionTitle(basedOnArtist.name)
                }
            }
            item("because-artist-albums") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(basedOnArtist.albums.filter { it.artworkUrl != null }.take(8), key = { "based-album-${it.id}" }) { album ->
                        val interaction = remember { MutableInteractionSource() }
                        Column(Modifier.width(146.dp).tactilePress(interaction, .96f)) {
                            PlaybackArtwork(ArtKey.Night,
                                Modifier.fillMaxWidth().aspectRatio(1f)
                                    .clickable(interactionSource = interaction, indication = ripple()) { openYtmAlbum(album) },
                                16.dp, FloatingTokens.missingArtwork, album.artworkUrl, sharedKey = "ytm-album-${album.id}")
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
            Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle(stringResource(R.string.listen_again)) }
                TextButton(onClick = { open("tab/2") }) { Text(stringResource(R.string.see_all)) }
            }
        }
        items(picks.chunked(columns), key = { row -> row.joinToString { it.id } }) { row ->
            Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { record ->
                    Column(Modifier.weight(1f)) {
                        Box {
                            Cover(record, Modifier.fillMaxWidth().aspectRatio(1f).clearAndSetSemantics {}
                                .clickable { open("record/${record.id}") }, sharedKey = "record-${record.id}")
                            TonalPlayButton(
                                colors = tones(record),
                                onClick = { play(record) },
                                label = stringResource(R.string.play_item, record.name),
                                modifier = Modifier.align(Alignment.BottomEnd).padding(2.dp)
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
            Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(3) {
                        Column(Modifier.width(140.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ShimmerBox(Modifier.fillMaxWidth().aspectRatio(1f))
                            ShimmerBox(Modifier.fillMaxWidth(.78f).height(14.dp), shape = RoundedCornerShape(4.dp))
                            ShimmerBox(Modifier.fillMaxWidth(.52f).height(12.dp), shape = RoundedCornerShape(4.dp))
                        }
                    }
                }
                CatalogResult.Empty, is CatalogResult.Success -> SourceNote(stringResource(R.string.no_results))
                CatalogResult.NotConfigured -> SourceNote(stringResource(R.string.state_unavailable))
                else -> ContentNotice(
                    stringResource(R.string.state_unavailable),
                    stringResource(if (trending == CatalogResult.Offline) R.string.home_releases_offline else R.string.home_releases_error),
                    retryTrending
                )
            }
        } else {
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (innerTubeReleases.isNotEmpty()) itemsIndexed(innerTubeReleases, key = { _, it -> "ytm-release-${it.id}" }) { idx, record ->
                        val cardInteraction = remember { MutableInteractionSource() }
                        Column(Modifier.width(146.dp).tactilePress(cardInteraction, .96f)) {
                            Box {
                                val artwork = Modifier.fillMaxWidth().aspectRatio(1f)
                                    .clearAndSetSemantics {}
                                    .clickable(interactionSource = cardInteraction, indication = ripple()) { openYtmAlbum(record) }
                                PlaybackArtwork(ArtKey.Night, artwork, 16.dp, FloatingTokens.missingArtwork, record.artworkUrl, sharedKey = "ytm-album-${record.id}")
                                if (idx == 0) {
                                    Text(
                                        stringResource(R.string.badge_new),
                                        Modifier.align(Alignment.TopStart).padding(8.dp)
                                            .clip(CircleShape)
                                            .background(LocalScreenAccent.current)
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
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
                            if (record.artworkUrl == null) PlaybackArtwork(null, artwork, 14.dp, FloatingTokens.missingArtwork)
                            else Cover(record, artwork, sharedKey = "mb-record-${record.id}")
                            RecordCaption(record, route, { openRemoteRecord(record) })
                        }
                    } else items(records.reversed().take(3), key = { "release-${it.id}" }) { record ->
                        Column(Modifier.width(126.dp)) {
                            val artwork = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp))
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
                Modifier.padding(horizontal = 24.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(Neutral.container).clickable { open("record/mostarda") }.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Image(painterResource(R.drawable.destaque_foco), null,
                    Modifier.size(68.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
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
                Modifier.padding(horizontal = 24.dp).fillMaxWidth()
                    .tactilePress(mixInteraction, .975f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Neutral.container)
                    .clickable(interactionSource = mixInteraction, indication = ripple()) { openYtmPlaylist(mix) }
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                PlaybackArtwork(ArtKey.Night, Modifier.size(60.dp), 12.dp, mixTones, mix.artworkUrl, sharedKey = "ytm-playlist-${mix.id}")
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                        contentPadding = PaddingValues(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(homeFeed.artists, key = { "home-artist-${it.id}" }) { artist ->
                            val artInteraction = remember { MutableInteractionSource() }
                            Column(
                                Modifier.width(92.dp)
                                    .tactilePress(artInteraction, .95f)
                                    .clickable(interactionSource = artInteraction, indication = ripple()) { openYtmArtist(artist) },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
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
                    Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { SectionTitle(stringResource(R.string.home_for_you)) }
                        TextButton(onClick = { open("settings") }) {
                            Text(stringResource(R.string.home_rhythms_setting), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (artistNews.isNotEmpty()) item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(artistNews.distinctBy(Record::id), key = Record::id) { record ->
                            Column(Modifier.width(126.dp)) {
                                val route = "mb-record/${record.id}"
                                PlaybackArtwork(record.art.takeIf { record.artworkUrl != null },
                                    Modifier.fillMaxWidth().aspectRatio(1f).clearAndSetSemantics {}.clickable { openRemoteRecord(record) },
                                    14.dp, FloatingTokens.missingArtwork, record.artworkUrl)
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
                    Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp),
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
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Tune, null, Modifier.size(16.dp), tint = NeutralMuted)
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
        if (edge.top > 0.dp) {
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
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            title,
            Modifier.weight(1f),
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
    val shape = RoundedCornerShape(24.dp)
    Box(
        Modifier.fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp)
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
            0.dp,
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
                .padding(14.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = .48f))
                .border(0.75.dp, Color.White.copy(alpha = .16f), CircleShape)
                .padding(horizontal = 10.dp, vertical = 4.dp)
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
                .padding(16.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                Modifier.size(48.dp)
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
    val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp <= 360
    val coverSize = minOf(if (compact) QuickGridCompactHeroArtSize else QuickGridHeroArtSize, 48.dp)
    val shape = RoundedCornerShape(20.dp)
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
                    end = QuickGridHeroContentEndInset + 12.dp,
                    top = QuickGridHeroVerticalPadding,
                    bottom = QuickGridHeroVerticalPadding
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PlaybackArtwork(
                track.artwork,
                Modifier.size(coverSize),
                10.dp,
                tone,
                track.record.artworkUrl,
                decodePx = 144
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                Modifier.size(48.dp)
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
                else Icon(Icons.Default.PlayArrow, null, Modifier.size(24.dp), tint = tone.onAccent)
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
        PlaybackArtwork(track.artwork, Modifier.size(QuickGridRowArtSize), 10.dp, FloatingTokens.missingArtwork, track.record.artworkUrl)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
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
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
            Spacer(Modifier.height(2.dp))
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
                        .clip(RoundedCornerShape(14.dp))
                        .background(Neutral.container)
                        .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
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
            Modifier.align(Alignment.TopStart).padding(start = 14.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(Icons.Default.GraphicEq, null, Modifier.size(14.dp), palette.accent)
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
            Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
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

@Composable
internal fun SectionTitle(title: String, colors: Tones = Neutral, maxLines: Int = 1) {
    Text(
        title,
        Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp),
        color = colors.ink,
        style = MaterialTheme.typography.titleLarge.copy(
            fontSize = 22.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.SemiBold
        ),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun SearchMoodCard(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    background: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.heightIn(min = 76.dp)
            .tactilePress(interaction, .97f)
            .clip(shape)
            .background(background)
            .border(1.dp, contentColor.copy(alpha = .14f), shape)
            .clickable(interactionSource = interaction, indication = ripple(), role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Icon(icon, null, Modifier.size(20.dp), contentColor)
        Text(
            label,
            color = contentColor,
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun Filters(labels: List<String>, selected: String, tones: Tones = LocalScreenTones.current,
    icons: List<androidx.compose.ui.graphics.vector.ImageVector> = emptyList(),
    selections: Set<String>? = null, onChange: (String) -> Unit
) {
    LazyRow(
        modifier = Modifier.horizontalEdgeFade(),
        contentPadding = PaddingValues(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        itemsIndexed(labels, key = { _, title -> title }) { index, title ->
            val icon = icons.getOrNull(index)
            val isSelected = selections?.contains(title) ?: (title == selected)
            WaveChip(
                label = title,
                selected = isSelected,
                onClick = { onChange(title) },
                icon = icon,
                tones = tones
            )
        }
    }
}

@Composable
internal fun RecordCaption(record: Record, route: String, open: (String) -> Unit, colors: Tones = Neutral) {
    Column(Modifier.fillMaxWidth().clickable { open(route) }.padding(top = 6.dp, bottom = 4.dp)) {
        Text(record.name.ifBlank { stringResource(R.string.home_release_untitled) },
            color = colors.ink, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(record.artist.ifBlank { stringResource(R.string.unknown_artist) },
            color = colors.ink.copy(alpha = .72f), style = MaterialTheme.typography.bodySmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RecordRow(
    record: Record, route: String, open: (String) -> Unit, subtitle: String,
    title: String = record.name, artworkKey: String? = null
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { open(route) }.padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if ((route.startsWith("mb-") || route.startsWith("ytm-")) && record.artworkUrl == null) {
            PlaybackArtwork(null, Modifier.size(52.dp), 10.dp, FloatingTokens.missingArtwork)
        } else Cover(record, Modifier.size(52.dp), 10, sharedKey = artworkKey)
        Column(Modifier.weight(1f)) {
            Text(title, color = Neutral.ink, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = NeutralMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Library row subtitle in "Type · detail" form; just [kindOnly] when the detail is blank. */
internal fun collectionSubtitle(detail: String, typed: String, kindOnly: String): String =
    if (detail.isBlank()) kindOnly else typed

@Composable
private fun collectionSubtitle(detail: String, @StringRes typedRes: Int, @StringRes kindRes: Int): String =
    collectionSubtitle(detail, if (detail.isBlank()) "" else stringResource(typedRes, detail), stringResource(kindRes))

/** Genre tile background and label color: the genre color softened toward the page, nudged until the label reaches 4.5:1. */
internal fun genreTileColors(argb: Long, light: Boolean, surface: Color): Pair<Color, Color> {
    val base = Color(argb)
    var step = if (light) .35f else .55f
    var bg = lerp(base, surface, step)
    while (step < 1f && contrast(readableOn(bg), bg) < 4.5f) {
        step = minOf(1f, step + .05f)
        bg = lerp(base, surface, step)
    }
    return bg to readableOn(bg)
}

// Visible data-source label in Buscar: MusicBrainz attribution, loading or simulated-catalog fallback.
@Composable
private fun SourceNote(text: String, colors: Tones = Neutral) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        style = MaterialTheme.typography.bodySmall, color = colors.ink.copy(alpha = .76f))
}

@Composable
internal fun TrackMenu(
    track: Track, model: MusicModel, saved: Set<String>, colors: Tones, open: ((String) -> Unit)?,
    downloaded: Boolean? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }
    TrackAction(Icons.Default.MoreVert, stringResource(R.string.options_for, track.title), colors.ink) { expanded = true }
    if (expanded) {
        TrackActionsSheet(
            track = track,
            model = model,
            saved = saved,
            colors = colors,
            open = open,
            downloaded = downloaded,
            onRemoveFromPlaylist = onRemoveFromPlaylist,
            onDismiss = { expanded = false }
        )
    }
}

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
    val searchSource = PlayingFrom.of(query)?.let { PlayingFrom(stringResource(R.string.playing_from_search, it.label)) }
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
                    state = list, contentPadding = edge.padding(top = edge.top + header + 4.dp, bottom = edge.bottom + 28.dp)) {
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
                                    .padding(horizontal = 18.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(Icons.Default.Search, null, Modifier.size(18.dp), NeutralMuted)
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
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                                            aiSearchTracks = queries.take(5).mapNotNull { q ->
                                                (yt.searchTracks(q, limit = 1) as? CatalogResult.Success)?.items?.firstOrNull()
                                            }.distinctBy(Track::id)
                                            aiSearchLoading = false
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp)) },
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
                                Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()
                                    .tactilePress(interaction, .975f)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(lerp(Neutral.container, topTones.container, .55f))
                                    .border(0.75.dp, Neutral.ink.copy(alpha = .08f), RoundedCornerShape(20.dp))
                                    .clickable(interactionSource = interaction, indication = ripple()) {
                                        model.rememberSearch(query)
                                        model.remoteRecords[exactArtist.id] = exactArtist
                                        onOpen("ytm-artist/${exactArtist.id}")
                                    }
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                PlaybackArtwork(ArtKey.Night, Modifier.size(64.dp).clip(CircleShape), 32.dp, topTones, exactArtist.artworkUrl)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(stringResource(R.string.artist).uppercase(), color = topTones.accent, style = MaterialTheme.typography.labelSmall, letterSpacing = .8.sp)
                                    Text(exactArtist.artist, color = Neutral.ink, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (exactArtist.genre.isNotBlank()) {
                                        Text(exactArtist.genre, color = NeutralMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Icon(Icons.Default.ChevronRight, null, tint = NeutralMuted)
                            }
                        } else if (topSong != null) item("top-result-song") {
                            val topTones = tones(topSong.record.takeIf { it.artworkUrl != null })
                            val interaction = remember { MutableInteractionSource() }
                            Row(
                                Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()
                                    .tactilePress(interaction, .975f)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(lerp(Neutral.container, topTones.container, .55f))
                                    .border(0.75.dp, Neutral.ink.copy(alpha = .08f), RoundedCornerShape(20.dp))
                                    .clickable(interactionSource = interaction, indication = ripple()) {
                                        model.rememberSearch(query)
                                        model.playFrom(searchSource, ytmTracks, topSong)
                                        focusManager.clearFocus()
                                    }
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                PlaybackArtwork(ArtKey.Night, Modifier.size(64.dp), 12.dp, topTones, topSong.record.artworkUrl)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                            Modifier.fillMaxWidth().padding(vertical = 18.dp),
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
                    contentPadding = edge.padding(top = edge.top + header + 6.dp, bottom = edge.bottom + 28.dp)
                ) {
                    if (model.realPlayback) {
                        item("search-quick-hub") {
                            val radioAccent = lerp(Neutral.surfaceLow, Neutral.accent, .18f)
                            val podcastAccent = lerp(Neutral.surfaceLow, Neutral.accent, .10f)
                            val lyricAccent = lerp(Neutral.surfaceLow, Neutral.ink, .06f)
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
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
                                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
                                    .clip(cardShape).background(Neutral.surfaceLow)
                                    .border(1.dp, Neutral.borderSubtle, cardShape)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 2.dp),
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
                                        modifier = Modifier.heightIn(min = 48.dp)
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
                                            .padding(horizontal = 16.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        if (track != null) {
                                            TrackArtwork(track, Neutral, 44.dp)
                                        } else {
                                            Box(
                                                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Neutral.surfaceMid),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Default.History, null, Modifier.size(20.dp), NeutralMuted)
                                            }
                                        }
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Icon(historyArrow, null, Modifier.size(18.dp), NeutralMuted)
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
                            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 12.dp)) {
                                Text(
                                    stringResource(R.string.search_moods_title),
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        item("search-explore-moods") {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                exploreMoods.chunked(2).forEach { row ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        stringResource(R.string.search_genres_title),
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    androidx.compose.foundation.layout.FlowRow(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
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
                                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
                                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 12.dp)
                                )
                            }
                            item("search-explore-local-moods") {
                                Column(
                                    Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    val moodIcons = listOf(Icons.Default.Spa, Icons.Default.Bolt, Icons.Default.Headphones, Icons.Default.MusicNote)
                                    catalogGenres.take(4).chunked(2).forEach { row ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        stringResource(R.string.search_genres_title),
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    androidx.compose.foundation.layout.FlowRow(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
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
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp)
            )
            Spacer(Modifier.height(14.dp))
            Box(Modifier.padding(horizontal = 24.dp)) {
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

internal fun libraryQueryAfterEnteringCollection(searchQuery: String): Pair<String, String> =
    "" to searchQuery

internal fun libraryQueryAfterLeavingCollection(queryBeforeCollection: String): String =
    queryBeforeCollection

internal data class LikedCoverStyle(val start: Color, val end: Color, val ink: Color)

private val likedHeartSamples = listOf(.25f, .5f, .75f)

/** Picks white or black ink for the heart from the gradient actually behind it, reducing the white mix only if needed. */
internal fun likedCoverStyle(accent: Color): LikedCoverStyle {
    var whiteMix = .42f
    while (true) {
        val end = lerp(accent, Color.White, whiteMix)
        val samples = likedHeartSamples.map { lerp(accent, end, it) }
        val lightMin = samples.minOf { contrast(Color.White, it) }
        val darkMin = samples.minOf { contrast(Color.Black, it) }
        // Preserve the existing white heart when it clears the bar; otherwise use the better
        // ink, and only narrow the white end of the gradient if neither ink can clear 3:1.
        if (lightMin >= 3f) return LikedCoverStyle(accent, end, Color.White)
        // Near-threshold light accents can preserve the white heart with a barely deeper start.
        if (lightMin >= 2.9f) {
            var start = accent
            repeat(16) {
                if (likedHeartSamples.minOf { contrast(Color.White, lerp(start, end, it)) } >= 3f) {
                    return LikedCoverStyle(start, end, Color.White)
                }
                start = lerp(start, Color.Black, .02f)
            }
        }
        if (darkMin >= 3f) return LikedCoverStyle(accent, end, Color.Black)
        if (whiteMix <= 0f) {
            return LikedCoverStyle(accent, end, if (lightMin >= darkMin) Color.White else Color.Black)
        }
        whiteMix = (whiteMix - .02f).coerceAtLeast(0f)
    }
}

internal fun librarySearchActionLabelRes(searchOpen: Boolean): Int =
    if (searchOpen) R.string.close_library_search else R.string.search_in_library

internal fun libraryEmptyDownloadsRes(realPlayback: Boolean): Int =
    if (realPlayback) R.string.library_empty_downloads_real else R.string.library_empty_downloads

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Library(model: MusicModel, playback: Playback, saved: Set<String>, open: (String) -> Unit) {
    var filter by rememberSaveable { mutableStateOf("Tudo") }
    var alphabetical by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var queryBeforeCollection by rememberSaveable { mutableStateOf("") }
    // Sub-collection drill-in ("liked" or "downloads") keeps Liked & Downloads as clean list rows on the main screen.
    var collectionView by rememberSaveable { mutableStateOf<String?>(null) }
    var showAddMenu by remember { mutableStateOf(false) }
    var showNewPlaylistDialog by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var showSpotifyImport by remember { mutableStateOf(false) }

    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val signedIn = model.ytmSession?.signedIn?.collectAsStateWithLifecycle()?.value == true
    val ytmPlaylists by model.accountPlaylists.collectAsStateWithLifecycle()
    val ytmAlbums by model.accountAlbums.collectAsStateWithLifecycle()
    val ytmArtists by model.accountArtists.collectAsStateWithLifecycle()
    val loadingLibrary by model.accountLibraryLoading.collectAsStateWithLifecycle()
    val savedTracks by model.savedTracks.collectAsStateWithLifecycle()
    val accountLikedSongs by model.accountLikedSongs.collectAsStateWithLifecycle()
    val offlineTracks by model.offlineTracks.collectAsStateWithLifecycle()
    val offlineOnly by model.offlineOnlyMode.collectAsStateWithLifecycle()
    val offlineBytes by model.offlineBytes.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val libraryContext = LocalContext.current
    val offlineSizeLabel = remember(offlineBytes, libraryContext) {
        android.text.format.Formatter.formatShortFileSize(libraryContext, offlineBytes.coerceAtLeast(0L))
    }

    LaunchedEffect(model.realPlayback, signedIn) {
        model.ensureAccountLibraryLoaded()
    }
    LaunchedEffect(collectionView, signedIn) {
        if (collectionView == "liked") model.ensureLikedSongsComplete()
    }

    fun enterCollection(name: String) {
        focusManager.clearFocus()
        val (cleared, saved) = libraryQueryAfterEnteringCollection(searchQuery)
        queryBeforeCollection = saved
        searchQuery = cleared
        collectionView = name
    }
    fun leaveCollection() {
        collectionView = null
        searchQuery = libraryQueryAfterLeavingCollection(queryBeforeCollection)
    }
    androidx.activity.compose.BackHandler(enabled = collectionView != null || searchQuery.isNotBlank()) {
        if (collectionView != null) leaveCollection()
        else {
            focusManager.clearFocus()
            searchQuery = ""
        }
    }

    val normalizedQuery = searchQuery.trim().lowercase()
    fun matches(vararg fields: String): Boolean =
        normalizedQuery.isEmpty() || fields.any { it.lowercase().contains(normalizedQuery) }

    val favorites = remember(savedTracks, accountLikedSongs, model.realPlayback, model.catalog.tracks, saved, alphabetical) {
        (savedTracks + accountLikedSongs + model.catalog.tracks.filter { !model.realPlayback && libraryKey(LibraryKind.Track, it.id) in saved })
            .filter { libraryKey(LibraryKind.Track, it.id) in saved }
            .distinctBy(Track::id).let { tracks ->
                if (alphabetical) tracks.sortedBy { it.title } else tracks
            }
    }
    val downloadedTracks = remember(offlineTracks, savedTracks, model.catalog.tracks, downloaded, alphabetical) {
        (offlineTracks + savedTracks + model.catalog.tracks)
            .distinctBy(Track::id)
            .filter { it.id in downloaded }
            .let { tracks -> if (alphabetical) tracks.sortedBy { it.title } else tracks }
    }
    val visibleYtmPlaylists = remember(filter, alphabetical, ytmPlaylists, normalizedQuery) {
        if (filter in listOf("Tudo", "Playlists")) {
            ytmPlaylists.filter { matches(it.name, it.artist) }.let {
                if (alphabetical) it.sortedBy { item -> item.name } else it
            }
        } else emptyList()
    }
    val visibleYtmAlbums = remember(filter, alphabetical, ytmAlbums, normalizedQuery) {
        if (filter in listOf("Tudo", "Álbuns")) {
            ytmAlbums.filter { matches(it.name, it.artist) }.let {
                if (alphabetical) it.sortedBy { item -> item.name } else it
            }
        } else emptyList()
    }
    val visibleYtmArtists = remember(filter, alphabetical, ytmArtists, normalizedQuery) {
        if (filter in listOf("Tudo", "Artistas")) {
            ytmArtists.filter { matches(it.artist, it.name) }.let {
                if (alphabetical) it.sortedBy { item -> item.artist } else it
            }
        } else emptyList()
    }
    val visiblePlaylists = remember(filter, alphabetical, playlists, normalizedQuery) {
        if (filter in listOf("Tudo", "Playlists")) {
            playlists.filter { matches(it.name) }.let {
                if (alphabetical) it.sortedBy { item -> item.name } else it
            }
        } else emptyList()
    }
    val visibleRecords = remember(model.realPlayback, model.catalog.records, saved, filter, alphabetical, normalizedQuery) {
        val records = model.catalog.records.filter {
            !model.realPlayback && libraryKey(LibraryKind.Album, it.id) in saved && when (filter) {
                "Playlists" -> it.id == "mostarda"
                "Álbuns" -> it.id != "mostarda"
                "Artistas" -> false
                else -> true
            } && matches(it.name, it.artist)
        }
        if (alphabetical) records.sortedBy { it.name } else records
    }
    val localArtists = remember(model.realPlayback, model.catalog.records, saved, filter, alphabetical, normalizedQuery) {
        if (filter in listOf("Tudo", "Artistas")) {
            model.catalog.records
                .filter { !model.realPlayback && libraryKey(LibraryKind.Artist, it.artist) in saved && matches(it.artist) }
                .distinctBy { it.artist }
                .let { entries -> if (alphabetical) entries.sortedBy { it.artist } else entries }
        } else emptyList()
    }
    val followedPodcasts by model.podcastStore.followedShows.collectAsStateWithLifecycle()
    val accountPodcasts by model.accountPodcasts.collectAsStateWithLifecycle()
    val podcastInProgress by model.podcastStore.inProgress.collectAsStateWithLifecycle()
    val visiblePodcastShows = remember(filter, followedPodcasts, accountPodcasts, alphabetical, normalizedQuery) {
        if (filter == "Podcasts") {
            (followedPodcasts + accountPodcasts)
                .distinctBy(Record::id)
                .filter { matches(it.name, it.artist) }
                .let { list -> if (alphabetical) list.sortedBy(Record::name) else list }
        } else emptyList()
    }
    val visiblePodcastEpisodes = remember(filter, podcastInProgress, normalizedQuery) {
        if (filter == "Podcasts") {
            podcastInProgress.filter { matches(it.title, it.showName) }
        } else emptyList()
    }

    val edge = LocalSurfaceContinuity.current
    val haptics = LocalHapticFeedback.current
    val accent = LocalScreenAccent.current
    val likedCover = remember(accent) { likedCoverStyle(accent) }

    if (showSpotifyImport) {
        SpotifyImportSheet(model) { showSpotifyImport = false }
    }
    if (showAddMenu) {
        ModalBottomSheet(
            onDismissRequest = { showAddMenu = false },
            containerColor = Neutral.container,
            contentColor = Neutral.ink,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable {
                            showAddMenu = false
                            newPlaylistName = ""
                            showNewPlaylistDialog = true
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(accent.copy(alpha = .14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(22.dp), accent)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.create_playlist), color = Neutral.ink, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                    }
                }
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable {
                            showAddMenu = false
                            showSpotifyImport = true
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(accent.copy(alpha = .14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.LibraryMusic, null, Modifier.size(22.dp), accent)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.spotify_import_title), color = Neutral.ink, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                        Text(stringResource(R.string.spotify_import_card_subtitle), color = NeutralMuted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    if (showNewPlaylistDialog) {
        AlertDialog(
            onDismissRequest = { showNewPlaylistDialog = false },
            containerColor = Neutral.container,
            titleContentColor = Neutral.ink,
            textContentColor = Neutral.ink,
            title = { Text(stringResource(R.string.create_playlist), fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.new_playlist_name)) },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (newPlaylistName.isNotBlank()) {
                            model.createEmptyPlaylist(newPlaylistName)
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            showNewPlaylistDialog = false
                        }
                    },
                    enabled = newPlaylistName.isNotBlank()
                ) { Text(stringResource(R.string.create_playlist), color = accent) }
            },
            dismissButton = {
                TextButton(onClick = { showNewPlaylistDialog = false }) {
                    Text(stringResource(R.string.cancel), color = NeutralMuted)
                }
            }
        )
    }

    // Sub-collection view for Liked songs or Downloads.
    val activeCollection = collectionView
    if (activeCollection != null) {
        val isDownloads = activeCollection == "downloads"
        val tracks = if (isDownloads) downloadedTracks else favorites
        val filteredTracks = remember(tracks, normalizedQuery) {
            tracks.filter { matches(it.title, it.record.artist, it.record.name) }
        }
        val subList = rememberLazyListState()
        val selection = rememberTrackSelectionState()
        androidx.activity.compose.BackHandler(enabled = selection.isActive) { selection.clear() }
        Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().scrollAwareContinuity(subList),
            state = subList,
            contentPadding = edge.padding(bottom = edge.bottom + 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 20.dp, top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Glyph(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), Neutral.ink) {
                        leaveCollection()
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(if (isDownloads) R.string.downloads else R.string.liked),
                            color = Neutral.ink,
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!isDownloads || tracks.isNotEmpty()) Text(
                            pluralStringResource(R.plurals.track_count, if (tracks.size == 0) 2 else tracks.size, tracks.size),
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                        )
                    }
                    if (filteredTracks.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                model.play(filteredTracks.shuffled())
                            },
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Neutral.ink,
                                contentColor = Neutral.surface
                            ),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(StrokeIcons.Shuffle, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.shuffle))
                        }
                    }
                }
            }
            if (isDownloads && model.realPlayback) {
                item("downloads-health-row") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = { open("download-health") },
                            colors = ButtonDefaults.textButtonColors(contentColor = accent)
                        ) {
                            Icon(Icons.Default.HealthAndSafety, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.download_health_title))
                        }
                    }
                }
            }
            if (filteredTracks.isEmpty()) {
                item {
                    val collectionEmpty = when {
                        normalizedQuery.isNotEmpty() && tracks.isNotEmpty() -> R.string.no_results
                        isDownloads -> libraryEmptyDownloadsRes(model.realPlayback)
                        else -> R.string.no_liked_tracks
                    }
                    Column(
                        Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(stringResource(collectionEmpty), color = Neutral.ink,
                            style = MaterialTheme.typography.bodyMedium)
                        if (isDownloads && tracks.isEmpty() && model.realPlayback) {
                            Text(
                                stringResource(R.string.library_downloads_empty_hint, stringResource(R.string.download_track)),
                                color = NeutralMuted,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            } else {
                items(filteredTracks, key = { "col-track-${it.id}" }) { track ->
                    val active = playback.hasStarted && playback.track.id == track.id
                    val isDownloaded = track.id in downloaded
                    val isSelected = selection.isSelected(track.id)
                    Box(
                        Modifier.animateItem()
                            .background(if (isSelected) accent.copy(alpha = .16f) else Color.Transparent)
                            .combinedClickable(
                                onClick = {
                                    if (selection.isActive) selection.toggle(track.id)
                                    else if (active) model.toggle()
                                    else model.play(filteredTracks, track)
                                },
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selection.start(track.id)
                                }
                            )
                    ) {
                        val rowTones = if (active) activeTrackTones(Neutral, tones(track.record)) else Neutral
                        SearchTrackItem(track, active, playback.playing, isDownloaded, rowTones,
                            {
                                if (selection.isActive) selection.toggle(track.id)
                                else if (active) model.toggle()
                                else model.play(filteredTracks, track)
                            }) {
                            if (selection.isActive) {
                                Icon(
                                    if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                    null,
                                    Modifier.padding(end = 12.dp).size(22.dp),
                                    tint = if (isSelected) accent else NeutralMuted
                                )
                            } else {
                                TrackMenu(track, model, saved, Neutral, open, isDownloaded)
                            }
                        }
                    }
                }
            }
        }
        TrackSelectionActionBar(
            state = selection,
            pool = filteredTracks,
            model = model,
            colors = Neutral,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
        }
        return
    }

    val showLikedRow = filter == "Tudo" && matches(stringResource(R.string.liked))
    val totalCount = (if (showLikedRow) 1 else 0) +
        visibleRecords.size + visiblePlaylists.size +
        visibleYtmPlaylists.size + visibleYtmAlbums.size +
        visibleYtmArtists.size + localArtists.size +
        visiblePodcastShows.size + visiblePodcastEpisodes.size
    val countPending = loadingLibrary && visibleYtmPlaylists.isEmpty() &&
        visibleYtmAlbums.isEmpty() && visibleYtmArtists.isEmpty()

    LazyColumn(
        Modifier.fillMaxSize().scrollAwareContinuity(list),
        state = list,
        contentPadding = edge.padding(bottom = edge.bottom + 24.dp)
    ) {
        item("library-header") {
            LibraryEditorialHeader(
                query = searchQuery,
                onQuery = { searchQuery = it },
                onDone = { focusManager.clearFocus() },
                onAdd = { showAddMenu = true }
            )
        }
        item("library-chips") {
            val keys = listOf("Tudo", "Playlists", "Álbuns", "Artistas", "Podcasts")
            val labels = listOf(R.string.filter_all, R.string.playlists, R.string.albums, R.string.artists, R.string.nav_podcasts)
                .map { stringResource(it) }
            LazyRow(
                Modifier.fillMaxWidth().padding(top = LibraryLayoutTokens.sectionGap).selectableGroup().horizontalEdgeFade(),
                contentPadding = PaddingValues(horizontal = LibraryLayoutTokens.gutter),
                horizontalArrangement = Arrangement.spacedBy(LibraryLayoutTokens.relatedGap)
            ) {
                items(keys.size) { index ->
                    val key = keys[index]
                    val active = filter == key
                    WaveChip(
                        label = labels[index], selected = active, onClick = { filter = key },
                        modifier = Modifier.heightIn(min = LibraryLayoutTokens.actionHeight)
                            .semantics { selected = active }
                    )
                }
            }
        }
        item("library-shortcuts") {
            Column(Modifier.padding(top = LibraryLayoutTokens.sectionGap)) {
                if (showLikedRow) {
                    val likedCount = favorites.size
                    LibraryLikedShortcut(
                        subtitle = pluralStringResource(R.plurals.library_liked_count, if (likedCount == 0) 2 else likedCount, likedCount),
                        onClick = { enterCollection("liked") }
                    )
                }
                BoxWithConstraints(
                    Modifier.fillMaxWidth().padding(
                        horizontal = LibraryLayoutTokens.gutter,
                        vertical = LibraryLayoutTokens.relatedGap
                    )
                ) {
                    val stack = maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.5f
                    if (stack) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            LibraryDownloadsShortcut(
                                onDownloads = { enterCollection("downloads") },
                                count = downloaded.size,
                                offlineSizeLabel = offlineSizeLabel,
                                modifier = Modifier.fillMaxWidth(),
                                compact = true
                            )
                            LibraryLocalFilesShortcut(
                                onOpen = { open("local-files") },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LibraryDownloadsShortcut(
                                onDownloads = { enterCollection("downloads") },
                                count = downloaded.size,
                                offlineSizeLabel = offlineSizeLabel,
                                modifier = Modifier.weight(1f),
                                compact = true
                            )
                            LibraryLocalFilesShortcut(
                                onOpen = { open("local-files") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
        if (!signedIn && visiblePlaylists.isEmpty() && visibleYtmPlaylists.isEmpty() && normalizedQuery.isEmpty()) {
            item("library-empty-editorial") {
                val localTones = LocalScreenTones.current
                val cardShape = RoundedCornerShape(22.dp)
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = LibraryLayoutTokens.gutter, vertical = LibraryLayoutTokens.relatedGap)
                        .clip(cardShape)
                        .background(localTones.accentSoft)
                        .border(1.dp, localTones.accent.copy(alpha = .20f), cardShape)
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        stringResource(R.string.library_bring_collection_title),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        stringResource(R.string.library_bring_collection_body),
                        color = Neutral.inkSecondary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val stack = maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.5f
                        val connect: @Composable (Modifier) -> Unit = { m ->
                            Button(
                                onClick = { open("ytm-login") },
                                modifier = m.heightIn(min = 48.dp),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = localTones.accent, contentColor = localTones.onAccent)
                            ) { Text(stringResource(R.string.library_connect_account), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        val local: @Composable (Modifier) -> Unit = { m ->
                            FilledTonalButton(
                                onClick = { showAddMenu = true },
                                modifier = m.heightIn(min = 48.dp),
                                shape = CircleShape,
                                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Neutral.surfaceLow, contentColor = Neutral.ink)
                            ) { Text(stringResource(R.string.library_create_local), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        if (stack) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                connect(Modifier.fillMaxWidth())
                                local(Modifier.fillMaxWidth())
                            }
                        } else {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                connect(Modifier.weight(1f))
                                local(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
        if (offlineOnly) {
            item("offline-only-banner") {
                val shape = RoundedCornerShape(14.dp)
                Row(
                    Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp).fillMaxWidth().heightIn(min = 48.dp)
                        .clip(shape)
                        .background(accent.copy(alpha = .12f))
                        .clickable { enterCollection("downloads") }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(StrokeIcons.DownloadDone, null, Modifier.size(18.dp), accent)
                    Text(
                        stringResource(R.string.library_offline_only_banner),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
        item("library-meta-row") {
            LibraryEditorialCollectionBar(
                count = totalCount,
                loading = countPending,
                searching = normalizedQuery.isNotEmpty(),
                alphabetical = alphabetical,
                onSort = {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    alphabetical = !alphabetical
                }
            )
        }
        // Local playlists
        items(visiblePlaylists, key = { "local-pl-${it.id}" }) { playlist ->
            val entries by remember(playlist.id) { model.playlistEntries(playlist.id) }
                .collectAsStateWithLifecycle(initialValue = emptyList())
            val firstTrack = remember(entries) { entries.firstOrNull()?.let { libraryTrack(it.snapshot) } }
            MisturaLibraryRow(
                title = playlist.name,
                subtitle = "${stringResource(R.string.sync_playlist_local)} · " +
                    pluralStringResource(R.plurals.track_count, if (entries.size == 0) 2 else entries.size, entries.size),
                onClick = { open("local-playlist/${playlist.id}") },
                artwork = {
                    if (firstTrack != null) {
                        PlaybackArtwork(firstTrack.artwork, Modifier.size(56.dp), 14.dp, Neutral, firstTrack.record.artworkUrl)
                    } else {
                        Box(
                            Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(Neutral.container),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.LibraryMusic, null, Modifier.size(26.dp), NeutralMuted)
                        }
                    }
                }
            )
        }
        // Local saved catalog records (simulation mode)
        items(visibleRecords, key = { "local-rec-${it.id}" }) { record ->
            val subtitle = collectionSubtitle(
                record.artist,
                if (record.id == "mostarda") R.string.playlist_with else R.string.album_with,
                if (record.id == "mostarda") R.string.playlists else R.string.albums
            )
            MisturaLibraryRow(
                title = record.name,
                subtitle = subtitle,
                onClick = { open("record/${record.id}") },
                artwork = {
                    PlaybackArtwork(record.art, Modifier.size(56.dp), 14.dp, Neutral, record.artworkUrl)
                }
            )
        }
        // Cloud playlists & albums (YouTube Music account)
        val cloudItems = visibleYtmPlaylists.map { "ytm-playlist" to it } +
            visibleYtmAlbums.map { "ytm-album" to it }
        items(cloudItems, key = { (prefix, item) -> "cloud-$prefix-${item.id}" }) { (prefix, item) ->
            val route = "$prefix/${item.id}"
            // The remote owner often repeats across every user playlist. A real artist still
            // disambiguates albums; don't infer or invent an episode/track count for playlists.
            val subtitle = if (prefix == "ytm-album")
                collectionSubtitle(item.artist, R.string.album_with, R.string.albums)
            else if (filter == "Playlists") null
            else "${stringResource(R.string.playlists)} · ${stringResource(R.string.audio_sources_youtube_signed_in)}"
            Box(Modifier.animateItem()) {
                MisturaLibraryRow(
                    title = item.name,
                    subtitle = subtitle,
                    onClick = {
                        model.remoteRecords[item.id] = item
                        open(route)
                    },
                    artwork = {
                        PlaybackArtwork(ArtKey.Night, Modifier.size(56.dp), 14.dp, FloatingTokens.missingArtwork, item.artworkUrl)
                    }
                )
            }
        }
        // Cloud artists (circular 56dp cover)
        items(visibleYtmArtists, key = { "lib-ytm-artist-${it.id}" }) { artist ->
            Box(Modifier.animateItem()) {
                MisturaLibraryRow(
                    title = artist.artist,
                    subtitle = collectionSubtitle(artist.genre, R.string.artist_with, R.string.artist),
                    onClick = {
                        model.remoteRecords[artist.id] = artist
                        open("ytm-artist/${artist.id}")
                    },
                    artwork = {
                        PlaybackArtwork(ArtKey.Night, Modifier.size(56.dp), 28.dp, FloatingTokens.missingArtwork, artist.artworkUrl)
                    }
                )
            }
        }
        // Local catalog artists (circular 56dp cover)
        items(localArtists, key = { "artist-${it.id}" }) { artist ->
            MisturaLibraryRow(
                title = artist.artist,
                subtitle = stringResource(R.string.artist),
                onClick = { open("artist/${artist.id}") },
                artwork = {
                    PlaybackArtwork(artist.art, Modifier.size(56.dp), 28.dp, Neutral, artist.artworkUrl)
                }
            )
        }
        // Podcasts (when Podcasts filter is active)
        if (filter == "Podcasts") {
            if (visiblePodcastEpisodes.isNotEmpty()) {
                item("lib-podcasts-continue-title") {
                    SectionTitle(stringResource(R.string.podcasts_continue))
                }
                items(visiblePodcastEpisodes, key = { "lib-pod-ep-${it.trackId}" }) { progress ->
                    val epTrack = remember(progress) { progress.toTrack() }
                    PodcastEditorialResumeRow(
                        track = epTrack,
                        progress = progress,
                        onOpen = {
                            model.detailTracks[epTrack.id] = epTrack
                            open("podcast-episode/${android.net.Uri.encode(epTrack.id)}")
                        },
                        onPlay = {
                            model.play(listOf(epTrack))
                        }
                    )
                }
            }
            if (visiblePodcastShows.isNotEmpty()) {
                item("lib-podcasts-shows-title") {
                    SectionTitle(stringResource(R.string.podcasts_my_shows))
                }
                items(visiblePodcastShows, key = { "lib-pod-show-${it.id}" }) { show ->
                    MisturaLibraryRow(
                        title = show.name,
                        subtitle = show.artist.ifBlank { stringResource(R.string.nav_podcasts) },
                        onClick = {
                            model.remoteRecords[show.id] = show
                            open("ytm-podcast/${android.net.Uri.encode(show.id)}")
                        },
                        artwork = {
                            PlaybackArtwork(ArtKey.Focus, Modifier.size(56.dp), 14.dp, FloatingTokens.missingArtwork, show.artworkUrl)
                        }
                    )
                }
            }
            item("lib-podcasts-explore") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.Start
                ) {
                    FilledTonalButton(
                        onClick = { open("podcasts") },
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = Neutral.container,
                            contentColor = Neutral.ink
                        ),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Podcasts, null, Modifier.size(18.dp), tint = accent)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.explore))
                    }
                }
            }
        }
        // Loading / Empty states
        val emptyContent = visibleRecords.isEmpty() && visiblePlaylists.isEmpty() &&
            visibleYtmPlaylists.isEmpty() && visibleYtmAlbums.isEmpty() &&
            visibleYtmArtists.isEmpty() && localArtists.isEmpty() &&
            visiblePodcastShows.isEmpty() && visiblePodcastEpisodes.isEmpty() &&
            filter != "Podcasts" &&
            !showLikedRow
        if (countPending) {
            item("library-loading") {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    repeat(4) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            ShimmerBox(Modifier.size(56.dp), shape = RoundedCornerShape(14.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                ShimmerBox(Modifier.fillMaxWidth(.55f).height(16.dp), shape = RoundedCornerShape(8.dp))
                                ShimmerBox(Modifier.fillMaxWidth(.35f).height(12.dp), shape = RoundedCornerShape(6.dp))
                            }
                        }
                    }
                }
            }
        } else if (emptyContent) {
            item("library-empty") {
                Text(
                    stringResource(if (normalizedQuery.isNotEmpty()) R.string.no_results else R.string.library_empty),
                    Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}

@Composable
private fun MisturaLibraryRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    artwork: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Column {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 60.dp)
                .tactilePress(interaction, .98f)
                .clickable(interactionSource = interaction, indication = ripple(), role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
                .padding(horizontal = 24.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            artwork()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val largeFont = LocalDensity.current.fontScale >= 1.3f
                val titleLines = if (largeFont) 3 else 1
                Text(
                    title,
                    color = Neutral.ink,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    maxLines = titleLines,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) Text(
                    subtitle,
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    maxLines = if (largeFont) 2 else 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = Neutral.ink.copy(alpha = .08f))
    }
}

@Composable
internal fun Detail(
    record: Record, artist: Boolean, model: MusicModel, playback: Playback, saved: Set<String>,
    back: () -> Unit, open: (String) -> Unit, colors: Tones
) {
    val entries = remember(record) { model.catalog.entriesFor(record) }
    val tracks = remember(entries) { entries.map { it.track } }
    val state = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    // Wide album: cover and info share the first item as a side pane, so the title lives in item 0.
    val sidePane = !artist && usesSidePane(windowWidthDp())
    val header = rememberCollapsingHeader(state, titleItemIndex = if (artist || sidePane) 0 else 1)
    val saveId = if (artist) libraryKey(LibraryKind.Artist, record.artist) else libraryKey(LibraryKind.Album, record.id)
    var menu by remember { mutableStateOf(false) }
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable(stateSaver = listSaver<List<String>, String>(
        save = { it }, restore = { it }
    )) { mutableStateOf(emptyList()) }
    val playlist = record.id == "mostarda" && !artist
    val shown = remember(entries, filter, saved, downloaded) {
        entries.withIndex().filter { (_, entry) ->
            when (filter) {
                1 -> libraryKey(LibraryKind.Track, entry.track.id) in saved
                2 -> entry.track.id in downloaded
                else -> true
            }
        }
    }
    val currentId = activeEntryId(entries, playback)
    fun endSelection() {
        selecting = false
        selectedIds = emptyList()
    }
    BackHandler(enabled = selecting) { endSelection() }
    val edge = LocalSurfaceContinuity.current
    val headerInset = if (artist) 0.dp else edge.top + DetailHeaderHeight
    Box(Modifier.fillMaxSize().background(
        Brush.verticalGradient(0f to colors.surface, .54f to colors.container, 1f to colors.surface)
    )) {
        Column(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().scrollAwareContinuity(state, elevatedHeader = DetailHeaderHeight, collapsingHeader = header),
                state = state, contentPadding = edge.padding(top = headerInset, bottom = edge.bottom + 8.dp)) {
                val info: @Composable (Modifier) -> Unit = { modifier ->
                    Column(modifier.padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (playlist) Text(stringResource(R.string.editorial_playlist), Modifier.padding(top = heroLabelGap(playlist)),
                            color = colors.ink, style = MaterialTheme.typography.labelMedium)
                        Text(record.name, header.heroAnchor().padding(top = heroTitleGap(playlist)), color = colors.ink,
                            style = MaterialTheme.typography.headlineLarge)
                        Text(record.artist, color = colors.accent, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.clickable { open("artist/${record.id}") }
                                .heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically))
                        Text("2025 · ${record.genre} · ${pluralStringResource(R.plurals.track_count, tracks.size, tracks.size)} · " +
                            stringResource(R.string.minutes, tracks.sumOf { it.seconds } / 60),
                            color = colors.ink, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(5.dp))
                        Text(stringResource(when (record.id) {
                            "horizonte" -> R.string.record_about_horizonte
                            "mostarda" -> R.string.record_about_mostarda
                            "acustico" -> R.string.record_about_acustico
                            else -> R.string.record_about_neon
                        }), color = colors.ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            style = MaterialTheme.typography.bodySmall)

                    }
                }
                item { Row(verticalAlignment = Alignment.CenterVertically) {
                    BoxWithConstraints(Modifier.weight(1f).padding(horizontal = if (artist) 0.dp else 16.dp),
                        contentAlignment = Alignment.Center) {
                        val size = when {
                            artist -> minOf(maxWidth, 520.dp)
                            playlist -> minOf(maxWidth * .62f, 254.dp)
                            else -> minOf(maxWidth * .79f, 328.dp)
                        }
                        Box(Modifier.width(size).aspectRatio(if (artist) 1.18f else 1f)) {
                            Cover(record, Modifier.fillMaxSize(), if (artist) 0 else 20,
                                sharedKey = if (artist) null else "record-${record.id}")
                            if (artist) {
                                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                                    0f to colors.surface.copy(alpha = .22f),
                                    .25f to Color.Transparent, .50f to Color.Transparent, 1f to colors.container)))
                                Column(Modifier.align(Alignment.BottomStart).padding(start = 18.dp, end = 18.dp, bottom = 20.dp)) {
                                    Text(record.artist, header.heroAnchor(), color = colors.ink,
                                        style = MaterialTheme.typography.headlineLarge)
                                    Text(stringResource(R.string.fictional_profile, record.genre), color = colors.ink, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    if (sidePane) info(Modifier.weight(1f))
                } }
                if (!artist && !sidePane) item { info(Modifier.fillMaxWidth()) }
                item {
                    Box(Modifier.padding(vertical = 8.dp)) {
                        val save = {
                            model.save(saveId, remoteId = record.id)
                            haptics.performHapticFeedback(
                                if (saveId in saved) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn
                            )
                        }
                        val shuffle = { model.playEntries(entries.shuffled()) }
                        if (artist) {
                            MusicActionGroup(
                                colors = colors,
                                saved = saveId in saved,
                                play = save,
                                save = null,
                                shuffle = shuffle,
                                primaryLabel = stringResource(if (saveId in saved) R.string.following else R.string.follow),
                                primaryIcon = if (saveId in saved) StrokeIcons.Check else StrokeIcons.PersonAdd
                            ) { compactActions ->
                                if (!compactActions) {
                                    Glyph(StrokeIcons.Radio, stringResource(R.string.radio), colors.strokeInk) { model.play(tracks.uniqueSuggestions()) }
                                } else {
                                    Box {
                                        Glyph(StrokeIcons.MoreVertical, stringResource(R.string.more_options), colors.strokeInk) { menu = true }
                                        DropdownMenu(
                                            menu,
                                            onDismissRequest = { menu = false },
                                            shape = RoundedCornerShape(18.dp),
                                            containerColor = colors.elevated
                                        ) {
                                            DropdownMenuItem(text = { Text(stringResource(R.string.radio), color = colors.ink) },
                                                onClick = { menu = false; model.play(tracks) })
                                            DropdownMenuItem(text = { Text(stringResource(R.string.play_shuffled), color = colors.ink) },
                                                onClick = { menu = false; shuffle() })
                                        }
                                    }
                                }
                            }
                        } else MusicActionGroup(colors, saveId in saved, { model.playEntries(entries) }, save, shuffle) { compactActions ->
                            Box {
                                Glyph(StrokeIcons.MoreVertical, stringResource(R.string.more_options), colors.strokeInk) { menu = true }
                                DropdownMenu(
                                    menu,
                                    onDismissRequest = { menu = false },
                                    shape = RoundedCornerShape(18.dp),
                                    containerColor = colors.elevated
                                ) {
                                    if (compactActions) {
                                        DropdownMenuItem(text = { Text(stringResource(R.string.play_shuffled), color = colors.ink) },
                                            onClick = { menu = false; shuffle() })
                                        DropdownMenuItem(
                                            text = { Text(stringResource(if (saveId in saved) R.string.remove_from_library else R.string.save_to_library), color = colors.ink) },
                                            onClick = { menu = false; save() }
                                        )
                                    }
                                    DropdownMenuItem(text = { Text(stringResource(R.string.add_to_queue), color = colors.ink) },
                                        onClick = { tracks.forEach(model::enqueue); menu = false })
                                    DropdownMenuItem(text = { Text(stringResource(if (artist) R.string.view_album else R.string.view_artist), color = colors.ink) },
                                        onClick = { menu = false; open(if (artist) "record/${record.id}" else "artist/${record.id}") })
                                }
                            }
                        }
                    }
                }
                if (playlist) item {
                    val filters = listOf(stringResource(R.string.filter_all_count, tracks.size),
                        stringResource(R.string.filter_liked), stringResource(R.string.filter_downloaded))
                    Filters(filters, filters[filter], colors) {
                        filter = filters.indexOf(it)
                        endSelection()
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (artist) stringResource(R.string.popular_songs)
                            else if (selecting) pluralStringResource(R.plurals.selected_count, selectedIds.size, selectedIds.size)
                            else if (playlist) stringResource(R.string.songs) else stringResource(R.string.songs).uppercase(),
                            Modifier.weight(1f), color = colors.ink,
                            style = if (artist) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge
                        )
                        if (artist) TextButton(onClick = { open("popular/${record.id}") }) {
                            Text(stringResource(R.string.see_all), color = colors.accent)
                        } else if (selecting) {
                            TextButton(enabled = selectedIds.isNotEmpty(), onClick = {
                                model.playEntries(shown.map { it.value }.filter { it.id in selectedIds })
                                endSelection()
                            }) {
                                Text(stringResource(R.string.play), color = if (selectedIds.isEmpty()) colors.ink.copy(alpha = .5f) else colors.accent)
                            }
                            TextButton(onClick = ::endSelection) { Text(stringResource(R.string.cancel), color = colors.accent) }
                        } else TextButton(onClick = { selecting = true }) { Text(stringResource(R.string.select), color = colors.accent) }
                    }
                }
                if (shown.isEmpty()) item {
                    Text(
                        stringResource(when {
                            filter != 2 -> R.string.no_liked_tracks
                            model.realPlayback -> R.string.settings_offline_empty
                            else -> R.string.no_simulated_downloads
                        }),
                        Modifier.padding(16.dp), color = colors.ink
                    )
                }
                items(shown, key = { it.value.id }) { (index, entry) ->
                    val track = entry.track
                    val active = entry.id == currentId
                    val select = if (selecting) entry.id in selectedIds else null
                    val onClick = {
                        if (selecting) {
                            selectedIds = if (entry.id in selectedIds) selectedIds - entry.id else selectedIds + entry.id
                        } else if (active) model.toggle()
                        else model.playEntries(shown.map { it.value }, entry.id)
                    }
                    val more: @Composable () -> Unit = {
                        TrackMenu(track, model, saved, colors, open, downloaded = (track.id in downloaded).takeIf { playlist })
                    }
                    val key = libraryKey(LibraryKind.Track, track.id)
                    when {
                        artist -> ArtistPopularTrackItem(track, index + 1, active, playback.playing, key in saved,
                            colors, onClick, { model.save(key, track) }, more)
                        playlist -> PlaylistTrackItem(track, index + 1, active, playback.playing, track.id in downloaded,
                            select, colors, onClick, menu = more)
                        else -> AlbumTrackItem(track, index + 1, active, playback.playing, key in saved,
                            track.id in downloaded, select, colors, onClick, { model.save(key, track) },
                            { model.toggleSimulatedDownload(track.id) }, menu = more)
                    }
                }
                if (artist) {
                    item { SectionTitle(stringResource(R.string.albums_singles), colors) }
                    item {
                        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            model.catalog.records.filter { it.artist == record.artist }.forEach { release ->
                                Column(Modifier.fillMaxWidth(.48f)) {
                                    Cover(release, Modifier.fillMaxWidth().aspectRatio(1f).clearAndSetSemantics {}.clickable { open("record/${release.id}") })
                                    RecordCaption(release, "record/${release.id}", open, colors)
                                }
                            }
                        }
                    }
                }
            }
        }
        AdaptiveCollapsingHeader(
            if (artist) record.artist else record.name,
            colors,
            back,
            header,
            textAlign = if (artist) androidx.compose.ui.text.style.TextAlign.Start else androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}

@Composable
internal fun ArtistTracks(
    record: Record, model: MusicModel, playback: Playback, saved: Set<String>, colors: Tones,
    back: () -> Unit, open: (String) -> Unit
) {
    val entries = remember(record) { model.catalog.entriesFor(record) }
    val activeId = activeEntryId(entries, playback)
    val edge = LocalSurfaceContinuity.current
    val list = rememberLazyListState()
    Column(Modifier.fillMaxSize().background(colors.surface).padding(top = edge.top)) {
        ContentTopBar(stringResource(R.string.popular_songs), colors, back)
        LazyColumn(Modifier.scrollAwareContinuity(list), state = list, contentPadding = edge.padding(top = 0.dp)) {
            itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                val track = entry.track
                val active = entry.id == activeId
                val key = libraryKey(LibraryKind.Track, track.id)
                ArtistPopularTrackItem(track, index + 1, active, playback.playing, key in saved, colors,
                    { if (active) model.toggle() else model.playEntries(entries, entry.id) }, { model.save(key, track) }) {
                    TrackMenu(track, model, saved, colors, open)
                }
            }
        }
    }
}

// MusicBrainz detail uses release metadata and the same visual hierarchy as the album screen.
@Composable
internal fun RemoteDetail(id: String, artist: Boolean, model: MusicModel, back: () -> Unit, open: (String) -> Unit, fallback: Tones) {
    val cacheKey = (if (artist) "artist:" else "release:") + id
    var state by remember(cacheKey) { mutableStateOf(model.remoteDetails[cacheKey]) }
    var request by remember(cacheKey) { mutableIntStateOf(0) }
    LaunchedEffect(cacheKey, request) {
        if (state != null) {
            QaAudit.cache("detail", "memory", true)
            return@LaunchedEffect
        }
        QaAudit.cache("detail", "memory", false)
        QaAudit.logical("detail")
        val source = model.remote
        val result = when {
            source == null -> CatalogResult.NotConfigured
            artist -> source.artistReleases(id, null, 25)
            else -> source.release(id)
        }
        if (result is CatalogResult.Success) model.remoteDetails[cacheKey] = result
        state = result
    }
    val loaded = (state as? CatalogResult.Success<*>)?.items
    val release = loaded?.firstOrNull() as? RemoteRelease
    val releases = if (artist) loaded.orEmpty().filterIsInstance<Record>() else emptyList()
    val known = model.remoteRecords[id]
    val record = release?.record?.let { it.copy(artworkUrl = known?.artworkUrl ?: it.artworkUrl) }
        ?: known ?: Record(id, "", "", "", ArtKey.Jade)
    val title = (if (artist) known?.artist ?: releases.firstOrNull()?.artist.orEmpty() else record.name)
        .ifBlank { stringResource(if (artist) R.string.unknown_artist else R.string.home_release_untitled) }
    val metadataOnly = stringResource(R.string.mb_metadata_only)
    val resolver = model.youtube.takeIf { model.realPlayback }
    val canResolve = resolver != null
    val scope = rememberCoroutineScope()
    var resolvingId by remember(cacheKey) { mutableStateOf<String?>(null) }
    var unavailableId by remember(cacheKey) { mutableStateOf<String?>(null) }
    var artistPage by remember(cacheKey) { mutableStateOf<CatalogResult<Record>?>(null) }
    var extraReleases by remember(cacheKey) { mutableStateOf(emptyList<Record>()) }
    var requestingPage by remember(cacheKey) { mutableStateOf(false) }
    val kind = if (artist) DetailKind.Artist else DetailKind.Album
    val palette = record.takeIf { it.artworkUrl != null } ?: releases.firstOrNull { it.artworkUrl != null }
    val colors = tones(palette, fallback)
    var heroLoaded by remember(record.artworkUrl) { mutableStateOf(false) }
    val subtitle = if (artist) "" else record.artist
    val credited = release?.artist
    val metadata = release?.let {
        listOf(it.date, it.type, pluralStringResource(R.plurals.track_count, it.entries.size, it.entries.size))
            .filter(String::isNotBlank).joinToString(" · ")
    }.orEmpty()
    EditorialDetail(title, kind, colors, back, photoLoaded = artist && heroLoaded, hero = { anchor ->
        EditorialHero(kind, title, colors, anchor, subtitle, metadata,
            hasArtwork = record.artworkUrl != null,
            onSubtitle = credited?.let { profile ->
                { model.remoteRecords[profile.id] = profile; open("mb-artist/${profile.id}") }
            }) { mod, radius ->
            PlaybackArtwork(
                record.art.takeIf { record.artworkUrl != null },
                mod, radius.dp, colors, record.artworkUrl,
                sharedKey = if (artist) null else "mb-record-$id",
                onLoaded = if (artist) ({ heroLoaded = true }) else null
            )
        }
    }) {
            if (loaded == null) item("estado") {
                when {
                    state == null -> Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.container)
                        Text(stringResource(R.string.mb_loading), color = colors.ink.copy(alpha = .78f), style = MaterialTheme.typography.bodySmall)
                    }
                    state == CatalogResult.Empty -> SourceNote(stringResource(R.string.no_results), colors)
                    state == CatalogResult.NotConfigured -> SourceNote(stringResource(R.string.state_unavailable), colors)
                    else -> ContentNotice(
                        stringResource(R.string.state_unavailable),
                        stringResource(if (state == CatalogResult.Offline) R.string.home_releases_offline else R.string.home_releases_error),
                        retry = { state = null; request++ },
                        colors = colors
                    )
                }
            }
            if (release != null) {
                item { SectionTitle(stringResource(R.string.songs), colors) }
                if (!canResolve) item { SourceNote(metadataOnly, colors) }
                itemsIndexed(release.entries, key = { _, entry -> entry.id }) { index, entry ->
                    val track = entry.track
                    ListItem(
                        modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 64.dp),
                        leadingContent = { Text((index + 1).toString().padStart(2, '0'), color = colors.ink.copy(alpha = .78f)) },
                        supportingContent = {
                            Text(track.artistLabel.ifBlank { stringResource(R.string.unknown_artist) },
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (track.seconds > 0) Text(track.durationLabel, color = colors.ink.copy(alpha = .78f))
                                if (resolver != null) {
                                    val label = stringResource(R.string.play_item, track.title)
                                    IconButton(
                                        enabled = resolvingId == null,
                                        onClick = {
                                            resolvingId = entry.id
                                            unavailableId = null
                                            scope.launch {
                                                try {
                                                    val query = listOf(track.title, track.artistLabel, record.name).joinToString(" ")
                                                    val results = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                                                        (resolver.searchTracks(query) as? CatalogResult.Success)?.items.orEmpty()
                                                    }.orEmpty()
                                                    val matched = matchingRecording(track, results)
                                                    if (matched == null) unavailableId = entry.id else model.play(listOf(matched))
                                                } finally {
                                                    resolvingId = null
                                                }
                                            }
                                        }
                                    ) {
                                        if (resolvingId == entry.id) CircularProgressIndicator(Modifier.size(18.dp), color = colors.accent, strokeWidth = 2.dp)
                                        else Icon(Icons.Default.PlayArrow, label)
                                    }
                                }
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent, headlineColor = colors.ink,
                            supportingColor = colors.ink.copy(alpha = .78f), trailingIconColor = colors.ink)
                    ) {
                        Text(track.title.ifBlank { stringResource(R.string.state_unavailable) },
                            maxLines = if (LocalDensity.current.fontScale >= 1.3f) 2 else 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp), thickness = androidx.compose.ui.unit.Dp.Hairline, color = colors.ink.copy(alpha = .14f))
                    if (unavailableId == entry.id) SourceNote(stringResource(R.string.track_unavailable, track.title), colors)
                }
            }
            if (releases.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.albums_singles), colors) }
                val discography = (releases + extraReleases).distinctBy(Record::id)
                items(discography.chunked(2), key = { row -> row.joinToString { it.id } }) { row ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { album ->
                            val route = "mb-record/${album.id}"
                            val openAlbum: (String) -> Unit = { model.remoteRecords[album.id] = album; open(it) }
                            Column(Modifier.weight(1f)) {
                                PlaybackArtwork(album.art.takeIf { album.artworkUrl != null },
                                    Modifier.fillMaxWidth().aspectRatio(1f).clickable { openAlbum(route) },
                                    14.dp, colors, album.artworkUrl, sharedKey = "mb-record-${album.id}")
                                RecordCaption(album, route, openAlbum, colors)
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                val next = when (artistPage) {
                    CatalogResult.Empty -> null
                    is CatalogResult.Success -> (artistPage as CatalogResult.Success).next
                    else -> (state as? CatalogResult.Success<*>)?.next
                }
                if (next != null) item("artist-releases-more") {
                    LaunchedEffect(next, requestingPage) {
                        val source = model.remote ?: return@LaunchedEffect
                        if (requestingPage) return@LaunchedEffect
                        requestingPage = true
                        try {
                            when (val page = source.artistReleases(id, next, 25)) {
                                is CatalogResult.Success -> {
                                    extraReleases = extraReleases + page.items
                                    artistPage = page
                                }
                                CatalogResult.Empty -> artistPage = page
                                else -> Unit
                            }
                        } finally {
                            requestingPage = false
                        }
                    }
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = colors.accent,
                            strokeWidth = 2.2.dp
                        )
                    }
                }
            }
    }
}
