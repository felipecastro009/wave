package com.wave.music

/**
 * Where the current playback was started from; [route] names that place in the event log and, for
 * the places that have a screen, is also what the label opens.
 *
 * The route is context, not navigation: `search` is a place without a destination of its own, so the
 * screen is resolved by [WaveRoute.destinationFor] rather than by navigating to the route itself.
 */
internal data class PlayingFrom(val label: String, val route: String? = null) {
    companion object {
        /** Null when [label] is blank, so a source without a name is shown as unknown. */
        fun of(label: String?, route: String? = null): PlayingFrom? =
            label?.trim()?.takeIf(String::isNotEmpty)?.let { PlayingFrom(it, route) }
    }
}
