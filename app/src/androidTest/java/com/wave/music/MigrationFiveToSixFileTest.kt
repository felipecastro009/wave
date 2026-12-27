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
 * migration chain. Room decides to upgrade, runs the migration, validates the resulting schema
 * against the one compiled into the app, and only then hands out the database.
 *
 * **Why the file is built by Room itself.** The commit that introduced this migration changed two
 * lines: `version = 5` became `version = 6`, and the migration was added. No entity, no index, no
 * column — version 6 exists only to run three `UPDATE`s. So the tables of a version 5 file are these
 * same tables, and building them with Room is a faithful stand-in rather than a shortcut. What keeps
 * that honest is the assertion at the end: the schema is compared before and after the upgrade, and
 * the day a change makes them differ this test fails instead of quietly simulating the wrong past.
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
        // 1. The file as version 5 left it: the rows that version 5 could produce.
        var hold = 0L
        var staleQuestion = 0L
        var liveQuestion = 0L
        var historyHold = 0L
        var untouched = 0L
        openDatabase().let { db ->
            try {
                val dao = db.syncDao()
                // `holdClaim` in version 5 was `row.copy(state = CONFLICT, lastError = reason)`, so
                // a hold and a question looked identical from the outside. That is what this
                // migration separates.
                hold = dao.insertOutbox(
                    SyncOutboxRow(
                        accountScope = SCOPE, kind = SyncKind.PLAYLIST_SYNC, localPlaylistId = 42,
                        createdAtMs = 1, state = SyncState.CONFLICT, lastError = SYNC_RESULT_UNKNOWN
                    )
                )
                historyHold = dao.insertOutbox(
                    SyncOutboxRow(
                        accountScope = SCOPE, kind = SyncKind.HISTORY, targetId = "vid1",
                        createdAtMs = 2, state = SyncState.CONFLICT,
                        lastError = "AUTHORIZATION_INTERRUPTED", value = "vid1"
                    )
                )
                // A question whose reference cannot be rebuilt: version 5 left it with no value, so
                // every answer died in the dialog. It becomes a pass to redo, not a question.
                staleQuestion = dao.insertOutbox(
                    SyncOutboxRow(
                        accountScope = SCOPE, kind = SyncKind.PLAYLIST_SYNC, localPlaylistId = 43,
                        createdAtMs = 3, state = SyncState.CONFLICT, lastError = SyncState.CONFLICT
                    )
                )
                liveQuestion = dao.insertOutbox(
                    SyncOutboxRow(
                        accountScope = SCOPE, kind = SyncKind.PLAYLIST_SYNC, localPlaylistId = 44,
                        createdAtMs = 4, state = SyncState.CONFLICT, lastError = SyncState.CONFLICT,
                        value = encodeChoice(CHOICE_PENDING, ChoiceReference("Mix", listOf("B" to "s-b")))
                    )
                )
                untouched = dao.insertOutbox(
                    SyncOutboxRow(
                        accountScope = SCOPE, kind = SyncKind.PLAYLIST_SYNC, localPlaylistId = 45,
                        createdAtMs = 5, state = SyncState.PENDING
                    )
                )
                // The marks the third statement has to reconcile: one link whose row is demoted by
                // the upgrade and one whose row stays a question.
                dao.putLink(
                    PlaylistSyncRow(
                        localPlaylistId = 43, accountScope = SCOPE, remotePlaylistId = "PL43",
                        ownership = PlaylistOwnership.OWNED, baseName = "Mix",
                        lastError = SyncState.CONFLICT
                    )
                )
                dao.putLink(
                    PlaylistSyncRow(
                        localPlaylistId = 44, accountScope = SCOPE, remotePlaylistId = "PL44",
                        ownership = PlaylistOwnership.OWNED, baseName = "Outra",
                        lastError = SyncState.CONFLICT
                    )
                )
            } finally {
                db.close()
            }
        }
        val schemaBefore = schemaOf(databasePath)
        markAsVersionFive()
        assertEquals("o arquivo tem de estar na versão 5 antes da migração", 5, userVersionOf())

        // 2. Opened the way the app opens it — the production chain, on the file.
        val upgraded = openDatabase()
        try {
            assertEquals(
                "o Room tem de ter subido o arquivo para a versão 6",
                6,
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

        // 3. A versão foi gravada e a estrutura não mudou: esta migração move dados, não tabelas.
        assertEquals("o arquivo ficou na versão 6", 6, userVersionOf())
        assertEquals("a migração não pode alterar a estrutura", schemaBefore, schemaOf(databasePath))

        // 4. Abrir de novo não roda a migração outra vez, e não estraga o que ela converteu.
        val reopened = openDatabase()
        try {
            assertEquals(6, reopened.openHelper.readableDatabase.version)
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
     * rows version 5 could produce. It is the artifact this test used to have to assume: its
     * `room_master_table` carries `e50d32ba6283ebc5c716f4714bee40a6`, the same identity hash this
     * build compiles, which is what makes Room accept the file and run the version migration instead
     * of treating it as a foreign database.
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
            assertEquals("o Room subiu o arquivo", 6, db.openHelper.readableDatabase.version)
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
        assertEquals(6, userVersionOf())
    }

    /** Puts the asset where Room can open it. */
    private fun copyAsset(name: String) {
        val target = File(context.getDatabasePath(databaseName).path)
        target.parentFile?.mkdirs()
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }

    /** The app's own configuration, pointed at the test file. */
    private fun openDatabase(): LocalLibrary =
        Room.databaseBuilder(context, LocalLibrary::class.java, databaseName)
            .addMigrations(
                LocalLibrary.MIGRATION_1_2,
                LocalLibrary.MIGRATION_2_3,
                LocalLibrary.MIGRATION_3_4,
                LocalLibrary.MIGRATION_4_5,
                LocalLibrary.MIGRATION_5_6
            )
            .allowMainThreadQueries()
            .build()

    private fun markAsVersionFive() {
        val file = SQLiteDatabase.openDatabase(databasePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            file.execSQL("PRAGMA user_version = 5")
        } finally {
            file.close()
        }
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
