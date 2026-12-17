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

internal object LrclibClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .qaAudit()
        .build()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cache = ConcurrentHashMap<String, Lyrics>()
    private val cleanTitleRegex = Regex("""\s*[\[(](?:official|video|audio|lyric|ao vivo|live|hd|4k|remaster)[^)\]]*[\])]""", RegexOption.IGNORE_CASE)

    suspend fun fetch(track: Track): Lyrics {
        cache[track.id]?.let { return it }
        val cleanTitle = track.title.replace(cleanTitleRegex, "").trim().ifBlank { track.title }
        val artist = track.artists.firstOrNull(String::isNotBlank) ?: track.artistLabel
        val result = withContext(Dispatchers.IO) {
            fetchGet(cleanTitle, artist, track.seconds)
                ?: fetchSearch(cleanTitle, artist, track.seconds)
                ?: Lyrics.Unavailable
        }
        if (cache.size >= 64) cache.clear()
        cache[track.id] = result
        return result
    }

    private fun fetchGet(title: String, artist: String, seconds: Int): Lyrics? = runCatching {
        if (title.isBlank() || artist.isBlank()) return@runCatching null
        val q = buildString {
            append("https://lrclib.net/api/get?track_name=")
            append(URLEncoder.encode(title, "UTF-8"))
            append("&artist_name=")
            append(URLEncoder.encode(artist, "UTF-8"))
            if (seconds > 0) append("&duration=$seconds")
        }
        val req = Request.Builder().url(q).header("User-Agent", "Wave/1.0").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            parseEntry(json.parseToJsonElement(resp.body.string()) as? JsonObject ?: return@runCatching null)
        }
    }.getOrNull()

    private fun fetchSearch(title: String, artist: String, seconds: Int): Lyrics? = runCatching {
        val query = listOf(title, artist).filter(String::isNotBlank).joinToString(" ")
        if (query.isBlank()) return@runCatching null
        val url = "https://lrclib.net/api/search?q=${URLEncoder.encode(query, "UTF-8")}"
        val req = Request.Builder().url(url).header("User-Agent", "Wave/1.0").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            val arr = json.parseToJsonElement(resp.body.string()) as? JsonArray ?: return@runCatching null
            val candidates = arr.mapNotNull { it as? JsonObject }
            val best = candidates.firstOrNull { obj ->
                !obj.str("syncedLyrics").isNullOrBlank() &&
                    (seconds <= 0 || kotlin.math.abs((obj.str("duration")?.toDoubleOrNull()?.toInt() ?: seconds) - seconds) <= 8)
            } ?: candidates.firstOrNull { !it.str("syncedLyrics").isNullOrBlank() }
                ?: candidates.firstOrNull { !it.str("plainLyrics").isNullOrBlank() }
                ?: return@runCatching null
            parseEntry(best)
        }
    }.getOrNull()

    private fun parseEntry(obj: JsonObject): Lyrics? {
        obj.str("syncedLyrics")?.takeIf(String::isNotBlank)?.let { raw ->
            val parsed = parseLrc(raw)
            if (parsed.isNotEmpty()) return Lyrics.Synced(parsed)
        }
        obj.str("plainLyrics")?.takeIf(String::isNotBlank)?.let { raw ->
            val lines = raw.lines().map(String::trim).filter(String::isNotBlank)
            if (lines.isNotEmpty()) return Lyrics.Plain(lines)
        }
        return null
    }
}
