package com.wave.music

import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * 4-tier cross-platform track matching engine for mapping external recommendations
 * (Spotify imports, Gemini discovery, ListenBrainz, Last.fm) to the canonical YouTube Music recording.
 *
 * Handles Brazilian & international metadata quirks (`part.`, `feat.`, sertanejo duos with `&`,
 * live/remaster tags) and penalizes unwanted derivatives (`karaoke`, `pot-pourri`, `MTG`, `slowed`, `sped up`, `8d`).
 */
internal object TrackMatchingEngine {

    enum class MatchTier { Exact, High, Medium, Rejected }

    data class MatchQuery(
        val title: String,
        val artist: String,
        val durationSec: Int? = null,
        val allowLive: Boolean = false
    )

    data class MatchResult(
        val track: Track,
        val score: Float,
        val tier: MatchTier
    )

    private val matchCache = object : LinkedHashMap<String, Track?>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Track?>?) = size > 256
    }
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Track?>>()

    private val diacritics = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val parensOrBrackets = Regex("[(\\[{][^)\\]}]*[)\\]}]")
    private val featRegex = Regex("\\b(feat\\.?|ft\\.?|featuring|part\\.?|participacao|com|with)\\b.*", RegexOption.IGNORE_CASE)
    private val nonAlnum = Regex("[^a-z0-9\\s]+")
    private val multiSpace = Regex("\\s+")

    private val badDerivatives = listOf(
        "karaoke", "instrumental", "playback", "pot-pourri", "pot pourri",
        "mtg ", "slowed", "reverb", "sped up", "nightcore", "8d audio", "8d ",
        "tributo", "tribute", "cover by", "cover)", "chipmunk", "bass boosted"
    )
    private val liveTags = listOf("ao vivo", "live", "acustico", "acoustic", "unplugged")

    internal fun normalizeText(raw: String, stripFeat: Boolean = true): String {
        var s = Normalizer.normalize(raw, Normalizer.Form.NFD)
            .replace(diacritics, "")
            .lowercase(Locale.ROOT)
        if (stripFeat) {
            s = s.replace(parensOrBrackets, " ")
                .replace(featRegex, " ")
        }
        return s.replace(nonAlnum, " ")
            .replace(multiSpace, " ")
            .trim()
    }

    private fun tokenOverlap(a: String, b: String): Float {
        if (a.isBlank() || b.isBlank()) return 0f
        if (a == b) return 1f
        val ta = a.split(' ').filter { it.length > 1 }.toSet()
        val tb = b.split(' ').filter { it.length > 1 }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return if (a in b || b in a) 0.75f else 0f
        val inter = ta.intersect(tb).size
        val union = ta.union(tb).size
        val jaccard = inter.toFloat() / union.toFloat()
        val containment = inter.toFloat() / minOf(ta.size, tb.size).toFloat()
        return maxOf(jaccard, containment * 0.88f)
    }

    fun scoreCandidate(query: MatchQuery, candidate: Track): MatchResult {
        val qTitle = normalizeText(query.title)
        val cTitle = normalizeText(candidate.title)
        val qArtist = normalizeText(query.artist, stripFeat = false)
        val cArtist = normalizeText(candidate.artistLabel.ifBlank { candidate.record.artist }, stripFeat = false)

        val titleSim = tokenOverlap(qTitle, cTitle)
        val artistSim = if (qArtist.isBlank()) 0.7f else tokenOverlap(qArtist, cArtist)

        var score = (titleSim * 0.60f) + (artistSim * 0.30f)

        // Duration similarity bonus/penalty (tolerance +-4s = full bonus)
        val qDur = query.durationSec
        val cDur = candidate.seconds.takeIf { it > 0 }
        if (qDur != null && qDur > 0 && cDur != null) {
            val diff = abs(qDur - cDur)
            score += when {
                diff <= 4 -> 0.10f
                diff <= 10 -> 0.05f
                diff <= 20 -> 0.0f
                diff <= 45 -> -0.10f
                else -> -0.25f
            }
        } else {
            score += 0.05f
        }

        // Penalize unwanted derivatives unless explicitly requested in the query
        val rawCandidateLower = Normalizer.normalize(
            "${candidate.title} ${candidate.record.name}",
            Normalizer.Form.NFD
        ).replace(diacritics, "").lowercase(Locale.ROOT)
        val rawQueryLower = Normalizer.normalize(query.title, Normalizer.Form.NFD)
            .replace(diacritics, "").lowercase(Locale.ROOT)

        for (bad in badDerivatives) {
            if (bad in rawCandidateLower && bad !in rawQueryLower) {
                score -= 0.45f
                break
            }
        }

        // Mild penalty for live/acoustic when studio version was requested
        if (!query.allowLive) {
            val queryWantsLive = liveTags.any { it in rawQueryLower }
            val candIsLive = liveTags.any { it in rawCandidateLower }
            if (candIsLive && !queryWantsLive) {
                score -= 0.12f
            }
        }

        val clamped = score.coerceIn(0f, 1f)
        val tier = when {
            clamped >= 0.88f && titleSim >= 0.85f -> MatchTier.Exact
            clamped >= 0.72f && titleSim >= 0.60f -> MatchTier.High
            clamped >= 0.54f && titleSim >= 0.45f -> MatchTier.Medium
            else -> MatchTier.Rejected
        }
        return MatchResult(candidate, clamped, tier)
    }

    fun selectBest(query: MatchQuery, candidates: List<Track>): MatchResult? {
        if (candidates.isEmpty()) return null
        val scored = candidates.map { scoreCandidate(query, it) }
            .filter { it.tier != MatchTier.Rejected }
            .maxByOrNull { it.score }
        return scored
    }

    suspend fun resolveCached(
        query: MatchQuery,
        searchFn: suspend (String) -> List<Track>
    ): Track? {
        val cacheKey = "${normalizeText(query.title)}|${normalizeText(query.artist, stripFeat = false)}|${query.durationSec ?: 0}|${YtClientIdentity.currentGl()}"
        synchronized(matchCache) {
            if (matchCache.containsKey(cacheKey)) return matchCache[cacheKey]
        }
        val existing = inFlight[cacheKey]
        if (existing != null) return existing.await()
        val deferred = CompletableDeferred<Track?>()
        val previous = inFlight.putIfAbsent(cacheKey, deferred)
        if (previous != null) return previous.await()
        return try {
            val cleanQuery = "${query.title.trim()} ${query.artist.trim()}".trim()
            // A failed search or a cancellation is not a verified absence: propagate it and leave
            // no negative entry, so the next online attempt can resolve the same track.
            val candidates = searchFn(cleanQuery)
            val best = selectBest(query, candidates)?.track
            if (best != null) synchronized(matchCache) { matchCache[cacheKey] = best }
            deferred.complete(best)
            best
        } catch (e: CancellationException) {
            deferred.completeExceptionally(e)
            throw e
        } catch (e: Throwable) {
            deferred.completeExceptionally(e)
            throw e
        } finally {
            inFlight.remove(cacheKey, deferred)
        }
    }

    fun clearCache() = synchronized(matchCache) { matchCache.clear() }
}
