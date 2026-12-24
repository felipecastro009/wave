package com.wave.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal data class LyricLine(val atMs: Long, val text: String)

internal sealed interface Lyrics {
    data class Synced(val lines: List<LyricLine>) : Lyrics
    data class Plain(val lines: List<String>) : Lyrics
    data object Unavailable : Lyrics
}

internal fun interface LyricsRepository {
    fun forTrack(track: Track): Lyrics
}

private val originalVerses = listOf(
    "Quando a cidade apaga", "Resta uma luz no cais", "O vento atravessa a janela",
    "E muda o rumo dos sinais", "Há um caminho sob a água", "Que a maré deixou escrever",
    "Se a noite demora na areia", "Deixo o silêncio responder", "O céu se dobra no espelho",
    "A madrugada chega devagar", "Guardo um pedaço do horizonte", "Até a luz voltar"
)

internal val originalLyrics = LyricsRepository { track ->
    val durationMs = (track.seconds.takeIf { it > 0 } ?: 180) * 1000L
    Lyrics.Synced(originalVerses.mapIndexed { index, verse ->
        LyricLine(index * durationMs / originalVerses.size, verse)
    })
}

internal fun activeLyricLine(lines: List<LyricLine>, positionMs: Long) =
    lines.indexOfLast { it.atMs <= positionMs }.coerceAtLeast(0)

private val lrcStamp = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?]""")

internal fun parseLrc(raw: String): List<LyricLine> = buildList {
    for (line in raw.lines()) {
        val matches = lrcStamp.findAll(line).toList()
        if (matches.isEmpty()) continue
        val text = line.replace(lrcStamp, "").trim()
        if (text.isBlank()) continue
        for (m in matches) {
            val min = m.groupValues[1].toLongOrNull() ?: continue
            val sec = m.groupValues[2].toLongOrNull() ?: continue
            val fracStr = m.groupValues[3]
            val ms = when (fracStr.length) {
                0 -> 0L
                1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                else -> fracStr.take(3).toLongOrNull() ?: 0L
            }
            add(LyricLine(min * 60_000L + sec * 1_000L + ms, text))
        }
    }
}.sortedBy(LyricLine::atMs)

internal data class LrclibOutcome(val lyrics: Lyrics, val transient: Boolean = false)

internal data class LyricsPhraseHit(
    val trackName: String,
    val artistName: String,
    val albumName: String,
    val durationSeconds: Int,
    val snippet: String,
    val synced: Boolean
)

/**
 * The network half of LRCLIB with its client and host injected, so a test can point it at a local
 * server and observe the request instead of mocking it. [LrclibClient] owns the shared client and
 * the cache; this class only talks HTTP.
 */
internal class LrclibApi(
    private val http: OkHttpClient,
    private val baseUrl: String = "https://lrclib.net"
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private sealed interface Response {
        data class Ok(val body: kotlinx.serialization.json.JsonElement) : Response
        data object NotFound : Response
        data object Transient : Response
    }

    suspend fun lookup(title: String, artist: String, seconds: Int): LrclibOutcome =
        withContext(Dispatchers.IO) {
            var transient = false
            val exact = fetchGet(title, artist, seconds)
            val exactLyrics = when (exact) {
                is Response.Ok -> parseEntry(exact.body as? JsonObject)
                Response.Transient -> { transient = true; null }
                Response.NotFound -> null
            }
            if (exactLyrics != null) return@withContext LrclibOutcome(exactLyrics)
            val search = fetchSearch(title, artist, seconds)
            val searched = when (search) {
                is Response.Ok -> parseSearch(search.body as? JsonArray, title, artist, seconds)
                Response.Transient -> {
                    transient = true
                    null
                }
                Response.NotFound -> null
            }
            if (searched != null) LrclibOutcome(searched) else LrclibOutcome(Lyrics.Unavailable, transient)
        }

    private suspend fun request(url: String): Response = try {
        val req = Request.Builder().url(url).header("User-Agent", "Wave/1.0").build()
        // `execute()` inside `withContext(IO)` ignores cancellation, which turned the caller's
        // `withTimeoutOrNull(8s)` into a floor as long as the socket's own readTimeout (10s).
        http.executeCancellable(req) { resp ->
            when {
                resp.isSuccessful -> Response.Ok(json.parseToJsonElement(resp.body.string()))
                resp.code == 404 || resp.code == 400 -> Response.NotFound
                else -> Response.Transient
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Throwable) {
        Response.Transient
    }

    private suspend fun fetchGet(title: String, artist: String, seconds: Int): Response {
        if (title.isBlank() || artist.isBlank()) return Response.NotFound
        val q = buildString {
            append("$baseUrl/api/get?track_name=")
            append(URLEncoder.encode(title, "UTF-8"))
            append("&artist_name=")
            append(URLEncoder.encode(artist, "UTF-8"))
            if (seconds > 0) append("&duration=").append(seconds)
        }
        return request(q)
    }

    private suspend fun fetchSearch(title: String, artist: String, seconds: Int): Response {
        if (title.isBlank() && artist.isBlank()) return Response.NotFound
        val q = buildString {
            append("$baseUrl/api/search?track_name=")
            append(URLEncoder.encode(title, "UTF-8"))
            if (artist.isNotBlank()) append("&artist_name=").append(URLEncoder.encode(artist, "UTF-8"))
        }
        return request(q)
    }

    private fun parseSearch(body: JsonArray?, title: String, artist: String, seconds: Int): Lyrics? {
        if (body == null) return null
        data class Candidate(val obj: JsonObject, val score: Int, val synced: Boolean, val diff: Int)
        val candidates = body.mapNotNull { it as? JsonObject }.mapNotNull { obj ->
            if (obj.str("instrumental")?.toBoolean() == true) return@mapNotNull null
            val candidateTitle = obj.str("trackName").orEmpty()
            val candidateArtist = obj.str("artistName").orEmpty()
            val duration = obj.str("duration")?.toDoubleOrNull()?.toInt() ?: 0
            val score = lyricsMatchScore(candidateTitle, candidateArtist, duration, title, artist, seconds)
            if (score < 50) return@mapNotNull null
            val synced = !obj.str("syncedLyrics").isNullOrBlank()
            val plain = !obj.str("plainLyrics").isNullOrBlank()
            if (!synced && !plain) return@mapNotNull null
            val diff = if (seconds > 0 && duration > 0) kotlin.math.abs(duration - seconds) else 0
            Candidate(obj, score, synced, diff)
        }
        val ranked = candidates.sortedWith(
            compareByDescending<Candidate> { it.synced }
                .thenByDescending { it.score }
                .thenBy { it.diff }
        )
        for (candidate in ranked) parseEntry(candidate.obj)?.let { return it }
        return null
    }

    private fun parseEntry(obj: JsonObject?): Lyrics? {
        if (obj == null) return null
        if (obj.str("instrumental")?.toBoolean() == true) return null
        if (obj.str("syncedLyrics")?.takeIf(String::isNotBlank) != null) {
            obj.str("syncedLyrics")?.takeIf(String::isNotBlank)?.let { raw ->
                val parsed = parseLrc(raw)
                if (parsed.isNotEmpty()) return Lyrics.Synced(parsed)
            }
        }
        obj.str("plainLyrics")?.takeIf(String::isNotBlank)?.let { raw ->
            val lines = raw.lines().map(String::trim).filter(String::isNotBlank)
            if (lines.isNotEmpty()) return Lyrics.Plain(lines)
        }
        return null
    }

    suspend fun searchByPhrase(phrase: String): List<LyricsPhraseHit> = withContext(Dispatchers.IO) {
        val clean = phrase.trim()
        if (clean.length < 3) return@withContext emptyList()
        val url = "$baseUrl/api/search?q=" + URLEncoder.encode(clean, "UTF-8")
        val body = (request(url) as? Response.Ok)?.body as? JsonArray ?: return@withContext emptyList()
        val needle = lyricsNormalize(clean)
        body.mapNotNull { it as? JsonObject }.mapNotNull { obj ->
            val trackName = obj.str("trackName")?.trim().orEmpty()
            val artistName = obj.str("artistName")?.trim().orEmpty()
            if (trackName.isBlank() || artistName.isBlank()) return@mapNotNull null
            val albumName = obj.str("albumName")?.trim().orEmpty()
            val duration = obj.str("duration")?.toDoubleOrNull()?.toInt() ?: 0
            val syncedRaw = obj.str("syncedLyrics").orEmpty()
            val plainRaw = obj.str("plainLyrics").orEmpty()
            val candidateLines = when {
                syncedRaw.isNotBlank() -> parseLrc(syncedRaw).map(LyricLine::text)
                plainRaw.isNotBlank() -> plainRaw.lines().map(String::trim).filter(String::isNotBlank)
                else -> emptyList()
            }
            val matchingLine = candidateLines.firstOrNull { line ->
                needle.isNotBlank() && lyricsNormalize(line).contains(needle)
            } ?: candidateLines.firstOrNull().orEmpty()
            LyricsPhraseHit(
                trackName = trackName,
                artistName = artistName,
                albumName = albumName,
                durationSeconds = duration,
                snippet = matchingLine,
                synced = syncedRaw.isNotBlank()
            )
        }.distinctBy { "${lyricsNormalize(it.artistName)}|${lyricsNormalize(it.trackName)}" }
            .take(20)
    }
}

internal object LrclibClient {
    private val api = LrclibApi(
        OkHttpClient.Builder()
            .waveNetwork("lyrics")
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .qaAudit()
            .build()
    )
    private val cache = ConcurrentHashMap<String, Lyrics>()
    private val cleanTitleRegex = Regex("""\s*[\[(](?:official|video|audio|lyric|ao vivo|live|hd|4k|remaster)[^)\]]*[\])]""", RegexOption.IGNORE_CASE)

    suspend fun fetch(track: Track): Lyrics = fetchOutcome(track).lyrics

    suspend fun fetchOutcome(track: Track): LrclibOutcome {
        cache[track.id]?.let { return LrclibOutcome(it) }
        val cleanTitle = track.title.replace(cleanTitleRegex, "").trim().ifBlank { track.title }
        val artist = track.artists.firstOrNull(String::isNotBlank) ?: track.artistLabel
        val outcome = api.lookup(cleanTitle, artist, track.seconds)
        if (outcome.lyrics !is Lyrics.Unavailable) {
            if (cache.size >= 64) cache.clear()
            cache[track.id] = outcome.lyrics
        }
        return outcome
    }

    suspend fun searchByPhrase(phrase: String): List<LyricsPhraseHit> = api.searchByPhrase(phrase)
}

internal fun lyricsNormalize(value: String): String {
    val decomposed = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
    return decomposed.replace(Regex("\\p{M}+"), "")
        .lowercase(java.util.Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()
}

internal fun lyricsTokenOverlap(a: String, b: String): Double {
    val left = a.split(' ').filter(String::isNotBlank).toSet()
    val right = b.split(' ').filter(String::isNotBlank).toSet()
    if (left.isEmpty() || right.isEmpty()) return 0.0
    val common = left.count { it in right }
    return common.toDouble() / minOf(left.size, right.size)
}

/** Scores a title/artist/duration candidate against the playing track; negative means mismatch. */
internal fun lyricsMatchScore(
    candidateTitle: String,
    candidateArtist: String,
    candidateDuration: Int,
    title: String,
    artist: String,
    seconds: Int
): Int {
    val ct = lyricsNormalize(candidateTitle)
    val t = lyricsNormalize(title)
    if (t.isNotBlank() && ct.isNotBlank()) {
        if (ct != t && !ct.contains(t) && !t.contains(ct) && lyricsTokenOverlap(t, ct) < 0.6) return -1
    }
    var score = 0
    when {
        t.isNotBlank() && ct == t -> score += 80
        t.isNotBlank() && (ct.contains(t) || t.contains(ct)) -> score += 55
        t.isNotBlank() && lyricsTokenOverlap(t, ct) >= 0.6 -> score += 35
    }
    val ca = lyricsNormalize(candidateArtist)
    val a = lyricsNormalize(artist)
    if (a.isNotBlank() && ca.isNotBlank()) {
        if (ca == a) score += 50
        else if (ca.contains(a) || a.contains(ca) || lyricsTokenOverlap(a, ca) >= 0.5) score += 35
        else return -1
    }
    if (seconds > 0 && candidateDuration > 0) {
        val diff = kotlin.math.abs(candidateDuration - seconds)
        if (diff > 20) return -1
        score += when {
            diff <= 2 -> 40
            diff <= 5 -> 30
            diff <= 10 -> 10
            else -> -10
        }
    }
    return score
}
