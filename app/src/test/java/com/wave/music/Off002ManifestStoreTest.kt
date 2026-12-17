package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class Off002ManifestStoreTest {
    @get:Rule val temp = TemporaryFolder()

    private fun record(id: String, fileName: String) =
        OfflineTrackRecord(id, fileName, 3, "{}", 1_000L)

    private fun store(
        root: File,
        write: ((File, String) -> Unit)? = null,
        rename: ((File, File) -> Boolean)? = null
    ): OfflineManifestStore = when {
        write != null -> OfflineManifestStore(root, writeText = write)
        rename != null -> OfflineManifestStore(root, rename = rename)
        else -> OfflineManifestStore(root)
    }

    @Test fun aDurableWriteIsPublishedAndCanBeReadBack() {
        val root = temp.root
        val audio = File(root, "audio").apply { mkdirs() }
        val fileName = "dl_" + "a".repeat(24) + ".m4a"
        File(audio, fileName).writeText("audio")
        val s = store(root)
        assertTrue(s.persist(listOf(record("t1", fileName))))
        assertEquals(listOf("t1"), s.load().map { it.trackId })
    }

    @Test fun renameFailureKeepsThePreviousManifestAndRemovesTemp() {
        val root = temp.root
        val audio = File(root, "audio").apply { mkdirs() }
        val first = "dl_" + "a".repeat(24) + ".m4a"
        val second = "dl_" + "b".repeat(24) + ".m4a"
        File(audio, first).writeText("a")
        File(audio, second).writeText("b")
        val real = store(root)
        assertTrue(real.persist(listOf(record("t1", first))))

        val failingRename = OfflineManifestStore(root, rename = { _, _ -> false })
        assertFalse(failingRename.persist(listOf(record("t1", first), record("t2", second))))
        assertEquals(listOf("t1"), real.load().map { it.trackId })
        assertFalse(File(root, "offline_tracks.json.tmp").exists())
    }

    @Test fun writeFailureDoesNotPublishOrKeepTemp() {
        val root = temp.root
        val s = OfflineManifestStore(root, writeText = { _, _ -> throw IOException("disk full") })
        assertFalse(s.persist(listOf(record("t1", "dl_" + "a".repeat(24) + ".m4a"))))
        assertFalse(File(root, "offline_tracks.json").exists())
        assertFalse(File(root, "offline_tracks.json.tmp").exists())
    }

    @Test fun startupReconciliationRemovesOrphansButKeepsReferencedAudio() {
        val root = temp.root
        val audio = File(root, "audio").apply { mkdirs() }
        val referenced = "dl_" + "a".repeat(24) + ".m4a"
        val orphan = "dl_" + "b".repeat(24) + ".m4a"
        val part = "$referenced.part"
        File(audio, referenced).writeText("keep")
        File(audio, orphan).writeText("orphan")
        File(audio, part).writeText("partial")
        val s = store(root)
        s.cleanupParts()
        s.reconcileOrphans(listOf(record("t1", referenced)))
        assertTrue(File(audio, referenced).isFile)
        assertFalse(File(audio, orphan).exists())
        assertFalse(File(audio, part).exists())
    }
}
