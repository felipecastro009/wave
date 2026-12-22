package com.wave.music

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalTextApi::class)
private val Outfit = FontFamily((100..900 step 100).map { axisWeight ->
    Font(
        resId = R.font.outfit_variable,
        weight = FontWeight(axisWeight),
        loadingStrategy = FontLoadingStrategy.OptionalLocal,
        variationSettings = FontVariation.Settings(FontVariation.weight(axisWeight))
    )
})

private fun outfit(size: Int, lineHeight: Int, weight: FontWeight, tabular: Boolean = false, tightTracking: Boolean = false) =
    TextStyle(
        fontSize = size.sp,
        lineHeight = lineHeight.sp,
        fontWeight = weight,
        letterSpacing = if (tightTracking) (-0.02f * size).sp else androidx.compose.ui.unit.TextUnit.Unspecified,
        fontFeatureSettings = if (tabular) "tnum" else null
    )

internal val WaveDisplayPlayer = outfit(30, 33, FontWeight.Bold, tightTracking = true)
internal val WaveTitleSection = outfit(22, 26, FontWeight.SemiBold)
internal val WaveBodyCompact = outfit(13, 20, FontWeight.Normal)
internal val WaveLabelDock = outfit(12, 16, FontWeight.SemiBold, tabular = true)
internal val WaveMono = FontFamily.Monospace

internal val WaveTypography = Typography(
    fontFamily = Outfit,
    displayLarge = outfit(44, 50, FontWeight.Bold, tightTracking = true),
    displayMedium = outfit(38, 44, FontWeight.Bold, tightTracking = true),
    displaySmall = outfit(36, 42, FontWeight.Bold, tightTracking = true),
    headlineLarge = outfit(32, 38, FontWeight.Bold, tightTracking = true),
    headlineMedium = outfit(28, 34, FontWeight.SemiBold, tightTracking = true),
    headlineSmall = outfit(22, 28, FontWeight.SemiBold, tightTracking = true),
    titleLarge = outfit(18, 24, FontWeight.Medium),
    titleMedium = outfit(16, 22, FontWeight.Medium),
    titleSmall = outfit(14, 20, FontWeight.Medium),
    bodyLarge = outfit(16, 24, FontWeight.Normal),
    bodyMedium = outfit(14, 20, FontWeight.Normal),
    bodySmall = outfit(13, 18, FontWeight.Normal),
    labelLarge = outfit(14, 20, FontWeight.Medium),
    labelMedium = outfit(12, 16, FontWeight.Medium, tabular = true),
    labelSmall = outfit(11, 15, FontWeight.Medium)
)
