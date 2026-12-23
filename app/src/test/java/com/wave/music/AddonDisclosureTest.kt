package com.wave.music

import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Qobuz disclosure explains the community addon once and then lets the address be edited. It
 * used to render that explanation twice — the row kept its inline tip after the full-width panel
 * arrived, so opening the disclosure showed the same paragraph twice, the first copy squeezed into
 * the row's narrow text column.
 *
 * The block was also shipped in English in every one of the 31 locales: new strings were copied
 * into the translations file as English and no test noticed, because `MissingTranslation` only
 * fires when a key is absent, not when it is untranslated.
 */
class AddonDisclosureTest {
    private val addonKeys = listOf(
        "audio_sources_qobuz_desc_custom",
        "audio_sources_qobuz_addon_url_label",
        "audio_sources_qobuz_addon_url_help",
        "audio_sources_qobuz_addon_test",
        "audio_sources_qobuz_addon_testing",
        "audio_sources_qobuz_addon_save",
        "audio_sources_qobuz_addon_reset",
        "audio_sources_qobuz_addon_ok",
        "audio_sources_qobuz_addon_invalid",
        "audio_sources_qobuz_addon_not_addon",
        "audio_sources_qobuz_addon_unreachable",
        "audio_sources_qobuz_addon_ratelimited",
        "audio_sources_qobuz_addon_saved",
        "audio_sources_qobuz_addon_saved_community",
    )

    @Test fun theDisclosureExplainsTheAddonOnce() {
        val screen = MainSource.read("ui/settings/AudioSourcesScreen.kt")
        // The paragraph is what the user saw twice: once in the row's narrow column and once in
        // the full-width panel. Only the panel may draw it.
        assertEquals(
            "the addon explanation must be rendered in exactly one place",
            1,
            occurrences(screen, "R.string.audio_sources_qobuz_info_body")
        )
        // The heading appears twice for two different jobs: the toggle's accessible name and the
        // panel's title. Neither is a repeat of the other.
        assertEquals(
            "the addon heading must appear as the toggle's label and the panel's title only",
            2,
            occurrences(screen, "R.string.audio_sources_qobuz_info_label")
        )
        assertEquals(
            "the heading must name the toggle for screen readers",
            1,
            occurrences(screen, "contentDescription = stringResource(R.string.audio_sources_qobuz_info_label)")
        )
    }

    @Test fun everyLocaleTranslatesTheAddonBlock() {
        val english = strings(File("src/main/res/values/strings.xml"))
        locales().forEach { locale ->
            val translated = strings(File("src/main/res/$locale/strings.xml"))
            addonKeys.forEach { key ->
                val text = translated[key]
                assertTrue("$locale is missing $key", text != null)
                assertFalse(
                    "$locale still carries the English text for $key: “$text”",
                    text == english[key]
                )
            }
        }
    }

    @Test fun everyLocaleKeepsTheFormatPlaceholders() {
        locales().forEach { locale ->
            val translated = strings(File("src/main/res/$locale/strings.xml"))
            assertEquals(
                "the connected message must name the addon in $locale",
                listOf("%1\$s"),
                placeholders(translated.getValue("audio_sources_qobuz_addon_ok"))
            )
            assertEquals(
                "the rate-limit message must keep its seconds in $locale",
                listOf("%1\$d"),
                placeholders(translated.getValue("audio_sources_qobuz_addon_ratelimited"))
            )
        }
    }

    @Test fun noLocaleLeaksAnUnescapedApostrophe() {
        // A raw apostrophe makes aapt fail the whole build, so the translations use the
        // typographic apostrophe the other Wave strings already use.
        locales().forEach { locale ->
            val file = File("src/main/res/$locale/strings.xml")
            addonKeys.forEach { key ->
                val text = strings(file).getValue(key)
                assertFalse(
                    "$locale has an unescaped apostrophe in $key",
                    text.contains("'")
                )
            }
        }
    }

    private fun occurrences(source: String, needle: String): Int =
        source.split(needle).size - 1

    private fun locales(): List<String> = File("src/main/res").listFiles()
        .orEmpty()
        .map { it.name }
        .filter { name ->
            name.startsWith("values-") &&
                !name.contains("night") &&
                !name.matches(Regex("""values-v\d+""")) &&
                File("src/main/res/$name/strings.xml").isFile
        }
        .sorted()

    private fun strings(file: File): Map<String, String> {
        val text = file.readText()
        return Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(text)
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun placeholders(text: String): List<String> =
        Regex("""%(\d+\$[sd])""")
            .findAll(text)
            .map { it.value }
            .map { it.lowercase(Locale.ROOT) }
            .toList()
}
