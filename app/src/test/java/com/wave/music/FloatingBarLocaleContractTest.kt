package com.wave.music

import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** User-visible resource contract for the three-tab floating bar and mini player. */
class FloatingBarLocaleContractTest {
    private val res = File("src/main/res")
    private val requiredKeys = listOf(
        "nav_home", "nav_search", "nav_library",
        "open_player", "play", "pause", "retry", "next_track", "previous_track",
        "track_progress", "player_progress_state", "skip_back_10", "skip_forward_10",
        "dock_tap_retry", "reconnecting", "simulation_suffix"
    )

    @Test fun localeRegistryMatchesEveryDistributedResourceSet() {
        val tags = configuredLocales()
        assertEquals("Wave promises 32 languages", 32, tags.size)
        assertEquals(tags.toSet(), appLanguageTags())

        val expectedDirectories = tags.mapTo(mutableSetOf()) { resourceDirectory(it).name }
        val actualDirectories = res.listFiles { file ->
            file.isDirectory && File(file, "strings.xml").isFile
        }.orEmpty().mapTo(mutableSetOf()) { it.name }
        assertEquals(expectedDirectories, actualDirectories)
    }

    @Test fun everyLanguageHasAllBarLabelsAndPreservesTheirPlaceholders() {
        val base = strings(resourceDirectory("en"))
        configuredLocales().forEach { tag ->
            val localized = strings(resourceDirectory(tag))
            requiredKeys.forEach { key ->
                assertTrue("$tag is missing $key", localized[key]?.isNotBlank() == true)
                if (key == "simulation_suffix" || key == "player_progress_state") {
                    assertEquals("$tag changed $key placeholders", placeholders(base.getValue(key)),
                        placeholders(localized.getValue(key)))
                }
            }
        }
    }

    @Test fun retryPromptDoesNotFallBackToEnglish() {
        val english = strings(resourceDirectory("en")).getValue("dock_tap_retry")
        val fallbacks = configuredLocales().filter { tag ->
            tag != "en" && strings(resourceDirectory(tag))["dock_tap_retry"] == english
        }
        assertTrue("English mini-player retry prompt remains in: ${fallbacks.joinToString()}", fallbacks.isEmpty())
    }

    @Test fun rtlBarLabelsUseTheirNativeScripts() {
        val keys = listOf(
            "nav_home", "nav_search", "nav_library", "open_player", "play", "pause",
            "next_track", "track_progress", "dock_tap_retry"
        )
        listOf("ar", "fa", "he", "ur").forEach { tag ->
            val localized = strings(resourceDirectory(tag))
            keys.forEach { key ->
                val text = localized.getValue(key)
                val nativeScript = text.any { it.code in 0x0590..0x08ff }
                assertTrue("$tag $key should not be Latin fallback: $text", nativeScript)
            }
        }
    }

    private fun configuredLocales(): List<String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(res, "xml/locales_config.xml"))
        val nodes = document.getElementsByTagName("locale")
        return List(nodes.length) { index -> nodes.item(index).attributes.getNamedItem("android:name").nodeValue }
    }

    private fun appLanguageTags(): Set<String> {
        val source = File("src/main/java/com/wave/music/AppLanguages.kt").readText()
        val registry = source.substringAfter("internal val languages = linkedMapOf(").substringBefore("\n    )")
        return Regex("""\"([^\"]+)\"\s+to\s+\"""").findAll(registry).map { it.groupValues[1] }.toSet()
    }

    private fun resourceDirectory(tag: String): File {
        if (tag == "en") return File(res, "values")
        val locale = Locale.forLanguageTag(tag)
        val language = when (locale.language) {
            "he" -> "iw"
            "id" -> "in"
            else -> locale.language
        }
        val regional = if (language == "fil") {
            File(res, "values-b+fil")
        } else {
            File(res, "values-$language" + locale.country.takeIf { it.isNotEmpty() }?.let { "-r$it" }.orEmpty())
        }
        if (File(regional, "strings.xml").isFile) return regional
        return File(res, "values-$language")
    }

    private fun strings(directory: File): Map<String, String> {
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        return directory.listFiles { file -> file.extension == "xml" }.orEmpty()
            .flatMap { file ->
                val nodes = builder.parse(file).getElementsByTagName("string")
                List(nodes.length) { index ->
                    val node = nodes.item(index)
                    node.attributes.getNamedItem("name").nodeValue to node.textContent
                }
            }.toMap()
    }

    private fun placeholders(value: String): List<String> =
        Regex("""%\d+\$[a-zA-Z]""").findAll(value).map { it.value }.sorted().toList()
}
