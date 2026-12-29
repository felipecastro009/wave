package com.wave.music

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName = "favorites")
internal data class LibraryFavorite(@PrimaryKey val id: String, val snapshot: String? = null)

@Entity(
    tableName = "listening_history",
    indices = [Index(value = ["playedAt", "id"], orders = [Index.Order.DESC, Index.Order.ASC])]
)
internal data class LibraryHistory(@PrimaryKey val id: String, val snapshot: String, val playedAt: Long)

@Entity(tableName = "playlists")
internal data class LocalPlaylist(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String)

@Entity(
    tableName = "playlist_entries",
    foreignKeys = [ForeignKey(entity = LocalPlaylist::class, parentColumns = ["id"],
        childColumns = ["playlistId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("playlistId")]
)
internal data class LocalPlaylistEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val snapshot: String,
    val position: Int = 0
)

@Entity(
    tableName = "play_events",
    indices = [Index("trackId"), Index("startedAtMs")]
)
internal data class PlayEventRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackId: String,
    val artistKey: String,
    val startedAtMs: Long,
    val playedMs: Long,
    val durationMs: Long,
    val completionRatio: Float,
    val skippedEarly: Boolean,
    val repeated: Boolean,
    val hourBucket: Int,
    val sourceType: String,
    // Fase 1 do motor: docs/research/recommendation-engine/17-evaluation-metrics.md. O default mora
    // nos dois lados — aqui e no ALTER da migração 6→7 — porque o Room compara os dois na validação
    // logo depois do upgrade: declarar em um lugar só faz a validação falhar no aparelho de quem já
    // tinha banco, e não no teste do banco vazio.
    @ColumnInfo(defaultValue = "'UNKNOWN'") val endReason: String = "UNKNOWN",
    @ColumnInfo(defaultValue = "''") val playOrigin: String = "",
    @ColumnInfo(defaultValue = "'unknown'") val surface: String = "unknown",
    @ColumnInfo(defaultValue = "''") val sessionId: String = "",
    @ColumnInfo(defaultValue = "''") val accountScope: String = "",
    @ColumnInfo(defaultValue = "''") val recordingKey: String = "",
    @ColumnInfo(defaultValue = "-1") val queuePosition: Int = -1,
    @ColumnInfo(defaultValue = "-1") val sourceRank: Int = -1,
    @ColumnInfo(defaultValue = "'unknown'") val strategyId: String = "unknown"
)

/**
 * What one generated queue put in front of the listener.
 *
 * `play_events` only knows what was started, so "how much of what was offered was even tried" has no
 * denominator — the taxas de skip e de novidade aceita mediam o que foi iniciado contra o que foi
 * iniciado. Kept for seven days, the shortest-lived thing the app stores, on purpose.
 */
@Entity(
    tableName = "play_impressions",
    indices = [Index("shownAtMs"), Index("sessionId")]
)
internal data class PlayImpressionRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val strategyId: String,
    val queuePosition: Int,
    val trackId: String,
    val shownAtMs: Long,
    /**
     * How long the queue took to be ready: the request that produced it, until it was installed.
     * Repeated on every row of the generation — it is a property of the queue, and a second table
     * for one number would be a second schema to keep.
     */
    val generationLatencyMs: Long
)

/**
 * Seven days, the shortest-lived thing the app stores. It is also the ceiling the contract declared:
 * longer curves of exposure are not measured in this phase, so keeping them would be storage without
 * a question.
 */
internal const val IMPRESSION_RETENTION_MS = 7L * 24L * 60L * 60L * 1_000L

@Entity(tableName = "track_feedback")
internal data class TrackFeedbackRow(
    @PrimaryKey val trackId: String,
    val artistKey: String,
    val state: String,
    val updatedAtMs: Long
)

@Dao
internal abstract class LibraryDao {
    @Query("SELECT * FROM favorites ORDER BY id")
    abstract fun favorites(): Flow<List<LibraryFavorite>>

    /** Light projection for the saved-id set; snapshots are parsed only by screens that need them. */
    @Query("SELECT id FROM favorites ORDER BY id")
    abstract fun favoriteIds(): Flow<List<String>>

    @Query("DELETE FROM favorites WHERE id = :id")
    abstract suspend fun removeFavorite(id: String): Int

    @Insert
    abstract suspend fun insertFavorite(favorite: LibraryFavorite)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putFavorite(favorite: LibraryFavorite)

    @Transaction
    open suspend fun toggleFavorite(favorite: LibraryFavorite) {
        if (removeFavorite(favorite.id) == 0) insertFavorite(favorite)
    }

    @Upsert
    abstract suspend fun recordPlayback(entry: LibraryHistory)

    @Query("SELECT * FROM listening_history ORDER BY playedAt DESC, id LIMIT 50")
    abstract fun history(): Flow<List<LibraryHistory>>

    /** The stored total. `history()` is capped at 50 rows for the screen, so its size is not this. */
    @Query("SELECT COUNT(*) FROM listening_history")
    abstract suspend fun historyCount(): Int

    @Query("DELETE FROM listening_history")
    abstract suspend fun clearHistory()

    @Query("SELECT * FROM playlists ORDER BY id DESC")
    abstract fun playlists(): Flow<List<LocalPlaylist>>

    @Query("SELECT * FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position, id")
    abstract fun entries(playlistId: Long): Flow<List<LocalPlaylistEntry>>

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_entries WHERE playlistId = :playlistId")
    abstract suspend fun nextEntryPosition(playlistId: Long): Int

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    abstract suspend fun renamePlaylist(id: Long, name: String)

    @Query("DELETE FROM playlists WHERE id = :id")
    abstract suspend fun deletePlaylist(id: Long)

    @Transaction
    open suspend fun restoreBackup(data: BackupData) = WaveBackup.restore(this, data)

    @Transaction
    open suspend fun replaceIfUnchanged(id: Long, expected: List<LocalPlaylistEntry>, tracks: List<String>) {
        check(readEntries(id) == expected)
        clearEntries(id)
        tracks.forEach { addEntry(LocalPlaylistEntry(playlistId = id, snapshot = it)) }
    }

    @Query("SELECT * FROM playlist_entries WHERE playlistId = :id ORDER BY position, id")
    abstract suspend fun readEntries(id: Long): List<LocalPlaylistEntry>

    @Insert
    abstract suspend fun insertPlaylist(playlist: LocalPlaylist): Long

    @Insert
    abstract suspend fun insertEntry(entry: LocalPlaylistEntry): Long

    /** New rows always append; existing positions stay stable for remote playlist identity. */
    open suspend fun addEntry(entry: LocalPlaylistEntry) {
        insertEntry(entry.copy(position = nextEntryPosition(entry.playlistId)))
    }

    /** Undo keeps the occurrence id so ORDER BY id restores its original slot; a taken id is ignored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun restoreEntry(entry: LocalPlaylistEntry): Long

    @Query("DELETE FROM playlist_entries WHERE id = :entryId AND playlistId = :playlistId")
    abstract suspend fun removeEntry(playlistId: Long, entryId: Long)

    @Query("DELETE FROM playlist_entries WHERE playlistId = :playlistId")
    abstract suspend fun clearEntries(playlistId: Long)

    /** Persists a new order without replacing the occurrence ids used by remote playlist mappings. */
    @Query("UPDATE playlist_entries SET position = :position WHERE id = :entryId AND playlistId = :playlistId")
    abstract suspend fun setEntryPosition(entryId: Long, playlistId: Long, position: Int)

    @Transaction
    open suspend fun reorderEntries(playlistId: Long, ordered: List<LocalPlaylistEntry>) {
        ordered.forEachIndexed { index, entry -> setEntryPosition(entry.id, playlistId, index) }
    }

    @Transaction
    open suspend fun createPlaylistWithTrack(name: String, snapshot: String) {
        val id = insertPlaylist(LocalPlaylist(name = name))
        addEntry(LocalPlaylistEntry(playlistId = id, snapshot = snapshot))
    }

    /** Parent and all children commit or roll back together; callers resolve matches before this. */
    @Transaction
    open suspend fun createPlaylistWithTracks(name: String, snapshots: List<String>): Long {
        val id = insertPlaylist(LocalPlaylist(name = name))
        snapshots.forEach { snapshot -> addEntry(LocalPlaylistEntry(playlistId = id, snapshot = snapshot)) }
        return id
    }

    /** The row id, so the reason the entry ended can be written when the entry actually ends. */
    @Insert
    abstract suspend fun insertPlayEvent(event: PlayEventRow): Long

    /**
     * Writes why an entry ended, after the fact.
     *
     * The row is created at the eligibility milestone, when the destinations are published, and the
     * end is only known later — a natural end, a skip, a failure. This is the only column the close
     * touches: the numbers stay as the milestone published them, so the completion rate keeps being
     * comparable with the history written before this version.
     */
    @Query("UPDATE play_events SET endReason = :reason WHERE id = :id")
    abstract suspend fun setPlayEventEndReason(id: Long, reason: String): Int

    @Query("DELETE FROM play_events WHERE id NOT IN (SELECT id FROM play_events ORDER BY startedAtMs DESC, id DESC LIMIT :maxRows)")
    abstract suspend fun prunePlayEvents(maxRows: Int = 10_000)

    @Query("SELECT * FROM play_events ORDER BY startedAtMs DESC, id DESC LIMIT :limit")
    abstract suspend fun recentPlayEvents(limit: Int = 200): List<PlayEventRow>

    @Query("SELECT * FROM play_events ORDER BY startedAtMs DESC, id DESC LIMIT :limit")
    abstract fun observePlayEvents(limit: Int = 2_000): Flow<List<PlayEventRow>>

    @Query("DELETE FROM play_events")
    abstract suspend fun clearPlayEvents()

    @Insert
    abstract suspend fun insertImpressions(rows: List<PlayImpressionRow>)

    /**
     * The impressions inside the window, oldest first, capped at [limit] **newest** rows.
     *
     * The cap is what a reader can hold, not what the table keeps: taking the first [limit] rows in
     * insertion order would hand back the oldest ones and silently drop the queue that was shown a
     * minute ago — the only ones a fresh report is about.
     *
     * The window has two ends. The past one is the declared retention; the future one exists because
     * `shownAtMs` is the wall clock, and a phone whose clock is set back keeps rows dated ahead of
     * now. They used to sort as the newest of all and push everything the listener had actually been
     * shown out of the result.
     */
    @Query(
        "SELECT * FROM (SELECT * FROM play_impressions " +
            "WHERE shownAtMs >= :cutoffMs AND shownAtMs <= :ceilingMs " +
            "ORDER BY shownAtMs DESC, id DESC LIMIT :limit) ORDER BY shownAtMs ASC, id ASC"
    )
    abstract suspend fun recentImpressions(
        limit: Int = 2_000,
        cutoffMs: Long = Long.MIN_VALUE,
        ceilingMs: Long = Long.MAX_VALUE
    ): List<PlayImpressionRow>

    /**
     * How many impressions are inside the window, without the read cap.
     *
     * The report divides by what a generated queue showed, and the read hands back at most
     * [limit][recentImpressions]; when the window holds more than that, the denominator is a cut of
     * the population and has to say so.
     */
    @Query("SELECT COUNT(*) FROM play_impressions WHERE shownAtMs >= :cutoffMs AND shownAtMs <= :ceilingMs")
    abstract suspend fun countImpressions(cutoffMs: Long, ceilingMs: Long): Int

    /** The retention sweep: what a generated queue showed stops existing after [IMPRESSION_RETENTION_MS]. */
    @Query("DELETE FROM play_impressions WHERE shownAtMs < :cutoffMs")
    abstract suspend fun pruneImpressions(cutoffMs: Long): Int

    @Query("DELETE FROM play_impressions")
    abstract suspend fun clearImpressions()

    @Query("DELETE FROM track_feedback")
    abstract suspend fun clearTrackFeedback()

    @Upsert
    abstract suspend fun upsertFeedback(row: TrackFeedbackRow)

    @Query("DELETE FROM track_feedback WHERE trackId = :trackId")
    abstract suspend fun removeFeedback(trackId: String)

    @Query("SELECT trackId FROM track_feedback WHERE state = 'DISLIKED'")
    abstract fun dislikedTrackIds(): Flow<List<String>>
}

@Database(
    entities = [
        LibraryFavorite::class,
        LibraryHistory::class,
        LocalPlaylist::class,
        LocalPlaylistEntry::class,
        PlayEventRow::class,
        PlayImpressionRow::class,
        TrackFeedbackRow::class,
        SyncOutboxRow::class,
        PlaylistSyncRow::class,
        PlaylistEntrySyncRow::class,
        SpotifySyncRow::class,
        SyncMetaRow::class,
        PlaylistFolderRow::class,
        PlaylistFolderItemRow::class
    ],
    version = 7, exportSchema = true
)
internal abstract class LocalLibrary : RoomDatabase() {
    abstract fun dao(): LibraryDao
    abstract fun syncDao(): SyncDao
    abstract fun folderDao(): PlaylistFolderDao

    companion object {
        private var instance: LocalLibrary? = null

        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `play_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `artistKey` TEXT NOT NULL,
                        `startedAtMs` INTEGER NOT NULL,
                        `playedMs` INTEGER NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `completionRatio` REAL NOT NULL,
                        `skippedEarly` INTEGER NOT NULL,
                        `repeated` INTEGER NOT NULL,
                        `hourBucket` INTEGER NOT NULL,
                        `sourceType` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_events_trackId` ON `play_events` (`trackId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_events_startedAtMs` ON `play_events` (`startedAtMs`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `track_feedback` (
                        `trackId` TEXT NOT NULL,
                        `artistKey` TEXT NOT NULL,
                        `state` TEXT NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`trackId`)
                    )
                    """.trimIndent()
                )
            }
        }

        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_listening_history_playedAt_id` " +
                        "ON `listening_history` (`playedAt` DESC, `id` ASC)"
                )
            }
        }

        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `playlist_entries` ADD COLUMN `position` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_outbox` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `accountScope` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `targetId` TEXT NOT NULL,
                        `localPlaylistId` INTEGER NOT NULL,
                        `remotePlaylistId` TEXT,
                        `value` TEXT,
                        `createdAtMs` INTEGER NOT NULL,
                        `attempt` INTEGER NOT NULL,
                        `nextAttemptAtMs` INTEGER NOT NULL,
                        `state` TEXT NOT NULL,
                        `lastError` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_accountScope_state_nextAttemptAtMs` ON `sync_outbox` (`accountScope`, `state`, `nextAttemptAtMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_localPlaylistId` ON `sync_outbox` (`localPlaylistId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_accountScope_kind_targetId` ON `sync_outbox` (`accountScope`, `kind`, `targetId`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `playlist_sync` (
                        `localPlaylistId` INTEGER NOT NULL,
                        `remotePlaylistId` TEXT,
                        `accountScope` TEXT NOT NULL,
                        `ownership` TEXT NOT NULL,
                        `baseName` TEXT,
                        `baseLocal` TEXT NOT NULL,
                        `baseRemote` TEXT NOT NULL,
                        `lastSyncedAtMs` INTEGER NOT NULL,
                        `syncEnabled` INTEGER NOT NULL,
                        `lastError` TEXT,
                        PRIMARY KEY(`localPlaylistId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_sync_accountScope` ON `playlist_sync` (`accountScope`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `playlist_entry_sync` (
                        `entryId` INTEGER NOT NULL,
                        `playlistId` INTEGER NOT NULL,
                        `remoteSetVideoId` TEXT,
                        `videoId` TEXT,
                        `position` INTEGER NOT NULL,
                        `syncState` TEXT NOT NULL,
                        PRIMARY KEY(`entryId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_entry_sync_playlistId` ON `playlist_entry_sync` (`playlistId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_entry_sync_remoteSetVideoId` ON `playlist_entry_sync` (`remoteSetVideoId`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `spotify_sync` (
                        `localPlaylistId` INTEGER NOT NULL,
                        `spotifyId` TEXT NOT NULL,
                        `accountScope` TEXT NOT NULL,
                        `baseEntries` TEXT NOT NULL,
                        `lastSyncedAtMs` INTEGER NOT NULL,
                        `syncEnabled` INTEGER NOT NULL,
                        `autoUpdate` INTEGER NOT NULL,
                        PRIMARY KEY(`localPlaylistId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_spotify_sync_spotifyId` ON `spotify_sync` (`spotifyId`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_meta` (
                        `accountScope` TEXT NOT NULL,
                        `lastSuccessAtMs` INTEGER NOT NULL,
                        `lastError` TEXT,
                        PRIMARY KEY(`accountScope`)
                    )
                    """.trimIndent()
                )
            }
        }

        internal val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `playlist_folders` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `accountScope` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `createdAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_playlist_folders_accountScope_position` " +
                        "ON `playlist_folders` (`accountScope`, `position`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `playlist_folder_items` (
                        `folderId` INTEGER NOT NULL,
                        `playlistKey` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        PRIMARY KEY(`folderId`, `playlistKey`),
                        FOREIGN KEY(`folderId`) REFERENCES `playlist_folders`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_playlist_folder_items_folderId` " +
                        "ON `playlist_folder_items` (`folderId`)"
                )
            }
        }

        /**
         * Separates a hold from a question in the queue.
         *
         * Both were written as `CONFLICT`, and every query had to tell them apart by inspecting
         * `value` and `lastError` together — which is where most of the sync defects came from.
         * The first statement moves the holds to their own state; the second demotes a conflict
         * that was written without the account state it was raised about, which is a question that
         * cannot be answered and therefore is not one. It becomes a pass to redo: the next read
         * rebuilds the reference and asks with it. The third puts the link back in agreement with
         * the rows, which is what A3 means and what the upgrade can break on its own.
         */
        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Every `CONFLICT` row carrying one of these two reasons is a hold: `holdClaim`
                // wrote it with `row.copy`, so it kept whatever `value` the row already had.
                // Filtering by `value IS NULL` missed a forced choice interrupted in flight and
                // every history hold, whose value is the video id — and since every version 6 query
                // asks for `HELD`, those rows stopped being holds at all: a playlist whose write
                // had an unknown outcome went on to be synchronized, and a history send could be
                // repeated. The kind and the value say nothing about whether the write was answered.
                db.execSQL(
                    "UPDATE sync_outbox SET state = 'HELD' " +
                        "WHERE state = 'CONFLICT' " +
                        "AND lastError IN ('SYNC_RESULT_UNKNOWN','AUTHORIZATION_INTERRUPTED')"
                )
                db.execSQL(
                    "UPDATE sync_outbox SET state = 'RETRY', lastError = 'CONFLICT_REREFERENCE', nextAttemptAtMs = 0 " +
                        "WHERE state = 'CONFLICT' AND value IS NULL AND lastError = 'CONFLICT' " +
                        "AND kind = 'playlist_sync'"
                )
                // The mark on the link is derived from the rows, and both statements above change
                // which rows say what. A link left marked after its row was demoted shows a
                // conflict the screen cannot open and the engine will never answer.
                db.execSQL(
                    "UPDATE playlist_sync SET lastError = NULL " +
                        "WHERE lastError IS NOT NULL AND NOT EXISTS (" +
                        "SELECT 1 FROM sync_outbox AS o " +
                        "WHERE o.accountScope = playlist_sync.accountScope " +
                        "AND o.localPlaylistId = playlist_sync.localPlaylistId " +
                        "AND o.kind IN ('playlist_sync','playlist_delete') " +
                        "AND o.state IN ('CONFLICT','HELD'))"
                )
            }
        }

        /**
         * Fase 1 do motor: as colunas que fazem o evento dizer por que terminou, e a impressão que dá
         * denominador às métricas (docs/research/recommendation-engine/17-evaluation-metrics.md).
         *
         * Aditiva e só aditiva — nenhum DROP, nenhum rename. O único `UPDATE` em dado existente é o
         * carimbo do legado: sem ele, o aceite de ≤ 5 % de `endReason = UNKNOWN` já nasceria
         * contaminado por todo o histórico escrito antes desta versão, e o número nunca poderia ser
         * lido como "o motor novo aprendeu a fechar o evento".
         *
         * Os defaults repetem, literalmente, o `@ColumnInfo(defaultValue = …)` da entidade. O Room
         * compara os dois na validação pós-upgrade; divergência aqui aparece como banco que não abre,
         * não como teste vermelho.
         */
        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `play_events` ADD COLUMN `endReason` TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE `play_events` ADD COLUMN `playOrigin` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `play_events` ADD COLUMN `surface` TEXT NOT NULL DEFAULT 'unknown'")
                db.execSQL("ALTER TABLE `play_events` ADD COLUMN `sessionId` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `play_events` ADD COLUMN `accountScope` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `play_events` ADD COLUMN `recordingKey` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `play_events` ADD COLUMN `queuePosition` INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE `play_events` ADD COLUMN `sourceRank` INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE `play_events` ADD COLUMN `strategyId` TEXT NOT NULL DEFAULT 'unknown'")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `play_impressions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `strategyId` TEXT NOT NULL,
                        `queuePosition` INTEGER NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `shownAtMs` INTEGER NOT NULL,
                        `generationLatencyMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                // A retenção de sete dias varre por `shownAtMs`; a leitura da sessão filtra por id.
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_impressions_shownAtMs` ON `play_impressions` (`shownAtMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_impressions_sessionId` ON `play_impressions` (`sessionId`)")
                db.execSQL("UPDATE `play_events` SET `endReason` = 'UNKNOWN_LEGACY'")
            }
        }

        /**
         * Uma lista só, usada pelo app e pelo teste da migração: um passo registrado em um lugar e
         * esquecido no outro é exatamente o defeito que o teste existe para pegar.
         */
        internal val MIGRATIONS = arrayOf(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7
        )

        @Synchronized fun get(context: Context, legacyFavorites: Set<String>): LocalLibrary =
            instance ?: Room.databaseBuilder(context.applicationContext, LocalLibrary::class.java, "wave-library.db")
                .addMigrations(*MIGRATIONS)
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        for (id in legacyFavorites) db.execSQL("INSERT INTO favorites (id) VALUES (?)", arrayOf(id))
                    }
                }).build().also { instance = it }
    }
}

internal fun Track.librarySnapshot(): String = JSONObject()
    .put("id", id).put("title", title).put("seconds", seconds).put("artists", JSONArray(artists))
    .put("recordId", record.id).put("recordName", record.name).put("recordArtist", record.artist)
    .put("genre", record.genre).put("recordArt", record.art.name).put("artworkUrl", record.artworkUrl)
    .put("artwork", artwork?.name).put("available", available).toString()

internal fun libraryTrack(snapshot: String): Track = JSONObject(snapshot).run {
    val artists = getJSONArray("artists")
    val record = Record(getString("recordId"), getString("recordName"), getString("recordArtist"),
        getString("genre"), ArtKey.valueOf(getString("recordArt")), optString("artworkUrl").ifEmpty { null })
    Track(getString("id"), getString("title"), record, getInt("seconds"),
        List(artists.length()) { artists.getString(it) }, optString("artwork").ifEmpty { null }?.let(ArtKey::valueOf),
        getBoolean("available"))
}
