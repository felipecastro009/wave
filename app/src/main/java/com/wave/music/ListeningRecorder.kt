// SPDX-License-Identifier: GPL-3.0-or-later
package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * What the listening collector needs from the UI-side model while one is attached.
 *
 * Only the pieces that live with the account and the interface: the authorization the entry opened
 * with, whether history may leave the device, the account's cloud queue and Last.fm. The row itself
 * does not depend on any of it — a listen that happens with the UI gone is still written.
 */
internal interface ListeningHooks {
    /** The account the entry opened under, captured at `begin` and used at the close. */
    fun listeningAuthorization(): SyncSessionGrant? = null
    /** Whether the account asked for listening history to reach the cloud, read at `begin`. */
    fun listeningHistoryEnabled(): Boolean = false
    /** Hands the closed entry to the account's queue. Nothing happens without a model. */
    suspend fun onListeningPublished(outcome: ListeningSessionOutcome, authorization: SyncSessionGrant?) = Unit
    /** Last.fm, when there is a model with a session to scrobble through. */
    fun onListenedThrough(track: Track, startedAtMs: Long) = Unit
}

/**
 * The listening collector: one playback entry in, one `play_events` row out.
 *
 * It belongs to the process-scoped runtime, not to the ViewModel, and that is the whole point. The
 * runtime keeps the engine, the queue and the service alive when the activity goes away — playback
 * continues in the background — and a collector owned by the ViewModel died with it: the open entry
 * never closed and nothing that played afterwards was recorded. What the collector needs from the
 * model arrives through [hooks], which are read on every use and are simply absent when no UI is
 * attached; the row, the history and the statistics do not depend on them.
 *
 * The ordering fact that cost two defects is preserved, with the limit the second review found: the
 * runtime's scope is `Dispatchers.Main.immediate`, so a read of the playback state written inside an
 * install resumes this collector *during* the install, on the same thread — while the collector is
 * not suspended. The state is a `StateFlow` and the combine hands it over through a rendezvous
 * channel, so a row this collector is busy writing holds the new state back; by the time it reads it,
 * the engine may already be on a later queue. That is why the entry's context is captured at `begin`
 * and why a reason is bound to the entry the *engine* shows, not to the one the collector still has.
 *
 * The same limit has one consequence this class does not fix: a `StateFlow` conflates, so two queue
 * installs that happen while the collector is writing a row leave only the last one to be read, and
 * the entry of the first is not recorded at all. It needs a listener replacing the queue inside the
 * milliseconds of a row write; it is declared in `docs/PROJECT.md` instead of guessed at.
 *
 * Two facts the collector keeps apart, on purpose: the milestone says the destinations may be written;
 * the close says why the entry ended. Merging them was what kept every entry from ever learning why it
 * ended.
 */
internal class ListeningRecorder(
    private val scope: CoroutineScope,
    private val engine: PlaybackController,
    private val library: LibraryDao,
    private val stats: MonthlyPlayStats,
    private val privateSession: () -> Boolean,
    private val playingFromRoute: () -> String?,
    /** The origin an entry was installed with, read at `begin`; process-scoped, like the queue. */
    private val entryOrigin: (Long, String) -> EntryOrigin,
    /** The account the entry belongs to, with or without a model attached. */
    private val accountScope: () -> String,
    /**
     * The clock that measures the seconds listened. Monotonic in the app; the wall clock is only
     * used for the timestamps the entry is filed with.
     */
    private val clock: () -> Long = System::currentTimeMillis,
    private val hooks: () -> ListeningHooks?
) {
    private val session = ListeningSessionTracker()
    private val sessions = ListeningSessions()
    private var lastEndedTrackId: String? = null
    private var eventsSincePrune = 0

    /**
     * The entries the listener left early enough to count against the track.
     *
     * Read by the autoplay, which must not put a track the listener keeps skipping back in the queue.
     * It lives here because it is part of the same ledger: the close is what writes it.
     */
    private val _earlySkippedIds = MutableStateFlow<Set<String>>(emptySet())
    val earlySkippedIds: StateFlow<Set<String>> = _earlySkippedIds.asStateFlow()

    /**
     * What the caller knows about the entry that is about to end, consumed once by the close.
     *
     * The state cannot tell a manual advance at 99 % from a track heard to the end; the code that
     * asked for the change can. It is an atomic because the close runs in the collector while the
     * request may come from anywhere the UI can call from.
     *
     * The entry it belongs to travels with it. A stamp with no owner outlives the call that made it —
     * the entry it was written for can already be closed, and the tracker keeps its id — and the next
     * entry then inherits a reason nobody wrote for it: a queue installed over an entry that was
     * already closed stamped `QUEUE_REPLACED` on a track the listener heard to the end.
     */
    private val pendingEnd = AtomicReference<Pair<String, String>?>(null)

    /**
     * The row the milestone wrote, and the entry that wrote it.
     *
     * Only the milestone opens one: it is the line that exists before the reason does, and it is what
     * [openRowId] answers. The close used to reopen it — every close that wrote a row went through the
     * same assignment — so a listener who skipped into a podcast, or a track that failed, left an id
     * naming a line that already had its reason, and the report read it as still playing.
     *
     * The id alone was not enough. An entry that published at its close — a skip — leaves its id
     * behind, and the next entry that reaches the milestone without writing anything, a private one,
     * took that id for its own: its close rewrote the skipped entry's reason with the reason of an
     * entry whose row does not exist. Bound to the entry, a row can only receive the reason of the
     * entry that opened it.
     */
    @Volatile
    private var openEventRow: Pair<String, Long>? = null

    /**
     * Where the open entry started. Captured at `begin`, never at the close: by then the route may be
     * another one, the account may have changed and the session may be a different one.
     */
    private var openEntry: EntryProvenance? = null

    private var authorization: SyncSessionGrant? = null
    private var historyEnabledAtStart = false

    /** Starts collecting. Safe to call once per process; the runtime owns the single instance. */
    fun start() {
        scope.launch {
            combine(engine.playback, engine.progress, engine.durationMs) { state, fraction, durationMs ->
                Triple(state, fraction, durationMs)
            }.collect { (state, fraction, mediaDurationMs) ->
                val now = System.currentTimeMillis()
                val clockNow = clock()
                if (!state.hasStarted || state.track.isPodcast) {
                    // Close the music entry exactly once when playback stops or enters a podcast;
                    // the podcast itself is not a music listening event.
                    flushActiveSession(now, clockNow)
                    return@collect
                }
                if (state.phase == PlaybackPhase.Failed) {
                    // The engine gave up on this entry: the audio never arrived, or stopped arriving.
                    // Closing here is what lets a failure be told apart from the listener leaving —
                    // and, through `countsAsRejection`, what keeps it from teaching the ranker that
                    // the track was refused.
                    flushActiveSession(now, clockNow)
                    return@collect
                }
                val key = entryKey(state)
                // The same entry can open twice. A source that failed is closed at the failure, and the
                // retry keeps the generation and the id — without the closed check, the listen after a
                // retry was never tracked, and the row of the failure was the only one left.
                if (key != session.entryId || session.isClosed) {
                    flushActiveSession(now, clockNow)
                    // The row belongs to the occurrence that wrote it. A key that repeats — the retry
                    // after a failure, the listener coming back to the same entry — makes
                    // `flushActiveSession` return before it clears this, because the entry it would
                    // close was already closed; the occurrence that came next then reached the
                    // milestone without writing anything (it was private) and rewrote the reason of a
                    // row that was not its own.
                    openEventRow = null
                    session.begin(key, state.track, now, privateSession())
                    authorization = hooks()?.listeningAuthorization()
                    historyEnabledAtStart = hooks()?.listeningHistoryEnabled() ?: false
                    openEntry = provenanceAt(now, state)
                }
                // What counts is sound, not intent: while the stream is being resolved the phase
                // still says playing, and the seconds spent waiting used to be counted as listening.
                session.onProgress(fraction, state.isAudible, now, mediaDurationMs, clockNow)
                if (session.reachedThreshold()) publishMilestone(now, clockNow)
            }
        }
    }

    /**
     * Stamps the reason on the entry that is ending, bound to the entry the engine is showing.
     *
     * Not the entry the collector has open: the two are the same only while the collector keeps up.
     * It suspends on every row it writes, and the state it has not read yet is the one the listener
     * is changing. A stamp written from the session's idea of the entry attached itself to an entry
     * that had already ended, and it was that entry — not the one the listener replaced — that came
     * out as `QUEUE_REPLACED` even though it had been heard to the end.
     */
    fun stamp(reason: String) {
        val state = engine.playback.value
        if (state.queue.isEmpty()) return
        pendingEnd.set(entryKey(state) to reason)
    }

    /** The identity of one listening occurrence, shared with the model's private-session toggle. */
    private fun entryKey(state: Playback): String = state.listeningEntryKey()

    /**
     * `previous()` before the third second seeks to the start, and `next()` at the end of a one-item
     * queue does nothing: the entry is still the same and the stamp belongs to no end. Keeping it
     * would label the *next* end with a skip the listener never made.
     */
    fun dropStampIfTheEntrySurvived() {
        val state = engine.playback.value
        if (state.queue.isEmpty()) return
        // Compared against the engine, not against the collector: the stamp was written for the entry
        // the engine showed, and that is the only one it can describe.
        if (pendingEnd.get()?.first == entryKey(state)) pendingEnd.set(null)
    }

    /**
     * The row of the entry that is still playing, or `null` when the open entry has no row yet.
     *
     * The milestone writes the row before the end, and only the close writes its reason. The report
     * reads rows, so it needs to be told which of them has not ended: a row still open says `UNKNOWN`
     * for the same reason a blank page says nothing. Only the milestone opens a row — a close writes
     * its reason in the same call, so what it writes is never open.
     */
    fun openRowId(): Long? = openEventRow?.second

    /** Which source is delivering the audio of [trackId]; reported once per loaded URI. */
    fun onAudioProvider(trackId: String, source: AudioSourceId?, nowMs: Long) =
        session.onAudioProvider(trackId, source, nowMs, clock())

    /** The session an entry starting at [nowMs], under [accountScope], belongs to. */
    fun sessionIdAt(nowMs: Long, accountScope: String): String = sessions.idAt(nowMs, accountScope)

    /**
     * The listener turned on the private session. Only the entry currently on screen belongs to the
     * interval; a stale pending song left behind by a podcast switch is not retroactively marked.
     */
    fun onPrivateSessionEnabled() {
        val state = engine.playback.value
        if (state.matchesActiveListeningSong(session.entryId)) session.onPrivateModeChanged(true)
    }

    /**
     * The account behind the session changed: the entry that was playing ends here, the reason is the
     * account, and the next moment belongs to whichever account is current then.
     */
    fun onAccountChanged() {
        session.onPrivateModeChanged(true)
        stamp(PlayEndReason.ACCOUNT_CHANGED)
        sessions.reset()
    }

    private suspend fun publish(outcome: ListeningSessionOutcome, reason: String, opensTheRow: Boolean = false) {
        val rejection = countsAsRejection(outcome, reason)
        // No destination is written for an entry that saw any private interval. History and
        // statistics are committed here, not at the first progress, so a later private toggle cannot
        // leave a partial public record behind.
        if (rejection) {
            _earlySkippedIds.value =
                (_earlySkippedIds.value + outcome.track.id).toList().takeLast(64).toSet()
        }
        if (outcome.recordHistory) {
            library.recordPlayback(
                LibraryHistory(
                    outcome.track.id,
                    outcome.track.librarySnapshot(),
                    outcome.firstPlayedAtMs.takeIf { it > 0L } ?: outcome.startedAtMs
                )
            )
        }
        if (outcome.recordStatistics) stats.recordPlay(outcome.track.id)
        if (outcome.playEvent) {
            // Stored as the artist's own spelling; the profile folds it when it reads.
            val artistKey = DiversityEngine.artistCreditText(outcome.track)
            val entry = openEntry
            val rowId = library.insertPlayEvent(
                PlayEventRow(
                    trackId = outcome.track.id,
                    artistKey = artistKey,
                    startedAtMs = outcome.startedAtMs,
                    playedMs = outcome.playedMs,
                    durationMs = outcome.durationMs,
                    completionRatio = outcome.completionRatio,
                    skippedEarly = rejection,
                    repeated = outcome.repeated,
                    hourBucket = hourBucketAt(outcome.startedAtMs),
                    sourceType = if (!outcome.audioFromYoutube) "local_audio" else sourceType(),
                    endReason = reason,
                    playOrigin = entry?.playOrigin.orEmpty(),
                    surface = entry?.surface ?: PlaySurface.UNKNOWN,
                    sessionId = entry?.sessionId.orEmpty(),
                    accountScope = entry?.accountScope.orEmpty(),
                    // Computed from the entry's own track, so it needs no capture at `begin`: unlike
                    // the route and the queue, the track an entry plays does not change while it plays.
                    recordingKey = eventRecordingKey(outcome.track),
                    queuePosition = entry?.queuePosition ?: -1,
                    sourceRank = entry?.sourceRank ?: -1,
                    strategyId = entry?.strategyId?.takeIf { it.isNotBlank() } ?: PlayStrategy.UNKNOWN
                )
            )
            // Open for the entry that just wrote it, and for no other — and only from the milestone:
            // a close writes the reason in the same call, so the line it writes has no "still open".
            if (opensTheRow) openEventRow = session.entryId?.let { it to rowId }
            lastEndedTrackId = outcome.track.id
            if (outcome.scrobble) hooks()?.onListenedThrough(outcome.track, outcome.startedAtMs)
            if (++eventsSincePrune >= 25) {
                eventsSincePrune = 0
                library.prunePlayEvents()
            }
        }
        if (historyEnabledAtStart) hooks()?.onListeningPublished(outcome, authorization)
    }

    /**
     * The milestone: the entry has been heard through, so the destinations are written now. It cannot
     * know why the entry ends — that is the close's job, and it is why the two facts were separated.
     */
    private suspend fun publishMilestone(nowMs: Long, clockMs: Long) {
        val outcome = session.takeMilestone(nowMs, lastEndedTrackId, clockMs) ?: return
        publish(outcome, PlayEndReason.UNKNOWN, opensTheRow = true)
    }

    private suspend fun flushActiveSession(nowMs: Long, clockMs: Long) {
        // Read before the close: it is the entry this close belongs to, and the only one whose row it
        // may edit.
        val closingEntry = session.entryId
        val outcome = session.finish(nowMs, lastEndedTrackId, clockMs) ?: return
        // The state that replaced the entry is what says how it ended, and the stamp is what the
        // caller knew before it ended. Both are read here, once. The stamp is honoured only by the
        // entry it was written for: one left behind by an entry that had already closed is not this
        // entry's reason.
        val stamped = pendingEnd.getAndSet(null)?.takeIf { (entry, _) -> entry == closingEntry }?.second
        val reason = endReasonFor(
            playback = engine.playback.value,
            completionRatio = outcome.completionRatio,
            stamped = stamped
        )
        val row = openEventRow?.takeIf { (entry, _) -> entry == closingEntry }?.second
        openEventRow = null
        sessions.entryClosed(nowMs)
        if (session.milestoneTaken) {
            // The row exists, published at the milestone. Only the reason is written: the numbers stay
            // as they were so the completion rate keeps being comparable with the history that
            // predates this version.
            row?.let { library.setPlayEventEndReason(it, reason) }
            return
        }
        publish(outcome, reason)
    }

    /**
     * The entry's own context, read once when it opens.
     *
     * The route comes from the runtime's own `playingFrom`: the collector runs after the call that
     * installed the queue and declared the source, so what it reads here is that call's declaration,
     * not a later one. The origin and the queue position come from the same moment for the same
     * reason — by the close the queue has moved, and sometimes the tracks in it have too.
     */
    private fun provenanceAt(nowMs: Long, state: Playback): EntryProvenance {
        val account = accountScope()
        val route = playingFromRoute()
        val origin = entryOrigin(state.queueGeneration, state.entryId)
        return EntryProvenance(
            surface = surfaceOf(route),
            playOrigin = playOriginOf(route),
            sessionId = sessions.idAt(nowMs, account),
            accountScope = account,
            strategyId = origin.strategyId,
            sourceRank = origin.sourceRank,
            queuePosition = state.index
        )
    }

    /** The kind of queue the entry was started from, as the old event column records it. */
    private fun sourceType(): String {
        val route = playingFromRoute().orEmpty()
        return when {
            route.startsWith("station/") || route.startsWith("genre/") -> "RADIO"
            route.startsWith("search") -> "SEARCH"
            route.startsWith("playlist/") || route.startsWith("ytm-playlist/") ||
                route.startsWith("ytm-album/") -> "LIBRARY"
            route.isBlank() -> "AUTOPLAY"
            else -> "HOME"
        }
    }
}
