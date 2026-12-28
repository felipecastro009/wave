package com.wave.music

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The upgrade that ships the engine's first columns, on a real file, opened the way the app opens it.
 *
 * The 5→6 test could build its past out of today's entities, because that migration changed no
 * schema at all. This one cannot: today's entities are version 7, so the file at 6 has to come from
 * the exported schema — which is why `room-testing` is a dependency now and `MigrationTestHelper`
 * sets the stage.
 *
 * Three things have to hold, and each has its own test: an old file opens and validates against the
 * entities compiled into the app; every row that existed is still there and only the legacy events
 * carry `UNKNOWN_LEGACY`; and a row written after the upgrade starts at `UNKNOWN`, so the acceptance
 * metric can never confuse "the old history" with "the engine still cannot say why it ended".
 */
class MigrationSixToSevenTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        LocalLibrary::class.java
    )

    private val databaseName = "migration-6-7-test.db"

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun removeAnyLeftoverFile() {
        context.deleteDatabase(databaseName)
    }

    @After fun removeTheFile() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun anOldFileOpensAndValidatesThroughTheProductionChain() {
        createVersionSix()

        // The builder below is the app's, minus the legacy-favorites callback: same class, same
        // migration list, same file. If the ALTER and the entity disagreed about a default, Room
        // would refuse to open this file instead of handing out a database.
        val opened = Room.databaseBuilder(context, LocalLibrary::class.java, databaseName)
            .addMigrations(*LocalLibrary.MIGRATIONS)
            .build()
        try {
            val count = opened.openHelper.readableDatabase
                .query("SELECT COUNT(*) FROM play_events").use { it.moveToFirst(); it.getInt(0) }
            assertEquals("the upgrade must not lose an event", 2, count)
        } finally {
            opened.close()
        }
    }

    @Test
    fun nothingIsLostAndOnlyTheLegacyRowsAreMarkedAsLegacy() {
        createVersionSix()

        helper.runMigrationsAndValidate(databaseName, 7, true, *LocalLibrary.MIGRATIONS).use { db ->
            assertEquals(2, db.count("play_events"))
            assertEquals(1, db.count("favorites"))
            assertEquals(1, db.count("listening_history"))
            assertEquals(1, db.count("playlists"))
            assertEquals(1, db.count("playlist_entries"))
            assertEquals(1, db.count("track_feedback"))
            assertEquals(1, db.count("sync_outbox"))

            // Both events were written before this version. "Unknown reason" and "unknown because it
            // predates the column" are different facts, and the report divides one by the other.
            db.query("SELECT COUNT(*) FROM play_events WHERE endReason = 'UNKNOWN_LEGACY'")
                .use { it.moveToFirst(); assertEquals(2, it.getInt(0)) }

            db.query(
                "SELECT playOrigin, surface, sessionId, accountScope, recordingKey, " +
                    "queuePosition, sourceRank, strategyId FROM play_events WHERE trackId = ?",
                arrayOf<Any?>("ytm:legacy-one")
            ).use { cursor ->
                cursor.moveToFirst()
                assertEquals("", cursor.getString(0))
                assertEquals("unknown", cursor.getString(1))
                assertEquals("", cursor.getString(2))
                assertEquals("", cursor.getString(3))
                assertEquals("", cursor.getString(4))
                assertEquals(-1, cursor.getInt(5))
                assertEquals(-1, cursor.getInt(6))
                assertEquals("unknown", cursor.getString(7))
            }
        }
    }

    @Test
    fun aRowWrittenAfterTheUpgradeStartsAtUnknownAndTheImpressionsTableIsReady() {
        createVersionSix()

        helper.runMigrationsAndValidate(databaseName, 7, true, *LocalLibrary.MIGRATIONS).use { db ->
            // No value for any new column: what the database does here is what the first event of the
            // new version will get, and the difference from the legacy stamp is the whole point.
            db.execSQL(
                "INSERT INTO play_events (trackId, artistKey, startedAtMs, playedMs, durationMs, " +
                    "completionRatio, skippedEarly, repeated, hourBucket, sourceType) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>("ytm:after-upgrade", "ze neto cristiano", 1_800_000_000_000L,
                    60_000L, 200_000L, 0.30f, 1, 0, 9, "AUTOPLAY")
            )
            db.query("SELECT endReason, strategyId, queuePosition FROM play_events WHERE trackId = ?",
                arrayOf<Any?>("ytm:after-upgrade")).use { cursor ->
                cursor.moveToFirst()
                assertEquals("UNKNOWN", cursor.getString(0))
                assertEquals("unknown", cursor.getString(1))
                assertEquals(-1, cursor.getInt(2))
            }
            assertEquals("the impression table must arrive empty", 0, db.count("play_impressions"))
        }
    }

    /** A file at version 6 carrying one row in every table the upgrade must leave alone. */
    private fun createVersionSix() {
        helper.createDatabase(databaseName, 6).use { db ->
            db.execSQL(
                "INSERT INTO play_events (trackId, artistKey, startedAtMs, playedMs, durationMs, " +
                    "completionRatio, skippedEarly, repeated, hourBucket, sourceType) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>("ytm:legacy-one", "ze neto cristiano", 1_700_000_000_000L,
                    95_000L, 200_000L, 0.47f, 1, 0, 14, "RADIO")
            )
            db.execSQL(
                "INSERT INTO play_events (trackId, artistKey, startedAtMs, playedMs, durationMs, " +
                    "completionRatio, skippedEarly, repeated, hourBucket, sourceType) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>("ytm:legacy-two", "anitta", 1_700_000_100_000L,
                    190_000L, 200_000L, 0.95f, 0, 1, 15, "HOME")
            )
            db.execSQL("INSERT INTO favorites (id, snapshot) VALUES (?, NULL)", arrayOf<Any?>("ytm:save"))
            db.execSQL(
                "INSERT INTO listening_history (id, snapshot, playedAt) VALUES (?,?,?)",
                arrayOf<Any?>("ytm:heard", "{}", 1_700_000_000_000L)
            )
            db.execSQL("INSERT INTO playlists (id, name) VALUES (?,?)", arrayOf<Any?>(1L, "Viagem"))
            db.execSQL(
                "INSERT INTO playlist_entries (id, playlistId, snapshot, position) VALUES (?,?,?,?)",
                arrayOf<Any?>(1L, 1L, "{}", 0)
            )
            db.execSQL(
                "INSERT INTO track_feedback (trackId, artistKey, state, updatedAtMs) VALUES (?,?,?,?)",
                arrayOf<Any?>("ytm:no", "ze neto cristiano", "DISLIKED", 1_700_000_000_000L)
            )
            // The table the 5→6 migration rewrote: the upgrade after it must not disturb what it left.
            db.execSQL(
                "INSERT INTO sync_outbox (accountScope, kind, targetId, localPlaylistId, " +
                    "remotePlaylistId, value, createdAtMs, attempt, nextAttemptAtMs, state, lastError) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>("scope-a", "playlist_sync", "target-1", 1L, null, "{}",
                    1_700_000_000_000L, 0, 0L, "HELD", "SYNC_RESULT_UNKNOWN")
            )
        }
    }

    private fun SupportSQLiteDatabase.count(table: String): Int =
        query("SELECT COUNT(*) FROM `$table`").use { it.moveToFirst(); it.getInt(0) }
}
