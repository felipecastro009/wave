package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Short lists already fit in two or three flicks; below this a scrubber is furniture. */
internal const val MIN_SCRUBBER_ITEMS = 80

/** Where a drag lands: 0 is the first row, 1 is the last, and both ends are inclusive. */
internal fun scrubberIndex(fraction: Float, count: Int): Int {
    if (count <= 0) return 0
    if (count == 1) return 0
    return (fraction.coerceIn(0f, 1f) * (count - 1)).roundToInt().coerceIn(0, count - 1)
}

/**
 * The mark shown while scrubbing: the first letter of the row under the finger when the list is
 * alphabetical, and a synthesised one for anything that does not start with a letter.
 */
internal fun scrubberLabel(title: String): String {
    val first = title.trim().firstOrNull() ?: return "#"
    return if (first.isLetter()) first.uppercase() else "#"
}

/**
 * A draggable scrubber for the liked collection, where the last of 1627 rows was minutes of
 * flicking away.
 *
 * It reads as the system scrollbar and is one: a thin track, a grab area the width of a thumb, and
 * a letter while dragging. TalkBack gets it as an adjustable value — swipe up and down moves by
 * row — so the pointer affordance is not the only way in.
 */
@Composable
internal fun ListScrubber(
    listState: LazyListState,
    count: Int,
    alphabetical: Boolean,
    labelAt: (Int) -> String,
    modifier: Modifier = Modifier
) {
    if (count < MIN_SCRUBBER_ITEMS) return
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var trackHeight by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val settled = (listState.firstVisibleItemIndex.toFloat() / (count - 1).toFloat()).coerceIn(0f, 1f)
    val fraction = if (dragging) dragFraction else settled
    val targetIndex = scrubberIndex(fraction, count)

    fun jumpTo(value: Float) {
        dragFraction = value.coerceIn(0f, 1f)
        scope.launch { listState.scrollToItem(scrubberIndex(dragFraction, count)) }
    }

    val thumbHeightPx = with(density) { 48.dp.toPx() }
    val thumbTravel = (trackHeight - thumbHeightPx).coerceAtLeast(0f)

    Box(
        modifier
            .width(28.dp)
            .fillMaxHeight()
            .onSizeChanged { trackHeight = it.height }
            .pointerInput(count, trackHeight) {
                detectTapGestures { offset ->
                    if (trackHeight > 0) jumpTo(offset.y / trackHeight)
                }
            }
            .pointerInput(count, trackHeight) {
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        if (trackHeight > 0) jumpTo(offset.y / trackHeight)
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                    onVerticalDrag = { change, _ ->
                        if (trackHeight > 0) jumpTo(change.position.y / trackHeight)
                    }
                )
            }
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                setProgress { goal ->
                    jumpTo(goal)
                    true
                }
            }
    ) {
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 7.dp, top = 12.dp, bottom = 12.dp)
                .width(3.dp)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(Neutral.ink.copy(alpha = if (dragging) .22f else .12f))
        )
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(end = 3.dp)
                .offset { IntOffset(0, (thumbTravel * fraction).roundToInt()) }
                .width(11.dp)
                .height(48.dp)
                .clip(CircleShape)
                .background(if (dragging) Neutral.accent else NeutralMuted.copy(alpha = .55f))
        )
        if (dragging) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    // The track column is 28 dp wide and this bubble is measured inside it. With its
                    // own 28 dp of horizontal padding that left zero for the letter or position the
                    // bubble exists to show. Unbounded lets it take the width the text needs; the
                    // offset still places it to the left of the thumb.
                    .wrapContentWidth(align = Alignment.End, unbounded = true)
                    .offset { IntOffset((-72).dp.roundToPx(), (thumbTravel * fraction).roundToInt() + 4.dp.roundToPx()) }
                    .clip(RoundedCornerShape(RadiusTokens.thumb))
                    .background(Neutral.container)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    if (alphabetical) scrubberLabel(labelAt(targetIndex)) else "${targetIndex + 1}",
                    color = Neutral.ink,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
