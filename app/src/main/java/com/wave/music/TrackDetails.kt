package com.wave.music

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.material3.ripple
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    val followKey = libraryKey(LibraryKind.Artist, title)
    val following = followKey in saved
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
                onLoaded = { heroLoaded = true }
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
                Box(Modifier.padding(vertical = 4.dp)) {
                    MusicActionGroup(
                        colors = colors,
                        saved = following,
                        play = toggleFollow,
                        save = null,
                        shuffle = if (hasSongs) ({ model.playFrom(source, current.songs.shuffled()) }) else null,
                        primaryLabel = stringResource(if (following) R.string.following else R.string.follow),
                        primaryIcon = if (following) StrokeIcons.Check else StrokeIcons.PersonAdd,
                        leading = radio
                    )
                }
            }
            if (hasSongs) {
                item("songs-title") { SectionTitle(stringResource(R.string.popular_songs), colors) }
                itemsIndexed(current.songs.take(25), key = { _, song -> "artist-song-${song.id}" }) { index, song ->
                    val active = playback.hasStarted && playback.track.id == song.id
                    val trackKey = libraryKey(LibraryKind.Track, song.id)
                    ArtistPopularTrackItem(
                        song, index + 1, active, playback.playing, trackKey in saved, colors,
                        onClick = { if (active) model.toggle() else model.playFrom(source, current.songs, song) },
                        onFavorite = { model.save(trackKey, song) }
                    ) {
                        TrackMenu(song, model, saved, colors, open, song.id in downloaded)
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
                                    42.dp, colors, related.artworkUrl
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
            SearchTrackItem(song, active, playback.playing, song.id in downloadedIds, colors,
                { if (active) model.toggle() else model.play(tracks, song) }) {
                TrackMenu(song, model, saved, colors, open)
            }
        }
    }
}
