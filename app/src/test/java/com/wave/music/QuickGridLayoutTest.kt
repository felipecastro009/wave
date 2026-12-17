package com.wave.music

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickGridLayoutTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(id: String) = Track(id, "Faixa longa $id", record, 200)

    @Test fun noHistoryHidesTheModuleAndLeavesItsNumberingSlotToTheNextVisibleModule() {
        val empty = quickGridPlan(emptyList())
        assertFalse(empty.visible)
        assertNull(empty.hero)
        assertTrue(empty.rows.isEmpty())
        assertEquals(0.dp, quickGridContentHeight(0.dp, emptyList()))
    }

    @Test fun oneTwoAndFiveTracksProduceOnlyExistingRows() {
        val one = quickGridPlan(listOf(track("a")))
        assertTrue(one.visible); assertTrue(one.rows.isEmpty())
        // The first track is the hero and is never repeated in the compact rows.
        assertEquals("a", one.hero?.id)

        val two = quickGridPlan(listOf(track("a"), track("b")))
        assertEquals(listOf("b"), two.rows.map { it.id })
        assertEquals(167.dp, quickGridContentHeight(QuickGridHeroMinHeight, listOf(QuickGridRowMinHeight)))

        val five = quickGridPlan(listOf("a", "b", "c", "d", "e").map(::track))
        assertEquals(listOf("b", "c", "d", "e"), five.rows.map { it.id })
        assertEquals(341.dp, quickGridContentHeight(QuickGridHeroMinHeight, List(4) { QuickGridRowMinHeight }))
    }

    @Test fun moreThanFiveTracksAreStillCappedAndContentGrowsForLongOrLargeRows() {
        val six = quickGridPlan(listOf("a", "b", "c", "d", "e", "f").map(::track))
        assertEquals(4, six.rows.size)
        assertEquals(setOf("a", "b", "c", "d", "e"), (listOf(six.hero?.id) + six.rows.map { it.id }).filterNotNull().toSet())

        val tallRows = listOf(76.dp, 92.dp, 76.dp, 108.dp)
        assertEquals(100.dp + 9.dp + 352.dp, quickGridContentHeight(100.dp, tallRows))
        assertTrue(quickGridContentHeight(100.dp, tallRows) > 341.dp)
    }

    @Test fun artworkEdgesAndMenuCentersAlignAcrossCountsWidthsFontsAndDirections() {
        val widths = listOf(320.dp, 360.dp, 411.dp)
        val fontScales = listOf(1.0f, 1.5f)
        val counts = listOf(1, 2, 5)
        val directions = listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)
        widths.forEach { width ->
            val compact = width.value <= 360f
            counts.forEach { count ->
                val plan = quickGridPlan((0 until count).map { track("t$it") })
                fontScales.forEach { _ ->
                    directions.forEach { direction ->
                        val hero = quickGridHorizontalGeometry(true, compact, width, direction)
                        val rows = plan.rows.map { quickGridHorizontalGeometry(false, compact, width, direction) }
                        val geometries = listOf(hero) + rows
                        val expectedArtSize = if (compact) QuickGridCompactHeroArtSize else QuickGridHeroArtSize
                        val expectedHeroLeft = if (direction == LayoutDirection.Rtl) width - 24.dp - expectedArtSize else 24.dp
                        val expectedRowLeft = if (direction == LayoutDirection.Rtl) width - 24.dp - QuickGridRowArtSize else 24.dp
                        val expectedMenuCenter = if (direction == LayoutDirection.Rtl) 36.dp else width - 36.dp
                        assertTrue(
                            "hero left width=$width count=$count dir=$direction",
                            abs((hero.artworkLeft - expectedHeroLeft).value) <= 1f
                        )
                        rows.forEach { row ->
                            assertTrue(
                                "row left width=$width count=$count dir=$direction",
                                abs((row.artworkLeft - expectedRowLeft).value) <= 1f
                            )
                        }
                        geometries.forEach { geometry ->
                            assertTrue(
                                "menu center width=$width count=$count dir=$direction",
                                abs((geometry.menuCenterX - expectedMenuCenter).value) <= 1f
                            )
                        }
                        // All menu centers converge even when the hero and compact rows have different art widths.
                        assertTrue(geometries.map { it.menuCenterX.value }.distinct().size == 1)
                    }
                }
            }
        }
    }

    @Test fun approvedEditorialMeasuresAreTheSingleSourceForTheModule() {
        assertEquals(13.dp, QuickGridTitleToHeroGap)
        assertEquals(8.dp, QuickGridTitleRowBottomPadding)
        assertEquals(5.dp, QuickGridTitleSpacer)
        assertEquals(9.dp, QuickGridHeroToRowsGap)
        assertEquals(100.dp, QuickGridHeroMinHeight)
        assertEquals(58.dp, QuickGridRowMinHeight)
        assertEquals(5.dp, QuickGridRowVerticalPadding)
        assertEquals(5, QuickGridMaxTracks)
        assertEquals(13.dp, QuickGridBackgroundStartInset)
        assertEquals(12.dp, QuickGridBackgroundEndInset)
        assertEquals(11.dp, QuickGridHeroContentStartInset)
        assertEquals(0.dp, QuickGridHeroContentEndInset)
        assertEquals(11.dp, QuickGridHeroVerticalPadding)
        assertEquals(24.dp, QuickGridRowStartInset)
        assertEquals(12.dp, QuickGridRowEndInset)
        assertEquals(48.dp, QuickGridMenuTarget)
        assertEquals(78.dp, QuickGridHeroArtSize)
        assertEquals(62.dp, QuickGridCompactHeroArtSize)
        assertEquals(46.dp, QuickGridRowArtSize)
    }

    @Test fun moduleIsOneLazyColumnItemWithStableTrackKeysAndNoFixedHeight() {
        val browse = File("src/main/java/com/wave/music/Browse.kt").readText()
        assertTrue(browse.contains("item(\"quick-grid-module\""))
        assertTrue(browse.contains("key(hero.id)"))
        assertTrue(browse.contains("key(track.id)"))
        assertTrue(browse.contains("QuickGridTitleSpacer"))
        assertTrue(browse.contains("QuickGridHeroToRowsGap"))
        assertFalse("title must not be a separate LazyColumn item", browse.contains("item(\"quick-grid-title\""))
        assertFalse("the old separate gap item must be gone", browse.contains("item(\"quick-grid-gap\""))
        val heroStart = browse.indexOf("private fun QuickGridHero(")
        val rowStart = browse.indexOf("private fun QuickGridRow(")
        val helperStart = browse.indexOf("private fun quickArtistSubtitle(")
        val hero = browse.substring(heroStart, rowStart)
        val row = browse.substring(rowStart, helperStart)
        assertTrue(hero.contains("heightIn(min = QuickGridHeroMinHeight)"))
        assertTrue(row.contains("heightIn(min = QuickGridRowMinHeight)"))
        assertTrue(hero.contains("titleLinesForFontScale(fontScale, baseLines = 2)"))
        assertTrue(row.contains("titleLinesForFontScale(fontScale)"))
        assertTrue(hero.contains("QuickGridBackgroundStartInset"))
        assertTrue(hero.contains("QuickGridBackgroundEndInset"))
        assertTrue(hero.contains("QuickGridHeroContentStartInset"))
        assertTrue(hero.contains("QuickGridHeroContentEndInset"))
        assertTrue(hero.contains("QuickGridHeroVerticalPadding"))
        assertTrue(hero.contains("QuickGridHeroArtSize"))
        assertTrue(row.contains("QuickGridRowStartInset"))
        assertTrue(row.contains("QuickGridRowEndInset"))
        assertTrue(row.contains("QuickGridRowArtSize"))
        assertTrue(hero.contains("TextOverflow.Ellipsis"))
        assertTrue(row.contains("TextOverflow.Ellipsis"))
        assertFalse(hero.contains(".height(100.dp)"))
        assertFalse(row.contains(".height(58.dp)"))
    }
}
