package com.wave.music

import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Updates left the About card and became a page reached from one row, the way audio sources are
 * reached from Playback. Two things about that move are easy to break later and are pinned here:
 * the About card must not grow the switches back, and the page's own strings must exist in every
 * locale — the same defect the Qobuz addon block shipped with.
 */
class UpdaterPageTest {
    private val pageKeys = listOf(
        "updater_title",
        "updater_section_app",
        "updater_section_automatic",
        "updater_channel_beta",
        "updater_channel_stable",
        "updater_channel_beta_note",
        "updater_channel_stable_note",
        "updater_available_pill",
        "updater_last_checked",
        "updater_auto_check_title",
        "updater_auto_check_desc",
        "updater_wifi_only_title",
        "updater_wifi_only_desc",
    )

    /**
     * German and Dutch name an app's update page "Updates"; every other key must be translated.
     * Borrowed words are not the defect this guards against — an English paragraph is.
     */
    private val intentionallyEnglish = setOf("de.updater_title", "nl.updater_title")

    @Test fun aboutKeepsOneRowAndNoUpdaterSwitches() {
        val settings = MainSource.read("ui/settings/AppLanguages.kt")
        assertEquals(
            "About must reach updates through one row",
            1,
            occurrences(settings, "UpdaterSettingsRow(")
        )
        assertFalse(
            "the updater switches live on the Updates page now, not in About",
            settings.contains("InAppUpdateSettingsRows")
        )
    }

    @Test fun thePageFollowsTheChannelAndDrawsTheFlowInline() {
        val page = MainSource.read("ui/settings/UpdaterScreen.kt")
        assertTrue(page.contains("UpdateController.followsPrereleases()"))
        assertTrue(page.contains("R.string.updater_channel_beta"))
        assertTrue(page.contains("R.string.updater_channel_stable"))
        assertTrue("the page hosts the update flow itself", page.contains("UpdateStateBody("))
        // A check started from the page must not throw the sheet over the page that asked for it.
        assertTrue(page.contains("openSheetOnAvailable = false"))
    }

    @Test fun theChannelCannotBeStoredAsAPreference() {
        val controller = MainSource.read("UpdateController.kt")
        assertFalse(controller.contains("includeBeta"))
        assertFalse(controller.contains("KEY_INCLUDE_BETA"))
        assertTrue(controller.contains("fun followsPrereleases("))
    }

    @Test fun everyLocaleCarriesThePageStrings() {
        val english = strings(File("src/main/res/values/strings.xml"))
        locales().forEach { locale ->
            val translated = strings(File("src/main/res/values-$locale/strings.xml"))
            pageKeys.forEach { key ->
                val text = translated[key]
                assertTrue("$locale is missing $key", text != null)
                if ("$locale.$key" in intentionallyEnglish) return@forEach
                assertFalse(
                    "$locale still carries the English text for $key: “$text”",
                    text == english[key]
                )
            }
        }
    }

    @Test fun everyLocaleKeepsTheFormatPlaceholders() {
        locales().forEach { locale ->
            val translated = strings(File("src/main/res/values-$locale/strings.xml"))
            assertEquals(
                "the available-version message must keep its tag in $locale",
                listOf("%1\$s"),
                placeholders(translated.getValue("updater_available_pill"))
            )
            assertEquals(
                "the last-checked message must keep its time in $locale",
                listOf("%1\$s"),
                placeholders(translated.getValue("updater_last_checked"))
            )
        }
    }

    @Test fun noLocaleLeaksAnUnescapedApostrophe() {
        locales().forEach { locale ->
            pageKeys.forEach { key ->
                val text = strings(File("src/main/res/values-$locale/strings.xml")).getValue(key)
                assertFalse("$locale has an unescaped apostrophe in $key", text.contains("'"))
            }
        }
    }

    private fun occurrences(source: String, needle: String): Int =
        source.split(needle).size - 1

    private fun locales(): List<String> = File("src/main/res").listFiles()
        .orEmpty()
        .map { it.name.removePrefix("values-") }
        .filter { name ->
            name.isNotEmpty() &&
                !name.contains("night") &&
                !name.matches(Regex("""v\d+""")) &&
                File("src/main/res/values-$name/strings.xml").isFile
        }
        .sorted()

    private fun strings(file: File): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(file.readText())
            .associate { it.groupValues[1] to it.groupValues[2] }

    private fun placeholders(text: String): List<String> =
        Regex("""%(\d+\$[sd])""").findAll(text).map { it.value.lowercase(Locale.ROOT) }.toList()
}
