package com.wave.music

/**
 * The audit the phase's acceptance criterion asks for: how much of what this version wrote it cannot
 * explain, broken down by the surface the listener was on.
 *
 * It reads, and only reads. The flag [BuildConfig.EVENT_V2] turns the reading off — the columns stay
 * written, so a bad reading is undone by shipping a build with the flag off instead of by discarding
 * data. With it off there is no unknown share, no surface breakdown and no impression numbers to
 * report, and every one of those fields is `null` rather than zero: a number nobody measured is not a
 * number that came out as zero.
 *
 * Every rate here divides by something it names, because the contract's worst failure mode is a
 * report that says "taxa de skip" and leaves the denominator to the reader's imagination:
 *
 * - [EventAuditReport.earlySkipRate] divides by **started** entries, which is what keeps it
 *   comparable with the history written before this phase;
 * - [EventAuditReport.shownEarlySkipRate] divides by the pairs a generated queue **showed** — the
 *   population the impression bought, and the one that leaves out what the listener chose for
 *   themselves. A pair nobody started stays in the denominator: it is part of what the offer
 *   produced, and dropping it flatters the number;
 * - [EventAuditReport.acceptanceRate] divides **distinct shown pairs** by nothing else: of what a
 *   generator put in front of the listener, how much was ever tried at all.
 *
 * The legacy rows the 6→7 migration stamped are outside every number below, numerator and
 * denominator both. They are history this version did not write; counting them would charge the new
 * ones with a reason nobody observed. With the flag off they cannot be told apart — the column that
 * identifies them is the one the flag stops reading — so they stay in, which is why the rollback
 * build reports [EventAuditReport.legacyEvents] as zero rather than as a number it did not read.
 */
internal data class EventAuditReport(
    /** Entries read, excluding [legacyEvents]. */
    val events: Int,
    /** Rows the migration stamped [PlayEndReason.UNKNOWN_LEGACY]; excluded from every number here. */
    val legacyEvents: Int,
    /** [PlayEndReason.UNKNOWN] over [events], or `null` when the v2 columns are not read. */
    val unknownShare: Float?,
    /**
     * Entries that were still playing when the report was computed.
     *
     * Their row exists — the milestone wrote it — and has no end yet. They are inside [events],
     * because they were started, and in none of the numerators that explain an end: reading the
     * reason column there says `UNKNOWN`, which is the absence of a reason, not a reason nobody
     * could observe. Excluding them silently would leave a reader unable to add the numbers up.
     */
    val stillPlaying: Int,
    /** One row per surface, biggest first. Empty when the v2 columns are not read. */
    val bySurface: List<SurfaceAudit>,
    /** `skippedEarly` over [events]. The figure that stays comparable across the phase. */
    val earlySkipRate: Float?,
    /** Distinct shown offers ever skipped early, over every distinct shown offer. */
    val shownEarlySkipRate: Float?,
    /** `completionRatio >= 0,80` over [events]. */
    val completionRate: Float?,
    /** Distinct `(sessionId, trackId, strategyId)` offers a generated queue showed. */
    val shown: Int?,
    /** How many of those offers ever had an entry started. */
    val tried: Int?,
    /** [tried] over [shown]. */
    val acceptanceRate: Float?,
    /** Whether the phase's ≤ [UNKNOWN_BUDGET] holds for what this version wrote. */
    val withinUnknownBudget: Boolean?,
    /**
     * Whether the impressions read are a cut of the window, and therefore [shown] is a sample.
     *
     * A denominator that is a sample and says nothing is worse than a smaller one that says it is
     * small: whoever reads the export cannot tell "the listener was shown two thousand offers" from
     * "the reader could hold two thousand".
     */
    val shownTruncated: Boolean? = null
)

/** One surface's slice of the audit. Its rates divide by the surface's own entries, not by the total. */
internal data class SurfaceAudit(
    val surface: String,
    val events: Int,
    /** Entries still playing on this surface: in [events], in none of the reason numerators. */
    val stillPlaying: Int,
    val unknown: Int,
    val unknownShare: Float?,
    val earlySkipRate: Float?,
    val completionRate: Float?
)

/** The phase's gate: at most this much of what the new version wrote may end without a reason. */
internal const val UNKNOWN_BUDGET = .05f

/**
 * One offer: a track a generated queue put in front of the listener, in a session, by a producer.
 *
 * The producer is part of the identity. With `(sessionId, trackId)` alone, a track the listener had
 * heard from the search counted as an acceptance of the radio that offered it later in the same
 * session — and a skip the radio collected was charged to a manual play of the same track.
 */
private data class Offer(val sessionId: String, val trackId: String, val strategyId: String)

/** The offer an entry answers for, read from the same three columns. */
private fun PlayEventRow.offer() = Offer(sessionId, trackId, strategyId)

/** A ratio, or `null` when there was nothing to divide by. `0/0` is not `0`. */
private fun ratio(numerator: Int, denominator: Int): Float? =
    if (denominator <= 0) null else numerator.toFloat() / denominator

/**
 * Computes the report.
 *
 * [v2] is passed in rather than read from the flag so both behaviours are testable without rebuilding:
 * with it off, everything that depends on `surface`, `sessionId`, `endReason` or the impressions is
 * absent from the result.
 *
 * [openRowId] is the row of the entry that is still playing, when there is one. The milestone writes
 * a row before the end, and its reason column says `UNKNOWN` until the close arrives — counting it as
 * an unexplained end charged the budget with an entry that had not ended.
 */
internal fun auditEvents(
    events: List<PlayEventRow>,
    impressions: List<PlayImpressionRow> = emptyList(),
    impressionsTruncated: Boolean = false,
    openRowId: Long? = null,
    v2: Boolean = BuildConfig.EVENT_V2
): EventAuditReport {
    // The flag decides what is read, and `endReason` is one of the columns it guards: with the
    // reading off, the split is not computed at all. The count then stays zero for the honest
    // reason — nothing looked — instead of reading a column the build was told not to trust.
    val legacy = if (v2) events.count { it.endReason == PlayEndReason.UNKNOWN_LEGACY } else 0
    // A row the migration stamped carries no reason this version can account for; the contract puts
    // it outside both the numerator and the denominator.
    val current = if (v2) events.filterNot { it.endReason == PlayEndReason.UNKNOWN_LEGACY } else events
    val started = current.size
    val skipped = current.count { it.skippedEarly }
    val completed = current.count { it.completionRatio >= PlayEndReason.COMPLETION_FLOOR }
    // A row that is still open has no end to explain. It is in `started` — it was started — and in
    // no reason column's numerator. The reason has to say `UNKNOWN` too: an id naming a row that
    // already carries a reason would take a real answer out of the numbers.
    val stillOpen = if (v2) current.count { it.id == openRowId && it.endReason == PlayEndReason.UNKNOWN } else 0
    if (!v2) {
        return EventAuditReport(
            events = started,
            legacyEvents = legacy,
            unknownShare = null,
            stillPlaying = 0,
            bySurface = emptyList(),
            earlySkipRate = ratio(skipped, started),
            shownEarlySkipRate = null,
            completionRate = ratio(completed, started),
            shown = null,
            tried = null,
            acceptanceRate = null,
            withinUnknownBudget = null,
            shownTruncated = null
        )
    }

    // Distinct offers, not positions: the same track offered twice by the same producer in one queue
    // is one offer to the listener, and an entry started for it answers for both.
    val shownPairs = impressions.mapTo(HashSet()) { Offer(it.sessionId, it.trackId, it.strategyId) }
    val shownEntries = current.filter { it.offer() in shownPairs }
    // M1 over the shown population divides by what was shown, not by what was shown *and* started:
    // the queue that never got a listen is part of what the offer produced, and leaving it out is
    // how a chip of skips over three tried entries hides a queue nobody touched.
    val shownSkippedPairs = shownEntries.filter { it.skippedEarly }
        .mapTo(HashSet()) { it.offer() }
    val triedPairs = current.mapNotNullTo(HashSet()) { event ->
        event.offer().takeIf { it in shownPairs }
    }
    fun PlayEventRow.stillPlaying() = id == openRowId && endReason == PlayEndReason.UNKNOWN
    val unknown = current.count { it.endReason == PlayEndReason.UNKNOWN && !it.stillPlaying() }
    val unknownShare = ratio(unknown, started)
    return EventAuditReport(
        events = started,
        legacyEvents = legacy,
        unknownShare = unknownShare,
        stillPlaying = stillOpen,
        bySurface = current.groupBy { it.surface }
            .map { (surface, rows) ->
                val surfaceUnknown = rows.count { it.endReason == PlayEndReason.UNKNOWN && !it.stillPlaying() }
                SurfaceAudit(
                    surface = surface,
                    events = rows.size,
                    stillPlaying = rows.count { it.stillPlaying() },
                    unknown = surfaceUnknown,
                    unknownShare = ratio(surfaceUnknown, rows.size),
                    earlySkipRate = ratio(rows.count { it.skippedEarly }, rows.size),
                    completionRate = ratio(rows.count { it.completionRatio >= PlayEndReason.COMPLETION_FLOOR }, rows.size)
                )
            }
            .sortedWith(compareByDescending<SurfaceAudit> { it.events }.thenBy { it.surface }),
        earlySkipRate = ratio(skipped, started),
        shownEarlySkipRate = ratio(shownSkippedPairs.size, shownPairs.size),
        completionRate = ratio(completed, started),
        shown = shownPairs.size,
        tried = triedPairs.size,
        acceptanceRate = ratio(triedPairs.size, shownPairs.size),
        withinUnknownBudget = unknownShare?.let { it <= UNKNOWN_BUDGET },
        shownTruncated = impressionsTruncated
    )
}

/**
 * The report as the export writes it. A rate that was not measured is `null` in the JSON, never `0`:
 * whoever reads the file has to be able to tell "no skips" from "not read".
 */
internal fun EventAuditReport.toJson(): org.json.JSONObject = org.json.JSONObject()
    .put("events", events)
    .put("legacyEvents", legacyEvents)
    .put("unknownBudget", UNKNOWN_BUDGET.toDouble())
    .put("unknownShare", unknownShare?.toDouble() ?: org.json.JSONObject.NULL)
    .put("stillPlaying", stillPlaying)
    .put("withinUnknownBudget", withinUnknownBudget ?: org.json.JSONObject.NULL)
    .put("earlySkipRate", earlySkipRate?.toDouble() ?: org.json.JSONObject.NULL)
    .put("shownEarlySkipRate", shownEarlySkipRate?.toDouble() ?: org.json.JSONObject.NULL)
    .put("completionRate", completionRate?.toDouble() ?: org.json.JSONObject.NULL)
    .put("shown", shown ?: org.json.JSONObject.NULL)
    .put("tried", tried ?: org.json.JSONObject.NULL)
    .put("acceptanceRate", acceptanceRate?.toDouble() ?: org.json.JSONObject.NULL)
    .put("shownTruncated", shownTruncated ?: org.json.JSONObject.NULL)
    .put(
        "bySurface",
        org.json.JSONArray().apply {
            bySurface.forEach { surface ->
                put(
                    org.json.JSONObject()
                        .put("surface", surface.surface)
                        .put("events", surface.events)
                        .put("stillPlaying", surface.stillPlaying)
                        .put("unknown", surface.unknown)
                        .put("unknownShare", surface.unknownShare?.toDouble() ?: org.json.JSONObject.NULL)
                        .put("earlySkipRate", surface.earlySkipRate?.toDouble() ?: org.json.JSONObject.NULL)
                        .put("completionRate", surface.completionRate?.toDouble() ?: org.json.JSONObject.NULL)
                )
            }
        }
    )
