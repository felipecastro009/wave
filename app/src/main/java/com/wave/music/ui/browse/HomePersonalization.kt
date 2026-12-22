package com.wave.music

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.Calendar
import java.util.Locale

internal enum class PersonalMixKind(
    private val darkStart: Color,
    private val darkEnd: Color,
    private val darkAccent: Color,
    private val lightStart: Color,
    private val lightEnd: Color,
    private val lightAccent: Color,
    val icon: ImageVector
) {
    Favorites(
        Color(0xFF4A1830), Color(0xFF1A0D18), Color(0xFFFF7AA2),
        Color(0xFFFCE4EC), Color(0xFFF7D1DF), Color(0xFFC2185B),
        Icons.Default.Favorite
    ),
    TopMonth(
        Color(0xFF163D4A), Color(0xFF0D1B24), Color(0xFF6CE5E8),
        Color(0xFFE0F3F7), Color(0xFFC8E7EE), Color(0xFF006D77),
        Icons.AutoMirrored.Filled.TrendingUp
    ),
    Rewind(
        Color(0xFF4A2E14), Color(0xFF1C130B), Color(0xFFF6B96B),
        Color(0xFFFDF0E1), Color(0xFFF6DFC2), Color(0xFFB45309),
        Icons.Default.History
    ),
    QuickRadio(
        Color(0xFF2B2252), Color(0xFF131126), Color(0xFFB39DFF),
        Color(0xFFEDE8FC), Color(0xFFDDD5F8), Color(0xFF5B3CC4),
        Icons.Default.AutoAwesome
    ),
    Playlists(
        Color(0xFF1D3B32), Color(0xFF0E1B18), Color(0xFF7BE0B8),
        Color(0xFFE2F5EC), Color(0xFFC9EAD9), Color(0xFF146C4B),
        Icons.AutoMirrored.Filled.QueueMusic
    );

    val startColor: Color get() = if (isAppLightTheme) lightStart else darkStart
    val endColor: Color get() = if (isAppLightTheme) lightEnd else darkEnd
    val accentColor: Color get() = if (isAppLightTheme) lightAccent else darkAccent
}

internal data class PersonalMixSummary(
    val tracks: List<Track>,
    val subtitle: String,
    val topArtist: String = "",
    val minutes: Int = 0
)

/**
 * Cohesive editorial artwork for Wave's personal mixes (Favorites, Top of the Month, Rewind, Quick Radio).
 * Matches the clean dark-tonal palette while giving instant visual consistency across shortcuts and hero cards.
 */
@Composable
internal fun EditorialMixCover(
    kind: PersonalMixKind,
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 14.dp,
    compact: Boolean = false
) {
    val inkColor = readableOn(kind.endColor)
    Box(
        modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(
                Brush.linearGradient(
                    0f to kind.startColor,
                    .65f to kind.endColor,
                    1f to if (isAppLightTheme) kind.endColor else Color(0xFF0E1015)
                )
            )
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(kind.accentColor.copy(alpha = .34f), Color.Transparent),
                    center = Offset(w * .82f, h * .18f),
                    radius = maxOf(w, h) * .72f
                ),
                center = Offset(w * .82f, h * .18f),
                radius = maxOf(w, h) * .72f
            )
            val stroke = Stroke(width = if (compact) 1.2.dp.toPx() else 1.5.dp.toPx())
            drawCircle(
                color = kind.accentColor.copy(alpha = .16f),
                radius = minOf(w, h) * .42f,
                center = Offset(w * .86f, h * .20f),
                style = stroke
            )
            if (!compact) {
                drawCircle(
                    color = kind.accentColor.copy(alpha = .10f),
                    radius = minOf(w, h) * .62f,
                    center = Offset(w * .86f, h * .20f),
                    style = stroke
                )
            }
        }
        if (compact) {
            Icon(
                kind.icon,
                contentDescription = null,
                tint = kind.accentColor,
                modifier = Modifier.align(Alignment.Center).size(22.dp)
            )
        } else {
            Column(
                Modifier.fillMaxSize().padding(14.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(kind.icon, contentDescription = null, tint = kind.accentColor, modifier = Modifier.size(16.dp))
                    Text(
                        "WAVE",
                        color = kind.accentColor.copy(alpha = .9f),
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.2.sp
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        title,
                        color = inkColor,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            subtitle,
                            color = inkColor.copy(alpha = .76f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/** Lightweight per-month play counter persisted in SharedPreferences (no Room schema migration needed). */
internal class MonthlyPlayStats(private val prefs: SharedPreferences) {
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile
    private var cachedMonth: String? = null
    @Volatile
    private var cachedCounts: Map<String, Int>? = null

    private fun currentMonthKey(): String {
        val cal = Calendar.getInstance()
        return String.format(Locale.ROOT, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    fun recordPlay(trackId: String) {
        val month = currentMonthKey()
        val counts = readCounts(month).toMutableMap()
        counts[trackId] = (counts[trackId] ?: 0) + 1
        val topEntries = counts.entries.sortedByDescending { it.value }.take(120)
        val trimmed = topEntries.associate { it.key to it.value }
        cachedMonth = month
        cachedCounts = trimmed
        val encoded = buildJsonObject {
            topEntries.forEach { (id, c) -> put(id, c) }
        }.toString()
        prefs.edit().putString("plays_$month", encoded).apply()
    }

    fun readCounts(month: String = currentMonthKey()): Map<String, Int> {
        if (cachedMonth == month) cachedCounts?.let { return it }
        val raw = prefs.getString("plays_$month", null) ?: run {
            cachedMonth = month
            cachedCounts = emptyMap()
            return emptyMap()
        }
        val parsed = runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            obj.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.content?.toIntOrNull()?.let { k to it } }.toMap()
        }.getOrDefault(emptyMap())
        cachedMonth = month
        cachedCounts = parsed
        return parsed
    }

    fun topOfMonth(history: List<Track>, favorites: List<Track>): List<Track> {
        val pool = (history + favorites).distinctBy(Track::id)
        if (pool.isEmpty()) return emptyList()
        val counts = readCounts()
        return pool.sortedWith(
            compareByDescending<Track> { counts[it.id] ?: 0 }
                .thenBy { history.indexOfFirst { h -> h.id == it.id }.let { idx -> if (idx < 0) Int.MAX_VALUE else idx } }
        ).take(15)
    }

    fun rewindMix(history: List<Track>, favorites: List<Track>): List<Track> {
        val recentIds = history.take(4).mapTo(mutableSetOf(), Track::id)
        val older = history.drop(4) + favorites.filter { it.id !in recentIds }
        val pool = older.ifEmpty { (favorites + history.reversed()) }.distinctBy(Track::id)
        return pool.take(15)
    }

    fun topOfMonthSummary(
        history: List<Track>,
        favorites: List<Track>,
        accountHistory: List<Track> = emptyList()
    ): PersonalMixSummary {
        val mergedHistory = (history + accountHistory).distinctBy(Track::id)
        val tracks = topOfMonth(mergedHistory, favorites)
        if (tracks.isEmpty()) return PersonalMixSummary(emptyList(), "")
        val lead = tracks.first()
        val mins = tracks.sumOf { if (it.seconds > 0) it.seconds else 210 } / 60
        val topArtist = tracks.map { it.artistLabel }.filter(String::isNotBlank)
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            ?: lead.artistLabel
        return PersonalMixSummary(tracks, lead.title, topArtist, mins)
    }

    fun retrospectiveSummary(
        history: List<Track>,
        favorites: List<Track>,
        accountHistory: List<Track> = emptyList(),
        quickPicks: List<Track> = emptyList()
    ): PersonalMixSummary {
        val mergedHistory = (history + accountHistory).distinctBy(Track::id)
        val base = rewindMix(mergedHistory, favorites)
        val merged = (base + accountHistory + quickPicks.filter { it.record.artworkUrl != null })
            .distinctBy(Track::id).take(20)
        if (merged.isEmpty()) return PersonalMixSummary(emptyList(), "")
        val mins = merged.sumOf { if (it.seconds > 0) it.seconds else 210 } / 60
        val lead = merged.first()
        return PersonalMixSummary(merged, lead.artistLabel.ifBlank { lead.title }, lead.artistLabel, mins)
    }
}

/** Zero-latency disk cache for RemoteHomeFeed so cold start renders real shelves immediately at 0ms. */
internal class HomeFeedDiskCache(context: Context) {
    private val cacheDir = context.cacheDir
    private val json = Json { ignoreUnknownKeys = true }

    private fun safeScope(scope: String): String =
        scope.ifBlank { "anonymous" }.replace(Regex("[^A-Za-z0-9_-]"), "_")

    private fun feedFile(scope: String) = File(cacheDir, "home_feed_v2_${safeScope(scope)}.json")

    private fun trackFile(scope: String, name: String) =
        File(cacheDir, "home_tracks_${name}_v2_${safeScope(scope)}.json")

    fun clear() {
        runCatching {
            // Only the cache files this class owns; downloads and local media are elsewhere.
            cacheDir.listFiles()
                ?.filter { it.name.startsWith("home_feed_") || it.name.startsWith("home_tracks_") }
                ?.forEach { it.delete() }
        }
    }

    fun loadTracks(scope: String, name: String): List<Track> = runCatching {
        val f = trackFile(scope, name)
        if (!f.exists()) return@runCatching emptyList()
        val arr = json.parseToJsonElement(f.readText()) as? JsonArray ?: return@runCatching emptyList()
        arr.mapNotNull { (decodeItem(it) as? RemoteHomeItem.Song)?.track }
    }.getOrDefault(emptyList())

    fun saveTracks(scope: String, name: String, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        runCatching {
            val f = trackFile(scope, name)
            val arr = buildJsonArray {
                tracks.take(30).forEach { add(encodeItem(RemoteHomeItem.Song(it))) }
            }
            f.writeText(arr.toString())
        }
    }

    fun load(scope: String): RemoteHomeFeed? = runCatching {
        val file = feedFile(scope)
        if (!file.exists()) return@runCatching null
        val root = json.parseToJsonElement(file.readText()).jsonObject
        val chips = root.arr("chips").orEmpty().mapNotNull { el ->
            val label = el.str("l")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            RemoteHomeChip(label, el.str("p"))
        }
        val shelves = root.arr("shelves").orEmpty().mapNotNull { el ->
            val title = el.str("t")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val strap = el.str("s")?.takeIf(String::isNotBlank)
            val isRows = el.str("r") == "1"
            val items = el.arr("i").orEmpty().mapNotNull(::decodeItem)
            if (items.isEmpty()) null else RemoteHomeShelf(title, strap, items, isRows)
        }
        if (shelves.isEmpty() && chips.isEmpty()) return@runCatching null
        val all = shelves.flatMap(RemoteHomeShelf::items)
        RemoteHomeFeed(
            chips = chips,
            shelves = shelves,
            releases = all.filterIsInstance<RemoteHomeItem.Album>().map { it.record }.distinctBy(Record::id).take(10),
            mixes = all.filterIsInstance<RemoteHomeItem.Playlist>().map { it.record }.distinctBy(Record::id).take(6),
            artists = all.filterIsInstance<RemoteHomeItem.Artist>().map { it.record }.distinctBy(Record::id).take(10),
            quickPicks = all.filterIsInstance<RemoteHomeItem.Song>().map { it.track }.distinctBy(Track::id).take(10)
        )
    }.getOrNull().also { QaAudit.cache("home_feed", "disk", it != null) }

    fun save(scope: String, feed: RemoteHomeFeed) {
        if (feed.shelves.isEmpty() && feed.chips.isEmpty()) return
        runCatching {
            val file = feedFile(scope)
            val obj = buildJsonObject {
                put("chips", buildJsonArray {
                    feed.chips.forEach { c ->
                        add(buildJsonObject {
                            put("l", c.label)
                            c.params?.let { put("p", it) }
                        })
                    }
                })
                put("shelves", buildJsonArray {
                    feed.shelves.take(6).forEach { s ->
                        add(buildJsonObject {
                            put("t", s.title)
                            s.strapline?.let { put("s", it) }
                            put("r", if (s.isSongRows) "1" else "0")
                            put("i", buildJsonArray { s.items.take(12).forEach { add(encodeItem(it)) } })
                        })
                    }
                })
            }
            file.writeText(obj.toString())
        }
    }

    private fun encodeItem(item: RemoteHomeItem): JsonObject = when (item) {
        is RemoteHomeItem.Song -> buildJsonObject {
            put("k", "s")
            put("id", item.track.id)
            put("t", item.track.title)
            put("a", item.track.artistLabel)
            put("al", item.track.record.name)
            put("aid", item.track.record.id)
            put("sec", item.track.seconds)
            item.track.record.artworkUrl?.let { put("u", it) }
        }
        is RemoteHomeItem.Album -> encodeRecord("al", item.record)
        is RemoteHomeItem.Playlist -> buildJsonObject {
            put("k", "p")
            put("id", item.record.id)
            put("n", item.record.name)
            put("a", item.record.artist)
            put("g", item.record.genre)
            item.record.artworkUrl?.let { put("u", it) }
            put("m", if (item.isMix) "1" else "0")
            item.seedVideoId?.let { put("sv", it) }
        }
        is RemoteHomeItem.Artist -> encodeRecord("ar", item.record)
    }

    private fun encodeRecord(kind: String, r: Record): JsonObject = buildJsonObject {
        put("k", kind)
        put("id", r.id)
        put("n", r.name)
        put("a", r.artist)
        put("g", r.genre)
        r.artworkUrl?.let { put("u", it) }
    }

    private fun decodeItem(el: kotlinx.serialization.json.JsonElement): RemoteHomeItem? {
        val kind = el.str("k") ?: return null
        val id = el.str("id")?.takeIf(String::isNotBlank) ?: return null
        val url = el.str("u")?.takeIf(String::isNotBlank) ?: return null
        return when (kind) {
            "s" -> {
                val title = el.str("t")?.takeIf(String::isNotBlank) ?: return null
                val artist = el.str("a").orEmpty()
                val album = el.str("al").orEmpty()
                val albumId = el.str("aid") ?: "ytm-album:$id"
                val sec = el.str("sec")?.toIntOrNull() ?: 0
                val rec = Record(albumId, album, artist, "", ArtKey.Night, url)
                val artists = artist.split(", ").filter(String::isNotBlank)
                RemoteHomeItem.Song(Track(id, title, rec, sec, artists, artwork = ArtKey.Night))
            }
            "al" -> RemoteHomeItem.Album(Record(id, el.str("n").orEmpty(), el.str("a").orEmpty(), el.str("g").orEmpty(), ArtKey.Night, url))
            "ar" -> RemoteHomeItem.Artist(Record(id, el.str("n").orEmpty(), el.str("a").orEmpty(), el.str("g").orEmpty(), ArtKey.Night, url))
            "p" -> RemoteHomeItem.Playlist(
                Record(id, el.str("n").orEmpty(), el.str("a").orEmpty(), el.str("g").orEmpty(), ArtKey.Night, url),
                isMix = el.str("m") == "1",
                seedVideoId = el.str("sv")
            )
            else -> null
        }
    }
}

@Composable
internal fun PersonalMixScreen(
    kind: PersonalMixKind,
    title: String,
    summary: PersonalMixSummary,
    model: MusicModel,
    playback: Playback,
    saved: Set<String>,
    back: () -> Unit,
    open: (String) -> Unit
) {
    val colors = Tones(
        surface = kind.endColor,
        container = kind.startColor,
        ink = readableOn(kind.startColor),
        accent = kind.accentColor,
        onAccent = readableOn(kind.accentColor)
    )
    val subtitleText = if (summary.minutes > 0) "${summary.subtitle} · ${stringResource(R.string.minutes, summary.minutes)}" else summary.subtitle
    val entries = remember(summary.tracks) {
        summary.tracks.mapIndexed { index, track -> TrackEntry("pmix-${kind.name}-$index-${track.id}", track) }
    }
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val downloading by model.downloadingProgress.collectAsStateWithLifecycle()
    EditorialDetail(
        title = title,
        kind = DetailKind.Playlist,
        colors = colors,
        back = back,
        hero = { titleModifier ->
            EditorialHero(
                kind = DetailKind.Playlist,
                title = title,
                colors = colors,
                titleModifier = titleModifier,
                subtitle = subtitleText,
                artwork = { mod, radius ->
                    EditorialMixCover(
                        kind = kind,
                        title = title,
                        subtitle = subtitleText,
                        modifier = mod,
                        cornerRadius = radius.dp,
                        compact = false
                    )
                }
            )
        }
    ) {
        if (entries.isNotEmpty()) {
            item("pmix-actions") {
                CollectionActions(model, entries, colors, playback)
            }
            itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                val track = entry.track
                val active = playback.queue.isNotEmpty() && playback.track.id == track.id
                PlaylistTrackItem(
                    track = track,
                    position = index + 1,
                    active = active,
                    playing = active && playback.playing,
                    downloaded = track.id in downloaded,
                    selection = null,
                    colors = colors,
                    onClick = { if (active) model.toggle() else model.playEntries(entries, entry.id) },
                    downloadProgress = downloading[track.id],
                    menu = { TrackMenu(track, model, saved, colors, open) }
                )
            }
        } else {
            item("pmix-empty") {
                ContentNotice(
                    stringResource(R.string.no_results),
                    stringResource(R.string.no_recommendations_hint),
                    colors = colors
                )
            }
        }
    }
}

internal data class StationSpec(
    val id: String,
    val paletteIndex: Int,
    val artistName: String,
    val subtitle: String,
    val seedTrack: Track,
    val leftArtworkUrl: String?,
    val rightArtworkUrl: String?
)

internal data class GenreSpec(
    val id: String,
    val title: String,
    val colorArgb: Long,
    val params: String?
)

@Composable
internal fun StationDetailScreen(
    spec: StationSpec,
    model: MusicModel,
    playback: Playback,
    saved: Set<String>,
    back: () -> Unit,
    open: (String) -> Unit
) {
    val palettes = if (isAppLightTheme) STATION_PALETTES_LIGHT else STATION_PALETTES_DARK
    val palette = palettes[spec.paletteIndex % palettes.size]
    val colors = if (isAppLightTheme) {
        contextualLight(palette.bgTop)
    } else {
        Tones(
            surface = palette.bgBottom,
            container = palette.bgTop,
            ink = Color.White,
            accent = palette.accent,
            onAccent = readableOn(palette.accent)
        )
    }
    val title = stringResource(R.string.station_of, spec.artistName)
    val source = PlayingFrom.of(title, "station/${spec.id}")
    val dislikedIds by model.dislikedTrackIds.collectAsStateWithLifecycle()
    val earlySkippedIds by model.sessionEarlySkippedIds.collectAsStateWithLifecycle()
    val excludedSuggestions = dislikedIds + earlySkippedIds
    var tracks by remember(spec.id) { androidx.compose.runtime.mutableStateOf(listOf(spec.seedTrack)) }
    var loading by remember(spec.id) { androidx.compose.runtime.mutableStateOf(true) }

    androidx.compose.runtime.LaunchedEffect(spec.id) {
        loading = true
        val seed = listOf(spec.seedTrack)
        val recs = model.youtube?.recommendations(spec.seedTrack.id).orEmpty()
        tracks = seed + recs.uniqueSuggestions(existing = seed, limit = 19, excludedIds = excludedSuggestions)
        loading = false
    }

    val visibleTracks = remember(tracks, excludedSuggestions) {
        // The manual seed is always kept; only automatic suggestions honour the negative filters.
        tracks.filterIndexed { index, track -> index == 0 || track.id !in excludedSuggestions }
    }
    val entries = remember(visibleTracks) {
        visibleTracks.mapIndexed { index, track -> TrackEntry("station-${spec.id}-$index-${track.id}", track) }
    }
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val downloading by model.downloadingProgress.collectAsStateWithLifecycle()

    EditorialDetail(
        title = title,
        kind = DetailKind.Playlist,
        colors = colors,
        back = back,
        hero = { titleModifier ->
            EditorialHero(
                kind = DetailKind.Playlist,
                title = title,
                colors = colors,
                titleModifier = titleModifier,
                subtitle = spec.subtitle,
                artwork = { mod, radius ->
                    StationHeroArtwork(
                        palette = palette,
                        artistName = spec.artistName,
                        centerArtworkUrl = spec.seedTrack.record.artworkUrl,
                        leftArtworkUrl = spec.leftArtworkUrl,
                        rightArtworkUrl = spec.rightArtworkUrl,
                        modifier = mod,
                        cornerRadius = radius.dp
                    )
                }
            )
        }
    ) {
        item("station-actions") {
            if (entries.isNotEmpty()) CollectionActions(model, entries, colors, playback, source = source)
        }
        itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
            val track = entry.track
            val active = playback.queue.isNotEmpty() && playback.track.id == track.id
            PlaylistTrackItem(
                track = track,
                position = index + 1,
                active = active,
                playing = active && playback.playing,
                downloaded = track.id in downloaded,
                selection = null,
                colors = colors,
                onClick = { if (active) model.toggle() else model.playEntriesFrom(source, entries, entry.id) },
                downloadProgress = downloading[track.id],
                menu = { TrackMenu(track, model, saved, colors, open) }
            )
        }
        if (loading) {
            item("station-loading") {
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    repeat(5) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            ShimmerBox(Modifier.size(48.dp), colors, RoundedCornerShape(RadiusTokens.thumb))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                ShimmerBox(Modifier.fillMaxWidth(.65f).height(13.dp), colors, RoundedCornerShape(6.dp))
                                ShimmerBox(Modifier.fillMaxWidth(.42f).height(11.dp), colors, RoundedCornerShape(5.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun GenreDetailScreen(
    spec: GenreSpec,
    model: MusicModel,
    playback: Playback,
    saved: Set<String>,
    back: () -> Unit,
    open: (String) -> Unit
) {
    val seedColor = Color(spec.colorArgb)
    val source = PlayingFrom.of(spec.title, "genre/${spec.id}")
    val colors = remember(spec.colorArgb, isAppLightTheme) {
        if (isAppLightTheme) contextualLight(seedColor) else contextual(seedColor, light = false)
    }
    var tracks by remember(spec.id) { androidx.compose.runtime.mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember(spec.id) { androidx.compose.runtime.mutableStateOf(true) }

    androidx.compose.runtime.LaunchedEffect(spec.id) {
        loading = true
        tracks = model.youtube?.genreTracks(spec.title, spec.params).orEmpty()
        loading = false
    }

    val entries = remember(tracks) {
        tracks.mapIndexed { index, track -> TrackEntry("genre-${spec.id}-$index-${track.id}", track) }
    }
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val downloading by model.downloadingProgress.collectAsStateWithLifecycle()

    EditorialDetail(
        title = spec.title,
        kind = DetailKind.Playlist,
        colors = colors,
        back = back,
        hero = { titleModifier ->
            EditorialHero(
                kind = DetailKind.Playlist,
                title = spec.title,
                colors = colors,
                titleModifier = titleModifier,
                subtitle = if (tracks.isNotEmpty()) {
                    androidx.compose.ui.res.pluralStringResource(R.plurals.track_count, tracks.size, tracks.size)
                } else {
                    stringResource(R.string.genres_moods)
                },
                artwork = { mod, radius ->
                    GenreHeroArtwork(
                        title = spec.title,
                        stripeColor = seedColor,
                        colors = colors,
                        leadArtworkUrl = tracks.firstOrNull()?.record?.artworkUrl,
                        modifier = mod,
                        cornerRadius = radius.dp
                    )
                }
            )
        }
    ) {
        if (entries.isNotEmpty()) {
            item("genre-actions") {
                CollectionActions(model, entries, colors, playback, source = source)
            }
            itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                val track = entry.track
                val active = playback.queue.isNotEmpty() && playback.track.id == track.id
                PlaylistTrackItem(
                    track = track,
                    position = index + 1,
                    active = active,
                    playing = active && playback.playing,
                    downloaded = track.id in downloaded,
                    selection = null,
                    colors = colors,
                    onClick = { if (active) model.toggle() else model.playEntriesFrom(source, entries, entry.id) },
                    downloadProgress = downloading[track.id],
                    menu = { TrackMenu(track, model, saved, colors, open) }
                )
            }
        } else if (loading) {
            item("genre-loading") {
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    repeat(6) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            ShimmerBox(Modifier.size(48.dp), colors, RoundedCornerShape(RadiusTokens.thumb))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                ShimmerBox(Modifier.fillMaxWidth(.68f).height(13.dp), colors, RoundedCornerShape(6.dp))
                                ShimmerBox(Modifier.fillMaxWidth(.44f).height(11.dp), colors, RoundedCornerShape(5.dp))
                            }
                        }
                    }
                }
            }
        } else {
            item("genre-empty") {
                ContentNotice(
                    stringResource(R.string.no_results),
                    stringResource(R.string.no_recommendations_hint),
                    colors = colors
                )
            }
        }
    }
}

private fun genreCoverRes(title: String): Int {
    val t = title.lowercase(Locale.ROOT)
    return when {
        t.contains("rock") || t.contains("metal") || t.contains("punk") || t.contains("alt") || t.contains("grunge") ->
            R.drawable.genre_cover_rock
        t.contains("eletr") || t.contains("electr") || t.contains("dance") || t.contains("edm") || t.contains("house") || t.contains("techno") || t.contains("club") || t.contains("festa") || t.contains("party") ->
            R.drawable.genre_cover_electronic
        t.contains("foco") || t.contains("focus") || t.contains("relax") || t.contains("chill") || t.contains("calm") || t.contains("dormir") || t.contains("sleep") || t.contains("clássic") || t.contains("classic") || t.contains("jazz") || t.contains("lo-fi") || t.contains("ambient") || t.contains("study") ->
            R.drawable.genre_cover_calm
        t.contains("pop") || t.contains("hip") || t.contains("rap") || t.contains("r&b") || t.contains("trap") || t.contains("funk") || t.contains("soul") || t.contains("k-pop") || t.contains("urban") ->
            R.drawable.genre_cover_urban
        t.contains("treino") || t.contains("workout") || t.contains("energ") || t.contains("samba") || t.contains("pagode") || t.contains("latin") || t.contains("regge") || t.contains("forró") || t.contains("axé") || t.contains("commute") ->
            R.drawable.genre_cover_energy
        t.contains("mpb") || t.contains("indie") || t.contains("folk") || t.contains("acúst") || t.contains("acoust") || t.contains("sertanej") || t.contains("country") || t.contains("blues") || t.contains("gospel") || t.contains("romanc") ->
            R.drawable.genre_cover_acoustic
        else -> {
            val pool = intArrayOf(
                R.drawable.genre_cover_electronic,
                R.drawable.genre_cover_acoustic,
                R.drawable.genre_cover_rock,
                R.drawable.genre_cover_calm,
                R.drawable.genre_cover_urban,
                R.drawable.genre_cover_energy
            )
            pool[(t.hashCode() and 0x7fffffff) % pool.size]
        }
    }
}

@Composable
private fun GenreHeroArtwork(
    title: String,
    stripeColor: Color,
    colors: Tones,
    leadArtworkUrl: String?,
    modifier: Modifier,
    cornerRadius: Dp
) {
    val shape = RoundedCornerShape(cornerRadius)
    val coverRes = remember(title) { genreCoverRes(title) }
    Box(
        modifier
            .clip(shape)
            .background(NeutralDark.surface)
            .border(1.dp, Color.White.copy(alpha = .12f), shape)
    ) {
        androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(coverRes),
            contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = .08f),
                    0.50f to Color.Black.copy(alpha = .24f),
                    1f to Color.Black.copy(alpha = .76f)
                )
            )
        )
        // Signature vertical color bar matching the Search badge
        Box(
            Modifier.align(Alignment.CenterStart)
                .fillMaxHeight()
                .width(7.dp)
                .background(stripeColor)
        )
    }
}
