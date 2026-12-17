package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeAccessibilityTest {
    @Test fun fontScaleIsCappedAtOnePointThree() {
        assertEquals(12f, cappedSp(12f, 1.0f), 0f)
        assertEquals(12f, cappedSp(12f, 1.3f), 0f)
        assertEquals(12f * 1.3f / 2f, cappedSp(12f, 2f), .001f)
        // Rendered size never exceeds the cap times the base size.
        for (scale in listOf(1f, 1.15f, 1.3f, 1.5f, 2f, 3f)) assertTrue(cappedSp(11f, scale) * scale <= 11f * 1.3f + .001f)
    }

    @Test fun noTypographyTokenIsBelowElevenSp() {
        val t = WaveTypography
        listOf(t.displayLarge, t.displayMedium, t.displaySmall, t.headlineLarge, t.headlineMedium, t.headlineSmall,
            t.titleLarge, t.titleMedium, t.titleSmall, t.bodyLarge, t.bodyMedium, t.bodySmall,
            t.labelLarge, t.labelMedium, t.labelSmall).forEach { assertTrue(it.fontSize.value >= MinTextSp) }
    }
}
