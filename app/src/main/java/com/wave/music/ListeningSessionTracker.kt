package com.wave.music

/** The eligible destinations of one playback entry. All are false once a private interval was seen. */
internal data class ListeningSessionOutcome(
    val entryId: String,
    val track: Track,
    val startedAtMs: Long,
    val firstPlayedAtMs: Long,
    val playedMs: Long,
    val durationMs: Long,
    val completionRatio: Float,
    val skippedEarly: Boolean,
    val privateSession: Boolean,
    val recordHistory: Boolean,
    val recordStatistics: Boolean,
    val playEvent: Boolean,
    val earlySkip: Boolean,
    val scrobble: Boolean,
    val repeated: Boolean,
    /**
     * Whether every second of this entry came from a YouTube Music source — the stream or the app's
     * own download of that track. This labels the local play event; the account's rule is
     * [audioFromLocalFile].
     */
    val audioFromYoutube: Boolean,
    /**
     * Whether any second of this entry came from a file the person imported into the device.
     *
     * That is the only audio the account is not told about. A paid source that served the same
     * YouTube Music track is that track playing, so it does not appear here.
     */
    val audioFromLocalFile: Boolean,
    val youtubePlayedMs: Long = 0L,
    val otherPlayedMs: Long = 0L
)

/**
 * Tracks one playback entry without touching Room, the scrobbler or the UI.
 *
 * Time is monotonic playing time, not the progress fraction: seeking to 90% after one second
 * cannot make the entry look 90% listened. Pauses and buffering do not accumulate because the
 * collector only feeds the playing state. The private flag is an OR over the entry up to the
 * milestone; turning private off does not make the current entry eligible again.
 *
 * The caller must pass a key that combines the queue generation and entry id, so two selections
 * that both produce `play:0` are distinct entries.
 *
 * **Two facts, not one.** [reachedThreshold] is the eligibility milestone: the destinations may be
 * written, and [takeMilestone] hands them the numbers once. [finish] is the definitive close: the
 * entry ended, and the numbers it returns are the final ones. Keeping them apart is what lets the
 * close know why the entry ended — a natural end, an advance at 90% and a source failure at 95% used
 * to leave exactly the same row behind, because the milestone took everything and dropped the rest.
 */
internal class ListeningSessionTracker {
    private var activeEntryId: String? = null
    private var activeTrack: Track? = null
    private var startedAtMs = 0L
    private var firstPlayedAtMs = 0L
    private var playedMs = 0L
    /**
     * When the last tick happened, on a clock that only moves forward.
     *
     * [lastTickMs] is the wall clock and is used for the timestamps this entry is filed with. The
     * seconds listened are measured with the monotonic clock: a listener who moves the phone's clock
     * two minutes forward added two minutes of listening to whatever was playing, and one who moves
     * it back lost the time until it caught up.
     */
    private var lastClockMs = 0L
    private var lastTickMs = 0L
    private var wasPlaying = false
    private var sawPlayback = false
    private var privateSeen = false
    /**
     * The entry crossed the eligibility milestone and the caller already published it.
     *
     * It used to be one flag with [closed], and that is what kept the tracker from ever learning why
     * an entry ended: once the milestone was taken, every report after it was dropped, so a natural
     * end, an advance at 90 % and a source failure at 95 % all left the same row behind. The two
     * facts are separate now — the milestone says the destinations may be written, the close says the
     * entry ended — and only the close stops the clock.
     */
    private var milestoneWasTaken = false
    private var closed = false
    /** What the player loaded, which beats a metadata duration the cards usually do not carry. */
    private var mediaDurationMs = 0L
    private var currentProviderIsYoutube: Boolean? = null
    private var currentProviderIsLocalFile: Boolean? = null
    private var youtubePlayedMs = 0L
    private var otherPlayedMs = 0L
    private var localFilePlayedMs = 0L
    /**
     * The last source the player reported, and when, kept even when it arrived before its entry.
     *
     * A transition reports the new track's source in the same turn the queue changes, so the report
     * can reach the tracker before the caller opens the entry for that track. Dropping it made the
     * entry depend on the opening order: it inherited `begin`'s seed instead of the source that was
     * actually delivering the audio.
     */
    private var lastReport: Pair<String, AudioSourceId?>? = null
    private var lastReportAtMs = 0L

    val entryId: String? get() = activeEntryId

    /** Whether the milestone was already published for the active entry; read by the caller at close. */
    val milestoneTaken: Boolean get() = milestoneWasTaken

    /**
     * Whether the active entry was already closed.
     *
     * The key alone is not enough to tell an entry from its own retry: a source that failed is closed
     * at the failure, and the retry keeps the same queue generation and the same entry id. A closed
     * entry that becomes active again is a new listening occurrence.
     */
    val isClosed: Boolean get() = closed

    fun begin(entryId: String, track: Track, startedAtMs: Long, privateMode: Boolean, youtubePlayback: Boolean = true) {
        activeEntryId = entryId
        activeTrack = track
        this.startedAtMs = startedAtMs
        firstPlayedAtMs = 0L
        playedMs = 0L
        lastTickMs = 0L
        lastClockMs = 0L
        wasPlaying = false
        sawPlayback = false
        privateSeen = privateMode
        milestoneWasTaken = false
        closed = false
        mediaDurationMs = 0L
        // A report for this track that arrived just before the entry opened is this entry's
        // beginning. Only a fresh one: an old answer for the same track, from an earlier play, says
        // nothing about the audio that is starting now.
        val adopted = lastReport
            ?.takeIf { (trackId, _) -> trackId == track.id }
            ?.takeIf { startedAtMs - lastReportAtMs in 0..ADOPTION_WINDOW_MS }
        // A reported source may be null — https the resolver could not attribute — and that answer
        // must be kept, so the fallback is chosen by "was there a report", not by its nullability.
        currentProviderIsYoutube = if (adopted != null) adopted.second.isYoutubeMusicAudio else youtubePlayback
        currentProviderIsLocalFile = if (adopted != null) adopted.second.isLocalFileAudio else null
        youtubePlayedMs = 0L
        otherPlayedMs = 0L
        localFilePlayedMs = 0L
    }

    /** Once true for the active entry, remains true until [begin]; turning private off does not clear it. */
    fun onPrivateModeChanged(enabled: Boolean) {
        // Frozen at the milestone, not at the close: once the milestone published the entry, the
        // destinations it reached are already out, and marking it private afterwards would describe
        // a play the account was never told about — the same reason the flag is an OR up to here.
        if (enabled && activeTrack != null && !milestoneWasTaken) privateSeen = true
    }

    /**
     * Reports which source is delivering the audio now.
     *
     * The source arrives once per loaded URI, so the entry keeps the last answer until the next one,
     * and the time up to this report belongs to the source that was playing before it. A null source
     * is "https the resolver could not attribute", which counts for the account: it is never a file
     * imported from the device.
     *
     * A report for a track the tracker is not on yet is kept, not dropped: see [lastReport].
     */
    fun onAudioProvider(trackId: String, source: AudioSourceId?, nowMs: Long, clockMs: Long = nowMs) {
        lastReport = trackId to source
        lastReportAtMs = nowMs
        if (closed || activeTrack?.id != trackId) return
        accumulate(clockMs)
        lastTickMs = nowMs
        currentProviderIsYoutube = source.isYoutubeMusicAudio
        currentProviderIsLocalFile = source.isLocalFileAudio
    }

    /**
     * Adds the seconds since the last tick, measured on the monotonic clock.
     *
     * A tick without a previous one has nothing to measure, and a clock that went backwards adds
     * nothing instead of subtracting.
     */
    private fun accumulate(clockMs: Long) {
        if (lastTickMs == 0L || !wasPlaying) {
            lastClockMs = clockMs
            return
        }
        val delta = (clockMs - lastClockMs).coerceAtLeast(0L)
        lastClockMs = clockMs
        playedMs += delta
        addProviderTime(delta)
    }

    private fun addProviderTime(deltaMs: Long) {
        if (currentProviderIsYoutube == true) youtubePlayedMs += deltaMs else otherPlayedMs += deltaMs
        if (currentProviderIsLocalFile == true) localFilePlayedMs += deltaMs
    }

    fun onProgress(
        fraction: Float,
        playing: Boolean,
        nowMs: Long,
        durationMs: Long = 0L,
        clockMs: Long = nowMs
    ) {
        if (durationMs > 0L) mediaDurationMs = durationMs
        // Only the close stops the clock. After the milestone the entry keeps counting, because the
        // close is where the reason and the final numbers come from.
        if (closed) return
        accumulate(clockMs)
        wasPlaying = playing
        lastTickMs = nowMs
        if (playing && fraction > 0f && !sawPlayback) {
            sawPlayback = true
            firstPlayedAtMs = nowMs
        }
    }

    /**
     * True once the entry can be counted because it has been heard through.
     *
     * Only a known duration can answer that. A card from the home or the search screen carries no
     * duration, and treating "unknown" as one second closed the entry after 0.85 s of audio — every
     * such play was recorded as a one-second skip and reached no destination that requires a real
     * listen. Without a duration the entry simply stays open until the track changes or playback
     * stops, which is where it is closed anyway.
     *
     * This is the eligibility milestone, not the end: it says the destinations may be written, and it
     * can be reached once. The entry keeps running until [finish].
     */
    fun reachedThreshold(): Boolean {
        val track = activeTrack ?: return false
        if (milestoneWasTaken || closed) return false
        val durationMs = effectiveDurationMs(track)
        if (durationMs <= 0L) return false
        return playedMs >= durationMs * .85
    }

    /** The player's own length wins over the metadata, which a home or search card leaves empty. */
    private fun effectiveDurationMs(track: Track): Long =
        mediaDurationMs.takeIf { it > 0L } ?: (track.seconds * 1_000L).takeIf { it > 0L } ?: 0L

    /**
     * Takes the milestone once: the caller publishes the destinations from what comes back here.
     *
     * Returns null after the milestone was taken or the entry was closed, which is what makes the
     * call safe to repeat every time playback reaches the threshold.
     */
    fun takeMilestone(
        nowMs: Long,
        lastEndedTrackId: String?,
        clockMs: Long = nowMs
    ): ListeningSessionOutcome? {
        if (milestoneWasTaken || closed) return null
        milestoneWasTaken = true
        return outcomeAt(nowMs, lastEndedTrackId, clockMs)
    }

    /**
     * Closes the active entry once, whether or not the milestone was reached.
     *
     * The caller publishes only the destinations returned as true, and only when [milestoneTaken] is
     * false — an entry that already published at the milestone returns the final numbers here, for
     * whatever the close wants to do with them, without writing a second row.
     */
    fun finish(nowMs: Long, lastEndedTrackId: String?, clockMs: Long = nowMs): ListeningSessionOutcome? {
        if (closed) return null
        val outcome = outcomeAt(nowMs, lastEndedTrackId, clockMs) ?: return null
        closed = true
        return outcome
    }

    private fun outcomeAt(nowMs: Long, lastEndedTrackId: String?, clockMs: Long): ListeningSessionOutcome? {
        val track = activeTrack ?: return null
        val entryId = activeEntryId ?: return null
        accumulate(clockMs)
        // No duration is not a one-second duration: it is "the metadata did not say". Reporting it
        // as zero keeps the destinations that need a real length out of the way instead of feeding
        // them a fake one.
        val durationMs = effectiveDurationMs(track)
        val heardFraction = if (durationMs > 0L) (playedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        val skippedEarly = playedMs in 1_000L until 30_000L && heardFraction < .50f
        val eligible = !privateSeen
        val hadPlayback = sawPlayback || playedMs > 0L
        return ListeningSessionOutcome(
            entryId = entryId,
            track = track,
            startedAtMs = startedAtMs,
            firstPlayedAtMs = if (firstPlayedAtMs > 0L) firstPlayedAtMs else startedAtMs,
            playedMs = playedMs,
            durationMs = durationMs,
            completionRatio = heardFraction,
            skippedEarly = skippedEarly,
            privateSession = privateSeen,
            recordHistory = eligible && hadPlayback,
            recordStatistics = eligible && hadPlayback,
            playEvent = eligible && playedMs >= 1_000L,
            earlySkip = eligible && skippedEarly,
            scrobble = eligible && LastFmScrobbler.shouldScrobble(playedMs, durationMs),
            repeated = lastEndedTrackId == track.id,
            // Every second, not just the last provider: an entry that started on a foreign source and
            // moved to a YouTube one is not a play the account provided. A provider that was never
            // reported keeps the entry's seed, which is the caller's `begin` answer.
            audioFromYoutube = otherPlayedMs == 0L && currentProviderIsYoutube != false,
            // Read the same way, and for the opposite reason: one second of imported audio, or an
            // entry that ends on one, is enough to keep the whole play out of the account.
            audioFromLocalFile = localFilePlayedMs > 0L || currentProviderIsLocalFile == true,
            youtubePlayedMs = youtubePlayedMs,
            otherPlayedMs = otherPlayedMs
        )
    }

    private companion object {
        /**
         * How old a report may be and still describe the entry that is opening.
         *
         * The gap this covers is between the transport reporting a loaded URI and the collector
         * opening the entry, which is a dispatcher hop. Anything older belongs to an earlier play of
         * the same track, and adopting it would contradict the audio that just started.
         */
        const val ADOPTION_WINDOW_MS = 10_000L
    }
}
