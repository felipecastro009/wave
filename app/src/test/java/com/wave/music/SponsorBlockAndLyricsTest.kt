package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorBlockAndLyricsTest {

    @Test
    fun sponsorBlockSha256PrefixAndParsing() {
        val prefix = SponsorBlockClient.sha256Prefix4("dQw4w9WgXcQ")
        assertEquals(4, prefix.length)
        assertTrue(prefix.all { it in '0'..'9' || it in 'a'..'f' })

        val sampleJson = """
            [
              {
                "videoID": "abc12345678",
                "segments": [
                  {"category": "sponsor", "segment": [10.5, 45.0]},
                  {"category": "music_offtopic", "segment": [0.0, 5.0]}
                ]
              }
            ]
        """.trimIndent()
        val parsed = SponsorBlockClient.parseResponse(sampleJson, "abc12345678")
        assertEquals(2, parsed.size)
        assertEquals("music_offtopic", parsed[0].category)
        assertEquals(0L, parsed[0].startMs)
        assertEquals(5000L, parsed[0].endMs)
        assertEquals("sponsor", parsed[1].category)
        assertEquals(10500L, parsed[1].startMs)
    }

    @Test
    fun sponsorSkipControllerRespectsUserSeekCooldown() {
        val controller = SponsorSkipController()
        val segs = listOf(SponsorSegment("sponsor", 10_000L, 30_000L))

        assertEquals(30_000L, controller.targetSkipEndMs(12_000L, segs, nowMs = 1_000L))
        // Repeated poll for same segment doesn't loop
        assertNull(controller.targetSkipEndMs(12_500L, segs, nowMs = 1_200L))
        // Manual seek back triggers 1.5s cooldown
        controller.onUserSeek(nowMs = 2_000L)
        assertNull(controller.targetSkipEndMs(15_000L, segs, nowMs = 2_800L))
        assertEquals(30_000L, controller.targetSkipEndMs(15_000L, segs, nowMs = 4_000L))
    }

    @Test
    fun ttmlParserExtractsWordTimings() {
        val xml = """
            <tt><body><div>
              <p begin="00:01.000" end="00:03.500">
                <span begin="00:01.000" end="00:01.800">Hello</span>
                <span begin="00:01.900" end="00:03.200">world</span>
              </p>
            </div></body></tt>
        """.trimIndent()
        val lines = MultiProviderLyrics.parseTtml(xml)
        assertEquals(1, lines.size)
        assertEquals("Hello world", lines[0].text)
        assertEquals(2, lines[0].words.size)
        assertEquals(1000L, lines[0].words[0].startMs)
        assertEquals(1900L, lines[0].words[1].startMs)
    }

    @Test
    fun parametricEqJsonRoundTrip() {
        val eq = ParametricEqProcessor()
        eq.setPreset(EqualizerPreset.BassBoost)
        val json = eq.exportProfileJson("Bass Test")
        assertTrue(json.contains("Bass Test"))
        val eq2 = ParametricEqProcessor()
        assertTrue(eq2.importProfileJson(json))
        assertNotNull(eq2.exportProfileJson())
    }
}
