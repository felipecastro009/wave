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
            // The audit reads the impressions, so isolation has to include them.
            dao.pruneImpressions(Long.MAX_VALUE)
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

    @Test
    fun theAuditReportsWhatThisVersionCouldNotExplainAboutItsOwnEvents() = runBlocking {
        // This is the reader the v2 columns exist for, and the switch the rollback build turns off.
        org.junit.Assume.assumeTrue("skipped in a build with the v2 reading off", BuildConfig.EVENT_V2)
        // The rows carry the producer the impression was written with: an offer is identified by
        // session, track and producer, so an entry without the radio's strategy answers for nothing.
        val radio = PlayStrategy.radio(RadioGenerator.RadioMode.Favorites)
        dao.insertPlayEvent(
            event("ytm:a", "Ana Castela", 1).copy(
                surface = PlaySurface.SMART_RADIO, endReason = PlayEndReason.COMPLETED, sessionId = "s:1",
                strategyId = radio
            )
        )
        dao.insertPlayEvent(
            event("ytm:b", "Ana Castela", 2).copy(
                surface = PlaySurface.SMART_RADIO, endReason = PlayEndReason.UNKNOWN, sessionId = "s:1",
                strategyId = radio
            )
        )
        // A row the migration stamped is not this version's answer to give.
        dao.insertPlayEvent(
            event("ytm:c", "Ana Castela", 3).copy(endReason = PlayEndReason.UNKNOWN_LEGACY)
        )
        dao.insertImpressions(
            listOf(
                PlayImpressionRow(
                    sessionId = "s:1", strategyId = radio, queuePosition = 0,
                    trackId = "ytm:a", shownAtMs = System.currentTimeMillis(), generationLatencyMs = 1_400L
                )
            )
        )
        val model = modelOnMainThread()

        val audit = JSONObject(model.exportProfileJson()).getJSONObject("engineAudit")
        assertEquals(2, audit.getInt("events"))
        assertEquals(1, audit.getInt("legacyEvents"))
        assertEquals(.5, audit.getDouble("unknownShare"), .001)
        assertFalse(audit.getBoolean("withinUnknownBudget"))
        assertEquals(.05, audit.getDouble("unknownBudget"), .001)
        // Of the one pair a generator showed, one was tried.
        assertEquals(1, audit.getInt("shown"))
        assertEquals(1, audit.getInt("tried"))
        assertEquals(1.0, audit.getDouble("acceptanceRate"), .001)
        // One impression read, one in the window: the denominator is the population, not a sample.
        assertFalse(audit.getBoolean("shownTruncated"))
        val surfaces = audit.getJSONArray("bySurface")
        assertEquals(1, surfaces.length())
        assertEquals(PlaySurface.SMART_RADIO, surfaces.getJSONObject(0).getString("surface"))
        assertEquals(.5, surfaces.getJSONObject(0).getDouble("unknownShare"), .001)
    }
}
