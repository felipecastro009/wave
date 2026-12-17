package com.wave.music

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

/** Seek step of the accessibility actions on the progress bar, in seconds. */
internal fun accessibilitySeekStep(isPodcast: Boolean): Int = if (isPodcast) 30 else 10

/** Spoken progress, "elapsed of total", or null while the duration is unknown. [format] supplies the localised pattern. */
internal fun progressStateDescription(fraction: Float, totalSeconds: Int, format: (String, String) -> String): String? {
    if (totalSeconds <= 0) return null
    val elapsed = (totalSeconds * fraction.coerceIn(0f, 1f)).toInt().coerceIn(0, totalSeconds)
    return format(formatTime(elapsed), formatTime(totalSeconds))
}

/** Platform tick for the start of a progress drag. */
internal fun View.playerSegmentTick() {
    performHapticFeedback(
        if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK
    )
}
