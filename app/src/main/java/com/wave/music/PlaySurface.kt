package com.wave.music

/**
 * Where the listener was when the entry started, as stored in `play_events.surface`.
 *
 * It is the *place*, not the producer: an entry the autoplay appended to a queue started from the
 * library is still `library` here, and who produced it is `strategyId`'s job (`autoplay/v1`). Reading
 * a per-surface skip rate means comparing contexts, and mixing the producer into the context is how
 * "the autoplay has more skips" turns into a comparison between a radio queue and a playlist.
 *
 * The values are stable identifiers, not the display labels the UI shows.
 */
internal object PlaySurface {
    /** A queue the radio generator built. Declared by the radio itself as its route. */
    const val SMART_RADIO = "smart_radio"
    /** A station or a genre from the Home shelves. */
    const val RADIO = "radio"
    const val LIBRARY = "library"
    const val ARTIST = "artist"
    const val SEARCH = "search"
    /** The shelves of the Home tab, when a queue declares it opened there. */
    const val HOME = "home"
    /**
     * No route at all, or a route this version does not classify.
     *
     * A route nobody classified is unknown, not home: guessing puts a play the taxonomy does not
     * describe into the shelf's numbers, which is the one thing the surface column exists to prevent.
     */
    const val UNKNOWN = "unknown"
}

/**
 * A listening session, measured by silence: an entry more than thirty minutes after the last one
 * started a new session.
 *
 * The contract fixes the column but not the gap. Thirty minutes is the convention here because it
 * survives a long track, a pause to answer a call and an album side — the cases where the listener is
 * still in the same sitting. A process restart always starts a new session: the gap cannot be
 * measured across a restart without persisting state, and pretending otherwise would merge two
 * different sittings.
 */
internal const val LISTENING_SESSION_GAP_MS = 30L * 60_000L

/** The surface for a route, or [PlaySurface.UNKNOWN] when the queue declared none or an unclassified one. */
internal fun surfaceOf(route: String?): String {
    val value = route?.trim().orEmpty()
    return when {
        value.isEmpty() -> PlaySurface.UNKNOWN
        value == "home" -> PlaySurface.HOME
        value == "smart-radio" -> PlaySurface.SMART_RADIO
        value.startsWith("station/") || value.startsWith("genre/") -> PlaySurface.RADIO
        value.startsWith("ytm-playlist/") || value.startsWith("ytm-album/") ||
            value.startsWith("local-playlist/") -> PlaySurface.LIBRARY
        value.startsWith("ytm-artist/") -> PlaySurface.ARTIST
        value.startsWith("search") -> PlaySurface.SEARCH
        else -> PlaySurface.UNKNOWN
    }
}

/**
 * What the listener asked for, as the route's kind — `station`, `ytm-playlist`, `search`.
 *
 * Only the first segment: the ids that follow it are the listener's playlists, stations and search
 * terms, and the event exists to measure the engine, not to keep a copy of what they typed. An
 * entry with no route has no origin to declare.
 */
internal fun playOriginOf(route: String?): String =
    route?.trim()?.substringBefore('/')?.takeIf { it.isNotEmpty() }.orEmpty()
