package com.wave.music

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The upgrade, on a real file, opened the way the app opens it.
 *
 * Everything this migration had until now was proved against an in-memory database that Room had
 * already created at version 6, with `MIGRATION_5_6.migrate()` called by hand. That proves the three
 * statements do what their comments say. It does not prove the thing that would hurt: that a file
 * sitting at version 5 on somebody's phone — written months ago by a build that is not in this
 * repository any more — opens, converts, validates and comes back usable.
 *
 * Here the file exists on disk, carries `user_version = 5`, and is opened through the production
 * migration chain. Room decides to upgrade, runs the migrations, validates the resulting schema
 * against the one compiled into the app, and only then hands out the database.
 *
 * **The version 5 file is now the real artifact, emptied.** While version 6 existed, the tables of a
 * version 5 file were the same tables today's entities build — 5→6 only runs three `UPDATE`s — so Room
 * could build the past honestly. Version 7 ended that: today's entities already carry the columns the
 * 6→7 step adds, so a file built by them would be a past that never existed, and the ALTER would
 * collide. There is no `5.json` to fall back on either: schema export only started at version 6. So
 * the synthetic test starts from the same captured file as the real one, emptied, and writes its own
 * rows into a schema a version 5 build really produced.
 */
class MigrationFiveToSixFileTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val databaseName = "migration-5-6-test.db"
    private val databasePath: String
        get() = context.getDatabasePath(databaseName).path

    @Before fun removeAnyLeftoverFile() {
        context.deleteDatabase(databaseName)
    }

    @After fun removeTheFile() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun aVersionFiveFileUpgradesInPlaceAndKeepsEveryRow() = runBlocking {
        // 1. A real version 5 file, emptied, so this test can choose the rows it wants to convert.
        copyAsset("wave-library-v5.db")
        assertEquals("o fixture tem de estar na versão 5", 5, userVersionOf())
        var hold = 0L
        var staleQuestion = 0L
        var liveQuestion = 0L
        var historyHold = 0L
        var untouched = 0L
        SQLiteDatabase.openDatabase(databasePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.emptyEveryTable()
            // `holdClaim` in version 5 was `row.copy(state = CONFLICT, lastError = reason)`, so a
            // hold and a question looked identical from the outside. That is what this migration
            // separates.
            hold = db.insertOutbox(SCOPE, SyncKind.PLAYLIST_SYNC, SyncState.CONFLICT,
                SYNC_RESULT_UNKNOWN, localPlaylistId = 42, value = null, createdAtMs = 1)
            historyHold = db.insertOutbox(SCOPE, SyncKind.HISTORY, SyncState.CONFLICT,
                "AUTHORIZATION_INTERRUPTED", localPlaylistId = 0, value = "vid1", createdAtMs = 2)
            // A question whose reference cannot be rebuilt: version 5 left it with no value, so
            // every answer died in the dialog. It becomes a pass to redo, not a question.
            staleQuestion = db.insertOutbox(SCOPE, SyncKind.PLAYLIST_SYNC, SyncState.CONFLICT,
                SyncState.CONFLICT, localPlaylistId = 43, value = null, createdAtMs = 3)
            liveQuestion = db.insertOutbox(SCOPE, SyncKind.PLAYLIST_SYNC, SyncState.CONFLICT,
                SyncState.CONFLICT, localPlaylistId = 44,
                value = encodeChoice(CHOICE_PENDING, ChoiceReference("Mix", listOf("B" to "s-b"))),
                createdAtMs = 4)
            untouched = db.insertOutbox(SCOPE, SyncKind.PLAYLIST_SYNC, SyncState.PENDING,
                null, localPlaylistId = 45, value = null, createdAtMs = 5)
            // The marks the third statement has to reconcile: one link whose row is demoted by the
            // upgrade and one whose row stays a question.
            db.insertLink(43, "PL43", SCOPE, PlaylistOwnership.OWNED, "Mix", SyncState.CONFLICT)
            db.insertLink(44, "PL44", SCOPE, PlaylistOwnership.OWNED, "Outra", SyncState.CONFLICT)
        }
        val schemaBefore = schemaOf(databasePath)
        assertEquals("o arquivo tem de estar na versão 5 antes da migração", 5, userVersionOf())

        // 2. Opened the way the app opens it — the production chain, on the file.
        val upgraded = openDatabase()
        try {
            assertEquals(
                "o Room tem de ter subido o arquivo até a versão compilada",
                7,
                upgraded.openHelper.readableDatabase.version
            )
            val dao = upgraded.syncDao()
            assertEquals(
                "um hold continua hold: o motivo diz que a escrita não foi respondida",
                SyncState.HELD,
                dao.outboxById(hold)?.state
            )
            assertEquals(
                "um hold de histórico também — o valor dele é o id do vídeo, e antes isso o escondia",
                SyncState.HELD,
                dao.outboxById(historyHold)?.state
            )
            assertEquals(
                "a pergunta sem régua vira passada a refazer",
                SyncState.RETRY,
                dao.outboxById(staleQuestion)?.state
            )
            assertEquals(
                "e ganha o motivo que faz o próximo ciclo reconstruir a referência",
                "CONFLICT_REREFERENCE",
                dao.outboxById(staleQuestion)?.lastError
            )
            assertEquals(
                "a pergunta com régua não é tocada",
                SyncState.CONFLICT,
                dao.outboxById(liveQuestion)?.state
            )
            assertEquals(
                "e o que não era conflito nem hold fica como estava",
                SyncState.PENDING,
                dao.outboxById(untouched)?.state
            )

            val links = dao.links(SCOPE).associateBy { it.localPlaylistId }
            assertNull(
                "a marca do vínculo cuja linha foi rebaixada sai",
                links[43L]?.lastError
            )
            assertEquals(
                "a marca do vínculo que continua pergunta fica",
                SyncState.CONFLICT,
                links[44L]?.lastError
            )
            assertTrue("as duas linhas continuam existindo", links.size >= 2)
        } finally {
            upgraded.close()
        }

        // 3. A versão foi gravada, e a tabela que esta migração move continua com a mesma forma. A
        // estrutura inteira não pode mais ser comparada: o passo seguinte (6→7) acrescenta colunas a
        // `play_events` de propósito. O que se cobra aqui é que a 5→6 não tenha mexido em
        // `sync_outbox`, e que a abertura tenha validado o esquema final contra o compilado.
        assertEquals("o arquivo ficou na versão 7", 7, userVersionOf())
        assertEquals(
            "a migração não pode alterar a estrutura de sync_outbox",
            schemaBefore.filter { it.split("|").getOrNull(1) == "sync_outbox" },
            schemaOf(databasePath).filter { it.split("|").getOrNull(1) == "sync_outbox" }
        )

        // 4. Abrir de novo não roda a migração outra vez, e não estraga o que ela converteu.
        val reopened = openDatabase()
        try {
            assertEquals(7, reopened.openHelper.readableDatabase.version)
            assertEquals(SyncState.HELD, reopened.syncDao().outboxById(hold)?.state)
            assertEquals(SyncState.RETRY, reopened.syncDao().outboxById(staleQuestion)?.state)
            // The DAO the rest of the app uses still answers, which is what "usable" means here.
            assertEquals(0, reopened.dao().playlists().first().size)
        } finally {
            reopened.close()
        }
    }

    /**
     * The same upgrade, on a file a version 5 build actually wrote.
     *
     * `wave-library-v5.db` was created by the last commit that shipped `version = 5`
     * (`15908260`, the parent of the migration), launched on the emulator, and then filled with the
     * rows version 5 could produce. Its `room_master_table` carries version 5's identity hash, not
     * the one this build compiles — what makes Room accept it is the version gap, which forces the
     * migration path; the identity is rewritten at the end of the upgrade.
     *
     * The whole upgrade was run through the installer first — `adb install -r` of this build over the
     * version 5 app, on the emulator — and the file below is what came out of it.
     */
    @Test
    fun aFileWrittenByVersionFiveUpgradesAndConvertsItsRows() = runBlocking {
        copyAsset("wave-library-v5.db")
        assertEquals("o fixture tem de estar na versão 5", 5, userVersionOf())

        val db = openDatabase()
        try {
            assertEquals("o Room subiu o arquivo até a versão compilada", 7, db.openHelper.readableDatabase.version)
            // Exactly what the upgrade produced on the emulator, row by row.
            val rows = mutableListOf<String>()
            db.openHelper.readableDatabase.query(
                "SELECT localPlaylistId, kind, state, lastError FROM sync_outbox " +
                    "WHERE accountScope = ? ORDER BY id",
                arrayOf(FIXTURE_SCOPE)
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    rows += "${cursor.getLong(0)}|${cursor.getString(1)}|" +
                        "${cursor.getString(2)}|${cursor.getString(3)}"
                }
            }
            assertEquals(
                "as cinco linhas, convertidas como a migração promete",
                listOf(
                    "42|playlist_sync|HELD|SYNC_RESULT_UNKNOWN",
                    "0|history|HELD|AUTHORIZATION_INTERRUPTED",
                    "43|playlist_sync|RETRY|CONFLICT_REREFERENCE",
                    "44|playlist_sync|CONFLICT|CONFLICT",
                    "45|playlist_sync|PENDING|null"
                ),
                rows
            )
            assertEquals(
                "a marca do vínculo rebaixado sai, a do que continua pergunta fica",
                listOf(43L to null, 44L to "CONFLICT"),
                db.syncDao().links(FIXTURE_SCOPE).sortedBy { it.localPlaylistId }
                    .map { it.localPlaylistId to it.lastError }
            )
        } finally {
            db.close()
        }
        assertEquals(7, userVersionOf())
    }

    /** Puts the asset where Room can open it. */
    private fun copyAsset(name: String) {
        val target = File(context.getDatabasePath(databaseName).path)
        target.parentFile?.mkdirs()
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }

    /** The app's own configuration, pointed at the test file — the whole migration list, not a part. */
    private fun openDatabase(): LocalLibrary =
        Room.databaseBuilder(context, LocalLibrary::class.java, databaseName)
            .addMigrations(*LocalLibrary.MIGRATIONS)
            .allowMainThreadQueries()
            .build()

    /** A row of version 5's `sync_outbox`, written where the DAO cannot reach: the entity is newer. */
    private fun SQLiteDatabase.insertOutbox(
        scope: String,
        kind: String,
        state: String,
        lastError: String?,
        localPlaylistId: Long,
        value: String?,
        createdAtMs: Long
    ): Long {
        execSQL(
            "INSERT INTO sync_outbox (accountScope, kind, targetId, localPlaylistId, " +
                "remotePlaylistId, value, createdAtMs, attempt, nextAttemptAtMs, state, lastError) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(scope, kind, "", localPlaylistId, null, value, createdAtMs, 0, 0L, state, lastError)
        )
        return rawQuery("SELECT last_insert_rowid()", null).use { it.moveToFirst(); it.getLong(0) }
    }

    private fun SQLiteDatabase.insertLink(
        localPlaylistId: Long,
        remotePlaylistId: String,
        scope: String,
        ownership: String,
        baseName: String,
        lastError: String?
    ) {
        execSQL(
            "INSERT INTO playlist_sync (localPlaylistId, remotePlaylistId, accountScope, ownership, " +
                "baseName, baseLocal, baseRemote, lastSyncedAtMs, syncEnabled, lastError) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(localPlaylistId, remotePlaylistId, scope, ownership, baseName, "[]", "[]", 0L, 1, lastError)
        )
    }

    /** Empties the captured file without touching its schema, which is the version 5 part. */
    private fun SQLiteDatabase.emptyEveryTable() {
        val tables = mutableListOf<String>()
        rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT LIKE 'sqlite_%' AND name != 'room_master_table'",
            null
        ).use { cursor -> while (cursor.moveToNext()) tables += cursor.getString(0) }
        tables.forEach { execSQL("DELETE FROM `$it`") }
    }

    private fun userVersionOf(): Int {
        val file = SQLiteDatabase.openDatabase(databasePath, null, SQLiteDatabase.OPEN_READONLY)
        return try {
            file.rawQuery("PRAGMA user_version", null).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }
        } finally {
            file.close()
        }
    }

    private fun schemaOf(path: String): List<String> {
        val file = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY)
        return try {
            file.rawQuery(
                "SELECT type, name, sql FROM sqlite_master " +
                    "WHERE name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%' " +
                    "ORDER BY type, name",
                null
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add("${cursor.getString(0)}|${cursor.getString(1)}|${cursor.getString(2)}")
                    }
                }
            }
        } finally {
            file.close()
        }
    }

    private companion object {
        const val SCOPE = "scope-fixture"

        /** The scope the shipped fixture was seeded under, when it was still a version 5 file. */
        const val FIXTURE_SCOPE = "scope-migracao"
    }
}
