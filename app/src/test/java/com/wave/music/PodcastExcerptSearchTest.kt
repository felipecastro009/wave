package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastExcerptSearchTest {
    private val vtt = """WEBVTT

00:00:12.500 --> 00:00:15.000
Hoje falamos sobre música brasileira.

00:01:02.250 --> 00:01:05.000
A busca local encontra este trecho.
"""

    @Test fun queryMatchesNormalizedTermsAndReturnsSubtitleText() {
        assertEquals(
            listOf(TranscriptCue(12_500, "Hoje falamos sobre música brasileira.")),
            searchPodcastExcerpts(parseWebVtt(vtt), "Onde falam sobre MUSICA brasileira?")
        )
    }

    @Test fun resultUsesCueStartTimeInMilliseconds() {
        assertEquals(62_250L, searchPodcastExcerpts(parseWebVtt(vtt), "busca trecho").single().startMs)
    }

    @Test fun unrelatedQueryReturnsNoFalseMatch() {
        assertTrue(searchPodcastExcerpts(parseWebVtt(vtt), "astronomia").isEmpty())
    }

    @Test fun cuesWithoutValidTimestampsAreIgnored() {
        val untimed = """WEBVTT

Este texto menciona música, mas não tem tempo.
"""
        assertTrue(parseWebVtt(untimed).isEmpty())
        assertTrue(searchPodcastExcerpts(parseWebVtt(untimed), "música").isEmpty())
    }
}
