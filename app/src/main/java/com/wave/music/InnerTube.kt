// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Wave
// Derived from Prism by Yigder (https://github.com/Yigder/Prism) at 38b926d082, GPL-3.0-or-later:
//   app/src/main/java/com/prism/music/data/innertube/Json.kt (text, runs, bestThumbnail, findFirst, findAll)
//   app/src/main/java/com/prism/music/data/innertube/InnerTube.kt (WEB_REMIX client, visitor/version bootstrap)
//   app/src/main/java/com/prism/music/data/innertube/Parser.kt (responsive, twoRow, panelVideo, shelves)
//   app/src/main/java/com/prism/music/data/innertube/YouTubeMusic.kt (search, artist, album, playlist, next)
// Adapted for Wave: pilot gated by BuildConfig.YTM_PILOT (currently enabled in release too; pending decision); anonymous by default, optional session cookie.
package com.wave.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

data class RemoteArtistPage(
    val id: String,
    val name: String,
    val artworkUrl: String?,
    val subtitle: String,
    val description: String,
    val songs: List<Track>,
    val albums: List<Record>,
    val relatedArtists: List<Record>,
    val singles: List<Record> = emptyList(),
    val latestRelease: Record? = null,
    val trackPlayCounts: Map<String, String> = emptyMap()
)

sealed interface RemoteHomeItem {
    val id: String
    data class Song(val track: Track) : RemoteHomeItem { override val id get() = track.id }
    data class Album(val record: Record) : RemoteHomeItem { override val id get() = record.id }
    data class Playlist(val record: Record, val isMix: Boolean = false, val seedVideoId: String? = null) : RemoteHomeItem { override val id get() = record.id }
    data class Artist(val record: Record) : RemoteHomeItem { override val id get() = record.id }
}

data class RemoteHomeChip(val label: String, val params: String? = null)

data class RemoteHomeShelf(
    val title: String,
    val strapline: String? = null,
    val items: List<RemoteHomeItem>,
    val isSongRows: Boolean = false,
    /** Language-independent id of the shelf's "more" destination (e.g. `FEmusic_new_releases_albums`), when the renderer exposes one. */
    val browseId: String? = null
)

/** Browse ids YouTube Music uses for the home sections [findHomeShelf] recognises without title keywords. */
object HomeShelfIds {
    val releases = setOf("FEmusic_new_releases_albums", "FEmusic_new_releases")
    val videos = setOf("FEmusic_new_releases_videos")
}

/** First shelf whose [RemoteHomeShelf.browseId] is in [browseIds], else the first whose title contains a keyword. */
fun findHomeShelf(shelves: List<RemoteHomeShelf>, browseIds: Set<String>, keywords: List<String>): RemoteHomeShelf? =
    shelves.firstOrNull { it.browseId != null && it.browseId in browseIds }
        ?: shelves.firstOrNull { shelf ->
            val lower = shelf.title.trim().lowercase()
            keywords.any { it in lower }
        }

data class RemoteHomeFeed(
    val chips: List<RemoteHomeChip> = emptyList(),
    val shelves: List<RemoteHomeShelf> = emptyList(),
    val releases: List<Record> = emptyList(),
    val mixes: List<Record> = emptyList(),
    val artists: List<Record> = emptyList(),
    val quickPicks: List<Track> = emptyList(),
    val continuation: String? = null,
    val loadFailed: Boolean = false
) {
    fun mergeWith(next: RemoteHomeFeed): RemoteHomeFeed {
        val mergedShelves = (shelves + next.shelves).distinctBy(RemoteHomeShelf::title)
        val mergedReleases = (releases + next.releases).distinctBy(Record::id).take(16)
        val mergedMixes = (mixes + next.mixes).distinctBy(Record::id).take(12)
        val mergedArtists = (artists + next.artists).distinctBy(Record::id).take(16)
        val mergedPicks = (quickPicks + next.quickPicks).distinctBy(Track::id).take(16)
        return copy(
            chips = chips.ifEmpty { next.chips },
            shelves = mergedShelves,
            releases = mergedReleases,
            mixes = mergedMixes,
            artists = mergedArtists,
            quickPicks = mergedPicks,
            continuation = next.continuation
        )
    }
}

internal fun JsonElement?.text(): String? {
    if (this !is JsonObject) return null
    this["simpleText"]?.let { return (it as? JsonPrimitive)?.content }
    val runs = this["runs"] as? JsonArray ?: return null
    return runs.joinToString("") { it.str("text") ?: "" }
}

internal fun JsonElement?.runs(): List<JsonObject> =
    arr("runs")?.mapNotNull { it as? JsonObject }.orEmpty()

internal fun JsonElement?.findFirst(key: String): JsonElement? {
    when (this) {
        is JsonObject -> {
            this[key]?.let { return it }
            for (v in values) v.findFirst(key)?.let { return it }
        }
        is JsonArray -> for (v in this) v.findFirst(key)?.let { return it }
        else -> {}
    }
    return null
}

internal fun JsonElement?.findAll(key: String, out: MutableList<JsonObject> = mutableListOf()): List<JsonObject> {
    when (this) {
        is JsonObject -> for ((k, v) in this) {
            if (k == key && v is JsonObject) out.add(v) else v.findAll(key, out)
        }
        is JsonArray -> for (v in this) v.findAll(key, out)
        else -> {}
    }
    return out
}

internal fun JsonElement?.bestInnerTubeThumbnail(): String? {
    val list = findFirst("thumbnails") as? JsonArray ?: return null
    val ranked = list.mapNotNull { el ->
        val url = el.str("url")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val w = el.str("width")?.toIntOrNull() ?: 0
        url to w
    }
    return bestThumbnail(ranked) ?: list.lastOrNull().str("url")
}

internal fun parseDurationSeconds(text: String?): Int {
    if (text.isNullOrBlank()) return 0
    val parts = text.trim().split(":").map { it.toIntOrNull() ?: return 0 }
    return when (parts.size) {
        2 -> parts[0] * 60 + parts[1]
        3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
        else -> 0
    }
}

internal object InnerTubeParser {
    private const val ARTIST = "MUSIC_PAGE_TYPE_ARTIST"
    private const val CHANNEL = "MUSIC_PAGE_TYPE_USER_CHANNEL"
    private const val LIBRARY_ARTIST = "MUSIC_PAGE_TYPE_LIBRARY_ARTIST"
    private const val ALBUM = "MUSIC_PAGE_TYPE_ALBUM"
    private const val PLAYLIST = "MUSIC_PAGE_TYPE_PLAYLIST"
    private const val PODCAST = "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE"

    private val durationRegex = Regex("^\\d{1,2}(:\\d{2}){1,2}$")
    private val typeWords = setOf(
        "song", "video", "album", "single", "ep", "artist", "playlist", "podcast", "episode", "profile", "station",
        "música", "vídeo", "álbum", "artista", "canción", "episódio"
    )

    private fun pageType(nav: JsonElement?): String? =
        nav.str("browseEndpoint", "browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType")

    private fun artistRefs(runs: List<JsonObject>): List<Pair<String, String?>> {
        val linked = runs.filter { pageType(it["navigationEndpoint"]) in setOf(ARTIST, CHANNEL, LIBRARY_ARTIST) }.mapNotNull { run ->
            val name = run.str("text")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val id = run.str("navigationEndpoint", "browseEndpoint", "browseId")?.removePrefix("MPLA")
            name to id
        }
        if (linked.isNotEmpty()) return linked
        val segments = runs.joinToString("") { it.str("text") ?: "" }.split(" • ").map(String::trim)
        val candidate = segments.firstOrNull { seg ->
            seg.isNotBlank() &&
                seg.lowercase(Locale.ROOT) !in typeWords &&
                !durationRegex.matches(seg) &&
                !seg.contains("views", ignoreCase = true) &&
                !seg.contains("plays", ignoreCase = true) &&
                !seg.contains("visualiza", ignoreCase = true) &&
                !seg.contains("reprodu", ignoreCase = true)
        }
        return candidate?.split(", ", " & ")?.map { it.trim() to null }.orEmpty()
    }

    private fun albumRef(runs: List<JsonObject>): Pair<String, String?>? =
        runs.firstOrNull { pageType(it["navigationEndpoint"]) == ALBUM }?.let { run ->
            val title = run.str("text")?.takeIf(String::isNotBlank) ?: return@let null
            val id = run.str("navigationEndpoint", "browseEndpoint", "browseId")
            title to id
        }

    fun parseSong(r: JsonObject, fallbackRecord: Record? = null): YtmSong? {
        val cols = r.arr("flexColumns")?.map { it.obj("musicResponsiveListItemFlexColumnRenderer", "text").runs() }
            ?: return null
        val title = cols.getOrNull(0)?.joinToString("") { it.str("text") ?: "" }?.takeIf(String::isNotBlank) ?: return null
        val watch = r.obj("overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint")
            ?: cols[0].firstOrNull()?.obj("navigationEndpoint", "watchEndpoint")
        val videoId = r.str("playlistItemData", "videoId") ?: watch.str("videoId") ?: return null
        val restRuns = cols.drop(1).flatten()
        val artists = artistRefs(cols.getOrNull(1).orEmpty()).ifEmpty {
            fallbackRecord?.artist?.takeIf(String::isNotBlank)?.let { listOf(it to null) }.orEmpty()
        }
        val album = albumRef(restRuns)
        val durationText = r.arr("fixedColumns")?.firstOrNull()
            ?.obj("musicResponsiveListItemFixedColumnRenderer", "text").text()
            ?: restRuns.map { it.str("text") ?: "" }.lastOrNull { durationRegex.matches(it.trim()) }
        val thumb = r.obj("thumbnail").bestInnerTubeThumbnail()
            ?: fallbackRecord?.artworkUrl
            ?: youtubeVideoThumbnail(videoId)
        return YtmSong(
            videoId = videoId,
            title = title,
            artists = artists.map { it.first },
            album = album?.first ?: fallbackRecord?.name?.takeIf(String::isNotBlank),
            seconds = parseDurationSeconds(durationText),
            thumbnail = thumb,
            artistId = artists.firstNotNullOfOrNull { it.second },
            albumId = album?.second ?: fallbackRecord?.id?.takeIf { it.startsWith("MPREb_") },
            // The same extraction the sync reader uses, and it has to stay the same: the screen
            // offers the removal with this id, and the engine matches it against its own read. The
            // key is `playlistSetVideoId` — reading `setVideoId` here found nothing, so every row
            // arrived with a null occurrence and the removal fell back to matching the video, which
            // is the behaviour it was supposed to replace.
            setVideoId = r.str("playlistItemData", "playlistSetVideoId")?.takeIf(String::isNotBlank)
                ?: r.findFirst("setVideoId")?.str()?.takeIf(String::isNotBlank)
        )
    }

    fun parseArtistRow(r: JsonObject): Record? {
        val browse = r.obj("navigationEndpoint") ?: return null
        val type = pageType(browse)
        if (type != ARTIST && type != CHANNEL && type != LIBRARY_ARTIST) return null
        val browseId = browse.str("browseEndpoint", "browseId")?.removePrefix("MPLA") ?: return null
        val cols = r.arr("flexColumns")?.map { it.obj("musicResponsiveListItemFlexColumnRenderer", "text").runs() }
            ?: return null
        val name = cols.getOrNull(0)?.joinToString("") { it.str("text") ?: "" }?.takeIf(String::isNotBlank) ?: return null
        val subtitle = cols.drop(1).flatten().joinToString("") { it.str("text") ?: "" }.trim()
        val thumb = r.obj("thumbnail").bestInnerTubeThumbnail()
        return Record(browseId, "", name, subtitle, ArtKey.Night, thumb)
    }

    fun parsePodcastRow(r: JsonObject): Record? {
        val browse = r.obj("navigationEndpoint") ?: return null
        val browseId = browse.str("browseEndpoint", "browseId") ?: return null
        val type = pageType(browse)
        if (type != PODCAST && !browseId.startsWith("MPSPP")) return null
        val cols = r.arr("flexColumns")?.map { it.obj("musicResponsiveListItemFlexColumnRenderer", "text").runs() }
            ?: return null
        val title = cols.getOrNull(0)?.joinToString("") { it.str("text") ?: "" }?.takeIf(String::isNotBlank) ?: return null
        val subtitle = cols.drop(1).flatten().joinToString("") { it.str("text") ?: "" }.trim()
        val thumb = r.obj("thumbnail").bestInnerTubeThumbnail()
        return Record(browseId, title, subtitle, "Podcast", ArtKey.Focus, thumb)
    }

    fun parseMultiRowEpisode(r: JsonObject, fallbackRecord: Record? = null): YtmSong? {
        val title = r.obj("title").text()?.takeIf(String::isNotBlank) ?: return null
        val watch = r.obj("onTap", "watchEndpoint")
            ?: r.obj("thumbnailOverlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint")
            ?: r.findFirst("watchEndpoint")
        val videoId = watch.str("videoId")?.takeIf(String::isNotBlank) ?: return null
        val subtitle = r.obj("subtitle").text().orEmpty().trim()
        val thumb = r.obj("thumbnail").bestInnerTubeThumbnail()
            ?: fallbackRecord?.artworkUrl
            ?: youtubeVideoThumbnail(videoId)
        val durationPart = subtitle.split(" • ").map(String::trim).lastOrNull { durationRegex.matches(it) }
        val creator = fallbackRecord?.artist?.takeIf(String::isNotBlank)
            ?: fallbackRecord?.name?.takeIf(String::isNotBlank)
            ?: subtitle.substringBefore(" • ").trim()
        return YtmSong(
            videoId = videoId,
            title = title,
            artists = listOfNotNull(creator.takeIf(String::isNotBlank)),
            album = fallbackRecord?.name?.takeIf(String::isNotBlank),
            seconds = parseDurationSeconds(durationPart),
            thumbnail = thumb,
            albumId = fallbackRecord?.id
        )
    }

    fun parseCollectionRow(r: JsonObject, albumsOnly: Boolean): Record? {
        val browse = r.obj("navigationEndpoint") ?: return null
        val type = pageType(browse)
        val browseId = browse.str("browseEndpoint", "browseId") ?: return null
        if (albumsOnly && type != ALBUM) return null
        if (!albumsOnly && type != PLAYLIST) return null
        val cols = r.arr("flexColumns")?.map { it.obj("musicResponsiveListItemFlexColumnRenderer", "text").runs() }
            ?: return null
        val title = cols.getOrNull(0)?.joinToString("") { it.str("text") ?: "" }?.takeIf(String::isNotBlank) ?: return null
        val restRuns = cols.drop(1).flatten()
        val artist = artistRefs(restRuns).joinToString(", ") { it.first }
        val thumb = r.obj("thumbnail").bestInnerTubeThumbnail()
        val id = if (albumsOnly) browseId else browseId.removePrefix("VL")
        return Record(id, title, artist, "", ArtKey.Night, thumb)
    }

    fun parseTwoRow(r: JsonObject): Pair<String, Record>? {
        val title = r.obj("title").text()?.takeIf(String::isNotBlank) ?: return null
        val nav = r.obj("navigationEndpoint") ?: return null
        val browseId = nav.str("browseEndpoint", "browseId") ?: return null
        val type = pageType(nav)
        val thumb = r.obj("thumbnailRenderer").bestInnerTubeThumbnail() ?: r.obj("thumbnail").bestInnerTubeThumbnail()
        val subtitleRuns = r.obj("subtitle").runs()
        val subtitleText = subtitleRuns.joinToString("") { it.str("text") ?: "" }.trim()
        return when (type) {
            ALBUM -> "album" to Record(
                id = browseId,
                name = title,
                artist = artistRefs(subtitleRuns).joinToString(", ") { it.first },
                genre = subtitleText,
                art = ArtKey.Night,
                artworkUrl = thumb
            )
            ARTIST, CHANNEL, LIBRARY_ARTIST -> "artist" to Record(
                id = browseId.removePrefix("MPLA"),
                name = "",
                artist = title,
                genre = subtitleText,
                art = ArtKey.Night,
                artworkUrl = thumb
            )
            PLAYLIST, PODCAST -> "playlist" to Record(
                id = browseId.removePrefix("VL"),
                name = title,
                artist = subtitleText,
                genre = if (type == PODCAST || browseId.startsWith("MPSPP")) "Podcast" else "",
                art = if (type == PODCAST || browseId.startsWith("MPSPP")) ArtKey.Focus else ArtKey.Night,
                artworkUrl = thumb
            )
            else -> if (browseId.startsWith("MPSPP")) {
                "playlist" to Record(browseId, title, subtitleText, "Podcast", ArtKey.Focus, thumb)
            } else null
        }
    }

    fun parsePanelVideo(r: JsonObject): YtmSong? {
        val id = r.str("videoId") ?: return null
        val title = r.obj("title").text()?.takeIf(String::isNotBlank) ?: return null
        val byline = r.obj("longBylineText").runs()
        val artists = artistRefs(byline)
        val album = albumRef(byline)
        return YtmSong(
            videoId = id,
            title = title,
            artists = artists.map { it.first },
            album = album?.first,
            seconds = parseDurationSeconds(r.obj("lengthText").text()),
            thumbnail = r.obj("thumbnail").bestInnerTubeThumbnail(),
            artistId = artists.firstNotNullOfOrNull { it.second },
            albumId = album?.second
        )
    }

    fun parseArtistPage(browseId: String, res: JsonObject): RemoteArtistPage {
        val header = res.findFirst("musicImmersiveHeaderRenderer")
            ?: res.findFirst("musicVisualHeaderRenderer")
            ?: res.findFirst("musicResponsiveHeaderRenderer")
            ?: res.findFirst("c4TabbedHeaderRenderer")
            ?: res.findFirst("pageHeaderViewModel")
        val name = header.obj("title").text()?.takeIf(String::isNotBlank)
            ?: header.str("title")
            ?: ""
        val thumb = header.obj("thumbnail").bestInnerTubeThumbnail()
            ?: header.obj("foregroundThumbnail").bestInnerTubeThumbnail()
            ?: header.obj("banner").bestInnerTubeThumbnail()
            ?: header.obj("avatar").bestInnerTubeThumbnail()
        val about = res.findFirst("musicDescriptionShelfRenderer")
        val description = about.obj("description").text()?.takeIf(String::isNotBlank)
            ?: header.obj("description").text().orEmpty()
        val subscribers = header.obj("monthlyListenerCount").text()
            ?: header.findFirst("subscriberCountText").text()
            ?: header.obj("subscriptionButton", "subscribeButtonRenderer", "longSubscriberCountText").text()
            ?: ""
        val fallbackRecord = Record(browseId, "", name, "", ArtKey.Night, thumb)
        val playCountRegex = Regex("""\b\d+(?:[.,]\d+)?\s*(?:[kmbKMB]|mil|mi|bi)\b|\b\d+(?:[.,]\d+)?\s+(?:views?|plays?|reproduções|visualizações)\b""", RegexOption.IGNORE_CASE)
        val rawSongRows = res.findAll("musicResponsiveListItemRenderer")
        val playCounts = mutableMapOf<String, String>()
        val songs = rawSongRows
            .mapNotNull { row ->
                val song = parseSong(row, fallbackRecord) ?: return@mapNotNull null
                val extraCols = row.arr("flexColumns").orEmpty().drop(1)
                    .mapNotNull { it.obj("musicResponsiveListItemFlexColumnRenderer", "text").text()?.trim() }
                val plays = extraCols.firstOrNull { col ->
                    playCountRegex.containsMatchIn(col) && col.length <= 28
                }
                if (plays != null) playCounts[YTM_PREFIX + song.videoId] = plays
                song
            }
            .distinctBy(YtmSong::videoId)
            .map { song ->
                val rec = Record(
                    song.albumId ?: "ytm-album:${song.videoId}",
                    song.album.orEmpty(),
                    song.artists.joinToString(", ").ifBlank { name },
                    "",
                    ArtKey.Night,
                    song.thumbnail
                )
                Track(
                    YTM_PREFIX + song.videoId, song.title, rec, song.seconds,
                    song.artists.ifEmpty { listOfNotNull(name.takeIf(String::isNotBlank)) },
                    artwork = rec.art.takeIf { rec.artworkUrl != null }
                )
            }
        val twoRows = res.findAll("musicTwoRowItemRenderer").mapNotNull(::parseTwoRow)
        val allReleases = twoRows.filter { it.first == "album" }.map { (_, rec) ->
            val label = rec.genre.ifBlank { rec.artist.ifBlank { name } }
            rec.copy(artist = label)
        }.distinctBy(Record::id)
        val singleHint = Regex("""\b(single|ep)\b""", RegexOption.IGNORE_CASE)
        val singles = allReleases.filter { singleHint.containsMatchIn(it.genre) || singleHint.containsMatchIn(it.artist) }
        val albums = allReleases.filterNot { it in singles }.ifEmpty { allReleases }
        val yearRegex = Regex("""\b(19|20)\d{2}\b""")
        val latestRelease = (singles + albums)
            .distinctBy(Record::id)
            .withIndex()
            .maxWithOrNull(
                compareBy<IndexedValue<Record>> { entry ->
                    yearRegex.find(entry.value.genre)?.value?.toIntOrNull()
                        ?: yearRegex.find(entry.value.artist)?.value?.toIntOrNull()
                        ?: 0
                }.thenByDescending { it.index }
            )?.value
        val related = twoRows.filter { it.first == "artist" }.map { it.second }
            .filter { it.id != browseId }.distinctBy(Record::id)
        return RemoteArtistPage(
            id = browseId,
            name = name,
            artworkUrl = thumb,
            subtitle = subscribers,
            description = description,
            songs = songs,
            albums = albums,
            relatedArtists = related,
            singles = singles,
            latestRelease = latestRelease,
            trackPlayCounts = playCounts
        )
    }

    fun hasConfirmedYouTubePremium(membershipsPage: JsonObject): Boolean {
        if (membershipsPage.str("responseContext", "mainAppWebResponseContext", "loggedOut") == "true") return false
        val logo = membershipsPage.obj("topbar", "desktopTopbarRenderer", "logo", "topbarLogoRenderer", "tooltipText")
        val brand = logo.text()?.trim().orEmpty()
        if (!Regex("""\bYouTube Premium\b""").containsMatchIn(brand)) return false
        return membershipsPage.findAll("cardItemRenderer").any { card ->
            val heading = card.obj("headingRenderer", "cardItemTextWithImageRenderer", "imageRenderer", "themedImageRenderer")
            listOf("imageLight", "imageDark").any { image ->
                heading.str(image, "accessibility", "accessibilityData", "label")?.trim() == "YouTube Premium"
            }
        }
    }

    fun parseAccountProfile(res: JsonObject): AccountProfile? {
        val header = res.findFirst("activeAccountHeaderRenderer") as? JsonObject ?: return null
        val name = header.obj("accountName").text()?.trim().orEmpty()
        if (name.isBlank()) return null
        val handle = header.obj("channelHandle").text()?.trim()?.takeIf(String::isNotBlank)
        val rawAvatar = header.obj("accountPhoto").bestInnerTubeThumbnail()
        val avatarUrl = rawAvatar?.takeIf { it.startsWith("https://") }
        return AccountProfile(name = name, handle = handle, avatarUrl = avatarUrl)
    }

    fun parseMoodsAndGenres(res: JsonObject): List<RemoteMoodGenre> {
        val fallbackColors = longArrayOf(
            0xFF34D399, 0xFFF87171, 0xFF60A5FA, 0xFFFB923C,
            0xFFA78BFA, 0xFFF472B6, 0xFF2DD4BF, 0xFFFBBF24
        )
        return res.findAll("musicNavigationButtonRenderer").mapIndexedNotNull { idx, btn ->
            val title = btn.obj("buttonText").text()?.trim().orEmpty()
            if (title.isBlank()) return@mapIndexedNotNull null
            val rawColor = (btn.obj("solid")?.get("leftStripeColor") as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.toLongOrNull()
            val argb = if (rawColor != null && rawColor != 0L) {
                (rawColor and 0xFFFFFFFFL) or 0xFF000000L
            } else {
                fallbackColors[idx % fallbackColors.size]
            }
            val params = btn.obj("clickCommand").obj("browseEndpoint").str("params")?.takeIf(String::isNotBlank)
            RemoteMoodGenre(title = title, colorArgb = argb, params = params)
        }.distinctBy { it.title.lowercase() }
    }

    fun parseCollectionPage(
        id: String,
        res: JsonObject,
        offset: Int = 0,
        /**
         * True when [res] is expected to hold playlist membership — the collection page itself or a
         * continuation of it. YouTube Music appends a titled "Suggestions" shelf below a playlist's
         * own rows, so a page read for membership must not accept a titled shelf. The artist "Songs"
         * shelf is a titled shelf that *is* the membership it asks for, and passes false here.
         */
        membershipOnly: Boolean = false
    ): RemotePlaylist {
        val editable = res.findFirst("musicEditablePlaylistDetailHeaderRenderer")
        val header = res.findFirst("musicResponsiveHeaderRenderer")
            ?: editable.findFirst("musicResponsiveHeaderRenderer")
            ?: res.findFirst("musicDetailHeaderRenderer")
        val title = header.obj("title").text().orEmpty()
        val album = id.startsWith("MPREb_")
        val subtitle = header.obj("subtitle")
        val year = if (album) subtitle.text()?.split('•', '·')
            ?.map(String::trim)?.firstOrNull { it.matches(Regex("[12][0-9]{3}")) } else null
        val descriptionField = header.obj("description")
        val description = if (album) {
            (descriptionField.obj("musicDescriptionShelfRenderer").obj("description").text()
                ?: descriptionField.text())?.trim()?.takeIf(String::isNotEmpty)
        } else null
        val artistLine = header.obj("straplineTextOne").text()
            ?: (if (album) artistRefs(subtitle.runs()).joinToString(", ") { it.first } else subtitle.text())
            ?: ""
        val thumb = header.obj("thumbnail").bestInnerTubeThumbnail()
        val record = Record(id, title, artistLine, "", ArtKey.Night, thumb)
        // Members live in musicPlaylistShelfRenderer. Any other shelf in the response is offered
        // music: the suggestions shelf is titled, an album's or auto playlist's own track list is
        // not. Reading every row in the response appended the suggestions to the playlist.
        val container = res.findFirst("musicPlaylistShelfRenderer")
            ?: res.findAll("musicShelfRenderer").firstOrNull { shelf ->
                !membershipOnly || shelf.findFirst("title") == null
            }
            ?: res.findFirst("musicShelfRenderer").takeIf { !membershipOnly }
        // Every page after the first arrives with no shelf around it: WEB_REMIX answers a playlist
        // continuation with appendContinuationItemsAction.continuationItems holding the member rows
        // bare. A membership read that only looked for shelves therefore ended the playlist on its
        // first page — measured at exactly 100 rows — while the playlist itself went on. Bare rows
        // are taken one by one, never by descending into the action, so a titled suggestions shelf
        // carried alongside them stays out.
        val bareRows = if (membershipOnly) {
            res.findAll("appendContinuationItemsAction")
                .flatMap { action -> action.arr("continuationItems").orEmpty() }
                .filter { row ->
                    row.obj("musicResponsiveListItemRenderer").obj("playlistItemData") != null ||
                        row.obj("musicMultiRowListItemRenderer") != null
                }
        } else emptyList()
        fun songsIn(scope: JsonElement?): List<YtmSong> {
            val base = scope ?: res
            val listRows = base.findAll("musicResponsiveListItemRenderer")
                .let { rows -> rows.filter { it.obj("playlistItemData") != null }.ifEmpty { rows } }
            return listRows.mapNotNull { parseSong(it, record) } +
                base.findAll("musicMultiRowListItemRenderer").mapNotNull { parseMultiRowEpisode(it, record) }
        }
        // A membership read with no shelf and no bare member rows is a suggestions-only response —
        // the playlist simply ends there. Only a caller that did not ask for membership falls back
        // to reading the whole response, which keeps odd page shapes working as before.
        val songs = when {
            container != null -> songsIn(container)
            bareRows.isNotEmpty() -> songsIn(JsonArray(bareRows))
            membershipOnly -> emptyList()
            else -> songsIn(null)
        }.distinctBy(YtmSong::videoId)
        val entries = songs.mapIndexed { index, song ->
            val trackRecord = record.copy(
                id = song.albumId ?: record.id,
                name = song.album ?: record.name,
                artist = song.artists.joinToString(", ").ifBlank { record.artist },
                artworkUrl = song.thumbnail ?: record.artworkUrl
            )
            val track = Track(
                id = YTM_PREFIX + song.videoId,
                title = song.title,
                record = trackRecord,
                seconds = song.seconds,
                artists = song.artists.ifEmpty { listOfNotNull(record.artist.takeIf(String::isNotBlank)) },
                artwork = ArtKey.Night.takeIf { trackRecord.artworkUrl != null }
            )
            // The occurrence id travels with the row: a removal that carries only the video id
            // matches every copy of the track, and a playlist may hold the same video twice.
            TrackEntry("$id:${offset + index}", track, song.setVideoId)
        }
        // A header that offers editing is the only reliable signal that this account owns the
        // playlist; albums and third-party playlists never carry one.
        return RemotePlaylist(record, entries, year, description, editable = editable != null && !album)
    }

    fun parseHomeItem(wrapper: JsonElement?): RemoteHomeItem? {
        wrapper.obj("musicResponsiveListItemRenderer")?.let { r ->
            val song = parseSong(r)?.takeIf { it.thumbnail != null } ?: return null
            val rec = Record(
                song.albumId ?: "ytm-album:${song.videoId}",
                song.album.orEmpty(),
                song.artists.joinToString(", "),
                "",
                ArtKey.Night,
                song.thumbnail
            )
            return RemoteHomeItem.Song(
                Track(YTM_PREFIX + song.videoId, song.title, rec, song.seconds, song.artists, artwork = ArtKey.Night)
            )
        }
        wrapper.obj("musicMultiRowListItemRenderer")?.let { r ->
            val ep = parseMultiRowEpisode(r)?.takeIf { it.thumbnail != null } ?: return null
            val rec = Record(ep.albumId ?: "ytm-podcast:${ep.videoId}", ep.album.orEmpty(), ep.artists.joinToString(", "), "Podcast", ArtKey.Focus, ep.thumbnail)
            return RemoteHomeItem.Song(
                Track(YTM_PREFIX + ep.videoId, ep.title, rec, ep.seconds, ep.artists, artwork = ArtKey.Focus, isPodcast = true)
            )
        }
        wrapper.obj("musicTwoRowItemRenderer")?.let { r ->
            val title = r.obj("title").text()?.takeIf(String::isNotBlank) ?: return null
            val thumb = (r.obj("thumbnailRenderer").bestInnerTubeThumbnail() ?: r.obj("thumbnail").bestInnerTubeThumbnail())
                ?.takeIf(String::isNotBlank) ?: return null
            val nav = r.obj("navigationEndpoint") ?: return null
            val subtitleRuns = r.obj("subtitle").runs()
            val subtitleText = subtitleRuns.joinToString("") { it.str("text") ?: "" }.trim()
            nav.obj("watchEndpoint")?.let { w ->
                val vid = w.str("videoId")?.takeIf(String::isNotBlank)
                val pid = w.str("playlistId")?.takeIf(String::isNotBlank)
                val kind = subtitleText.substringBefore(" • ").trim()
                val isStation = pid != null && (
                    vid == null || kind.equals("Station", true) || kind.equals("Mix", true) ||
                        (pid.startsWith("RD") && !pid.startsWith("RDAMVM"))
                    )
                if (isStation) {
                    return RemoteHomeItem.Playlist(
                        Record(pid, title, subtitleText, "", ArtKey.Night, thumb),
                        isMix = true,
                        seedVideoId = vid
                    )
                }
                if (vid != null) {
                    val artists = artistRefs(subtitleRuns).map { it.first }
                    val album = albumRef(subtitleRuns)
                    val rec = Record(
                        album?.second ?: "ytm-album:$vid",
                        album?.first.orEmpty(),
                        artists.joinToString(", ").ifBlank { subtitleText },
                        "",
                        ArtKey.Night,
                        thumb
                    )
                    return RemoteHomeItem.Song(
                        Track(YTM_PREFIX + vid, title, rec, 0, artists, artwork = ArtKey.Night)
                    )
                }
            }
            nav.obj("watchPlaylistEndpoint")?.let { w ->
                val pid = w.str("playlistId")?.takeIf(String::isNotBlank) ?: return null
                return RemoteHomeItem.Playlist(
                    Record(pid, title, subtitleText, "", ArtKey.Night, thumb),
                    isMix = true
                )
            }
            val browseId = nav.str("browseEndpoint", "browseId")?.takeIf(String::isNotBlank) ?: return null
            return when (pageType(nav)) {
                ALBUM -> RemoteHomeItem.Album(
                    Record(browseId, title, artistRefs(subtitleRuns).joinToString(", ") { it.first }.ifBlank { subtitleText }, subtitleText, ArtKey.Night, thumb)
                )
                ARTIST, CHANNEL, LIBRARY_ARTIST -> {
                    val id = browseId.removePrefix("MPLA").takeIf(String::isNotBlank) ?: return null
                    RemoteHomeItem.Artist(Record(id, "", title, subtitleText, ArtKey.Night, thumb))
                }
                PLAYLIST, PODCAST -> {
                    val id = browseId.removePrefix("VL").takeIf(String::isNotBlank) ?: return null
                    RemoteHomeItem.Playlist(Record(id, title, subtitleText, if (pageType(nav) == PODCAST || id.startsWith("MPSPP")) "Podcast" else "", ArtKey.Night, thumb))
                }
                else -> if (browseId.startsWith("VL") || browseId.startsWith("RD") || browseId.startsWith("PL") || browseId.startsWith("MPSPP")) {
                    val id = browseId.removePrefix("VL").takeIf(String::isNotBlank) ?: return null
                    RemoteHomeItem.Playlist(Record(id, title, subtitleText, if (id.startsWith("MPSPP")) "Podcast" else "", ArtKey.Night, thumb))
                } else null
            }
        }
        return null
    }

    fun parseHomeFeed(pages: List<JsonObject>): RemoteHomeFeed {
        val first = pages.firstOrNull() ?: return RemoteHomeFeed()
        val chips = first.findAll("chipCloudChipRenderer").mapNotNull { chip ->
            val label = chip.obj("text").text()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val params = chip.str("navigationEndpoint", "browseEndpoint", "params")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            RemoteHomeChip(label, params)
        }.distinctBy(RemoteHomeChip::label)
        val shelves = mutableListOf<RemoteHomeShelf>()
        for (res in pages) {
            val sections = res.findAll("sectionListRenderer").flatMap { it.arr("contents").orEmpty() } +
                res.findAll("sectionListContinuation").flatMap { it.arr("contents").orEmpty() }
            for (node in sections) {
                node.obj("musicCarouselShelfRenderer")?.let { s ->
                    val header = s.obj("header", "musicCarouselShelfBasicHeaderRenderer")
                    val title = header.obj("title").text()?.takeIf(String::isNotBlank) ?: return@let
                    val strapline = header.obj("strapline").text()?.takeIf(String::isNotBlank)
                    val contents = s.arr("contents").orEmpty()
                    val isSongRows = contents.firstOrNull().obj("musicResponsiveListItemRenderer") != null
                    val items = contents.mapNotNull(::parseHomeItem).distinctBy(RemoteHomeItem::id)
                    val browseId = header.str("moreContentButton", "buttonRenderer", "navigationEndpoint", "browseEndpoint", "browseId")
                        ?: header.obj("title").arr("runs")?.firstOrNull().str("navigationEndpoint", "browseEndpoint", "browseId")
                    if (items.isNotEmpty()) shelves += RemoteHomeShelf(title, strapline, items, isSongRows, browseId?.takeIf(String::isNotBlank))
                }
                node.obj("musicShelfRenderer")?.let { s ->
                    val title = s.obj("title").text()?.takeIf(String::isNotBlank) ?: return@let
                    val items = s.arr("contents").orEmpty().mapNotNull(::parseHomeItem).distinctBy(RemoteHomeItem::id)
                    val browseId = s.str("bottomEndpoint", "browseEndpoint", "browseId")
                        ?: s.obj("title").arr("runs")?.firstOrNull().str("navigationEndpoint", "browseEndpoint", "browseId")
                    if (items.isNotEmpty()) shelves += RemoteHomeShelf(title, null, items, isSongRows = true, browseId = browseId?.takeIf(String::isNotBlank))
                }
            }
        }
        val uniqueShelves = shelves.distinctBy(RemoteHomeShelf::title)
        val allItems = uniqueShelves.flatMap(RemoteHomeShelf::items)
        val releases = allItems.filterIsInstance<RemoteHomeItem.Album>().map { it.record }.distinctBy(Record::id).take(10)
        val mixes = allItems.filterIsInstance<RemoteHomeItem.Playlist>().map { it.record }.distinctBy(Record::id).take(6)
        val artists = allItems.filterIsInstance<RemoteHomeItem.Artist>().map { it.record }.distinctBy(Record::id).take(10)
        val quickPicks = allItems.filterIsInstance<RemoteHomeItem.Song>().map { it.track }.distinctBy(Track::id).take(10)
        val nextContinuation = continuationToken(pages.lastOrNull())
        return RemoteHomeFeed(chips, uniqueShelves, releases, mixes, artists, quickPicks, nextContinuation)
    }

    fun continuationToken(root: JsonElement?): String? {
        val actions = root.arr("onResponseReceivedActions")
        if (actions != null) {
            actions.findFirst("continuationCommand").str("token")?.let { return it }
            actions.findFirst("nextContinuationData").str("continuation")?.let { return it }
        }
        val cont = root.obj("continuationContents")
        if (cont != null) {
            cont.findFirst("nextContinuationData").str("continuation")?.let { return it }
            cont.findFirst("continuationCommand").str("token")?.let { return it }
        }
        val playlistShelf = root.findFirst("musicPlaylistShelfRenderer")
        if (playlistShelf != null) {
            playlistShelf.findFirst("nextContinuationData").str("continuation")?.let { return it }
            playlistShelf.findFirst("continuationCommand").str("token")?.let { return it }
        }
        val scope = root.obj("contents") ?: root
        return scope.findFirst("nextContinuationData").str("continuation")
            ?: scope.findFirst("continuationCommand").str("token")
    }

    fun parseWatchPlaylist(res: JsonObject): WatchPlaylistResult {
        val tracks = res.findAll("playlistPanelVideoRenderer").mapNotNull { r ->
            val videoId = r.str("videoId")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val title = r.obj("title").text()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val runs = r.obj("longBylineText").runs().ifEmpty { r.obj("shortBylineText").runs() }
            val artists = artistRefs(runs).map { it.first }
            val album = albumRef(runs)
            val durationText = r.obj("lengthText").text()
            val thumb = r.obj("thumbnail").bestInnerTubeThumbnail()
            val rec = Record(
                id = album?.second ?: "ytm-album:$videoId",
                name = album?.first.orEmpty(),
                artist = artists.joinToString(", "),
                genre = "",
                art = ArtKey.Night,
                artworkUrl = thumb
            )
            Track(
                id = YTM_PREFIX + videoId,
                title = title,
                record = rec,
                seconds = parseDurationSeconds(durationText),
                artists = artists,
                artwork = ArtKey.Night.takeIf { thumb != null }
            )
        }.distinctBy(Track::id)
        var lyricsBrowseId: String? = null
        var relatedBrowseId: String? = null
        res.findAll("tabRenderer").forEach { tab ->
            val bid = tab.str("endpoint", "browseEndpoint", "browseId") ?: return@forEach
            if (bid.startsWith("MPLYt")) lyricsBrowseId = bid
            else if (bid.startsWith("MPTRt")) relatedBrowseId = bid
        }
        return WatchPlaylistResult(tracks, lyricsBrowseId, relatedBrowseId)
    }

    fun parseRelatedTab(res: JsonObject): RelatedTabResult {
        val songs = LinkedHashMap<String, YtmSong>()
        val artists = LinkedHashMap<String, Record>()
        res.findAll("musicResponsiveListItemRenderer").forEach { r ->
            parseSong(r)?.let { s -> songs.putIfAbsent(s.videoId, s) }
        }
        res.findAll("musicTwoRowItemRenderer").forEach { r ->
            val vid = r.str("navigationEndpoint", "watchEndpoint", "videoId")
            if (!vid.isNullOrBlank()) {
                val title = r.obj("title").text()?.trim().orEmpty()
                if (title.isNotBlank()) {
                    val sub = r.obj("subtitle").text().orEmpty()
                    val artistList = sub.split("•", "·", ",", "&").map(String::trim)
                        .filter { it.isNotBlank() && !it.equals("Song", true) && !it.equals("Música", true) }
                        .take(3)
                    val thumb = r.obj("thumbnailRenderer").bestInnerTubeThumbnail() ?: r.obj("thumbnail").bestInnerTubeThumbnail()
                    songs.putIfAbsent(vid, YtmSong(vid, title, artistList, null, 0, thumb))
                }
            } else {
                val parsed = parseTwoRow(r)
                if (parsed != null && parsed.first == "artist") {
                    artists.putIfAbsent(parsed.second.id, parsed.second)
                }
            }
        }
        return RelatedTabResult(songs.values.toList(), artists.values.toList())
    }

    fun parseYtmLyrics(res: JsonObject): String? {
        val shelf = res.findFirst("musicDescriptionShelfRenderer") ?: return null
        return shelf.obj("description").text()?.trim()?.takeIf(String::isNotBlank)
    }

    fun parseSearchSuggestions(res: JsonObject): List<String> {
        val out = LinkedHashSet<String>()
        res.findAll("searchSuggestionRenderer").forEach { r ->
            val q = r.str("navigationEndpoint", "searchEndpoint", "query")
                ?: r.obj("suggestion").text()
            if (!q.isNullOrBlank()) out += q.trim()
        }
        res.findAll("historySuggestionRenderer").forEach { r ->
            val q = r.str("navigationEndpoint", "searchEndpoint", "query")
                ?: r.obj("suggestion").text()
            if (!q.isNullOrBlank()) out += q.trim()
        }
        return out.take(6)
    }
}

internal data class WatchPlaylistResult(
    val tracks: List<Track>,
    val lyricsBrowseId: String?,
    val relatedBrowseId: String?
)

internal data class RelatedTabResult(
    val songs: List<YtmSong>,
    val artists: List<Record>
)

internal class InnerTubeClient(
    private val http: OkHttpClient,
    private val session: () -> String? = { null },
    // User-chosen catalog region, read on every request so a change in Settings applies to the next call.
    private val region: () -> String = { "" }
) {
    @Volatile
    private var clientVersion = defaultClientVersion()
    @Volatile
    private var visitorData = ""
    @Volatile
    private var bootstrapped = false
    private val lock = Mutex()
    // The player revision WEB_REMIX quotes for playback tracking, and when it was read.
    @Volatile
    private var signatureTimestamp: Int? = null
    @Volatile
    private var signatureTimestampAtMs = 0L
    private val signatureLock = Mutex()

    private val hl: String
        get() = Locale.getDefault().language.lowercase(Locale.ROOT).takeIf { it.matches(Regex("[a-z]{2,3}")) } ?: "pt"
    // Set after an HTTP 400 with the resolved region (base to BR): last safety net for regions YouTube Music rejects as INVALID_ARGUMENT.
    @Volatile
    private var glOverride: Pair<String, String>? = null
    private val baseGl: String
        get() = YtRegion.resolveGl(region(), Locale.getDefault().country)
    private val gl: String
        get() = baseGl.let { base -> glOverride?.takeIf { it.first == base }?.second ?: base }
    private val acceptLanguage: String
        get() = "$hl-$gl,$hl;q=0.9"

    private suspend fun ensureBootstrap() {
        if (bootstrapped) return
        lock.withLock {
            if (bootstrapped) return
            val gotVisitor = withContext(Dispatchers.IO) {
                try {
                    val req = Request.Builder()
                        .url(ORIGIN)
                        .header("User-Agent", USER_AGENT)
                        .header("Accept-Language", acceptLanguage)
                        .header("Cookie", "SOCS=CAI")
                        .build()
                    val html = http.executeTextCancellable(req).text
                    Regex("\"INNERTUBE_CLIENT_VERSION\":\"([^\"]+)\"").find(html)?.groupValues?.get(1)?.let { clientVersion = it }
                    Regex("\"VISITOR_DATA\":\"([^\"]+)\"").find(html)?.groupValues?.get(1)?.let { visitorData = it }
                    visitorData.isNotBlank()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            if (gotVisitor) bootstrapped = true
        }
    }

    private suspend fun postOnce(
        endpoint: String,
        body: JsonObject,
        anonymous: Boolean,
        urlQuery: String,
        cookieOverride: String?,
        stripVisitor: Boolean = false,
        validate: Boolean = true,
        syncLease: SyncRequestLease? = null
    ): JsonObject = withContext(Dispatchers.IO) {
        val cookie = if (anonymous) null else (cookieOverride ?: session())?.takeIf(::hasYtmSession)
        val auth = cookie?.let { sapisidHash(it, ORIGIN, System.currentTimeMillis() / 1000) }
        if (syncLease != null && auth == null) throw SyncExpired()
        val activeVisitor = if (stripVisitor) "" else visitorData
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", clientVersion)
                    put("hl", hl)
                    put("gl", gl)
                    put("platform", "DESKTOP")
                    put("userAgent", USER_AGENT)
                    if (activeVisitor.isNotBlank()) put("visitorData", activeVisitor)
                }
            }
            body.forEach { (k, v) -> put(k, v) }
        }
        val req = Request.Builder()
            .url("$BASE$endpoint?prettyPrint=false$urlQuery")
            .post(payload.toString().toRequestBody(JSON_TYPE))
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", acceptLanguage)
            .header("Origin", ORIGIN)
            .header("Referer", "$ORIGIN/")
            .header("X-Origin", ORIGIN)
            .header("X-Goog-Api-Format-Version", "1")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", clientVersion)
            .apply { if (activeVisitor.isNotBlank()) header("X-Goog-Visitor-Id", activeVisitor) }
            .apply {
                if (cookie != null && auth != null) {
                    header("Cookie", cookie)
                    header("Authorization", auth)
                    header("X-Goog-AuthUser", "0")
                }
            }
            .build()
        val response = http.executeTextCancellable(req, syncLease)
        if (response.code == 401) throw SyncExpired()
        if (response.code !in 200..299) {
            throw SyncHttpException(response.code, response.retryAfterMs, "InnerTube HTTP ${response.code}")
        }
        val parsed = JSON.parseToJsonElement(response.text).jsonObject
        if (validate && !anonymous && cookie != null) checkSyncResponse(parsed)
        parsed.str("responseContext", "visitorData")?.takeIf(String::isNotBlank)?.let { visitorData = it }
        parsed
    }

    suspend fun post(
        endpoint: String,
        body: JsonObject,
        anonymous: Boolean = true,
        urlQuery: String = "",
        cookieOverride: String? = null,
        validate: Boolean = true,
        syncLease: SyncRequestLease? = null
    ): JsonObject {
        // Zero-latency cold start (ytmusicapi pattern): skip blocking HTML bootstrap and let
        // responseContext.visitorData populate on the first POST; only bootstrap lazily on HTTP 400.
        return try {
            postOnce(endpoint, body, anonymous, urlQuery, cookieOverride, stripVisitor = false, validate = validate, syncLease = syncLease)
        } catch (e: IOException) {
            if (syncLease?.mutating == true || e.message?.contains("HTTP 400") != true) throw e
            val base = baseGl
            if (gl == base && base != FALLBACK_GL) {
                glOverride = base to FALLBACK_GL
                try {
                    return postOnce(endpoint, body, anonymous, urlQuery, cookieOverride, stripVisitor = false, validate = validate, syncLease = syncLease)
                } catch (retry: IOException) {
                    glOverride = null
                }
            }
            if (visitorData.isNotBlank()) {
                postOnce(endpoint, body, anonymous, urlQuery, cookieOverride, stripVisitor = true, validate = validate, syncLease = syncLease)
            } else {
                syncLease?.check?.invoke()
                ensureBootstrap()
                postOnce(endpoint, body, anonymous, urlQuery, cookieOverride, stripVisitor = false, validate = validate, syncLease = syncLease)
            }
        }
    }

    suspend fun search(query: String, params: String, cookie: String? = null): JsonObject {
        val body = buildJsonObject {
            put("query", query)
            put("params", params)
        }
        return if (cookie != null && hasYtmSession(cookie)) {
            try {
                post("search", body, anonymous = false, cookieOverride = cookie)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                post("search", body, anonymous = true)
            }
        } else post("search", body, anonymous = true)
    }

    suspend fun searchSuggestions(input: String, cookie: String? = null): List<String> {
        val body = buildJsonObject { put("input", input) }
        val res = if (cookie != null && hasYtmSession(cookie)) {
            try {
                post("music/get_search_suggestions", body, anonymous = false, cookieOverride = cookie)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                post("music/get_search_suggestions", body, anonymous = true)
            }
        } else post("music/get_search_suggestions", body, anonymous = true)
        return InnerTubeParser.parseSearchSuggestions(res)
    }

    /**
     * Registers one real, already-listened entry with YouTube Music's history.
     *
     * Three pings make one play, the sequence a real client performs, all carrying the same
     * client-playback-nonce so Google ties them to a single play:
     *
     *  - `videostatsPlaybackUrl` creates the history entry;
     *  - `atrUrl` is what separates a play that started from a play that happened;
     *  - `videostatsWatchtimeUrl` reports how much was heard, closed with `final=1`.
     *
     * The playback ping is the one that has to land, so its failure is thrown; the other two are
     * best-effort and never turn a registered play into an error.
     */
    suspend fun registerPlayback(
        videoId: String,
        playedSeconds: Long,
        cookie: String,
        syncLease: SyncRequestLease? = null
    ) {
        if (!hasYtmSession(cookie)) throw SyncExpired()
        val cpn = newPlaybackNonce()
        val tracking = playbackTracking(videoId, cookie, syncLease)
            ?: playbackTracking(videoId, cookie, syncLease, forceRevision = true)
            ?: throw HistoryUnavailable("No playback tracking for $videoId")
        val played = playedSeconds.coerceAtLeast(0L)
        val playback = pingStats(tracking.playbackUrl, cpn, cookie, syncLease)
        if (playback.code == 401) throw SyncExpired()
        if (playback.code !in 200..299) {
            throw SyncHttpException(playback.code, playback.retryAfterMs, "History rejected")
        }
        tracking.atrUrl?.let { url ->
            runCatching { pingStats(url, cpn, cookie, syncLease, withPlaybackClient = false) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
        tracking.watchtimeUrl?.let { url ->
            runCatching { pingStats(url, cpn, cookie, syncLease) { it.watchtime(played) } }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    /**
     * The tracking block for one video, asked for the way a browser asks for it.
     *
     * WEB_REMIX proves it is running YouTube's current player by quoting that player's revision.
     * Without it — or with one that has moved — Google does not refuse anything a caller would
     * notice: HTTP 200, `playabilityStatus` UNPLAYABLE, reason "The page needs to be reloaded",
     * and no `playbackTracking` at all. Measured on 2026-12-26 against the live endpoint: with a
     * current revision (20802) the block comes back with all three URLs; without one it never does.
     */
    private suspend fun playbackTracking(
        videoId: String,
        cookie: String,
        syncLease: SyncRequestLease?,
        forceRevision: Boolean = false
    ): PlaybackTracking? {
        val revision = signatureTimestamp(videoId, forceRevision)
        val body = buildJsonObject {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                    put("referer", "$ORIGIN/watch?v=$videoId")
                    revision?.let { put("signatureTimestamp", it) }
                }
            }
        }
        val data = post("player", body, anonymous = false, cookieOverride = cookie, syncLease = syncLease)
        checkSyncResponse(data)
        val block = data.obj("playbackTracking") ?: return null
        val playback = block.trackingUrl("videostatsPlaybackUrl") ?: return null
        return PlaybackTracking(
            playbackUrl = playback,
            watchtimeUrl = block.trackingUrl("videostatsWatchtimeUrl"),
            atrUrl = block.trackingUrl("atrUrl")
        )
    }

    private fun JsonObject.trackingUrl(key: String): HttpUrl? =
        obj(key).str("baseUrl")?.toHttpUrlOrNull()?.takeIf(::isStatsUrl)

    /**
     * Last line of defence for the session: the URL comes from Google, but it is still a URL this
     * client is about to send the account's cookie to, so only YouTube's own stats endpoints pass.
     */
    private fun isStatsUrl(url: HttpUrl): Boolean =
        url.scheme == "https" &&
            (url.host == "youtube.com" || url.host.endsWith(".youtube.com")) &&
            url.encodedPath.startsWith("/api/stats/")

    /**
     * The player revision WEB_REMIX quotes, read from the player JavaScript the watch page points
     * at and cached, because reading it costs about 2.9 MB. A cached revision that has moved shows
     * up as a player response with no tracking block, and the caller re-reads it once — which is
     * why the cost is paid again only when the answer actually stopped working.
     */
    private suspend fun signatureTimestamp(videoId: String, force: Boolean = false): Int? =
        withContext(Dispatchers.IO) {
            if (!force) cachedSignatureTimestamp()?.let { return@withContext it }
            signatureLock.withLock {
                if (!force) cachedSignatureTimestamp()?.let { return@withLock it }
                val fetched = runCatching { readSignatureTimestamp(videoId) }.getOrNull()
                if (fetched != null) {
                    signatureTimestamp = fetched
                    signatureTimestampAtMs = System.currentTimeMillis()
                    fetched
                } else null
            }
        }

    private fun cachedSignatureTimestamp(): Int? =
        signatureTimestamp?.takeIf { System.currentTimeMillis() - signatureTimestampAtMs < SIGNATURE_TTL_MS }

    private suspend fun readSignatureTimestamp(videoId: String): Int? {
        val page = http.executeTextCancellable(
            Request.Builder()
                .url("$ORIGIN/watch?v=$videoId")
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", acceptLanguage)
                .header("Cookie", "SOCS=CAI")
                .build()
        ).text
        val path = PLAYER_SCRIPT.find(page)?.groupValues?.get(1) ?: return null
        val script = http.executeTextCancellable(
            Request.Builder()
                .url(ORIGIN + path)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", acceptLanguage)
                .header("Referer", "$ORIGIN/watch?v=$videoId")
                .build()
        ).text
        return parseSignatureTimestamp(script)
    }

    /** One stats ping. [extras] shapes the watchtime report; the atr URL already carries its own. */
    private suspend fun pingStats(
        url: HttpUrl,
        cpn: String,
        cookie: String,
        syncLease: SyncRequestLease?,
        withPlaybackClient: Boolean = true,
        extras: (HttpUrl.Builder) -> Unit = {}
    ): HttpTextResult {
        val auth = sapisidHash(cookie, ORIGIN, System.currentTimeMillis() / 1000) ?: throw SyncExpired()
        val builder = url.newBuilder().setQueryParameter("cpn", cpn)
        if (withPlaybackClient) {
            builder
                .setQueryParameter("ver", "2")
                .setQueryParameter("c", "WEB_REMIX")
                .setQueryParameter("cver", clientVersion)
                .setQueryParameter("cplayer", "UNIPLAYER")
                .setQueryParameter("hl", hl)
                .setQueryParameter("cr", gl)
        }
        extras(builder)
        val request = Request.Builder().url(builder.build())
            .header("Cookie", cookie)
            .header("Authorization", auth)
            .header("Origin", ORIGIN)
            .header("Referer", "$ORIGIN/")
            .header("User-Agent", USER_AGENT)
            .header("X-Goog-Visitor-Id", visitorData)
            .header("X-Goog-AuthUser", "0")
            .header("X-Goog-Api-Format-Version", "1")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", clientVersion)
            .build()
        return http.executeTextCancellable(request, syncLease?.mutation())
    }

    suspend fun rateSong(videoId: String, liked: Boolean, cookie: String): Boolean {
        if (!hasYtmSession(cookie)) return false
        val endpoint = if (liked) "like/like" else "like/removelike"
        val body = buildJsonObject {
            putJsonObject("target") { put("videoId", videoId) }
        }
        return try {
            post(endpoint, body, anonymous = false, cookieOverride = cookie)
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    suspend fun setSubscription(channelId: String, subscribe: Boolean, cookie: String): Boolean {
        if (!hasYtmSession(cookie)) return false
        val endpoint = if (subscribe) "subscription/subscribe" else "subscription/unsubscribe"
        val body = buildJsonObject {
            put("channelIds", JsonArray(listOf(JsonPrimitive(channelId))))
        }
        return try {
            post(endpoint, body, anonymous = false, cookieOverride = cookie)
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    suspend fun createRemotePlaylist(title: String, videoIds: List<String>, cookie: String): String? {
        if (!hasYtmSession(cookie) || title.isBlank()) return null
        val body = buildJsonObject {
            put("title", title.trim())
            put("privacyStatus", "PRIVATE")
            if (videoIds.isNotEmpty()) {
                put("videoIds", JsonArray(videoIds.distinct().map(::JsonPrimitive)))
            }
        }
        return try {
            post("playlist/create", body, anonymous = false, cookieOverride = cookie)
                .str("playlistId")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun browse(browseId: String, params: String? = null, cookie: String? = null): JsonObject {
        val body = buildJsonObject {
            put("browseId", browseId)
            if (!params.isNullOrBlank()) put("params", params)
        }
        return if (cookie != null && hasYtmSession(cookie)) {
            try {
                post("browse", body, anonymous = false, cookieOverride = cookie)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                post("browse", body, anonymous = true)
            }
        } else post("browse", body, anonymous = true)
    }

    suspend fun browseContinuation(token: String, cookie: String? = null): JsonObject {
        val body = buildJsonObject { put("continuation", token) }
        suspend fun send(urlQuery: String): JsonObject =
            if (cookie != null && hasYtmSession(cookie)) {
                try {
                    post("browse", body, anonymous = false, urlQuery = urlQuery, cookieOverride = cookie)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    post("browse", body, anonymous = true, urlQuery = urlQuery)
                }
            } else post("browse", body, anonymous = true, urlQuery = urlQuery)

        // Modern WEB_REMIX continuationCommand tokens expect a clean POST body with no legacy ?type=next query.
        val modern = runCatching { send("") }.getOrNull()
        if (modern != null && (
                modern.findFirst("musicResponsiveListItemRenderer") != null ||
                modern.findFirst("musicMultiRowListItemRenderer") != null ||
                modern.findFirst("musicTwoRowItemRenderer") != null
            )
        ) {
            return modern
        }
        val encoded = URLEncoder.encode(token, "UTF-8")
        val legacyQuery = "&ctoken=$encoded&continuation=$encoded&type=next"
        return send(legacyQuery)
    }

    suspend fun accountMenu(cookie: String): JsonObject {
        val body = buildJsonObject {
            put("deviceTheme", "DEVICE_THEME_SUPPORTED")
            put("userInterfaceTheme", "USER_INTERFACE_THEME_DARK")
        }
        return post("account/account_menu", body, anonymous = false, cookieOverride = cookie)
    }

    suspend fun next(videoId: String? = null, playlistId: String? = null, cookie: String? = null): JsonObject {
        val body = buildJsonObject {
            if (!videoId.isNullOrBlank()) put("videoId", videoId)
            val resolvedPlaylist = playlistId?.takeIf(String::isNotBlank)
                ?: videoId?.takeIf(String::isNotBlank)?.let { "RDAMVM$it" }
            if (resolvedPlaylist != null) put("playlistId", resolvedPlaylist)
            put("isAudioOnly", true)
            put("enablePersistentPlaylistPanel", true)
            put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
            putJsonObject("watchEndpointMusicSupportedConfigs") {
                putJsonObject("watchEndpointMusicConfig") {
                    put("hasPersistentPlaylistPanel", true)
                    put("musicVideoType", "MUSIC_VIDEO_TYPE_ATV")
                }
            }
        }
        return if (cookie != null && hasYtmSession(cookie)) {
            try {
                post("next", body, anonymous = false, cookieOverride = cookie)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                post("next", body, anonymous = true)
            }
        } else post("next", body, anonymous = true)
    }

    companion object {
        private fun defaultClientVersion(): String {
            val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
            val y = cal.get(java.util.Calendar.YEAR)
            val m = (cal.get(java.util.Calendar.MONTH) + 1).toString().padStart(2, '0')
            val d = cal.get(java.util.Calendar.DAY_OF_MONTH).toString().padStart(2, '0')
            return "1.$y$m$d.01.00"
        }
        const val BASE = "https://music.youtube.com/youtubei/v1/"
        const val ORIGIN = "https://music.youtube.com"
        const val FALLBACK_GL = YtRegion.FALLBACK
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
        const val FILTER_SONGS = "EgWKAQIIAWoMEA4QChADEAQQCRAF"
        const val FILTER_ALBUMS = "EgWKAQIYAWoMEA4QChADEAQQCRAF"
        const val FILTER_ARTISTS = "EgWKAQIgAWoMEA4QChADEAQQCRAF"
        const val FILTER_PLAYLISTS = "EgeKAQQoAEABagwQDhAKEAMQBBAJEAU="
        const val FILTER_PODCASTS = "EgWKAQJQAWoMEA4QChADEAQQCRAF"
        private val JSON_TYPE = "application/json".toMediaType()
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        /** Twelve hours: long enough that the 2.9 MB read is rare, short enough to survive a rollout. */
        private const val SIGNATURE_TTL_MS = 12 * 60 * 60 * 1_000L

        /** The player script a watch page points at; its revision is inside the file. */
        private val PLAYER_SCRIPT = Regex("\"(/s/player/[^\"]+?/base\\.js)\"")

        private const val NONCE_ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"

        /** The client-playback-nonce identifying one play. Every ping for that play repeats it. */
        private fun newPlaybackNonce(): String = (1..16)
            .map { NONCE_ALPHABET[kotlin.random.Random.nextInt(NONCE_ALPHABET.length)] }
            .joinToString("")
    }
}

/** A play the service will not register for this track. Asking again gets the same answer. */
internal class HistoryUnavailable(message: String) : IOException(message)

/** The three URLs one player response offers for a single play. */
internal data class PlaybackTracking(
    val playbackUrl: HttpUrl,
    val watchtimeUrl: HttpUrl?,
    val atrUrl: HttpUrl?
)

/**
 * The player revision, read out of the player script. Pure so the shape can be pinned by a test:
 * the field has moved between plain assignments and object literals over the years.
 */
internal fun parseSignatureTimestamp(script: String): Int? =
    Regex("""signatureTimestamp"?\s*[:=]\s*(\d{4,6})""").find(script)?.groupValues?.get(1)?.toIntOrNull()

/** The watched segment, as the web client reports it when a play closes. */
private fun HttpUrl.Builder.watchtime(seconds: Long) {
    setQueryParameter("st", "0")
    setQueryParameter("et", seconds.toString())
    // Where the playhead is, as distinct from how much was heard: `et` bounds a segment, `cmt` is
    // a position, and the web client sends both.
    setQueryParameter("cmt", seconds.toString())
    setQueryParameter("state", "paused")
    setQueryParameter("final", "1")
}
