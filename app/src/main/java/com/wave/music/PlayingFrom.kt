package com.wave.music

/** Where the current playback was started from; [route] opens that source when it has a screen. */
internal data class PlayingFrom(val label: String, val route: String? = null) {
    companion object {
        /** Null when [label] is blank, so a source without a name is shown as unknown. */
        fun of(label: String?, route: String? = null): PlayingFrom? =
            label?.trim()?.takeIf(String::isNotEmpty)?.let { PlayingFrom(it, route) }
    }
}
