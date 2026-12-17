package com.wave.music

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

// KI-004: width class thresholds follow Material 3 (compact < 600dp, medium < 840dp, expanded).
// Compact keeps the approved phone portrait composition unchanged.
internal fun gridColumns(widthDp: Int): Int = when {
    widthDp >= 840 -> 4
    widthDp >= 600 -> 3
    else -> 2
}

internal fun usesSidePane(widthDp: Int): Boolean = widthDp >= 600

@Composable
internal fun windowWidthDp(): Int = LocalConfiguration.current.screenWidthDp
