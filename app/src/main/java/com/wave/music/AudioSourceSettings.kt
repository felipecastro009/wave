package com.wave.music

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class PlaybackQualityPreference(val key: String) {
    Automatic("automatic"), High("high"), Lossless("lossless");

    companion object {
        fun fromKey(value: String?): PlaybackQualityPreference =
            entries.firstOrNull { it.key == value } ?: Automatic
    }
}

internal enum class AudioSourceId(val key: String) {
    Downloads("downloads"),
    LocalFiles("local_files"),
    YouTubeMusic("youtube_music"),
    Qobuz("qobuz"),
    MuzoData("muzo_data"),
    Palv("palv");

    companion object {
        fun fromKey(value: String): AudioSourceId? = entries.firstOrNull { it.key == value }
    }
}

/**
 * Whether audio from this source *is* a YouTube Music track playing.
 *
 * A download is the app's own copy of the very track the account holds, so a play from it is a
 * YouTube Music play — the file is how that track sounds, not another recording of it.
 *
 * Answering "YouTube only for the stream" is what kept every listened download out of the account's
 * history while the same track reached it whenever it was not downloaded.
 *
 * The account's rule is [belongsToAccountPlayback], not this: these two sources are the account's
 * own audio, and that is a narrower fact than "the account may be told about this play".
 */
internal val AudioSourceId?.isYoutubeMusicAudio: Boolean
    get() = this == AudioSourceId.YouTubeMusic || this == AudioSourceId.Downloads

/**
 * Whether audio from this source is a file the person put on the device.
 *
 * An imported file is a different piece of audio from the account's track — it was matched by title
 * and artist, not provided by the account — so a play from it is not a play the account can be told
 * about. This is the only exclusion left.
 */
internal val AudioSourceId?.isLocalFileAudio: Boolean
    get() = this == AudioSourceId.LocalFiles

/**
 * Whether a play from this source may be reported to the account's history.
 *
 * The rule is the owner's, and it is about the track, not about the bytes: when the track's origin
 * is YouTube Music — the search, the account, a playlist — the play counts, whichever source
 * delivered the audio. A paid source that served that same track is how it sounded here, not another
 * piece of music; the earlier rule excluded it and then the same play vanished from the account for
 * everyone who had a better source enabled.
 *
 * An unresolved provider is not a local file: `providerForUri` answers null exactly for the https
 * URLs it cannot attribute, and an https stream is never a file imported from the device, so it
 * counts. The policy still requires a `ytm:` track, so a catalogue or podcast row from any source
 * stays out.
 */
internal val AudioSourceId?.belongsToAccountPlayback: Boolean
    get() = !isLocalFileAudio

internal fun ensureQobuzBeforeYouTube(order: List<AudioSourceId>): List<AudioSourceId> {
    val qIdx = order.indexOf(AudioSourceId.Qobuz)
    val yIdx = order.indexOf(AudioSourceId.YouTubeMusic)
    if (qIdx < 0 || yIdx < 0 || qIdx < yIdx) return order
    val updated = order.toMutableList()
    updated.removeAt(qIdx)
    updated.add(yIdx, AudioSourceId.Qobuz)
    return updated
}

/**
 * Qobuz above YouTube Music is a fresh-install default and a one-time migration, never an
 * invariant. Running [ensureQobuzBeforeYouTube] on every load made the arrangement the user
 * chose impossible: putting YouTube Music back above Qobuz was silently reverted, and the
 * reverted order was even written back to prefs. Once the migration has run, the stored order
 * is the only authority.
 */
internal fun resolveStoredOrder(
    storedOrder: List<AudioSourceId>,
    defaults: List<AudioSourceId>,
    alreadyMigrated: Boolean
): List<AudioSourceId> {
    val raw = (storedOrder + defaults).distinct().ifEmpty { defaults }
    return if (alreadyMigrated) raw else ensureQobuzBeforeYouTube(raw)
}

/**
 * Merges a reorder coming from the UI with the sources the UI did not send, keeping the user's
 * arrangement verbatim. Nothing in this path may enforce a policy: a reorder the user made is
 * the answer.
 */
internal fun mergeReorderedSources(
    next: List<AudioSourceId>,
    existing: List<AudioSourceId>
): List<AudioSourceId> = next.distinct() + existing.filterNot { it in next }

internal data class AudioSourceSettings(
    val order: List<AudioSourceId> = listOf(
        AudioSourceId.Downloads,
        AudioSourceId.LocalFiles,
        AudioSourceId.Qobuz,
        AudioSourceId.YouTubeMusic,
        AudioSourceId.MuzoData
    ),
    val enabled: Set<AudioSourceId> = setOf(
        AudioSourceId.Downloads,
        AudioSourceId.LocalFiles,
        AudioSourceId.YouTubeMusic,
        AudioSourceId.Qobuz
    ),
    val quality: PlaybackQualityPreference = PlaybackQualityPreference.Automatic,
    val losslessOnlyOnWifi: Boolean = true,
    /**
     * Hunt a lossless stream even for a track that already has a file here. Off by default: a
     * downloaded track is answered by its file, which is the wait Felipe asked to remove. It is a
     * preference, not a rule, because the opposite case is just as legitimate — a library downloaded
     * in OPUS can still be upgraded to FLAC while there is a network to ask. Decided by the person.
     */
    val discoverLosslessOnDownloads: Boolean = false,
    val allowFallback: Boolean = true,
    val prioritizeFastStart: Boolean = true,
    val showQualityInfo: Boolean = true,
    /** User-supplied lossless addon address; null keeps the shared community default. */
    val qobuzAddonUrl: String? = null
) {
    /** The address the Qobuz source actually talks to. */
    val effectiveQobuzAddonUrl: String get() = qobuzAddonUrl ?: COMMUNITY_QOBUZ_ADDON_URL

    /** True when the user pointed the Qobuz row at their own addon. */
    val usesCustomQobuzAddon: Boolean get() = qobuzAddonUrl != null

    /** Stable identity for the resolver cache; it deliberately excludes account secrets. */
    fun cacheIdentity(): String = buildString {
        append(quality.key).append('|')
        append(order.joinToString(",") { it.key }).append('|')
        append(enabled.map { it.key }.sorted().joinToString(",")).append('|')
        append(losslessOnlyOnWifi).append('|').append(allowFallback).append('|').append(prioritizeFastStart)
        // A downloaded track answers differently depending on this, so a cached file answer must not
        // outlive the switch that produced it.
        append('|').append(discoverLosslessOnDownloads)
        // The addon address changes which catalog answered, so it must invalidate the cache. Only a
        // digest is included: a self-hosted addon can carry its secret in the path (confih `/s/<id>`).
        append('|').append(effectiveQobuzAddonUrl.hashCode())
    }
}

/** Per-device source order and policy, separate from the per-account YouTube Music quality. */
internal class AudioSourceSettingsStore(private val prefs: SharedPreferences) {
    constructor(context: Context, prefsName: String = "audio_sources") :
        this(context.getSharedPreferences(prefsName, 0))

    private val _settings = MutableStateFlow(load())
    val settings = _settings.asStateFlow()

    fun setOrder(order: List<AudioSourceId>) {
        val existing = _settings.value
        val merged = mergeReorderedSources(order, existing.order)
        if (merged == existing.order) return
        update { it.copy(order = merged) }
    }

    fun setEnabled(source: AudioSourceId, enabled: Boolean): Boolean {
        val current = _settings.value
        val next = if (enabled) current.enabled + source else current.enabled - source
        if (next.isEmpty()) return false
        if (next == current.enabled) return true
        update { it.copy(enabled = next) }
        return true
    }

    fun setQuality(quality: PlaybackQualityPreference) = update { it.copy(quality = quality) }
    fun setLosslessOnlyOnWifi(enabled: Boolean) = update { it.copy(losslessOnlyOnWifi = enabled) }
    fun setDiscoverLosslessOnDownloads(enabled: Boolean) =
        update { it.copy(discoverLosslessOnDownloads = enabled) }
    fun setAllowFallback(enabled: Boolean) = update { it.copy(allowFallback = enabled) }
    fun setPrioritizeFastStart(enabled: Boolean) = update { it.copy(prioritizeFastStart = enabled) }
    fun setShowQualityInfo(enabled: Boolean) = update { it.copy(showQualityInfo = enabled) }

    /**
     * Points the Qobuz row at a user-supplied addon. An address that cannot be a public HTTPS addon
     * is refused instead of being stored and silently breaking lossless; passing null, a blank
     * value or the community default clears the override.
     *
     * @return true when the stored settings changed.
     */
    fun setQobuzAddonUrl(raw: String?): Boolean {
        val normalized = normalizeQobuzAddonUrl(raw)
        if (normalized == null && !raw.isNullOrBlank()) return false
        val stored = normalized?.takeUnless { it == COMMUNITY_QOBUZ_ADDON_URL }
        if (stored == _settings.value.qobuzAddonUrl) return false
        update { it.copy(qobuzAddonUrl = stored) }
        return true
    }

    private inline fun update(transform: (AudioSourceSettings) -> AudioSourceSettings) {
        val next = transform(_settings.value)
        if (next == _settings.value) return
        persist(next)
        _settings.value = next
    }

    private fun load(): AudioSourceSettings {
        val defaults = AudioSourceSettings()
        val storedOrder = prefs.getString("order", null)?.split(',')
            ?.mapNotNull(AudioSourceId::fromKey)
            .orEmpty()
        val alreadyMigrated = prefs.getBoolean("qobuz_order_v1", false)
        val order = resolveStoredOrder(storedOrder, defaults.order, alreadyMigrated)
        if (!alreadyMigrated) {
            prefs.edit()
                .putString("order", order.joinToString(",") { it.key })
                .putBoolean("qobuz_order_v1", true)
                .apply()
        }
        val storedEnabled = prefs.getStringSet("enabled", null)
            ?.mapNotNull(AudioSourceId::fromKey)
            ?.toSet()
        val qobuzSeeded = prefs.getBoolean("qobuz_seeded_v1", false)
        val migratedEnabled = if (storedEnabled != null && !qobuzSeeded) {
            (storedEnabled + AudioSourceId.Qobuz).also {
                prefs.edit()
                    .putStringSet("enabled", it.mapTo(HashSet()) { id -> id.key })
                    .putBoolean("qobuz_seeded_v1", true)
                    .apply()
            }
        } else {
            storedEnabled
        }
        val enabled = migratedEnabled?.takeIf { it.isNotEmpty() }
            ?: defaults.enabled.intersect(order.toSet())
        val safeEnabled = enabled.intersect(order.toSet())
        return AudioSourceSettings(
            order = order,
            enabled = safeEnabled.ifEmpty { setOf(AudioSourceId.YouTubeMusic) },
            quality = PlaybackQualityPreference.fromKey(prefs.getString("quality", null)),
            losslessOnlyOnWifi = prefs.getBoolean("lossless_wifi", defaults.losslessOnlyOnWifi),
            discoverLosslessOnDownloads = prefs.getBoolean(
                "lossless_downloads",
                defaults.discoverLosslessOnDownloads
            ),
            allowFallback = prefs.getBoolean("allow_fallback", defaults.allowFallback),
            prioritizeFastStart = prefs.getBoolean("fast_start", defaults.prioritizeFastStart),
            showQualityInfo = prefs.getBoolean("show_quality", defaults.showQualityInfo),
            // A stored address that no longer normalizes (edited prefs, older build) falls back to the
            // community addon instead of leaving the only lossless source permanently dead.
            qobuzAddonUrl = normalizeQobuzAddonUrl(prefs.getString("qobuz_addon_url", null))
                ?.takeUnless { it == COMMUNITY_QOBUZ_ADDON_URL }
        )
    }

    private fun persist(settings: AudioSourceSettings) {
        val editor = prefs.edit()
            .putString("order", settings.order.joinToString(",") { it.key })
            .putStringSet("enabled", settings.enabled.mapTo(HashSet()) { it.key })
            .putBoolean("qobuz_seeded_v1", true)
            .putString("quality", settings.quality.key)
            .putBoolean("lossless_wifi", settings.losslessOnlyOnWifi)
            .putBoolean("lossless_downloads", settings.discoverLosslessOnDownloads)
            .putBoolean("allow_fallback", settings.allowFallback)
            .putBoolean("fast_start", settings.prioritizeFastStart)
            .putBoolean("show_quality", settings.showQualityInfo)
        val addon = settings.qobuzAddonUrl
        if (addon == null) editor.remove("qobuz_addon_url") else editor.putString("qobuz_addon_url", addon)
        editor.apply()
    }
}


/** Enabled sources that can actually contribute audio in the current context. */
internal fun AudioSourceSettings.usableSourceIds(
    registry: AudioSourceRegistry,
    offlineOnly: Boolean,
    downloadsUsable: Boolean,
    localFilesUsable: Boolean,
    youtubeUsable: Boolean,
    muzoConnected: Boolean,
    qobuzUsable: Boolean = true
): List<AudioSourceId> = order.filter { id ->
    val source = registry.source(id) ?: return@filter false
    if (id !in enabled) return@filter false
    if (offlineOnly && source.requiresNetwork) return@filter false
    when (id) {
        AudioSourceId.Downloads -> downloadsUsable
        AudioSourceId.LocalFiles -> localFilesUsable
        AudioSourceId.YouTubeMusic -> youtubeUsable
        AudioSourceId.Qobuz -> qobuzUsable
        AudioSourceId.MuzoData -> muzoConnected
        else -> true
    }
}

/** Count only visible, persisted source switches; used by the compact settings summary. */
internal fun AudioSourceSettings.enabledSourceCount(registry: AudioSourceRegistry): Int =
    registry.orderedVisible().count { it.id in enabled }

/** True when any of the four relevant sound/transition controls is enabled. */
internal fun hasActiveSoundEffects(
    equalizerIsOff: Boolean,
    normalizeLoudness: Boolean,
    crossfadeSeconds: Int,
    skipSilence: Boolean
): Boolean = !equalizerIsOff || normalizeLoudness || crossfadeSeconds > 0 || skipSilence
