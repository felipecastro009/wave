package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesTest {
    @Test
    fun headingsAndBulletsBecomePlainText() {
        val raw = """
            ### What's new
            - **New launcher icon:** Updated adaptive and monochrome icons.
            - Qobuz prioritized above YouTube Music by default
        """.trimIndent()

        val lines = ReleaseNotes.parse(raw, dropHeadings = setOf("What's new"))

        assertEquals(2, lines.size)
        assertEquals("New launcher icon: Updated adaptive and monochrome icons.", lines[0].text)
        assertTrue(lines[0].bullet)
        assertEquals(listOf(true, false), lines[0].segments.map { it.bold })
        assertEquals("Qobuz prioritized above YouTube Music by default", lines[1].text)
        assertTrue(lines[1].bullet)
        assertTrue(lines.none { it.text.contains("**") || it.text.startsWith("#") || it.text.startsWith("- ") })
    }

    @Test
    fun headingIsKeptWhenItIsNotTheSheetLabel() {
        val lines = ReleaseNotes.parse("## Fixes\nFixed playback.")
        assertEquals(listOf("Fixes", "Fixed playback."), lines.map { it.text })
        assertTrue(lines[0].heading)
        assertTrue(lines[0].segments.all { it.bold })
    }

    @Test
    fun linksCodeAndHtmlAreReducedToText() {
        val raw = "Full notes in the [release page](https://github.com/felipecastro009/wave/releases) " +
            "and `<cache-path>` entries plus <b>bold html</b>."
        val text = ReleaseNotes.parse(raw).single().text
        assertEquals(
            "Full notes in the release page and <cache-path> entries plus bold html.",
            text
        )
    }

    @Test
    fun orderedListAndBlockquoteAreHandled() {
        val lines = ReleaseNotes.parse("> quoted line\n\n1. First step\n2. Second step")
        assertEquals(listOf("quoted line", "First step", "Second step"), lines.map { it.text })
        assertTrue(lines[1].bullet)
    }

    @Test
    fun fencedCodeBlocksRulesAndCommentsAreDropped() {
        val raw = """
            Intro line.
            ---
            ```
            adb shell pm install x
            ```
            <!-- internal note -->
            Closing line.
        """.trimIndent()

        assertEquals(listOf("Intro line.", "Closing line."), ReleaseNotes.parse(raw).map { it.text })
    }

    @Test
    fun stopsAtTheLineLimit() {
        val raw = (1..8).joinToString("\n") { "- item $it" }
        val lines = ReleaseNotes.parse(raw, maxLines = 3)
        assertEquals(listOf("item 1", "item 2", "item 3"), lines.map { it.text })
    }

    @Test
    fun blankAndPunctuationOnlyBodiesProduceNothing() {
        assertTrue(ReleaseNotes.parse("").isEmpty())
        assertTrue(ReleaseNotes.parse("   \n\n---\n").isEmpty())
        assertTrue(ReleaseNotes.parse("body", maxLines = 0).isEmpty())
    }
}
