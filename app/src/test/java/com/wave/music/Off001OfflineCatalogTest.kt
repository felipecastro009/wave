package com.wave.music

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Off001OfflineCatalogTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun readOnlyCatalogPreservesAnActivePartFile() {
        val root = temp.root
        val audio = File(root, "audio").apply { mkdirs() }
        val track = Catalog.tracks.first()
        val fileName = "dl_" + "a".repeat(24) + ".m4a"
        File(audio, fileName).writeBytes(byteArrayOf(1, 2, 3))
        val part = File(audio, "$fileName.part").apply { writeBytes(byteArrayOf(4, 5)) }
        val manifest = File(root, "offline_tracks.json")
        manifest.writeText(Json.encodeToString(listOf(
            OfflineTrackRecord(track.id, fileName, 3, "{}", 1_000L)
        )))

        val records = OfflineDownloadManager.readOnlyRecords(root)

        assertEquals(listOf(track.id), records.map { it.trackId })
        assertTrue("the media browser must not delete an in-flight .part", part.isFile)
    }
}
