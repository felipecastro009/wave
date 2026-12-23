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
    /**
     * Every updater string, derived from the English file so a new one is covered the day it
     * lands. A handful of these are identical on purpose: German and Dutch call an app update
     * page "Updates", German, French and Swedish write "Version", and Dutch writes "Later". Those
     * are borrowed or shared words, not English text left behind.
     */
    private val intentionallyEnglish = setOf(
        "de.updater_title",
        "nl.updater_title",
        "de.updater_meta_version",
        "fr.updater_meta_version",
        "sv.updater_meta_version",
        "nl.updater_action_later",
    )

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

    @Test fun everyLocaleCarriesTheUpdaterStrings() {
        val english = strings(File("src/main/res/values/strings.xml"))
        val keys = english.keys.filter { it.startsWith("updater_") }.sorted()
        assertTrue("the updater block should not shrink silently", keys.size >= 50)
        locales().forEach { locale ->
            val translated = strings(File("src/main/res/values-$locale/strings.xml"))
            keys.forEach { key ->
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
        // A translation that swallows a placeholder breaks the message at runtime, in a language
        // nobody here reads. The English string decides which ones each key must keep.
        val english = strings(File("src/main/res/values/strings.xml"))
        val keys = english.keys.filter { it.startsWith("updater_") }.sorted()
        locales().forEach { locale ->
            val translated = strings(File("src/main/res/values-$locale/strings.xml"))
            keys.forEach { key ->
                val required = placeholders(english.getValue(key))
                if (required.isEmpty()) return@forEach
                assertEquals(
                    "$locale dropped a placeholder from $key",
                    required,
                    placeholders(translated.getValue(key))
                )
            }
        }
    }

    @Test fun noLocaleLeaksAnUnescapedApostrophe() {
        locales().forEach { locale ->
            val translated = strings(File("src/main/res/values-$locale/strings.xml"))
            translated.keys.filter { it.startsWith("updater_") }.forEach { key ->
                assertFalse(
                    "$locale has an unescaped apostrophe in $key",
                    translated.getValue(key).contains("'")
                )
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
