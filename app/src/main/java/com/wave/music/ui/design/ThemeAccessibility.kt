package com.wave.music

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** Contrast UiModeManager reports from "medium" upward (0 standard, 0.5 medium, 1 high). */
internal const val SystemContrastThreshold = .5f

/** True when the system asks for more contrast: Android 14+ contrast level, or the high text contrast setting. */
internal fun systemWantsMoreContrast(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= 34) {
        val level = (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.contrast ?: 0f
        if (level >= SystemContrastThreshold) return true
    }
    return runCatching { Settings.Secure.getInt(context.contentResolver, "high_text_contrast_enabled", 0) == 1 }.getOrDefault(false)
}

/** Largest font scale the nav pill labels and mini player title/artist follow. */
internal const val FloatingFontScaleCap = 1.3f

/** Returns [sp] reduced so that, at [effectiveScale] (rendered px per sp), the text renders at most [cap] times its size. */
internal fun cappedSp(sp: Float, effectiveScale: Float, cap: Float = FloatingFontScaleCap): Float =
    if (effectiveScale > cap && effectiveScale > 0f) sp * cap / effectiveScale else sp

/** Smallest text token size in sp. */
internal const val MinTextSp = 11f

/** Caps the font scale of this style at [cap]; lyrics, summaries and titles do not call it and scale freely. */
@Composable
internal fun TextStyle.capFontScale(cap: Float = FloatingFontScaleCap): TextStyle {
    val density = LocalDensity.current
    if (density.fontScale <= cap) return this
    fun TextUnit.capped(): TextUnit {
        if (!isSp) return this
        val scale = with(density) { value.sp.toDp().value } / value
        return cappedSp(value, scale, cap).sp
    }
    return copy(fontSize = fontSize.capped(), lineHeight = lineHeight.capped())
}
