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
    /** A sheet opened from the footer is on screen (or was, until the keyboard it raised closes). */
    val footerHoldsKeyboard: Boolean,
    val playerProgress: State<Float>
) {
    fun resolve(): FloatingVisibility {
        // Typing on a catalog screen hides the floating chrome so the keyboard owns the bottom of
        // the screen. It must not hide the footer while the footer itself owns the sheet that asked
        // for the keyboard: the player and its sheets live inside this footer, so removing it
        // destroys the sheet mid-typing, and the player comes back collapsed behind it.
        val available = catalogTab != null && (!keyboardVisible || footerHoldsKeyboard)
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
