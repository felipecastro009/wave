package com.wave.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val MB_BASE_URL = "https://musicbrainz.org/ws/2"
private const val MB_MIN_INTERVAL_MS = 1_000L
private const val MB_TIMEOUT_MS = 10_000

data class MusicBrainzResponse(val status: Int, val body: String)

// Injectable transport; implementations throw IOException when the device is offline.
fun interface MusicBrainzTransport {
    suspend fun get(url: String, userAgent: String): MusicBrainzResponse
}

// HTTPS-only transport restricted to musicbrainz.org; the INTERNET permission exists only in the debug manifest.
internal val HttpsTransport = MusicBrainzTransport { url, userAgent ->
    require(url.startsWith("$MB_BASE_URL/")) { "Destino não permitido" }
    withContext(Dispatchers.IO) {
        WaveOfflineNetwork.requireOnline("metadata")
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = MB_TIMEOUT_MS
            connection.readTimeout = MB_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            MusicBrainzResponse(status, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }
}

// Pilot switch read when MusicModel is created; instrumented tests turn it off so gates never reach the network (DEC-RAES-012).
internal var musicBrainzPilot = BuildConfig.MB_PILOT

// Remote search source for Buscar; null when the pilot flag is off (release build).
fun remoteSearchSource(
    enabled: Boolean = musicBrainzPilot,
    userAgent: String = BuildConfig.MB_USER_AGENT,
    transport: MusicBrainzTransport = HttpsTransport
): MusicBrainzCatalog? = if (enabled) MusicBrainzCatalog(transport, userAgent) else null

// Buscar outcome: real metadata, or the simulated catalog with the reason for the fallback.
sealed interface RemoteSearch {
    data class Real(val releases: List<Record>, val artists: List<Record>, val releasesNext: CatalogCursor?, val artistsNext: CatalogCursor?) : RemoteSearch
    data class Fallback(val reason: CatalogResult<*>) : RemoteSearch
}

// Fetches releases then artists (serial, throttled); `after` requests the next page of each list that still has a cursor.
// Any failure state falls back to the simulated catalog.
suspend fun CatalogRepository.searchRemote(query: String, after: RemoteSearch.Real? = null, limit: Int = 25): RemoteSearch {
    fun <T> items(result: CatalogResult<T>): Pair<List<T>, CatalogCursor?>? = when (result) {
        is CatalogResult.Success -> result.items to result.next
        CatalogResult.Empty -> emptyList<T>() to null
        else -> null
    }
    val first = if (after != null && after.releasesNext == null) CatalogResult.Empty else searchReleases(query, after?.releasesNext, limit)
    val r = items(first)
    val second = if (after != null && after.artistsNext == null) CatalogResult.Empty else searchArtists(query, after?.artistsNext, limit)
    val a = items(second)
    if (r == null && a?.first.isNullOrEmpty()) return RemoteSearch.Fallback(first)
    if (a == null && r?.first.isNullOrEmpty()) return RemoteSearch.Fallback(second)
    return RemoteSearch.Real(r?.first.orEmpty(), a?.first.orEmpty(), r?.second, a?.second)
}

// Home "Lançamentos em alta": official releases dated in the given year.
suspend fun CatalogRepository.latestReleases(year: Int, limit: Int = 10): CatalogResult<Record> =
    searchReleases("date:[$year-01-01 TO $year-12-31] AND status:official", null, limit)

internal suspend fun CatalogRepository.recentReleases(
    country: String,
    artists: List<String> = emptyList(),
    today: java.time.LocalDate = java.time.LocalDate.now()
): CatalogResult<Record> {
    require(country.isEmpty() || country.matches(Regex("[A-Z]{2}")))
    val query = buildList {
        add("date:[${today.minusDays(90)} TO $today]")
        add("status:official")
        if (country.isNotEmpty()) add("country:$country")
        if (artists.isNotEmpty()) add(artists.take(4).joinToString(" OR ", "(", ")") { artist ->
            val term = artist.replace("\\", "\\\\").replace("\"", "\\\"")
            "artist:\"$term\""
        })
    }.joinToString(" AND ")
    return searchReleases(query, limit = 12)
}

// Album page of a real release: CC0 metadata only, no cover (Cover Art Archive is out of scope) and no playback.
data class RemoteRelease(val record: Record, val date: String, val type: String, val artist: Record?, val entries: List<TrackEntry>)

// CC0 core data only: tags, genres, ratings and annotation are CC BY-NC-SA (V13-03-F03) and user-* require login.
internal val MB_ALLOWED_INC = setOf("artist-credits", "recordings", "releases", "release-groups", "media", "isrcs", "labels")

internal fun musicBrainzInc(vararg inc: String): String {
    inc.forEach { require(it in MB_ALLOWED_INC) { "inc= não permitido: $it" } }
    return inc.joinToString("+")
}

private val USER_AGENT_FORMAT = Regex("""Wave/\S+ \( \S.* \)""")

class MusicBrainzCatalog(
    private val transport: MusicBrainzTransport,
    userAgent: String?,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: suspend (Long) -> Unit = { delay(it) }
) : CatalogRepository {
    // Missing or malformed value disables every request; there is no generic fallback.
    private val userAgent = userAgent?.takeIf(USER_AGENT_FORMAT::matches)
    private val gate = Mutex()
    private var lastRequestAt: Long? = null

    // No synchronous cache yet (TTL arrives in V15): synchronous members stay empty, suspend queries hit the service.
    override val records = emptyList<Record>()
    override val tracks = emptyList<Track>()
    override fun entriesFor(record: Record) = emptyList<TrackEntry>()
    override fun tracksFor(record: Record) = emptyList<Track>()
    override fun search(query: String) = emptyList<Track>()
    override fun matches(query: String, metadata: String) = textMatches(query, metadata)

    override suspend fun searchTracks(query: String, cursor: CatalogCursor?, limit: Int): CatalogResult<Track> {
        val offset = offsetOf(cursor) ?: return CatalogResult.Failure("Cursor inválido")
        return fetch("recording", mapOf("query" to query, "limit" to "$limit", "offset" to "$offset")) { json ->
            page(json, "recordings", "count", offset) { recording ->
                val release = recording.list("releases").firstOrNull() as? Map<*, *>
                val artists = credits(recording)
                val record = Record(release?.text("id").orEmpty(), release?.text("title").orEmpty(), artists.joinToString(", "), "", ArtKey.Jade)
                Track(recording.text("id"), recording.text("title"), record, seconds(recording), artists, artwork = null)
            }
        }
    }

    override suspend fun searchReleases(query: String, cursor: CatalogCursor?, limit: Int): CatalogResult<Record> =
        searchEntity("release", "releases", query, cursor, limit, ::record)

    // Artists map to Record with an empty name; RecordRow shows record.artist as the title.
    override suspend fun searchArtists(query: String, cursor: CatalogCursor?, limit: Int): CatalogResult<Record> =
        searchEntity("artist", "artists", query, cursor, limit) { Record(it.text("id"), "", it.text("name"), "", ArtKey.Jade) }

    private suspend fun searchEntity(entity: String, key: String, query: String, cursor: CatalogCursor?, limit: Int, item: (Map<*, *>) -> Record): CatalogResult<Record> {
        val offset = offsetOf(cursor) ?: return CatalogResult.Failure("Cursor inválido")
        return fetch(entity, mapOf("query" to query, "limit" to "$limit", "offset" to "$offset")) { json -> page(json, key, "count", offset, item) }
    }

    // artist is a MusicBrainz artist MBID.
    override suspend fun artistReleases(artist: String, cursor: CatalogCursor?, limit: Int): CatalogResult<Record> {
        val offset = offsetOf(cursor) ?: return CatalogResult.Failure("Cursor inválido")
        val params = mapOf("artist" to artist, "limit" to "$limit", "offset" to "$offset")
        return fetch("release", params, musicBrainzInc("artist-credits")) { json ->
            page(json, "releases", "release-count", offset, ::record)
        }
    }

    override suspend fun releaseEntries(releaseId: String, cursor: CatalogCursor?, limit: Int): CatalogResult<TrackEntry> {
        require(limit > 0)
        val offset = offsetOf(cursor) ?: return CatalogResult.Failure("Cursor inválido")
        val path = "release/" + URLEncoder.encode(releaseId, "UTF-8")
        return fetch(path, emptyMap(), musicBrainzInc("recordings", "artist-credits")) { json ->
            val entries = entries(json)
            if (entries.isEmpty()) return@fetch CatalogResult.Empty
            val start = offset.coerceAtMost(entries.size)
            val end = minOf(entries.size, start + limit)
            CatalogResult.Success(entries.subList(start, end), CatalogCursor("$end").takeIf { end < entries.size })
        }
    }

    override suspend fun release(releaseId: String): CatalogResult<RemoteRelease> {
        val path = "release/" + URLEncoder.encode(releaseId, "UTF-8")
        return fetch(path, emptyMap(), musicBrainzInc("recordings", "artist-credits", "release-groups")) { json ->
            val group = json["release-group"] as? Map<*, *>
            val credit = json.list("artist-credit").firstOrNull() as? Map<*, *>
            val artist = credit?.let { c -> (c["artist"] as? Map<*, *>)?.let { Record(it.text("id"), "", c.text("name"), "", ArtKey.Jade) } }
            val release = RemoteRelease(record(json), json["date"] as? String ?: "", group?.get("primary-type") as? String ?: "", artist, entries(json))
            CatalogResult.Success(listOf(release), null)
        }
    }

    private fun entries(json: Map<*, *>): List<TrackEntry> {
        val record = record(json)
        return json.list("media").flatMap { (it as? Map<*, *> ?: invalid()).list("tracks") }.map {
            val track = it as? Map<*, *> ?: invalid()
            val recording = track["recording"] as? Map<*, *> ?: invalid()
            val artists = if (track["artist-credit"] != null) credits(track) else credits(json)
            TrackEntry(track.text("id"), Track(recording.text("id"), track.text("title"), record, seconds(track), artists, artwork = null))
        }
    }

    private suspend fun <T> fetch(path: String, params: Map<String, String>, inc: String? = null, map: (Map<*, *>) -> CatalogResult<T>): CatalogResult<T> {
        val agent = userAgent ?: return CatalogResult.NotConfigured
        val query = (params + ("fmt" to "json")).entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" } +
            inc?.let { "&inc=$it" }.orEmpty()
        val response = try {
            gate.withLock { throttle(); transport.get("$MB_BASE_URL/$path?$query", agent) }
        } catch (e: IOException) {
            return CatalogResult.Offline
        }
        return when (response.status) {
            in 200..299 -> try {
                map(parseJson(response.body) as? Map<*, *> ?: invalid())
            } catch (e: InvalidMusicBrainzResponse) {
                CatalogResult.InvalidResponse
            }
            404 -> CatalogResult.Empty
            429 -> CatalogResult.RateLimited
            503 -> CatalogResult.ServiceUnavailable
            else -> CatalogResult.Failure("HTTP ${response.status}")
        }
    }

    // Serial limiter: at most one request per MB_MIN_INTERVAL_MS (DEC-RAES-007).
    private suspend fun throttle() {
        lastRequestAt?.let { last ->
            val wait = MB_MIN_INTERVAL_MS - (clock() - last)
            if (wait > 0) sleep(wait)
        }
        lastRequestAt = clock()
    }

    private fun offsetOf(cursor: CatalogCursor?): Int? =
        if (cursor == null) 0 else cursor.token.toIntOrNull()?.takeIf { it >= 0 }

    private fun <T> page(json: Map<*, *>, key: String, countKey: String, offset: Int, item: (Map<*, *>) -> T): CatalogResult<T> {
        val items = json.list(key).map { item(it as? Map<*, *> ?: invalid()) }
        val count = (json[countKey] as? Number)?.toInt() ?: invalid()
        if (items.isEmpty()) return CatalogResult.Empty
        val end = offset + items.size
        return CatalogResult.Success(items, CatalogCursor("$end").takeIf { end < count })
    }

    // Only CC0 fields are read; tags, genres, rating and annotation in the body are ignored.
    private fun record(json: Map<*, *>) =
        Record(json.text("id"), json.text("title"), credits(json).joinToString(", "), "", ArtKey.Jade)

    private fun credits(json: Map<*, *>) = json.list("artist-credit").map { (it as? Map<*, *> ?: invalid()).text("name") }
    private fun seconds(json: Map<*, *>) = (json["length"] as? Number)?.toInt()?.div(1000) ?: 0
    private fun Map<*, *>.text(key: String) = this[key] as? String ?: invalid()
    private fun Map<*, *>.list(key: String) = this[key] as? List<*> ?: emptyList<Any?>()
}

private class InvalidMusicBrainzResponse : Exception()

private fun invalid(): Nothing = throw InvalidMusicBrainzResponse()

// Minimal JSON reader so the adapter needs no third-party dependency; Android's org.json is stubbed in JVM tests.
internal fun parseJson(text: String): Any? = JsonReader(text).run {
    val value = value()
    skipWs()
    if (i != text.length) invalid()
    value
}

private class JsonReader(private val s: String) {
    var i = 0
    private var depth = 0

    fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }

    fun value(): Any? {
        skipWs()
        if (i >= s.length) invalid()
        return when (s[i]) {
            '{' -> {
                if (++depth > MAX_DEPTH) invalid()
                try { obj() } finally { depth-- }
            }
            '[' -> {
                if (++depth > MAX_DEPTH) invalid()
                try { arr() } finally { depth-- }
            }
            '"' -> str()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> num()
        }
    }

    private companion object {
        const val MAX_DEPTH = 64
    }

    private fun word(w: String, v: Any?): Any? {
        if (!s.startsWith(w, i)) invalid()
        i += w.length
        return v
    }

    private fun peek(c: Char): Boolean { skipWs(); return i < s.length && s[i] == c }
    private fun expect(c: Char) { if (!peek(c)) invalid(); i++ }
    private fun comma() = peek(',').also { if (it) i++ }

    private fun obj(): Map<String, Any?> {
        expect('{')
        val map = LinkedHashMap<String, Any?>()
        if (peek('}')) { i++; return map }
        do {
            skipWs()
            val key = str()
            expect(':')
            map[key] = value()
        } while (comma())
        expect('}')
        return map
    }

    private fun arr(): List<Any?> {
        expect('[')
        val list = ArrayList<Any?>()
        if (peek(']')) { i++; return list }
        do { list += value() } while (comma())
        expect(']')
        return list
    }

    private fun str(): String {
        if (i >= s.length || s[i] != '"') invalid()
        i++
        val out = StringBuilder()
        while (true) {
            if (i >= s.length) invalid()
            when (val c = s[i++]) {
                '"' -> return out.toString()
                '\\' -> {
                    if (i >= s.length) invalid()
                    when (val e = s[i++]) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'u' -> {
                            if (i + 4 > s.length) invalid()
                            out.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: invalid())
                            i += 4
                        }
                        '"', '\\', '/' -> out.append(e)
                        else -> invalid()
                    }
                }
                else -> out.append(c)
            }
        }
    }

    private fun num(): Double {
        val start = i
        while (i < s.length && s[i] in "+-0123456789.eE") i++
        return s.substring(start, i).toDoubleOrNull() ?: invalid()
    }
}
