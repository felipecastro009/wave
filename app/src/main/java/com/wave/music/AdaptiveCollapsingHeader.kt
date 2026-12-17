package com.wave.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal val DetailHeaderHeight = 64.dp

private data class TitleSlot(val origin: Offset, val size: IntSize) {
    val centerY get() = origin.y + size.height / 2f
}

internal class CollapsingHeaderState(
    private val list: LazyListState,
    private val titleItemIndex: Int,
    private val travel: Float,
    private val dockLead: Float,
    private val fromRest: Boolean = false
) {
    // Hero title centre while the list is at rest; compact heroes sit near the top bar, so progress is measured from here.
    private var restY by mutableStateOf<Float?>(null)
    private var hero by mutableStateOf<TitleSlot?>(null)
    private var dock by mutableStateOf<TitleSlot?>(null)
    private var overlayOrigin by mutableStateOf(Offset.Zero)
    private var titleHeight by mutableIntStateOf(0)

    val ready by derivedStateOf { dock != null && (hero != null || list.firstVisibleItemIndex > titleItemIndex) }
    val titleMeasured by derivedStateOf { titleHeight > 0 }
    val progress by derivedStateOf {
        val start = hero
        val end = dock
        when {
            list.firstVisibleItemIndex > titleItemIndex -> 1f
            start == null || end == null -> 0f
            fromRest && restY != null ->
                ((restY!! - start.centerY) / (restY!! - end.centerY - dockLead).coerceAtLeast(1f)).coerceIn(0f, 1f)
            else -> (1f - (start.centerY - end.centerY - dockLead) / travel).coerceIn(0f, 1f)
        }
    }
    val protection get() = progress

    fun heroAnchor() = Modifier
        .onGloballyPositioned {
            val slot = it.titleSlot()
            hero = slot
            if (fromRest && list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) restY = slot.centerY
        }
        .clearAndSetSemantics {}
        .drawWithContent { if (!ready || !titleMeasured) drawContent() }

    fun dockAnchor() = Modifier.onGloballyPositioned { dock = it.titleSlot() }
    fun overlayAnchor() = Modifier.onGloballyPositioned { overlayOrigin = it.positionInRoot() }
    fun measureTitle() = Modifier.onGloballyPositioned { titleHeight = it.size.height }

    fun width(progress: Float): Float {
        val end = dock ?: return 0f
        val startWidth = hero?.size?.width?.toFloat() ?: end.size.width.toFloat()
        return interpolate(startWidth, end.size.width.toFloat(), progress)
    }

    fun position(rtl: Boolean = false): IntOffset {
        val end = dock ?: return IntOffset.Zero
        val start = hero ?: end
        val fraction = progress
        // Start-aligned hero titles clear the back target before rising into its row.
        val clearsBack = if (rtl) start.origin.x > end.origin.x else start.origin.x < end.origin.x
        val horizontal = if (clearsBack) (fraction / .4f).coerceAtMost(1f) else fraction
        val x = interpolate(start.origin.x, end.origin.x, horizontal)
        val y = interpolate(start.centerY, end.centerY, fraction) - titleHeight / 2f
        return IntOffset((x - overlayOrigin.x).roundToInt(), (y - overlayOrigin.y).roundToInt())
    }

    private fun LayoutCoordinates.titleSlot() = TitleSlot(positionInRoot(), size)
    private fun interpolate(start: Float, end: Float, fraction: Float) = start + (end - start) * fraction
}

@Composable
internal fun rememberCollapsingHeader(list: LazyListState, titleItemIndex: Int, fromRest: Boolean = false): CollapsingHeaderState {
    val density = LocalDensity.current
    return remember(list, titleItemIndex, density, fromRest) {
        with(density) { CollapsingHeaderState(list, titleItemIndex, 76.dp.toPx(), 36.dp.toPx(), fromRest) }
    }
}

@Composable
internal fun AdaptiveCollapsingHeader(
    title: String,
    colors: Tones,
    back: () -> Unit,
    state: CollapsingHeaderState,
    textAlign: TextAlign = TextAlign.Start,
    heroMaxLines: Int = 2,
    heroTitleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.headlineLarge
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val progress = if (state.ready) state.progress else 0f
    // Smooth Apple Music / iOS large-title crossfade — zero per-frame text relayout and zero 85% snap jump.
    val heroAlpha = (1f - (progress - 0.42f) / 0.36f).coerceIn(0f, 1f)
    val dockAlpha = ((progress - 0.58f) / 0.30f).coerceIn(0f, 1f)
    Box(state.overlayAnchor().fillMaxWidth()) {
        if (state.ready && heroAlpha > 0.01f) {
            val width = with(LocalDensity.current) { state.width(0f).toDp() }
            val centered = textAlign == TextAlign.Center
            val scale = (1f - progress * 0.14f).coerceIn(0.86f, 1f)
            Text(
                title,
                Modifier.align(if (rtl) Alignment.TopEnd else Alignment.TopStart)
                    .absoluteOffset { state.position(rtl) }
                    .width(width)
                    .then(state.measureTitle())
                    .graphicsLayer {
                        alpha = heroAlpha
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(
                            if (centered) 0.5f else if (rtl) 1f else 0f,
                            0.5f
                        )
                    }
                    .drawWithContent { if (state.titleMeasured) drawContent() }
                    .semantics { heading() },
                color = colors.ink,
                style = heroTitleStyle,
                textAlign = textAlign,
                maxLines = heroMaxLines,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(Modifier.fillMaxWidth().padding(top = LocalSurfaceContinuity.current.top)) {
            Box(Modifier.fillMaxWidth().height(DetailHeaderHeight)
                .padding(start = 72.dp, end = 16.dp).then(state.dockAnchor()))
            ContentTopBar(title, colors, back, titleOpacity = dockAlpha)
        }
    }
}
