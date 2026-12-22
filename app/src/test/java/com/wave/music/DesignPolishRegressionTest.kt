package com.wave.music

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignPolishRegressionTest {

    @Test fun newVisualCopyExistsInBaseBrazilianAndEuropeanPortuguese() {
        val keys = listOf(
            "settings_account", "settings_privacy", "settings_sync_backup",
            "sync_backup_local_title", "library_new", "podcasts_discover",
            "podcasts_details", "podcasts_more_in_progress"
        )
        val plurals = listOf("library_downloads_summary", "library_liked_count")
        val files = File("src/main/res").listFiles { file -> file.name.startsWith("values") }.orEmpty()
            .map { File(it, "strings.xml") }
            .filter { it.isFile }
        assertTrue("expected at least 32 distributed locale files", files.size >= 32)
        files.forEach { file ->
            val folder = file.parentFile?.name
            val xml = file.readText()
            keys.forEach { key -> assertTrue("$key missing in $folder", "name=\"$key\"" in xml) }
            plurals.forEach { key -> assertTrue("$key missing in $folder", "name=\"$key\"" in xml) }
        }
    }

    @Test fun settingsUsesAgreedOrderWithoutNumbersAndKeepsLocalBackup() {
        val app = MainSource.read("AppLanguages.kt")
        val sync = MainSource.read("SyncScreens.kt")
        val cards = MainSource.read("SettingsCards.kt")
        assertTrue("R.string.settings_account" in app)
        assertTrue("R.string.settings_privacy" in app)
        assertTrue("R.string.settings_sync_backup" in app)
        val order = listOf(
            "account-card", "playback-card", "storage-card", "appearance-card", "region-card",
            "privacy-card", "activity-card", "sync-card", "integrations-card", "ai-card", "about-card"
        )
        val positions = order.map { app.indexOf("item(\"$it\")") }
        assertTrue("all settings cards must exist", positions.all { it >= 0 })
        assertEquals("settings order", positions.sorted(), positions)
        assertTrue("SyncSettingsContent(model, signedIn = isSignedIn)" in app)
        assertFalse("no numeric index helper", "nextIndex()" in app)
        assertTrue("BoxWithConstraints" in app && "ThemeChoicePill(" in app)
        assertTrue("SettingsToggleRow(" in sync && "R.string.sync_backup_local_title" in sync)
        assertTrue("if (signedIn)" in sync && "signedIn: Boolean = true" in sync)
        assertTrue("toggleable(value = checked" in cards && "SettingsToggleRow(" in cards)
        val sectionStart = app.indexOf("internal fun SettingsSection(")
        val sectionHead = app.substring(sectionStart, sectionStart + 700)
        assertFalse("section headers no longer render indices", "index: String" in sectionHead || "isNullOrBlank()" in sectionHead)
    }

    @Test fun podcastHierarchyIsOrderedAndResponsive() {
        val podcasts = MainSource.read("Podcasts.kt")
        val editorial = MainSource.read("PodcastEditorial.kt")
        val pLead = podcasts.indexOf("item(\"podcasts-editorial-lead\")")
        val pDiscover = podcasts.indexOf("item(\"podcasts-featured-title\")")
        val pContinue = podcasts.indexOf("item(\"podcasts-continue-title\")")
        val pMyShows = podcasts.indexOf("item(\"podcasts-my-shows-title\")")
        val pEpisodes = podcasts.indexOf("item(\"podcasts-episode-title\")")
        assertTrue(pContinue in 0 until pLead && pLead < pDiscover && pDiscover < pMyShows && pMyShows < pEpisodes)
        assertTrue("PodcastEditorialResumeRow(" in podcasts)
        assertTrue("podcasts_discover" in podcasts)
        assertTrue("chunked(2)" in podcasts)
        assertTrue("useOuterInsets = false" in podcasts)
        assertTrue("PaddingValues(horizontal = SpacingTokens.x24)" in podcasts)
        assertTrue("lerp(Neutral.container, accent, .08f)" in editorial)
        assertTrue("onDetails" in editorial && "R.string.podcasts_details" in editorial)
        assertTrue("podcasts_more_in_progress" in podcasts)
        assertFalse("no numeric section indices", "\"01\"" in podcasts || "index = \"0" in podcasts)
        assertFalse("heading has no index param", "index: String?" in editorial.substring(
            editorial.indexOf("internal fun PodcastEditorialHeading("),
            editorial.indexOf("internal fun PodcastEditorialHeading(") + 300
        ))
        // Header breathing room: title and search separated, and search is not stuck to the next section.
        val header = podcasts.substringAfter("item(\"podcasts-header\")").substringBefore("items(searchResults", "")
        assertTrue("header column spacing", "Arrangement.spacedBy(SpacingTokens.x12)" in header)
    }

    @Test fun libraryHeaderDownloadsAndStackingFollowTheBrief() {
        val library = MainSource.read("LibraryEditorial.kt")
        val browse = MainSource.read("Browse.kt")
        assertTrue("LibraryAddPill" in library && "R.string.library_new" in library)
        assertTrue("R.string.create_or_import_playlist" in library)
        assertTrue("onClick = onAdd" in library)
        assertTrue("R.plurals.library_downloads_summary" in library)
        assertTrue("SettingsChevron" in library)
        assertTrue("if (stack)" in library)
        assertFalse("no numeric collection prefix", "\"01\"" in library)
        assertTrue("R.plurals.library_liked_count" in browse)
        assertTrue("Modifier.size(56.dp)" in browse)
    }

    @Test fun decorativeNumbersAreGoneFromHomeAndSettingsScreens() {
        val app = MainSource.read("AppLanguages.kt")
        val browse = MainSource.read("Browse.kt")
        assertFalse("no index counter in settings", "sectionIndex" in app)
        assertFalse("no numbered home section helper", "nextSectionIndex" in browse)
        assertFalse("no numbered home title parameter", "indexTag" in browse)
        val onboardingFiles = File("src/main/res").listFiles { file -> file.name.startsWith("values") }.orEmpty()
            .map { File(it, "strings.xml") }.filter { it.isFile }
        onboardingFiles.forEach { file ->
            val xml = file.readText()
            listOf("onboarding_eyebrow_welcome", "onboarding_eyebrow_setup", "onboarding_eyebrow_account", "onboarding_eyebrow_sync")
                .forEach { key ->
                    val value = Regex("""<string name="$key"[^>]*>([^<]*)</string>""").find(xml)?.groupValues?.get(1).orEmpty()
                    assertFalse("$key still has numeric prefix in ${file.parentFile?.name}", Regex("""^\s*\d{1,2}\s*[·・•\-–—]""").containsMatchIn(value))
                }
        }
    }

    @Test fun crossScreenTargetsAndOnboardingProgressAreStable() {
        val design = MainSource.read("Design.kt")
        val search = MainSource.read("SearchScreen.kt")
        val detail = MainSource.read("EditorialDetail.kt")
        val onboarding = MainSource.read("Onboarding.kt")
        val chipStart = design.indexOf("internal fun WaveChip(")
        assertTrue(chipStart >= 0)
        assertTrue("heightIn(min = 48.dp)" in design.substring(chipStart, chipStart + 900))
        assertTrue("heightIn(min = 48.dp)" in detail.substring(
            detail.indexOf("val action = if (onSubtitle == null)"), detail.indexOf("val action = if (onSubtitle == null)") + 260
        ))
        // Search clear action and genre chips no longer use the old 44dp minimum.
        val searchStart = search.indexOf("internal fun Search(")
        assertTrue(searchStart >= 0)
        assertTrue("heightIn(min = 44.dp)" !in search.substring(searchStart))
        assertTrue("val totalSteps = 3" in onboarding)
        assertTrue("step < maxStep" in onboarding)
        assertTrue("hasSyncStep" in onboarding)
    }
}
