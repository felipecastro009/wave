package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class UxLabelsAndTranscriptTest {
    @Test fun summaryActionIsRetryUntilASummaryExists() {
        assertEquals(R.string.retry, summaryActionLabelRes(hasSummary = false))
        assertEquals(R.string.podcast_summary_regenerate, summaryActionLabelRes(hasSummary = true))
        assertNotEquals(summaryActionLabelRes(false), summaryActionLabelRes(true))
    }

    @Test fun transcriptStatesDoNotTurnSlowOrFailedLoadingIntoMissing() {
        assertEquals(ExcerptTranscriptAvailability.Loading, excerptTranscriptAvailability(true, false, null))
        assertEquals(ExcerptTranscriptAvailability.TemporaryFailure, excerptTranscriptAvailability(false, true, null))
        assertEquals(ExcerptTranscriptAvailability.TemporaryFailure, excerptTranscriptAvailability(false, false, null))
        assertEquals(ExcerptTranscriptAvailability.Missing, excerptTranscriptAvailability(false, false, emptyList()))
        assertEquals(ExcerptTranscriptAvailability.Ready, excerptTranscriptAvailability(false, false, listOf(TranscriptCue(0, "x"))))
    }

    @Test fun openingALibraryCollectionClearsTheInheritedQueryAndRestoresItOnReturn() {
        val tracks = listOf("Azul", "Amarelo", "Verde")
        val (collectionQuery, saved) = libraryQueryAfterEnteringCollection("curtidas")
        assertEquals("", collectionQuery)
        assertEquals(3, tracks.count { it.contains(collectionQuery, ignoreCase = true) })
        assertEquals("curtidas", libraryQueryAfterLeavingCollection(saved))
    }

    @Test fun libraryLabelsDependOnContextAndRealDownloads() {
        assertEquals(R.string.search_in_library, librarySearchActionLabelRes(searchOpen = false))
        assertEquals(R.string.close_library_search, librarySearchActionLabelRes(searchOpen = true))
        assertEquals(R.string.library_empty_downloads_real, libraryEmptyDownloadsRes(realPlayback = true))
        assertEquals(R.string.library_empty_downloads, libraryEmptyDownloadsRes(realPlayback = false))
    }
}
