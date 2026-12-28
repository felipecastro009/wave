package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** The session the event and the impression share. See [ListeningSessions]. */
class ListeningSessionsTest {
    private val gap = LISTENING_SESSION_GAP_MS

    @Test fun theSameSittingKeepsOneSession() {
        val sessions = ListeningSessions()
        val first = sessions.idAt(1_000L, "acct")
        assertEquals(first, sessions.idAt(1_000L + gap / 2, "acct"))
    }

    @Test fun halfAnHourOfSilenceOpensANewSession() {
        val sessions = ListeningSessions()
        val first = sessions.idAt(1_000L, "acct")
        assertNotEquals(first, sessions.idAt(1_000L + gap + 1, "acct"))
    }

    @Test fun anEntryEndingIsWhatKeepsTheSessionAlive() {
        // A long track plays for almost the whole gap. Measured from its start the next entry would
        // open a new session; measured from its end it is the same sitting, which is what it is.
        val sessions = ListeningSessions()
        val first = sessions.idAt(0L, "acct")
        sessions.entryClosed(gap - 1_000L)
        assertEquals(first, sessions.idAt(gap + 1_000L, "acct"))
    }

    @Test fun askingForTheSessionDoesNotKeepItAlive() {
        // A queue installed and never played asks for the session and writes nothing. If the read
        // extended the sitting, an idle session would live forever.
        val sessions = ListeningSessions()
        val first = sessions.idAt(0L, "acct")
        assertEquals(first, sessions.idAt(gap - 1_000L, "acct"))
        assertNotEquals(first, sessions.idAt(gap + 1_000L, "acct"))
    }

    @Test fun aChangeOfAccountOpensANewSession() {
        val sessions = ListeningSessions()
        val first = sessions.idAt(0L, "acct-a")
        assertNotEquals(first, sessions.idAt(1_000L, "acct-b"))
        // And the account that left did not leave its session to be resumed by the one that arrived.
        assertNotEquals(first, sessions.idAt(2_000L, "acct-a"))
    }

    @Test fun resetForgetsTheSession() {
        val sessions = ListeningSessions()
        val first = sessions.idAt(0L, "")
        sessions.reset()
        assertNotEquals(first, sessions.idAt(1_000L, ""))
    }
}
