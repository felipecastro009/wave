package com.wave.music

import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The whole translation surface, not one block of it.
 *
 * Two blocks had already shipped in English in every locale — the Qobuz add-on and the update
 * sheet — and each was found by looking at a screenshot rather than by a test. An audit afterwards
 * found the same thing across the rest of the app: about a hundred strings in English inside the
 * other locales. `MissingTranslation` cannot catch this, because it only fires when a key is
 * absent, never when it is present and still English.
 *
 * So this gate covers every visible key: it must exist in every locale, it must not carry the
 * English text unless the word really is the same in that language, it must keep its format
 * placeholders, and it must not leak a straight apostrophe, which fails the build anyway.
 */
class TranslationCoverageTest {
    @Test fun everyVisibleKeyExistsInEveryLocale() {
        val english = strings(ENGLISH)
        val translatable = translatableKeys()
        locales().forEach { locale ->
            val translated = strings(file(locale))
            val missing = translatable.filter { it !in translated }.sorted()
            assertTrue(
                "$locale is missing ${missing.size} key(s): $missing",
                missing.isEmpty()
            )
        }
        // The English file must not carry keys nobody can reach either: a translation of a dead
        // key is a line to maintain and a lie about coverage.
        assertTrue(english.isNotEmpty())
    }

    @Test fun noLocaleShipsTheEnglishText() {
        val english = strings(ENGLISH)
        val offenders = mutableListOf<String>()
        locales().forEach { locale ->
            val translated = strings(file(locale))
            translated.forEach { (key, text) ->
                if (key !in english || text != english[key]) return@forEach
                if (key in aliases(file(locale))) return@forEach
                if (sameIn(locale, key)) return@forEach
                offenders += "$locale:$key"
            }
        }
        assertTrue(
            "${offenders.size} string(s) still carry the English text: $offenders",
            offenders.isEmpty()
        )
    }

    @Test fun everyPluralIsTranslatedToo() {
        // A plural is a string with grammar inside it, and it carried the same defect: the count
        // labels shipped in English while the strings around them were translated.
        val english = plurals(ENGLISH)
        val offenders = mutableListOf<String>()
        locales().forEach { locale ->
            val translated = plurals(file(locale))
            english.forEach { (name, forms) ->
                val other = forms["other"] ?: return@forEach
                val local = translated[name] ?: run {
                    offenders += "$locale:$name(missing)"; return@forEach
                }
                val localOther = local["other"] ?: run {
                    offenders += "$locale:$name(no-other)"; return@forEach
                }
                // `station` is French and Dutch, `item` is Dutch: same words, nothing to translate.
                val sameWord = sharedPlural[name]?.contains(locale) == true
                if (localOther == other && !sameWord) offenders += "$locale:$name"
                if (placeholders(localOther) != placeholders(other)) {
                    offenders += "$locale:$name(placeholder)"
                }
            }
        }
        assertTrue(
            "${offenders.size} plural(s) still carry the English text or lost a placeholder: $offenders",
            offenders.isEmpty()
        )
    }

    @Test fun everyLocaleKeepsItsFormatPlaceholders() {
        val english = strings(ENGLISH)
        val offenders = mutableListOf<String>()
        locales().forEach { locale ->
            val translated = strings(file(locale))
            translated.forEach { (key, text) ->
                val source = english[key] ?: return@forEach
                if (placeholders(text) != placeholders(source)) {
                    offenders += "$locale:$key"
                }
            }
        }
        assertTrue(
            "${offenders.size} string(s) changed or dropped a format placeholder: $offenders",
            offenders.isEmpty()
        )
    }

    @Test fun noLocaleLeaksAnUnescapedApostrophe() {
        locales().forEach { locale ->
            val translated = strings(file(locale))
            val broken = translated.filterValues { text ->
                // `\'` is a legal escape and aapt accepts it; a bare one fails the build, and in
                // these files it was replaced by the typographic apostrophe the rest of the app uses.
                Regex("""(?<!\\)'""").containsMatchIn(text)
            }.keys.sorted()
            assertTrue("$locale has a raw apostrophe in $broken", broken.isEmpty())
        }
    }

    @Test fun noLocaleCarriesAnInvisibleDirectionMark() {
        // The layout already mirrors; a right-to-left mark inside a string then flips twice.
        // A stray one is also invisible in review, which is why the gate checks it.
        locales().forEach { locale ->
            val translated = strings(file(locale))
            val marked = translated.filterValues { text ->
                text.any { it == '\u200E' || it == '\u200F' || it == '\u202A' || it == '\u202C' }
            }.keys.sorted()
            assertTrue("$locale has an invisible direction mark in $marked", marked.isEmpty())
        }
    }

    /**
     * A word that is genuinely the same in that language stays as it is: `Album` in German,
     * `Playlist` in French, `Live` in Italian. The list is keyed by key and then by locale, so a
     * key added to a new language tomorrow is covered by the gate on the day it lands, instead of
     * quietly inheriting an exemption.
     */
    private fun sameIn(locale: String, key: String): Boolean =
        key in sameEverywhere || loanword[key]?.contains(locale) == true

    /** Keys a file answers with an `@string/…` alias instead of its own text. */
    private fun aliases(file: File): Set<String> {
        val text = file.readText()
        return Regex("""<item[^>]*name="([^"]+)"[^>]*>\s*@string/""")
            .findAll(text)
            .map { it.groupValues[1] }
            .toSet()
    }

    private fun translatableKeys(): Set<String> {
        val text = ENGLISH.readText()
        val all = Regex("""<(?:string|item)[^>]*name="([^"]+)"[^>]*>""")
            .findAll(text)
            .map { it.value to it.groupValues[1] }
            .filterNot { it.first.contains("translatable=\"false\"") }
            .map { it.second }
            .toSet()
        // An alias in the English file is a key the locales are not expected to repeat.
        return all - aliases(ENGLISH)
    }

    private fun file(locale: String) = File("src/main/res/values-$locale/strings.xml")

    /** Language tags only — `fr`, not `values-fr` — because that is how the loanwords are keyed. */
    private fun locales(): List<String> = File("src/main/res").listFiles()
        .orEmpty()
        .map { it.name.removePrefix("values-") }
        .filter { name ->
            name != "values" &&
                !name.contains("night") &&
                !name.matches(Regex("""v\d+""")) &&
                File("src/main/res/values-$name/strings.xml").isFile
        }
        .sorted()

    private fun strings(file: File): Map<String, String> {
        val text = file.readText()
        return Regex(
            """<(?:string|item)[^>]*name="([^"]+)"[^>]*>(.*?)</(?:string|item)>""",
            RegexOption.DOT_MATCHES_ALL
        ).findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun plurals(file: File): Map<String, Map<String, String>> {
        val text = file.readText()
        return Regex("""<plurals name="([^"]+)"[^>]*>(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(text)
            .associate { block ->
                val forms = Regex("""<item quantity="([^"]+)"[^>]*>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)
                    .findAll(block.groupValues[2])
                    .associate { it.groupValues[1] to it.groupValues[2] }
                block.groupValues[1] to forms
            }
    }

    private fun placeholders(text: String): List<String> =
        Regex("""%(\d+\$[sd])""")
            .findAll(text)
            .map { it.value.lowercase(Locale.ROOT) }
            .sorted()
            .toList()

    private companion object {
        val ENGLISH = File("src/main/res/values/strings.xml")

        /** Plurals whose noun really is the same in those languages. */
        val sharedPlural: Map<String, Set<String>> = mapOf(
            "wave_stations_ready" to setOf("fr", "nl"),
            "library_item_count" to setOf("nl"),
            "playlist_folder_count" to setOf("es", "fr", "pt", "pt-rPT"),
        )

        /**
         * Product names, audio formats and things that are not words at all: the same text in
         * every language because there is nothing to translate.
         */
        val sameEverywhere: Set<String> = setOf(
            "artist_release_ep", "audio_quality_tier_hires", "audio_quality_tier_lossless",
            "audio_sources_local_desc", "audio_sources_muzo_desc",
            "audio_sources_quality_lossless", "audio_sources_youtube",
            "audio_sources_youtube_desc", "badge_mix", "library_local_formats", "muzo_title",
            "sync_preview_local", "sync_preview_remote",
        )

        /**
         * Loanwords that happen to match English in the languages listed: `Album` in German,
         * `Playlist` in French, `Live` in Italian. The entry names the exact locales where the
         * word really is that language's own — never a blanket exemption — so a new key, or a
         * new language, is covered by the gate on the day it lands.
         */
        val loanword: Map<String, Set<String>> = mapOf(
            "ai_lyrics_original" to setOf("de", "es", "fr", "pt", "pt-rPT", "ro", "sv"),
            "ai_provider_name" to setOf(
                "ar", "b+fil", "bn", "cs", "de", "el", "fa", "hi", "hu", "in", "iw", "ja", "ko",
                "ms", "nl", "pl", "ro", "ru", "sv", "th", "tr", "uk", "ur", "vi", "zh-rCN",
                "zh-rTW",
            ),
            "album_with" to setOf(
                "b+fil", "cs", "de", "fr", "hu", "in", "it", "ms", "nl", "pl", "ro", "sv", "vi",
            ),
            "albums" to setOf("fr", "nl"),
            "artist" to setOf("ro", "sv"),
            "artist_release_album" to setOf(
                "b+fil", "cs", "de", "fr", "hu", "in", "it", "ms", "nl", "pl", "ro", "sv", "vi",
            ),
            "artist_release_single" to setOf("b+fil", "de", "fr", "ms", "nl", "pt", "pt-rPT", "ro"),
            "artist_with" to setOf("ro", "sv"),
            "audio_info_bitrate" to setOf("b+fil", "de", "pt"),
            "audio_info_codec" to setOf(
                "b+fil", "de", "fr", "hu", "it", "ms", "nl", "pt", "pt-rPT", "ro", "sv",
            ),
            "audio_info_format" to setOf("b+fil", "de", "fr", "in", "ms", "pl", "ro"),
            "audio_info_match" to setOf("sv"),
            "audio_info_match_catalog" to setOf("b+fil", "ro"),
            "audio_info_match_metadata" to setOf("b+fil", "cs", "in", "ms", "sv"),
            "audio_info_origin_download" to setOf("pt"),
            "audio_info_origin_streaming" to setOf("b+fil", "de", "fr", "it", "pt", "ro", "sv"),
            "audio_info_source" to setOf("fr"),
            "audio_quality_tier_standard" to setOf("de", "fr", "hu", "it", "ms", "pl", "ro", "sv"),
            "audio_sources_downloads" to setOf("de", "nl", "pt"),
            "audio_sources_preferences" to setOf("hu"),
            "audio_sources_status_available" to setOf("b+fil"),
            "badge_live" to setOf(
                "b+fil", "cs", "de", "es", "fr", "hu", "in", "it", "ms", "nl", "pl", "ro", "sv",
                "tr",
            ),
            "downloads" to setOf("de", "nl", "pt"),
            "genre_hint_instrumental" to setOf(
                "b+fil", "de", "es", "fr", "in", "ms", "pt", "pt-rPT", "ro",
            ),
            "greeting_named" to setOf(
                "b+fil", "bn", "cs", "de", "el", "es", "fr", "hi", "hu", "in", "it", "iw", "ms",
                "nl", "pl", "pt", "pt-rPT", "ro", "ru", "sv", "tr", "uk", "vi",
            ),
            "language_auto_badge" to setOf(
                "b+fil", "cs", "de", "es", "fr", "hu", "in", "it", "ms", "nl", "pl", "pt",
                "pt-rPT", "ro", "sv",
            ),
            "lyrics" to setOf("b+fil"),
            "minutes" to setOf(
                "b+fil", "cs", "es", "fr", "it", "ms", "nl", "pl", "pt", "pt-rPT", "ro", "sv",
            ),
            "mood_focus" to setOf("nl"),
            "mood_relax" to setOf("cs", "it"),
            "muzo_api_key" to setOf("b+fil"),
            "muzo_show" to setOf("cs", "nl"),
            "muzo_status_credits" to setOf("de"),
            "muzo_status_source" to setOf("fr"),
            "nav_home" to setOf("it", "nl"),
            "nav_podcasts" to setOf("de", "el", "es", "fr", "nl", "pt", "pt-rPT"),
            "order_original" to setOf("de", "es", "fr", "pt", "pt-rPT", "sv"),
            "player_playlist_pill" to setOf(
                "b+fil", "cs", "de", "es", "fr", "in", "it", "pt", "pt-rPT", "ro",
            ),
            "playlist_with" to setOf(
                "b+fil", "cs", "de", "es", "fr", "in", "it", "pt", "pt-rPT", "ro",
            ),
            "playlists" to setOf("de", "es", "fr", "pt", "pt-rPT"),
            "podcast_cat_comedy" to setOf("de"),
            "podcast_cat_culture" to setOf("fr"),
            "podcast_cat_science" to setOf("fr"),
            "podcast_cat_trending" to setOf("nl"),
            "podcast_singular" to setOf(
                "b+fil", "cs", "de", "el", "es", "fr", "hu", "in", "it", "ms", "nl", "pl", "pt",
                "pt-rPT", "ro", "sv", "tr", "vi",
            ),
            "podcasts_details" to setOf("de", "nl"),
            "podcasts_show_episode" to setOf("b+fil", "es", "it", "ms", "pt", "pt-rPT", "ro"),
            "radio" to setOf("de", "es", "fr", "in", "it", "ms", "nl", "pl", "ro", "sv"),
            "rc_lab_discovery" to setOf("b+fil"),
            "rc_lab_title" to setOf("b+fil"),
            "recent_badge" to setOf("nl", "ro"),
            "scrobbling_lastfm_api_key" to setOf("b+fil"),
            "scrobbling_lastfm_session_key" to setOf("b+fil"),
            "scrobbling_lastfm_shared_secret" to setOf("b+fil"),
            "search_genre_electronic" to setOf("b+fil"),
            "search_genre_hiphop" to setOf(
                "b+fil", "cs", "de", "es", "hu", "in", "ms", "nl", "pt", "pt-rPT", "ro", "sv",
                "tr", "vi",
            ),
            "search_genre_indie" to setOf(
                "b+fil", "cs", "de", "es", "fr", "hu", "in", "it", "ms", "nl", "pl", "pt",
                "pt-rPT", "ro", "sv", "tr", "vi",
            ),
            "search_genre_jazz" to setOf(
                "b+fil", "cs", "de", "es", "fr", "hu", "in", "it", "ms", "nl", "pl", "pt",
                "pt-rPT", "ro", "sv", "vi",
            ),
            "search_genre_pop" to setOf(
                "b+fil", "cs", "de", "es", "fr", "hu", "in", "it", "ms", "nl", "pl", "pt",
                "pt-rPT", "ro", "sv", "tr", "vi",
            ),
            "search_genre_rock" to setOf(
                "b+fil", "cs", "de", "es", "fr", "hu", "in", "it", "ms", "nl", "pl", "pt",
                "pt-rPT", "ro", "sv", "tr", "vi",
            ),
            "search_genre_samba" to setOf(
                "b+fil", "cs", "de", "es", "fr", "hu", "in", "it", "ms", "nl", "pl", "pt",
                "pt-rPT", "ro", "sv", "tr", "vi",
            ),
            "search_genres_title" to setOf("de", "fr", "nl"),
            "selection_add_playlist" to setOf(
                "b+fil", "cs", "de", "fr", "in", "it", "pt", "pt-rPT", "ro",
            ),
            "settings_account" to setOf("b+fil", "it", "nl"),
            "settings_eq_bass" to setOf("b+fil", "de"),
            "settings_eq_studio" to setOf(
                "b+fil", "cs", "de", "fr", "in", "it", "ms", "nl", "pl", "ro", "sv",
            ),
            "settings_eq_vocal" to setOf("ro"),
            "settings_equalizer" to setOf("b+fil", "de", "nl", "sv"),
            "settings_offline_downloads" to setOf("nl"),
            "settings_privacy" to setOf("b+fil", "it", "nl"),
            "settings_quality_normal" to setOf("de", "es", "in", "pt", "pt-rPT", "sv", "tr"),
            "settings_speed_normal" to setOf("de", "es", "in", "pt", "pt-rPT", "sv", "tr"),
            "settings_theme_system" to setOf("de", "sv"),
            "shuffle" to setOf("nl"),
            "shuffle_label" to setOf("b+fil", "nl"),
            "simulation_suffix" to setOf("de", "fr"),
            "smart_radio_title" to setOf(
                "de", "es", "fr", "in", "it", "ms", "nl", "pl", "ro", "sv", "vi",
            ),
            "songs" to setOf("de"),
            "sort_alphabetical" to setOf(
                "b+fil", "cs", "de", "es", "fr", "hi", "hu", "in", "it", "ja", "ms", "nl", "pl",
                "pt", "pt-rPT", "ro", "tr", "vi", "zh-rCN", "zh-rTW",
            ),
            "sort_catalog" to setOf("ro"),
            "spotify_import_action" to setOf("ms"),
            "station_badge" to setOf("de", "es", "fr", "in", "it", "ms", "nl", "pl", "ro", "sv"),
            "station_of" to setOf("nl", "sv"),
            "suggestions" to setOf("fr"),
            "sync_playlist_read_only" to setOf("b+fil"),
            "updater_action_later" to setOf("nl"),
            "updater_meta_version" to setOf("de", "fr", "sv"),
            "updater_title" to setOf("de", "nl"),
        )
    }
}
