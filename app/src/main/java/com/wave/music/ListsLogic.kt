package com.wave.music

/** Returns a copy with the item at [from] moved to [to]; out-of-range or equal positions return the list unchanged. */
internal fun <T> List<T>.moved(from: Int, to: Int): List<T> {
    if (from == to || from !in indices || to !in indices) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

/** Result of a drag step: the row index the dragged item now occupies and the leftover drag distance in pixels. */
internal data class DragStep(val index: Int, val distance: Float)

/**
 * Advances a vertical drag-to-reorder gesture: every full [rowHeight] of [distance] moves the item one row inside
 * [firstIndex]..[lastIndex], and the leftover is clamped so the item never floats past the first or last row.
 */
internal fun dragReorderStep(distance: Float, rowHeight: Int, index: Int, firstIndex: Int, lastIndex: Int): DragStep {
    if (rowHeight <= 0) return DragStep(index, distance)
    var rest = distance
    var current = index
    while (rest >= rowHeight && current < lastIndex) { current++; rest -= rowHeight }
    while (rest <= -rowHeight && current > firstIndex) { current--; rest += rowHeight }
    rest = rest.coerceIn(if (current == firstIndex) 0f else -rowHeight.toFloat(), if (current == lastIndex) 0f else rowHeight.toFloat())
    return DragStep(current, rest)
}
