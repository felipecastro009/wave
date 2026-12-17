package com.wave.music

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Declarative contract for future authorized addon sources. No remote code is ever executed. */
@Serializable
internal data class AudioAddonManifest(
    val schemaVersion: Int = 1,
    val id: String,
    val name: String,
    val version: String,
    val baseUrl: String,
    val allowedHosts: List<String> = emptyList(),
    val formats: List<String> = emptyList(),
    val capabilities: List<String> = emptyList(),
    val downloadAllowed: Boolean = false,
    val auth: String = "none"
)

internal enum class AddonManifestRejection {
    TooLarge,
    InvalidJson,
    UnsupportedSchema,
    InvalidId,
    InvalidName,
    InvalidVersion,
    InsecureUrl,
    BlockedDestination,
    InvalidHosts,
    UnsupportedFormat,
    UnsupportedCapability,
    UnsupportedAuth
}

internal sealed interface AddonManifestValidation {
    data class Accepted(val manifest: AudioAddonManifest) : AddonManifestValidation
    data class Rejected(val reason: AddonManifestRejection) : AddonManifestValidation
}

internal object AudioAddonManifestValidator {
    const val MAX_BYTES = 64 * 1024
    private const val MAX_HOSTS = 16
    private const val MAX_FORMATS = 10
    private const val MAX_CAPABILITIES = 10
    private val json = Json { ignoreUnknownKeys = true; isLenient = false }
    private val idPattern = Regex("^[a-z0-9][a-z0-9._-]{1,63}$")
    private val hostPattern = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$")
    private val allowedFormats = setOf("flac", "wav", "alac", "aac", "opus", "mp3", "vorbis", "m4a")
    private val allowedCapabilities = setOf("stream", "search", "isrc", "metadata", "download")
    private val allowedAuth = setOf("none", "apiKey", "oauthPkce", "browserSession")

    fun validate(raw: String): AddonManifestValidation {
        if (raw.toByteArray().size > MAX_BYTES) return AddonManifestValidation.Rejected(AddonManifestRejection.TooLarge)
        val manifest = runCatching { json.decodeFromString<AudioAddonManifest>(raw) }.getOrNull()
            ?: return AddonManifestValidation.Rejected(AddonManifestRejection.InvalidJson)
        if (manifest.schemaVersion != 1) return AddonManifestValidation.Rejected(AddonManifestRejection.UnsupportedSchema)
        if (!idPattern.matches(manifest.id)) return AddonManifestValidation.Rejected(AddonManifestRejection.InvalidId)
        if (manifest.name.isBlank() || manifest.name.length > 80) return AddonManifestValidation.Rejected(AddonManifestRejection.InvalidName)
        if (manifest.version.isBlank() || manifest.version.length > 32) return AddonManifestValidation.Rejected(AddonManifestRejection.InvalidVersion)
        val baseUrl = runCatching { manifest.baseUrl.toHttpUrl() }.getOrNull()
            ?: return AddonManifestValidation.Rejected(AddonManifestRejection.InsecureUrl)
        if (!baseUrl.isHttps || baseUrl.query != null || baseUrl.fragment != null) {
            return AddonManifestValidation.Rejected(AddonManifestRejection.InsecureUrl)
        }
        val baseHost = baseUrl.host.lowercase().takeIf(::isPublicHost)
            ?: return AddonManifestValidation.Rejected(AddonManifestRejection.BlockedDestination)
        if (manifest.allowedHosts.size > MAX_HOSTS || manifest.allowedHosts.isEmpty()) {
            return AddonManifestValidation.Rejected(AddonManifestRejection.InvalidHosts)
        }
        val hosts = manifest.allowedHosts.map { it.lowercase() }
        if (hosts.any { !isPublicHost(it) } || baseHost !in hosts) {
            return AddonManifestValidation.Rejected(AddonManifestRejection.InvalidHosts)
        }
        if (manifest.formats.size > MAX_FORMATS || manifest.formats.any { it.lowercase() !in allowedFormats }) {
            return AddonManifestValidation.Rejected(AddonManifestRejection.UnsupportedFormat)
        }
        if (manifest.capabilities.size > MAX_CAPABILITIES || manifest.capabilities.any { it.lowercase() !in allowedCapabilities }) {
            return AddonManifestValidation.Rejected(AddonManifestRejection.UnsupportedCapability)
        }
        if (manifest.auth !in allowedAuth) return AddonManifestValidation.Rejected(AddonManifestRejection.UnsupportedAuth)
        return AddonManifestValidation.Accepted(manifest.copy(
            allowedHosts = hosts,
            formats = manifest.formats.map(String::lowercase),
            capabilities = manifest.capabilities.map(String::lowercase)
        ))
    }

    private fun isPublicHost(raw: String): Boolean {
        val host = raw.lowercase()
        if (!hostPattern.matches(host)) return false
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return false
        val parts = host.split('.')
        if (parts.size == 4 && parts.all { it.toIntOrNull() != null }) {
            val octets = parts.map { it.toInt() }
            if (octets.any { it !in 0..255 }) return false
            if (octets[0] in setOf(0, 10, 127) || (octets[0] == 192 && octets[1] == 168) ||
                (octets[0] == 172 && octets[1] in 16..31) || (octets[0] == 169 && octets[1] == 254)) return false
        }
        return true
    }
}

/**
 * Palv compatibility record. The official documentation (consulted 2026-12-16) describes a
 * personal BitChord addon gateway whose Discord-issued 24-hour token is intended for the
 * BitChord client and whose service enforces official-client checks. Wave does not impersonate
 * BitChord, so no Palv login, credential flow or connected source is exposed until the provider
 * authorizes an independent client explicitly.
 */
internal object PalvProviderContract {
    const val ID = "palv"
    const val DOCS_URL = "https://addon.palv.org/docs"
    const val TERMS_URL = "https://addon.palv.org/terms"
    const val CONSULTED_ON = "2026-12-16"
    const val INDEPENDENT_CLIENT_AUTHORIZED = false
    const val BLOCKER = "Official documentation restricts the gateway to the BitChord client and its token/manifest protocol; no independent client authorization was found."
    val unsupportedReason = "Provider requires official BitChord client authorization; Wave keeps Palv unavailable and does not imitate that client."
}
