package com.wave.music

/**
 * Who produced an entry of the installed queue, as stored in `play_events.strategyId`.
 *
 * [PlaySurface] answers *where the listener was*; this answers *what put the track there*. They are
 * separate columns because they answer separate questions, and an entry the autoplay appended to a
 * queue started from the library is both: `library` and `autoplay/v1`. Folding them into one value
 * is how "the autoplay has more skips" becomes a comparison between a radio queue and a playlist.
 *
 * Every value carries a version. When the ranker behind a policy changes, the same label would mean
 * two different things and no comparison across the change would be honest — a new policy is a new
 * label, and comparing `radio/v1` with `radio/v2` becomes an explicit act instead of an accident.
 */
internal object PlayStrategy {
    /** The queue's automatic refill. One policy, whatever the seed. See `Autoplay.kt`. */
    const val AUTOPLAY = "autoplay/v1"

    /** The listener chose it: play, play a queue, play an entry, append. */
    const val MANUAL = "manual"

    /**
     * A queue rebuilt from the checkpoint after the process died. The entries came back with their
     * ids but not with their origin: the map that carried it does not survive the process.
     */
    const val RESTORED = "restored"

    /** Nothing declared the origin. The default, and what a queue installed elsewhere leaves behind. */
    const val UNKNOWN = "unknown"

    /** The radio generator's label for a mode: one policy per mode, same version. */
    fun radio(mode: RadioGenerator.RadioMode): String = "radio/v1/" + when (mode) {
        RadioGenerator.RadioMode.TrackSeed -> "track_seed"
        RadioGenerator.RadioMode.MultiSeed -> "multi_seed"
        RadioGenerator.RadioMode.Favorites -> "favorites"
        RadioGenerator.RadioMode.Discovery -> "discovery"
    }
}
