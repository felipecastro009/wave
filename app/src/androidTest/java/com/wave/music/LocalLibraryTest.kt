package com.wave.music

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LocalLibraryTest {
    @Test fun undoRestoresTheSameOccurrenceAtItsPreviousPosition() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.dao()
            val id = dao.createPlaylistWithTracks("Undo", listOf("A", "B", "B", "C"))
            val before = dao.entries(id).first()
            val removed = before[2]
            dao.removeEntry(id, removed.id)
            dao.addEntry(LocalPlaylistEntry(playlistId = id, snapshot = "E"))
            assertEquals(removed.id, dao.restoreEntry(removed))
            assertEquals(
                listOf("A", "B", "B", "C", "E"),
                dao.entries(id).first().map { it.snapshot }
            )
        } finally {
            db.close()
        }
    }

    @Test fun playlistAndChildrenCommitOrRollBackTogether() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.dao()
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER fail_import BEFORE INSERT ON playlist_entries " +
                    "WHEN NEW.snapshot = 'fail' BEGIN SELECT RAISE(ABORT, 'fail'); END"
            )
            try {
                dao.createPlaylistWithTracks("Import", listOf("one", "two", "fail"))
                fail("the third insert should abort the transaction")
            } catch (_: Exception) {
                // Expected.
            }
            assertTrue("the parent playlist must roll back", dao.playlists().first().isEmpty())
            assertTrue("all children must roll back", dao.entries(dao.playlists().first().firstOrNull()?.id ?: 0L).first().isEmpty())
            val id = dao.createPlaylistWithTracks("Complete", listOf("one", "two"))
            assertEquals(listOf("one", "two"), dao.entries(id).first().map { it.snapshot })
        } finally {
            db.close()
        }
    }

    @Test fun savedTracksHistoryAndPlaylistEntriesAreStoredLocally() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.dao()
            val track = Catalog.tracks.first().copy(artwork = null, seconds = 0)
            val snapshot = track.librarySnapshot()
            val favorite = LibraryFavorite(libraryKey(LibraryKind.Track, track.id), snapshot)
            dao.toggleFavorite(favorite)
            assertEquals(track, libraryTrack(checkNotNull(dao.favorites().first().single().snapshot)))
            dao.toggleFavorite(favorite)
            assertTrue(dao.favorites().first().isEmpty())
            dao.recordPlayback(LibraryHistory(track.id, snapshot, 17))
            assertEquals(track, libraryTrack(dao.history().first().single().snapshot))
            dao.createPlaylistWithTrack("Marés", snapshot)
            val playlist = dao.playlists().first().single()
            assertEquals("Marés", playlist.name)
            val entry = dao.entries(playlist.id).first().single()
            assertEquals(track, libraryTrack(entry.snapshot))
            dao.removeEntry(playlist.id, entry.id)
            assertTrue(dao.entries(playlist.id).first().isEmpty())
        } finally {
            db.close()
        }
    }

    @Test fun theWholeEventRoundTripsThroughThePhaseOneColumns() = runBlocking {
        // The migration proves the columns exist with the right defaults; this proves the entity
        // writes each value into its own column and reads it back. Room maps by name, so a swap or a
        // forgotten field would only surface in the metric — reading the row is what catches it.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.dao()
            dao.insertPlayEvent(PlayEventRow(
                trackId = "ytm:a", artistKey = "artista", startedAtMs = 2_000L,
                playedMs = 190_000L, durationMs = 200_000L, completionRatio = .95f,
                skippedEarly = false, repeated = false, hourBucket = 10, sourceType = "RADIO",
                endReason = PlayEndReason.COMPLETED,
                playOrigin = "station", surface = PlaySurface.SMART_RADIO,
                sessionId = "s:2000", accountScope = "acct-1",
                recordingKey = "horizonte|boogarins|", queuePosition = 3,
                sourceRank = 0, strategyId = PlayStrategy.radio(RadioGenerator.RadioMode.Favorites)
            ))
            val stored = dao.recentPlayEvents().single()
            assertEquals(PlayEndReason.COMPLETED, stored.endReason)
            assertEquals("station", stored.playOrigin)
            assertEquals(PlaySurface.SMART_RADIO, stored.surface)
            assertEquals("s:2000", stored.sessionId)
            assertEquals("acct-1", stored.accountScope)
            assertEquals("horizonte|boogarins|", stored.recordingKey)
            assertEquals(3, stored.queuePosition)
            assertEquals(0, stored.sourceRank)
            assertEquals(PlayStrategy.radio(RadioGenerator.RadioMode.Favorites), stored.strategyId)
        } finally {
            db.close()
        }
    }

    @Test fun theReasonAnEntryEndedIsWrittenAfterTheFact() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.dao()
            // The row is created at the milestone, when the entry has been heard through and the end
            // is not known yet; that is what UNKNOWN means there.
            val id = dao.insertPlayEvent(PlayEventRow(
                trackId = "ytm:a", artistKey = "artista", startedAtMs = 1_000L,
                playedMs = 170_000L, durationMs = 200_000L, completionRatio = .85f,
                skippedEarly = false, repeated = false, hourBucket = 10, sourceType = "RADIO"
            ))
            assertEquals("UNKNOWN", dao.recentPlayEvents().single().endReason)

            assertEquals(1, dao.setPlayEventEndReason(id, PlayEndReason.USER_SKIP))
            val stored = dao.recentPlayEvents().single()
            assertEquals(PlayEndReason.USER_SKIP, stored.endReason)
            // Only the reason: the numbers stay the ones the milestone published.
            assertEquals(.85f, stored.completionRatio, .001f)
            assertEquals(170_000L, stored.playedMs)
        } finally {
            db.close()
        }
    }

    @Test fun theImpressionSweepKeepsTheLastWeek() = runBlocking {
        // Seven days is the contract's ceiling, and the sweep is the only thing that enforces it:
        // the table would otherwise grow with every generation the listener ever started.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.dao()
            val cutoff = 10L * IMPRESSION_RETENTION_MS
            fun impression(session: String, trackId: String, shownAtMs: Long) = PlayImpressionRow(
                sessionId = session, strategyId = "radio/v1/favorites", queuePosition = 0,
                trackId = trackId, shownAtMs = shownAtMs, generationLatencyMs = 1_200L
            )
            dao.insertImpressions(
                listOf(
                    impression("s:old", "ytm:old", cutoff - 1L),
                    impression("s:edge", "ytm:edge", cutoff),
                    impression("s:new", "ytm:new", cutoff + 1L)
                )
            )
            assertEquals(1, dao.pruneImpressions(cutoff))
            assertEquals(listOf("ytm:edge", "ytm:new"), dao.recentImpressions().map { it.trackId })
        } finally {
            db.close()
        }
    }

    @Test fun theImpressionReadCapKeepsTheNewestNotTheOldest() = runBlocking {
        // The cap is what a reader can hold, not what the table keeps: reading the first rows in
        // insertion order hands back the oldest queue and silently drops the one shown a minute ago.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.dao()
            dao.insertImpressions(
                (1..5).map { index ->
                    PlayImpressionRow(
                        sessionId = "s:$index", strategyId = "radio/v1/favorites", queuePosition = 0,
                        trackId = "ytm:$index", shownAtMs = index.toLong(), generationLatencyMs = 1_200L
                    )
                }
            )
            assertEquals(listOf("ytm:3", "ytm:4", "ytm:5"), dao.recentImpressions(limit = 3).map { it.trackId })
        } finally {
            db.close()
        }
    }

    @Test fun anImpressionDatedAheadOfTheClockIsNotInTheWindow() = runBlocking {
        // `shownAtMs` is the wall clock. A phone whose clock is set back keeps rows dated ahead of
        // now, and they used to sort as the newest of all — pushing out of the read exactly the
        // queues the listener had been shown.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LocalLibrary::class.java).build()
        try {
            val dao = db.dao()
            val now = 50L * IMPRESSION_RETENTION_MS
            fun impression(session: String, trackId: String, shownAtMs: Long) = PlayImpressionRow(
                sessionId = session, strategyId = "radio/v1/favorites", queuePosition = 0,
                trackId = trackId, shownAtMs = shownAtMs, generationLatencyMs = 1_200L
            )
            dao.insertImpressions(
                listOf(
                    impression("s:now", "ytm:now", now),
                    impression("s:future", "ytm:future", now + IMPRESSION_RETENTION_MS)
                )
            )
            val window = dao.recentImpressions(
                cutoffMs = now - IMPRESSION_RETENTION_MS,
                ceilingMs = now
            )
            assertEquals(listOf("ytm:now"), window.map { it.trackId })
            // Outside the window, not deleted: the row is still there if the clock comes back.
            assertEquals(2, dao.recentImpressions().size)
        } finally {
            db.close()
        }
    }
}
