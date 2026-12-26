package com.wave.music

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

internal enum class AudioFileFormat(val label: String, val lossless: Boolean) {
    FLAC("FLAC", true),
    // WAV is a container; a .wav name alone does not prove PCM. Losslessness is confirmed
    // by a codec reported as PCM/FLAC/ALAC, not by the container or file extension.
    WAV("WAV", false),
    ALAC("ALAC", true),
    AAC("AAC", false),
    OPUS("OPUS", false),
    MP3("MP3", false),
    VORBIS("VORBIS", false),
    MP4("MP4", false),
    UNKNOWN("AUDIO", false);

    companion object {
        fun fromMimeAndName(mime: String?, displayName: String?): AudioFileFormat {
            val lowerMime = mime.orEmpty().lowercase(Locale.ROOT)
            val extension = displayName.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT)
            return when {
                "flac" in lowerMime || extension == "flac" -> FLAC
                "wav" in lowerMime || "wave" in lowerMime || extension == "wav" -> WAV
                "alac" in lowerMime || extension == "alac" -> ALAC
                "opus" in lowerMime || extension == "opus" -> OPUS
                "vorbis" in lowerMime || "ogg" in lowerMime || extension in setOf("ogg", "oga") -> VORBIS
                "mpeg" in lowerMime || "mp3" in lowerMime || extension == "mp3" -> MP3
                "mp4" in lowerMime || "m4a" in lowerMime || extension in setOf("m4a", "mp4") -> AAC
                else -> UNKNOWN
            }
        }
    }
}

internal data class AudioSourceCapabilities(
    val streaming: Boolean,
    val downloadAllowed: Boolean,
    val formats: Set<AudioFileFormat>,
    val supportsLossless: Boolean,
    val supportsHiRes: Boolean = false,
    val supportsIsrc: Boolean = false,
    val supportsId: Boolean = false,
    val supportsMetadata: Boolean = true,
    val seekable: Boolean = true,
    val authRequired: Boolean = false
)

internal data class AudioSourceRequest(
    val track: Track,
    val qualityPreference: PlaybackQualityPreference,
    val youtubeQuality: AudioQuality,
    val allowNetwork: Boolean,
    val onWifi: Boolean,
    val allowFallback: Boolean,
    val losslessOnlyOnWifi: Boolean,
    val excludeUri: String? = null,
    /** True only for a real track start; prefetch, transport recovery and URL rotation must be false. */
    val allowPaidNetworkCall: Boolean = false,
    /** This paid lookup promotes Muzo over an earlier free source in the user's order. */
    val requiresPaidLosslessPromotion: Boolean = false,
    /** NewPipe is a last-resort YouTube strategy, never used by prefetch or successful native seeks. */
    val allowNewPipeFallback: Boolean = false,
    /** Final recovery attempt: skip the native YouTube ladder and use NewPipe directly. */
    val forceNewPipeFallback: Boolean = false
)

internal enum class AudioStreamOrigin { Native, NewPipe, Provider }

internal data class ResolvedAudioSource(
    val trackId: String,
    val uri: String,
    val provider: AudioSourceId,
    val format: AudioFileFormat? = null,
    val mimeType: String? = null,
    val codec: String? = null,
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val expiresAtMs: Long? = null,
    val isLocal: Boolean = false,
    val downloadAllowed: Boolean = true,
    val seekable: Boolean = true,
    val matchKind: String? = null,
    val recordingId: String? = null,
    val catalogProvider: String = "youtube_music",
    /** Quality preference that produced this selection. */
    val qualityPreference: PlaybackQualityPreference = PlaybackQualityPreference.Automatic,
    /** Why a compressed source was used in Lossless mode; null for a lossless or normal selection. */
    val fallbackReason: AudioResolutionReason? = null,
    /** Internal transport strategy; NewPipe URLs bypass the native YouTube client-specific ladder. */
    val streamOrigin: AudioStreamOrigin = AudioStreamOrigin.Native
)

internal interface AudioSource {
    val id: AudioSourceId
    val capabilities: AudioSourceCapabilities
    val requiresNetwork: Boolean
    val costsCredits: Boolean get() = false
    suspend fun resolve(request: AudioSourceRequest): ResolvedAudioSource?
}

internal class AudioSourceRegistry(private val sources: List<AudioSource>) {
    private val byId = sources.associateBy { it.id }

    fun all(): List<AudioSource> = sources
    fun source(id: AudioSourceId): AudioSource? = byId[id]

    /** Registry order for UI; configured order is applied by the resolver. */
    fun orderedVisible(): List<AudioSource> = sources
}

internal data class AudioSourceResolveContext(
    val settings: AudioSourceSettings,
    val offlineOnly: Boolean,
    val onWifi: Boolean,
    val youtubeQuality: AudioQuality,
    val cacheScope: String,
    /**
     * The track already has a file on this device. Whether that file is the answer is decided by
     * [AudioSourceSettings.discoverLosslessOnDownloads]: off, a downloaded track is played from its
     * file whatever the quality preference says — hunting a lossless stream for something already
     * stored is how a downloaded song ended up waiting on the network to play. Requested by Felipe
     * (2026-12-24), and turned into his switch on the same day.
     */
    val isDownloaded: Boolean = false,
    /**
     * There is a network to ask. Measured on the OPPO in airplane mode: without this, every track
     * switch paid 1.4-3.0 s of network attempts before the answer that was already on the device —
     * the resolver only asked "is the person in offline mode?", never "is there a connection?".
     */
    val networkAvailable: Boolean = true,

    /** Paid sources may only be considered when the caller is resolving real playback. */
    val allowPaidSources: Boolean = false,
    /** Even on real playback, recovery/rotation must not create a new paid network resolution. */
    val allowPaidNetworkCalls: Boolean = false,
    /** Explicit credit-spending consent for paid sources. */
    val allowPaidCredits: Boolean = true,
    /** Separate contextual permission to promote a paid lossless lookup over an earlier free source. */
    val allowPaidLosslessPromotion: Boolean = false,
    val allowNewPipeFallback: Boolean = false,
    val forceNewPipeFallback: Boolean = false,
    /**
     * The caller is not waiting (background prefetch), so a lossless source may take as long as its
     * own timeouts allow. Without this, a slow-but-healthy provider could never warm the next track.
     */
    val allowSlowLossless: Boolean = false,
    /**
     * The start already stalled on the lossless ladder for this track, so this resolution must not
     * hunt for lossless again: it goes straight to the compressed answer.
     */
    val skipLossless: Boolean = false
) {

    /** A network source may only be asked when there is a connection, and offline mode is off. */
    val networkAllowed: Boolean get() = !offlineOnly && networkAvailable
}

internal enum class AudioResolutionReason {
    NoLosslessSource,
    NoCompatibleSource,
    NetworkRestriction,
    Offline,
    /** No connection at all, with offline mode off: the person did not ask for this one. */
    NoConnection,
    CreditsNotAuthorized,
    ProviderError
}

internal data class AudioResolution(
    val source: ResolvedAudioSource?,
    val issue: AudioResolutionReason? = null,
    /** The only reason nothing was found is that a source asked to be left alone for a while. */
    val deferred: Boolean = false,
    /**
     * A lossless attempt ran out of its start budget and the caller got a compressed fallback.
     * This is a decision made under time pressure, not a verdict about the track, so it is cached
     * briefly and retried soon instead of pinning the track to the fallback for the whole TTL.
     */
    val losslessBudgetExpired: Boolean = false
)

internal data class AudioSourceCacheStats(
    val hits: Long,
    val misses: Long,
    val size: Int
)

internal data class AudioSourceCacheLookup(val hit: Boolean, val value: ResolvedAudioSource?)

internal class AudioSourceCache(private val maxEntries: Int = 64) {
    private data class Entry(val value: ResolvedAudioSource?, val expiresAtMs: Long)

    private val entries = object : LinkedHashMap<String, Entry>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > maxEntries
    }
    private var hits = 0L
    private var misses = 0L

    @Synchronized
    fun lookup(key: String, nowMs: Long): AudioSourceCacheLookup {
        val entry = entries[key]
        if (entry == null || entry.expiresAtMs <= nowMs) {
            if (entry != null) entries.remove(key)
            misses++
            QaAudit.cache("audio_resolution", "memory", false)
            return AudioSourceCacheLookup(false, null)
        }
        hits++
        QaAudit.cache("audio_resolution", "memory", true)
        return AudioSourceCacheLookup(true, entry.value)
    }

    @Synchronized
    fun put(key: String, value: ResolvedAudioSource?, expiresAtMs: Long) {
        entries[key] = Entry(value, expiresAtMs)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    /**
     * Drops the cached misses and keeps the answers. A miss is a verdict about one attempt; an
     * explicit retry is a new attempt and must not be answered by the old one.
     */
    @Synchronized
    fun removeMisses() {
        entries.entries.removeAll { it.value.value == null }
    }

    @Synchronized
    fun stats(): AudioSourceCacheStats = AudioSourceCacheStats(hits, misses, entries.size)
}

internal class AudioSourceHealth(private val baseCooldownMs: Long = 30_000L, private val maxCooldownMs: Long = 5 * 60_000L) {
    private data class Failure(val count: Int, val untilMs: Long)
    private val failures = ConcurrentHashMap<AudioSourceId, Failure>()

    fun isAvailable(id: AudioSourceId, nowMs: Long): Boolean =
        (failures[id]?.untilMs ?: 0L) <= nowMs

    fun recordSuccess(id: AudioSourceId) {
        failures.remove(id)
    }

    fun recordFailure(id: AudioSourceId, nowMs: Long, retryAfterMs: Long? = null) {
        val previous = failures[id]
        val count = (previous?.count ?: 0) + 1
        val exponential = (baseCooldownMs shl (count - 1).coerceAtMost(4)).coerceAtMost(maxCooldownMs)
        val delay = maxOf(exponential, retryAfterMs ?: 0L).coerceAtMost(maxCooldownMs)
        failures[id] = Failure(count, nowMs + delay)
    }

    /**
     * Flow control requested by the source itself (a rate limit). Extends the window to the moment
     * it asked for without touching the failure count, so a long queue cannot escalate a source
     * that is merely busy into a multi-minute outage.
     */
    fun defer(id: AudioSourceId, untilMs: Long) {
        val previous = failures[id]
        if (previous != null && previous.untilMs >= untilMs) return
        failures[id] = Failure(previous?.count ?: 0, untilMs)
    }

    fun clear() = failures.clear()
}

internal enum class AudioQualityClass { HiRes, Lossless, High, Standard, Unknown }

internal object AudioQualityVerifier {
    fun classify(source: ResolvedAudioSource): AudioQualityClass {
        val format = source.format
        val lossless = source.codec?.uppercase(Locale.ROOT) in setOf("FLAC", "ALAC", "PCM") ||
            format?.lossless == true
        if (lossless) {
            return if (source.sampleRateHz > 48_000 || source.bitDepth > 16) {
                AudioQualityClass.HiRes
            } else {
                AudioQualityClass.Lossless
            }
        }
        return when {
            source.bitrateKbps >= 160 || format == AudioFileFormat.AAC || format == AudioFileFormat.OPUS -> AudioQualityClass.High
            source.bitrateKbps > 0 || format != null -> AudioQualityClass.Standard
            else -> AudioQualityClass.Unknown
        }
    }

    fun classify(info: AudioStreamInfo): AudioQualityClass {
        val codec = info.codec.uppercase(Locale.ROOT)
        val format = info.format?.uppercase(Locale.ROOT)
        val lossless = codec in setOf("FLAC", "ALAC", "PCM") ||
            format in setOf("FLAC", "ALAC", "PCM")
        if (lossless) {
            return if (info.sampleRateHz > 48_000 || info.bitDepth > 16) {
                AudioQualityClass.HiRes
            } else {
                AudioQualityClass.Lossless
            }
        }
        return when {
            info.bitrateKbps >= 160 || codec in setOf("AAC", "OPUS") -> AudioQualityClass.High
            info.bitrateKbps > 0 || info.codec.isNotBlank() -> AudioQualityClass.Standard
            else -> AudioQualityClass.Unknown
        }
    }

    fun acceptable(source: ResolvedAudioSource, preference: PlaybackQualityPreference, allowFallback: Boolean): Boolean {
        if (preference != PlaybackQualityPreference.Lossless) return true
        return classify(source).let { it == AudioQualityClass.Lossless || it == AudioQualityClass.HiRes } || allowFallback
    }

    fun valid(source: ResolvedAudioSource): Boolean {
        if (source.uri.isBlank() || source.trackId.isBlank()) return false
        return when (source.provider) {
            AudioSourceId.YouTubeMusic -> source.uri.startsWith("https://", ignoreCase = true)
            AudioSourceId.Downloads -> source.uri.startsWith("file://", ignoreCase = true)
            AudioSourceId.LocalFiles -> source.uri.startsWith("content://", ignoreCase = true) ||
                source.uri.startsWith("file://", ignoreCase = true)
            else -> source.uri.startsWith("https://", ignoreCase = true)
        }
    }
}

/**
 * Resolves the effective audio source. It owns ordering, fallback, cache, single-flight and health;
 * UI/playback code only receives a [ResolvedAudioSource].
 */
internal class AudioSourceResolver(
    private val registry: AudioSourceRegistry,
    private val cache: AudioSourceCache = AudioSourceCache(),
    private val health: AudioSourceHealth = AudioSourceHealth(),
    private val now: () -> Long = { System.currentTimeMillis() },
    /**
     * How long the whole lossless ladder may hunt for lossless before the caller is released with
     * compressed audio. One deadline for the ladder, not one per source: two slow providers used to
     * spend the sum of their budgets while the playhead waited.
     */
    private val losslessBudgetMs: Long = LOSSLESS_BUDGET_MS,
    /** Pass 2 has its own ceiling; see [FALLBACK_BUDGET_MS]. */
    private val fallbackBudgetMs: Long = FALLBACK_BUDGET_MS,
    /** Ordinary, non-lossless resolution ceiling; see [COMPRESSED_LADDER_BUDGET_MS]. */
    private val compressedBudgetMs: Long = COMPRESSED_LADDER_BUDGET_MS,
    /**
     * Monotonic clock for the budgets. Wall-clock [now] is for cache TTLs; a budget must not move
     * backwards when the system clock changes.
     */
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    /**
     * Attempts run here, outside the caller's job, so a deadline can be enforced even when a source
     * ignores cancellation.
     */
    private val attemptScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default
    )
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<AudioResolution>>()
    private val rejectedUris = object : LinkedHashMap<String, Long>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 64
    }
    private val failureEntries = object : LinkedHashMap<String, Pair<AudioResolutionReason?, Long>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<AudioResolutionReason?, Long>>?) = size > 64
    }

    suspend fun resolve(
        track: Track,
        context: AudioSourceResolveContext,
        excludeUri: String? = null,
        prefetched: ResolvedAudioSource? = null
    ): ResolvedAudioSource? = resolveDetailed(track, context, excludeUri, prefetched).source

    internal suspend fun resolveDetailed(
        track: Track,
        context: AudioSourceResolveContext,
        excludeUri: String? = null,
        prefetched: ResolvedAudioSource? = null
    ): AudioResolution {
        val nowMs = now()
        val key = cacheKey(track, context)
        // A prefetched candidate must be re-evaluated against the current ordered/lossless policy.
        // Do not let an unrelated cached negative or compressed result hide it.
        if (excludeUri == null && prefetched == null) {
            val cached = cache.lookup(key, nowMs)
            if (cached.hit) {
                val value = cached.value
                if (value != null && !isUriRejected(value.uri, nowMs)) {
                    if (value.expiresAtMs == null || value.expiresAtMs > nowMs) return AudioResolution(value, null)
                } else if (value == null) {
                    val reason = synchronized(failureEntries) {
                        failureEntries[key]?.takeIf { it.second > nowMs }?.first
                    }
                    return AudioResolution(null, reason ?: AudioResolutionReason.NoCompatibleSource)
                }
            }
        }
        val flightKey = if (excludeUri == null) key else "$key|e:${excludeUri.hashCode()}"
        val existing = inFlight[flightKey]
        if (existing != null) {
            QaAudit.shared("audio_resolution")
            return existing.await()
        }
        val deferred = CompletableDeferred<AudioResolution>()
        val previous = inFlight.putIfAbsent(flightKey, deferred)
        if (previous != null) {
            QaAudit.shared("audio_resolution")
            return previous.await()
        }
        QaAudit.logical("audio_resolution")
        return try {
            val resolution = resolveUncached(track, context, excludeUri, prefetched)
            val result = resolution.source
            val fullTtl = when {
                result == null -> nowMs + NEGATIVE_TTL_MS
                result.isLocal -> nowMs + LOCAL_TTL_MS
                else -> {
                    val byMedia = result.expiresAtMs?.let { expiry ->
                        val withMargin = expiry - 30_000L
                        if (withMargin > nowMs) withMargin else expiry
                    } ?: (nowMs + REMOTE_TTL_MS)
                    minOf(nowMs + REMOTE_TTL_MS, byMedia)
                }
            }
            // A compressed fallback chosen because the lossless ladder ran out of time is a decision
            // under pressure, not a verdict: keep it only briefly so a later play retries lossless.
            val expiresAt = if (resolution.losslessBudgetExpired) {
                minOf(fullTtl, nowMs + LOSSY_BUDGET_TTL_MS)
            } else {
                fullTtl
            }
            // Recovery/prefetched probes must not poison the normal resolution cache with a
            // negative result; they only publish a positive replacement when one is found.
            // A deferral is not an answer about this track either: caching it would hold the track
            // on the fallback after the source's window reopened.
            val cacheNegative = excludeUri == null && prefetched == null && !resolution.deferred
            if (result != null || cacheNegative) {
                cache.put(key, result, expiresAt)
            }
            if (result == null && cacheNegative) {
                synchronized(failureEntries) { failureEntries[key] = resolution.issue to expiresAt }
            } else if (result != null) {
                synchronized(failureEntries) { failureEntries.remove(key) }
            }
            deferred.complete(resolution)
            resolution
        } catch (e: Throwable) {
            deferred.completeExceptionally(e)
            throw e
        } finally {
            inFlight.remove(flightKey, deferred)
        }
    }

    fun invalidate() {
        cache.clear()
        health.clear()
        synchronized(failureEntries) { failureEntries.clear() }
        synchronized(rejectedUris) { rejectedUris.clear() }
    }

    /**
     * Forgets what a failed start left behind: the cached misses, the reason remembered for them and
     * every source cooldown. The positive answers stay — they are not what failed.
     *
     * A person pressing "Tentar novamente" is asking for a new attempt, and until this existed the
     * old verdicts answered for it: a cached miss covers the next 60 s, and a source resting from a
     * failure is skipped for 30 s rising to 5 min. The button looked broken because it was: measured
     * on the OPPO (2026-12-25), every track without a file failed with "Indisponível" while
     * YouTube Music was connected, and no retry could reach it.
     */
    fun forgetFailures() {
        cache.removeMisses()
        health.clear()
        synchronized(failureEntries) { failureEntries.clear() }
    }

    /**
     * Records that a source handed out a stream that the player then lost mid-track.
     *
     * Until this existed the health map only ever heard about resolution attempts, so a source
     * whose streams die during playback stayed "healthy" forever: the recovery ladder kept asking
     * it for a fresh URL, spent the whole budget on it, and ended the track in Failed while
     * YouTube Music was available the entire time. The window is the ordinary per-source cooldown
     * (30 s rising to 5 min), so a single bad URL costs a short absence, not a verdict, and the
     * next successful answer from that source clears it.
     */
    internal fun recordPlaybackFailure(sourceId: AudioSourceId) {
        health.recordFailure(sourceId, now())
    }

    /**
     * Remember a media URL rejected by playback so normal cache/prefetch reuse cannot hand it
     * back. A positive recovery result replaces the old cached resolution for its normal key.
     */
    fun rejectUri(uri: String, nowMs: Long = now()) {
        if (uri.isBlank()) return
        synchronized(rejectedUris) {
            rejectedUris[uri] = nowMs + REJECTED_URI_TTL_MS
        }
    }

    fun cacheStats(): AudioSourceCacheStats = cache.stats()

    private suspend fun resolveUncached(
        track: Track,
        context: AudioSourceResolveContext,
        excludeUri: String?,
        prefetched: ResolvedAudioSource?
    ): AudioResolution {
        // One origin for the whole resolution: the arms run concurrently, so each one's completion
        // only says something when measured against the same zero.
        val ladderOriginMs = monotonicMs()
        val settings = context.settings
        var order = settings.order.filter { it in settings.enabled && registry.source(it) != null }
        if (order.isEmpty()) {
            order = registry.all().filter { it.id in settings.enabled }.map { it.id }
        }
        // A downloaded track is answered by its file unless the person asked for lossless discovery
        // on downloads. Off, the resolution stops being a hunt: local sources first, and a
        // compressed ladder (see losslessMode below). Before this, local sources only went first in
        // Automatic with fast start, so someone in Lossless waited for a network hunt before
        // playing the file they already had.
        // A file only answers if a source that can serve it is actually enabled. With Downloads off
        // and only YouTube on, the flag used to stay true by the mere existence of the file: that
        // switched the lossless ladder off and let the network answer with Opus in strict Lossless.
        val fileAnswers = context.isDownloaded && !settings.discoverLosslessOnDownloads &&
            order.any { registry.source(it)?.requiresNetwork == false }
        if (fileAnswers) {
            order = order.sortedBy { id -> if (registry.source(id)?.requiresNetwork == true) 1 else 0 }
        } else if (settings.quality == PlaybackQualityPreference.Automatic && settings.prioritizeFastStart) {
            // Fast start only moves non-network sources ahead; the configured order among
            // network sources (including paid Muzo and free YouTube Music) is preserved.
            order = order.sortedBy { id -> if (registry.source(id)?.requiresNetwork == true) 1 else 0 }
        }
        val allowLosslessStream = !(settings.losslessOnlyOnWifi && !context.onWifi)
        val stats = ResolutionStats()
        val validatedSeed = prefetched?.takeIf {
            validSeed(it, track, context, settings, order, excludeUri, allowLosslessStream, now())
        }
        // A file that answers ends the question: the quality preference asked for lossless, but the
        // person also said a download is enough, and the two are only in conflict until the file is
        // chosen. With discovery on, Lossless runs its ladder as it does for any other track.
        val losslessMode = settings.quality == PlaybackQualityPreference.Lossless &&
            !context.skipLossless && !fileAnswers
        // A start that already stalled is re-resolved without hunting lossless. That bypass is
        // itself the reason the answer may be compressed — the source that was asked first failed
        // to produce audio — so the returned source must carry it (ProviderError: "a source failed
        // or returned an access error"). Without it the Audio Info dialog showed "Quality:
        // Lossless · Codec: OPUS · Reason: —" on exactly the path that exists because something
        // went wrong.
        val bypassedLossless = context.skipLossless &&
            settings.quality == PlaybackQualityPreference.Lossless
        // Only a compressed answer needs the bypass explained: a source that still hands back
        // lossless made the bypass cost nothing, and blaming it for a failure would be a lie.
        fun bypassReason(candidate: ResolvedAudioSource): AudioResolutionReason? = when {
            !bypassedLossless -> null
            AudioQualityVerifier.classify(candidate).let {
                it == AudioQualityClass.Lossless || it == AudioQualityClass.HiRes
            } -> null
            else -> AudioResolutionReason.ProviderError
        }
        if (!losslessMode) {
            // The compressed ladder is bounded as well: no resolution path may run without a limit.
            // The ceiling is generous because ordinary resolution is the fast path; it exists so a
            // degraded provider fails into a surfaced error instead of holding the playhead forever.
            // Per source, not for the ladder: one hanging provider must not starve the provider
            // after it, and the compressed path is the one that has to produce audio.
            for (id in order) {
                val source = registry.source(id) ?: continue
                if (!networkEligible(source, context)) {
                    if (source.requiresNetwork && !context.networkAllowed) stats.offlineBlocked = true
                    continue
                }
                if (!paidAllowed(source, context)) {
                    stats.creditsBlocked = true
                    continue
                }
                val seed = validatedSeed?.takeIf { it.provider == id }
                if (seed != null && validResult(seed, source, track, excludeUri, now())) {
                    health.recordSuccess(id)
                    return AudioResolution(
                        seed.copy(qualityPreference = settings.quality, fallbackReason = bypassReason(seed)),
                        null
                    )
                }
                if (!health.isAvailable(id, now())) {
                    stats.reportRestingSource(source)
                    continue
                }
                val budgetMs = if (source.requiresNetwork && !context.allowSlowLossless) compressedBudgetMs else null
                val result = attemptWithinBudget(budgetMs) {
                    attempt(
                        source,
                        request(track, context, settings.quality, excludeUri, settings.allowFallback, false),
                        track,
                        excludeUri,
                        stats
                    )
                }.value
                if (result != null) {
                    return AudioResolution(
                        result.copy(qualityPreference = settings.quality, fallbackReason = bypassReason(result)),
                        null
                    )
                }
            }
            return noSource(stats, context, losslessMode = false)
        }

        // Lossless, pass 1: only confirmed lossless results, in the user's manual order. Sources
        // that cannot produce lossless (currently YouTube Music) are skipped without a network
        // call; compressed results are kept only as candidates for pass 2.
        val compressed = LinkedHashMap<AudioSourceId, ResolvedAudioSource>()
        val attempted = HashSet<AudioSourceId>()
        // One deadline for the whole ladder. It is decided once, before the first attempt, so a
        // provider that answers slowly cannot buy a second provider its own full budget.
        val ladderDeadlineMs = if (context.allowSlowLossless) null else monotonicMs() + losslessBudgetMs
        // Set when a network source could not prove lossless inside its start budget. The fallback
        // is still returned, but it is a decision made under time pressure, not a verdict.
        var losslessBudgetExpired = false
        fun fallback(candidate: ResolvedAudioSource) = AudioResolution(
            candidate.copy(
                qualityPreference = PlaybackQualityPreference.Lossless,
                fallbackReason = fallbackReason(stats, context)
            ),
            null,
            losslessBudgetExpired = losslessBudgetExpired
        )
        // The compressed answer runs alongside the lossless hunt instead of after it fails: a slow
        // addon used to make the user pay both waits in series. If lossless wins inside the budget,
        // the arm is abandoned; if the budget expires, the arm's answer is already in hand.
        //
        // It is launched lazily, when the ladder first reaches a source that needs the network, and
        // not before the loop. Launching it up front meant every order with a local source ahead
        // skipped it entirely, and then every expired budget paid the whole YouTube round trip on
        // top of the ceiling (measured: 0.7-3s on the device). By the time a network source is
        // reached, the local ones have already answered in milliseconds, so the request can no
        // longer be wasted on an answer nobody wants.
        var speculativeArm: SpeculativeArm? = null
        fun maybeArm() {
            if (speculativeArm != null || !settings.allowFallback) return
            // A compressed answer already in hand makes the arm pure waste: pass 2 would return
            // that one without even looking at this source.
            if (compressed.isNotEmpty()) return
            val id = speculativeCompressedSource(order, context, prefetched, validatedSeed) ?: return
            speculativeArm = launchSpeculativeArm(
                ladderOriginMs,
                registry.source(id)!!,
                request(
                    track, context, PlaybackQualityPreference.Lossless, excludeUri,
                    allowFallback = true, requiresPaidLosslessPromotion = false
                )
            )
        }
        var armConsumed = false
        try {
            for ((index, id) in order.withIndex()) {
                val source = registry.source(id) ?: continue
                if (!networkEligible(source, context)) {
                    if (source.requiresNetwork && !context.networkAllowed) stats.offlineBlocked = true
                    continue
                }
                if (!paidAllowed(source, context)) {
                    if (source.costsCredits) stats.creditsBlocked = true
                    continue
                }
                val seed = validatedSeed?.takeIf { it.provider == id }
                if (source.requiresNetwork && !allowLosslessStream) {
                    stats.networkRestricted = true
                    if (seed != null && !isLossless(seed) && settings.allowFallback) compressed[id] = seed
                    continue
                }
                // Sources that cannot produce lossless are skipped in pass 1. Downloads declares
                // support because a real downloaded FLAC is playable, and mixed sources declare
                // it as well; their actual result is still confirmed by AudioQualityVerifier.
                if (!source.capabilities.supportsLossless) {
                    if (seed != null && !isLossless(seed)) compressed[id] = seed
                    continue
                }
                val promotionRequired = paidLosslessPromotionRequired(order, index, context)
                if (source.costsCredits && promotionRequired && !context.allowPaidLosslessPromotion) {
                    stats.creditsBlocked = true
                    continue
                }
                if (seed != null) {
                    attempted += id
                    if (isLossless(seed)) {
                        health.recordSuccess(id)
                        return AudioResolution(
                            seed.copy(qualityPreference = PlaybackQualityPreference.Lossless, fallbackReason = null),
                            null
                        )
                    }
                    compressed[id] = seed
                    continue
                }
                if (!health.isAvailable(id, now())) {
                    stats.reportRestingSource(source)
                    continue
                }
                attempted += id
                if (source.requiresNetwork) maybeArm()
                // Local files are never budgeted: their answer is local and cannot be made faster by
                // giving up on it.
                val remainingMs = if (source.requiresNetwork) {
                    ladderDeadlineMs?.minus(monotonicMs())?.coerceAtLeast(0L)
                } else null
                if (remainingMs != null && remainingMs <= 0L) {
                    // The ladder's deadline is gone: release the caller instead of starting another hunt.
                    losslessBudgetExpired = true
                    continue
                }
                val bounded = attemptWithinBudget(remainingMs) {
                    attempt(
                        source,
                        request(
                            track, context, PlaybackQualityPreference.Lossless, excludeUri,
                            settings.allowFallback, promotionRequired
                        ),
                        track,
                        excludeUri,
                        stats
                    )
                }
                if (bounded.timedOut) {
                    // Release the caller now: pass 2 falls back to a compressed source. A rate-limit
                    // deferral is not a spend of this budget, so it is not marked here.
                    debugLog {
                        "ladder source=${id.key} timedOut=true doneAtMs=${monotonicMs() - ladderOriginMs}"
                    }
                    losslessBudgetExpired = true
                    continue
                }
                val result = bounded.value
                debugLog {
                    "ladder source=${id.key} doneAtMs=${monotonicMs() - ladderOriginMs} " +
                        "timedOut=${bounded.timedOut} lossless=${result?.let(::isLossless)}"
                }
                if (result == null) continue
                if (isLossless(result)) {
                    debugLog { "ladder won provider=${id.key} lossless=true totalMs=${monotonicMs() - ladderOriginMs}" }
                    return AudioResolution(
                        result.copy(qualityPreference = PlaybackQualityPreference.Lossless, fallbackReason = null),
                        null
                    )
                }
                compressed[id] = result
            }

            if (!settings.allowFallback) {
                return noSource(stats, context, losslessMode = true, losslessBudgetExpired = losslessBudgetExpired)
            }

            // Lossless, pass 2: walk the same manual order and use the first valid compressed
            // candidate. Never create a fresh paid lookup just to fill a compressed fallback.
            // This pass has its own deadline: YouTube Music is skipped by pass 1, so an unbudgeted
            // pass 2 was exactly the path that froze the player for over a minute (search, up to three
            // stream candidates and the catalog probe, each with its own 10s timeout).
            // Out of time in pass 1 with an answer already in hand: hand it back instead of adding work.
            val candidatesOnly = losslessBudgetExpired && compressed.isNotEmpty()
            for ((index, id) in order.withIndex()) {
                val source = registry.source(id) ?: continue
                if (!networkEligible(source, context)) {
                    if (source.requiresNetwork && !context.networkAllowed) stats.offlineBlocked = true
                    continue
                }
                if (source.costsCredits && (!context.allowPaidSources || !context.allowPaidCredits)) {
                    stats.creditsBlocked = true
                    continue
                }
                val candidate = compressed[id]
                if (candidate != null) {
                    if (!validResult(candidate, source, track, excludeUri, now())) {
                        compressed.remove(id)
                        continue
                    }
                    if (source.costsCredits && paidLosslessPromotionRequired(order, index, context) &&
                        !context.allowPaidLosslessPromotion
                    ) {
                        stats.creditsBlocked = true
                        continue
                    }
                    return fallback(candidate)
                }
                if (id in attempted) continue
                // A paid source that was not consulted in pass 1 must not be charged again merely
                // to obtain a compressed fallback in Lossless mode.
                if (source.costsCredits) continue
                // The ladder ran out of time and a compressed answer is already in hand: return it
                // rather than spending the user's wait on one more resolution.
                if (candidatesOnly) continue
                if (!health.isAvailable(id, now())) {
                    stats.reportRestingSource(source)
                    continue
                }
                attempted += id
                val budgetMs = if (source.requiresNetwork && !context.allowSlowLossless) fallbackBudgetMs else null
                // The speculative arm is this exact resolve, already running: consume it instead of
                // firing a second, identical request.
                val result = if (speculativeArm != null && speculativeArm.sourceId == id && !armConsumed) {
                    armConsumed = true
                    consumeSpeculativeArm(speculativeArm, source, track, excludeUri, stats)
                } else {
                    attemptWithinBudget(budgetMs) {
                        attempt(
                            source,
                            request(
                                track, context, PlaybackQualityPreference.Lossless, excludeUri,
                                allowFallback = true, requiresPaidLosslessPromotion = false
                            ),
                            track,
                            excludeUri,
                            stats
                        )
                    }.value
                }
                if (result == null) {
                    debugLog { "fallback source=${id.key} none totalMs=${monotonicMs() - ladderOriginMs}" }
                    continue
                }
                debugLog {
                    "fallback source=${id.key} lossless=${isLossless(result)} " +
                        "totalMs=${monotonicMs() - ladderOriginMs}"
                }
                if (isLossless(result)) {
                    return AudioResolution(
                        result.copy(qualityPreference = PlaybackQualityPreference.Lossless, fallbackReason = null),
                        null
                    )
                }
                return fallback(result)
            }
            return noSource(stats, context, losslessMode = true, losslessBudgetExpired = losslessBudgetExpired)
        } finally {
            // Whatever answered, a speculative arm that was not consumed has no owner: stop it.
            speculativeArm?.deferred?.cancel()
        }
    }

    private data class ResolutionStats(
        var providerError: Boolean = false,
        var creditsBlocked: Boolean = false,
        var networkRestricted: Boolean = false,
        var offlineBlocked: Boolean = false,
        var deferred: Boolean = false
    ) {
        /**
         * A source skipped because it is resting from a failure is evidence about the failures, not
         * silence. Without this the ladder reached "nothing answered" with every county empty and
         * reported `NoLosslessSource` — measured on the OPPO (2026-12-25): YouTube Music connected,
         * the whole YouTube source resting, and the dialog telling Felipe that no lossless version
         * existed.
         */
        fun reportRestingSource(source: AudioSource) {
            if (source.requiresNetwork) providerError = true
        }
    }

    /** A compressed resolve started alongside the lossless hunt. */
    private class SpeculativeArm(
        val sourceId: AudioSourceId,
        val deferred: kotlinx.coroutines.Deferred<ArmOutcome>,
        val deadlineMs: Long
    )

    private class ArmOutcome(val value: ResolvedAudioSource?, val error: Exception?)

    /**
     * The source pass 2 would go to when the lossless hunt fails. Only a free, compressed-only
     * source is suitable: a lossless source is exactly what pass 1 is already asking (asking it
     * twice would be double work), and a paid source must never be spent on a guess.
     */
    private fun speculativeCompressedSource(
        order: List<AudioSourceId>,
        context: AudioSourceResolveContext,
        prefetched: ResolvedAudioSource?,
        seed: ResolvedAudioSource?
    ): AudioSourceId? {
        // Background prefetch is not holding the playhead and must not add speculative traffic.
        if (context.allowSlowLossless) {
            debugLog { "arm skipped reason=prefetch" }
            return null
        }
        val index = order.indexOfFirst { id ->
            val source = registry.source(id) ?: return@indexOfFirst false
            source.requiresNetwork &&
                !source.costsCredits &&
                networkEligible(source, context) &&
                !source.capabilities.supportsLossless &&
                prefetched?.provider != id &&
                seed?.provider != id &&
                health.isAvailable(id, now())
        }
        if (index < 0) {
            debugLog { "arm skipped reason=no-eligible-source" }
            return null
        }
        debugLog { "arm candidate source=${order[index].key}" }
        return order[index]
    }

    private fun launchSpeculativeArm(
        originMs: Long,
        source: AudioSource,
        request: AudioSourceRequest
    ): SpeculativeArm {
        val deadlineMs = monotonicMs() + fallbackBudgetMs
        debugLog { "arm launch source=${source.id.key} atMs=${monotonicMs() - originMs}" }
        val deferred = attemptScope.async {
            val armStartedMs = monotonicMs()
            try {
                val value = source.resolve(request)
                debugLog {
                    "arm source=${source.id.key} doneAtMs=${monotonicMs() - originMs} " +
                        "tookMs=${monotonicMs() - armStartedMs} ok=${value != null}"
                }
                ArmOutcome(value, null)
            } catch (e: CancellationException) {
                // An abandoned arm is the normal outcome when lossless wins; without this line it
                // looks identical to an arm that never ran.
                debugLog {
                    "arm cancelled source=${source.id.key} atMs=${monotonicMs() - originMs} " +
                        "tookMs=${monotonicMs() - armStartedMs}"
                }
                throw e
            } catch (e: Exception) {
                debugLog {
                    "arm failed source=${source.id.key} atMs=${monotonicMs() - originMs} " +
                        "err=${e.javaClass.simpleName}"
                }
                // No health or stats here: an abandoned arm is not evidence about the source, and
                // abandoning it must never count as a failure or as a deferral.
                ArmOutcome(null, e)
            }
        }
        return SpeculativeArm(source.id, deferred, deadlineMs)
    }

    /**
     * Takes the speculative arm's answer when the caller still wants it. Never joins an abandoned
     * arm: the caller gets the answer or the arm is left behind and cancelled.
     */
    private suspend fun consumeSpeculativeArm(
        arm: SpeculativeArm,
        source: AudioSource,
        track: Track,
        excludeUri: String?,
        stats: ResolutionStats
    ): ResolvedAudioSource? {
        val remainingMs = (arm.deadlineMs - monotonicMs()).coerceAtLeast(1L)
        val outcome = try {
            withTimeoutOrNull(remainingMs) { arm.deferred.await() }
        } catch (e: CancellationException) {
            arm.deferred.cancel()
            throw e
        }
        if (outcome == null) {
            arm.deferred.cancel()
            return null
        }
        outcome.error?.let { error ->
            // The answer arrived while the caller still wanted it, so it is evidence now: honour a
            // rate limit and count a real failure.
            recordAttemptFailure(source, error, stats)
            return null
        }
        val value = outcome.value ?: return null
        if (!validResult(value, source, track, excludeUri, now())) return null
        health.recordSuccess(source.id)
        return value
    }

    /**
     * One place decides what a failure means: flow control (a rate limit) rests the source for the
     * window it asked for and is never cached as a verdict; anything else is a provider failure.
     */
    private fun recordAttemptFailure(source: AudioSource, e: Exception, stats: ResolutionStats) {
        val nowMs = now()
        val retryAfter = (e as? SyncHttpException)?.retryAfterMs
            ?: (e as? MuzoApiException)?.retryAfterMs
            ?: (e as? QobuzAddonTransientException)?.retryAfterMs
        if (isFlowControl(e)) {
            health.defer(source.id, nowMs + (retryAfter ?: RATE_LIMIT_DEFER_MS))
            stats.deferred = true
            return
        }
        health.recordFailure(source.id, nowMs, retryAfter)
        when (e) {
            is MuzoApiException -> when (e.reason) {
                MuzoFailureReason.ConsentRequired,
                MuzoFailureReason.InvalidKey,
                MuzoFailureReason.PlanRequired,
                MuzoFailureReason.QuotaExhausted -> stats.creditsBlocked = true
                else -> stats.providerError = true
            }
            else -> stats.providerError = true
        }
    }

    private fun networkEligible(source: AudioSource, context: AudioSourceResolveContext): Boolean =
        !(source.requiresNetwork && !context.networkAllowed)

    private fun paidAllowed(source: AudioSource, context: AudioSourceResolveContext): Boolean =
        !source.costsCredits || (context.allowPaidSources && context.allowPaidCredits)

    /**
     * A paid lossless lookup later in the order can spend credits even while an earlier free
     * source could provide a compressed fallback. That promotion needs the contextual consent.
     */
    private fun paidLosslessPromotionRequired(
        order: List<AudioSourceId>,
        index: Int,
        context: AudioSourceResolveContext
    ): Boolean {
        if (!context.settings.allowFallback) return false
        return order.take(index).any { earlierId ->
            val earlier = registry.source(earlierId) ?: return@any false
            !earlier.costsCredits && networkEligible(earlier, context)
        }
    }

    private fun request(
        track: Track,
        context: AudioSourceResolveContext,
        quality: PlaybackQualityPreference,
        excludeUri: String?,
        allowFallback: Boolean,
        requiresPaidLosslessPromotion: Boolean
    ) = AudioSourceRequest(
        track = track,
        qualityPreference = quality,
        youtubeQuality = context.youtubeQuality,
        allowNetwork = context.networkAllowed,
        onWifi = context.onWifi,
        allowFallback = allowFallback,
        losslessOnlyOnWifi = context.settings.losslessOnlyOnWifi,
        excludeUri = excludeUri,
        allowPaidNetworkCall = context.allowPaidNetworkCalls,
        requiresPaidLosslessPromotion = requiresPaidLosslessPromotion,
        allowNewPipeFallback = context.allowNewPipeFallback,
        forceNewPipeFallback = context.forceNewPipeFallback
    )

    private suspend fun attempt(
        source: AudioSource,
        request: AudioSourceRequest,
        track: Track,
        excludeUri: String?,
        stats: ResolutionStats
    ): ResolvedAudioSource? {
        val result = try {
            source.resolve(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A rate limit is flow control, not a failure; [recordAttemptFailure] owns that rule.
            recordAttemptFailure(source, e, stats)
            return null
        } ?: return null
        if (!validResult(result, source, track, excludeUri, now())) return null
        health.recordSuccess(source.id)
        return result
    }

    /** A rate limit from a source, in either the community addon or the paid catalogue. */
    private fun isFlowControl(e: Throwable): Boolean =
        e is QobuzAddonRateLimitedException ||
            (e is MuzoApiException && e.reason == MuzoFailureReason.RateLimited)

    private data class BoundedAttempt(val value: ResolvedAudioSource?, val timedOut: Boolean)
    private data class Probe(val value: ResolvedAudioSource?)

    /**
     * Runs one attempt under a start budget. A budget only bounds how long the caller waits for an
     * answer; the source keeps its own timeouts, so a slow answer is abandoned, not failed.
     *
     * The attempt is detached from the caller's job on purpose. `withTimeoutOrNull { block() }`
     * returns only after the block has *unwound*, and coroutine cancellation is cooperative: a
     * blocking socket read ignores it, so the "2 second budget" measured 5.6s, 9s and, on one
     * occasion, more than 100 seconds. Here the caller returns at the deadline and the abandoned
     * attempt is cancelled in the background.
     */
    private suspend fun attemptWithinBudget(
        budgetMs: Long?,
        block: suspend () -> ResolvedAudioSource?
    ): BoundedAttempt {
        if (budgetMs == null) return BoundedAttempt(block(), timedOut = false)
        val attempt = attemptScope.async { Probe(block()) }
        val probe = try {
            // Wrapped in [Probe] so "the source produced nothing" stays distinct from "we stopped waiting".
            withTimeoutOrNull(budgetMs.coerceAtLeast(1L)) { attempt.await() }
        } catch (e: CancellationException) {
            attempt.cancel()
            throw e
        }
        if (probe == null) {
            attempt.cancel()
            return BoundedAttempt(null, timedOut = true)
        }
        return BoundedAttempt(probe.value, timedOut = false)
    }

    private fun validResult(
        result: ResolvedAudioSource,
        source: AudioSource,
        track: Track,
        excludeUri: String?,
        nowMs: Long
    ): Boolean {
        if (result.trackId != track.id || result.provider != source.id) return false
        if (result.uri.isBlank() || result.uri == excludeUri || isUriRejected(result.uri, nowMs)) return false
        if (result.expiresAtMs != null && result.expiresAtMs <= nowMs) return false
        return AudioQualityVerifier.valid(result)
    }

    private fun validSeed(
        seed: ResolvedAudioSource,
        track: Track,
        context: AudioSourceResolveContext,
        settings: AudioSourceSettings,
        order: List<AudioSourceId>,
        excludeUri: String?,
        allowLosslessStream: Boolean,
        nowMs: Long
    ): Boolean {
        if (seed.trackId != track.id) return false
        val source = registry.source(seed.provider) ?: return false
        if (seed.provider !in settings.enabled || seed.provider !in order) return false
        if (seed.uri == excludeUri || isUriRejected(seed.uri, nowMs)) return false
        if (seed.expiresAtMs != null && seed.expiresAtMs <= nowMs) return false
        if (!AudioQualityVerifier.valid(seed)) return false
        if (!networkEligible(source, context)) return false
        if (!paidAllowed(source, context)) return false
        if (settings.quality == PlaybackQualityPreference.Lossless) {
            val lossless = isLossless(seed)
            if (!lossless && !settings.allowFallback) return false
            if (lossless && source.requiresNetwork && !allowLosslessStream) return false
        }
        return true
    }

    private fun isLossless(source: ResolvedAudioSource): Boolean =
        AudioQualityVerifier.classify(source).let {
            it == AudioQualityClass.Lossless || it == AudioQualityClass.HiRes
        }

    /** No source produced audio, and nothing was resolved. Carries why, plus whether a source
     *  merely asked to be left alone (which must not be cached as a negative). */
    private fun noSource(
        stats: ResolutionStats,
        context: AudioSourceResolveContext,
        losslessMode: Boolean,
        losslessBudgetExpired: Boolean = false
    ): AudioResolution = AudioResolution(
        source = null,
        issue = resolutionIssue(stats, context, losslessMode),
        deferred = stats.deferred,
        losslessBudgetExpired = losslessBudgetExpired
    )

    private fun resolutionIssue(
        stats: ResolutionStats,
        context: AudioSourceResolveContext,
        losslessMode: Boolean
    ): AudioResolutionReason = when {
        context.offlineOnly && stats.offlineBlocked -> AudioResolutionReason.Offline
        !context.networkAvailable && stats.offlineBlocked -> AudioResolutionReason.NoConnection
        stats.networkRestricted -> AudioResolutionReason.NetworkRestriction
        stats.creditsBlocked -> AudioResolutionReason.CreditsNotAuthorized
        stats.providerError -> AudioResolutionReason.ProviderError
        losslessMode -> AudioResolutionReason.NoLosslessSource
        else -> AudioResolutionReason.NoCompatibleSource
    }

    private fun fallbackReason(
        stats: ResolutionStats,
        context: AudioSourceResolveContext
    ): AudioResolutionReason = resolutionIssue(stats, context, losslessMode = true)
        .let { if (it == AudioResolutionReason.NoCompatibleSource) AudioResolutionReason.NoLosslessSource else it }

    private fun cacheKey(track: Track, context: AudioSourceResolveContext): String =
        "${context.cacheScope}|${track.id}|${track.seconds}|${context.settings.cacheIdentity()}|" +
            // Whether the file exists is part of the question, not a detail of the answer: a remote
            // resolution cached while the track was still a download in progress was served straight
            // from here after the file landed, and the track kept playing from the network until the
            // whole batch ended and something invalidated the cache.
            "downloaded=${context.isDownloaded}|" +
            "${context.offlineOnly}|${context.networkAvailable}|${context.onWifi}|${context.allowPaidSources}|${context.allowPaidNetworkCalls}|" +
            "${context.allowPaidCredits}|${context.allowPaidLosslessPromotion}|${context.allowNewPipeFallback}|" +
            "skipLossless=${context.skipLossless}"

    private fun isUriRejected(uri: String, nowMs: Long): Boolean = synchronized(rejectedUris) {
        val until = rejectedUris[uri] ?: return@synchronized false
        if (until <= nowMs) {
            rejectedUris.remove(uri)
            false
        } else {
            true
        }
    }

    private companion object {
        const val LOCAL_TTL_MS = 30L * 60L * 1_000L
        const val REMOTE_TTL_MS = 10L * 60L * 1_000L
        const val NEGATIVE_TTL_MS = 60L * 1_000L
        const val REJECTED_URI_TTL_MS = 10L * 60L * 1_000L
        /** Window used when a source rate-limits without saying for how long. */
        const val RATE_LIMIT_DEFER_MS = 15_000L
        /**
         * How long the whole lossless ladder may spend answering "do you have lossless?" before the
         * player is released with a compressed fallback. The old path let the whole ladder run with
         * plain HTTP timeouts (manifest + search + up to three stream candidates at 10s each, then
         * the paid catalogue at 25s), so a degraded provider held the playhead for tens of seconds
         * before the same fallback. Local sources are never bounded.
         *
         * The ceiling buys nothing once the lossless hunt is cut: on the device the compressed
         * fallback measured 5.65s and 5.73s from the same start, while a cut ladder was 100-500ms
         * away from delivering FLAC. Waiting longer for lossless is therefore faster than giving up
         * on it. The cost is real but bounded and lands on the other side: when lossless genuinely
         * fails, the fallback starts up to 1.2s later than it used to.
         *
         * It went to 4.0s on the strength of a 5.7s compressed fallback, and came back the same
         * day: that fallback had dropped to ~0.7s while the add-on's search grew to a 2.9s median
         * with a 1.6s /stream, so the extra 1.2s bought 1 FLAC in 5 and taxed the other four. The
         * ceiling is not the lever while the provider is the variable: a longer one only pays off
         * if the compressed answer is already in hand when it expires, which is what the
         * speculative arm is for.
         */
        const val LOSSLESS_BUDGET_MS = 2_800L
        /** Pass 2 — the compressed fallback — is a network path too, so it carries its own ceiling. */
        const val FALLBACK_BUDGET_MS = 6_000L
        /** Ordinary (non-lossless) resolution: generous, but never unbounded. */
        const val COMPRESSED_LADDER_BUDGET_MS = 15_000L
        /** A fallback chosen under time pressure is retried soon instead of being cached as final. */
        const val LOSSY_BUDGET_TTL_MS = 60L * 1_000L
    }
}
