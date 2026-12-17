package com.wave.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Pure JSON parsing: no test reaches the network.
class VisionOsTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun drmFormatsAreProtected() {
        assertTrue(isProtected(json("""{"itag":141,"drmFamilies":["WIDEVINE","PLAYREADY"]}""")))
        assertFalse(isProtected(json("""{"itag":251}""")))
        assertFalse(isProtected(json("""{"itag":251,"drmFamilies":[]}""")))
    }

    @Test
    fun keepsDirectAudioAndMarksDrm() {
        val res = json(
            """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[
              {"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","url":"https://a.example/251","averageBitrate":"130000"},
              {"itag":774,"mimeType":"audio/webm","url":"https://a.example/774","drmFamilies":["WIDEVINE"]},
              {"itag":140,"mimeType":"audio/mp4","signatureCipher":"s=x&url=y"},
              {"itag":137,"mimeType":"video/mp4","url":"https://a.example/137"}]}}"""
        )
        val formats = visionOsAudio(res)
        assertEquals(listOf("https://a.example/251", "https://a.example/774"), formats.map { it.url })
        assertEquals(listOf(false, true), formats.map { it.drm })
        assertEquals("audio/webm", formats[0].mimeType)
        assertEquals(130000, formats[0].bitrate)
    }

    @Test
    fun unplayableResponseGivesNoFormats() {
        val res = json("""{"playabilityStatus":{"status":"LOGIN_REQUIRED"},"streamingData":{"adaptiveFormats":[
            {"mimeType":"audio/webm","url":"https://a.example/251"}]}}""")
        assertTrue(visionOsAudio(res).isEmpty())
    }
}
