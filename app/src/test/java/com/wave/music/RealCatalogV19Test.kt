package com.wave.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RealCatalogV19Test {
    @Test fun matchChecksRecordingDurationAndRejectsAmbiguousResults() {
        val record = Record("release", "Disco", "Céu", "", ArtKey.Jade)
        val metadata = Track("mb", "Canção", record, 200)
        val differentAlbum = metadata.copy(id = "ytm:other", record = record.copy(name = "Coletânea"))
        val titleMatch = metadata.copy(id = "ytm:match", title = "Cancao", artists = listOf("Ceu"), seconds = 202)
        val wrongVersion = metadata.copy(id = "ytm:live", seconds = 220)
        assertEquals(titleMatch, matchingRecording(metadata, listOf(differentAlbum, wrongVersion, titleMatch)))
        assertNull(matchingRecording(metadata, listOf(wrongVersion)))
        assertNull(matchingRecording(metadata, listOf(titleMatch, titleMatch.copy(id = "ytm:another"))))
        assertNull(matchingRecording(metadata.copy(seconds = 0), listOf(titleMatch)))
    }

    @Test fun realSessionStartsWithoutASampleTrackAndAcceptsAnEntry() {
        val queue = SimulatedPlaybackEngine(CoroutineScope(Dispatchers.Unconfined), Catalog, { 0L }, startEmpty = true)
        queue.toggle()
        queue.shuffle()
        queue.next()
        assertTrue(queue.playback.value.queue.isEmpty())
        assertFalse(queue.playback.value.hasStarted)
        queue.play(listOf(Catalog.tracks.first()))
        assertEquals(Catalog.tracks.first().id, queue.playback.value.track.id)
    }

    @Test fun lyricsUseTimestampBoundaries() {
        val lines = listOf(LyricLine(0, "Início"), LyricLine(2500, "Maré"), LyricLine(7100, "Fim"))
        assertEquals(0, activeLyricLine(lines, 2499))
        assertEquals(1, activeLyricLine(lines, 2500))
        assertEquals(2, activeLyricLine(lines, 9000))
    }
}
