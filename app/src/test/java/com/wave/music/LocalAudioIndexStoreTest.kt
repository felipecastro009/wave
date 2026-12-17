package com.wave.music

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAudioIndexStoreTest {
    @Test fun indexRoundTripsEntriesAndIgnoresCorruptFile() {
        val file = File.createTempFile("wave-local-index", ".json")
        try {
            val store = LocalAudioIndexStore(file)
            val entry = LocalAudioIndexEntry(
                mediaId = 42,
                uri = "content://media/external/audio/media/42",
                title = "Teu Toque",
                artist = "Isabelle Araújo",
                album = "Album",
                durationMs = 210_000,
                fileName = "teu-toque.flac",
                mimeType = "audio/flac",
                formatName = AudioFileFormat.FLAC.name,
                bitrateKbps = 900,
                dateModifiedMs = 123_000,
                sizeBytes = 12_345
            )
            store.write(LocalAudioIndexEnvelope(indexedAtMs = 999, entries = listOf(entry)))
            val read = store.read()
            assertEquals(999L, read.indexedAtMs)
            assertEquals(listOf(entry), read.entries)
            assertEquals(AudioFileFormat.FLAC, read.entries.single().format)

            file.writeText("not json")
            assertTrue(store.read().entries.isEmpty())
        } finally {
            file.delete()
        }
    }
}
