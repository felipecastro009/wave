package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Where the listener was, and what they asked for, from the route the queue declared.
 *
 * The surface is a taxonomy of contexts, not of producers: an entry the autoplay appended to a
 * library queue is still `library`, and `strategyId` is what says autoplay produced it.
 */
class PlaySurfaceTest {
    @Test
    fun everyRouteTheAppDeclaresHasASurface() {
        assertEquals(PlaySurface.SMART_RADIO, surfaceOf("smart-radio"))
        assertEquals(PlaySurface.RADIO, surfaceOf("station/Tk-abc"))
        assertEquals(PlaySurface.RADIO, surfaceOf("genre/g-1"))
        assertEquals(PlaySurface.LIBRARY, surfaceOf("ytm-playlist/PL123"))
        assertEquals(PlaySurface.LIBRARY, surfaceOf("ytm-album/MPREb"))
        assertEquals(PlaySurface.LIBRARY, surfaceOf("local-playlist/7"))
        assertEquals(PlaySurface.ARTIST, surfaceOf("ytm-artist/UCabc"))
        assertEquals(PlaySurface.SEARCH, surfaceOf("search"))
    }

    @Test
    fun aQueueThatDeclaredNothingIsUnknownNotHome() {
        // Guessing "home" would put an unclassified play into the shelf's metric.
        assertEquals(PlaySurface.UNKNOWN, surfaceOf(null))
        assertEquals(PlaySurface.UNKNOWN, surfaceOf(""))
        assertEquals(PlaySurface.UNKNOWN, surfaceOf("   "))
    }

    @Test
    fun aRouteThisVersionDoesNotClassifyIsUnknownNotHome() {
        // The surface column exists to say where the entry started, not to guess: a route nobody
        // classified falls into the budget the phase measures instead of into the home shelf.
        assertEquals(PlaySurface.UNKNOWN, surfaceOf("personal-mix/focus"))
        assertEquals(PlaySurface.UNKNOWN, surfaceOf("queue"))
        assertEquals(PlaySurface.UNKNOWN, surfaceOf("tab/0"))
        // And the shelf's own name still means the shelf.
        assertEquals(PlaySurface.HOME, surfaceOf("home"))
    }

    @Test
    fun theOriginKeepsTheKindAndDropsTheIds() {
        assertEquals("ytm-playlist", playOriginOf("ytm-playlist/PL123"))
        assertEquals("station", playOriginOf("station/Tk-abc"))
        assertEquals("smart-radio", playOriginOf("smart-radio"))
        assertEquals("search", playOriginOf("search"))
        assertEquals("", playOriginOf(null))
    }

    @Test
    fun aSearchTermNeverReachesTheEvent() {
        // The route exists to classify the play, not to keep a copy of what was typed.
        assertFalse(playOriginOf("search/funky ao vivo").contains("funky"))
        assertFalse(surfaceOf("search/funky ao vivo").contains("funky"))
    }
}
