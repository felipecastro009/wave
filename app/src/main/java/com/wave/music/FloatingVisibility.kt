package com.wave.music

import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf

/**
 * The catalog owns the floating controls. Immersive destinations have no
 * catalog owner even if they were opened from a catalog entry.
 */
internal data class FloatingVisibilityRequest(
    val catalogTab: Int?,
    val mediaLoaded: Boolean,
    val keyboardVisible: Boolean,
    val playerProgress: State<Float>
) {
    fun resolve(): FloatingVisibility {
        val available = catalogTab != null && !keyboardVisible
        return FloatingVisibility(
            tab = catalogTab.takeIf { available },
            miniPlayer = available && mediaLoaded,
            navigationOpacity = derivedStateOf {
                if (available) 1f - playerProgress.value.coerceIn(0f, 1f) else 0f
            },
            controlsInteractive = derivedStateOf {
                available && playerProgress.value <= 0f
            }
        )
    }
}

internal data class FloatingVisibility(
    val tab: Int?,
    val miniPlayer: Boolean,
    val navigationOpacity: State<Float>,
    val controlsInteractive: State<Boolean>
) {
    val hasFooter get() = tab != null || miniPlayer
}
