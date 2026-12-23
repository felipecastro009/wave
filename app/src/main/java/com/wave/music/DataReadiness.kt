package com.wave.music

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

internal enum class ContentState { Loading, Skeleton, Content, Empty, Error, Partial, Unavailable }
internal enum class LyricsPresentation { Synced, Plain, Unavailable }
internal enum class HomeSection { Recent, Releases, Mixes, Artists, Tracks, Genres, ForYou }

internal class DemoFixtures(private val catalog: CatalogRepository) {
    val longTitle = catalog.tracks.first().copy(
        id = "fixture-long", title = "Uma travessia pela costa ao amanhecer (edição estendida, sessão instrumental e gravação ao vivo)",
        artists = listOf("Céu", "Silva Norte", "Lucas Veloso", "Coletivo Aurora"), seconds = 0
    )
    val missingArtwork = longTitle.copy(id = "fixture-no-art", title = "Maré sem retrato", artwork = null)
    val blue = longTitle.copy(id = "fixture-blue", title = "Luz azul do cais",
        record = catalog.records[2], artwork = ArtKey.Focus, seconds = 225)
    val short = longTitle.copy(id = "fixture-short", title = "Intervalo breve · 3 segundos", seconds = 3)

    fun tracks(size: Int) = List(size) { index ->
        val track = when (index % 7) {
            0 -> longTitle
            1 -> missingArtwork
            2 -> blue
            3 -> catalog.tracks.first { !it.available }
            else -> catalog.tracks[index % catalog.tracks.size]
        }
        TrackEntry("fixture-row-$index", track)
    }
}

internal object AdversarialCatalog : CatalogRepository {
    val longTitle = "Maré ".repeat(40)
    override val records = Catalog.records.mapIndexed { index, record ->
        when (index) {
            0 -> record.copy(name = longTitle, artist = "فنانون من شاطئ البحر")
            1 -> record.copy(name = "音楽と海の物語".repeat(12), artist = "海辺の演奏家")
            2 -> record.copy(name = "🎵🌊 ".repeat(25), artist = "Artista".repeat(30))
            else -> record.copy(name = "", artist = "")
        }
    }
    override val tracks = Catalog.tracks.mapIndexed { index, track ->
        val record = records.first { it.id == track.record.id }
        val adapted = track.copy(record = record, artists = listOf(record.artist).filter(String::isNotBlank))
        when (index) {
            0 -> adapted.copy(title = longTitle, artwork = null)
            1 -> adapted.copy(title = "PalavraSemEspaços".repeat(12))
            2 -> adapted.copy(title = "🎶🌊 ".repeat(30))
            3 -> adapted.copy(title = "夜明けの音楽".repeat(25))
            4 -> adapted.copy(title = "رحلة طويلة على الساحل ".repeat(10))
            Catalog.tracks.lastIndex -> adapted.copy(seconds = 0, artwork = null)
            else -> adapted
        }
    }

    override fun tracksFor(record: Record) = tracks.filter { it.record.id == record.id }
    override fun entriesFor(record: Record) = tracksFor(record).map { TrackEntry(it.id, it) }
    override fun matches(query: String, metadata: String) = textMatches(query, metadata)
    override fun search(query: String) = tracks.filter {
        matches(query, "${it.title} ${it.artistLabel} ${it.record.name}")
    }
}

@Composable
internal fun ContentNotice(
    title: String,
    message: String,
    retry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    colors: Tones = Neutral,
    actionLabel: String = stringResource(R.string.retry),
    action: (() -> Unit)? = retry
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = colors.ink, style = MaterialTheme.typography.titleLarge)
        Text(message, color = colors.ink.copy(alpha = .78f), style = MaterialTheme.typography.bodyMedium)
        if (action != null) TextButton(
            onClick = action,
            modifier = Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = colors.accent)
        ) { Text(actionLabel) }
    }
}

/**
 * Placeholder row for the track lists that are still loading.
 *
 * It used to be a second skeleton implementation with its own tone animation: no reduced-motion
 * guard, no viewport/lifecycle gating and no `stateDescription` for TalkBack. It is now built from
 * [ShimmerBox], which already owns all three. The row geometry is unchanged, and the row carries
 * one state description instead of one per bar.
 */
@Composable
internal fun TrackSkeleton() {
    val loading = stringResource(R.string.loading)
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = SpacingTokens.x16)
            .clearAndSetSemantics { stateDescription = loading },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        ShimmerBox(Modifier.size(44.dp), shape = RoundedCornerShape(RadiusTokens.thumb))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)) {
            ShimmerBox(Modifier.fillMaxWidth(.70f).height(16.dp), shape = RoundedCornerShape(SpacingTokens.x4))
            ShimmerBox(Modifier.fillMaxWidth(.47f).height(13.dp), shape = RoundedCornerShape(SpacingTokens.x4))
        }
        Spacer(Modifier.width(72.dp))
    }
}

@Composable
internal fun DataReadinessScreen(kind: String, model: MusicModel, playback: Playback, back: () -> Unit) {
    val playlist = kind == "playlist" || kind == "playlist-paged"
    val total = if (playlist) 500 else if (kind == "album") 120 else 8
    val entries = remember(total) { DemoFixtures(model.catalog).tracks(total) }
    var page by rememberSaveable(kind) { mutableIntStateOf(if (kind == "playlist-paged") 50 else total) }
    val initial = when (kind) {
        "loading" -> ContentState.Loading
        "skeleton" -> ContentState.Skeleton
        "empty" -> ContentState.Empty
        "error" -> ContentState.Error
        "partial" -> ContentState.Partial
        "unavailable" -> ContentState.Unavailable
        else -> ContentState.Content
    }
    var state by rememberSaveable(kind) { mutableStateOf(initial) }
    var pendingPage by rememberSaveable { mutableStateOf(false) }
    val saved by model.saved.collectAsStateWithLifecycle()
    val download by model.downloaded.collectAsStateWithLifecycle()
    LaunchedEffect(state) {
        if (state == ContentState.Loading || state == ContentState.Skeleton) {
            delay(if (kind == "loading" || kind == "skeleton") 5_000 else 1_300)
            state = ContentState.Content
        }
    }
    LaunchedEffect(pendingPage) {
        if (pendingPage) {
            delay(550)
            page = minOf(total, page + 50)
            pendingPage = false
        }
    }
    Column(Modifier.fillMaxSize()) {
        ContentTopBar(when (kind) {
            "playlist", "playlist-paged" -> "Playlist fictícia · 500 faixas"
            "album" -> "Álbum fictício · 120 faixas"
            "empty" -> "Biblioteca de teste"
            else -> "Catálogo de teste"
        }, Neutral, back)
        when (state) {
            ContentState.Loading -> ContentNotice("Carregando", "Conexão lenta simulada.")
            ContentState.Skeleton -> Column { repeat(6) { TrackSkeleton() } }
            ContentState.Empty -> ContentNotice("Biblioteca vazia", "As faixas salvas aparecerão aqui.")
            ContentState.Error -> ContentNotice("Catálogo temporariamente indisponível", "Erro recuperável simulado.",
                retry = { state = ContentState.Skeleton })
            ContentState.Unavailable -> ContentNotice("Conteúdo indisponível", "Este conteúdo não está disponível no catálogo.")
            ContentState.Content, ContentState.Partial -> LazyColumn {
                if (state == ContentState.Partial) item {
                    ContentNotice("Conteúdo parcial", "As faixas disponíveis ainda podem ser abertas.")
                }
                itemsIndexed(entries.take(page), key = { _, entry -> entry.id }) { index, entry ->
                    val row = entry.track
                    val selected = playback.hasStarted && playback.entryId == entry.id
                    val play = { if (selected) model.toggle() else model.playEntries(entries.take(page), entry.id) }
                    val controls: @Composable () -> Unit = {
                        TrackMenu(row, model, saved, Neutral, open = null, downloaded = row.id in download)
                    }
                    when (kind) {
                        "album" -> AlbumTrackItem(row, index + 1, selected, playback.playing,
                            libraryKey(LibraryKind.Track, row.id) in saved, row.id in download, null, Neutral, play,
                            { model.save(libraryKey(LibraryKind.Track, row.id), row) },
                            { model.toggleSimulatedDownload(row.id) }, menu = controls)
                        "playlist", "playlist-paged" -> PlaylistTrackItem(row, index + 1, selected,
                            playback.playing, row.id in download, null, Neutral, play, menu = controls)
                        else -> SearchTrackItem(row, selected, playback.playing, row.id in download,
                            if (selected) activeTrackTones(Neutral, tones(row.record)) else Neutral, play, controls)
                    }
                }
                if (page < total) item("pagination") {
                    if (pendingPage) TrackSkeleton()
                    else TextButton(onClick = { pendingPage = true }, Modifier.padding(16.dp)) {
                        Text(stringResource(R.string.load_more_progress, page, total))
                    }
                }
            }
        }
    }
}
