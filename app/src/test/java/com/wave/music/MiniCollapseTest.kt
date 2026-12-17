package com.wave.music

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniCollapseTest {
    private val collapse = 24f
    private val expand = 12f

    private fun run(vararg deltas: Float): MiniScrollState =
        deltas.fold(MiniScrollState()) { s, d -> miniScrollStep(s, d, collapse, expand) }

    @Test fun smallScrollDownKeepsTheMiniPlayerOpen() {
        assertFalse(run(10f, 10f).collapsed)
    }

    @Test fun scrollingDownPastTheLimitCollapsesOnce() {
        val state = run(10f, 10f, 10f)
        assertTrue(state.collapsed)
        assertEquals(0f, state.accumulated, 0f)
        assertTrue(run(30f, 30f, 30f).collapsed)
    }

    @Test fun reversingByTheExpandLimitReopens() {
        assertFalse(run(40f, -6f, -6f).collapsed)
        assertTrue(run(40f, -6f).collapsed)
        assertFalse(run(40f, -13f).collapsed)
    }

    @Test fun directionChangeRestartsTheAccumulatedDistance() {
        // 20 down, 5 up, 20 down never reaches 24 in a single direction.
        assertFalse(run(20f, -5f, 20f).collapsed)
        // Jitter while collapsed does not reopen: 8 up then 20 down then 8 up.
        val collapsed = run(40f)
        val jitter = listOf(-8f, 20f, -8f).fold(collapsed) { s, d -> miniScrollStep(s, d, collapse, expand) }
        assertTrue(jitter.collapsed)
    }

    @Test fun zeroDeltaChangesNothing() {
        val state = MiniScrollState(false, 7f)
        assertEquals(state, miniScrollStep(state, 0f, collapse, expand))
    }

    @Test fun bubbleSitsBesideTheBarOnlyWhenItFits() {
        assertEquals(MiniBubblePlacement.BesideNavigation, miniBubblePlacement(411.dp, 1f))
        assertEquals(MiniBubblePlacement.BesideNavigation, miniBubblePlacement(360.dp, 1f))
        assertEquals(MiniBubblePlacement.AboveNavigation, miniBubblePlacement(320.dp, 1f))
        assertEquals(MiniBubblePlacement.AboveNavigation, miniBubblePlacement(411.dp, 1.5f))
    }
}

class MiniMorphTest {
    // Pill 328 x 92, bubble 56, gap 8, navigation row 48 tall (dp-like units).
    private val full = 328f
    private fun frame(p: Float, beside: Boolean = true) =
        miniMorphFrame(p, full, full, 92f, 56f, 8f, 8f, beside, 48f, 20f)

    /** Collapse clock: p for [ms] after the collapse started (linear tween of 360 ms). */
    private fun collapse(ms: Float) = frame(ms / MiniMorphDurationMs)

    /** Reopening clock: p for [ms] after the reopening started from the bubble. */
    private fun reopen(ms: Float) = frame(miniReopenProgress(ms))

    private fun widthFraction(f: MiniMorphFrame) = f.width / full
    private fun descent(f: MiniMorphFrame) = (f.y + f.height / 2f - 46f) / (92f + 8f + 24f - 46f)

    @Test fun startIsTheFullPillAboveTheBar() {
        val f = frame(0f)
        assertEquals(328f, f.width, 0f); assertEquals(92f, f.height, 0f)
        assertEquals(0f, f.x, 0f); assertEquals(0f, f.y, 0f); assertEquals(100f, f.slotHeight, 0f)
        assertEquals(1f, f.miniAlpha, 0f); assertEquals(0f, f.bubbleAlpha, 0f); assertEquals(0f, f.ringAlpha, 0f)
        assertEquals(0f, f.cookie, 0f); assertEquals(0f, f.labelHidden, 0f); assertEquals(0f, f.navigationSpacer, 0f)
        assertEquals(10f, f.coverX, 0f); assertEquals(10f, f.coverY, 0f); assertEquals(1f, f.coverScale, 0f)
    }

    @Test fun endIsTheCookieBubbleCenteredOnTheBar() {
        val f = frame(1f)
        assertEquals(56f, f.width, 0f); assertEquals(56f, f.height, 0f); assertEquals(272f, f.x, 0f)
        assertEquals(46f + (92f + 8f + 24f - 46f), f.y + f.height / 2f, 1e-3f)
        assertEquals(0f, f.coverX, 0f); assertEquals(0f, f.coverY, 0f)
        assertEquals(56f / 48f, f.coverScale, 1e-6f)
        assertEquals(0f, f.miniAlpha, 0f); assertEquals(1f, f.bubbleAlpha, 0f)
        assertEquals(1f, f.ringAlpha, 0f); assertEquals(1f, f.cookie, 0f); assertEquals(1f, f.labelHidden, 0f)
        assertEquals(64f, f.navigationSpacer, 0f)
    }

    // Cider collapse: pill width as a fraction of the full width at 0, 40, 80, 120 ms; circle at 160 ms.
    @Test fun pillWidthFollowsTheMeasuredKeyframes() {
        assertEquals(1.00f, widthFraction(collapse(0f)), .03f)
        assertEquals(.55f, widthFraction(collapse(40f)), .03f)
        assertEquals(.40f, widthFraction(collapse(80f)), .03f)
        assertEquals(.28f, widthFraction(collapse(120f)), .03f)
        assertEquals(56f, collapse(160f).width, 1e-3f)
        assertEquals(56f, collapse(160f).height, 1e-3f)
    }

    @Test fun theRightEdgeStaysOnTheEndMarginAndWidthNeverGrowsWhileCollapsing() {
        var previous = Float.MAX_VALUE
        for (ms in 0..360 step 10) {
            val f = collapse(ms.toFloat())
            assertEquals(328f, f.x + f.width, 1e-3f)
            assertTrue(f.width <= previous + 1e-3f); previous = f.width
        }
    }

    // Cider collapse: the line of the mini holds until 160 ms, then the circle descends 16, 45, 75, 94 and 100%.
    @Test fun descentFollowsTheMeasuredKeyframes() {
        for (ms in listOf(0f, 80f, 160f)) assertEquals(0f, descent(collapse(ms)), .005f)
        assertEquals(.16f, descent(collapse(200f)), .03f)
        assertEquals(.45f, descent(collapse(240f)), .03f)
        assertEquals(.75f, descent(collapse(280f)), .03f)
        assertEquals(.94f, descent(collapse(320f)), .03f)
        assertEquals(1f, descent(collapse(360f)), .03f)
        var previous = 0f
        for (ms in 160..360 step 10) { val d = descent(collapse(ms.toFloat())); assertTrue(d >= previous - 1e-4f); previous = d }
    }

    @Test fun contentAndLabelAreGoneEarlyAndTheCoverSlidesBetween80And120() {
        assertEquals(1f, collapse(40f).labelHidden, 0f)
        assertEquals(0f, collapse(80f).miniAlpha, 0f)
        assertEquals(.5f, collapse(40f).miniAlpha, 1e-6f)
        assertEquals(10f, collapse(80f).coverX, 1e-3f)
        // At 120 ms the cover sits at the right end of the shrinking track.
        val at120 = collapse(120f)
        assertEquals(at120.width, at120.coverX + 48f * at120.coverScale, 1e-3f)
        assertTrue(collapse(100f).coverX in 10f..at120.coverX)
    }

    @Test fun theCookieAndItsOutlineProgressAppearOnlyBetween300And360() {
        assertEquals(0f, collapse(300f).cookie, 0f); assertEquals(0f, collapse(300f).ringAlpha, 0f)
        assertEquals(1f, collapse(360f).cookie, 0f); assertEquals(1f, collapse(360f).ringAlpha, 0f)
        assertEquals(0f, collapse(200f).cookie, 0f)
    }

    // Cider reopening: the bubble rises from the bar in 150 ms, then the pill grows from the right
    // (about 60% wide with truncated text at 250 ms, full at 350 ms).
    @Test fun reopeningRisesFirstThenGrowsFromTheRight() {
        assertEquals(1f, miniReopenProgress(0f) * 360f / 360f, 1e-6f)
        assertEquals(0f, descent(reopen(150f)), .03f)
        assertEquals(56f, reopen(150f).width, 8f)
        assertEquals(.60f, widthFraction(reopen(250f)), .03f)
        assertEquals(1f, widthFraction(reopen(350f)), .03f)
        for (ms in 0..350 step 10) assertEquals(328f, reopen(ms.toFloat()).x + reopen(ms.toFloat()).width, 1e-3f)
    }

    @Test fun reopeningNeverMovesBackwardsAndEndsSettled() {
        var previous = 2f
        for (ms in 0..350 step 5) {
            val p = miniReopenProgress(ms.toFloat()); assertTrue(p <= previous + 1e-6f); previous = p
        }
        assertEquals(0f, miniReopenProgress(350f), 1e-6f)
        assertEquals(0f, MiniReopenEasing.transform(0f), 1e-6f)
        assertEquals(1f, MiniReopenEasing.transform(1f), 1e-6f)
        assertEquals(frame(0f), reopen(350f))
    }

    @Test fun totalDurationsAreTheMeasuredOnes() {
        assertEquals(360, MiniMorphDurationMs)
        assertEquals(350, MiniReopenDurationMs)
    }

    @Test fun overshootIsClamped() {
        assertEquals(frame(1f), frame(1.08f)); assertEquals(frame(0f), frame(-0.05f))
    }

    @Test fun besideLayoutHeightCanStayStableWhileTheBubbleDescends() {
        for (p in 0..20) {
            val f = frame(p / 20f)
            val stable = maxOf(f.slotHeight, 92f + 8f + 48f / 2f + 56f / 2f)
            assertTrue(f.y + f.height <= stable + 1e-3f)
        }
        for (p in 0..20) {
            val f = frame(p / 20f, beside = false)
            val stable = 92f + 8f
            assertTrue(f.y + f.height <= stable + 1e-3f)
        }
    }

    @Test fun theLineAboveKeepsTheBubbleInsideItsSlot() {
        val end = frame(1f, beside = false)
        assertEquals(0f, end.y, 0f); assertEquals(64f, end.slotHeight, 0f); assertEquals(0f, end.navigationSpacer, 0f)
        for (i in 0..20) { val f = frame(i / 20f, beside = false); assertTrue(f.y + f.height <= f.slotHeight) }
    }

    @Test fun expandedPillSitsExactlyAboveTheBar() {
        for (beside in listOf(true, false)) {
            val f = frame(0f, beside)
            assertEquals(f.slotHeight, f.y + f.height + 8f, 0f)
        }
    }

    @Test fun theOutlineProgressStartsAtTheTopmostSampleNearTheCenter() {
        val xs = floatArrayOf(10f, 20f, 30f, 40f, 50f)
        val ys = floatArrayOf(5f, 0f, 0f, 3f, 8f)
        assertEquals(2, cookieTopIndex(xs, ys, 28f))
        assertEquals(1, cookieTopIndex(xs, ys, 21f))
    }

    @Test fun clockwiseProgressStartsAtTheTopAndWrapsPastTheEnd() {
        assertTrue(cookieProgressRanges(100f, 30f, 0f, true).isEmpty())
        assertEquals(listOf(30f to 55f), cookieProgressRanges(100f, 30f, .25f, true))
        assertEquals(listOf(30f to 100f, 0f to 30f), cookieProgressRanges(100f, 30f, 1f, true))
        assertEquals(listOf(30f to 100f, 0f to 5f), cookieProgressRanges(100f, 30f, .75f, true))
    }

    @Test fun counterclockwiseWindingStillCoversTheSameFractionFromTheTop() {
        assertEquals(listOf(5f to 30f), cookieProgressRanges(100f, 30f, .25f, false))
        assertEquals(listOf(0f to 30f, 70f to 100f), cookieProgressRanges(100f, 30f, .6f, false))
        val total = cookieProgressRanges(100f, 30f, .6f, false).sumOf { (a, b) -> (b - a).toDouble() }
        assertEquals(60.0, total, 1e-6)
    }
}
