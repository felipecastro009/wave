// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Stable virtual MediaItem identity for network streams.
 *
 * Media3 keeps a MediaItem/DataSource across seeks and background playback. A signed provider URL
 * expires, so the player never stores it: it stores a track-scoped virtual URI and the DataSource
 * resolves the current concrete URL from this registry on every open. Local file/content URIs are
 * never virtualized.
 */
internal object WaveStreamUriRegistry {
    const val SCHEME = "wave-stream"
    private const val PREFIX = "$SCHEME://track?id="
    private val lock = Any()
    private val latest = HashMap<String, String>()

    fun virtualForTrack(trackId: String): String =
        PREFIX + URLEncoder.encode(trackId, Charsets.UTF_8.name())

    fun isVirtual(raw: String): Boolean = raw.startsWith("$SCHEME://", ignoreCase = true)

    fun trackIdOf(raw: String): String? {
        if (!isVirtual(raw)) return null
        val query = raw.substringAfter('?', "")
        val encoded = query.split('&').firstOrNull { it.startsWith("id=") }?.substringAfter('=') ?: return null
        return runCatching { URLDecoder.decode(encoded, Charsets.UTF_8.name()) }.getOrNull()
            ?.takeIf(String::isNotBlank)
    }

    fun remember(trackId: String, concreteUri: String) {
        if (trackId.isBlank() || !concreteUri.startsWith("https://", ignoreCase = true)) return
        synchronized(lock) { latest[trackId] = concreteUri }
    }

    fun rememberIfAbsent(trackId: String, concreteUri: String) {
        if (trackId.isBlank() || !concreteUri.startsWith("https://", ignoreCase = true)) return
        synchronized(lock) { latest.putIfAbsent(trackId, concreteUri) }
    }

    /**
     * Returns the concrete URL for [raw]. Non-virtual URIs pass through unchanged; a virtual URI
     * whose track was never resolved returns null so the caller refuses the open instead of
     * handing an unsupported scheme to a network DataSource.
     */
    fun resolve(raw: String): String? =
        if (!isVirtual(raw)) raw else trackIdOf(raw)?.let { id -> synchronized(lock) { latest[id] } }

    fun clear() {
        synchronized(lock) { latest.clear() }
    }
}
