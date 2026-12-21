// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

/**
 * Bridge between the media DataSource (loader thread, possibly while the UI model is detached)
 * and the app's audio source resolver. It lets a refused/expired googlevideo URL be re-resolved
 * transparently before Media3 gives up on the current item, without changing the playhead.
 */
internal object WavePlaybackRefresh {
    private val lock = Any()
    private var track: Track? = null
    private var refresh: (suspend (Track, String, Int) -> String?)? = null

    fun install(track: Track, refresh: (suspend (Track, String, Int) -> String?)?) {
        synchronized(lock) {
            this.track = track
            this.refresh = refresh
        }
    }

    fun clear() {
        synchronized(lock) {
            track = null
            refresh = null
        }
    }

    suspend fun refreshUrl(failedUrl: String, httpStatus: Int): String? {
        val activeTrack: Track
        val resolver: suspend (Track, String, Int) -> String?
        synchronized(lock) {
            activeTrack = track ?: return null
            resolver = refresh ?: return null
        }
        val replacement = resolver(activeTrack, failedUrl, httpStatus) ?: return null
        if (replacement == failedUrl) return null
        // Never hand an old track's stream to a newer selection.
        synchronized(lock) { if (track != activeTrack) return null }
        return replacement
    }
}
