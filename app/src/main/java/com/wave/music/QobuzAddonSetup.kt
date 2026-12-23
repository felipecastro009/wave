// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A user-supplied lossless addon is an escape hatch from the shared community instance, so the
 * address has to be validated once, in one place, before it can reach the source graph. Everything
 * here is Android-free on purpose: the settings screen, the probe and the addon client all depend
 * on it, and it stays unit-testable without a device.
 */

/** Same tolerance as the addon client: unknown provider fields must never break a manifest. */
internal val QobuzAddonJson = Json {
    isLenient = true
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

internal const val MAX_QOBUZ_ADDON_URL_CHARS = 512
internal const val MAX_QOBUZ_MANIFEST_CHARS = 256 * 1024
internal const val ADDON_QUALITY_SETTING_KEY = "quality"
internal const val ADDON_DEFAULT_RETRY_AFTER_MS = 15_000L

private const val MIN_RETRY_AFTER_MS = 5_000L
private const val MAX_RETRY_AFTER_MS = 60_000L
private const val MANIFEST_SUFFIX = "manifest.json"

/**
 * A prefix that looks like a URI scheme rather than `host:port`. Bare hosts are the common paste, so
 * `example.com:8443` stays acceptable while `http://`, `ftp://`, `javascript:` and `mailto:` do not.
 */
private val SCHEME_PREFIX = Regex("^[A-Za-z][A-Za-z0-9+.\\-]*:(?!\\d)")

/** Canonical form of the community fallback, so a stored "default" never shadows the real default. */
internal val COMMUNITY_QOBUZ_ADDON_URL: String =
    normalizeQobuzAddonUrl(DEFAULT_QOBUZ_ADDON_URL).orEmpty()

/**
 * Canonical form of a user-supplied addon address: https only, no trailing slash, no `/manifest.json`
 * suffix, no query or fragment. Returns null when the input cannot be a public HTTPS addon.
 */
internal fun normalizeQobuzAddonUrl(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed.length > MAX_QOBUZ_ADDON_URL_CHARS) return null
    val candidate = if (trimmed.contains("://")) {
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        trimmed
    } else {
        // A bare host is the friendliest paste; https is the only scheme this client ever talks to.
        if (SCHEME_PREFIX.containsMatchIn(trimmed)) return null
        "https://$trimmed"
    }
    val parsed = candidate.toHttpUrlOrNull() ?: return null
    if (!parsed.isHttps || parsed.host.isBlank()) return null
    val segments = parsed.encodedPathSegments.filter { it.isNotEmpty() }
    val path = if (segments.lastOrNull()?.equals(MANIFEST_SUFFIX, ignoreCase = true) == true) {
        segments.dropLast(1)
    } else {
        segments
    }
    val built = parsed.newBuilder()
        .query(null)
        .fragment(null)
        .encodedPath("/" + path.joinToString("/"))
        .build()
    return built.toString().removeSuffix("/")
}

/** Endpoint builder shared by the addon client and the connection test. */
internal fun buildAddonEndpoint(
    baseUrl: String,
    segments: List<String>,
    params: Map<String, String>
): String? {
    val trimmed = baseUrl.trim().trimEnd('/').removeSuffix("/$MANIFEST_SUFFIX")
    val base = trimmed.toHttpUrlOrNull() ?: return null
    val builder = base.newBuilder()
    segments.forEach(builder::addPathSegment)
    params.forEach { (key, value) -> builder.addQueryParameter(key, value) }
    return builder.build().toString()
}

/** `Retry-After` is seconds in practice; anything outside a sane window is clamped, not trusted. */
internal fun parseAddonRetryAfterMs(header: String?): Long? {
    val seconds = header?.trim()?.toDoubleOrNull() ?: return null
    return (seconds * 1_000.0).toLong().coerceIn(MIN_RETRY_AFTER_MS, MAX_RETRY_AFTER_MS)
}

internal fun parseQobuzAddonManifest(body: String): QobuzAddonManifest? =
    runCatching { QobuzAddonJson.decodeFromString<QobuzAddonManifest>(body) }.getOrNull()

internal fun QobuzAddonManifest.qualityOptions(): List<String> =
    settings.firstOrNull { it.key == ADDON_QUALITY_SETTING_KEY }
        ?.options.orEmpty()
        .mapNotNull { it.stringValue }

/**
 * An empty JSON object parses into a manifest with every field defaulted, so a successful parse
 * alone proves nothing. A real addon advertises search/stream, quality options, or at least an id.
 */
private fun QobuzAddonManifest.looksLikeQobuzAddon(): Boolean =
    resources.any { it.contains("search", true) || it.contains("stream", true) } ||
        qualityOptions().isNotEmpty() ||
        id.isNotBlank() ||
        name.isNotBlank()

/** Outcome of the "test connection" button. Rate limiting is flow control, never a broken addon. */
internal sealed interface QobuzAddonProbeResult {
    data class Ok(val name: String) : QobuzAddonProbeResult
    object InsecureUrl : QobuzAddonProbeResult
    object InvalidUrl : QobuzAddonProbeResult
    object NotAnAddon : QobuzAddonProbeResult
    object Unreachable : QobuzAddonProbeResult
    data class RateLimited(val retryAfterMs: Long) : QobuzAddonProbeResult
}

/**
 * Read-only check of a candidate addon: one manifest request, no search, no stream, no cache writes.
 * It answers "is this address a Qobuz addon Wave can talk to", which is exactly what the settings
 * screen needs before it replaces a working source with a typo.
 */
internal class QobuzAddonProbe(
    private val http: QobuzAddonHttp = OkHttpQobuzAddonHttp()
) {
    suspend fun probe(rawUrl: String): QobuzAddonProbeResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return QobuzAddonProbeResult.InvalidUrl
        if (trimmed.contains("://") && !trimmed.startsWith("https://", ignoreCase = true)) {
            return QobuzAddonProbeResult.InsecureUrl
        }
        val base = normalizeQobuzAddonUrl(trimmed)
            ?: return QobuzAddonProbeResult.InvalidUrl
        val manifestUrl = buildAddonEndpoint(base, listOf(MANIFEST_SUFFIX), emptyMap())
            ?: return QobuzAddonProbeResult.InvalidUrl
        val response = try {
            http.get(manifestUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            return QobuzAddonProbeResult.Unreachable
        }
        return when {
            response.code == 429 -> QobuzAddonProbeResult.RateLimited(
                parseAddonRetryAfterMs(response.retryAfterHeader) ?: ADDON_DEFAULT_RETRY_AFTER_MS
            )
            response.code in 500..599 -> QobuzAddonProbeResult.Unreachable
            response.code in 200..299 -> interpret(response.body)
            else -> QobuzAddonProbeResult.NotAnAddon
        }
    }

    private fun interpret(body: String): QobuzAddonProbeResult {
        if (body.isBlank()) return QobuzAddonProbeResult.NotAnAddon
        if (body.length > MAX_QOBUZ_MANIFEST_CHARS) return QobuzAddonProbeResult.NotAnAddon
        val manifest = parseQobuzAddonManifest(body) ?: return QobuzAddonProbeResult.NotAnAddon
        if (!manifest.looksLikeQobuzAddon()) return QobuzAddonProbeResult.NotAnAddon
        return QobuzAddonProbeResult.Ok(manifest.name.ifBlank { manifest.id })
    }
}

/**
 * Whether the settings field currently holds something worth saving. A blank field means "go back to
 * the community addon", an unusable address is never saveable, and re-typing the address that is
 * already active must not re-plan playback.
 */
internal fun canSaveQobuzAddon(input: String, current: AudioSourceSettings): Boolean {
    val normalized = normalizeQobuzAddonUrl(input)
    return if (normalized == null) {
        input.isBlank() && current.usesCustomQobuzAddon
    } else {
        normalized != current.effectiveQobuzAddonUrl
    }
}
