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
}
