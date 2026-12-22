package com.wave.music

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UxAuditRegressionTest {
    private val newStrings = listOf(
        "search_in_library",
        "close_library_search",
        "create_or_import_playlist",
        "library_empty_downloads_real",
        "podcast_excerpt_play_hint"
    )

    @Test fun newUxMessagesExistInEveryDistributedLocale() {
        val files = File("src/main/res").listFiles { file -> file.name.startsWith("values") }.orEmpty()
            .map { File(it, "strings.xml") }
            .filter { it.isFile }
        assertTrue("expected all distributed locale string files, found ${files.size}", files.size >= 32)
        files.forEach { file ->
            val xml = file.readText()
            newStrings.forEach { key ->
                assertTrue("$key missing in ${file.parentFile?.name}", "name=\"$key\"" in xml)
            }
        }
        listOf("values-ar", "values-fa", "values-iw", "values-ur").forEach { locale ->
            val xml = File("src/main/res/$locale/strings.xml").readText()
            val search = Regex("""<string name="search_in_library">([^<]*)</string>""").find(xml)?.groupValues?.get(1).orEmpty()
            assertTrue("$locale search label must stay RTL", search.any { it.code in 0x0590..0x08FF })
        }
    }

    @Test fun uxFixesStayWiredWithoutChangingNavigation() {
        val browse = MainSource.read("Browse.kt")
        assertTrue(browse.contains("libraryQueryAfterEnteringCollection"))
        assertTrue(browse.contains("libraryQueryAfterLeavingCollection"))
        val editorial = MainSource.read("LibraryEditorial.kt")
        assertTrue(browse.contains("LibraryEditorialHeader("))
        assertTrue(editorial.contains("R.string.create_or_import_playlist"))
        assertTrue(editorial.contains("onClick = onAdd"))
        val playlist = MainSource.read("LocalPlaylistScreen.kt")
        assertTrue(playlist.contains("loadRemainingCollectionPages"))
        assertTrue(playlist.contains("withAll(requireComplete = true)"))
        val model = MainSource.read("MusicModel.kt")
        assertTrue(model.contains("restorePlaylistEntry"))
        assertTrue(model.contains("suspend fun playPodcastExcerpt"))
    }

    @Test fun downloadIconsHaveOneStrokeFamily() {
        val materialDownload = Regex("""Icons\.(Default|Filled|Rounded|Outlined)\.(Download|DownloadDone|FileDownload)""")
        MainSource.files().forEach { file ->
            assertFalse(
                "Material download icon left in ${file.name}",
                materialDownload.containsMatchIn(file.readText())
            )
        }
        val musicTracks = MainSource.read("MusicTracks.kt")
        assertTrue(musicTracks.contains("StrokeIcons.Download"))
        assertTrue(musicTracks.contains("StrokeIcons.DownloadDone"))
    }
}
