package com.wave.music

import kotlin.math.exp
import kotlin.math.ln

/**
 * On-device personal taste model computed strictly from local Room [PlayEventRow] & [TrackFeedbackRow] data.
 * Uses dual exponential decay:
 * - Short-term half-life: 7 days (captures current mood / binge sessions)
 * - Long-term half-life: 180 days (captures durable musical identity)
 * Also tracks 8 time-of-day buckets (3h each) and surfaces forgotten favorites (>60d unplayed).
 */
internal data class ArtistAffinity(
    val artistKey: String,
    val shortTerm: Float,
    val longTerm: Float,
    val combined: Float,
    val playCount: Int,
    val lastPlayedAtMs: Long
)

internal data class TrackAffinity(
    val trackId: String,
    val artistKey: String,
    val shortTerm: Float,
    val longTerm: Float,
    val combined: Float,
    val playCount: Int,
    val lastPlayedAtMs: Long
)

internal enum class InsightPeriod(val days: Long?) {
    Week(7), Month(30), HalfYear(182), Year(365), All(null)
}

internal data class ListeningInsightsSnapshot(
    val totalListeningMs: Long,
    val totalPlays: Int,
    val completedPlays: Int,
    val uniqueArtists: Int,
    val playsByHourBucket: IntArray, // size 8 (0=00-03h .. 7=21-24h)
    val peakHourBucket: Int,
    val topArtists: List<ArtistAffinity>,
    val topTracks: List<TrackAffinity>,
    val forgottenTrackIds: List<String>,
    val discoveredArtists: Int = 0,
    val listeningStreakDays: Int = 0
)

internal object InsightMetrics {
    fun discoveredArtists(events: List<PlayEventRow>, nowMs: Long, days: Long?): Int {
        val firstPlays = HashMap<String, Long>()
        for (event in events) {
            if (event.artistKey.isBlank()) continue
            val current = firstPlays[event.artistKey]
            if (current == null || event.startedAtMs < current) firstPlays[event.artistKey] = event.startedAtMs
        }
        val cutoff = days?.let { nowMs - it * 86_400_000L }
        return if (cutoff == null) firstPlays.size else firstPlays.values.count { it >= cutoff }
    }

    fun currentStreakDays(events: List<PlayEventRow>, nowMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Int {
        if (events.isEmpty()) return 0
        val days = events.mapTo(HashSet()) {
            java.time.Instant.ofEpochMilli(it.startedAtMs).atZone(zone).toLocalDate()
        }
        val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        var cursor = if (today in days) today else today.minusDays(1)
        if (cursor !in days) return 0
        var streak = 0
        while (cursor in days) {
            streak++
            cursor = cursor.minusDays(1)
        }
        return streak
    }
}

internal object UserTasteProfile {
    private const val DAY_MS = 24.0 * 60.0 * 60.0 * 1000.0
    private const val SHORT_HALF_LIFE_DAYS = 7.0
    private const val LONG_HALF_LIFE_DAYS = 180.0
    private const val FORGOTTEN_THRESHOLD_DAYS = 60L

    private fun decay(ageDays: Double, halfLifeDays: Double): Double {
        if (ageDays <= 0.0) return 1.0
        return exp(-ln(2.0) * (ageDays / halfLifeDays))
    }

    /** Event quality weight in [-0.6, +1.5] based on completion, early skip, and repeat. */
    private fun eventWeight(event: PlayEventRow): Double = when {
        event.skippedEarly -> -0.45
        event.completionRatio >= 0.80f && event.repeated -> 1.45
        event.completionRatio >= 0.80f -> 1.05
        event.completionRatio >= 0.50f -> 0.65
        else -> 0.25
    }

    fun compute(
        events: List<PlayEventRow>,
        dislikedTrackIds: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        currentHourBucket: Int? = null
    ): ListeningInsightsSnapshot {
        if (events.isEmpty()) {
            return ListeningInsightsSnapshot(
                totalListeningMs = 0L,
                totalPlays = 0,
                completedPlays = 0,
                uniqueArtists = 0,
                playsByHourBucket = IntArray(8),
                peakHourBucket = 0,
                topArtists = emptyList(),
                topTracks = emptyList(),
                forgottenTrackIds = emptyList(),
                discoveredArtists = 0,
                listeningStreakDays = 0
            )
        }

        val artistShort = HashMap<String, Double>()
        val artistLong = HashMap<String, Double>()
        val artistCount = HashMap<String, Int>()
        val artistLast = HashMap<String, Long>()

        val trackShort = HashMap<String, Double>()
        val trackLong = HashMap<String, Double>()
        val trackCount = HashMap<String, Int>()
        val trackLast = HashMap<String, Long>()
        val trackArtist = HashMap<String, String>()

        val buckets = IntArray(8)
        var totalMs = 0L
        var completed = 0

        for (e in events) {
            totalMs += e.playedMs.coerceAtLeast(0L)
            if (e.completionRatio >= 0.80f) completed++
            // Recompute at read time from the start instant; the stored column may contain legacy
            // 6-hour/weekend buckets, so it is not used for the 3-hour insight bins.
            val b = hourBucketAt(e.startedAtMs).coerceIn(0, 7)
            buckets[b]++

            if (e.trackId in dislikedTrackIds) continue

            val ageDays = ((nowMs - e.startedAtMs).coerceAtLeast(0L)) / DAY_MS
            val w = eventWeight(e)
            val contextBoost = if (currentHourBucket != null && b == currentHourBucket) 1.20 else 1.0
            val sW = w * decay(ageDays, SHORT_HALF_LIFE_DAYS) * contextBoost
            val lW = w * decay(ageDays, LONG_HALF_LIFE_DAYS)

            if (e.artistKey.isNotBlank()) {
                artistShort[e.artistKey] = (artistShort[e.artistKey] ?: 0.0) + sW
                artistLong[e.artistKey] = (artistLong[e.artistKey] ?: 0.0) + lW
                artistCount[e.artistKey] = (artistCount[e.artistKey] ?: 0) + 1
                artistLast[e.artistKey] = maxOf(artistLast[e.artistKey] ?: 0L, e.startedAtMs)
            }

            trackShort[e.trackId] = (trackShort[e.trackId] ?: 0.0) + sW
            trackLong[e.trackId] = (trackLong[e.trackId] ?: 0.0) + lW
            trackCount[e.trackId] = (trackCount[e.trackId] ?: 0) + 1
            trackLast[e.trackId] = maxOf(trackLast[e.trackId] ?: 0L, e.startedAtMs)
            if (e.artistKey.isNotBlank()) trackArtist[e.trackId] = e.artistKey
        }

        val topArtists = artistCount.keys.map { key ->
            val s = (artistShort[key] ?: 0.0).toFloat()
            val l = (artistLong[key] ?: 0.0).toFloat()
            ArtistAffinity(
                artistKey = key,
                shortTerm = s,
                longTerm = l,
                combined = (s * 0.55f + l * 0.45f),
                playCount = artistCount[key] ?: 0,
                lastPlayedAtMs = artistLast[key] ?: 0L
            )
        }.sortedByDescending { it.combined }

        val topTracks = trackCount.keys.map { id ->
            val s = (trackShort[id] ?: 0.0).toFloat()
            val l = (trackLong[id] ?: 0.0).toFloat()
            TrackAffinity(
                trackId = id,
                artistKey = trackArtist[id].orEmpty(),
                shortTerm = s,
                longTerm = l,
                combined = (s * 0.55f + l * 0.45f),
                playCount = trackCount[id] ?: 0,
                lastPlayedAtMs = trackLast[id] ?: 0L
            )
        }.sortedByDescending { it.combined }

        val forgottenCutoff = nowMs - (FORGOTTEN_THRESHOLD_DAYS * 24L * 60L * 60L * 1000L)
        val forgotten = topTracks
            .filter { it.longTerm >= 1.2f && it.playCount >= 2 && it.lastPlayedAtMs < forgottenCutoff }
            .sortedByDescending { it.longTerm }
            .map { it.trackId }
            .take(15)

        val peakBucket = buckets.indices.maxByOrNull { buckets[it] } ?: 0

        return ListeningInsightsSnapshot(
            totalListeningMs = totalMs,
            totalPlays = events.size,
            completedPlays = completed,
            uniqueArtists = artistCount.size,
            playsByHourBucket = buckets,
            peakHourBucket = peakBucket,
            topArtists = topArtists.take(25),
            topTracks = topTracks.take(40),
            forgottenTrackIds = forgotten,
            discoveredArtists = artistCount.size,
            listeningStreakDays = InsightMetrics.currentStreakDays(events, nowMs)
        )
    }

    /**
     * Re-ranks candidate tracks blending personal taste affinity, novelty (discoveryRatio 0..1),
     * and [DiversityEngine] anti-repetition / artist cooldown.
     */
    fun rankCandidates(
        candidates: List<Track>,
        insights: ListeningInsightsSnapshot,
        existingQueue: List<Track>,
        dislikedIds: Set<String>,
        earlySkippedIds: Set<String> = emptySet(),
        discoveryRatio: Float = 0.45f,
        limit: Int = 20
    ): List<Track> {
        if (candidates.isEmpty()) return emptyList()
        val artistScore = insights.topArtists.associate { it.artistKey to it.combined }
        val maxArtist = artistScore.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val playedTrackIds = insights.topTracks.mapTo(HashSet()) { it.trackId }
        val clampedDiscovery = discoveryRatio.coerceIn(0f, 1f)

        val scored = candidates.sortedByDescending { track ->
            val key = DiversityEngine.primaryArtistKey(track)
            val familiarity = ((artistScore[key] ?: 0f) / maxArtist).coerceIn(0f, 1f)
            val novelty = if (track.id in playedTrackIds) 0.15f else 1.0f
            (familiarity * (1f - clampedDiscovery)) + (novelty * clampedDiscovery)
        }

        return DiversityEngine.selectBatch(
            candidates = scored,
            existingQueue = existingQueue,
            dislikedIds = dislikedIds,
            earlySkippedIds = earlySkippedIds,
            limit = limit
        )
    }
}
