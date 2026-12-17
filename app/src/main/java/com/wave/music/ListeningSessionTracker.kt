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
    val youtubePlayedMs: Long = 0L,
    val otherPlayedMs: Long = 0L
)

/**
 * Tracks one playback entry without touching Room, the scrobbler or the UI.
 *
 * Time is monotonic playing time, not the progress fraction: seeking to 90% after one second
 * cannot make the entry look 90% listened. Pauses and buffering do not accumulate because the
 * collector only feeds the playing state. The private flag is an OR over the whole entry; turning
 * private off does not make the current entry eligible again.
 *
 * The caller must pass a key that combines the queue generation and entry id, so two selections
 * that both produce `play:0` are distinct entries.
 */
internal class ListeningSessionTracker {
    private var activeEntryId: String? = null
    private var activeTrack: Track? = null
    private var startedAtMs = 0L
    private var firstPlayedAtMs = 0L
    private var playedMs = 0L
    private var lastTickMs = 0L
    private var wasPlaying = false
    private var sawPlayback = false
    private var privateSeen = false
    private var flushed = false
    private var currentProviderIsYoutube: Boolean? = null
    private var youtubePlayedMs = 0L
    private var otherPlayedMs = 0L

    val entryId: String? get() = activeEntryId

    fun begin(entryId: String, track: Track, startedAtMs: Long, privateMode: Boolean, youtubePlayback: Boolean = true) {
        activeEntryId = entryId
        activeTrack = track
        this.startedAtMs = startedAtMs
        firstPlayedAtMs = 0L
        playedMs = 0L
        lastTickMs = 0L
        wasPlaying = false
        sawPlayback = false
        privateSeen = privateMode
        flushed = false
        currentProviderIsYoutube = youtubePlayback
        youtubePlayedMs = 0L
        otherPlayedMs = 0L
    }

    /** Once true for the active entry, remains true until [begin]; turning private off does not clear it. */
    fun onPrivateModeChanged(enabled: Boolean) {
        if (enabled && activeTrack != null && !flushed) privateSeen = true
    }

    fun onAudioProvider(trackId: String, isYoutube: Boolean, nowMs: Long) {
        if (flushed || activeTrack?.id != trackId) return
        if (lastTickMs != 0L && wasPlaying && nowMs > lastTickMs) {
            val delta = nowMs - lastTickMs
            playedMs += delta
            addProviderTime(delta)
            lastTickMs = nowMs
        }
        currentProviderIsYoutube = isYoutube
    }

    private fun addProviderTime(deltaMs: Long) {
        if (currentProviderIsYoutube == true) youtubePlayedMs += deltaMs else otherPlayedMs += deltaMs
    }

    fun onProgress(fraction: Float, playing: Boolean, nowMs: Long) {
        if (flushed) return
        if (lastTickMs != 0L && wasPlaying && nowMs > lastTickMs) {
            val delta = nowMs - lastTickMs
            playedMs += delta
            addProviderTime(delta)
        }
        wasPlaying = playing
        lastTickMs = nowMs
        if (playing && fraction > 0f && !sawPlayback) {
            sawPlayback = true
            firstPlayedAtMs = nowMs
        }
    }

    fun reachedThreshold(): Boolean {
        val track = activeTrack ?: return false
        if (flushed) return false
        val durationMs = track.seconds.coerceAtLeast(1) * 1_000L
        return playedMs >= durationMs * .85
    }

    /** Closes the active entry once; callers publish only the destinations returned as true. */
    fun finish(nowMs: Long, lastEndedTrackId: String?): ListeningSessionOutcome? {
        val track = activeTrack ?: return null
        if (flushed) return null
        val entryId = activeEntryId ?: return null
        flushed = true
        if (lastTickMs != 0L && wasPlaying && nowMs > lastTickMs) {
            val delta = nowMs - lastTickMs
            playedMs += delta
            addProviderTime(delta)
        }
        val durationMs = (track.seconds.coerceAtLeast(1) * 1_000L)
        val heardFraction = (playedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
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
            youtubePlayedMs = youtubePlayedMs,
            otherPlayedMs = otherPlayedMs
        )
    }
}
