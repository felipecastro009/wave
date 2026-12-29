package com.wave.music

/**
 * Why one playback entry ended, as stored in `play_events.endReason`.
 *
 * The taxonomy is the one the contract fixed in
 * `docs/research/recommendation-engine/17-evaluation-metrics.md`. Two values are never written by
 * this app: [UNKNOWN_LEGACY] belongs to the 6→7 migration, and `APP_CLOSED` was left out on purpose —
 * a process the system killed writes nothing, so that case is [UNKNOWN], which is exactly what the
 * phase's ≤ 5 % budget pays for.
 */
internal object PlayEndReason {
    const val COMPLETED = "COMPLETED"
    const val USER_SKIP = "USER_SKIP"
    const val QUEUE_REPLACED = "QUEUE_REPLACED"
    const val SOURCE_ERROR = "SOURCE_ERROR"
    const val ACCOUNT_CHANGED = "ACCOUNT_CHANGED"

    /** The entry ended and nothing observed why. The reason the budget measures. */
    const val UNKNOWN = "UNKNOWN"

    /** Written only by the 6→7 migration, on the rows that existed before it. */
    const val UNKNOWN_LEGACY = "UNKNOWN_LEGACY"

    /**
     * Heard through means completed.
     *
     * Below this the tracker will not claim a completion on the entry's own numbers. The state's
     * `advancedAutomatically` is the exact answer and is checked first; this is the fallback for the
     * paths where the marker never arrived (an entry restored from a checkpoint, for instance).
     */
    const val COMPLETION_RATIO = .95f

    /**
     * Below this no entry is a completion, whatever the state says — invariant 2 of the contract:
     * `endReason = COMPLETED` implies `completionRatio ≥ 0,80`.
     *
     * The state's markers answer *how* the entry left, not *whether it was heard*: a seek to the last
     * seconds ends the track in the player and leaves an entry with 4 % of listening. The marker says
     * the end was the engine's; only the numbers say the entry was heard, so the numbers gate it. An
     * entry with no known duration has no ratio at all, and therefore cannot claim a completion.
     */
    const val COMPLETION_FLOOR = .80f
}

/**
 * The reason for the entry that is closing right now.
 *
 * [stamped] is what the caller knew before the entry changed — the listener skipped, chose something
 * else, changed account — and it wins, because the state cannot tell a manual advance at 99 % from
 * the end of the track while the caller can. Without a stamp the state answers: a failed source, one
 * that gave up in place or that advanced past the entry it could not play, [PlayEndReason.SOURCE_ERROR];
 * the queue running out or an advance the engine made by itself [PlayEndReason.COMPLETED] — both only
 * when the entry's own numbers clear [PlayEndReason.COMPLETION_FLOOR], because the state says how the
 * entry left, not whether it was heard — and otherwise nothing observed [PlayEndReason.UNKNOWN].
 *
 * [playback] is the state that replaced the entry, not the entry itself: it carries the phase and the
 * transition marker that say how the previous one ended.
 */
internal fun endReasonFor(playback: Playback, completionRatio: Float, stamped: String?): String = when {
    stamped != null -> stamped
    playback.phase == PlaybackPhase.Failed -> PlayEndReason.SOURCE_ERROR
    // An advance the source caused is not an advance the track earned: the queue moved on, the audio
    // never finished. The same failure on the last entry lands in `Failed` above, and the two ends of
    // one failure used to disagree — `SOURCE_ERROR` there, `COMPLETED` here.
    playback.previousEntryFailed -> PlayEndReason.SOURCE_ERROR
    playback.phase == PlaybackPhase.Ended && completionRatio >= PlayEndReason.COMPLETION_FLOOR ->
        PlayEndReason.COMPLETED
    playback.advancedAutomatically == true && completionRatio >= PlayEndReason.COMPLETION_FLOOR ->
        PlayEndReason.COMPLETED
    completionRatio >= PlayEndReason.COMPLETION_RATIO -> PlayEndReason.COMPLETED
    else -> PlayEndReason.UNKNOWN
}

/**
 * Whether the entry counts against the track.
 *
 * A rejection is a skip the listener made — invariant 1 of the contract: `skippedEarly = 1` implies
 * `endReason = USER_SKIP`. An entry that left early because the source failed, because the listener
 * chose another queue or because the account changed is an entry that left early, not a track
 * refused; counting any of them as a rejection teaches the ranker to avoid a track nobody disliked,
 * and does it hardest on exactly the tracks a retry would have fixed.
 */
internal fun countsAsRejection(outcome: ListeningSessionOutcome, reason: String): Boolean =
    outcome.earlySkip && reason == PlayEndReason.USER_SKIP
