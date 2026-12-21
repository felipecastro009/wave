package com.wave.music

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniBubbleRtlTest {
    private val widths = listOf(320f, 327f, 328f, 360f, 390f, 411f, 480f)
    private val fontScales = listOf(0.9f, 1.0f, 1.3f, 1.5f, 2.0f)
    private val horizontalPadding = 32f
    private val bubble = 56f
    private val gap = 8f
    private val navigationWidth = 232f
    private val miniHeight = FloatingTokens.miniInitialHeight.value
    private val navigationHeight = 56f
    private val miniRadius = 20f
    private val miniCover = 48f
    private val miniCoverInset = 10f
    private val slotGap = 8f

    private fun available(widthDp: Float) = widthDp - horizontalPadding
    private fun beside(widthDp: Float, fontScale: Float) =
        miniBubblePlacement(widthDp.dp, fontScale) == MiniBubblePlacement.BesideNavigation

    private fun geometry(widthDp: Float, fontScale: Float, direction: LayoutDirection): MiniBubbleGeometry {
        val width = available(widthDp)
        return miniBubbleGeometry(
            availableWidth = width,
            navigationWidth = navigationWidth,
            bubbleSize = bubble,
            bubbleGap = gap,
            beside = beside(widthDp, fontScale),
            layoutDirection = direction
        )
    }

    private fun frame(
        widthDp: Float,
        fontScale: Float,
        direction: LayoutDirection,
        progress: Float
    ): Pair<MiniBubbleGeometry, MiniMorphFrame> {
        val width = available(widthDp)
        val geo = geometry(widthDp, fontScale, direction)
        val miniWidth = minOf(width, 440f)
        val morph = miniMorphFrame(
            progress = progress,
            availableWidth = width,
            miniWidth = miniWidth,
            miniHeight = miniHeight,
            bubble = bubble,
            gap = slotGap,
            bubbleGap = gap,
            beside = beside(widthDp, fontScale),
            navigationHeight = navigationHeight,
            miniRadius = miniRadius,
            miniCover = miniCover,
            miniCoverInset = miniCoverInset,
            bubbleCoverInset = 0f,
            miniCoverRadius = 12f,
            collapsedRightEdge = geo.bubbleRight,
            layoutDirection = direction
        )
        return geo to morph
    }

    @Test fun everyWidthFontScaleAndDirectionKeepsTheModuleWithinItsSlot() {
        val progresses = listOf(0f, .25f, .5f, .75f, 1f)
        widths.forEach { width ->
            fontScales.forEach { font ->
                progresses.forEach { progress ->
                    LayoutDirection.entries.filter { it == LayoutDirection.Ltr || it == LayoutDirection.Rtl }.forEach { direction ->
                        val available = available(width)
                        val (geo, morph) = frame(width, font, direction, progress)
                        assertTrue("${width}dp $font ${direction} p=$progress x=${morph.x}", morph.x >= -1e-3f)
                        assertTrue(morph.x + morph.width <= available + 1e-3f)
                        assertTrue(morph.y >= -1e-3f)
                        if (!beside(width, font)) {
                            assertTrue(morph.y + morph.height <= morph.slotHeight + 1e-3f)
                        }
                        assertTrue(geo.bubbleLeft >= -1e-3f)
                        assertTrue(geo.bubbleRight <= available + 1e-3f)
                        assertTrue(geo.navigationLeft >= -1e-3f)
                        assertTrue(geo.navigationRight <= available + 1e-3f)
                    }
                }
            }
        }
    }

    @Test fun everyWidthFontScaleAndProgressIsAnExactLtrRtlMirror() {
        widths.forEach { width ->
            fontScales.forEach { font ->
                val available = available(width)
                for (step in 0..20) {
                    val progress = step / 20f
                    val (_, ltr) = frame(width, font, LayoutDirection.Ltr, progress)
                    val (_, rtl) = frame(width, font, LayoutDirection.Rtl, progress)
                    val label = "width=$width font=$font p=$progress"
                    assertEquals(label, ltr.width, rtl.width, 1e-3f)
                    assertEquals(label, ltr.height, rtl.height, 1e-3f)
                    assertEquals(label, ltr.y, rtl.y, 1e-3f)
                    assertEquals(label, available - ltr.x - ltr.width, rtl.x, 1e-3f)
                    assertEquals(label, ltr.coverY, rtl.coverY, 1e-3f)
                    assertEquals(label, ltr.coverScale, rtl.coverScale, 1e-3f)
                    assertEquals(label, ltr.coverRadius, rtl.coverRadius, 1e-3f)
                    assertEquals(label, ltr.ringAlpha, rtl.ringAlpha, 1e-3f)
                    assertEquals(label, ltr.cookie, rtl.cookie, 1e-3f)
                    assertTrue(ltr.coverScale > 0f)
                    val coverSize = ltr.coverScale * miniCover
                    assertEquals(
                        label,
                        available - (ltr.x + ltr.coverX + coverSize),
                        rtl.x + rtl.coverX,
                        1e-3f
                    )
                }
            }
        }
    }

    @Test fun finalBubbleSitsBesideTheBarWithThePreservedGapAndCentralPair() {
        var besideCases = 0
        widths.forEach { width ->
            fontScales.forEach { font ->
                if (!beside(width, font)) return@forEach
                besideCases++
                val available = available(width)
                LayoutDirection.entries.filter { it == LayoutDirection.Ltr || it == LayoutDirection.Rtl }.forEach { direction ->
                    val (geo, morph) = frame(width, font, direction, 1f)
                    val label = "width=$width font=$font dir=$direction"
                    assertEquals(label, available / 2f, geo.pairLeft + geo.pairWidth / 2f, 1e-3f)
                    if (direction == LayoutDirection.Ltr) {
                        assertEquals(label, gap, geo.bubbleLeft - geo.navigationRight, 1e-3f)
                    } else {
                        assertEquals(label, gap, geo.navigationLeft - geo.bubbleRight, 1e-3f)
                    }
                    assertTrue("$label bubble overlaps bar", geo.bubbleRight <= geo.navigationLeft || geo.navigationRight <= geo.bubbleLeft)
                    assertEquals(label, geo.bubbleLeft, morph.x, 1e-3f)
                    assertEquals(label, geo.bubbleRight, morph.x + morph.width, 1e-3f)
                    assertEquals(label, 0f, morph.coverX, 1e-3f)
                    assertEquals(label, 0f, morph.coverY, 1e-3f)
                    assertEquals(label, bubble / miniCover, morph.coverScale, 1e-4f)
                    assertEquals(label, 1f, morph.ringAlpha, 1e-4f)
                    assertEquals(label, 1f, morph.cookie, 1e-4f)
                    assertEquals(label, bubble, morph.width, 1e-3f)
                    assertEquals(label, bubble, morph.height, 1e-3f)

                    // The footer row centers the bar in the space left after its reserved bubble slot.
                    val spacer = bubble + gap
                    val boxWidth = available - spacer
                    val expectedNavLeft = if (direction == LayoutDirection.Ltr) {
                        (boxWidth - navigationWidth) / 2f
                    } else {
                        spacer + (boxWidth - navigationWidth) / 2f
                    }
                    assertEquals(label, expectedNavLeft, geo.navigationLeft, 1e-3f)
                    val shift = miniNavigationShift(1f, bubble, gap, beside = true, layoutDirection = direction)
                    assertEquals(label, expectedNavLeft, (available - navigationWidth) / 2f + shift, 1e-3f)
                }
            }
        }
        assertTrue("expected beside cases across the matrix", besideCases > 0)
    }

    @Test fun aboveNavigationKeepsTheBubbleInItsOwnMirroredSlot() {
        val cases = listOf(
            320f to 1.0f,
            360f to 1.3f,
            360f to 1.5f,
            411f to 1.5f,
            480f to 2.0f
        )
        cases.forEach { (width, font) ->
            val available = available(width)
            val placement = miniBubblePlacement(width.dp, font)
            if (width == 360f && font == 1.3f) {
                assertEquals(MiniBubblePlacement.BesideNavigation, placement)
                return@forEach
            }
            assertEquals("${width}dp $font", MiniBubblePlacement.AboveNavigation, placement)
            val ltrGeo = geometry(width, font, LayoutDirection.Ltr)
            val rtlGeo = geometry(width, font, LayoutDirection.Rtl)
            assertEquals(available, ltrGeo.bubbleRight, 1e-3f)
            assertEquals(0f, rtlGeo.bubbleLeft, 1e-3f)
            val (_, ltr) = frame(width, font, LayoutDirection.Ltr, 1f)
            val (_, rtl) = frame(width, font, LayoutDirection.Rtl, 1f)
            assertEquals(available - bubble, ltr.x, 1e-3f)
            assertEquals(0f, rtl.x, 1e-3f)
            assertEquals(ltr.y, rtl.y, 1e-3f)
            assertEquals(ltr.x + ltr.width, rtl.x + rtl.width + (available - bubble), 1e-3f)
            assertEquals(0f, miniNavigationShift(1f, bubble, gap, beside = false, LayoutDirection.Ltr), 0f)
            assertEquals(0f, miniNavigationShift(1f, bubble, gap, beside = false, LayoutDirection.Rtl), 0f)
        }
    }

    @Test fun morphUsesTheSharedGeometryAndMeasuredNavigationWidth() {
        val morph = File("src/main/java/com/wave/music/MiniMorph.kt").readText()
        assertTrue(morph.contains("miniBubbleGeometry("))
        assertTrue(morph.contains("collapsedRightEdge = geometry.bubbleRight, layoutDirection = direction"))
        assertTrue(morph.contains("val direction = LocalLayoutDirection.current"))
        val main = File("src/main/java/com/wave/music/MainActivity.kt").readText()
        assertTrue(main.contains("val navigationWidthPx = remember { mutableIntStateOf(0) }"))
        assertTrue(main.contains("onSizeChanged { navigationWidthPx.intValue = it.width }"))
        assertTrue(main.contains("navigationWidthPx = navWidthPx"))
        assertTrue(main.contains("navigationWidthPx.intValue.takeIf { it > 0 }"))
        assertTrue(main.contains("miniNavigationShift("))
        assertTrue(main.contains("Beside navigation keeps the slot constant"))
        assertFalse(main.contains("val width = (miniShrinkProgress(miniProgress.value) * (MiniBubbleSize + MiniBubbleGap).toPx()).roundToInt()"))
    }
}
