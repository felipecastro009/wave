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
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.async
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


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
    var showCreateFolderDialog by rememberSaveable { mutableStateOf(false) }
    var selectedFolderId by rememberSaveable { mutableStateOf<Long?>(null) }
    var busyFolderId by remember { mutableStateOf<Long?>(null) }
    val folderScope = rememberCoroutineScope()

    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val playlistFolders by model.playlistFolders.collectAsStateWithLifecycle()
    val signedIn = model.ytmSession?.signedIn?.collectAsStateWithLifecycle()?.value == true
    val ytmPlaylists by model.accountPlaylists.collectAsStateWithLifecycle()
    val ytmAlbums by model.accountAlbums.collectAsStateWithLifecycle()
    val ytmArtists by model.accountArtists.collectAsStateWithLifecycle()
    val listeningInsights by model.listeningInsights.collectAsStateWithLifecycle()
    val historyTracks by model.listeningHistory.collectAsStateWithLifecycle(initialValue = emptyList())
    var artistScope by rememberSaveable { mutableStateOf(ArtistLibraryScope.All.name) }
    val selectedArtistScope = remember(artistScope) {
        runCatching { ArtistLibraryScope.valueOf(artistScope) }.getOrDefault(ArtistLibraryScope.All)
    }
    var albumScope by rememberSaveable { mutableStateOf(ArtistLibraryScope.All.name) }
    val selectedAlbumScope = remember(albumScope) {
        runCatching { ArtistLibraryScope.valueOf(albumScope) }.getOrDefault(ArtistLibraryScope.All)
    }
    val loadingLibrary by model.accountLibraryLoading.collectAsStateWithLifecycle()
    val savedTracks by model.savedTracks.collectAsStateWithLifecycle()
    val accountLikedSongs by model.accountLikedSongs.collectAsStateWithLifecycle()
    val likesComplete by model.likesComplete.collectAsStateWithLifecycle()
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
        // Kept as a gate on the block, not on the list. With the on-disk cache this call returns
        // immediately after a fresh seed, so the fast path costs nothing; and while the pages are
        // still arriving the block cannot promise a size for a collection it has not finished
        // reading — it showed "25 faixas · 120 MB" for a 1627-track button when it tried.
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
    // Seu acervo: com a chip "Tudo" o acervo mostra um grupo por tipo. Com uma chip de tipo ativa, a
    // chip já diz o tipo e um cabeçalho só repetiria a informação.
    val groupedAcervo = filter == "Tudo" && normalizedQuery.isEmpty()
    LaunchedEffect(filter) {
        if (list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0) {
            list.scrollToItem(0)
        }
    }
    val recordPlaylists = remember(visibleRecords) { visibleRecords.filter { it.id == "mostarda" } }
    val recordAlbums = remember(visibleRecords) { visibleRecords.filter { it.id != "mostarda" } }
    val playlistGroupCount = visiblePlaylists.size + visibleYtmPlaylists.size + recordPlaylists.size
    val hybridAlbumsAll = remember(historyTracks, ytmAlbums, recordAlbums) {
        buildHybridLibraryAlbums(
            historyTracks = historyTracks,
            savedYtmAlbums = ytmAlbums,
            savedRecordAlbums = recordAlbums
        )
    }
    val visibleHybridAlbums = remember(filter, selectedAlbumScope, alphabetical, normalizedQuery, hybridAlbumsAll) {
        when (filter) {
            "Tudo" -> hybridAlbumsAll.filter { matches(it.title, it.artist) }
            "Álbuns" -> filterHybridLibraryAlbums(hybridAlbumsAll, selectedAlbumScope)
                .filter { matches(it.title, it.artist) }
                .let { list -> if (alphabetical) list.sortedBy { it.title.lowercase() } else list }
            else -> emptyList()
        }
    }
    val albumGroupCount = if (filter == "Álbuns") visibleHybridAlbums.size else hybridAlbumsAll.size
    fun openHybridAlbum(album: HybridLibraryAlbum) {
        when {
            album.isSaved && album.isLocalRecord -> open("record/${album.record.id}")
            album.isSaved || album.isNavigableYtmAlbum -> {
                model.remoteRecords[album.record.id] = album.record
                open("ytm-album/${album.record.id}")
            }
            else -> {
                searchQuery = album.title
                filter = "Tudo"
            }
        }
    }
    val hybridArtistsAll = remember(
        listeningInsights.topArtists,
        historyTracks,
        ytmArtists,
        model.realPlayback,
        model.catalog.records,
        saved,
        ytmAlbums
    ) {
        val savedLocal = model.catalog.records
            .filter { !model.realPlayback && libraryKey(LibraryKind.Artist, it.artist) in saved }
            .distinctBy { it.artist }
        buildHybridLibraryArtists(
            topArtists = listeningInsights.topArtists,
            historyTracks = historyTracks,
            savedYtmArtists = ytmArtists,
            savedLocalArtists = savedLocal,
            savedYtmAlbums = ytmAlbums
        )
    }
    val visibleHybridArtists = remember(filter, selectedArtistScope, alphabetical, normalizedQuery, hybridArtistsAll) {
        when (filter) {
            "Tudo" -> hybridArtistsAll.filter { matches(it.displayName) }
            "Artistas" -> filterHybridLibraryArtists(hybridArtistsAll, selectedArtistScope)
                .filter { matches(it.displayName) }
                .let { list -> if (alphabetical) list.sortedBy { it.displayName.lowercase() } else list }
            else -> emptyList()
        }
    }
    val artistGroupCount = if (filter == "Artistas") visibleHybridArtists.size else hybridArtistsAll.size
    fun openHybridArtist(artist: HybridLibraryArtist) {
        when {
            artist.record != null && artist.isLocalRecord -> open("artist/${artist.record.id}")
            artist.record != null -> {
                model.remoteRecords[artist.record.id] = artist.record
                open("ytm-artist/${artist.record.id}")
            }
            artist.fallbackAlbumId != null -> open("ytm-album/${artist.fallbackAlbumId}")
            else -> {
                searchQuery = artist.displayName
                filter = "Tudo"
            }
        }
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
            shape = RoundedCornerShape(topStart = SpacingTokens.x28, topEnd = SpacingTokens.x28)
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = SpacingTokens.x20)
                    .padding(bottom = SpacingTokens.x24),
                verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(SpacingTokens.x16))
                        .clickable {
                            showAddMenu = false
                            newPlaylistName = ""
                            showNewPlaylistDialog = true
                        }
                        .padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x10),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
                ) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(SpacingTokens.x12)).background(accent.copy(alpha = .14f)),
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
                        .clip(RoundedCornerShape(SpacingTokens.x16))
                        .clickable {
                            showAddMenu = false
                            showSpotifyImport = true
                        }
                        .padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x10),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
                ) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(SpacingTokens.x12)).background(accent.copy(alpha = .14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.LibraryMusic, null, Modifier.size(22.dp), accent)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.spotify_import_title), color = Neutral.ink, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                        Text(stringResource(R.string.spotify_import_card_subtitle), color = NeutralMuted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(SpacingTokens.x16))
                        .clickable {
                            showAddMenu = false
                            showCreateFolderDialog = true
                        }
                        .padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x10),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
                ) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(SpacingTokens.x12)).background(accent.copy(alpha = .14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.CreateNewFolder, null, Modifier.size(22.dp), accent)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.playlist_folder_new), color = Neutral.ink, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                        Text(stringResource(R.string.playlist_folder_empty_body), color = NeutralMuted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    if (showCreateFolderDialog) {
        FolderNameDialog(
            creating = true,
            onDismiss = { showCreateFolderDialog = false },
            onSave = { folderName ->
                showCreateFolderDialog = false
                model.createPlaylistFolder(folderName) { id -> selectedFolderId = id }
            }
        )
    }
    val activeFolder = selectedFolderId?.let { id -> playlistFolders.firstOrNull { it.id == id } }
    if (activeFolder != null) {
        FolderDetailSheet(
            folder = activeFolder,
            model = model,
            localPlaylists = playlists,
            ytmPlaylists = ytmPlaylists,
            busy = busyFolderId == activeFolder.id,
            onPlay = { shuffle ->
                if (busyFolderId != null) return@FolderDetailSheet
                busyFolderId = activeFolder.id
                folderScope.launch {
                    try {
                        val started = model.playPlaylistFolder(activeFolder, shuffle)
                        if (started) selectedFolderId = null
                    } finally {
                        busyFolderId = null
                    }
                }
            },
            onOpenPlaylist = { member ->
                selectedFolderId = null
                when (member) {
                    is com.wave.music.FolderMember.Local -> open("local-playlist/${member.playlist.id}")
                    is com.wave.music.FolderMember.Remote -> {
                        model.remoteRecords[member.record.id] = member.record
                        open("ytm-playlist/${member.record.id}")
                    }
                    is com.wave.music.FolderMember.Missing -> Unit
                }
            },
            onDismiss = { selectedFolderId = null }
        )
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
        // A 1627-row collection needs a way to reach the end that is not minutes of flicking.
        ListScrubber(
            listState = subList,
            count = filteredTracks.size,
            alphabetical = alphabetical,
            labelAt = { filteredTracks[it].title },
            modifier = Modifier
                .align(Alignment.CenterEnd)
                // Below the status bar: the thumb at the top of the track was landing on the
                // battery icon and reading as a system artifact.
                .statusBarsPadding()
                .padding(top = 8.dp, bottom = 96.dp)
                .zIndex(1f)
        )
        LazyColumn(
            Modifier.fillMaxSize().scrollAwareContinuity(subList),
            state = subList,
            contentPadding = edge.padding(bottom = edge.bottom + SpacingTokens.x24),
            // 8dp, not the 4dp of every other list: this drill-in carries a card above its tracks,
            // and at 4dp the block and the first row read as one crowded stack. Felipe asked for
            // the air on the OPPO (2026-12-25); the frame "Opção 1" in the Sheet canvas recorded it.
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
        ) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(start = SpacingTokens.x12, end = SpacingTokens.x20, top = SpacingTokens.x12, bottom = SpacingTokens.x8),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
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
                            modifier = Modifier.heightIn(min = SpacingTokens.x48)
                        ) {
                            Icon(StrokeIcons.Shuffle, null, Modifier.size(SpacingTokens.x18))
                            Spacer(Modifier.width(SpacingTokens.x6))
                            Text(stringResource(R.string.shuffle))
                        }
                    }
                }
            }
            if (!isDownloads) {
                item("likes-offline") {
                    LikesOfflineBlock(model = model, likedTracks = tracks, loading = !likesComplete)
                }
            }
            if (isDownloads && model.realPlayback) {
                item("downloads-health-row") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x20, vertical = SpacingTokens.x4),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = { open("download-health") },
                            colors = ButtonDefaults.textButtonColors(contentColor = accent)
                        ) {
                            Icon(Icons.Default.HealthAndSafety, null, Modifier.size(SpacingTokens.x18))
                            Spacer(Modifier.width(SpacingTokens.x6))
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
                        Modifier.padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x20),
                        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
                    ) {
                        Text(stringResource(collectionEmpty), Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }, color = Neutral.ink,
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
                                    Modifier.padding(end = SpacingTokens.x12).size(22.dp),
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
        recordPlaylists.size + visiblePlaylists.size +
        visibleYtmPlaylists.size + visibleHybridAlbums.size +
        visibleHybridArtists.size +
        visiblePodcastShows.size + visiblePodcastEpisodes.size
    val countPending = loadingLibrary && visibleYtmPlaylists.isEmpty() &&
        visibleYtmAlbums.isEmpty() && visibleYtmArtists.isEmpty()

    LazyColumn(
        Modifier.fillMaxSize().scrollAwareContinuity(list),
        state = list,
        contentPadding = edge.padding(bottom = edge.bottom + SpacingTokens.x24)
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
            // Keep all three bars together on "Tudo" so Curtidas never vanishes leaving two orphans.
            if (filter == "Tudo" || (normalizedQuery.isNotEmpty() && showLikedRow)) {
                val likedCount = favorites.size
                val likedSubtitle = pluralStringResource(R.plurals.library_liked_count, if (likedCount == 0) 2 else likedCount, likedCount)
                Column(
                    Modifier.fillMaxWidth().padding(
                        start = LibraryLayoutTokens.gutter,
                        end = LibraryLayoutTokens.gutter,
                        top = LibraryLayoutTokens.sectionGap
                    ),
                    verticalArrangement = Arrangement.spacedBy(LibraryLayoutTokens.relatedGap)
                ) {
                    if (showLikedRow) {
                        LibraryLikedShortcut(subtitle = likedSubtitle, onClick = { enterCollection("liked") })
                    }
                    if (filter == "Tudo") {
                        LibraryDownloadsShortcut(
                            onDownloads = { enterCollection("downloads") },
                            count = downloaded.size,
                            offlineSizeLabel = offlineSizeLabel
                        )
                        LibraryLocalFilesShortcut(onOpen = { open("local-files") })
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
                        .padding(SpacingTokens.x18),
                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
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
                                modifier = m.heightIn(min = SpacingTokens.x48),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = localTones.accent, contentColor = localTones.onAccent)
                            ) { Text(stringResource(R.string.library_connect_account), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        val local: @Composable (Modifier) -> Unit = { m ->
                            FilledTonalButton(
                                onClick = { showAddMenu = true },
                                modifier = m.heightIn(min = SpacingTokens.x48),
                                shape = CircleShape,
                                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Neutral.surfaceLow, contentColor = Neutral.ink)
                            ) { Text(stringResource(R.string.library_create_local), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        if (stack) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)) {
                                connect(Modifier.fillMaxWidth())
                                local(Modifier.fillMaxWidth())
                            }
                        } else {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)) {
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
                val shape = RoundedCornerShape(SpacingTokens.x14)
                Row(
                    Modifier.padding(start = SpacingTokens.x24, end = SpacingTokens.x24, top = SpacingTokens.x8).fillMaxWidth().heightIn(min = SpacingTokens.x48)
                        .clip(shape)
                        .background(accent.copy(alpha = .12f))
                        .clickable { enterCollection("downloads") }
                        .padding(horizontal = SpacingTokens.x14, vertical = SpacingTokens.x10),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                ) {
                    Icon(StrokeIcons.DownloadDone, null, Modifier.size(SpacingTokens.x18), accent)
                    Text(
                        stringResource(R.string.library_offline_only_banner),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
        if (filter in listOf("Tudo", "Playlists") && normalizedQuery.isEmpty() && playlistFolders.isNotEmpty()) {
            item("library-folders-section") {
                LibraryFoldersSection(
                    folders = playlistFolders,
                    localPlaylists = playlists,
                    ytmPlaylists = ytmPlaylists,
                    onCreate = { showCreateFolderDialog = true },
                    onOpen = { selectedFolderId = it.id }
                )
            }
        }
        if (groupedAcervo) {
            // Hub "Tudo": recent history first (circular row matching Artists), then artists,
            // albums carousel, and up to 4 playlists.
            val recentMusic = historyTracks.filterNot { it.isPodcast }.distinctBy { it.id }.take(16)
            if (recentMusic.isNotEmpty()) {
                item("hub-recent-header") {
                    LibraryHubSectionHeader(title = stringResource(R.string.queue_history))
                }
                item("hub-recent-carousel") {
                    LazyRow(
                        Modifier.fillMaxWidth().padding(top = SpacingTokens.x10).horizontalEdgeFade(),
                        contentPadding = PaddingValues(horizontal = LibraryLayoutTokens.gutter),
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                    ) {
                        items(recentMusic, key = { "hub-recent-${it.id}" }) { track ->
                            LibraryHubArtistCard(
                                name = track.title,
                                art = track.artwork ?: ArtKey.Night,
                                artworkUrl = track.record.artworkUrl,
                                onClick = { model.play(listOf(track)) }
                            )
                        }
                    }
                }
            }
            if (visibleHybridArtists.isNotEmpty()) {
                item("hub-artists-header") {
                    LibraryHubSectionHeader(
                        title = stringResource(R.string.artists),
                        count = hybridArtistsAll.size,
                        onSeeAll = { filter = "Artistas" }
                    )
                }
                item("hub-artists-carousel") {
                    LazyRow(
                        Modifier.fillMaxWidth().padding(top = SpacingTokens.x10).horizontalEdgeFade(),
                        contentPadding = PaddingValues(horizontal = LibraryLayoutTokens.gutter),
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                    ) {
                        items(visibleHybridArtists.take(16), key = { "hub-hybrid-artist-${it.key}" }) { artist ->
                            LibraryHubArtistCard(
                                name = artist.displayName,
                                art = artist.art,
                                artworkUrl = artist.artworkUrl,
                                onClick = { openHybridArtist(artist) }
                            )
                        }
                    }
                }
            }
            if (visibleHybridAlbums.isNotEmpty()) {
                item("hub-albums-header") {
                    LibraryHubSectionHeader(
                        title = stringResource(R.string.albums),
                        count = hybridAlbumsAll.size,
                        onSeeAll = { filter = "Álbuns" }
                    )
                }
                item("hub-albums-carousel") {
                    LazyRow(
                        Modifier.fillMaxWidth().padding(top = SpacingTokens.x10).horizontalEdgeFade(),
                        contentPadding = PaddingValues(horizontal = LibraryLayoutTokens.gutter),
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
                    ) {
                        items(visibleHybridAlbums.take(16), key = { "hub-hybrid-album-${it.key}" }) { album ->
                            LibraryHubAlbumCard(
                                title = album.title,
                                artist = album.artist,
                                art = album.art,
                                artworkUrl = album.artworkUrl,
                                onClick = { openHybridAlbum(album) }
                            )
                        }
                    }
                }
            }
            if (playlistGroupCount > 0) {
                item("hub-playlists-header") {
                    LibraryHubSectionHeader(
                        title = stringResource(R.string.playlists),
                        count = playlistGroupCount,
                        onSeeAll = if (playlistGroupCount > 4) ({ filter = "Playlists" }) else null
                    )
                }
                val hubLocal = visiblePlaylists.take(4)
                val remainingAfterLocal = (4 - hubLocal.size).coerceAtLeast(0)
                val hubRecord = recordPlaylists.take(remainingAfterLocal)
                val remainingAfterRecord = (remainingAfterLocal - hubRecord.size).coerceAtLeast(0)
                val hubYtm = visibleYtmPlaylists.take(remainingAfterRecord)
                items(hubLocal, key = { "hub-local-pl-${it.id}" }) { playlist ->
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
                                PlaybackArtwork(firstTrack.artwork, Modifier.size(56.dp), SpacingTokens.x14, Neutral, firstTrack.record.artworkUrl)
                            } else {
                                Box(
                                    Modifier.size(56.dp).clip(RoundedCornerShape(SpacingTokens.x14)).background(Neutral.container),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.LibraryMusic, null, Modifier.size(26.dp), NeutralMuted)
                                }
                            }
                        }
                    )
                }
                items(hubRecord, key = { "hub-rec-pl-${it.id}" }) { record ->
                    MisturaLibraryRow(
                        title = record.name,
                        subtitle = record.artist.ifBlank { null },
                        onClick = { open("record/${record.id}") },
                        artwork = {
                            PlaybackArtwork(record.art, Modifier.size(56.dp), SpacingTokens.x14, Neutral, record.artworkUrl)
                        }
                    )
                }
                items(hubYtm, key = { "hub-ytm-pl-${it.id}" }) { playlist ->
                    MisturaLibraryRow(
                        title = playlist.name,
                        subtitle = null,
                        onClick = {
                            model.remoteRecords[playlist.id] = playlist
                            open("ytm-playlist/${playlist.id}")
                        },
                        artwork = {
                            PlaybackArtwork(ArtKey.Night, Modifier.size(56.dp), SpacingTokens.x14, FloatingTokens.missingArtwork, playlist.artworkUrl)
                        }
                    )
                }
            }
        } else {
        item("library-meta-row") {
            val sectionTitle = when {
                normalizedQuery.isNotEmpty() -> stringResource(R.string.saved_items)
                filter == "Playlists" -> stringResource(R.string.playlists)
                filter == "Álbuns" -> stringResource(R.string.albums)
                filter == "Artistas" -> stringResource(R.string.artists)
                filter == "Podcasts" -> stringResource(R.string.nav_podcasts)
                else -> stringResource(R.string.studio_eyebrow_library)
            }
            LibraryHubFilterHeader(
                title = sectionTitle,
                count = if (countPending) null else totalCount,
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
                        PlaybackArtwork(firstTrack.artwork, Modifier.size(56.dp), SpacingTokens.x14, Neutral, firstTrack.record.artworkUrl)
                    } else {
                        Box(
                            Modifier.size(56.dp).clip(RoundedCornerShape(SpacingTokens.x14)).background(Neutral.container),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.LibraryMusic, null, Modifier.size(26.dp), NeutralMuted)
                        }
                    }
                }
            )
        }
        // Local saved catalog playlists (simulation mode)
        items(recordPlaylists, key = { "local-rec-${it.id}" }) { record ->
            MisturaLibraryRow(
                title = record.name,
                subtitle = if (filter == "Playlists") record.artist.ifBlank { null } else collectionSubtitle(record.artist, R.string.playlist_with, R.string.playlists),
                onClick = { open("record/${record.id}") },
                artwork = {
                    PlaybackArtwork(record.art, Modifier.size(56.dp), SpacingTokens.x14, Neutral, record.artworkUrl)
                }
            )
        }
        // Cloud playlists (YouTube Music account)
        items(visibleYtmPlaylists, key = { "cloud-ytm-playlist-${it.id}" }) { playlist ->
            // The remote owner often repeats across every user playlist; don't invent a count.
            MisturaLibraryRow(
                title = playlist.name,
                subtitle = if (filter == "Playlists") null else stringResource(R.string.playlists),
                onClick = {
                    model.remoteRecords[playlist.id] = playlist
                    open("ytm-playlist/${playlist.id}")
                },
                artwork = {
                    PlaybackArtwork(ArtKey.Night, Modifier.size(56.dp), SpacingTokens.x14, FloatingTokens.missingArtwork, playlist.artworkUrl)
                }
            )
        }
        if (filter == "Álbuns" && normalizedQuery.isEmpty()) {
            item("library-album-scope") {
                val scopes = listOf(
                    ArtistLibraryScope.All to R.string.library_artists_scope_all,
                    ArtistLibraryScope.Listened to R.string.library_artists_scope_listened,
                    ArtistLibraryScope.Saved to R.string.library_artists_scope_saved
                )
                LazyRow(
                    Modifier.fillMaxWidth().padding(top = SpacingTokens.x8, bottom = SpacingTokens.x6).selectableGroup().horizontalEdgeFade(),
                    contentPadding = PaddingValues(horizontal = LibraryLayoutTokens.gutter),
                    horizontalArrangement = Arrangement.spacedBy(LibraryLayoutTokens.relatedGap)
                ) {
                    items(scopes.size) { index ->
                        val (scope, labelRes) = scopes[index]
                        val active = selectedAlbumScope == scope
                        WaveChip(
                            label = stringResource(labelRes),
                            selected = active,
                            onClick = { albumScope = scope.name },
                            modifier = Modifier.heightIn(min = 40.dp).semantics { selected = active }
                        )
                    }
                }
            }
        }
        // Hybrid albums: recent listening_history + saved albums
        items(visibleHybridAlbums, key = { "lib-hybrid-album-${it.key}" }) { album ->
            val subtitle = when {
                filter == "Álbuns" -> album.artist.ifBlank { null }
                !album.isSaved && album.isListened -> album.artist.ifBlank { null }
                else -> collectionSubtitle(album.artist, R.string.album_with, R.string.albums)
            }
            MisturaLibraryRow(
                title = album.title,
                subtitle = subtitle,
                onClick = { openHybridAlbum(album) },
                artwork = {
                    PlaybackArtwork(album.art, Modifier.size(56.dp), SpacingTokens.x14, FloatingTokens.missingArtwork, album.artworkUrl)
                }
            )
        }
        if (filter == "Artistas" && normalizedQuery.isEmpty()) {
            item("library-artist-scope") {
                val scopes = listOf(
                    ArtistLibraryScope.All to R.string.library_artists_scope_all,
                    ArtistLibraryScope.Listened to R.string.library_artists_scope_listened,
                    ArtistLibraryScope.Saved to R.string.library_artists_scope_saved
                )
                LazyRow(
                    Modifier.fillMaxWidth().padding(top = SpacingTokens.x8, bottom = SpacingTokens.x6).selectableGroup().horizontalEdgeFade(),
                    contentPadding = PaddingValues(horizontal = LibraryLayoutTokens.gutter),
                    horizontalArrangement = Arrangement.spacedBy(LibraryLayoutTokens.relatedGap)
                ) {
                    items(scopes.size) { index ->
                        val (scope, labelRes) = scopes[index]
                        val active = selectedArtistScope == scope
                        WaveChip(
                            label = stringResource(labelRes),
                            selected = active,
                            onClick = { artistScope = scope.name },
                            modifier = Modifier.heightIn(min = 40.dp).semantics { selected = active }
                        )
                    }
                }
            }
        }
        // Hybrid artists: listened (play_events / UserTasteProfile) + saved
        items(visibleHybridArtists, key = { "lib-hybrid-artist-${it.key}" }) { artist ->
            val playLabel = if (artist.isListened) {
                pluralStringResource(R.plurals.library_artist_play_count, artist.playCount, artist.playCount)
            } else null
            val subtitle = when {
                filter == "Artistas" && artist.isListened -> playLabel
                filter == "Artistas" -> null
                artist.isListened -> playLabel
                else -> stringResource(R.string.artist)
            }
            MisturaLibraryRow(
                title = artist.displayName,
                subtitle = subtitle,
                onClick = { openHybridArtist(artist) },
                artwork = {
                    if (!artist.artworkUrl.isNullOrBlank()) {
                        PlaybackArtwork(artist.art, Modifier.size(56.dp), SpacingTokens.x28, FloatingTokens.missingArtwork, artist.artworkUrl)
                    } else {
                        val tone = LocalScreenTones.current
                        val initials = remember(artist.displayName) {
                            artist.displayName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.take(2)
                                .joinToString("") { it.first().uppercase() }.ifBlank { "?" }
                        }
                        Box(
                            Modifier.size(56.dp).clip(CircleShape).background(tone.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                initials,
                                color = tone.accentText,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }
                }
            )
        }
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
                            PlaybackArtwork(ArtKey.Focus, Modifier.size(56.dp), SpacingTokens.x14, FloatingTokens.missingArtwork, show.artworkUrl)
                        }
                    )
                }
            }
            item("lib-podcasts-explore") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x12),
                    horizontalArrangement = Arrangement.Start
                ) {
                    FilledTonalButton(
                        onClick = { open("podcasts") },
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = Neutral.container,
                            contentColor = Neutral.ink
                        ),
                        modifier = Modifier.heightIn(min = SpacingTokens.x48)
                    ) {
                        Icon(Icons.Default.Podcasts, null, Modifier.size(SpacingTokens.x18), tint = accent)
                        Spacer(Modifier.width(SpacingTokens.x8))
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
                Column(Modifier.padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x12), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x14)) {
                    repeat(4) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)) {
                            ShimmerBox(Modifier.size(56.dp), shape = RoundedCornerShape(SpacingTokens.x14))
                            Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)) {
                                ShimmerBox(Modifier.fillMaxWidth(.55f).height(SpacingTokens.x16), shape = RoundedCornerShape(SpacingTokens.x8))
                                ShimmerBox(Modifier.fillMaxWidth(.35f).height(SpacingTokens.x12), shape = RoundedCornerShape(SpacingTokens.x6))
                            }
                        }
                    }
                }
            }
        } else if (emptyContent) {
            item("library-empty") {
                Text(
                    stringResource(if (normalizedQuery.isNotEmpty()) R.string.no_results else R.string.library_empty),
                    Modifier.padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x20),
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
                .padding(horizontal = SpacingTokens.x24, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            artwork()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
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
                    style = WaveBodyCompact,
                    maxLines = if (largeFont) 2 else 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        // The divider starts after the artwork instead of cutting underneath it: gutter 24 +
        // artwork 56 + the row's 11 dp gap. It keeps the list reading as content, not as a table.
        HorizontalDivider(
            Modifier.padding(start = SpacingTokens.x24 + 56.dp + 11.dp, end = SpacingTokens.x24),
            color = Neutral.ink.copy(alpha = .08f)
        )
    }
}
