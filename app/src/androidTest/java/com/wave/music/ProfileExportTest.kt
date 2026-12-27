package com.wave.music

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Execution proof for the LGPD export, which lives in [MusicModel] — an AndroidViewModel that no
 * unit test in this module can build, and therefore the one path of the #4 review with no test.
 *
 * Runs against the real Room database on a device, with the simulated catalog so nothing leaves the
 * process. It proves what the file contains and when it reads it; it does not prove atomicity
 * between the four queries, which the code declares as separate reads.
 */
class ProfileExportTest {
    private val app =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val dao get() = LocalLibrary.get(app, emptySet()).dao()

    /**
     * These tests wipe the database they run against. That is only acceptable in the isolated QA
     * package (`-PwaveSyncTest=true`), never in the debug build that shares the listener's data, so
     * the whole class is skipped anywhere else — and [clear] refuses to run there either, because
     * JUnit runs `@After` even when `@Before` skips.
     */
    private val isolated = app.packageName.endsWith(".synctest")

    private fun event(trackId: String, artistKey: String, minutesAgo: Long) = PlayEventRow(
        trackId = trackId,
        artistKey = artistKey,
        startedAtMs = System.currentTimeMillis() - minutesAgo * 60_000L,
        playedMs = 180_000L,
        durationMs = 200_000L,
        completionRatio = 0.95f,
        skippedEarly = false,
        repeated = false,
        hourBucket = 6,
        sourceType = "queue"
    )

    /** The view model touches lifecycle and playback infra, so it is built on the main thread. */
    private fun modelOnMainThread(): MusicModel {
        lateinit var created: MusicModel
        InstrumentationRegistry.getInstrumentation()
            .runOnMainSync { created = MusicModel(app, AdversarialCatalog) }
        return created
    }

    private fun clear() {
        if (!isolated) return
        runBlocking {
            dao.clearPlayEvents()
            dao.clearTrackFeedback()
            dao.clearHistory()
        }
    }

    @Before fun setUp() {
        org.junit.Assume.assumeTrue(
            "skipped outside the isolated QA package: these tests wipe the database",
            isolated
        )
        clear()
    }

    @After fun tearDown() = clear()

    @Test
    fun exportDeclaresItsScopeAndReadsTheDatabaseAtCallTime() = runBlocking {
        dao.insertPlayEvent(event("ytm:a", "Zé Neto & Cristiano", 1))
        dao.insertPlayEvent(event("ytm:b", "Zé Neto & Cristiano", 2))
        dao.insertPlayEvent(event("ytm:c", "Ana Castela", 3))
        val model = modelOnMainThread()

        val first = JSONObject(model.exportProfileJson())
        assertEquals("entireStoredHistory", first.getString("scope"))
        assertEquals(10_000, first.getJSONObject("limits").getInt("playEvents"))
        assertEquals(25, first.getJSONObject("limits").getInt("topArtists"))
        // The 50-entry history list on screen is a query limit, not a cap on this file.
        assertFalse(first.getJSONObject("limits").has("historyEntries"))
        assertEquals(3, first.getInt("totalPlays"))
        assertEquals(2, first.getInt("uniqueArtists"))
        // The listener's own data comes back spelled the way the artist is spelled.
        assertEquals(
            "Zé Neto & Cristiano",
            first.getJSONArray("topArtists").getJSONObject(0).getString("artist")
        )

        // A wipe between two calls has to show in the second: the file reads the database when it
        // is asked, not a snapshot the engine froze earlier in the session.
        dao.clearPlayEvents()
        assertEquals(0, JSONObject(model.exportProfileJson()).getInt("totalPlays"))
    }

    @Test
    fun theStoredHistoryIsCountedInFullNotAsTheFiftyRowPage() = runBlocking {
        // The screen reads the history through a query capped at 50 rows. Counting that page and
        // calling it historyCount under-reported the file for anyone past 50 listens.
        val now = System.currentTimeMillis()
        repeat(60) { index ->
            val track = Track(
                id = "ytm:history-$index",
                title = "Track $index",
                record = Record("rec-$index", "Album", "Ana Castela", "Pop", ArtKey.Focus),
                seconds = 180,
                artists = listOf("Ana Castela")
            )
            dao.recordPlayback(
                LibraryHistory(
                    id = track.id,
                    snapshot = track.librarySnapshot(),
                    playedAt = now - index * 60_000L
                )
            )
        }
        val model = modelOnMainThread()

        val json = JSONObject(model.exportProfileJson())
        assertTrue(json.getInt("historyCount") > 50)
        assertEquals(dao.historyCount(), json.getInt("historyCount"))
    }

    @Test
    fun aRejectedTrackStaysOutOfTheFileEvenOnAColdStart() = runBlocking {
        dao.insertPlayEvent(event("ytm:a", "Zé Neto & Cristiano", 1))
        dao.insertPlayEvent(event("ytm:b", "Artista Rejeitado", 2))
        dao.upsertFeedback(
            TrackFeedbackRow("ytm:b", "artista rejeitado", "DISLIKED", System.currentTimeMillis())
        )
        val model = modelOnMainThread()

        val artists = JSONObject(model.exportProfileJson()).getJSONArray("topArtists")
        val names = List(artists.length()) { artists.getJSONObject(it).getString("artist") }
        assertTrue(names.contains("Zé Neto & Cristiano"))
        assertFalse(names.contains("Artista Rejeitado"))
    }
}
