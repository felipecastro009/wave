package com.wave.music

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Recommend
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun UnavailableTrackDetail(back: () -> Unit) {
    val edge = LocalSurfaceContinuity.current
    Column(Modifier.fillMaxSize().background(Neutral.surface).padding(top = edge.top, bottom = edge.bottom)) {
        ContentTopBar(stringResource(R.string.state_unavailable), Neutral, back)
        ContentNotice(stringResource(R.string.no_results), stringResource(R.string.track_detail_unavailable))
    }
}

/** Subscriber/listener metadata is shown only when the label carries a real unit; a bare number is hidden. */
internal fun artistMetadataLabel(raw: String?): String {
    val text = raw?.trim().orEmpty()
    if (text.isBlank()) return ""
    val hasLetter = text.any(Char::isLetter)
    val hasDigit = text.any(Char::isDigit)
    return if (hasDigit && !hasLetter) "" else text
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RemoteArtistScreen(
    id: String,
    model: MusicModel,
    playback: Playback,
    saved: Set<String>,
    back: () -> Unit,
    open: (String) -> Unit,
    initial: RemoteArtistPage? = null,
    fallback: Tones = FloatingTokens.missingArtwork
) {
    val youtube = model.youtube
    if (youtube == null && initial == null) {
        UnavailableTrackDetail(back)
        return
    }
    var page by remember(id) { mutableStateOf(initial) }
    var loading by remember(id) { mutableStateOf(initial == null) }
    var failed by remember(id) { mutableStateOf(false) }
    var attempt by remember(id) { mutableIntStateOf(0) }
    var aboutExpanded by rememberSaveable(id) { mutableStateOf(false) }
    var optionsExpanded by remember(id) { mutableStateOf(false) }
    val selection = rememberTrackSelectionState()
    androidx.activity.compose.BackHandler(enabled = selection.isActive) { selection.clear() }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(id, attempt) {
        if (page != null && attempt == 0) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        failed = false
        when (val result = youtube?.artistPage(id)) {
            is CatalogResult.Success -> page = result.items.singleOrNull()
            else -> if (page == null) failed = true
        }
        loading = false
    }
    val cached = model.remoteRecords[id]
    val title = page?.name?.ifBlank { null }
        ?: cached?.artist?.ifBlank { null }
        ?: stringResource(R.string.unknown_artist)
    val source = PlayingFrom.of(title, "ytm-artist/$id")
    val heroUrl = page?.artworkUrl ?: cached?.artworkUrl
    var heroLoaded by remember(heroUrl) { mutableStateOf(false) }
    val paletteRecord = heroUrl?.let { Record(id, "", title, "", ArtKey.Night, it) }
        ?: page?.albums?.firstOrNull { it.artworkUrl != null }
    val colors = tones(paletteRecord, fallback)
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val excludedArtistKeys by model.excludedArtistKeys.collectAsStateWithLifecycle()
    val artistExcluded = remember(excludedArtistKeys, title) {
        val key = model.artistExclusionKey(title)
        key.isNotBlank() && key in excludedArtistKeys
    }
    val followKey = libraryKey(LibraryKind.Artist, title)
    val following = followKey in saved
    val artistLikedTracks = remember(page?.songs, saved) {
        page?.songs.orEmpty().filter { libraryKey(LibraryKind.Track, it.id) in saved }.distinctBy(Track::id)
    }
    val selectionPool = remember(page?.songs, artistLikedTracks) {
        (artistLikedTracks + page?.songs.orEmpty()).distinctBy(Track::id)
    }

    Box(Modifier.fillMaxSize()) {
        EditorialDetail(title, DetailKind.Artist, colors, back, photoLoaded = heroLoaded, hero = { anchor ->
            EditorialHero(
                kind = DetailKind.Artist,
                title = title,
                colors = colors,
                titleModifier = anchor,
                metadata = artistMetadataLabel(page?.subtitle).ifBlank {
                    artistMetadataLabel(cached?.genre).ifBlank { cached?.genre.orEmpty() }
                },
                eyebrow = stringResource(R.string.artist),
                hasArtwork = heroUrl != null
            ) { mod, radius ->
                PlaybackArtwork(
                    ArtKey.Night.takeIf { heroUrl != null },
                    mod, radius.dp, colors, heroUrl,
                    onLoaded = { heroLoaded = true },
                    contentAlignment = Alignment.TopCenter
                )
            }
        }) {
            val current = page
            if (loading) {
                item("loading") {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        repeat(4) {
                            ShimmerBox(Modifier.fillMaxWidth().height(56.dp), colors, RoundedCornerShape(14.dp))
                        }
                    }
                }
            } else if (failed || current == null) {
                item("error") {
                    ContentNotice(
                        stringResource(R.string.state_unavailable),
                        stringResource(R.string.track_detail_unavailable),
                        retry = { attempt++ },
                        colors = colors
                    )
                }
            } else {
                val hasSongs = current.songs.isNotEmpty() && model.realPlayback
                item("actions") {
                    val toggleFollow = {
                        haptics.performHapticFeedback(if (following) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                        model.save(followKey, remoteId = id)
                    }
                    val radio: (@Composable () -> Unit)? = if (hasSongs) {
                        {
                            Glyph(StrokeIcons.Radio, stringResource(R.string.radio), colors.strokeInk) {
                                model.playFrom(source, current.songs)
                            }
                        }
                    } else null
                    MusicActionGroup(
                        colors = colors,
                        saved = following,
                        play = toggleFollow,
                        save = null,
                        shuffle = if (hasSongs) ({ model.playFrom(source, current.songs.shuffled()) }) else null,
                        primaryLabel = stringResource(if (following) R.string.following else R.string.follow),
                        primaryIcon = if (following) StrokeIcons.Check else StrokeIcons.PersonAdd,
                        leading = radio,
                        more = {
                            Box {
                                IconButton(
                                    onClick = { optionsExpanded = true },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Default.MoreVert, stringResource(R.string.options_for, title), tint = colors.strokeInk)
                                }
                                DropdownMenu(
                                    expanded = optionsExpanded,
                                    onDismissRequest = { optionsExpanded = false },
                                    containerColor = colors.container
                                ) {
                                    if (hasSongs) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.artist_play_all), color = colors.ink) },
                                            leadingIcon = { Icon(Icons.Default.PlayArrow, null, tint = colors.ink) },
                                            onClick = {
                                                optionsExpanded = false
                                                model.playFrom(source, current.songs)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.artist_download_popular), color = colors.ink) },
                                            leadingIcon = { Icon(StrokeIcons.Download, null, tint = colors.ink) },
                                            onClick = {
                                                optionsExpanded = false
                                                model.downloadTracks(current.songs.take(15))
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(if (artistExcluded) R.string.artist_include else R.string.artist_exclude),
                                                color = colors.ink
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                if (artistExcluded) Icons.Default.Recommend else Icons.Default.DoNotDisturbOn,
                                                null,
                                                tint = colors.ink
                                            )
                                        },
                                        onClick = {
                                            optionsExpanded = false
                                            model.toggleExcludedArtist(title)
                                        }
                                    )
                                }
                            }
                        }
                    )
                }
                if (artistExcluded) {
                    item("excluded-notice") {
                        Text(
                            stringResource(R.string.artist_excluded_notice),
                            Modifier.padding(horizontal = 20.dp),
                            color = colors.ink.copy(alpha = .68f),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                val latestRelease = current.latestRelease
                if (latestRelease != null) {
                    item("latest-release") {
                        ArtistLatestReleaseCard(
                            release = latestRelease,
                            colors = colors,
                            isSingle = latestRelease in current.singles,
                            onClick = {
                                model.remoteRecords[latestRelease.id] = latestRelease
                                open("ytm-album/${latestRelease.id}")
                            }
                        )
                    }
                }
                if (artistLikedTracks.isNotEmpty() && model.realPlayback) {
                    item("artist-favorites-title") {
                        SectionTitle(stringResource(R.string.artist_favorites_section), colors)
                    }
                    itemsIndexed(artistLikedTracks.take(4), key = { _, song -> "artist-fav-${song.id}" }) { index, song ->
                        val active = playback.hasStarted && playback.track.id == song.id
                        val isSelected = selection.isSelected(song.id)
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .background(if (isSelected) colors.accent.copy(alpha = .16f) else androidx.compose.ui.graphics.Color.Transparent)
                                .combinedClickable(
                                    onClick = {
                                        if (selection.isActive) selection.toggle(song.id)
                                        else if (active) model.toggle()
                                        else model.playFrom(source, artistLikedTracks, song)
                                    },
                                    onLongClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        selection.start(song.id)
                                    }
                                )
                        ) {
                            ArtistPopularTrackItem(
                                song, index + 1, active, playback.playing, true, colors,
                                onClick = {
                                    if (selection.isActive) selection.toggle(song.id)
                                    else if (active) model.toggle()
                                    else model.playFrom(source, artistLikedTracks, song)
                                },
                                onFavorite = { model.save(libraryKey(LibraryKind.Track, song.id), song) }
                            ) {
                                if (selection.isActive) {
                                    Icon(
                                        if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                        null,
                                        Modifier.padding(end = 12.dp).size(22.dp),
                                        tint = if (isSelected) colors.accent else colors.ink.copy(alpha = .5f)
                                    )
                                } else {
                                    TrackMenu(song, model, saved, colors, open, song.id in downloaded)
                                }
                            }
                        }
                    }
                }
                if (hasSongs) {
                    val popularTracks = current.songs.take(24)
                    val pages = popularTracks.chunked(4)
                    item("songs-title") {
                        Row(
                            Modifier.fillMaxWidth().padding(end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.weight(1f)) {
                                SectionTitle(stringResource(R.string.popular_songs), colors)
                            }
                            TextButton(
                                onClick = { model.playFrom(source, current.songs) },
                                colors = ButtonDefaults.textButtonColors(contentColor = colors.accent)
                            ) {
                                Text(stringResource(R.string.artist_play_all))
                            }
                        }
                    }
                    item("songs-carousel") {
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val pageWidth = if (pages.size == 1) maxWidth - 24.dp else minOf(maxWidth - 48.dp, 400.dp)
                            val rowState = rememberLazyListState()
                            LazyRow(
                                state = rowState,
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                flingBehavior = rememberSnapFlingBehavior(rowState, SnapPosition.Start)
                            ) {
                                itemsIndexed(pages, key = { pageIndex, pageTracks -> "pop-page-$pageIndex-${pageTracks.first().id}" }) { pageIndex, pageTracks ->
                                    Column(Modifier.width(pageWidth)) {
                                        pageTracks.forEachIndexed { rowIndex, song ->
                                            val rank = pageIndex * 4 + rowIndex + 1
                                            val active = playback.hasStarted && playback.track.id == song.id
                                            val trackKey = libraryKey(LibraryKind.Track, song.id)
                                            val isSelected = selection.isSelected(song.id)
                                            val isDownloaded = song.id in downloaded
                                            val playCount = current.trackPlayCounts[song.id]
                                            ArtistPagedPopularRow(
                                                rank = rank,
                                                track = song,
                                                playCount = playCount,
                                                active = active,
                                                playing = playback.playing && active,
                                                downloaded = isDownloaded,
                                                selected = isSelected,
                                                selectionActive = selection.isActive,
                                                colors = colors,
                                                onClick = {
                                                    if (selection.isActive) selection.toggle(song.id)
                                                    else if (active) model.toggle()
                                                    else model.playFrom(source, current.songs, song)
                                                },
                                                onLongClick = {
                                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    selection.start(song.id)
                                                },
                                                menu = {
                                                    TrackMenu(song, model, saved, colors, open, isDownloaded)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (current.albums.isNotEmpty()) {
                    item("albums-title") { SectionTitle(stringResource(R.string.albums_singles), colors) }
                    item("albums-row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(current.albums, key = { "artist-album-${it.id}" }) { album ->
                                val route = "ytm-album/${album.id}"
                                val albumInteraction = remember { MutableInteractionSource() }
                                Column(
                                    Modifier.width(146.dp)
                                        .tactilePress(albumInteraction, .96f)
                                        .clickable(interactionSource = albumInteraction, indication = ripple()) {
                                            model.remoteRecords[album.id] = album
                                            open(route)
                                        }
                                ) {
                                    PlaybackArtwork(
                                        album.art.takeIf { album.artworkUrl != null },
                                        Modifier.fillMaxWidth().aspectRatio(1f),
                                        14.dp, colors, album.artworkUrl, sharedKey = "ytm-album-${album.id}"
                                    )
                                    RecordCaption(album, route, {
                                        model.remoteRecords[album.id] = album
                                        open(it)
                                    }, colors)
                                }
                            }
                        }
                    }
                }
                if (current.singles.isNotEmpty() && current.singles != current.albums) {
                    item("singles-title") { SectionTitle(stringResource(R.string.artist_singles_eps), colors) }
                    item("singles-row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(current.singles, key = { "artist-single-${it.id}" }) { single ->
                                val route = "ytm-album/${single.id}"
                                val singleInteraction = remember { MutableInteractionSource() }
                                Column(
                                    Modifier.width(146.dp)
                                        .tactilePress(singleInteraction, .96f)
                                        .clickable(interactionSource = singleInteraction, indication = ripple()) {
                                            model.remoteRecords[single.id] = single
                                            open(route)
                                        }
                                ) {
                                    PlaybackArtwork(
                                        single.art.takeIf { single.artworkUrl != null },
                                        Modifier.fillMaxWidth().aspectRatio(1f),
                                        14.dp, colors, single.artworkUrl, sharedKey = "ytm-album-${single.id}"
                                    )
                                    RecordCaption(single, route, {
                                        model.remoteRecords[single.id] = single
                                        open(it)
                                    }, colors)
                                }
                            }
                        }
                    }
                }
                if (current.description.isNotBlank()) {
                    item("about") {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(colors.container.copy(alpha = .72f))
                                .animateContentSize(MotionSystem.spatialSpec())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                title,
                                color = colors.ink,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                current.description,
                                color = colors.ink.copy(alpha = .78f),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = if (aboutExpanded) Int.MAX_VALUE else 4,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (current.description.length > 180) {
                                TextButton(
                                    onClick = { aboutExpanded = !aboutExpanded },
                                    colors = ButtonDefaults.textButtonColors(contentColor = colors.accent),
                                    contentPadding = PaddingValues(horizontal = 0.dp)
                                ) {
                                    Text(stringResource(if (aboutExpanded) R.string.show_less else R.string.see_all))
                                }
                            }
                        }
                    }
                }
                if (current.relatedArtists.isNotEmpty()) {
                    item("related-title") { SectionTitle(stringResource(R.string.artists), colors) }
                    item("related-row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(current.relatedArtists, key = { "related-${it.id}" }) { related ->
                                Column(
                                    Modifier.width(96.dp).clickable {
                                        model.remoteRecords[related.id] = related
                                        open("ytm-artist/${related.id}")
                                    },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    PlaybackArtwork(
                                        related.art.takeIf { related.artworkUrl != null },
                                        Modifier.size(84.dp).clip(CircleShape),
                                        42.dp, colors, related.artworkUrl,
                                        contentAlignment = Alignment.TopCenter
                                    )
                                    Text(
                                        related.artist,
                                        color = colors.ink,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        TrackSelectionActionBar(
            state = selection,
            pool = selectionPool,
            model = model,
            colors = colors,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

@Composable
private fun ArtistLatestReleaseCard(
    release: Record,
    colors: Tones,
    isSingle: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(22.dp)
    val sleeveShape = RoundedCornerShape(12.dp)
    val interaction = remember { MutableInteractionSource() }
    val year = remember(release.genre, release.artist) {
        Regex("""\b(19|20)\d{2}\b""").find(release.genre)?.value
            ?: Regex("""\b(19|20)\d{2}\b""").find(release.artist)?.value
            .orEmpty()
    }
    val typeLabel = when {
        Regex("""\bep\b""", RegexOption.IGNORE_CASE).containsMatchIn(release.genre) -> stringResource(R.string.artist_release_ep)
        isSingle -> stringResource(R.string.artist_release_single)
        else -> stringResource(R.string.artist_release_album)
    }
    val detail = listOf(typeLabel, year).filter(String::isNotBlank).joinToString(" · ")
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        lerp(colors.container, colors.accent, .18f),
                        colors.container.copy(alpha = .85f)
                    )
                )
            )
            .border(1.dp, colors.accent.copy(alpha = .24f), shape)
            .tactilePress(interaction, .98f)
            .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(width = 108.dp, height = 84.dp).padding(start = 2.dp)) {
            PlaybackArtwork(
                release.art.takeIf { release.artworkUrl != null },
                Modifier
                    .align(Alignment.CenterEnd)
                    .size(70.dp)
                    .graphicsLayer {
                        rotationZ = 8f
                        alpha = 0.52f
                        this.shape = sleeveShape
                        clip = true
                    },
                12.dp, colors, release.artworkUrl
            )
            PlaybackArtwork(
                release.art.takeIf { release.artworkUrl != null },
                Modifier
                    .align(Alignment.CenterStart)
                    .size(82.dp)
                    .graphicsLayer {
                        rotationZ = -4f
                        shadowElevation = 10.dp.toPx()
                        this.shape = sleeveShape
                        clip = true
                    },
                12.dp, colors, release.artworkUrl
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(colors.accent.copy(alpha = .18f))
                    .padding(horizontal = 9.dp, vertical = 3.dp)
            ) {
                Text(
                    stringResource(R.string.artist_latest_release),
                    color = colors.accent,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1
                )
            }
            Text(
                release.name,
                color = colors.ink,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (detail.isNotBlank()) {
                Text(
                    detail,
                    color = colors.ink.copy(alpha = .72f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ArtistPagedPopularRow(
    rank: Int,
    track: Track,
    playCount: String?,
    active: Boolean,
    playing: Boolean,
    downloaded: Boolean,
    selected: Boolean,
    selectionActive: Boolean,
    colors: Tones,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    menu: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    val subtitle = remember(playCount, track.durationLabel, track.seconds) {
        listOfNotNull(
            playCount?.takeIf(String::isNotBlank),
            track.durationLabel.takeIf { track.seconds > 0 }
        ).joinToString(" · ")
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(shape)
            .background(
                when {
                    selected -> colors.accent.copy(alpha = .18f)
                    active -> colors.accent.copy(alpha = .10f)
                    else -> androidx.compose.ui.graphics.Color.Transparent
                }
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TrackArtwork(track, colors, 48.dp)
        Text(
            rank.toString(),
            color = if (active) colors.accent else colors.ink.copy(alpha = .60f),
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            ),
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.width(24.dp)
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                track.title,
                color = if (active) colors.accent else colors.ink,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    color = colors.ink.copy(alpha = .66f),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (selectionActive) {
            Icon(
                if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                null,
                Modifier.size(22.dp),
                tint = if (selected) colors.accent else colors.ink.copy(alpha = .5f)
            )
        } else {
            if (downloaded) {
                Icon(StrokeIcons.DownloadDone, null, Modifier.size(16.dp), tint = colors.accent)
            }
            if (active) {
                Equalizer(playing, colors.accent)
            }
            menu()
        }
    }
}

/** Only an artist page with tracks and no albums shows the discography notice; album pages never do. */
internal fun discographyNoticeRes(
    artist: Boolean,
    loading: Boolean,
    hasTracks: Boolean,
    albumsEmpty: Boolean,
    failed: Boolean
): Int? = if (!loading && artist && hasTracks && albumsEmpty) {
    if (failed) R.string.discography_unavailable else R.string.discography_empty
} else null

@Composable
internal fun TrackDetails(
    track: Track, artist: Boolean, model: MusicModel, playback: Playback,
    saved: Set<String>, back: () -> Unit, open: (String) -> Unit
) {
    val credit = track.artists.firstOrNull { it.isNotBlank() } ?: track.record.artist
    val title = if (artist) credit else track.record.name.ifBlank { track.title }
    var resolved by remember(track, artist) { mutableStateOf<Record?>(null) }
    var sourceAlbum by remember(track, artist) { mutableStateOf<CatalogResult.Success<RemotePlaylist>?>(null) }
    var sourceArtist by remember(track, artist) { mutableStateOf<RemoteArtistPage?>(null) }
    var tracks by remember(track, artist) { mutableStateOf(listOf(track)) }
    var artistAlbums by remember(track, artist) { mutableStateOf(emptyList<Record>()) }
    var loading by remember(track, artist) { mutableStateOf(true) }
    var attempt by remember(track, artist) { mutableIntStateOf(0) }
    var artistLoadFailed by remember(track, artist) { mutableStateOf(false) }
    LaunchedEffect(track, artist, attempt) {
        loading = true
        artistLoadFailed = false
        val remote = model.remote
        val youtube = model.youtube
        if (artist && youtube != null) {
            val directId = youtube.artistIdFor(track.id)
            val result = when {
                directId != null -> youtube.artistPage(directId)
                credit.isNotBlank() -> youtube.resolveArtistPageByName(credit)
                else -> CatalogResult.Empty
            }
            if (result !is CatalogResult.Success && result !is CatalogResult.Empty) artistLoadFailed = true
            val page = (result as? CatalogResult.Success)?.items?.singleOrNull()
            if (page != null) {
                sourceArtist = page
                loading = false
                return@LaunchedEffect
            }
        }
        if (!artist && youtube != null) {
            val directAlbumId = youtube.albumIdFor(track.id)
                ?: track.record.id.takeIf { it.startsWith("MPREb_") }
            if (directAlbumId != null) {
                val result = youtube.playlist(directAlbumId) as? CatalogResult.Success
                val details = result?.items?.singleOrNull()
                if (result != null && details != null && details.entries.isNotEmpty()) {
                    sourceAlbum = result
                    resolved = details.record
                    loading = false
                    return@LaunchedEffect
                }
            }
        }
        if (artist && credit.isNotBlank() && remote != null) {
            val candidatesResult = remote.searchArtists(credit)
            if (candidatesResult !is CatalogResult.Success && candidatesResult !is CatalogResult.Empty) artistLoadFailed = true
            val candidates = (candidatesResult as? CatalogResult.Success)?.items.orEmpty()
            for (candidate in candidates.filter { sameMusicCredit(it.artist, credit) }.distinctBy(Record::id).take(2)) {
                val releases = remote.artistReleases(candidate.id, null, 25)
                if (releases !is CatalogResult.Success && releases !is CatalogResult.Empty) artistLoadFailed = true
                if (releases is CatalogResult.Success && releases.items.isNotEmpty()) {
                    model.remoteRecords[candidate.id] = candidate
                    model.remoteDetails["artist:${candidate.id}"] = releases
                    resolved = candidate
                    break
                }
            }
        } else if (!artist && title.isNotBlank() && credit.isNotBlank()) {
            val knownAlbum = track.record.name
            val query = if (knownAlbum.isBlank()) credit else "$credit $knownAlbum"
            val candidates = (youtube?.searchReleases(query) as? CatalogResult.Success)?.items.orEmpty()
                .filter { sameMusicCredit(it.artist, credit) && (knownAlbum.isBlank() || sameMusicCredit(it.name, knownAlbum)) }
                .distinctBy(Record::id)
            if (youtube != null) for (album in candidates.take(5)) {
                val result = youtube.playlist(album.id) as? CatalogResult.Success
                val details = result?.items?.singleOrNull()
                if (result != null && details != null && details.entries.isNotEmpty() &&
                    (details.entries.any { it.track.id == track.id } ||
                        matchingRecording(track, details.entries.map(TrackEntry::track)) != null)
                ) {
                    val record = details.record.copy(artworkUrl = details.record.artworkUrl ?: album.artworkUrl)
                    sourceAlbum = result.copy(items = listOf(details.copy(record = record)))
                    resolved = record
                    break
                }
            }
            if (resolved == null && remote != null) {
                val recordings = (remote.searchTracks("$credit ${track.title}") as? CatalogResult.Success)?.items.orEmpty()
                val edition = matchingRecording(track, recordings)?.record
                    ?.takeIf { it.id.isNotBlank() && it.name.isNotBlank() }
                if (edition != null) {
                    val result = remote.release(edition.id)
                    val details = (result as? CatalogResult.Success)?.items?.singleOrNull()
                    if (details != null && matchingRecording(track, details.entries.map(TrackEntry::track)) != null) {
                        model.remoteRecords[edition.id] = edition
                        model.remoteDetails["release:${edition.id}"] = result
                        resolved = edition
                    }
                }
            }
        }
        if (resolved == null && artist && credit.isNotBlank()) {
            val releasesResult = youtube?.searchReleases(credit)
            if (releasesResult != null && releasesResult !is CatalogResult.Success && releasesResult !is CatalogResult.Empty) {
                artistLoadFailed = true
            }
            val editions = (releasesResult as? CatalogResult.Success)?.items.orEmpty()
            artistAlbums = editions.filter { sameMusicCredit(it.artist, credit) }.distinctBy(Record::id)
            val result = youtube?.searchTracks(credit)
            if (result != null && result !is CatalogResult.Success && result !is CatalogResult.Empty) {
                artistLoadFailed = true
            }
            val listed = (result as? CatalogResult.Success)?.items.orEmpty().filter { candidate ->
                candidate.artists.any { sameMusicCredit(it, credit) }
            }
            tracks = (listOf(track) + listed).distinctBy(Track::id)
        }
        loading = false
    }
    val trackTones = tones(track.record.takeIf { it.artworkUrl != null }, FloatingTokens.missingArtwork)
    val downloadedIds by model.downloaded.collectAsStateWithLifecycle()
    sourceArtist?.let { artistPage ->
        RemoteArtistScreen(artistPage.id, model, playback, saved, back, open, initial = artistPage, fallback = trackTones)
        return
    }
    val item = resolved
    if (item != null) {
        val album = sourceAlbum
        if (album == null) RemoteDetail(item.id, artist, model, back, open, trackTones)
        else RemotePlaylistScreen(item.id, model, playback, saved, back, album = true, initial = album, fallback = trackTones, open = open)
        return
    }
    val name = title.ifBlank { track.title }
    val kind = if (artist) DetailKind.Artist else DetailKind.Album
    val palette = if (artist) artistAlbums.firstOrNull { it.artworkUrl != null } else track.record
    val colors = tones(palette?.takeIf { it.artworkUrl != null }, trackTones)
    EditorialDetail(name, kind, colors, back, hero = { anchor ->
        EditorialHero(
            kind, name, colors, anchor,
            subtitle = credit,
            metadata = if (artist && artistAlbums.isNotEmpty())
                androidx.compose.ui.res.pluralStringResource(R.plurals.track_count, tracks.size, tracks.size)
            else "",
            hasArtwork = !artist && track.record.artworkUrl != null
        ) { mod, radius ->
            PlaybackArtwork(track.artwork.takeUnless { artist }, mod, radius.dp, colors,
                track.record.artworkUrl.takeUnless { artist })
        }
    }) {
        item {
            if (loading) Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                repeat(4) {
                    ShimmerBox(Modifier.fillMaxWidth().height(56.dp), colors, RoundedCornerShape(14.dp))
                }
            } else if (tracks.isNotEmpty() && model.realPlayback) {
                val entries = remember(tracks) { tracks.map { TrackEntry("detail:${it.id}", it) } }
                val saveKey = libraryKey(LibraryKind.Album, track.record.id)
                CollectionActions(
                    model = model,
                    entries = entries,
                    colors = colors,
                    playback = playback,
                    isSaved = saveKey in saved,
                    onSave = {
                        model.save(saveKey, remoteId = track.record.id.takeIf {
                            it.startsWith("MPRE") || it.startsWith("OLAK5uy_")
                        })
                    }
                )
            }
        }
        // The discography notice belongs to an artist page with playable tracks. Album/track fallbacks
        // always have an empty artistAlbums list and must never show an availability error here.
        discographyNoticeRes(artist, loading, tracks.isNotEmpty(), artistAlbums.isEmpty(), artistLoadFailed)?.let { notice ->
            item {
                ContentNotice(
                    stringResource(notice),
                    stringResource(R.string.track_detail_unavailable),
                    retry = { attempt++ },
                    colors = colors
                )
            }
        }
        if (artistAlbums.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.albums_singles), colors) }
            items(artistAlbums.chunked(2), key = { row -> row.joinToString { it.id } }) { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { album ->
                        val route = "ytm-album/${album.id}"
                        Column(Modifier.weight(1f)) {
                            PlaybackArtwork(album.art.takeIf { album.artworkUrl != null },
                                Modifier.fillMaxWidth().aspectRatio(1f).clickable { open(route) },
                                14.dp, colors, album.artworkUrl, sharedKey = "ytm-album-${album.id}")
                            RecordCaption(album, route, open, colors)
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            item { SectionTitle(stringResource(R.string.songs), colors) }
        }
        items(tracks, key = Track::id) { song ->
            val active = playback.hasStarted && playback.track.id == song.id
            val rowTones = if (active) activeTrackTones(colors, tones(song.record)) else colors
            SearchTrackItem(song, active, playback.playing, song.id in downloadedIds, rowTones,
                { if (active) model.toggle() else model.play(tracks, song) }) {
                TrackMenu(song, model, saved, rowTones, open)
            }
        }
    }
}
