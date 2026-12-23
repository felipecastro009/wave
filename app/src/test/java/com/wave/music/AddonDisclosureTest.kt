package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Qobuz disclosure explains the community addon once and then lets the address be edited. It
 * used to render that explanation twice — the row kept its inline tip after the full-width panel
 * arrived, so opening the disclosure showed the same paragraph twice, the first copy squeezed into
 * the row's narrow text column.
 */
class AddonDisclosureTest {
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

    private fun occurrences(source: String, needle: String): Int =
        source.split(needle).size - 1

}
