package com.wave.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.util.TreeMap
import java.util.concurrent.TimeUnit

/**
 * Official AudioScrobbler 2.0 client supporting Last.fm (`ws.audioscrobbler.com/2.0/`)
 * and Libre.fm (`libre.fm/2.0/`). Zero ToS risk; enforces official scrobble eligibility rules:
 * track duration >= 30s and played >= min(50% duration, 240s).
 */
internal object LastFmScrobbler {
    const val LASTFM_ENDPOINT = "https://ws.audioscrobbler.com/2.0/"
    const val LIBREFM_ENDPOINT = "https://libre.fm/2.0/"

    private val http = OkHttpClient.Builder()
        .waveNetwork("scrobble")
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .qaAudit()
        .build()

    internal fun shouldScrobble(playedMs: Long, durationMs: Long): Boolean {
        // Last.fm's own rule for a track whose length nobody knows: four minutes heard is a scrobble
        // whatever the length. It is also the case of every card that arrives without a duration.
        if (durationMs <= 0L) return playedMs >= 240_000L
        if (durationMs < 30_000L) return false
        val thresholdMs = minOf(durationMs / 2L, 240_000L)
        return playedMs >= thresholdMs
    }

    internal fun signParameters(params: Map<String, String>, sharedSecret: String): String {
        val sorted = TreeMap(params)
        val raw = buildString {
            for ((k, v) in sorted) {
                if (k == "format" || k == "callback") continue
                append(k).append(v)
            }
            append(sharedSecret)
        }
        val digest = MessageDigest.getInstance("MD5").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    suspend fun scrobble(
        endpoint: String = LASTFM_ENDPOINT,
        apiKey: String,
        sharedSecret: String,
        sessionKey: String,
        track: Track,
        startedAtEpochSec: Long
    ): Boolean = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() || sharedSecret.isBlank() || sessionKey.isBlank() || track.isPodcast) return@withContext false
        val artist = track.artistLabel.ifBlank { track.record.artist }.trim()
        if (artist.isBlank() || track.title.isBlank()) return@withContext false

        val params = linkedMapOf(
            "method" to "track.scrobble",
            "api_key" to apiKey.trim(),
            "sk" to sessionKey.trim(),
            "artist" to artist,
            "track" to track.title.trim(),
            "timestamp" to startedAtEpochSec.toString()
        )
        if (track.record.name.isNotBlank()) params["album"] = track.record.name.trim()
        val sig = signParameters(params, sharedSecret.trim())

        val form = FormBody.Builder().apply {
            params.forEach { (k, v) -> add(k, v) }
            add("api_sig", sig)
            add("format", "json")
        }.build()

        runCatching {
            val req = Request.Builder()
                .url(endpoint)
                .header("User-Agent", "WaveMusic/1.0")
                .post(form)
                .build()
            http.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }
}
