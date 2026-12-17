package com.wave.music

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineManifestGeneralizationTest {
    @Test fun legacyManifestRecordDecodesWithNewFieldsDefaulted() {
        val json = Json { ignoreUnknownKeys = true }
        val legacy = """{"trackId":"ytm:legacy","fileName":"dl_0123456789abcdef01234567.m4a","sizeBytes":123,"snapshotJson":"{}","downloadedAt":42}"""
        val record = json.decodeFromString<OfflineTrackRecord>(legacy)
        assertEquals("ytm:legacy", record.trackId)
        assertNull(record.mimeType)
        assertEquals("complete", record.status)
        assertEquals(0, record.bitrateKbps)
        assertTrue(record.downloadAllowed)
    }

    @Test fun manifestAcceptsGeneralizedExtensionsAndPreservesOldM4a() {
        val dir = File.createTempFile("wave-offline-", ".dir").apply { delete(); mkdirs() }
        try {
            val store = OfflineManifestStore(dir)
            store.audioDir.mkdirs()
            val oldName = "dl_0123456789abcdef01234567.m4a"
            val webmName = "dl_89abcdef0123456789abcdef.webm"
            File(store.audioDir, oldName).writeText("old")
            File(store.audioDir, webmName).writeText("new")
            val records = listOf(
                OfflineTrackRecord("ytm:old", oldName, 3, "{}", 1),
                OfflineTrackRecord(
                    "ytm:new", webmName, 3, "{}", 2,
                    mimeType = "audio/webm",
                    formatName = AudioFileFormat.OPUS.name,
                    qualityName = AudioQualityClass.High.name,
                    providerId = AudioSourceId.YouTubeMusic.key,
                    recordingId = "recording|artist|",
                    bitrateKbps = 160,
                    downloadAllowed = true
                )
            )
            assertTrue(store.persist(records))
            val loaded = store.load()
            assertEquals(setOf("ytm:old", "ytm:new"), loaded.map { it.trackId }.toSet())
            val webm = loaded.first { it.trackId == "ytm:new" }
            assertEquals("audio/webm", webm.mimeType)
            assertEquals("OPUS", webm.formatName)
            assertEquals(160, webm.bitrateKbps)
            assertNotNull(store.safeAudioFile(webmName))
            assertNull(store.safeAudioFile("dl_0123456789abcdef01234567.exe"))
            assertNull(store.safeAudioFile("../dl_0123456789abcdef01234567.m4a"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
