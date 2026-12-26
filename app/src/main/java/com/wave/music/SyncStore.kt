package com.wave.music

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

internal object SyncKind {
    const val LIKE = "like"
    const val ALBUM = "album"
    const val ARTIST = "artist"
    const val PLAYLIST_SYNC = "playlist_sync"
    const val PLAYLIST_DELETE = "playlist_delete"
    const val HISTORY = "history"
}

internal object SyncState {
    const val PENDING = "PENDING"
    const val INFLIGHT = "INFLIGHT"
    const val RETRY = "RETRY"
    /**
     * A question waiting for an answer. It always carries the account state it was asked about in
     * `value`; a conflict without one is not a question and is never written as this state.
     */
    const val CONFLICT = "CONFLICT"
    /**
     * A write that may have reached the account and never came back. Not a question: nobody is
     * being asked anything, and the screen offers a decision (delete, unlink, retry) rather than a
     * choice between versions.
     *
     * It used to be written as `CONFLICT`, which made a hold and a question the same row state. Every
     * query then had to tell them apart by looking at `value` and `lastError` at once, and the places
     * that did it disagreed with each other.
     */
    const val HELD = "HELD"
    const val FAILED = "FAILED"
    const val DONE = "DONE"
    const val CANCELLED = "CANCELLED"
    const val WAITING_CONNECTION = "WAITING_CONNECTION"
}

internal object PlaylistOwnership {
    const val LOCAL = "LOCAL"
    const val OWNED = "OWNED"
    const val SAVED = "SAVED"
    const val READ_ONLY = "READ_ONLY"
}

/** One durable remote mutation. A row is removed only after the remote result is confirmed. */
@Entity(
    tableName = "sync_outbox",
    indices = [
        Index(value = ["accountScope", "state", "nextAttemptAtMs"]),
        Index("localPlaylistId"),
        Index(value = ["accountScope", "kind", "targetId"])
    ]
)
internal data class SyncOutboxRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountScope: String,
    val kind: String,
    val targetId: String = "",
    val localPlaylistId: Long = 0,
    val remotePlaylistId: String? = null,
    val value: String? = null,
    val createdAtMs: Long,
    val attempt: Int = 0,
    val nextAttemptAtMs: Long = 0,
    val state: String = SyncState.PENDING,
    val lastError: String? = null
)

/** The durable link between a local playlist and its YouTube Music counterpart. */
@Entity(tableName = "playlist_sync", indices = [Index("accountScope")])
internal data class PlaylistSyncRow(
    @PrimaryKey val localPlaylistId: Long,
    val remotePlaylistId: String? = null,
    val accountScope: String,
    val ownership: String = PlaylistOwnership.LOCAL,
    val baseName: String? = null,
    val baseLocal: String = "[]",
    val baseRemote: String = "[]",
    val lastSyncedAtMs: Long = 0,
    val syncEnabled: Boolean = true,
    val lastError: String? = null
)

/** Stable local entry identity and the remote setVideoId for intentional duplicates. */
@Entity(
    tableName = "playlist_entry_sync",
    primaryKeys = ["entryId"],
    indices = [Index("playlistId"), Index("remoteSetVideoId")]
)
internal data class PlaylistEntrySyncRow(
    val entryId: Long,
    val playlistId: Long,
    val remoteSetVideoId: String? = null,
    val videoId: String? = null,
    val position: Int = 0,
    val syncState: String = SyncState.PENDING
)

/** Source metadata for an imported Spotify playlist; it never stores Spotify credentials. */
@Entity(tableName = "spotify_sync", indices = [Index("spotifyId")])
internal data class SpotifySyncRow(
    @PrimaryKey val localPlaylistId: Long,
    val spotifyId: String,
    val accountScope: String,
    val baseEntries: String = "[]",
    val lastSyncedAtMs: Long = 0,
    val syncEnabled: Boolean = true,
    val autoUpdate: Boolean = false
)

/** Per-account last successful sync and last recoverable error. */
@Entity(tableName = "sync_meta")
internal data class SyncMetaRow(
    @PrimaryKey val accountScope: String,
    val lastSuccessAtMs: Long = 0,
    val lastError: String? = null
)

internal const val SYNC_RESULT_UNKNOWN = "SYNC_RESULT_UNKNOWN"
internal const val SYNC_AUTHORIZATION_INTERRUPTED = "AUTHORIZATION_INTERRUPTED"

internal fun needsHoldAfterUncertainMutation(kind: String): Boolean =
    kind == SyncKind.PLAYLIST_SYNC || kind == SyncKind.PLAYLIST_DELETE || kind == SyncKind.HISTORY

internal suspend fun selectOwnedSyncRow(
    auth: SyncSessionGrant,
    stillAuthorized: () -> Boolean,
    select: suspend (String) -> SyncOutboxRow?
): SyncOutboxRow? {
    if (!stillAuthorized()) return null
    return select(auth.accountScope)?.takeIf { it.accountScope == auth.accountScope && stillAuthorized() }
}

internal fun ownsSyncPlaylist(row: SyncOutboxRow, link: PlaylistSyncRow): Boolean =
    row.accountScope == link.accountScope && row.localPlaylistId == link.localPlaylistId &&
        link.ownership in setOf(PlaylistOwnership.LOCAL, PlaylistOwnership.OWNED) &&
        (row.remotePlaylistId == null || row.remotePlaylistId == link.remotePlaylistId)

internal fun canDeleteSyncPlaylist(row: SyncOutboxRow, link: PlaylistSyncRow): Boolean =
    ownsSyncPlaylist(row, link) && link.ownership == PlaylistOwnership.OWNED &&
        !row.remotePlaylistId.isNullOrBlank()

/**
 * The local playlist that publishes [remoteId], when this account still syncs it. A removal from
 * that remote playlist belongs in the local owner, which is what keeps the two copies equal.
 */
internal fun syncWriterOfRemotePlaylist(links: List<PlaylistSyncRow>, remoteId: String): Long? =
    links.firstOrNull { link ->
        link.remotePlaylistId == remoteId && link.syncEnabled &&
            link.ownership in setOf(PlaylistOwnership.LOCAL, PlaylistOwnership.OWNED)
    }?.localPlaylistId

/**
 * Account playlists the picker may offer as a remote target. A playlist the sync engine writes to
 * is already listed as a local playlist, so offering its remote id again would be one destination
 * twice — and the second copy would bypass the engine that keeps the two in step.
 */
internal fun unmanagedAccountPlaylists(account: List<Record>, links: List<PlaylistSyncRow>): List<Record> =
    account.filter { syncWriterOfRemotePlaylist(links, it.id) == null }

@Dao
internal abstract class SyncDao {
    @Insert
    abstract suspend fun insertOutbox(row: SyncOutboxRow): Long

    @Update
    abstract suspend fun updateOutbox(row: SyncOutboxRow)

    @Query("SELECT EXISTS(SELECT 1 FROM sync_outbox WHERE accountScope = :scope AND state = 'HELD' AND ((:localId > 0 AND localPlaylistId = :localId AND kind IN ('playlist_sync','playlist_delete')) OR (:localId = 0 AND kind = 'history' AND targetId = :target)))")
    abstract suspend fun hasSafetyHold(scope: String, localId: Long, target: String): Boolean

    @Query("SELECT * FROM sync_outbox WHERE id = :id")
    abstract suspend fun outboxById(id: Long): SyncOutboxRow?

    @Query("DELETE FROM sync_outbox WHERE id = :id")
    abstract suspend fun deleteOutbox(id: Long)

    @Query("DELETE FROM sync_outbox WHERE accountScope = :scope AND kind = :kind AND targetId = :target AND state IN ('PENDING','RETRY','WAITING_CONNECTION')")
    abstract suspend fun cancelPending(scope: String, kind: String, target: String)

    @Query("SELECT * FROM sync_outbox WHERE accountScope = :scope AND state IN ('PENDING','RETRY') AND nextAttemptAtMs <= :now ORDER BY id LIMIT 1")
    abstract suspend fun nextDue(scope: String, now: Long): SyncOutboxRow?

    @Query("SELECT * FROM sync_outbox WHERE accountScope = :scope AND state = 'INFLIGHT' ORDER BY id")
    abstract suspend fun abandonedClaims(scope: String): List<SyncOutboxRow>

    @Query("SELECT * FROM sync_outbox WHERE accountScope = :scope AND state NOT IN ('DONE','CANCELLED') ORDER BY id")
    abstract fun observePending(scope: String): Flow<List<SyncOutboxRow>>

    @Query("SELECT COUNT(*) FROM sync_outbox WHERE accountScope = :scope AND state NOT IN ('DONE','CANCELLED')")
    abstract fun pendingCount(scope: String): Flow<Int>

    @Query("DELETE FROM sync_outbox WHERE accountScope = :scope AND kind = :kind AND state IN ('PENDING','RETRY','WAITING_CONNECTION')")
    abstract suspend fun cancelPendingKind(scope: String, kind: String)

    @Query("DELETE FROM sync_outbox WHERE accountScope = :scope AND kind = :kind AND state NOT IN ('INFLIGHT','HELD')")
    abstract suspend fun cancelKind(scope: String, kind: String)

    // A conflict waiting for an answer counts as queued: the automatic pass must leave it alone
    // instead of replacing it, which is how the reference of an open dialog used to disappear.
    @Query("SELECT * FROM sync_outbox WHERE accountScope = :scope AND kind = :kind AND targetId = :target AND (state IN ('PENDING','RETRY','WAITING_CONNECTION') OR (kind = 'playlist_sync' AND state = 'CONFLICT' AND value IS NOT NULL)) LIMIT 1")
    abstract suspend fun pendingFor(scope: String, kind: String, target: String): SyncOutboxRow?

    @Query("DELETE FROM sync_outbox WHERE accountScope = :scope AND localPlaylistId = :localId AND kind = 'playlist_sync' AND state NOT IN ('INFLIGHT','HELD','CONFLICT')")
    abstract suspend fun clearPlaylistSync(scope: String, localId: Long)

    /**
     * Drops the queued sync of one playlist, except an interrupted write and except a conflict that
     * is still waiting for an answer.
     *
     * The conflict row carries the account state the question was asked about. Deleting it in a
     * reconciliation pass — which runs on its own schedule — left the dialog open while its
     * yardstick was gone, and the answer was then measured against a fresh read that already
     * included whatever another client had added.
     */
    // Written as a positive condition, not as the negation of one. `NOT (lastError = 'CONFLICT'
    // AND value IS NOT NULL)` is NULL when lastError is NULL — and a queued choice has a NULL
    // lastError — so the DELETE skipped every decision it was supposed to drop, leaving two
    // opposite answers queued and the oldest one to run first.
    @Query("DELETE FROM sync_outbox WHERE accountScope = :scope AND localPlaylistId = :localId AND kind = 'playlist_sync' AND state NOT IN ('INFLIGHT','HELD','CONFLICT')")
    abstract suspend fun cancelPlaylistSync(scope: String, localId: Long)

    /** Drops the reference of a conflict that has just been answered. */
    @Query("DELETE FROM sync_outbox WHERE accountScope = :scope AND localPlaylistId = :localId AND kind = 'playlist_sync' AND state = 'CONFLICT' AND value IS NOT NULL")
    abstract suspend fun deleteConflictReference(scope: String, localId: Long)

    /**
     * Drops the interrupted-write hold on one playlist, which is what an explicit user decision
     * (delete, unlink, retry) does. Nothing else could release it: the hold lives in a `CONFLICT`
     * row, `retryAll` only touches failed rows, and every cancel path skips held rows — so one
     * process death during a sync used to wedge that playlist for good, in silence.
     */
    @Query("DELETE FROM sync_outbox WHERE accountScope = :scope AND localPlaylistId = :localId AND kind IN ('playlist_sync','playlist_delete') AND state = 'HELD'")
    abstract suspend fun releasePlaylistHold(scope: String, localId: Long): Int

    /**
     * Drops a queued conflict choice for this playlist. A local edit made after the choice is newer
     * than it, so the choice stops being the person's answer — and keeping it would apply an old
     * decision to content it never saw. Held rows are not choices and are left alone.
     *
     * The conflict itself is not a choice and is left alone too. It used to be deleted here, which
     * took away the yardstick of a question that was still on screen: the mark stayed on the link,
     * the banner stayed on the screen, and the dialog opened with every answer disabled and nothing
     * to click.
     */
    @Query("DELETE FROM sync_outbox WHERE localPlaylistId = :localId AND kind = 'playlist_sync' AND value IS NOT NULL AND state NOT IN ('INFLIGHT','HELD','CONFLICT')")
    abstract suspend fun cancelChosenPlaylistSync(localId: Long): Int

    /**
     * Whether this account holds a sync row for the playlist back because a create was interrupted.
     * A create leaves no remote id to reconcile against, so repeating it could make a second playlist.
     */
    @Query("SELECT EXISTS(SELECT 1 FROM sync_outbox WHERE accountScope = :scope AND localPlaylistId = :localId AND kind = 'playlist_sync' AND state = 'HELD')")
    abstract suspend fun hasPlaylistSyncHold(scope: String, localId: Long): Boolean

    /**
     * Links whose mark may disagree with the rows, whatever the disagreement is.
     *
     * Every version of this check asked a narrower question and each one missed a case: a hold
     * written by an older build left the link unmarked, and a death in the middle of `holdClaim` on
     * a link that was already marked left it saying `CONFLICT` while the row said `HELD`. The mark
     * is derived from the rows (A3), so the recovery does not need to know which way they disagree:
     * it recomputes all the links that have something to say and writes the answer. Recomputing is
     * idempotent, and the list is the links with a mark plus the links with a row — not the account.
     */
    @Query(
        "SELECT localPlaylistId FROM playlist_sync WHERE accountScope = :scope AND (lastError IS NOT NULL " +
            "OR EXISTS (SELECT 1 FROM sync_outbox AS o WHERE o.accountScope = :scope " +
            "AND o.localPlaylistId = playlist_sync.localPlaylistId " +
            "AND o.kind IN ('playlist_sync','playlist_delete') AND o.state IN ('CONFLICT','HELD')))"
    )
    abstract suspend fun marksToRestate(scope: String): List<Long>

    /**
     * Unlinks a playlist: stores the disabled tombstone, drops its hold and clears its queue, all in
     * one transaction.
     *
     * Unlinking used to be three separate writes. A process death after the first one — the hold
     * released — left a link that was still enabled, had no remote id and had no hold, and the next
     * reconciliation queued the create again: a second copy of a playlist the account already had.
     * The tombstone says sync is off, so the queue can never be rebuilt after this commit.
     */
    @Transaction
    open suspend fun disablePlaylistSync(scope: String, tombstone: PlaylistSyncRow) {
        // The derivation below would return nothing anyway: every row of this playlist is dropped.
        putLink(tombstone.copy(syncEnabled = false, remotePlaylistId = null, lastError = null))
        releasePlaylistHold(scope, tombstone.localPlaylistId)
        // Everything, not only what cancellation leaves: a conflict row that outlived the unlink
        // came back as a question with no answer — the recovery pass re-marked the disabled link and
        // the screen offered a decision the engine then refused.
        dropPlaylistSyncRows(tombstone.localPlaylistId)
        clearEntryLinks(tombstone.localPlaylistId)
    }

    /**
     * Drops every queued sync of one playlist, holds and conflict references included.
     *
     * Only for the two decisions that end the playlist's participation in sync: unlink and delete.
     * `cancelPlaylistSync` keeps a conflict row on purpose — the reference is the yardstick of a
     * question still on screen — and the hold is released before this runs. Keeping either one past
     * an unlink left a row nobody could answer: the recovery pass marked the disabled link as
     * `CONFLICT` again, `resolveConflict` refused every answer, and on a successful delete the row
     * survived the playlist it pointed at, counting in the queue forever.
     */
    @Query("DELETE FROM sync_outbox WHERE localPlaylistId = :localId AND kind = 'playlist_sync'")
    abstract suspend fun dropPlaylistSyncRows(localId: Long): Int

    /** The stored value of the newest playlist sync row, which is where a conflict keeps the account
     * state it was raised about. Read when the person answers it. */
    // `value IS NOT NULL` because a held row is also `state = 'CONFLICT'` and carries no value: the
    // newest row won the read and answered "no reference" for a question that had one.
    @Query("SELECT value FROM sync_outbox WHERE accountScope = :scope AND localPlaylistId = :localId AND kind = 'playlist_sync' AND state = 'CONFLICT' AND value IS NOT NULL ORDER BY id DESC LIMIT 1")
    abstract suspend fun playlistSyncValue(scope: String, localId: Long): String?

    /**
     * The mark the playlist screen reads, calculated from the queue rows that justify it.
     *
     * `playlist_sync.lastError` used to be written by hand in seven places — the hold, the conflict,
     * the recovery passes, the pull, the retry and the two clears — and each of them could disagree
     * with the rows it was describing. A conflict resolved without going through the dialog left its
     * reference behind and the next recovery pass put the banner back on a playlist that was already
     * synchronised. As a derived value, the two cannot disagree: one is a function of the other.
     *
     * A hold wins over a question because it is the stricter of the two: it refuses every write to
     * the account, and the screen that offers delete and unlink is the one that can clear it.
     */
    @Query(
        "SELECT CASE " +
            "WHEN EXISTS (SELECT 1 FROM sync_outbox WHERE accountScope = :scope AND localPlaylistId = :localId AND state = 'HELD') " +
            "THEN (SELECT lastError FROM sync_outbox WHERE accountScope = :scope AND localPlaylistId = :localId AND state = 'HELD' ORDER BY id DESC LIMIT 1) " +
            "WHEN EXISTS (SELECT 1 FROM sync_outbox WHERE accountScope = :scope AND localPlaylistId = :localId AND kind = 'playlist_sync' AND state = 'CONFLICT') " +
            "THEN 'CONFLICT' " +
            "ELSE NULL END"
    )
    abstract suspend fun syncMarkFor(scope: String, localId: Long): String?

    /**
     * Ends every question and hold this playlist still had.
     *
     * A pass that reaches the base rewrite has read the account, merged it and written the result:
     * any question asked before it is about a state that no longer exists, and keeping the row meant
     * the recovery pass re-marked a playlist that was already synchronised — a banner nobody could
     * dismiss because there was nothing left to answer.
     *
     * `playlist_delete` is not touched: a hold on a pending deletion is about a different promise.
     */
    @Query("DELETE FROM sync_outbox WHERE accountScope = :scope AND localPlaylistId = :localId AND kind = 'playlist_sync' AND state IN ('CONFLICT','HELD')")
    abstract suspend fun endPlaylistQuestions(scope: String, localId: Long): Int

    /**
     * The write that ends a pass: links, entries, the base and the mark, as one transaction.
     *
     * Split apart, a process death between rewriting the base and ending the question left the two
     * disagreeing — the design's whole point is that there is one moment where the playlist becomes
     * synchronised, and it either happened or it did not.
     */
    @Transaction
    open suspend fun settlePlaylist(
        scope: String,
        localId: Long,
        link: PlaylistSyncRow,
        entryLinks: List<PlaylistEntrySyncRow>
    ) {
        clearEntryLinks(localId)
        putEntryLinks(entryLinks)
        putLink(link)
        endPlaylistQuestions(scope, localId)
        restateMark(scope, localId)
    }

    /**
     * Rewrites the mark from the rows. The only writer of `playlist_sync.lastError` outside the
     * tombstone, which ends the link's participation and clears it by construction.
     */
    @Transaction
    open suspend fun restateMark(scope: String, localId: Long) {
        if (localId <= 0) return
        val link = link(localId)?.takeIf { it.accountScope == scope } ?: return
        val mark = syncMarkFor(scope, localId)
        if (link.lastError != mark) putLink(link.copy(lastError = mark))
    }

    /**
     * Records a hold: the row, the mark it implies and the account's last error, as one write.
     *
     * Split, a death in between left a row that holds a playlist the screen still shows as healthy —
     * and a link already marked `CONFLICT` was never re-marked, because the recovery only looked for
     * links with no mark at all.
     */
    @Transaction
    open suspend fun claimHold(row: SyncOutboxRow, meta: SyncMetaRow) {
        updateOutbox(row)
        if (row.localPlaylistId > 0 && row.kind != SyncKind.HISTORY) {
            restateMark(row.accountScope, row.localPlaylistId)
        }
        putMeta(meta)
    }

    /** Releases a hold and recomputes the mark as one write: the mark is derived from these rows. */
    @Transaction
    open suspend fun releaseHoldAndRestate(scope: String, localId: Long) {
        releasePlaylistHold(scope, localId)
        restateMark(scope, localId)
    }

    /**
     * The answer to a question, as one write: the hold goes, the question's row goes, the mark
     * follows both. Split, a death in the middle left a link marked `CONFLICT` with no row behind it
     * — a banner the screen cannot open and the engine will never answer.
     */
    @Transaction
    open suspend fun consumeQuestion(scope: String, localId: Long) {
        releasePlaylistHold(scope, localId)
        deleteConflictReference(scope, localId)
        restateMark(scope, localId)
    }

    /** Drops this playlist's queue rows, its hold and its mark, as one write. */
    @Transaction
    open suspend fun dropRowsAndRelease(scope: String, localId: Long) {
        dropPlaylistSyncRows(localId)
        releasePlaylistHold(scope, localId)
        restateMark(scope, localId)
    }

    /**
     * Records a failure: the row, the mark the playlist screen reads and the account's last error,
     * as one write.
     *
     * A conflict written without its mark left a reference nobody was asked about: the row is not
     * scheduled, the hold recovery ignores it, and the screen offers nothing to resolve, so the
     * playlist stayed parked forever if the process died in between. The mark is recalculated from
     * the row instead of passed in, so the argument cannot say something the row does not.
     */
    @Transaction
    open suspend fun recordFailureRow(
        row: SyncOutboxRow,
        meta: SyncMetaRow
    ) {
        updateOutbox(row)
        restateMark(row.accountScope, row.localPlaylistId)
        putMeta(meta)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putLink(row: PlaylistSyncRow)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun putNewLink(row: PlaylistSyncRow): Long

    @Query("DELETE FROM playlist_sync WHERE localPlaylistId = :id AND accountScope = :scope")
    abstract suspend fun deleteOwnedLink(id: Long, scope: String)

    @Query("SELECT * FROM playlist_sync WHERE localPlaylistId = :id")
    abstract suspend fun link(id: Long): PlaylistSyncRow?

    @Query("SELECT * FROM playlist_sync WHERE localPlaylistId = :id")
    abstract fun observeLink(id: Long): Flow<PlaylistSyncRow?>

    @Query("SELECT * FROM playlist_sync WHERE accountScope = :scope")
    abstract fun observeLinks(scope: String): Flow<List<PlaylistSyncRow>>

    @Query("SELECT * FROM playlist_sync WHERE accountScope = :scope")
    abstract suspend fun links(scope: String): List<PlaylistSyncRow>

    @Query("DELETE FROM playlist_sync WHERE localPlaylistId = :id")
    abstract suspend fun deleteLink(id: Long)

    @Query("SELECT * FROM playlists")
    abstract suspend fun allPlaylists(): List<LocalPlaylist>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putEntryLink(row: PlaylistEntrySyncRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putEntryLinks(rows: List<PlaylistEntrySyncRow>)

    @Query("SELECT * FROM playlist_entry_sync WHERE playlistId = :playlistId")
    abstract suspend fun entryLinks(playlistId: Long): List<PlaylistEntrySyncRow>

    @Query("SELECT * FROM playlist_entry_sync WHERE playlistId = :playlistId")
    abstract fun observeEntryLinks(playlistId: Long): Flow<List<PlaylistEntrySyncRow>>

    @Query("DELETE FROM playlist_entry_sync WHERE playlistId = :playlistId")
    abstract suspend fun clearEntryLinks(playlistId: Long)

    @Query("DELETE FROM playlist_entry_sync WHERE entryId = :entryId")
    abstract suspend fun deleteEntryLink(entryId: Long)

    @Query("SELECT COUNT(*) FROM sync_outbox WHERE accountScope = :scope AND state NOT IN ('DONE','CANCELLED')")
    abstract suspend fun countPending(scope: String): Int

    @Query("UPDATE sync_outbox SET state = 'PENDING', nextAttemptAtMs = :now, lastError = NULL WHERE accountScope = :scope AND state IN ('FAILED','WAITING_CONNECTION','RETRY') AND (lastError IS NULL OR lastError != 'PLAYLIST_OWNERSHIP_UNVERIFIED')")
    abstract suspend fun retryAll(scope: String, now: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putMeta(row: SyncMetaRow)

    @Query("SELECT * FROM sync_meta WHERE accountScope = :scope")
    abstract fun observeMeta(scope: String): Flow<SyncMetaRow?>

    @Query("SELECT * FROM sync_meta WHERE accountScope = :scope")
    abstract suspend fun meta(scope: String): SyncMetaRow?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putSpotify(row: SpotifySyncRow)

    @Query("SELECT * FROM spotify_sync WHERE localPlaylistId = :id")
    abstract suspend fun spotify(id: Long): SpotifySyncRow?

    @Query("SELECT * FROM spotify_sync")
    abstract suspend fun allSpotify(): List<SpotifySyncRow>

    @Query("SELECT * FROM spotify_sync WHERE localPlaylistId = :id")
    abstract fun observeSpotify(id: Long): Flow<SpotifySyncRow?>

    @Query("DELETE FROM spotify_sync WHERE localPlaylistId = :id")
    abstract suspend fun deleteSpotify(id: Long)

    @Query("SELECT * FROM playlists WHERE id = :id")
    abstract suspend fun playlist(id: Long): LocalPlaylist?

    @Query("SELECT * FROM playlist_entries WHERE playlistId = :id ORDER BY position, id")
    abstract suspend fun readEntries(id: Long): List<LocalPlaylistEntry>

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_entries WHERE playlistId = :playlistId")
    abstract suspend fun nextEntryPosition(playlistId: Long): Int

    @Insert
    abstract suspend fun insertEntry(entry: LocalPlaylistEntry): Long

    @Insert
    abstract suspend fun insertPlaylist(playlist: LocalPlaylist): Long

    @Query("UPDATE playlist_entries SET snapshot = :snapshot, position = :position WHERE id = :entryId AND playlistId = :playlistId")
    abstract suspend fun updateEntry(entryId: Long, playlistId: Long, snapshot: String, position: Int)

    @Query("DELETE FROM playlist_entries WHERE id = :entryId AND playlistId = :playlistId")
    abstract suspend fun deleteEntry(entryId: Long, playlistId: Long)

    @Query("DELETE FROM playlist_entries WHERE playlistId = :playlistId")
    abstract suspend fun clearEntries(playlistId: Long)

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    abstract suspend fun renamePlaylist(id: Long, name: String)

    @Query("DELETE FROM playlists WHERE id = :id")
    abstract suspend fun deletePlaylist(id: Long)

    @Transaction
    open suspend fun replaceEntries(playlistId: Long, rows: List<LocalPlaylistEntry>) {
        clearEntries(playlistId)
        rows.forEachIndexed { index, entry ->
            insertEntry(entry.copy(id = 0, playlistId = playlistId, position = index))
        }
    }
}
