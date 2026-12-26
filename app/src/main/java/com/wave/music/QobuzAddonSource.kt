// SPDX-License-Identifier: GPL-3.0-or-later
// Declarative HTTP addon protocol adapted from Barr-Music (GPL-3.0):
//   app/src/main/java/com/music/bitchord/data/sources/addon/AddonModels.kt
//   app/src/main/java/com/music/bitchord/data/sources/addon/AddonClient.kt
//   app/src/main/java/com/music/bitchord/data/sources/AddonSource.kt
package com.wave.music

import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal const val DEFAULT_QOBUZ_ADDON_URL = "https://qbz-api.fly.dev"

/** Bounded map of URL -> manifest MIME type (HLS/DASH) for extensionless addon manifest URLs. */
internal object StreamManifestRegistry {
    private val byUri = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 32
    }

    @Synchronized fun register(uri: String, mimeType: String) {
        if (uri.isNotBlank() && mimeType.isNotBlank()) byUri[uri] = mimeType
    }

    @Synchronized fun mimeTypeFor(uri: String): String? = byUri[uri]

    @Synchronized fun clear() = byUri.clear()
}

internal open class QobuzAddonTransientException(
    message: String,
    open val retryAfterMs: Long? = null
) : IOException(message)

/**
 * The addon refused work for a while (HTTP 429, or a quiet window this client already observed).
 * This is flow control, not a broken source: the resolver extends the window it asked for instead
 * of counting a provider failure and escalating its own cooldown.
 */
internal class QobuzAddonRateLimitedException(
    message: String,
    override val retryAfterMs: Long
) : QobuzAddonTransientException(message, retryAfterMs)

internal data class QobuzHttpResponse(
    val code: Int,
    val body: String,
    val retryAfterHeader: String? = null
)

internal interface QobuzAddonHttp {
    suspend fun get(url: String): QobuzHttpResponse
}

internal class OkHttpQobuzAddonHttp(
    private val client: OkHttpClient = defaultClient()
) : QobuzAddonHttp {
    override suspend fun get(url: String): QobuzHttpResponse {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Wave/1.0")
            .get()
            .build()
        // Async + invokeOnCancellation, never a blocking execute(): this call sits inside the
        // lossless start budget, and a blocking socket call makes that budget a floor instead of
        // a ceiling — the caller waits for the provider, not for its own deadline.
        return client.executeCancellable(request) { response ->
            QobuzHttpResponse(
                code = response.code,
                body = response.body?.string().orEmpty(),
                retryAfterHeader = response.header("Retry-After")
            )
        }
    }

    private companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .waveNetwork("qobuz")
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .cookieJar(CookieJar.NO_COOKIES)
            .qaAudit()
            .build()
    }
}

@Serializable
internal data class QobuzAddonManifest(
    @SerialName("id") val id: String = "",
    @SerialName("name") val name: String = "",
    @SerialName("resources") val resources: List<String> = emptyList(),
    @SerialName("settings") val settings: List<QobuzAddonSetting> = emptyList(),
    @SerialName("allowDownloads") val allowDownloads: JsonElement? = null
) {
    val downloadsAllowed: Boolean get() = allowDownloads.asAddonFlag() ?: true
}

@Serializable
internal data class QobuzAddonSetting(
    @SerialName("key") val key: String = "",
    @SerialName("default") val default: JsonElement? = null,
    @SerialName("options") val options: List<QobuzAddonSettingOption> = emptyList()
) {
    val defaultValue: String? get() = default?.asAddonQueryValue()
}

@Serializable
internal data class QobuzAddonSettingOption(
    @SerialName("value") val value: JsonElement? = null,
    @SerialName("label") val label: JsonElement? = null
) {
    val stringValue: String? get() = value?.asAddonQueryValue()
}

@Serializable
internal data class QobuzAddonSearchResponse(
    @SerialName("tracks") val tracks: List<QobuzAddonTrack> = emptyList()
)

@Serializable
internal data class QobuzAddonTrack(
    @SerialName("id") val id: String = "",
    @SerialName("title") val title: String = "",
    @SerialName("artist") val artist: String = "",
    @SerialName("album") val album: String = "",
    @SerialName("duration") val duration: Double? = null,
    @SerialName("format") val format: String = "",
    @SerialName("audioQuality") val audioQuality: String = "",
    @SerialName("audioMode") val audioMode: String? = null,
    @SerialName("audioModes") val audioModes: List<String> = emptyList(),
    @SerialName("atmos") val atmos: Boolean? = null,
    @SerialName("streamURL") val streamURL: String? = null
) {
    val durationSec: Int? get() = duration?.takeIf { it > 0.0 }?.toInt()
    val isDolbyAtmos: Boolean
        get() = atmos == true || ADDON_ATMOS_HINT.containsMatchIn(
            "$audioQuality ${audioMode.orEmpty()} ${audioModes.joinToString(" ")} $format"
        )
    val isHiRes: Boolean
        get() = !isDolbyAtmos && ADDON_HIRES_HINT.containsMatchIn("$audioQuality $format")
    val isLosslessClaim: Boolean
        get() = !isDolbyAtmos && ADDON_LOSSLESS_HINT.containsMatchIn("$audioQuality $format")
}

@Serializable
internal data class QobuzAddonStream(
    @SerialName("url") val url: String = "",
    @SerialName("format") val format: String = "",
    @SerialName("quality") val quality: String = "",
    @SerialName("streamQuality") val streamQuality: String = "",
    @SerialName("audioQuality") val audioQuality: String = "",
    @SerialName("codec") val codec: String? = null,
    @SerialName("fileCodec") val fileCodec: String? = null,
    @SerialName("container") val container: String? = null,
    @SerialName("containerFormat") val containerFormat: String? = null,
    @SerialName("manifest") val manifest: String? = null,
    @SerialName("mediaType") val mediaType: String? = null,
    @SerialName("mimeType") val mimeType: String? = null,
    @SerialName("encrypted") val encrypted: JsonElement? = null,
    @SerialName("sampleRate") val sampleRate: Double? = null,
    @SerialName("bitDepth") val bitDepth: Double? = null,
    @SerialName("bitrate") val bitrate: Double? = null,
    @SerialName("audioMode") val audioMode: String? = null,
    @SerialName("audioModes") val audioModes: List<String> = emptyList(),
    @SerialName("error") val error: String? = null
) {
    val statedCodec: String?
        get() = (codec?.ifBlank { null } ?: fileCodec?.ifBlank { null })?.lowercase(Locale.ROOT)
    val statedContainer: String?
        get() = (container?.ifBlank { null } ?: containerFormat?.ifBlank { null })?.lowercase(Locale.ROOT)
    val qualityText: String get() = "$quality $streamQuality $audioQuality $format"

    val isEncrypted: Boolean
        get() {
            val element = encrypted as? JsonPrimitive ?: return false
            element.booleanOrNull?.let { return it }
            return element.content.isNotBlank() &&
                !element.content.equals("false", ignoreCase = true) &&
                !element.content.equals("none", ignoreCase = true)
        }

    val isDolbyAtmos: Boolean
        get() = ADDON_ATMOS_HINT.containsMatchIn(
            "$qualityText ${audioMode.orEmpty()} ${audioModes.joinToString(" ")} ${statedCodec.orEmpty()}"
        )

    val manifestMimeType: String?
        get() {
            val stated = manifest?.ifBlank { null }
                ?: mediaType?.ifBlank { null }
                ?: format.ifBlank { null }
                ?: return null
            return when (stated.lowercase(Locale.ROOT)) {
                "hls", "m3u8", "application/x-mpegurl", "application/vnd.apple.mpegurl" ->
                    "application/x-mpegURL"
                "dash", "mpd", "application/dash+xml" ->
                    "application/dash+xml"
                else -> null
            }
        }

    val sampleRateHz: Int
        get() = sampleRate?.takeIf { it > 0.0 }?.let {
            if (it < 1_000.0) (it * 1_000.0).toInt() else it.toInt()
        } ?: ADDON_KHZ_LABEL.find(qualityText)?.groupValues?.get(1)?.toDoubleOrNull()
            ?.takeIf { it > 0.0 }?.let { (it * 1_000.0).toInt() }
            ?: 0

    val bits: Int
        get() = bitDepth?.takeIf { it > 0.0 }?.toInt()
            ?: ADDON_BIT_DEPTH_LABEL.find(qualityText)?.groupValues?.get(1)?.toIntOrNull()
                ?.takeIf { it in 8..32 }
            ?: 0

    val kbps: Int
        get() = bitrate?.takeIf { it > 0.0 }?.let {
            if (it > 3_000.0) (it / 1_000.0).toInt() else it.toInt()
        } ?: ADDON_KBPS_LABEL.find(qualityText)?.groupValues?.get(1)?.toIntOrNull()
            ?: 0
}

private val ADDON_ATMOS_HINT = Regex("""atmos|dolby|eac3[_-]?joc|ec-?3""", RegexOption.IGNORE_CASE)
private val ADDON_HIRES_HINT = Regex("""hi[-_ ]?res|24[-_ ]?bit""", RegexOption.IGNORE_CASE)
private val ADDON_LOSSLESS_HINT = Regex("""lossless|flac|alac|hi[-_ ]?res|24[-_ ]?bit|16[-_ ]?bit|wav""", RegexOption.IGNORE_CASE)
private val ADDON_KBPS_LABEL = Regex("""(\d{2,4})\s*kbps""", RegexOption.IGNORE_CASE)
private val ADDON_KHZ_LABEL = Regex("""([\d.]+)\s*kHz""", RegexOption.IGNORE_CASE)
private val ADDON_BIT_DEPTH_LABEL = Regex("""(\d{1,2})\s*-?\s*bit""", RegexOption.IGNORE_CASE)

private fun JsonElement?.asAddonFlag(): Boolean? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    primitive.booleanOrNull?.let { return it }
    return when (primitive.content.trim().lowercase(Locale.ROOT)) {
        "1", "true", "yes", "on" -> true
        "0", "false", "no", "off" -> false
        else -> null
    }
}

private fun JsonElement.asAddonQueryValue(): String? {
    if (this is JsonNull) return null
    val primitive = this as? JsonPrimitive ?: return null
    return primitive.content.ifBlank { null }
}

/** Rejects non-HTTPS URLs, unparseable URLs, and doubled-origin upstream corruption. */
internal fun isMalformedAddonStreamUrl(url: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return true
    if (!parsed.isHttps || parsed.host.isBlank()) return true
    val schemeEnd = url.indexOf("://")
    if (schemeEnd < 0) return true
    val originEnd = url.indexOf('/', schemeEnd + 3)
    if (originEnd < 0) return false
    return url.indexOf(url.substring(0, originEnd), originEnd) >= 0
}

/**
 * Declarative HTTP addon client for Qobuz, defaulting to the shared community instance.
 * Fast-failing by design: short timeouts, bounded rate-limit backoff, single-flight deduplication,
 * and zero credential/cookie leakage so any outage immediately hands off to Muzo or YouTube.
 */
internal class QobuzAddonAudioSource(
    /**
     * Read on every request, so a user-supplied addon address (B.3) takes effect without rebuilding
     * the source graph. Whoever changes it must call [clearCache]: search and stream caches are keyed
     * by track, not by host, and would otherwise keep answering from the previous addon.
     */
    private val baseUrl: () -> String = { DEFAULT_QOBUZ_ADDON_URL },
    private val http: QobuzAddonHttp = OkHttpQobuzAddonHttp(),
    private val now: () -> Long = { System.currentTimeMillis() },
    /** Verifies that the bytes are really lossless audio of the recording the catalog asked for. */
    private val streamProbe: CatalogStreamProbe = HttpCatalogStreamProbe()
) : AudioSource {
    override val id: AudioSourceId = AudioSourceId.Qobuz
    override val requiresNetwork: Boolean = true
    override val costsCredits: Boolean = false
    override val capabilities: AudioSourceCapabilities = AudioSourceCapabilities(
        streaming = true,
        downloadAllowed = false,
        formats = setOf(AudioFileFormat.FLAC, AudioFileFormat.ALAC, AudioFileFormat.AAC, AudioFileFormat.MP3, AudioFileFormat.MP4),
        supportsLossless = true,
        supportsHiRes = true,
        supportsIsrc = false,
        supportsId = false,
        supportsMetadata = true,
        seekable = true,
        authRequired = false
    )

    private val json = QobuzAddonJson

    private data class CachedValue<T>(val value: T, val expiresAtMs: Long)

    @Volatile private var cachedManifest: CachedValue<QobuzAddonManifest?>? = null
    @Volatile private var quietUntilMs: Long = 0L

    private val searchCache = object : LinkedHashMap<String, CachedValue<List<QobuzAddonTrack>>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedValue<List<QobuzAddonTrack>>>?) = size > 64
    }
    private val streamCache = object : LinkedHashMap<String, CachedValue<QobuzAddonStream?>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedValue<QobuzAddonStream?>>?) = size > 64
    }
    private val rejectedUris = object : LinkedHashMap<String, Long>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 64
    }
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ResolvedAudioSource?>>()

    fun rejectUri(uri: String) {
        if (uri.isBlank()) return
        val until = now() + REJECTED_URI_TTL_MS
        synchronized(rejectedUris) { rejectedUris[uri] = until }
        synchronized(streamCache) {
            val iterator = streamCache.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value.value?.url == uri) iterator.remove()
            }
        }
    }

    fun clearCache() {
        cachedManifest = null
        quietUntilMs = 0L
        synchronized(searchCache) { searchCache.clear() }
        synchronized(streamCache) { streamCache.clear() }
        synchronized(rejectedUris) { rejectedUris.clear() }
    }

    private fun isUriRejected(uri: String, nowMs: Long): Boolean = synchronized(rejectedUris) {
        val until = rejectedUris[uri] ?: return@synchronized false
        if (until <= nowMs) {
            rejectedUris.remove(uri)
            false
        } else true
    }

    override suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource? {
        if (!request.allowNetwork) return null
        if (request.track.isPodcast) return null
        val title = request.track.title.trim()
        val artist = request.track.artistLabel.ifBlank { request.track.record.artist }.trim()
        if (title.isBlank()) return null

        val nowMs = now()
        if (quietUntilMs > nowMs) {
            throw QobuzAddonRateLimitedException(
                "Qobuz addon quiet window",
                retryAfterMs = quietUntilMs - nowMs
            )
        }

        val allowLosslessStream = !(request.losslessOnlyOnWifi && !request.onWifi)
        // Only an explicit Lossless request asks the addon for lossless. "High quality" means a
        // stable compressed stream: requesting FLAC there spent the community addon's shared quota
        // and made the fallback to Opus visible to users who never asked for lossless.
        val tier = if (request.qualityPreference == PlaybackQualityPreference.Lossless && allowLosslessStream) {
            TIER_LOSSLESS
        } else {
            TIER_HIGH
        }
        val flightKey = "${request.track.id}|$tier|${request.excludeUri.orEmpty().hashCode()}"
        val existing = inFlight[flightKey]
        if (existing != null) return existing.await()

        val deferred = CompletableDeferred<ResolvedAudioSource?>()
        val previous = inFlight.putIfAbsent(flightKey, deferred)
        if (previous != null) return previous.await()

        return try {
            val resolved = resolveUncached(request, title, artist, tier)
            deferred.complete(resolved)
            resolved
        } catch (e: CancellationException) {
            deferred.completeExceptionally(e)
            throw e
        } catch (e: Throwable) {
            deferred.completeExceptionally(e)
            throw e
        } finally {
            inFlight.remove(flightKey, deferred)
        }
    }

    private suspend fun resolveUncached(
        request: AudioSourceRequest,
        title: String,
        artist: String,
        tier: String
    ): ResolvedAudioSource? = coroutineScope {
        // The manifest decides exactly one thing: the add-on's own word for the quality we want.
        // It used to run *before* the search, so every cold resolution paid a full round trip
        // (220 ms on the device, up to 750 ms) ahead of the requests it has nothing to do with,
        // inside the same lossless budget. The search does not depend on it — measured against the
        // community add-on, /search answers the same tracks in the same order for hi-res-24,
        // lossless and mp3 — so it leaves with the last quality we saw and the fresh manifest only
        // has to be back in time to shape the /stream request.
        val manifestJob = async { fetchManifestBestEffort() }
        val startedMs = now()
        val tracks = searchTracks(title, artist, buildQueryParams(lastKnownManifest(), tier))
        debugLog { "qobuz search ms=${now() - startedMs} tracks=${tracks.size} tier=$tier" }
        if (tracks.isEmpty()) {
            manifestJob.cancel()
            return@coroutineScope null
        }

        val query = TrackMatchingEngine.MatchQuery(
            title = title,
            artist = artist,
            durationSec = request.track.seconds.takeIf { it > 0 }
        )
        val ranked = rankMatches(query, tracks)
        if (ranked.isEmpty()) {
            manifestJob.cancel()
            debugLog { "qobuz ranked=0 of ${tracks.size} tracks" }
            return@coroutineScope null
        }

        // The search took longer than the manifest already; this await normally returns at once.
        val params = buildQueryParams(manifestJob.await(), tier)
        debugLog { "qobuz ranked=${ranked.size} quality=${params[QUALITY_KEY]} totalSetupMs=${now() - startedMs}" }
        val nowMs = now()
        val expectedDurationMs = (request.track.seconds * 1_000L).takeIf { it > 0L }
        for (candidate in ranked.take(MAX_CANDIDATES_TO_TRY)) {
            val streamStartedMs = now()
            val stream = fetchStream(candidate, params)
            if (stream == null) {
                debugLog { "qobuz candidate id=${candidate.id.hashCode()} no stream ms=${now() - streamStartedMs}" }
                continue
            }
            val url = stream.url.trim()
            if (url.isBlank() || url == request.excludeUri || isUriRejected(url, nowMs)) {
                debugLog { "qobuz candidate id=${candidate.id.hashCode()} url refused by us" }
                continue
            }
            if (isMalformedAddonStreamUrl(url) || stream.isEncrypted || stream.isDolbyAtmos) {
                debugLog { "qobuz candidate id=${candidate.id.hashCode()} malformed/encrypted/atmos" }
                continue
            }

            val (format, codec) = classifyFormat(stream, url)
            val manifestMime = stream.manifestMimeType
            // This source exists for one thing: lossless audio that YouTube Music cannot serve. A
            // compressed catalog answer has no upside over YouTube — which resolves by id and never
            // plays the wrong recording — so it is not accepted here at all.
            val declaredLossless = format.lossless || AudioHeaderInspector.isLosslessCodec(codec)
            debugLog {
                "qobuz candidate id=${candidate.id.hashCode()} dur=${candidate.durationSec} format=$format codec=$codec " +
                    "manifest=$manifestMime declaredLossless=$declaredLossless streamMs=${now() - streamStartedMs}"
            }
            if (!declaredLossless) continue
            // A manifest (DASH/HLS) cannot be inspected by bytes, so it is taken at its word. A direct
            // file is measured: the addon's own claim is not evidence about what the bytes are.
            val probeStartedMs = now()
            val measured = if (manifestMime == null) {
                streamProbe.probe(url, expectedDurationMs)
            } else {
                null
            }
            if (measured != null) {
                debugLog {
                    "qobuz probe id=${candidate.id.hashCode()} verdict=${measured.verdict} codec=${measured.codec} " +
                        "fileMs=${measured.durationMs} expectedMs=$expectedDurationMs probeMs=${now() - probeStartedMs}"
                }
            }
            if (measured != null && !measured.lossless) {
                debugBlockedMatch(candidate, measured)
                continue
            }
            if (manifestMime != null) {
                StreamManifestRegistry.register(url, manifestMime)
            }
            val resolvedFormat = measured?.codec?.let(::formatForMeasuredCodec)
                ?: format.takeIf { it != AudioFileFormat.UNKNOWN }
            debugLog { "qobuz resolved id=${candidate.id.hashCode()} format=$resolvedFormat totalMs=${now() - startedMs}" }
            return@coroutineScope ResolvedAudioSource(
                trackId = request.track.id,
                uri = url,
                provider = AudioSourceId.Qobuz,
                format = resolvedFormat,
                mimeType = manifestMime ?: stream.mimeType?.ifBlank { null } ?: defaultMimeFor(format),
                codec = measured?.codec ?: codec,
                bitrateKbps = stream.kbps,
                sampleRateHz = measured?.sampleRateHz?.takeIf { it > 0 } ?: stream.sampleRateHz,
                bitDepth = measured?.bitDepth?.takeIf { it > 0 } ?: stream.bits,
                expiresAtMs = nowMs + STREAM_TTL_MS,
                isLocal = false,
                downloadAllowed = false,
                seekable = true,
                matchKind = "CATALOG_VERIFIED",
                streamOrigin = AudioStreamOrigin.Provider
            )
        }
        debugLog { "qobuz gave up after ${ranked.take(MAX_CANDIDATES_TO_TRY).size} candidates totalMs=${now() - startedMs}" }
        null
    }

    /**
     * The last manifest the add-on gave us, even after it expires. Search is indifferent to the
     * quality value, so an expired copy is a better guess at the add-on's quality vocabulary than
     * the raw tier name — and it keeps the search cache key stable across the fetch.
     */
    private fun lastKnownManifest(): QobuzAddonManifest? = cachedManifest?.value

    private fun formatForMeasuredCodec(codec: String): AudioFileFormat? = when (codec) {
        "FLAC" -> AudioFileFormat.FLAC
        "ALAC" -> AudioFileFormat.ALAC
        "PCM" -> AudioFileFormat.WAV
        else -> null
    }

    private fun debugBlockedMatch(candidate: QobuzAddonTrack, probe: CatalogProbe) {
        debugLog {
            "qobuz candidate rejected id=${candidate.id.hashCode()} verdict=${probe.verdict} " +
                "codec=${probe.codec} expected=${candidate.durationSec}s measuredMs=${probe.durationMs}"
        }
    }

    private fun rankMatches(
        query: TrackMatchingEngine.MatchQuery,
        tracks: List<QobuzAddonTrack>
    ): List<QobuzAddonTrack> {
        data class Scored(val addon: QobuzAddonTrack, val score: Float, val tier: TrackMatchingEngine.MatchTier)
        data class Reviewed(
            val addon: QobuzAddonTrack,
            val score: Float,
            val tier: TrackMatchingEngine.MatchTier,
            val accepted: Boolean
        )

        // Kept only for the diagnostic build: a resolution that answers "30 tracks, 0 matched" is
        // indistinguishable from "no answer at all" without the scores and the duration deltas.
        val diag = BuildConfig.DEBUG || BuildConfig.DIAG_LOG
        val reviewed = if (diag) ArrayList<Reviewed>(tracks.size) else null

        val scored = tracks.mapNotNull { addon ->
            if (addon.id.isBlank() || addon.title.isBlank() || addon.isDolbyAtmos) return@mapNotNull null
            val candidateTrack = Track(
                id = "qobuz:${addon.id}",
                title = addon.title,
                record = Record(
                    id = "qobuz:album",
                    name = addon.album,
                    artist = addon.artist,
                    genre = "",
                    art = ArtKey.entries.first()
                ),
                seconds = addon.durationSec ?: 0,
                artists = listOfNotNull(addon.artist.takeIf(String::isNotBlank))
            )
            val result = TrackMatchingEngine.scoreCandidate(query, candidateTrack)
            // Only an exact metadata match is worth a stream request: this source resolves by name,
            // so a "high confidence" title-only match is how a different recording gets played.
            //
            // Duration is deliberately not re-gated here. `scoreCandidate` already discounts it, and
            // its Exact floor caps the window on its own: past 20s the term is -0.10, so a perfect
            // title+artist match lands on 0.80, under the 0.88 an Exact match needs. A second fixed
            // tolerance duplicated that rule with a smaller number, and it rejected the right
            // recording whenever the source upload was a shorter edit (measured on device: 229s
            // against 240-253s in the catalogue, 0 of 4 rounds in FLAC). The window also tightens
            // by itself as the metadata degrades, which a constant cannot do. The probe still
            // verifies the real file's length before anything is played.
            val accepted = result.tier == TrackMatchingEngine.MatchTier.Exact
            reviewed?.add(Reviewed(addon, result.score, result.tier, accepted))
            if (!accepted) return@mapNotNull null
            Scored(addon, result.score, result.tier)
        }
        if (reviewed != null) {
            debugLog {
                "qobuz rank query=\"${query.title.hashCode()}\" by=\"${query.artist.hashCode()}\" " +
                    "dur=${query.durationSec} total=${tracks.size} accepted=${scored.size}"
            }
            reviewed.sortedByDescending { it.score }.take(5).forEach { candidate ->
                debugLog {
                    val qDur = query.durationSec
                    val cDur = candidate.addon.durationSec
                    val delta = if (qDur != null && cDur != null) cDur - qDur else null
                    "qobuz rank \"${candidate.addon.title.hashCode()}\" / \"${candidate.addon.artist.hashCode()}\" " +
                        "dur=${candidate.addon.durationSec} dDur=$delta " +
                        "score=${String.format(Locale.ROOT, "%.3f", candidate.score)} tier=${candidate.tier} " +
                        "accepted=${candidate.accepted} hires=${candidate.addon.isHiRes} " +
                        "lossless=${candidate.addon.isLosslessClaim}"
                }
            }
        }
        if (scored.isEmpty()) return emptyList()
        val topScore = scored.maxOf { it.score }
        // Keep candidates within 0.04 of the best metadata match, then prefer Hi-Res > Lossless > rest.
        return scored.filter { it.score >= topScore - 0.04f }
            .sortedWith(
                compareByDescending<Scored> { if (it.addon.isHiRes) 2 else if (it.addon.isLosslessClaim) 1 else 0 }
                    .thenByDescending { it.score }
            )
            .map { it.addon }
    }


    private suspend fun fetchManifestBestEffort(): QobuzAddonManifest? {
        val nowMs = now()
        cachedManifest?.takeIf { it.expiresAtMs > nowMs }?.let { return it.value }
        val url = buildAddonEndpoint(baseUrl(), listOf("manifest.json"), emptyMap()) ?: return null
        val parsed = runCatching {
            val response = http.get(url)
            if (response.code in 200..299 && response.body.isNotBlank()) {
                json.decodeFromString<QobuzAddonManifest>(response.body)
            } else null
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        cachedManifest = CachedValue(parsed, now() + MANIFEST_TTL_MS)
        return parsed
    }

    private fun buildQueryParams(manifest: QobuzAddonManifest?, tier: String): Map<String, String> {
        val declared = manifest?.settings.orEmpty()
        val params = LinkedHashMap<String, String>()
        declared.forEach { setting ->
            val key = setting.key.takeIf(String::isNotBlank) ?: return@forEach
            setting.defaultValue?.let { params[key] = it }
        }
        val options = manifest?.qualityOptions().orEmpty()
        val chosen = if (options.isEmpty()) {
            tier
        } else if (tier == TIER_LOSSLESS) {
            options.firstOrNull { ADDON_HIRES_HINT.containsMatchIn(it) }
                ?: options.firstOrNull { ADDON_LOSSLESS_HINT.containsMatchIn(it) }
                ?: options.first()
        } else {
            options.firstOrNull { it.equals(tier, ignoreCase = true) }
                ?: options.firstOrNull { opt -> HIGH_WORDS.any { it in opt.lowercase(Locale.ROOT) } }
                ?: options.first()
        }
        params[QUALITY_KEY] = chosen
        return params
    }

    private suspend fun searchTracks(
        title: String,
        artist: String,
        params: Map<String, String>
    ): List<QobuzAddonTrack> {
        val cleanQuery = listOf(title, artist).filter(String::isNotBlank).joinToString(" ")
        // The tier is not part of the key. The add-on answers the same tracks in the same order for
        // every quality it is asked for (measured: hi-res-24, lossless and mp3 return identical
        // ids), and the value can legitimately differ between the search and the stream inside one
        // resolution — the search leaves before the manifest that defines it has answered. The
        // quality that matters is carried by the /stream request, and a settings change that
        // alters it calls clearCache().
        val cacheKey = cleanQuery.lowercase(Locale.ROOT)
        val nowMs = now()
        synchronized(searchCache) {
            searchCache[cacheKey]?.takeIf { it.expiresAtMs > nowMs }?.let { return it.value }
        }
        val queryParams = LinkedHashMap(params).apply {
            put("q", cleanQuery)
            put("title", title)
            if (artist.isNotBlank()) put("artist", artist)
        }
        val url = buildAddonEndpoint(baseUrl(), listOf("search"), queryParams) ?: return emptyList()
        val body = fetchJsonOrNull(url) ?: return emptyList()
        val tracks = runCatching { json.decodeFromString<QobuzAddonSearchResponse>(body).tracks }
            .getOrDefault(emptyList())
        synchronized(searchCache) { searchCache[cacheKey] = CachedValue(tracks, now() + SEARCH_TTL_MS) }
        return tracks
    }

    private suspend fun fetchStream(
        candidate: QobuzAddonTrack,
        params: Map<String, String>
    ): QobuzAddonStream? {
        // Not a log line: this is the identity of a cached stream URL. Hashing it to a 32-bit Int
        // would let two different tracks collide and serve each other's audio.
        val cacheKey = "${candidate.id}|${params[QUALITY_KEY]}"
        val nowMs = now()
        synchronized(streamCache) {
            streamCache[cacheKey]?.takeIf { it.expiresAtMs > nowMs }?.let { return it.value }
        }
        val url = buildAddonEndpoint(baseUrl(), listOf("stream", candidate.id), params)
        val parsed = if (url != null) {
            fetchJsonOrNull(url)?.let { body ->
                runCatching { json.decodeFromString<QobuzAddonStream>(body) }.getOrNull()
            }
        } else null
        val effective = parsed?.takeIf { it.url.isNotBlank() }
            ?: candidate.streamURL?.takeIf(String::isNotBlank)?.let {
                QobuzAddonStream(url = it, format = candidate.format, audioQuality = candidate.audioQuality)
            }
        if (effective != null) {
            synchronized(streamCache) { streamCache[cacheKey] = CachedValue(effective, now() + STREAM_TTL_MS) }
        }
        return effective
    }

    /** Returns JSON body on 2xx, null on 404/4xx miss, and throws on transient 429/5xx/network faults. */
    private suspend fun fetchJsonOrNull(url: String): String? {
        val response = try {
            http.get(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw QobuzAddonTransientException("Qobuz network error: ${e.message}")
        }
        return when {
            response.code in 200..299 -> response.body.takeIf(String::isNotBlank)
            response.code == 404 -> null
            response.code == 429 -> {
                val retryAfter = parseAddonRetryAfterMs(response.retryAfterHeader) ?: RATE_LIMIT_COOLDOWN_MS
                quietUntilMs = now() + retryAfter
                throw QobuzAddonRateLimitedException("Qobuz rate limited (429)", retryAfterMs = retryAfter)
            }
            response.code >= 500 -> {
                throw QobuzAddonTransientException("Qobuz server error (${response.code})")
            }
            else -> null
        }
    }

    private fun classifyFormat(stream: QobuzAddonStream, url: String): Pair<AudioFileFormat, String> {
        val stated = stream.statedCodec
            ?: stream.statedContainer?.takeIf { it in SELF_DESCRIBING_CONTAINERS }
            ?: stream.mimeType?.substringAfterLast('/')?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            ?: if (ADDON_LOSSLESS_HINT.containsMatchIn(stream.qualityText)) "flac"
            else url.substringBefore('?').substringAfterLast('.').lowercase(Locale.ROOT)
        return when {
            "flac" in stated -> AudioFileFormat.FLAC to "FLAC"
            "alac" in stated -> AudioFileFormat.ALAC to "ALAC"
            "wav" in stated -> AudioFileFormat.WAV to "WAV"
            "opus" in stated -> AudioFileFormat.OPUS to "OPUS"
            "vorbis" in stated || "ogg" in stated -> AudioFileFormat.VORBIS to "OGG"
            "mp3" in stated || "mpeg" in stated -> AudioFileFormat.MP3 to "MP3"
            "aac" in stated || "m4a" in stated -> AudioFileFormat.AAC to "AAC"
            "mp4" in stated -> AudioFileFormat.MP4 to "MP4"
            else -> AudioFileFormat.UNKNOWN to stated.uppercase(Locale.ROOT).ifBlank { "AUDIO" }
        }
    }

    private fun defaultMimeFor(format: AudioFileFormat): String? = when (format) {
        AudioFileFormat.FLAC -> "audio/flac"
        AudioFileFormat.ALAC -> "audio/mp4"
        AudioFileFormat.WAV -> "audio/wav"
        AudioFileFormat.AAC, AudioFileFormat.MP4 -> "audio/mp4"
        AudioFileFormat.MP3 -> "audio/mpeg"
        AudioFileFormat.OPUS -> "audio/webm"
        AudioFileFormat.VORBIS -> "audio/ogg"
        AudioFileFormat.UNKNOWN -> null
    }

    private companion object {
        const val QUALITY_KEY = ADDON_QUALITY_SETTING_KEY
        const val TIER_LOSSLESS = "LOSSLESS"
        const val TIER_HIGH = "HIGH"
        const val MANIFEST_TTL_MS = 30L * 60L * 1_000L
        const val SEARCH_TTL_MS = 10L * 60L * 1_000L
        const val STREAM_TTL_MS = 10L * 60L * 1_000L
        const val REJECTED_URI_TTL_MS = 10L * 60L * 1_000L
        const val RATE_LIMIT_COOLDOWN_MS = ADDON_DEFAULT_RETRY_AFTER_MS
        const val MAX_CANDIDATES_TO_TRY = 3
        val SELF_DESCRIBING_CONTAINERS = setOf("flac", "wav", "mp3")
        val HIGH_WORDS = listOf("320", "high", "mp3", "aac", "standard")
    }
}
