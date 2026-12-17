package com.wave.music

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import kotlin.math.abs

/** Event produced when a drag offset crosses or leaves the track-switch threshold. */
enum class SwipeThresholdEvent { None, Crossed, Reverted }

/** Result of one threshold evaluation: the new armed state and the event to signal, if any. */
data class SwipeThresholdStep(val armed: Boolean, val event: SwipeThresholdEvent)

/**
 * Evaluates a drag offset against a switch threshold with hysteresis.
 * Arms when the absolute offset exceeds [threshold]; disarms only when it falls
 * below [threshold] * [hysteresis], so jitter near the limit does not repeat events.
 */
fun swipeThresholdStep(
    armed: Boolean,
    offset: Float,
    threshold: Float,
    hysteresis: Float = 0.80f
): SwipeThresholdStep {
    val distance = abs(offset)
    return when {
        !armed && distance > threshold -> SwipeThresholdStep(true, SwipeThresholdEvent.Crossed)
        armed && distance < threshold * hysteresis -> SwipeThresholdStep(false, SwipeThresholdEvent.Reverted)
        else -> SwipeThresholdStep(armed, SwipeThresholdEvent.None)
    }
}

/**
 * Compose 1.12 exposes only GestureThresholdActivate, so the deactivate tick goes through
 * the framework constant on API 34+ and falls back to a light segment tick below that.
 * View.performHapticFeedback already honors the system touch-feedback setting.
 */
fun performSwipeDeactivateHaptic(view: View, haptics: HapticFeedback) {
    if (Build.VERSION.SDK_INT >= 34) view.performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE)
    else haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
}
