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
    val headerInset = if (artist) SpacingTokens.x0 else edge.top + DetailHeaderHeight
    Box(Modifier.fillMaxSize().background(
        Brush.verticalGradient(0f to colors.surface, .54f to colors.container, 1f to colors.surface)
    )) {
        Column(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().scrollAwareContinuity(state, elevatedHeader = DetailHeaderHeight, collapsingHeader = header),
                state = state, contentPadding = edge.padding(top = headerInset, bottom = edge.bottom + SpacingTokens.x8)) {
                val info: @Composable (Modifier) -> Unit = { modifier ->
                    Column(modifier.padding(horizontal = SpacingTokens.x16), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (playlist) Text(stringResource(R.string.editorial_playlist), Modifier.padding(top = heroLabelGap(playlist)),
                            color = colors.ink, style = MaterialTheme.typography.labelMedium)
                        Text(record.name, header.heroAnchor().padding(top = heroTitleGap(playlist)), color = colors.ink,
                            style = MaterialTheme.typography.headlineLarge)
                        Text(record.artist, color = colors.accent, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.clickable { open("artist/${record.id}") }
                                .heightIn(min = SpacingTokens.x48).wrapContentHeight(Alignment.CenterVertically))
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
                    BoxWithConstraints(Modifier.weight(1f).padding(horizontal = if (artist) SpacingTokens.x0 else SpacingTokens.x16),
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
                                Column(Modifier.align(Alignment.BottomStart).padding(start = SpacingTokens.x18, end = SpacingTokens.x18, bottom = SpacingTokens.x20)) {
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
                    Box(Modifier.padding(vertical = SpacingTokens.x8)) {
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
                                            shape = RoundedCornerShape(SpacingTokens.x18),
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
                                    shape = RoundedCornerShape(SpacingTokens.x18),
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
                    Row(Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x16), verticalAlignment = Alignment.CenterVertically) {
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
                        Modifier.padding(SpacingTokens.x16), color = colors.ink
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
                        Row(Modifier.padding(horizontal = SpacingTokens.x16), horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)) {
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
        LazyColumn(Modifier.scrollAwareContinuity(list), state = list, contentPadding = edge.padding(top = SpacingTokens.x0)) {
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
                        Modifier.fillMaxWidth().padding(SpacingTokens.x16),
                        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                    ) {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.container)
                        Text(stringResource(R.string.mb_loading), color = colors.ink.copy(alpha = .78f), style = MaterialTheme.typography.bodySmall)
                    }
                    // An empty answer can be a request that failed quietly: it gets the same
                    // retry affordance as the error case instead of a grey line with no way out.
                    state == CatalogResult.Empty -> ContentNotice(
                        stringResource(R.string.no_results),
                        stringResource(R.string.catalog_notice_search_retry),
                        retry = { state = null; request++ },
                        colors = colors
                    )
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
                        modifier = Modifier.padding(horizontal = SpacingTokens.x8).heightIn(min = 64.dp),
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
                                        if (resolvingId == entry.id) CircularProgressIndicator(Modifier.size(SpacingTokens.x18), color = colors.accent, strokeWidth = SpacingTokens.x2)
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
                    HorizontalDivider(Modifier.padding(horizontal = SpacingTokens.x20), thickness = androidx.compose.ui.unit.Dp.Hairline, color = colors.ink.copy(alpha = .14f))
                    if (unavailableId == entry.id) SourceNote(stringResource(R.string.track_unavailable, track.title), colors)
                }
            }
            if (releases.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.albums_singles), colors) }
                val discography = (releases + extraReleases).distinctBy(Record::id)
                items(discography.chunked(2), key = { row -> row.joinToString { it.id } }) { row ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x16), horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)) {
                        row.forEach { album ->
                            val route = "mb-record/${album.id}"
                            val openAlbum: (String) -> Unit = { model.remoteRecords[album.id] = album; open(it) }
                            Column(Modifier.weight(1f)) {
                                PlaybackArtwork(album.art.takeIf { album.artworkUrl != null },
                                    Modifier.fillMaxWidth().aspectRatio(1f).clickable { openAlbum(route) },
                                    SpacingTokens.x14, colors, album.artworkUrl, sharedKey = "mb-record-${album.id}")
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
                        Modifier.fillMaxWidth().padding(vertical = SpacingTokens.x18),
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
