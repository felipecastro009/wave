package com.wave.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Open-data ListenBrainz client (CC0 / MetaBrainz official API):
 * - LB Radio discovery queries (`easy` / `medium` / `hard`) resolved via [TrackMatchingEngine]
 * - Optional listen / playing-now submission when user supplies a personal ListenBrainz token.
 */
internal data class ExternalTrackSuggestion(
    val title: String,
    val artist: String,
    val recordingMbid: String? = null
)

internal object ListenBrainzClient {
    private const val BASE_URL = "https://api.listenbrainz.org/1"

    private val http = OkHttpClient.Builder()
        .waveNetwork("scrobble")
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .qaAudit()
        .build()

    suspend fun fetchLbRadio(
        prompt: String,
        mode: String = "medium"
    ): List<ExternalTrackSuggestion> = withContext(Dispatchers.IO) {
        if (prompt.isBlank()) return@withContext emptyList()
        val encodedPrompt = URLEncoder.encode(prompt.trim(), "UTF-8")
        val safeMode = if (mode in setOf("easy", "medium", "hard")) mode else "medium"
        val url = "$BASE_URL/explore/lb-radio?prompt=$encodedPrompt&mode=$safeMode"
        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "WaveMusic/1.0 (https://github.com/felipecastro009/wave)")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val body = resp.body.string()
                if (body.length > 512 * 1024) return@use emptyList()
                parseLbRadioPlaylist(body)
            }
        }.getOrDefault(emptyList())
    }

    internal fun parseLbRadioPlaylist(jsonBody: String): List<ExternalTrackSuggestion> {
        val root = runCatching { Json.parseToJsonElement(jsonBody) as? JsonObject }.getOrNull() ?: return emptyList()
        val payload = root["payload"] as? JsonObject ?: root
        val jspf = payload["jspf"] as? JsonObject ?: return emptyList()
        val playlist = jspf["playlist"] as? JsonObject ?: return emptyList()
        val tracks = playlist["track"] as? JsonArray ?: return emptyList()
        return tracks.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val title = (obj["title"] as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val creator = (obj["creator"] as? JsonPrimitive)?.content?.trim().orEmpty()
            val identifier = (obj["identifier"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonPrimitive)?.content }
            ExternalTrackSuggestion(title = title, artist = creator, recordingMbid = identifier)
        }
    }

    suspend fun submitListen(
        userToken: String,
        track: Track,
        listenedAtEpochSec: Long? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanToken = userToken.trim()
        if (cleanToken.isBlank() || track.isPodcast) return@withContext false
        val isPlayingNow = listenedAtEpochSec == null
        val payload = buildJsonObject {
            put("listen_type", if (isPlayingNow) "playing_now" else "single")
            put("payload", buildJsonArray {
                add(buildJsonObject {
                    if (!isPlayingNow) put("listened_at", listenedAtEpochSec)
                    putJsonObject("track_metadata") {
                        put("artist_name", track.artistLabel.ifBlank { track.record.artist })
                        put("track_name", track.title)
                        if (track.record.name.isNotBlank()) put("release_name", track.record.name)
                    }
                })
            })
        }
        runCatching {
            val req = Request.Builder()
                .url("$BASE_URL/submit-listens")
                .header("Authorization", "Token $cleanToken")
                .header("User-Agent", "WaveMusic/1.0")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }
}
