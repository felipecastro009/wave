package com.wave.music

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal enum class SyncPhase { SYNCED, SYNCING, WAITING_CONNECTION, PENDING, SESSION_EXPIRED, REAUTH_REQUIRED, PARTIAL_FAILURE, CONFLICT }

internal data class SyncStatus(
    val phase: SyncPhase,
    val pending: Int,
    val lastSuccessAtMs: Long,
    val lastError: String?
)

private class SyncPermanent(message: String) : IOException(message)

/**
 * The ownerships whose copy the app keeps in step with the account and the person never edits.
 * Kept in one place because the local-edit gate has to tell them apart from a tombstone, which is
 * also a link with sync off but belongs to the person again.
 */
private val copyOwnerships = setOf(PlaylistOwnership.SAVED, PlaylistOwnership.READ_ONLY)
/**
 * The two sides disagree and nobody has answered yet. It carries the account state the question was
 * asked about, so the answer is measured against what the person was shown rather than against
 * whatever the account looks like when they click.
 */
private class SyncConflict(val reference: ChoiceReference? = null) : IOException("conflict")
private class SyncTemporary(message: String) : IOException(message)
private class SyncUnknownResult : IOException(SYNC_RESULT_UNKNOWN)

/**
 * The account changed the playlist between the decision to push and the push itself.
 *
 * It is not a failure of the write and not an unconfirmed one: nothing was written. What has to
 * happen is a new decision, made against what the account holds now.
 */
private class SyncRemoteMovedDuringPush : IOException("Playlist changed while syncing")

/** Outcome of an explicit, user-approved removal of one track from a remote playlist. */
internal sealed interface RemoteTrackRemoval {
    data object Removed : RemoteTrackRemoval
    data object SignedOut : RemoteTrackRemoval
    data object NotFound : RemoteTrackRemoval
    data object Rejected : RemoteTrackRemoval

    /** A local playlist owns this remote id; the removal belongs in that playlist, not the remote copy. */
    data class ManagedLocally(val localPlaylistId: Long) : RemoteTrackRemoval
    data object Failed : RemoteTrackRemoval
}

/**
 * Which rows of a playlist a removal means.
 *
 * The occurrence id when the caller has one, the video id otherwise. It is a function of its own
 * because the answer decides whether a destructive edit is safe: a playlist may hold the same video
 * twice — reading the pages whole is what made that visible — and matching by video then means both
 * copies. The caller refuses a match longer than one rather than sending it.
 */
internal fun removalTargets(
    entries: List<ManagedPlaylistEntry>,
    videoId: String,
    setVideoId: String?
): List<ManagedPlaylistEntry> =
    if (setVideoId != null) entries.filter { it.setVideoId == setVideoId }
    else entries.filter { it.videoId == videoId }

/** Outcome of an explicit, user-chosen addition of one track to a remote playlist. */
internal sealed interface RemoteTrackAddition {
    data object Added : RemoteTrackAddition
    data object SignedOut : RemoteTrackAddition
    data object Rejected : RemoteTrackAddition

    /** A local playlist owns this remote id; the addition belongs in that playlist, not the remote copy. */
    data class ManagedLocally(val localPlaylistId: Long) : RemoteTrackAddition
    data object Failed : RemoteTrackAddition
}

/**
 * Durable, account-scoped outbox worker. Every network mutation is first written to Room, so a
 * process death or a temporary outage cannot silently lose the user's intent. A single worker
 * serializes mutations (protecting dependent playlist operations) and retries with bounded backoff.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SyncController(
    private val scope: CoroutineScope,
    private val dao: SyncDao,
    private val accountScope: StateFlow<String>,
    private val signedIn: StateFlow<Boolean>,
    private val autoSyncEnabled: (String) -> Boolean = { true },
    private val session: YouTubeMusicSession?,
    private val historyEnabled: (String) -> Boolean,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val onRemoteLibraryChanged: () -> Unit = {},
    /** A like the account refused for good, by video id. The local copy has to follow. */
    private val onLikeRejected: (String) -> Unit = {},
    private val onWakeRequested: () -> Unit = {},
    private val networkAllowed: () -> Boolean = { !WaveOfflineNetwork.enabled },
    private val syncHttp: okhttp3.OkHttpClient = AUTH_HTTP,
    /**
     * Answers the account on behalf of the network. Null in production; tests pass a transport that
     * answers on purpose, which is the only way to exercise a sequence — the account changing while
     * a conflict dialog is open, a page that differs between two reads — without waiting for it to
     * happen.
     */
    private val remoteOverride: ((SyncSessionGrant) -> SyncApi)? = null
) {
    private val syncClient by lazy {
        val singleDispatch = syncHttp.newBuilder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                if (request.tag(SyncSingleDispatch::class.java)?.acquire() == false) throw SyncUnknownResult()
                chain.proceed(request)
            }.build()
        InnerTubeClient(singleDispatch, region = { YtClientIdentity.catalogRegion() })
    }
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val _running = MutableStateFlow(false)
    private val _lastSuccess = MutableStateFlow(0L)
    private val _lastError = MutableStateFlow<String?>(null)
    private var worker: Job? = null

    val pendingCount: StateFlow<Int> = accountScope.flatMapLatest { dao.pendingCount(it) }
        .stateIn(scope, SharingStarted.Eagerly, 0)

    val links: StateFlow<List<PlaylistSyncRow>> = accountScope.flatMapLatest { dao.observeLinks(it) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val conflicts: StateFlow<List<PlaylistSyncRow>> = accountScope.flatMapLatest { dao.observeLinks(it) }
        .map { rows -> rows.filter { it.lastError == CONFLICT } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val authorizationStatus = combine(signedIn, session?.syncAuthorized ?: MutableStateFlow(false)) { signed, authorized ->
        signed to authorized
    }

    val status: StateFlow<SyncStatus> = combine(
        pendingCount, authorizationStatus, _running, _lastSuccess, _lastError
    ) { pending, (signed, authorized), running, last, error ->
        val phase = when {
            !signed -> SyncPhase.WAITING_CONNECTION
            !authorized -> SyncPhase.REAUTH_REQUIRED
            pending > 0 && running -> SyncPhase.SYNCING
            error == CONFLICT || error == "TRUNCATED" -> SyncPhase.CONFLICT
            error == "SESSION_EXPIRED" -> SyncPhase.SESSION_EXPIRED
            error != null -> SyncPhase.PARTIAL_FAILURE
            pending > 0 -> SyncPhase.PENDING
            else -> SyncPhase.SYNCED
        }
        SyncStatus(phase, pending, last, error)
    }.stateIn(scope, SharingStarted.Eagerly, SyncStatus(SyncPhase.WAITING_CONNECTION, 0, 0L, null))

    fun start() {
        if (worker?.isActive == true) return
        scope.launch {
            accountScope.collectLatest { account ->
                val meta = dao.meta(account)
                _lastSuccess.value = meta?.lastSuccessAtMs ?: 0L
                _lastError.value = meta?.lastError
                wake.trySend(Unit)
            }
        }
        scope.launch { signedIn.collect { wake.trySend(Unit) } }
        worker = scope.launch(Dispatchers.IO) {
            while (isActive) {
                if (!processNext()) {
                    withTimeoutOrNull(30_000L) { wake.receive() }
                }
            }
        }
    }

    fun wake() {
        wake.trySend(Unit)
        runCatching { onWakeRequested() }
    }

    /** Used by the WorkManager drainer: process currently due rows without starting the polling loop. */
    suspend fun drainDue(maxOperations: Int = 100) {
        repeat(maxOperations) { if (!processNext()) return }
    }

    suspend fun enqueueLike(track: Track, liked: Boolean): Boolean {
        if (!track.id.startsWith(YTM_PREFIX)) return false
        return enqueueLikeId(track.id.removePrefix(YTM_PREFIX), liked)
    }

    private fun grant(): SyncSessionGrant? = session?.syncAuthorization()

    private fun valid(expected: SyncSessionGrant): Boolean = grant() === expected

    private fun owns(expected: SyncSessionGrant, link: PlaylistSyncRow): Boolean =
        valid(expected) && expected.accountScope == link.accountScope

    suspend fun enqueueLikeId(videoId: String, liked: Boolean, expected: SyncSessionGrant? = grant()): Boolean =
        videoId.isNotBlank() && enqueueIntent(SyncKind.LIKE, videoId, liked, expected)

    suspend fun enqueueAlbum(albumId: String, liked: Boolean, expected: SyncSessionGrant? = grant()): Boolean =
        albumId.isNotBlank() && enqueueIntent(SyncKind.ALBUM, albumId, liked, expected)

    suspend fun enqueueArtist(channelId: String, follow: Boolean, expected: SyncSessionGrant? = grant()): Boolean =
        channelId.startsWith("UC") && enqueueIntent(SyncKind.ARTIST, channelId, follow, expected)

    private suspend fun enqueueIntent(kind: String, target: String, value: Boolean, auth: SyncSessionGrant?): Boolean {
        if (auth == null || !valid(auth)) return false
        dao.cancelPending(auth.accountScope, kind, target)
        if (!valid(auth)) return false
        dao.insertOutbox(SyncOutboxRow(
            accountScope = auth.accountScope, kind = kind, targetId = target,
            value = value.toString(), createdAtMs = now()
        ))
        wake()
        return true
    }

    suspend fun cancelPendingHistory() {
        val auth = grant() ?: return
        dao.cancelKind(auth.accountScope, SyncKind.HISTORY)
    }

    suspend fun enqueueHistory(outcome: ListeningSessionOutcome, auth: SyncSessionGrant): Boolean =
        processMutex.withLock { enqueueHistoryLocked(outcome, auth) }

    private suspend fun enqueueHistoryLocked(outcome: ListeningSessionOutcome, auth: SyncSessionGrant): Boolean {
        if (!recoverAbandonedClaimsLocked(auth)) return false
        val account = auth.accountScope
        if (!autoSyncEnabled(account) || !historyEnabled(account)) return false
        if (!SyncHistoryPolicy.eligible(outcome, syncEnabled = true)) return false
        val entry = outcome.entryId
        if (dao.hasSafetyHold(account, 0, entry) || dao.pendingFor(account, SyncKind.HISTORY, entry) != null || !valid(auth)) return false
        dao.insertOutbox(SyncOutboxRow(
            accountScope = account, kind = SyncKind.HISTORY, targetId = entry,
            value = historyValue(outcome.track.id.removePrefix(YTM_PREFIX), outcome.playedMs),
            createdAtMs = now()
        ))
        wake()
        return true
    }

    /** Links an unowned local playlist for automatic private publication when sync is enabled. */
    suspend fun ensureLocalPlaylistLinked(localPlaylistId: Long): Boolean {
        val auth = grant() ?: return false
        return ensureLocalPlaylistLinked(localPlaylistId, auth)
    }

    private suspend fun ensureLocalPlaylistLinked(localPlaylistId: Long, auth: SyncSessionGrant): Boolean {
        if (!valid(auth) || !autoSyncEnabled(auth.accountScope)) return false
        val localPlaylist = dao.playlist(localPlaylistId) ?: return false
        val existing = dao.link(localPlaylistId)
        if (!valid(auth)) return false
        if (existing == null) {
            // A different account may have created an owner since the previous read.
            dao.putNewLink(PlaylistSyncRow(
                localPlaylistId = localPlaylistId,
                remotePlaylistId = null,
                accountScope = auth.accountScope,
                ownership = PlaylistOwnership.LOCAL,
                baseName = localPlaylist.name,
                baseLocal = "[]",
                baseRemote = "[]",
                syncEnabled = true
            ))
        }
        val bound = dao.link(localPlaylistId) ?: return false
        return enqueuePlaylistSync(auth, bound, automatic = true)
    }

    suspend fun reconcileLocalPlaylists() {
        val auth = grant() ?: return
        if (!autoSyncEnabled(auth.accountScope)) return
        for (playlist in dao.allPlaylists()) {
            if (!valid(auth)) return
            val link = dao.link(playlist.id)
            if (link == null) ensureLocalPlaylistLinked(playlist.id, auth)
            else if (owns(auth, link)) enqueuePlaylistSync(auth, link, automatic = true)
        }
    }

    suspend fun syncPlaylist(localPlaylistId: Long, force: String? = null): Boolean {
        val auth = grant() ?: return false
        val link = dao.link(localPlaylistId) ?: return false
        return enqueuePlaylistSync(auth, link, force)
    }

    suspend fun localPlaylistChanged(localPlaylistId: Long) {
        // The edit is newer than any choice queued before it, and that is true even when the queue
        // cannot run right now — sync off, offline, or a session that has not been restored yet.
        // Dropping the choice needs no session: the row belongs to this playlist, which has one
        // owner. The lock is taken only for this, because everything below takes it on its own and
        // the mutex is not reentrant.
        processMutex.withLock { dao.cancelChosenPlaylistSync(localPlaylistId) }
        val auth = grant() ?: return
        val link = dao.link(localPlaylistId)
        if (link == null) ensureLocalPlaylistLinked(localPlaylistId, auth)
        else enqueuePlaylistSync(auth, link)
    }

    /**
     * Whether an interrupted-write hold is currently refusing writes to this playlist. The picker
     * uses it: a track added locally under a hold is queued by nobody, so reporting the addition as
     * confirmed would be a promise the app cannot keep.
     *
     * The row is the truth and the mark is a convenience written on top of it, so both are read: a
     * hold left by an older build has no mark yet, and the mark alone would wave it through.
     */
    suspend fun playlistHeldByInterruptedSync(localPlaylistId: Long): Boolean? = try {
        val link = dao.link(localPlaylistId)
        link != null && (
            PlaylistRemovalPolicy.isHoldMark(link.lastError) ||
                dao.hasSafetyHold(link.accountScope, localPlaylistId, "")
            )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Neither held nor healthy: the read itself failed. Reporting a hold would explain the
        // refusal with a cause nobody observed.
        null
    }

    private suspend fun enqueuePlaylistSync(
        auth: SyncSessionGrant,
        link: PlaylistSyncRow,
        force: String? = null,
        automatic: Boolean = false
    ): Boolean = processMutex.withLock { enqueuePlaylistSyncLocked(auth, link, force, automatic) }

    private suspend fun enqueuePlaylistSyncLocked(
        auth: SyncSessionGrant,
        link: PlaylistSyncRow,
        force: String?,
        automatic: Boolean = false
    ): Boolean {
        if (!recoverAbandonedClaimsLocked(auth) || !owns(auth, link) || !autoSyncEnabled(auth.accountScope) || !link.syncEnabled ||
            link.ownership !in setOf(PlaylistOwnership.LOCAL, PlaylistOwnership.OWNED)) return false
        if (dao.hasSafetyHold(auth.accountScope, link.localPlaylistId, "")) return false
        // "Use the account's version" and "use mine" are decisions a person made. The reconciliation
        // the worker runs before draining must not replace the queued choice with an unforced sync,
        // which would ask the conflict question again or, worse, push when the answer was to import.
        // A local edit is not that pass: it is newer than the decision, so it has to replace it —
        // otherwise an old "use the account's version" would delete the tracks added after it, and
        // the conflict that should be raised again would never be.
        if (automatic && force == null) {
            val queued = dao.pendingFor(
                auth.accountScope, SyncKind.PLAYLIST_SYNC, link.localPlaylistId.toString()
            )
            if (keepsQueuedChoice(automatic, force, queued?.value)) return true
        }
        dao.cancelPlaylistSync(auth.accountScope, link.localPlaylistId)
        if (!owns(auth, link)) return false
        dao.insertOutbox(SyncOutboxRow(
            accountScope = auth.accountScope,
            kind = SyncKind.PLAYLIST_SYNC,
            targetId = link.localPlaylistId.toString(),
            localPlaylistId = link.localPlaylistId,
            remotePlaylistId = link.remotePlaylistId,
            value = force,
            createdAtMs = now()
        ))
        wake()
        return true
    }

    /**
     * Adds one track to a playlist the engine owns, inside the engine's own lock.
     *
     * The insert used to happen outside it, from the model: the worker could read the new entry,
     * apply a queued "use the account's version" and delete it, and the person still saw the sheet
     * confirm the addition. Holding the lock means the edit is either seen as part of the change
     * before the merge reads, or after it — never in the middle of a replacement.
     */
    suspend fun addEntryToLinkedPlaylist(
        localPlaylistId: Long,
        snapshot: String
    ): PlaylistEntryAddition =
        when (mutateLinkedPlaylist(localPlaylistId) {
            dao.insertEntry(
                LocalPlaylistEntry(
                    playlistId = localPlaylistId,
                    snapshot = snapshot,
                    position = dao.nextEntryPosition(localPlaylistId)
                )
            )
        }) {
            PlaylistMutation.RAN -> PlaylistEntryAddition.ADDED
            PlaylistMutation.NOT_LINKED -> PlaylistEntryAddition.NOT_LINKED
            PlaylistMutation.HELD -> PlaylistEntryAddition.HELD
            PlaylistMutation.READ_ONLY -> PlaylistEntryAddition.READ_ONLY
            // `mutateLinkedPlaylist` does not fail on its own: an exception there is handled above
            // as RAN. Mapped for exhaustiveness, and answered as a refusal because nothing was added.
            PlaylistMutation.FAILED -> PlaylistEntryAddition.FAILED
        }

    /**
     * Runs one local edit of a playlist the engine mirrors, inside the engine's own lock.
     *
     * The lock is the whole point: without it the worker can read the edit, apply a queued decision
     * and replace the playlist between the write and the warning that informs the engine, and the
     * edit disappears while the person was told it was made. The queued decision is dropped before
     * the edit because an edit is newer than any choice made before it.
     */
    suspend fun mutateLinkedPlaylist(
        localPlaylistId: Long,
        edit: suspend () -> Unit
    ): PlaylistMutation = processMutex.withLock {
        val auth = grant()
        val anyLink = dao.link(localPlaylistId)
        // A saved or read-only copy is the app's mirror of a playlist that belongs to the account,
        // and it is not the person's to edit in any session — signed out, in the account that saved
        // it, or in another one. This used to be read as "sync is off, so it is local again", which
        // let the picker insert into a copy the screen still offered no way to undo.
        if (anyLink != null && anyLink.ownership in copyOwnerships) {
            return@withLock PlaylistMutation.READ_ONLY
        }
        // `auth` is captured before the lambda: inside it, a nullable grant is not smart-cast, and
        // the two were written as one expression where the compiler could not see it either.
        val link = auth?.let { session ->
            anyLink?.takeIf { it.accountScope == session.accountScope }
        }
        if (link == null) {
            // A link belonging to another account is that account's mirror. Writing locally would be
            // an edit this engine never sees and the screen never offers to undo — the same one-way
            // state, mirrored. A tombstone is local and stays editable, which is what keeps a
            // signed-out person's own playlist usable: sync off means the account copy is gone.
            // Ownership is checked above, so a disabled link here is a tombstone, never a copy.
            return@withLock when {
                anyLink == null || !anyLink.syncEnabled -> PlaylistMutation.NOT_LINKED
                else -> PlaylistMutation.READ_ONLY
            }
        }
        if (link.ownership !in setOf(PlaylistOwnership.LOCAL, PlaylistOwnership.OWNED)) {
            return@withLock PlaylistMutation.READ_ONLY
        }
        if (PlaylistRemovalPolicy.isHoldMark(link.lastError) ||
            dao.hasSafetyHold(auth.accountScope, localPlaylistId, "")
        ) return@withLock PlaylistMutation.HELD
        dao.cancelChosenPlaylistSync(localPlaylistId)
        edit()
        enqueuePlaylistSyncLocked(auth, dao.link(localPlaylistId) ?: link, null)
        PlaylistMutation.RAN
    }

    /**
     * Renames a linked playlist under the engine's lock, like every other local edit of one.
     *
     * Written straight to the DAO before, it raced the worker: the pull read the old name, the
     * person renamed, and the pull then wrote the remote title over the new one and persisted a
     * baseline that agreed with it — so the rename was simply gone. The plain local path still runs
     * for a playlist the engine does not mirror, and renaming twice is harmless, which is why the
     * fallback below is safe here where an insert would not be.
     */
    suspend fun renameLocalPlaylist(localPlaylistId: Long, name: String): PlaylistMutation {
        if (name.isBlank()) return PlaylistMutation.FAILED
        val trimmed = name.trim()
        val outcome = try {
            mutateLinkedPlaylist(localPlaylistId) { dao.renamePlaylist(localPlaylistId, trimmed) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The engine may have renamed and failed after it. Same value, so repeating is free.
            PlaylistMutation.NOT_LINKED
        }
        if (outcome == PlaylistMutation.RAN) return PlaylistMutation.RAN
        if (outcome == PlaylistMutation.HELD || outcome == PlaylistMutation.READ_ONLY) return outcome
        dao.renamePlaylist(localPlaylistId, trimmed)
        localPlaylistChanged(localPlaylistId)
        return PlaylistMutation.RAN
    }

    suspend fun deleteLocalPlaylist(localPlaylistId: Long, deleteRemote: Boolean): PlaylistRemoval =
        processMutex.withLock { deleteLocalPlaylistLocked(localPlaylistId, deleteRemote) }

    private suspend fun deleteLocalPlaylistLocked(localPlaylistId: Long, deleteRemote: Boolean): PlaylistRemoval {
        val auth = grant()
        if (auth != null && !recoverAbandonedClaimsLocked(auth)) return PlaylistRemoval.SYNC_UNAVAILABLE
        val link = dao.link(localPlaylistId)
        val plan = PlaylistRemovalPolicy.delete(
            link = link,
            syncAccount = auth?.accountScope,
            autoSyncEnabled = auth != null && autoSyncEnabled(auth.accountScope),
            deleteRemote = deleteRemote
        )
        if (plan is PlaylistRemovalPlan.Blocked) return plan.outcome
        if (plan is PlaylistRemovalPlan.Remove && plan.queueRemoteDelete && auth != null && link != null) {
            dao.cancelPlaylistSync(auth.accountScope, localPlaylistId)
            if (!owns(auth, link)) return PlaylistRemoval.SYNC_UNAVAILABLE
            dao.insertOutbox(SyncOutboxRow(
                accountScope = auth.accountScope,
                kind = SyncKind.PLAYLIST_DELETE,
                targetId = localPlaylistId.toString(),
                localPlaylistId = localPlaylistId,
                remotePlaylistId = link.remotePlaylistId,
                createdAtMs = now()
            ))
            // Keep the ownership proof until authorized remote deletion completes.
        } else if (link != null) {
            dao.deleteOwnedLink(localPlaylistId, link.accountScope)
        }
        dao.clearEntryLinks(localPlaylistId)
        dao.deletePlaylist(localPlaylistId)
        // The playlist is gone, so nothing may keep pointing at it. A conflict row that survived the
        // deletion was an orphan: it counted in the queue forever and the recovery pass looked up a
        // link that no longer existed. The remote-delete row inserted above is a different kind and
        // stays, which is the whole reason this is not a blanket delete by playlist.
        // The hold is released last, and that ordering is the whole point. Releasing it first meant
        // a death right after left an enabled link with no remote id and no hold, and the next
        // reconciliation created the playlist a second time in the account. Released last, the same
        // death leaves the hold in place, which blocks every write: the worst outcome is a playlist
        // that still asks to be retried, not a duplicate in someone's account.
        //
        // The mark is recomputed in the same write. The link survives as the ownership proof for the
        // remote delete, so a mark kept past the rows it described outlived the playlist itself: the
        // screen counted it in "Conflito · 1" and opened a dialog over a playlist that was gone.
        val scope = link?.accountScope ?: auth?.accountScope
        if (scope != null) dao.dropRowsAndRelease(scope, localPlaylistId)
        else dao.dropPlaylistSyncRows(localPlaylistId)
        wake()
        return PlaylistRemoval.REMOVED
    }

    suspend fun unlinkPlaylist(localPlaylistId: Long): PlaylistRemoval =
        processMutex.withLock { unlinkPlaylistLocked(localPlaylistId) }

    private suspend fun unlinkPlaylistLocked(localPlaylistId: Long): PlaylistRemoval {
        val auth = grant()
        if (auth != null && !recoverAbandonedClaimsLocked(auth)) return PlaylistRemoval.SYNC_UNAVAILABLE
        val link = dao.link(localPlaylistId) ?: return PlaylistRemoval.UNLINKED
        val plan = PlaylistRemovalPolicy.unlink(link, auth?.accountScope)
        if (plan is PlaylistRemovalPlan.Blocked) return plan.outcome
        val name = dao.playlist(localPlaylistId)?.name ?: link.baseName
        if (auth == null || !owns(auth, link)) return PlaylistRemoval.SYNC_UNAVAILABLE
        // One transaction: the tombstone, the released hold and the cleared queue land together.
        // Doing them apart left a window where a death produced an enabled link with no remote id
        // and no hold, and the next reconciliation created the playlist a second time.
        dao.disablePlaylistSync(
            link.accountScope,
            link.copy(
                ownership = PlaylistOwnership.LOCAL,
                baseName = name,
                baseLocal = "[]",
                baseRemote = "[]"
            )
        )
        wake()
        return PlaylistRemoval.UNLINKED
    }

    /**
     * Releases an interrupted-write hold on one playlist and asks for a fresh sync. This is what the
     * playlist screen offers when it says the sync stopped: the merge then re-reads the account and
     * raises a real conflict if the interrupted write did change it.
     */
    suspend fun retryPlaylist(localPlaylistId: Long): PlaylistRetryResult = processMutex.withLock {
        val auth = grant() ?: return@withLock PlaylistRetryResult.UNAVAILABLE
        if (!recoverAbandonedClaimsLocked(auth)) return@withLock PlaylistRetryResult.UNAVAILABLE
        val link = dao.link(localPlaylistId) ?: return@withLock PlaylistRetryResult.NOTHING_TO_DO
        // Everything that would make the release pointless is checked first: freeing the hold and
        // then failing to queue anything would drop the only warning the playlist had.
        if (!owns(auth, link) || !autoSyncEnabled(auth.accountScope) || !link.syncEnabled ||
            link.ownership !in setOf(PlaylistOwnership.LOCAL, PlaylistOwnership.OWNED)
        ) return@withLock PlaylistRetryResult.UNAVAILABLE
        // A create whose answer never arrived has no remote id to reconcile against, and a fresh row
        // would reset the attempt counter that stops the app from sending it again. Releasing here
        // would put a second copy of the playlist in the account; the screen offers delete and
        // unlink instead, and both resolve the uncertainty without guessing.
        if (link.remotePlaylistId == null && dao.hasPlaylistSyncHold(auth.accountScope, localPlaylistId)) {
            return@withLock PlaylistRetryResult.UNCERTAIN_CREATE
        }
        // The mark follows the rows: with the hold gone it is a question again if one is still open,
        // and nothing at all otherwise. A question nobody can answer any more is a question with no
        // row, so it cannot keep the banner up — which is what the manual clear was for. One write,
        // so a death in between cannot leave the hold gone with the banner still up.
        dao.releaseHoldAndRestate(auth.accountScope, localPlaylistId)
        if (enqueuePlaylistSyncLocked(auth, link, null)) PlaylistRetryResult.QUEUED
        else PlaylistRetryResult.UNAVAILABLE
    }

    suspend fun retryFailed() {
        val auth = grant() ?: return
        // Playlist holds are deliberately left alone: an account-wide retry is not a decision about
        // any one playlist, and re-dispatching an unaudited write is what the hold exists to stop.
        // The playlist screen offers the per-playlist retry that does release it.
        dao.retryAll(auth.accountScope, now())
        wake()
    }

    /**
     * Removes one occurrence of a track from a playlist on the account.
     *
     * [setVideoId] is the occurrence. It is required whenever the playlist holds the video more than
     * once: reading the pages whole made that visible as two rows on screen, and a removal by video
     * id alone matches both of them. When the caller cannot say which row it means, nothing is sent —
     * deleting two copies when one was asked for has no undo.
     */
    suspend fun removeRemoteTrack(
        remoteId: String,
        videoId: String,
        setVideoId: String? = null
    ): RemoteTrackRemoval {
        if (!SAFE_PLAYLIST_ID.matches(remoteId) || !SAFE_VIDEO_ID.matches(videoId)) return RemoteTrackRemoval.Rejected
        if (setVideoId != null && !SAFE_SET_VIDEO_ID.matches(setVideoId)) return RemoteTrackRemoval.Rejected
        val auth = grant() ?: return RemoteTrackRemoval.SignedOut
        return try {
            processMutex.withLock {
                if (!recoverAbandonedClaimsLocked(auth)) return@withLock RemoteTrackRemoval.SignedOut
                syncWriterOfRemotePlaylist(dao.links(auth.accountScope), remoteId)?.let { localId ->
                    return@withLock RemoteTrackRemoval.ManagedLocally(localId)
                }
                val remote = currentRemote(auth, explicit = true)
                val targets = removalTargets(remote.read(remoteId).entries, videoId, setVideoId)
                if (targets.isEmpty()) return@withLock RemoteTrackRemoval.NotFound
                // Two matches is "which one?" and not "both". The UI always carries the occurrence,
                // so this is the guard for a caller that does not.
                if (targets.size > 1) return@withLock RemoteTrackRemoval.Rejected
                val target = targets.first()
                try {
                    remote.edit(remoteId, "remove", target.videoId, target.setVideoId)
                } catch (e: SyncAuthorizationChanged) {
                    throw e
                } catch (e: SyncExpired) {
                    throw e
                } catch (_: IOException) {
                    // A duplicate may already be gone or rejected; the confirmation read decides.
                }
                remote.requireActive()
                // A 200 is never proof: read back and only report success when *that occurrence* is
                // gone. Asking whether the video is gone read a playlist that still held a second
                // copy as a failed removal that had actually worked.
                val stillThere = remote.read(remoteId).entries.any { revived ->
                    if (setVideoId != null) revived.setVideoId == setVideoId
                    else revived.videoId == videoId
                }
                if (stillThere) return@withLock RemoteTrackRemoval.Failed
                onRemoteLibraryChanged()
                RemoteTrackRemoval.Removed
            }
        } catch (_: SyncAuthorizationChanged) {
            // The session can still be valid here: offline mode and the sync preference also make
            // this throw, and telling someone their session ended when it did not asks for a login
            // that fixes nothing. Only a grant that is really gone reads as signed out.
            if (valid(auth)) RemoteTrackRemoval.Failed else RemoteTrackRemoval.SignedOut
        } catch (_: SyncExpired) {
            RemoteTrackRemoval.SignedOut
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            RemoteTrackRemoval.Failed
        }
    }

    /**
     * Explicit, user-chosen addition of one track to a remote playlist the app does not mirror.
     * An addition is additive by nature, so it can never take an entry away from the playlist the
     * way a replacement can; the request still passes through the same lease so a signed-out or
     * offline session refuses it. A playlist the sync engine writes to is reported back instead of
     * being edited behind the engine's back, so the local twin and the remote playlist stay in step.
     */
    suspend fun addRemoteTrack(remoteId: String, videoId: String): RemoteTrackAddition {
        if (!SAFE_PLAYLIST_ID.matches(remoteId) || !SAFE_VIDEO_ID.matches(videoId)) return RemoteTrackAddition.Rejected
        val auth = grant() ?: return RemoteTrackAddition.SignedOut
        return try {
            processMutex.withLock {
                if (!recoverAbandonedClaimsLocked(auth)) return@withLock RemoteTrackAddition.SignedOut
                syncWriterOfRemotePlaylist(dao.links(auth.accountScope), remoteId)?.let { localId ->
                    return@withLock RemoteTrackAddition.ManagedLocally(localId)
                }
                val remote = currentRemote(auth, explicit = true)
                // A response without the added occurrence is not proof: an entry the playlist already
                // holds is skipped by the server, so read the playlist before reporting anything.
                val setId = remote.addVideo(remoteId, videoId)
                remote.requireActive()
                if (setId.isBlank() && remote.read(remoteId).entries.none { it.videoId == videoId }) {
                    return@withLock RemoteTrackAddition.Failed
                }
                onRemoteLibraryChanged()
                RemoteTrackAddition.Added
            }
        } catch (_: SyncAuthorizationChanged) {
            // See the removal above: offline mode is not a signed-out session.
            if (valid(auth)) RemoteTrackAddition.Failed else RemoteTrackAddition.SignedOut
        } catch (_: SyncExpired) {
            RemoteTrackAddition.SignedOut
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            RemoteTrackAddition.Failed
        }
    }

    /**
     * The account state the open question about this playlist was asked about, so the screen can
     * hand the answer back bound to the question it answered.
     */
    suspend fun pendingConflictReference(localPlaylistId: Long): String? {
        val auth = grant() ?: return null
        val link = dao.link(localPlaylistId) ?: return null
        if (!owns(auth, link)) return null
        return dao.playlistSyncValue(auth.accountScope, localPlaylistId)
    }

    /**
     * Answers the question the person was shown about one playlist.
     *
     * The whole answer runs under the engine's lock — the session, the link and the decision. Read
     * outside it, the answer was measured against a link this same call then rewrote, and "keep both"
     * compared that stale copy with the new row and gave up in silence, after releasing the hold it
     * was supposed to resolve.
     */
    suspend fun resolveConflict(localPlaylistId: Long, choice: String, askedReference: String? = null) {
        if (choice == "both") {
            // Reading and writing the account fail many ways — an expired session, a dropped
            // connection — and none of them is a reason to take the screen down with nothing done.
            try {
                processMutex.withLock { answerConflictLocked(localPlaylistId, choice, askedReference) }
            } catch (_: SyncAuthorizationChanged) {
                // An account or its permission changed. Keep the original local and remote link.
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Same as above: the original link stays as it is.
            }
        } else {
            processMutex.withLock { answerConflictLocked(localPlaylistId, choice, askedReference) }
        }
    }

    /** Runs with [processMutex] held. Nothing it reads can change under it. */
    private suspend fun answerConflictLocked(
        localPlaylistId: Long,
        choice: String,
        askedReference: String?
    ) {
        val auth = grant() ?: return
        val link = dao.link(localPlaylistId) ?: return
        if (!owns(auth, link) || !autoSyncEnabled(auth.accountScope) ||
            !link.syncEnabled || link.ownership != PlaylistOwnership.OWNED) return
        // Picking a version is exactly the decision an interrupted-write hold is waiting for;
        // returning here made the one screen that offers the choice unable to use it.
        when (choice) {
            "both" -> {
                // The same binding as the other two answers. "Keep both" acts on the account too, and
                // an answer to a question that already went by is not an answer. Accepting a missing
                // reference as agreement is what let it run against a question nobody had asked: it
                // released holds that were not there and duplicated a playlist the account was never
                // in conflict about.
                val stored = dao.playlistSyncValue(auth.accountScope, localPlaylistId)
                val heldBack = dao.hasSafetyHold(auth.accountScope, localPlaylistId, "")
                if ((!heldBack && stored == null) || askedReference != stored) return
                // The hold is released inside [keepBoth], once the account has answered. Releasing
                // it here — before two remote calls that fail in ordinary ways — left the playlist
                // unheld with nothing created and no mark recalculated: the state that lets the next
                // automatic sync overwrite a write whose outcome nobody knows.
                if (!recoverAbandonedClaimsLocked(auth)) return
                keepBoth(localPlaylistId, auth)
            }
            "local", "remote" -> {
                // One critical section from releasing the hold, through reading the yardstick, to
                // queueing the decision. Split in two, a local edit could release and re-queue in
                // the gap: this decision then cancelled that edit's sync and replaced it, applying
                // "use the account's version" to a playlist the person had just added a track to.
                // The reference has to be the one the question was asked about. A read taken now
                // would include whatever changed after the person clicked, and a decision measured
                // against its own consequences is no decision at all — that is exactly how an old
                // "use my version" came to delete a track another client had just added. With no
                // stored reference, the answer is not applied: a plain pass re-evaluates and asks
                // again, which costs one dialog and cannot lose a track.
                val stored = dao.playlistSyncValue(auth.accountScope, localPlaylistId)
                val reference = conflictReference(stored)
                // The answer belongs to the question that was on screen. Asked twice — the dialog
                // reopens while the first answer waits for the network — the second one would
                // otherwise be measured against what the first one just produced, and "use my
                // version" picked about [A] went on to erase a track added in between.
                //
                // No reference from the screen is not "the screen agrees": it means the question it
                // was answering had already been consumed. Accepting null made the check pass by
                // default exactly in the race it exists to refuse.
                val answeredTheOpenQuestion = askedReference != null && askedReference == stored
                // Decided before anything is torn down. This used to release the hold, delete the
                // reference and enqueue a plain pass whatever the answer was — and that pass cancels
                // the queued sync, so a stale second answer erased the valid first one still waiting
                // in line. A stale answer does nothing at all: the question on screen is still open.
                if (!answeredTheOpenQuestion) return
                // The question is answered, and answering it deletes its row. The mark is derived
                // from that row, so it goes with it — and the three writes are one, so a death in
                // the middle cannot leave the hold released and the question's row still there.
                dao.consumeQuestion(auth.accountScope, localPlaylistId)
                enqueuePlaylistSyncLocked(
                    auth, link,
                    choice.takeIf { reference != null }?.let { encodeChoice(it, reference) }
                )
            }
        }
    }

    /**
     * Duplicates the account's copy under a new local playlist and detaches the original.
     *
     * Runs with [processMutex] held. The old guard compared the whole link row — `lastError`
     * included, which the caller had just rewritten when it released the hold — so the comparison
     * always differed and every "keep both" gave up in silence, with the hold already gone and
     * nothing on screen to say so. What matters is that the link is still this account's mirror.
     */
    private suspend fun keepBoth(localPlaylistId: Long, auth: SyncSessionGrant) {
        val link = dao.link(localPlaylistId) ?: return
        if (!owns(auth, link) || !link.syncEnabled ||
            link.ownership != PlaylistOwnership.OWNED) return
        val client = currentRemote(auth)
        val remote = link.remotePlaylistId?.let { id -> client.read(id) } ?: return
        // Only past this line is the hold allowed to go, and it goes at the end with every other row
        // of this playlist. Released earlier — before two remote calls that fail in ordinary ways —
        // a network error left the playlist unheld with nothing created and no mark recalculated,
        // and the next automatic sync went on to overwrite a write whose outcome nobody knew.
        val oldName = dao.playlist(localPlaylistId)?.name ?: link.baseName.orEmpty()
        client.requireActive()
        val importedName = "${remote.title?.takeIf(String::isNotBlank) ?: oldName} (YouTube)"
        val newLocalId = dao.insertPlaylist(LocalPlaylist(name = importedName))
        val newSnaps = ArrayList<SyncLocalSnapshot>()
        val newLinks = ArrayList<PlaylistEntrySyncRow>()
        remote.entries.forEachIndexed { index, entry ->
            val snapshot = ytmSongToTrack(entry.song).librarySnapshot()
            val entryId = dao.insertEntry(LocalPlaylistEntry(playlistId = newLocalId, snapshot = snapshot, position = index))
            newSnaps += SyncLocalSnapshot(entryId, entry.videoId, index)
            newLinks += PlaylistEntrySyncRow(entryId, newLocalId, entry.setVideoId, entry.videoId, index, SyncState.DONE)
        }
        dao.putEntryLinks(newLinks)
        dao.putLink(link.copy(
            localPlaylistId = newLocalId,
            baseName = remote.title,
            baseLocal = SyncSnapshots.encodeLocalPairs(newSnaps),
            baseRemote = SyncSnapshots.encodeRemote(remote.entries.map { PlaylistMerge.RemoteEntry(it.videoId, it.setVideoId) }),
            lastSyncedAtMs = now()
        ))
        // The new link carried the original's mark through `copy`; derived, it has no rows of its own
        // and therefore nothing to say.
        dao.restateMark(auth.accountScope, newLocalId)
        // The original local playlist keeps the user's local edits and becomes a local-only copy.
        dao.deleteOwnedLink(localPlaylistId, auth.accountScope)
        dao.clearEntryLinks(localPlaylistId)
        // Everything, not only what cancellation leaves: the original link stops existing here, and
        // a question or a hold kept past it would outlive the playlist it was about.
        dao.dropPlaylistSyncRows(localPlaylistId)
        wake()
    }

    private fun permits(auth: SyncSessionGrant, history: Boolean = false): Boolean =
        valid(auth) && networkAllowed() && autoSyncEnabled(auth.accountScope) &&
            (!history || historyEnabled(auth.accountScope))

    /** An explicit user action bypasses the automatic-sync preference; the grant and offline mode still apply. */
    private fun permitsExplicit(auth: SyncSessionGrant): Boolean = valid(auth) && networkAllowed()

    private fun currentRemote(
        auth: SyncSessionGrant,
        history: Boolean = false,
        explicit: Boolean = false,
        claimMutation: () -> Unit = {}
    ): SyncApi {
        val owner = session ?: throw SyncAuthorizationChanged()
        val check = { if (!if (explicit) permitsExplicit(auth) else permits(auth, history)) throw SyncAuthorizationChanged() }
        check()
        remoteOverride?.let { return it(auth) }
        val lease = SyncRequestLease(check, { call, mutating, begin ->
            owner.dispatchSync(auth, call) {
                check()
                if (mutating) claimMutation()
                begin()
            }
        }, owner::completeSync)
        return SyncRemote(syncClient, auth, lease)
    }

    /**
     * Only called with processMutex held, also held by every foreground/WorkManager drainer
     * while its request is in flight. A durable INFLIGHT row observed here is abandoned:
     * hard process death cannot prove whether its authenticated mutation reached the service.
     * Keep the row, its attempt and its link; never reconstruct or replay automatically.
     */
    private suspend fun recoverAbandonedClaimsLocked(auth: SyncSessionGrant): Boolean {
        if (!valid(auth)) return false
        for (row in dao.abandonedClaims(auth.accountScope)) {
            if (!valid(auth)) return false
            if (row.accountScope == auth.accountScope) holdClaim(row, SYNC_RESULT_UNKNOWN)
        }
        // A build older than this one held the row without marking the link, and the playlist screen
        // reads the link. Without this pass the update would inherit a playlist that is wedged exactly
        // as before, with no banner and no retry on it. The same goes the other way, and for the
        // wrong reason: a death in the middle of writing a hold on a link that was already marked
        // `CONFLICT` left the mark saying `CONFLICT` while the row said `HELD` — and a death between
        // recording the question and marking the link left a reference nobody was asked about.
        // Asking which way the two disagree is how each earlier version of this pass missed a case;
        // recomputing is idempotent, so it recomputes every link that has anything to say.
        for (localId in dao.marksToRestate(auth.accountScope)) {
            if (!valid(auth)) return false
            dao.restateMark(auth.accountScope, localId)
        }
        return valid(auth)
    }

    private suspend fun processNext(): Boolean = processMutex.withLock { processNextLocked() }

    /**
     * Set once the account has been read back holding exactly what this attempt meant to write.
     * From that point a failure is not an unanswered write — the write is answered — and holding
     * the playlist for it made a database hiccup or a stray read look like a mutation nobody could
     * account for. Serialized by [processMutex]: only one attempt is ever in flight.
     */
    private val accountConfirmed = java.util.concurrent.atomic.AtomicBoolean(false)

    private suspend fun processNextLocked(): Boolean {
        val auth = grant() ?: return false
        if (!recoverAbandonedClaimsLocked(auth) || !permits(auth)) return false
        val account = auth.accountScope
        val row = selectOwnedSyncRow(auth, { permits(auth) }) { dao.nextDue(it, now()) } ?: return false
        val history = row.kind == SyncKind.HISTORY
        if (needsHoldAfterUncertainMutation(row.kind) && dao.hasSafetyHold(account, row.localPlaylistId, row.targetId)) {
            holdClaim(row, SYNC_RESULT_UNKNOWN)
            return true
        }
        if (history && !historyEnabled(account)) {
            if (valid(auth)) dao.deleteOutbox(row.id)
            return true
        }
        val mutationStarted = java.util.concurrent.atomic.AtomicBoolean()
        accountConfirmed.set(false)
        val inflight = row.copy(state = SyncState.INFLIGHT, attempt = row.attempt + 1, nextAttemptAtMs = 0L, lastError = null)
        _running.value = true
        try {
            dao.updateOutbox(inflight)
            val remote = currentRemote(auth, history) { mutationStarted.set(true) }
            execute(inflight, remote)
            remote.requireActive()
            dao.deleteOutbox(inflight.id)
            recordSuccess(account)
            if (valid(auth) && (inflight.kind == SyncKind.PLAYLIST_SYNC || inflight.kind == SyncKind.PLAYLIST_DELETE)) {
                onRemoteLibraryChanged()
            }
            return true
        } catch (e: CancellationException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                suspendClaim(row, inflight, mutationStarted.get())
            }
            throw e
        } catch (e: Exception) {
            if (e is SyncAuthorizationChanged || !permits(auth, history)) {
                suspendClaim(row, inflight, mutationStarted.get())
                return false
            }
            // The account moved under a write of ours. That is not an unanswered write: the merge
            // already knows the account is ahead of what this attempt assumed, so a plain pass
            // re-reads and re-plans. Holding here would park the playlist on a question nobody has
            // to answer, which is what a pushed-over deletion used to cost.
            if (e is SyncRemoteMovedDuringPush) {
                recordFailure(inflight, account, e)
                return true
            }
            if (e is SyncUnknownResult || (mutationStarted.get() && !accountConfirmed.get() &&
                needsHoldAfterUncertainMutation(row.kind) && e !is SyncPermanent && e !is SyncConflict)) {
                holdClaim(inflight, SYNC_RESULT_UNKNOWN)
                return true
            }
            recordFailure(inflight, account, e)
            return true
        } finally {
            _running.value = false
        }
    }

    private suspend fun suspendClaim(row: SyncOutboxRow, inflight: SyncOutboxRow, mutationStarted: Boolean) {
        // The account already answered with exactly what this attempt wrote. That is not an
        // unanswered write: the row has done its job and goes away. Restoring it asked for the
        // write again — and a playlist delete has already dropped the link by then, so the retry
        // failed permanently with "ownership unverified" on work that had just been completed.
        if (accountConfirmed.get()) {
            dao.deleteOutbox(inflight.id)
            return
        }
        // A read alone cannot have applied a mutation. Once mutation dispatch starts, preserve
        // evidence and never replay it automatically or via bulk retry after authorization loss.
        if (mutationStarted) holdClaim(inflight, SYNC_AUTHORIZATION_INTERRUPTED)
        // Nothing was written, but the decision's authorization has been spent all the same: it was
        // made about a playlist this attempt never managed to read, and any amount of time has
        // passed in between. Restoring it verbatim is how a suspension turned into a silent delete.
        else dao.updateOutbox(withoutSpentChoice(row))
    }

    /** A queued choice authorizes one attempt. Getting here again means asking again. */
    private fun withoutSpentChoice(row: SyncOutboxRow): SyncOutboxRow {
        if (row.kind != SyncKind.PLAYLIST_SYNC || row.value == null) return row
        // A pending reference is the question, not the answer: it stays until someone answers it.
        return if (decodeChoice(row.value)?.kind == CHOICE_PENDING) row else row.copy(value = null)
    }

    private suspend fun holdClaim(row: SyncOutboxRow, reason: String) {
        // HELD, not CONFLICT: nobody is being asked to choose between two versions, and the screen
        // that reads this row offers delete, unlink or retry. Written as a conflict, a hold and a
        // question were the same state, and every query had to separate them by inspecting `value`.
        //
        // One transaction for the row, the mark and the account's last error. The mark is what the
        // playlist screen reads — without it a held playlist looks healthy while every write to it
        // is refused — and a death between the two writes left the row holding a playlist nobody
        // could see was held.
        val meta = dao.meta(row.accountScope) ?: SyncMetaRow(row.accountScope)
        dao.claimHold(row.copy(state = SyncState.HELD, lastError = reason), meta.copy(lastError = reason))
        if (grant()?.accountScope == row.accountScope) _lastError.value = reason
    }

    private suspend fun recordSuccess(account: String) {
        val meta = dao.meta(account) ?: SyncMetaRow(account)
        dao.putMeta(meta.copy(lastSuccessAtMs = now(), lastError = null))
        if (grant()?.accountScope == account) {
            _lastSuccess.value = now()
            _lastError.value = null
        }
    }

    private suspend fun recordFailure(row: SyncOutboxRow, account: String, failure: Exception) {
        // A question only exists with its yardstick. A conflict that arrives without the account
        // state it was raised about cannot be answered: the dialog reads a reference, finds none,
        // and opens with every button disabled. That state was reachable because the row was written
        // as CONFLICT anyway; now it is not a question at all, it is a pass to redo.
        val conflictFailure = failure is SyncConflict || failure.message == "conflict"
        // Round-tripped, not trusted: a reference the encoder has to drop would be written as a
        // question with no readable yardstick — the dialog opens and every answer is refused.
        val reference = (failure as? SyncConflict)?.reference?.let(::encodableReference)
        val conflict = conflictFailure && reference != null
        val reReference = conflictFailure && reference == null
        // A history write the service will not register is a verdict, not a hiccup: retrying it
        // forever fills the outbox with plays that can never land.
        val permanent = failure is SyncPermanent || failure is HistoryUnavailable ||
            (failure is SyncHttpException && failure.statusCode in 400..499 &&
                failure.statusCode != 408 && failure.statusCode != 429)
        val expired = failure is SyncExpired || (failure is SyncHttpException && failure.statusCode == 401)
        val event = when {
            expired -> "SESSION_EXPIRED"
            conflict -> CONFLICT
            reReference -> CONFLICT_REREFERENCE
            else -> failure.message ?: failure.javaClass.simpleName
        }
        val retry = !permanent && !conflict && !expired
        val attempt = row.attempt
        val failed = permanent || (retry && attempt >= MAX_ATTEMPTS)
        val state = when {
            conflict -> SyncState.CONFLICT
            expired -> SyncState.RETRY
            failed -> SyncState.FAILED
            else -> SyncState.RETRY
        }
        val retryAfter = (failure as? SyncHttpException)?.retryAfterMs
        val delay = when {
            expired -> 60_000L
            retry -> SyncBackoff.delayMs(attempt, retryAfter)
            else -> 0L
        }
        // A queued choice is an authorization for one attempt, not a standing instruction. Keeping
        // it through a failure is how a decision someone made about [A,B] went on to delete a track
        // another client added while the app was retrying. The next pass asks again — a dialog is
        // cheap, an erased track is not.
        // The reference a conflict was raised with is not a decision — it is the yardstick the
        // question carries, and it has to survive until the question is answered. A decision is
        // spent; a reference is not.
        val pending = if (conflict) reference?.let { encodeChoice(CHOICE_PENDING, it) } else null
        val kept = withoutSpentChoice(row)
        val updated = (if (pending != null) kept.copy(value = pending) else kept).copy(
            state = state,
            nextAttemptAtMs = now() + delay,
            lastError = event
        )
        // One transaction: a conflict row without its mark leaves a reference nobody can answer.
        val meta = dao.meta(account) ?: SyncMetaRow(account)
        dao.recordFailureRow(
            row = updated,
            meta = meta.copy(lastError = if (conflict) CONFLICT else event)
        )
        // A like this app recorded locally and the account refused is not a like. Nothing used to
        // undo the local half, so the collection kept it and — with offline likes on — downloaded it,
        // spending data and storage on a track the account never accepted.
        if (row.kind == SyncKind.LIKE && state == SyncState.FAILED && row.value == "true") {
            onLikeRejected(row.targetId)
        }
        if (grant()?.accountScope == account) _lastError.value = event
    }

    private suspend fun execute(row: SyncOutboxRow, remote: SyncApi) {
        when (row.kind) {
            SyncKind.LIKE -> remote.rate(row.targetId, row.value == "true")
            SyncKind.ALBUM -> remote.album(row.targetId, row.value == "true")
            SyncKind.ARTIST -> remote.artist(row.targetId, row.value == "true")
            SyncKind.HISTORY -> {
                val (videoId, playedSeconds) = parseHistoryValue(row.value.orEmpty())
                remote.history(videoId, playedSeconds)
            }
            SyncKind.PLAYLIST_DELETE -> {
                val remoteId = row.remotePlaylistId ?: throw SyncPermanent("Remote playlist missing")
                val link = dao.link(row.localPlaylistId) ?: throw SyncPermanent(OWNERSHIP_UNVERIFIED)
                if (!canDeleteSyncPlaylist(row, link)) throw SyncPermanent(OWNERSHIP_UNVERIFIED)
                remote.requireActive()
                try {
                    remote.delete(remoteId)
                } catch (e: SyncHttpException) {
                    if (e.statusCode != 404 && e.statusCode != 410) throw e
                }
                remote.requireActive()
                dao.deleteOwnedLink(row.localPlaylistId, row.accountScope)
                // A delete is idempotent and a 404/410 is already tolerated: repeating it is free —
                // and that is only true once the link is gone. Confirmed before it, a suspension in
                // the gap dropped the row and left the retry with no link to prove ownership, so it
                // failed for good on a deletion that had already happened.
                accountConfirmed.set(true)
            }
            SyncKind.PLAYLIST_SYNC -> syncPlaylistNow(row, remote)
            else -> throw SyncPermanent("Unknown sync kind")
        }
    }

    /**
     * Reads a playlist that was written to a moment ago.
     *
     * The service sometimes answers a browse for a playlist it has just been asked to create with a
     * page that carries no shelf at all, and the library reader rejects that page as "Unknown page
     * format". The write itself had succeeded — the create returned the id and the id is stored on
     * the link before this read — so failing here marked as interrupted a playlist nobody had
     * touched: the account kept the write and Wave refused every later write to it. Reading is
     * idempotent, so asking again costs time only, and it is paid once per write.
     */
    private suspend fun readWithGrace(
        remote: SyncApi,
        remoteId: String,
        attempts: Int = 3,
        pauseMs: Long = 1_200L
    ): ManagedPlaylist {
        var lastError: IOException? = null
        for (attempt in 1..attempts) {
            try {
                return remote.read(remoteId)
            } catch (e: SyncExpired) {
                throw e
            } catch (e: SyncAuthorizationChanged) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt < attempts) delay(pauseMs)
            }
        }
        throw lastError ?: IOException("Playlist unreadable")
    }

    private suspend fun syncPlaylistNow(row: SyncOutboxRow, remote: SyncApi) {
        val localId = row.localPlaylistId
        val link = dao.link(localId) ?: throw SyncPermanent("Playlist link missing")
        if (!ownsSyncPlaylist(row, link)) throw SyncPermanent(OWNERSHIP_UNVERIFIED)
        remote.requireActive()
        val localPlaylist = dao.playlist(localId) ?: return
        val localEntries = dao.readEntries(localId)
        val localSnaps = localEntries.mapNotNull { entry ->
            val track = runCatching { libraryTrack(entry.snapshot) }.getOrNull()
                ?: throw SyncPermanent("Invalid local track")
            // A file on the device has no counterpart in the account. It is out of scope, not an
            // error: rejecting the whole playlist for one of them made every later edit fail too,
            // for as long as the file stayed in it.
            if (!track.id.startsWith(YTM_PREFIX)) return@mapNotNull null
            SyncLocalSnapshot(entry.id, track.id.removePrefix(YTM_PREFIX), entry.position)
        }
        // Nothing here can be sent: every entry is a file on this device. A push with no tracks
        // would empty the account copy — unless the account copy held our tracks before, which is
        // the case where the person deleted the last one and expects it gone remotely too.
        val hadSyncedTracks = SyncSnapshots.decodeLocal(link.baseLocal).isNotEmpty()
        val nothingToPush = localSnaps.isEmpty() && localEntries.isNotEmpty() && !hadSyncedTracks
        if (!link.syncEnabled) return

        var remoteId = link.remotePlaylistId
        var updatedLink = link
        var createdNow = false
        // An account copy that never held our tracks is not a copy at all: creating one here would
        // put an empty playlist in the account for a playlist that is only local files.
        if (remoteId == null && nothingToPush) return
        if (remoteId == null) {
            // A title does not prove identity or ownership. An earlier create without a durable
            // returned id requires reconciliation, not a second create or title-based adoption.
            if (row.attempt > 1) throw SyncUnknownResult()
            remoteId = remote.create(localPlaylist.name)
            updatedLink = updatedLink.copy(
                remotePlaylistId = remoteId,
                // The account now holds this name because this create just gave it to it. Keeping a
                // base name recorded before a rename made the brand-new, empty playlist read as a
                // change made by someone else, and the first push after it stopped to ask.
                baseName = localPlaylist.name,
                ownership = if (updatedLink.ownership == PlaylistOwnership.LOCAL) PlaylistOwnership.OWNED else updatedLink.ownership
            )
            remote.requireActive()
            dao.putLink(updatedLink)
            createdNow = true
        }

        val current = if (createdNow) readWithGrace(remote, remoteId) else remote.read(remoteId)
        val baseLocal = SyncSnapshots.decodeLocal(updatedLink.baseLocal)
        val baseRemote = SyncSnapshots.decodeRemote(updatedLink.baseRemote)
        val localChanged = localSnaps.map { it.entryId to it.videoId } != baseLocal.map { it.entryId to it.videoId } ||
            localPlaylist.name != updatedLink.baseName
        val remoteChanged = current.entries.map { it.videoId to it.setVideoId } != baseRemote.map { it.videoId to it.setVideoId } ||
            (current.title != null && current.title != updatedLink.baseName)
        // A stored decision is only valid for the account state it was made against. The two-read
        // guard inside the push catches a change made during this attempt; this one catches a change
        // made before the attempt started — while the app was suspended, offline or retrying — which
        // is exactly when an old "use my version" went on to delete a track someone else had added.
        val choice = decodeChoice(row.value)
        val currentPairs = current.entries.map { it.videoId to it.setVideoId }
        // A conflict is raised with the account state it was raised about, so the answer can be
        // measured against the same thing the question was asked about.
        if (choice != null && choice.kind != CHOICE_PENDING && choice.isStale(current.title, currentPairs)) {
            throw SyncConflict(ChoiceReference(current.title, currentPairs))
        }
        val force = choice?.kind
        // A page without a header says nothing about the name, so it must not read as agreement
        // either: the account still carries whatever the base recorded, and comparing against that
        // is what keeps a local rename out of the "nothing to do" branch, where it would be
        // recorded as synced and then reverted by the next sync.
        val sameContents = playlistContentsMatch(
            localSnaps.map { it.videoId },
            current.entries.map { it.videoId },
            localPlaylist.name,
            current.title ?: updatedLink.baseName
        )
        // Equal contents need no merge and no dialog, even when the base is gone and both sides
        // therefore look changed. Asking here is what turned a lost baseline into a conflict.
        val action = playlistActionFor(
            nothingToPush = nothingToPush,
            sameContents = sameContents,
            force = force,
            localChanged = localChanged,
            remoteChanged = remoteChanged
        )

        when (action) {
            PlaylistSyncAction.CONFLICT -> throw SyncConflict(ChoiceReference(current.title, currentPairs))
            PlaylistSyncAction.PUSH ->
                pushPlaylist(localId, localPlaylist.name, localSnaps, updatedLink, remoteId, remote, current)
            PlaylistSyncAction.NOTHING -> {
                remote.requireActive()
                // The base records what the account holds, and `remoteChanged` is measured against
                // it. The local name is the same thing in every NOTHING except the one
                // `nothingToPush` produces, and it is wrong exactly there: a renamed playlist of
                // local files would record its own name as the account's, so the next
                // reconciliation reads the account as changed, pulls it, imports the tracks the
                // person had just rejected and reverts the name. The account's name keeps every
                // later pass arriving at the same refusal instead.
                persistSynced(
                    localId,
                    // The account's name, and when the page carried no header, the name the account
                    // had the last time it was read — never the local one. Recorded as the local
                    // name, a rename made the next pass read the account as changed and pull it.
                    current.title ?: updatedLink.baseName ?: localPlaylist.name,
                    current,
                    localSnaps,
                    updatedLink,
                    remoteId,
                    dao.entryLinks(localId)
                )
                // The account answered with exactly what was just written down, so a failure after
                // this point is not an unanswered write. Left unconfirmed, a create that finished in
                // this branch — an empty playlist, answered by an empty page — was turned into a hold
                // by the next authorization loss, and the playlist wedged for good.
                accountConfirmed.set(true)
            }
            PlaylistSyncAction.PULL -> {
                var pull = current
                // Choosing the account's version says which side wins; it does not say the answer is
                // trustworthy. A 200 with an empty page looks exactly like a playlist that was emptied
                // on purpose, and importing it would delete every local track. The two-read
                // confirmation below stays in force for an explicit choice too — it only costs one
                // second when the answer looks destructive.
                var authoritative = false
                if (!SyncAntiWipeGuard.shouldAllowPlaylistReplacement(
                        localEntries.count { !isLocalFileEntry(it) }, pull.entries.size
                    )) {
                    // A transient empty answer must not erase even a one-track local playlist. Confirm
                    // the same remote page after ~1.5 s; two identical answers are evidence.
                    delay(1_500L)
                    val confirmed = readWithGrace(remote, remoteId)
                    val same = confirmed.title == pull.title &&
                        confirmed.entries.map { it.videoId to it.setVideoId } ==
                        pull.entries.map { it.videoId to it.setVideoId }
                    // Two different answers are not a confirmation of either. This used to adopt the
                    // second page while marking it unconfirmed, and an unconfirmed page that is still
                    // large enough passes the guard — so the local copy was replaced by a page nobody
                    // had agreed on. An unstable read is a reason to do nothing and try later.
                    if (!same) throw SyncTemporary("Playlist read is unstable")
                    authoritative = true
                    pull = confirmed
                }
                remote.requireActive()
                pullPlaylist(localId, localPlaylist, localEntries, pull, updatedLink, authoritative)
            }
        }
    }

    /**
     * A playlist entry that lives only on this device: the account has nothing to match it against,
     * so the merge must neither send it, delete it, nor count it when deciding the account copy is
     * about to be wiped. An unreadable snapshot counts as local: keeping an entry is safer than
     * deleting one.
     */
    private fun isLocalFileEntry(entry: LocalPlaylistEntry): Boolean =
        runCatching { libraryTrack(entry.snapshot) }.getOrNull()?.id?.startsWith(YTM_PREFIX) != true

    private suspend fun pushPlaylist(
        localId: Long,
        name: String,
        localSnaps: List<SyncLocalSnapshot>,
        link: PlaylistSyncRow,
        remoteId: String,
        remote: SyncApi,
        baseline: ManagedPlaylist
    ) {
        var current = remote.read(remoteId)
        // The decision to push was made on `baseline`. Anything the account did to this playlist
        // since then belongs to the merge, not to this push: an addition has no local twin and
        // would be deleted, and a removal reads as a missing local track and would be put back.
        val baselineEntries = baseline.entries.map { PlaylistMerge.RemoteEntry(it.videoId, it.setVideoId) }
        val currentEntries = current.entries.map { PlaylistMerge.RemoteEntry(it.videoId, it.setVideoId) }
        // A rename is an edit too: comparing rows alone let a rename made in another client be
        // overwritten by a push that only meant to add a track. A baseline read that carried no
        // header says nothing about the name, so it cannot disagree with one — comparing against it
        // made every push abort while the account simply had a title to show, and the same guard was
        // already in `accountMovedBeyondOurWrite` without arriving here.
        val renamed = current.title != null && baseline.title != null && current.title != baseline.title
        if (renamed || remoteChangedSince(baselineEntries, currentEntries)) throw SyncRemoteMovedDuringPush()
        val links = dao.entryLinks(localId)
        val mapping = links.associate { it.entryId to it.remoteSetVideoId }.toMutableMap()
        val usedSetIds = HashSet<String>()
        // A mapping can outlive an edit made elsewhere. Never remove a different video based on a stale id.
        localSnaps.forEach { snap ->
            val sid = mapping[snap.entryId]
            val row = current.entries.firstOrNull { it.setVideoId == sid }
            if (row == null || row.videoId != snap.videoId) {
                mapping.remove(snap.entryId)
            } else {
                usedSetIds += row.setVideoId
            }
        }
        // A previous process may have died after a remote add but before persisting its mapping.
        // Adopt matching unclaimed occurrences in local order; duplicates stay independent.
        localSnaps.forEach { snap ->
            if (mapping[snap.entryId] == null) {
                val row = current.entries.firstOrNull { it.setVideoId !in usedSetIds && it.videoId == snap.videoId }
                if (row != null) {
                    mapping[snap.entryId] = row.setVideoId
                    usedSetIds += row.setVideoId
                }
            }
        }
        val removals = PlaylistMerge.removals(current.entries.map { PlaylistMerge.RemoteEntry(it.videoId, it.setVideoId) }, localSnaps, mapping.mapValues { it.value ?: "" })
        removals.forEach { entry -> remote.edit(remoteId, "remove", entry.videoId, entry.setVideoId) }
        if (removals.isNotEmpty()) {
            // Our removals are the only change this step is allowed to have made. Comparing the
            // re-read against the baseline alone was not enough: another client removing a track in
            // this window left `additions` reading the missing track as a local one and putting it
            // back, so a push undid someone else's deletion.
            val expectedIds = current.entries.mapTo(HashSet()) { it.setVideoId }
            removals.forEach { expectedIds -= it.setVideoId }
            // A read right after a write is the one most likely to arrive before the service has
            // caught up, or to fail once on a flaky connection. Reading it once turned a confirmed
            // write into an unanswered one and put the playlist on hold.
            current = readWithGrace(remote, remoteId)
            requireOnlyOurChange(current, expectedIds, baseline)
        }

        val additions = PlaylistMerge.additions(current.entries.map { PlaylistMerge.RemoteEntry(it.videoId, it.setVideoId) }, localSnaps, mapping.mapValues { it.value ?: "" })
        val working = current.entries.map { PlaylistMerge.RemoteEntry(it.videoId, it.setVideoId) }.toMutableList()
        for (add in additions) {
            val known = working.mapTo(HashSet()) { it.setVideoId }
            var sid = remote.edit(remoteId, "add", video = add.videoId)
            if (sid.isBlank()) {
                // Same read-after-write as the confirmation steps: one flaky read here turned a
                // confirmed add into an unanswered one and put the playlist on hold.
                val after = readWithGrace(remote, remoteId)
                val fresh = after.entries.filter { it.setVideoId !in known && it.videoId == add.videoId }
                if (fresh.size != 1) {
                    // The service refuses a duplicate inside the same playlist, and it answers that
                    // refusal with the same empty id it uses for "added, id not returned". Reading
                    // it as an unconfirmed write put the playlist on hold, and the retry sent the
                    // same duplicate again: one track added twice wedged the playlist for good.
                    // A refusal is permanent and says so; it is not an unanswered write.
                    if (fresh.isEmpty() && after.entries.any { it.videoId == add.videoId }) {
                        throw SyncPermanent("YouTube Music does not accept the same track twice in a playlist")
                    }
                    throw SyncTemporary("Playlist add not confirmed")
                }
                sid = fresh.single().setVideoId
            }
            mapping[add.entryId] = sid
            working.add(PlaylistMerge.RemoteEntry(add.videoId, sid))
        }
        current = readWithGrace(remote, remoteId)
        requireOnlyOurChange(current, working.mapTo(HashSet()) { it.setVideoId }, baseline)
        val desired = localSnaps.mapNotNull { mapping[it.entryId] }
        PlaylistMerge.moves(current.entries.map { PlaylistMerge.RemoteEntry(it.videoId, it.setVideoId) }, desired).forEach { move ->
            remote.edit(remoteId, "move", setId = move.setVideoId, before = move.beforeSetVideoId.orEmpty())
        }
        if (current.title != name && (current.title != null || link.baseName != name)) {
            remote.edit(remoteId, "rename", video = name)
        }
        val after = readWithGrace(remote, remoteId)
        val expectedVideos = localSnaps.map { it.videoId }
        if (after.entries.map { it.videoId } != expectedVideos) throw SyncTemporary("Playlist not confirmed")
        val finalLinks = localSnaps.mapIndexedNotNull { index, snap ->
            mapping[snap.entryId]?.let { sid ->
                PlaylistEntrySyncRow(snap.entryId, localId, sid, snap.videoId, index, SyncState.DONE)
            }
        }
        if (finalLinks.size != localSnaps.size) throw SyncTemporary("Playlist mapping incomplete")
        remote.requireActive()
        persistSynced(localId, name, after, localSnaps, link, remoteId, finalLinks)
        // The account answered with exactly these tracks, in this order — and now the app has written
        // that down. Set before the local record existed, it made `suspendClaim` drop the queue for a
        // pass whose base never landed: the app forgot that the account was ahead of it.
        accountConfirmed.set(true)
    }

    /**
     * After a write of ours, the account must differ from its previous state by exactly that write.
     * A row somebody else added or removed — or a rename — is a change this push did not make and
     * must not consume: applying the local copy over it is how a push deleted a track another client
     * had just added. The comparison is by identity, not order: an add lands wherever the service
     * puts it, and the move step exists precisely to fix the order afterwards.
     */
    private fun requireOnlyOurChange(
        now: ManagedPlaylist,
        expectedSetIds: Set<String>,
        baseline: ManagedPlaylist
    ) {
        val moved = accountMovedBeyondOurWrite(
            expectedSetIds = expectedSetIds,
            actualSetIds = now.entries.mapTo(HashSet()) { it.setVideoId },
            actualTitle = now.title,
            baselineTitle = baseline.title
        )
        if (moved) throw SyncRemoteMovedDuringPush()
    }

    private suspend fun pullPlaylist(
        localId: Long,
        localPlaylist: LocalPlaylist,
        localEntries: List<LocalPlaylistEntry>,
        remote: ManagedPlaylist,
        link: PlaylistSyncRow,
        authoritative: Boolean = false
    ) {
        if (!SyncAntiWipeGuard.shouldAllowPlaylistReplacement(
                localEntries.count { !isLocalFileEntry(it) }, remote.entries.size, authoritative = authoritative
            )) {
            // The mark is not written here: the conflict row does not exist yet, and writing the mark
            // ahead of it is the second source of truth this pass removes. `recordFailure` creates the
            // row and derives the mark from it, in one transaction.
            throw SyncConflict(ChoiceReference(remote.title, remote.entries.map { it.videoId to it.setVideoId }))
        }
        val oldLinks = dao.entryLinks(localId)
            .filter { it.remoteSetVideoId != null }
            .associateBy { it.remoteSetVideoId!! }
        val oldEntries = localEntries.associateBy { it.id }
        val used = HashSet<Long>()
        val newSnaps = ArrayList<SyncLocalSnapshot>(remote.entries.size)
        val newLinks = ArrayList<PlaylistEntrySyncRow>(remote.entries.size)
        remote.entries.forEachIndexed { index, entry ->
            val snapshot = ytmSongToTrack(entry.song).librarySnapshot()
            val mapped = oldLinks[entry.setVideoId]?.takeIf { it.entryId in oldEntries }
            val entryId = if (mapped != null) {
                used += mapped.entryId
                dao.updateEntry(mapped.entryId, localId, snapshot, index)
                mapped.entryId
            } else {
                dao.insertEntry(LocalPlaylistEntry(playlistId = localId, snapshot = snapshot, position = index))
            }
            newSnaps += SyncLocalSnapshot(entryId, entry.videoId, index)
            newLinks += PlaylistEntrySyncRow(entryId, localId, entry.setVideoId, entry.videoId, index, SyncState.DONE)
        }
        localEntries.filter { it.id !in used }.forEach { old ->
            // A file on the device is not in the account and never will be. Replacing the local copy
            // with the account's used to delete it along with the tracks the account really removed.
            if (isLocalFileEntry(old)) return@forEach
            dao.deleteEntry(old.id, localId)
            dao.deleteEntryLink(old.id)
        }
        remote.title?.takeIf(String::isNotBlank)?.let { title ->
            if (title != localPlaylist.name) dao.renamePlaylist(localId, title)
        }
        persistSynced(localId, remote.title ?: localPlaylist.name, remote, newSnaps, link, link.remotePlaylistId!!, newLinks)
    }

    private suspend fun persistSynced(
        localId: Long,
        name: String,
        remote: ManagedPlaylist,
        localSnaps: List<SyncLocalSnapshot>,
        link: PlaylistSyncRow,
        remoteId: String,
        entryLinks: List<PlaylistEntrySyncRow>
    ) {
        val currentEntries = dao.readEntries(localId)
        val snaps = localSnaps.mapIndexedNotNull { index, snap ->
            currentEntries.firstOrNull { it.id == snap.entryId }?.let { entry ->
                SyncLocalSnapshot(entry.id, snap.videoId, index)
            }
        }
        // One act: the base is rewritten and every question asked before it ends with it. Rewriting
        // the base without ending the question left an orphan reference that the recovery pass read
        // as an open question — the banner came back on a playlist that was already synchronised, and
        // answering it re-opened a conflict between two identical playlists.
        dao.settlePlaylist(
            link.accountScope,
            localId,
            link.copy(
                remotePlaylistId = remoteId,
                baseName = name,
                baseLocal = SyncSnapshots.encodeLocalPairs(snaps),
                baseRemote = SyncSnapshots.encodeRemote(remote.entries.map { PlaylistMerge.RemoteEntry(it.videoId, it.setVideoId) }),
                lastSyncedAtMs = now()
            ),
            entryLinks
        )
    }

    private fun ytmSongToTrack(song: YtmSong): Track {
        val record = Record(
            song.albumId ?: "ytm-album:${song.videoId}",
            song.album.orEmpty(),
            song.artists.joinToString(", "),
            "",
            ArtKey.Night,
            song.thumbnail
        )
        return Track(YTM_PREFIX + song.videoId, song.title, record, song.seconds, song.artists, song.thumbnail?.let { ArtKey.Night })
    }

    companion object {
        private val processMutex = Mutex()
        private const val CONFLICT = "CONFLICT"

        /**
         * A conflict that arrived without the account state it was raised about. It is a pass to
         * redo, not a question: the next read rebuilds the reference and asks with it.
         */
        private const val CONFLICT_REREFERENCE = "CONFLICT_REREFERENCE"
        private const val OWNERSHIP_UNVERIFIED = "PLAYLIST_OWNERSHIP_UNVERIFIED"
        private const val MAX_ATTEMPTS = 10
        private val SAFE_VIDEO_ID = Regex("^[A-Za-z0-9_-]{6,32}$")
        /** An occurrence id is YouTube's, not ours, and can be shorter than a video id. */
        private val SAFE_SET_VIDEO_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val SAFE_PLAYLIST_ID = Regex("^[A-Za-z0-9_-]{8,64}$")
    }
}

/**
 * One outbox row carries the video id and how much of the track was actually heard: the watchtime
 * ping is what makes a play count, and the outbox is written when the play is over. Encoded into the
 * existing `value` column, so no schema change is needed, and a row written before the seconds rode
 * along still reads back as a play with no seconds.
 */
internal fun historyValue(videoId: String, playedMs: Long): String =
    "$videoId|${(playedMs / 1_000L).coerceAtLeast(0L)}"

internal fun parseHistoryValue(value: String): Pair<String, Long> {
    val videoId = value.substringBefore('|')
    val seconds = value.substringAfter('|', "").toLongOrNull() ?: 0L
    return videoId to seconds
}
