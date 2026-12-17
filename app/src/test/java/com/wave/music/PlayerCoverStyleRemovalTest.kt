package com.wave.music

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerCoverStyleRemovalTest {
    private val sourceDir = File("src/main/java/com/wave/music")
    private val blockers = listOf(
        "PlayerCoverStyle",
        "playerCoverStyle",
        "selectPlayerCoverStyle",
        "setPlayerCoverStyle",
        "player_cover_style",
        "settings_player_cover_style",
        "settings_cover_studio",
        "settings_cover_immersive"
    )

    @Test fun noSourceOrResourceReferencesRemain() {
        val files = sourceDir.listFiles { file -> file.extension == "kt" }.orEmpty().toList() +
            File("src/main/res").listFiles { file -> file.name.startsWith("values") }.orEmpty()
                .map { File(it, "strings.xml") }
                .filter { it.isFile }
        files.forEach { file ->
            val text = file.readText()
            blockers.forEach { blocker ->
                assertFalse("$blocker still in ${file.path}", text.contains(blocker))
            }
        }
    }

    @Test fun everyDistributedLocaleRemovedTheThreeExclusiveStrings() {
        val files = File("src/main/res").listFiles { file -> file.name.startsWith("values") }.orEmpty()
            .map { File(it, "strings.xml") }
            .filter { it.isFile }
        assertTrue("expected all distributed locale string files, found ${files.size}", files.size >= 32)
        files.forEach { file ->
            val xml = file.readText()
            listOf("settings_player_cover_style", "settings_cover_studio", "settings_cover_immersive").forEach { key ->
                assertFalse("$key missing removal in ${file.parentFile?.name}", "name=\"$key\"" in xml)
            }
        }
    }

    @Test fun appearanceCardKeepsOnlyThemeAndPlaybackStillFollows() {
        val settings = File(sourceDir, "AppLanguages.kt").readText()
        val appearance = settings.substringAfter("val appearanceIdx = nextIndex()")
            .substringBefore("val playbackIdx = nextIndex()")
        assertTrue(appearance.contains("settings_app_theme"))
        assertTrue(appearance.contains("selectTheme(mode)"))
        assertFalse("cover-style divider/container must be gone", appearance.contains("HorizontalDivider"))
        assertFalse(appearance.contains("coverOptions"))
        assertTrue(settings.contains("val playbackIdx = nextIndex()"))
        assertTrue(settings.contains("item(\"playback-card\")"))
    }
}
