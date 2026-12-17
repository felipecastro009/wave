package com.wave.music

import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class PrototypeTest {
    @Test fun searchIgnoresDiacriticsAndMatchesAcrossMetadata() {
        assertEquals(listOf("Brisa de Petróleo"), Catalog.search("petroleo ceu").map { it.title })
        assertTrue(Catalog.search("trompete sideral").isEmpty())
        assertEquals(Catalog.tracks, Catalog.search("   "))
    }

    @Test fun everyRecordHasTracksWithUniqueIds() {
        assertEquals(Catalog.tracks.size, Catalog.tracks.map { it.id }.distinct().size)
        assertTrue(Catalog.records.all { Catalog.tracksFor(it).isNotEmpty() })
    }

    @Test fun repeatAndQueueEndAreConsistent() {
        val queue = Catalog.tracks.take(3)
        val playback = Playback(queue, index = 2, phase = PlaybackPhase.Playing)
        assertFalse(playback.advance(automatic = true).playing)
        assertFalse(playback.advance(automatic = true).hasStarted)
        assertTrue(playback.copy(phase = PlaybackPhase.Paused).hasStarted)
        assertEquals(queue[0], playback.copy(repeat = RepeatMode.All).advance(automatic = true).track)
        assertEquals(queue[2], playback.copy(repeat = RepeatMode.One).advance(automatic = true).track)
        assertEquals(queue[0], playback.copy(repeat = RepeatMode.One).advance(automatic = false).track)
    }

    @Test fun reorderingOnlyMovesUpcomingTracks() {
        val queue = Catalog.tracks.take(4)
        val playback = Playback(queue, index = 1)
        assertEquals(playback, playback.moveUpcoming(1, 3))
        assertEquals(playback, playback.moveUpcoming(3, 1))
        assertEquals(listOf(queue[0], queue[1], queue[3], queue[2]), playback.moveUpcoming(3, 2).queue)
    }

    @Test fun duplicatedQueueTracksRetainTheirOccurrenceIdsWhenReordered() {
        val first = Catalog.tracks.first()
        val other = Catalog.tracks[1]
        val playback = Playback(listOf(first, other, other))
        val moved = playback.moveUpcoming(1, 2)
        assertEquals(playback.queue, moved.queue)
        assertEquals(listOf(playback.entryIds[0], playback.entryIds[2], playback.entryIds[1]), moved.entryIds)
        assertEquals(playback.entryIds[2], moved.advance(automatic = false).entryId)
    }

    @Test fun playlistEntriesAndOptionalMetadataSupportIndividualRows() {
        val entries = Catalog.entriesFor(Catalog.records.first { it.id == "mostarda" })
        assertEquals(entries.size, entries.map { it.id }.distinct().size)
        assertTrue(entries.any { it.track.artists.size > 1 })
        val unavailable = entries.first { !it.track.available }.track
        assertNull(unavailable.artwork)
        assertEquals("—", unavailable.durationLabel)
        // The domain keeps no UI text; the localized fallback lives in R.string.unknown_artist.
        assertEquals("", unavailable.artistLabel)
        assertEquals("Artista desconhecido", artistOrFallback(unavailable, "Artista desconhecido"))
        val credited = entries.first { it.track.artists.size > 1 }.track
        assertEquals(credited.artistLabel, artistOrFallback(credited, "Artista desconhecido"))
    }

    @Test fun clearUpcomingPreservesTheCurrentOccurrenceAndHistory() {
        val track = Catalog.tracks.first()
        val playback = Playback(listOf(track, track, track), index = 1, phase = PlaybackPhase.Playing, history = listOf(track))
        val cleared = playback.clearUpcoming()
        assertEquals(playback.entryId, cleared.entryId)
        assertEquals(playback.history, cleared.history)
        assertTrue(cleared.playing)
        assertEquals(2, cleared.queue.size)
    }

    @Test fun floatingSurfacesKeepReadableSelectionAcrossContexts() {
        val contexts = listOf(Neutral, contextual(Color(0xFFF5BA31), true), contextual(Color(0xFF32E3A0), false))
        contexts.forEach { context ->
            val selected = FloatingTokens.navigationSelection(context)
            val queue = FloatingTokens.queue(context)
            assertTrue(contrast(selected, readableOn(selected)) >= 4.5f)
            assertTrue(contrast(queue.accent, queue.container) >= 4.5f)
        }
    }

    @Test fun fixturePaginationKeepsEveryOccurrenceIdentity() {
        val list = DemoFixtures(Catalog).tracks(500)
        assertEquals(500, list.map { it.id }.distinct().size)
        assertEquals(list.take(120), DemoFixtures(Catalog).tracks(120))
        assertTrue(list.any { it.track.artwork == null && it.track.available })
        assertTrue(list.any { it.track.artists.size > 2 })
    }

    @Test fun representativePalettesKeepLegibleForegrounds() {
        val tones = listOf(
            Neutral,
            contextual(Color(0xFF32E3A0), false),
            contextual(Color(0xFFF5BA31), true),
            contextual(Color(0xFFFFB77C), false),
            contextual(Color(0xFF9060C6), false)
        )
        tones.forEach {
            assertTrue(contrast(it.ink, it.surface) >= 4.5f)
            assertTrue(contrast(it.ink, it.container) >= 4.5f)
            assertTrue(contrast(it.onAccent, it.accent) >= 4.5f)
        }
    }
}
