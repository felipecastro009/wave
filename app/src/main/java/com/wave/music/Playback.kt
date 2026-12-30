package com.wave.music

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * The identity of one listening occurrence: the queue generation, the entry and its pass.
 *
 * The pass is what tells a track on repeat from itself: the restart keeps generation and entry id.
 * One definition, because two of them drifted apart once already — the session's key grew a third
 * part and the privacy toggle kept comparing the old shape, so turning the private session on no
 * longer reached the entry that was playing and a private listen was recorded in full.
 */
internal fun Playback.listeningEntryKey(): String = "$queueGeneration:$entryId:$entryPass"

/** A privacy toggle is valid before the first track and must not dereference an idle/empty queue. */
internal fun Playback.matchesActiveListeningSong(activeKey: String?): Boolean {
    if (!hasStarted || activeKey == null || queue.getOrNull(index)?.isPodcast != false) return false
    if (entryIds.getOrNull(index) == null) return false
    return listeningEntryKey() == activeKey
}

enum class PlaybackPhase { Idle, Preparing, Buffering, Playing, Paused, Ended, Failed }

/** Depth of the in-memory "Histórico" tab; persistent listening history lives in Room. */
internal const val TRANSIENT_HISTORY_LIMIT = 100

enum class RepeatMode { Off, All, One }
data class Playback(
    val queue: List<Track>,
    val index: Int = 0,
    val phase: PlaybackPhase = PlaybackPhase.Idle,
    val shuffled: Boolean = false,
    val repeat: RepeatMode = RepeatMode.Off,
    val history: List<Track> = emptyList(),
    val entryIds: List<String> = queue.indices.map { "queue:$it" },
    /** Changes only when a new queue/selection starts; entryIds alone can repeat across selections. */
    val queueGeneration: Long = 0L,
    /** True only while a recovery has taken long enough to be noticeable; cleared on the final state. */
    val reconnecting: Boolean = false,
    /** True while the selected track's audio is still being resolved and nothing is audible yet. */
    val preparing: Boolean = false,
    /**
     * The player's own answer to "is sound coming out": false while the loaded stream stalls, seeks
     * outside the buffer or waits for it to refill.
     *
     * [preparing] covers only the resolution before the transport takes the selection over. Past that
     * the phase follows the listener's intent, so a stalled stream kept the phase at playing and the
     * seconds of silence were counted as listening — the same defect as the unprepared start, one
     * level down. True by default because a transport that cannot tell (the simulated engine, the
     * fakes) never reports, and for those the phase already is the truth.
     */
    val audible: Boolean = true,
    /**
     * How the entry at [index] was reached, when the engine moved the index itself.
     *
     * `null` until the queue moves. The player knows the difference between the track ending and the
     * listener pressing next, and the listening event cannot infer it from a completion ratio: a
     * manual advance at 99 % looks exactly like a track heard to the end. This is the only place that
     * difference survives — see `endReasonFor` in `PlayEndReason.kt`.
     */
    val advancedAutomatically: Boolean? = null,
    /**
     * True when the automatic advance that reached [index] came from a source that gave up.
     *
     * The engine keeps the listener's momentum: a stream that exhausts its recoveries moves to the
     * next entry instead of stopping the queue. From the state alone that is indistinguishable from
     * a track heard to the end — `advancedAutomatically` is true in both — and the listening event
     * recorded a failure at 90 % as a completion. The same failure on the last entry takes the other
     * path and is recorded as `SOURCE_ERROR`, so the two ends of one failure disagreed.
     */
    val previousEntryFailed: Boolean = false,
    /**
     * How many times this entry has been restarted by `RepeatMode.One`.
     *
     * Repeating keeps the queue generation, the entry id and the index: from the state alone the
     * second pass is the first one continued. One listen of a track on repeat was recorded as a
     * single entry with `playedMs` of three plays, and the reporting counted one occurrence where
     * the listener heard three.
     */
    val entryPass: Int = 0
) {
    val playing get() = phase == PlaybackPhase.Playing
    /**
     * Whether sound is actually coming out of the speaker.
     *
     * [phase] keeps the listener's intent while the stream is being resolved, which is what the
     * controls need; anything that counts seconds of listening needs this instead. A resolver that
     * takes ten seconds is ten seconds of silence, not ten seconds heard — and the listening session
     * counted exactly those, which on a slow source is enough to cross the milestone of a track
     * nobody heard. The same goes for a stream that stalls mid-track: [audible] is the transport's
     * word for that half, [preparing] for the half before it takes over.
     */
    val isAudible get() = playing && !preparing && audible
    val hasStarted get() = queue.isNotEmpty() && phase != PlaybackPhase.Idle && phase != PlaybackPhase.Ended
    val track get() = queue[index]
    val entryId get() = entryIds[index]

    fun moveUpcoming(from: Int, to: Int): Playback {
        if (from <= index || to <= index || from !in queue.indices || to !in queue.indices) return this
        return copy(
            queue = queue.toMutableList().apply { add(to, removeAt(from)) },
            entryIds = entryIds.toMutableList().apply { add(to, removeAt(from)) }
        )
    }

    fun clearUpcoming(): Playback = copy(queue = queue.take(index + 1), entryIds = entryIds.take(index + 1))

    fun advance(automatic: Boolean, failed: Boolean = false): Playback = when {
        queue.isEmpty() -> this
        automatic && repeat == RepeatMode.One -> this
        index < queue.lastIndex -> copy(
            index = index + 1,
            history = (listOf(track) + history).take(TRANSIENT_HISTORY_LIMIT),
            advancedAutomatically = automatic,
            previousEntryFailed = failed,
            entryPass = 0
        )
        repeat == RepeatMode.All || !automatic -> copy(
            index = 0,
            history = (listOf(track) + history).take(TRANSIENT_HISTORY_LIMIT),
            advancedAutomatically = automatic,
            previousEntryFailed = failed,
            entryPass = 0
        )
        else -> copy(
            phase = PlaybackPhase.Ended,
            history = (listOf(track) + history).take(TRANSIENT_HISTORY_LIMIT),
            advancedAutomatically = automatic,
            previousEntryFailed = failed,
            entryPass = 0
        )
    }
}

interface PlaybackController {
    val playback: StateFlow<Playback>
    val progress: StateFlow<Float>

    /**
     * Length of the media the player actually loaded, in milliseconds, or 0 while it is not known.
     *
     * A card from the home or the search screen carries no duration in its metadata, but the player
     * knows the real one the moment the stream is loaded. This is where the listening session and the
     * scrobbler read it, instead of deciding on a length they were never told.
     */
    val durationMs: StateFlow<Long>
    fun foreground(active: Boolean)
    fun play(tracks: List<Track>, track: Track? = null)
    fun playEntries(entries: List<TrackEntry>, entryId: String? = null)
    fun playQueued(entryId: String)
    fun toggle()
    fun next()
    fun previous()
    fun seek(fraction: Float)
    fun shuffle()
    fun repeat()
    fun move(from: Int, to: Int)
    fun clearUpcoming()
    /** Appends the track and returns the entry's id, or null when nothing was appended. */
    fun enqueue(track: Track): String?
    fun remove(index: Int)
}

internal class SimulatedPlaybackEngine(
    private val scope: CoroutineScope,
    private val catalog: CatalogRepository,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val publishProgress: () -> Boolean = PlaybackProbe::updateProgress,
    startEmpty: Boolean = false
) : PlaybackController {
    // Starts at the last release's first track, whatever the catalog size.
    private val initialStart = catalog.tracks.indexOfFirst { it.record == catalog.records.lastOrNull() }.coerceAtLeast(0)
    private val initialQueue = if (startEmpty) emptyList()
        else (catalog.tracks.drop(initialStart) + catalog.tracks.take(initialStart)).filter { it.available }
    private val _playback = MutableStateFlow(Playback(initialQueue))
    // Entry order before shuffling, restored when shuffle is turned off.
    private var originalOrder = _playback.value.entryIds
    private var nextQueueGeneration = 0L
    override val playback = _playback.asStateFlow()
    private val _progress = MutableStateFlow(0f)
    override val progress = _progress.asStateFlow()
    private val _durationMs = MutableStateFlow(0L)
    override val durationMs = _durationMs.asStateFlow()
    private var clock: Job? = null
    private var elapsedMs = 0L
    private var lastTick = nowMs()

    /**
     * Runs once the queue has decided a selection is playable, and before it publishes it.
     *
     * It is the only moment at which the state the listener is about to see can be prepared without
     * anything downstream observing half of it: the playback state and the fraction are collected
     * together, and the collector resumes inside the publish. Preparing before the call prepared
     * commands that selected nothing; preparing after it let the new entry be read with the position
     * of the track before it. The queue still decides alone whether the selection is accepted.
     */
    internal var onSelectionAccepted: (() -> Unit)? = null

    override fun foreground(active: Boolean) {
        clock?.cancel()
        clock = null
        if (!active) return
        lastTick = nowMs()
        clock = scope.launch {
            while (true) {
                delay(120)
                val now = nowMs()
                if (_playback.value.playing) {
                    elapsedMs += now - lastTick
                    val duration = simulatedDurationMs()
                    if (elapsedMs >= duration) {
                        _playback.update { it.advance(automatic = true) }
                        elapsedMs = if (_playback.value.playing) (elapsedMs - duration).coerceAtMost(simulatedDurationMs()) else duration
                    }
                    if (publishProgress()) publishPosition()
                }
                lastTick = now
            }
        }
    }

    override fun play(tracks: List<Track>, track: Track?) {
        val entries = tracks.mapIndexed { index, value -> TrackEntry("play:$index", value) }
        val chosen = entries.firstOrNull { it.track == track }
        if (track == null || chosen != null) playEntries(entries, chosen?.id)
    }

    fun restorePaused(tracks: List<Track>, index: Int, fraction: Float) {
        val playable = tracks.filter { it.available }
        if (playable.isEmpty()) return
        val safeIdx = index.coerceIn(0, playable.lastIndex)
        val entries = playable.mapIndexed { i, value -> TrackEntry("restore:$i", value) }
        restoreCheckpoint(entries, entries[safeIdx].id, fraction, RepeatMode.Off, false, entries.map { it.id })
    }

    internal fun orderForCheckpoint(): List<String> = originalOrder

    internal fun resetForAccountChange() {
        originalOrder = emptyList()
        elapsedMs = 0L
        _playback.value = Playback(emptyList(), queueGeneration = ++nextQueueGeneration)
        _progress.value = 0f
    }

    internal fun restoreCheckpoint(
        entries: List<TrackEntry>, selected: String, fraction: Float,
        repeat: RepeatMode, shuffled: Boolean, canonicalOrder: List<String>
    ) {
        val at = entries.indexOfFirst { it.id == selected }
        if (at < 0) return
        val ids = entries.map { it.id }
        val idSet = ids.toSet()
        originalOrder = (canonicalOrder.filter { it in idSet } + ids).distinct()
        _playback.value = Playback(
            queue = entries.map { it.track },
            entryIds = ids,
            index = at,
            phase = PlaybackPhase.Paused,
            repeat = repeat,
            shuffled = shuffled,
            queueGeneration = ++nextQueueGeneration
        )
        seek(fraction.coerceIn(0f, 0.99f))
    }

    override fun playEntries(entries: List<TrackEntry>, entryId: String?) {
        val playable = entries.filter { it.track.available }
        val selected = if (entryId == null) playable.firstOrNull() else playable.find { it.id == entryId }
        if (selected == null) return
        onSelectionAccepted?.invoke()
        // Read after the hook, and write the order after it too. Preparing clears the recovery
        // notice, and clearing it publishes: a snapshot taken before put `reconnecting` back to the
        // value the preparation had just cleared, and an order written before it paired the ids of
        // the new queue with the entry still visible, which is what the checkpoint saved.
        val current = _playback.value
        originalOrder = playable.map { it.id }
        val queue = if (current.shuffled) listOf(selected) + playable.filter { it.id != selected.id }.shuffled() else playable
        _playback.value = current.copy(
            queue = queue.map { it.track }, entryIds = queue.map { it.id },
            index = queue.indexOf(selected), phase = PlaybackPhase.Playing,
            queueGeneration = ++nextQueueGeneration, previousEntryFailed = false, entryPass = 0
        )
        seek(0f)
    }

    override fun playQueued(entryId: String) {
        val index = _playback.value.entryIds.indexOf(entryId)
        if (index < 0) return
        onSelectionAccepted?.invoke()
        _playback.update {
            it.copy(
                index = index, phase = PlaybackPhase.Playing,
                queueGeneration = ++nextQueueGeneration, previousEntryFailed = false,
                entryPass = 0
            )
        }
        seek(0f)
    }

    override fun toggle() {
        if (_playback.value.queue.isEmpty()) return
        if (_progress.value >= 1f) seek(0f)
        lastTick = nowMs()
        _playback.update { it.copy(phase = if (it.playing) PlaybackPhase.Paused else PlaybackPhase.Playing) }
    }

    override fun next() {
        _playback.update {
            val advanced = it.advance(automatic = false)
            if (it.phase == PlaybackPhase.Ended || it.phase == PlaybackPhase.Failed) {
                advanced.copy(phase = PlaybackPhase.Playing)
            } else advanced
        }
        seek(0f)
    }

    override fun previous() {
        if (elapsedMs < 3000) _playback.update {
            val prev = it.copy(
                index = (it.index - 1).coerceAtLeast(0),
                previousEntryFailed = false
            )
            if (it.phase == PlaybackPhase.Ended || it.phase == PlaybackPhase.Failed) {
                prev.copy(phase = PlaybackPhase.Playing)
            } else prev
        }
        seek(0f)
    }

    override fun seek(fraction: Float) {
        elapsedMs = (fraction.coerceIn(0f, 1f) * simulatedDurationMs()).toLong()
        lastTick = nowMs()
        publishPosition()
    }

    private fun simulatedDurationMs() = (_playback.value.queue.getOrNull(_playback.value.index)?.seconds?.takeIf { it > 0 } ?: 180) * 1000L

    private fun publishPosition() {
        val duration = simulatedDurationMs()
        _durationMs.value = duration
        _progress.value = (elapsedMs / duration.toFloat()).coerceIn(0f, 1f)
    }

    override fun shuffle() = _playback.update {
        if (it.queue.isEmpty()) return@update it
        val upcoming = (it.index + 1)..it.queue.lastIndex
        val ordered = if (it.shuffled) {
            // Unshuffle only the suffix. A map keeps this O(n) for long queues; the first
            // occurrence wins, matching the old indexOf for duplicate/new entry ids.
            val originalIndex = HashMap<String, Int>(originalOrder.size)
            originalOrder.forEachIndexed { index, id -> if (!originalIndex.containsKey(id)) originalIndex[id] = index }
            upcoming.sortedBy { index -> originalIndex[it.entryIds[index]] ?: -1 }
        } else upcoming.shuffled()
        val order = (0..it.index).toList() + ordered
        it.copy(queue = order.map(it.queue::get), entryIds = order.map(it.entryIds::get), shuffled = !it.shuffled)
    }

    override fun repeat() = _playback.update { it.copy(repeat = RepeatMode.entries[(it.repeat.ordinal + 1) % 3]) }
    override fun move(from: Int, to: Int) = _playback.update { it.moveUpcoming(from, to) }
    override fun clearUpcoming() = _playback.update(Playback::clearUpcoming)

    override fun enqueue(track: Track): String? {
        if (!track.available) return null
        val id = UUID.randomUUID().toString()
        originalOrder = originalOrder + id
        _playback.update { it.copy(queue = it.queue + track, entryIds = it.entryIds + id) }
        return id
    }
    override fun remove(index: Int) = _playback.update {
        if (index <= it.index || index !in it.queue.indices) it
        else it.copy(
            queue = it.queue.toMutableList().apply { removeAt(index) },
            entryIds = it.entryIds.toMutableList().apply { removeAt(index) }
        )
    }

    // Hooks for TransportPlaybackEngine, which reuses this queue and replaces the simulated clock.
    /**
     * Whether the end of the current entry stops the queue instead of selecting another one.
     *
     * The fraction is cleared for the entry that is about to be shown. When there is none, there is
     * nothing to clear it for: writing 0:00 published a position the listener never reached, and
     * the ended state immediately wrote 100% over it.
     */
    internal val endsAfterCompletion: Boolean
        get() = _playback.value.let {
            it.queue.isNotEmpty() && it.repeat == RepeatMode.Off && it.index == it.queue.lastIndex
        }

    internal fun complete(failed: Boolean = false) = _playback.update {
        val advanced = it.advance(automatic = true, failed = failed)
        // Repeating the entry is another listening occurrence with the same id. The id alone cannot
        // tell the second pass from the first, so the pass counter is what the collector keys on.
        if (advanced === it && it.queue.isNotEmpty()) it.copy(entryPass = it.entryPass + 1) else advanced
    }
    internal fun fail() = _playback.update { it.copy(phase = PlaybackPhase.Failed) }
    internal fun setReconnecting(value: Boolean) = _playback.update {
        if (it.reconnecting == value) it else it.copy(reconnecting = value)
    }

    /**
     * A stream for the current selection is still being resolved. [Playback.phase] keeps the user's
     * intent (playing or paused); this flag is what the UI needs to say "preparing" honestly.
     */
    internal fun setPreparing(value: Boolean) = _playback.update {
        if (it.preparing == value) it else it.copy(preparing = value)
    }

    /**
     * The transport's answer to "is audio coming out": false while the loaded stream stalls or waits
     * for the buffer. [Playback.phase] carries the listener's intent through the whole stall.
     */
    internal fun setAudible(value: Boolean) = _playback.update {
        if (it.audible == value) it else it.copy(audible = value)
    }

    internal fun syncPlaying(playing: Boolean) = _playback.update {
        if (it.queue.isEmpty() || it.phase == PlaybackPhase.Failed || it.phase == PlaybackPhase.Ended || it.phase == PlaybackPhase.Idle) it
        else {
            val next = if (playing) PlaybackPhase.Playing else PlaybackPhase.Paused
            if (it.phase == next) it else it.copy(phase = next)
        }
    }
}

/** Audio output driven by [TransportPlaybackEngine]; Media3 in debug, a fake in JVM tests. */
interface AudioTransport {
    var onEnded: () -> Unit
    var onFailed: () -> Unit
    var onPlayingChanged: (Boolean) -> Unit
        get() = {}
        set(_) {}
    /**
     * Sound coming out of the output, as the player itself reports it. Distinct from
     * [onPlayingChanged], which is the listener's intent: a stall keeps the intent and stops the
     * audio, and only this tells the two apart. Transports that cannot tell never call it.
     */
    var onAudibleChanged: (Boolean) -> Unit
        get() = {}
        set(_) {}
    /**
     * The same answer, read instead of told: whether the output is producing sound right now.
     *
     * The callback reports transitions, and a player that never left the state it was in emits none.
     * A start that follows a state the engine rebuilt on its own — a reset, a restored checkpoint, a
     * watchdog takeover that cleared the "preparing" flag — has to ask, or it inherits an answer about
     * a load that no longer exists. Transports that cannot tell answer `true`, which is what the
     * engine assumed before it could ask.
     */
    val audible: Boolean get() = true
    val positionMs: Long
    val durationMs: Long
    /** Position to resume from after a failure: the pending seek target if a seek had not completed, else [positionMs]. */
    val resumePositionMs: Long get() = positionMs
    /** HTTP status behind the last [onFailed] when a remote stream was rejected (e.g. 403/410), else 0. */
    val failureHttpStatus: Int get() = 0
    val failureStage: PlaybackFailureStage get() = PlaybackFailureStage.MediaTransport
    /** True when the failed request was a range/chunk request (evidence usable for a recoverable 400). */
    val failureWasRangeRequest: Boolean get() = false
    /** Retry-After hint in milliseconds when the server supplied one (429/503), else null. */
    val failureRetryAfterMs: Long? get() = null
    /** Operation that produced the last failure; 0 when the transport does not expose operation ids. */
    val failureOperationId: Long get() = 0L
    fun load(uri: String)
    fun load(uri: String, track: Track?) = load(uri)
    fun load(uri: String, track: Track?, operationId: Long) = load(uri, track)
    /** Called when the network layer detects a stall or an offline wait has ended. The engine owns the retry. */
    var onRecoveryRequested: ((httpStatus: Int) -> Unit)?
        get() = null
        set(_) {}
    /**
     * A start sat at the beginning without advancing on a healthy network. The engine re-resolves
     * the same track once, skipping the lossless hunt that is the usual suspect.
     */
    var onStallBypassLossless: (() -> Unit)?
        get() = null
        set(_) {}
    /** Optional operation-aware end callback; transports that do not provide one use [onEnded]. */
    var onEndedOperation: ((operationId: Long) -> Unit)?
        get() = null
        set(_) {}
    /** A pre-queued next item started playing inside the transport (native gapless transition). */
    var onUpcomingTrackStarted: ((operationId: Long) -> Unit)?
        get() = null
        set(_) {}
    /** Queues [uri] as the next MediaItem so a gapless transition needs no re-resolution at the end. */
    fun setUpcoming(uri: String, track: Track?, operationId: Long) {}
    fun clearUpcoming() {}
    /** Video+audio streams currently loaded, or null while an audio-only stream is loaded. */
    val videoStreams: YtmVideoStreams? get() = null
    /** Rebuilds the merged video+audio source at [positionMs]; false when the URLs are not playable. */
    fun loadVideo(streams: YtmVideoStreams, track: Track?, positionMs: Long, playWhenReady: Boolean): Boolean = false
    fun play()
    fun pause()
    fun clearSession() = pause()
    fun seekTo(ms: Long)
    fun setSpeed(speed: Float) {}
    fun setVolume(volume: Float) {}
    fun release()
}

internal fun fadeInDurationMs(crossfadeSeconds: Int): Long {
    val cfMs = crossfadeSeconds.coerceIn(0, 12) * 1_000L
    return minOf(cfMs / 2L, 1_800L).coerceAtLeast(400L)
}

internal fun fadeInGain(elapsedMs: Long, durationMs: Long): Float {
    if (durationMs <= 0L) return 1f
    return (0.15f + 0.85f * (elapsedMs.toFloat() / durationMs.toFloat())).coerceIn(0.15f, 1f)
}

/** Real playback: queue rules come from [SimulatedPlaybackEngine], position and end of track from [transport]. */
internal class TransportPlaybackEngine(
    private val scope: CoroutineScope,
    private val queue: SimulatedPlaybackEngine,
    private val transport: AudioTransport,
    private val uriFor: suspend (Track) -> String?
) : PlaybackController by queue {
    private val _progress = MutableStateFlow(0f)
    override val progress = _progress.asStateFlow()

    init {
        // The preparation belongs to the selection the queue accepted, and to the moment before it
        // becomes visible — not to the command that asked for it.
        queue.onSelectionAccepted = { prepareForSelection() }
    }
    // Same value the fraction is computed from, so the two can never disagree.
    private val _durationMs = MutableStateFlow(0L)
    override val durationMs = _durationMs.asStateFlow()
    private var loaded: String? = null
    private val qaTimeline = if (BuildConfig.RC_PRIVATE || (BuildConfig.DEBUG && BuildConfig.QA_AUDIT)) transport as? QaLocalTimelineTransport else null
    private var clock: Job? = null
    private var resolving: Job? = null
    private var prefetchJob: Job? = null
    /** Invalidates the "preparing" flag of a resolution that a newer selection already replaced. */
    private var preparingToken: Long = 0L
    /** Watches a start that never produces a stream at all; see [armStartWatchdog]. */
    private var startWatch: Job? = null
    private var startWatchToken: Long = 0L
    /** How long a new track may spend resolving before the lossless hunt is bypassed. */
    internal var startBypassDelayMs: Long = START_BYPASS_MS
    /** Additional grace after the bypass before the failure is reported to the user. */
    internal var startReportDelayMs: Long = START_REPORT_MS
    private data class PrefetchEntry(val uri: String, val expiresAtMs: Long, val identity: String)
    private val prefetchedUris = object : LinkedHashMap<String, PrefetchEntry>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PrefetchEntry>?) = size > 8
    }
    // Set by the app to resolve a queued track without publishing the active track's metadata.
    var prefetchUriFor: (suspend (Track) -> String?)? = null
    // Quality/session identity; a cached URL from another identity is never reused.
    var prefetchIdentity: () -> String = { "" }
    // Optional media deadline so the prefetched entry never outlives the stream URL itself.
    var prefetchExpiryFor: (Track) -> Long? = { null }
    // Local-first/offline policy is checked at use time, not only when the URL was resolved.
    var canReusePrefetched: (Track) -> Boolean = { true }
    fun invalidatePrefetch() {
        qaTimeline?.discardLocalQaPair()
        prefetchJob?.cancel()
        prefetchJob = null
        synchronized(prefetchedUris) { prefetchedUris.clear() }
        // The next item may already sit in the player. Clearing only the map and the job left the
        // remote URI queued: after turning lossless discovery off, the automatic transition adopted
        // it and the track played from the network even though its file was right there.
        pendingUpcoming = null
        transport.clearUpcoming()
    }
    internal fun invalidatePrefetchedUri(uri: String) {
        synchronized(prefetchedUris) {
            val iterator = prefetchedUris.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value.uri == uri) iterator.remove()
            }
        }
    }
    // Set by the app to re-resolve a remote track's stream after the loaded one was rejected:
    // receives the track, the failed URL and the 1-based app recovery attempt, and returns a fresh URL.
    var recoverUri: (suspend (Track, String, Int) -> String?)? = null
    // Called before a failed URL is replaced, so app-level caches/prefetch can discard it as well.
    var onUriRejected: ((Track, String) -> Unit)? = null
    // Re-resolves the same track skipping the lossless hunt, for a start that never advanced.
    var bypassLosslessUri: (suspend (Track, String?) -> String?)? = null
    // Called whenever the active track actually loads a URI (including prefetched/recovered sources).
    var onCurrentUriLoaded: ((Track, String) -> Unit)? = null
    // The person asked to try a failed track again: the verdicts of the failed attempt must be dropped.
    var onExplicitRetry: (() -> Unit)? = null
    var onCurrentAudioOperation: ((Track, String, Long) -> Unit)? = null
    var onAudioSelectionChanged: (() -> Unit)? = null
    private val recoveryBudget = RecoveryBudget()
    private var activeSession: SessionKey? = null
    private var transportSession: SessionKey? = null
    private var activeOperationId: Long = 0L
    private var operationCounter: Long = 0L
    private var pendingSeekTargetMs: Long? = null
    private var pendingSeekFraction: Float? = null
    private var lastKnownPositionMs: Long = 0L
    private var retryPositionMs: Long = 0L
    private var recoveryPendingStabilitySession: SessionKey? = null
    private var recoveryPendingStabilityTargetMs: Long = 0L
    private var recoveryNoticeJob: Job? = null
    private var networkRetryAttempts = 0
    private var decoderRetryAttempts = 0
    private var consecutiveFailureSkips = 0
    /** Bounded in-place network retry (same URL/position) before spending the URL recovery budget. */
    internal var networkRetryDelayMs: (attempt: Int) -> Long = { attempt ->
        when (attempt) {
            1 -> 500L
            2 -> 2_000L
            else -> 5_000L
        }
    }
    /** Audio decoders can be released by Android in the background; replaying the same item recreates one. */
    internal var decoderRetryDelayMs: (attempt: Int) -> Long = { 300L }
    /** Short bounded backoff; tests can replace it with a controlled zero-delay function. */
    internal var recoveryDelayMs: (attempt: Int, httpStatus: Int, retryAfterMs: Long?) -> Long =
        { attempt, httpStatus, retryAfterMs ->
            if ((httpStatus == 429 || httpStatus == 503) && retryAfterMs != null) retryAfterMs
            else if (httpStatus in 500..599 || httpStatus == 0) minOf(200L * attempt, 1_000L)
            else 0L
        }
    private data class SessionKey(val queueGeneration: Long, val entryId: String, val trackId: String)
    // Video mode counterpart of [recoverUri]: receives the track and the failed streams, returns fresh video+audio streams.
    var recoverVideo: (suspend (Track, YtmVideoStreams) -> YtmVideoStreams?)? = null
    // Called when video playback was abandoned for audio-only after a failed recovery.
    var onVideoFallback: (() -> Unit)? = null
    private var recoveredVideo: YtmVideoStreams? = null
    private data class Upcoming(val operation: Long, val entryId: String, val trackId: String, val uri: String)
    private var pendingUpcoming: Upcoming? = null
    private var fadeInPending: Boolean = false
    private var fadeInStartedAtMs: Long = 0L
    private var fadeJob: Job? = null
    internal var fadeClock: () -> Long = SystemClock::elapsedRealtime
    @Volatile
    var crossfadeSeconds: Int = 0
        set(value) {
            field = value.coerceIn(0, 12)
            if (field == 0) cancelFade() else qaTimeline?.discardLocalQaPair()
        }

    init {
        transport.onEnded = { if (transportOwnsSelection()) handleEndOfStream() }
        transport.onEndedOperation = { operationId ->
            if (transportOwnsSelection(operationId) && resolving?.isActive != true) {
                handleEndOfStream()
            }
        }
        transport.onUpcomingTrackStarted = { operationId ->
            val upcoming = pendingUpcoming
            val current = queue.playback.value
            val nextEntry = current.entryIds.getOrNull(current.index + 1)
            val nextTrack = current.queue.getOrNull(current.index + 1)
            if (upcoming != null && upcoming.operation == operationId &&
                upcoming.entryId == nextEntry && upcoming.trackId == nextTrack?.id &&
                current.phase != PlaybackPhase.Failed && current.phase != PlaybackPhase.Ended
            ) {
                pendingUpcoming = null
                // The same order as every other advance, and all of it before the next entry can
                // be seen: the fraction, the position the ending entry was seeking — which the
                // checkpoint reads without asking whose it is — and the notice, which publishes
                // when it is cleared.
                pendingRestore = null
                pendingSeekTargetMs = null
                pendingSeekFraction = null
                _progress.value = 0f
                clearRecoveryNotice()
                queue.complete()
                val nextState = queue.playback.value
                val session = currentSessionKey()
                activeSession = session
                transportSession = session
                activeOperationId = operationId
                loaded = upcoming.uri
                lastKnownPositionMs = 0L
                retryPositionMs = 0L
                recoveryPendingStabilitySession = null
                recoveryBudget.reset()
                networkRetryAttempts = 0
                decoderRetryAttempts = 0
                recoveredVideo = null
                fadeInPending = crossfadeSeconds > 0
                onAudioSelectionChanged?.invoke()
                onCurrentUriLoaded?.invoke(nextState.track, upcoming.uri)
                onCurrentAudioOperation?.invoke(nextState.track, upcoming.uri, operationId)
                apply()
                scheduleNextPrefetch(nextState)
            }
        }
        transport.onRecoveryRequested = { status ->
            if (transportOwnsSelection() && resolving?.isActive != true) {
                if (!recoverStream(overrideStatus = status)) {
                    failOrAdvance(activeSession ?: currentSessionKey())
                }
            }
        }
        transport.onStallBypassLossless = {
            if (transportOwnsSelection() && resolving?.isActive != true) {
                // The URL loaded but no audio ever arrived. Re-resolve once without the lossless
                // hunt; if even that fails, the failure is real and the UI must say so.
                if (!restartSkippingLossless()) {
                    failOrAdvance(activeSession ?: currentSessionKey())
                }
            }
        }
        transport.onFailed = {
            if (transportOwnsSelection(transport.failureOperationId)) {
                if (!recoverStream()) {
                    failOrAdvance(activeSession ?: currentSessionKey())
                }
            }
        }
        transport.onPlayingChanged = { playing ->
            if (transportOwnsSelection() && resolving?.isActive != true) {
                queue.syncPlaying(playing)
                publishPosition()
            }
        }
        transport.onAudibleChanged = { audible ->
            // No ownership gate on purpose: there is one player, so its answer describes whatever it
            // has loaded, and a report dropped here could leave the flag stuck false — a selection
            // that never counts as heard is worse than one stale moment of truth.
            queue.setAudible(audible)
        }
    }

    /** Debug-log only: client names already rejected for the current track. */
    private fun rejectedClientsFor(): Set<String> =
        queue.playback.value.track.id.removePrefix(YTM_PREFIX).let(RejectedStreamClients::rejected)

    private fun failNow() {
        clearStartWatchdog()
        retryPositionMs = currentResumeMs()
        cancelFade()
        clearRecoveryNotice()
        recoveryPendingStabilitySession = null
        synchronized(prefetchedUris) { prefetchedUris.remove(queue.playback.value.track.id) }
        loaded = null
        queue.fail()
        apply()
    }

    /**
     * Moves past a track that exhausted its bounded recoveries when the queue has a next entry,
     * bounded by a small run limit; a single-track/end-of-queue failure still lands in Failed so
     * the UI can offer an explicit retry.
     */
    private fun failOrAdvance(session: SessionKey? = null): Boolean {
        if (session != null && !session.isCurrent()) return true
        val state = queue.playback.value
        val hasNext = state.index < state.queue.lastIndex || state.repeat == RepeatMode.All
        if (hasNext && state.repeat != RepeatMode.One && consecutiveFailureSkips < MAX_CONSECUTIVE_FAILURE_SKIPS) {
            consecutiveFailureSkips++
            debugLog { "playback failure exhausted for ${state.track.id.hashCode()}; advancing to next" }
            // The entry did not end: the source gave up on it. Without saying so, the advance is the
            // same one a track heard to the end makes, and the listening event records a completion.
            handleEndOfStream(failed = true)
            return true
        }
        failNow()
        return false
    }

    /**
     * A start that loaded but never advanced: the stream itself is the suspect, not the connection.
     * Re-resolve the same track once while skipping the lossless hunt, which is the ladder that
     * takes long enough to look like a freeze, and load that answer at position 0.
     *
     * [takeOver] is used by the start watchdog, where the resolution it replaces is itself the
     * thing that is stuck: the old one is cancelled instead of being left to finish first.
     */
    private fun restartSkippingLossless(takeOver: Boolean = false): Boolean {
        val current = queue.playback.value
        if (current.queue.isEmpty() || current.phase == PlaybackPhase.Failed ||
            current.phase == PlaybackPhase.Ended
        ) return false
        val resolve = bypassLosslessUri ?: return false
        val session = activeSession ?: currentSessionKey() ?: return false
        if (resolving?.isActive == true) {
            if (!takeOver) return true
            resolving?.cancel()
            resolving = null
        }
        val stuckUri = loaded
        transport.pause()
        resolving = scope.launch {
            val uri = resolve(current.track, stuckUri)
            if (!session.isCurrent()) return@launch
            if (uri == null) {
                failOrAdvance(session)
                return@launch
            }
            // The stalled URL proved nothing about this track; never hand it back from a cache.
            if (stuckUri != null) {
                invalidatePrefetchedUri(stuckUri)
                onUriRejected?.invoke(current.track, stuckUri)
            }
            loadAudio(session, current.track, uri)
            recoveryPendingStabilitySession = session
            recoveryPendingStabilityTargetMs = 0L
            pendingSeekTargetMs = null
            apply()
        }
        return true
    }

    /**
     * Watches a start that produces no stream *at all*.
     *
     * The transport-level watchdog only exists once a URL is loaded, so while resolution itself is
     * stuck nothing is watching — which is exactly where a manual skip lands when the previous
     * resolution is still in flight. This one is keyed to the [SessionKey] and to a token, so a
     * resolution for a track the user already skipped away from can neither fire it nor cancel it.
     */
    private fun armStartWatchdog(session: SessionKey, wanted: Boolean) {
        startWatch?.cancel()
        startWatch = null
        val token = ++startWatchToken
        if (!wanted) return
        startWatch = scope.launch {
            delay(startBypassDelayMs.coerceAtLeast(0L))
            if (token != startWatchToken || !session.isCurrent()) return@launch
            if (startedFor(session)) return@launch
            debugLog { "start watchdog: no stream for the current track, re-resolving without lossless" }
            if (!restartSkippingLossless(takeOver = true)) {
                reportStartStall(session)
                return@launch
            }
            delay(startReportDelayMs.coerceAtLeast(0L))
            if (token != startWatchToken || !session.isCurrent()) return@launch
            if (startedFor(session)) return@launch
            debugLog { "start watchdog: still no stream after the bypass, reporting the failure" }
            reportStartStall(session)
        }
    }

    private fun startedFor(session: SessionKey): Boolean = transportSession == session && loaded != null

    private fun clearStartWatchdog() {
        startWatch?.cancel()
        startWatch = null
        startWatchToken++
    }

    /** A real failure, not a silent one: the UI must offer a retry instead of claiming playback. */
    private fun reportStartStall(session: SessionKey) {
        if (!session.isCurrent()) return
        resolving?.cancel()
        resolving = null
        queue.setPreparing(false)
        failNow()
    }

    private fun handleEndOfStream(failed: Boolean = false) {
        clearStartWatchdog()
        transportSession = null
        recoveryPendingStabilitySession = null
        recoveryBudget.reset()
        networkRetryAttempts = 0
        decoderRetryAttempts = 0
        consecutiveFailureSkips = 0
        pendingSeekTargetMs = null
        pendingSeekFraction = null
        lastKnownPositionMs = 0L
        retryPositionMs = 0L
        // The restore is one of the two answers `unresolvedCheckpointPosition` gives, so it goes
        // before the hook — the same pairing `forgetSelectionState` keeps.
        pendingRestore = null
        // After the state is clean, for the same reason as `forgetSelectionState`: the hook is
        // observed, and whoever publishes inside it reads what this function is still clearing.
        onAudioSelectionChanged?.invoke()
        fadeInPending = crossfadeSeconds > 0
        // The fraction and the notice belong to the entry that ended: cleared before `complete()`,
        // the one that replaces it was published carrying the fraction of the track that finished.
        // The notice goes last because clearing it publishes; ahead of this, it saved the fraction
        // of the entry that was still beating next to the position it sought.
        if (!queue.endsAfterCompletion) _progress.value = 0f
        clearRecoveryNotice()
        queue.complete(failed = failed)
        restart()
    }

    private fun clearRecoveryNotice() {
        recoveryNoticeJob?.cancel()
        recoveryNoticeJob = null
        queue.setReconnecting(false)
    }

    private fun clearPendingUpcoming() {
        pendingUpcoming = null
        transport.clearUpcoming()
    }

    /**
     * What belonged to the selection that is leaving, cleared without publishing anything.
     *
     * Split from [beginIntentionalSelection] because clearing the recovery notice writes to the
     * queue, and the collectors resume inside that write — as they do inside every write to the
     * fraction. The state that does not publish has to be gone before anything does: the fraction
     * of the new selection was saved next to the position the old one still owed, and
     * [unresolvedCheckpointPosition] does not ask which entry that position belongs to.
     */
    private fun forgetSelectionState() {
        qaTimeline?.discardLocalQaPair()
        clearPendingUpcoming()
        transportSession = null
        recoveryBudget.reset()
        recoveryPendingStabilitySession = null
        recoveryPendingStabilityTargetMs = 0L
        networkRetryAttempts = 0
        decoderRetryAttempts = 0
        pendingSeekTargetMs = null
        pendingSeekFraction = null
        lastKnownPositionMs = 0L
        retryPositionMs = 0L
        recoveredVideo = null
        // The restore is the other half of what the hook can announce: `unresolvedCheckpointPosition`
        // answers with `pendingRestore` or `pendingSeekTargetMs`, and clearing only the second left
        // a session restored at 22:00 announcing 22:00 to the selection that replaced it.
        pendingRestore = null
        // Last, because the hook is a callback and a callback may publish: whoever writes to the
        // queue inside it resumes the collectors, and they would read the seek target this function
        // exists to clear. No handler does that today; the cost of not depending on it is a line.
        onAudioSelectionChanged?.invoke()
    }

    private fun beginIntentionalSelection() {
        forgetSelectionState()
        clearRecoveryNotice()
    }

    private fun scheduleRecoveryNotice(session: SessionKey) {
        if (recoveryNoticeJob?.isActive == true) return
        recoveryNoticeJob = scope.launch {
            delay(RecoveryNoticeDelayMs)
            val current = activeSession
            if (current == session && resolving?.isActive == true) {
                queue.setReconnecting(true)
            }
        }
    }

    private fun currentSessionKey(): SessionKey? {
        val current = queue.playback.value
        if (current.queue.isEmpty()) return null
        return SessionKey(current.queueGeneration, current.entryId, current.track.id)
    }

    private fun SessionKey.isCurrent(): Boolean {
        val current = queue.playback.value
        return activeSession == this && current.queueGeneration == queueGeneration &&
            current.entryId == entryId && current.track.id == trackId
    }

    private fun transportOwnsSelection(operationId: Long = 0L): Boolean =
        (operationId == 0L || operationId == activeOperationId) &&
            transportSession?.isCurrent() == true

    private fun loadAudio(session: SessionKey, track: Track, uri: String, operationId: Long = ++operationCounter) {
        loaded = uri
        if (session == activeSession) clearStartWatchdog()
        activeOperationId = operationId
        transportSession = session
        onCurrentUriLoaded?.invoke(track, uri)
        onCurrentAudioOperation?.invoke(track, uri, operationId)
        transport.load(uri, track, operationId)
    }

    private fun loadQaLocalPair(session: SessionKey, firstUri: String): Boolean {
        val prototype = qaTimeline ?: return false
        val original = queue.playback.value
        val next = original.queue.getOrNull(1) ?: return false
        val pair = QaLocalTimeline.forFirst(original.track.id, next.id) ?: return false
        fun deny(reason: String): Boolean { QaLocalTimeline.mark(reason); return false }
        if (original.queue.size != 2 || original.index != 0) return deny("queue_not_two_from_start")
        if (original.repeat != RepeatMode.Off || original.shuffled) return deny("queue_repeat_or_shuffle")
        if (!original.playing) return deny("queue_not_playing_" + original.phase)
        if (crossfadeSeconds != 0) return deny("queue_fade_active")
        if (pendingRestore != null) return deny("queue_restore_pending")
        if (pendingSeekTargetMs != null || pendingSeekFraction != null) return deny("queue_seek_pending")
        if (original.track.isPodcast || next.isPodcast) return deny("spoken_content")
        if (!session.isCurrent()) return deny("selection_changed")
        // B is fixed by the local, in-process fixture; transport re-resolves it inside the
        // platform's existing local sandbox. The experiment never invokes prefetch/providers.
        val secondUri = pair.secondUri
        val first = QaTimelineItem(original.track, firstUri, ++operationCounter)
        val second = QaTimelineItem(next, secondUri, ++operationCounter)
        val staged = prototype.stageLocalQaPair(first, second) {
            val live = queue.playback.value
            if (!transportOwnsSelection(first.operation) || resolving?.isActive == true ||
                live.index != 0 || live.queue != original.queue || live.entryIds != original.entryIds ||
                live.repeat != RepeatMode.Off || live.shuffled || !live.playing) {
                false
            } else {
                // The same order as every other advance: the fraction and the seek target of the
                // entry that ended are cleared before the next one is published. The guard above
                // only checks the seek at staging time; between staging and this call a seek can
                // leave one pending.
                pendingSeekTargetMs = null
                pendingSeekFraction = null
                _progress.value = 0f
                queue.complete()
                activeSession = currentSessionKey()
                transportSession = activeSession
                activeOperationId = second.operation
                loaded = second.uri
                lastKnownPositionMs = 0L
                retryPositionMs = 0L
                recoveryBudget.reset()
                onAudioSelectionChanged?.invoke()
                onCurrentAudioOperation?.invoke(second.track, second.uri, second.operation)
                true
            }
        }
        if (!staged) return false
        loadAudio(session, first.track, first.uri, first.operation)
        return true
    }

    // Queue mutations close the experimental second MediaItem before using the normal queue rules.
    override fun repeat() { qaTimeline?.discardLocalQaPair(); clearPendingUpcoming(); queue.repeat() }
    override fun shuffle() { qaTimeline?.discardLocalQaPair(); clearPendingUpcoming(); queue.shuffle() }
    override fun move(from: Int, to: Int) { qaTimeline?.discardLocalQaPair(); clearPendingUpcoming(); queue.move(from, to) }
    override fun clearUpcoming() { qaTimeline?.discardLocalQaPair(); clearPendingUpcoming(); queue.clearUpcoming() }
    override fun enqueue(track: Track): String? {
        qaTimeline?.discardLocalQaPair()
        clearPendingUpcoming()
        return queue.enqueue(track)
    }
    override fun remove(index: Int) { qaTimeline?.discardLocalQaPair(); clearPendingUpcoming(); queue.remove(index) }

    private fun SessionKey.key(): String = "$queueGeneration|$entryId|$trackId"

    private fun currentResumeMs(): Long =
        pendingSeekTargetMs ?: transport.resumePositionMs.coerceAtLeast(0L).takeIf { it > 0L }
            ?: lastKnownPositionMs

    /**
     * Transient network faults and a decoder released by the OS are retried in place with the same
     * URL and temporal position before any URL rotation. This mirrors Prism's NetworkRetry/decoder
     * recovery and keeps a brief tunnel/background loss from spending the two-attempt URL budget.
     */
    private fun retryInPlace(
        session: SessionKey,
        track: Track,
        uri: String,
        delayMs: Long,
        resumeMs: Long,
    ): Boolean {
        if (resolving?.isActive == true) return true
        resolving = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (!session.isCurrent()) return@launch
            loadAudio(session, track, uri)
            if (resumeMs > 0L) transport.seekTo(resumeMs)
            recoveryPendingStabilitySession = session
            recoveryPendingStabilityTargetMs = resumeMs
            clearRecoveryNotice()
            apply()
        }
        return true
    }

    // At most two coordinated app recoveries per incident. The loop only runs more than once when
    // resolving one failed URL produced no usable URL; a loaded URL returns to the transport and
    // the next playback failure starts the next (budgeted) attempt.
    private fun recoverStream(overrideStatus: Int? = null): Boolean {
        val current = queue.playback.value
        if (current.queue.isEmpty() || current.phase == PlaybackPhase.Failed || current.phase == PlaybackPhase.Ended) {
            return false
        }
        val status = overrideStatus ?: transport.failureHttpStatus
        val stage = if (overrideStatus != null) PlaybackFailureStage.Network else transport.failureStage
        transport.videoStreams?.let { return recoverVideoStream(it, status) }
        if (overrideStatus == null && status == 0) {
            val resumeMs = currentResumeMs()
            val session = activeSession ?: currentSessionKey()
            val uri = loaded
            if (session != null && uri != null) {
                if (stage == PlaybackFailureStage.Network &&
                    networkRetryAttempts < NETWORK_RETRY_BACKOFF_MS.size &&
                    uri.startsWith("https://", ignoreCase = true)
                ) {
                    val attempt = ++networkRetryAttempts
                    if (retryInPlace(session, current.track, uri, networkRetryDelayMs(attempt).coerceAtLeast(0L), resumeMs)) {
                        return true
                    }
                }
                if (stage == PlaybackFailureStage.Decoder && decoderRetryAttempts < DECODER_RETRY_LIMIT) {
                    val attempt = ++decoderRetryAttempts
                    if (retryInPlace(session, current.track, uri, decoderRetryDelayMs(attempt).coerceAtLeast(0L), resumeMs)) {
                        return true
                    }
                }
            }
        }
        val recover = recoverUri ?: return failOrAdvance(activeSession ?: currentSessionKey())
        val failedUri = loaded?.takeIf {
            it.startsWith("https://", ignoreCase = true) ||
                it.startsWith("file://", ignoreCase = true) ||
                it.startsWith("content://", ignoreCase = true)
        } ?: return failOrAdvance(activeSession ?: currentSessionKey())
        val resumeMs = currentResumeMs()
        val durationMs = transport.durationMs
        val localMissing = !failedUri.startsWith("https://", ignoreCase = true) &&
            status == 0 && stage == PlaybackFailureStage.Unknown
        val disposition = if (localMissing) RecoveryDisposition.Recover else recoveryDisposition(
            httpStatus = status,
            failedWasRangeRequest = transport.failureWasRangeRequest,
            resumePositionMs = resumeMs,
            durationMs = durationMs,
            stage = stage
        )
        if (disposition == RecoveryDisposition.EndOfStream) {
            handleEndOfStream()
            return true
        }
        if (disposition != RecoveryDisposition.Recover) return failOrAdvance(activeSession ?: currentSessionKey())
        if (resolving?.isActive == true) return true
        val session = activeSession ?: currentSessionKey() ?: return false
        val failedOp = transport.failureOperationId
        if (overrideStatus == null && failedOp != 0L && failedOp != activeOperationId) return false
        val retryAfter = transport.failureRetryAfterMs?.coerceAtLeast(0L)
        if ((status == 429 || status == 503) && retryAfter != null && retryAfter > RecoveryMaxRetryAfterMs) {
            return failOrAdvance(session)
        }
        val firstAttempt = recoveryBudget.nextAttempt(session.key()) ?: return failOrAdvance(session)
        val operation = activeOperationId
        val started = System.nanoTime()
        if (BuildConfig.QA_AUDIT) runCatching {
            android.util.Log.i(QaAudit.TAG, "seek-recovery generation=${session.queueGeneration} occurrence=${current.index} " +
                "op=$operation targetMs=$resumeMs attempt=$firstAttempt stage=$stage http=$status")
        }
        clearRecoveryNotice()
        recoveryPendingStabilitySession = null
        onUriRejected?.invoke(current.track, failedUri)
        synchronized(prefetchedUris) {
            prefetchedUris.remove(current.track.id)
        }
        invalidatePrefetchedUri(failedUri)
        scheduleRecoveryNotice(session)
        resolving = scope.launch {
            var attempt = firstAttempt
            var lastFailedUri: String = failedUri
            try {
                while (true) {
                    if (!session.isCurrent()) return@launch
                    val delayMs = recoveryDelayMs(attempt, status, retryAfter).coerceAtLeast(0L)
                    if (delayMs > 0L) delay(delayMs)
                    if (!session.isCurrent()) return@launch
                    val uri = recover(current.track, lastFailedUri, attempt)
                    if (!session.isCurrent()) return@launch
                    if (BuildConfig.QA_AUDIT) runCatching {
                        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                        android.util.Log.i(QaAudit.TAG, "seek-resolution op=$operation attempt=$attempt durationMs=$elapsedMs " +
                            "result=${if (uri == null) "unavailable" else "resolved"}")
                    }
                    if (uri != null) {
                        // Capture before load() resets the transport's position and seek target.
                        val target = currentResumeMs()
                        loadAudio(session, current.track, uri)
                        if (target > 0L) transport.seekTo(target)
                        recoveryPendingStabilitySession = session
                        recoveryPendingStabilityTargetMs = target
                        clearRecoveryNotice()
                        apply()
                        return@launch
                    }
                    val next = recoveryBudget.nextAttempt(session.key()) ?: break
                    attempt = next
                    lastFailedUri = loaded ?: lastFailedUri
                }
                if (session.isCurrent()) failOrAdvance(session)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            }
        }
        return true
    }

    // Video mode: a 403/410 re-resolves both URLs once and rebuilds the merged source at the user's target. When that
    // retry fails too (or nothing could be resolved), playback drops to audio-only at the same position if an audio URL
    // exists, else the track becomes unavailable.
    private fun recoverVideoStream(failed: YtmVideoStreams, status: Int): Boolean {
        val current = queue.playback.value
        if (current.queue.isEmpty() || current.phase == PlaybackPhase.Failed || current.phase == PlaybackPhase.Ended) return false
        val retryFailed = recoveredVideo == failed
        val recover = recoverVideo
        debugLog { "recoverVideoStream status=$status retryFailed=$retryFailed rejected=${rejectedClientsFor()} failedC=${googleVideoClient(failed.videoUrl)}/${failed.audioUrl?.let(::googleVideoClient)}" }
        if (!retryFailed && (recover == null || (status != 403 && status != 410))) return false
        val session = activeSession ?: currentSessionKey() ?: return false
        if (!retryFailed && recoveryBudget.nextAttempt(session.key()) == null) return false
        if (resolving?.isActive == true) return true
        val resumeMs = currentResumeMs()
        val playing = current.phase == PlaybackPhase.Playing
        resolving = scope.launch {
            val fresh = if (retryFailed || recover == null) null else recover(current.track, failed)
            debugLog { "recoverVideoStream recoveredC=${fresh?.let { googleVideoClient(it.videoUrl) } ?: "null -> failNow or audio fallback"} rejectedNow=${rejectedClientsFor()}" }
            if (!session.isCurrent()) return@launch
            if (fresh != null && transport.loadVideo(fresh, current.track, resumeMs, playing)) {
                recoveredVideo = fresh
                apply()
            } else {
                val audio = failed.audioUrl ?: loaded
                if (audio == null) failNow() else {
                    loadAudio(session, current.track, audio)
                    if (resumeMs > 0L) transport.seekTo(resumeMs)
                    onVideoFallback?.invoke()
                    apply()
                }
            }
        }
        return true
    }

    override fun foreground(active: Boolean) {
        clock?.cancel()
        clock = null
        if (active) clock = scope.launch {
            queue.playback.collectLatest { state ->
                while (state.playing) {
                    publishPosition()
                    delay(250)
                }
            }
        }
    }

    /**
     * Installs a selection and starts it — or does nothing, when the queue did not take it.
     *
     * The queue refuses what cannot be played: an entry id that is no longer in the queue, a list
     * with nothing available, a selection of nothing at all. Restarting anyway rewound the track that
     * was playing to 0:00, and — worse — a source that no longer resolves failed it inside the call,
     * consuming the reason the caller had just stamped and closing the entry as replaced by a command
     * that replaced nothing. The new generation is what tells the two apart.
     *
     * The preparation of the selection runs from [SimulatedPlaybackEngine.onSelectionAccepted], inside
     * the install and before the new state becomes visible: it is not done here, because a command the
     * queue refuses must not move the position or a restore target the track that is playing still
     * owes.
     */
    private inline fun installAndStart(install: () -> Unit) {
        val before = queue.playback.value.queueGeneration
        install()
        if (queue.playback.value.queueGeneration != before) restart()
    }

    /** Clears what belonged to the previous selection. Runs inside the install, before it publishes. */
    private fun prepareForSelection() {
        // In this order, and only in this order: everything that belongs to the entry that is
        // leaving is cleared while it still cannot be seen, then the fraction, then the notice —
        // because clearing the notice publishes, and each of those two writes wakes the collectors
        // that save the checkpoint.
        forgetSelectionState()
        cancelFade()
        _progress.value = 0f
        clearRecoveryNotice()
    }

    override fun play(tracks: List<Track>, track: Track?) =
        installAndStart { queue.play(tracks, track) }

    override fun playEntries(entries: List<TrackEntry>, entryId: String?) =
        installAndStart { queue.playEntries(entries, entryId) }

    override fun playQueued(entryId: String) = installAndStart { queue.playQueued(entryId) }

    override fun next() {
        // The same order as `prepareForSelection`, and for the same reason.
        forgetSelectionState()
        cancelFade()
        _progress.value = 0f
        clearRecoveryNotice()
        queue.next()
        restart()
    }

    override fun previous() {
        // The old transport can still display its final position during the next resolution.
        val selectedPosition = if (transportOwnsSelection()) transport.positionMs else 0L
        // Same order as `next()`: what the leaving entry owed is gone before anything publishes.
        forgetSelectionState()
        cancelFade()
        _progress.value = 0f
        clearRecoveryNotice()
        // The queue's own 3 s rule reads its simulated position, so it gets the selected position.
        queue.seek(if (selectedPosition < 3000) 0f else 1f)
        queue.previous()
        restart()
    }

    private data class PendingRestore(val entryId: String, val fraction: Float, val positionMs: Long? = null)

    private var pendingRestore: PendingRestore? = null

    fun restorePaused(tracks: List<Track>, index: Int, fraction: Float) {
        // The acceptance the queue applies, checked before anything is torn down: a list with
        // nothing available used to destroy the session that was still playing, leave the queue
        // untouched and then read an entry from it that was not there.
        if (tracks.none { it.available }) return
        beginIntentionalSelection()
        resolving?.cancel()
        loaded = null
        cancelFade()
        val clamped = fraction.coerceIn(0f, 0.99f)
        // The queue publishes inside the call, so the fraction has to be the one the restored entry
        // will show: written after it, the checkpoint read that entry carrying the fraction of the
        // one before it. What was owed by the entry being replaced is already gone —
        // `beginIntentionalSelection` above clears both halves.
        _progress.value = clamped
        queue.restorePaused(tracks, index, clamped)
        pendingRestore = clamped.takeIf { it > 0.005f }?.let { PendingRestore(queue.playback.value.entryId, it) }
    }

    internal fun relativeSeekFraction(deltaSeconds: Int): Float? {
        val state = queue.playback.value
        if (!state.hasStarted) return null
        val ownedDuration = if (transportOwnsSelection()) transport.durationMs.takeIf { it > 0L } else null
        val duration = ownedDuration ?: state.track.seconds.takeIf { it > 0 }?.times(1_000L) ?: return null
        val position = unresolvedCheckpointPosition(state.entryId)
            ?: if (ownedDuration != null) transport.positionMs else (progress.value * duration).toLong()
        val target = (position + deltaSeconds * 1_000L).coerceIn(0L, duration)
        return target.toFloat() / duration.toFloat()
    }

    internal fun orderForCheckpoint(): List<String> = queue.orderForCheckpoint()

    internal fun unresolvedCheckpointPosition(entryId: String): Long? {
        val current = queue.playback.value
        if (current.queue.isEmpty() || current.entryId != entryId) return null
        return pendingRestore?.takeIf { it.entryId == entryId }?.positionMs ?: pendingSeekTargetMs
    }

    internal fun resetForAccountChange() {
        beginIntentionalSelection()
        resolving?.cancel()
        invalidatePrefetch()
        activeOperationId = 0L
        activeSession = null
        loaded = null
        transport.clearSession()
        queue.resetForAccountChange()
        _progress.value = 0f
    }

    internal fun restoreCheckpoint(
        entries: List<TrackEntry>, selected: String, fraction: Float, positionMs: Long?,
        repeat: RepeatMode, shuffled: Boolean, canonicalOrder: List<String>
    ) {
        if (entries.none { it.id == selected }) return
        resetForAccountChange()
        val clamped = fraction.coerceIn(0f, 0.99f)
        // Install the exact target before publishing the paused queue: the checkpoint
        // collector may persist it before a MediaItem is loaded and duration exists.
        pendingRestore = PendingRestore(selected, clamped, positionMs)
        _progress.value = clamped
        queue.restoreCheckpoint(entries, selected, clamped, repeat, shuffled, canonicalOrder)
    }

    override fun toggle() {
        qaTimeline?.discardLocalQaPair()
        if (queue.playback.value.phase == PlaybackPhase.Failed) {
            // Explicit retry is the only failed-state action that renews the budget; the failed
            // target is intentionally kept so the user resumes from the same point.
            recoveryBudget.reset()
            recoveryPendingStabilitySession = null
            clearRecoveryNotice()
            // A retry that is answered by the verdicts of the attempt that just failed is not a
            // retry: the app owns a cached miss and the source cooldowns, and both must go.
            onExplicitRetry?.invoke()
        }
        val ownsTransport = transportOwnsSelection()
        if (_progress.value >= 1f && ownsTransport) transport.seekTo(0)
        val needsLoad = loaded == null || !ownsTransport || queue.playback.value.phase == PlaybackPhase.Failed
        queue.toggle()
        // A deliberate pause ends the start: nothing is waiting for a stream any more.
        if (!queue.playback.value.playing) clearStartWatchdog()
        if (queue.playback.value.playing && needsLoad && resolving?.isActive != true) restart() else apply()
    }

    override fun seek(fraction: Float) {
        qaTimeline?.discardLocalQaPair()
        pendingRestore = null
        cancelFade()
        val clamped = fraction.coerceIn(0f, 1f)
        val duration = transport.durationMs.takeIf { transportOwnsSelection() } ?: 0L
        val trackDuration = queue.playback.value.track.seconds.takeIf { it > 0 }?.times(1_000L)
        val target = when {
            clamped == 0f -> 0L
            duration > 0L -> (clamped * duration).toLong()
            trackDuration != null -> (clamped * trackDuration).toLong()
            else -> null
        }
        // The target belongs to the fraction that is about to be published, so it is written
        // first. Published before it, the checkpoint paired the new fraction with the position the
        // previous seek was still reaching — the resume landed there, not where the listener asked.
        if (target != null) {
            pendingSeekTargetMs = target
            pendingSeekFraction = null
            lastKnownPositionMs = target
            if (recoveryPendingStabilitySession != null) {
                recoveryPendingStabilityTargetMs = target
            }
        } else {
            // No target this time, so the previous one must not outlive it: the checkpoint asks with
            // `unresolvedCheckpointPosition`, and it answers with whatever target is still pending.
            pendingSeekTargetMs = null
            pendingSeekFraction = clamped
        }
        queue.seek(clamped)
        _progress.value = clamped
        if (target != null) {
            if (resolving?.isActive != true) transport.seekTo(target)
        } else {
            publishPosition()
        }
    }

    // Loads the current track's URI (or rewinds it when it is already loaded) and applies the phase.
    // Entry ids repeat across queues (e.g. "play:0"), so the loaded URI is the identity.
    // Resolution may hit the network, so a newer restart cancels a pending one.
    private fun restart() {
        resolving?.cancel()
        prefetchJob?.cancel()
        fadeJob?.cancel()
        fadeJob = null
        val current = queue.playback.value
        if (current.queue.isEmpty() || current.phase == PlaybackPhase.Ended) {
            activeSession = currentSessionKey()
            return apply()
        }
        val session = SessionKey(current.queueGeneration, current.entryId, current.track.id)
        activeSession = session
        if (pendingRestore?.entryId != current.entryId) pendingRestore = null
        transport.pause()
        // Resolution can take seconds. Until it produces a stream, the selection is preparing:
        // the controls used to show a pause button over a position stuck at 0:00. The phase keeps
        // the user's intent, so this is reported separately instead of pretending to be playing.
        val preparing = current.phase == PlaybackPhase.Playing && !transportOwnsSelection()
        val preparingTokenForThisResolution = ++preparingToken
        if (preparing) queue.setPreparing(true)
        // A start asks the player instead of inheriting the answer: the callback only reports
        // transitions, and a load that begins on a player which never left its state emits none.
        queue.setAudible(transport.audible)
        // A start that never produces a stream has no transport-level watchdog to catch it: that one
        // only arms once a URL is loaded, which is exactly what a hanging resolution never reaches.
        armStartWatchdog(session, current.phase == PlaybackPhase.Playing)
        resolving = scope.launch {
            try {
                val identity = prefetchIdentity()
                val cachedUri = synchronized(prefetchedUris) {
                    prefetchedUris[current.track.id]?.takeIf { entry ->
                        entry.expiresAtMs > System.currentTimeMillis() &&
                            entry.identity == identity &&
                            canReusePrefetched(current.track)
                    }?.uri
                }
                val uri = cachedUri ?: uriFor(current.track)
                // Resolution may suspend; never let the restore target follow a newer entry.
                if (!session.isCurrent()) return@launch
                val restore = pendingRestore?.takeIf { it.entryId == session.entryId }
                var pairedQa = false
                if (uri != null && uri == loaded && loaded != null) {
                    transportSession = session
                    onCurrentAudioOperation?.invoke(current.track, uri, activeOperationId)
                    val target = pendingSeekTargetMs ?: retryPositionMs.takeIf { it > 0L } ?: 0L
                    pendingSeekTargetMs = target
                    transport.seekTo(target)
                    retryPositionMs = 0L
                } else {
                    loaded = uri
                    if (uri == null) {
                        activeOperationId = 0L
                        queue.fail()
                    } else {
                        pairedQa = loadQaLocalPair(session, uri)
                        if (!pairedQa) {
                            if (!session.isCurrent()) return@launch
                            loadAudio(session, current.track, uri)
                        }
                    }
                }
                if (restore != null && uri != null) {
                    val estDurationMs = current.track.seconds.coerceAtLeast(1) * 1_000L
                    val target = restore.positionMs ?: (restore.fraction * estDurationMs).toLong()
                    pendingSeekTargetMs = target
                    transport.seekTo(target)
                    pendingRestore = null
                } else if (restore == null) {
                    val target = pendingSeekTargetMs ?: retryPositionMs.takeIf { it > 0L }
                    if (uri != null && target != null && target > 0L) transport.seekTo(target)
                    retryPositionMs = 0L
                }
                apply()
                if (uri != null && !pairedQa) scheduleNextPrefetch(current)
            } finally {
                // A newer selection may already be preparing; only its own resolution may clear it.
                if (preparingTokenForThisResolution == preparingToken) queue.setPreparing(false)
            }
        }
    }

    private fun scheduleNextPrefetch(current: Playback) {
        if (current.repeat == RepeatMode.One) return
        val nextTrack = current.queue.getOrNull(current.index + 1) ?: return
        if (nextTrack.id == current.track.id) return
        val identity = prefetchIdentity()
        val alreadyFresh = synchronized(prefetchedUris) {
            prefetchedUris[nextTrack.id]?.let { entry ->
                entry.expiresAtMs > System.currentTimeMillis() && entry.identity == identity
            } == true
        }
        if (alreadyFresh) {
            synchronized(prefetchedUris) { prefetchedUris[nextTrack.id]?.uri }?.let { uri ->
                val nextEntryId = current.entryIds.getOrNull(current.index + 1) ?: return
                if (pendingUpcoming?.entryId != nextEntryId || pendingUpcoming?.uri != uri) {
                    val op = ++operationCounter
                    pendingUpcoming = Upcoming(op, nextEntryId, nextTrack.id, uri)
                    transport.setUpcoming(uri, nextTrack, op)
                }
            }
            return
        }
        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            delay(650)
            if (identity != prefetchIdentity()) return@launch
            val resolved = runCatching { (prefetchUriFor ?: uriFor)(nextTrack) }.getOrNull() ?: return@launch
            if (identity != prefetchIdentity()) return@launch
            val nowMs = System.currentTimeMillis()
            val mediaExpiry = prefetchExpiryFor(nextTrack)?.takeIf { it > nowMs }
            val expiresAt = minOf(nowMs + PREFETCH_URI_TTL_MS, mediaExpiry ?: Long.MAX_VALUE)
            synchronized(prefetchedUris) {
                prefetchedUris[nextTrack.id] = PrefetchEntry(resolved, expiresAt, identity)
            }
            val live = queue.playback.value
            val nextEntryId = live.entryIds.getOrNull(live.index + 1) ?: return@launch
            if (live.queue.getOrNull(live.index + 1)?.id != nextTrack.id) return@launch
            val op = ++operationCounter
            pendingUpcoming = Upcoming(op, nextEntryId, nextTrack.id, resolved)
            transport.setUpcoming(resolved, nextTrack, op)
        }
    }

    private companion object {
        const val PREFETCH_URI_TTL_MS = 10L * 60L * 1_000L
        val NETWORK_RETRY_BACKOFF_MS = listOf(500L, 2_000L, 5_000L)
        const val DECODER_RETRY_LIMIT = 2
        const val MAX_CONSECUTIVE_FAILURE_SKIPS = 4
        /**
         * A start that has produced no stream at all in this long is bypassed (lossless skipped).
         * Longer than the resolver's own lossless envelope (2s ladder + 6s compressed), so a slow
         * but healthy resolution is never pre-empted; it exists for a resolution that is genuinely
         * stuck past its own budgets.
         */
        const val START_BYPASS_MS = 8_000L
        /** Additional grace after the bypass before the start is reported as a real failure. */
        const val START_REPORT_MS = 4_000L
    }

    private fun cancelFade() {
        fadeJob?.cancel()
        fadeJob = null
        fadeInPending = false
        transport.setVolume(1f)
    }

    private fun startFadeIn() {
        fadeJob?.cancel()
        fadeInStartedAtMs = fadeClock()
        transport.setVolume(0.15f)
        val durationMs = fadeInDurationMs(crossfadeSeconds)
        fadeJob = scope.launch {
            while (true) {
                delay(32)
                val elapsed = (fadeClock() - fadeInStartedAtMs).coerceAtLeast(0L)
                if (elapsed >= durationMs) {
                    transport.setVolume(1f)
                    fadeInPending = false
                    return@launch
                }
                transport.setVolume(fadeInGain(elapsed, durationMs))
            }
        }
    }

    private fun apply() {
        val phase = queue.playback.value.phase
        if (phase == PlaybackPhase.Playing) {
            // Playback intent may change while the selected item is resolving. The old source
            // remains paused until its replacement is loaded and owns this selection.
            if (!transportOwnsSelection()) return
            if (fadeInPending && crossfadeSeconds > 0) {
                if (fadeJob?.isActive != true) startFadeIn()
            } else {
                fadeJob?.cancel()
                fadeJob = null
                fadeInPending = false
                transport.setVolume(1f)
            }
            transport.play()
        } else {
            // A pause or an error ends the transition; never leave the transport at the
            // fade-in floor until the UI returns.
            fadeJob?.cancel()
            fadeJob = null
            fadeInPending = false
            transport.setVolume(1f)
            transport.pause()
        }
        if (phase == PlaybackPhase.Ended) _progress.value = 1f else publishPosition()
    }

    internal fun publishPosition() {
        if (queue.playback.value.phase == PlaybackPhase.Ended || !transportOwnsSelection()) return
        val duration = transport.durationMs
        val pos = transport.positionMs
        _durationMs.value = duration.coerceAtLeast(0L)
        val pendingFraction = pendingSeekFraction
        if (pendingFraction != null && duration > 0L) {
            val target = (pendingFraction * duration).toLong()
            pendingSeekFraction = null
            pendingSeekTargetMs = target
            if (recoveryPendingStabilitySession != null) recoveryPendingStabilityTargetMs = target
            transport.seekTo(target)
        }
        val pending = pendingSeekTargetMs
        if (pending != null && resolving?.isActive != true && seekTargetReached(pos, pending)) pendingSeekTargetMs = null
        // A failed ExoPlayer can expose position 0 even after reaching the seek. Keep the last
        // positive observed position as a resume fallback; an explicit seek to zero still sets it.
        if (pos > 0L && pendingSeekTargetMs == null) lastKnownPositionMs = pos
        if (pos >= 1_000L && queue.playback.value.playing) consecutiveFailureSkips = 0
        _progress.value = if (duration > 0) (pos / duration.toFloat()).coerceIn(0f, 1f) else 0f
        val stable = recoveryPendingStabilitySession
        if (stable != null && activeSession == stable && queue.playback.value.phase == PlaybackPhase.Playing) {
            val target = recoveryPendingStabilityTargetMs
            val reachedEndTarget = duration > 0L && target >= duration - RecoveryStabilityAdvanceMs
            val advanced = pos >= target + RecoveryStabilityAdvanceMs
            if (advanced || (reachedEndTarget && pos >= target - RecoverySeekToleranceMs)) {
                recoveryPendingStabilitySession = null
                recoveryBudget.markStable(stable.key())
                networkRetryAttempts = 0
                decoderRetryAttempts = 0
                recoveredVideo = null
            }
        }
        applyCrossfadeEnvelope(pos, duration)
    }

    private fun applyCrossfadeEnvelope(positionMs: Long, durationMs: Long) {
        val cfSec = crossfadeSeconds
        if (cfSec <= 0 || fadeInPending) return
        val cfMs = cfSec * 1_000L
        if (durationMs > cfMs * 2L && positionMs > 0L) {
            val remaining = durationMs - positionMs
            if (remaining in 1L..cfMs) {
                val vol = (remaining.toFloat() / cfMs.toFloat()).coerceIn(0.05f, 1f)
                transport.setVolume(vol)
            } else if (remaining > cfMs) {
                transport.setVolume(1f)
            }
        }
    }
}
