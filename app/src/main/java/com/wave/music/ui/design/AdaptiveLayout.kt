package com.wave.music

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

/** Material 3 width classes used to centralize responsive layout decisions. */
enum class WaveWindowClass { Compact, Medium, Expanded }

// KI-004: width class thresholds follow Material 3 (compact < 600dp, medium < 840dp, expanded).
// Compact keeps the approved phone portrait composition unchanged.
internal fun windowClassFor(widthDp: Int): WaveWindowClass = when {
    widthDp >= 840 -> WaveWindowClass.Expanded
    widthDp >= 600 -> WaveWindowClass.Medium
    else -> WaveWindowClass.Compact
}

internal fun isCompactPhoneWidth(widthDp: Int): Boolean = widthDp <= 360

internal fun isNarrowPhoneWidth(widthDp: Int): Boolean = widthDp < 360

internal fun gridColumns(widthDp: Int): Int = when (windowClassFor(widthDp)) {
    WaveWindowClass.Expanded -> 4
    WaveWindowClass.Medium -> 3
    WaveWindowClass.Compact -> 2
}

internal fun usesSidePane(widthDp: Int): Boolean = windowClassFor(widthDp) != WaveWindowClass.Compact

@Composable
internal fun windowWidthDp(): Int = LocalConfiguration.current.screenWidthDp

@Composable
internal fun rememberWaveWindowClass(): WaveWindowClass = windowClassFor(windowWidthDp())
