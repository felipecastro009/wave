// SPDX-License-Identifier: GPL-3.0-or-later
// Derived from Prism by Yigder (https://github.com/Yigder/Prism) at 38b926d082, GPL-3.0:
//   app/src/main/java/com/prism/music/data/innertube/Json.kt (at, str, obj, arr)
//   app/src/main/java/com/prism/music/data/innertube/InnerTube.kt (visionOsPost, visionVisitor, visionOsPlayer)
//   app/src/main/java/com/prism/music/data/stream/StreamResolver.kt (isProtected, parsePlayer's format filter)
// Adapted for Wave (DEC-RAES-016/017): debug only behind BuildConfig.YTM_PILOT; anonymous unless a session
// exists (V16-11), in which case the player call carries Cookie and SAPISIDHASH.
package com.wave.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

internal fun JsonElement?.at(vararg path: Any): JsonElement? {
    var cur: JsonElement? = this
    for (p in path) {
        cur = when {
            cur is JsonObject && p is String -> cur[p]
            cur is JsonArray && p is Int -> cur.getOrNull(if (p < 0) cur.size + p else p)
            else -> null
        } ?: return null
    }
    return cur
}

internal fun JsonElement?.str(vararg path: Any): String? =
    (at(*path) as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content

internal fun JsonElement?.obj(vararg path: Any): JsonObject? = at(*path) as? JsonObject
internal fun JsonElement?.arr(vararg path: Any): JsonArray? = at(*path) as? JsonArray

/** A format YouTube has copy-protected: it is never picked nor decrypted (mandatory filter, DEC-RAES-016). */
internal fun isProtected(format: JsonObject): Boolean = format.arr("drmFamilies")?.isNotEmpty() == true

/** Bounded in-memory cache of YouTube's server-side EBU R128 loudness measurements (`loudnessDb`) per videoId. */
internal object TrackLoudnessCache {
    private val byVideo = object : LinkedHashMap<String, Float>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Float>?) = size > 192
    }

    @Synchronized fun put(videoId: String, loudnessDb: Float) {
        if (videoId.isBlank() || !loudnessDb.isFinite()) return
        byVideo[videoId] = loudnessDb.coerceIn(-24f, 18f)
    }

    @Synchronized fun get(videoId: String): Float? = byVideo[videoId]
    @Synchronized fun clear() = byVideo.clear()
}

internal fun extractLoudnessDb(res: JsonObject): Float? {
    val audioCfg = res.obj("playerConfig", "audioConfig") ?: return null
    val raw = audioCfg.str("perceptualLoudnessDb") ?: audioCfg.str("loudnessDb") ?: return null
    return raw.toFloatOrNull()?.takeIf(Float::isFinite)
}

/**
 * Audio formats with a direct URL from a player response (visionOS or ANDROID_VR). Formats with a cipher are skipped
 * (native clients return direct URLs without JS signature solving). DRM formats are kept with drm = true so the
 * provider filter drops them.
 */
internal fun visionOsAudio(res: JsonObject): List<YtmFormat> {
    if (res.str("playabilityStatus", "status") != "OK") return emptyList()
    val videoId = res.str("videoDetails", "videoId")
    val loudnessDb = extractLoudnessDb(res)
    if (videoId != null && loudnessDb != null) TrackLoudnessCache.put(videoId, loudnessDb)
    return res.arr("streamingData", "adaptiveFormats").orEmpty().mapNotNull { element ->
        val o = element as? JsonObject ?: return@mapNotNull null
        val mime = o.str("mimeType") ?: return@mapNotNull null
        val url = o.str("url") ?: return@mapNotNull null
        if (!mime.startsWith("audio/")) return@mapNotNull null
        val bitrate = (o.str("averageBitrate") ?: o.str("bitrate"))?.toIntOrNull() ?: 0
        YtmFormat(url, mime.substringBefore(";").trim(), bitrate, isProtected(o))
    }
}

/**
 * Client identities of the native InnerTube ladder. googlevideo URLs carry the issuing client in the `c=` query
 * parameter and must be fetched with that client's User-Agent, so every UA lives here (used by [VisionOsClient]
 * and by `ChunkedYouTubeDataSource`).
 */
internal object YtClientIdentity {
    const val VISIONOS_VERSION = "1.02"
    const val IOS_VERSION = "20.10.4"
    const val IOS_UA = "com.google.ios.youtube/$IOS_VERSION (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    const val IOS_MUSIC_VERSION = "7.27"
    const val IOS_MUSIC_UA = "com.google.ios.youtubemusic/$IOS_MUSIC_VERSION (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    const val VR_VERSION = "1.65.10"
    const val VR_UA = "com.google.android.apps.youtube.vr.oculus/$VR_VERSION (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

    fun visionOsUa(gl: String): String =
        "com.google.visionos.youtube/$VISIONOS_VERSION(RealityDevice14,1; U; CPU visionOS 25_6_0 like Mac OS X; $gl)"

    /** User-Agent matching the `c=` client of a googlevideo URL; unknown or missing clients get the visionOS one. */
    fun userAgentForUrl(url: String, gl: String = currentGl()): String = when (googleVideoClient(url)) {
        "IOS_MUSIC" -> IOS_MUSIC_UA
        "IOS" -> IOS_UA
        "ANDROID_VR" -> VR_UA
        else -> visionOsUa(gl)
    }

    fun currentHl(): String = java.util.Locale.getDefault().language.lowercase(java.util.Locale.ROOT)
        .takeIf { it.matches(Regex("[a-z]{2,3}")) } ?: "pt"
    /** User-chosen catalog region, set by [youTubeMusicSource]; read on every call. */
    @Volatile
    var catalogRegion: () -> String = { "" }
    fun currentGl(): String = YtRegion.resolveGl(catalogRegion(), java.util.Locale.getDefault().country)
}

/** The `c=` (issuing client) query parameter of a googlevideo URL, e.g. IOS_MUSIC, IOS, ANDROID_VR, VISIONOS. */
internal fun googleVideoClient(url: String): String? = url.toHttpUrlOrNull()?.queryParameter("c")

/** [url] with exactly one `range=start-endInclusive` query parameter (any existing one is replaced). */
internal fun googleVideoRangeUrl(url: String, start: Long, endInclusive: Long): String {
    val parsed = url.toHttpUrlOrNull() ?: return url + (if ('?' in url) '&' else '?') + "range=$start-$endInclusive"
    return parsed.newBuilder().removeAllQueryParameters("range").addQueryParameter("range", "$start-$endInclusive").build().toString()
}

/**
 * Clients a video's player response must not come from, because a stream from them already failed with HTTP 403/410
 * (V19 seek fix). [VisionOsClient.player] skips stages whose client is listed; bounded, in memory only.
 */
internal object RejectedStreamClients {
    private val byVideo = object : LinkedHashMap<String, Set<String>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Set<String>>?) = size > 64
    }

    @Synchronized fun reject(videoId: String, client: String?) {
        byVideo[videoId] = byVideo[videoId].orEmpty() + (client ?: "VISIONOS")
    }

    @Synchronized fun rejected(videoId: String): Set<String> = byVideo[videoId].orEmpty()
    @Synchronized fun clear() = byVideo.clear()
}

/** Native InnerTube player client: tries visionOS first (signed-in or anonymous), then ANDROID_VR as fallback. */
internal class VisionOsClient(private val http: OkHttpClient) {
    @Volatile
    private var visitor: String? = null

    private fun post(endpoint: String, body: JsonObject, visitor: String?): JsonObject {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "VISIONOS")
                    put("clientVersion", VERSION)
                    put("clientScreen", "WATCH")
                    put("platform", "MOBILE")
                    put("deviceMake", "Apple")
                    put("deviceModel", "RealityDevice14,1")
                    put("osName", "visionOS")
                    put("osVersion", "25.6.0.23O471")
                    put("hl", currentHl())
                    put("gl", currentGl())
                    put("utcOffsetMinutes", 0)
                    if (visitor != null) put("visitorData", visitor)
                }
            }
            body.forEach { (k, v) -> put(k, v) }
        }
        val gl = currentGl()
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", YtClientIdentity.visionOsUa(gl))
            .header("X-Goog-Api-Format-Version", "2")
            .header("X-YouTube-Client-Name", "101")
            .header("X-YouTube-Client-Version", VERSION)
            .apply { if (visitor != null) header("X-Goog-Visitor-Id", visitor) }
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw IOException("YouTube returned HTTP ${resp.code}${errorDetail(text)}")
            return Json.parseToJsonElement(text).jsonObject
        }
    }

    private fun postIos(videoId: String, visitor: String?): JsonObject {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "IOS")
                    put("clientVersion", IOS_VERSION)
                    put("deviceMake", "Apple")
                    put("deviceModel", "iPhone16,2")
                    put("osName", "iPhone")
                    put("osVersion", "18.3.2.22D82")
                    put("hl", currentHl())
                    put("gl", currentGl())
                    put("utcOffsetMinutes", 0)
                    if (visitor != null) put("visitorData", visitor)
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", IOS_UA)
            .header("X-Goog-Api-Format-Version", "2")
            .header("X-YouTube-Client-Name", "5")
            .header("X-YouTube-Client-Version", IOS_VERSION)
            .apply { if (visitor != null) header("X-Goog-Visitor-Id", visitor) }
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw IOException("YouTube iOS returned HTTP ${resp.code}")
            return Json.parseToJsonElement(text).jsonObject
        }
    }

    private fun postAndroidVr(videoId: String, visitor: String?): JsonObject {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "ANDROID_VR")
                    put("clientVersion", VR_VERSION)
                    put("deviceMake", "Oculus")
                    put("deviceModel", "Quest 3")
                    put("osName", "Android")
                    put("osVersion", "12L")
                    put("androidSdkVersion", 32)
                    put("hl", currentHl())
                    put("gl", currentGl())
                    put("utcOffsetMinutes", 0)
                    if (visitor != null) put("visitorData", visitor)
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", VR_UA)
            .header("X-Goog-Api-Format-Version", "2")
            .header("X-YouTube-Client-Name", "28")
            .header("X-YouTube-Client-Version", VR_VERSION)
            .apply { if (visitor != null) header("X-Goog-Visitor-Id", visitor) }
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw IOException("YouTube VR returned HTTP ${resp.code}")
            return Json.parseToJsonElement(text).jsonObject
        }
    }

    private fun hasDirectStreams(res: JsonObject): Boolean {
        if (res.str("playabilityStatus", "status") != "OK") return false
        val adaptive = res.arr("streamingData", "adaptiveFormats").orEmpty()
        val muxed = res.arr("streamingData", "formats").orEmpty()
        return (adaptive + muxed).any { el ->
            val o = el as? JsonObject ?: return@any false
            !isProtected(o) && o.str("url") != null
        }
    }

    /** Debug-only: logs the exception class and HTTP code (never the message, which may carry a host) of a failed stage. */
    private fun <T> Result<T>.logFailure(stage: String): Result<T> = onFailure { e ->
        debugLog { "player stage=$stage failed ${e.javaClass.simpleName} http=${Regex("HTTP (\\d{3})").find(e.message.orEmpty())?.groupValues?.get(1) ?: "n/a"}" }
    }

    /** Debug-only: stage outcome (skipped/failed/playability + direct streams) and the ip family of its first stream URL. */
    private fun debugStage(stage: String, skipped: Boolean, res: JsonObject?) = debugLog {
        when {
            skipped -> "player stage=$stage skipped(rejected)"
            res == null -> "player stage=$stage failed (exception or non-2xx, see request error)"
            else -> {
                val firstUrl = (res.arr("streamingData", "adaptiveFormats").orEmpty() + res.arr("streamingData", "formats").orEmpty())
                    .firstNotNullOfOrNull { (it as? JsonObject)?.str("url") }
                "player stage=$stage playability=${res.str("playabilityStatus", "status")} directStreams=${hasDirectStreams(res)} urlIp=${firstUrl?.let(::streamUrlIpFamily) ?: "none"}"
            }
        }
    }

    private fun visitor(): String = synchronized(this) {
        visitor ?: (post("visitor_id", JsonObject(emptyMap()), null).str("responseContext", "visitorData")
            ?: throw IOException("No visitor id")).also { visitor = it }
    }

    /**
     * Player response for [videoId], anonymous only: visionOS with visitorData (seek-safe), then ANDROID_VR and iOS.
     * The signed-in IOS_MUSIC and visionOS requests were removed: YouTube answers them with HTTP 400 INVALID_ARGUMENT
     * (verified on device, 2026-12-11), so they only added latency before the anonymous path.
     */
    fun player(videoId: String): JsonObject {
        if (QaFaults.failNativeYoutube()) {
            if (BuildConfig.QA_FAULTS) runCatching { android.util.Log.i("WaveQa", "native_youtube_failure") }
            throw IOException("QA native YouTube failure")
        }
        val body = buildJsonObject {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        val v = runCatching { visitor() }.getOrNull()
        val rejected = RejectedStreamClients.rejected(videoId)

        // Standard seek-safe anonymous visionOS path.
        var res = if ("VISIONOS" in rejected) null else runCatching { post("player", body, v) }.logFailure("visionOS").getOrNull()
        debugStage("visionOS", "VISIONOS" in rejected, res)
        if (res != null && hasDirectStreams(res)) return res

        // Refresh visitor once if bot-checked on anonymous visionOS.
        if (res?.str("playabilityStatus", "status") == "LOGIN_REQUIRED") {
            synchronized(this) { visitor = null }
            val freshV = runCatching { visitor() }.getOrNull()
            val retry = runCatching { post("player", body, freshV) }.logFailure("visionOS-retry").getOrNull()
            debugStage("visionOS-retry", false, retry)
            if (retry != null && hasDirectStreams(retry)) return retry
            if (retry != null) res = retry
        }

        // Native ANDROID_VR / iOS fallbacks.
        val vr = if ("ANDROID_VR" in rejected) null else runCatching { postAndroidVr(videoId, visitor) }.logFailure("ANDROID_VR").getOrNull()
        debugStage("ANDROID_VR", "ANDROID_VR" in rejected, vr)
        if (vr != null && hasDirectStreams(vr)) return vr

        val ios = if ("IOS" in rejected) null else runCatching { postIos(videoId, visitor) }.logFailure("iOS").getOrNull()
        debugStage("iOS", "IOS" in rejected, ios)
        if (ios != null && hasDirectStreams(ios)) return ios
        return res ?: vr ?: ios ?: throw IOException("Unable to load player response for $videoId")
    }

    private companion object {
        const val VERSION = YtClientIdentity.VISIONOS_VERSION
        const val IOS_VERSION = YtClientIdentity.IOS_VERSION
        const val IOS_UA = YtClientIdentity.IOS_UA
        const val VR_VERSION = YtClientIdentity.VR_VERSION
        const val VR_UA = YtClientIdentity.VR_UA
        fun currentHl(): String = YtClientIdentity.currentHl()
        fun currentGl(): String = YtClientIdentity.currentGl()
        /** Status and message of a YouTube error body (never contains request headers or credentials). */
        fun errorDetail(body: String): String = runCatching {
            val err = Json.parseToJsonElement(body).jsonObject["error"] as? JsonObject ?: return@runCatching ""
            val status = err.str("status").orEmpty()
            val message = err.str("message").orEmpty().take(160)
            " $status $message".trimEnd()
        }.getOrDefault("")

        fun debugLog(message: () -> String) {
            if (BuildConfig.DEBUG) android.util.Log.i("WaveAudio", message())
        }
    }
}
