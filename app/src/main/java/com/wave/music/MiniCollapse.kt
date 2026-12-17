package com.wave.music

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.sign

/** Direction accumulator for the mini player bubble. [accumulated] is positive while scrolling down the list. */
internal data class MiniScrollState(val collapsed: Boolean = false, val accumulated: Float = 0f)

/**
 * Hysteresis for collapsing the mini player into a bubble. Scrolling down by [collapseAfter] collapses it;
 * once collapsed, scrolling back up by [expandAfter] reopens it. A change of direction restarts the
 * accumulated distance, so small jitters never toggle the state. [scrollDelta] is positive for scrolling down.
 */
internal fun miniScrollStep(state: MiniScrollState, scrollDelta: Float, collapseAfter: Float, expandAfter: Float): MiniScrollState {
    if (scrollDelta == 0f) return state
    val sameDirection = state.accumulated == 0f || sign(state.accumulated) == sign(scrollDelta)
    val accumulated = if (sameDirection) state.accumulated + scrollDelta else scrollDelta
    return when {
        !state.collapsed && accumulated >= collapseAfter -> MiniScrollState(collapsed = true)
        state.collapsed && accumulated <= -expandAfter -> MiniScrollState(collapsed = false)
        else -> state.copy(accumulated = accumulated)
    }
}

internal val MiniBubbleSize = 56.dp
internal val MiniBubbleGap = 8.dp

internal enum class MiniBubblePlacement { BesideNavigation, AboveNavigation }

/**
 * The bubble sits beside the navigation bar only when the bar keeps a comfortable width. Narrow screens
 * and enlarged fonts (longer tab labels) put it on its own row above the bar, so it never overlaps it.
 */
internal fun miniBubblePlacement(
    totalWidth: Dp, fontScale: Float, horizontalPadding: Dp = 32.dp, comfortableNavigation: Dp = 232.dp
): MiniBubblePlacement {
    val navigationRoom = totalWidth - horizontalPadding - MiniBubbleSize - MiniBubbleGap
    return if (fontScale <= 1.3f && navigationRoom >= comfortableNavigation) MiniBubblePlacement.BesideNavigation
    else MiniBubblePlacement.AboveNavigation
}

/**
 * Geometry and alphas of the mini player <-> bubble morph at one progress value, all in pixels.
 * [x], [y], [width], [height] and [radius] describe the container; [coverX], [coverY], [coverScale] and
 * [coverRadius] place the traveling cover relative to the container's top-left corner (scale is relative to
 * the mini cover size, radius is in unscaled cover pixels). [miniAlpha] fades the mini content, [bubbleAlpha]
 * the bubble shell under it, [ringAlpha] the playback progress ring, [cookie] morphs the circle into the
 * scalloped final shape (0 = circle) and [labelHidden] collapses the active navigation label.
 */
internal data class MiniMorphFrame(
    val x: Float, val y: Float, val width: Float, val height: Float, val radius: Float,
    val miniAlpha: Float, val bubbleAlpha: Float, val slotHeight: Float, val navigationSpacer: Float,
    val coverX: Float, val coverY: Float, val coverScale: Float, val coverRadius: Float,
    val ringAlpha: Float, val cookie: Float, val labelHidden: Float
)

private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

private fun linearRange(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)

/** Total duration of the collapse (linear in p) and of the reopening, as measured on the Cider capture. */
internal const val MiniMorphDurationMs = 360
internal const val MiniReopenDurationMs = 350

/**
 * Monotone cubic (Fritsch-Carlson) interpolation through measured keyframes, so each parameter hits the measured
 * values exactly and never overshoots between them. Outside the keyframes the end values are held.
 */
internal fun keyframeValue(x: Float, xs: FloatArray, ys: FloatArray): Float {
    val last = xs.lastIndex
    if (x <= xs[0]) return ys[0]
    if (x >= xs[last]) return ys[last]
    var i = 0
    while (x > xs[i + 1]) i++
    val h = xs[i + 1] - xs[i]
    val t = (x - xs[i]) / h
    val t2 = t * t; val t3 = t2 * t
    val m0 = keyframeSlope(xs, ys, last, i)
    val m1 = keyframeSlope(xs, ys, last, i + 1)
    return (2f * t3 - 3f * t2 + 1f) * ys[i] + (t3 - 2f * t2 + t) * h * m0 +
        (-2f * t3 + 3f * t2) * ys[i + 1] + (t3 - t2) * h * m1
}

private fun keyframeSlope(xs: FloatArray, ys: FloatArray, last: Int, k: Int): Float {
    if (k == 0) return (ys[1] - ys[0]) / (xs[1] - xs[0])
    if (k == last) return (ys[last] - ys[last - 1]) / (xs[last] - xs[last - 1])
    val hPrev = xs[k] - xs[k - 1]
    val hNext = xs[k + 1] - xs[k]
    val dPrev = (ys[k] - ys[k - 1]) / hPrev
    val dNext = (ys[k + 1] - ys[k]) / hNext
    return if (dPrev * dNext <= 0f) 0f
    else 3f * (hPrev + hNext) / ((2f * hNext + hPrev) / dPrev + (hNext + 2f * hPrev) / dNext)
}

/** Constant keyframe curves precompute their slopes once; evaluation allocates nothing. */
private class MonotoneCurve(private val xs: FloatArray, private val ys: FloatArray) {
    private val slopes = FloatArray(xs.size) { index ->
        keyframeSlope(xs, ys, xs.lastIndex, index)
    }

    fun value(x: Float): Float {
        val last = xs.lastIndex
        if (x <= xs[0]) return ys[0]
        if (x >= xs[last]) return ys[last]
        var i = 0
        while (x > xs[i + 1]) i++
        val h = xs[i + 1] - xs[i]
        val t = (x - xs[i]) / h
        val t2 = t * t; val t3 = t2 * t
        return (2f * t3 - 3f * t2 + 1f) * ys[i] + (t3 - 2f * t2 + t) * h * slopes[i] +
            (-2f * t3 + 3f * t2) * ys[i + 1] + (t3 - t2) * h * slopes[i + 1]
    }
}

// Collapse keyframes in milliseconds since the start (p = t / 360), measured frame by frame on Cider.
// Shrink: width 1.00, .55, .40, .28 of the full pill at 0, 40, 80, 120 ms and a circle at 160 ms. The values are
// the normalized progress to the circle for a typical pill (about six times the bubble width).
private val ShrinkMs = floatArrayOf(0f, 40f, 80f, 120f, 160f)
private val ShrinkValue = floatArrayOf(0f, .54f, .72f, .87f, 1f)
// Descent from the mini line to the bar center: 0% until 160 ms, then 16, 45, 75, 94 and 100% at 360 ms.
private val DescentMs = floatArrayOf(160f, 200f, 240f, 280f, 320f, 360f)
private val DescentValue = floatArrayOf(0f, .16f, .45f, .75f, .94f, 1f)
// Reopening: milliseconds on the collapse clock at 0, 150, 250 and 350 ms of the reopening. The bubble rises first
// (150 ms), then the pill grows from the right (about 60% wide at 250 ms, full at 350 ms).
private val ReopenMs = floatArrayOf(0f, 150f, 250f, 350f)
private val ReopenClock = floatArrayOf(360f, 160f, 35f, 0f)

private val ShrinkCurve = MonotoneCurve(ShrinkMs, ShrinkValue)
private val DescentCurve = MonotoneCurve(DescentMs, DescentValue)
private val ReopenCurve = MonotoneCurve(ReopenMs, ReopenClock)

/** Progress p (collapse clock) reached [ms] after a reopening started from the bubble. */
internal fun miniReopenProgress(ms: Float): Float = ReopenCurve.value(ms) / MiniMorphDurationMs

/** Reopening easing for a tween of [MiniReopenDurationMs] from 1 to 0, so p follows [miniReopenProgress]. */
internal val MiniReopenEasing = androidx.compose.animation.core.Easing { x ->
    1f - miniReopenProgress(x * MiniReopenDurationMs)
}

/** End of the content fade; the mini content is not placed beyond it. */
internal const val MiniContentEnd = 80f / MiniMorphDurationMs

internal fun miniLabelHidden(progress: Float): Float = linearRange(progress * MiniMorphDurationMs, 0f, 40f)
internal fun miniContentFade(progress: Float) = linearRange(progress * MiniMorphDurationMs, 0f, 80f)
internal fun miniShrinkProgress(progress: Float): Float = ShrinkCurve.value(progress * MiniMorphDurationMs)
internal fun miniDescentProgress(progress: Float): Float = DescentCurve.value(progress * MiniMorphDurationMs)
internal fun miniCoverSlide(progress: Float) = linearRange(progress * MiniMorphDurationMs, 80f, 120f)
internal fun miniRingAlpha(progress: Float) = linearRange(progress * MiniMorphDurationMs, 300f, 360f)
internal fun miniCookieProgress(progress: Float) = linearRange(progress * MiniMorphDurationMs, 300f, 360f)

/** Corner radius from rounded rectangle to circle; never above half of the smaller side. */
internal fun miniMorphRadius(progress: Float, width: Float, height: Float, miniRadius: Float, bubble: Float): Float =
    minOf(mix(miniRadius, bubble / 2f, miniShrinkProgress(progress.coerceIn(0f, 1f))), width / 2f, height / 2f)

/**
 * Vertical room the mini player area takes in the footer. Beside the navigation bar it stays constant, so the
 * circle can glide down into the bar row without the footer moving under it; above the bar it shrinks to the
 * bubble row.
 */
internal fun miniSlotHeight(progress: Float, miniHeight: Float, gap: Float, bubble: Float, beside: Boolean): Float =
    if (beside) miniHeight + gap
    else mix(miniHeight + gap, bubble + gap, miniShrinkProgress(progress.coerceIn(0f, 1f)))

/**
 * Translation of the navigation capsule while the bubble reserves its pair space. The layout keeps
 * the capsule's width constraints stable; the same shift a centered Row would get from the growing
 * spacer is applied to the layer instead, so the navigation is not remeasured every frame.
 */
internal fun miniNavigationShift(
    progress: Float,
    bubble: Float,
    bubbleGap: Float,
    beside: Boolean,
    layoutDirection: LayoutDirection
): Float {
    if (!beside) return 0f
    val reserved = miniShrinkProgress(progress.coerceIn(0f, 1f)) * (bubble + bubbleGap)
    return if (layoutDirection == LayoutDirection.Rtl) reserved / 2f else -reserved / 2f
}

/** Final collapsed geometry of the navigation bar and bubble, in the padded footer's pixels. */
internal data class MiniBubbleGeometry(
    val availableWidth: Float,
    val navigationWidth: Float,
    val bubbleSize: Float,
    val bubbleGap: Float,
    val beside: Boolean,
    val layoutDirection: LayoutDirection,
    val navigationLeft: Float,
    val navigationRight: Float,
    val bubbleLeft: Float,
    val bubbleRight: Float
) {
    val pairLeft: Float get() = minOf(navigationLeft, bubbleLeft)
    val pairRight: Float get() = maxOf(navigationRight, bubbleRight)
    val pairWidth: Float get() = pairRight - pairLeft
}

/**
 * One reference for both bars: the navigation and bubble form a centered pair in logical order.
 * LTR reserves the bubble on the right; RTL mirrors that pair to the left. Above the bar, the bubble
 * mirrors to the trailing edge on its own row. The returned [MiniBubbleGeometry.bubbleRight] is the
 * physical right edge consumed by the morph layout.
 */
internal fun miniBubbleGeometry(
    availableWidth: Float,
    navigationWidth: Float,
    bubbleSize: Float,
    bubbleGap: Float,
    beside: Boolean,
    layoutDirection: LayoutDirection
): MiniBubbleGeometry {
    if (!beside || navigationWidth <= 0f) {
        val navLeft = ((availableWidth - navigationWidth) / 2f).coerceAtLeast(0f)
        val navRight = (navLeft + navigationWidth).coerceAtMost(availableWidth)
        val bubbleLeft = if (layoutDirection == LayoutDirection.Rtl) 0f
        else (availableWidth - bubbleSize).coerceAtLeast(0f)
        return MiniBubbleGeometry(
            availableWidth, navigationWidth, bubbleSize, bubbleGap, beside, layoutDirection,
            navLeft, navRight, bubbleLeft, (bubbleLeft + bubbleSize).coerceAtMost(availableWidth)
        )
    }
    val pairWidth = navigationWidth + bubbleGap + bubbleSize
    val pairLeft = ((availableWidth - pairWidth) / 2f).coerceAtLeast(0f)
    val bubbleLeft: Float
    val navigationLeft: Float
    if (layoutDirection == LayoutDirection.Rtl) {
        bubbleLeft = pairLeft
        navigationLeft = bubbleLeft + bubbleSize + bubbleGap
    } else {
        navigationLeft = pairLeft
        bubbleLeft = navigationLeft + navigationWidth + bubbleGap
    }
    return MiniBubbleGeometry(
        availableWidth, navigationWidth, bubbleSize, bubbleGap, beside, layoutDirection,
        navigationLeft, navigationLeft + navigationWidth,
        bubbleLeft, (bubbleLeft + bubbleSize).coerceAtMost(availableWidth)
    )
}

/**
 * Interpolates the whole morph from one progress value (0 = full mini player, 1 = bubble). The container's
 * right edge slides to the end margin while its left edge follows the shrink, so the pill closes from the
 * left. The vertical center stays put until the descent, then the circle lands centered on the navigation row
 * (below the slot, at [navigationHeight] / 2). The reverse direction replays the same curves backwards. The
 * cover is one continuous element (translation plus scale), never cropped or swapped. Progress is clamped, so
 * spring overshoot never yields negative sizes.
 */
internal fun miniMorphFrame(
    progress: Float, availableWidth: Float, miniWidth: Float, miniHeight: Float, bubble: Float,
    gap: Float, bubbleGap: Float, beside: Boolean, navigationHeight: Float, miniRadius: Float,
    miniCover: Float = 48f, miniCoverInset: Float = 10f, bubbleCoverInset: Float = 0f, miniCoverRadius: Float = 12f,
    collapsedRightEdge: Float = availableWidth, layoutDirection: LayoutDirection = LayoutDirection.Ltr
): MiniMorphFrame {
    val c = progress.coerceIn(0f, 1f)
    val shrink = miniShrinkProgress(c)
    val width = mix(miniWidth, bubble, shrink)
    val height = mix(miniHeight, bubble, shrink)
    val rightEdge = mix((availableWidth + miniWidth) / 2f, collapsedRightEdge.coerceIn(bubble, availableWidth), shrink)
    val coverSize = mix(miniCover, bubble - bubbleCoverInset * 2f, shrink)
    val radius = minOf(mix(miniRadius, bubble / 2f, shrink), width / 2f, height / 2f)
    val slotHeight = if (beside) miniHeight + gap else mix(miniHeight + gap, bubble + gap, shrink)
    val centerY = if (beside) mix(miniHeight / 2f, miniHeight + gap + navigationHeight / 2f, miniDescentProgress(c))
        else height / 2f
    val ltrCoverX = mix(miniCoverInset, width - bubbleCoverInset - coverSize, miniCoverSlide(c))
    val coverX = if (layoutDirection == LayoutDirection.Rtl) width - ltrCoverX - coverSize else ltrCoverX
    return MiniMorphFrame(
        x = rightEdge - width, y = centerY - height / 2f, width = width, height = height,
        radius = radius,
        miniAlpha = 1f - miniContentFade(c),
        bubbleAlpha = linearRange(c, 0f, .05f),
        slotHeight = slotHeight,
        navigationSpacer = if (beside) shrink * (bubble + bubbleGap) else 0f,
        coverX = coverX,
        coverY = mix(miniCoverInset, (height - coverSize) / 2f, shrink),
        coverScale = coverSize / miniCover,
        coverRadius = mix(miniCoverRadius, miniCover / 2f, linearRange(c, 0f, .2f)),
        ringAlpha = miniRingAlpha(c), cookie = miniCookieProgress(c), labelHidden = miniLabelHidden(c)
    )
}

/** True while a screen reader with touch exploration is active; the mini player then never auto-collapses. */
@Composable
internal fun rememberTouchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager }
    var enabled by remember { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

/** Index of the sample at the top of the outline (smallest y; among ties the one closest to the center column). */
internal fun cookieTopIndex(xs: FloatArray, ys: FloatArray, centerX: Float): Int {
    var best = 0
    for (i in ys.indices) {
        val better = ys[i] < ys[best] - 1e-3f ||
            (kotlin.math.abs(ys[i] - ys[best]) <= 1e-3f && kotlin.math.abs(xs[i] - centerX) < kotlin.math.abs(xs[best] - centerX))
        if (better) best = i
    }
    return best
}

/**
 * Distance ranges along the closed outline that make up the played part: it starts at [top] and covers
 * [fraction] of [length], clockwise or counterclockwise depending on how the path is wound, wrapping past the
 * path end into a second range.
 */
internal fun cookieProgressRanges(length: Float, top: Float, fraction: Float, clockwise: Boolean): List<Pair<Float, Float>> {
    val covered = length * fraction.coerceIn(0f, 1f)
    if (covered <= 0f) return emptyList()
    return if (clockwise) {
        val end = top + covered
        if (end <= length) listOf(top to end) else listOf(top to length, 0f to end - length)
    } else {
        val start = top - covered
        if (start >= 0f) listOf(start to top) else listOf(0f to top, length + start to length)
    }
}
