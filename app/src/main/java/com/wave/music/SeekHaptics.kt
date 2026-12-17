package com.wave.music

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import kotlin.math.floor
import kotlin.math.roundToInt

/** Haptic moments while scrubbing the progress bar. */
internal enum class SeekHapticEvent { None, Tick, Reversal, Limit }

/**
 * Scrub tracking state. [step] is the index of the last time step reached, [direction] is -1, 0 or +1,
 * [extreme] is the furthest position reached in the current direction (seconds), [atLimit] keeps the limit pulse
 * from repeating while the thumb rests at 0:00 or the end, and [lastEventMs] drives the tick rate limit.
 */
internal data class SeekHapticState(
    val step: Int, val direction: Int, val extreme: Float, val atLimit: Boolean, val lastEventMs: Long
)

internal const val SeekTickMinIntervalMs = 40L

/** One tick per [clamp(duration / 40, 2 s, 15 s)] rounded to whole seconds, so short and long tracks both feel dense enough. */
internal fun seekHapticStepSeconds(durationSeconds: Float): Float =
    (durationSeconds / 40f).roundToInt().coerceIn(2, 15).toFloat()

internal fun seekHapticStart(fraction: Float, durationSeconds: Float, nowMs: Long): SeekHapticState {
    val position = fraction.coerceIn(0f, 1f) * durationSeconds
    return SeekHapticState(
        floor(position / seekHapticStepSeconds(durationSeconds)).toInt(), 0, position,
        atLimit = fraction <= 0f || fraction >= 1f, lastEventMs = nowMs - SeekTickMinIntervalMs
    )
}

/**
 * Decides the haptic for one drag update. Priority: limit (reaching 0:00 or the end), then reversal (the drag
 * retreats by half a step from its furthest point, so pixel jitter never counts), then a single tick when one or
 * more time steps were crossed in either direction. Ticks closer than [SeekTickMinIntervalMs] to the previous
 * event are dropped so the vibrator is never flooded; limit and reversal always fire.
 */
internal fun seekHapticStep(
    state: SeekHapticState, fraction: Float, durationSeconds: Float, nowMs: Long
): Pair<SeekHapticState, SeekHapticEvent> {
    if (durationSeconds <= 0f) return state to SeekHapticEvent.None
    val stepSeconds = seekHapticStepSeconds(durationSeconds)
    val position = fraction.coerceIn(0f, 1f) * durationSeconds
    val step = floor(position / stepSeconds).toInt()
    val atLimit = fraction <= 0f || fraction >= 1f

    var direction = state.direction
    var extreme = state.extreme
    var reversed = false
    val retreat = stepSeconds / 2f
    when {
        direction == 0 -> if (position != extreme) { direction = if (position > extreme) 1 else -1; extreme = position }
        direction > 0 -> if (position > extreme) extreme = position
            else if (extreme - position >= retreat) { direction = -1; extreme = position; reversed = true }
        else -> if (position < extreme) extreme = position
            else if (position - extreme >= retreat) { direction = 1; extreme = position; reversed = true }
    }

    val event = when {
        atLimit && !state.atLimit -> SeekHapticEvent.Limit
        reversed -> SeekHapticEvent.Reversal
        step != state.step && nowMs - state.lastEventMs >= SeekTickMinIntervalMs -> SeekHapticEvent.Tick
        else -> SeekHapticEvent.None
    }
    val next = SeekHapticState(step, direction, extreme, atLimit,
        if (event == SeekHapticEvent.None) state.lastEventMs else nowMs)
    return next to event
}

/** Mutable holder so the drag callbacks can keep a [SeekHapticState] without recomposing. */
internal class SeekHapticTracker {
    private var state: SeekHapticState? = null

    fun begin(view: View, fraction: Float, durationSeconds: Float, nowMs: Long) {
        state = seekHapticStart(fraction, durationSeconds, nowMs)
        view.seekStartHaptic()
    }

    fun move(view: View, fraction: Float, durationSeconds: Float, nowMs: Long) {
        val current = state ?: return
        val (next, event) = seekHapticStep(current, fraction, durationSeconds, nowMs)
        state = next
        when (event) {
            SeekHapticEvent.Tick -> view.seekTickHaptic()
            SeekHapticEvent.Reversal -> view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            SeekHapticEvent.Limit -> view.seekLimitHaptic()
            SeekHapticEvent.None -> Unit
        }
    }

    fun end(view: View) {
        state = null
        view.seekEndHaptic()
    }
}

// View.performHapticFeedback honors the system touch-feedback setting, like the other haptics in the app.
private fun View.seekStartHaptic() = performHapticFeedback(
    if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.GESTURE_START else HapticFeedbackConstants.CONTEXT_CLICK
)

private fun View.seekTickHaptic() = performHapticFeedback(
    if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK
)

private fun View.seekLimitHaptic() = performHapticFeedback(
    if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
)

private fun View.seekEndHaptic() = performHapticFeedback(
    when {
        Build.VERSION.SDK_INT >= 34 -> HapticFeedbackConstants.GESTURE_END
        Build.VERSION.SDK_INT >= 30 -> HapticFeedbackConstants.CONFIRM
        else -> HapticFeedbackConstants.VIRTUAL_KEY
    }
)
