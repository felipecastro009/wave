package com.wave.music

import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class WordTiming(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

internal data class RichLyricLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<WordTiming> = emptyList(),
    val romanized: String? = null
)

internal data class MultiProviderLyricsResult(
    val lyrics: Lyrics,
    val richLines: List<RichLyricLine> = emptyList(),
    val provider: String = "",
    /** True when at least one provider timed out; never cached as a confirmed absence. */
    val transient: Boolean = false
)

/**
 * Parallel multi-provider lyrics fetcher with quality-tiered scoring:
 * Word-synced TTML/ELRC (tier 2) > Line-synced LRC (tier 1) > Plain text (tier 0).
 * Combines SimpMusic (direct YouTube videoId lookup), BetterLyrics (TTML word sync),
 * LRCLIB (existing Wave client), and YouTube Music plain fallback.
 */
internal object MultiProviderLyrics {

    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .qaAudit()
        .build()

    private val elrcWordRegex = Regex("""<(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?>([^<]+)""")
    private val ttmlLineRegex = Regex("""<p\b([^>]*)>(.*?)</p>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val ttmlSpanRegex = Regex("""<span\b([^>]*)>(.*?)</span>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val attrRegex = Regex("""(\w+)\s*=\s*"([^"]*)"""")
    private val xmlTags = Regex("""<[^>]+>""")

    private val resultCache = object : LinkedHashMap<String, MultiProviderLyricsResult>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MultiProviderLyricsResult>?) = size > 32
    }
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<MultiProviderLyricsResult>>()
    private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal fun lyricsCacheKey(track: Track, languageTag: String): String =
        "${track.id}|${track.seconds}|${languageTag.lowercase(Locale.ROOT)}|v1"

    suspend fun fetchBest(
        track: Track,
        languageTag: String = "",
        ytmPlainFallback: suspend () -> String?
    ): MultiProviderLyricsResult {
        val key = lyricsCacheKey(track, languageTag)
        val videoId = track.id.removePrefix(YTM_PREFIX)
        return fetchBestCached(
            key = key,
            providers = listOf(
                { timedLyricsResult(5_000L) { fetchBetterLyricsTtml(track) } },
                { if (track.id.startsWith(YTM_PREFIX)) timedLyricsResult(4_500L) { fetchSimpMusic(videoId) } else null },
                {
                    timedLyricsResult(5_000L) {
                        val res = LrclibClient.fetch(track)
                        if (res is Lyrics.Unavailable) null else MultiProviderLyricsResult(res, provider = "LRCLIB")
                    }
                }
            ),
            ytmPlainFallback = ytmPlainFallback
        )
    }

    /** Distinguishes a timed-out provider from a completed no-lyrics answer. */
    internal suspend fun timedLyricsResult(
        timeoutMs: Long,
        load: suspend () -> MultiProviderLyricsResult?
    ): MultiProviderLyricsResult? {
        var completed = false
        val result = withTimeoutOrNull(timeoutMs) {
            load().also { completed = true }
        }
        return if (completed) result else MultiProviderLyricsResult(Lyrics.Unavailable, transient = true)
    }

    /**
     * Session-only final-result cache with shared in-flight work. A quality-3 result can return
     * before slower lower-priority providers; the caller does not wait for them. Loser jobs are
     * not cancelled because the HTTP layer is not cancellable yet (see NET-004).
     */
    internal suspend fun fetchBestCached(
        key: String,
        providers: List<suspend () -> MultiProviderLyricsResult?>,
        ytmPlainFallback: suspend () -> String?
    ): MultiProviderLyricsResult {
        synchronized(resultCache) {
            resultCache[key]?.let {
                QaAudit.cache("lyrics", "memory", true)
                return it
            }
        }
        QaAudit.cache("lyrics", "memory", false)
        val deferred = CompletableDeferred<MultiProviderLyricsResult>()
        val existing = inFlight.putIfAbsent(key, deferred)
        if (existing != null) {
            QaAudit.shared("lyrics")
            return existing.await()
        }
        QaAudit.logical("lyrics")
        fetchScope.launch {
            val result = try {
                raceProviders(providers, ytmPlainFallback)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                MultiProviderLyricsResult(Lyrics.Unavailable)
            }
            if (result.lyrics !is Lyrics.Unavailable) {
                synchronized(resultCache) { resultCache[key] = result }
            }
            deferred.complete(result)
            inFlight.remove(key, deferred)
        }
        return deferred.await()
    }

    private suspend fun raceProviders(
        providers: List<suspend () -> MultiProviderLyricsResult?>,
        ytmPlainFallback: suspend () -> String?
    ): MultiProviderLyricsResult {
        var transientFailure = false
        if (providers.isNotEmpty()) {
            val channel = Channel<Pair<Int, MultiProviderLyricsResult?>>(Channel.UNLIMITED)
            val pending = providers.indices.toMutableSet()
            providers.forEachIndexed { index, provider ->
                fetchScope.launch {
                    var result: MultiProviderLyricsResult? = null
                    try {
                        result = provider()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        result = null
                    } finally {
                        channel.trySend(index to result)
                    }
                }
            }
            val candidates = mutableListOf<Pair<Int, MultiProviderLyricsResult>>()
            while (pending.isNotEmpty()) {
                val (index, result) = channel.receive()
                pending.remove(index)
                if (result != null && result.transient) transientFailure = true
                if (result != null && qualityScore(result) > 0) {
                    candidates += index to result
                    val best = bestCandidate(candidates)
                    if (qualityScore(best.second) == 3 && pending.none { it < best.first }) {
                        channel.close()
                        return best.second
                    }
                }
            }
            val best = candidates.takeIf { it.isNotEmpty() }?.let(::bestCandidate)
            if (best != null) return best.second
        }
        val ytmText = try {
            ytmPlainFallback()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            transientFailure = true
            null
        }
        val lines = ytmText?.lines()?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
        return if (lines.isNotEmpty()) {
            MultiProviderLyricsResult(Lyrics.Plain(lines), provider = "YouTube Music")
        } else {
            MultiProviderLyricsResult(Lyrics.Unavailable, transient = transientFailure)
        }
    }

    private fun bestCandidate(
        candidates: List<Pair<Int, MultiProviderLyricsResult>>
    ): Pair<Int, MultiProviderLyricsResult> =
        candidates.sortedWith(
            compareByDescending<Pair<Int, MultiProviderLyricsResult>> { qualityScore(it.second) }
                .thenBy { it.first }
        ).first()

    fun clearCache() {
        synchronized(resultCache) { resultCache.clear() }
        inFlight.clear()
    }

    private fun qualityScore(res: MultiProviderLyricsResult): Int = when {
        res.richLines.any { it.words.isNotEmpty() } -> 3
        res.lyrics is Lyrics.Synced -> 2
        res.lyrics is Lyrics.Plain -> 1
        else -> 0
    }

    private fun fetchSimpMusic(videoId: String): MultiProviderLyricsResult? = runCatching {
        val req = Request.Builder()
            .url("https://api-lyrics.simpmusic.org/v1/$videoId")
            .header("User-Agent", "WaveMusic/1.0")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body.string()
            if (body.length > 512 * 1024) return@use null
            val root = JSONObject(body)
            val data = root.optJSONArray("data")?.optJSONObject(0) ?: root.optJSONObject("data") ?: return@use null
            val synced = data.optString("syncedLyrics").takeIf(String::isNotBlank)
            val rich = data.optString("richSyncLyrics").takeIf(String::isNotBlank)
            val plain = data.optString("plainLyrics").takeIf(String::isNotBlank)
            if (rich != null) {
                val parsed = parseEnhancedLrc(rich)
                if (parsed.isNotEmpty()) {
                    return@use MultiProviderLyricsResult(
                        lyrics = Lyrics.Synced(parsed.map { LyricLine(it.startMs, it.text) }),
                        richLines = parsed,
                        provider = "SimpMusic"
                    )
                }
            }
            if (synced != null) {
                val parsed = parseEnhancedLrc(synced)
                if (parsed.isNotEmpty()) {
                    return@use MultiProviderLyricsResult(
                        lyrics = Lyrics.Synced(parsed.map { LyricLine(it.startMs, it.text) }),
                        richLines = parsed,
                        provider = "SimpMusic"
                    )
                }
            }
            if (plain != null) {
                val lines = plain.lines().map(String::trim).filter(String::isNotEmpty)
                if (lines.isNotEmpty()) return@use MultiProviderLyricsResult(Lyrics.Plain(lines), provider = "SimpMusic")
            }
            null
        }
    }.getOrNull()

    private fun fetchBetterLyricsTtml(track: Track): MultiProviderLyricsResult? = runCatching {
        val title = URLEncoder.encode(track.title.trim(), "UTF-8")
        val artist = URLEncoder.encode(track.artistLabel.ifBlank { track.record.artist }.trim(), "UTF-8")
        val durParam = track.seconds.takeIf { it > 0 }?.let { "&d=$it" }.orEmpty()
        val req = Request.Builder()
            .url("https://lyrics-api.boidu.dev/getLyrics?s=$title&a=$artist$durParam")
            .header("User-Agent", "WaveMusic/1.0")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body.string()
            if (body.length > 512 * 1024) return@use null
            val ttml = JSONObject(body).optString("ttml").takeIf(String::isNotBlank) ?: return@use null
            val rich = parseTtml(ttml)
            if (rich.isEmpty()) return@use null
            MultiProviderLyricsResult(
                lyrics = Lyrics.Synced(rich.map { LyricLine(it.startMs, it.text) }),
                richLines = rich,
                provider = "BetterLyrics"
            )
        }
    }.getOrNull()

    internal fun parseTtmlTimeMs(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim()
        if (s.endsWith("ms")) return s.removeSuffix("ms").toDoubleOrNull()?.toLong()
        if (s.endsWith("s")) return s.removeSuffix("s").toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        val parts = s.split(':')
        return when (parts.size) {
            2 -> {
                val m = parts[0].toLongOrNull() ?: return null
                val sec = parts[1].toDoubleOrNull() ?: return null
                (m * 60_000L) + (sec * 1000.0).toLong()
            }
            3 -> {
                val h = parts[0].toLongOrNull() ?: return null
                val m = parts[1].toLongOrNull() ?: return null
                val sec = parts[2].toDoubleOrNull() ?: return null
                (h * 3_600_000L) + (m * 60_000L) + (sec * 1000.0).toLong()
            }
            else -> s.toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        }
    }

    internal fun parseTtml(xml: String): List<RichLyricLine> {
        // Lightweight regex-based TTML parser avoids XXE/DTD risks completely.
        val out = ArrayList<RichLyricLine>()
        for (match in ttmlLineRegex.findAll(xml)) {
            val attrs = attrRegex.findAll(match.groupValues[1]).associate { it.groupValues[1] to it.groupValues[2] }
            val startMs = parseTtmlTimeMs(attrs["begin"]) ?: continue
            val endMs = parseTtmlTimeMs(attrs["end"]) ?: (startMs + 3_000L)
            val inner = match.groupValues[2]
            val words = ArrayList<WordTiming>()
            for (span in ttmlSpanRegex.findAll(inner)) {
                val sAttrs = attrRegex.findAll(span.groupValues[1]).associate { it.groupValues[1] to it.groupValues[2] }
                val wStart = parseTtmlTimeMs(sAttrs["begin"]) ?: continue
                val wEnd = parseTtmlTimeMs(sAttrs["end"]) ?: (wStart + 400L)
                val wText = decodeXmlEntities(xmlTags.replace(span.groupValues[2], "")).trim()
                if (wText.isNotEmpty()) words += WordTiming(wStart, wEnd, wText)
            }
            val fullText = if (words.isNotEmpty()) {
                words.joinToString(" ") { it.text }
            } else {
                decodeXmlEntities(xmlTags.replace(inner, "")).trim()
            }
            if (fullText.isNotEmpty()) {
                out += RichLyricLine(
                    startMs = startMs,
                    endMs = endMs,
                    text = fullText,
                    words = words,
                    romanized = romanizeIfNonLatin(fullText)
                )
            }
        }
        return out.sortedBy { it.startMs }
    }

    internal fun parseEnhancedLrc(lrc: String): List<RichLyricLine> {
        val lineRegex = Regex("""^\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?](.*)$""")
        val out = ArrayList<RichLyricLine>()
        for (rawLine in lrc.lines()) {
            val m = lineRegex.matchEntire(rawLine.trim()) ?: continue
            val min = m.groupValues[1].toLongOrNull() ?: continue
            val sec = m.groupValues[2].toLongOrNull() ?: continue
            val frac = m.groupValues[3]
            val ms = when (frac.length) {
                0 -> 0L
                1 -> (frac.toLongOrNull() ?: 0L) * 100L
                2 -> (frac.toLongOrNull() ?: 0L) * 10L
                else -> frac.take(3).toLongOrNull() ?: 0L
            }
            val startMs = min * 60_000L + sec * 1000L + ms
            val rest = m.groupValues[4].trim()
            if (rest.isEmpty()) continue
            val wordMatches = elrcWordRegex.findAll(rest).toList()
            if (wordMatches.isNotEmpty()) {
                val words = wordMatches.mapIndexed { idx, wm ->
                    val wMin = wm.groupValues[1].toLongOrNull() ?: 0L
                    val wSec = wm.groupValues[2].toLongOrNull() ?: 0L
                    val wFrac = wm.groupValues[3]
                    val wMs = when (wFrac.length) {
                        0 -> 0L
                        1 -> (wFrac.toLongOrNull() ?: 0L) * 100L
                        2 -> (wFrac.toLongOrNull() ?: 0L) * 10L
                        else -> wFrac.take(3).toLongOrNull() ?: 0L
                    }
                    val wStart = wMin * 60_000L + wSec * 1000L + wMs
                    val nextStart = wordMatches.getOrNull(idx + 1)?.let { nm ->
                        (nm.groupValues[1].toLongOrNull() ?: 0L) * 60_000L +
                            (nm.groupValues[2].toLongOrNull() ?: 0L) * 1000L
                    } ?: (wStart + 450L)
                    WordTiming(wStart, maxOf(wStart + 120L, nextStart), wm.groupValues[4].trim())
                }.filter { it.text.isNotEmpty() }
                val text = words.joinToString(" ") { it.text }
                out += RichLyricLine(startMs, words.lastOrNull()?.endMs ?: (startMs + 3_000L), text, words, romanizeIfNonLatin(text))
            } else {
                out += RichLyricLine(startMs, startMs + 3_000L, rest, emptyList(), romanizeIfNonLatin(rest))
            }
        }
        return out.sortedBy { it.startMs }
    }

    /** Zero-bloat on-device romanization via Android ICU Transliterator (API 29+). */
    internal fun romanizeIfNonLatin(text: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val hasNonLatin = text.any { ch ->
            val block = Character.UnicodeBlock.of(ch)
            block != Character.UnicodeBlock.BASIC_LATIN &&
                block != Character.UnicodeBlock.LATIN_1_SUPPLEMENT &&
                block != Character.UnicodeBlock.LATIN_EXTENDED_A &&
                block != Character.UnicodeBlock.LATIN_EXTENDED_B &&
                block != Character.UnicodeBlock.GENERAL_PUNCTUATION &&
                Character.isLetter(ch)
        }
        if (!hasNonLatin) return null
        return runCatching {
            val transliterator = android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII")
            transliterator.transliterate(text).trim().takeIf { it.isNotBlank() && it != text }
        }.getOrNull()
    }

    private fun decodeXmlEntities(s: String): String = s
        .replace("&amp;", "&")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
        .replace("&quot;", "\"")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
}
